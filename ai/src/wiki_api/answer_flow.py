"""챗봇 워크플로 — LangGraph `StateGraph` (설계: `docs/superpowers/specs/2026-12-10-chat-workflow-design.md`).

```text
START → plan ─┬─ 고른 것 있음 → fetch ─┬─ 자료 있음 → answer
              └─ 없음 ────────────────┴─ 없음 ────→ search
answer ─┬─ full ─────────────────→ END
        ├─ 아직 검색 안 함 ───────→ search ─┬─ 새 자료 → answer
        ├─ 검색 뒤 partial ───────→ END      └─ 없음 → (partial 초안 있으면 END, 아니면 abstain)
        └─ 검색 뒤 none ──────────→ abstain → END
```

**에이전트 루프가 아니다.** 순서는 코드가 정하고 모델은 plan·answer 에서만 나온다. 검색은
`searched` 로 한 번만 허용하므로 모델 호출은 최대 3번이다(plan 1 + answer 2). 턴 상한이라는
실패가 생길 자리가 없다. Anthropic *Building effective agents*: 단계 수를 예측할 수 있는 일은
워크플로로 한다 — 사내 Q&A 는 「고르고, 읽고, 답하고, 모자라면 한 번 더 찾는다」로 정해진다.

조회는 sync httpx 라 `asyncio.to_thread` 로 돈다. 그 스레드는 취소되지 않지만 조회 클라이언트에
15초 상한이 있다(`answer_tools.QUERY_TIMEOUT_SECONDS`).
"""

from __future__ import annotations

import asyncio
import logging
import operator
from typing import Annotated, TypedDict

from langchain_core.messages import HumanMessage, SystemMessage
from langgraph.graph import END, START, StateGraph
from langgraph.types import RetryPolicy

from agent_runtime.transient import is_transient_model_error

from .answer_guide import (
    MAX_PICKED_PAGES,
    AnswerDraft,
    AnswerPlan,
    Material,
    materials_message,
)
from .answer_tools import (
    ChatQueryClient,
    ReadLedger,
    read_schedules,
    read_wiki,
    search_wiki_ids,
)

logger = logging.getLogger("llmwiki.chat")

# 검색으로 더 읽을 페이지 수. 고르기(4)와 합쳐 최대 7장.
MAX_SEARCH_PAGES = 3
# 내용까지 읽을 일정 수. 나머지는 목록의 시각·대상·장소만 싣는다.
MAX_SCHEDULE_DETAILS = 10

# 일시 오류(연결·429·5xx)만 한 번 더 한다. 시간 초과는 다시 하지 않는다 — 같은 상한에 또 걸린다.
# 전체 시간은 호출자의 `asyncio.wait_for` 가 막는다.
MODEL_RETRY = RetryPolicy(max_attempts=2, initial_interval=0.5, jitter=True,
                          retry_on=is_transient_model_error)


class FlowState(TypedDict, total=False):
    question: str
    plan: AnswerPlan
    draft: AnswerDraft
    # 노드가 내는 자료는 덧붙는다 — fetch 와 search 가 같은 목록에 쌓는다.
    materials: Annotated[list[Material], operator.add]
    searched: bool
    found_new: bool
    abstained: bool


def _picked_pages(plan: AnswerPlan, index_ids: dict[str, set[str]]) -> list[tuple[str, str]]:
    """모델이 고른 페이지 중 **목차에 실제로 있는 것만**, 중복 없이, 상한까지."""
    picked: list[tuple[str, str]] = []
    for pick in plan.pages:
        key = (pick.scopeKey, str(pick.wikiId).strip())
        if key[1] in index_ids.get(key[0], set()) and key not in picked:
            picked.append(key)
        elif key not in picked:
            logger.info("목차에 없는 페이지를 골랐다 — scope=%s wikiId=%s", *key)
    return picked[:MAX_PICKED_PAGES]


def build_answer_graph(model, client: ChatQueryClient, ledger: ReadLedger, *,
                       plan_system: str, answer_system: str,
                       index_ids: dict[str, set[str]]):
    """요청 하나의 그래프. 조회 클라이언트·장부·지침을 노드에 묶어 컴파일한다."""
    planner = model.with_structured_output(AnswerPlan)
    answerer = model.with_structured_output(AnswerDraft)

    async def plan(state: FlowState) -> dict:
        chosen = await planner.ainvoke([SystemMessage(plan_system),
                                        HumanMessage(state["question"])])
        return {"plan": chosen}

    def after_plan(state: FlowState) -> str:
        chosen = state["plan"]
        return "fetch" if (_picked_pages(chosen, index_ids) or chosen.schedules) else "search"

    def _fetch(chosen: AnswerPlan) -> list[Material]:
        materials = [m for scope_key, wiki_id in _picked_pages(chosen, index_ids)
                     if (m := read_wiki(client, ledger, scope_key, wiki_id))]
        if chosen.schedules:
            materials += read_schedules(client, ledger, start=chosen.schedules.start,
                                        end=chosen.schedules.end,
                                        keyword=chosen.schedules.keyword,
                                        max_details=MAX_SCHEDULE_DETAILS)
        return materials

    async def fetch(state: FlowState) -> dict:
        return {"materials": await asyncio.to_thread(_fetch, state["plan"])}

    def after_fetch(state: FlowState) -> str:
        return "answer" if state.get("materials") else "search"

    def _search(query: str) -> list[Material]:
        # 범위마다 순위대로 받아 번갈아 섞는다 — 한 범위가 상한을 다 차지하지 않게.
        ranked = [search_wiki_ids(client, scope_key, query) for scope_key in client.scopes]
        order: list[tuple[str, str]] = []
        for rank in range(max((len(r) for r in ranked), default=0)):
            for scope_key, ids in zip(client.scopes, ranked):
                if rank < len(ids) and not ledger.has_wiki(ids[rank]):
                    order.append((scope_key, ids[rank]))
        materials: list[Material] = []
        for scope_key, wiki_id in order:
            if len(materials) >= MAX_SEARCH_PAGES:
                break
            if ledger.has_wiki(wiki_id):
                continue
            if found := read_wiki(client, ledger, scope_key, wiki_id):
                materials.append(found)
        return materials

    async def search(state: FlowState) -> dict:
        draft = state.get("draft")
        query = ((draft.searchQuery if draft else "") or state["plan"].searchQuery
                 or state["question"]).strip()
        found = await asyncio.to_thread(_search, query)
        logger.info("검색 1회 — query=%r 새 페이지 %d", query, len(found))
        return {"materials": found, "searched": True, "found_new": bool(found)}

    def after_search(state: FlowState) -> str:
        if state.get("found_new"):
            return "answer"
        draft = state.get("draft")
        return END if draft and draft.coverage == "partial" else "abstain"

    async def answer(state: FlowState) -> dict:
        draft = await answerer.ainvoke([
            SystemMessage(answer_system),
            HumanMessage(materials_message(state.get("materials") or [], state["question"]))])
        return {"draft": draft}

    def after_answer(state: FlowState) -> str:
        coverage = state["draft"].coverage
        if coverage == "full":
            return END
        if not state.get("searched"):
            return "search"
        return END if coverage == "partial" else "abstain"

    async def abstain(state: FlowState) -> dict:
        return {"abstained": True}

    graph = StateGraph(FlowState)
    graph.add_node("plan", plan, retry_policy=MODEL_RETRY)
    graph.add_node("fetch", fetch)
    graph.add_node("search", search)
    graph.add_node("answer", answer, retry_policy=MODEL_RETRY)
    graph.add_node("abstain", abstain)
    graph.add_edge(START, "plan")
    graph.add_conditional_edges("plan", after_plan, ["fetch", "search"])
    graph.add_conditional_edges("fetch", after_fetch, ["answer", "search"])
    graph.add_conditional_edges("search", after_search, ["answer", "abstain", END])
    graph.add_conditional_edges("answer", after_answer, ["search", "abstain", END])
    graph.add_edge("abstain", END)
    return graph.compile(name="chat-answer")
