"""챗봇 구조화 응답이 Sonnet 5.5 가 거절하는 「도구 호출 강제」를 쓰지 않는다.

langchain-anthropic 의 `with_structured_output` 기본은 `function_calling` 이고, 그 방식은
`tool_choice={"type": "tool"}` 로 스키마 이름의 도구 호출을 강제한다. Sonnet 5.5 는 그 요청을
400 으로 거절한다 — 편집기 쪽은 develop 0cc35bb 가 같은 이유로 고쳤고, 챗봇 워크플로
(`answer_flow.py`)는 develop 에 없던 코드라 그 수정을 받지 못했다.

네트워크 없이 본다: 묶인 요청 인자(`_ChatModelBinding.kwargs`)에 `tool_choice` 가 없고
네이티브 JSON 스키마(`output_config.format`)가 실리는지.
"""

from __future__ import annotations

from langchain_anthropic import ChatAnthropic

from wiki_api.answer_flow import structured
from wiki_api.answer_guide import Material, draft_schema, plan_schema

from tests.fake_models import ScriptedChatModel


def _bound_kwargs(runnable) -> dict:
    return runnable.first.kwargs


def _sonnet() -> ChatAnthropic:
    return ChatAnthropic(model="claude-sonnet-5-5", api_key="test-key")


def test_고르기_단계는_도구_호출을_강제하지_않고_JSON_스키마로_묶는다():
    kwargs = _bound_kwargs(structured(_sonnet(), plan_schema({"ALL": {"101", "102"}})))

    assert "tool_choice" not in kwargs
    assert kwargs["output_config"]["format"]["type"] == "json_schema"


def test_답_단계도_도구_호출을_강제하지_않고_JSON_스키마로_묶는다():
    shown = [Material(kind="wiki", id="101", title="휴가 규정", body="연차는 15일이다.")]

    kwargs = _bound_kwargs(structured(_sonnet(), draft_schema(shown)))

    assert "tool_choice" not in kwargs
    assert kwargs["output_config"]["format"]["type"] == "json_schema"


def test_고른_위키_번호_제약이_스키마에_남는다():
    """좁힌 응답 스키마(55c1449)가 네이티브 스키마로 바뀌면서 사라지지 않는다."""
    schema = _bound_kwargs(structured(_sonnet(), plan_schema({"ALL": {"101", "102"}})))[
        "output_config"]["format"]["schema"]

    assert {"101", "102"} <= set(_enum_values(schema))


def test_가짜_모델은_기존_경로를_그대로_탄다():
    """`method` 인자를 모르는 모델(가짜·기본 구현)에는 넘기지 않는다."""
    structured(ScriptedChatModel(messages=iter([])), plan_schema({"ALL": {"101"}}))


def _enum_values(node) -> list:
    if isinstance(node, dict):
        found = list(node.get("enum") or [])
        for value in node.values():
            found += _enum_values(value)
        return found
    if isinstance(node, list):
        return [v for item in node for v in _enum_values(item)]
    return []
