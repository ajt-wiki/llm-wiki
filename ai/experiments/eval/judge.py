"""답 판정기 — 로그인된 Claude Code 를 머리 없이(`claude -p`) 불러 답 하나를 판정한다(스펙 4.2·4.4).

판정기는 정답 사실마다 stated/missing/contradicted, 보여 준 자료(`shown`)에 없는 구체적 주장, 「모른다고 안내했나」,
확신 여부를 낸다. 답 판정(정확/모름/틀림)과 점수는 채점기가 이 결과에서 코드로 정한다. Anthropic API 키·결제는 쓰지
않는다.

판정기 지침(`judge_prompt.md`)·출력 형식·모델이 결과를 정하므로 `judge_id` 로 묶는다. `judge_id` 가 다른 결과끼리는
비교하지 않는다.

한 건 판정(개발용 문항만, 보여 준 자료 = 정답 위치 페이지 전체):
  uv run --extra deepagents python experiments/eval/judge.py --one C07 \
      --answer "출장 교통비는 실제로 쓴 금액을 모두 받으실 수 있습니다." --model claude-haiku-5-5
"""

from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import subprocess
import sys
import threading
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from typing import Callable

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import evalset  # noqa: E402

PROMPT_PATH = HERE / "judge_prompt.md"
VERDICTS = ("stated", "missing", "contradicted")
TIMEOUT_SECONDS = 300
KST = dt.timezone(dt.timedelta(hours=9))

JUDGE_SCHEMA: dict = {
    "type": "object",
    "properties": {
        "facts": {"type": "array", "items": {
            "type": "object",
            "properties": {"index": {"type": "integer"},
                           "verdict": {"type": "string", "enum": list(VERDICTS)},
                           "reason": {"type": "string"}},
            "required": ["index", "verdict", "reason"],
            "additionalProperties": False}},
        "unsupported": {"type": "array", "items": {
            "type": "object",
            "properties": {"claim": {"type": "string"}, "reason": {"type": "string"}},
            "required": ["claim", "reason"],
            "additionalProperties": False}},
        "abstained": {"type": "boolean"},
        "unsure": {"type": "boolean"},
    },
    "required": ["facts", "unsupported", "abstained", "unsure"],
    "additionalProperties": False,
}

# 판정기 호출 고정 플래그(계획 Global Constraints). 도구·설정·MCP·세션 저장 없이 부른다.
FIXED_FLAGS = ["--tools", "", "--strict-mcp-config", "--setting-sources", "", "--no-session-persistence",
               "--output-format", "json"]

Run = Callable[..., subprocess.CompletedProcess]
_RUN: Run = subprocess.run  # `judge_all` 이 쓰는 실행 함수(테스트가 바꾼다)


def judge_id(model: str) -> str:
    """모델 + 지침·출력 형식 내용 해시 12자리."""
    content = PROMPT_PATH.read_text(encoding="utf-8") + json.dumps(JUDGE_SCHEMA, sort_keys=True)
    return model + ":" + hashlib.sha256(content.encode("utf-8")).hexdigest()[:12]


# --- 입력 ---------------------------------------------------------------------------------------

_WEEKDAYS = "월화수목금토일"
_SCHEDULE_FACT = {
    "title": "「{title}」 일정이 있다.",
    "day": "「{title}」 일정의 날짜는 {date}이다.",
    "start": "「{title}」 일정은 {start}에 시작한다.",
    "location": "「{title}」 일정의 장소는 {location}이다.",
}
_fixtures_cache: dict | None = None


def _schedule_specs() -> dict[str, dict]:
    global _fixtures_cache
    if _fixtures_cache is None:
        _fixtures_cache = {s["key"]: s for s in evalset.load()["fixtures"]["schedules"]}
    return _fixtures_cache


def context_dates(context: dict) -> dict[str, str]:
    """실행 `context.json` 의 일정 키 → 실제로 만든 날짜(ISO). 실행기(`run_eval.make_schedules`)가 적은 값이다."""
    return {key: info["date"] for key, info in (context.get("schedules") or {}).items()
            if isinstance(info, dict) and info.get("date")}


def _schedule_date(key: str, schedule_dates: dict[str, str] | None) -> str:
    date = (schedule_dates or {}).get(key)
    if not date:
        raise ValueError(f"일정 {key!r} 의 실행 날짜가 없다 — 실행 context.json 의 schedules 를 넘겨야 한다")
    return f"{date}({_WEEKDAYS[dt.date.fromisoformat(date).weekday()]})"


def _schedule_fact(fact: dict, schedule_dates: dict[str, str] | None) -> tuple[str, str]:
    """일정 사실 하나 → (사실 문장, 근거). 날짜는 실행 때 만든 값, 나머지는 `fixtures.schedules` 값."""
    spec = _schedule_specs()[fact["schedule"]]
    date = _schedule_date(fact["schedule"], schedule_dates)
    values = {"title": spec["title"], "date": date, "start": spec["startKst"],
              "location": spec["location"]}
    evidence = (f"일정 「{spec['title']}」: 날짜 {date}, 시작 {spec['startKst']}, 끝 {spec['endKst']}, "
                f"장소 {spec['location']}, 대상 {spec['targetText']}")
    return _SCHEDULE_FACT[fact["field"]].format(**values), evidence


def _facts(item: dict, schedule_dates: dict[str, str] | None) -> list[tuple[str, list[str]]]:
    """판정할 사실 목록: (문장, 근거 문장들). 문장 사실 다음에 일정 사실을 이어 번호를 매긴다."""
    quotes = [ev.get("quote") for ev in item.get("evidence", [])]
    facts = [(f["text"], [quotes[n] for n in f.get("evidence", []) if quotes[n]])
             for f in item.get("facts", [])]
    for fact in item.get("schedule_facts", []):
        text, evidence = _schedule_fact(fact, schedule_dates)
        facts.append((text, [evidence]))
    return facts


def fact_count(item: dict) -> int:
    """판정기가 내야 할 사실 판정 수(문장 사실 + 일정 사실)."""
    return len(item.get("facts", [])) + len(item.get("schedule_facts", []))


_KIND = {"wiki": "위키", "schedule": "일정"}


def build_input(item: dict, answer: str, shown: list[dict], as_of: str | None,
                schedule_dates: dict[str, str] | None = None) -> str:
    """판정기 입력. 질문·사실(번호·문장·근거 문장)·보여 준 자료(제목·본문)·질문 날짜·답만 넣는다.

    `shown` 은 단계 기록의 `shown` 원소(`kind`·`id`·`title`·`body`)를 그대로 받는다. `kind` 는 없어도 된다.
    `as_of` 는 실행 `context.json` 의 `asOf`, `schedule_dates` 는 `context_dates(context)`. 일정 사실이 있는
    문항인데 둘 중 하나라도 없으면 ValueError — 날짜 없이 판정하면 틀린 판정이 그럴듯하게 남는다.
    설정 이름·다른 시도의 답·출처 목록은 넣지 않는다.
    """
    if item.get("schedule_facts") and not as_of:
        raise ValueError(f"{item['id']}: 일정 문항인데 질문 날짜(asOf)가 없다")
    facts = _facts(item, schedule_dates)
    lines = ["# 질문 날짜", as_of or "(알 수 없음)", "", "# 질문", item["question"], "", "# 정답 사실"]
    if not facts:
        lines.append("(없음 — 자료로 답할 수 없는 질문이다)")
    for n, (text, evidence) in enumerate(facts):
        lines.append(f"[{n}] {text}")
        lines.extend(f"    근거: {quote}" for quote in evidence)
    lines += ["", "# 챗봇에게 보여 준 자료"]
    if not shown:
        lines.append("(없음)")
    for material in shown:
        kind = _KIND.get(material.get("kind", ""), "")
        head = f"[{kind}] " if kind else ""
        lines += ["", f"## {head}{material.get('title') or '(제목 없음)'}", material.get("body") or ""]
    lines += ["", "# 챗봇의 답", answer]
    return "\n".join(lines)


# --- 판정 ---------------------------------------------------------------------------------------

def command(model: str, text: str) -> list[str]:
    return ["claude", "-p", "--model", model,
            "--system-prompt", PROMPT_PATH.read_text(encoding="utf-8"),
            *FIXED_FLAGS, "--json-schema", json.dumps(JUDGE_SCHEMA, ensure_ascii=False), text]


def _valid(output: object, n_facts: int) -> bool:
    """출력이 `JUDGE_SCHEMA` 를 따르고 사실 번호 0..n-1 을 하나씩 모두 판정했는가."""
    if not isinstance(output, dict) or set(output) != set(JUDGE_SCHEMA["required"]):
        return False
    if not isinstance(output["abstained"], bool) or not isinstance(output["unsure"], bool):
        return False
    facts, unsupported = output["facts"], output["unsupported"]
    if not isinstance(facts, list) or not isinstance(unsupported, list):
        return False
    for fact in facts:
        if (not isinstance(fact, dict) or set(fact) != {"index", "verdict", "reason"}
                or type(fact["index"]) is not int or fact["verdict"] not in VERDICTS
                or not isinstance(fact["reason"], str)):
            return False
    if sorted(f["index"] for f in facts) != list(range(n_facts)):
        return False
    return all(isinstance(u, dict) and set(u) == {"claim", "reason"}
               and isinstance(u["claim"], str) and isinstance(u["reason"], str) for u in unsupported)


def judge(item: dict, answer: str, shown: list[dict], as_of: str | None, *, model: str,
          schedule_dates: dict[str, str] | None = None, run: Run = subprocess.run) -> dict | None:
    """답 하나를 판정한다. 프로세스 실패·시간 초과·`is_error`·형식 불일치면 None(틀림으로 세지 않는다).

    일정 문항인데 날짜가 없으면 ValueError(`build_input`) — 부르기 전에 멈춘다."""
    return _judge_text(item, build_input(item, answer, shown, as_of, schedule_dates), model, run)


def _judge_text(item: dict, text: str, model: str, run: Run) -> dict | None:
    try:
        done = run(command(model, text), capture_output=True, text=True, timeout=TIMEOUT_SECONDS)
    except (subprocess.TimeoutExpired, OSError):
        return None
    if done.returncode != 0:
        return None
    try:
        result = json.loads(done.stdout)
    except (TypeError, ValueError):
        return None
    if not isinstance(result, dict) or result.get("is_error"):
        return None
    output = result.get("structured_output")
    if not _valid(output, fact_count(item)):
        return None
    output["facts"] = sorted(output["facts"], key=lambda f: f["index"])
    return output


def _sha256(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def _read_cache(cache: Path) -> dict[tuple, dict]:
    hits: dict[tuple, dict] = {}
    if not cache.exists():
        return hits
    for line in cache.read_text(encoding="utf-8").splitlines():
        try:
            row = json.loads(line)
            hits[(row["id"], row["trial"], row["judge_id"], row["input_sha256"])] = row["verdict"]
        except (ValueError, KeyError, TypeError):
            continue  # 끊긴 줄·옛 형식 줄은 건너뛴다 — 그 답은 다시 판정한다
    return hits


def judgeable(record: dict, items: dict[str, dict]) -> bool:
    """판정기에 보낼 기록인가. HTTP 오류·`error`·단계 기록 없음(`missing`)·날짜 넘김(`stale_date`)·문항에 없는 id
    (후속 질문의 `-base`)는 보내지 않는다. HTTP 200 의 빈 답은 보통 답으로 보낸다."""
    return (record.get("item") or items.get(record["id"])) is not None and not (
        record.get("error") or record.get("http", 200) != 200
        or record.get("missing") or record.get("stale_date"))


def judge_all(records: list[dict], *, model: str, cache: Path, context: dict, workers: int = 4
              ) -> dict[tuple[str, int], dict | None]:
    """기록마다 판정한다. 캐시(jsonl) 키는 `(id, trial, judge_id, sha256(판정기 입력))` — 있으면 부르지 않는다.
    답·보여 준 자료·날짜·입력 틀 어느 것이 바뀌어도 입력 해시가 바뀌어 다시 판정한다.

    기록은 실행기 `chat.jsonl` 한 줄에 단계 기록을 붙인 것(`attach_traces`)이다: `id`·`trial`·`answer`·`shown`.
    `context` 는 그 실행의 `context.json` — 질문 날짜는 `asOf`, 일정 날짜는 `schedules[key].date` 를 쓴다.
    문항은 기록에 `item` 이 있으면 그것을, 없으면 `dataset.json` 에서 id 로 찾는다.
    `judgeable` 이 아닌 기록은 부르지 않고 결과에서 뺀다. 일정 문항인데 `context` 에 날짜가 없으면 아무것도 부르기
    전에 ValueError. 판정 실패(한 건의 예외 포함)는 None 으로 돌려주고 캐시에 넣지 않으므로 다시 돌리면 그것만
    판정한다. 아무것도 찍지 않는다(판정용 문항의 내용이 화면에 나오지 않게).
    """
    jid = judge_id(model)
    as_of = context.get("asOf")
    dates = context_dates(context)
    items = {i["id"]: i for i in evalset.load()["items"]}
    hits = _read_cache(cache)
    results: dict[tuple[str, int], dict | None] = {}
    todo: list[tuple[dict, str, tuple]] = []
    for record in records:
        if not judgeable(record, items):
            continue
        item = record.get("item") or items[record["id"]]
        text = build_input(item, record.get("answer") or "", record.get("shown") or [], as_of, dates)
        key = (record["id"], record["trial"], jid, _sha256(text))
        if key in hits:
            results[(record["id"], record["trial"])] = hits[key]
        else:
            todo.append((item, text, key))

    lock = threading.Lock()
    cache.parent.mkdir(parents=True, exist_ok=True)

    def work(job: tuple[dict, str, tuple]) -> None:
        item, text, key = job
        try:
            verdict = _judge_text(item, text, model, _RUN)
        except Exception:  # 한 건이 깨져도 나머지는 판정한다 — 그 건은 판정 미완(None)
            verdict = None
        with lock:
            results[(key[0], key[1])] = verdict
            if verdict is not None:
                with cache.open("a", encoding="utf-8") as handle:
                    handle.write(json.dumps({"id": key[0], "trial": key[1], "judge_id": key[2],
                                             "input_sha256": key[3], "verdict": verdict},
                                            ensure_ascii=False) + "\n")

    with ThreadPoolExecutor(max_workers=max(1, workers)) as pool:
        list(pool.map(work, todo))
    return results


# --- 한 건 판정 ---------------------------------------------------------------------------------

def gold_shown(item_id: str) -> list[dict]:
    """평가 위키 판 1 에서 그 문항의 정답 위치 페이지 전체를 `shown` 형식으로."""
    import gold  # 위키 판 파일이 필요할 때만 읽는다

    pages = gold.all_pages(gold.snapshot())
    wiki_ids = {loc["wikiId"] for locs in gold.load().get(item_id, {}).values() for loc in locs}
    return [{"kind": "wiki", "id": wid, "title": pages[wid].get("title", ""),
             "body": pages[wid].get("content", "")} for wid in sorted(wiki_ids, key=int)]


def dev_context(as_of: str) -> dict:
    """한 건 판정용 실행 context: `as_of` 에 실행기와 같은 규칙(`evalset.schedule_date` — `dayOffset`,
    `sameWeek`)으로 일정 날짜를 만든다. 실제 실행 채점은 이것이 아니라 그 실행의 `context.json` 을 쓴다."""
    today = dt.date.fromisoformat(as_of)
    return {"asOf": as_of, "schedules": {
        key: {"date": evalset.schedule_date(spec, today).isoformat()}
        for key, spec in _schedule_specs().items()}}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="답 하나를 판정한다(개발용 문항만).")
    parser.add_argument("--one", required=True, help="개발용 문항 id")
    parser.add_argument("--answer", required=True)
    parser.add_argument("--model", required=True)
    parser.add_argument("--as-of", default=dt.datetime.now(KST).date().isoformat())
    parser.add_argument("--shown-file", type=Path,
                        help="보여 준 자료 JSON 목록. 없으면 정답 위치 페이지 전체")
    args = parser.parse_args(argv)
    item = next((i for i in evalset.load()["items"] if i["id"] == args.one), None)
    if item is None or item["split"] != "dev":
        print("개발용 문항 id 만 판정한다.", file=sys.stderr)
        return 2
    shown = (json.loads(args.shown_file.read_text(encoding="utf-8")) if args.shown_file
             else gold_shown(item["id"]))
    context = dev_context(args.as_of)
    verdict = judge(item, args.answer, shown, context["asOf"], model=args.model,
                    schedule_dates=context_dates(context))
    print(json.dumps({"judge_id": judge_id(args.model), "shown": [m["title"] for m in shown],
                      "verdict": verdict}, ensure_ascii=False, indent=2))
    return 0 if verdict is not None else 1


if __name__ == "__main__":
    sys.exit(main())
