"""모델 쪽 일시 오류 판정 — 에이전트 재시도(`deep_agents.py`)와 챗봇 재시도(`wiki_api/answer.py`)가 같이 쓴다.

재시도는 일시 오류(연결 끊김·429·5xx·스트림 도중 과부하/서버 오류 이벤트)에만 한다. **시간 초과는 일시 오류가 아니다** — 이미 상한만큼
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
                and (current.status_code >= 500
                     or _sse_error_type(current.body) in _TRANSIENT_SSE_ERROR_TYPES)):
            return True
        current = current.__cause__ or current.__context__
    return False


# 스트리밍이 시작된 뒤 서버가 SSE `error` 이벤트를 보내면 SDK 는 **상태 200** 의
# `APIStatusError` 를 낸다(`anthropic/_streaming.py` → `_client.py::_make_status_error`). 상태
# 코드로는 일시 오류를 못 가르므로 본문의 `error.type` 으로 가른다 — 과부하·서버 오류만이다.
_TRANSIENT_SSE_ERROR_TYPES = frozenset({"overloaded_error", "api_error"})


def _sse_error_type(body: object) -> str | None:
    if not isinstance(body, dict):
        return None
    error = body.get("error")
    return error.get("type") if isinstance(error, dict) else None
