"""검색 도구 설명과 guide 가 검색을 끝낼 길을 준다 (점검 2026-12-07 항목 3·4).

실제 구성에서 개정 문서(`03-service-rules-amendment.md`)가 가리키는 원래 페이지가 없자
에이전트가 검색만 40번 부르다 `GraphRecursionError` 로 죽었다. 설명은 원본문서를 검색할 수
있다고 약속했고(연합 모드에서는 늘 0건), guide 는 「키워드를 바꿔 여러 번」 부르라고만 했다.
"""

from mcp.server.fastmcp import FastMCP

from wiki_mcp.tools import register
from wiki_mcp.tools.guide import GUIDE_TEXT
from wiki_mcp.vaultfs import LocalVaultFS
from ..conftest import JOB_ID, SCOPE


async def _search_description() -> str:
    mcp = FastMCP(name="test")
    register(mcp, lambda ctx: SCOPE, lambda key: LocalVaultFS(key, JOB_ID))
    return next(t.description for t in await mcp.list_tools() if t.name == "search")


async def test_search_description_says_it_searches_only_wiki_pages():
    description = await _search_description()
    assert "위키 페이지 본문만 검색한다" in description
    assert "`read`로 읽는다" in description
    assert "sources/*" not in description
    assert "원본문서와 위키를" not in description


def test_guide_says_what_to_do_when_the_page_is_missing():
    """검색을 끝낼 길은 횟수 규칙(「최대 3번」)이 아니라 판단 기준으로 준다(2026-12-11 지침 정리).
    전체 턴은 `TurnBudgetMiddleware` 가 따로 막는다."""
    flat = " ".join(GUIDE_TEXT.split())
    assert "페이지 목록에 없으면 다시 검색하지 말고 이 문서 내용으로 새로 만든다" in flat
    assert "여러 번 부른다" not in GUIDE_TEXT
