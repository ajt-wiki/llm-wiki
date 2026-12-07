"""Lint is the gate an ingest is judged by, so every check gets a case that fails
without it.

The citation checks carry the most weight: verifying that a footnote's location
and quote are really in the cited source is what turns "a footnote is present"
into "the claim is supported" (FR-WIKI-001, NFR-AI-002). That was the first item
on the earlier spike's unverified list.
"""

from ..conftest import SCOPE
from wiki_mcp.tools.lint import LintHandler
from wiki_mcp.tools.references import sync_references

GOOD_PAGE = """\
---
title: 연차 휴가
description: 입사일 기준 연차 발생과 이월
date: 2026-07-27
tags: [휴가, 인사]
category: 휴가 정책
---

연차는 입사일을 기준으로 산정한다[^1].

| 근속 | 연차 |
|---|---|
| 1년 | 15일 |

[^1]: 인사규정.pdf, 3장 휴가 — "연차는 입사일을 기준으로 산정한다"
"""


async def _page(fs, scope_id, content=GOOD_PAGE, *, link_from_index=True):
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, content, title="연차 휴가",
                   category="휴가 정책", tags=["휴가", "인사"])
    await sync_references(fs, scope_id, address, content)

    if link_from_index:
        index = await fs.get(scope_id, "index.md")
        index_body = (index["content"] or "") + f"\n\n- [연차 휴가]({address})"
        await fs.write(scope_id, "index.md", index_body)
        await sync_references(fs, scope_id, "index.md", index_body)
    return address


async def _lint(fs, scope_row, pattern="*"):
    return await LintHandler(fs, scope_row).run(pattern)


async def test_a_fully_ingested_page_passes(vault, scope_row):
    """What a finished ingest looks like: cited source, verified quote, linked
    from the hub. Everything below is one of those pieces missing."""
    _, scope_id, fs = vault
    await _page(fs, scope_id)
    report = await _lint(fs, scope_row)
    assert "lint 통과" in report, report


async def test_quote_not_in_the_source_is_an_error(vault, scope_row):
    """The check that catches a paraphrase dressed as a quotation."""
    _, scope_id, fs = vault
    content = GOOD_PAGE.replace(
        '"연차는 입사일을 기준으로 산정한다"', '"연차는 계약일을 기준으로 산정한다"')
    await _page(fs, scope_id, content)
    report = await _lint(fs, scope_row)
    assert "citation-quote-not-found" in report, report


async def test_quote_with_an_ellipsis_matches_each_segment(vault, scope_row):
    _, scope_id, fs = vault
    content = GOOD_PAGE.replace(
        '"연차는 입사일을 기준으로 산정한다"', '"연차는 입사일을 … 다음 해 3월까지 가능하다"')
    await _page(fs, scope_id, content)
    assert "citation-quote-not-found" not in await _lint(fs, scope_row)


async def test_a_markdown_link_inside_the_source_quote_still_matches(vault, scope_row):
    """The source sentence itself may wrap a word in a markdown link
    (`[Vestwell](https://...)`) — common in scraped handbook text (하네스 실측,
    2026-08-02~03, 04-benefits.md: 5건). Whether the model keeps the link syntax
    or copies just the visible text, it is the same claim; only the formatting
    differs, same as quote-mark style and emphasis."""
    from wiki_mcp.vaultfs.local import register_source

    _, scope_id, fs = vault
    await register_source(SCOPE, "102", "복지.pdf",
                          "401k는 [Vestwell](https://connect-b.vestwell.com/)이 운용한다.")
    content = GOOD_PAGE.replace("인사규정.pdf, 3장 휴가", "복지.pdf, 401k").replace(
        '"연차는 입사일을 기준으로 산정한다"', '"401k는 Vestwell이 운용한다"')
    await _page(fs, scope_id, content)
    assert "citation-quote-not-found" not in await _lint(fs, scope_row)


async def test_an_inline_code_span_inside_the_source_quote_still_matches(vault, scope_row):
    """원문이 채널명·도메인·명령어를 백틱으로 감싸는 경우(`#private-xxxxx`)가 잦은데,
    모델은 그 백틱을 빼고 인용한다 — 링크·따옴표·강조와 같은 서식 차이다.

    Sonnet 으로 하네스를 돌려 실측한 사례다 (2026-08-03, 12-communication.md 에서 2건:
    `#private-xxxxx` 채널명과 `posthog.co` 도메인). 백틱을 안 벗기면 정당한 인용이
    `citation-quote-not-found` 로 뜬다."""
    from wiki_mcp.vaultfs.local import register_source

    _, scope_id, fs = vault
    await register_source(SCOPE, "103", "소통.pdf",
                          "비공개 채널은 `#private-xxxxx` 를 앞에 붙인다.")
    content = GOOD_PAGE.replace("인사규정.pdf, 3장 휴가", "소통.pdf, 채널 규칙").replace(
        '"연차는 입사일을 기준으로 산정한다"', '"비공개 채널은 #private-xxxxx 를 앞에 붙인다"')
    await _page(fs, scope_id, content)
    assert "citation-quote-not-found" not in await _lint(fs, scope_row)


async def test_location_not_in_the_source_is_an_error(vault, scope_row):
    _, scope_id, fs = vault
    content = GOOD_PAGE.replace("3장 휴가 — ", "7장 특별휴가 — ")
    await _page(fs, scope_id, content)
    assert "citation-location-not-found" in await _lint(fs, scope_row)


async def test_citation_to_a_missing_source_is_an_error(vault, scope_row):
    _, scope_id, fs = vault
    content = GOOD_PAGE.replace("인사규정.pdf", "없는문서.pdf")
    await _page(fs, scope_id, content)
    assert "unresolved-citation" in await _lint(fs, scope_row)


async def test_citation_without_a_location_is_a_warning(vault, scope_row):
    _, scope_id, fs = vault
    content = GOOD_PAGE.replace('인사규정.pdf, 3장 휴가 — "연차는 입사일을 기준으로 산정한다"',
                                "인사규정.pdf")
    await _page(fs, scope_id, content)
    assert "citation-without-location" in await _lint(fs, scope_row)


async def test_missing_category_is_an_error(vault, scope_row):
    _, scope_id, fs = vault
    await _page(fs, scope_id, GOOD_PAGE.replace("category: 휴가 정책\n", ""))
    assert "missing-category" in await _lint(fs, scope_row)


async def test_footnote_marker_in_frontmatter_is_an_error(vault, scope_row):
    """Seen in the first real ingest: the model copied its opening sentence,
    marker and all, into `description`."""
    _, scope_id, fs = vault
    await _page(fs, scope_id, GOOD_PAGE.replace(
        "description: 입사일 기준 연차 발생과 이월",
        "description: 입사일 기준 연차 발생과 이월[^1]"))
    assert "footnote-in-frontmatter" in await _lint(fs, scope_row)


async def test_footnote_used_without_definition_is_an_error(vault, scope_row):
    _, scope_id, fs = vault
    content = GOOD_PAGE.replace(
        '[^1]: 인사규정.pdf, 3장 휴가 — "연차는 입사일을 기준으로 산정한다"', "")
    await _page(fs, scope_id, content)
    assert "footnote-without-definition" in await _lint(fs, scope_row)


async def test_link_leaving_the_scope_is_an_error(vault, scope_row):
    _, scope_id, fs = vault
    await _page(fs, scope_id, GOOD_PAGE.replace(
        "연차는", "[없는 페이지](pages/deadbeef.md) 연차는"))
    assert "dangling-link" in await _lint(fs, scope_row)


async def test_page_the_hub_does_not_link_is_an_orphan(vault, scope_row):
    _, scope_id, fs = vault
    await _page(fs, scope_id, link_from_index=False)
    assert "orphan-page" in await _lint(fs, scope_row)


async def test_source_no_page_cites_is_an_error(vault, scope_row):
    """The data-loss detector: a document processed but reflected nowhere."""
    _, scope_id, fs = vault
    assert "uncited-source" in await _lint(fs, scope_row)


async def test_index_is_never_reported_stale(vault, scope_row):
    """index.md links to everything, so every ingest marks it stale. Seen on the
    first two-document run: warnings that would never clear."""
    _, scope_id, fs = vault
    address = await _page(fs, scope_id)
    await fs.propagate_staleness(scope_id, address)
    assert "stale-page" not in await _lint(fs, scope_row)


async def test_report_groups_errors_by_page_and_asks_for_one_edit(vault, scope_row):
    """막는 것을 페이지별로 묶어 보여 주고, 페이지마다 한 번의 `edit` 으로 고치라고 한다.

    묶지 않은 보고서를 받은 에이전트가 각주 하나에 `edit` 하나씩 고치다(16→8→2→1)
    턴 상한에 걸려 업로드 전체가 실패했다 (설계 §4 C5)."""
    from wiki_mcp.tools.lint import ERRORS_HEADING

    _, scope_id, fs = vault
    # 각주 정의 누락 — 게이트가 막는 구조 오류다.
    bad = GOOD_PAGE.replace("산정한다[^1].", "산정한다[^1][^9].")
    first = await _page(fs, scope_id, bad)
    second = await _page(fs, scope_id, bad.replace("description: 입사일 기준 연차 발생과 이월",
                                                   "description: 둘째 페이지"))
    report = await _lint(fs, scope_row)

    assert ERRORS_HEADING in report, report
    lines = report.splitlines()
    for address in (first, second):
        headers = [line for line in lines if line.startswith(f"**`{address}`**")]
        assert len(headers) == 1, report
    assert "페이지마다 위 항목을 모두 한 번의 `edit`으로 고친다 — 각주 하나씩 고치지 않는다." \
        in report, report


async def test_location_error_carries_the_footnote_label(vault, scope_row):
    """서버가 남은 근거 오류에 표시를 붙이려면 어느 각주인지 구조화된 필드로 알아야 한다."""
    _, scope_id, fs = vault
    content = GOOD_PAGE.replace("[^1]", "[^3]").replace("3장 휴가 — ", "7장 특별휴가 — ")
    await _page(fs, scope_id, content)

    issues = await LintHandler(fs, scope_row).collect()

    located = [i for i in issues if i.code == "citation-location-not-found"]
    assert located, issues
    assert all(i.footnote == "3" for i in located), located


async def test_a_citation_error_alone_gets_the_two_round_group_not_block(vault, scope_row):
    """위치를 못 찾은 각주는 게이트가 막지 않고 표시한다 — 「막는 것」이라고 쓰지 않는다.

    그래도 에이전트가 2회까지 고친다(2026-12-07 사용자 결정). 그래서 따로 묶고, 그 머리줄도
    고치기 횟수(`limit_lint_rounds`)가 센다."""
    from wiki_mcp.tools.lint import CITATION_HEADING
    from wiki_mcp.tools.references import UNVERIFIED_MARK

    _, scope_id, fs = vault
    await _page(fs, scope_id, GOOD_PAGE.replace("3장 휴가 — ", "7장 특별휴가 — "))
    report = await _lint(fs, scope_row)

    assert CITATION_HEADING == f"**2회까지 고친다 — 못 고치면 서버가 `{UNVERIFIED_MARK}`를 붙인다**"
    assert CITATION_HEADING in report, report
    assert "막는 것" not in report, report
    assert "[citation-location-not-found]" in report.split(CITATION_HEADING, 1)[1], report
    assert "이걸로 끝이다" not in report, report


async def test_a_block_issue_and_a_citation_error_show_both_groups(vault, scope_row):
    """구조 오류와 근거 오류가 같이 있으면 두 묶음이 따로 나오고, 각 이슈는 제 묶음에 있다."""
    from wiki_mcp.tools.lint import CITATION_HEADING, ERRORS_HEADING

    _, scope_id, fs = vault
    bad = (GOOD_PAGE.replace("3장 휴가 — ", "7장 특별휴가 — ")
           .replace("산정한다[^1].", "산정한다[^1][^9]."))
    await _page(fs, scope_id, bad)
    report = await _lint(fs, scope_row)

    assert ERRORS_HEADING in report and CITATION_HEADING in report, report
    block_part, citation_part = report.split(ERRORS_HEADING, 1)[1].split(CITATION_HEADING, 1)
    assert "[footnote-without-definition]" in block_part, report
    assert "[citation-location-not-found]" not in block_part, report
    assert "[citation-location-not-found]" in citation_part, report


async def test_index_md_gets_no_frontmatter_checks(vault, scope_row):
    """목차는 서버가 만들고 Spring 이 주는 본문에는 frontmatter 가 없다. 검사하면 매 실행이
    목차에 frontmatter 를 붙이느라 편집 한 번과 `lint` 한 번을 쓴다 (점검 항목 6)."""
    _, scope_id, fs = vault
    await fs.write(scope_id, "index.md", "# 목차\n\n- 아직 페이지가 없다\n")

    issues = await LintHandler(fs, scope_row).collect()

    frontmatter_codes = {"missing-frontmatter", "missing-title", "missing-description",
                         "missing-date", "missing-tags", "too-few-tags", "missing-category",
                         "footnote-in-frontmatter"}
    assert not [i for i in issues
                if i.address == "index.md" and i.code in frontmatter_codes], issues
