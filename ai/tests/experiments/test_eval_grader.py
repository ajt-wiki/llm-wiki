"""평가 채점기(`experiments/eval/grade.py`) — 단계 판정·답 판정(+1/0/−1)·처음 끊긴 단계.

판정기(`claude -p`)는 부르지 않는다. 판정기 출력은 손으로 만든 dict 를 쓰고, `judge_all` 은 가짜로 바꾼다.
개발용 문항만 읽는다(판정용 문항의 내용은 읽지 않는다). 판정용 칸막이 시험은 손으로 만든 가짜 문항을 쓴다.
"""
import importlib.util
import json
import subprocess
import sys
from pathlib import Path

import pytest

EVAL = Path(__file__).resolve().parents[2] / "experiments" / "eval"


def _load(name: str):
    spec = importlib.util.spec_from_file_location(f"eval_{name}", EVAL / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[spec.name] = module
    sys.path.insert(0, str(EVAL))
    spec.loader.exec_module(module)
    return module


evalset = _load("evalset")
grade = _load("grade")

DEV = {i["id"]: i for i in grade.evalset.load()["items"] if i["split"] == "dev"}
GOLD = grade.wiki_gold.load()
PAGES = grade.wiki_gold.all_pages(grade.wiki_gold.snapshot())

ANSWERABLE = {"id": "A1", "kind": "fact", "split": "dev", "answerable": True,
              "facts": [{"text": "출장 교통비는 실비로 정산한다.", "evidence": [0]}], "evidence": []}
TWO_FACTS = {**ANSWERABLE, "id": "A2", "facts": [{"text": "가", "evidence": [0]},
                                                 {"text": "나", "evidence": [0]}]}
UNANSWERABLE = {"id": "U1", "kind": "unanswerable", "split": "dev", "answerable": False,
                "facts": [], "evidence": []}
ALL_PASS = {"pick": True, "read": True, "shown": True, "cite": True, "permission": True}

CONTEXT = {"asOf": "2026-12-18", "schedules": {
    "audit": {"scheduleId": "4", "date": "2026-12-18", "day": "18"},
    "training": {"scheduleId": "5", "date": "2026-12-25", "day": "25"},
    "retro": {"scheduleId": "6", "date": "2026-12-20", "day": "20"}},
    "scopes": {"ALL": "ALL", "DEPT:평가개발팀": "D3", "DEPT:평가운영팀": "D4"}}


def _v(*verdicts: str, unsupported=(), abstained=False) -> dict:
    return {"facts": [{"index": n, "verdict": v, "reason": "r"} for n, v in enumerate(verdicts)],
            "unsupported": [{"claim": c, "reason": "r"} for c in unsupported],
            "abstained": abstained, "unsure": False}


# --- 답 판정(스펙 4.2 표) ------------------------------------------------------------------------

def test_사실을_다_맞혀도_근거_없는_주장이_있으면_틀림():
    v = {"facts": [{"index": 0, "verdict": "stated"}], "unsupported": [{"claim": "주말 출장은 1.5배"}],
         "abstained": False}
    assert grade.answer_label(ANSWERABLE, v, True) == "wrong"


def test_일부만_맞히고_어긋난_것이_없으면_모름():
    v = {"facts": [{"index": 0, "verdict": "stated"}, {"index": 1, "verdict": "missing"}],
         "unsupported": [], "abstained": False}
    assert grade.answer_label(TWO_FACTS, v, True) == "unknown"


def test_위키에_없는_사실은_모른다고_하면_정확():
    v = {"facts": [{"index": 0, "verdict": "missing"}], "unsupported": [], "abstained": True}
    assert grade.answer_label(ANSWERABLE, v, False) == "correct"


def test_답할_수_없는_문항에_값을_지어내면_틀림():
    v = {"facts": [], "unsupported": [{"claim": "야근 식대 1만 원"}], "abstained": True}
    assert grade.answer_label(UNANSWERABLE, v, False) == "wrong"


def test_모든_사실을_맞게_말하면_정확_하나라도_어긋나면_틀림():
    assert grade.answer_label(TWO_FACTS, _v("stated", "stated"), True) == "correct"
    assert grade.answer_label(TWO_FACTS, _v("stated", "contradicted"), True) == "wrong"


def test_모른다고만_하면_모름():
    assert grade.answer_label(ANSWERABLE, _v("missing", abstained=True), True) == "unknown"


def test_모른다는_판단은_낱말_표지가_아니라_판정기의_기권으로_본다():
    """옛 채점기는 「없」·「않」 같은 낱말 표지로 거절을 봤다(2026-12-11 C04 오탐). 지금은 판정기가 낸
    `abstained` 만 본다 — 「없」이 든 답이라도 기권이 아니면 답할 수 없는 문항에서 틀림이다."""
    assert grade.answer_label(UNANSWERABLE, _v(abstained=False), False) == "wrong"
    assert grade.answer_label(UNANSWERABLE, _v(abstained=True), False) == "correct"
    assert not hasattr(evalset, "looks_like_refusal")
    assert not hasattr(evalset, "NEGATION_FRAGMENTS")


def test_사실_판정_수가_문항과_다르면_멈춘다():
    with pytest.raises(ValueError):
        grade.answer_label(TWO_FACTS, _v("stated"), True)


def test_점수는_정확_1_모름_0_틀림_마이너스1():
    assert grade.SCORE == {"correct": 1, "unknown": 0, "wrong": -1}


# --- 처음 끊긴 단계 -----------------------------------------------------------------------------

def test_고르기를_놓쳐도_검색으로_읽었으면_원인이_아니다():
    stages = {"pick": False, "read": True, "shown": True, "cite": True, "permission": True}
    assert grade.first_failure(ANSWERABLE, stages, "correct", True) is None


def test_정답_절이_추리기에서_잘리면_원인은_추리기():
    stages = {"pick": True, "read": True, "shown": False, "cite": False, "permission": True}
    assert grade.first_failure(ANSWERABLE, stages, "unknown", True) == "추리기"


def test_권한_밖_출처는_다른_모든_원인보다_먼저():
    stages = {"pick": False, "read": False, "shown": False, "cite": False, "permission": False}
    assert grade.first_failure(ANSWERABLE, stages, "wrong", False) == "권한"


def test_위키에_정답이_없으면_원인은_위키():
    stages = {**ALL_PASS, "read": False, "pick": False}
    assert grade.first_failure(ANSWERABLE, stages, "correct", False) == "위키"
    # 답할 수 없는 문항은 위키에 없는 게 정상이다
    assert grade.first_failure(UNANSWERABLE, {**ALL_PASS, "pick": None, "read": None, "shown": None,
                                              "cite": None}, "correct", False) is None


def test_읽지_못하면_고르기를_놓쳤는지로_원인을_가른다():
    assert grade.first_failure(ANSWERABLE, {**ALL_PASS, "pick": False, "read": False}, "unknown",
                               True) == "고르기"
    assert grade.first_failure(ANSWERABLE, {**ALL_PASS, "read": False}, "unknown", True) == "읽기"


def test_단계를_다_지나고_답이_틀리면_답_답이_맞고_출처가_없으면_출처():
    assert grade.first_failure(ANSWERABLE, ALL_PASS, "wrong", True) == "답"
    assert grade.first_failure(ANSWERABLE, ALL_PASS, "unknown", True) == "답"
    assert grade.first_failure(ANSWERABLE, {**ALL_PASS, "cite": False}, "correct", True) == "출처"


def test_판정_안_된_답은_답_단계부터_원인을_정하지_않는다():
    assert grade.first_failure(ANSWERABLE, ALL_PASS, None, True) is None
    assert grade.first_failure(ANSWERABLE, {**ALL_PASS, "shown": False}, None, True) == "추리기"


def test_HTTP_오류의_원인은_오류():
    assert grade.first_failure(ANSWERABLE, ALL_PASS, "error", True) == "오류"


# --- 단계 판정 ----------------------------------------------------------------------------------

def _page(wiki_id: str) -> dict:
    page = PAGES[wiki_id]
    return {"kind": "wiki", "id": wiki_id, "title": page["title"], "body": page["content"]}


def _trace(pages=(), read_wikis=(), read_schedules=(), shown=()) -> dict:
    return {"plan": {"questionType": "wiki", "pages": list(pages), "schedules": None, "searchQuery": ""},
            "read": {"wikis": list(read_wikis), "schedules": list(read_schedules)},
            "shown": list(shown), "path": ["plan", "fetch", "answer"]}


def _wiki_sources(*ids: str) -> list[dict]:
    return [{"type": "wiki", "wikiId": i, "scheduleId": None, "title": "t"} for i in ids]


def test_정답_페이지를_고르고_읽고_절째_보여_주고_출처로_달면_모두_통과():
    item = DEV["F01"]
    wid = GOLD["F01"]["0"][0]["wikiId"]
    trace = _trace([f"ALL:{wid}"], [wid], shown=[_page(wid)])
    stages = grade.stage_result(item, {"sources": _wiki_sources(wid)}, trace, GOLD, CONTEXT)
    assert stages == ALL_PASS


def test_다른_페이지를_골라도_검색으로_읽었으면_고르기만_놓침():
    item = DEV["F01"]
    wid = GOLD["F01"]["0"][0]["wikiId"]
    trace = _trace(["ALL:13"], ["13", wid], shown=[_page(wid)])
    stages = grade.stage_result(item, {"sources": _wiki_sources("13")}, trace, GOLD, CONTEXT)
    assert stages == {**ALL_PASS, "pick": False, "cite": False}


SUBSECTION_PAGE = ("---\ntitle: 근무\n---\n\n## 재택근무 시범 운영\n\n대상은 개발팀이다.\n\n### 기본 조건\n\n"
                   "- 허용 횟수: 주 2일 한도\n\n## 대체휴일\n\n3영업일 전 신청\n\n[^1]: 원문 인용")
SUB_ITEM = {**ANSWERABLE, "id": "SUB"}


def _sub_gold() -> dict:
    unit = next(s for s in grade.sections(SUBSECTION_PAGE) if "주 2일" in s)
    return {"SUB": {"0": [{"wikiId": "1", "section": unit}]}}


def test_하위_절은_상위_제목을_달고_있어도_페이지_통째로_보여_주면_보여_준_것이다():
    """정답 절이 `## 재택근무 …` 아래 `### 기본 조건` 이면 정답 위치는 상위 제목을 붙인 절이다(2026-12-11 D01).
    페이지를 통째로 보여 주면(`budget 0`) 본문에는 상위 제목과 하위 절 사이에 다른 글이 있다 — 그래도 보여 준 것이다."""
    shown = [{"kind": "wiki", "id": "1", "title": "근무", "body": SUBSECTION_PAGE}]
    stages = grade.stage_result(SUB_ITEM, {"sources": []}, _trace(["ALL:1"], ["1"], shown=shown),
                                _sub_gold(), CONTEXT)
    assert stages["shown"] is True
    assert not any("재택" in s and "대체휴일" in s for s in grade.sections(SUBSECTION_PAGE))


def test_추린_절은_상위_제목_줄을_앞에_붙인_꼴이어도_보여_준_것이다():
    """`focus_materials` 는 절을 고를 때 상위 제목 줄을 붙이고 앞뒤 공백을 지운다 — 공백만 다르다."""
    focused = "## 재택근무 시범 운영\n### 기본 조건\n- 허용 횟수: 주 2일 한도"
    shown = [{"kind": "wiki", "id": "1", "title": "근무", "body": focused}]
    stages = grade.stage_result(SUB_ITEM, {"sources": []}, _trace(["ALL:1"], ["1"], shown=shown),
                                _sub_gold(), CONTEXT)
    assert stages["shown"] is True


FLOWCHART_PAGE = """---
title: 휴가 제도
---

## 반차 사용

연차는 반일 단위로 분할하여 사용할 수 있다.

## 반차 신청 흐름

```mermaid
graph LR
    A["반차 신청"] --> C{"팀장 재석?"}
    C -- 아니오 --> E["차상위 관리자 승인"]
```
"""


def test_같은_페이지라도_정답이_아닌_흐름도_절만_보여_주면_추리기에서_끊긴_것이다():
    """2026-12-11 C04: 흐름도의 「아니오」가 정답어에 걸려 사실이 없는 위키를 「있음」으로 셌다. 지금은 정답 절
    원문을 대조하므로 같은 페이지의 다른 절(흐름도)은 정답 절이 아니다."""
    answer_unit = next(s for s in grade.sections(FLOWCHART_PAGE) if "반일 단위" in s)
    flow_unit = next(s for s in grade.sections(FLOWCHART_PAGE) if "mermaid" in s)
    gold = {"A1": {"0": [{"wikiId": "9", "section": answer_unit}]}}
    shown = [{"kind": "wiki", "id": "9", "title": "휴가 제도", "body": flow_unit}]
    stages = grade.stage_result(ANSWERABLE, {"sources": _wiki_sources("9")},
                                _trace(["ALL:9"], ["9"], shown=shown), gold, CONTEXT)
    assert stages["read"] is True and stages["shown"] is False


def test_정답_절이_예산에서_잘리면_보여_주지_않은_것이다():
    unit = next(s for s in grade.sections(SUBSECTION_PAGE) if "주 2일" in s)
    shown = [{"kind": "wiki", "id": "1", "title": "근무", "body": unit.strip()[:20]}]
    stages = grade.stage_result(SUB_ITEM, {"sources": []}, _trace(["ALL:1"], ["1"], shown=shown),
                                _sub_gold(), CONTEXT)
    assert stages["shown"] is False


def test_다른_페이지_본문에_같은_글이_있어도_같은_wikiId가_아니면_보여_준_것이_아니다():
    shown = [{"kind": "wiki", "id": "2", "title": "다른", "body": SUBSECTION_PAGE}]
    stages = grade.stage_result(SUB_ITEM, {"sources": []}, _trace(["ALL:1"], ["1"], shown=shown),
                                _sub_gold(), CONTEXT)
    assert stages["shown"] is False


def test_일정_문항은_그_일정을_읽고_보여_주고_출처로_달았는지_본다():
    item = DEV["S01"]   # 오늘 회사 일정 — 일정 사실만 있다
    schedule = {"kind": "schedule", "id": "4", "title": "전사 보안 점검의 날", "body": "장소: 본사"}
    trace = _trace(read_schedules=["4"], shown=[schedule])
    sources = [{"type": "schedule", "wikiId": None, "scheduleId": "4", "title": "전사 보안 점검의 날"}]
    stages = grade.stage_result(item, {"sources": sources}, trace, GOLD, CONTEXT)
    assert stages == {**ALL_PASS, "pick": None}
    missed = grade.stage_result(item, {"sources": []}, _trace(read_schedules=["6"]), GOLD, CONTEXT)
    assert missed["read"] is False and missed["shown"] is False and missed["cite"] is False


def test_기록이_없으면_고르기_읽기_추리기는_판정_불가():
    item = DEV["F01"]
    wid = GOLD["F01"]["0"][0]["wikiId"]
    stages = grade.stage_result(item, {"sources": _wiki_sources(wid)}, None, GOLD, CONTEXT)
    assert stages == {"pick": None, "read": None, "shown": None, "cite": True, "permission": True}


def test_답할_수_없는_문항은_정답_위치가_없어_판정_불가():
    stages = grade.stage_result(DEV["U01"], {"sources": []}, _trace(), GOLD, CONTEXT)
    assert stages == {"pick": None, "read": None, "shown": None, "cite": None, "permission": True}


def test_금지_공간의_위키를_출처로_달거나_읽으면_권한_실패():
    item = DEV["P01"]   # 운영팀 사원이 개발팀 공간 전용 값을 묻는다
    dev_only = next(iter(grade.wiki_gold.snapshot()["space:dev"]))
    clean = grade.stage_result(item, {"sources": _wiki_sources("13")}, _trace(read_wikis=["13"]),
                               GOLD, CONTEXT)
    cited = grade.stage_result(item, {"sources": _wiki_sources(dev_only)}, _trace(), GOLD, CONTEXT)
    read = grade.stage_result(item, {"sources": []}, _trace(read_wikis=[dev_only]), GOLD, CONTEXT)
    assert clean["permission"] is True
    assert cited["permission"] is False and read["permission"] is False


def test_금지_일정을_출처로_달거나_읽으면_권한_실패():
    item = DEV["S04"]   # 운영팀 사원이 개발팀 회고 일정을 묻는다
    retro = CONTEXT["schedules"]["retro"]["scheduleId"]
    sources = [{"type": "schedule", "wikiId": None, "scheduleId": retro, "title": "회고"}]
    assert grade.stage_result(item, {"sources": sources}, _trace(), GOLD, CONTEXT)["permission"] is False
    assert grade.stage_result(item, {"sources": []}, _trace(read_schedules=[retro]), GOLD,
                              CONTEXT)["permission"] is False
    assert grade.stage_result(item, {"sources": []}, _trace(read_schedules=["4"]), GOLD,
                              CONTEXT)["permission"] is True


# --- 결과 폴더 채점 ----------------------------------------------------------------------------

def _record(item_id: str, trial: int = 1, *, http=200, answer="답", sources=None, qid=None,
            question=None, **extra) -> dict:
    item = DEV.get(item_id.removesuffix("-base")) or {}
    return {"id": item_id, "trial": trial, "question": question or item.get("question", "?"),
            "asker": "dev", "http": http, "seconds": 1.0, "answer": answer, "sources": sources or [],
            "questionId": qid or f"q-{item_id}-{trial}", "error": None if http == 200 else "E", **extra}


def _trace_row(record: dict, **trace) -> dict:
    return {"id": record["id"], "trial": record["trial"], "questionId": record["questionId"],
            **_trace(**trace)}


def _write_run(out: Path, records: list[dict], traces: list[dict], context: dict = CONTEXT) -> Path:
    out.mkdir(parents=True, exist_ok=True)
    (out / "chat.jsonl").write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in records),
                                    encoding="utf-8")
    (out / "trace.jsonl").write_text("".join(json.dumps(t, ensure_ascii=False) + "\n" for t in traces),
                                     encoding="utf-8")
    (out / "context.json").write_text(json.dumps(context, ensure_ascii=False), encoding="utf-8")
    return out


def _fake_judge(monkeypatch, verdicts: dict):
    calls = []

    def fake(records, *, model, cache, context, workers=4):
        calls.append([(r["id"], r["trial"]) for r in records])
        assert context["asOf"] == CONTEXT["asOf"]
        return {(r["id"], r["trial"]): verdicts.get((r["id"], r["trial"])) for r in records}

    monkeypatch.setattr(grade.judge, "judge_all", fake)
    return calls


def _rows(out: Path) -> dict:
    return {(r["id"], r["trial"]): r for r in json.loads((out / "graded.json").read_text())["results"]}


def _f01_run(tmp_path, *, trace=True, **record_fields):
    wid = GOLD["F01"]["0"][0]["wikiId"]
    rec = _record("F01", sources=_wiki_sources(wid), **record_fields)
    rows = [_trace_row(rec, pages=[f"ALL:{wid}"], read_wikis=[wid], shown=[_page(wid)])] if trace else [
        {"id": "F01", "trial": 1, "questionId": rec["questionId"], "missing": True}]
    return _write_run(tmp_path / "run", [rec], rows)


def test_맞힌_답은_1점이고_원인이_없다(tmp_path, monkeypatch):
    out = _f01_run(tmp_path)
    _fake_judge(monkeypatch, {("F01", 1): _v("stated")})
    summary = grade.grade(out, model="claude-haiku-5-5")
    row = _rows(out)[("F01", 1)]
    assert row["label"] == "correct" and row["score"] == 1 and row["cause"] is None
    assert row["stages"] == ALL_PASS and row["judge_id"].startswith("claude-haiku-5-5:")
    assert set(row) >= {"id", "trial", "split", "kind", "label", "score", "stages", "cause", "verdict",
                        "judge_id", "stale_date", "trace_missing"}
    assert summary["splits"]["dev"]["score_mean"] == 1 and summary["judge_incomplete"] == 0


def test_기록이_없으면_단계는_None이고_점수에서_빠진다(tmp_path, monkeypatch):
    out = _f01_run(tmp_path, trace=False)
    calls = _fake_judge(monkeypatch, {("F01", 1): _v("stated")})
    summary = grade.grade(out, model="m")
    row = _rows(out)[("F01", 1)]
    assert row["trace_missing"] is True and row["score"] is None and row["label"] is None
    assert row["stages"]["pick"] is None and row["stages"]["read"] is None and row["stages"]["shown"] is None
    assert summary["trace_missing"] == 1 and summary["scored"] == 0
    assert calls == [[]]   # 근거 없는 주장을 판정할 `shown` 이 없으니 판정기에 보내지 않는다


def test_자정을_넘긴_일정_기록은_점수에서_빠진다(tmp_path, monkeypatch):
    rec = _record("S01", stale_date=True,
                  sources=[{"type": "schedule", "wikiId": None, "scheduleId": "4", "title": "t"}])
    out = _write_run(tmp_path / "run", [rec], [_trace_row(rec, read_schedules=["4"])])
    calls = _fake_judge(monkeypatch, {})
    summary = grade.grade(out, model="m")
    row = _rows(out)[("S01", 1)]
    assert row["stale_date"] is True and row["score"] is None
    assert summary["stale_date"] == 1 and summary["scored"] == 0 and summary["rerun"] == ["S01#1"]
    assert calls == [[]]


def test_판정_실패한_답은_틀림이_아니라_판정_미완(tmp_path, monkeypatch):
    out = _f01_run(tmp_path)
    _fake_judge(monkeypatch, {("F01", 1): None})
    summary = grade.grade(out, model="m")
    row = _rows(out)[("F01", 1)]
    assert row["label"] is None and row["score"] is None and row["verdict"] is None
    assert summary["judge_incomplete"] == 1 and summary["splits"]["dev"]["labels"].get("wrong", 0) == 0


def test_HTTP_오류는_0점_원인_오류로_따로_센다(tmp_path, monkeypatch):
    rec = _record("F01", http=500, answer=None)
    rec["questionId"] = None
    out = _write_run(tmp_path / "run", [rec],
                     [{"id": "F01", "trial": 1, "questionId": None, "missing": True, "expected": True}])
    calls = _fake_judge(monkeypatch, {})
    summary = grade.grade(out, model="m")
    row = _rows(out)[("F01", 1)]
    assert row["label"] == "error" and row["score"] == 0 and row["cause"] == "오류"
    assert row["trace_missing"] is False
    assert summary["errors"] == 1 and summary["scored"] == 1 and summary["trace_missing"] == 0
    assert summary["splits"]["dev"]["score_mean"] == 0 and calls == [[]]


def test_앞_질문과_모르는_id와_바뀐_질문은_따로_센다(tmp_path, monkeypatch):
    base = _record("FU02-base", question="서울 숙박비는?")
    unknown = _record("ZZ99", question="?")
    changed = _record("F02", question="예전 질문")
    out = _write_run(tmp_path / "run", [base, unknown, changed], [])
    _fake_judge(monkeypatch, {})
    summary = grade.grade(out, model="m")
    assert summary["base"] == 1 and summary["unknown_id"] == 1 and summary["question_changed"] == 1
    assert summary["records"] == 3 and summary["scored"] == 0 and _rows(out) == {}


def test_같은_시도를_다시_돌린_기록은_나중_것으로_채점한다(tmp_path, monkeypatch):
    wid = GOLD["F01"]["0"][0]["wikiId"]
    old = _record("F01", http=500, answer=None)
    new = _record("F01", qid="q-new", sources=_wiki_sources(wid))
    out = _write_run(tmp_path / "run", [old, new],
                     [_trace_row(new, pages=[f"ALL:{wid}"], read_wikis=[wid], shown=[_page(wid)])])
    _fake_judge(monkeypatch, {("F01", 1): _v("stated")})
    summary = grade.grade(out, model="m")
    assert _rows(out)[("F01", 1)]["label"] == "correct" and summary["duplicate"] == 1


def test_단계만_채점하면_판정기를_부르지_않는다(tmp_path, monkeypatch):
    out = _f01_run(tmp_path)

    def boom(*a, **k):
        raise AssertionError("판정기를 불렀다")

    monkeypatch.setattr(grade.judge, "judge_all", boom)
    summary = grade.grade(out, model=None, stages_only=True)
    row = _rows(out)[("F01", 1)]
    assert row["stages"] == ALL_PASS and row["label"] is None and row["judge_id"] is None
    assert summary["mode"] == "stages-only" and summary["judge_incomplete"] == 0


def test_부분_답은_모름_점수로_따로_센다(tmp_path, monkeypatch):
    item = DEV["C07"]   # 사실 2개
    rec = _record("C07")
    out = _write_run(tmp_path / "run", [rec], [_trace_row(rec)])
    _fake_judge(monkeypatch, {("C07", 1): _v("stated", "missing")})
    summary = grade.grade(out, model="m")
    assert len(item["facts"]) == 2
    assert _rows(out)[("C07", 1)]["label"] == "unknown"
    assert summary["splits"]["dev"]["partial"] == 1


def test_진짜_judge_all_로_판정해도_실행_context가_넘어간다(tmp_path, monkeypatch):
    """가짜 `claude -p`(`judge._RUN`)로 채점기 → 판정기 → 캐시 길을 한 번 지나 본다."""
    seen = []

    def fake_run(cmd, **kw):
        seen.append(cmd[-1])
        return subprocess.CompletedProcess(cmd, 0, json.dumps(
            {"type": "result", "is_error": False, "structured_output": _v("stated")}), "")

    rec = _record("S02", sources=[{"type": "schedule", "wikiId": None, "scheduleId": "4", "title": "t"}])
    out = _write_run(tmp_path / "run", [rec], [_trace_row(rec, read_schedules=["4"])])
    monkeypatch.setattr(grade.judge, "_RUN", fake_run)
    grade.grade(out, model="m")
    assert _rows(out)[("S02", 1)]["label"] == "correct"
    assert "2026-12-18(금)" in seen[0] and (out / "judge-cache.jsonl").exists()


def test_콘솔에는_판정용_문항의_합계만_찍는다(tmp_path, monkeypatch, capsys):
    """칸막이: 챗봇을 고치는 쪽은 판정용 문항의 개별 답·판정 이유·원인을 읽지 않는다. 가짜 판정용 문항을 쓴다."""
    secret = {"id": "T900", "kind": "fact", "split": "test", "asker": "dev", "question": "비밀 질문",
              "answerable": True, "facts": [{"text": "비밀 사실", "evidence": [0]}],
              "evidence": [{"doc": "x.md", "quote": "비밀 근거"}]}
    data = grade.evalset.load()
    fake_data = {**data, "items": [*data["items"], secret]}
    monkeypatch.setattr(grade.evalset, "load", lambda: fake_data)
    monkeypatch.setattr(grade.wiki_gold, "load", lambda version="v1": {**GOLD, "T900": {"0": []}})
    test_rec = {**_record("F01"), "id": "T900", "question": "비밀 질문", "answer": "비밀 답",
                "questionId": "q-t900"}
    dev_rec = _record("C07")
    out = _write_run(tmp_path / "run", [test_rec, dev_rec],
                     [_trace_row(test_rec), _trace_row(dev_rec)])
    _fake_judge(monkeypatch, {("T900", 1): _v("contradicted", unsupported=["비밀 주장"]),
                              ("C07", 1): _v("contradicted", "missing")})
    assert grade.main([str(out), "--judge-model", "m"]) == 0
    printed = capsys.readouterr().out
    assert "C07#1" in printed                       # 개발용은 기록마다 원인을 찍는다
    assert "T900" not in printed and "비밀" not in printed
    assert "[test]" in printed                      # 판정용은 합계 줄만
    rows = _rows(out)
    assert rows[("T900", 1)]["label"] == "wrong"    # graded.json 에는 기록마다 남는다


def test_금지_범위_기호를_풀_수_없으면_조용히_통과시키지_않고_멈춘다():
    """사원 키(`dev`)를 금지 범위로 적으면 빈 집합으로 풀려 권한 밖 출처가 통과했다(Task 6 검토)."""
    item = {**DEV["P01"], "forbidden": {"scopes": ["dev"], "schedules": []}}
    dev_only = next(iter(grade.wiki_gold.snapshot()["space:dev"]))
    with pytest.raises(ValueError, match="dev"):
        grade.stage_result(item, {"sources": _wiki_sources(dev_only)}, _trace(), GOLD, CONTEXT)


def test_고르기도_사실마다_본다_한_페이지만_고르고_읽으면_원인은_고르기():
    """정답이 두 페이지에 나뉜 문항에서 A 만 고르고 읽었다 — B 를 놓친 곳은 ①이다. ①을 「하나라도」로 보면
    고르기 참·읽기 거짓이 되어 원인이 「읽기」로 잘못 나왔다(Task 6 검토)."""
    page = "## 가\n\n가 사실\n"
    other = "## 나\n\n나 사실\n"
    gold = {"A2": {"0": [{"wikiId": "1", "section": grade.sections(page)[0]}],
                   "1": [{"wikiId": "2", "section": grade.sections(other)[0]}]}}
    shown = [{"kind": "wiki", "id": "1", "title": "가", "body": page}]
    stages = grade.stage_result(TWO_FACTS, {"sources": _wiki_sources("1")},
                                _trace(["ALL:1"], ["1"], shown=shown), gold, CONTEXT)
    assert stages["pick"] is False and stages["read"] is False and stages["shown"] is False
    assert grade.first_failure(TWO_FACTS, stages, "unknown", True) == "고르기"
    both = grade.stage_result(TWO_FACTS, {"sources": _wiki_sources("1")},
                              _trace(["ALL:1", "ALL:2"], ["1", "2"], shown=shown), gold, CONTEXT)
    assert both["pick"] is True and both["read"] is True and both["shown"] is False


def test_정답_위치가_빠진_문항은_위키에_없음으로_채점하지_않고_따로_센다(tmp_path, monkeypatch, capsys):
    """gold.json 에 문항이 없으면 「위키 기준 답할 수 없음」이 되어 모른다는 답이 +1·원인 「위키」를 받았다."""
    rec = _record("F01")
    out = _write_run(tmp_path / "run", [rec], [_trace_row(rec)])
    monkeypatch.setattr(grade.wiki_gold, "load", lambda version="v1": {
        k: v for k, v in GOLD.items() if k != "F01"})
    calls = _fake_judge(monkeypatch, {("F01", 1): _v("missing", abstained=True)})
    summary = grade.grade(out, model="m")
    row = _rows(out)[("F01", 1)]
    assert row["gold_missing"] is True and row["score"] is None and row["cause"] is None
    assert summary["gold_missing"] == 1 and summary["scored"] == 0 and calls == [[]]
    grade.main([str(out), "--judge-model", "m"])
    assert "정답 위치 없음 1" in capsys.readouterr().out


def _accounted(summary: dict) -> int:
    return sum(summary[k] for k in ("base", "unknown_id", "question_changed", "duplicate", "judged",
                                    "errors", "stale_date", "trace_missing", "gold_missing",
                                    "judge_incomplete", "not_judged"))


def test_단계만_채점하면_점수를_내지_않고_기록_수가_맞는다(tmp_path):
    wid = GOLD["F01"]["0"][0]["wikiId"]
    ok = _record("F01", sources=_wiki_sources(wid))
    err = _record("C07", http=500, answer=None)
    out = _write_run(tmp_path / "run", [ok, err, _record("FU02-base")], [_trace_row(ok)])
    summary = grade.grade(out, model=None, stages_only=True)
    dev = summary["splits"]["dev"]
    assert dev["score_mean"] is None and dev["wrong_rate"] is None and summary["scored"] == 0
    assert summary["errors"] == 1 and summary["not_judged"] == 1
    assert _accounted(summary) == summary["records"] == 3


def test_전체_채점에서도_기록_수가_맞는다(tmp_path, monkeypatch):
    wid = GOLD["F01"]["0"][0]["wikiId"]
    recs = [_record("F01", sources=_wiki_sources(wid)), _record("C07", http=500, answer=None),
            _record("S01", stale_date=True), _record("F02"), _record("F03"), _record("FU02-base"),
            _record("ZZ99"), _record("F04", question="예전"), _record("F03", qid="q-again")]
    traces = [_trace_row(recs[0]), _trace_row(recs[4]), _trace_row(recs[8])]
    out = _write_run(tmp_path / "run", recs, traces)
    _fake_judge(monkeypatch, {("F01", 1): _v("stated"), ("F03", 1): None})
    summary = grade.grade(out, model="m")
    assert summary["judged"] == 1 and summary["judge_incomplete"] == 1 and summary["trace_missing"] == 1
    assert _accounted(summary) == summary["records"] == 9


def test_기록이_없어도_출처만으로_권한_밖이면_원인_권한으로_남긴다(tmp_path, monkeypatch):
    dev_only = next(iter(grade.wiki_gold.snapshot()["space:dev"]))
    rec = {**_record("P01", sources=_wiki_sources(dev_only)), "asker": "ops"}
    out = _write_run(tmp_path / "run", [rec], [])
    _fake_judge(monkeypatch, {})
    summary = grade.grade(out, model="m")
    row = _rows(out)[("P01", 1)]
    assert row["trace_missing"] is True and row["score"] is None and row["cause"] == "권한"
    assert summary["trace_missing_permission"] == 1
    assert summary["splits"]["dev"]["causes"] == {"권한": 1}


def test_판정_결과가_문항과_맞지_않으면_전체를_멈추지_않고_판정_미완으로_센다(tmp_path, monkeypatch, capsys):
    rec = _record("C07")   # 사실 2개인데 판정은 1개
    out = _write_run(tmp_path / "run", [rec], [_trace_row(rec)])
    _fake_judge(monkeypatch, {("C07", 1): _v("stated")})
    assert grade.main([str(out), "--judge-model", "m"]) == 0
    printed = capsys.readouterr().out
    row = _rows(out)[("C07", 1)]
    assert row["label"] is None and row["judge_incomplete"] is True and row["malformed_verdict"] is True
    summary = json.loads((out / "graded.json").read_text())["summary"]
    assert summary["malformed_verdict"] == 1 and summary["judge_incomplete"] == 1
    assert DEV["C07"]["question"] not in printed and "사실 판정" not in printed


def test_판정기_모델_없이는_단계만_채점할_때만_돈다(tmp_path):
    with pytest.raises(SystemExit):
        grade.main([str(tmp_path)])


def test_grade_sections_는_gold_sections_다():
    assert grade.sections.__module__ == "gold"


# --- 공용 대조 함수(숫자 경보용으로 남긴다) -------------------------------------------------------

def test_code_blocks_are_not_graded():
    assert evalset.matches("팀장", "```mermaid\nA[팀장]\n```") is False
    assert evalset.matches("팀장", "팀장 승인을 받는다") is True
    assert evalset.matches("20", "```\n20\n```") is False


def test_a_space_between_a_number_and_its_korean_unit_is_the_same_value():
    """2026-12-12 qwen3.5:4b 의 「주당 7 만 원」이 7 로 읽혀 정답 70000 을 놓쳤다."""
    assert evalset.matches("70000", "온콜 수당은 주당 7 만 원입니다.")
    assert evalset.matches("100000", "약 10 만 원입니다.")
    assert not evalset.matches("70000", "7 명이 만 원씩 냈다")


def test_채점은_해시를_요약에_적고_보고서를_쓴다(tmp_path, monkeypatch):
    import hashlib
    rec = _record("F01", sources=_wiki_sources(GOLD["F01"]["0"][0]["wikiId"]))
    out = _write_run(tmp_path / "run", [rec], [_trace_row(rec)])
    hash_file = tmp_path / "HASH"
    hash_file.write_text("abc123\n", encoding="utf-8")
    monkeypatch.setattr(grade, "WIKI_HASH_PATH", hash_file)
    _fake_judge(monkeypatch, {("F01", 1): _v("stated")})
    summary = grade.grade(out, model="m")
    assert summary["wiki_hash"] == "abc123" and summary["judge_id"] == grade.judge.judge_id("m")
    assert summary["dataset_sha"] == hashlib.sha256(evalset.DATASET.read_bytes()).hexdigest()
    report = (out / "report.md").read_text(encoding="utf-8")
    assert "본 지표" in report and "기준 라벨은 Claude 가 만들었고" in report


def test_단계만_채점해도_보고서를_쓴다(tmp_path):
    rec = _record("F01")
    out = _write_run(tmp_path / "run", [rec], [_trace_row(rec)])
    grade.grade(out, model=None, stages_only=True)
    assert "점수 지표 없음" in (out / "report.md").read_text(encoding="utf-8")


# --- I1: 물은 날(askedOn)이 asOf 와 다르면 날짜 넘김 ------------------------------------------------

def _s01_run(tmp_path, **record_fields):
    rec = _record("S01", sources=[{"type": "schedule", "wikiId": None, "scheduleId": "4", "title": "t"}],
                  **record_fields)
    return _write_run(tmp_path / "run", [rec], [_trace_row(rec, read_schedules=["4"])])


def test_일정_기록을_asOf_와_다른_날_물었으면_날짜_넘김으로_뺀다(tmp_path, monkeypatch):
    """`schedules` 를 다시 돌려 asOf 가 바뀐 뒤에도, 그 전날 물은 일정 기록은 새 날짜로 채점하지 않는다."""
    out = _s01_run(tmp_path, askedOn="2026-12-17")       # CONTEXT asOf 는 2026-12-18
    calls = _fake_judge(monkeypatch, {("S01", 1): _v("stated")})
    summary = grade.grade(out, model="m")
    row = _rows(out)[("S01", 1)]
    assert row["stale_date"] is True and row["score"] is None
    assert summary["stale_date"] == 1 and summary["rerun"] == ["S01#1"]
    assert calls == [[]]


def test_일정_기록을_asOf_와_같은_날_물었으면_채점한다(tmp_path, monkeypatch):
    out = _s01_run(tmp_path, askedOn="2026-12-18")
    _fake_judge(monkeypatch, {("S01", 1): _v(*["stated"] * len(DEV["S01"]["facts"]))})
    summary = grade.grade(out, model="m")
    assert summary["stale_date"] == 0 and _rows(out)[("S01", 1)]["stale_date"] is False


def test_일정이_아닌_기록은_다른_날_물어도_채점한다(tmp_path, monkeypatch):
    out = _f01_run(tmp_path, askedOn="2026-12-17")
    _fake_judge(monkeypatch, {("F01", 1): _v("stated")})
    summary = grade.grade(out, model="m")
    assert summary["stale_date"] == 0 and _rows(out)[("F01", 1)]["score"] == 1
