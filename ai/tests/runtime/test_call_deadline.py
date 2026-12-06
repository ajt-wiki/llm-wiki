"""모델 호출 하나의 절대 상한 — httpx 의 timeout 은 청크 사이 간격이라 총량을 못 막는다."""

import asyncio
import time

import pytest

from agent_runtime.call_deadline import CallDeadlineMiddleware


async def test_call_deadline_cuts_a_hanging_call():
    mw = CallDeadlineMiddleware(0.2)

    async def hang(_request):
        await asyncio.sleep(10)

    started = time.monotonic()
    with pytest.raises(TimeoutError):
        await mw.awrap_model_call(object(), hang)
    assert time.monotonic() - started < 1.0


async def test_call_deadline_passes_a_normal_call_through():
    mw = CallDeadlineMiddleware(1.0)

    async def ok(_request):
        return "reply"

    assert await mw.awrap_model_call(object(), ok) == "reply"
