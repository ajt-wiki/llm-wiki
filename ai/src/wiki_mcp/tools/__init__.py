"""Derived from lucas-llmwiki `mcp/tools/__init__.py`.

`register` takes `get_scope_key` and `fs_factory` rather than importing a store,
so the same tools run against the local work space now and a Spring adapter later.
"""

import asyncio


def register(mcp, get_scope_key, fs_factory) -> None:
    from .delete import register as register_delete
    from .guide import register as register_guide
    from .lint import register as register_lint
    from .read import register as register_read
    from .scope import register as register_scope
    from .search import register as register_search
    from .write import register as register_write

    register_guide(mcp, get_scope_key, fs_factory)
    register_scope(mcp, get_scope_key, fs_factory)
    register_search(mcp, get_scope_key, fs_factory)
    register_read(mcp, get_scope_key, fs_factory)
    register_write(mcp, get_scope_key, fs_factory)
    register_delete(mcp, get_scope_key, fs_factory)
    register_lint(mcp, get_scope_key, fs_factory)
    _one_call_at_a_time(mcp)


def _one_call_at_a_time(mcp) -> None:
    """이 서버의 도구 호출을 한 번에 하나씩 돌린다.

    모델은 한 응답에 도구 호출을 여럿 낸다. LangGraph `ToolNode` 는 그것을
    `asyncio.gather` 로 동시에 돌리는데, 도구와 저장 계층은 한 번에 하나만 돈다고 보고
    짜여 있다 — `LocalVaultFS.write` 는 「작업 층 행이 있나 → 없으면 INSERT」이고,
    `edit` 은 본문을 읽고(`get`) 고쳐 쓰는(`write`) 두 단계다. 그 사이 `await` 에 다른
    호출이 끼면 둘 다 INSERT 해 UNIQUE 에 걸리거나, 같은 옛 본문에서 출발한 나중 수정이
    앞 수정을 조용히 덮는다. 2026-12-18 job 5(교체 재조정, 같은 페이지 `edit` 여럿)가
    앞의 것으로 죽었다 — `tests/runtime/test_parallel_tool_calls.py`.

    **도구 한 번 전체를 잠근다.** 저장 계층 메서드마다 잠그면 INSERT 충돌은 막아도
    `edit` 의 읽기와 쓰기 사이는 여전히 열려 있다.

    **여기서 감싸는 이유**: 두 전송(AI 서버의 in-process 도구, 사람용 stdio MCP 서버)이
    모두 이 함수를 지난다. 래핑 지점은 `repeat_guard`·`telemetry` 와 같은
    `ToolManager.call_tool` 디스패처다 — 개별 도구 함수를 감싸면 인자 모델 해석이 깨진다
    (`repeat_guard` docstring). 잠금은 등록마다 하나라 다른 세션과 공유하지 않는다.
    """
    manager = mcp._tool_manager
    original = manager.call_tool
    lock = asyncio.Lock()

    async def serialized(name, arguments, context=None, convert_result=False):
        async with lock:
            return await original(name, arguments, context=context,
                                  convert_result=convert_result)

    manager.call_tool = serialized
