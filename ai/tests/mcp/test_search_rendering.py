"""push 검색 렌더링 형식 회귀 테스트.

`tools/search.py` 의 건별 렌더링이 `_match_lines` 헬퍼로 뽑혀 나갔다 (설계 문서 §9.2.1
근방 리뷰 참고). 원본(`git show c402aba:ai/src/wiki_mcp/tools/search.py`)과 문자 단위로
대조해 동일함을 확인했지만, 그 사실을 잡아 두는 테스트가 없었다. 이 파일이 push 경로
(= 매치에 `origin` 키가 없는 행)의 출력 형식을 고정한다 — 헤더 문구, 건별 형식(쪽수·헤더
경로·`[보기]` 딥링크·코드 펜스), 빈 결과 문구.

형식을 새로 정하지 않는다 — 지금 나오는 문자열을 그대로 굳힌다.
"""

from wiki_mcp.config import settings
from wiki_mcp.tools.search import SearchHandler

SCOPE_ROW = {"id": "scope-1", "scope_key": "D1-D2"}


class FakeFS:
    """`fs.search_chunks` 표면만 흉내 낸다. `origin` 키를 넣지 않아 push 경로를 탄다."""

    def __init__(self, matches):
        self.matches = matches

    async def search_chunks(self, scope_id, query, limit, kind_filter=None):
        return self.matches


async def test_push_search_renders_page_and_breadcrumb_and_deep_link_and_fence():
    match = {
        "address": "pages/a3f2c1d4.md",
        "title": "휴가 규정",
        "kind": "page",
        "page": 3,
        "header_breadcrumb": "휴가 규정 > 3장 연차",
        "content": "연차는 입사일을 기준으로 산정한다. 이월은 다음 해 3월까지 가능하다.",
    }
    handler = SearchHandler(FakeFS([match]), SCOPE_ROW)

    result = await handler.search("연차", "*", None, 10)

    expected = (
        "**1건** — `연차`:\n\n"
        "**pages/a3f2c1d4.md** (3쪽) — 휴가 규정 "
        f"[보기]({settings.APP_URL}/wiki/D1-D2/pages/a3f2c1d4.md)\n"
        "  휴가 규정 > 3장 연차\n"
        "```\n"
        "연차는 입사일을 기준으로 산정한다. 이월은 다음 해 3월까지 가능하다.\n"
        "```\n"
    )
    assert result == expected


async def test_push_search_without_page_or_breadcrumb_omits_them():
    match = {
        "address": "pages/b7e1f2a9.md",
        "title": "보안 규정",
        "kind": "page",
        "content": "장비 반출은 사전 승인이 필요하다.",
    }
    handler = SearchHandler(FakeFS([match]), SCOPE_ROW)

    result = await handler.search("반출", "*", None, 10)

    expected = (
        "**1건** — `반출`:\n\n"
        "**pages/b7e1f2a9.md** — 보안 규정 "
        f"[보기]({settings.APP_URL}/wiki/D1-D2/pages/b7e1f2a9.md)\n"
        "```\n"
        "장비 반출은 사전 승인이 필요하다.\n"
        "```\n"
    )
    assert result == expected


async def test_push_search_with_no_matches_reports_the_empty_message():
    handler = SearchHandler(FakeFS([]), SCOPE_ROW)

    result = await handler.search("없는말", "*", None, 10)

    # 빈 결과가 다음 행동을 알려 준다 — 문구가 막다른 길이면 에이전트가 낱말만 바꿔
    # 검색을 되풀이하다 턴을 다 쓴다 (점검 2026-12-07 §0 실패 2).
    assert result == ("`없는말`에 해당하는 것이 D1-D2 범위에 없다. 검색은 낱말 단위다. "
                      "한 낱말로 다시 찾는다. 두 번 찾아도 없으면 그 내용은 위키에 없다 — "
                      "새로 만든다.")
