"""라이브러리가 아직 모르는 새 Anthropic 모델(Sonnet 5.5)로도 위키 작업이 돈다.

**실측 (2026-12-18, 로컬 job 3).** `AI_MODEL=anthropic:claude-sonnet-5-5` 로 켜고 자료 하나를
다시 읽히자 2초 만에 400 으로 끝났다:

    tool_choice: type "tool" and "any" are not supported for this model.

원인은 둘이다.

1. 위키 작업은 마지막 보고를 `ToolStrategy(AgentReport)` 로 받는다 — 「이 도구로 답하라」고
   강제하는 방식이다. Sonnet 5.5 는 그 강제를 받지 않는다.
2. `langchain-anthropic` 이 5.5 를 몰라 모델 정보가 비어 있다. 그래서 한 번 출력이
   4,096 토큰으로 떨어지고(4.6 은 128,000), 구조화 출력 지원 여부도 몰라 질문 답변
   쪽까지 강제 방식으로 간다.

돈이 드는 호출은 하지 않는다 — 모델 객체를 만들기만 하거나 가짜 모델을 쓴다.
"""

import tempfile
from pathlib import Path

import pytest

pytest.importorskip("deepagents")

from langchain_core.callbacks import CallbackManagerForLLMRun  # noqa: E402
from langchain_core.language_models import BaseChatModel  # noqa: E402
from langchain_core.outputs import ChatResult  # noqa: E402

from agent_runtime.deep_agents import DeepAgentsRuntime  # noqa: E402

from .test_turn_limit import ScopelessFS  # noqa: E402

CREDENTIALS = {"anthropic": ("test-key", "")}


def _chat_model(model: str):
    return DeepAgentsRuntime(model=model, credentials=CREDENTIALS)._chat_model(30)


def test_라이브러리가_모르는_5_5도_출력_한도가_4096으로_줄지_않는다():
    """4,096 이면 위키 쪽 하나를 쓰는 도중에 잘린다. 4.6 과 같은 128,000 이어야 한다."""
    assert _chat_model("anthropic:claude-sonnet-5-5").max_tokens == 128_000


def test_라이브러리가_모르는_5_5도_구조화_출력을_지원한다고_안다():
    """모르면 질문 답변(`answer.py`)이 강제 도구 방식으로 가서 같은 400 이 난다."""
    profile = _chat_model("anthropic:claude-sonnet-5-5").profile or {}
    assert profile.get("structured_output") is True


def test_라이브러리가_이미_아는_4_6은_라이브러리_정보를_그대로_쓴다():
    """보충 표는 모르는 모델에만 쓴다 — 아는 모델을 덮어쓰면 라이브러리가 고친 값이 묻힌다."""
    model = _chat_model("anthropic:claude-sonnet-4-6")
    assert model.max_tokens == 128_000
    assert (model.profile or {}).get("name") == "Claude Sonnet 4.6"


class RecordingModel(BaseChatModel):
    """도구를 어떻게 묶었는지 적어 두고, 첫 호출에서 멈춘다."""

    bound: list = []

    @property
    def _llm_type(self) -> str:
        return "recording"

    def bind_tools(self, tools, **kwargs):
        self.bound.append(kwargs)
        return self

    def _generate(self, messages, stop=None,
                  run_manager: CallbackManagerForLLMRun | None = None,
                  **kwargs) -> ChatResult:
        raise RuntimeError("시험용 모델은 여기서 멈춘다")


async def test_위키_작업은_마지막_보고를_도구_호출_강제로_받지_않는다():
    """구조화 출력을 지원하는 모델이면 모델 자체의 형식 출력으로 받는다 (질문 답변과 같은 규칙)."""
    model = RecordingModel(bound=[], profile={"structured_output": True})
    runtime = DeepAgentsRuntime(model="anthropic:claude-sonnet-5-5",
                                credentials=CREDENTIALS, chat_model=model)
    await runtime.arun(
        "위키를 고쳐라", fs=ScopelessFS(), scope_id="scope-1",
        root=Path(tempfile.mkdtemp()), scope_key="ALL", job_id="job-1", timeout=120)

    assert model.bound, "모델에 도구를 묶지 않았다 — 시험이 아무것도 보지 못했다"
    assert all(kwargs.get("tool_choice") not in ("any", "tool") for kwargs in model.bound)
