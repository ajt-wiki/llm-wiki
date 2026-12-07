"""The write tools.

The footnote behaviours are why upstream was ported rather than rewritten; the
rest is this project's model — an allocated address, a required category, and an
explicit merge.
"""

from wiki_mcp.tools.write import (
    append_markdown_section,
    build_frontmatter,
    parse_frontmatter,
    renumber_colliding_footnotes,
    split_trailing_footnotes,
)
from wiki_mcp.tools.write import WriteHandler


# ----- footnote handling, from upstream -------------------------------------

def test_footnotes_stay_at_end_when_appending():
    existing = "본문 하나[^1].\n\n[^1]: 인사규정.pdf, 3장 휴가"
    result = append_markdown_section(existing, "## 새 절\n\n추가 내용.")
    body, footnotes = split_trailing_footnotes(result)
    assert footnotes == "[^1]: 인사규정.pdf, 3장 휴가"
    # Without the split the new section lands after the definition and the
    # citation stops rendering.
    assert result.index("## 새 절") < result.index("[^1]:")
    assert "## 새 절" in body


def test_colliding_footnote_ids_get_renumbered():
    existing = "가[^1] 나[^2].\n\n[^1]: a.pdf\n[^2]: b.pdf"
    result = renumber_colliding_footnotes(existing, "다[^1].\n\n[^1]: c.pdf")
    assert "[^1]" not in result
    assert "[^3]" in result


def test_non_colliding_footnote_ids_are_left_alone():
    addition = "나[^9].\n\n[^9]: b.pdf"
    assert renumber_colliding_footnotes("가[^1].\n\n[^1]: a.pdf", addition) == addition


def test_split_ignores_mid_document_definitions():
    content = "가[^1].\n\n[^1]: a.pdf\n\n## 뒤에 온 절\n\n산문."
    body, footnotes = split_trailing_footnotes(content)
    assert footnotes == ""
    assert body.endswith("산문.")


# ----- frontmatter ----------------------------------------------------------

def test_generated_description_drops_footnote_markers():
    """A marker in `description` renders as a literal `[^1]` in the index."""
    content = "연차는 입사일 기준으로 산정한다[^1].\n\n[^1]: 인사규정.pdf"
    built = build_frontmatter(content, "연차", "휴가 정책", ["휴가", "인사"], "2026-07-27")
    meta = parse_frontmatter(built)
    assert "[^" not in meta["description"]
    assert meta["category"] == "휴가 정책"


def test_existing_frontmatter_is_left_alone():
    content = "---\ntitle: 이미 있음\ncategory: 휴가\ntags: [a, b]\n---\n\n본문."
    assert build_frontmatter(content, "다른 제목", "다른 카테고리", ["x"], "") == content


# ----- tools ----------------------------------------------------------------

async def test_create_allocates_the_address(vault, scope_row):
    """The agent does not choose a path, so it cannot misfile a page and the
    category cannot leak into one (DR-019)."""
    _, scope_id, fs = vault
    handler = WriteHandler(fs, scope_row)
    response = await handler.create("연차 휴가", "## 산정\n\n입사일 기준.",
                                    ["휴가", "인사"], "휴가 정책", "")
    assert "pages/" in response
    pages = [d for d in await fs.list_documents(scope_id) if d["kind"] == "page"]
    assert len(pages) == 1
    assert pages[0]["category"] == "휴가 정책"


async def test_create_without_a_category_is_refused(vault, scope_row):
    _, scope_id, fs = vault
    handler = WriteHandler(fs, scope_row)
    assert "category" in await handler.create("연차", "본문.", ["휴가"], "", "")


async def test_create_reads_the_category_from_frontmatter(vault, scope_row):
    _, scope_id, fs = vault
    handler = WriteHandler(fs, scope_row)
    content = "---\ntitle: 연차\ncategory: 근태\ntags: [휴가, 인사]\n---\n\n본문."
    await handler.create("연차", content, [], "", "")
    pages = [d for d in await fs.list_documents(scope_id) if d["kind"] == "page"]
    assert pages[0]["category"] == "근태"


async def test_edit_refuses_an_ambiguous_match(vault, scope_row):
    _, scope_id, fs = vault
    handler = WriteHandler(fs, scope_row)
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, "같은 문장.\n\n같은 문장.",
                   title="x", category="c", tags=["a"])
    assert "2곳에서 일치" in await handler.edit(address, "같은 문장.", "다른 문장.")


# ----- 일치하지 않는 old_text 는 어디서 갈라졌는지 알려 준다 (2026-12-07 트레이스) --------
#
# upload-04 가 1,743자 old_text 를 보내 「일치하는 곳이 없다」로 실패했다. 앞 1,693자는 본문과
# 같았고 끝에서 `시행 일정 — "출장` 을 한 번 더 베꼈다. 실패 문장만 받은 에이전트는 페이지를
# 다시 읽고 두 번에 나눠 고쳐 2턴을 더 썼다.

LONG_PAGE = ("## 출장비\n\n숙박비는 실비로 정산한다.\n\n"
             "## 시행\n\n출장 식비 신설은 2024년 4월 1일 이후 출발하는 출장부터 적용한다.\n")


async def _page(fs, scope_id, content=LONG_PAGE):
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, content, title="출장", category="c", tags=["a"])
    return address


async def test_a_mismatch_says_where_the_old_text_diverged(vault, scope_row):
    _, scope_id, fs = vault
    address = await _page(fs, scope_id)
    stuttered = ("숙박비는 실비로 정산한다.\n\n## 시행\n\n출장 시행 — 출장 식비 신설은 "
                 "2024년 4월 1일 이후 출발하는 출장부터 적용한다.")

    response = await WriteHandler(fs, scope_row).edit(address, stuttered, "바뀐 내용")

    assert response.startswith("오류: old_text와 일치하는 곳이 없다")
    assert "앞 26자" in response                    # `숙박비는 … ## 시행\n\n출장 ` 까지 같다
    assert "시행 — 출장" in response                 # old_text 쪽 갈라진 곳
    assert "식비 신설은" in response                  # 본문 쪽 같은 자리
    assert "다시 읽지 않아도" in response
    assert (await fs.get(scope_id, address))["content"].count("바뀐 내용") == 0


async def test_a_whitespace_only_mismatch_is_named(vault, scope_row):
    _, scope_id, fs = vault
    address = await _page(fs, scope_id)

    response = await WriteHandler(fs, scope_row).edit(
        address, "숙박비는  실비로\n정산한다.", "숙박비는 정액이다.")

    assert "공백·줄바꿈만 다르다" in response


async def test_an_old_text_absent_from_the_start_asks_to_read_again(vault, scope_row):
    _, scope_id, fs = vault
    address = await _page(fs, scope_id)

    response = await WriteHandler(fs, scope_row).edit(address, "전혀 없는 문장이다.", "x")

    assert "첫 부분부터 본문에 없다" in response
    assert "`read`" in response


async def test_write_reports_the_impact_surface(vault, scope_row):
    """The feedback loop. Without it a single-turn ingest writes blind."""
    _, scope_id, fs = vault
    handler = WriteHandler(fs, scope_row)
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, "## 산정\n\n입사일 기준으로 센다.",
                   title="연차", category="휴가", tags=["휴가"])
    linking = await fs.allocate_page(scope_id)
    await handler._save(linking, f"자세한 것은 [연차]({address})를 본다.", "생성",
                        title="휴가 안내", category="휴가", tags=["휴가"])

    response = await handler.edit(address, "입사일 기준으로 센다.", "회계연도 기준으로 센다.")
    assert "이 페이지를 참조하는 페이지 1건" in response
    assert linking in response


# ----- 목차는 서버가 만든다 (점검 2026-12-07 항목 2) ----------------------------

async def _index_untouched(fs, scope_id) -> bool:
    return all(c["address"] != "index.md" for c in await fs.pending_changes(scope_id))


async def test_edit_on_the_index_is_refused_and_writes_nothing(vault, scope_row):
    """Spring 은 목차를 `indexEntries` 로만 받고, 그것을 서버가 페이지 제목과 설명으로
    만든다. 에이전트가 고친 목차 본문은 어디에도 쓰이지 않는다 — 턴만 쓴다."""
    from wiki_mcp.vaultfs import INDEX_IS_SERVER_OWNED

    _, scope_id, fs = vault
    handler = WriteHandler(fs, scope_row)
    index = (await fs.get(scope_id, "index.md"))["content"]
    first_line = index.splitlines()[0]

    assert INDEX_IS_SERVER_OWNED in await handler.edit("index.md", first_line, "# 다른 목차")
    assert INDEX_IS_SERVER_OWNED in await handler.append("index.md", "- [연차](pages/x.md)")
    assert await _index_untouched(fs, scope_id)
    assert (await fs.get(scope_id, "index.md"))["content"] == index


async def test_the_impact_surface_does_not_list_the_index(vault, scope_row):
    """「이 페이지를 참조하는 페이지 — 같이 손볼지 확인」에 목차가 나오면 에이전트가 목차를
    고치러 갔다가 거절당한다. 목차는 서버가 다시 만든다."""
    from wiki_mcp.tools.references import sync_references

    _, scope_id, fs = vault
    handler = WriteHandler(fs, scope_row)
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, "## 산정\n\n입사일 기준으로 센다.",
                   title="연차", category="휴가", tags=["휴가"])
    index = (await fs.get(scope_id, "index.md"))["content"] + f"\n- [연차]({address})\n"
    await fs.write(scope_id, "index.md", index)
    await sync_references(fs, scope_id, "index.md", index)

    response = await handler.edit(address, "입사일 기준으로 센다.", "회계연도 기준으로 센다.")
    assert "참조하는 페이지" not in response
    assert "index.md" not in response


async def test_merge_never_touches_the_index(vault, scope_row):
    """`merge` 도 목차를 남길 쪽이나 흡수할 쪽으로 받지 않는다. 흡수 쪽은 예전에 남길
    페이지를 먼저 쓰고 나서 목차 제거에서 실패해 반쯤 된 병합을 남겼다."""
    from wiki_mcp.vaultfs import INDEX_IS_SERVER_OWNED

    _, scope_id, fs = vault
    handler = WriteHandler(fs, scope_row)
    keep = await fs.allocate_page(scope_id)
    await fs.write(scope_id, keep, "본문", title="A", category="휴가", tags=["휴가"])

    assert INDEX_IS_SERVER_OWNED in await handler.merge("index.md", [keep], "본문")
    assert INDEX_IS_SERVER_OWNED in await handler.merge(keep, ["index.md"], "합친 본문")
    assert await _index_untouched(fs, scope_id)
    assert (await fs.get(scope_id, keep))["content"] == "본문"


async def test_merge_folds_pages_and_records_why(vault, scope_row):
    """FR-AI-009 wants the summary to say 병합, and nothing can infer that from a
    removal — so the agent declares it."""
    _, scope_id, fs = vault
    handler = WriteHandler(fs, scope_row)
    keep = await fs.allocate_page(scope_id)
    drop = await fs.allocate_page(scope_id)
    await fs.write(scope_id, keep, "본문 A", title="A", category="휴가", tags=["휴가"])
    await fs.write(scope_id, drop, "본문 B", title="B", category="휴가", tags=["휴가"])

    response = await handler.merge(keep, [drop], "합친 본문 A+B")
    assert drop in response
    assert (await fs.get(scope_id, drop)) is None
    assert (await fs.get(scope_id, keep))["content"] == "합친 본문 A+B"


async def test_merge_refuses_to_absorb_the_survivor(vault, scope_row):
    _, scope_id, fs = vault
    handler = WriteHandler(fs, scope_row)
    keep = await fs.allocate_page(scope_id)
    await fs.write(scope_id, keep, "본문", title="A", category="휴가", tags=["휴가"])
    assert "흡수 목록" in await handler.merge(keep, [keep], "본문")


async def test_merge_refuses_an_unknown_page(vault, scope_row):
    _, scope_id, fs = vault
    handler = WriteHandler(fs, scope_row)
    keep = await fs.allocate_page(scope_id)
    await fs.write(scope_id, keep, "본문", title="A", category="휴가", tags=["휴가"])
    assert "찾을 수 없는" in await handler.merge(keep, ["pages/deadbeef.md"], "본문")
