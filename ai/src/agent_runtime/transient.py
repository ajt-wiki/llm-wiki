"""모델 쪽 일시 오류 판정 — 에이전트 재시도(`deep_agents.py`)와 챗봇 재시도(`wiki_api/answer.py`)가 같이 쓴다.

재시도는 일시 오류(연결 끊김·429·5xx)에만 한다. **시간 초과는 일시 오류가 아니다** — 이미 상한만큼
기다렸으니 다시 하면 같은 시간을 한 번 더 쓴다(`hang-all` 사례: 120초 + SDK 재시도 + 120초 = 243초).
"""

from __future__ import annotations


def is_transient_model_error(exc: BaseException) -> bool:
    """다시 해 볼 만한 모델 쪽 일시 오류인가. `__cause__`/`__context__` 사슬까지 본다.

    `TimeoutError`·`APITimeoutError`(연결 오류의 하위 클래스) 는 사슬에 일시 오류가 있어도 일시 오류가 아니다 — 시간이 이미 다 쓰인 것이다.
    """
    import anthropic

    seen: set[int] = set()
    current: BaseException | None = exc
    while current is not None and id(current) not in seen:
        seen.add(id(current))
        if isinstance(current, (TimeoutError, anthropic.APITimeoutError)):
            return False
        if isinstance(current, (anthropic.APIConnectionError,
                                anthropic.RateLimitError,
                                anthropic.InternalServerError)):
            return True
        if (isinstance(current, anthropic.APIStatusError)
                and current.status_code >= 500):
            return True
        current = current.__cause__ or current.__context__
    return False
