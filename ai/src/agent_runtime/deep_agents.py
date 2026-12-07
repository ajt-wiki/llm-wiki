"""Runtime backed by DeepAgents.

Adapted from the deepagents-lucas-llmwiki spike that preceded this repo, where
DeepAgents driving the *Lucas* MCP tools was verified. **This server has not
been verified with it** — the tool names, the `scope` argument and the
`pages/{pageKey}.md` addressing are all ours, so the first run against it is a
smoke test, not a measurement.

실행 경로는 셋이고 만드는 방법이 둘이다 (점검 2026-12-07 항목 5·7).

  * `arun`(편집 에이전트)·`arun_with_tools`(챗봇) — deepagents 가 아니라 langchain
    `create_agent` 로 직접 만든다. 도구는 프로세스 안의 `wiki_agent_tools`·호출자가 준 목록뿐이고
    미들웨어(호출 상한·호출 마감·Anthropic 프롬프트 캐싱, 편집 에이전트는 요약·재시도까지)를
    명시적으로 붙인다 — 구성이 프로세스 이력(어떤 하네스 프로필이 먼저 등록됐나)에 기대지
    않는다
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
(NFR-PERF-002), an explainable failure (NFR-AI-003), a traceable step
(NFR-MNT-002) — has to work here, and this module is where it lives.

Optional dependency: install with `uv sync --extra deepagents`.
"""

from __future__ import annotations

import asyncio
import logging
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
TIERS = (FAST, QUALITY)

# DeepAgents' built-ins. Every one of these is a way around the MCP server.
EXCLUDED_BUILTIN_TOOLS = frozenset({
    "write_todos", "ls", "read_file", "write_file", "edit_file",
    "glob", "grep", "execute", "task",
})

SERVER_MODULE = "wiki_mcp.local_server"

# NFR-PERF-002: a document over ten minutes must be failed. The CLI runtime gets
# this from a subprocess timeout; here it has to be enforced in the loop.
CALL_TIMEOUT_SECONDS = 600

# 편집 에이전트의 모델 호출 상한. 프레임워크 기본값이 10~25 사이이고, SWE-agent 실행의 중앙값이
# 12턴·75% 가 18턴 안에 끝난다(arXiv 2405.15793). 상한은 품질 손잡이가 아니라 폭주 방지다.
# 2026-12-07 사용자가 25로 정했다. 이전 60은 실패한 실행이 한 시간 가까이 돌게 했다.
MAX_TURNS = 25

# 문맥 요약 설정. GMS 요청 크기벽(~42K)이 없어졌으므로 그 아래로 눌러 둘 이유가 사라졌다.
# 이전 34K 는 요약을 너무 자주 일으켜 편집 근거를 잃게 했다. 100K 는 Anthropic context
# editing 기본(100K)에 맞춘 값이고 compaction 기본(150K)·deepagents 기본(170K)보다 낮다 —
# 긴 문맥에서 성능이 떨어지는 연구들이 있어 한계 근처까지 끌지 않는다. 유지분은 메시지 수가
# 아니라 토큰으로 정한다(큰 읽기 결과 몇 개가 메시지 6개를 채울 수 있다).
COMPACTION_TRIGGER = ("tokens", 100_000)
COMPACTION_KEEP = ("tokens", 20_000)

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
            pass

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
    사례가 있었다. `response_format=ToolStrategy(AgentReport)`로 마지막 답변을 이
    필드 하나로 강제하면, 자유 텍스트 마지막 메시지보다 그 필드에 잡소리가 섞일 여지가
    준다 — 완전한 차단은 아니라 `reply_sanitizer`를 이중으로 걸어둔다.
    """

    summary: str = Field(min_length=1, description=(
        "비개발자 관리자에게 보여줄 2~3문장 보고. 시스템 용어(scope·frontmatter·lint·"
        "error·warn 등)나 내부 파일 경로(pages/*.md, document-N, sources/N 등)를 "
        "쓰지 않는다. 점검이 끝났다는 말로 시작하거나 끝맺지 않고, 첫 단어부터 곧바로 "
        "반영된 내용을 설명한다."
    ))


class DeepAgentsRuntime:
    """Drives one ingest through a single DeepAgents coordinator."""

    name = "deepagents"

    # `run()` 은 `_server_config` 로 MCP 서버를 별도 프로세스에 띄우고, `arun()` 은 도구를
    # 이 프로세스에서 만든다. 창구 모드는 후자로만 성립한다 (`base.py::runs_tools_in_process`).

    def __init__(self, model: str = "anthropic:claude-sonnet-4-6", *,
                 fast_model: str | None = None, quality_model: str | None = None,
                 credentials: dict[str, tuple[str, str]] | None = None,
                 chat_model=None, timeouts: ModelTimeouts | None = None):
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
        model = init_chat_model(requested, **kwargs,
                                **self._credential_kwargs(requested))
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
                # it because the job never reported success (DR-009).
                return RunResult(
                    text="", tool_calls=read_counts(tool_log),
                    elapsed_seconds=round(time.monotonic() - started, 1),
                    error=f"{limit}초 안에 끝나지 않았다 (NFR-PERF-002)",
                )
            except Exception as exc:
                counts = read_counts(tool_log)
                # NFR-AI-003 wants a step, not just a message. The last tool the
                # agent reached is the closest thing to one.
                last = max(counts, key=counts.get) if counts else "시작 전"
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

        return init_chat_model(self.model, **self._model_kwargs(),
                               **self._credential_kwargs(self.model))

    def _summarization_middleware(self, backend):
        """문맥 압축 미들웨어.

        deepagents 기본 요약은 트리거가 170K/0.85 라 너무 늦게 터진다. 트리거를 100K 로 낮춰
        압축하고, 최근 20K 토큰은 보존한다. 요약 콜은 FAST 티어(haiku)로 싸게 돈다.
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
        return _compaction_middleware_class()(
            model=summary_model, backend=backend,
            trigger=COMPACTION_TRIGGER, keep=COMPACTION_KEEP,
        )

    async def arun_with_tools(self, guide: str, question: str, *, tools: list,
                              max_turns: int, timeout: int,
                              response_format=None) -> RunResult:
        """MCP 없이 도구를 직접 붙여 돈다. 챗봇 전용이다. **호출자의 루프에서 돈다.**

        `run` 과 달리 임시 디렉터리도 MCP 클라이언트도 만들지 않는다 — 쓰기가 없다.

        **비동기가 정본이고 `run_with_tools` 가 껍데기다.** 뒤집으면(요청마다 `asyncio.run`)
        모델 클라이언트의 연결 풀이 **닫힌 루프에 묶여** 두 번째 요청부터 전부
        `RuntimeError: Event loop is closed` 로 죽는다 — 그것이 `APIConnectionError` 로 감싸
        여 올라와 네트워크 장애처럼 보인다. Spring 실연동에서 확인했다 (2026-07-31): 서버
        기동 후 첫 질문만 답하고 그다음은 전부 실패했다.
        """
        started = time.monotonic()
        text, calls, structured, hit_limit = await self._run_with_tools(
            guide, question, tools, max_turns, timeout, response_format)
        return RunResult(text=text, tool_calls=calls, turns=sum(calls.values()),
                         structured=structured,
                         error="turn_limit" if hit_limit else None,
                         elapsed_seconds=round(time.monotonic() - started, 2))

    def run_with_tools(self, guide: str, question: str, *, tools: list,
                       max_turns: int, timeout: int,
                       response_format=None) -> RunResult:
        """`arun_with_tools` 의 sync 껍데기. **돌고 있는 루프 안에서는 부르지 않는다** —
        스크립트와 테스트용이다. 서버는 `arun_with_tools` 를 그대로 await 한다.
        """
        return asyncio.run(self.arun_with_tools(
            guide, question, tools=tools, max_turns=max_turns, timeout=timeout,
            response_format=response_format))

    async def _run_with_tools(self, guide: str, question: str, tools: list,
                              max_turns: int, timeout: int, response_format):
        """챗봇 에이전트를 langchain `create_agent` 로 직접 만든다 — 편집 에이전트(`arun`)와 같다.

        deepagents 로 만들 때는 내장 도구(`ls`·`read_file`·`task`…)를 빼는 일이 전역 하네스
        프로필에 달려 있었고, 그 프로필은 편집 실행만 등록했다. 그래서 서버가 막 떠 편집이
        없으면 챗봇에 내장 도구·범용 서브에이전트·기본 요약이 붙고, 편집이 한 번 돌고 나면
        빠졌다 — 같은 질문의 구성이 프로세스 이력에 따라 달랐다. 여기서는 붙는 것이 전부
        목록에 보인다: 챗봇 도구, 아래 미들웨어, 구조 응답.
        """
        from langchain.agents import create_agent
        from langchain.agents.middleware import ModelCallLimitMiddleware
        from langchain.agents.middleware.model_call_limit import (
            ModelCallLimitExceededError,
        )
        from langchain_anthropic.middleware import AnthropicPromptCachingMiddleware

        # 턴 상한을 미들웨어로 건다. `recursion_limit` 만 쓰면 GraphRecursionError 가 나고
        # 그것이 일반 예외로 잡혀 「모델 호출 실패」로 뭉개진다 — 상한 도달과 고장을
        # 구분할 수 없게 된다.
        #
        # `exit_behavior="error"` 다. `"end"` 는 영어 안내문(`Model call limits
        # exceeded: ...`)을 마지막 AI 메시지로 끼워 정상 종료처럼 끝내므로, 상한 도달을
        # 알아내려면 그 문장을 문자열로 대조해야 한다 — 그 문장이 바뀌면 조용히 상한이
        # 「빈 답변」이나 심지어 사용자에게 나가는 영어 답변으로 새어나간다.
        limit = ModelCallLimitMiddleware(thread_limit=max_turns, exit_behavior="error")
        # **도구 호출은 우리가 센다.** 상한 예외로 끝나면 그래프 상태를 못 받아 「몇 번
        # 읽었나」가 사라지고, 호출자는 상한 도달과 「모델 호출이 매번 실패했다」를 구분할 수
        # 없게 된다 (그 둘은 이름이 달라야 한다).
        counted: dict[str, int] = {}
        agent = create_agent(
            self._chat_model(),
            tools=langchain_tools(tools, counted),
            system_prompt=guide,          # 지침은 여기에만. 질문과 겹쳐 싣지 않는다.
            middleware=[_read_first_middleware(), limit,
                        CallDeadlineMiddleware(self._timeouts.call_seconds),
                        # 가장 안쪽 — deepagents 가 붙이던 것과 같은 설정이다 (`arun` 참고).
                        AnthropicPromptCachingMiddleware(unsupported_model_behavior="ignore")],
            response_format=response_format,
        )
        hit_limit = False
        try:
            result = await run_with_deadline(
                agent.ainvoke(
                    {"messages": [{"role": "user", "content": question}]},
                    # 상한은 위 미들웨어가 건다. 이것은 그래프가 멈추지 않을 때의 안전망이다 —
                    # langgraph 기본(25)은 미들웨어 노드 때문에 상한보다 먼저 터진다(`arun` 참고).
                    {"recursion_limit": max_turns * 10},
                ),
                limit=timeout,
            )
        except ModelCallLimitExceededError:
            # 상한 도달은 고장이 아니라 상한 도달이다. 호출자가 자기 오류 이름으로 바꾼다.
            # 그때까지 실제로 읽은 횟수를 함께 낸다 — 도구를 한 번도 못 불렀다면 그것은
            # 상한이 아니라 모델 호출 실패이고, 이름이 달라야 한다.
            return "", dict(counted), None, True
        messages = result.get("messages") or []
        # 구조화 응답은 **도구 호출로 온다** (LangChain `ToolStrategy`): 모델이 스키마
        # 이름의 도구를 부르고 그 인자가 응답이 된다. 그것은 조회가 아니므로 세지 않는다 —
        # 세면 위키도 일정도 읽지 않은 실행이 「조회했다」로 통과한다 (2026-07-31 확인).
        # `counted` 는 우리가 감싼 도구만 세므로 그 문제가 애초에 없다.
        calls = dict(counted)
        # 안전망(S15P11B106-243 검증 중 실측): 지시문이 개발 용어·내부 파일 경로를 쓰지
        # 말라고 못 박아도 모델이 가끔 어긴다. 구조 강제가 없는 호출(`response_format`
        # 미지정)은 여기서 나가는 텍스트가 사용자에게 그대로 보일 수 있어 마지막에 한 번
        # 더 거른다.
        text = sanitize_admin_reply(_text_of(messages[-1].content)) if messages else ""
        structured = result.get("structured_response")
        # pydantic 인스턴스로 온다. 계약 조립 쪽은 dict 를 다루므로 여기서 맞춘다 —
        # `agent_runtime` 이 `wiki_api` 의 모델을 알 필요가 없게 하는 경계이기도 하다.
        if hasattr(structured, "model_dump"):
            structured = structured.model_dump()
        return text, calls, structured, hit_limit

    async def arun(self, instruction: str, *, fs, scope_id: str, root: Path,
                   scope_key: str, job_id: str,
                   timeout: int | None = None) -> RunResult:
        """MCP 하위 프로세스 없이 위키를 고친다 (S15P11B106-152).

        `run` 과 같은 일을 하되 도구를 `wiki_agent_tools` 로 이 프로세스 안에서 만든다.
        그래야 창구 모드(`FederatedVaultFS`)가 성립한다 — 열람 허가값과 중단 신호가
        프로세스 경계를 못 넘는다 (설계 §3.7, `wiki_tools.py` 헤더).

        **호출자의 루프에서 돈다.** `arun_with_tools` 와 같은 이유다: 요청마다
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
        from langchain.agents.middleware import (ModelCallLimitMiddleware,
                                                 ModelRetryMiddleware)
        from langchain.agents.middleware.model_call_limit import (
            ModelCallLimitExceededError,
        )
        from langchain.agents.structured_output import ToolStrategy
        from langchain_anthropic.middleware import AnthropicPromptCachingMiddleware

        from wiki_mcp.tools.guide import GUIDE_TEXT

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
        tools = langchain_tools(specs, counts)

        # 요약 오프로드용 backend 는 이 작업의 임시 루트에 둔다 — 텍스트 요약이라 거의 안 쓰인다.
        compaction_backend = FilesystemBackend(root_dir=str(root), virtual_mode=True)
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
                        ModelCallLimitMiddleware(run_limit=MAX_TURNS, exit_behavior="error"),
                        # 남은 호출 수를 도구 결과 꼬리말로 붙인다 — 모델 요청은 건드리지
                        # 않아 프롬프트 캐시 접두가 호출마다 이어진다 (`turn_budget.py` 헤더).
                        TurnBudgetMiddleware(MAX_TURNS),
                        # 가장 안쪽 — deepagents 가 붙이던 것과 같은 설정이다
                        # (`deepagents/graph.py::_append_prompt_caching_middleware`). Anthropic
                        # 모델이 아니면 아무것도 하지 않는다.
                        AnthropicPromptCachingMiddleware(unsupported_model_behavior="ignore")],
            response_format=ToolStrategy(AgentReport),
        )

        def elapsed() -> float:
            return round(time.monotonic() - started, 1)

        try:
            result = await run_with_deadline(
                agent.ainvoke(
                    {"messages": [{"role": "user", "content": instruction}]},
                    # 상한은 위 미들웨어가 건다. 이것은 그래프가 멈추지 않을 때를 위한 안전망이다.
                    # 미들웨어 노드 때문에 모델 호출 한 번이 슈퍼스텝 5개쯤이다(실측: 20회에 100).
                    # 그래서 *4 는 미들웨어보다 먼저 터져 상한 문장을 가린다 — 넉넉히 *10.
                    {"recursion_limit": MAX_TURNS * 10},
                ),
                limit=limit,
            )
        except ModelCallLimitExceededError:
            return RunResult(text="", tool_calls=counts, elapsed_seconds=elapsed(),
                             error=f"{TURN_CAP_MARKER}{MAX_TURNS}회)에 도달했다")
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
            # 버린다 (DR-009). `run` 과 같은 규약 — 예외가 아니라 `error` 문장이다.
            return RunResult(text="", tool_calls=counts, elapsed_seconds=elapsed(),
                             error=f"{limit}초 안에 끝나지 않았다 (NFR-PERF-002)")
        except ScopeChangedError:
            # 범위 변경은 재시도로 풀린다. 세션이 다른 단계로 기록해야 하므로 삼키지
            # 않는다 (`session.py::run_agent` 의 분기).
            raise
        except Exception as exc:
            last = max(counts, key=counts.get) if counts else "시작 전"
            return RunResult(
                text="", tool_calls=counts, elapsed_seconds=elapsed(),
                error=f"{type(exc).__name__} (마지막 도달 단계: {last}): {exc}")

        messages = result.get("messages") or []
        # 구조 강제(`response_format`)가 성공하면 답변은 도구 호출 인자로 온다 —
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


def _read_first_middleware():
    """챗봇의 첫 모델 호출은 조회 도구 중 하나를 반드시 부르게 한다.

    구조 응답(`ToolStrategy`)이 있으면 LangChain 은 `tool_choice="any"` 로 묶는데, 그 「아무 도구」에
    신고 도구(`AnswerReport`)도 들어간다. 그래서 모델이 첫 호출에서 신고 도구를 골라 아무것도 읽지
    않고 끝낼 수 있었다 — 2026-12-07 실제 구성에서 혼합 질문 8회 중 3회, 그중 1회는 다시 돌려도 같아
    사용자에게 503 이 나갔다(`NO_WIKI_OR_SCHEDULE_WAS_READ`). 첫 호출(아직 도구 결과가 없을 때)에만
    구조 응답을 빼고 `tool_choice="any"` 를 걸어 조회 도구만 고르게 한다. 그 뒤로는 그대로다.
    """
    from langchain.agents.middleware import AgentMiddleware
    from langchain_core.messages import ToolMessage

    class ReadFirstMiddleware(AgentMiddleware):
        async def awrap_model_call(self, request, handler):
            if not any(isinstance(m, ToolMessage) for m in request.messages):
                request = request.override(response_format=None, tool_choice="any")
            return await handler(request)

        def wrap_model_call(self, request, handler):
            if not any(isinstance(m, ToolMessage) for m in request.messages):
                request = request.override(response_format=None, tool_choice="any")
            return handler(request)

    return ReadFirstMiddleware()


def langchain_tools(tools: list, counter: dict | None = None) -> list:
    """`AgentTool` 목록을 LangChain 도구로 감싼다.

    LangChain 임포트를 이 파일 안에 둔다 — 배포 의존성을 깔지 않은 설치에서도
    `agent_runtime.tools` 는 임포트돼야 한다.

    `counter` 를 주면 **호출될 때마다 이름별로 센다.** 그래프 상태에서 세지 않는 이유는
    상한 예외로 끝난 실행에서는 그 상태를 받지 못하기 때문이다.

    `call` 이 코루틴 함수면 `coroutine=` 으로 넘긴다. sync 자리에 넣으면 LangChain 이
    코루틴 객체를 그대로 도구 결과로 삼아 모델이 `<coroutine object ...>` 를 읽는다 —
    도구가 아무 일도 안 하고 성공한 것처럼 보인다. 위키 편집 도구가 전부 async 다
    (S15P11B106-152).
    """
    import inspect

    from langchain_core.tools import StructuredTool

    def wrap(tool):
        if inspect.iscoroutinefunction(tool.call):
            if counter is None:
                return {"coroutine": tool.call}

            async def acalled(**kwargs):
                counter[tool.name] = counter.get(tool.name, 0) + 1
                return await tool.call(**kwargs)

            return {"coroutine": acalled}

        if counter is None:
            return {"func": tool.call}

        def called(**kwargs):
            counter[tool.name] = counter.get(tool.name, 0) + 1
            return tool.call(**kwargs)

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
