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


def test_guide_caps_searches_at_three():
    assert "검색은 최대 3번" in GUIDE_TEXT
    assert "여러 번 부른다" not in GUIDE_TEXT


def test_guide_says_what_to_do_when_the_amended_page_is_missing():
    assert ("개정·후속 문서가 가리키는 원래 페이지가 목록에 없으면 찾지 말고 이 문서 내용으로 "
            "페이지를 만든다.") in " ".join(GUIDE_TEXT.split())
