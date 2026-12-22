"""인용문을 여러 개 단 각주는 인용문마다 따로 원문과 대조한다.

## 실측 (2026-12-18, 로컬 job 6, 「새 파일로 바꾸기」)

job 4 가 만든 페이지에 표가 있었고, 표를 소개하는 문장에 각주 하나를 달았다 (`guide.py`:
「표는 행마다 달지 않고 소개 문장에 각주 하나」). 그 각주가 원문 두 문장을 함께 인용했다.

    [^1]: 재택근무_운영_지침.md, 재택근무 운영 지침 — "재택근무는 일주일에 2일까지 한다." "전날 오후 5시까지 팀장에게 알린다."

`parse_citation` 은 첫 따옴표부터 마지막 따옴표까지를 인용문 하나로 잡아 `…한다." "전날…`
처럼 두 문장이 붙은 문자열을 만들고, 그 문자열은 어느 원문에도 없다. 평소에는 `warn` 이라
지나갔지만(job 4), 교체 재조정에서는 반영 게이트가 바뀐 문서를 인용한 각주의 이 경고를
막는 쪽으로 올린다(`WikiSession.assert_lint_clean`). 그래서 job 6 은 에이전트가 각주를 새
원문 두 문장으로 바르게 고쳤는데도 「인용문이 원문에 없다」로 실패했다.
"""

from types import SimpleNamespace

import pytest

from wiki_api.session import WikiSession
from wiki_mcp.tools.lint import LintHandler

from ..conftest import SCOPE
from .test_lint import GOOD_PAGE, _page

ONE_QUOTE = '"연차는 입사일을 기준으로 산정한다"'
# 원문(`conftest.GOOD_SOURCE`)의 서로 다른 절에 있는 두 문장.
TWO_QUOTES = '"연차는 입사일을 기준으로 산정한다." "기본급은 매년 1월에 조정한다."'


async def _lint(fs, scope_row):
    return await LintHandler(fs, scope_row).run("*")


@pytest.mark.parametrize("quotes", [
    TWO_QUOTES,
    "“연차는 입사일을 기준으로 산정한다.” “기본급은 매년 1월에 조정한다.”",
], ids=["곧은 따옴표", "굽은 따옴표"])
async def test_원문에_있는_두_문장을_한_각주에_인용해도_통과한다(vault, scope_row, quotes):
    _, scope_id, fs = vault
    await _page(fs, scope_id, GOOD_PAGE.replace(ONE_QUOTE, quotes))

    report = await _lint(fs, scope_row)

    assert "citation-quote-not-found" not in report, report


async def test_두_인용문_중_하나가_지어낸_문장이면_여전히_잡는다(vault, scope_row):
    """나눠서 대조한다고 검사가 느슨해지면 안 된다 — 한 덩어리라도 원문에 없으면 잡는다."""
    _, scope_id, fs = vault
    made_up = '"연차는 입사일을 기준으로 산정한다." "기본급은 매년 3월에 조정한다."'
    await _page(fs, scope_id, GOOD_PAGE.replace(ONE_QUOTE, made_up))

    report = await _lint(fs, scope_row)

    assert "citation-quote-not-found" in report, report


async def test_교체_재조정_게이트가_인용문_두_개짜리_각주를_막지_않는다(vault, scope_row):
    """job 6 그대로: 바뀐 문서를 인용한 각주라 게이트가 인용문 경고를 막는 쪽으로 올린다."""
    _, scope_id, fs = vault
    address = await _page(fs, scope_id, GOOD_PAGE.replace(ONE_QUOTE, TWO_QUOTES))
    # 게이트는 세션의 이 네 속성만 쓴다. 세션 전체(런타임·조회 API)를 띄우지 않는다.
    session = SimpleNamespace(fs=fs, scope_id=scope_id, scope_key=SCOPE,
                              error_code="WIKI_TRANSFORMATION_FAILED")

    fs.replaced_citations = frozenset({(address, "1")})

    await WikiSession.assert_lint_clean(session)
