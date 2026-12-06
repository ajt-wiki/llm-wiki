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


async def test_an_inner_timeout_error_is_not_reported_as_our_cap():
    """상한이 발동하지 않았는데 안쪽이 낸 `TimeoutError` 는 `ModelCallTimeout` 이 아니다."""
    from agent_runtime.call_deadline import ModelCallTimeout

    async def inner_timeout(_request):
        raise TimeoutError("안쪽")

    with pytest.raises(TimeoutError) as raised:
        await CallDeadlineMiddleware(5.0).awrap_model_call(object(), inner_timeout)
    assert not isinstance(raised.value, ModelCallTimeout)


async def test_our_cap_is_reported_as_model_call_timeout():
    from agent_runtime.call_deadline import ModelCallTimeout

    async def hang(_request):
        await asyncio.sleep(10)

    with pytest.raises(ModelCallTimeout):
        await CallDeadlineMiddleware(0.1).awrap_model_call(object(), hang)


def _hanging_model():
    """모델 호출이 영원히 돌아오지 않는 가짜. `chat_model=` 주입 지점에 끼운다."""
    import asyncio as _asyncio

    from tests.fake_models import ScriptedChatModel
    from langchain_core.messages import AIMessage

    class Hang(ScriptedChatModel):
        async def _agenerate(self, *args, **kwargs):
            await _asyncio.sleep(30)
            raise AssertionError("여기까지 오면 안 된다")

    return Hang(messages=iter([AIMessage(content="끝")]))


def _runtime(call_seconds):
    from agent_runtime.call_deadline import ModelTimeouts
    from agent_runtime.deep_agents import DeepAgentsRuntime

    return DeepAgentsRuntime(model="openai:gpt-4o-mini", chat_model=_hanging_model(),
                             timeouts=ModelTimeouts(call_seconds=call_seconds))


async def test_arun_with_tools_is_cut_by_the_per_call_cap_not_the_run_limit():
    """미들웨어가 붙어 있지 않으면 run limit(20초)까지 가서 이 테스트가 실패한다."""
    from agent_runtime.call_deadline import ModelCallTimeout

    started = time.monotonic()
    with pytest.raises(ModelCallTimeout) as raised:
        await _runtime(0.3).arun_with_tools(
            "지침", "질문", tools=[], max_turns=5, timeout=20)
    assert time.monotonic() - started < 5
    # 챗봇은 `except TimeoutError` 로 AGENT_TIMED_OUT 에 매핑한다 (`wiki_api/answer.py`).
    assert isinstance(raised.value, TimeoutError)


async def test_arun_reports_the_per_call_cap_with_its_own_message(tmp_path):
    from wiki_api.session import failure_stage_for_error
    from wiki_api.errors import FailureStage
    from wiki_mcp.vaultfs import LocalVaultFS

    scope_id = await LocalVaultFS.open(tmp_path, "D1", "job-1")
    fs = LocalVaultFS("D1", "job-1")
    try:
        started = time.monotonic()
        run = await _runtime(0.3).arun(
            "지침", fs=fs, scope_id=scope_id, root=tmp_path, scope_key="D1",
            job_id="job-1", timeout=20)
        assert time.monotonic() - started < 5
        assert run.error and "모델 호출" in run.error
        assert "20초" not in run.error
        assert run.error.count("0.3초") == 1, run.error   # 초를 한 번만 말한다
        assert failure_stage_for_error(run.error) == FailureStage.AGENT_TIMEOUT
    finally:
        await LocalVaultFS.close()
