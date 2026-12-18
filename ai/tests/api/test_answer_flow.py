"""챗봇 워크플로의 길마다 하나씩 — HTTP 표면에서 본다. **모델만 가짜다** (0원).

그래프(`answer_flow`)·조회 HTTP(가짜 백엔드)·장부·응답 조립은 진짜로 돈다. 길은 설계 문서
(`docs/superpowers/specs/2026-12-10-chat-workflow-design.md`)의 그림과 같다.
"""

from __future__ import annotations

from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

import anthropic
import httpx
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage

from wiki_api import answer as answer_module
from wiki_api.answer_guide import ABSTAIN_ANSWER
from wiki_api.app import create_app

from .chat_fakes import (
    BrokenChatModel,
    ModelRuntime,
    ScriptedAnswerRuntime,
    SlowChatModel,
    draft_call,
    plan_call,
    use_fake_backend,
    wiki_and_schedule_backend,
)

API_KEY = "secret-key"
PATH = "/internal/v1/answers"

REQUEST = {
    "questionId": "500",
    "conversationId": "chat-123",
    "question": "연차 며칠까지 쓸 수 있어?",
    "conversationMessages": [],
    "wikiIndexes": [
        {"scopeKey": "ALL", "indexMarkdown": "- [휴가 규정](pages/101.md)\n- [출장](pages/102.md)",
         "wikiCapability": "cap-all"}
    ],
}

WIKIS = {"101": "휴가 규정", "102": "출장", "103": "복리후생"}
# 모델이 날짜를 직접 적는(custom) 길은 질문에 날짜가 있을 때만 그 날짜를 쓴다.
AUGUST = {**REQUEST, "question": "8월 휴가 일정 알려줘"}


def _post(monkeypatch, runtime, *, transport=None, body=None, answer_timeout=None,
          material_budget=None, trace=None):
    use_fake_backend(monkeypatch, transport or wiki_and_schedule_backend(wikis=WIKIS))
    app = create_app(api_key=API_KEY, backend_base_url="http://backend")
    app.state.runtime = runtime
    if answer_timeout is not None:
        app.state.answer_timeout_seconds = answer_timeout
    if material_budget is not None:
        app.state.chat_material_budget_chars = material_budget
    if trace is not None:
        app.state.chat_trace = trace
    client = TestClient(app, raise_server_exceptions=False)
    return client.post(PATH, json=body or REQUEST, headers={"X-Internal-API-Key": API_KEY})


def _searches(seen):
    return [p for p, _ in seen if p.endswith("/wiki-search")]


def _opened(seen):
    return [p.split("/wikis/")[1].split("/")[0] for p, _ in seen if p.endswith("/content")]


# ---- 모델 티어와 동시 조회 (2026-12-11 지연 개선) ------------------------------

class TierRecordingRuntime(ScriptedAnswerRuntime):
    def __init__(self, script):
        super().__init__(script)
        self.tiers = []

    def answer_model(self, *, timeout: float, tier: str = "quality"):
        self.tiers.append(tier)
        return self.model


def test_고르기는_빠른_모델_답은_품질_모델을_받는다(monkeypatch):
    runtime = TierRecordingRuntime([plan_call(pages=[("ALL", "101")]), draft_call(wikis=["101"])])
    assert _post(monkeypatch, runtime).status_code == 200
    assert runtime.tiers == ["fast", "quality"]


def test_고른_페이지는_동시에_읽고_순서는_고른_순서다(monkeypatch):
    """페이지 4장을 차례로 읽으면 조회 시간이 4배다. 동시에 읽어도 자료 순서는 고른 순서다."""
    import threading
    import time

    inner = wiki_and_schedule_backend(wikis=WIKIS)
    active, peak, lock = [0], [0], threading.Lock()

    def slow(request):
        if request.url.path.endswith("/content"):
            with lock:
                active[0] += 1
                peak[0] = max(peak[0], active[0])
            time.sleep(0.2)
            with lock:
                active[0] -= 1
        return inner.handle_request(request)

    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101"), ("ALL", "102")]),
                                     draft_call(wikis=["101", "102"])])
    response = _post(monkeypatch, runtime, transport=httpx.MockTransport(slow))
    assert response.status_code == 200
    assert peak[0] == 2
    shown = runtime.model.seen[1][-1].content
    assert shown.index("위키 번호 101") < shown.index("위키 번호 102")


def test_자료_상한을_주면_답_단계에는_질문과_겹치는_절만_간다(monkeypatch):
    body = "## 연차\n\n연차는 15일이다.\n\n## 출장 숙박\n\n광역시 1박 10만 원.\n\n[^1]: a.md — \"x\""
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101")], search="연차 일수"),
                                     draft_call(wikis=["101"])])
    transport = wiki_and_schedule_backend(wikis=WIKIS, bodies={"101": body})
    assert _post(monkeypatch, runtime, transport=transport, material_budget=500).status_code == 200
    shown = runtime.model.seen[1][-1].content
    assert "연차는 15일이다" in shown and "광역시 1박" not in shown and "[^1]:" not in shown


def test_자료_상한이_없으면_페이지를_통째로_넣는다(monkeypatch):
    body = "## 연차\n\n연차는 15일이다.\n\n## 출장 숙박\n\n광역시 1박 10만 원."
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101")]), draft_call(wikis=["101"])])
    transport = wiki_and_schedule_backend(wikis=WIKIS, bodies={"101": body})
    assert _post(monkeypatch, runtime, transport=transport).status_code == 200
    assert "광역시 1박" in runtime.model.seen[1][-1].content


# ---- 기본 길: 고르고 → 읽고 → 답한다 ---------------------------------------

def test_목차로_고른_페이지를_읽고_답하면_모델은_두_번이다(monkeypatch):
    seen = []
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101")]),
                                     draft_call(wikis=["101"])])
    response = _post(monkeypatch, runtime,
                     transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen))
    assert response.status_code == 200
    body = response.json()
    assert body["answer"] == "연차는 15일입니다."
    assert body["sources"] == [{"type": "wiki", "wikiId": "101", "title": "휴가 규정"}]
    assert body["questionType"] == "wiki"
    assert runtime.calls == 2
    assert _opened(seen) == ["101"]
    assert _searches(seen) == []


def test_plan_에는_목차가_실리고_answer_에는_목차_대신_읽은_자료가_실린다(monkeypatch):
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101")]),
                                     draft_call(wikis=["101"])])
    _post(monkeypatch, runtime)
    plan_messages, answer_messages = runtime.model.seen
    assert "pages/101.md" in plan_messages[0].content
    assert plan_messages[1].content == REQUEST["question"]
    assert "pages/101.md" not in answer_messages[0].content
    assert "위키 번호 101 — 휴가 규정" in answer_messages[1].content
    assert "연차는 15일이다." in answer_messages[1].content


def test_목차에_없는_번호는_열지_않는다(monkeypatch):
    """모델이 번호를 지어내도 목차에 없는 것은 열지 않는다. 고른 것이 없으니 검색으로 간다."""
    seen = []
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "103")]),
                                     draft_call(wikis=["101"])])
    response = _post(monkeypatch, runtime,
                     transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen,
                                                         search_hits=["101"]))
    assert response.status_code == 200
    assert "103" not in _opened(seen)
    assert len(_searches(seen)) == 1


# ---- 목차 링크가 페이지 경로일 때 (S15P11B106-280) ----------------------------
#
# Spring 은 목차 링크를 `wiki_path` 로 그린다(`pages/eddb3cec8f14.md`). 고르기는 wikiId 번호로
# 하므로 서버가 페이지 목록으로 링크를 `pages/{wikiId}.md` 로 바꿔 싣는다.

HEX_REQUEST = {**REQUEST, "wikiIndexes": [
    {"scopeKey": "ALL",
     "indexMarkdown": ("# 목차\n\n- [휴가 규정](pages/eddb3cec8f14.md) — 연차 기준\n"
                       "- [출장](pages/2f8c41d7ab90.md)\n- [사라진 페이지](pages/0badc0ffee00.md)"),
     "wikiCapability": "cap-all"}]}
HEX_KEYS = {"101": "eddb3cec8f14", "102": "2f8c41d7ab90", "103": "a67336b0c716"}


def test_경로로_된_목차_링크는_wikiId_번호로_바꿔_싣고_그_번호로_연다(monkeypatch):
    seen = []
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101")]),
                                     draft_call(wikis=["101"])])
    response = _post(monkeypatch, runtime, body=HEX_REQUEST,
                     transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen,
                                                         page_keys=HEX_KEYS))
    assert response.status_code == 200
    assert response.json()["sources"] == [{"type": "wiki", "wikiId": "101", "title": "휴가 규정"}]
    plan_system = runtime.model.seen[0][0].content
    assert "[휴가 규정](pages/101.md) — 연차 기준" in plan_system
    assert "[출장](pages/102.md)" in plan_system
    assert "eddb3cec8f14" not in plan_system
    assert _opened(seen) == ["101"]
    # 페이지 목록은 범위의 허가값으로 부른다.
    assert [p for p, params in seen if p.endswith("/wiki-pages")] == ["/internal/v1/wiki-pages"]


def test_wikiId_를_모르는_경로_링크는_제목만_남는다(monkeypatch):
    """경로 조각이 모델 앞에 남으면 그것을 wikiId 자리에 넣는다(2026-08-09 실측) — 제목만 둔다."""
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101")]),
                                     draft_call(wikis=["101"])])
    _post(monkeypatch, runtime, body=HEX_REQUEST,
          transport=wiki_and_schedule_backend(wikis=WIKIS, page_keys=HEX_KEYS))
    plan_system = runtime.model.seen[0][0].content
    assert "- 사라진 페이지" in plan_system
    assert "0badc0ffee00" not in plan_system


def test_고르기_스키마는_바꾼_번호만_허용한다():
    from wiki_api.answer_guide import plan_schema
    from wiki_api.answer_tools import index_wiki_ids, rewrite_index_links

    index = rewrite_index_links(HEX_REQUEST["wikiIndexes"][0]["indexMarkdown"],
                                {f"pages/{key}.md": wiki_id for wiki_id, key in HEX_KEYS.items()})
    ids = index_wiki_ids([{"scopeKey": "ALL", "indexMarkdown": index}])
    assert ids == {"ALL": {"101", "102"}}
    schema = plan_schema(ids).model_json_schema()
    assert '"enum": ["101", "102"]' in __import__("json").dumps(schema, ensure_ascii=False)


def test_페이지_목록을_못_받으면_숫자_링크는_그대로_두고_경로_링크는_제목만_남긴다():
    from wiki_api.answer_tools import rewrite_index_links

    index = "- [휴가 규정](pages/101.md) — 연차\n- [출장](pages/2f8c41d7ab90.md)"
    assert rewrite_index_links(index, {}) == "- [휴가 규정](pages/101.md) — 연차\n- 출장"


def test_페이지_목록이_실패해도_답한다(monkeypatch):
    """목록 실패는 요청 실패가 아니다 — 고를 번호가 없으니 검색으로 간다."""
    seen = []

    def handler(request):
        if request.url.path.endswith("/wiki-pages"):
            return httpx.Response(500, json={"message": "고장"})
        return inner.handle_request(request)

    inner = wiki_and_schedule_backend(wikis=WIKIS, seen=seen, search_hits=["101"])
    runtime = ScriptedAnswerRuntime([plan_call(pages=[]), draft_call(wikis=["101"])])
    response = _post(monkeypatch, runtime, body=HEX_REQUEST,
                     transport=httpx.MockTransport(handler))
    assert response.status_code == 200
    assert response.json()["sources"] == [{"type": "wiki", "wikiId": "101", "title": "휴가 규정"}]
    assert len(_searches(seen)) == 1


# ---- 충분성 판정에 따른 갈림 -------------------------------------------------

def test_부족하면_검색을_한_번_하고_다시_답한다(monkeypatch):
    seen = []
    runtime = ScriptedAnswerRuntime([
        plan_call(pages=[("ALL", "101")]),
        draft_call("반만 압니다.", coverage="partial", wikis=["101"], search="출장 숙박"),
        draft_call("출장 숙박은 10만원이에요.", wikis=["102"]),
    ])
    response = _post(monkeypatch, runtime,
                     transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen,
                                                         search_hits=["101", "102"]))
    body = response.json()
    assert response.status_code == 200
    assert body["answer"] == "출장 숙박은 10만원이에요."
    assert [s["wikiId"] for s in body["sources"]] == ["102"]
    assert runtime.calls == 3
    searches = [params for p, params in seen if p.endswith("/wiki-search")]
    assert [params["query"] for params in searches] == ["출장 숙박"]
    # 이미 읽은 101 은 다시 열지 않는다.
    assert _opened(seen) == ["101", "102"]


def test_검색은_한_번뿐이고_모델은_세_번을_넘지_않는다(monkeypatch):
    """검색 뒤에도 partial 이면 그 답을 그대로 낸다 — 다시 찾으러 가지 않는다."""
    seen = []
    runtime = ScriptedAnswerRuntime([
        plan_call(pages=[("ALL", "101")]),
        draft_call("일부만", coverage="partial", wikis=["101"], search="출장"),
        draft_call("연차는 15일이고 나머지는 위키에서 찾지 못했어요.", coverage="partial",
                   wikis=["101"], search="또 찾기"),
    ])
    response = _post(monkeypatch, runtime,
                     transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen))
    assert response.status_code == 200
    assert response.json()["answer"].startswith("연차는 15일이고")
    assert runtime.calls == 3
    assert len(_searches(seen)) == 1


def test_검색_뒤에도_없으면_정해진_못_찾음_답이고_출처가_빈다(monkeypatch):
    runtime = ScriptedAnswerRuntime([
        plan_call(pages=[("ALL", "101")], kind="wiki"),
        draft_call("없어요", coverage="none", search="재택 근무"),
        draft_call("재택은 주 2회예요", coverage="none", wikis=["102"]),
    ])
    response = _post(monkeypatch, runtime)
    body = response.json()
    assert response.status_code == 200
    assert body == {"answer": ABSTAIN_ANSWER, "sources": [], "questionType": "wiki"}


def test_검색해도_새_페이지가_없으면_모델을_더_부르지_않고_못_찾음이다(monkeypatch):
    runtime = ScriptedAnswerRuntime([
        plan_call(pages=[("ALL", "101")]),
        draft_call("없어요", coverage="none", search="재택"),
    ])
    response = _post(monkeypatch, runtime,
                     transport=wiki_and_schedule_backend(wikis=WIKIS, search_hits=["101"]))
    assert response.json()["answer"] == ABSTAIN_ANSWER
    assert runtime.calls == 2


def test_고를_것이_없으면_바로_검색하고_plan_의_검색어를_쓴다(monkeypatch):
    seen = []
    runtime = ScriptedAnswerRuntime([plan_call(search="복리후생 포인트"),
                                     draft_call("포인트는 연 100만원", wikis=["103"])])
    response = _post(monkeypatch, runtime,
                     transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen,
                                                         search_hits=["103"]))
    assert response.status_code == 200
    assert [params["query"] for p, params in seen if p.endswith("/wiki-search")] \
        == ["복리후생 포인트"]
    assert response.json()["sources"][0]["wikiId"] == "103"
    assert runtime.calls == 2


def test_고를_것도_검색_결과도_없으면_모델은_한_번이다(monkeypatch):
    runtime = ScriptedAnswerRuntime([plan_call(search="없는 말")])
    response = _post(monkeypatch, runtime,
                     transport=wiki_and_schedule_backend(wikis=WIKIS, search_hits=[]))
    assert response.status_code == 200
    assert response.json()["answer"] == ABSTAIN_ANSWER
    assert runtime.calls == 1


# ---- 일정 ------------------------------------------------------------------

def test_일정_기간을_고르면_목록과_내용을_읽고_시각은_KST_로_싣는다(monkeypatch):
    seen = []
    runtime = ScriptedAnswerRuntime([
        plan_call(schedules={"start": "2026-08-01", "end": "2026-08-31", "keyword": ""},
                  kind="schedule"),
        draft_call("8월 3일 10시예요", schedules=["31"], kind="schedule"),
    ])
    response = _post(monkeypatch, runtime,
                     transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen),
          body=AUGUST)
    body = response.json()
    assert body["sources"] == [{"type": "schedule", "scheduleId": "31", "title": "8월 휴가 일정"}]
    assert body["questionType"] == "schedule"
    listing = [params for p, params in seen if p.endswith("/schedules")][0]
    assert (listing["from"], listing["to"], listing["questionId"]) == ("2026-08-01", "2026-08-31", "500")
    assert "keyword" not in listing
    shown = runtime.model.seen[1][1].content
    assert "2026-08-03 10:00 (KST)" in shown
    assert "본사" in shown and "개발부 휴가" in shown


# ---- 작은 모델이 낸 값 (2026-12-12 qwen3.5:4b 진단) --------------------------

def test_번호가_목차에_있는데_범위를_잘못_적으면_그_번호의_범위로_연다(monkeypatch):
    seen = []
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("", "101"), ("D9", "102")]),
                                     draft_call(wikis=["101"])])
    response = _post(monkeypatch, runtime,
                     transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen))
    assert response.status_code == 200
    assert _opened(seen) == ["101", "102"]
    assert {params["scopeKey"] for p, params in seen if p.endswith("/content")} == {"ALL"}


def test_날짜가_아닌_기간은_기본_기간으로_읽는다(monkeypatch):
    seen = []
    runtime = ScriptedAnswerRuntime([
        plan_call(schedules={"start": "2026-12-32", "end": "After Dec 12", "keyword": ""},
                  kind="schedule"),
        draft_call("8월 3일 10시예요", schedules=["31"], kind="schedule"),
    ])
    response = _post(monkeypatch, runtime,
                     transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen))
    assert response.status_code == 200
    today = datetime.now(ZoneInfo("Asia/Seoul")).date()
    listing = [params for p, params in seen if p.endswith("/schedules")][0]
    assert (listing["from"], listing["to"]) == (str(today - timedelta(days=30)),
                                                str(today + timedelta(days=90)))


def test_기간_종류를_고르면_날짜는_코드가_계산한다(monkeypatch):
    seen = []
    runtime = ScriptedAnswerRuntime([
        plan_call(schedules={"period": "next_week", "start": "", "end": "", "keyword": ""},
                  kind="schedule"),
        draft_call("8월 3일 10시예요", schedules=["31"], kind="schedule"),
    ])
    _post(monkeypatch, runtime, transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen))
    today = datetime.now(ZoneInfo("Asia/Seoul")).date()
    monday = today - timedelta(days=today.weekday()) + timedelta(weeks=1)
    listing = [params for p, params in seen if p.endswith("/schedules")][0]
    assert (listing["from"], listing["to"]) == (str(monday), str(monday + timedelta(days=6)))


def test_위키를_물었으면_기간을_적었어도_일정을_읽지_않는다(monkeypatch):
    seen = []
    runtime = ScriptedAnswerRuntime([
        plan_call(pages=[("ALL", "101")], kind="wiki",
                  schedules={"period": "today", "start": "", "end": "", "keyword": ""}),
        draft_call(wikis=["101"]),
    ])
    response = _post(monkeypatch, runtime,
                     transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen))
    assert response.status_code == 200
    assert not [p for p, _ in seen if p.endswith("/schedules")]


def test_거꾸로_적은_기간은_뒤집어_읽는다(monkeypatch):
    seen = []
    runtime = ScriptedAnswerRuntime([
        plan_call(schedules={"start": "2026-08-31", "end": "2026-08-01", "keyword": ""},
                  kind="schedule"),
        draft_call("8월 3일 10시예요", schedules=["31"], kind="schedule"),
    ])
    _post(monkeypatch, runtime, transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen),
          body=AUGUST)
    listing = [params for p, params in seen if p.endswith("/schedules")][0]
    assert (listing["from"], listing["to"]) == ("2026-08-01", "2026-08-31")


def test_한글이_없는_검색어는_질문으로_찾는다(monkeypatch):
    seen = []
    runtime = ScriptedAnswerRuntime([plan_call(search="annual leave days"),
                                     draft_call("연차는 15일", wikis=["101"])])
    _post(monkeypatch, runtime,
          transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen, search_hits=["101"]))
    assert [params["query"] for p, params in seen if p.endswith("/wiki-search")] \
        == [REQUEST["question"]]


def test_한글이_섞인_검색어는_그대로_쓴다(monkeypatch):
    seen = []
    runtime = ScriptedAnswerRuntime([plan_call(search="VPN 접속"),
                                     draft_call("VPN 은 이렇게", wikis=["101"])])
    _post(monkeypatch, runtime,
          transport=wiki_and_schedule_backend(wikis=WIKIS, seen=seen, search_hits=["101"]))
    assert [params["query"] for p, params in seen if p.endswith("/wiki-search")] == ["VPN 접속"]


# ---- 출처 ------------------------------------------------------------------

def test_보여_주지_않은_자료를_신고하면_출처에서_빠진다(monkeypatch):
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101")]),
                                     draft_call(wikis=["101", "999"], schedules=["31"])])
    body = _post(monkeypatch, runtime).json()
    assert body["sources"] == [{"type": "wiki", "wikiId": "101", "title": "휴가 규정"}]


def test_답했는데_신고가_비면_보여_준_자료_전부가_출처다(monkeypatch):
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101"), ("ALL", "102")]),
                                     draft_call(wikis=[])])
    body = _post(monkeypatch, runtime).json()
    assert [s["wikiId"] for s in body["sources"]] == ["101", "102"]


def test_한_페이지를_못_열어도_나머지로_답한다(monkeypatch):
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101"), ("ALL", "102")]),
                                     draft_call(wikis=["102"])])
    response = _post(monkeypatch, runtime,
                     transport=wiki_and_schedule_backend(wikis={"102": "출장"}))
    assert response.status_code == 200
    assert response.json()["sources"] == [{"type": "wiki", "wikiId": "102", "title": "출장"}]


# ---- 실패 ------------------------------------------------------------------

def test_빈_답은_실패다(monkeypatch):
    runtime = ScriptedAnswerRuntime([plan_call(pages=[("ALL", "101")]),
                                     draft_call("  ", wikis=["101"])])
    response = _post(monkeypatch, runtime)
    assert response.status_code == 500
    assert response.json()["code"] == answer_module.EMPTY_ANSWER_CODE


def test_모델_고장은_모델_이름으로_나온다(monkeypatch):
    model = BrokenChatModel(messages=iter([]), errors=[RuntimeError("게이트웨이 거부")])
    response = _post(monkeypatch, ModelRuntime(model))
    assert response.status_code == 500
    assert response.json()["code"] == "MODEL_CALL_FAILED"


def test_일시_오류는_그_단계만_한_번_다시_한다(monkeypatch):
    transient = anthropic.APIConnectionError(request=httpx.Request("POST", "http://gms"))
    model = BrokenChatModel(messages=iter([plan_call(pages=[("ALL", "101")]),
                                           draft_call(wikis=["101"])]),
                            errors=[transient])
    response = _post(monkeypatch, ModelRuntime(model))
    assert response.status_code == 200
    assert len(model.seen) == 3        # 실패한 plan 1 + 다시 한 plan 1 + answer 1


def test_일시_오류가_두_번이면_실패다(monkeypatch):
    def transient():
        return anthropic.APIConnectionError(request=httpx.Request("POST", "http://gms"))
    model = BrokenChatModel(messages=iter([plan_call()]), errors=[transient(), transient()])
    response = _post(monkeypatch, ModelRuntime(model))
    assert response.status_code == 500
    assert response.json()["code"] == "MODEL_CALL_FAILED"


def test_시간_상한을_넘으면_자기_이름으로_나온다(monkeypatch):
    """상한은 설정(`AI_ANSWER_TIMEOUT_SECONDS` → `app.state.answer_timeout_seconds`)에서 온다."""
    model = SlowChatModel(messages=iter([plan_call(pages=[("ALL", "101")])]), delay=1.0)
    response = _post(monkeypatch, ModelRuntime(model), answer_timeout=0.2)
    assert response.status_code == 500
    assert response.json()["code"] == answer_module.TIMEOUT_CODE


def test_챗봇_모델을_못_내주는_런타임은_500_이다(monkeypatch):
    class NoModel:
        name = "cli"
    response = _post(monkeypatch, NoModel())
    assert response.status_code == 500


def test_구조화_응답이_아닌_대사는_모델_실패다(monkeypatch):
    runtime = ScriptedAnswerRuntime([AIMessage(content="그냥 글")])
    response = _post(monkeypatch, runtime)
    assert response.status_code == 500
    assert response.json()["code"] == "MODEL_CALL_FAILED"
