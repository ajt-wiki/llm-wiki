"""챗봇 턴 상한과 재시도 — 일시 오류에 한해, 남은 시간이 있을 때만 한 번."""

from __future__ import annotations

import anthropic
import httpx
import pytest

from agent_runtime.base import RunResult
from agent_runtime.call_deadline import ModelCallTimeout
from wiki_api import answer
from wiki_api.answer import (
    MAX_TURNS, RETRY_MIN_REMAINING_SECONDS, TIMEOUT_SECONDS,
    _run, is_transient_model_error,
)

_REQUEST = httpx.Request("POST", "https://example.invalid/v1/messages")


def _status_error(cls, status: int):
    response = httpx.Response(status, request=_REQUEST)
    return cls("boom", response=response, body=None)


def _server_error():
    return _status_error(anthropic.InternalServerError, 500)


class FlakyAsyncRuntime:
    """처음 `fail_times` 번은 `error` 를 던지고 그다음부터 성공하는 비동기 런타임."""

    name = "flaky"

    def __init__(self, *, fail_times: int, error: BaseException):
        self.fail_times = fail_times
        self.error = error
        self.calls = 0
        self.timeouts: list[float] = []

    async def arun_with_tools(self, guide, question, *, tools, max_turns, timeout,
                              response_format=None) -> RunResult:
        self.calls += 1
        self.timeouts.append(timeout)
        if self.calls <= self.fail_times:
            raise self.error
        return RunResult(text="ok")


class FlakySyncRuntime:
    name = "flaky-sync"

    def __init__(self, *, fail_times: int, error: BaseException):
        self.fail_times = fail_times
        self.error = error
        self.calls = 0
        self.timeouts: list[float] = []

    def run_with_tools(self, guide, question, *, tools, max_turns, timeout,
                       response_format=None) -> RunResult:
        self.calls += 1
        self.timeouts.append(timeout)
        if self.calls <= self.fail_times:
            raise self.error
        return RunResult(text="ok")


def test_chat_turn_cap_is_eight():
    assert MAX_TURNS == 8
    assert RETRY_MIN_REMAINING_SECONDS == 8


async def test_retries_once_on_a_transient_error_with_time_left():
    rt = FlakyAsyncRuntime(fail_times=1, error=_server_error())
    result = await _run(rt, "g", "q", tools=[])
    assert result.text == "ok"
    assert rt.calls == 2
    assert rt.timeouts[0] == TIMEOUT_SECONDS
    assert rt.timeouts[1] <= TIMEOUT_SECONDS


async def test_retry_also_covers_the_sync_fallback_path():
    rt = FlakySyncRuntime(fail_times=1, error=_server_error())
    result = await _run(rt, "g", "q", tools=[])
    assert result.text == "ok"
    assert rt.calls == 2 and rt.timeouts[1] <= TIMEOUT_SECONDS


async def test_retries_only_once():
    rt = FlakyAsyncRuntime(fail_times=5, error=_server_error())
    with pytest.raises(anthropic.InternalServerError):
        await _run(rt, "g", "q", tools=[])
    assert rt.calls == 2


async def test_no_retry_when_less_than_eight_seconds_remain(monkeypatch):
    clock = iter([100.0, 120.0])
    monkeypatch.setattr(answer, "_monotonic", lambda: next(clock, 120.0))
    rt = FlakyAsyncRuntime(fail_times=1, error=_server_error())
    with pytest.raises(anthropic.InternalServerError):
        await _run(rt, "g", "q", tools=[])
    assert rt.calls == 1


async def test_second_attempt_gets_the_remaining_time(monkeypatch):
    clock = iter([100.0, 110.0])
    monkeypatch.setattr(answer, "_monotonic", lambda: next(clock, 110.0))
    rt = FlakyAsyncRuntime(fail_times=1, error=_server_error())
    await _run(rt, "g", "q", tools=[])
    assert rt.calls == 2
    assert rt.timeouts[1] == pytest.approx(TIMEOUT_SECONDS - 10)


async def test_no_retry_on_a_non_transient_error():
    rt = FlakyAsyncRuntime(fail_times=1, error=ValueError("bad"))
    with pytest.raises(ValueError):
        await _run(rt, "g", "q", tools=[])
    assert rt.calls == 1


@pytest.mark.parametrize("error", [TimeoutError("run"), ModelCallTimeout(10)])
async def test_timeout_is_never_retried(error):
    rt = FlakyAsyncRuntime(fail_times=1, error=error)
    with pytest.raises(TimeoutError):
        await _run(rt, "g", "q", tools=[])
    assert rt.calls == 1


def test_transient_classification():
    assert is_transient_model_error(_server_error())
    assert is_transient_model_error(_status_error(anthropic.RateLimitError, 429))
    assert is_transient_model_error(anthropic.APIConnectionError(request=_REQUEST))
    assert is_transient_model_error(_status_error(anthropic.APIStatusError, 503))
    assert not is_transient_model_error(_status_error(anthropic.BadRequestError, 400))
    assert not is_transient_model_error(_status_error(anthropic.AuthenticationError, 401))
    assert not is_transient_model_error(ValueError("x"))
    assert not is_transient_model_error(anthropic.APITimeoutError(request=_REQUEST))


def test_transient_error_is_found_in_the_cause_chain():
    try:
        try:
            raise _server_error()
        except anthropic.InternalServerError as inner:
            raise RuntimeError("wrapped") from inner
    except RuntimeError as outer:
        assert is_transient_model_error(outer)
    try:
        try:
            raise _server_error()
        except anthropic.InternalServerError:
            raise RuntimeError("implicit")
    except RuntimeError as outer:
        assert is_transient_model_error(outer)
