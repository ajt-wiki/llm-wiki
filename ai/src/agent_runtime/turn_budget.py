"""남은 모델 호출 횟수를 매 호출 끝에 한 줄로 알린다.

상한만 걸어 두면 에이전트는 자기가 몇 번째 턴인지 모른 채 달리다 25번째에 잘린다. 남은
횟수를 보여 주면 마무리(보고 호출)를 미리 계획한다 — 예산 인식이 있는 에이전트가 같은 상한
에서 더 적은 호출로 같은 결과를 낸다는 보고가 있다 (BATS, arXiv 2511.17006).

**시스템 프롬프트를 건드리지 않는다.** 숫자가 매 호출 바뀌므로 시스템 프롬프트에 넣으면
프롬프트 캐시 접두가 매번 깨진다. 요청 메시지 끝에 일회성 `HumanMessage` 한 줄을 덧붙일 뿐이고,
그래프 상태에는 쓰지 않는다 (`request.override` 는 복사본을 낸다).
"""

from __future__ import annotations

from langchain.agents.middleware import AgentMiddleware
from langchain_core.messages import AIMessage, HumanMessage


class TurnBudgetMiddleware(AgentMiddleware):
    def __init__(self, max_turns: int):
        super().__init__()
        self.max_turns = max_turns

    async def awrap_model_call(self, request, handler):
        used = sum(isinstance(m, AIMessage) for m in request.messages)
        remaining = max(self.max_turns - used, 0)
        note = HumanMessage(
            f"[남은 모델 호출 {remaining}회 / 상한 {self.max_turns}회] 남은 횟수 안에 끝낸다.")
        return await handler(request.override(messages=[*request.messages, note]))
