"""에이전트가 읽는 고치기 규칙은 한 곳에서 온다 — 지시문 세 가지와 guide 가 같은 문장을 쓴다.

복사본이 셋이던 때 2회 규칙만 들어가고 「구조 오류는 횟수와 상관없이 고친다」가 빠져,
에이전트가 2회 뒤 구조 오류까지 두고 마쳐 반영 게이트에서 실패할 수 있었다.
"""

import pytest

from agent_runtime.base import edit_instruction, ingest_instruction, reconcile_instruction
from wiki_mcp.tools.guide import GUIDE_TEXT
from wiki_mcp.tools.lint import LINT_FIX_RULE, STRUCTURAL_FIX_CLAUSE
from wiki_mcp.tools.references import UNVERIFIED_MARK


def test_the_rule_carries_both_halves():
    assert "2회" in LINT_FIX_RULE
    assert UNVERIFIED_MARK in LINT_FIX_RULE
    assert STRUCTURAL_FIX_CLAUSE in LINT_FIX_RULE


@pytest.mark.parametrize("text", [
    ingest_instruction("sources/1/parsed/content.md", "D1"),
    reconcile_instruction("sources/1/parsed/content.md", "D1", "document_removed", []),
    edit_instruction("pages/a.md", "D1", "고쳐 줘", []),
], ids=["ingest", "reconcile", "edit"])
def test_every_instruction_uses_the_shared_rule(text):
    assert LINT_FIX_RULE in text


def test_guide_uses_the_shared_rule():
    assert LINT_FIX_RULE in GUIDE_TEXT
    assert "2회까지만 고치고, 그 뒤에는 마친다" not in GUIDE_TEXT
