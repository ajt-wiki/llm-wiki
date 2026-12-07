"""에이전트 모델 재시도 — 일시 오류는 한 번, 응답 없이 멈춘 호출은 실행당 한 번(시간이 남을 때),
호출 상한(600초)을 넘긴 호출은 재시도하지 않는다.

SDK 는 `APITimeoutError` 도 재시도한다(연결 오류의 하위 클래스). 그래서 SDK 재시도는 끄고
`ModelRetryMiddleware` 가 일시 오류 판정으로 한 번만 다시 한다.
"""

import asyncio
import time

import anthropic
import httpx
import pytest
from langchain_core.messages import AIMessage

from agent_runtime.call_deadline import ModelCallTimeout, ModelTimeouts
from agent_runtime.deep_agents import DeepAgentsRuntime
from tests.fake_models import ScriptedChatModel

_REQUEST = httpx.Request("POST", "http://gms.example/v1/messages")


def _status_error(cls, code):
    return cls("boom", response=httpx.Response(code, request=_REQUEST), body=None)


class _FlakyModel(ScriptedChatModel):
    """처음 `fail_times` 번은 `error` 를 던지고 그다음엔 대본대로 답한다."""

    error: object = None
    fail_times: int = 1
    calls: int = 0

    async def _agenerate(self, *args, **kwargs):
        self.calls += 1
        if self.calls <= self.fail_times:
            raise self.error
        return await super()._agenerate(*args, **kwargs)


class _HangModel(ScriptedChatModel):
    calls: int = 0

    async def _agenerate(self, *args, **kwargs):
        self.calls += 1
        await asyncio.sleep(30)


def _sse_error(kind):
    return anthropic.APIStatusError(
        "boom", response=httpx.Response(200, request=_REQUEST),
        body={"type": "error", "error": {"type": kind, "message": "x"}})


def _answer():
    return AIMessage(content="", tool_calls=[{
        "name": "AgentReport", "args": {"summary": "고쳤습니다."}, "id": "c1"}])


async def _arun(tmp_path, model, call_seconds=600.0, idle_seconds=1.0):
    from wiki_mcp.vaultfs import LocalVaultFS

    scope_id = await LocalVaultFS.open(tmp_path, "D1", "job-1")
    fs = LocalVaultFS("D1", "job-1")
    rt = DeepAgentsRuntime(model="openai:gpt-4o-mini", chat_model=model,
                           timeouts=ModelTimeouts(call_seconds=call_seconds,
                                                  idle_seconds=idle_seconds))
    try:
        return await rt.arun("지침", fs=fs, scope_id=scope_id, root=tmp_path,
                             scope_key="D1", job_id="job-1", timeout=20)
    finally:
        await LocalVaultFS.close()


def test_agent_model_has_no_sdk_retries(tmp_path):
    from deepagents.backends import FilesystemBackend

    rt = DeepAgentsRuntime(model="anthropic:claude-sonnet-4-6",
                           credentials={"anthropic": ("k", "http://x")})
    assert rt._chat_model().max_retries == 0
    mw = rt._summarization_middleware(
        FilesystemBackend(root_dir=str(tmp_path), virtual_mode=True))
    assert mw.model.max_retries == 0


async def test_retry_middleware_retries_a_5xx_once(tmp_path):
    model = _FlakyModel(messages=iter([_answer()]),
                        error=_status_error(anthropic.InternalServerError, 500))
    run = await _arun(tmp_path, model)
    assert run.error is None, run.error
    assert model.calls == 2


async def test_a_retried_call_does_not_consume_an_extra_turn(tmp_path):
    """재시도는 모델 호출 하나 안에서 일어나므로 턴(상한 카운트)을 더 쓰지 않는다."""
    model = _FlakyModel(messages=iter([_answer()]),
                        error=_status_error(anthropic.InternalServerError, 500))
    run = await _arun(tmp_path, model)
    assert run.turns == 1


async def test_a_second_transient_error_is_not_retried_again(tmp_path):
    model = _FlakyModel(messages=iter([_answer()]), fail_times=5,
                        error=_status_error(anthropic.InternalServerError, 500))
    run = await _arun(tmp_path, model)
    assert run.error and "InternalServerError" in run.error
    assert model.calls == 2


async def test_timeout_is_not_retried(tmp_path):
    model = _HangModel(messages=iter([_answer()]))
    started = time.monotonic()
    run = await _arun(tmp_path, model, call_seconds=0.3)
    assert time.monotonic() - started < 2 * 0.3 + 1.0
    assert run.error and "모델 호출" in run.error
    assert model.calls == 1


_STALLS = [
    anthropic.APITimeoutError(request=_REQUEST),
    # 응답 머리가 온 뒤 스트림이 멈추면 SDK 가 감싸지 않은 httpx 예외가 그대로 올라온다.
    httpx.ReadTimeout("stalled", request=_REQUEST),
]


@pytest.mark.parametrize("error", _STALLS, ids=["api-timeout", "stalled-stream"])
async def test_a_stalled_call_is_retried_once(tmp_path, error):
    """응답 없이 멈춘 호출 하나 때문에 작업 전체가 실패하지 않는다 (`hang-nth1` 실측: 첫 호출만 멈추고
    뒤는 정상인데 2분 만에 실패했다). 시간이 남으면 한 번 다시 보낸다."""
    model = _FlakyModel(messages=iter([_answer()]), error=error)
    run = await _arun(tmp_path, model)
    assert run.error is None, run.error
    assert model.calls == 2


async def test_a_second_stall_in_the_same_run_is_not_retried(tmp_path):
    """멈춘 호출 재시도는 실행당 한 번이다 — 계속 멈추는 게이트웨이(`hang-all`)에서 시간을 두 배로 쓰지
    않게. 일시 오류 재시도(호출마다 한 번)와 따로 센다."""
    model = _FlakyModel(messages=iter([_answer()]), fail_times=5,
                        error=anthropic.APITimeoutError(request=_REQUEST))
    run = await _arun(tmp_path, model)
    assert run.error and "APITimeoutError" in run.error
    assert model.calls == 2


async def test_a_stall_is_not_retried_without_time_for_another_wait(tmp_path):
    """다시 보낸 호출도 무응답 한도만큼 기다릴 수 있고 그 뒤 작업도 남아야 한다 — 남은 시간이 무응답 한도의
    두 배보다 적으면 다시 보내지 않는다(실행 한도 20초, 무응답 한도 120초)."""
    model = _FlakyModel(messages=iter([_answer()]),
                        error=anthropic.APITimeoutError(request=_REQUEST))
    run = await _arun(tmp_path, model, idle_seconds=120.0)
    assert run.error and "APITimeoutError" in run.error
    assert model.calls == 1


@pytest.mark.parametrize("error", _STALLS, ids=["api-timeout", "stalled-stream"])
async def test_a_silent_model_is_reported_as_the_timeout_stage(tmp_path, error):
    """무응답 한도에 걸린 호출은 시작 실패·일반 오류가 아니라 시간 초과 단계다 — 다시 보낸 호출까지 멈춘 경우."""
    from wiki_api.errors import FailureStage
    from wiki_api.session import failure_stage_for_error

    model = _FlakyModel(messages=iter([_answer()]), error=error, fail_times=2)
    run = await _arun(tmp_path, model, idle_seconds=120.0 / 120)
    assert failure_stage_for_error(run.error) == FailureStage.AGENT_TIMEOUT, run.error
    assert "1초" in run.error              # 무엇이 발동했는가: 청크 사이 무응답 한도
    assert model.calls == 2


async def test_retry_gets_a_fresh_per_call_deadline(tmp_path):
    """재시도가 마감 안쪽이면 두 시도가 한 상한을 나눠 쓴다. 바깥이어야 시도마다 새 상한이다."""
    class SlowThenFail(_FlakyModel):
        async def _agenerate(self, *args, **kwargs):
            self.calls += 1
            if self.calls == 1:
                await asyncio.sleep(0.2)
                raise self.error
            await asyncio.sleep(0.2)
            return await ScriptedChatModel._agenerate(self, *args, **kwargs)

    model = SlowThenFail(messages=iter([_answer()]),
                         error=_status_error(anthropic.InternalServerError, 500))
    run = await _arun(tmp_path, model, call_seconds=0.3)
    assert run.error is None, run.error
    assert model.calls == 2


@pytest.mark.parametrize("exc,expected", [
    (_status_error(anthropic.InternalServerError, 500), True),
    (_status_error(anthropic.RateLimitError, 429), True),
    (_status_error(anthropic.APIStatusError, 503), True),
    (_status_error(anthropic.BadRequestError, 400), False),
    (anthropic.APIConnectionError(request=_REQUEST), True),
    (anthropic.APITimeoutError(request=_REQUEST), False),
    (ModelCallTimeout(1), False),
    (TimeoutError(), False),
    (ValueError("x"), False),
    # 스트리밍이 시작된 뒤 오는 SSE `error` 이벤트는 상태 200 의 `APIStatusError` 로 온다
    # (`anthropic/_streaming.py` → `_make_status_error`). 종류로 가른다.
    (_sse_error("overloaded_error"), True),
    (_sse_error("api_error"), True),
    (_sse_error("invalid_request_error"), False),
    (anthropic.APIStatusError("boom", response=httpx.Response(200, request=_REQUEST),
                              body="not json"), False),
])
def test_transient_classifier(exc, expected):
    from agent_runtime.transient import is_transient_model_error

    assert is_transient_model_error(exc) is expected


async def test_without_streaming_the_wait_is_the_call_limit(tmp_path):
    """스트리밍을 끄면 SDK 가 기다리는 시간은 무응답 한도가 아니라 호출 상한이다. 남은 시간도 그것으로
    잰다 — 실행 한도 20초에 호출 상한 600초면 다시 보내지 않는다."""
    from wiki_mcp.vaultfs import LocalVaultFS

    model = _FlakyModel(messages=iter([_answer()]),
                        error=anthropic.APITimeoutError(request=_REQUEST))
    scope_id = await LocalVaultFS.open(tmp_path, "D1", "job-1")
    rt = DeepAgentsRuntime(model="openai:gpt-4o-mini", chat_model=model,
                           timeouts=ModelTimeouts(call_seconds=600.0, idle_seconds=1.0,
                                                  streaming=False))
    try:
        run = await rt.arun("지침", fs=LocalVaultFS("D1", "job-1"), scope_id=scope_id,
                            root=tmp_path, scope_key="D1", job_id="job-1", timeout=20)
    finally:
        await LocalVaultFS.close()
    assert model.calls == 1, run.error
