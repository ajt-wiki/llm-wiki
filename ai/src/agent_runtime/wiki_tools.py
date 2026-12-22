"""위키 편집 도구를 런타임에 직접 붙인다 — 하위 프로세스가 없다 (S15P11B106-152).

**구현과 전송을 나눈다** (설계 §3.7). 도구 구현은 `wiki_mcp/tools/*` 하나이고 전송만
둘이다.

| 소비자 | 전송 |
| --- | --- |
| 사람 (터미널 Claude Code) | stdio MCP 서버 (`wiki_mcp/local_server.py`) |
| AI 서버의 자동 실행 | 이 파일 (in-process) |

자동 실행이 하위 프로세스를 그만두는 이유는 두 가지가 그 경계를 못 넘어서다.

  * **열람 허가값.** 창구 모드(`FederatedVaultFS`)는 `X-Wiki-Capability` 가 있어야
    본문을 당긴다. CLI 인자는 `/proc/<pid>/cmdline` 이 world-readable 이라 못 쓰고,
    계약이 마스킹을 요구하는 값이다
  * **중단 신호.** 범위 변경(`ScopeChangedError`)을 프로세스 밖으로 넘길 길이 없다

**잃는 것**: 프로세스 경계가 주던 「프로세스 1개 = 스코프 1개 = 작업 1개」 격리가
규율로 내려온다. 도구를 그 스코프·그 작업에 묶는 일을 **이 함수 한 곳에서만** 하고,
`tests/agent_runtime/test_wiki_tools.py` 가 그것을 고정한다. 사람용 MCP 는 프로세스
격리를 그대로 유지한다.

이 모듈은 `wiki_mcp` 를 임포트한다 — 의존 방향(`wiki_api → agent_runtime → wiki_mcp`)
그대로다. 반대로 `wiki_mcp` 가 `AgentTool` 을 알면 그 방향이 깨진다.
"""

from __future__ import annotations

import dataclasses
import inspect
from collections.abc import Callable

from .tools import AgentTool

# 사람용 stdio MCP 에만 있는 도구.
HUMAN_ONLY_TOOLS = frozenset({"list_scopes", "guide"})


def wiki_agent_tools(fs, scope_key: str, *,
                     on_scope: Callable[[str], None] | None = None) -> list[AgentTool]:
    """`fs` 하나에 묶인 위키 편집 도구 전부.

    `on_scope` 는 도구가 저장소를 고를 때마다 그 스코프를 받는다 — 테스트가 격리 규율을
    확인하는 통로다. 운영에서는 안 넘긴다.
    """
    from mcp.server.fastmcp import FastMCP

    from wiki_mcp.tools import register

    mcp = FastMCP(name="LLM Wiki (in-process)")

    # **스코프와 저장소는 호출자가 정한다.** MCP 서버판(`local_server.py`)이 프로세스
    # 인자로 하던 일을 여기서 클로저로 한다 — 모델이 다른 스코프를 달라고 할 수단이 없다.
    def get_scope_key(ctx) -> str:      # noqa: ARG001 - 전송 표면이 요구하는 인자
        if on_scope is not None:
            on_scope(scope_key)
        return scope_key

    register(mcp, get_scope_key, lambda key: fs)   # noqa: ARG005 - key 는 위에서 고정됐다

    # `list_tools()` 는 코루틴인데 이 함수는 sync 다. 툴 목록은 등록 직후 고정이고 I/O 가
    # 없으므로 매니저에서 직접 읽는다 — 도구 조립 때문에 호출자를 async 로 만들지 않는다.
    # 사람용 도구는 뺀다. `list_scopes` — 범위가 작업마다 고정이라 에이전트가 볼 이유가 없다.
    # `guide` — 지침은 편집 에이전트의 시스템 프롬프트다(`deep_agents.py::arun`). 도구로 두면
    # 실행마다 첫 모델 호출을 그것을 부르는 데 쓴다 (점검 2026-12-07 항목 5).
    tools = [_as_agent_tool(mcp, spec, scope_key) for spec in mcp._tool_manager.list_tools()
             if spec.name not in HUMAN_ONLY_TOOLS]
    # 이 함수가 실행 1건마다 불리므로 고치기 횟수도 실행마다 새로 센다. 절 자르기가 안쪽이다 —
    # 횟수 안내가 결과 끝에 붙으므로 바깥에서 자르면 안내까지 잘린다.
    return [limit_lint_rounds(show_coverage_once(t)) if t.name == "lint" else t for t in tools]


def show_coverage_once(tool: AgentTool) -> AgentTool:
    """「원본에서 빠졌을 수 있는 사실」 절을 실행마다 처음 한 번만 보인다.

    그 목록에는 넣지 않기로 한 문장(회의 일시·보관 기간)이 남는다. 매번 보이면 에이전트가 같은
    목록을 다시 검토하느라 턴을 쓴다 — 지시문으로 「한 번만」이라고 하는 대신 결정적으로 자른다.
    절은 보고서 맨 끝이다 (`wiki_mcp/tools/lint.py` 의 `COVERAGE_HEADING`).
    """
    from wiki_mcp.tools.lint import COVERAGE_HEADING

    marker = "\n\n" + COVERAGE_HEADING
    shown = False

    async def call(**kwargs) -> str:
        nonlocal shown
        result = tool.call(**kwargs)
        if inspect.isawaitable(result):
            result = await result
        if marker not in result:
            return result
        if shown:
            return result[:result.index(marker)]
        shown = True
        return result

    return dataclasses.replace(tool, call=call)


def limit_lint_rounds(tool: AgentTool, max_rounds: int = 2) -> AgentTool:
    """고칠 것이 남은 `lint` 결과가 `max_rounds` 번을 넘으면 근거 오류는 그만 고치라고 덧붙인다.

    에이전트가 각주를 `edit` 하나에 하나씩 고치다(16→8→2→1) 턴 상한에 걸려 업로드 전체가
    실패한 일이 있었다 (설계 §4 C5). 고치기를 거듭할수록 고쳐지는 비율이 떨어지므로
    (Debugging Decay Index, arXiv 2506.18403; Self-Refine) 2회에서 끊는다 — 2026-12-07
    사용자 결정이고 되돌릴 수 있다. 남은 근거 오류는 반영 게이트가 표시를 붙여 통과시킨다
    (`wiki_api/session.py.assert_lint_clean`). 「막는 것」은 여전히 막으므로 이 문장이
    게이트를 여는 것은 아니다.

    「고칠 것이 남은 결과」는 `ROUND_HEADINGS`(「막는 것」 또는 각주 근거 오류 묶음 머리줄)
    중 하나라도 든 결과다. 그 밖의 결과는 세지도 덧붙이지도 않는다.
    """
    from wiki_mcp.tools.lint import BLOCKING_FIX_CLAUSE, ROUND_HEADINGS

    stop = (f"\n\n**고치기 횟수({max_rounds}회)를 다 썼다.** 각주 근거 오류는 더 고치지 않는다. "
            f"남은 「막는 것」은 {BLOCKING_FIX_CLAUSE}. 그 밖에는 지금 상태로 작업을 마친다.")
    failing_rounds = 0

    async def call(**kwargs) -> str:
        nonlocal failing_rounds
        result = tool.call(**kwargs)
        if inspect.isawaitable(result):
            result = await result
        if not any(heading in result for heading in ROUND_HEADINGS):
            return result
        failing_rounds += 1
        return result + stop if failing_rounds > max_rounds else result

    return dataclasses.replace(tool, call=call)


def _as_agent_tool(mcp, spec, scope_key: str) -> AgentTool:
    """MCP 도구 하나를 에이전트 도구로 감싼다. `scope` 는 스키마에서 빼고 서버가 넣는다.

    도구마다 필수였던 `scope` 인자는 작업마다 고정된 값을 모델에게 되묻는 것이었다. 틀리면
    「범위를 찾을 수 없다」로 턴만 날렸다. 예전 모델이 습관대로 `scope` 를 넘겨도 여기서
    `scope_key` 로 덮어쓴다 — 오류도 없고 다른 범위에 닿지도 않는다.
    """
    async def call(**kwargs) -> str:
        kwargs["scope"] = scope_key
        # **`call_tool` 의 반환 모양이 두 가지다.** 보통은 (콘텐츠 블록, 구조화 결과)
        # 튜플인데 `structured_output=False` 인 도구(`read`)는 블록 목록만 준다.
        # 튜플로 단정하고 풀면 그 도구에서 `ValueError: not enough values to unpack`
        # 이 난다 — Spring 실연동에서 밟았다 (2026-08-01).
        result = await mcp.call_tool(spec.name, kwargs)
        if isinstance(result, tuple) and len(result) == 2:
            blocks, structured = result
            if isinstance(structured, dict) and "result" in structured:
                return str(structured["result"])
        else:
            blocks = result
        return "\n".join(str(getattr(b, "text", "")) for b in blocks)

    return AgentTool(name=spec.name, description=spec.description or "",
                     input_schema=_without_scope(spec.parameters), call=call)


def _without_scope(schema: dict) -> dict:
    """입력 스키마에서 `scope` 를 properties 와 required 양쪽에서 뺀 사본."""
    schema = dict(schema)
    schema["properties"] = {k: v for k, v in schema.get("properties", {}).items()
                            if k != "scope"}
    if "required" in schema:
        schema["required"] = [k for k in schema["required"] if k != "scope"]
    return schema
