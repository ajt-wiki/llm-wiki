"""챗봇 — 정해진 워크플로가 조회하고 답한다 (`POST /internal/v1/answers`).

흐름은 `answer_flow` 의 그래프다: 목차로 고르기 → 코드가 가져오기 → 답하며 충분성 판정 →
모자라면 검색 한 번 → 그래도 없으면 정해진 「못 찾음」 답. 모델 호출은 최대 3번이다.

**출처는 모델의 신고와 읽은 기록의 교집합이다.** 모델이 「이걸 썼다」고 적고, 우리가 장부로
검사한다 — 보여 주지 않은 것을 신고해도 통과하지 못하고, 보여 줬지만 쓰지 않은 것도 섞이지 않는다.

**질문 유형은 모델이 질문 맥락으로 판단한다** (FR-QNA-002).

**근거를 못 찾은 것은 실패가 아니다** (FR-QNA-007). 정해진 안내문과 빈 출처로 200 을 낸다.
"""

from __future__ import annotations

import asyncio
import logging
from datetime import datetime
from zoneinfo import ZoneInfo

from .answer_flow import FlowState, build_answer_graph
from .answer_guide import ABSTAIN_ANSWER, answer_system, plan_system
from .answer_tools import ChatQueryClient, ReadLedger, index_wiki_ids, resolve_index_links
from .chat_trace import TRACE_LOGGER, trace_line, trace_record
from .errors import InternalError
from .schemas import AnswerRequest, AnswerResponse, AnswerSource

logger = logging.getLogger("llmwiki.chat")

# 전체 상한. 채팅에서 오래 침묵하면 사용자가 창을 닫는다(Nielsen 10초 한계를 넘는 구간은 진행
# 표시가 없다). 기준 측정(2026-12-10)의 p90 은 12.2초였다. 모델 호출 3번이 다 들어가는 경로도
# 이 안에 끝나야 한다.
TIMEOUT_SECONDS = 25

# 이전 대화 상한.
MAX_HISTORY_ITEMS = 12
MAX_HISTORY_CHARS = 4_000

# 오류 이름. 계약이 허용한 상태는 400·401·500 셋뿐이라 이름이 상태를 대신 설명한다.
VALIDATION_CODE = "INVALID_ANSWER_REQUEST"
TIMEOUT_CODE = "AGENT_TIMED_OUT"
MODEL_CODE = "MODEL_CALL_FAILED"
EMPTY_ANSWER_CODE = "ANSWER_WAS_EMPTY"
# 계약에는 남아 있지만 워크플로에서는 생기지 않는 이름 — 루프도, 「조회를 안 한 실행」도 없다.
# 계약 변경 절차로 걷어낼 때까지 이름만 둔다.
NO_SOURCE_CODE = "NO_WIKI_OR_SCHEDULE_WAS_READ"
TURN_LIMIT_CODE = "AGENT_TURN_LIMIT_REACHED"


def trim_history(messages: list[dict], *,
                 max_items: int = MAX_HISTORY_ITEMS,
                 max_chars: int = MAX_HISTORY_CHARS) -> list[dict]:
    """이전 대화를 최근 것부터 남긴다. **요청을 거절하지 않는다.**

    하나만 남았는데 그것이 글자 상한을 넘으면 버리지 않는다. 버리면 대화가 통째로
    사라져서 대명사("그거")를 풀 수 없다.
    """
    kept: list[dict] = []
    total = 0
    for message in reversed(messages[-max_items:]):
        size = len(str(message.get("content") or ""))
        if kept and total + size > max_chars:
            break
        kept.append(message)
        total += size
    kept.reverse()
    return kept


def build_response(state: FlowState, ledger: ReadLedger) -> AnswerResponse:
    """워크플로의 마지막 상태로 응답을 만든다."""
    plan = state.get("plan")
    draft = state.get("draft")
    if state.get("abstained") or draft is None:
        kind = (draft.questionType if draft else None) or (plan.questionType if plan else "wiki")
        return AnswerResponse(answer=ABSTAIN_ANSWER, sources=[], questionType=kind)

    answer = (draft.answer or "").strip()
    if not answer:
        raise InternalError(EMPTY_ANSWER_CODE, "모델이 빈 답변을 냈습니다.", status=500)

    # 장부가 화이트리스트다. 보여 주지 않은 것을 신고해도 여기서 빠진다.
    wikis = [str(i) for i in draft.usedWikiIds if ledger.title_of_wiki(str(i))]
    schedules = [str(i) for i in draft.usedScheduleIds if ledger.title_of_schedule(str(i))]
    if not wikis and not schedules:
        # 답은 했는데 근거 신고가 비었다. 출처 0개로 내보내는 것보다 보여 준 것 전부가 낫다 —
        # 사용자가 근거를 따라갈 길이 남는다. 신고 누락을 재기 위해 기록한다.
        logger.warning("근거 신고 없음 — 보여 준 자료 전부를 출처로 쓴다 (coverage=%s)",
                       draft.coverage)
        wikis = [wiki_id for wiki_id, _ in ledger.wikis]
        schedules = [schedule_id for schedule_id, _ in ledger.schedules]

    sources = [AnswerSource(type="wiki", wikiId=w, title=ledger.title_of_wiki(w))
               for w in dict.fromkeys(wikis)]
    sources += [AnswerSource(type="schedule", scheduleId=s, title=ledger.title_of_schedule(s))
                for s in dict.fromkeys(schedules)]
    if not sources:
        # 출처 0건이 실제로 있었는데 원인(신고 누락인지, 보여 준 것이 없는지)을 좁힐 기록이
        # 없었다 (2026-08-09 실측). 판정에 쓴 값만 남긴다 — 질문·답변 본문은 개인정보라 넣지 않는다.
        logger.warning("출처 0건 — 보여 준 위키 %s · 일정 %s · 신고 위키 %s · 일정 %s · coverage=%s",
                       [wiki_id for wiki_id, _ in ledger.wikis],
                       [sid for sid, _ in ledger.schedules],
                       draft.usedWikiIds, draft.usedScheduleIds, draft.coverage)
    return AnswerResponse(answer=answer, sources=sources, questionType=draft.questionType)


def _model_of(runtime, tier: str, timeout: float = TIMEOUT_SECONDS):
    """`tier` 는 `fast`(고르기 단계) 또는 `quality`(답 단계). 고르기는 목차에서 페이지 번호를 고르는
    짧은 구조화 응답이라 빠른 모델로 충분하다 — 25초 예산을 답 생성에 남긴다(2026-12-11, M03 24.9초)."""
    maker = getattr(runtime, "answer_model", None)
    if maker is None:
        raise NotImplementedError(
            f"{getattr(runtime, 'name', runtime)} 런타임은 챗봇 모델을 내주지 않습니다.")
    return maker(timeout=timeout, tier=tier)


async def generate_answer(runtime, payload: AnswerRequest, *,
                          backend_base_url: str, api_key: str,
                          request_id: str = "",
                          timeout_seconds: float = TIMEOUT_SECONDS,
                          material_budget_chars: int = 0,
                          trace: bool = False) -> AnswerResponse:
    """워크플로를 한 번 돌리고 응답을 조립한다. `timeout_seconds` 는 계약의 25초가 기본이다."""
    if not backend_base_url:
        raise InternalError(
            VALIDATION_CODE,
            "백엔드 주소가 설정되지 않아 위키·일정을 조회할 수 없습니다.", status=500)

    indexes = [entry.model_dump() for entry in payload.wikiIndexes]
    capabilities = {entry.scopeKey: entry.wikiCapability
                    for entry in payload.wikiIndexes if entry.wikiCapability}
    history = trim_history([m.model_dump() for m in payload.conversationMessages])
    # 사용자 감각과 맞춰야 한다. 모델은 오늘을 모른다.
    today = datetime.now(ZoneInfo("Asia/Seoul")).date()

    plan_model = _model_of(runtime, "fast", timeout_seconds)
    answer_model = _model_of(runtime, "quality", timeout_seconds)
    ledger = ReadLedger()
    client = ChatQueryClient(backend_base_url, api_key=api_key,
                             question_id=payload.questionId, capabilities=capabilities)

    async def run() -> FlowState:
        # 목차 링크를 wikiId 꼴로 바꾼다 — Spring 목차는 페이지 경로로 링크한다(S15P11B106-280).
        # 전체 상한 안에 든다.
        resolved = await asyncio.to_thread(resolve_index_links, client, indexes)
        graph = build_answer_graph(
            plan_model, answer_model, client, ledger,
            plan_system=plan_system(history, resolved, today=today),
            answer_system=answer_system(history, today=today),
            index_ids=index_wiki_ids(resolved), material_budget=material_budget_chars,
            today=today)
        return await graph.ainvoke({"question": payload.question},
                                   {"run_name": "chat-answer",
                                    "metadata": {"requestId": request_id}})

    try:
        try:
            state = await asyncio.wait_for(run(), timeout=timeout_seconds)
        except TimeoutError as timed_out:
            raise InternalError(TIMEOUT_CODE, "제한 시간 안에 답변을 만들지 못했습니다.",
                                status=500) from timed_out
        except Exception as broke:
            # 계약 응답에는 이름만 나간다. 원인은 서버 로그에만 남긴다.
            logger.exception("모델 호출 실패 — requestId=%s", request_id)
            raise InternalError(MODEL_CODE, "모델 호출이 실패했습니다.",
                                status=500) from broke
        logger.info("챗봇 완료 — requestId=%s 읽은 위키 %d 일정 %d 검색=%s 기권=%s",
                    request_id, len(ledger.wikis), len(ledger.schedules),
                    bool(state.get("searched")), bool(state.get("abstained")))
        if trace:
            logging.getLogger(TRACE_LOGGER).info(
                trace_line(trace_record(payload.questionId, request_id, state, ledger)))
        return build_response(state, ledger)
    finally:
        client.close()
