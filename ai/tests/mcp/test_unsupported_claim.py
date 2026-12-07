"""근거 없는 주장을 비슷한 조항에 붙이는 것 · 원본을 파일 이름 경로로 읽는 것 (2026-12-07 최종 측정).

edit-add-unsourced: 관리자가 「USB 저장장치는 보안팀에 등록한 것만 쓸 수 있다」를 넣어 달라고 했다. 원본
(08 문서)에 USB 조항이 없는데 에이전트가 「사내 무선망 … 사전 등록한 기기에 한하여 허용한다」를 각주로
붙여 넣었다. 인용문은 원본에 있으니 lint 가 통과시켰다 — 근거가 틀린 각주가 표시 없이 들어갔다.

같은 측정의 수정 작업마다 에이전트가 `sources/08-infosec-policy.md` 처럼 원본 경로를 짐작해 읽다 실패하고
목록을 본 뒤에야 `sources/10/parsed/content.md` 를 찾았다(1~2턴).
"""

import pytest

from wiki_mcp.tools.lint import LintHandler, unsupported_terms
from wiki_mcp.tools.read import ReadHandler
from wiki_mcp.vaultfs import LocalVaultFS
from wiki_mcp.vaultfs.spring import SpringVaultFS

from .hydration import open_with_pages

SCOPE = "ALL"
JOB_ID = "77"
POLICY = ("# 정보보안 지침\n\n## 9. 네트워크 및 단말기 보안\n\n"
          "- 사내 무선망 접속 시 개인 소유 기기는 정보보안팀에 사전 등록한 기기에 한하여 허용한다.\n"
          "- 업무용 PC 는 화면 잠금을 10분으로 설정한다.\n")
HEAD = "---\ntitle: 정보보안 지침\ndescription: 보안 기준\ntags: [보안, 지침]\ncategory: 보안\n---\n\n"
QUOTE = ('[^1]: 08-infosec-policy.md, 9. 네트워크 및 단말기 보안 — "사내 무선망 접속 시 개인 소유 기기는 '
         '정보보안팀에 사전 등록한 기기에 한하여 허용한다."\n')


@pytest.fixture
async def vault(tmp_path):
    scope_id = await open_with_pages(tmp_path, SCOPE, JOB_ID, [], "# 목차\n")
    fs = SpringVaultFS(SCOPE, JOB_ID)
    await fs.stage_source(scope_id, "10", POLICY, original_file_name="08-infosec-policy.md")
    yield scope_id, fs
    await LocalVaultFS.close()


def _row(scope_id):
    return {"id": scope_id, "scope_key": SCOPE, "index_path": f"wiki/{SCOPE}/index.md"}


async def _write(fs, scope_id, sentence):
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, f"{HEAD}{sentence}\n\n{QUOTE}", title="정보보안 지침",
                   category="보안", tags=["보안", "지침"])
    return address


async def test_a_term_absent_from_the_whole_source_is_a_citation_error(vault):
    scope_id, fs = vault
    await _write(fs, scope_id, "USB 저장장치는 보안팀에 사전 등록한 장치만 사용할 수 있다.[^1]")

    report = await LintHandler(fs, _row(scope_id)).run()

    assert "[unsupported-claim]" in report and "USB" in report, report
    from wiki_mcp.tools.lint import CITATION_HEADING, MARKABLE_CODES
    assert CITATION_HEADING in report and "unsupported-claim" in MARKABLE_CODES


async def test_a_claim_whose_terms_are_in_the_source_is_not_flagged(vault):
    scope_id, fs = vault
    await _write(fs, scope_id, "개인 소유 기기는 사전 등록한 기기만 무선망에 접속할 수 있다.[^1]")

    assert "unsupported-claim" not in await LintHandler(fs, _row(scope_id)).run()


async def test_a_number_from_elsewhere_in_the_same_source_is_not_flagged(vault):
    """인용문이 아닌 같은 원본의 다른 곳에 있는 값은 이 검사로 잡지 않는다 — 원본 전체에 있는지만 본다."""
    scope_id, fs = vault
    await _write(fs, scope_id, "업무용 PC 는 10분 뒤 화면이 잠긴다.[^1]")

    assert "unsupported-claim" not in await LintHandler(fs, _row(scope_id)).run()


def test_unsupported_terms_are_latin_words_and_numbers_absent_from_the_source():
    source = "업무용 PC 는 화면 잠금을 10분으로 설정한다. VPN 접속은 OTP 로 한다."
    assert unsupported_terms("USB 와 VPN 을 쓴다. 15분 뒤 잠긴다.", source) == {"USB", "15"}
    assert unsupported_terms("PC 를 10분 뒤 잠근다.", source) == set()
    # 링크 주소·목록 번호는 주장이 아니다
    assert unsupported_terms("1. [보안](pages/4e7b2b687c3a.md) 참고", source) == set()


async def test_read_finds_a_source_by_a_file_name_path(vault):
    scope_id, fs = vault
    handler = ReadHandler(fs, _row(scope_id))

    for guessed in ("sources/08-infosec-policy.md", "08-infosec-policy.md"):
        text = await handler.read(guessed, "", None)
        assert "08-infosec-policy.md" in text and "사내 무선망" in text, (guessed, text[:200])


@pytest.mark.parametrize("claim,source", [
    ("2024.4.1부터 시행한다", "2024년 4월 1일부터 시행한다"),       # 점 표기 날짜
    ("2024-04-01부터", "2024년 4월 1일부터"),                       # 앞자리 0
    ("09:00 에 출근한다", "오전 9시 출근"),                          # 24시간 표기의 분 00
    ("식비는 5천원이다", "식비는 5,000원이다"),                      # 한국어 단위
    ("숙박비는 11만 원이다", "숙박비는 110,000원이다"),
    ("Wi-Fi 는 등록 기기만", "Wi-Fi 접속은 등록 기기만"),
], ids=["dotted-date", "leading-zero", "hh-mm", "cheon", "man", "hyphen"])
def test_number_formats_that_mean_the_same_are_not_flagged(claim, source):
    """검토 지적(abdd880): 같은 값을 다르게 쓴 것은 원본에 있는 것이다."""
    assert unsupported_terms(claim, source) == set()


async def test_a_missing_page_name_is_not_answered_with_a_source(vault):
    """검토 지적: 파일 이름 대체 찾기는 `sources/` 경로에만 한다 — 없는 페이지를 물었는데 원본을
    돌려주면 에이전트가 페이지로 착각한다."""
    scope_id, fs = vault
    text = await ReadHandler(fs, _row(scope_id)).read("pages/10", "", None)
    assert "찾을 수 없다" in text


@pytest.mark.parametrize("text,expected", [
    ("10 만큼 늘었다", {"10"}),              # 단위가 아니라 낱말 — 공백·뒤 글자로 가린다
    ("1만약", {"1"}),
    ("3천천히", {"3"}),
    ("5천만원", {"50000000"}),              # 겹친 단위는 곱한다
    ("11만 명", {"110000"}),
    ("0일로 줄었다", {"0"}),                 # 0 으로 바뀐 것도 값이다
    ("09:00 출근", {"9"}),                   # 정각의 :00 만 시각으로 본다
    ("100.0%", {"100"}), ("1.50", {"1.5"}),  # 소수 표기
    ("10만에 이른다", {"100000"}), ("30만의 예산", {"300000"}),   # 단위 뒤 조사
    ("1234567.5", {"1234567.5"}),            # 큰 소수를 6자리로 자르지 않는다
], ids=["man-keuk", "man-yak", "cheon-cheon-hi", "cheon-man", "man-myeong", "zero", "hh00",
        "decimal-zero", "decimal-trailing", "particle-e", "particle-ui", "big-decimal"])
def test_claim_numbers_reads_units_zero_and_decimals(text, expected):
    """재검토 지적(e9cd98e)."""
    from wiki_mcp.tools.lint import claim_numbers

    assert claim_numbers(text) == expected
