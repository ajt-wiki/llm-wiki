"""반영 게이트가 남은 근거 오류를 표시하고 통과시킨다 (설계 §4 C5·§8.1).

에이전트가 각주를 하나씩 고치다(16→8→2→1) 턴 상한에 걸려 업로드 전체가 실패한 일이
있었다. 2026-12-07 사용자 결정(되돌릴 수 있음): 고치기 2회 뒤에도 남은 **근거** 오류
(`citation-location-not-found`·`unresolved-citation`)는 그 각주 정의 줄 끝에
`(원문 확인 필요)` 를 붙이고 페이지를 반영한다. 구조 오류(frontmatter, 각주 정의 누락·중복)는
그대로 막는다. 표시는 에이전트가 아니라 `assert_lint_clean` 의 결정적 규칙이다.

세션은 `test_api_wiki.py` 의 가짜 조회 API·가짜 런타임으로 직접 연다 — HTTP 응답이 아니라
게이트가 던지는 예외와 작업 층 본문을 봐야 해서다.
"""

from contextlib import asynccontextmanager

import pytest

from wiki_api.errors import FailureStage, InternalError
from wiki_api.session import UNVERIFIED_MARK, WikiSession
from wiki_mcp.tools.references import sync_references

from .test_api_wiki import (BACKEND_URL, CAPABILITY, PAGE_ADDRESS, PAGE_MD, SCOPE,
                            SCOPE_VERSION, SOURCE_MD, SOURCE_NAME, FakeRuntime, make_gateway)

GOOD_LINE = f'[^2]: {SOURCE_NAME}, 2장 정례 회의 — "주간 회의는 30분을 넘기지 않는다"'
BAD_LINE = f'[^1]: {SOURCE_NAME}, 9장 없는 장 — "주간 회의는 30분을 넘기지 않는다"'


def _body(*, bad_line=BAD_LINE, frontmatter=PAGE_MD, extra_marker=""):
    return (frontmatter.rstrip()
            + f"\n\n주간 회의는 30분을 넘기지 않는다[^1]. 회의는 정례로 연다[^2].{extra_marker}\n\n"
            + f"{bad_line}\n{GOOD_LINE}\n")


@asynccontextmanager
async def _session_with_page(body: str, *, gateway=None):
    session = WikiSession(
        scope_key=SCOPE, job_id="job-1", runtime=FakeRuntime(),
        wiki_capability=CAPABILITY, scope_version=SCOPE_VERSION,
        backend_base_url=BACKEND_URL, query_transport=gateway or make_gateway())
    async with session:
        await session.stage_source("15", SOURCE_MD)
        await session.fs.get(session.scope_id, PAGE_ADDRESS)
        await session.fs.write(session.scope_id, PAGE_ADDRESS, body,
                               title="커뮤니케이션 가이드", category="근무 정책",
                               tags=["커뮤니케이션", "회의"])
        await sync_references(session.fs, session.scope_id, PAGE_ADDRESS, body)
        yield session


async def _content(session) -> str:
    return (await session.fs.get(session.scope_id, PAGE_ADDRESS))["content"]


async def test_bad_citation_is_marked_and_passes():
    async with _session_with_page(_body()) as session:
        await session.assert_lint_clean()
        content = await _content(session)
        row = await session.fs.get(session.scope_id, PAGE_ADDRESS)

    lines = content.splitlines()
    assert f"{BAD_LINE} {UNVERIFIED_MARK}" in lines, content
    assert GOOD_LINE in lines, content
    assert content.count(UNVERIFIED_MARK) == 1, content
    # 다시 쓰면서 페이지의 메타데이터를 잃지 않는다.
    assert row["title"] == "커뮤니케이션 가이드"
    assert row["category"] == "근무 정책"
    assert row["tags"] == ["커뮤니케이션", "회의"]
    assert row["layer"] == "work"


async def test_missing_title_still_blocks():
    body = _body(frontmatter=PAGE_MD.replace("title: 커뮤니케이션 가이드\n", ""))
    async with _session_with_page(body) as session:
        with pytest.raises(InternalError) as caught:
            await session.assert_lint_clean()
        content = await _content(session)

    assert caught.value.failure_stage is FailureStage.LINT_FAILED
    assert "missing-title" in str(caught.value)
    assert UNVERIFIED_MARK not in content


async def test_footnote_without_definition_still_blocks():
    async with _session_with_page(_body(extra_marker="[^3]")) as session:
        with pytest.raises(InternalError) as caught:
            await session.assert_lint_clean()
        content = await _content(session)

    assert caught.value.failure_stage is FailureStage.LINT_FAILED
    assert "footnote-without-definition" in str(caught.value)
    assert UNVERIFIED_MARK not in content


async def test_marking_is_idempotent():
    already = f"{BAD_LINE} {UNVERIFIED_MARK}"
    async with _session_with_page(_body(bad_line=already)) as session:
        await session.assert_lint_clean()
        await session.assert_lint_clean()
        content = await _content(session)

    assert already in content.splitlines(), content
    assert content.count(UNVERIFIED_MARK) == 1, content
