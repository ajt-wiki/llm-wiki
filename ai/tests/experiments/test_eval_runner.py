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


# --- C1: 평가 일정은 제목으로 찾아 지운다(앞선 실행이 남긴 것까지) ------------------------------------

FIXTURE_TITLES = sorted({s["title"] for s in run_eval.evalset.load()["fixtures"]["schedules"]})


class _StatusResponse(_FakeResponse):
    def __init__(self, body: dict, status_code: int = 200):
        super().__init__(body)
        self.status_code = status_code

    def raise_for_status(self):
        if self.status_code >= 400:
            raise RuntimeError(f"HTTP {self.status_code}")


class _ScheduleApi:
    """일정 목록·생성·삭제를 기억하는 가짜 API. 목록은 받은 기간 인자를 남긴다."""

    def __init__(self, existing: dict[str, dict] | None = None):
        self.schedules = {k: dict(v) for k, v in (existing or {}).items()}
        self.next_id = 1000
        self.list_params: list[dict] = []
        self.deleted: list[str] = []

    def request(self, method, path, json=None, params=None, **kw):
        if method == "GET" and path == "/api/v1/schedules":
            self.list_params.append(params or {})
            return _StatusResponse({"items": [{"scheduleId": sid, **s}
                                              for sid, s in self.schedules.items()]})
        if method == "POST" and path == "/api/v1/schedules":
            self.next_id += 1
            sid = str(self.next_id)
            self.schedules[sid] = {"title": json["title"], "visibilityType": json["visibilityType"]}
            return _StatusResponse({"scheduleId": int(sid), "status": "approved"}, 201)
        if method == "DELETE" and path.startswith("/api/v1/schedules/"):
            sid = path.rsplit("/", 1)[1]
            if sid not in self.schedules:
                return _StatusResponse({}, 404)
            del self.schedules[sid]
            self.deleted.append(sid)
            return _StatusResponse({}, 204)
        return _StatusResponse({})


def _fixture_ids(api: _ScheduleApi) -> set[str]:
    return {sid for sid, s in api.schedules.items() if s["title"] in FIXTURE_TITLES}


def test_make_schedules_는_context_에_없는_평가_제목_일정도_지우고_다른_일정은_두다(monkeypatch):
    monkeypatch.setattr(run_eval, "_space_keys", lambda base_url, context: {"dev": "D3"})
    api = _ScheduleApi({
        "7": {"title": FIXTURE_TITLES[0], "visibilityType": "all"},     # context 에 있는 지난 일정
        "17": {"title": FIXTURE_TITLES[0], "visibilityType": "all"},    # 앞선 실행이 남긴 같은 제목
        "18": {"title": FIXTURE_TITLES[1], "visibilityType": "space"},  # 공간 일정도
        "50": {"title": "평가와 무관한 회의", "visibilityType": "all"},
        "51": {"title": FIXTURE_TITLES[0], "visibilityType": "personal"},  # 개인 일정은 평가가 만들지 않는다
    })
    context = {"users": {}, "schedules": {"audit": {"scheduleId": "7"}}}
    run_eval.make_schedules(api, "https://x", context, date(2026, 12, 19))
    deleted = set(api.deleted)
    assert {"7", "17", "18"} <= deleted
    assert "50" in api.schedules and "51" in api.schedules
    live = {sid for sid, s in api.schedules.items()
            if s["title"] in FIXTURE_TITLES and s["visibilityType"] != "personal"}
    assert live == {v["scheduleId"] for v in context["schedules"].values()}
    assert len(live) == len(run_eval.evalset.load()["fixtures"]["schedules"])


def test_평가_일정_목록은_실행_날_앞뒤_1년을_본다():
    api = _ScheduleApi()
    run_eval.fixture_schedules(api, date(2026, 12, 19))
    windows = {(p["startDate"], p["endDate"]) for p in api.list_params}
    assert windows == {("2025-12-19", "2026-12-19"), ("2026-12-19", "2027-12-19")}


def _live_context(api: _ScheduleApi) -> dict:
    return {"asOf": "2026-12-19", "users": {},
            "schedules": {f"k{n}": {"scheduleId": sid} for n, sid in enumerate(sorted(_fixture_ids(api)))}}


def test_일정_사전_점검은_context_와_같으면_통과한다():
    api = _ScheduleApi({"7": {"title": FIXTURE_TITLES[0], "visibilityType": "all"},
                        "50": {"title": "평가와 무관한 회의", "visibilityType": "all"}})
    run_eval.check_schedules(api, _live_context(api))


def test_일정_사전_점검은_남은_평가_일정이_있으면_멈춘다():
    api = _ScheduleApi({"7": {"title": FIXTURE_TITLES[0], "visibilityType": "all"}})
    context = _live_context(api)
    api.schedules["17"] = {"title": FIXTURE_TITLES[0], "visibilityType": "all"}
    with pytest.raises(SystemExit, match="17"):
        run_eval.check_schedules(api, context)


def test_일정_사전_점검은_context_의_일정이_없으면_멈춘다():
    api = _ScheduleApi({"7": {"title": FIXTURE_TITLES[0], "visibilityType": "all"}})
    context = _live_context(api)
    context["schedules"]["gone"] = {"scheduleId": "9"}
    with pytest.raises(SystemExit, match="9"):
        run_eval.check_schedules(api, context)


def test_chat_은_일정이_context_와_다르면_질문을_보내기_전에_멈춘다(tmp_path, monkeypatch):
    api = _ScheduleApi({"7": {"title": FIXTURE_TITLES[0], "visibilityType": "all"}})
    context = _live_context(api)
    api.schedules["17"] = {"title": FIXTURE_TITLES[0], "visibilityType": "all"}
    (tmp_path / "context.json").write_text(run_eval.json.dumps(context), encoding="utf-8")
    monkeypatch.setattr(run_eval, "_admin", lambda base_url: api)
    monkeypatch.setattr(run_eval, "current_snapshot", lambda api, wiki_dir: {})
    monkeypatch.setattr(run_eval, "check_wiki", lambda snapshot, expected: None)
    with pytest.raises(SystemExit):
        run_eval.chat("https://x", tmp_path, 1, None, "dev")
    assert not (tmp_path / "chat.jsonl").exists()


def test_chat_시도_기본값은_4회다():
    assert run_eval.parse_args(["chat", "--base-url", "https://x", "--out", "o", "--split", "dev"]).trials == 4


# --- I1: 기록마다 물은 날(KST)을 남긴다 -------------------------------------------------------------

def test_기록에는_물은_날이_남고_일정_문항만_날짜_넘김을_표시한다():
    schedule_item = {"evidence": [{"schedule": "audit.day"}]}
    plain_item = {"evidence": [{"doc": "a", "quote": "b"}]}
    assert run_eval.date_marks(schedule_item, "2026-12-19", date(2026, 12, 19)) == {"askedOn": "2026-12-19"}
    assert run_eval.date_marks(schedule_item, "2026-12-19", date(2026, 12, 20)) == {
        "askedOn": "2026-12-20", "stale_date": True}
    assert run_eval.date_marks(plain_item, "2026-12-19", date(2026, 12, 20)) == {"askedOn": "2026-12-20"}
