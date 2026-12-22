"""모델 호출 하나의 시간 제한 값과 절대 상한.

**왜 상한을 따로 두는가.** httpx 의 float timeout 은 연결·쓰기·풀·**읽기 각각**의 한도이고,
읽기 한도는 「청크 사이 간격」이다 — 응답 전체의 총량 제한이 아니다 (httpx#1450: 총 응답
시간 제한은 없다). 게이트웨이가 청크를 아주 느리게라도 계속 흘리면 이 timeout 은 영원히
발동하지 않는다. `asyncio.wait_for` 도 취소가 전달되기 전까지 초과해 도는 구간이 있다.
그래서 모델 호출 한 번마다 `asyncio.timeout` 으로 감싸는 별도 미들웨어를 둔다.

값의 근거:
- SDK 기본값은 600초(연결 5초)에 재시도 2회다. 요약 모델처럼 `timeout` 을 안 넘긴
  경로는 langchain-anthropic 이 `None`(무제한)을 SDK 로 넘겨 조용한 게이트웨이 앞에서
  영원히 멈춘다.
- Google SRE: 시도는 최대 3회. AWS Builders' Library: 재시도는 한 층에서만 한다.
- Anthropic 은 긴 요청에 스트리밍을 권한다. 스트리밍이면 청크가 계속 오므로 float
  timeout 이 「무응답 간격」 검출기로 의미를 갖는다.
- idle 120초는 근거 있는 값이 아니라 추정치다. 실측으로 조정한다.
"""

from __future__ import annotations

import asyncio
from dataclasses import dataclass

from langchain.agents.middleware import AgentMiddleware


class ModelCallTimeout(TimeoutError):
    """모델 호출 하나가 `call_seconds` 안에 답하지 않았다.

    `TimeoutError` 의 서브클래스라 기존 `except TimeoutError` 경로(챗봇 `AGENT_TIMED_OUT`,
    `arun` 의 시간 초과 단계)를 그대로 탄다. 다만 실행 전체 한도 초과와 원인·초가 달라
    `arun` 이 문장을 구분한다.
    """

    def __init__(self, seconds: float):
        super().__init__(f"모델 호출 하나가 {seconds:g}초 안에 답하지 않았다")
        self.seconds = seconds


@dataclass(frozen=True)
class ModelTimeouts:
    """모델 호출 시간 제한. 설정은 가장자리(`wiki_api/settings.py`)가 읽어 넘긴다."""

    call_seconds: float = 600.0   # 호출 하나의 절대 상한 (스트리밍 끔일 때는 SDK timeout 도)
    idle_seconds: float = 120.0   # 스트리밍 청크 사이 무응답 한도 (추정치, 실측으로 조정)
    streaming: bool = True
    max_retries: int = 1          # `ModelRetryMiddleware` 재시도 횟수 (SDK 재시도는 0 — 시간 초과를 재시도하므로)


class CallDeadlineMiddleware(AgentMiddleware):
    """모델 호출 한 번을 `asyncio.timeout(seconds)` 로 감싼다. 초과하면 `TimeoutError`."""

    def __init__(self, seconds: float):
        super().__init__()
        self.seconds = seconds

    async def awrap_model_call(self, request, handler):
        deadline = asyncio.timeout(self.seconds)
        try:
            async with deadline:
                return await handler(request)
        except TimeoutError as exc:
            # 안쪽 호출이 스스로 낸 TimeoutError 와 우리 상한을 구분한다 — 상한이 실제로
            # 발동했을 때(`expired()`)만 `ModelCallTimeout` 이다. 바깥 wait_for 의 취소는
            # CancelledError 라 여기 오지 않는다.
            if not deadline.expired():
                raise
            raise ModelCallTimeout(self.seconds) from exc
