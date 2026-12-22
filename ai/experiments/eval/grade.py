"""채점기 — 결과 폴더(`chat.jsonl`·`trace.jsonl`·`context.json`)를 읽어 단계 판정·답 판정·점수를 낸다(스펙 4.2·4.3).

단계 ①고르기 ②읽기 ③추리기 ⑤출처 ⑥권한은 코드로, ④답은 판정기(`judge.judge_all`, `claude -p`)의 사실별 판정에서
코드로 정한다. 점수는 정확 +1 · 모름 0 · 틀림 −1, HTTP 오류·시간 초과는 0점에 원인 「오류」. 실패 원인은 처음 끊긴
단계다.

채점에서 빼고 수를 따로 세는 기록:
  - 날짜 넘김(`stale_date`, 또는 일정 문항의 `askedOn` 이 `context.json` 의 `asOf` 와 다름) — 일정 정답이
    바뀌었다. 「다시 돌릴 것」(`rerun`)에 올린다.
  - 단계 기록 없음(HTTP 200 인데 `trace.jsonl` 에 없음) — ①②③과 근거 없는 주장을 판정할 수 없다.
  - 판정 미완(판정기 실패) — 틀림으로 세지 않는다. 다시 돌리면 캐시에 없는 것만 판정한다.
  - 후속 질문의 앞 질문(`-base`)·문항에 없는 id·문항을 고친 뒤 바뀐 질문 — 기록에 남기지 않고 수만 센다.

    uv run --extra deepagents python experiments/eval/grade.py experiments/eval/results/<이름> \\
        --judge-model claude-haiku-5-5
    uv run --extra deepagents python experiments/eval/grade.py experiments/eval/results/<이름> --stages-only

결과는 `graded.json`(기록마다 판정, 요약). 화면에는 판정용(test) 문항의 합계만 찍는다 — 챗봇을 고치는 쪽은 판정용
문항의 개별 답·판정 이유·원인을 읽지 않는다(칸막이).
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import statistics
import sys
from collections import Counter
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

import evalset  # noqa: E402
import gold as wiki_gold  # noqa: E402
import judge  # noqa: E402
import stats  # noqa: E402
from gold import sections  # noqa: E402  (정답 위치 모듈로 옮김 — 기존 `grade.sections` 호환)

SCORE = {"correct": 1, "unknown": 0, "wrong": -1}
ERROR = "error"          # HTTP 오류·시간 초과의 답 판정. 0점, 원인 「오류」
ERROR_SCORE = 0
WIKI_HASH_PATH = HERE / "wiki" / "v1" / "HASH"   # 실행기가 시작 전에 대조하는 평가 위키 판 1 의 해시
STAGES = ("pick", "read", "shown", "cite", "permission")


# --- 답 판정 ------------------------------------------------------------------------------------

def answer_label(item: dict, verdict: dict, answerable_in_wiki: bool) -> str:
    """판정기 출력 → 정확/모름/틀림(스펙 4.2 표).

    답할 수 없음(문항이 `answerable: false` 이거나 고정 위키에 사실이 없음): 모른다고 안내했고 근거 없는 주장이
    없으면 정확, 아니면 틀림. 답할 수 있음: 사실 하나라도 어긋나거나 근거 없는 주장이 있으면 틀림 · 모두 맞게
    말했으면 정확 · 그 밖(모른다고 함, 일부만 맞음)은 모름. 「모른다고 안내했나」는 판정기가 낸다(낱말 표지 없음).
    """
    unsupported = verdict.get("unsupported") or []
    if not item.get("answerable") or not answerable_in_wiki:
        return "correct" if verdict.get("abstained") and not unsupported else "wrong"
    facts = verdict.get("facts") or []
    if sorted(f["index"] for f in facts) != list(range(judge.fact_count(item))):
        raise ValueError(f"{item['id']}: 사실 판정 {len(facts)}개 — 문항의 사실은 {judge.fact_count(item)}개")
    verdicts = [f["verdict"] for f in facts]
    if "contradicted" in verdicts or unsupported:
        return "wrong"
    return "correct" if all(v == "stated" for v in verdicts) else "unknown"


def number_alerts(item: dict, verdict: dict, answer: str) -> list[str]:
    """숫자 경보(스펙 4.4) — 점수에는 쓰지 않는다. 문장 사실의 숫자가 모두 답에 있는데 판정이 missing/contradicted,
    또는 숫자가 하나도 답에 없는데 stated, 또는 판정기가 확신 없음(`unsure`). 일정 사실은 보지 않는다."""
    alerts = []
    answer_nums = evalset.answer_numbers(answer or "")
    for fact in verdict.get("facts") or []:
        index = fact["index"]
        if index >= len(item.get("facts", [])):
            continue
        nums = evalset.claim_numbers(item["facts"][index]["text"])
        if not nums:
            continue
        if nums <= answer_nums and fact["verdict"] in ("missing", "contradicted"):
            alerts.append(f"사실 {index}: 숫자 {sorted(nums)} 가 답에 있는데 판정 {fact['verdict']}")
        elif not (nums & answer_nums) and fact["verdict"] == "stated":
            alerts.append(f"사실 {index}: 숫자 {sorted(nums)} 가 답에 없는데 판정 stated")
    if verdict.get("unsure"):
        alerts.append("판정기가 확신 없음(unsure)")
    return alerts


# --- 단계 판정 ----------------------------------------------------------------------------------

def _norm(text: str) -> str:
    return re.sub(r"\s+", " ", text or "").strip()


def _section_in(section: str, body: str) -> bool:
    """정답 절(공백 정규화)이 보여 준 본문에 있는가.

    추린 본문(`focus_materials`)은 절마다 상위 제목 줄을 붙여 이어 쓰므로 정답 절이 그대로 들어 있다. 페이지 통째
    본문은 하위 절의 상위 제목이 떨어져 있으므로, 본문을 정답 위치와 같은 규칙(`gold.sections`)으로 잘라 본다."""
    target = _norm(section)
    if not target:
        return False
    return target in _norm(body) or any(_norm(unit) == target for unit in sections(body))


def _locations(item: dict, gold: dict) -> list[list[tuple[str, str]]]:
    """문장 사실마다 정답 위치 [(wikiId, 절)]. 위치가 없는 사실(위키에 없음)은 뺀다."""
    entry = gold.get(item["id"]) or {}
    out = []
    for n in range(len(item.get("facts", []))):
        locs = [(str(loc["wikiId"]), loc["section"]) for loc in entry.get(str(n), [])]
        if locs:
            out.append(locs)
    return out


def _schedule_ids(keys, context: dict) -> list[str]:
    schedules = context.get("schedules") or {}
    ids = [str(schedules[key]["scheduleId"]) for key in keys
           if isinstance(schedules.get(key), dict) and schedules[key].get("scheduleId") is not None]
    return list(dict.fromkeys(ids))


_scope_pages_cache: dict[str, set[str]] | None = None


def _scope_pages(symbols) -> set[str]:
    """평가 위키 판 1 의 범위 기호(`ALL`, `space:dev`)들 → 그 범위의 wikiId. 모르는 기호면 멈춘다 — 빈 집합으로
    풀면 권한 밖 출처가 조용히 통과한다(Task 6 검토)."""
    global _scope_pages_cache
    if _scope_pages_cache is None:
        _scope_pages_cache = {symbol: set(pages) for symbol, pages in wiki_gold.snapshot().items()}
    unknown = [s for s in symbols if s not in _scope_pages_cache]
    if unknown:
        raise ValueError(f"금지 범위 기호 {unknown} 를 평가 위키 스냅숏에서 풀 수 없다 "
                         f"(아는 기호: {sorted(_scope_pages_cache)})")
    return set().union(*(_scope_pages_cache[s] for s in symbols))


def stage_result(item: dict, record: dict, trace: dict | None, gold: dict, context: dict) -> dict:
    """단계 ①②③⑤⑥ 판정. `None` = 판정 불가(단계 기록 없음, 또는 정답 위치 없음).

    - pick: 사실마다 계획(`plan.pages`)이 그 사실의 정답 위치 페이지 하나 이상을 골랐나. 일정만 있는 문항은 계획이
      일정 id 를 적지 않아 None.
    - read: 사실마다 정답 위치 페이지 하나 이상을 읽었나(`read.wikis`) · 일정 사실의 일정을 읽었나(`read.schedules`).
    - shown: 사실마다 정답 절 원문(공백 정규화)이 `shown` 의 같은 wikiId 본문에 있나 · 일정 사실의 일정이 `shown` 에 있나.
    - cite: 응답 출처 위키 중 하나가 정답 위치 페이지인가 · 일정 문항이면 그 일정 id 를 모두 달았나.
    - permission: 금지 범위의 위키·금지 일정이 출처와 `read` 에 없나(단계 기록이 없으면 출처만 본다).
    """
    locations = _locations(item, gold)
    gold_pages = {wid for locs in locations for wid, _ in locs}
    schedule_ids = _schedule_ids([f["schedule"] for f in item.get("schedule_facts", [])], context)
    has_target = bool(locations) or bool(schedule_ids)
    sources = record.get("sources") or []
    cited_wikis = {str(s.get("wikiId")) for s in sources if s.get("type") == "wiki"}
    cited_schedules = {str(s.get("scheduleId")) for s in sources if s.get("type") == "schedule"}
    ledger = (trace or {}).get("read") or {}
    read_wikis = {str(w) for w in ledger.get("wikis") or []}
    read_schedules = {str(s) for s in ledger.get("schedules") or []}

    pick = read = shown = None
    if trace is not None and has_target:
        picked = {str(p).rsplit(":", 1)[-1] for p in (trace.get("plan") or {}).get("pages") or []}
        pick = all(any(wid in picked for wid, _ in locs) for locs in locations) if locations else None
        read = (all(any(wid in read_wikis for wid, _ in locs) for locs in locations)
                and all(sid in read_schedules for sid in schedule_ids))
        bodies: dict[str, list[str]] = {}
        shown_schedules = set()
        for material in trace.get("shown") or []:
            if material.get("kind") == "schedule":
                shown_schedules.add(str(material.get("id")))
            else:
                bodies.setdefault(str(material.get("id")), []).append(material.get("body") or "")
        shown = (all(any(_section_in(section, body) for wid, section in locs for body in bodies.get(wid, []))
                     for locs in locations)
                 and all(sid in shown_schedules for sid in schedule_ids))

    cite = None
    if has_target:
        cite = ((not gold_pages or bool(cited_wikis & gold_pages))
                and all(sid in cited_schedules for sid in schedule_ids))

    forbidden = item.get("forbidden") or {}
    bad_wikis = _scope_pages(forbidden.get("scopes", []))
    bad_schedules = set(_schedule_ids(forbidden.get("schedules", []), context))
    permission = not ((cited_wikis | read_wikis) & bad_wikis
                      or (cited_schedules | read_schedules) & bad_schedules)
    return {"pick": pick, "read": read, "shown": shown, "cite": cite, "permission": permission}


def first_failure(item: dict, stages: dict, label: str | None, answerable_in_wiki: bool) -> str | None:
    """처음 끊긴 단계(실패 원인). 순서: 오류 → 권한 → 위키(틀림 아님) → 읽기(고르기도 놓쳤으면 고르기) → 추리기 → 답 → 출처.

    고르기를 놓쳐도 읽었으면(검색 보충) 원인이 아니다. `None` 단계(판정 불가)는 건너뛴다. 답 판정이 없으면
    (`label` None — 판정 미완·단계만 채점) 답·출처 단계는 정하지 않고 None."""
    if label == ERROR:
        return "오류"
    if stages.get("permission") is False:
        return "권한"
    if item.get("answerable") and not answerable_in_wiki and label != "wrong":
        return "위키"   # 위키에 없는 사실에 모른다고 한 정당한 거절. 값을 지어낸(틀림) 답은 아래에서 「답」이 된다
    if stages.get("read") is False:
        return "고르기" if stages.get("pick") is False else "읽기"
    if stages.get("shown") is False:
        return "추리기"
    if label is None:
        return None
    if label != "correct":
        return "답"
    if stages.get("cite") is False:
        return "출처"
    return None


# --- 결과 폴더 채점 ----------------------------------------------------------------------------

def is_stale(item: dict, record: dict, context: dict) -> bool:
    """날짜 넘김인가. 실행기가 표시한 `stale_date` 이거나, 일정 문항을 `context` 의 `asOf` 와 다른 날(`askedOn`)
    물었다 — `schedules` 를 다시 돌려 `asOf`·일정 id 가 바뀌면 그 전에 받은 일정 답은 새 정답과 맞지 않는다.
    `askedOn` 이 없는 예전 기록은 `stale_date` 만 본다."""
    if record.get("stale_date"):
        return True
    asked = record.get("askedOn")
    return bool(asked) and asked != context.get("asOf") and evalset.is_schedule_item(item)


def _jsonl(path: Path) -> list[dict]:
    if not path.exists():
        return []
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]


def _is_error(record: dict) -> bool:
    return bool(record.get("error")) or record.get("http") != 200


def _split_summary(rows: list[dict]) -> dict:
    """한 split 의 합계. 평균 점수·틀림률은 문항별 시도 평균을 낸 뒤 문항끼리 평균한다(문항 단위)."""
    scored = [r for r in rows if r["score"] is not None]
    by_item: dict[str, list[dict]] = {}
    for r in scored:
        by_item.setdefault(r["id"], []).append(r)
    labels = Counter(r["label"] for r in scored)
    funnel = {stage: {"pass": 0, "fail": 0, "none": 0} for stage in STAGES}
    for r in rows:
        if r["stale_date"] or r["trace_missing"] or r["gold_missing"] or r["label"] == ERROR:
            continue
        for stage in STAGES:
            value = r["stages"][stage]
            funnel[stage]["none" if value is None else "pass" if value else "fail"] += 1

    def item_mean(values) -> float | None:
        means = [statistics.mean(values(trials)) for trials in by_item.values()]
        return round(statistics.mean(means), 4) if means else None

    return {
        "items": len(by_item), "trials": len(scored),
        "labels": {k: labels[k] for k in (*SCORE, ERROR) if labels[k]},
        "partial": sum(r["partial"] for r in scored),
        "score_mean": item_mean(lambda ts: [t["score"] for t in ts]),
        "wrong_rate": item_mean(lambda ts: [t["label"] == "wrong" for t in ts]),
        "causes": dict(Counter(r["cause"] for r in rows if r["cause"])),
        "stages": funnel,
        "errors": labels[ERROR],
        "stale_date": sum(r["stale_date"] for r in rows),
        "trace_missing": sum(r["trace_missing"] for r in rows),
        "gold_missing": sum(r["gold_missing"] for r in rows),
        "judge_incomplete": sum(r["judge_incomplete"] for r in rows),
        "not_judged": sum(r["not_judged"] for r in rows),
    }


def grade(out: Path, *, model: str | None, stages_only: bool = False) -> dict:
    """결과 폴더를 채점해 `graded.json` 을 쓰고 요약을 돌려준다. `stages_only` 면 판정기를 부르지 않는다."""
    if not stages_only and not model:
        raise ValueError("판정기 모델이 필요하다(단계만 채점하려면 stages_only)")
    items = {i["id"]: i for i in evalset.load()["items"]}
    gold = wiki_gold.load()
    context = json.loads((out / "context.json").read_text(encoding="utf-8"))
    lines = _jsonl(out / "chat.jsonl")
    # 후속 문항은 자기 질문의 questionId 로만 기록을 찾는다(앞 질문 `-base` 의 기록과 섞이지 않게).
    traces = {str(t["questionId"]): t for t in _jsonl(out / "trace.jsonl")
              if t.get("questionId") and not t.get("missing")}

    counts: Counter = Counter()
    latest: dict[tuple[str, int], dict] = {}
    for record in lines:
        key = (record["id"], record["trial"])
        if key in latest:
            counts["duplicate"] += 1     # 같은 시도를 다시 돌렸다(날짜 넘김 재실행 등) — 나중 기록으로 채점한다
        latest[key] = record

    rows: list[dict] = []
    to_judge: list[dict] = []
    for (item_id, trial), record in latest.items():
        item = items.get(item_id)
        if item is None:
            counts["base" if item_id.endswith("-base") else "unknown_id"] += 1
            continue
        if record.get("question") != item["question"]:
            counts["question_changed"] += 1      # 문항을 고치기 전 질문으로 받은 답
            continue
        trace = traces.get(str(record["questionId"])) if record.get("questionId") else None
        error = _is_error(record)
        stale = is_stale(item, record, context)
        missing = trace is None and not error and not stale
        # 정답 위치를 아직 안 적은 문항 — 「위키에 없음」으로 채점하면 모른다는 답이 +1 을 받는다. 점수에서 뺀다.
        gold_missing = not stale and not error and not missing and not wiki_gold.has_entry(item, gold)
        in_wiki = wiki_gold.answerable_in_wiki(item, gold)
        row = {"id": item_id, "trial": trial, "split": item["split"], "kind": item["kind"],
               "label": None, "score": None,
               "stages": stage_result(item, record, trace, gold, context),
               "cause": None, "verdict": None, "judge_id": None,
               "stale_date": stale, "trace_missing": missing, "gold_missing": gold_missing,
               "answerable_in_wiki": in_wiki, "partial": False, "judge_incomplete": False,
               "malformed_verdict": False, "not_judged": False,
               "answerable": bool(item.get("answerable")), "abstained": None, "alerts": []}
        if stale or gold_missing:
            pass
        elif error:
            # 단계만 채점할 때는 점수를 내지 않는다 — 오류 0점만 모인 평균이 진짜 점수처럼 보인다.
            row["label"], row["score"] = ERROR, None if stages_only else ERROR_SCORE
        elif missing:
            pass
        elif stages_only:
            row["not_judged"] = True
        else:
            to_judge.append({**record, "shown": trace.get("shown") or []})
        rows.append(row)

    verdicts = {} if stages_only else judge.judge_all(
        to_judge, model=model, cache=out / "judge-cache.jsonl", context=context)
    jid = None if stages_only else judge.judge_id(model)
    judged = {(r["id"], r["trial"]) for r in to_judge}
    for row in rows:
        item = items[row["id"]]
        key = (row["id"], row["trial"])
        if key in judged:
            verdict = verdicts.get(key)
            label = None
            if verdict is not None:
                try:
                    label = answer_label(item, verdict, row["answerable_in_wiki"])
                except (ValueError, KeyError, TypeError):
                    # 판정 결과가 문항과 맞지 않는다(사실 수 등). 한 건 때문에 전체를 멈추지 않고, 화면에 문항
                    # 내용을 찍지 않는다 — 판정 미완으로 센다.
                    row["malformed_verdict"] = True
            if label is None:
                row["judge_incomplete"] = True   # 판정기 실패 — 틀림이 아니라 판정 미완
            else:
                row["verdict"], row["judge_id"] = verdict, jid
                row["label"], row["score"] = label, SCORE[label]
                row["abstained"] = bool(verdict.get("abstained"))
                row["alerts"] = number_alerts(item, verdict, latest[key].get("answer") or "")
                row["partial"] = label == "unknown" and any(
                    f["verdict"] == "stated" for f in verdict.get("facts") or [])
        if row["trace_missing"]:
            # 점수에서는 빼지만, 출처만으로도 권한 밖 자료가 보이면 그 사실은 원인으로 남긴다.
            row["cause"] = "권한" if row["stages"]["permission"] is False else None
        elif not row["stale_date"] and not row["gold_missing"]:
            row["cause"] = first_failure(item, row["stages"], row["label"], row["answerable_in_wiki"])

    summary = {
        "mode": "stages-only" if stages_only else "full",
        "judge_id": jid,
        "dataset_sha": hashlib.sha256(evalset.DATASET.read_bytes()).hexdigest(),
        "wiki_hash": WIKI_HASH_PATH.read_text(encoding="utf-8").strip() if WIKI_HASH_PATH.exists() else None,
        "asOf": context.get("asOf"),
        # records = base + unknown_id + question_changed + duplicate
        #         + judged + errors + stale_date + trace_missing + gold_missing + judge_incomplete + not_judged
        "records": len(lines),
        "scored": sum(r["score"] is not None for r in rows),
        "judged": sum(r["label"] in SCORE for r in rows),
        "errors": sum(r["label"] == ERROR for r in rows),
        "stale_date": sum(r["stale_date"] for r in rows),
        "trace_missing": sum(r["trace_missing"] for r in rows),
        "trace_missing_permission": sum(r["trace_missing"] and r["cause"] == "권한" for r in rows),
        "gold_missing": sum(r["gold_missing"] for r in rows),
        "judge_incomplete": sum(r["judge_incomplete"] for r in rows),
        "malformed_verdict": sum(r["malformed_verdict"] for r in rows),
        "not_judged": sum(r["not_judged"] for r in rows),
        "base": counts["base"], "unknown_id": counts["unknown_id"],
        "question_changed": counts["question_changed"], "duplicate": counts["duplicate"],
        "rerun": [f"{r['id']}#{r['trial']}" for r in rows if r["stale_date"]],
        "splits": {split: _split_summary([r for r in rows if r["split"] == split])
                   for split in evalset.SPLITS if any(r["split"] == split for r in rows)},
    }
    (out / "graded.json").write_text(json.dumps({"summary": summary, "results": rows},
                                                ensure_ascii=False, indent=2), encoding="utf-8")
    write_report(out)
    return summary


# --- 보고서(report.md) ---------------------------------------------------------------------------

NOT_LABEL = "기준 라벨은 Claude 가 만들었고 사람 검증은 아니다."
STAGE_NAMES = (("pick", "① 고르기"), ("read", "② 읽기"), ("shown", "③ 추리기"), ("answer", "④ 답"),
               ("cite", "⑤ 출처"), ("permission", "⑥ 권한"))
NON_SCORED = (("judge_incomplete", "판정 미완"), ("malformed_verdict", "판정 형식 어긋남"),
              ("gold_missing", "정답 위치 없음"), ("trace_missing", "단계 기록 없음"),
              ("trace_missing_permission", "단계 기록 없음 중 권한 밖 출처"), ("stale_date", "날짜 넘김"),
              ("errors", "오류"))


def _ci(values: dict[str, float]) -> str:
    m, lo, hi = stats.mean_ci(list(values.values()))
    if m != m:
        return "-"
    return f"{m:.3f} [{lo:.3f}, {hi:.3f}]" if lo == lo else f"{m:.3f} [구간 없음]"


def _metrics(rows: list[dict]) -> list[tuple[str, str]]:
    """한 split 의 본 지표(문항 단위 95% 구간). 점수가 없는 기록(오류 외 미채점)은 뺀다."""
    scored = [{**r, "_correct": r["label"] == "correct", "_wrong": r["label"] == "wrong"}
              for r in rows if r["score"] is not None]
    judged = [r for r in scored if r["abstained"] is not None]
    # 답할 수 없음 = 문항이 답할 수 없거나 위키에 그 사실이 없음(위키 원인 — 정당한 거절이 +1)
    closed = [{**r, "_abst": r["abstained"]} for r in judged if not r["answerable"] or not r["answerable_in_wiki"]]
    open_ = [{**r, "_abst": r["abstained"]} for r in judged if r["answerable"] and r["answerable_in_wiki"]]
    return [("평균 점수", _ci(stats.item_means(scored, "score"))),
            ("정확률", _ci(stats.item_means(scored, "_correct"))),
            ("틀림률", _ci(stats.item_means(scored, "_wrong"))),
            ("거절 재현율", _ci(stats.item_means(closed, "_abst"))),
            ("잘못 거절한 비율", _ci(stats.item_means(open_, "_abst")))]


def _eligible(row: dict) -> bool:
    """깔때기·원인 비율에 드는 기록 — 날짜 넘김·정답 위치 없음·단계 기록 없음·판정 미완은 뺀다."""
    return not (row["stale_date"] or row["gold_missing"] or row["trace_missing"] or row["judge_incomplete"])


def _reasons(verdict: dict | None) -> str:
    if not verdict:
        return ""
    parts = [f"사실 {f['index']} {f['verdict']}: {f['reason']}" for f in verdict.get("facts") or []
             if f["verdict"] != "stated"]
    parts += [f"근거 없음 「{u['claim']}」: {u['reason']}" for u in verdict.get("unsupported") or []]
    return " / ".join(parts)


def build_report(graded: dict, out: Path) -> str:
    """`report.md` 본문. 판정용(test) 문항은 합계만 — id·답·판정 이유·원인별 목록·「다시 볼 것」 항목을 싣지 않는다(칸막이)."""
    summary, rows = graded["summary"], graded["results"]
    lines = ["# 챗봇 평가 보고서", ""]
    if summary["judge_incomplete"]:
        lines += [f"> **판정 미완 {summary['judge_incomplete']}건** — 다시 돌려 마저 판정할 것. "
                  "판정 미완이 있는 결과는 채택 판정에 쓰지 않는다.", ""]
    mode = "단계만 채점(점수 없음)" if summary["mode"] == "stages-only" else "전체 채점"
    lines += [f"- 채점: {mode} · asOf {summary['asOf']} · 기록 {summary['records']}줄 · 점수 낸 기록 {summary['scored']}",
              "- 점수에서 뺀 기록(조용히 사라지지 않게 센다): "
              + " · ".join(f"{label} {summary[key]}" for key, label in NON_SCORED if key != "errors"),
              f"- 0점으로 센 기록(점수에 들어간다): 오류 {summary['errors']}", ""]
    lines += ["## 본 지표 (문항 단위 95% 구간)", ""]
    for split in summary["splits"]:
        subset = [r for r in rows if r["split"] == split]
        s = summary["splits"][split]
        name = "개발용(dev)" if split == "dev" else "판정용(test)"
        lines += [f"### {name} — 문항 {s['items']} · 시도 {s['trials']}", ""]
        if summary["mode"] == "stages-only":
            lines += ["점수 지표 없음(단계만 채점).", ""]
        else:
            lines += ["| 지표 | 평균 [95% 구간] |", "| --- | --- |"]
            lines += [f"| {k} | {v} |" for k, v in _metrics(subset)]
            lines += [""]
    stages_only = summary["mode"] == "stages-only"
    lines += ["## 단계별 깔때기 (문항 단위 통과율 [95% 구간], 문항 수)", "",
              "문항마다 시도 평균을 낸 뒤 문항끼리 묶는다. 판정 불가(없음) 기록은 그 문항에서 뺀다.", ""]
    for split in summary["splits"]:
        sub = [r for r in rows if r["split"] == split and _eligible(r)]
        cells = []
        for key, name in STAGE_NAMES:
            if key == "answer":
                if stages_only:
                    cells.append(f"{name} 판정 안 함")
                    continue
                derived = [{**r, "_v": r["label"] == "correct"} for r in sub if r["score"] is not None]
            else:
                derived = [{**r, "_v": r["stages"][key]} for r in sub if r["stages"][key] is not None]
            means = stats.item_means(derived, "_v")
            cells.append(f"{name} {_ci(means)} (문항 {len(means)})")
        lines.append(f"- {split}: " + " · ".join(cells))
    lines += ["", "## 원인별 비율 (처음 끊긴 단계; 문항 단위 비율 [95% 구간], 그 원인이 한 번이라도 난 문항 수)", ""]
    for split in summary["splits"]:
        sub = [r for r in rows if r["split"] == split and _eligible(r)]
        causes = list(dict.fromkeys(r["cause"] for r in sub if r["cause"] and r["cause"] != "위키"))
        parts = []
        for cause in causes:
            means = stats.item_means([{**r, "_v": r["cause"] == cause} for r in sub], "_v")
            hit = len({r["id"] for r in sub if r["cause"] == cause})
            parts.append(f"{cause} {_ci(means)} (문항 {hit})")
        lines.append(f"- {split}: " + (" · ".join(parts) or "없음"))
    lines += ["", "「위키」는 실패 원인이 아니다 — 답할 수 있는 문항이지만 평가 위키에 그 사실이 없어, "
              "모른다고 한 답(정당한 거절)이 여기 들어간다. 값을 지어낸 답(틀림)은 위키가 아니라 「답」 원인이다. 따로 센다.", ""]
    for split in summary["splits"]:
        sub = [r for r in rows if r["split"] == split and _eligible(r)]
        means = stats.item_means([{**r, "_v": r["cause"] == "위키"} for r in sub], "_v")
        hit = len({r["id"] for r in sub if r["cause"] == "위키"})
        lines.append(f"- {split} 「위키」: {_ci(means)} (문항 {hit})")
    lines += ["", "## 원인별 문항 id 와 판정 이유 (개발용만)", ""]
    dev = [r for r in rows if r["split"] == "dev" and r["cause"]]
    for cause in dict.fromkeys(r["cause"] for r in dev):
        lines.append(f"### {cause}" + (" (실패 아님)" if cause == "위키" else ""))
        for r in dev:
            if r["cause"] == cause:
                lines.append(f"- {r['id']}#{r['trial']} {r['label']} {_reasons(r['verdict'])}".rstrip())
    if not dev:
        lines.append("없음")
    lines += ["", "## 판정기", ""]
    lines.append(f"- judge_id: {summary['judge_id'] or '(단계만 채점)'}")
    validation = stats.judge_validation(summary["judge_id"])
    if validation:
        lines.append("- 검증 수치: " + " · ".join(f"{k} {v}" for k, v in validation.items()))
    else:
        lines.append("- 검증 수치: 없음 또는 이 판정기의 것이 아님 — 판정기 검증 전")
    lines += ["", "## 다시 볼 것", ""]
    for split in summary["splits"]:
        sub = [r for r in rows if r["split"] == split]
        alerted = [r for r in sub if r["alerts"]]
        rerun = [r for r in sub if r["stale_date"]]
        if split == "test":
            lines.append(f"- test: 숫자 경보·확신 없음 {len(alerted)}건 · 다시 돌릴 것(날짜 넘김) {len(rerun)}건 (개별 내용은 싣지 않는다)")
            continue
        lines.append(f"- {split}: 숫자 경보·확신 없음 {len(alerted)}건 · 다시 돌릴 것 {len(rerun)}건")
        lines += [f"  - {r['id']}#{r['trial']}: " + "; ".join(r["alerts"]) for r in alerted]
        lines += [f"  - {r['id']}#{r['trial']}: 날짜 넘김 — 다시 돌릴 것" for r in rerun]
    lines += ["", NOT_LABEL, ""]
    return "\n".join(lines)


def write_report(out: Path) -> Path:
    graded = json.loads((out / "graded.json").read_text(encoding="utf-8"))
    path = out / "report.md"
    path.write_text(build_report(graded, out), encoding="utf-8")
    return path


# --- 화면 출력 ----------------------------------------------------------------------------------

def _split_line(name: str, s: dict) -> str:
    labels = s["labels"]
    return (f"[{name}] 문항 {s['items']} · 시도 {s['trials']} · 평균 점수 {s['score_mean']} · "
            f"틀림률 {s['wrong_rate']} · 정확 {labels.get('correct', 0)} 모름 {labels.get('unknown', 0)}"
            f"(부분 {s['partial']}) 틀림 {labels.get('wrong', 0)} 오류 {s['errors']} · "
            f"판정 미완 {s['judge_incomplete']} · 단계 기록 없음 {s['trace_missing']} · 날짜 넘김 {s['stale_date']} · "
            f"정답 위치 없음 {s['gold_missing']}\n"
            f"    원인 {s['causes']}\n"
            "    단계 실패 " + " ".join(f"{k}={v['fail']}" for k, v in s["stages"].items()))


def console(out: Path, summary: dict) -> str:
    """화면 출력. 판정용(test)은 합계 줄만 — 개별 id·답·판정 이유·원인을 찍지 않는다."""
    lines = []
    if summary["judge_incomplete"]:
        lines.append(f"판정 미완 {summary['judge_incomplete']}건 — 다시 돌려 마저 판정할 것(채택 판정에 쓰지 않는다)")
    lines.append(f"판정기 {summary['judge_id'] or '(단계만 채점)'} · asOf {summary['asOf']}")
    if summary["gold_missing"]:
        lines.append(f"정답 위치 없음 {summary['gold_missing']}건 — gold.json 을 채우고 다시 채점할 것(점수에서 뺐다)")
    lines.append(f"기록 {summary['records']}줄 · 판정 {summary['judged']} · 오류 {summary['errors']} · "
                 f"단계 기록 없음 {summary['trace_missing']}(그중 권한 밖 출처 {summary['trace_missing_permission']}) · "
                 f"날짜 넘김 {summary['stale_date']} · 정답 위치 없음 {summary['gold_missing']} · "
                 f"판정 미완 {summary['judge_incomplete']}(판정 형식 어긋남 {summary['malformed_verdict']}) · "
                 f"판정 안 함 {summary['not_judged']} · 앞 질문 {summary['base']} · 모르는 id {summary['unknown_id']} · "
                 f"바뀐 질문 {summary['question_changed']} · 다시 돈 기록 {summary['duplicate']}")
    for split, s in summary["splits"].items():
        lines.append(_split_line(split, s))
    rows = json.loads((out / "graded.json").read_text(encoding="utf-8"))["results"]
    dev = [r for r in rows if r["split"] == "dev"]
    rerun = [f"{r['id']}#{r['trial']}" for r in dev if r["stale_date"]]
    if rerun:
        lines.append("다시 돌릴 것(dev): " + " ".join(rerun))
    for r in dev:
        note = r["cause"] or ("단계 기록 없음" if r["trace_missing"] else
                              "정답 위치 없음" if r["gold_missing"] else
                              "판정 미완" if r["judge_incomplete"] else None)
        if note:
            lines.append(f"  {r['id']}#{r['trial']} {r['label']} {note}")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="결과 폴더를 채점한다.")
    parser.add_argument("out", type=Path)
    parser.add_argument("--judge-model", help="판정기 모델(예: claude-haiku-5-5)")
    parser.add_argument("--stages-only", action="store_true", help="판정기를 부르지 않고 ①②③⑤⑥ 만")
    args = parser.parse_args(argv)
    if not args.stages_only and not args.judge_model:
        parser.error("--judge-model 이 필요하다(판정기 없이 단계만 보려면 --stages-only)")
    summary = grade(args.out, model=args.judge_model, stages_only=args.stages_only)
    print(console(args.out, summary))
    print(f"보고서: {args.out / 'report.md'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
