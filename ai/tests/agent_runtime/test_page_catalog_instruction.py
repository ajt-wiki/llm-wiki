"""지시문이 하이드레이션이 이미 받은 페이지 목록과 각주용 원본문서명을 싣는다
(점검 2026-12-07 항목 4·12).

목록이 지시문에 없으면 에이전트는 「원래 페이지가 없다」를 검색으로만 확인할 수 있고,
검색이 0건이어도 그것이 「없다」인지 「질의가 틀렸다」인지 모른다 — 실제 구성에서 개정
문서 한 건이 검색 40번으로 끝났다. 목록은 이미 메모리에 있으므로 조회가 늘지 않는다.
"""

import pytest

from agent_runtime.base import (MAX_CATALOG_LINES, edit_instruction, ingest_instruction,
                                reconcile_instruction)

CATALOG = [
    {"address": "pages/a1.md", "title": "연차 휴가 산정", "category": "휴가 정책",
     "description": "입사일 기준 연차 발생과 이월 규칙"},
    {"address": "pages/b2.md", "title": "근태 시스템", "category": None, "description": None},
]


def _builders(catalog, source_names):
    return [
        ingest_instruction("sources/3/parsed/content.md", "D1",
                           catalog=catalog, source_names=source_names),
        reconcile_instruction("sources/3/parsed/content.md", "D1", "document_removed", [],
                              catalog=catalog, source_names=source_names),
        edit_instruction("pages/a1.md", "D1", "고쳐 줘", [],
                         catalog=catalog, source_names=source_names),
    ]


@pytest.mark.parametrize("index", [0, 1, 2], ids=["ingest", "reconcile", "edit"])
def test_every_instruction_lists_each_page_with_address_title_category_description(index):
    text = _builders(CATALOG, ["03-service-rules-amendment.md"])[index]
    assert "`pages/a1.md` — 연차 휴가 산정 [휴가 정책] — 입사일 기준 연차 발생과 이월 규칙" in text
    # 카테고리·설명이 없는 페이지도 한 줄로 나온다. 빈 칸을 지어내지 않는다.
    assert "`pages/b2.md` — 근태 시스템 [(미분류)]\n" in text


@pytest.mark.parametrize("index", [0, 1, 2], ids=["ingest", "reconcile", "edit"])
def test_every_instruction_names_the_footnote_file_name(index):
    text = _builders(CATALOG, ["03-service-rules-amendment.md"])[index]
    assert "각주에 쓸 원본문서명: `03-service-rules-amendment.md`" in text


def test_an_empty_wiki_says_there_are_no_pages():
    text = ingest_instruction("sources/3/parsed/content.md", "D1",
                              catalog=[], source_names=["a.md"])
    assert "(아직 페이지가 없다)" in text


def test_the_catalog_stops_at_the_line_cap_and_counts_the_rest():
    catalog = [{"address": f"pages/p{i:03d}.md", "title": f"페이지 {i}", "category": "c",
                "description": ""} for i in range(MAX_CATALOG_LINES + 7)]
    text = ingest_instruction("sources/3/parsed/content.md", "D1",
                              catalog=catalog, source_names=["a.md"])
    page_lines = [line for line in text.splitlines() if line.startswith("- `pages/")]
    assert len(page_lines) == MAX_CATALOG_LINES == 200
    assert "… 7개 더" in text


def test_without_a_catalog_the_instruction_has_no_catalog_block():
    """실험 하네스(`experiments/`)는 카탈로그 없이 부른다 — 예전 지시문 그대로다."""
    text = ingest_instruction("sources/3/parsed/content.md", "D1")
    assert "각주에 쓸 원본문서명" not in text
    assert "(아직 페이지가 없다)" not in text


def test_catalog_lines_fold_title_and_description_to_one_capped_line():
    """목록 한 줄이 여러 줄로 갈리면 다음 항목과 섞이고, 긴 설명은 매 턴 다시 읽히는 고정
    입력을 키운다 — 목차와 같은 `one_line` 상한(제목 200자, 설명 `SUMMARY_MAX_CHARS`)으로 접는다."""
    from wiki_mcp.tools.write import SUMMARY_MAX_CHARS, TITLE_MAX_CHARS

    catalog = [{"address": "pages/c3.md", "title": "여러\n줄 " + "제" * 300,
                "category": "c", "description": "설명[^1]\n둘째 줄 " + "가" * 400}]
    text = ingest_instruction("sources/3/parsed/content.md", "D1",
                              catalog=catalog, source_names=["a.md"])
    line = next(line for line in text.splitlines() if line.startswith("- `pages/c3.md`"))
    title = "여러 줄 " + "제" * (TITLE_MAX_CHARS - len("여러 줄 "))
    description = ("설명 둘째 줄 " + "가" * 400)[:SUMMARY_MAX_CHARS]
    assert line == f"- `pages/c3.md` — {title} [c] — {description}"
