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
    focus_materials,
    in_parallel,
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


def build_answer_graph(plan_model, answer_model, client: ChatQueryClient, ledger: ReadLedger, *,
                       plan_system: str, answer_system: str,
                       index_ids: dict[str, set[str]], material_budget: int = 0):
    """요청 하나의 그래프. 조회 클라이언트·장부·지침을 노드에 묶어 컴파일한다.

    고르기(`plan`)와 답(`answer`)은 다른 모델일 수 있다 — 고르기는 빠른 모델로 충분하다.
    조회는 동시에 한다(`in_parallel`) — 차례로 읽으면 페이지 4장·일정 10건이 25초 예산을 잡아먹는다.
    `material_budget` 이 0 보다 크면 답 단계에 질문과 겹치는 절만 그만큼 넣는다(`focus_materials`, 작은 모델용)."""
    planner = plan_model.with_structured_output(AnswerPlan)
    answerer = answer_model.with_structured_output(AnswerDraft)

    async def plan(state: FlowState) -> dict:
        chosen = await planner.ainvoke([SystemMessage(plan_system),
                                        HumanMessage(state["question"])])
        logger.info("고르기 — 페이지=%s 일정=%s 검색어=%r",
                    [f"{p.scopeKey}:{p.wikiId}" for p in chosen.pages],
                    chosen.schedules.model_dump() if chosen.schedules else None, chosen.searchQuery)
        return {"plan": chosen}

    def after_plan(state: FlowState) -> str:
        chosen = state["plan"]
        return "fetch" if (_picked_pages(chosen, index_ids) or chosen.schedules) else "search"

    def _fetch(chosen: AnswerPlan) -> list[Material]:
        picked = _picked_pages(chosen, index_ids)
        materials = [m for m in in_parallel(lambda pick: read_wiki(client, ledger, *pick), picked)
                     if m]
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
        scopes = list(client.scopes)
        ranked = in_parallel(lambda scope_key: search_wiki_ids(client, scope_key, query), scopes)
        order: list[tuple[str, str]] = []
        seen: set[str] = set()
        for rank in range(max((len(r) for r in ranked), default=0)):
            for scope_key, ids in zip(scopes, ranked):
                if rank < len(ids) and ids[rank] not in seen and not ledger.has_wiki(ids[rank]):
                    seen.add(ids[rank])
                    order.append((scope_key, ids[rank]))
        # 상한만큼 한꺼번에 읽고, 읽기에 실패한 자리만 다음 후보로 채운다.
        materials: list[Material] = []
        while order and len(materials) < MAX_SEARCH_PAGES:
            room = MAX_SEARCH_PAGES - len(materials)
            batch, order = order[:room], order[room:]
            materials += [m for m in in_parallel(lambda pick: read_wiki(client, ledger, *pick),
                                                 batch) if m]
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
        draft = state.get("draft")
        focus = " ".join([state["question"], state["plan"].searchQuery if state.get("plan") else "",
                          draft.searchQuery if draft else ""])
        shown = focus_materials(state.get("materials") or [], focus, budget_chars=material_budget)
        draft = await answerer.ainvoke([
            SystemMessage(answer_system),
            HumanMessage(materials_message(shown, state["question"]))])
        logger.info("답 — 보여 준 자료=%s 글자=%d coverage=%s 쓴 위키=%s",
                    [f"{m.kind}:{m.id}" for m in shown], sum(len(m.body) for m in shown),
                    draft.coverage, draft.usedWikiIds)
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
