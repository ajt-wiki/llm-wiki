"""남은 모델 호출 횟수를 도구 결과 끝에 한 줄로 알린다 (설계 §10 「도구 응답 꼬리말」).

상한만 걸어 두면 에이전트는 자기가 몇 번째 턴인지 모른 채 달리다 25번째에 잘린다. 남은
횟수를 보여 주면 마무리(보고 호출)를 미리 계획한다 — 예산 인식이 있는 에이전트가 같은 상한
에서 더 적은 호출로 같은 결과를 낸다는 보고가 있다 (BATS, arXiv 2511.17006).

**왜 도구 결과 꼬리말인가 — 프롬프트 캐시.** deepagents 는 사용자 미들웨어 뒤에
`AnthropicPromptCachingMiddleware` 를 붙이고(`deepagents/graph.py::_append_prompt_caching_middleware`),
그 미들웨어는 시스템 메시지·마지막 도구 정의에 더해 요청의 **마지막 블록**에 캐시 중단점을
건다(`model_settings["cache_control"]` → 직접 API 는 최상위 `cache_control`, 그 밖의 전송은
`_apply_cache_control_to_last_eligible_block`). 예전처럼 요청 끝에 일회성 `HumanMessage` 를
덧붙이면 중단점이 상태에 남지 않는 그 메시지에 찍힌다 — 다음 요청에는 그 메시지가 없으므로
대화 기록 접두를 캐시에서 한 번도 읽지 못한다. 꼬리말을 도구 결과(`ToolMessage`)에 붙이면
그래프 상태에 그대로 남아 다음 요청의 접두가 이전 요청과 바이트 단위로 같다.

**시스템 프롬프트에도 넣지 않는다.** 숫자가 매 호출 바뀌므로 넣으면 접두가 맨 앞에서 깨진다.

**호출 수는 그래프 상태에서 읽는다.** `ModelCallLimitMiddleware` 가 모델 호출마다
`run_model_call_count` 를 올린다(langchain 1.3.14 `model_call_limit.py::after_model`). 도구는
그 호출이 끝난 뒤에 돌므로 이 값이 「지금까지 쓴 호출 수」다. `AIMessage` 를 세지 않는 이유는
요약(compaction)이 오래된 `AIMessage` 를 지우기 때문이다 — 세면 남은 횟수가 부풀어 보인다.
"""

from __future__ import annotations

from collections.abc import Mapping

from langchain.agents.middleware import AgentMiddleware
from langchain_core.messages import ToolMessage


# 마지막 보고(`AgentReport` 구조 호출)도 모델 호출 하나다 — 0 이 되기 전에 부르지 않으면
# 상한 예외로 업로드 전체가 실패한다. 이 호출이 필요한 시점 이하에서만 명령을 덧붙인다.
REPORT_ONLY_AT = 2


def budget_note(remaining: int, max_turns: int) -> str:
    note = f"[남은 모델 호출 {remaining}회 / 상한 {max_turns}회] 남은 횟수 안에 끝낸다."
    if remaining <= REPORT_ONLY_AT:
        note += " 다음 호출에서 `AgentReport`로 보고만 한다."
    return note


class TurnBudgetMiddleware(AgentMiddleware):
    """도구 결과마다 남은 모델 호출 횟수를 꼬리말로 붙인다. 모델 요청은 건드리지 않는다."""

    def __init__(self, max_turns: int):
        super().__init__()
        self.max_turns = max_turns

    async def awrap_tool_call(self, request, handler):
        result = await handler(request)
        if not isinstance(result, ToolMessage):
            return result        # `Command` 등 — 메시지가 아니면 손대지 않는다
        state = request.state if isinstance(request.state, Mapping) else {}
        used = int(state.get("run_model_call_count", 0) or 0)
        note = budget_note(max(self.max_turns - used, 0), self.max_turns)
        content = result.content
        if isinstance(content, str):
            content = f"{content}\n\n{note}"
        else:
            content = [*content, {"type": "text", "text": note}]
        return result.model_copy(update={"content": content})
