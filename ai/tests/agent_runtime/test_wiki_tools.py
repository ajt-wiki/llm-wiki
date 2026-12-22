"""위키 편집 도구를 하위 프로세스 없이 런타임에 직접 붙인다 (S15P11B106-152).

구현은 `wiki_mcp/tools/*` 하나로 두고 전송만 둘이다 — 사람이 터미널에서 붙여 쓰는
stdio MCP 서버(`local_server.py`)와, AI 서버의 자동 실행이 쓰는 이 in-process 경로다
(설계 §3.7). 두 전송이 같은 `register()` 를 통과하는지를 여기서 고정한다.
"""

import tempfile
from pathlib import Path

import pytest

from agent_runtime.wiki_tools import wiki_agent_tools
from wiki_mcp.vaultfs import LocalVaultFS


@pytest.fixture
async def fs():
    root = Path(tempfile.mkdtemp(prefix="ajt-tools-"))
    await LocalVaultFS.open(root, "D1", "job-1")
    yield LocalVaultFS("D1", "job-1")
    await LocalVaultFS.close()


async def test_every_mcp_tool_comes_across(fs):
    """전송이 둘이어도 도구 목록은 하나여야 한다.

    빠진 도구가 있으면 자동 실행만 조용히 능력이 줄어든다 — MCP 경로로 돌린 실험과
    비교가 안 된다.
    """
    names = {tool.name for tool in wiki_agent_tools(fs, "D1")}

    assert names == {"search", "read",
                     "create", "edit", "append", "merge", "delete", "lint"}


async def test_guide_is_not_an_agent_tool(fs):
    """지침은 편집 에이전트의 시스템 프롬프트다 — 도구로 다시 부를 이유가 없다. 사람용 MCP 에는 남는다."""
    assert "guide" not in {t.name for t in wiki_agent_tools(fs, "D1")}


async def test_list_scopes_is_not_an_agent_tool(fs):
    """범위는 작업마다 고정이다 — 에이전트가 목록을 볼 이유가 없다. 사람용 MCP 에는 남는다."""
    assert "list_scopes" not in {t.name for t in wiki_agent_tools(fs, "D1")}


async def test_no_agent_tool_schema_asks_for_a_scope(fs):
    """서버가 이미 아는 값을 모델에게 묻지 않는다 — 스키마에도 필수 목록에도 없어야 한다."""
    for tool in wiki_agent_tools(fs, "D1"):
        assert "scope" not in tool.input_schema.get("properties", {}), tool.name
        assert "scope" not in tool.input_schema.get("required", []), tool.name


async def test_a_tool_returns_the_text_the_model_reads(fs):
    tools = {tool.name: tool for tool in wiki_agent_tools(fs, "D1")}

    text = await tools["search"].call(mode="list")

    assert isinstance(text, str)
    assert text


async def test_the_schema_does_not_leak_the_mcp_context_argument(fs):
    """도구 함수의 첫 인자는 `ctx: Context` 다. 그것이 스키마에 남으면 모델이 채우려 든다."""
    tools = {tool.name: tool for tool in wiki_agent_tools(fs, "D1")}

    assert "ctx" not in tools["read"].input_schema.get("properties", {})
    assert "path" in tools["read"].input_schema["properties"]


async def test_the_scope_comes_from_the_caller_not_the_model(fs):
    """프로세스 경계가 주던 스코프 격리가 in-process 에서는 규율로 내려온다 (설계 §3.7).

    도구를 만드는 이 한 곳이 스코프를 묶는다 — 모델이 `scope` 인자에 무엇을 넣든
    저장소는 호출자가 준 것 하나다. 그 규율을 여기서 고정한다.
    """
    seen: list[str] = []
    tools = {t.name: t for t in wiki_agent_tools(fs, "D1", on_scope=seen.append)}
    await tools["search"].call(mode="list")

    assert seen == ["D1"]


async def test_a_wrong_scope_from_the_model_is_overridden(fs):
    """예전 모델이 `scope` 를 습관대로 넣어도 오류 없이, 다른 범위에 닿지 않고 처리된다."""
    seen: list[str] = []
    tools = {t.name: t for t in wiki_agent_tools(fs, "D1", on_scope=seen.append)}

    text = await tools["read"].call(scope="D9", path="index.md")

    assert "D9" not in text
    assert text
    assert seen == ["D1"]


async def test_a_write_lands_in_the_work_layer(fs):
    """쓰기가 있는 경로다 — 도구가 실제로 저장소에 닿는지 확인한다."""
    tools = {tool.name: tool for tool in wiki_agent_tools(fs, "D1")}

    await tools["create"].call(title="재택근무 규정",
                               content="재택근무는 주 2일까지 가능하다.\n",
                               category="근무", tags=["근태"])

    changes = await fs.pending_changes(
        (await fs.resolve_scope("D1"))["id"])
    assert [c["type"] for c in changes] == ["create"]


async def test_a_tool_that_declares_no_structured_output_still_returns_text(fs):
    """`read` 는 `structured_output=False` 라 `call_tool` 이 블록 목록만 준다.

    다른 도구는 (블록, 구조화 결과) 튜플이다. 튜플로 단정하고 풀면 이 도구에서만
    `ValueError: not enough values to unpack` 이 나고, 에이전트는 `guide` 까지 성공한
    뒤 첫 `read` 에서 죽는다 — Spring 실연동에서 밟았다 (2026-08-01).
    """
    tools = {tool.name: tool for tool in wiki_agent_tools(fs, "D1")}

    text = await tools["read"].call(path="index.md")

    assert isinstance(text, str)
    assert text


async def test_every_tool_returns_a_string(fs):
    """반환 모양이 도구마다 다르다는 것을 한 번 더, 전수로 고정한다."""
    tools = wiki_agent_tools(fs, "D1")
    args = {"guide": {},
            "search": {"query": "연차"},
            "read": {"path": "index.md"}}

    for tool in tools:
        if tool.name not in args:
            continue
        assert isinstance(await tool.call(**args[tool.name]), str), tool.name


# ----- 각주 고치기 2회 (설계 §4 C5) -------------------------------------------


def _fake_async(fn):
    async def call(**kwargs):
        return fn(**kwargs)
    return call


async def test_third_failing_lint_round_tells_the_agent_to_stop():
    """고칠 것이 남은 `lint` 결과가 세 번째로 오면 근거 오류는 그만 고치라고 덧붙인다.

    고치기를 거듭할수록 고쳐지는 비율이 떨어진다 — 2회 뒤에 남은 근거 오류는 서버가
    표시를 붙여 반영한다 (`api/session.py.assert_lint_clean`). 남은 「막는 것」은 고치지 않으면
    반영되지 않는다."""
    from agent_runtime.tools import AgentTool
    from agent_runtime.wiki_tools import limit_lint_rounds
    from wiki_mcp.tools.lint import BLOCKING_FIX_CLAUSE, ERRORS_HEADING

    calls = iter([f"{ERRORS_HEADING} — 끝내기 전에 모두 고친다"] * 3)
    tool = limit_lint_rounds(
        AgentTool("lint", "", {}, call=_fake_async(lambda **k: next(calls))), 2)

    first, second, third = [await tool.call() for _ in range(3)]

    assert "고치기 횟수(2회)를 다 썼다" not in first + second
    assert "고치기 횟수(2회)를 다 썼다" in third
    assert "각주 근거 오류는 더 고치지 않는다" in third
    assert "「막는 것」" in third
    assert BLOCKING_FIX_CLAUSE in third


async def test_a_citation_only_report_counts_as_a_round():
    """근거 오류만 남은 보고서에는 「막는 것」이 없지만 에이전트가 고칠 것이 있다 — 횟수에
    들어가고, 세 번째에 그만 고치라는 안내가 붙는다."""
    from agent_runtime.tools import AgentTool
    from agent_runtime.wiki_tools import limit_lint_rounds
    from wiki_mcp.tools.lint import CITATION_HEADING, LintHandler, LintIssue

    issue = LintIssue("error", "citation-location-not-found", "pages/a.md",
                      "각주 `^1`: 위치를 찾을 수 없다", footnote="1")
    report = LintHandler(object(), {"id": "1", "scope_key": "D1"})._report(
        [(issue, "server")], checked=[{}])
    assert CITATION_HEADING in report and "막는 것" not in report, report
    tool = limit_lint_rounds(AgentTool("lint", "", {}, call=_fake_async(lambda **k: report)), 2)

    first, second, third = [await tool.call() for _ in range(3)]

    assert "고치기 횟수(2회)를 다 썼다" not in first + second
    assert "고치기 횟수(2회)를 다 썼다" in third
    assert "각주 근거 오류는 더 고치지 않는다" in third


async def test_passing_lint_is_untouched():
    """통과한 결과는 세지도 덧붙이지도 않는다."""
    from agent_runtime.tools import AgentTool
    from agent_runtime.wiki_tools import limit_lint_rounds

    passing = "**lint 통과** — D1 범위, 3건 검사."
    tool = limit_lint_rounds(AgentTool("lint", "", {}, call=_fake_async(lambda **k: passing)), 2)

    results = [await tool.call() for _ in range(4)]

    assert results == [passing] * 4


async def test_the_source_review_section_is_shown_only_once_per_run():
    """「원본에서 빠졌을 수 있는 사실」은 실행마다 한 번만 보인다.

    넣지 않기로 한 문장(회의 일시 등)은 다음 `lint` 에도 그대로 남는다. 매번 보이면 에이전트가
    같은 목록을 다시 검토하느라 턴을 쓴다 — 절을 잘라 내 결정적으로 막는다."""
    from agent_runtime.tools import AgentTool
    from agent_runtime.wiki_tools import show_coverage_once
    from wiki_mcp.tools.lint import COVERAGE_HEADING

    head = "**lint 통과** — D1 범위, 3건 검사."
    report = f"{head}\n\n{COVERAGE_HEADING} — 한 번만 본다\n- [uncovered-source-fact] `sources/1` — 9월"
    tool = show_coverage_once(AgentTool("lint", "", {}, call=_fake_async(lambda **k: report)))

    first, second, third = [await tool.call() for _ in range(3)]

    assert first == report
    assert second == third == head


async def test_the_factory_lint_tool_cuts_the_review_section_before_counting_rounds():
    """횟수 안내는 결과 끝에 붙으므로, 절을 자르는 것이 안쪽이어야 안내가 잘리지 않는다."""
    from agent_runtime.tools import AgentTool
    from agent_runtime.wiki_tools import limit_lint_rounds, show_coverage_once
    from wiki_mcp.tools.lint import COVERAGE_HEADING, ERRORS_HEADING

    report = f"{ERRORS_HEADING} — 고친다\n\n{COVERAGE_HEADING} — 한 번만 본다\n- 9월"
    tool = limit_lint_rounds(show_coverage_once(
        AgentTool("lint", "", {}, call=_fake_async(lambda **k: report))), 2)

    results = [await tool.call() for _ in range(3)]

    assert COVERAGE_HEADING in results[0] and COVERAGE_HEADING not in results[1]
    assert results[2].endswith("지금 상태로 작업을 마친다.")


async def test_the_lint_tool_from_the_factory_counts_rounds_per_run(fs):
    """`wiki_agent_tools` 가 `lint` 에 횟수 제한을 건다. 횟수는 호출(= 실행 1건)마다 따로다."""
    scope_id = (await fs.resolve_scope("D1"))["id"]
    # 고칠 것이 늘 남는 페이지 — frontmatter 가 없다.
    await fs.write(scope_id, await fs.allocate_page(scope_id), "frontmatter 없는 본문\n")
    tools = {t.name: t for t in wiki_agent_tools(fs, "D1")}

    results = [await tools["lint"].call() for _ in range(3)]
    fresh = {t.name: t for t in wiki_agent_tools(fs, "D1")}["lint"]

    assert "고치기 횟수(2회)를 다 썼다" in results[2], results[2]
    assert "고치기 횟수(2회)를 다 썼다" not in await fresh.call()
