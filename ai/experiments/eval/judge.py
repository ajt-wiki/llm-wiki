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


def _schedule_date(spec: dict, as_of: str | None) -> str:
    """실행 날짜(`asOf`) + `dayOffset`. 실행기(`run_eval.make_schedules`)와 같은 규칙이다."""
    if not as_of:
        return f"질문 날짜로부터 {spec['dayOffset']}일 뒤"
    day = dt.date.fromisoformat(as_of) + dt.timedelta(days=spec["dayOffset"])
    return f"{day.isoformat()}({_WEEKDAYS[day.weekday()]})"


def _schedule_fact(fact: dict, as_of: str | None) -> tuple[str, str]:
    """일정 사실 하나 → (사실 문장, 근거). 값은 `fixtures.schedules` 와 실행 날짜에서 푼다."""
    spec = _schedule_specs()[fact["schedule"]]
    date = _schedule_date(spec, as_of)
    values = {"title": spec["title"], "date": date, "start": spec["startKst"],
              "location": spec["location"]}
    evidence = (f"일정 「{spec['title']}」: 날짜 {date}, 시작 {spec['startKst']}, 끝 {spec['endKst']}, "
                f"장소 {spec['location']}, 대상 {spec['targetText']}")
    return _SCHEDULE_FACT[fact["field"]].format(**values), evidence


def _facts(item: dict, as_of: str | None) -> list[tuple[str, list[str]]]:
    """판정할 사실 목록: (문장, 근거 문장들). 문장 사실 다음에 일정 사실을 이어 번호를 매긴다."""
    quotes = [ev.get("quote") for ev in item.get("evidence", [])]
    facts = [(f["text"], [quotes[n] for n in f.get("evidence", []) if quotes[n]])
             for f in item.get("facts", [])]
    for fact in item.get("schedule_facts", []):
        text, evidence = _schedule_fact(fact, as_of)
        facts.append((text, [evidence]))
    return facts


def fact_count(item: dict) -> int:
    """판정기가 내야 할 사실 판정 수(문장 사실 + 일정 사실)."""
    return len(item.get("facts", [])) + len(item.get("schedule_facts", []))


_KIND = {"wiki": "위키", "schedule": "일정"}


def build_input(item: dict, answer: str, shown: list[dict], as_of: str | None) -> str:
    """판정기 입력. 질문·사실(번호·문장·근거 문장)·보여 준 자료(제목·본문)·질문 날짜·답만 넣는다.

    `shown` 은 단계 기록의 `shown` 원소(`kind`·`id`·`title`·`body`)를 그대로 받는다. `kind` 는 없어도 된다.
    설정 이름·다른 시도의 답·출처 목록은 넣지 않는다.
    """
    lines = ["# 질문 날짜", as_of or "(알 수 없음)", "", "# 질문", item["question"], "", "# 정답 사실"]
    facts = _facts(item, as_of)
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
          run: Run = subprocess.run) -> dict | None:
    """답 하나를 판정한다. 프로세스 실패·시간 초과·`is_error`·형식 불일치면 None(틀림으로 세지 않는다)."""
    try:
        done = run(command(model, build_input(item, answer, shown, as_of)),
                   capture_output=True, text=True, timeout=TIMEOUT_SECONDS)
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


def _answer_hash(answer: str) -> str:
    return hashlib.sha256(answer.encode("utf-8")).hexdigest()


def _read_cache(cache: Path) -> dict[tuple, dict]:
    hits: dict[tuple, dict] = {}
    if not cache.exists():
        return hits
    for line in cache.read_text(encoding="utf-8").splitlines():
        try:
            row = json.loads(line)
            hits[(row["id"], row["trial"], row["judge_id"], row["answer_sha256"])] = row["verdict"]
        except (ValueError, KeyError, TypeError):
            continue  # 끊긴 줄은 건너뛴다 — 그 답은 다시 판정한다
    return hits


def judge_all(records: list[dict], *, model: str, cache: Path, workers: int = 4
              ) -> dict[tuple[str, int], dict | None]:
    """기록마다 판정한다. 캐시(jsonl) 키는 `(id, trial, judge_id, sha256(answer))` — 있으면 부르지 않는다.

    기록은 실행기 `chat.jsonl` 한 줄에 단계 기록을 붙인 것(`attach_traces`)이다: `id`·`trial`·`answer`·`shown`,
    있으면 `asOf`. 문항은 `item` 이 있으면 그것을, 없으면 `dataset.json` 에서 id 로 찾는다.
    판정할 수 없는 기록 — 답 없음(HTTP 오류), 단계 기록 없음(`missing`), 날짜 넘김(`stale_date`), 문항에 없는 id
    (후속 질문의 `-base`) — 은 부르지 않고 결과에서 뺀다. 판정 실패는 None 으로 돌려주고 캐시에 넣지 않으므로 다시
    돌리면 그것만 판정한다. 아무것도 찍지 않는다(판정용 문항의 내용이 화면에 나오지 않게).
    """
    jid = judge_id(model)
    items = {i["id"]: i for i in evalset.load()["items"]}
    hits = _read_cache(cache)
    results: dict[tuple[str, int], dict | None] = {}
    todo: list[tuple[dict, dict, tuple]] = []
    for record in records:
        item = record.get("item") or items.get(record["id"])
        answer = record.get("answer")
        if (item is None or not isinstance(answer, str) or not answer.strip()
                or record.get("missing") or record.get("stale_date")):
            continue
        key = (record["id"], record["trial"], jid, _answer_hash(answer))
        if key in hits:
            results[(record["id"], record["trial"])] = hits[key]
        else:
            todo.append((record, item, key))

    lock = threading.Lock()
    cache.parent.mkdir(parents=True, exist_ok=True)

    def work(job: tuple[dict, dict, tuple]) -> None:
        record, item, key = job
        verdict = judge(item, record["answer"], record.get("shown") or [],
                        record.get("asOf") or record.get("as_of"), model=model, run=_RUN)
        with lock:
            results[(record["id"], record["trial"])] = verdict
            if verdict is not None:
                with cache.open("a", encoding="utf-8") as handle:
                    handle.write(json.dumps({"id": key[0], "trial": key[1], "judge_id": key[2],
                                             "answer_sha256": key[3], "verdict": verdict},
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
    verdict = judge(item, args.answer, shown, args.as_of, model=args.model)
    print(json.dumps({"judge_id": judge_id(args.model), "shown": [m["title"] for m in shown],
                      "verdict": verdict}, ensure_ascii=False, indent=2))
    return 0 if verdict is not None else 1


if __name__ == "__main__":
    sys.exit(main())
