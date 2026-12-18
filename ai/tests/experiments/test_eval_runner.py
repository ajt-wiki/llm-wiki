"""평가 실행기(`experiments/eval/run_eval.py`)의 순수 함수: 위키 고정, 일정 본문, 단계 기록 모으기."""
import importlib.util
import subprocess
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
    assert run_eval.is_schedule_item({"forbidden": {"scopes": [], "schedules": ["retro"]},
                                      "evidence": []})
    assert run_eval.is_schedule_item({"schedule_facts": [{"schedule": "audit", "field": "day"}],
                                      "evidence": []})
    assert not run_eval.is_schedule_item({"forbidden": {"scopes": ["space:dev"], "schedules": []},
                                          "evidence": [{"doc": "a", "quote": "b"}]})
    assert not run_eval.is_schedule_item({"evidence": [{"doc": "a", "quote": "b"}]})


def test_문항은_자기_split_으로_고른다():
    items = [{"id": "A", "split": "dev"}, {"id": "B", "split": "test"}, {"id": "C", "split": "dev"}]
    assert [i["id"] for i in run_eval.choose_items(items, None, "dev")] == ["A", "C"]
    assert [i["id"] for i in run_eval.choose_items(items, None, "test")] == ["B"]
    assert [i["id"] for i in run_eval.choose_items(items, {"A", "B"}, "all")] == ["A", "B"]


def test_docker_logs_가_실패하면_조용히_넘어가지_않고_멈춘다(monkeypatch):
    """컨테이너 이름이 틀리면 모든 기록이 「유실」로 보인다 — 원인을 바로 보여 주고 멈춘다."""
    def fake_run(cmd, **kwargs):
        return subprocess.CompletedProcess(cmd, 1, stdout="", stderr="Error: No such container: x")

    monkeypatch.setattr(run_eval.subprocess, "run", fake_run)
    with pytest.raises(SystemExit, match="No such container"):
        run_eval.docker_log_lines("x", "2026-12-18T00:00:00Z")


def test_docker_logs_는_stdout과_stderr를_함께_읽는다(monkeypatch):
    def fake_run(cmd, **kwargs):
        return subprocess.CompletedProcess(cmd, 0, stdout="a\n", stderr="b\n")

    monkeypatch.setattr(run_eval.subprocess, "run", fake_run)
    assert [l for l in run_eval.docker_log_lines("ai", "t") if l] == ["a", "b"]


def test_판정용_문항의_진행_줄에는_답이_없다():
    """칸막이: 챗봇을 고치는 쪽은 판정용 답을 읽지 않는다 — 콘솔·run.log 에도 찍지 않는다."""
    record = {"id": "T07", "trial": 2, "http": 200, "seconds": 3.4,
              "answer": "온콜 수당은 주당 70,000원입니다", "error": None}
    line = run_eval.progress_line({"id": "T07", "split": "test"}, record)
    assert "T07#2" in line and "3.4s" in line and "ok" in line
    assert "70,000" not in line and "온콜" not in line
    failed = {**record, "http": 500, "answer": None, "error": "판정용 오류 내용"}
    assert "오류 내용" not in run_eval.progress_line({"id": "T07", "split": "test"}, failed)


def test_개발용_문항의_진행_줄에는_답_앞부분이_있다():
    record = {"id": "F01", "trial": 1, "http": 200, "seconds": 1.0, "answer": "9시 출근", "error": None}
    assert "9시 출근" in run_eval.progress_line({"id": "F01", "split": "dev"}, record)


def test_chat_은_split_을_꼭_적어야_한다():
    base = ["chat", "--base-url", "https://x", "--out", "o"]
    with pytest.raises(SystemExit):
        run_eval.parse_args(base)
    assert run_eval.parse_args([*base, "--split", "dev"]).split == "dev"
    assert run_eval.parse_args(["schedules", "--base-url", "https://x", "--out", "o"]).split is None


SAME_WEEK_RETRO = {**RETRO_SPEC, "sameWeek": True}


def test_sameWeek_일정은_실행_날의_ISO_주_일요일을_넘지_않는다():
    """R8: S05 「이번 주 우리 팀 일정」 — 회고(dayOffset 2)가 토·일 실행이면 다음 주로 넘어간다."""
    wed, fri, sat, sun = date(2026, 12, 16), date(2026, 12, 18), date(2026, 12, 19), date(2026, 12, 20)
    assert run_eval.evalset.schedule_date(SAME_WEEK_RETRO, wed) == date(2026, 12, 18)
    assert run_eval.evalset.schedule_date(SAME_WEEK_RETRO, fri) == date(2026, 12, 20)
    assert run_eval.evalset.schedule_date(SAME_WEEK_RETRO, sat) == date(2026, 12, 20)
    assert run_eval.evalset.schedule_date(SAME_WEEK_RETRO, sun) == date(2026, 12, 20)
    assert run_eval.evalset.schedule_date(RETRO_SPEC, sat) == date(2026, 12, 21)   # 옵션이 없으면 그대로


def test_sameWeek_일정_본문의_날짜도_같은_주로_묶인다():
    body = run_eval.schedule_body(SAME_WEEK_RETRO, date(2026, 12, 19), {"dev": "D3"})
    assert body["startAt"] == "2026-12-20T07:00:00Z"


def test_회고_일정은_같은_주로_묶는다():
    retro = next(s for s in run_eval.evalset.load()["fixtures"]["schedules"] if s["key"] == "retro")
    assert retro["sameWeek"] is True


class _FakeResponse:
    def __init__(self, body: dict):
        self._body = body

    def raise_for_status(self):
        return None

    def json(self):
        return self._body


class _FakeApi:
    def __init__(self):
        self.created = []

    def request(self, method, path, json=None, **kw):
        if method == "POST" and path == "/api/v1/schedules":
            self.created.append(json)
            return _FakeResponse({"scheduleId": 100 + len(self.created), "status": "approved"})
        return _FakeResponse({})


def test_make_schedules_는_sameWeek_날짜를_context_에_적는다(monkeypatch):
    monkeypatch.setattr(run_eval, "_space_keys", lambda base_url, context: {"dev": "D3"})
    context = {"users": {}, "schedules": {}}
    run_eval.make_schedules(_FakeApi(), "https://x", context, date(2026, 12, 19))
    assert context["asOf"] == "2026-12-19"
    assert context["schedules"]["retro"]["date"] == "2026-12-20"
    assert context["schedules"]["retro"]["day"] == "20"
    assert context["schedules"]["training"]["date"] == "2026-12-26"
