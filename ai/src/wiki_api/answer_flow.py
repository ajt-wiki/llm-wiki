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
import re
from datetime import date, timedelta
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
    ScheduleRange,
    draft_schema,
    materials_message,
    plan_schema,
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
    # 마지막 답 단계에 보여 준 자료(덮어쓴다)와 거친 노드 이름(덧붙는다) — 단계 기록용(`chat_trace`).
    shown: list[Material]
    path: Annotated[list[str], operator.add]


# 「언제야?」처럼 기간이 없을 때와 같은 기본 기간 (`answer_guide.PLAN_GUIDE`).
DEFAULT_SCHEDULE_DAYS_BEFORE = 30
DEFAULT_SCHEDULE_DAYS_AFTER = 90

_HANGUL = re.compile(r"[가-힣]")


def _picked_pages(plan: AnswerPlan, index_ids: dict[str, set[str]]) -> list[tuple[str, str]]:
    """모델이 고른 페이지 중 **목차에 실제로 있는 것만**, 중복 없이, 상한까지.

    번호는 목차에 있는데 범위를 잘못 적었으면 그 번호가 실린 범위로 연다 — 범위는 번호에서
    정해지는 값이라 모델의 실수로 페이지를 버릴 까닭이 없다."""
    picked: list[tuple[str, str]] = []
    for pick in plan.pages:
        wiki_id = str(pick.wikiId).strip()
        scope = pick.scopeKey if wiki_id in index_ids.get(pick.scopeKey, set()) else next(
            (key for key, ids in index_ids.items() if wiki_id in ids), None)
        if scope is None:
            logger.info("목차에 없는 페이지를 골랐다 — scope=%s wikiId=%s", pick.scopeKey, wiki_id)
        elif (scope, wiki_id) not in picked:
            picked.append((scope, wiki_id))
    return picked[:MAX_PICKED_PAGES]


def _month_start(day: date, shift: int) -> date:
    index = day.year * 12 + day.month - 1 + shift
    return date(index // 12, index % 12 + 1, 1)


def period_range(period: str, today: date) -> tuple[date, date]:
    """기간 종류 → 날짜. 주는 월요일부터 일요일까지다."""
    monday = today - timedelta(days=today.weekday())
    if period == "today":
        return today, today
    if period == "tomorrow":
        return today + timedelta(days=1), today + timedelta(days=1)
    if period in ("this_week", "next_week", "last_week"):
        weeks = {"this_week": 0, "next_week": 1, "last_week": -1}[period]
        first = monday + timedelta(weeks=weeks)
        return first, first + timedelta(days=6)
    if period in ("this_month", "next_month", "last_month"):
        months = {"this_month": 0, "next_month": 1, "last_month": -1}[period]
        first = _month_start(today, months)
        return first, _month_start(today, months + 1) - timedelta(days=1)
    if period == "upcoming":
        return today, today + timedelta(days=DEFAULT_SCHEDULE_DAYS_AFTER)
    return (today - timedelta(days=DEFAULT_SCHEDULE_DAYS_BEFORE),
            today + timedelta(days=DEFAULT_SCHEDULE_DAYS_AFTER))


# 질문에 그대로 적힌 상대 기간. 모델보다 먼저 본다 — 2026-12-12 qwen3.5:4b 는 period 를 두고도
# 「이번 주」를 custom 12-15~12-21 로, 「이번 달」을 custom 12-14~12-31 로 골랐다.
_PERIOD_WORDS = [
    (re.compile(r"오늘"), "today"),
    (re.compile(r"내일"), "tomorrow"),
    (re.compile(r"이번\s*주|금주"), "this_week"),
    (re.compile(r"다음\s*주|담주|차주"), "next_week"),
    (re.compile(r"지난\s*주|저번\s*주"), "last_week"),
    (re.compile(r"이번\s*달|이달|금월"), "this_month"),
    (re.compile(r"다음\s*달|내달"), "next_month"),
    (re.compile(r"지난\s*달|저번\s*달"), "last_month"),
]
_DIGIT = re.compile(r"\d")


def question_periods(question: str) -> list[str]:
    """질문에 적힌 상대 기간들(「오늘」·「다음 주」·「이번 달」 …)."""
    return [period for pattern, period in _PERIOD_WORDS if pattern.search(question)]


def schedule_range(chosen: ScheduleRange, today: date, question: str = "") -> tuple[str, str]:
    """조회 기간. 순서:

    1. 질문에 상대 기간이 적혀 있으면 그것들을 모두 덮는 기간 — 모델의 선택보다 앞선다.
    2. 모델이 기간 종류를 골랐으면 코드가 계산한다.
    3. `custom` 인데 질문에 숫자가 없으면 모델이 지어낸 날짜다 → 기본 기간(`around`).
       2026-12-12 4B 가 「보안 점검의 날은 어디서 해?」에 custom 12-12~12-18 을 골라 지난 일정을 놓쳤다.
    4. `custom` 인데 날짜가 아니면(「2026-12-32」, 빈칸) 기본 기간 — Spring 이 400 을 내고 일정을
       하나도 못 읽는 것보다 넓게 읽는 편이 낫다. 거꾸로 적었으면 뒤집는다."""
    named = question_periods(question)
    if named:
        ranges = [period_range(period, today) for period in named]
        start, end = min(r[0] for r in ranges), max(r[1] for r in ranges)
        if chosen.period not in named:
            logger.info("질문의 기간 %s 로 읽는다 (모델: %s %s~%s)", named, chosen.period,
                        chosen.start, chosen.end)
        return start.isoformat(), end.isoformat()
    if chosen.period == "custom" and question and not _DIGIT.search(question):
        logger.info("질문에 날짜가 없는데 custom %s~%s — 기본 기간으로 읽는다",
                    chosen.start, chosen.end)
        start, end = period_range("around", today)
    elif chosen.period != "custom":
        start, end = period_range(chosen.period, today)
    else:
        try:
            start, end = date.fromisoformat(chosen.start), date.fromisoformat(chosen.end)
        except ValueError:
            logger.info("날짜가 아닌 기간 — start=%r end=%r, 기본 기간으로 읽는다",
                        chosen.start, chosen.end)
            start, end = period_range("around", today)
    if end < start:
        start, end = end, start
    return start.isoformat(), end.isoformat()


def _wants_schedules(chosen: AnswerPlan) -> bool:
    """일정을 읽을지. 위키를 물었으면(`questionType=wiki`) 기간을 적었어도 읽지 않는다 — 2026-12-12
    qwen3.5:4b 는 엄격한 스키마에서 거의 모든 위키 질문에 기간을 채웠고(「출근 시간이 몇 시야?」에
    custom 12-12~12-12), 그 일정이 답 단계 자료에 섞였다."""
    return chosen.schedules is not None and chosen.questionType != "wiki"


def _search_words(candidate: str, question: str) -> str:
    """검색어. 위키 본문은 한국어라 한글이 없는 검색어(작은 모델이 영어로 옮긴 것)는 맞을 것이
    없다 — 질문이 한국어면 질문으로 찾는다."""
    candidate = candidate.strip()
    if candidate and (_HANGUL.search(candidate) or not _HANGUL.search(question)):
        return candidate
    return question.strip()


def structured(model, schema):
    """구조화 응답 모델. Anthropic 모델은 도구 호출 강제 대신 네이티브 JSON 스키마로 묶는다.

    langchain-anthropic 의 기본(`function_calling`)은 `tool_choice` 로 스키마 이름의 도구 호출을
    강제한다. Sonnet 5.5 는 그 요청을 400 으로 거절한다(`tool_choice: type "tool" and "any" are
    not supported`) — 편집기 쪽은 develop 0cc35bb 가 같은 이유로 `ToolStrategy` 를 걷어냈다.
    OpenAI 호환(로컬 Ollama 포함)은 기본이 이미 `json_schema` 라 그대로 둔다. 가짜 모델은
    `method` 인자를 받지 않으므로 Anthropic 일 때만 넘긴다.
    """
    try:
        from langchain_anthropic import ChatAnthropic
    except ImportError:  # pragma: no cover — 런타임 의존성이다
        ChatAnthropic = ()
    if isinstance(model, ChatAnthropic):
        return model.with_structured_output(schema, method="json_schema")
    return model.with_structured_output(schema)


def build_answer_graph(plan_model, answer_model, client: ChatQueryClient, ledger: ReadLedger, *,
                       plan_system: str, answer_system: str,
                       index_ids: dict[str, set[str]], material_budget: int = 0,
                       today: date | None = None):
    """요청 하나의 그래프. 조회 클라이언트·장부·지침을 노드에 묶어 컴파일한다.

    고르기(`plan`)와 답(`answer`)은 다른 모델일 수 있다 — 고르기는 빠른 모델로 충분하다.
    조회는 동시에 한다(`in_parallel`) — 차례로 읽으면 페이지 4장·일정 10건이 25초 예산을 잡아먹는다.
    `material_budget` 이 0 보다 크면 답 단계에 질문과 겹치는 절만 그만큼 넣는다(`focus_materials`, 작은 모델용).

    응답 스키마는 고를 수 있는 값으로 좁힌다 — 고르기는 이 요청의 목차로(`plan_schema`), 답은 보여
    준 자료로(`draft_schema`, 그래서 답할 때마다 만든다)."""
    planner = structured(plan_model, plan_schema(index_ids))
    today = today or date.today()

    async def plan(state: FlowState) -> dict:
        chosen = await planner.ainvoke([SystemMessage(plan_system),
                                        HumanMessage(state["question"])])
        logger.info("고르기 — 유형=%s 페이지=%s 일정=%s 검색어=%r", chosen.questionType,
                    [f"{p.scopeKey}:{p.wikiId}" for p in chosen.pages],
                    chosen.schedules.model_dump() if chosen.schedules else None, chosen.searchQuery)
        return {"plan": chosen, "path": ["plan"]}

    def after_plan(state: FlowState) -> str:
        chosen = state["plan"]
        return "fetch" if (_picked_pages(chosen, index_ids) or _wants_schedules(chosen)) else "search"

    def _fetch(chosen: AnswerPlan, question: str) -> list[Material]:
        picked = _picked_pages(chosen, index_ids)
        materials = [m for m in in_parallel(lambda pick: read_wiki(client, ledger, *pick), picked)
                     if m]
        if _wants_schedules(chosen):
            start, end = schedule_range(chosen.schedules, today, question)
            materials += read_schedules(client, ledger, start=start, end=end,
                                        keyword=chosen.schedules.keyword,
                                        max_details=MAX_SCHEDULE_DETAILS)
        return materials

    async def fetch(state: FlowState) -> dict:
        return {"materials": await asyncio.to_thread(_fetch, state["plan"], state["question"]),
                "path": ["fetch"]}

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
        query = _search_words((draft.searchQuery if draft else "") or state["plan"].searchQuery,
                              state["question"])
        found = await asyncio.to_thread(_search, query)
        logger.info("검색 1회 — query=%r 새 페이지 %d", query, len(found))
        return {"materials": found, "searched": True, "found_new": bool(found), "path": ["search"]}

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
        answerer = structured(answer_model, draft_schema(shown))
        draft = await answerer.ainvoke([
            SystemMessage(answer_system),
            HumanMessage(materials_message(shown, state["question"]))])
        logger.info("답 — 보여 준 자료=%s 글자=%d coverage=%s 쓴 위키=%s",
                    [f"{m.kind}:{m.id}" for m in shown], sum(len(m.body) for m in shown),
                    draft.coverage, draft.usedWikiIds)
        return {"draft": draft, "shown": shown, "path": ["answer"]}

    def after_answer(state: FlowState) -> str:
        coverage = state["draft"].coverage
        if coverage == "full":
            return END
        if not state.get("searched"):
            return "search"
        return END if coverage == "partial" else "abstain"

    async def abstain(state: FlowState) -> dict:
        return {"abstained": True, "path": ["abstain"]}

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
