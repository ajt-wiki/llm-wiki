"""Derived from lucas-llmwiki `mcp/local_server.py`.

Local stdio MCP server. One process = one scope = one job.

Two properties come from that:

  * **Scope isolation is structural.** The process holds one scope's live
    directory, so no tool can reach another scope's pages. That is the local
    stand-in for the permission filter Spring applies, where an invisible page
    must 404 rather than 403 (FR-ACL-005, NFR-SEC-003).
  * **Writes cannot reach the served files.** Every write lands in
    `work/{jobId}/output` and the backend decides what is committed
    (legacy DR-007/008, API convention 10.2).

Usage:
    uv run python -m wiki_mcp.local_server --root ./data --scope ALL --job-id 9001
"""

import argparse
import asyncio
import logging
from pathlib import Path

logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s: %(message)s")
logger = logging.getLogger("llmwiki.mcp")


def _parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="LLM Wiki MCP 서버 (로컬 stdio)")
    parser.add_argument("root", nargs="?", default=".", help="저장소 루트 (/data/ajt에 해당)")
    parser.add_argument("--root", dest="root_flag", default=None, help="저장소 루트")
    parser.add_argument("--scope", default="ALL", help="이 서버가 다루는 scope_key (ALL 또는 공간 키)")
    parser.add_argument("--job-id", default=None, help="작업 ID. 없으면 읽기 전용 세션이다")
    parser.add_argument(
        "--tool-log", default=None,
        help="툴 호출을 한 줄씩 기록할 파일. 인자로 받는 이유는 telemetry.py 참고",
    )
    parser.add_argument(
        "--query-log", default=None,
        help=("검색어를 줄 단위 JSON 으로 기록할 파일. **개인정보·사내 내용이 남으므로 "
              "측정 세션에서만 켠다.** 목적은 설계 문서 §2.3 의 「변환 질의는 정확어 "
              "성격」 재검증이다 — telemetry.py 참고"),
    )
    return parser.parse_args()


def main() -> None:
    args = _parse_args()
    root = str(Path(args.root_flag or args.root).resolve())

    from mcp.server.fastmcp import FastMCP

    from wiki_mcp.repeat_guard import guard_repeated_calls
    from wiki_mcp.telemetry import count_tool_calls, enable_query_log
    from wiki_mcp.tools import register
    from wiki_mcp.vaultfs import LocalVaultFS

    mcp = FastMCP(
        name="LLM Wiki",
        instructions=(
            "사내 위키 서버다. 원본문서를 읽고 위키 페이지를 만들고 고칠 수 있다. "
            "`guide` 도구를 가장 먼저 불러 구조와 작업 순서를 확인한다."
        ),
    )

    # Scope and job come from the process, not the caller. A tool cannot ask for a
    # different scope, which is what makes the isolation hold under any permission
    # mode the client happens to run in.
    def _get_scope_key(ctx) -> str:
        return args.scope

    # **창구 모드(`FederatedVaultFS`)는 여기서 만들지 않는다.** 만들려면 이 프로세스가
    # `X-Wiki-Capability` 를 알아야 하는데, CLI 인자는 `/proc/<pid>/cmdline` 으로 같은
    # 호스트의 누구나 읽는다 — 계약이 마스킹을 요구하는 값이라 그 방식은 쓸 수 없다.
    # 그래서 창구 요청은 `wiki_api/session.py` 가 접수 시점에 거절하고
    # (`_assert_runtime_can_use_the_gateway`), 이 팩토리는 push 경로 그대로 남는다.
    # 무엇이 더 필요한지는 task-7 보고서에 적혀 있다 (전달 수단 + 중단 신호 경로).
    register(mcp, _get_scope_key, lambda key: LocalVaultFS(key, args.job_id))
    # 동일 호출·동일 결과의 연속 반복을 3회에서 끊는다 (S15P11B106-311).
    guard_repeated_calls(mcp)
    count_tool_calls(mcp, args.tool_log)
    if args.query_log:
        enable_query_log(args.query_log)

    # 색인을 서버와 **같은 태스크**에서 연다. 연결은 컨텍스트 변수에 있고(`vaultfs/local.py`)
    # 도구 호출은 서버 태스크의 컨텍스트를 물려받는다. 앞 판본처럼 별도
    # `run_until_complete` 로 열면 그 값이 서버 쪽으로 돌아오지 않는다.
    async def serve() -> None:
        await LocalVaultFS.open(root, args.scope, args.job_id)
        logger.info("MCP 서버 시작 — root %s, scope %s, job %s", root, args.scope, args.job_id)
        await mcp.run_stdio_async()

    asyncio.run(serve())


if __name__ == "__main__":
    main()
