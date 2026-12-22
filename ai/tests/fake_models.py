"""대사를 미리 정해 둔 가짜 모델. **테스트 전용이고 돈이 들지 않는다.**

`GenericFakeChatModel` 은 대사를 순서대로 내주지만 `bind_tools` 가 `NotImplementedError`
라서 에이전트 그래프에 그대로 끼울 수 없다 (2026-07-31 실측). 도구를 무는 대신 자기를
돌려주면 루프·도구 실행·응답 조립은 전부 진짜로 돌고 **모델 판단만 가짜**가 된다.

구조화 응답(`with_structured_output`)도 같은 길로 돈다 — LangChain 이 스키마를 도구로 묶고
(`bind_tools`) 그 이름의 도구 호출을 파싱하므로, 대사에 스키마 이름의 도구 호출을 넣으면 된다.

`seen` 에 호출마다 받은 메시지를 남긴다 — 단계마다 무엇이 실렸는지 테스트가 본다.
"""

from __future__ import annotations

from langchain_core.language_models.fake_chat_models import GenericFakeChatModel
from pydantic import Field


class ScriptedChatModel(GenericFakeChatModel):
    """정해진 `AIMessage` 를 순서대로 낸다. 도구 결합은 무시한다."""

    seen: list = Field(default_factory=list)

    def bind_tools(self, tools, **kwargs):
        return self

    def _generate(self, messages, stop=None, run_manager=None, **kwargs):
        self.seen.append(list(messages))
        return super()._generate(messages, stop=stop, run_manager=run_manager, **kwargs)
