"""run_with_deadline — 취소를 삼키는 작업도 마감에서 포기한다."""
import asyncio
import time

import pytest

from agent_runtime.deadline import run_with_deadline


async def test_returns_the_result_inside_the_limit():
    async def quick():
        return 7
    assert await run_with_deadline(quick(), limit=1) == 7


async def test_times_out_at_the_limit():
    started = time.monotonic()
    with pytest.raises(TimeoutError):
        await run_with_deadline(asyncio.sleep(10), limit=0.2, grace=0.2)
    assert time.monotonic() - started < 1.0


async def test_abandons_a_task_that_swallows_cancellation(caplog):
    release = asyncio.Event()   # 테스트가 끝나면 풀어 준다 — 안 그러면 루프 정리가 영원히 걸린다

    async def stubborn():
        while not release.is_set():
            try:
                await asyncio.wait_for(release.wait(), 10)
            except asyncio.CancelledError:
                continue
    started = time.monotonic()
    with caplog.at_level("WARNING", logger="llmwiki.runtime"):
        with pytest.raises(TimeoutError):
            await run_with_deadline(stubborn(), limit=0.2, grace=0.2)
    assert time.monotonic() - started < 1.0
    assert "실행을 포기했다" in caplog.text
    release.set()


async def test_inner_exception_propagates_unchanged():
    class Boom(TimeoutError):
        pass

    async def fail():
        raise Boom("inner")
    with pytest.raises(Boom):
        await run_with_deadline(fail(), limit=1)
