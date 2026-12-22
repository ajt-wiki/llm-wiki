"""원본의 숫자가 든 문장이 그 원본을 인용한 페이지에 들어갔나 (`uncovered-source-fact`).

2026-12-08 평가 세트 기준 측정: 위키에 정답이 없던 세 문항이 모두 숫자가 든 원본 문장이었다 —
회의록의 「9월 중 … 제안」(D07), 「약 0.6% … 추가 부담」(D08), 정보보안 지침의 「시행일로부터 1개월
이내 … 소급 제출」(F33). `lint` 는 쓴 문장마다 각주가 맞는지(정확성)만 봤고, 원본의 사실이 빠졌는지
(완전성)는 아무것도 보지 않았다. 같은 기준 위키에 이 검사를 대 보면 세 문장을 모두 잡는다.

막지 않는다. 회의 일시·문서 보관 기간처럼 위키에 둘 필요가 없는 문장도 걸리기 때문에, 에이전트가
한 번 검토하고 넣을 것만 넣게 한다.
"""

import pytest

from wiki_mcp.tools.lint import (
    COVERAGE_CODE,
    COVERAGE_HEADING,
    ERRORS_HEADING,
    LintHandler,
    classify,
    source_fact_sentences,
    uncovered_numbers,
)
from wiki_mcp.vaultfs import LocalVaultFS
from wiki_mcp.vaultfs.spring import SpringVaultFS

from .hydration import open_with_pages

SCOPE = "ALL"
JOB_ID = "78"
POLICY = ("# 정보보안 지침\n\n"
          "수신: 전 임직원\n일자: 2024년 3월 29일\n\n"
          "## 3. 서약서\n\n"
          "모든 임직원은 입사 시 보안 서약서를 제출한다. 기존에 서약서를 제출하지 않은 재직자는\n"
          "이 지침 시행일로부터 1개월 이내에 서약서를 소급 제출하여야 한다.\n\n"
          "## 9. 단말기\n\n"
          "- 업무용 PC 는 화면 잠금을 10분으로 설정한다.\n")
HEAD = "---\ntitle: 정보보안 지침\ndescription: 보안 기준\ntags: [보안, 지침]\ncategory: 보안\n---\n\n"
FOOTNOTE = ('[^1]: 08-infosec-policy.md, 9. 단말기 — "업무용 PC 는 화면 잠금을 10분으로 '
            '설정한다."\n')


# ---- 순수 함수 ----------------------------------------------------------------

def test_soft_wrapped_sentences_are_joined_and_only_numbered_ones_kept():
    sentences = source_fact_sentences(POLICY)
    assert "이 지침 시행일로부터 1개월 이내에 서약서를 소급 제출하여야 한다." in " ".join(sentences)
    assert any(s.startswith("기존에 서약서를 제출하지 않은 재직자는 이 지침") for s in sentences), sentences
    assert not any("입사 시 보안 서약서를 제출한다" in s for s in sentences)


def test_header_lines_and_headings_are_not_facts():
    """`일자:` 같은 머리말 줄과 `## 3. 서약서` 같은 제목의 숫자는 문서의 사실이 아니다."""
    sentences = source_fact_sentences(POLICY)
    assert not any("2024년" in s for s in sentences), sentences
    assert not any(s.startswith("#") or s.startswith("3.") for s in sentences), sentences


def test_list_items_are_their_own_sentences():
    assert source_fact_sentences("- 하나는 3일이다\n- 둘은 5일이다\n") == ["하나는 3일이다", "둘은 5일이다"]


def test_uncovered_numbers_ignore_notation():
    assert uncovered_numbers("인건비 대비 약 0.6% 수준이다.", "인건비가 0.6% 늘어난다") == set()
    assert uncovered_numbers("한도는 110,000원이다.", "한도 11만 원") == set()
    assert uncovered_numbers("9월 중 진행을 제안했다.", "회식은 미정이다") == {"9월"}


def test_a_footnote_label_or_a_different_unit_does_not_hide_a_missing_value():
    """첫 구현은 맨숫자로 비교해 「1개월」의 1 이 각주 번호 `[^1]` 로 가려졌다(F33)."""
    page = "PC 는 10분 뒤 잠긴다.[^1] 연차는 1년에 15일이다."
    assert uncovered_numbers("시행일로부터 1개월 이내에 제출한다.", page) == {"1개월"}


# ---- lint 보고서 ----------------------------------------------------------------

@pytest.fixture
async def vault(tmp_path):
    scope_id = await open_with_pages(tmp_path, SCOPE, JOB_ID, [], "# 목차\n")
    fs = SpringVaultFS(SCOPE, JOB_ID)
    await fs.stage_source(scope_id, "10", POLICY, original_file_name="08-infosec-policy.md")
    yield scope_id, fs
    await LocalVaultFS.close()


def _row(scope_id):
    return {"id": scope_id, "scope_key": SCOPE, "index_path": f"wiki/{SCOPE}/index.md"}


async def _write(fs, scope_id, body):
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, f"{HEAD}{body}\n\n{FOOTNOTE}", title="정보보안 지침",
                   category="보안", tags=["보안", "지침"])
    return address


async def test_a_number_missing_from_the_citing_pages_is_listed_once_for_review(vault):
    scope_id, fs = vault
    await _write(fs, scope_id, "업무용 PC 는 10분 뒤 화면이 잠긴다.[^1]\n\n| 항목 | 값 |\n| --- | --- |\n| 잠금 | 10분 |")

    report = await LintHandler(fs, _row(scope_id)).run()

    assert COVERAGE_HEADING in report, report
    assert "1개월 이내에 서약서를 소급 제출" in report and "08-infosec-policy.md" in report
    assert "10분으로 설정한다" not in report.split(COVERAGE_HEADING)[1]
    # 막지 않는다 — 「막는 것」이 아니고 반영 게이트도 막지 않는다.
    assert ERRORS_HEADING not in report
    issues = [i for i in await LintHandler(fs, _row(scope_id)).collect() if i.code == COVERAGE_CODE]
    assert len(issues) == 1
    assert await classify(issues[0], work_addresses=set(), fs=fs, scope_id=scope_id) == "info"


async def test_the_review_section_is_last_so_it_can_be_cut(vault):
    """`agent_runtime/wiki_tools.show_coverage_once` 가 두 번째부터 이 절을 잘라 낸다."""
    scope_id, fs = vault
    await _write(fs, scope_id, "업무용 PC 는 10분 뒤 화면이 잠긴다.[^1]\n\n| 항목 | 값 |\n| --- | --- |\n| 잠금 | 10분 |")

    report = await LintHandler(fs, _row(scope_id)).run()
    head, _, tail = report.partition("\n\n" + COVERAGE_HEADING)

    assert tail and "고칠 것이 없으니 이걸로 끝이다" in head
    assert "**" not in tail.split("\n", 1)[1].replace(COVERAGE_HEADING, ""), tail


async def test_no_section_when_every_number_landed(vault):
    scope_id, fs = vault
    await _write(fs, scope_id, "업무용 PC 는 10분 뒤 화면이 잠긴다.[^1] 기존 재직자는 시행일로부터 "
                               "1개월 안에 서약서를 낸다.[^1]\n\n| 항목 | 값 |\n| --- | --- |\n| 잠금 | 10분 |")

    assert COVERAGE_HEADING not in await LintHandler(fs, _row(scope_id)).run()


async def test_an_uncited_source_is_reported_once_not_sentence_by_sentence(vault):
    """아무 페이지도 인용하지 않은 원본은 `uncited-source` 하나로 충분하다."""
    scope_id, fs = vault

    report = await LintHandler(fs, _row(scope_id)).run()

    assert "uncited-source" in report and COVERAGE_HEADING not in report
