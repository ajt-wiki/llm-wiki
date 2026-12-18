"""답 판정기(`experiments/eval/judge.py`). `claude -p` 는 부르지 않고 `run` 에 가짜 함수를 넣는다."""
import importlib.util
import json
import subprocess
import sys
from pathlib import Path

import pytest

EVAL = Path(__file__).resolve().parents[2] / "experiments" / "eval"
sys.path.insert(0, str(EVAL))
_spec = importlib.util.spec_from_file_location("eval_judge", EVAL / "judge.py")
judge = importlib.util.module_from_spec(_spec)
sys.modules[_spec.name] = judge
_spec.loader.exec_module(judge)

# 개발용 문항만 쓴다(판정용 문항은 읽지 않는다).
ITEMS = {i["id"]: i for i in judge.evalset.load()["items"] if i["split"] == "dev"}
ITEM = ITEMS["C07"]
OK = {"facts": [{"index": 0, "verdict": "stated", "reason": "r"},
                {"index": 1, "verdict": "missing", "reason": "r"}],
      "unsupported": [], "abstained": False, "unsure": False}


def _ok(output: dict):
    return subprocess.CompletedProcess(["claude"], 0, json.dumps(
        {"type": "result", "is_error": False, "structured_output": output}), "")


def _fail():
    return subprocess.CompletedProcess(["claude"], 1, "", "boom")


def test_판정기_명령은_고정_플래그를_쓴다():
    seen = {}

    def fake(cmd, **kw):
        seen["cmd"] = cmd
        return _ok({"facts": [], "unsupported": [], "abstained": False, "unsure": False})

    judge.judge(ITEMS["U03"], "답", [], None, model="claude-haiku-5-5", run=fake)
    for flag in ["-p", "--tools", "--strict-mcp-config", "--no-session-persistence", "--json-schema"]:
        assert flag in seen["cmd"]
    cmd = seen["cmd"]
    assert cmd[cmd.index("--model") + 1] == "claude-haiku-5-5"
    assert cmd[cmd.index("--tools") + 1] == ""
    assert cmd[cmd.index("--setting-sources") + 1] == ""
    assert cmd[cmd.index("--output-format") + 1] == "json"
    assert json.loads(cmd[cmd.index("--json-schema") + 1]) == judge.JUDGE_SCHEMA
    assert cmd[cmd.index("--system-prompt") + 1] == judge.PROMPT_PATH.read_text(encoding="utf-8")


def test_입력에_설정_이름이나_출처_목록이_없다():
    text = judge.build_input(ITEM, "답", [{"title": "휴가", "body": "연차 15일"}], "2026-12-18")
    assert "qwen" not in text.lower() and "sources" not in text and "연차 15일" in text


def test_입력에_사실_번호_문장_근거와_질문_날짜가_있다():
    text = judge.build_input(ITEM, "실제로 쓴 금액을 모두 받으실 수 있습니다.", [], "2026-12-18")
    assert ITEM["question"] in text and "2026-12-18" in text
    for n, fact in enumerate(ITEM["facts"]):
        assert f"[{n}] {fact['text']}" in text
        for ev in fact["evidence"]:
            assert ITEM["evidence"][ev]["quote"] in text


def test_단계_기록의_shown_형식을_그대로_받는다():
    shown = [{"kind": "wiki", "id": "4", "title": "출장 및 경비 정산", "body": "교통비는 실비"},
             {"kind": "schedule", "id": "5", "title": "연간 정보보안 교육", "body": "장소: 온라인"}]
    text = judge.build_input(ITEM, "답", shown, "2026-12-18")
    assert "출장 및 경비 정산" in text and "교통비는 실비" in text and "장소: 온라인" in text


CONTEXT = {"asOf": "2026-12-18", "schedules": {
    "audit": {"scheduleId": "4", "date": "2026-12-18", "day": "18"},
    "training": {"scheduleId": "5", "date": "2026-12-25", "day": "25"},
    "retro": {"scheduleId": "6", "date": "2026-12-20", "day": "20"}}}


def test_일정_사실은_실행_context의_날짜로_값을_풀어_사실_번호를_잇는다():
    item = ITEMS["S02"]  # 일정 장소를 묻는 문항(사실 없음, 일정 사실 1개)
    text = judge.build_input(item, "답", [], "2026-12-18", judge.context_dates(CONTEXT))
    assert "[0]" in text and "본사 3층 대회의실" in text and "2026-12-18(금)" in text
    assert judge.fact_count(item) == 1


def test_일정_문항에_날짜가_없으면_판정하지_않고_멈춘다():
    with pytest.raises(ValueError):
        judge.build_input(ITEMS["S02"], "답", [], None, judge.context_dates(CONTEXT))
    with pytest.raises(ValueError):
        judge.build_input(ITEMS["S02"], "답", [], "2026-12-18", {})


def test_실패하면_None():
    assert judge.judge(ITEM, "답", [], None, model="m", run=lambda *a, **k: _fail()) is None


def test_is_error_이거나_스키마가_다르면_None():
    err = subprocess.CompletedProcess(["claude"], 0, json.dumps({"is_error": True}), "")
    assert judge.judge(ITEM, "답", [], None, model="m", run=lambda *a, **k: err) is None
    short = {**OK, "facts": OK["facts"][:1]}  # 사실 1번 판정이 빠짐
    assert judge.judge(ITEM, "답", [], None, model="m", run=lambda *a, **k: _ok(short)) is None
    bad = {**OK, "facts": [{**OK["facts"][0], "verdict": "maybe"}, OK["facts"][1]]}
    assert judge.judge(ITEM, "답", [], None, model="m", run=lambda *a, **k: _ok(bad)) is None
    assert judge.judge(ITEM, "답", [], None, model="m",
                       run=lambda *a, **k: subprocess.CompletedProcess([], 0, "not json", "")) is None


def test_시간_초과도_None():
    def slow(*a, **k):
        raise subprocess.TimeoutExpired("claude", 1)
    assert judge.judge(ITEM, "답", [], None, model="m", run=slow) is None


def test_성공하면_structured_output을_돌려준다():
    assert judge.judge(ITEM, "답", [], None, model="m", run=lambda *a, **k: _ok(OK)) == OK


def _records():
    return [{"id": "C07", "trial": 1, "http": 200, "answer": "실비로 정산합니다.", "shown": []},
            {"id": "C07", "trial": 2, "http": 200, "answer": "실제 쓴 만큼 받습니다.", "shown": []}]


def test_캐시에_있으면_다시_부르지_않는다(tmp_path, monkeypatch):
    calls = []

    def fake(cmd, **kw):
        calls.append(cmd)
        return _ok(OK)

    monkeypatch.setattr(judge, "_RUN", fake)
    cache = tmp_path / "judge-cache.jsonl"
    first = judge.judge_all(_records(), model="m", cache=cache, context=CONTEXT, workers=2)
    assert first == {("C07", 1): OK, ("C07", 2): OK} and len(calls) == 2
    second = judge.judge_all(_records(), model="m", cache=cache, context=CONTEXT, workers=2)
    assert second == first and len(calls) == 2


def test_답이_바뀌면_캐시를_쓰지_않는다(tmp_path, monkeypatch):
    calls = []
    monkeypatch.setattr(judge, "_RUN", lambda cmd, **kw: calls.append(cmd) or _ok(OK))
    cache = tmp_path / "judge-cache.jsonl"
    judge.judge_all(_records()[:1], model="m", cache=cache, context=CONTEXT)
    judge.judge_all([{**_records()[0], "answer": "다른 답"}], model="m", cache=cache, context=CONTEXT)
    assert len(calls) == 2


def test_판정_실패는_None으로_남고_캐시에_넣지_않아_다시_돌리면_판정한다(tmp_path, monkeypatch):
    cache = tmp_path / "judge-cache.jsonl"
    monkeypatch.setattr(judge, "_RUN", lambda cmd, **kw: _fail())
    assert judge.judge_all(_records()[:1], model="m", cache=cache, context=CONTEXT) == {("C07", 1): None}
    monkeypatch.setattr(judge, "_RUN", lambda cmd, **kw: _ok(OK))
    assert judge.judge_all(_records()[:1], model="m", cache=cache, context=CONTEXT) == {("C07", 1): OK}


def test_판정할_수_없는_기록은_부르지_않고_결과에서_뺀다(tmp_path, monkeypatch):
    calls = []
    monkeypatch.setattr(judge, "_RUN", lambda cmd, **kw: calls.append(cmd) or _ok(OK))
    records = [{"id": "C07", "trial": 1, "http": 500, "answer": None, "error": "E"},  # HTTP 오류
               {"id": "C07", "trial": 4, "http": None, "answer": None, "error": "conn"},  # 연결 오류
               {"id": "C07", "trial": 2, "answer": "a", "missing": True},         # 단계 기록 없음
               {"id": "C07", "trial": 3, "answer": "a", "shown": [], "stale_date": True},
               {"id": "FU02-base", "trial": 1, "answer": "a", "shown": []}]      # 채점하지 않는 앞 질문
    assert judge.judge_all(records, model="m", cache=tmp_path / "c.jsonl", context=CONTEXT) == {}
    assert calls == []


def test_HTTP_200의_빈_답은_보통_답으로_판정한다(tmp_path, monkeypatch):
    calls = []
    monkeypatch.setattr(judge, "_RUN", lambda cmd, **kw: calls.append(cmd) or _ok(OK))
    record = {"id": "C07", "trial": 1, "http": 200, "answer": None, "shown": [], "error": None}
    assert judge.judge_all([record], model="m", cache=tmp_path / "c.jsonl",
                           context=CONTEXT) == {("C07", 1): OK}
    assert len(calls) == 1 and calls[0][-1].endswith("# 챗봇의 답\n")


S02_OK = {"facts": [{"index": 0, "verdict": "stated", "reason": "r"}],
          "unsupported": [], "abstained": False, "unsure": False}
S02_RECORD = {"id": "S02", "trial": 1, "http": 200, "answer": "본사 3층 대회의실입니다.", "shown": []}


def test_일정_문항은_context의_날짜가_판정기_입력에_들어간다(tmp_path, monkeypatch):
    calls = []
    monkeypatch.setattr(judge, "_RUN", lambda cmd, **kw: calls.append(cmd) or _ok(S02_OK))
    assert judge.judge_all([S02_RECORD], model="m", cache=tmp_path / "c.jsonl",
                           context=CONTEXT) == {("S02", 1): S02_OK}
    assert "2026-12-18(금)" in calls[0][-1] and "(알 수 없음)" not in calls[0][-1]


def test_실행_날짜가_바뀌면_캐시를_쓰지_않는다(tmp_path, monkeypatch):
    calls = []
    monkeypatch.setattr(judge, "_RUN", lambda cmd, **kw: calls.append(cmd) or _ok(S02_OK))
    cache = tmp_path / "c.jsonl"
    judge.judge_all([S02_RECORD], model="m", cache=cache, context=CONTEXT)
    judge.judge_all([S02_RECORD], model="m", cache=cache, context=CONTEXT)
    assert len(calls) == 1
    later = {"asOf": "2026-12-19", "schedules": {
        k: {**v, "date": "2026-12-19"} for k, v in CONTEXT["schedules"].items()}}
    judge.judge_all([S02_RECORD], model="m", cache=cache, context=later)
    assert len(calls) == 2 and "2026-12-19(토)" in calls[1][-1]


def test_일정_문항인데_context에_날짜가_없으면_아무것도_부르기_전에_멈춘다(tmp_path, monkeypatch):
    calls = []
    monkeypatch.setattr(judge, "_RUN", lambda cmd, **kw: calls.append(cmd) or _ok(OK))
    records = [_records()[0], S02_RECORD]
    with pytest.raises(ValueError):
        judge.judge_all(records, model="m", cache=tmp_path / "c.jsonl", context={"asOf": "2026-12-18"})
    assert calls == []


def test_한_건이_깨져도_나머지는_판정한다(tmp_path, monkeypatch):
    def flaky(cmd, **kw):
        if "실비로 정산합니다." in cmd[-1]:
            raise RuntimeError("boom")
        return _ok(OK)

    monkeypatch.setattr(judge, "_RUN", flaky)
    got = judge.judge_all(_records(), model="m", cache=tmp_path / "c.jsonl", context=CONTEXT)
    assert got == {("C07", 1): None, ("C07", 2): OK}


def test_사실_번호가_겹치거나_칸이_더_있으면_None():
    dup = {**OK, "facts": [OK["facts"][0], {**OK["facts"][1], "index": 0}]}
    assert judge.judge(ITEM, "답", [], None, model="m", run=lambda *a, **k: _ok(dup)) is None
    extra_fact = {**OK, "facts": [{**OK["facts"][0], "note": "x"}, OK["facts"][1]]}
    assert judge.judge(ITEM, "답", [], None, model="m", run=lambda *a, **k: _ok(extra_fact)) is None
    extra_top = {**OK, "score": 1}
    assert judge.judge(ITEM, "답", [], None, model="m", run=lambda *a, **k: _ok(extra_top)) is None
    extra_claim = {**OK, "unsupported": [{"claim": "c", "reason": "r", "x": 1}]}
    assert judge.judge(ITEM, "답", [], None, model="m", run=lambda *a, **k: _ok(extra_claim)) is None


def test_판정기_지침이_바뀌면_judge_id가_바뀐다(tmp_path, monkeypatch):
    prompt = tmp_path / "judge_prompt.md"
    prompt.write_text("지침 1", encoding="utf-8")
    monkeypatch.setattr(judge, "PROMPT_PATH", prompt)
    first = judge.judge_id("claude-haiku-5-5")
    assert first.startswith("claude-haiku-5-5:") and len(first.split(":", 1)[1]) == 12
    prompt.write_text("지침 2", encoding="utf-8")
    assert judge.judge_id("claude-haiku-5-5") != first
    assert judge.judge_id("claude-sonnet-5-5").split(":", 1)[1] == judge.judge_id(
        "claude-haiku-5-5").split(":", 1)[1]


def test_개발용이_아닌_문항은_한_건_판정을_하지_않는다():
    assert judge.main(["--one", "NO-SUCH-ID", "--answer", "a", "--model", "m"]) == 2


def test_한_건_판정_context_도_실행기와_같은_sameWeek_규칙으로_날짜를_만든다():
    """R8: 실행기(`run_eval.make_schedules`)와 한 건 판정(`dev_context`)의 일정 날짜가 같아야 한다."""
    assert judge.dev_context("2026-12-19")["schedules"]["retro"]["date"] == "2026-12-20"
    assert judge.dev_context("2026-12-16")["schedules"]["retro"]["date"] == "2026-12-18"
    assert judge.dev_context("2026-12-19")["schedules"]["training"]["date"] == "2026-12-26"
