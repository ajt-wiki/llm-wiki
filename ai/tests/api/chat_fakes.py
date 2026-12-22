"""챗봇 엔드포인트 테스트용 가짜 — 대사를 정한 모델과 가짜 백엔드.

**모델만 가짜다.** 워크플로 그래프·조회 HTTP·장부·응답 조립은 진짜로 돈다.
"""

from __future__ import annotations

import time

import httpx
from langchain_core.messages import AIMessage
from pydantic import Field

from ..fake_models import ScriptedChatModel


def plan_call(*, pages=(), schedules=None, search="연차", kind="wiki") -> AIMessage:
    """plan 단계의 대사. `pages` 는 `(scopeKey, wikiId)` 목록이다."""
    args = {"questionType": kind, "searchQuery": search,
            "pages": [{"scopeKey": s, "wikiId": w} for s, w in pages],
            "schedules": schedules}
    return _tool_call("AnswerPlan", args)


def draft_call(answer="연차는 15일입니다.", *, coverage="full", wikis=(), schedules=(),
               kind="wiki", search="") -> AIMessage:
    """answer 단계의 대사."""
    args = {"answer": answer, "coverage": coverage, "usedWikiIds": list(wikis),
            "usedScheduleIds": list(schedules), "questionType": kind, "searchQuery": search}
    return _tool_call("AnswerDraft", args)


def _tool_call(name: str, args: dict) -> AIMessage:
    return AIMessage(content="", tool_calls=[
        {"name": name, "args": args, "id": f"{name}-1", "type": "tool_call"}])


class ScriptedAnswerRuntime:
    """`answer_model` 로 대사를 정한 가짜 모델을 내주는 런타임."""

    name = "scripted"

    def __init__(self, script: list[AIMessage]):
        self.model = ScriptedChatModel(messages=iter(script))

    def answer_model(self, *, timeout: float, tier: str = "quality"):
        return self.model

    @property
    def calls(self) -> int:
        return len(self.model.seen)


class BrokenChatModel(ScriptedChatModel):
    """`errors` 를 차례로 던지고, 다 던지면 대사대로 낸다."""

    errors: list = Field(default_factory=list)

    def _generate(self, messages, stop=None, run_manager=None, **kwargs):
        if self.errors:
            self.seen.append(list(messages))
            raise self.errors.pop(0)
        return super()._generate(messages, stop=stop, run_manager=run_manager, **kwargs)


class SlowChatModel(ScriptedChatModel):
    delay: float = 1.0

    def _generate(self, messages, stop=None, run_manager=None, **kwargs):
        time.sleep(self.delay)
        return super()._generate(messages, stop=stop, run_manager=run_manager, **kwargs)


class ModelRuntime:
    """이미 만든 모델 객체를 내주는 런타임."""

    name = "model"

    def __init__(self, model):
        self.model = model

    def answer_model(self, *, timeout: float, tier: str = "quality"):
        return self.model


def wiki_and_schedule_backend(*, wikis: dict[str, str] | None = None,
                              schedules: dict[str, str] | None = None,
                              search_hits: list[str] | None = None,
                              status: int = 200, seen: list | None = None,
                              bodies: dict[str, str] | None = None,
                              page_keys: dict[str, str] | None = None):
    """`httpx.MockTransport` 핸들러. 제목 표는 `{id: 제목}` 이다.

    `search_hits` 를 주면 검색이 그 wikiId 만 돌려준다(없으면 위키 전부). `seen` 에 부른
    경로를 남긴다. 없는 위키를 열면 404 다. 페이지 목록(`/wiki-pages`)의 `wikiPath` 는
    `wiki/{scopeKey}/pages/{키}.md` 이고 키는 `page_keys[wikiId]`, 없으면 wikiId 다.
    """
    wikis = wikis if wikis is not None else {"101": "휴가 규정"}
    page_keys = page_keys or {}
    schedules = schedules if schedules is not None else {"31": "8월 휴가 일정"}
    bodies = bodies or {}

    def handler(request: httpx.Request) -> httpx.Response:
        path = request.url.path
        if seen is not None:
            seen.append((path, dict(request.url.params)))
        if status != 200:
            return httpx.Response(status, json={"message": "거절"})
        if path.endswith("/wiki-pages"):
            scope_key = request.url.params.get("scopeKey")
            return httpx.Response(200, json={"scopeVersion": 1, "nextCursor": None, "items": [
                {"wikiId": wiki_id, "title": title,
                 "wikiPath": f"wiki/{scope_key}/pages/{page_keys.get(wiki_id, wiki_id)}.md"}
                for wiki_id, title in wikis.items()]})
        if "/wiki-search" in path:
            hits = search_hits if search_hits is not None else list(wikis)
            return httpx.Response(200, json={"items": [
                {"wikiId": wiki_id, "title": wikis.get(wiki_id, ""), "content": "..."}
                for wiki_id in hits]})
        if path.endswith("/content"):
            wiki_id = path.split("/wikis/")[1].split("/")[0]
            if wiki_id not in wikis:
                return httpx.Response(404, json={"message": "없음"})
            return httpx.Response(200, json={
                "wikiId": wiki_id, "title": wikis[wiki_id],
                "contentMarkdown": bodies.get(wiki_id, "연차는 15일이다.")})
        if "/schedules/" in path:
            schedule_id = path.rsplit("/", 1)[1]
            return httpx.Response(200, json={
                "scheduleId": schedule_id,
                "title": schedules.get(schedule_id, "제목 없음"),
                "content": "개발부 휴가", "startAt": "2026-08-03T01:00:00Z",
                "endAt": "2026-08-03T03:00:00Z", "targetText": "개발부",
                "location": "본사"})
        if path.endswith("/schedules"):
            return httpx.Response(200, json={"items": [
                {"scheduleId": schedule_id, "title": title,
                 "startAt": "2026-08-03T01:00:00Z", "endAt": "2026-08-03T03:00:00Z",
                 "targetText": "개발부", "location": "본사"}
                for schedule_id, title in schedules.items()], "truncated": False})
        raise AssertionError(f"가짜 백엔드가 모르는 경로: {path}")

    return httpx.MockTransport(handler)


def use_fake_backend(monkeypatch, transport) -> None:
    """`generate_answer` 가 만드는 조회 클라이언트에 가짜 전송을 끼운다.

    클라이언트를 요청마다 새로 만들기 때문에 인스턴스를 바꿔치기할 수 없다 — 생성 자리를
    감싼다.
    """
    from wiki_api import answer as answer_module
    from wiki_api.answer_tools import ChatQueryClient

    def make(*args, **kwargs):
        return ChatQueryClient(*args, **{**kwargs, "transport": transport})

    monkeypatch.setattr(answer_module, "ChatQueryClient", make)
