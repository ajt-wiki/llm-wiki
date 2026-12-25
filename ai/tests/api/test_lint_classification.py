"""검사 보고서와 반영 게이트가 같은 분류를 쓴다 (점검 항목 6).

둘이 따로 판정하던 때 에이전트는 게이트가 막지 않는 것을 「반드시 고칠 것」으로 받았다 —
목차의 `missing-frontmatter`, `uncited-source`, 서버가 고치는 `dangling-link`, 서버가 표시하는
근거 오류. 그것을 고치느라 편집 한 번과 `lint` 한 번씩을 썼다.

이제 `wiki_mcp/tools/lint.classify` 하나가 「막는 것」·「서버가 처리하는 것」·「참고」를
가른다. 아래 표는 `lint` 가 내는 코드마다 그 판정을 적고, 같은 이슈를 (1) 분류 함수 (2) 실제
게이트 (3) 에이전트용 보고서에 넣어 셋이 같은 답을 내는지 본다.
"""

import re
from pathlib import Path

import pytest

from wiki_api.errors import InternalError
from wiki_api.session import WikiSession
from wiki_mcp.tools import lint as lint_module
from wiki_mcp.tools.lint import ERRORS_HEADING, LintHandler, LintIssue, classify
from wiki_mcp.vaultfs import INDEX_ADDRESS

SCOPE_ID = "1"
WORK = "pages/work.md"            # 이번 작업이 쓴 페이지
GONE = "pages/gone.md"            # 이번 작업이 지운 페이지
LEGACY = "pages/legacy.md"        # 이번 작업이 고친 라이브 페이지 — 기존 각주가 있다
LIVE = "pages/live.md"            # 이번 작업이 건드리지 않은 페이지
SOURCE = "sources/1/parsed/content.md"
WORK_ADDRESSES = frozenset({WORK, GONE, LEGACY, INDEX_ADDRESS})

LEGACY_BODY = '본문[^1].\n\n[^1]: 취업규칙.pdf, 2장 — "주간 회의는 30분이다"\n'


class _StubFS:
    """분류와 게이트가 읽는 것만: 작업 층 주소, 지금 본문, 라이브 본문, 교체된 각주."""

    replaced_citations = frozenset()

    async def pending_changes(self, scope_id):
        return [{"address": address, "type": "update"} for address in WORK_ADDRESSES]

    async def get(self, scope_id, address):
        return {"content": LEGACY_BODY if address == LEGACY else ""}

    async def live_content(self, scope_id, address):
        return LEGACY_BODY if address == LEGACY else None


def _issue(code, address=WORK, severity="error", **fields):
    return LintIssue(severity, code, address, f"{code} 메시지", **fields)


# (이슈, 판정). 판정은 게이트가 지금 하는 일이다 — 막는다 / 서버가 고치거나 표시한다 / 버린다.
ROWS = [
    # 작업 층의 구조 오류 — 막는다.
    (_issue("missing-frontmatter"), "block"),
    (_issue("missing-title"), "block"),
    (_issue("footnote-in-frontmatter"), "block"),
    (_issue("missing-tags"), "block"),
    (_issue("missing-category"), "block"),
    (_issue("duplicate-footnote"), "block"),
    (_issue("footnote-without-definition"), "block"),
    # 작업 층의 근거 오류 — 서버가 표시한다. 라벨이 없으면 붙일 줄을 모르므로 막는다.
    (_issue("citation-location-not-found", footnote="3"), "server"),
    (_issue("citation-location-not-found"), "block"),
    (_issue("unresolved-citation", footnote="4"), "server"),
    # 값이 바뀐 문장에 남은 옛 각주 — 근거 오류처럼 2회 고치고 남으면 표시한다. 옛 각주라도
    # `unresolved-citation` 과 달리 참고로 내리지 않는다: 바뀐 것은 각주가 아니라 문장이다.
    (_issue("stale-citation", LEGACY, footnote="1"), "server"),
    # 인용한 원본 어디에도 없는 낱말로 된 주장 — 근거 오류처럼 2회 고치고 남으면 표시한다.
    (_issue("unsupported-claim", footnote="2"), "server"),
    # 실행 전부터 있던 각주 — 고칠 대상이 아니다.
    (_issue("unresolved-citation", LEGACY, footnote="1"), "info"),
    # 작업 층의 깨진 링크 — 서버가 고친다. 목차도 같다.
    (_issue("dangling-link", link_target="pages/nowhere.md"), "server"),
    (_issue("dangling-link", INDEX_ADDRESS, link_target="pages/nowhere.md"), "server"),
    # 라이브 전용 페이지 — 이번 작업이 깬 링크만 막는다.
    (_issue("dangling-link", LIVE, link_target=GONE), "block"),
    (_issue("dangling-link", LIVE, link_target="pages/nowhere.md"), "info"),
    (_issue("missing-frontmatter", LIVE), "info"),
    (_issue("unresolved-citation", LIVE, footnote="1"), "info"),
    # 구판 FR-DOC-012 — 정당한 무변경 재투입이 있다.
    (_issue("uncited-source", SOURCE), "info"),
    # 참고와 안내는 막지 않는다.
    (_issue("missing-description", severity="warn"), "info"),
    (_issue("missing-date", severity="warn"), "info"),
    (_issue("too-few-tags", severity="warn"), "info"),
    (_issue("unused-footnote-definition", severity="warn"), "info"),
    (_issue("footnotes-not-at-tail", severity="warn"), "info"),
    (_issue("citation-without-location", severity="warn"), "info"),
    (_issue("citation-quote-not-found", severity="warn"), "info"),
    (_issue("table-without-citation", severity="warn"), "info"),
    (_issue("orphan-page", severity="warn"), "info"),
    (_issue("stale-page", severity="warn"), "info"),
    (_issue("legacy-footnotes", severity="info"), "info"),
]
IDS = [f"{issue.code}@{issue.address}{'#' + issue.footnote if issue.footnote else ''}"
       f"{'->' + issue.link_target if issue.link_target else ''}" for issue, _ in ROWS]


def test_the_table_covers_every_code_lint_emits():
    """새 코드가 생기면 이 표에 판정을 적어야 한다 — 적지 않으면 보고서와 게이트가 다시
    어긋나도 잡을 테스트가 없다."""
    source = Path(lint_module.__file__).read_text(encoding="utf-8")
    emitted = set(re.findall(r'LintIssue\(\s*"(?:error|warn|info)",\s*"([a-z-]+)"', source))
    assert emitted, "lint.py 에서 코드를 하나도 못 찾았다 — 정규식을 고친다"
    assert emitted <= {issue.code for issue, _ in ROWS}, emitted - {i.code for i, _ in ROWS}


async def _classify(issue):
    return await classify(issue, work_addresses=WORK_ADDRESSES,
                          fs=_StubFS(), scope_id=SCOPE_ID)


@pytest.mark.parametrize(("issue", "expected"), ROWS, ids=IDS)
async def test_classify(issue, expected):
    assert await _classify(issue) == expected


@pytest.mark.parametrize(("issue", "expected"), ROWS, ids=IDS)
async def test_the_gate_blocks_exactly_what_classify_calls_block(issue, expected, monkeypatch):
    """실제 `assert_lint_clean` 에 이슈 하나를 넣는다. 수집·링크 수정·표시만 바꿔 끼운다 —
    링크 수정은 성공한 것으로 친다(고친 뒤 다시 수집하면 그 이슈가 없다)."""
    session = WikiSession(scope_key="D1", job_id="job-1")
    session.fs, session.scope_id = _StubFS(), SCOPE_ID
    rounds = [[issue]]
    repaired: list = []
    marked: dict = {}

    async def collect():
        return rounds[-1]

    async def repair(to_repair):
        repaired.extend(to_repair)
        rounds.append([i for i in rounds[-1] if i not in to_repair])
        return bool(to_repair)

    async def mark(to_mark):
        marked.update(to_mark)

    monkeypatch.setattr(session, "_collect_lint_issues", collect)
    monkeypatch.setattr(session, "_repair_dangling_links", repair)
    monkeypatch.setattr(session, "_mark_unverified", mark)

    if expected == "block":
        with pytest.raises(InternalError):
            await session.assert_lint_clean()
        assert not marked
        return
    await session.assert_lint_clean()
    if expected == "server" and issue.code == "dangling-link":
        assert repaired == [issue]
    elif expected == "server":
        assert marked == {issue.address: {issue.footnote}}
    else:
        assert not repaired and not marked


@pytest.mark.parametrize(("issue", "expected"), ROWS, ids=IDS)
async def test_the_report_lists_under_block_only_what_the_gate_blocks(issue, expected):
    """보고서의 「막는 것」 묶음(과 그래서 고치기 횟수 셈)은 게이트가 막는 것이 있을 때만
    나온다. 막지 않는 이슈도 보고서에서 사라지지는 않는다 — 다른 묶음에 나온다."""
    handler = LintHandler(_StubFS(), {"id": SCOPE_ID, "scope_key": "D1"})
    report = handler._report([(issue, await _classify(issue))], checked=[{}])

    assert (ERRORS_HEADING in report) == (expected == "block"), report
    if issue.severity != "info":
        assert f"[{issue.code}]" in report, report


async def test_a_mixed_report_keeps_each_issue_in_its_own_group():
    """여러 묶음이 함께 나올 때도 막지 않는 이슈의 줄은 「막는 것」 묶음 밖에 있다."""
    handler = LintHandler(_StubFS(), {"id": SCOPE_ID, "scope_key": "D1"})
    classified = [(issue, await _classify(issue)) for issue, _ in ROWS]
    report = handler._report(classified, checked=[{}])

    lines = report.splitlines()
    start = next(n for n, line in enumerate(lines) if line.startswith(ERRORS_HEADING))
    end = next(n for n, line in enumerate(lines[start + 1:], start + 1)
               if line.startswith("**") and not line.startswith("**`"))
    block_section = "\n".join(lines[start:end])
    for issue, expected in ROWS:
        line = f"[{issue.code}] {issue.message}"
        if expected == "block":
            assert line in block_section, (issue, report)
        else:
            assert f"[{issue.code}] `{issue.address}`" not in block_section, (issue, report)
    # 막는 줄은 7(구조) + 1(라벨 없는 근거 오류) + 1(이번 작업이 깬 링크) 개다.
    assert block_section.count("\n- [") == sum(1 for _, e in ROWS if e == "block"), report
