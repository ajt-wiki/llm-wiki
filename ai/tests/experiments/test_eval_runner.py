"""평가 실행기(`experiments/eval/run_eval.py`)의 순수 함수: 위키 고정, 일정 본문, 단계 기록 모으기."""
import importlib.util
import sys
from datetime import date
from pathlib import Path

import pytest

EVAL = Path(__file__).resolve().parents[2] / "experiments" / "eval"
sys.path.insert(0, str(EVAL))
sys.path.insert(0, str(EVAL.parent / "stability"))
_spec = importlib.util.spec_from_file_location("eval_run_eval", EVAL / "run_eval.py")
run_eval = importlib.util.module_from_spec(_spec)
sys.modules[_spec.name] = run_eval
_spec.loader.exec_module(run_eval)

AUDIT_SPEC = {"key": "audit", "title": "전사 보안 점검의 날", "content": "c", "targetText": "전 임직원",
              "location": "본사", "visibility": "all", "dayOffset": 0,
              "startKst": "10:00", "endKst": "12:00"}
RETRO_SPEC = {**AUDIT_SPEC, "key": "retro", "visibility": "space:dev", "dayOffset": 2,
              "startKst": "16:00", "endKst": "17:00"}
T1 = {"questionId": "q1", "path": ["plan"]}
T2 = {"questionId": "q2", "path": ["plan", "search"]}


def test_스냅숏_해시는_키_순서와_무관하다():
    assert run_eval.snapshot_hash({"a": 1, "b": {"x": 2}}) == run_eval.snapshot_hash(
        {"b": {"x": 2}, "a": 1})


def test_전사_일정_본문():
    body = run_eval.schedule_body(AUDIT_SPEC, date(2026, 12, 18), {})
    assert body["visibilityType"] == "all" and body["scopeKeys"] == []
    assert body["startAt"] == "2026-12-18T01:00:00Z"
    assert body["endAt"] == "2026-12-18T03:00:00Z"


def test_공간_일정은_그_사원의_공간으로_날짜는_오프셋만큼():
    body = run_eval.schedule_body(RETRO_SPEC, date(2026, 12, 18), {"dev": "S0123456789ab"})
    assert body["visibilityType"] == "space" and body["scopeKeys"] == ["S0123456789ab"]
    assert body["startAt"] == "2026-12-20T07:00:00Z"


def test_기록_줄만_골라_questionId로_모은다():
    lines = ["INFO llmwiki.chat: 고르기 — ...",
             'INFO llmwiki.chat.trace: CHAT_TRACE {"questionId": "q1", "path": ["plan"]}',
             'INFO llmwiki.chat.trace: CHAT_TRACE {"questionId": "q2", "path": ["plan","search"]}']
    assert set(run_eval.parse_traces(lines)) == {"q1", "q2"}


def test_깨진_기록_줄은_건너뛴다():
    lines = ['INFO x: CHAT_TRACE {"questionId": "q1", "path": ["pl',
             'INFO x: CHAT_TRACE {"questionId": "q2", "path": []}',
             'INFO x: CHAT_TRACE [1, 2]']
    assert set(run_eval.parse_traces(lines)) == {"q2"}


def test_후속_문항은_자기_questionId로_기록을_찾는다():
    records = [{"id": "FU02-base", "questionId": "q1"}, {"id": "FU02", "questionId": "q2"},
               {"id": "X", "questionId": "q9"}]
    out = run_eval.attach_traces(records, {"q1": T1, "q2": T2})
    assert out[1]["path"] == T2["path"]
    assert out[2] == {"id": "X", "questionId": "q9", "missing": True}


def test_위키_해시가_다르면_멈춘다():
    with pytest.raises(SystemExit):
        run_eval.check_wiki({"ALL": {"1": {"content": "바뀜"}}}, expected_hash="0" * 64)


def test_위키_해시가_같으면_통과한다():
    snapshot = {"ALL": {"1": {"title": "t", "content": "c"}}}
    run_eval.check_wiki(snapshot, run_eval.snapshot_hash(snapshot))


def test_오류_응답은_기록이_없어도_예상된_누락():
    records = [{"id": "A", "trial": 1, "questionId": None, "http": 500},
               {"id": "B", "trial": 1, "questionId": "qB", "http": 200}]
    rows = run_eval.trace_rows(records, {})
    assert rows[0]["missing"] and rows[0]["expected"]
    assert rows[1]["missing"] and "expected" not in rows[1]


def test_일정_근거_문항만_날짜가_바뀐_기록을_표시한다():
    assert run_eval.is_schedule_item({"evidence": [{"schedule": "audit.day"}]})
    assert run_eval.is_schedule_item({"forbidden_schedule": "retro", "evidence": []})
    assert not run_eval.is_schedule_item({"evidence": [{"doc": "a", "quote": "b"}]})
