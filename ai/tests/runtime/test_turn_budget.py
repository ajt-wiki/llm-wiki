"""남은 모델 호출 횟수 알림 — 시스템 프롬프트(캐시 접두)와 그래프 상태는 건드리지 않는다."""

from types import SimpleNamespace

from langchain_core.messages import AIMessage, HumanMessage, ToolMessage

from agent_runtime.turn_budget import TurnBudgetMiddleware


class _Request:
    """`ModelRequest` 의 이 테스트에 필요한 부분만 흉내 낸 요청. `override` 는 복사본을 낸다."""

    def __init__(self, messages, system_prompt):
        self.messages = messages
        self.system_prompt = system_prompt

    def override(self, **changes):
        return _Request(changes.get("messages", self.messages),
                        changes.get("system_prompt", self.system_prompt))


async def _send(mw, request):
    seen = []

    async def handler(req):
        seen.append(req)
        return "ok"

    assert await mw.awrap_model_call(request, handler) == "ok"
    return seen[0]


async def test_note_counts_down_and_leaves_system_prompt_alone():
    req = _Request([HumanMessage("일"), AIMessage("a"), ToolMessage("t", tool_call_id="1")], "SYS")
    sent = await _send(TurnBudgetMiddleware(25), req)
    assert sent.system_prompt == "SYS"
    assert "남은 모델 호출 24회 / 상한 25회" in sent.messages[-1].content
    assert isinstance(sent.messages[-1], HumanMessage)
    assert len(req.messages) == 3            # 원래 요청(상태)은 그대로


async def test_first_call_reports_full_budget():
    sent = await _send(TurnBudgetMiddleware(25), _Request([HumanMessage("일")], "SYS"))
    assert "남은 모델 호출 25회 / 상한 25회" in sent.messages[-1].content


async def test_remaining_never_goes_below_zero():
    msgs = [HumanMessage("일")] + [AIMessage("a")] * 30
    sent = await _send(TurnBudgetMiddleware(25), _Request(msgs, "SYS"))
    assert "남은 모델 호출 0회" in sent.messages[-1].content
