"""Runtime backed by DeepAgents.

Adapted from the deepagents-lucas-llmwiki spike that preceded this repo, where
DeepAgents driving the *Lucas* MCP tools was verified. **This server has not
been verified with it** — the tool names, the `scope` argument and the
`pages/{pageKey}.md` addressing are all ours, so the first run against it is a
smoke test, not a measurement.

실행 경로는 둘이고 만드는 방법도 둘이다 (점검 2026-12-07 항목 5·7).

  * `arun`(편집 에이전트) — deepagents 가 아니라 langchain `create_agent` 로 직접 만든다.
    도구는 프로세스 안의 `wiki_agent_tools` 뿐이고 미들웨어(요약·재시도·호출 마감·호출 상한·
    Anthropic 프롬프트 캐싱)를 명시적으로 붙인다 — 구성이 프로세스 이력(어떤 하네스 프로필이
    먼저 등록됐나)에 기대지 않는다
  * 챗봇은 에이전트가 아니다 — `answer_model` 로 모델만 받아 `wiki_api/answer_flow.py` 의
    워크플로가 부른다 (2026-12-10)
  * `run`(sync, MCP 서버를 하위 프로세스로 띄우는 경로) — 여기만 `create_deep_agent` 이고,
    하네스 프로필과 `EXCLUDED_BUILTIN_TOOLS` 는 이 경로에만 적용된다. DeepAgents 는 자체
    파일·셸 도구를 싣는다; 켜 두면 에이전트가 `write_file` 로 페이지를 써 MCP 서버를 —
    그리고 권한 경계·참조 그래프·청크 색인을 — 통째로 우회한다. `verify_mcp_tools` 는 MCP
    도구가 다 왔는지만 볼 수 있고 내장 도구가 빠졌는지는 확인하지 못한다

deepagents 가 붙이던 Bedrock 프롬프트 캐싱 미들웨어는 `create_agent` 경로에 넣지 않았다 —
`langchain_aws` 의존성이 없다. Anthropic 캐싱은 `unsupported_model_behavior="ignore"` 라
다른 제공자 모델에서는 아무 일도 하지 않는다.

This is the runtime that ships. The CLI runtime exists because there is no API
budget yet, but `claude -p` as a subprocess is not a deployment: API convention
2.1 puts a FastAPI AI server here, and a subscription login is not available in a
server environment. So everything the requirements ask of a run — a time limit
(NFR-PERF-002), an explainable failure (구판 NFR-AI-003), a traceable step
(구판 NFR-MNT-002) — has to work here, and this module is where it lives.

Optional dependency: install with `uv sync --extra deepagents`.
"""

from __future__ import annotations

import asyncio
import logging
import re
import tempfile
import time
import sys
from pathlib import Path

from pydantic import BaseModel, Field

from wiki_mcp.telemetry import read_counts
from wiki_mcp.vaultfs.query_client import ScopeChangedError

from .base import (DEFAULT_COMPLETE_TIMEOUT, FAST, QUALITY, TURN_CAP_MARKER,
                   CompletionResult, RunResult)
from .call_deadline import (CallDeadlineMiddleware, ModelCallTimeout,
                            ModelTimeouts)
from .deadline import run_with_deadline
from .reply_sanitizer import sanitize_admin_reply
from .transient import model_retry_policy
from .wiki_tools import HUMAN_ONLY_TOOLS

logger = logging.getLogger("llmwiki.deepagents")

# 제공자별 티어 기본값. **에이전트 모델의 제공자를 따라간다** — 하나만 지정한 배포가
# 첫 단발 호출에서 다른 벤더의 키를 찾다 죽는 것을 막는다 (2026-07-31 실측).
#
# 이름은 게이트웨이가 가진 것에 묶인다 — GMS 실측(2026-07-29)으로 확인된 이름만 쓴다.
# 짧은 별칭(`claude-haiku-4-5`)은 400 이고 `claude-sonnet-5` 는 GMS 에 없다.
DEFAULT_TIER_MODELS = {
    "anthropic": {
        FAST: "anthropic:claude-haiku-4-5-20251001",
        QUALITY: "anthropic:claude-sonnet-4-6",
    },
    "openai": {
        FAST: "openai:gpt-4o-mini",
        QUALITY: "openai:gpt-4o-mini",
    },
}

# `langchain-anthropic` 이 아직 모르는 Anthropic 모델의 정보. 모르면 모델 정보가 비어
# 두 가지가 조용히 틀어진다 (2026-12-18 로컬 job 3, Sonnet 5.5):
#   - 한 번 출력이 4,096 토큰으로 떨어진다 (4.6 은 128,000). 위키 쪽 하나를 쓰다 잘린다.
#   - 구조화 출력 지원을 몰라 마지막 답을 「도구 호출 강제」로 받는다. 5.5 는 그 강제를
#     400 으로 거절한다 (`tool_choice: type "tool" and "any" are not supported`).
# 값은 Anthropic 모델 표 기준이다 (입력 1M, 출력 128K, 구조화 출력 지원).
# **라이브러리가 그 모델을 알게 되면 라이브러리 값이 이긴다** — 이 표는 모르는 동안만 쓴다.
_PROFILES_NOT_YET_IN_LIBRARY = {
    "claude-sonnet-5-5": {
        "max_input_tokens": 1_000_000,
        "max_output_tokens": 128_000,
        "tool_calling": True,
        "structured_output": True,
    },
}


def _with_known_limits(model, requested: str):
    """라이브러리가 모르는 모델이면 위 표의 정보와 출력 한도를 채운다. 아는 모델은 그대로 둔다."""
    if getattr(model, "profile", None):
        return model
    profile = _PROFILES_NOT_YET_IN_LIBRARY.get((requested or "").split(":", 1)[-1])
    if profile is None:
        return model
    return model.model_copy(update={"profile": dict(profile),
                                    "max_tokens": profile["max_output_tokens"]})


TIERS = (FAST, QUALITY)

# DeepAgents' built-ins. Every one of these is a way around the MCP server.
EXCLUDED_BUILTIN_TOOLS = frozenset({
    "write_todos", "ls", "read_file", "write_file", "edit_file",
    "glob", "grep", "execute", "task",
})

SERVER_MODULE = "wiki_mcp.local_server"

# Fallback only. The caller may supply a size-based limit. The CLI runtime gets
# this from a subprocess timeout; here it has to be enforced in the loop.
CALL_TIMEOUT_SECONDS = 600

# 편집 에이전트의 모델 호출 상한. 프레임워크 기본값이 10~25 사이이고, SWE-agent 실행의 중앙값이
# 12턴·75% 가 18턴 안에 끝난다(arXiv 2405.15793). 상한은 품질 손잡이가 아니라 폭주 방지다.
# 2026-12-07 사용자가 25로 정했다. 이전 60은 실패한 실행이 한 시간 가까이 돌게 했다.
# (develop 은 같은 이유로 60→40 으로 줄였다 [S15P11B106-309] — 25 가 그보다 더 좁다.)
MAX_TURNS = 25

# `recursion_limit` 배수. LangGraph 는 **턴이 아니라 superstep** 을 센다.
#
# 상한은 `turn_limit_middleware` 가 맡는다. 이 값은 **백스톱**이므로 넉넉해야 한다 —
# 여기가 먼저 걸리면 `GraphRecursionError` 가 나고 상한 도달이 이름을 잃는다.
# 미들웨어 노드 때문에 모델 호출 한 번이 superstep 5개쯤이다(실측: 20회에 100, 가짜 모델
# 240 superstep / 47회 = 5.1). 그래서 *4 는 미들웨어보다 먼저 터진다 — 넉넉히 *10.
RECURSION_LIMIT_PER_TURN = 10


# 실패가 관리자 화면(`failure_reason`)에 닿을 때의 번역 원칙: **첫 문장은 관리자의
# 다음 행동, 괄호 꼬리는 개발팀용 진단 표식.** 2026-08-06 에 ai_job·document 의
# failure_reason 을 전수 조사했더니 GMS 크기벽 400 이 「Model not found」 문구 그대로
# 5번, GraphRecursionError 원문이 8번, SDK 예외 원문이 그대로 관리자에게 나가 있었다 —
# 전부 읽을 수 없는 말이고, 크기벽 400 은 모델 설정 오류로 오독되기까지 한다.
_SPLIT_GUIDANCE = ("문서가 다루는 내용이 많아 정해진 작업 한도 안에 위키 반영을 "
                   "끝내지 못했습니다. 문서를 주제별로 나눠 다시 업로드해 주세요. "
                   "나눠서 올려도 같은 문제가 반복되면 시스템 문제일 수 있으니 "
                   "개발팀에 알려 주세요.")


def turn_cap_message() -> str:
    """턴 상한 도달 → 관리자 안내 + 진단 꼬리. 꼬리의 `TURN_CAP_MARKER` 로 세션이 가른다."""
    return f"{_SPLIT_GUIDANCE} ({TURN_CAP_MARKER}{MAX_TURNS}회)"


def _admin_error_message(exc: Exception, last_stage: str) -> str:
    """예외 1건 → 관리자가 읽고 행동할 수 있는 문장.

    분류는 문구 기반이다 — GMS 는 오류를 전용 예외 타입이 아니라 400 본문 문구로만
    구분해 주기 때문이다. 문구가 바뀌면 일반 분기로 떨어질 뿐 삼켜지지는 않는다.
    """
    text = str(exc)
    if "Model not found in request" in text:
        # GMS 요청 크기벽의 오류 문구다 (job 7 사고 기록과 대조로 확정). 문구 그대로
        # 내보내면 모델 설정 오류로 오독된다 — 실제 처방은 「나눠라」다.
        return ("문서가 길거나 참조할 내용이 많아 한 번에 처리할 수 있는 용량을 "
                "넘었습니다. 문서를 주제별로 나눠 다시 업로드해 주세요. "
                f"(요청 용량 초과, 마지막 도달 단계: {last_stage})")
    if "credit balance" in text.lower():
        # 관리자가 고칠 수 없는 문제 — 재시도 유도가 아니라 문의 안내가 맞다.
        return ("AI 서비스 사용량 한도 문제로 처리가 중단되었습니다. 개발팀에 알려 "
                f"주세요. (API 과금 한도, 마지막 도달 단계: {last_stage})")
    if type(exc).__name__ == "AuthenticationError" or "authentication_error" in text:
        # 키가 지워졌거나 잘못 들어갔다. 다시 읽어도 같은 결과이므로 재시도를 권하지 않는다.
        return ("AI 키가 맞지 않아 자료를 읽지 못했습니다. 서버를 관리하는 사람에게 "
                f"알려 주세요. (API 키 거절, 마지막 도달 단계: {last_stage})")
    if type(exc).__name__ == "RepeatLoopError":
        # 반복 가드 에스컬레이션 (S15P11B106-325, `wiki_mcp.repeat_guard`). 퇴행 루프는
        # 같은 문서에서 재현되기도, 재시도 한 번에 풀리기도 한다(잡 61 직전의 잡 43 유형) —
        # 그래서 처방은 재시도 우선, 반복되면 문의다.
        return ("AI가 같은 작업을 반복하기만 해서 처리를 중단했습니다. 다시 시도해 "
                "주시고, 같은 문서에서 반복되면 개발팀에 알려 주세요. "
                f"(반복 루프 중단, 마지막 도달 단계: {last_stage})")
    if type(exc).__name__ == "GraphRecursionError":
        # 턴 상한의 백스톱. 미들웨어(`turn_limit_middleware`)가 먼저 걸리는 것이
        # 정상이지만, 배수 회귀로 백스톱이 먼저 걸려도 관리자 안내는 같아야 한다.
        return _SPLIT_GUIDANCE + f" (recursion 백스톱, 마지막 도달 단계: {last_stage})"
    # 번역표에 없는 오류 — 뭉개지 않는다. 관리자용 첫 문장 뒤에 개발팀용 원문을 남긴다.
    # failure_reason 은 1,000자 제한이라 꼬리를 자른다.
    return ("AI 처리 중 예상하지 못한 오류가 발생했습니다. 다시 시도해 보시고, "
            "반복되면 개발팀에 알려 주세요. "
            f"({type(exc).__name__}, 마지막 도달 단계: {last_stage}: {text[:300]})")


def turn_limit_middleware():
    """위키 경로의 턴 상한(실행당 모델 호출 `MAX_TURNS` 회).

    `recursion_limit` 만으로는 상한 도달이 `GraphRecursionError` 로 나고, 그것이 위키 경로의
    `except Exception` 에 걸려 「모델 호출 실패」로 뭉개진다 — 상한 도달과 고장을 구분할 수
    없게 된다 (2026-08-06 01:00 실패가 그렇게 보고됐다).

    `exit_behavior="error"` 다. `"end"` 는 영어 안내문(`Model call limits exceeded: ...`)을
    마지막 AI 메시지로 끼워 정상 종료처럼 끝내는데, 위키 경로에서 그 메시지는 관리자가 읽는
    작업 요약이 될 수 있다.
    """
    from langchain.agents.middleware import ModelCallLimitMiddleware

    # `run_limit` 이다 — 한 번의 `ainvoke` 안에서 센다. 체크포인터가 없어 `thread_limit` 과
    # 지금은 같지만, 상한의 뜻이 「이 실행」이므로 그쪽에 묶는다.
    return ModelCallLimitMiddleware(run_limit=MAX_TURNS, exit_behavior="error")


# 문맥 요약 설정. GMS 요청 크기벽(~42K)이 없어졌으므로 그 아래로 눌러 둘 이유가 사라졌다.
# 이전 34K 는 요약을 너무 자주 일으켜 편집 근거를 잃게 했다. 100K 는 Anthropic context
# editing 기본(100K)에 맞춘 값이고 compaction 기본(150K)·deepagents 기본(170K)보다 낮다 —
# 긴 문맥에서 성능이 떨어지는 연구들이 있어 한계 근처까지 끌지 않는다. 유지분은 메시지 수가
# 아니라 토큰으로 정한다(큰 읽기 결과 몇 개가 메시지 6개를 채울 수 있다).
#
# **눈금은 실토큰이다** (S15P11B106-320·321). 위 기준값들은 실토큰 단위인데, 라이브러리 기본
# 카운터(글자수/4 근사)는 한국어 실토큰을 약 4배 과소평가한다
# (docs/findings/2026-08-07-compaction-summary-starvation.md) — 그 눈금이면 한국어 이력의
# 100K 는 실토큰 ~400K 라 컨텍스트(200K)를 넘기 전에 발동하지 못한다. 그래서 CJK 할증
# 카운터(`_count_tokens_cjk`)를 주입해 눈금을 실토큰에 맞춘다.
COMPACTION_TRIGGER = ("tokens", 100_000)
COMPACTION_KEEP = ("tokens", 20_000)

# 한글·한자·가나 문자 (호환 자모·전각 포함 주요 블록). Claude 토크나이저 실측
# (count_tokens API, 2026-08-07): 순수 영문은 글자수/4 근사가 1.01배로 정확하고,
# 한국어는 한글 1자당 ~1.3토큰이라 근사가 4배쯤 빗나간다.
_CJK_CHARS = re.compile(
    r"[ᄀ-ᇿ぀-ヿ㄰-㆏一-鿿가-힣]")


def _count_tokens_cjk(messages) -> int:
    """글자수/4 근사에 CJK 할증(1자당 +1토큰)을 얹어 실토큰에 맞춘 카운터 (S15P11B106-321).

    할증 후 CJK 1자 = 1.25토큰. count_tokens API 대조 실측: 한국어 규정문 0.96배,
    한·영 혼합 마크다운 0.76배(마크다운 기호·조사 밀도 탓 — 남는 과소평가는 트리거의
    컨텍스트 여유분이 흡수한다), 영문 1.01배. 텍스트 본문만 보정한다 — 도구 인자·이미지
    블록 등 나머지는 기본 근사의 몫이다.
    """
    from langchain_core.messages.utils import count_tokens_approximately

    extra = 0
    for message in messages:
        content = getattr(message, "content", "")
        if isinstance(content, str):
            texts = [content]
        elif isinstance(content, list):
            texts = [part.get("text", "") for part in content if isinstance(part, dict)]
        else:
            texts = []
        for text in texts:
            extra += len(_CJK_CHARS.findall(text))
    return count_tokens_approximately(messages) + extra

# 압축 요약에 **작업 진행 상태를 반드시 남기게** 하는 추가 지시 (2026-08-06 job 41).
#
# 기본 요약 프롬프트는 범용 컨텍스트 추출이라, 압축이 터지면 「내가 무엇을 만들었고 이미
# 끝났는지」가 요약에서 사라졌다. 실측: 문서 48 반영이 13턴에 사실상 끝났는데(create·
# edit·lint 통과) 압축 후 에이전트가 그 사실을 잃고 guide 4회·lint 6회·이력 되읽기 5회를
# 돌다 죽었다. 이력 원문을 되읽는 도구(093c866)는 동작했지만 원문은 「끝났다」를 말해 주지
# 않는다 — 그 판단은 요약이 들고 있어야 한다.
#
# deepagents 자신이 media 안내를 끼우는 방식과 같다: `<messages>` 마커 **앞**에 splice 한다.
# 그 마커 자리에 실제 대화가 삽입되므로 마커를 깨면 요약 전체가 고장난다.
_WIKI_STATE_SUMMARY_ADDENDUM = """<wiki_work_state>
이것은 사내 위키 편집 작업의 문맥이다. 요약에 아래 네 가지를 **반드시** 담는다.
하나라도 빠지면 이후 턴이 이미 끝난 작업을 처음부터 다시 시작한다.

1. 반영 중인 원본문서의 주소 (예: `sources/48/parsed/content.md`)
2. 이번 작업에서 **만들었거나 고친** 위키 페이지의 주소와 제목, 각각에 무엇을 했는지
3. 마지막 `lint` 결과 — 통과했으면 「통과」라고 명시한다
4. **남은 일** — 구체적으로 적는다. 다 끝났으면 「남은 일 없음 — 최종 보고만 남았다」라고
   적는다. 이 줄이 요약의 마지막 줄이어야 한다

이미 완료한 단계(문서 읽기, 검색, 페이지 생성·수정, lint)는 **반복하지 않는다**고
명시한다. 작업 방식(지침)은 시스템 프롬프트에 그대로 있으니 다시 확인할 필요가 없다.
</wiki_work_state>"""


def _wiki_summary_prompt() -> str:
    """작업 상태 보존 지시를 끼운 요약 프롬프트. deepagents 가 있어야 계산된다."""
    from deepagents.middleware.summarization import DEEPAGENTS_DEFAULT_SUMMARY_PROMPT

    return DEEPAGENTS_DEFAULT_SUMMARY_PROMPT.replace(
        "\n<messages>\n",
        f"\n{_WIKI_STATE_SUMMARY_ADDENDUM}\n\n<messages>\n",
        1,
    )


def __getattr__(name: str):
    # `WIKI_SUMMARY_PROMPT` 는 deepagents 문자열에서 유도되는데 deepagents 는 선택
    # 의존성이다 — 모듈 상수로 두면 미설치 환경에서 이 모듈 import 자체가 죽는다.
    # PEP 562 로 첫 접근 때 계산한다.
    if name == "WIKI_SUMMARY_PROMPT":
        return _wiki_summary_prompt()
    raise AttributeError(f"module {__name__!r} has no attribute {name!r}")


_COMPACTION_MW_CLASS = None


def _compaction_middleware_class():
    """`SummarizationMiddleware` 의 서브클래스(다른 정확-타입)를 캐시해 돌려준다.

    편집 에이전트(`arun`)는 deepagents 를 거치지 않아 기본 요약이 애초에 없다. 서브클래스가
    남은 이유는 deepagents 로 만들던 시절 기본 요약(같은 클래스)을 정확-타입으로 빼고 이것만
    살리려던 것이고, 지금은 이 요약 하나가 우리 설정(100K)이라는 표지다. 캐시로 타입을
    고정한다 — 호출마다 새 타입을 만들면 타입 비교가 흔들린다."""
    global _COMPACTION_MW_CLASS
    if _COMPACTION_MW_CLASS is None:
        from deepagents.middleware.summarization import SummarizationMiddleware

        class _CompactionSummarizationMiddleware(SummarizationMiddleware):
            """trim 이 비어도 상태보존 요약이 침묵 소멸하지 않게 한다 (S15P11B106-313).

            기본 trim 예산(4,000 근사)은 한국어 장문 read 결과 하나(근사 ~4.6K)보다
            작아서, 프로덕션에서 압축을 가장 자주 유발하는 모양에서 trim 이 빈 목록을
            내고 베이스가 **LLM 호출 없이** "too long to summarize" 폴백으로 이력을
            갈아치웠다 — !273 의 프롬프트가 실행될 기회가 없었다
            (findings/2026-08-07-compaction-summary-starvation.md, 가짜 모델 실측).
            """

            # 눈금이 실토큰이 되면서(S15P11B106-321, `_count_tokens_cjk`) 종전 근사 8K
            # (한국어 실 ~32K)를 실토큰으로 환산한 값. 요약 모델(FAST haiku)의 컨텍스트
            # (200K)에 여유 있게 들어간다.
            _TRIM_BUDGET_TOKENS = 32_000

            def __init__(self, *args, **kwargs):
                kwargs.setdefault("trim_tokens_to_summarize", self._TRIM_BUDGET_TOKENS)
                kwargs.setdefault("token_counter", _count_tokens_cjk)
                super().__init__(*args, **kwargs)
                # 요약 생성은 `_lc_helper`(langchain 미들웨어 인스턴스)에 위임된다 —
                # 이 클래스에 같은 이름의 메서드를 정의해도 위임 경로는 그것을 안 부른다.
                # 그래서 헬퍼 인스턴스의 trim 을 직접 감싼다. 사설 속성 의존이지만
                # 아래 폴백이 없으면 요약이 침묵 소멸하므로, 계약은 한국어 장문 모양의
                # 가짜 모델 테스트가 고정한다 (라이브러리가 바뀌면 그 테스트가 먼저 빨개진다).
                helper = self._lc_helper
                original_trim = helper._trim_messages_for_summary
                budget_chars = self._TRIM_BUDGET_TOKENS  # 실토큰 눈금: 한국어 1토큰 ≈ 1자

                def trim_with_tail_fallback(messages):
                    trimmed = original_trim(messages)
                    if trimmed:
                        return trimmed
                    # 예산보다 큰 단일 메시지(또는 human 시작점 부재) 때문에 비었다 —
                    # 꼬리 메시지를 글자수로 잘라서라도 준다. 불완전한 요약이 요약 없음보다
                    # 낫다: 폴백 문자열은 「무엇이 끝났는지」를 전부 버려 에이전트가
                    # 처음부터 다시 시작한다 (job 41 의 guide 4회·lint 6회).
                    from langchain_core.messages import HumanMessage
                    tail = messages[-1]
                    text = str(getattr(tail, "content", tail))
                    return [HumanMessage(content=text[-budget_chars:])]

                helper._trim_messages_for_summary = trim_with_tail_fallback

        _COMPACTION_MW_CLASS = _CompactionSummarizationMiddleware
    return _COMPACTION_MW_CLASS


def _server_config(root: Path, scope_key: str, job_id: str,
                   tool_log: Path | None = None) -> dict:
    """Same stdio server the CLI runtime launches, described for MCP adapters.

    `sys.executable`, not `uv run --project`. The CLI runtime hit this first
    (`claude_code.py` trap 5): `uv run` re-resolves the project on every spawn and
    the MCP client gave up before the handshake finished — the server showed as
    `pending`, no tools arrived, and the agent flailed with its own file tools
    while the run still reported no error. The same spawn is used here, so the
    same fix applies. **Unverified on this runtime** — DeepAgents is not installed
    in the measurement environment yet (plan Task 7).
    """
    args = [
        "-m", SERVER_MODULE,
        "--root", str(root), "--scope", scope_key, "--job-id", job_id,
    ]
    if tool_log:
        args += ["--tool-log", str(tool_log)]
    return {"wiki": {"transport": "stdio", "command": sys.executable, "args": args}}


EXPECTED_TOOLS = frozenset({
    "append", "create", "delete", "edit", "guide", "lint", "list_scopes",
    "merge", "read", "search",
})

# 에이전트의 in-process 도구는 사람용 도구가 없다 — `list_scopes`(범위가 작업마다 고정)와
# `guide`(지침이 시스템 프롬프트다). `wiki_tools.py::HUMAN_ONLY_TOOLS` 가 정본이다.
IN_PROCESS_TOOLS = EXPECTED_TOOLS - HUMAN_ONLY_TOOLS


def verify_mcp_tools(tool_names: set[str], expected: frozenset[str] = EXPECTED_TOOLS) -> None:
    """Fail loudly if the MCP server did not serve every tool.

    Worth checking because the failure is silent: a server that registers nothing
    still starts, and the agent then reports success having written nothing. That
    cost a whole run on the CLI side before anyone noticed.

    **This cannot verify that the built-ins are excluded** — the list it receives
    comes from the MCP client, so it only ever contains MCP tools. Whether a
    built-in `write_file` is reachable is checked after the fact instead, by
    `backend_sim`: pages appeared but no write tool was logged means something
    wrote around the server.
    """
    missing = expected - tool_names
    if missing:
        raise RuntimeError(f"MCP 툴이 빠졌다: {sorted(missing)}")


class AgentReport(BaseModel):
    """`arun()` 마지막 턴의 구조 강제 스키마 (S15P11B106-243 검증 중 실측 대응).

    프롬프트(`base.py`의 `edit_instruction`·`ingest_instruction`)가 이미 "비개발자
    용어로 쓰라"고 지시하지만, 그건 확률적이라 모델이 가끔 어긴다 — 실제로 lint 도구
    어휘(error·warn)나 내부 파일 경로(`pages/xxxx.md`)가 관리자 채팅에 그대로 새어나온
    사례가 있었다. `response_format=AgentReport`로 마지막 답변을 이
    필드 하나로 강제하면, 자유 텍스트 마지막 메시지보다 그 필드에 잡소리가 섞일 여지가
    준다 — 완전한 차단은 아니라 `reply_sanitizer`를 이중으로 걸어둔다.
    """

    # **길이를 여기서 정하지 않는다.** 예전 설명은 "2~3문장 보고" 였는데, 그것이
    # `base.py::ingest_instruction` 의 표 양식(페이지·처리·카테고리·주요 내용·근거 5열 +
    # 보충 4줄)과 정면으로 모순됐다. 마지막 답변은 `response_format=AgentReport` 로 이 필드
    # 하나에 담기므로 필드 설명이 프롬프트보다 가깝고, 그쪽이 이겨서 **표가 구조적으로 나올
    # 수 없었다** — 실기동 job 37 의 「반영 내용」이 "새 페이지 1장을 만들고 기존 페이지
    # 2장을 고쳤습니다" 한 줄로 끝나 무엇을 고쳤는지 알 수 없었다 (2026-08-06).
    #
    # 양식의 정본은 지시문이다. 여기서 다시 정의하면 또 갈라지므로 가리키기만 한다.
    # 이 필드가 존재하는 이유(용어·경로 누출 차단, S15P11B106-243)는 그대로 남긴다.
    summary: str = Field(min_length=1, description=(
        "비개발자 관리자에게 보여줄 작업 보고. **지시문이 준 양식을 그대로 지킨다** — "
        "한 줄 요약, 다룬 페이지마다 한 행인 표, 그다음 보충 항목이다. 길이를 줄이려고 "
        "표를 빼지 않는다. 시스템 용어(scope·frontmatter·lint·error·warn 등)나 내부 파일 "
        "경로(pages/*.md, document-N, sources/N 등)는 쓰지 않는다. 점검이 끝났다는 말로 "
        "시작하거나 끝맺지 않고, 첫 단어부터 곧바로 반영된 내용을 설명한다."
    ))


class DeepAgentsRuntime:
    """Drives one ingest through a single DeepAgents coordinator."""

    name = "deepagents"

    # `run()` 은 `_server_config` 로 MCP 서버를 별도 프로세스에 띄우고, `arun()` 은 도구를
    # 이 프로세스에서 만든다. 창구 모드는 후자로만 성립한다 (`base.py::runs_tools_in_process`).

    def __init__(self, model: str = "anthropic:claude-sonnet-4-6", *,
                 fast_model: str | None = None, quality_model: str | None = None,
                 credentials: dict[str, tuple[str, str]] | None = None,
                 chat_model=None, timeouts: ModelTimeouts | None = None,
                 chat_model_kwargs: dict | None = None):
        """모델과 자격증명을 **인자로 받는다.** `os.environ` 을 읽지 않는다.

        읽던 시절에는 이 클래스를 테스트하려면 환경변수를 몽키패치해야 했고, 어떤
        설정에 의존하는지가 시그니처에 드러나지 않았다. 설정을 고르는 일은 조립
        지점(`wiki_api/serve.py`)의 몫이다.

        `credentials` 는 단일 `(api_key, base_url)` 쌍이 아니라 **프로바이더 이름 →
        (api_key, base_url) 표**다. 에이전트 모델(`model`)과 티어 모델(`fast_model`·
        `quality_model`)의 프로바이더가 다를 수 있기 때문이다 — 단일 쌍을 쓰면 한
        프로바이더의 키가 다른 프로바이더의 클라이언트로 간다 (벤더 교차 문제).
        `_credential_kwargs` 가 호출할 모델의 접두사로 그때그때 조회한다.
        """
        self.model = model
        self._tier_models = {FAST: fast_model, QUALITY: quality_model}
        self._credentials = credentials or {}
        # 완성된 모델 객체를 그대로 쓰는 자리. **가짜 모델을 끼우는 지점이다** — 모델 판단만
        # 가짜고 루프·도구·응답 조립은 진짜로 돈다. 배포에서는 넘기지 않는다.
        self._chat_model_override = chat_model
        self._timeouts = timeouts or ModelTimeouts()
        # 챗봇 모델에만 더하는 인자(예: 로컬 모델의 `reasoning_effort="none"`). 에이전트 경로는 쓰지 않는다.
        self._chat_model_kwargs = dict(chat_model_kwargs or {})

    def _model_kwargs(self) -> dict:
        """`init_chat_model` 에 넘길 시간 제한·스트리밍·재시도.

        스트리밍이면 httpx 의 float timeout 이 「청크 사이 간격」이므로 `idle_seconds` 를
        건다. 끄면 응답 전체를 기다리므로 `call_seconds` 다. 어느 쪽이든 총량 상한은
        `CallDeadlineMiddleware` 몫이다 (`call_deadline.py` 헤더).

        SDK 재시도는 항상 0이다. SDK 는 `APITimeoutError`(연결 오류의 하위 클래스)도 재시도해
        시간 초과 한 번이 두 배로 불어난다(`hang-all` 실측 243초). 에이전트 경로는
        `ModelRetryMiddleware`(일시 오류만, 한 번)가, 챗봇 경로는 `answer.py` 가 재시도한다 —
        재시도는 한 층에서만 한다 (AWS Builders' Library: 재시도는 한 곳에서).
        """
        t = self._timeouts
        return {
            "timeout": t.idle_seconds if t.streaming else t.call_seconds,
            "streaming": t.streaming,
            "max_retries": 0,
        }

    def _model_for(self, tier: str) -> str:
        """tier → 모델 이름. 생성자 인자가 있으면 그것을 쓴다.

        인자가 없으면 **에이전트 모델과 같은 제공자의** 기본값을 쓴다. 모르는 제공자면
        에이전트 모델을 그대로 쓴다 — 다른 벤더로 새는 것보다 낫다.

        모르는 tier 를 조용히 기본 모델로 떨어뜨리지 않는다 — 오타 하나가 측정을
        무의미하게 만드는 것보다 즉시 터지는 쪽이 낫다.
        """
        if tier not in TIERS:
            raise ValueError(f"모르는 tier: {tier!r} (가능: {sorted(TIERS)})")
        chosen = self._tier_models.get(tier)
        if chosen:
            return chosen
        provider = (self.model or "").split(":", 1)[0]
        return DEFAULT_TIER_MODELS.get(provider, {}).get(tier, self.model)

    def _credential_kwargs(self, model: str) -> dict:
        """**호출할 모델의** `provider:name` 접두사로 자격증명 표를 조회한다.

        `complete()` 는 티어 모델로, `_run`(에이전트 경로)은 `self.model` 로 부른다 —
        단일 자격증명을 두 경로에 공유하면 에이전트와 티어의 프로바이더가 갈릴 때 한쪽이
        틀린 벤더의 키를 받는다.

        값이 있을 때만 넣는다. 빈 문자열을 넘기면 SDK 가 「빈 키」로 읽어 자기 폴백조차
        막는다.
        """
        provider = (model or "").split(":", 1)[0]
        api_key, base_url = self._credentials.get(provider, ("", ""))
        kwargs = {}
        if api_key:
            kwargs["api_key"] = api_key
        if base_url:
            kwargs["base_url"] = base_url
        return kwargs

    def complete(self, messages: list[dict], *, tier: str = QUALITY,
                 timeout: int | None = None) -> CompletionResult:
        """MCP 없는 단발 호출. 에이전트도 툴도 만들지 않고 모델만 부른다.

        `timeout` 을 **모델 클라이언트에** 건다. 호출자의 `asyncio.wait_for` 는 코루틴을
        풀어주지만 이미 떠난 HTTP 요청을 끊지 못한다 — 이 인자가 실제로 연결을 끊는
        유일한 지점이다 (`run` 의 subprocess timeout 과 같은 이유).

        단발 호출은 호출자가 시간과 재시도를 직접 정한다 — `max_retries=0`(호출자가 명시적으로
        다시 부른다)이고 스트리밍을 끈다(단일 JSON 응답, 호출자 `timeout` 이 곧 전체 한도).
        SDK 기본 재시도 2회는 실패 1건을 조용히 2~3배 청구한다.
        """
        from langchain.chat_models import init_chat_model

        requested = self._model_for(tier)
        kwargs = self._model_kwargs()
        kwargs.update(timeout=timeout or DEFAULT_COMPLETE_TIMEOUT, streaming=False)
        model = _with_known_limits(
            init_chat_model(requested, **kwargs, **self._credential_kwargs(requested)),
            requested)
        started = time.monotonic()
        reply = model.invoke(messages)
        usage = getattr(reply, "usage_metadata", None) or {}
        details = usage.get("input_token_details") or {}
        meta = getattr(reply, "response_metadata", None) or {}
        return CompletionResult(
            text=_text_of(reply.content),
            input_tokens=int(usage.get("input_tokens", 0) or 0),
            output_tokens=int(usage.get("output_tokens", 0) or 0),
            cache_read_tokens=int(details.get("cache_read", 0) or 0),
            cache_creation_tokens=int(details.get("cache_creation", 0) or 0),
            # 요청한 이름이 아니라 응답이 말한 모델. 게이트웨이가 바꿔 끼울 수 있다.
            model=str(meta.get("model") or meta.get("model_name") or requested),
            elapsed_seconds=round(time.monotonic() - started, 2),
        )

    def run(self, instruction: str, *, root: Path, scope_key: str,
            job_id: str, timeout: int | None = None) -> RunResult:
        """`timeout` 은 이 문서에 허용된 초 (`agent_runtime/limits.py`). 세션이 계산해 넘긴다 —
        이 런타임이 배포 형태이므로 NFR-PERF-002 의 강제가 여기서 일어난다. 안 넘기면
        기존 고정값 `CALL_TIMEOUT_SECONDS`."""
        limit = timeout or CALL_TIMEOUT_SECONDS
        started = time.monotonic()
        with tempfile.TemporaryDirectory(prefix="llmwiki-ingest-") as tmp:
            tool_log = Path(tmp) / "tools.log"
            try:
                text, usage, turns = asyncio.run(
                    self._run(instruction, root, scope_key, job_id, tool_log, limit)
                )
            except TimeoutError:
                # The work space keeps whatever was written; the backend discards
                # it because the job never reported success (구판 DR-009).
                return RunResult(
                    text="", tool_calls=read_counts(tool_log),
                    elapsed_seconds=round(time.monotonic() - started, 1),
                    error=f"{limit}초 안에 끝나지 않았다 (NFR-PERF-002)",
                )
            except Exception as exc:
                counts = read_counts(tool_log)
                # 구판 NFR-AI-003 wants a step, not just a message. The last tool the
                # agent reached is the closest thing to one.
                last = last_stage(counts)
                return RunResult(
                    text="", tool_calls=counts,
                    elapsed_seconds=round(time.monotonic() - started, 1),
                    error=f"{type(exc).__name__} (마지막 도달 단계: {last}): {exc}",
                )
            counts = read_counts(tool_log)

        _log_usage(job_id, usage, turns=turns,
                   tool_calls=sum(counts.values()) if counts else 0,
                   elapsed_seconds=round(time.monotonic() - started, 1))
        return RunResult(
            text=text,
            tool_calls=counts,
            input_tokens=int(usage.get("input_tokens", 0) or 0),
            output_tokens=int(usage.get("output_tokens", 0) or 0),
            turns=turns,
            elapsed_seconds=round(time.monotonic() - started, 1),
        )

    def _chat_model(self, timeout: int | None = None):
        """에이전트 모델 객체. 생성자에 `chat_model=` 이 오면 그것을 그대로 쓴다.

        자격증명은 `_credential_kwargs` 로 **호출할 모델의 제공자** 몫만 넣는다 —
        `complete()` 와 같은 이유다 (벤더 교차 방지).

        `timeout` 은 기존 호출자 호환용이고 무시한다 — 실행 한도(run limit)는 모델 클라이언트가
        아니라 `run_with_deadline` 와 `CallDeadlineMiddleware` 가 맡고, 클라이언트 timeout 은
        `_model_kwargs` 가 정한다.
        """
        if self._chat_model_override is not None:
            return self._chat_model_override
        from langchain.chat_models import init_chat_model

        return _with_known_limits(
            init_chat_model(self.model, **self._model_kwargs(),
                            **self._credential_kwargs(self.model)),
            self.model)

    def _summarization_middleware(self, backend):
        """문맥 압축 미들웨어.

        deepagents 기본 요약은 트리거가 170K/0.85(글자수/4 근사 눈금)라 너무 늦게 터진다.
        트리거를 실토큰 눈금(`_count_tokens_cjk`)의 100K 로 낮춰 압축하고, 최근 20K 토큰은
        보존한다. 요약 콜은 FAST 티어(haiku)로 싸게 돈다. 요약 프롬프트에는 작업 진행 상태를
        남기라는 지시(`_WIKI_STATE_SUMMARY_ADDENDUM`)를 끼운다.
        deepagents 의 `SummarizationMiddleware` 를 그대로 쓴다 — 요약한 앞부분을 `backend` 에
        내려 두는 동작이 거기 있다. `backend` 는 그래서 필요하다.
        (spec: docs/superpowers/specs/2026-08-02-gms-context-compaction-design.md)
        """
        from langchain.chat_models import init_chat_model

        if self._chat_model_override is not None:
            # 테스트가 주입한 모델을 요약에도 쓴다 — `_chat_model` 과 같은 규약.
            summary_model = self._chat_model_override
        else:
            fast = self._model_for(FAST)
            # 요약 모델도 시간 제한을 건다 — 안 걸면 SDK 로 `None`(무제한)이 가서 조용한
            # 게이트웨이 앞에서 실행 전체가 멈춘다. 재시도는 0이다: 요약 모델은 미들웨어
            # 안쪽에 있어 에이전트 미들웨어(`ModelRetryMiddleware`)를 못 쓰므로, 요약이
            # 실패하면 그 호출이 실패한다.
            summary_model = init_chat_model(fast, **self._model_kwargs(),
                                            **self._credential_kwargs(fast))
        logger.info("compaction trigger=%s keep=%s", COMPACTION_TRIGGER, COMPACTION_KEEP)
        return _compaction_middleware_class()(
            model=summary_model, backend=backend,
            trigger=COMPACTION_TRIGGER, keep=COMPACTION_KEEP,
            # 기본 요약은 범용 추출이라 「무엇을 끝냈는지」를 안 남긴다 — 압축 뒤 에이전트가
            # 완료한 작업을 처음부터 반복했다 (job 41, `_WIKI_STATE_SUMMARY_ADDENDUM` 주석).
            summary_prompt=_wiki_summary_prompt(),
        )

    def answer_model(self, *, timeout: float, tier: str = QUALITY):
        """챗봇 워크플로(`wiki_api/answer_flow.py`)가 부르는 모델 객체.

        챗봇은 에이전트 루프가 아니다 — 단계마다 구조화 응답 한 번씩만 부른다. 그래서 도구·
        미들웨어 없이 모델만 내준다. 스트리밍을 끄고 `timeout` 을 클라이언트에 건다: 단계 호출 하나가
        통째로 오는 짧은 응답이라 무응답 한도가 아니라 전체 한도가 맞다. 재시도는 그래프 노드의
        `RetryPolicy` 한 층에서만 한다 — SDK 재시도는 0 이다 (`_model_kwargs` 참고).

        `tier` 가 `quality` 면 에이전트 모델, `fast` 면 빠른 티어 모델(`_model_for`)이다.
        생성자에 `chat_model=` 이 오면 그것을 그대로 쓴다 — 가짜 모델을 끼우는 자리다.
        """
        if self._chat_model_override is not None:
            return self._chat_model_override
        from langchain.chat_models import init_chat_model

        name = self.model if tier == QUALITY else self._model_for(tier)
        kwargs = self._model_kwargs()
        kwargs.update(timeout=timeout, streaming=False, **self._chat_model_kwargs)
        # 라이브러리가 모르는 모델(Sonnet 5.5)이면 출력 한도·모델 정보를 채운다 (0cc35bb).
        return _with_known_limits(
            init_chat_model(name, **kwargs, **self._credential_kwargs(name)), name)

    async def arun(self, instruction: str, *, fs, scope_id: str, root: Path,
                   scope_key: str, job_id: str,
                   timeout: int | None = None) -> RunResult:
        """MCP 하위 프로세스 없이 위키를 고친다 (S15P11B106-152).

        `run` 과 같은 일을 하되 도구를 `wiki_agent_tools` 로 이 프로세스 안에서 만든다.
        그래야 창구 모드(`FederatedVaultFS`)가 성립한다 — 열람 허가값과 중단 신호가
        프로세스 경계를 못 넘는다 (설계 §3.7, `wiki_tools.py` 헤더).

        **호출자의 루프에서 돈다.** 요청마다
        `asyncio.run` 을 돌리면 모델 클라이언트의 연결 풀이 닫힌 루프에 묶여 두 번째
        요청부터 전부 죽는다 (2026-07-31 Spring 실연동에서 확인).

        `scope_id` 는 받아 두고 쓰지 않는다 — 도구는 `scope_key` 에 묶여 만들어진다.
        세션이 넘기는 인자 모양(`session.py::run_agent`)을 그대로 받는다.

        **deepagents 가 아니라 langchain `create_agent` 로 직접 만든다** (점검 2026-12-07
        항목 5). deepagents 는 시스템 프롬프트에 영어 기본 문구와 쓸 수 없는 도구(`write_todos`·
        `read_file`·…)의 안내를 붙이고, 그 파일 미들웨어는 뺄 수 없다 — 큰 도구 결과를
        「`read_file` 로 읽어라」로 바꿔 버리는데 그 도구가 없어 막다른 길이다. 지침(`GUIDE_TEXT`)은
        시스템 프롬프트에 그대로 둔다 — `guide` 도구를 부르는 첫 호출이 없어지고, 지침이 캐시되는
        접두에 들어간다.
        """
        from deepagents.backends import FilesystemBackend
        from langchain.agents import create_agent
        from langchain.agents.middleware import ModelRetryMiddleware
        from langchain.agents.middleware.model_call_limit import (
            ModelCallLimitExceededError,
        )
        from langchain_anthropic.middleware import AnthropicPromptCachingMiddleware

        from wiki_mcp.repeat_guard import RepeatCallGuard
        from wiki_mcp.tools.guide import GUIDE_TEXT

        from .history_tool import history_read_tool
        from .turn_budget import TurnBudgetMiddleware
        from .wiki_tools import wiki_agent_tools

        silent_model_errors = _silent_model_errors()
        limit = timeout or CALL_TIMEOUT_SECONDS
        started = time.monotonic()
        # 도구 호출 수를 우리가 센다. MCP 경로는 서버 측 로그(`read_counts`)로 셌는데
        # 여기는 서버가 없다. 그리고 상한 예외로 끝난 실행도 수는 남아야 한다.
        counts: dict = {}
        specs = wiki_agent_tools(fs, scope_key)
        verify_mcp_tools({spec.name for spec in specs}, IN_PROCESS_TOOLS)

        # 요약 오프로드용 backend 는 이 작업의 임시 루트에 둔다 — 텍스트 요약이라 거의 안 쓰인다.
        compaction_backend = FilesystemBackend(root_dir=str(root), virtual_mode=True)
        # **압축이 버린 이력을 되읽을 길을 하나 준다.** 요약 메시지는 "전체 이력을
        # `/conversation_history/…md` 에 저장했다" 고 안내하는데, 이 경로에는 `read_file` 이
        # 없어 그 안내가 막다른 길이었다 — 에이전트가 시킨 대로 읽으려다 실패하고 처음부터
        # 다시 시작해 아무것도 못 고쳤다 (2026-08-06 job 40, S15P11B106-289).
        #
        # 이 도구는 그 디렉터리 **하나만** 읽는다. `read_file` 을 푸는 것이 아니다 —
        # 그러면 `write_file` 과 함께 MCP 우회가 열린다 (`history_tool.py` 헤더).
        specs = [*specs, history_read_tool(compaction_backend)]
        # 반복 퇴행 가드 — 실행별 인스턴스라 작업 사이 상태가 안 섞인다 (S15P11B106-316).
        # 같은 호출·같은 결과가 이어지면 경고로 바꾸고, 6회째에 `RepeatLoopError` 로 끊는다
        # (S15P11B106-325) — 아래 `except Exception` 이 관리자 문장으로 옮긴다.
        tools = langchain_tools(specs, counts, repeat_guard=RepeatCallGuard())
        agent = create_agent(
            self._chat_model(),
            tools=tools,
            # 지침은 정적이다 — 호출마다 같은 바이트라 캐시 접두가 된다. 작업마다 다른 것
            # (문서 주소·페이지 목록)은 지시문(첫 사용자 메시지)에 있다.
            system_prompt=GUIDE_TEXT,
            middleware=[self._summarization_middleware(compaction_backend),
                        # 일시 오류(연결·429·5xx)만 한 번 다시 한다. 시간 초과는 재시도하지
                        # 않는다. **마감 미들웨어보다 바깥**이어야 한다(목록 앞 = 바깥) —
                        # 그래야 시도마다 새 상한을 받고, 마감이 던진 `ModelCallTimeout` 이
                        # 재시도 판정에서 걸러진다. 재시도는 모델 호출 하나 안에서 일어나
                        # 호출 수(턴 상한)를 더 쓰지 않는다. 끝내 실패하면 그대로 올려
                        # 아래 예외 매핑을 탄다.
                        ModelRetryMiddleware(
                            max_retries=self._timeouts.max_retries,
                            # 멈춘 호출은 실행당 한 번, 시간이 남을 때만 (`transient.model_retry_policy`).
                            # 기다릴 시간은 스트리밍이면 무응답 한도, 끄면 SDK timeout 인 호출 상한이다.
                            # 스트리밍을 끄면 SDK timeout 과 호출 상한(CallDeadline)이 같은 600초라 대개
                            # 호출 상한이 먼저 걸리고(`ModelCallTimeout`, 재시도 안 함) 이 재시도는 드물다.
                            retry_on=model_retry_policy(
                                deadline=started + limit,
                                idle_seconds=(self._timeouts.idle_seconds
                                              if self._timeouts.streaming
                                              else self._timeouts.call_seconds)),
                            on_failure="error"),
                        CallDeadlineMiddleware(self._timeouts.call_seconds),
                        # 실행당 모델 호출 상한. 도달하면 예외로 끝나 「상한 도달」과 고장이 구분된다.
                        turn_limit_middleware(),
                        # 남은 호출 수를 도구 결과 꼬리말로 붙인다 — 모델 요청은 건드리지
                        # 않아 프롬프트 캐시 접두가 호출마다 이어진다 (`turn_budget.py` 헤더).
                        TurnBudgetMiddleware(MAX_TURNS),
                        # 가장 안쪽 — deepagents 가 붙이던 것과 같은 설정이다
                        # (`deepagents/graph.py::_append_prompt_caching_middleware`). Anthropic
                        # 모델이 아니면 아무것도 하지 않는다.
                        AnthropicPromptCachingMiddleware(unsupported_model_behavior="ignore")],
            # 스키마만 넘긴다 — 모델이 구조화 출력을 지원하면 그 형식 출력으로, 아니면
            # 도구 호출로 받는다 (LangChain 이 모델 정보를 보고 고른다). `ToolStrategy` 로
            # 못박으면 「이 도구로 답하라」 강제가 되는데, Sonnet 5.5 는 그 강제를 400 으로
            # 거절한다 (2026-12-18 로컬 job 3). 라이브러리가 모르는 모델의 정보는
            # `_with_known_limits` 가 채운다.
            response_format=AgentReport,
        )

        def elapsed() -> float:
            return round(time.monotonic() - started, 1)

        try:
            result = await run_with_deadline(
                agent.ainvoke(
                    {"messages": [{"role": "user", "content": instruction}]},
                    # 상한은 위 미들웨어가 건다. 이것은 그래프가 멈추지 않을 때를 위한 안전망이다
                    # (`RECURSION_LIMIT_PER_TURN` 주석).
                    {"recursion_limit": MAX_TURNS * RECURSION_LIMIT_PER_TURN},
                ),
                limit=limit,
            )
        except ModelCallLimitExceededError:
            return RunResult(text="", tool_calls=counts, elapsed_seconds=elapsed(),
                             error=turn_cap_message())
        except ModelCallTimeout as slow:
            # 실행 전체 한도가 아니라 모델 호출 하나의 상한이다 — 원인과 초가 다르다.
            # 같은 시간 초과 단계로 가도록 문장에 「안에 끝나지 않았다」를 유지한다
            # (`session.py::failure_stage_for_error`).
            return RunResult(text="", tool_calls=counts, elapsed_seconds=elapsed(),
                             error=f"모델 호출 하나가 호출당 상한 {slow.seconds:g}초 안에 "
                                   f"끝나지 않았다")
        except silent_model_errors as silent:
            # 모델이 클라이언트 timeout 동안 아무것도 보내지 않았다. 스트리밍이면 청크 사이
            # 무응답 한도(`idle_seconds`), 끄면 응답 전체 한도(`call_seconds`)다 — `_model_kwargs`
            # 가 SDK 에 건 값. 응답 머리 전에 멈추면 SDK 가 `APITimeoutError` 로 감싸고, 스트림
            # 도중에 멈추면 `httpx.ReadTimeout` 이 그대로 온다 (`anthropic/_base_client.py` 는
            # `send` 만 감싼다). 어느 쪽이든 시작 실패가 아니라 시간 초과 단계다.
            t = self._timeouts
            what, seconds = (("청크 사이 무응답 한도", t.idle_seconds) if t.streaming
                             else ("응답 시간 한도", t.call_seconds))
            return RunResult(
                text="", tool_calls=counts, elapsed_seconds=elapsed(),
                error=f"모델이 {seconds:g}초 동안 아무것도 보내지 않아 호출이 {what} 안에 "
                      f"끝나지 않았다 ({type(silent).__name__})")
        except (TimeoutError, asyncio.TimeoutError):
            # 작업 공간에 쓰인 것은 남지만 작업이 성공을 보고하지 않았으므로 백엔드가
            # 버린다 (구판 DR-009). `run` 과 같은 규약 — 예외가 아니라 `error` 문장이다.
            return RunResult(text="", tool_calls=counts, elapsed_seconds=elapsed(),
                             error=f"{limit}초 안에 끝나지 않았다 (NFR-PERF-002)")
        except ScopeChangedError:
            # 범위 변경은 재시도로 풀린다. 세션이 다른 단계로 기록해야 하므로 삼키지
            # 않는다 (`session.py::run_agent` 의 분기).
            raise
        except Exception as exc:
            last = last_stage(counts)
            # 원문은 로그에 남긴다 — 관리자에게는 번역문이 나가므로 여기가 유일한 원본이다.
            logger.warning("agent 실패 원문 — job=%s stage=%s: %r", job_id, last, exc)
            return RunResult(
                text="", tool_calls=counts, elapsed_seconds=elapsed(),
                error=_admin_error_message(exc, last))

        messages = result.get("messages") or []
        # 구조 강제(`response_format`)가 성공하면 답변은 스키마 모양으로 온다 —
        # 자유 텍스트 마지막 메시지보다 잡소리가 섞일 여지가 준다(AgentReport 참고).
        # 스키마 검증이 끝내 실패해 `structured_response`가 안 채워진 경우에만
        # 마지막 메시지로 되돌아간다. 어느 경로든 안전망을 한 번 더 건다.
        structured = result.get("structured_response")
        if structured is not None:
            text = getattr(structured, "summary", None) or ""
        else:
            text = _text_of(getattr(messages[-1], "content", "")) if messages else ""
        text = sanitize_admin_reply(text)
        usage = _usage(messages)
        turns = _turns(messages)
        _log_usage(job_id, usage, turns=turns,
                   tool_calls=sum(counts.values()) if counts else 0,
                   elapsed_seconds=elapsed())
        return RunResult(
            text=text, tool_calls=counts,
            input_tokens=int(usage.get("input_tokens", 0) or 0),
            output_tokens=int(usage.get("output_tokens", 0) or 0),
            turns=turns, elapsed_seconds=elapsed())

    async def _run(self, instruction: str, root: Path, scope_key: str,
                   job_id: str, tool_log: Path,
                   limit: int = CALL_TIMEOUT_SECONDS) -> tuple[str, dict, int]:
        from deepagents import (
            GeneralPurposeSubagentProfile,
            HarnessProfile,
            create_deep_agent,
            register_harness_profile,
        )
        from langchain.chat_models import init_chat_model
        from langchain_mcp_adapters.client import MultiServerMCPClient

        client = MultiServerMCPClient(_server_config(root, scope_key, job_id, tool_log))
        tools = await client.get_tools()

        # `register_harness_profile` keys its lookup off the model *name*, so it
        # still gets the string — only `create_deep_agent` needs the instance to
        # carry credentials (a string there means `os.environ` again).
        register_harness_profile(
            self.model,
            HarnessProfile(
                excluded_tools=EXCLUDED_BUILTIN_TOOLS,
                general_purpose_subagent=GeneralPurposeSubagentProfile(enabled=False),
            ),
        )
        model = init_chat_model(self.model, **self._credential_kwargs(self.model))
        agent = create_deep_agent(
            model=model,
            tools=tools,
            subagents=[],
            # Deliberately almost empty. The standards live in the `guide` tool so
            # both runtimes read the same copy — and so that a difference between
            # them is a harness difference, not a prompt difference.
            system_prompt="사내 위키 편집 에이전트다. `guide` 도구를 먼저 불러 작업 방식을 확인한다.",
        )

        verify_mcp_tools({getattr(t, "name", "") for t in tools})

        result = await run_with_deadline(
            agent.ainvoke(
                {"messages": [{"role": "user", "content": instruction}]},
                # Two turns per step in langgraph terms (model, then tools).
                {"recursion_limit": MAX_TURNS * 2},
            ),
            limit=limit,
        )

        messages = result.get("messages") or []
        text = sanitize_admin_reply(
            str(getattr(messages[-1], "content", "")) if messages else "")
        return text, _usage(messages), _turns(messages)


def last_stage(counts: dict) -> str:
    """마지막에 부른 도구 이름. 세는 쪽이 방금 부른 도구를 늘 맨 뒤로 옮겨 둔다."""
    return next(reversed(counts), "시작 전")


def _count(counts: dict, name: str) -> None:
    counts[name] = counts.pop(name, 0) + 1


def langchain_tools(tools: list, counter: dict | None = None,
                    repeat_guard=None) -> list:
    """`AgentTool` 목록을 LangChain 도구로 감싼다.

    LangChain 임포트를 이 파일 안에 둔다 — 배포 의존성을 깔지 않은 설치에서도
    `agent_runtime.tools` 는 임포트돼야 한다.

    `counter` 를 주면 **호출될 때마다 이름별로 세고, 방금 부른 이름을 맨 뒤로 옮긴다**
    (`last_stage`). 그래프 상태에서 세지 않는 이유는
    상한 예외로 끝난 실행에서는 그 상태를 받지 못하기 때문이다.

    `call` 이 코루틴 함수면 `coroutine=` 으로 넘긴다. sync 자리에 넣으면 LangChain 이
    코루틴 객체를 그대로 도구 결과로 삼아 모델이 `<coroutine object ...>` 를 읽는다 —
    도구가 아무 일도 안 하고 성공한 것처럼 보인다. 위키 편집 도구가 전부 async 다
    (S15P11B106-152).

    `repeat_guard` 를 주면 **동일 호출·동일 결과의 연속 반복을 경고로 바꾼다**
    (S15P11B106-316). MCP 서버 디스패처의 가드(S15P11B106-311)와 같은 규칙인데,
    운영 위키 경로는 MCP 없이 이 래퍼로 도구를 부르므로 여기가 그 경로의 배선 지점이다.
    """
    import inspect

    from langchain_core.tools import StructuredTool

    def wrap(tool):
        if inspect.iscoroutinefunction(tool.call):
            if counter is None and repeat_guard is None:
                return {"coroutine": tool.call}

            async def acalled(**kwargs):
                if counter is not None:
                    _count(counter, tool.name)
                result = await tool.call(**kwargs)
                if repeat_guard is not None:
                    warning = repeat_guard.note(tool.name, kwargs, result)
                    if warning is not None:
                        return warning
                return result

            return {"coroutine": acalled}

        if counter is None and repeat_guard is None:
            return {"func": tool.call}

        def called(**kwargs):
            if counter is not None:
                _count(counter, tool.name)
            result = tool.call(**kwargs)
            if repeat_guard is not None:
                warning = repeat_guard.note(tool.name, kwargs, result)
                if warning is not None:
                    return warning
            return result

        return {"func": called}

    return [StructuredTool.from_function(
        **wrap(tool), name=tool.name, description=tool.description,
        args_schema=tool.input_schema) for tool in tools]


def _usage(messages: list) -> dict:
    """Sum token usage across the run.

    Unlike the CLI's numbers these are the real thing — no foreign system prompt
    inflating the cache fields — so they are comparable between DeepAgents runs and
    to the API baseline, but not to CLI runs.
    """
    total = {"input_tokens": 0, "output_tokens": 0,
             "cache_read": 0, "cache_creation": 0}
    for message in messages:
        usage = getattr(message, "usage_metadata", None) or {}
        total["input_tokens"] += int(usage.get("input_tokens", 0) or 0)
        total["output_tokens"] += int(usage.get("output_tokens", 0) or 0)
        # 캐시 적중을 빼면 예산이 몇 배 틀린다 — 같은 입력 토큰이라도 `cache_read` 로
        # 청구되면 정가의 일부다. `complete` 경로가 이미 이 값을 들고 다닌다.
        details = usage.get("input_token_details") or {}
        total["cache_read"] += int(details.get("cache_read", 0) or 0)
        total["cache_creation"] += int(details.get("cache_creation", 0) or 0)
    return total


def _log_usage(job_id: str, usage: dict, *, turns: int, tool_calls: int,
               elapsed_seconds: float) -> None:
    """토큰·턴을 한 줄로 남긴다. RunResult 가 담지만 아무도 찍지 않아 "왜 이 비용인가" 를
    사후에 알 방법이 없었다. cache_read 를 함께 내야 캐시가 도는지 보인다."""
    logger.info(
        "deepagents usage job=%s turns=%s input=%s output=%s "
        "cache_read=%s cache_creation=%s tool_calls=%s elapsed=%.1fs",
        job_id, turns,
        usage.get("input_tokens", 0), usage.get("output_tokens", 0),
        usage.get("cache_read", 0), usage.get("cache_creation", 0),
        tool_calls, elapsed_seconds,
    )


def _silent_model_errors() -> tuple[type[BaseException], ...]:
    """모델 클라이언트의 무응답 timeout 예외들. 선택 의존성이라 늦게 임포트한다."""
    import httpx

    try:
        import anthropic
    except ImportError:
        return (httpx.TimeoutException,)
    return (anthropic.APITimeoutError, httpx.TimeoutException)


def _turns(messages: list) -> int:
    """Model turns, counted the way the CLI reports `num_turns`."""
    return sum(1 for m in messages if getattr(m, "type", "") == "ai")


def _text_of(content) -> str:
    """응답 content 를 문자열로. block 목록으로 오는 경우가 있다."""
    if isinstance(content, str):
        return content
    parts = []
    for block in content or []:
        if isinstance(block, str):
            parts.append(block)
        elif isinstance(block, dict) and block.get("type") == "text":
            parts.append(block.get("text", ""))
    return "".join(parts)
