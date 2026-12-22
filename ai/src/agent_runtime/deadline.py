"""실행 마감 — 취소를 삼키는 작업도 마감에서 포기한다."""
from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import Awaitable
from typing import TypeVar

T = TypeVar("T")

logger = logging.getLogger("llmwiki.runtime")


async def run_with_deadline(coro: Awaitable[T], *, limit: float, grace: float = 60.0) -> T:
    """`coro` 를 `limit` 초 안에 끝낸다. 못 끝내면 취소하고 `grace` 초만 더 기다린다.

    `asyncio.wait_for` 는 취소를 보낸 뒤 작업이 실제로 끝날 때까지 기다린다. 취소를 삼키거나
    정리에 오래 걸리는 작업이면 마감이 지나도 돌아오지 않는다 (Python 3.12 문서: wait_for 는
    취소가 처리될 때까지 기다리므로 timeout 을 넘겨 걸릴 수 있다). 여기서는 유예 안에 끝나지
    않으면 작업을 다시 기다리지 않고 버린 채 `TimeoutError` 를 올린다.

    작업 안에서 올라온 예외(`TimeoutError` 의 하위 클래스 포함)는 그대로 전파한다.
    """
    started = time.monotonic()
    task = asyncio.ensure_future(coro)
    try:
        done, _ = await asyncio.wait({task}, timeout=limit)
        if task in done:
            return task.result()
        task.cancel()
        done, _ = await asyncio.wait({task}, timeout=grace)
        if task in done:
            if not task.cancelled() and task.exception() is not None:
                # 마감 직전에 스스로 실패했다 — 그 오류가 원인이다.
                task.result()
            raise TimeoutError(f"{limit:g}초 안에 끝나지 않았다")
        logger.warning("실행을 포기했다 — %.1f초 경과, 취소 후 %gs 유예에도 끝나지 않았다",
                       time.monotonic() - started, grace)
        raise TimeoutError(f"{limit:g}초 안에 끝나지 않았다")
    except asyncio.CancelledError:
        # 호출자가 취소됐다 — 작업도 함께 취소한다.
        task.cancel()
        raise
