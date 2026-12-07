"""목차는 서버가 만든다 — 지시문과 guide 에 목차 읽기·고치기 단계가 없다 (점검 2026-12-07 항목 2).

목차를 고치라는 지시가 남으면 에이전트가 `index.md` 를 읽고 고치려다 `edit` 거절을 받아
턴을 버린다. 대신 서버가 목차 요약으로 쓰는 frontmatter `description` 을 쓰라는 규칙 하나가
남고, 그 문장은 한 곳(`DESCRIPTION_RULE`)에서 온다.
"""

import pytest

from agent_runtime.base import edit_instruction, ingest_instruction, reconcile_instruction
from wiki_mcp.tools.guide import GUIDE_TEXT
from wiki_mcp.tools.write import DESCRIPTION_RULE
from wiki_mcp.vaultfs import INDEX_IS_SERVER_OWNED

INGEST = ingest_instruction("sources/1/parsed/content.md", "D1")
RECONCILE = reconcile_instruction("sources/1/parsed/content.md", "D1", "document_removed", [])
EDIT = edit_instruction("pages/a.md", "D1", "고쳐 줘", [])


@pytest.mark.parametrize("text", [INGEST, RECONCILE, EDIT], ids=["ingest", "reconcile", "edit"])
def test_no_instruction_asks_for_the_index(text):
    assert "index.md" not in text


@pytest.mark.parametrize("text", [INGEST, EDIT], ids=["ingest", "edit"])
def test_page_writing_instructions_carry_the_description_rule(text):
    assert DESCRIPTION_RULE in text


def test_guide_says_the_index_is_server_owned_and_has_no_index_step():
    assert DESCRIPTION_RULE in GUIDE_TEXT
    assert INDEX_IS_SERVER_OWNED in GUIDE_TEXT
    assert "### `index.md`" not in GUIDE_TEXT
    assert "`index.md` 갱신" not in GUIDE_TEXT
    assert "`edit`으로 고친다)" not in GUIDE_TEXT
