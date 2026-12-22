"""모델 쪽 일시 오류 판정 — 에이전트 재시도(`deep_agents.py`)와 챗봇 재시도(`wiki_api/answer.py`)가 같이 쓴다.

재시도는 일시 오류(연결 끊김·429·5xx·스트림 도중 과부하/서버 오류 이벤트)에 한다. **시간 초과는 일시 오류가 아니다** — 이미 상한만큼
기다렸으니 무턱대고 다시 하면 같은 시간을 한 번 더 쓴다(`hang-all` 사례: 120초 + SDK 재시도 + 120초 = 243초).

예외 하나 — 위키 에이전트는 **응답 없이 멈춘 호출**(`is_stalled_call`)을 실행당 한 번, 남은 시간이 충분할 때만 다시
보낸다(`model_retry_policy`). 호출 하나가 멈췄다고 업로드 전체를 잃지 않게 하려는 것이고, 횟수와 시간 조건이 위 243초
같은 무한정한 기다림을 막는다. 챗봇은 이 정책을 쓰지 않는다 — 답변 시간 한도가 짧다(`wiki_api/answer.py`).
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


def is_stalled_call(exc: BaseException) -> bool:
    """응답 없이 멈춰 무응답 한도(`ModelTimeouts.idle_seconds`)에 걸린 호출인가.

    `APITimeoutError`(응답 머리 전) 또는 httpx 시간 초과(스트림 도중)다. 호출 상한
    (`ModelCallTimeout`, 600초)에 걸린 것은 아니다 — 그것은 응답이 오는데 느린 호출이라 다시 해도
    같은 시간을 쓴다.
    """
    import anthropic
    import httpx

    from .call_deadline import ModelCallTimeout

    seen: set[int] = set()
    current: BaseException | None = exc
    while current is not None and id(current) not in seen:
        seen.add(id(current))
        if isinstance(current, ModelCallTimeout):
            return False
        if isinstance(current, (anthropic.APITimeoutError, httpx.TimeoutException)):
            return True
        current = current.__cause__ or current.__context__
    return False


def model_retry_policy(*, deadline: float, idle_seconds: float, monotonic=None,
                       stalled_retries: int = 1):
    """에이전트 실행 하나의 재시도 판정(`ModelRetryMiddleware(retry_on=...)`).

    - 일시 오류(연결·429·5xx·과부하 이벤트)는 그대로 재시도한다(호출마다 한 번 — 미들웨어의 `max_retries`).
    - 응답 없이 멈춘 호출은 **실행당 `stalled_retries` 번**, 남은 시간(`deadline` 까지)이 무응답 한도의
      두 배 이상일 때만 다시 보낸다 — 다시 보낸 호출도 그만큼 기다릴 수 있고 그 뒤 작업이 남아야 한다.

    2026-12-07 실제 구성 `hang-nth1`(첫 호출만 멈추고 뒤는 정상): 재시도하지 않아 작업이 2분 만에
    실패했다. 게이트웨이에서 호출 하나가 멈추는 일은 생길 수 있고, 그것 때문에 업로드 전체를 잃을
    이유는 없다. 계속 멈추는 경우(`hang-all`)는 한 번만 더 기다리고 실패한다.
    """
    import time

    clock = monotonic or time.monotonic
    left = [stalled_retries]

    def retry_on(exc: BaseException) -> bool:
        if is_transient_model_error(exc):
            return True
        if (left[0] > 0 and is_stalled_call(exc)
                and deadline - clock() >= 2 * idle_seconds):
            left[0] -= 1
            return True
        return False

    return retry_on
