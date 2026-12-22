"""남은 모델 호출 횟수 알림 — 도구 결과 꼬리말로 붙여 상태에 남기고, 요청 접두를 깨지 않는다.

꼬리말이 요청 끝의 일회성 메시지면 캐시 중단점(마지막 블록)이 매번 버려지는 메시지에
찍혀 이전 기록을 캐시에서 읽을 수 없다. 그래서 「연속한 두 요청의 접두가 같다」를 고정한다.
"""

from types import SimpleNamespace

from langchain_core.messages import AIMessage, HumanMessage, ToolMessage

from agent_runtime.call_deadline import ModelTimeouts
from agent_runtime.deep_agents import DeepAgentsRuntime
from agent_runtime.turn_budget import TurnBudgetMiddleware
from tests.fake_models import ScriptedChatModel


async def _tool_result(mw, state, content="결과"):
    request = SimpleNamespace(state=state, tool_call={"name": "read", "id": "t1"})

    async def handler(_req):
        return ToolMessage(content, tool_call_id="t1")

    return await mw.awrap_tool_call(request, handler)


async def test_note_follows_the_tool_result_with_the_remaining_calls():
    out = await _tool_result(TurnBudgetMiddleware(25),
                             {"messages": [], "run_model_call_count": 1})
    assert out.content.startswith("결과")
    assert "[남은 모델 호출 24회 / 상한 25회]" in out.content


async def test_count_comes_from_graph_state_not_from_ai_messages():
    """요약(compaction)이 AIMessage 를 지워도 호출 수는 그래프 상태에 남는다."""
    state = {"messages": [HumanMessage("요약된 앞부분"), AIMessage("a")],
             "run_model_call_count": 7}
    out = await _tool_result(TurnBudgetMiddleware(25), state)
    assert "[남은 모델 호출 18회 / 상한 25회]" in out.content


async def test_remaining_never_goes_below_zero():
    out = await _tool_result(TurnBudgetMiddleware(25),
                             {"messages": [], "run_model_call_count": 30})
    assert "[남은 모델 호출 0회 / 상한 25회]" in out.content


async def test_block_list_content_gets_a_text_block():
    request = SimpleNamespace(state={"run_model_call_count": 2}, tool_call={})

    async def handler(_req):
        return ToolMessage([{"type": "text", "text": "본문"}], tool_call_id="t1")

    out = await TurnBudgetMiddleware(25).awrap_tool_call(request, handler)
    assert out.content[0] == {"type": "text", "text": "본문"}
    assert "[남은 모델 호출 23회 / 상한 25회]" in out.content[-1]["text"]


class _RecordingModel(ScriptedChatModel):
    """받은 메시지 목록을 호출마다 적어 둔다 — 실제 요청 접두를 비교하려고."""

    requests: list = []

    async def _agenerate(self, messages, *args, **kwargs):
        self.requests.append(list(messages))
        return await super()._agenerate(messages, *args, **kwargs)


def _shape(messages):
    return [(type(m).__name__, m.content if isinstance(m.content, str) else repr(m.content))
            for m in messages]


async def test_consecutive_requests_share_the_previous_request_as_prefix(tmp_path):
    from wiki_mcp.vaultfs import LocalVaultFS

    model = _RecordingModel(requests=[], messages=iter([
        AIMessage(content="", tool_calls=[{"name": "search", "args": {"mode": "list"}, "id": "s0"}]),
        AIMessage(content="", tool_calls=[{"name": "search", "args": {"mode": "list"}, "id": "s1"}]),
        AIMessage(content="", tool_calls=[{
            "name": "AgentReport", "args": {"summary": "반영했습니다."}, "id": "r1"}]),
    ]))
    scope_id = await LocalVaultFS.open(tmp_path, "D1", "job-1")
    fs = LocalVaultFS("D1", "job-1")
    rt = DeepAgentsRuntime(model="openai:gpt-4o-mini", chat_model=model,
                           timeouts=ModelTimeouts())
    try:
        run = await rt.arun("지침", fs=fs, scope_id=scope_id, root=tmp_path,
                            scope_key="D1", job_id="job-1", timeout=20)
    finally:
        await LocalVaultFS.close()

    assert run.error is None, run.error
    assert len(model.requests) == 3
    for before, after in zip(model.requests, model.requests[1:]):
        assert _shape(after[:len(before)]) == _shape(before)
    # 두 번째 요청의 마지막 블록은 첫 호출의 도구 결과이고, 꼬리말을 들고 있다.
    last = model.requests[1][-1]
    assert isinstance(last, ToolMessage)
    assert "[남은 모델 호출 24회 / 상한 25회]" in last.content
    assert "[남은 모델 호출 23회 / 상한 25회]" in model.requests[2][-1].content


async def test_the_note_orders_a_report_only_call_when_two_or_fewer_remain():
    """보고(`AgentReport`)도 모델 호출 하나다 — 0 에서 부르면 상한에 걸려 업로드가 실패한다."""
    near = await _tool_result(TurnBudgetMiddleware(25),
                              {"messages": [], "run_model_call_count": 23})
    assert "[남은 모델 호출 2회 / 상한 25회]" in near.content
    assert "다음 호출에서 `AgentReport`로 보고만 한다" in near.content
    far = await _tool_result(TurnBudgetMiddleware(25),
                             {"messages": [], "run_model_call_count": 22})
    assert "AgentReport" not in far.content


def test_an_empty_report_summary_fails_validation():
    import pytest
    from pydantic import ValidationError

    from agent_runtime.deep_agents import AgentReport

    with pytest.raises(ValidationError):
        AgentReport(summary="")


async def test_the_fallback_reply_reads_block_list_content_as_text(tmp_path):
    """구조 응답이 없을 때 마지막 메시지가 블록 목록이어도 파이썬 리스트 문자열이 새지 않는다."""
    from wiki_mcp.vaultfs import LocalVaultFS

    model = ScriptedChatModel(messages=iter([
        AIMessage(content=[{"type": "text", "text": "반영했습니다."}])]))
    scope_id = await LocalVaultFS.open(tmp_path, "D1", "job-1")
    fs = LocalVaultFS("D1", "job-1")
    rt = DeepAgentsRuntime(model="openai:gpt-4o-mini", chat_model=model,
                           timeouts=ModelTimeouts())
    try:
        run = await rt.arun("지침", fs=fs, scope_id=scope_id, root=tmp_path,
                            scope_key="D1", job_id="job-1", timeout=20)
    finally:
        await LocalVaultFS.close()

    assert run.error is None, run.error
    assert run.text == "반영했습니다."
