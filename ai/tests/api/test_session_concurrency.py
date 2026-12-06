"""위키 세션의 순서 규칙: 같은 범위는 차례로, 다른 범위는 동시에 4건까지 (설계 W3·§8.1).

하이드레이션은 `test_federated_session.py` 와 같은 MockTransport 로 가짜다. 재는 것은
`async with` 본문 안에 동시에 몇 개가 있었느냐다.
"""

import asyncio
import itertools

import httpx
import pytest

from wiki_api import session as session_module
from wiki_api.errors import InternalError
from wiki_api.session import WikiSession

from .test_federated_session import InProcessRuntime, make_handler

# 전역 제약의 「동시 위키 작업 4건」.
LIMIT = 4
_job_ids = itertools.count(1)


@pytest.fixture(autouse=True)
def _fresh_gates(monkeypatch):
    """모듈 전역 `Semaphore`·`Lock` 은 처음 기다린 이벤트 루프에 묶인다.

    pytest-asyncio 는 테스트마다 루프를 새로 만든다. 이 파일의 테스트는 일부러 기다리게
    만들므로, 공용 객체를 쓰면 다음 테스트가 「다른 루프에 묶였다」로 깨진다.
    """
    monkeypatch.setattr(session_module, "_SLOTS", asyncio.Semaphore(LIMIT), raising=False)
    monkeypatch.setattr(session_module, "_SCOPE_LOCKS", {}, raising=False)


def _session(scope: str, **handler_overrides) -> WikiSession:
    return WikiSession(
        scope_key=scope, job_id=f"job-{next(_job_ids)}", runtime=InProcessRuntime(),
        wiki_capability="cap-1", scope_version=47,
        backend_base_url="http://backend.test",
        query_transport=httpx.MockTransport(make_handler(pages=[], **handler_overrides)))


class Probe:
    """본문 안에 있는 세션 수와 출입 순서를 적는다."""

    def __init__(self):
        self.inside = 0
        self.most_inside = 0
        self.events: list[tuple[str, str]] = []

    async def hold(self, scope: str, seconds: float = 0.3) -> None:
        async with _session(scope):
            self.inside += 1
            self.most_inside = max(self.most_inside, self.inside)
            self.events.append(("enter", scope))
            await asyncio.sleep(seconds)
            self.events.append(("exit", scope))
            self.inside -= 1


async def test_the_limit_is_four():
    assert session_module.MAX_CONCURRENT_WIKI_SESSIONS == LIMIT


async def test_same_scope_sessions_run_one_after_another():
    probe = Probe()

    await asyncio.wait_for(asyncio.gather(probe.hold("D1"), probe.hold("D1")), timeout=5)

    assert [kind for kind, _ in probe.events] == ["enter", "exit", "enter", "exit"]
    assert probe.most_inside == 1


async def test_different_scopes_run_at_the_same_time():
    probe = Probe()

    await asyncio.wait_for(asyncio.gather(probe.hold("D1"), probe.hold("D2")), timeout=5)

    assert probe.most_inside == 2


async def test_fifth_session_waits_for_a_free_slot():
    probe = Probe()
    scopes = ["D1", "D2", "D3", "D4", "D5"]

    await asyncio.wait_for(asyncio.gather(*(probe.hold(s) for s in scopes)), timeout=5)

    assert probe.most_inside == LIMIT
    assert sorted(s for kind, s in probe.events if kind == "enter") == scopes


async def test_a_request_waiting_for_its_scope_does_not_hold_a_slot():
    """범위 잠금을 먼저 잡는 이유. 바쁜 범위를 기다리는 요청이 칸을 잡으면 다른 범위가 굶는다."""
    probe = Probe()
    first = asyncio.create_task(probe.hold("D1", seconds=0.6))
    await asyncio.sleep(0.05)
    waiting = asyncio.create_task(probe.hold("D1", seconds=0.01))
    await asyncio.sleep(0.05)

    # D1 하나가 안에 있고 하나가 기다린다. 남은 세 칸은 다른 범위가 모두 쓸 수 있어야 한다.
    others = [asyncio.create_task(probe.hold(s, seconds=0.2)) for s in ("D2", "D3", "D4")]
    await asyncio.sleep(0.1)
    assert probe.inside == LIMIT

    await asyncio.wait_for(asyncio.gather(first, waiting, *others), timeout=5)


async def test_a_cancelled_waiter_leaves_the_scope_usable():
    """기다리다 끊긴 요청(클라이언트가 연결을 닫음)이 잠금이나 칸을 남기지 않는다."""
    probe = Probe()
    first = asyncio.create_task(probe.hold("D1", seconds=0.2))
    await asyncio.sleep(0.05)
    waiting = asyncio.create_task(probe.hold("D1"))
    await asyncio.sleep(0.05)
    waiting.cancel()
    with pytest.raises(asyncio.CancelledError):
        await waiting
    await first

    await asyncio.wait_for(probe.hold("D1", seconds=0.01), timeout=1)
    assert not session_module._SCOPE_LOCKS["D1"].locked()
    assert session_module._SLOTS._value == LIMIT


async def test_a_failed_entry_gives_back_its_slot_and_scope():
    """하이드레이션이 실패한 세션은 `__aexit__` 가 불리지 않는다 — `__aenter__` 가 놓아야 한다."""
    for _ in range(LIMIT + 1):
        session = _session("D1", list_version=99)    # 버전 어긋남 → scope_changed
        with pytest.raises(InternalError):
            await session.__aenter__()

    assert not session_module._SCOPE_LOCKS["D1"].locked()
    assert session_module._SLOTS._value == LIMIT

    probe = Probe()
    await asyncio.wait_for(
        asyncio.gather(*(probe.hold(s) for s in ("D1", "D2", "D3", "D4"))), timeout=5)
    assert probe.most_inside == LIMIT
