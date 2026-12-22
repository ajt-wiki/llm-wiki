"""챗봇 요청 하나의 단계 기록 — 평가가 어느 단계에서 끊겼는지 가리는 데 쓴다.

`AI_CHAT_TRACE=1` 일 때만 `generate_answer` 가 완료 직후 JSON 한 줄(`CHAT_TRACE {...}`)을 로거
`llmwiki.chat.trace` 로 남긴다. 위키 본문이 로그에 남으므로 기본은 끈다. API 계약은 바뀌지 않는다.
"""

from __future__ import annotations

import json
from typing import TYPE_CHECKING

from .answer_tools import ReadLedger

if TYPE_CHECKING:
    from .answer_flow import FlowState

TRACE_MARKER = "CHAT_TRACE "
TRACE_LOGGER = "llmwiki.chat.trace"


def trace_record(question_id: str, request_id: str, state: FlowState, ledger: ReadLedger) -> dict:
    """그래프 최종 상태와 읽기 장부를 기록 한 건으로 만든다."""
    plan = state.get("plan")
    draft = state.get("draft")
    return {
        "questionId": question_id,
        "requestId": request_id,
        "plan": None if plan is None else {
            "questionType": plan.questionType,
            "pages": [f"{p.scopeKey}:{p.wikiId}" for p in plan.pages],
            "schedules": plan.schedules.model_dump() if plan.schedules else None,
            "searchQuery": plan.searchQuery,
        },
        "read": {"wikis": [wiki_id for wiki_id, _ in ledger.wikis],
                 "schedules": [sid for sid, _ in ledger.schedules]},
        "shown": [{"kind": m.kind, "id": m.id, "title": m.title, "body": m.body}
                  for m in state.get("shown") or []],
        "draft": None if draft is None else {
            "coverage": draft.coverage, "usedWikiIds": list(draft.usedWikiIds),
            "usedScheduleIds": list(draft.usedScheduleIds), "answer": draft.answer},
        "path": list(state.get("path") or []),
        "abstained": bool(state.get("abstained")),
    }


def trace_line(record: dict) -> str:
    return TRACE_MARKER + json.dumps(record, ensure_ascii=False)
