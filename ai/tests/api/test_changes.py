"""작업 층을 계약 응답으로 바꾼다.

`pageKey` 와 `tempWikiId` 는 같은 발상이다 — DB 행이 생기기 전에 페이지를 쓰고 서로
링크하려면 쓰는 쪽이 이름을 발급해야 한다. 계약은 그것을 파일명이 아니라 응답 안 참조로
표현하므로 매핑이 1:1 이다.

`evidence` 가 붙는 이유는 구판 FR-AI-009 다 — 「각 변경의 근거 문서 위치」를 `summary` 문자열
하나로는 담을 수 없다.
"""

import pytest

from wiki_api.changes import TempRefs, _first_present, build_response

PAGE = """\
---
title: 회의 운영
description: 정례 회의 운영 기준
tags: [회의, 운영]
category: 근무 정책
---

주간 회의는 30분을 넘기지 않는다[^1].

[^1]: 인사규정.pdf, 3장 휴가 — "연차는 입사일을 기준으로 산정한다"
"""


def test_temp_refs_are_stable_and_one_to_one():
    refs = TempRefs()
    first = refs.for_new_page("a3f2c1d4")
    assert first == "wiki-temp-1"
    assert refs.for_new_page("a3f2c1d4") == "wiki-temp-1"   # 같은 키는 같은 참조
    assert refs.for_new_page("7b91e0c2") == "wiki-temp-2"


def test_existing_page_resolves_to_its_wiki_id():
    refs = TempRefs()
    refs.bind_existing("a3f2c1d4", "101")
    assert refs.ref_for("a3f2c1d4") == "101"


def _titled_page(title: str, description: str | None = None, body: str = "본문.") -> str:
    desc = f"description: {description}\n" if description else ""
    return (f"---\ntitle: {title}\n{desc}tags: [회의, 운영]\ncategory: 근무 정책\n---\n\n"
            f"{body}\n")


async def _write_titled(fs, scope_id, title: str, content: str) -> str:
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, content, title=title, category="근무 정책",
                   tags=["회의", "운영"])
    return address


async def _commit(fs, scope_id) -> dict[str, str]:
    """작업 층을 라이브로 올리고 제목 → wikiId 를 돌려준다."""
    from wiki_mcp.vaultfs.local import commit_job

    ids = iter(range(501, 600))
    await commit_job(fs.scope_key, fs.job_id, scope_id, lambda: str(next(ids)))
    return {doc["title"]: doc["wiki_id"]
            for doc in await fs.list_documents(scope_id) if doc["kind"] == "page"}


def _entries(response) -> list[tuple]:
    return [(e.wikiRef, e.order, e.title, e.summary) for e in response.indexEntries]


async def test_every_index_entry_of_a_first_upload_has_a_title_and_a_summary(vault, scope_row):
    """빈 범위 첫 업로드 (점검 2026-12-07 §0 실패 1).

    Spring 은 `indexEntries[].summary` 가 비면 응답 전체를 `INVALID_RESPONSE` 로 버린다.
    목차는 Spring 이 DB 로 그리고(S15P11B106-280) 이 배열은 요약 제안이라, 설명이 없는 페이지는
    항목을 내지 않는다 — 빈 요약이 나갈 길이 없다.
    """
    _, scope_id, fs = vault
    await _write_titled(fs, scope_id, "가 회의", _titled_page("가 회의", "회의 운영 기준"))
    await _write_titled(fs, scope_id, "나 휴가",
                        _titled_page("나 휴가", body="## 산정\n\n연차는 입사일 기준이다[^1]."))
    await _write_titled(fs, scope_id, "다 보상", "")

    response = await build_response(fs, scope_id, summary="x")

    temp_ids = {c.title: c.tempWikiId for c in response.wikiChanges}
    assert _entries(response) == [(temp_ids["가 회의"], 1, "가 회의", "회의 운영 기준")]
    assert all(e.title.strip() and e.summary.strip() for e in response.indexEntries)


async def test_a_long_multi_line_description_becomes_one_short_line(vault, scope_row):
    """Spring `Wiki.changeSummary` 는 500자를 넘으면 예외를 던져 반영 전체를 되돌리고, 줄바꿈은
    렌더링된 목차 줄을 깨 다음 실행의 `WikiIndex.parse` 가 그 항목을 못 읽는다. 각주 표시는
    목차에 `[^1]` 로 그대로 찍힌다. 서버가 한 줄·180자로 접고 각주 표시를 뗀다."""
    _, scope_id, fs = vault
    long_line = "연차는 입사일을 기준으로 산정한다[^1]. " * 25
    content = ("---\ntitle: \"가 회의[^2]\"\ndescription: |\n"
               f"  {long_line}\n  둘째 줄[^3]\n\n  셋째 줄\n"
               "tags: [회의, 운영]\ncategory: 근무 정책\n---\n\n본문.\n")
    assert len(parse_description(content)) > 600
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, content, category="근무 정책", tags=["회의", "운영"])

    entry = (await build_response(fs, scope_id, summary="x")).indexEntries[0]

    assert "\n" not in entry.summary and "[^" not in entry.summary
    assert 0 < len(entry.summary) <= 180
    assert entry.summary.startswith("연차는 입사일을 기준으로 산정한다. 연차는")
    assert entry.title == "가 회의"


def parse_description(content: str) -> str:
    from wiki_mcp.tools.write import parse_frontmatter

    return parse_frontmatter(content)["description"]


def test_first_present_skips_blank_candidates_and_normalizes_the_winner():
    assert _first_present(None, "", "   ", "\n\t ", "[^1]", limit=180) is None
    assert _first_present(None, "  \n", "  첫째\n  줄[^1]  ", "둘째", limit=180) == "첫째 줄"
    assert _first_present("가" * 300, limit=200) == "가" * 200


async def test_removed_and_merged_pages_leave_the_index(vault, scope_row):
    from wiki_mcp.tools.write import WriteHandler

    _, scope_id, fs = vault
    keep = await _write_titled(fs, scope_id, "가 회의", _titled_page("가 회의", "회의 운영 기준"))
    gone = await _write_titled(fs, scope_id, "나 휴가", _titled_page("나 휴가", "휴가"))
    absorbed = await _write_titled(fs, scope_id, "다 보상", _titled_page("다 보상", "보상"))
    ids = await _commit(fs, scope_id)

    await fs.remove(scope_id, gone)
    await WriteHandler(fs, scope_row).merge(
        keep, [absorbed], _titled_page("가 회의", "회의와 보상 기준"))
    response = await build_response(fs, scope_id, summary="x")

    assert _entries(response) == [(ids["가 회의"], 1, "가 회의", "회의와 보상 기준")]


async def test_a_page_the_agent_left_out_of_index_md_still_gets_an_entry(vault, scope_row):
    """목차에서 빠진 페이지는 Spring 목차에서 조용히 사라졌다 — 이제 목차 본문과 무관하다.
    손댄 페이지마다 자기 frontmatter 로 요약을 낸다."""
    _, scope_id, fs = vault
    listed = await _write_titled(fs, scope_id, "가 회의", _titled_page("가 회의", "회의"))
    await _write_titled(fs, scope_id, "나 휴가", _titled_page("나 휴가", "휴가"))
    await fs.write(scope_id, "index.md", f"# 목차\n\n- [가 회의]({listed})\n")

    response = await build_response(fs, scope_id, summary="x")

    assert sorted((e.title, e.summary) for e in response.indexEntries) == [
        ("가 회의", "회의"), ("나 휴가", "휴가")]


async def test_nothing_changed_sends_no_index_entries(vault, scope_row):
    """변경이 없으면 요약 제안도 보내지 않는다 — 무변경 재투입(구판 FR-DOC-012)이 아무 요약도
    건드리지 않는다."""
    _, scope_id, fs = vault
    address = await _write_titled(fs, scope_id, "가 회의", _titled_page("가 회의", "회의"))
    await fs.write(scope_id, "index.md", f"# 목차\n\n- [가 회의]({address}) — 회의\n")
    await _commit(fs, scope_id)

    response = await build_response(fs, scope_id, summary="변경이 없습니다.")

    assert response.wikiChanges == []
    assert response.indexEntries == []


async def test_index_entries_carry_the_frontmatter_description_of_touched_pages(
        vault, scope_row):
    """`indexEntries` 는 이제 「목차 제안」이 아니라 「요약 제안 채널」이다.
    목차 마크다운을 파싱하지 않고 페이지 자신의 frontmatter 에서 가져온다."""
    _, scope_id, fs = vault
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address,
                   "---\ntitle: 연차 규정\ndescription: 연차 부여와 이월 기준\n"
                   "tags: [연차]\ncategory: 인사\n---\n\n# 연차 규정\n")

    response = await build_response(fs, scope_id, summary="요약")

    assert [(e.title, e.summary) for e in response.indexEntries] == [
        ("연차 규정", "연차 부여와 이월 기준")]


async def test_a_page_without_a_description_is_not_sent_as_an_index_entry(
        vault, scope_row):
    """빈 요약을 보내면 Spring 이 `changeSummary(null)` 로 기존 요약을 지운다."""
    _, scope_id, fs = vault
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address,
                   "---\ntitle: 연차 규정\ntags: [연차]\ncategory: 인사\n---\n\n# 연차 규정\n")

    response = await build_response(fs, scope_id, summary="요약")

    assert response.indexEntries == []


async def test_a_description_that_scrubs_to_empty_is_not_sent_as_an_index_entry(
        vault, scope_row):
    """`description` 이 내부 토큰만 담은 괄호 하나뿐이면 스크럽 후 빈 문자열이 된다.

    `(document-32 반영)` 은 `reply_sanitizer._INTERNAL_ONLY_PARENTHETICAL_RE` 가 통째로
    지우는 모양이다 — 그 정규식을 겨냥한 `test_scrub_removes_a_parenthetical_that_only_
    names_an_internal_document`(`tests/agent_runtime/test_reply_sanitizer.py`)와 같은 계열
    입력이라 실제로 빈 문자열이 되는 것을 그 테스트로 확인할 수 있다. 이걸 그대로 보내면
    Spring 이 `changeSummary("")` 를 `changeSummary(null)` 과 같이 취급해 기존 요약을
    지운다 — description 이 원래 없던 경우보다 늦게, 스크럽 이후에만 걸리는 버그다.
    """
    _, scope_id, fs = vault
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address,
                   "---\ntitle: 연차 규정\ndescription: (document-32 반영)\n"
                   "tags: [연차]\ncategory: 인사\n---\n\n# 연차 규정\n")

    response = await build_response(fs, scope_id, summary="요약")

    assert response.indexEntries == []


async def test_create_becomes_a_wiki_change_with_a_temp_ref(vault, scope_row):
    _, scope_id, fs = vault
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, PAGE, title="회의 운영", category="근무 정책",
                   tags=["회의", "운영"])
    from wiki_mcp.tools.references import sync_references
    await sync_references(fs, scope_id, address, PAGE)

    response = await build_response(fs, scope_id, summary="회의 운영 Wiki를 생성했습니다.")

    assert response.summary == "회의 운영 Wiki를 생성했습니다."
    change = response.wikiChanges[0]
    assert change.action == "create"
    assert change.tempWikiId == "wiki-temp-1"
    assert change.wikiId is None
    assert change.title == "회의 운영"
    assert "주간 회의는 30분" in change.contentMarkdown


async def test_evidence_carries_location_and_quote(vault, scope_row):
    """lint 가 원문 대조한 그 값이 그대로 실린다 (구판 FR-AI-009, NFR-AI-001)."""
    _, scope_id, fs = vault
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, PAGE, title="회의 운영")
    from wiki_mcp.tools.references import sync_references
    await sync_references(fs, scope_id, address, PAGE)

    response = await build_response(fs, scope_id, summary="x")
    evidence = response.wikiChanges[0].evidence

    assert evidence, "각주가 있는데 evidence 가 비었다"
    assert evidence[0].documentId == "101"
    assert evidence[0].location == "3장 휴가"
    assert evidence[0].quote == "연차는 입사일을 기준으로 산정한다"


async def test_relation_changes_never_carry_a_wiki_document_item(vault, scope_row):
    """S15P11B106-157: Wiki-원본문서 관계는 더 이상 `relationChanges` 로 나가지 않는다.

    `wikiChanges[].evidence` 가 같은 정보를 나르고 Spring 은 그것으로 `wiki.document_refs`
    를 채운다(`evidenceDocumentIds` 는 `originDocumentId` 를 항상 포함한다) — 그래서
    `relationChanges` 는 위키↔위키(`wiki_wiki`) 전용이다. 이 페이지는 각주로 원본문서
    101 을 인용하지만 그 관계는 `evidence` 로만 나가야 한다.
    """
    _, scope_id, fs = vault
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, PAGE, title="회의 운영")
    from wiki_mcp.tools.references import sync_references
    await sync_references(fs, scope_id, address, PAGE)

    response = await build_response(fs, scope_id, summary="x")

    assert response.wikiChanges[0].evidence[0].documentId == "101"
    assert all(r.type == "wiki_wiki" for r in response.relationChanges)
    assert not any(getattr(r, "type", None) == "wiki_document"
                   for r in response.relationChanges)


async def test_an_inline_wiki_link_becomes_an_undirected_wiki_wiki_relation(vault, scope_row):
    """구판 DR-002·003 의 Wiki-Wiki 쪽. **이 단정이 없어서 조립이 KeyError 로 500 이었다.**

    `get_forward_references()` 는 대상 문서의 주소를 `address` 컬럼으로 준다
    (`mcp/vaultfs/local.py` 의 SELECT — `get_backlinks`·`search.py`·`references.py` 도 전부
    그 이름을 읽는다). `changes.py` 만 `target_address` 를 읽어서, **본문에 다른 위키로 가는
    인라인 링크가 하나라도 있으면** 변환 응답 조립이 통째로 터졌다
    (`failureStage: assemble`). 12건 측정 코퍼스에 그런 링크가 69개였다.
    """
    _, scope_id, fs = vault
    from wiki_mcp.tools.references import sync_references

    target = await fs.allocate_page(scope_id)
    await fs.write(scope_id, target, PAGE, title="회의 운영", category="근무 정책")
    await sync_references(fs, scope_id, target, PAGE)
    from wiki_mcp.vaultfs.local import commit_job
    await commit_job(fs.scope_key, fs.job_id, scope_id, lambda: "501")

    linking = await fs.allocate_page(scope_id)
    body = (PAGE.replace("title: 회의 운영", "title: 회의 준비")
            .replace("주간 회의는 30분을 넘기지 않는다[^1].",
                     f"자세한 것은 [회의 운영]({target})을 본다[^1]."))
    await fs.write(scope_id, linking, body, title="회의 준비", category="근무 정책")
    await sync_references(fs, scope_id, linking, body)

    response = await build_response(fs, scope_id, summary="x")

    wiki_links = [(r.action, r.sourceWikiRef, r.targetWikiRef)
                  for r in response.relationChanges if r.type == "wiki_wiki"]
    assert wiki_links == [("add", "wiki-temp-1", "501")]


async def test_remove_becomes_a_remove_with_no_wiki_document_unlink(vault, scope_row):
    """S15P11B106-157: 사라진 위키가 원본문서만 인용하고(위키↔위키 링크가 없으면) 이제
    `relationChanges` 는 비어 있어야 한다 — Wiki-원본문서 unlink 를 더 이상 여기서 안 낸다.
    문서 자체가 사라지며 Spring 쪽 `document_refs` 는 그 문서 삭제로 정리된다."""
    _, scope_id, fs = vault
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, PAGE, title="회의 운영")
    from wiki_mcp.tools.references import sync_references
    await sync_references(fs, scope_id, address, PAGE)

    # A tombstone (vs. an outright drop) only happens for a page already live —
    # commit it first so `remove` has something to hand over.
    from wiki_mcp.vaultfs.local import commit_job
    await commit_job(fs.scope_key, fs.job_id, scope_id, lambda: "501")

    await fs.remove(scope_id, address)

    response = await build_response(fs, scope_id, summary="x")

    assert response.wikiChanges[0].action == "delete"
    assert response.relationChanges == []


async def test_dropping_a_footnote_yields_no_relation_change(vault, scope_row):
    """S15P11B106-157: 페이지를 고치면서 각주(Wiki-원본문서 인용)를 떨어뜨려도 더 이상
    `relationChanges` 에는 안 실린다 — `wikiChanges[].evidence` 가 갱신된 인용 목록을
    그대로 실어 Spring 이 그것을 `wiki.document_refs` 에 추가한다. (인용이 끊어진
    항목을 걷어내는 경로는 Spring 에 아직 없다 — 별건.)"""
    _, scope_id, fs = vault
    address = await fs.allocate_page(scope_id)
    from wiki_mcp.tools.references import sync_references
    await fs.write(scope_id, address, PAGE, title="회의 운영")
    await sync_references(fs, scope_id, address, PAGE)

    from wiki_mcp.vaultfs.local import commit_job
    await commit_job(fs.scope_key, fs.job_id, scope_id, lambda: "501")

    stripped = PAGE.split("[^1]")[0].rstrip() + "\n"
    await fs.write(scope_id, address, stripped, title="회의 운영")
    await sync_references(fs, scope_id, address, stripped)

    response = await build_response(fs, scope_id, summary="x")

    assert response.relationChanges == []
    assert response.wikiChanges[0].evidence == []


async def test_a_removed_page_sends_no_relation_change(vault, scope_row):
    """지워지는 페이지가 낀 관계는 보내지 않는다.

    Spring 은 `wikiChanges`(삭제 포함)를 먼저 반영하고 `relationChanges` 를 그 뒤에 반영하며,
    관계의 출발·대상 Wiki 를 찾을 수 없으면 거절한다(`WikiTransformationApplier.applyRelationChanges`
    → `findWiki`). 삭제된 Wiki 를 가리키던 참조는 Spring 이 스스로 지운다(`removeDanglingWikiRefs`).
    전에는 이 테스트가 `("remove", 지운 페이지, 대상)` 을 기대했는데, 실제 구성에서 병합 수정이
    그것 때문에 500 으로 실패했다(2026-12-07, 「같은 Wiki 공간에서 찾을 수 없는 Wiki입니다: 6」)."""
    _, scope_id, fs = vault
    from wiki_mcp.tools.references import sync_references
    from wiki_mcp.vaultfs.local import commit_job

    target = await fs.allocate_page(scope_id)
    await fs.write(scope_id, target, PAGE, title="회의 운영", category="근무 정책")
    await sync_references(fs, scope_id, target, PAGE)
    await commit_job(fs.scope_key, fs.job_id, scope_id, lambda: "501")

    linking = await fs.allocate_page(scope_id)
    body = (PAGE.replace("title: 회의 운영", "title: 회의 준비")
            .replace("주간 회의는 30분을 넘기지 않는다[^1].",
                     f"자세한 것은 [회의 운영]({target})을 본다[^1]."))
    await fs.write(scope_id, linking, body, title="회의 준비", category="근무 정책")
    await sync_references(fs, scope_id, linking, body)
    await commit_job(fs.scope_key, fs.job_id, scope_id, lambda: "502")

    await fs.remove(scope_id, linking)

    response = await build_response(fs, scope_id, summary="x")

    assert response.relationChanges == []


async def test_a_link_to_a_page_this_job_removes_sends_no_relation_change(vault, scope_row):
    """남는 페이지가 지워지는 페이지를 가리켜도 그 관계는 보내지 않는다 — 대상이 이미 없다.
    병합 실측: 남는 페이지(정보보안 지침)가 흡수된 페이지를 가리키는 링크를 가지고 있었다."""
    _, scope_id, fs = vault
    from wiki_mcp.tools.references import sync_references
    from wiki_mcp.vaultfs.local import commit_job

    target = await fs.allocate_page(scope_id)
    await fs.write(scope_id, target, PAGE, title="회의 운영", category="근무 정책")
    await sync_references(fs, scope_id, target, PAGE)
    await commit_job(fs.scope_key, fs.job_id, scope_id, lambda: "501")

    linking = await fs.allocate_page(scope_id)
    body = (PAGE.replace("title: 회의 운영", "title: 회의 준비")
            .replace("주간 회의는 30분을 넘기지 않는다[^1].",
                     f"자세한 것은 [회의 운영]({target})을 본다[^1]."))
    await fs.write(scope_id, linking, body, title="회의 준비", category="근무 정책")
    await sync_references(fs, scope_id, linking, body)
    await fs.remove(scope_id, target)

    response = await build_response(fs, scope_id, summary="x")

    assert all("501" not in (r.sourceWikiRef, r.targetWikiRef) for r in response.relationChanges)


async def test_wiki_change_carries_the_wiki_path(vault, scope_row):
    """C2. Spring 이 구판 DR-016 `wiki_path` 컬럼에 그대로 저장하고, 신규 페이지 사이의 본문
    링크를 실제 `wikiId` 로 치환할 때 이 값이 열쇠다."""
    _, scope_id, fs = vault
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, PAGE, title="회의 운영")

    response = await build_response(fs, scope_id, summary="x")

    assert response.wikiChanges[0].wikiPath == f"wiki/{fs.scope_key}/{address}"


async def test_known_category_is_referenced_by_its_id_not_recreated(vault, scope_row):
    """카테고리는 에이전트가 관리하고 관리자는 조회만 한다 (구판 FR-WIKI-014). 그 관리가 성립하려면
    이미 있는 이름을 다시 만들지 않고 그 `wikiCategoryId` 를 가리켜야 한다 (구판 DR-019)."""
    _, scope_id, fs = vault
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, PAGE, title="회의 운영", category="근무 정책")

    response = await build_response(fs, scope_id, summary="x",
                                   current_categories={"근무 정책": "9"})

    assert response.categoryChanges == []
    assert response.wikiChanges[0].wikiCategoryRef == "9"


async def test_unknown_category_is_created_and_referenced_by_temp_id(vault, scope_row):
    _, scope_id, fs = vault
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, PAGE, title="회의 운영", category="근무 정책")

    response = await build_response(fs, scope_id, summary="x", current_categories={})

    created = response.categoryChanges[0]
    assert created.action == "create"
    assert created.name == "근무 정책"
    assert created.tempCategoryId == "category-temp-1"
    assert response.wikiChanges[0].wikiCategoryRef == "category-temp-1"


async def test_no_changes_gives_empty_lists(vault, scope_row):
    """재투입에서 변경 0 은 정상이다 (구판 FR-DOC-012). 오류가 아니다."""
    _, scope_id, fs = vault
    response = await build_response(fs, scope_id, summary="변경이 없습니다.")
    assert response.wikiChanges == []
    assert response.relationChanges == []


async def test_a_merge_keeps_the_survivors_own_links_and_drops_the_absorbed_page(vault, scope_row):
    """병합은 Spring 에서 흡수된 페이지의 삭제다. 흡수된 페이지가 낀 관계는 보내지 않고, 남는 페이지의
    새 본문에 있는 링크는 그대로 `add` 로 보낸다 — 관계를 빼서 잃는 것이 없다는 것을 고정한다."""
    _, scope_id, fs = vault
    from wiki_mcp.tools.references import sync_references
    from wiki_mcp.tools.write import WriteHandler
    from wiki_mcp.vaultfs.local import commit_job

    third = await fs.allocate_page(scope_id)
    await fs.write(scope_id, third, PAGE, title="회의 운영", category="근무 정책")
    await sync_references(fs, scope_id, third, PAGE)
    await commit_job(fs.scope_key, fs.job_id, scope_id, lambda: "601")
    survivor = await fs.allocate_page(scope_id)
    await fs.write(scope_id, survivor, PAGE.replace("회의 운영", "회의 준비"),
                   title="회의 준비", category="근무 정책")
    await commit_job(fs.scope_key, fs.job_id, scope_id, lambda: "602")
    absorbed = await fs.allocate_page(scope_id)
    await fs.write(scope_id, absorbed, PAGE.replace("회의 운영", "회의 기록"),
                   title="회의 기록", category="근무 정책")
    await commit_job(fs.scope_key, fs.job_id, scope_id, lambda: "603")

    merged = (PAGE.replace("title: 회의 운영", "title: 회의 준비")
              .replace("주간 회의는 30분을 넘기지 않는다[^1].",
                       f"자세한 것은 [회의 운영]({third})을 본다[^1]."))
    await WriteHandler(fs, scope_row).merge(survivor, [absorbed], merged)

    response = await build_response(fs, scope_id, summary="x")

    links = {(r.action, r.sourceWikiRef, r.targetWikiRef) for r in response.relationChanges}
    assert ("add", "602", "601") in links
    assert all("603" not in (source, target) for _, source, target in links)
