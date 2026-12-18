"""편집 에이전트는 지침을 시스템 프롬프트로 받고 deepagents 기본 껍데기를 쓰지 않는다 (점검 항목 5).

deepagents 로 만들면 시스템 프롬프트에 영어 기본 문구(`BASE_AGENT_PROMPT`)와 쓸 수 없는
도구(`write_todos`·`read_file`)의 안내가 붙고, 지침은 `guide` 도구 뒤에 있어 실행마다 첫 모델
호출을 그것을 부르는 데 쓴다. langchain `create_agent` 로 직접 만들어 지침을 시스템 프롬프트에
두고, 미들웨어 목록과 순서는 그대로 둔다 — 그것을 여기서 고정한다.
"""

from langchain_core.messages import AIMessage, SystemMessage

from agent_runtime.call_deadline import CallDeadlineMiddleware, ModelTimeouts
from agent_runtime.deep_agents import (IN_PROCESS_TOOLS, MAX_TURNS, AgentReport,
                                       DeepAgentsRuntime)
from agent_runtime.turn_budget import TurnBudgetMiddleware
from tests.fake_models import ScriptedChatModel
from wiki_mcp.tools.guide import GUIDE_TEXT

DEEPAGENTS_SCAFFOLDING = ("write_todos", "read_file", "write_file",
                          "All file paths must start with a /")


class _RecordingModel(ScriptedChatModel):
    """받은 메시지와 결합된 도구 이름을 적어 둔다 — 모델이 실제로 보는 것을 확인하려고."""

    requests: list = []
    bound: list = []

    def bind_tools(self, tools, **kwargs):  # noqa: ARG002
        self.bound.append([_tool_name(t) for t in tools])
        return self

    async def _agenerate(self, messages, *args, **kwargs):
        self.requests.append(list(messages))
        return await super()._agenerate(messages, *args, **kwargs)


def _tool_name(tool) -> str:
    if isinstance(tool, dict):
        return tool.get("name") or tool.get("function", {}).get("name", "")
    return getattr(tool, "name", "")


def _script():
    return iter([
        AIMessage(content="", tool_calls=[
            {"name": "search", "args": {"mode": "list"}, "id": "s1"}]),
        AIMessage(content="", tool_calls=[{
            "name": "AgentReport", "args": {"summary": "반영했습니다."}, "id": "r1"}]),
    ])


async def _run(tmp_path, model):
    from wiki_mcp.vaultfs import LocalVaultFS

    scope_id = await LocalVaultFS.open(tmp_path, "D1", "job-1")
    fs = LocalVaultFS("D1", "job-1")
    rt = DeepAgentsRuntime(model="openai:gpt-4o-mini", chat_model=model,
                           timeouts=ModelTimeouts())
    try:
        return await rt.arun("지시문", fs=fs, scope_id=scope_id, root=tmp_path,
                             scope_key="D1", job_id="job-1", timeout=20)
    finally:
        await LocalVaultFS.close()


async def test_system_prompt_is_the_guide_without_deepagents_scaffolding(tmp_path):
    model = _RecordingModel(requests=[], bound=[], messages=_script())
    run = await _run(tmp_path, model)

    assert run.error is None, run.error
    system = model.requests[0][0]
    assert isinstance(system, SystemMessage)
    assert GUIDE_TEXT in system.text
    for phrase in DEEPAGENTS_SCAFFOLDING:
        assert phrase not in system.text, phrase


async def test_editor_tools_have_no_guide(tmp_path):
    model = _RecordingModel(requests=[], bound=[], messages=_script())
    run = await _run(tmp_path, model)

    assert run.error is None, run.error
    # 구조 응답 프로필이 없는 모델에서는 스키마 이름의 도구가 하나 더 붙는다.
    # 압축이 버린 대화 이력을 되읽는 도구(develop S15P11B106-289)도 함께 묶인다.
    bound = set(model.bound[0]) - {"AgentReport"}
    assert "guide" not in bound
    assert "guide" not in IN_PROCESS_TOOLS
    assert bound == set(IN_PROCESS_TOOLS) | {"read_conversation_history"}


async def test_middleware_stack_keeps_its_order_with_prompt_caching_innermost(
        tmp_path, monkeypatch):
    import langchain.agents
    from deepagents.middleware.summarization import SummarizationMiddleware
    from langchain.agents.middleware import (ModelCallLimitMiddleware,
                                             ModelRetryMiddleware)
    from langchain_anthropic.middleware import AnthropicPromptCachingMiddleware

    real = langchain.agents.create_agent
    seen = {}

    def recording_create_agent(*args, **kwargs):
        seen.update(kwargs)
        return real(*args, **kwargs)

    monkeypatch.setattr(langchain.agents, "create_agent", recording_create_agent)
    run = await _run(tmp_path, ScriptedChatModel(messages=_script()))

    assert run.error is None, run.error
    stack = seen["middleware"]
    assert [type(m) for m in stack][1:] == [
        ModelRetryMiddleware, CallDeadlineMiddleware, ModelCallLimitMiddleware,
        TurnBudgetMiddleware, AnthropicPromptCachingMiddleware]
    summarize, _retry, _deadline, limit, budget, cache = stack
    assert isinstance(summarize, SummarizationMiddleware)
    assert summarize._lc_helper.trigger == ("tokens", 100_000)
    assert summarize._lc_helper.keep == ("tokens", 20_000)
    assert limit.run_limit == MAX_TURNS and limit.exit_behavior == "error"
    assert budget.max_turns == MAX_TURNS
    assert cache.unsupported_model_behavior == "ignore"
    # 스키마를 그대로 넘겨 모델 프로필이 방식을 고르게 한다 — `ToolStrategy` 로 도구 호출을
    # 강제하면 Sonnet 5.5 가 거부한다 (develop 0cc35bb).
    assert seen["response_format"] is AgentReport
    assert seen["system_prompt"] == GUIDE_TEXT


async def test_fake_model_run_returns_the_structured_report(tmp_path):
    run = await _run(tmp_path, ScriptedChatModel(messages=_script()))

    assert run.error is None, run.error
    assert run.text == "반영했습니다."
    assert run.tool_calls == {"search": 1}
    assert run.turns == 2


def test_instructions_no_longer_send_the_agent_to_the_guide_tool():
    """지침이 이미 시스템 프롬프트에 있다 — 「`guide` 를 먼저 불러」는 한 턴을 버리게 한다."""
    from agent_runtime.base import (edit_instruction, ingest_instruction,
                                    reconcile_instruction)

    texts = [
        ingest_instruction("sources/1/parsed/content.md", "D1"),
        reconcile_instruction("sources/1/parsed/content.md", "D1",
                              "document_removed", []),
        edit_instruction("pages/a.md", "D1", "고쳐 줘", []),
    ]
    for text in texts:
        assert "`guide`" not in text
        assert "먼저 불러" not in text
