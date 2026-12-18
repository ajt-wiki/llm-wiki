"""챗봇 단계 기록 — `AI_CHAT_TRACE` 를 켜면 요청마다 JSON 로그 한 줄. 모델만 가짜다."""

from __future__ import annotations

import json
import logging

from .chat_fakes import ScriptedAnswerRuntime, draft_call, plan_call, wiki_and_schedule_backend
from .test_answer_flow import REQUEST, WIKIS, _post

BODY = "## 연차\n\n연차는 15일이다.\n\n## 출장 숙박\n\n광역시 1박 10만 원."


def _records(caplog):
    return [r for r in caplog.records if r.name == "llmwiki.chat.trace"]


def test_기록을_켜면_요청마다_단계_기록_한_줄을_남긴다(monkeypatch, caplog):
    caplog.set_level(logging.INFO)
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101")], search="연차 일수"),
                                     draft_call(wikis=["101"])])
    transport = wiki_and_schedule_backend(wikis=WIKIS, bodies={"101": BODY})
    assert _post(monkeypatch, runtime, transport=transport, material_budget=500,
                 trace=True).status_code == 200
    records = _records(caplog)
    assert len(records) == 1
    data = json.loads(records[0].getMessage().removeprefix("CHAT_TRACE "))
    assert data["questionId"] == REQUEST["questionId"]
    assert data["plan"]["pages"] == ["ALL:101"]
    assert data["read"]["wikis"] == ["101"]
    assert data["path"] == ["plan", "fetch", "answer"]
    assert "연차는 15일이다" in data["shown"][0]["body"] and "광역시 1박" not in data["shown"][0]["body"]
    assert data["draft"]["usedWikiIds"] == ["101"]
    assert data["abstained"] is False


def test_기록을_끄면_단계_기록을_남기지_않는다(monkeypatch, caplog):
    caplog.set_level(logging.INFO)
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101")]), draft_call(wikis=["101"])])
    assert _post(monkeypatch, runtime).status_code == 200
    assert _records(caplog) == []


def test_기권한_요청도_경로와_읽은_자료를_남긴다(monkeypatch, caplog):
    caplog.set_level(logging.INFO)
    runtime = ScriptedAnswerRuntime([plan_call(pages=[]),
                                     ])
    transport = wiki_and_schedule_backend(wikis=WIKIS, search_hits=[])
    assert _post(monkeypatch, runtime, transport=transport, trace=True).status_code == 200
    data = json.loads(_records(caplog)[0].getMessage().removeprefix("CHAT_TRACE "))
    assert data["abstained"] is True and data["path"][-1] == "abstain" and data["draft"] is None
    assert data["read"] == {"wikis": [], "schedules": []}
