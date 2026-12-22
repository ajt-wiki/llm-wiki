"""반영 게이트가 이번 요청이 쓴 페이지의 깨진 내부 링크를 고치고 통과시킨다.

2026-12-07 실제 구성에서 `develop` 업로드가 22턴·184초 끝에
`[dangling-link] index.md — 본문 링크 pages/d8f7b92e3c01.md가 …` 로 실패했다. 위키 링크는
`create` 가 발급한 무작위 12자리 키(`pages/{key}.md`)를 써야 하는데, 에이전트는 제목으로
생각하고 그 키를 앞 도구 결과에서 베껴야 한다. 그 결과가 요약으로 사라지면 키를 지어낸다.

사용자 결정(2026-12-07): 마지막 검사가 결정적으로 고친다. 링크 글자가 이 범위의 페이지
하나의 제목과 같으면 그 주소로 바꾸고, 아니면 링크를 풀어 글자만 남긴다. 라이브 전용
페이지는 건드리지 않는다.
"""

import logging

import pytest

from wiki_api.errors import FailureStage, InternalError
from wiki_mcp.vaultfs import INDEX_ADDRESS

from .test_api_wiki import (INDEX_MD, LINK_TARGET_PAGE, LINKING_PAGE, LIVE_PAGE, PAGE_ADDRESS,
                            PAGE_MD, make_gateway)
from .test_lint_gate_marking import GOOD_LINE, _content, _session_with_page

MISSING = "pages/deadbeef0000.md"


def _titled(wiki_id: str, title: str) -> dict:
    return {
        "wikiId": wiki_id, "title": title, "summary": title,
        "categoryName": "근무 정책", "contentHash": f"h{wiki_id}",
        "contentMarkdown": (f"---\ntitle: {title}\ndescription: {title}\n"
                            "tags: [휴가, 근무]\ncategory: 근무 정책\n---\n\n본문.\n"),
    }


LEAVE_PAGE = _titled("abc123", "연차 휴가")
LEAVE_ADDRESS = "pages/abc123.md"


def _with_link(link: str, *, frontmatter=PAGE_MD) -> str:
    # 각주 근거 오류가 없는 본문 — 게이트가 링크 말고는 아무것도 손대지 않게 한다.
    return (frontmatter.rstrip()
            + f"\n\n회의는 정례로 연다[^2]. 휴가는 {link} 참고.\n\n{GOOD_LINE}\n")


async def test_dangling_link_with_matching_title_is_rewritten():
    body = _with_link(f"[연차 휴가]({MISSING})")
    async with _session_with_page(
            body, gateway=make_gateway([LIVE_PAGE, LEAVE_PAGE])) as session:
        await session.assert_lint_clean()
        content = await _content(session)
        row = await session.fs.get(session.scope_id, PAGE_ADDRESS)
        forward = await session.fs.get_forward_references(session.scope_id, PAGE_ADDRESS)

    assert f"[연차 휴가]({LEAVE_ADDRESS})" in content, content
    assert MISSING not in content, content
    # 다시 쓰면서 메타데이터를 잃지 않는다.
    assert row["title"] == "커뮤니케이션 가이드"
    assert row["tags"] == ["커뮤니케이션", "회의"]
    # 관계(`relationChanges`)는 참조 그래프에서 나간다 — 고친 링크가 거기 있어야 한다.
    assert LEAVE_ADDRESS in {edge["address"] for edge in forward}


async def test_dangling_link_without_match_is_unlinked():
    body = _with_link(f"[연차 휴가]({MISSING})")
    async with _session_with_page(body) as session:
        await session.assert_lint_clean()
        content = await _content(session)

    assert "휴가는 연차 휴가 참고." in content, content
    assert MISSING not in content, content


async def test_ambiguous_title_is_unlinked():
    body = _with_link(f"[연차 휴가]({MISSING})")
    gateway = make_gateway([LIVE_PAGE, LEAVE_PAGE, _titled("abc456", "연차 휴가")])
    async with _session_with_page(body, gateway=gateway) as session:
        await session.assert_lint_clean()
        content = await _content(session)

    assert "휴가는 연차 휴가 참고." in content, content
    assert "](pages/abc" not in content, content


async def test_index_md_dangling_link_is_repaired():
    async with _session_with_page(
            _with_link("[커뮤니케이션 가이드](pages/101.md)"),
            gateway=make_gateway([LIVE_PAGE, LEAVE_PAGE])) as session:
        await session.fs.write(session.scope_id, INDEX_ADDRESS,
                               INDEX_MD + f"- [연차 휴가]({MISSING}) — 휴가\n")
        await session.assert_lint_clean()
        index = (await session.fs.get(session.scope_id, INDEX_ADDRESS))["content"]

    assert f"- [연차 휴가]({LEAVE_ADDRESS}) — 휴가" in index, index
    assert MISSING not in index, index


async def test_bare_link_keeps_its_form_and_title_is_normalized(caplog):
    """`](x.md)` 꼴은 `](abc123.md)` 로 남는다 — 같은 페이지를 가리키는 두 꼴 중 그 페이지가
    이미 쓰던 꼴을 지킨다. 제목 비교는 앞뒤 공백·연속 공백·대소문자를 무시한다."""
    body = _with_link("[ 연차   휴가 ](deadbeef0000.md)")
    caplog.set_level(logging.INFO, logger="llmwiki.api")
    async with _session_with_page(
            body, gateway=make_gateway([LIVE_PAGE, LEAVE_PAGE])) as session:
        await session.assert_lint_clean()
        content = await _content(session)

    assert "[ 연차   휴가 ](abc123.md)" in content, content
    assert any("깨진 링크를 고쳤다" in r.getMessage() and "deadbeef0000.md" in r.getMessage()
               for r in caplog.records), caplog.text


async def test_external_links_untouched():
    body = _with_link(f"[x](https://e.com) [연차 휴가]({MISSING}) [메일](mailto:a@e.com)")
    async with _session_with_page(body) as session:
        await session.assert_lint_clean()
        content = await _content(session)

    assert "[x](https://e.com)" in content, content
    assert "[메일](mailto:a@e.com)" in content, content
    assert MISSING not in content, content


async def test_live_only_dangling_still_blocks_when_caused_by_this_request():
    """이번 요청이 지운 페이지를 라이브 페이지가 링크하면 지금처럼 막는다 — 남의 페이지
    본문은 고치지 않는다."""
    gateway = make_gateway([LIVE_PAGE, LINK_TARGET_PAGE, LINKING_PAGE])
    async with _session_with_page(_with_link("[커뮤니케이션 가이드](pages/101.md)"),
                                  gateway=gateway) as session:
        # 본문은 지연 적재다 — 에이전트가 읽은 것처럼 링크하는 페이지를 먼저 당긴다.
        await session.fs.get(session.scope_id, "pages/104.md")
        await session.fs.remove(session.scope_id, "pages/103.md")
        with pytest.raises(InternalError) as caught:
            await session.assert_lint_clean()
        linker = await session.fs.get(session.scope_id, "pages/104.md")

    assert caught.value.failure_stage is FailureStage.LINT_FAILED
    assert "dangling-link" in str(caught.value)
    assert linker["layer"] == "live"
    assert "[근로시간 상세](pages/103.md)" in linker["content"]


async def test_structural_error_still_blocks_after_repair():
    body = _with_link(f"[연차 휴가]({MISSING})",
                      frontmatter=PAGE_MD.replace("title: 커뮤니케이션 가이드\n", ""))
    async with _session_with_page(body) as session:
        with pytest.raises(InternalError) as caught:
            await session.assert_lint_clean()

    assert caught.value.failure_stage is FailureStage.LINT_FAILED
    assert "missing-title" in str(caught.value)
