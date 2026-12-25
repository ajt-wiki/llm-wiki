"""Deterministic hygiene checks. From lucas-llmwiki `mcp/tools/lint.py`.

This is what makes a single-turn ingest verifiable: the agent is told to clear
every `error` before it finishes, and the harness can gate on the same output
without a human reading pages.

Kept from upstream: frontmatter completeness, footnote hygiene (duplicate,
undefined, unused, not-at-tail), citation resolution, dangling links, orphan
pages, uncited sources, stale pages.

Added here, each from a measured failure:
  * `missing-category` — `wiki.wiki_category_id` is NOT NULL, so Spring cannot
    store a page with no category.
  * `footnote-in-frontmatter` — a model copied its opening sentence, marker and
    all, into `description`, which then renders as a literal `[^1]`.
  * `citation-location-not-found` / `citation-quote-not-found` — **the check
    FR-WIKI-001 and NFR-AI-001 actually need.** Upstream verified only that the
    cited file existed. Verifying the location, and the verbatim quote against
    the source text, is what turns "a footnote is present" into "the claim is
    supported". It was the first item on the earlier spike's unverified list.

Dropped: the tag/date index-consistency and citation-graph-edge checks, which
guarded against an index drifting from content. Here content is the only writer.

## 검사 범위 — 상류와 갈라지는 곳 (D5)

상류에서는 에이전트가 저장소 전체의 주인이었으므로 전부 검사하는 것이 맞았다.
**여기서는 라이브 층이 에이전트에게 읽기 전용이다** (`vaultfs/base.py`). 그리고 지시가
"마지막에 `lint` 를 부르고 `error` 를 전부 고친다" 다.

`legacy FR-WIKI-002` v2.9 에서 문맥 5개 상한이 없어져 위키가 전량 실려 오면, 남이 만든
frontmatter·각주가 error 로 쏟아지고 에이전트가 그것을 고치려 든다. 고칠 수도 없다 —
하이드레이션은 위키를 전부 올리지만 원본문서는 **이번 요청의 것만** 올리므로 다른 문서를
인용하는 기존 각주는 구조적으로 풀리지 않는다. 유일한 「수정」은 남의 각주를 지우는 것이다.

그래서 편집 세션에서는 검사 범위를 이렇게 나눈다.

  * **작업 층** — 전부 검사한다. 이번 작업이 쓴 것이고 에이전트가 고칠 수 있다
  * **라이브 전용** — 내용 검사를 하지 않는다. 내용이 바뀌지 않았으므로 새로 깨질 수 없다
  * 예외 하나 — 이번 작업이 페이지를 지우거나 병합해서 **들어오는 링크를 깼으면** 보여
    준다. 이번 작업이 만든 문제다. 반대로 나가는 링크가 원래부터 깨져 있던 것은 대상이
    아니다 — 그것은 남의 페이지를 고치라는 요구가 된다
  * `uncited-source` 는 유지한다. 이번 입력이 어느 페이지에도 반영되지 않은 것을 잡는
    유일한 검사다 (`_uncited` 주석)

읽기 전용 세션(`local_server.py` 를 `--job-id` 없이 띄운 개발 도구)은 작업 층이 없으므로
좁히지 않는다. 좁히면 아무것도 검사하지 않는 도구가 된다.

**반영 게이트는 이 범위와 별개다.** `api/session.py` 가 `collect()` 로 구조화된 결과를
받아 `classify` 로 막는다 — 범위를 좁히는 것이지 게이트를 느슨하게 하는 것이 아니다. 보고서의
세 묶음도 같은 `classify` 로 가르므로 게이트가 막지 않는 것은 「막는 것」에 나오지 않는다.
"""

from __future__ import annotations

import re
from collections.abc import Collection
from dataclasses import dataclass, replace
from typing import Literal

from mcp.server.fastmcp import Context, FastMCP

from wiki_mcp.vaultfs import INDEX_ADDRESS, VaultError, VaultFS

from .footnotes import (
    FOOTNOTE_DEF_RE,
    footnote_bodies,
    footnote_body_for,
    is_legacy_footnote,
    live_origin_contents,
)
from .helpers import MATCH_ALL, glob_match, label
from .references import UNVERIFIED_MARK, parse_citation, parse_wiki_links
from .write import (
    extract_frontmatter_field,
    extract_frontmatter_tags,
    extract_metadata,
    is_footnote_suffix_line,
    parse_frontmatter,
)

_FOOTNOTE_DEF_RE = FOOTNOTE_DEF_RE
_FOOTNOTE_ANY_RE = re.compile(r"\[\^([^\]]+)\]")
_MAX_PER_GROUP = 40

# 보고서의 세 묶음 (점검 항목 6). 판정은 `classify` 하나이고 반영 게이트
# (`wiki_api/session.py.assert_lint_clean`)도 같은 함수를 쓴다 — 게이트가 막지 않는 이슈는
# 「막는 것」에 나오지 않는다.
#
# 묶음은 넷이다 — 「막는 것」, 각주 근거 오류(2회까지 고친다), 「서버가 처리하는 것」, 「참고」.
# 근거 오류는 게이트가 막지 않으므로(`classify` 는 `server`) 「막는 것」에 넣지 않는다. 그래도
# 에이전트가 2회까지 고친다는 것이 2026-12-07 사용자 결정이므로 따로 묶는다.
#
# `agent_runtime/wiki_tools.py.limit_lint_rounds` 는 `ROUND_HEADINGS` 중 하나라도 든 결과를
# 「고칠 것이 남은 `lint`」로 센다. 「막는 것」 머리줄은 막는 이슈가 하나라도 있을 때만 나온다.
ERRORS_HEADING = "**막는 것**"
SERVER_HEADING = "**서버가 처리하는 것**"
NOTES_HEADING = "**참고**"
# 막는 것을 페이지별로 묶은 뒤 붙이는 지시. 묶지 않은 보고서를 받은 에이전트가 각주 하나에
# `edit` 하나씩 고치다(16→8→2→1) 턴 상한에 걸려 업로드 전체가 실패했다 (설계 §4 C5).
_ONE_EDIT_PER_PAGE = "페이지마다 위 항목을 모두 한 번의 `edit`으로 고친다 — 각주 하나씩 고치지 않는다."

# 고치기 규칙 — 에이전트 지시문(`agent_runtime/base.py`)·`guide`·이 보고서의 묶음 머리줄·
# 고치기 횟수 안내(`limit_lint_rounds`)가 **같은 문장**을 쓴다. 복사본이 셋이던 때 2회 규칙만
# 들어가고 구조 오류 예외가 빠졌다. 의존 방향(`agent_runtime → wiki_mcp`) 때문에 정의를 여기
# 둔다. 묶음마다 한 문장이고, 보고서는 머리줄 뒤에, 규칙은 「묶음 이름」 뒤에 붙여 쓴다.
#
# 근거 오류는 2026-12-07 사용자 결정(되돌릴 수 있음)으로 에이전트가 2회까지 고치고, 남으면
# 게이트가 막지 않고 표시한다. 2회는 `limit_lint_rounds` 가 센다.
BLOCKING_FIX_CLAUSE = "횟수와 상관없이 고친다 — 고치지 않으면 페이지가 반영되지 않는다"
CITATION_FIX_CLAUSE = f"2회까지 고친다 — 못 고치면 서버가 `{UNVERIFIED_MARK}`를 붙인다"
CITATION_HEADING = f"**{CITATION_FIX_CLAUSE}**"
SERVER_HANDLES_CLAUSE = (
    "고치지 않는다 — 반영할 때 서버가 깨진 링크를 제목이 같은 페이지로 바꾸거나 푼다"
)
NOTES_CLAUSE = "고치지 않아도 된다"
LINT_FIX_RULE = (
    "`lint` 보고서의 「막는 것」과 각주 근거 오류는 페이지마다 그 페이지의 항목을 모두 한 번의 "
    f"`edit`으로 묶어 고치고 다시 부른다. 「막는 것」은 {BLOCKING_FIX_CLAUSE}. "
    f"각주 근거 오류는 {CITATION_FIX_CLAUSE}. 「서버가 처리하는 것」은 {SERVER_HANDLES_CLAUSE}. "
    f"「참고」는 {NOTES_CLAUSE}."
)
# 고치기 횟수(`limit_lint_rounds`)를 세는 묶음 머리줄 — 에이전트가 고칠 것이 든 결과다.
ROUND_HEADINGS = (ERRORS_HEADING, CITATION_HEADING)

# 원본에서 빠졌을 수 있는 사실 (`uncovered-source-fact`). 모듈의 「원본의 숫자가 빠졌나」 주석이 이유다.
# 보고서 **맨 끝**에 둔다 — `agent_runtime/wiki_tools.show_coverage_once` 가 두 번째 `lint` 부터 이
# 머리줄 이후를 잘라 낸다. 고치기 횟수(`ROUND_HEADINGS`)에는 넣지 않는다.
COVERAGE_CODE = "uncovered-source-fact"
COVERAGE_HEADING = "**원본에서 빠졌을 수 있는 사실**"
COVERAGE_CLAUSE = (
    "끝내기 전에 한 번만 본다. 아래 문장의 숫자가 그 원본을 인용한 페이지에 없다. 직원이 물을 만한 사실"
    "(결정·제안·근거 수치·기한·경과 조항)이면 관련 페이지에 각주와 함께 넣고 `lint`를 한 번 더 부른다. "
    "회의 일시·문서 보관 기간처럼 위키에 둘 필요가 없는 것은 그대로 둔다. 이 목록은 다시 나오지 않는다"
)

Verdict = Literal["block", "server", "info"]

# 작업 층에서 막지 않고 **표시하고 통과시키는** 근거 오류. 게이트가 각주 정의 줄 끝에
# `UNVERIFIED_MARK` 를 붙인다 (`wiki_api/session.py._mark_unverified`). 문구의 정의는 그것을
# 떼고 읽는 쪽(`references.py.parse_citation`)에 있다. 되돌리려면 이 집합을 비운다.
MARKABLE_CODES = frozenset({"citation-location-not-found", "unresolved-citation",
                            "stale-citation", "unsupported-claim"})

# 라이브 전용(= 이번 요청이 건드리지 않은) 페이지에서 **막는** 코드. 하나뿐이다.
#
# 하이드레이션은 이 범위의 위키 페이지 전부를 올리지만 원본문서는 **이번 요청의 것만**
# 올린다 (`load_source`/`stage_source`). 그래서 다른 문서를 인용하는 기존 페이지의 각주는
# 구조적으로 풀리지 않고, frontmatter 도 Spring 이 준 그대로다. 각주 정의 누락·중복도
# 마찬가지로 이번 요청이 만든 것이 아니다 — 어느 쪽도 이 요청으로 고칠 수 없으므로 막으면
# 그 범위가 영구히 반영 불능이 된다.
#
# `dangling-link` 만 예외이고, 그것도 **이번 요청이 원인일 때만** 막는다: 링크 대상이
# 작업 층 주소면(= 이번 요청이 그 페이지를 지웠거나 병합했다) 우리가 깬 것이다. 그 밖의
# 깨진 링크는 하이드레이션이 부분적이라는 사실의 부산물일 수 있으므로 막지 않는다.
# 라이브 전용 페이지의 링크는 고치지 않는다 — 남의 페이지 본문을 고치면 그 수정이 작업 층에
# 쌓여 이번 문서와 무관한 변경으로 반영된다.
#
# 작업 층(이번 요청이 쓴 페이지·`index.md`)의 `dangling-link` 는 막기 전에 게이트가 고친다
# (`session.py._repair_dangling_links`): 링크 글자가 이 범위의 페이지 하나의 제목과 같으면
# 그 주소로 바꾸고, 아니면 링크를 풀어 글자만 남긴다. 2026-12-07 실제 구성에서 `develop`
# 업로드가 22턴·184초 끝에 `[dangling-link] index.md — pages/d8f7b92e3c01.md` 하나로 실패했다.
# 링크는 `create` 가 발급한 무작위 키를 써야 하는데 에이전트는 제목으로 생각하고, 키가 나온
# 도구 결과가 요약으로 사라지면 키를 지어낸다. 같은 날 사용자 결정으로 실패 대신 고친다.
LIVE_ONLY_BLOCKING_CODES = frozenset({"dangling-link"})

# 이번에 교체된 원본을 인용하던 각주(`fs.replaced_citations`)에 남으면 **막는** 코드. 표시하고
# 통과시키지 않고, 손대지 않은 페이지여도 막는다 — 공개될 새 원본과 맞지 않는 인용이 그대로
# 남는다. 교체가 실패해도 이전 원본과 위키가 그대로 공개되므로 막는 쪽이 안전하다.
REPLACED_BLOCKING_CODES = frozenset({"replaced-citation", "citation-location-not-found",
                                     "citation-quote-not-found"})


async def classify(issue: LintIssue, *, work_addresses: Collection[str], fs, scope_id: str,
                   links_repaired: bool = False, editing: bool = True) -> Verdict:
    """이 이슈가 반영을 막나(`block`), 서버가 고치거나 표시하나(`server`), 참고뿐인가(`info`).

    검사 보고서(`LintHandler.run`)와 반영 게이트(`wiki_api/session.py.assert_lint_clean`)가
    **같은 함수**를 쓴다. 따로 판정하면 게이트가 막지 않는 것이 에이전트에게 「반드시 고칠
    것」으로 보이고, 에이전트는 그것을 고치느라 편집과 `lint` 를 한 번씩 더 쓴다 (점검 항목 6).

    `work_addresses` 는 이번 작업이 쓰거나 지운 주소(`pending_changes`)다. `fs`·`scope_id`
    는 실행 전부터 있던 각주를 가리는 데 쓴다 (`footnotes.is_legacy_footnote`).
    `links_repaired` 는 게이트가 링크 수정을 마친 뒤의 판정이다 — 그때 남은 작업 층의 깨진
    링크는 서버가 고치지 못한 것이므로 막는다.
    `editing` 이 거짓이면(작업 층이 없는 개발 도구 세션) 기존 각주를 가리지 않는다 — 거기서는
    라이브가 곧 현재라 모든 각주가 「원래 있던 것」이 되어 미해결 인용이 전부 사라진다.

      * `error` 가 아니면 참고다. `uncited-source` 도 참고다 (legacy FR-DOC-012 — 정당한 무변경
        재투입이 있다)
      * 이번에 교체된 원본을 인용하던 각주의 근거 오류(`REPLACED_BLOCKING_CODES`)는 막는다
      * 작업 층 — 실행 전부터 있던 `unresolved-citation` 은 참고, 라벨이 있는 근거 오류
        (`MARKABLE_CODES`)는 서버가 표시, 링크 대상이 있는 `dangling-link` 는 서버가 고친다.
        나머지 `error`(frontmatter, 각주 정의 누락·중복)는 막는다
      * 라이브 전용 — `LIVE_ONLY_BLOCKING_CODES` 이고 링크 대상이 이번 작업이 건드린 주소일
        때만 막는다. 나머지는 참고다

    목차(`index.md`)의 frontmatter 는 검사 자체를 하지 않는다 (`LintHandler._lint_page`).
    """
    if issue.severity != "error" or issue.code == "uncited-source":
        return "info"
    if issue.code in REPLACED_BLOCKING_CODES and \
            (issue.address, issue.footnote) in fs.replaced_citations:
        return "block"
    if issue.address not in work_addresses:
        if issue.code in LIVE_ONLY_BLOCKING_CODES and issue.link_target in work_addresses:
            return "block"
        return "info"
    if issue.code == "unresolved-citation" and editing and \
            await is_legacy_footnote(fs, scope_id, issue.address, issue.footnote):
        return "info"
    # 라벨이 없으면 표시를 붙일 줄을 모른다 — 그때는 막는다.
    if issue.code in MARKABLE_CODES and issue.footnote:
        return "server"
    if issue.code == "dangling-link" and issue.link_target and not links_repaired:
        return "server"
    return "block"

# 표 구분선(`|---|:--:|`). 데이터 행을 셀 때 빼야 한다.
_TABLE_RULE_RE = re.compile(r"^[\s|:-]+$")
# 표 앞에서 각주를 찾아볼 범위. 표를 소개하는 문장은 바로 위 문단에 있다 — 그보다 멀리
# 보면 페이지 어딘가의 무관한 각주를 근거로 착각한다.
_TABLE_LEAD_IN_LINES = 3

# Below this a "location" is too short to check without false positives.
_MIN_LOCATION_CHARS = 2
# A quote shorter than this is a fragment, not a claim; matching it proves little
# and failing to match it would be noise.
_MIN_QUOTE_CHARS = 8

# 원본이 스크랩 출처마다 곧은/굽은 따옴표를 섞어 쓰는 경우가 실측으로 확인됐다
# (2026-08-02, 08-compensation.md: 같은 문서 안에 `won't`·`won't`가 같이 나온다).
# 모델이 의미는 맞게 인용해도 따옴표 문자 하나 때문에 `citation-quote-not-found`가
# 나는 걸 막으려고 비교 전에 둘 다 곧은 따옴표로 접는다. 마크다운 강조(`_..._`,
# `*...*`)도 원문 핵심 단어에 박혀 있는 경우가 있어 같은 이유로 벗겨낸다 — 강조
# 여부는 서식이지 인용의 정확성과 무관하다.
_QUOTE_FOLD = str.maketrans({
    "‘": "'", "’": "'",
    "“": '"', "”": '"',
})
# 백틱(인라인 코드)도 같은 이유로 벗긴다. 원문이 채널명·도메인·명령어를 `#private-xxxxx`
# 처럼 코드로 감싸는 경우가 잦은데(하네스 실측 2026-08-03, 12-communication.md 에서 2건),
# 모델은 그 백틱을 빼고 인용해 문자 그대로 달라져 `citation-quote-not-found` 가 났다.
# 코드로 감쌌는지는 서식이지 인용의 정확성과 무관하다.
_EMPHASIS_RE = re.compile(r"[_*`]")
# 원문 문장 중간에 마크다운 링크(`[글자](주소)`)가 박혀 있는 경우도 잦다(하네스 실측,
# 2026-08-02~03 — 04-benefits.md 한 문서에서만 5번). guide.py로 "링크 문법까지 그대로
# 옮기라"고 지시했지만 반복 관찰돼, 따옴표·강조와 같은 이유로 코드에서도 정규화한다 —
# 링크로 감쌌는지는 서식이지 인용의 정확성과 무관하다. 대상 텍스트만 남기고 `(주소)`는 버린다.
_LINK_RE = re.compile(r"\[([^\]]*)\]\([^)]*\)")


def _fold_quote_marks(text: str) -> str:
    return _EMPHASIS_RE.sub("", _LINK_RE.sub(r"\1", text).translate(_QUOTE_FOLD))


# ----- 값이 바뀐 문장에 남은 옛 각주 (`stale-citation`) ---------------------------------
#
# 2026-12-07 실제 구성 재측정에서 「휴가 제도」의 「연간 **20일**의 연차유급휴가를 부여한다[^1]」
# 의 `[^1]` 이 01 문서의 「연간 15일」 문장을 인용했다. 회의록 업로드가 문장의 값만 바꾸고 옛
# 각주를 남겼다. 옛 각주는 실행 전부터 있던 근거라 원문이 하이드레이션되지 않아 대조하지
# 않는다(`is_legacy_footnote`). 그래서 **각주 본문은 맞고 문장이 틀린** 이 경우는 어떤 검사에도
# 걸리지 않고 표시 없이 반영됐다 — 설계가 「실패로 볼 것」으로 정한 경우다.
#
# 판정은 결정적이고 좁다. 옛 각주가 붙은 **바뀐** 문장에서, 그 문장에 붙은 각주들의 인용문
# 어디에도 없는 숫자가 있을 때만 잡는다. 숫자로 한정한 이유: 개정·후속 문서가 바꾸는 것은 대개
# 일수·금액·날짜이고, 표현 비교는 정당한 바꿔쓰기를 오탐해 에이전트가 같은 문장을 되풀이해
# 고치게 만든다(`citation-quote-not-found` 를 「참고」로 내린 이유와 같다).
# 한국어 단위는 숫자에 바로 붙어 있고(공백 없음), 그 뒤가 한글이면 원·명·개·건·회나 조사일 때만 단위다 —
# 「10 만큼」·「1만약」·「3천천히」를 10만·1만·3천으로 읽지 않는다. 겹친 단위(5천만)는 곱한다.
_NUMBER_RE = re.compile(
    r"\d[\d,]*(?:\.\d+)?([천만억]+(?=[원명개건회에의을를은는이가와과도로]|[^가-힣]|$))?")
# 정각 표기 `09:00` 의 `:00` 은 값이 아니다 — `9시` 로 읽는다.
_ON_THE_HOUR_RE = re.compile(r"(\d{1,2}):00\b")
# `2024.4.1`·`2024-04-01`·`2024/4/1` 은 날짜다 — 소수 `2024.4` 로 읽지 않게 세 수로 나눈다.
_DOTTED_DATE_RE = re.compile(r"(\d{2,4})[.\-/](\d{1,2})[.\-/](\d{1,2})")
_KOREAN_UNITS = {"천": 1_000, "만": 10_000, "억": 100_000_000}
_LIST_MARKER_RE = re.compile(r"^\s*(?:[-*+]|\d+[.)])\s+")
# 문장 끝(마침표·물음표·느낌표 뒤 공백)과 표 칸 경계에서 주장을 자른다.
_CLAIM_SPLIT_RE = re.compile(r"(?<=[.!?])\s+|\|")
_FRONTMATTER_RE = re.compile(r"\A---\n.*?\n---\n", re.DOTALL)


def claim_numbers(text: str) -> set[str]:
    """문장 속 숫자들을 표기와 상관없이 같은 값으로 맞춘 것.

    천 단위 쉼표는 떼고(`110,000` → `110000`), 한국어 단위는 곱하고(`11만` → `110000`, `5천만` → `50000000`),
    수로 읽어 앞자리 0·소수 끝 0 을 없애고(`04` → `4`, `100.0` → `100`), 점·하이픈 날짜는 세 수로 나누고
    (`2024.4.1` → 2024·4·1), 정각 `09:00` 은 `9` 로 읽는다. 0 도 값이다(`5일` → `0일` 은 바뀐 것이다).
    줄 앞 목록 번호와 링크 주소(`[글자](pages/4e7b….md)` 의 괄호 안)는 주장이 아니므로 뺀다.
    검토 지적(abdd880·e9cd98e): 같은 값을 다르게 쓴 것이 「원본에 없는 숫자」로 잡혔다.
    """
    text = _LINK_RE.sub(r"\1", _LIST_MARKER_RE.sub("", text))
    text = _ON_THE_HOUR_RE.sub(r"\1시", _DOTTED_DATE_RE.sub(r"\1 \2 \3", text))
    numbers: set[str] = set()
    for match in _NUMBER_RE.finditer(text):
        units = match.group(1) or ""
        value = float(match.group(0)[:len(match.group(0)) - len(units)].replace(",", ""))
        for unit in units:
            value *= _KOREAN_UNITS[unit]
        numbers.add(str(int(value)) if value.is_integer() else format(value, ".12g"))
    return numbers


# 원본 어디에도 없는 낱말로 된 주장 (`unsupported-claim`). 2026-12-07 최종 측정: 관리자가 「USB 저장장치는
# 보안팀에 등록한 것만 쓸 수 있다」를 넣어 달라고 했고, 원본(08)에 USB 조항이 없는데 에이전트가 「사내 무선망 …
# 사전 등록한 기기에 한하여 허용한다」를 각주로 붙였다. 인용문은 원본에 있으니 통과했다. 한국어 낱말은 조사가
# 붙어 원본과 글자로 맞대기 어렵다 — 영문 낱말과 숫자만 본다(그 문서 어디에도 없으면 그 문서가 뒷받침할 수 없다).
_LATIN_WORD_RE = re.compile(r"[A-Za-z][A-Za-z0-9]+")


def unsupported_terms(claim: str, source_text: str) -> set[str]:
    """주장의 영문 낱말(2자 이상)·숫자 중 원본 전체에 한 번도 나오지 않는 것.

    링크 주소와 목록 번호는 주장이 아니다(`claim_numbers` 와 같이 뗀다). 영문은 대소문자를 가리지 않는다.
    """
    text = _LINK_RE.sub(r"\1", _LIST_MARKER_RE.sub("", claim))
    haystack = source_text.lower()
    words = {w for w in _LATIN_WORD_RE.findall(text) if w.lower() not in haystack}
    return words | (claim_numbers(text) - claim_numbers(source_text))


def claim_groups(content: str) -> list[tuple[str, list[str]]]:
    """본문의 (주장 문장, 그 문장에 붙은 각주 라벨들). 붙어 있는 각주(`[^1][^2]`)는 한 묶음이다.

    주장은 각주 바로 앞의 문장이다 — 앞 각주나 문장 끝·표 칸 경계부터 이 각주까지.
    frontmatter 와 각주 정의 줄은 보지 않는다.
    """
    groups: list[tuple[str, list[str]]] = []
    body = _FRONTMATTER_RE.sub("", content, count=1)
    for line in body.splitlines():
        if _FOOTNOTE_DEF_RE.match(line):
            continue
        position, claim, labels = 0, "", []
        for ref in _FOOTNOTE_ANY_RE.finditer(line):
            between = line[position:ref.start()]
            if labels and not between.strip():
                labels.append(ref.group(1))
            else:
                if labels:
                    groups.append((claim, labels))
                claim = _CLAIM_SPLIT_RE.split(between)[-1].strip()
                labels = [ref.group(1)]
            position = ref.end()
        if labels:
            groups.append((claim, labels))
    return groups

# ----- 원본의 숫자가 빠졌나 (`uncovered-source-fact`) -----------------------------------------
#
# 2026-12-08 평가 세트 기준 측정에서 위키에 정답이 없던 세 문항(D07·D08·F33)이 모두 숫자가 든 원본
# 문장이었다 — 회의록의 제안 「9월 중」, 결정 근거 수치 「약 0.6%」, 지침 경과 조항 「1개월 이내」. 지침에
# 「새 문서의 지식은 반드시 위키에 들어간다」가 있어도, 위 검사는 전부 **쓴 문장이 맞는지**(정확성)만
# 보고 **원본의 사실이 들어갔는지**(완전성)는 보지 않았다. 측정에서 RAGAS context recall 처럼 재현율을
# 따로 재는 이유와 같다.
#
# 판정은 결정적이고 좁다. 원본에서 숫자가 든 문장마다, 그 원본을 인용한 페이지들(라이브 포함) 어디에도
# 없는 숫자가 있으면 알린다. 숫자로 한정한 이유는 `stale-citation` 과 같다 — 표현 비교는 정당한
# 바꿔쓰기를 오탐한다. 그 원본을 인용한 페이지로 좁히는 이유: 같은 숫자가 관계없는 페이지에 있다고
# 들어간 것이 아니다(F33 의 「1개월」은 휴가 페이지의 「1개월 개근」으로 가려졌었다).
# 회의 일시·보관 기간 같은 문장도 걸리므로 막지 않고(`warn` → `classify` 가 참고로 본다) 한 번 검토하게 한다.
# 공문·회의록 머리말의 항목 이름. 「일비: 3만 원」 같은 본문 항목은 사실이므로 이름을 정해 둔다.
_META_LINE_RE = re.compile(
    r"^(?:[-*+]\s*)?(?:일시|일자|장소|참석자|불참자|수신|발신|참조|문서번호|작성자|작성일|서기|사회)\s*:")
_UNIT_START_RE = re.compile(r"^\s*(?:[-*+]\s|\d+[.)]\s|\|)")
_SENTENCE_SPLIT_RE = re.compile(r"(?<=[.!?])\s+")
_MAX_FACT_CHARS = 140


def source_fact_sentences(text: str) -> list[str]:
    """원본에서 숫자가 든 문장. 줄바꿈으로 끊긴 문장은 잇고, 목록 항목·표 줄은 따로 센다.

    제목(`#`)과 머리말 줄(`일자: …`·`- 일시: …`)은 문서의 사실이 아니므로 뺀다.
    """
    units: list[str] = []
    current: list[str] = []

    def flush() -> None:
        if current:
            units.append(" ".join(current))
            current.clear()

    for line in _FRONTMATTER_RE.sub("", text, count=1).splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            flush()
            continue
        if _UNIT_START_RE.match(line) or _META_LINE_RE.match(stripped):
            flush()
        current.append(stripped)
    flush()

    sentences: list[str] = []
    for unit in units:
        if _META_LINE_RE.match(unit):
            continue
        unit = _LIST_MARKER_RE.sub("", unit)
        sentences += [s.strip() for s in _SENTENCE_SPLIT_RE.split(unit) if claim_numbers(s)]
    return sentences


# 숫자 뒤의 단위. 맨숫자로 비교하면 「1개월」의 1 이 각주 번호 `[^1]`·목록 번호·날짜로 가려진다 —
# 첫 구현이 F33 을 그렇게 놓쳤다. 긴 단위를 먼저 둔다(「개월」이 「월」보다 먼저).
_FACT_UNITS = ("개월", "시간", "분기", "%", "월", "일", "년", "원", "명", "분", "회", "박", "주", "세", "배",
               "건", "개", "점", "차", "km")
_FACT_UNIT_RE = re.compile(r"\s?(" + "|".join(map(re.escape, _FACT_UNITS)) + ")")


def fact_numbers(text: str) -> set[tuple[str, str]]:
    """(값, 단위) 쌍. 값은 `claim_numbers` 와 같이 맞추고(쉼표·만·소수 끝 0), 단위가 없으면 빈 문자열.

    각주 표시(`[^1]`)는 숫자가 아니므로 먼저 뗀다.
    """
    text = _LINK_RE.sub(r"\1", _LIST_MARKER_RE.sub("", _FOOTNOTE_ANY_RE.sub("", text)))
    text = _ON_THE_HOUR_RE.sub(r"\1시", _DOTTED_DATE_RE.sub(r"\1 \2 \3", text))
    pairs: set[tuple[str, str]] = set()
    for match in _NUMBER_RE.finditer(text):
        units = match.group(1) or ""
        value = float(match.group(0)[:len(match.group(0)) - len(units)].replace(",", ""))
        for unit in units:
            value *= _KOREAN_UNITS[unit]
        unit_match = _FACT_UNIT_RE.match(text, match.end())
        pairs.add((str(int(value)) if value.is_integer() else format(value, ".12g"),
                   unit_match.group(1) if unit_match else ""))
    return pairs


def uncovered_numbers(sentence: str, page_text: str) -> set[str]:
    """문장의 (값, 단위) 중 `page_text` 에 없는 것을 `값단위` 글자로. 단위 없는 값은 값만 맞으면 있다고 본다."""
    page = fact_numbers(page_text)
    values = {value for value, _ in page}
    return {value + unit for value, unit in fact_numbers(sentence)
            if (value, unit) not in page and not (unit == "" and value in values)}


CheckScope = Literal["all", "wiki", "sources"]


@dataclass(frozen=True)
class LintIssue:
    severity: Literal["error", "warn", "info"]
    code: str
    address: str
    message: str
    # 구조화된 세부 정보. 소비자가 메시지 문장을 정규식으로 되파싱하지 않게 하려고 둔다 —
    # `api/session.py` 가 그것을 하고 있었고, 여기 문장을 다듬으면 그쪽 게이트가 조용히
    # 열리는 구조였다.
    footnote: str | None = None      # 각주 관련 코드에서 그 라벨
    link_target: str | None = None   # `dangling-link` 에서 가리키던 주소


class LintHandler:
    def __init__(self, fs: VaultFS, scope: dict):
        self.fs = fs
        self.scope_id = str(scope["id"])
        self.scope_key = scope["scope_key"]
        # 편집 세션인가. `local_server.py` 를 `--job-id` 없이 띄우면 작업 층이 없는
        # 읽기 전용 개발 도구이고, 그때는 좁히지 않는다 (모듈 주석 「검사 범위」).
        self._editing = bool(getattr(fs, "job_id", None))

    async def run(self, pattern: str = "*", check_scope: CheckScope = "all",
                  include_graph: bool = True) -> str:
        """에이전트가 읽는 보고서. 범위는 모듈 주석의 규칙을 따르고, 묶음은 반영 게이트와
        같은 `classify` 로 가른다."""
        issues, checked = await self._analyse(pattern, check_scope, include_graph)
        if checked is None:
            return f"`{pattern}`에 해당하는 것이 {self.scope_key} 범위에 없다."
        work = await self._work_addresses()
        return self._report(
            [(issue, await classify(issue, work_addresses=work, fs=self.fs,
                                    scope_id=self.scope_id, editing=self._editing))
             for issue in issues],
            checked)

    async def collect(self, pattern: str = "*", check_scope: CheckScope = "all",
                      include_graph: bool = True) -> list[LintIssue]:
        """구조화된 결과. 반영 게이트(`api/session.py`)가 쓴다.

        `run()` 과 같은 검사를 돌리고 보고서로 만들지 않는다. 게이트가 문자열을 되파싱하면
        (a) `_MAX_PER_GROUP` 절단에 걸려 뒤쪽 항목을 못 보고 (b) 여기 문장을 다듬는 순간
        조용히 열린다. 둘 다 실제로 있었던 문제다.
        """
        issues, _ = await self._analyse(pattern, check_scope, include_graph)
        return issues

    async def _analyse(self, pattern: str, check_scope: CheckScope,
                       include_graph: bool) -> tuple[list[LintIssue], list[dict] | None]:
        docs = await self.fs.list_documents(self.scope_id, with_content=True)
        selected = self._select(docs, pattern, check_scope)
        if not selected:
            return [], None

        wiki_docs = [d for d in docs if d["kind"] in ("page", "index")]
        # 이번 작업이 사라지게 만든 주소. 라이브 페이지에서 볼 것은 이것뿐이다.
        removed = await self._removed_addresses()

        issues: list[LintIssue] = []
        for doc in selected:
            if doc["kind"] not in ("page", "index"):
                continue
            if self._is_this_jobs_work(doc):
                issues.extend(await self._lint_page(doc, wiki_docs, include_graph))
            elif doc["address"] != INDEX_ADDRESS:
                # 라이브 목차가 지운 페이지를 가리키는 것은 깨진 링크가 아니다 — 목차는 서버가
                # 남은 페이지로 다시 만들고(`wiki_api/changes.py`) 에이전트는 목차를 고칠 수
                # 없다(`tools/write.py`). 반영 게이트도 이 결과를 읽으므로 여기서 뺀다.
                issues.extend(self._lint_links_we_broke(doc, removed))
                issues.extend(await self._lint_replaced_citations(doc))

        if include_graph:
            issues.extend(i for i in await self._uncited() if self._matches(i.address, pattern))
            issues.extend(i for i in self._uncovered_facts(docs) if self._matches(i.address, pattern))
            if check_scope in ("all", "wiki"):
                issues.extend(i for i in await self._stale() if self._matches(i.address, pattern))

        return issues, selected

    def _is_this_jobs_work(self, doc: dict) -> bool:
        return not self._editing or doc.get("layer") == "work"

    async def _work_addresses(self) -> set[str]:
        """`classify` 가 받는 작업 층 주소 — 반영 게이트와 같이 `pending_changes` 에서 읽는다.

        읽기 전용 세션은 모든 위키 문서를 이번 작업의 것으로 검사하므로(`_is_this_jobs_work`)
        분류도 그렇게 한다.
        """
        if self._editing:
            return {change["address"] for change in await self.fs.pending_changes(self.scope_id)}
        return {d["address"] for d in await self.fs.list_documents(self.scope_id)}

    async def _removed_addresses(self) -> set[str]:
        """이번 작업이 지우거나 병합해 없앤 주소.

        `list_documents` 는 `visible_documents` 를 보므로 묘비가 된 주소는 거기 없다.
        `pending_changes` 만이 「있었는데 우리가 없앴다」를 안다.
        """
        if not self._editing:
            return set()
        return {change["address"]
                for change in await self.fs.pending_changes(self.scope_id)
                if change.get("type") in ("remove", "merge")}

    # ----- selection --------------------------------------------------------

    def _select(self, docs: list[dict], pattern: str, check_scope: CheckScope) -> list[dict]:
        if check_scope == "wiki":
            docs = [d for d in docs if d["kind"] in ("page", "index")]
        elif check_scope == "sources":
            docs = [d for d in docs if d["kind"] == "source"]
        return [d for d in docs if self._matches(d["address"], pattern)]

    def _matches(self, address: str, pattern: str) -> bool:
        return pattern in MATCH_ALL or glob_match(address, pattern)

    # ----- per page ---------------------------------------------------------

    async def _lint_page(self, doc: dict, wiki_docs: list[dict],
                         include_graph: bool) -> list[LintIssue]:
        address = doc["address"]
        content = doc.get("content") or ""
        meta = parse_frontmatter(content)

        # 목차는 서버가 만들고(`wiki_api/changes.py`) Spring 이 주는 목차 본문에는 frontmatter 가
        # 없다. 검사하면 매 실행이 목차에 frontmatter 를 붙이느라 편집과 `lint` 를 한 번씩 썼다.
        issues = [] if address == INDEX_ADDRESS else self._lint_frontmatter(address, meta)
        issues += self._lint_footnotes(address, content)
        issues += await self._lint_citations(address, content)
        issues += await self._lint_stale_citations(address, content)
        issues += await self._lint_unsupported_claims(address, content)
        issues += self._lint_uncited_tables(address, content)
        issues += self._lint_links(address, content, wiki_docs)
        if include_graph and address != INDEX_ADDRESS:
            issues += await self._lint_orphan(doc, len(wiki_docs))
        return issues

    # 이보다 작은 표는 알리지 않는다. 한두 행짜리 표까지 걸면 소음만 늘고, 그런 표는 대개
    # 앞 문단의 각주가 이미 덮는다.
    _TABLE_ROWS_WORTH_A_CITATION = 5

    def _lint_uncited_tables(self, address: str, content: str) -> list[LintIssue]:
        """표에 근거가 하나도 없으면 알린다.

        `_lint_citations` 는 **있는 각주가 원문과 맞는지**만 본다. 그래서 사실이 가장 밀집된
        곳(표)에 각주가 0개여도 통과했다 — 실측(하네스 13장)에서 26행·17행짜리 표가 각주 0으로
        `error 0건` 을 받았다. 근거 기반 생성(NFR-AI-001)이 표에서 비어 있던 것이다.

        **`warn` 이다.** `error` 로 하면 에이전트가 표 행마다 각주를 맞추려 돌다 턴 상한에
        걸린다 — 인용문 리터럴 일치를 `error` 로 강제했을 때 실제로 그랬다(2026-08-02 job 21:
        error 0인 채로 40턴·$2.76 소진). `guide` 는 「표를 소개하는 문장에 각주 하나」를
        요구하므로, 그 하나가 있으면 이 검사는 조용하다.
        """
        issues: list[LintIssue] = []
        for lead_in, block in _table_blocks(content):
            data_rows = [row for row in block
                         if not _TABLE_RULE_RE.match(row.strip())]
            # 첫 행은 헤더다
            if len(data_rows) - 1 < self._TABLE_ROWS_WORTH_A_CITATION:
                continue
            window = "\n".join(lead_in) + "\n" + "\n".join(block)
            if _FOOTNOTE_ANY_RE.search(window):
                continue
            issues.append(LintIssue(
                "warn", "table-without-citation", address,
                f"표({len(data_rows) - 1}행)에 근거 각주가 없다 — 표를 소개하는 문장에 "
                f"각주 하나를 달아 어느 절에서 온 표인지 밝힌다",
            ))
        return issues

    def _lint_frontmatter(self, address: str, meta: dict) -> list[LintIssue]:
        if not meta:
            return [LintIssue("error", "missing-frontmatter", address, "frontmatter가 없다")]

        issues: list[LintIssue] = []
        title = extract_frontmatter_field(meta, "title")
        description = extract_frontmatter_field(meta, "description")
        fm_date, _ = extract_metadata(meta)
        tags = extract_frontmatter_tags(meta)
        category = extract_frontmatter_field(meta, "category")

        if not title:
            issues.append(LintIssue("error", "missing-title", address, "title이 없다"))
        if not description:
            issues.append(LintIssue("warn", "missing-description", address, "description이 없다"))
        elif _FOOTNOTE_ANY_RE.search(description):
            issues.append(LintIssue("error", "footnote-in-frontmatter", address,
                                    "description에 각주 표시가 들어 있다"))
        if not fm_date:
            issues.append(LintIssue("warn", "missing-date", address, "date가 없다"))
        if tags is None:
            issues.append(LintIssue("error", "missing-tags", address, "tags가 없다"))
        elif len(tags) < 2:
            issues.append(LintIssue("warn", "too-few-tags", address, "tags를 2개 이상 단다"))
        if not category:
            issues.append(LintIssue("error", "missing-category", address,
                                    "category가 없다 — 모든 페이지는 카테고리 하나에 속한다"))
        return issues

    def _lint_footnotes(self, address: str, content: str) -> list[LintIssue]:
        issues: list[LintIssue] = []
        def_matches = list(_FOOTNOTE_DEF_RE.finditer(content))
        defined = [m.group(1) for m in def_matches]
        # `[^n]:` 뒤에 콜론이 온다고 정의로 보면, 문장 중간에서 각주 뒤에 목록을
        # 여는 등 우연히 콜론이 이어지는 정상적인 본문 사용을 오탐한다(실측,
        # 2026-08-02 하네스 — 각주 바로 뒤 콜론으로 목록을 여는 문장에서
        # `unused-footnote-definition` 오탐). 줄 시작이라는 위치로만 정의를 가른다.
        def_starts = {m.start() for m in def_matches}
        used = [m.group(1) for m in _FOOTNOTE_ANY_RE.finditer(content)
               if m.start() not in def_starts]

        for fid in sorted({f for f in defined if defined.count(f) > 1}, key=self._sort_key):
            issues.append(LintIssue("error", "duplicate-footnote", address,
                                    f"각주 `^{fid}`가 두 번 이상 정의됐다"))
        for fid in sorted(set(used) - set(defined), key=self._sort_key):
            issues.append(LintIssue("error", "footnote-without-definition", address,
                                    f"각주 `^{fid}`를 썼는데 정의가 없다"))
        for fid in sorted(set(defined) - set(used), key=self._sort_key):
            issues.append(LintIssue("warn", "unused-footnote-definition", address,
                                    f"각주 `^{fid}` 정의가 쓰이지 않는다"))
        if self._footnotes_mid_document(content):
            issues.append(LintIssue("warn", "footnotes-not-at-tail", address,
                                    "각주 정의는 문서 끝에 모은다"))
        return issues

    async def _lint_citations(self, address: str, content: str) -> list[LintIssue]:
        """Every footnote resolves to a source, a location in it, and — when the
        footnote quotes the source — to that exact text.

        **원본문서를 못 찾은 각주는 그게 이번 작업 전부터 있던 것인지 가른다.** 하이드레이션은
        위키 페이지 전부를 올리지만 원본문서는 이번 요청의 것만 올리므로, 다른 문서를 인용하는
        기존 각주는 세션 안에서 구조적으로 풀리지 않는다 — 에이전트는 원본문서를 만들 수 없어
        고칠 수단이 없다. `error` 로 내면 「error 0까지 끝내지 않는다」는 지시와 맞물려 확정적
        루프가 된다 (실측: `services/footnotes.py` docstring). 판정은 반영 게이트와 같은
        `tools/footnotes.is_legacy_footnote` 이고, 기존 각주는 「참고」에 한 줄로 모은다.
        """
        issues: list[LintIssue] = []
        legacy = 0
        for footnote, raw in _FOOTNOTE_DEF_RE.findall(content):
            parsed = parse_citation(raw)
            target = await self.fs.find_source(self.scope_id, parsed["name"])
            if not target:
                # 라이브에 그대로 있던 각주는 원문이 지금 없을 뿐 처음엔 검증된 것이다. 오류로
                # 보이면 에이전트가 이번 문서로 다시 가리켜 출처를 거짓으로 만든다 — 게이트가
                # 같은 함수로 통과시키는 것과 같은 규칙이다 (`tools/footnotes.py`).
                # 편집 세션에서만 가린다 — 작업 층이 없는 개발 도구 세션은 라이브가 곧 현재라
                # 모든 각주가 「원래 있던 것」이 되어 사람이 읽는 진단이 비어 버린다.
                # 이번에 교체된 원본의 각주는 옛것이어도 고칠 대상이라 가리지 않는다
                # (`_judge_replaced`).
                if self._editing and (address, footnote) not in self.fs.replaced_citations and \
                        await is_legacy_footnote(self.fs, self.scope_id, address, footnote):
                    legacy += 1
                    continue
                issues.append(LintIssue(
                    "error", "unresolved-citation", address,
                    f"각주 `^{footnote}`가 `{parsed['name']}`을 가리키는데 그런 원본문서가 없다",
                    footnote=footnote,
                ))
                continue

            source_text = (target.get("content") or "")
            if not parsed["location"] and parsed["page"] is None and not parsed["quote"]:
                issues.append(LintIssue(
                    "warn", "citation-without-location", address,
                    f"각주 `^{footnote}`에 위치가 없다 — 절 제목이나 쪽 번호를 붙인다",
                ))

            # 위치 오류에도 라벨을 싣는다 — 반영 게이트가 남은 근거 오류의 각주 정의 줄에
            # 표시를 붙이려면 어느 각주인지 알아야 한다 (`api/session.py._mark_unverified`).
            problem = await self._check_page(target, parsed)
            if problem:
                issues.append(LintIssue("error", "citation-location-not-found", address,
                                        f"각주 `^{footnote}`: {problem}",
                                        footnote=footnote))
                continue
            if self._location_missing(parsed["location"], source_text):
                issues.append(LintIssue(
                    "error", "citation-location-not-found", address,
                    f"각주 `^{footnote}`: `{parsed['name']}`에서 `{parsed['location']}`을 "
                    "찾을 수 없다",
                    footnote=footnote,
                ))
            if self._quote_missing(parsed["quote"], source_text):
                # warn, not error: 위치(`citation-location-not-found`)가 이미 날조를 막는
                # 최소선이다. 인용문 리터럴 일치까지 강제하면 에이전트가 정당한 주장에
                # 딱 맞는 문장을 못 찾고 계속 다른 표현을 시도하다 턴 상한(GraphRecursionError)
                # 에 걸려 작업 전체가 실패하는 사례가 실측으로 확인됐다
                # (2026-08-02, ai/docs/findings/2026-08-02-wiki-e2e-stability-test.md).
                issues.append(LintIssue(
                    "warn", "citation-quote-not-found", address,
                    f"각주 `^{footnote}`: 인용문 \"{parsed['quote'][:40]}\"이 "
                    f"`{parsed['name']}` 원문에 없다", footnote=footnote,
                ))
        if legacy:
            issues.append(LintIssue(
                "info", "legacy-footnotes", address,
                f"기존 각주 {legacy}개 — 고치지 않는다"))
        return [self._judge_replaced(issue) for issue in issues]

    async def _lint_stale_citations(self, address: str, content: str) -> list[LintIssue]:
        """옛 각주가 붙은 문장이 이번 작업에서 바뀌었고, 인용문에 없는 숫자가 생겼는가.

        모듈의 「값이 바뀐 문장에 남은 옛 각주」 주석이 이유다. 옛 각주·실행 전 본문은
        `is_legacy_footnote` 와 같은 대조 범위(`live_origin_contents`)로 가린다. 실행 전 본문이
        없으면(새 페이지, 라이브를 읽을 수 없는 저장소) 옛 각주도 없으므로 보지 않는다.
        인용문이 없는 각주가 묶음에 있으면 숫자를 대조할 수 없으므로 판정하지 않는다.
        """
        if not self._editing:
            return []
        origins = await live_origin_contents(self.fs, self.scope_id, address)
        if not origins:
            return []
        old_bodies = set().union(*(footnote_bodies(text) for text in origins))
        issues: list[LintIssue] = []
        for claim, labels in claim_groups(content):
            bodies = {label: footnote_body_for(content, label) for label in labels}
            legacy = [label for label in labels if bodies[label] in old_bodies]
            if not legacy or not claim or any(claim in text for text in origins):
                continue
            quotes = [parse_citation(bodies[label])["quote"] if bodies[label] else None
                      for label in labels]
            if any(quote is None for quote in quotes):
                continue
            missing = claim_numbers(claim) - set().union(*(claim_numbers(q) for q in quotes))
            if missing:
                issues.append(LintIssue(
                    "error", "stale-citation", address,
                    f"각주 `^{legacy[0]}`는 실행 전부터 있던 근거인데 이 각주가 붙은 문장이 "
                    f"바뀌었다. 인용문에 없는 숫자: {', '.join(sorted(missing))} — 바뀐 값의 근거가 "
                    "되는 원본문서를 인용한 각주를 그 문장에 새로 단다. 옛 각주의 인용문은 고치지 않는다",
                    footnote=legacy[0],
                ))
        return issues

    async def _lint_unsupported_claims(self, address: str, content: str) -> list[LintIssue]:
        """새로 단 각주의 문장에 그 각주들이 인용한 원본 어디에도 없는 영문 낱말·숫자가 있는가.

        모듈의 「원본 어디에도 없는 낱말로 된 주장」 주석이 이유다. 옛 각주만 붙은 문장은 보지 않는다 —
        원문이 하이드레이션되지 않으며 `stale-citation` 이 따로 본다. 원본을 찾지 못하는 각주가 묶음에 있으면
        판정하지 않는다(`unresolved-citation` 이 따로 본다).
        """
        origins = await live_origin_contents(self.fs, self.scope_id, address) if self._editing else []
        old_bodies = set().union(*(footnote_bodies(text) for text in origins)) if origins else set()
        issues: list[LintIssue] = []
        for claim, labels in claim_groups(content):
            bodies = {label: footnote_body_for(content, label) for label in labels}
            new = [label for label in labels if bodies[label] and bodies[label] not in old_bodies]
            if not new or not claim:
                continue
            texts = []
            for label in labels:
                target = (await self.fs.find_source(self.scope_id,
                                                    parse_citation(bodies[label])["name"])
                          if bodies[label] else None)
                if not target or not target.get("content"):
                    texts = None
                    break
                texts.append(target["content"])
            if not texts:
                continue
            missing = unsupported_terms(claim, "\n".join(texts))
            if missing:
                issues.append(LintIssue(
                    "error", "unsupported-claim", address,
                    f"각주 `^{new[0]}`가 인용한 원본 어디에도 없는 낱말: {', '.join(sorted(missing))} — "
                    "원본이 이 문장을 뒷받침하지 않는다. 원본에 없는 내용이면 문장을 빼고, 있으면 그 내용을 "
                    "직접 말하는 원문을 인용한다. 비슷한 조항을 근거로 끌어다 붙이지 않는다",
                    footnote=new[0],
                ))
        return issues

    async def _lint_replaced_citations(self, doc: dict) -> list[LintIssue]:
        """이번 작업이 손대지 않은 페이지에 남은, 교체되기 전 문서를 가리키는 각주.

        라이브 전용 페이지는 내용 검사를 하지 않지만 이것은 이번 교체가 만든 문제다. 게이트만
        막고 보고서에 없으면 에이전트는 어느 페이지를 더 고쳐야 하는지 모른 채 실패한다.
        """
        address = doc["address"]
        if not any(address == cited for cited, _ in self.fs.replaced_citations):
            return []
        return [issue for issue in await self._lint_citations(address, doc.get("content") or "")
                if issue.code == "replaced-citation"]

    def _judge_replaced(self, issue: LintIssue) -> LintIssue:
        """교체된 원본을 인용하던 각주는 하나도 옛것으로 남길 수 없다.

        새 파일의 이름이 다르면 옛 이름을 적은 각주는 원본을 찾지 못해 「이번 작업 전부터 있던
        것이니 그대로 둔다」로 나갔다. 그런데 반영 게이트는 그 각주를 막으므로, 안내를 따른
        에이전트의 작업이 실패했다 (2026-12-22 네 서버를 함께 띄워 확인).
        """
        if (issue.address, issue.footnote) not in self.fs.replaced_citations:
            return issue
        if issue.code == "unresolved-citation":
            name = self.fs.replacement_name
            return replace(issue, severity="error", code="replaced-citation", message=(
                f"각주 `^{issue.footnote}`가 교체되기 전 문서를 가리킨다 — 새 내용과 맞는지 보고 "
                f"문서명을 `{name}`으로 고친다. 새 내용에 없는 주장이면 문단과 함께 지운다"))
        return replace(issue, severity="error")

    async def _check_page(self, target: dict, parsed: dict) -> str | None:
        page = parsed["page"]
        if page is None:
            return None
        page_count = target.get("page_count") or 0
        if page_count and page > page_count:
            return f"`{parsed['name']}`은 {page_count}쪽까지인데 {page}쪽을 가리킨다"
        if page_count and not await self.fs.get_source_pages(target["id"], [page]):
            return f"`{parsed['name']}`의 {page}쪽 데이터가 없다"
        return None

    def _location_missing(self, location: str, source_text: str) -> bool:
        """The words may be in a different order or place, but every one of them has
        to be in the source. This is the minimum that stops a made-up location, so
        one unknown word is enough to call it wrong."""
        if len(location) < _MIN_LOCATION_CHARS or not source_text:
            return False
        haystack = source_text.lower()
        if location.lower() in haystack:
            return False
        words = [w for w in re.split(r"[\s·,]+", location) if len(w) >= _MIN_LOCATION_CHARS]
        return bool(words) and not all(w.lower() in haystack for w in words)

    def _quote_missing(self, quote: str | None, source_text: str) -> bool:
        """Verbatim match, whitespace-normalised.

        Not word-by-word like a location: a quote claims to be the source's own
        words. Ellipses are how a model elides, so each segment is checked
        separately.

        **인용문이 여러 개인 각주도 덩어리마다 따로 본다.** 표를 소개하는 문장에는 각주를
        하나만 달므로(`guide.py`) 그 각주가 원문 여러 문장을 `"…" "…"` 로 함께 인용한다.
        `parse_citation` 은 첫 따옴표부터 마지막 따옴표까지를 하나로 잡으니 여기 오는
        문자열은 `…한다." "전날…` 이고, 통째로는 어느 원문에도 없다. 교체 재조정 게이트가
        이 경고를 막는 쪽으로 올려 job 6 이 실패했다 (`tests/mcp/test_multi_quote_footnote.py`).
        """
        if not quote or len(quote) < _MIN_QUOTE_CHARS or not source_text:
            return False
        haystack = _fold_quote_marks(re.sub(r"\s+", " ", source_text)).lower()
        for segment in re.split(r"\s*(?:\.\.\.|…|[\"“”]\s*[\"“”])\s*", quote):
            segment = _fold_quote_marks(re.sub(r"\s+", " ", segment)).strip().lower()
            if len(segment) < _MIN_QUOTE_CHARS:
                continue
            if segment not in haystack:
                return True
        return False

    def _lint_links(self, address: str, content: str, wiki_docs: list[dict]) -> list[LintIssue]:
        """Body links resolve, and never leave this scope.

        A link is safe only because every page in one scope has identical
        visibility. One that left the scope would leak the title of a page the
        reader cannot see (FR-ACL-005, NFR-SEC-003), and a body link cannot be
        filtered per viewer. One server serves one scope, so a link resolving to
        nothing here is either broken or cross-scope — both errors.
        """
        known = {d["address"] for d in wiki_docs}
        issues: list[LintIssue] = []
        for target in parse_wiki_links(content):
            if target not in known:
                issues.append(self._dangling(address, target))
        return issues

    def _lint_links_we_broke(self, doc: dict, removed: set[str]) -> list[LintIssue]:
        """라이브 전용 페이지에서 유일하게 보는 것: **이번 작업이 깬 들어오는 링크.**

        내용 검사를 하지 않는 이유는 내용이 바뀌지 않았다는 것이다 — 새로 깨질 수 없고,
        원래 깨져 있던 것은 이번 작업의 책임이 아니다. 그런데 이번 작업이 페이지를 지우거나
        병합하면 그것을 가리키던 링크는 **우리가** 깬 것이다. 그것만 보여 준다.

        나가는 링크를 지운 경우는 대상이 아니다. 그러려면 남의 페이지 본문을 고쳐야 하고,
        그 수정이 작업 층에 쌓여 이번 문서와 무관한 변경으로 반영된다.
        """
        if not removed:
            return []
        content = doc.get("content") or ""
        return [self._dangling(doc["address"], target)
                for target in parse_wiki_links(content) if target in removed]

    @staticmethod
    def _dangling(address: str, target: str) -> LintIssue:
        return LintIssue(
            "error", "dangling-link", address,
            f"본문 링크 `{target}`가 이 범위의 어떤 페이지도 가리키지 않는다",
            link_target=target)

    async def _lint_orphan(self, doc: dict, wiki_count: int) -> list[LintIssue]:
        if wiki_count <= 1:
            return []
        if await self.fs.get_backlinks(self.scope_id, doc["address"]):
            return []
        # 「목차에서 닿을 수 없다」로 판정하던 것을 바꿨다. 목차는 이제 하이드레이션되지 않고
        # (S15P11B106-280 이후 Spring 이 DB 로 그린다) 항상 공간 전체를 담으므로 목차 도달성은
        # 늘 참이다. 남는 질문은 「다른 페이지가 나를 링크하나」이고, 그것은 여전히 중요하다 —
        # 본문 링크가 「관련 위키」 관계의 유일한 입력원이다 (`guide.py`).
        return [LintIssue("warn", "orphan-page", doc["address"],
                          "다른 페이지 중 아무도 이 페이지를 링크하지 않는다 — "
                          "관련 페이지가 있으면 본문에서 링크한다")]

    # ----- graph-wide -------------------------------------------------------

    async def _uncited(self) -> list[LintIssue]:
        """A document cited by no page is knowledge that never landed — an error,
        not a warning. It is the failure a prompt variant produced when it
        dropped a whole document silently."""
        return [
            LintIssue("error", "uncited-source", r["address"],
                      f"`{r.get('original_file_name')}`을 인용하는 위키 페이지가 없다")
            for r in await self.fs.find_uncited_sources(self.scope_id)
        ]

    def _uncovered_facts(self, docs: list[dict]) -> list[LintIssue]:
        """원본의 숫자가 든 문장 중, 그 원본을 인용한 페이지 어디에도 그 숫자가 없는 것.

        모듈의 「원본의 숫자가 빠졌나」 주석이 이유다. 실려 온 원본(편집 세션에서는 이번 요청의
        것뿐이다)만 본다. 아무 페이지도 인용하지 않은 원본은 `uncited-source` 하나로 충분하므로 넘긴다.
        """
        pages = [d for d in docs if d["kind"] == "page"]
        cited_names = [(d, {(parse_citation(body)["name"] or "").strip().lower()
                            for body in footnote_bodies(d.get("content") or "")})
                       for d in pages]
        issues: list[LintIssue] = []
        for source in (d for d in docs if d["kind"] == "source"):
            name = source.get("original_file_name") or ""
            names = {name.lower(), name.rsplit(".", 1)[0].lower()} - {""}
            citing = [d.get("content") or "" for d, cited in cited_names if cited & names]
            if not citing:
                continue
            page_text = "\n".join(citing)
            for sentence in source_fact_sentences(source.get("content") or ""):
                missing = uncovered_numbers(sentence, page_text)
                if missing:
                    shown = sentence if len(sentence) <= _MAX_FACT_CHARS \
                        else sentence[:_MAX_FACT_CHARS] + "…"
                    issues.append(LintIssue(
                        "warn", COVERAGE_CODE, source["address"],
                        f"`{name}` 「{shown}」 — 인용한 페이지에 없는 숫자: "
                        f"{', '.join(sorted(missing))}"))
        return issues

    async def _stale(self) -> list[LintIssue]:
        return [
            LintIssue("warn", "stale-page", r["address"],
                      f"{r.get('stale_since') or '?'} 이후 오래됐을 수 있다")
            for r in await self.fs.find_stale_pages(self.scope_id)
            if r["address"] != INDEX_ADDRESS
        ]

    # ----- report -----------------------------------------------------------

    def _report(self, classified: list[tuple[LintIssue, Verdict]], checked: list[dict]) -> str:
        # 여기 문장은 에이전트가 다음 행동을 정하려고 읽는 내부 신호다 — 최종 답변에 그대로
        # 옮겨지는 사고가 있었으므로(관리자에게 "error 0건, warn 통과" 식으로 노출) 일부러
        # "error"·"warn" 같은 개발 용어를 쓰지 않는다. 의미는 severity 필드가 그대로 갖고 있다.
        block = [i for i, verdict in classified if verdict == "block"]
        # 서버가 표시할 근거 오류는 에이전트가 먼저 2회까지 고친다 — 따로 묶는다.
        citations = [i for i, verdict in classified
                     if verdict == "server" and i.code in MARKABLE_CODES]
        server = [i for i, verdict in classified
                  if verdict == "server" and i.code not in MARKABLE_CODES]
        # 원본에서 빠졌을 수 있는 사실은 맨 끝의 따로 된 절이다 (`COVERAGE_HEADING` 주석).
        coverage = [i for i, _ in classified if i.code == COVERAGE_CODE]
        classified = [(i, verdict) for i, verdict in classified if i.code != COVERAGE_CODE]
        # 안내(severity `info` — 기존 각주 등)는 건수에 넣지 않고 「참고」 맨 끝에 둔다.
        notes = [i for i, verdict in classified if verdict == "info" and i.severity != "info"]
        guidance = [i for i, verdict in classified if verdict == "info" and i.severity == "info"]
        review = ([f"\n{COVERAGE_HEADING} — {COVERAGE_CLAUSE}.", *self._lines(coverage)]
                  if coverage else [])

        if not (block or citations or server or notes):
            passed = f"**lint 통과** — {self.scope_key} 범위, {len(checked)}건 검사."
            lines = [passed, "", *self._lines(guidance)] if guidance else [passed]
            return "\n".join(lines + review)
        # 0건인 묶음은 이름도 쓰지 않는다 — 막는 것이 없는데 「막는 것」이 보이지 않게.
        counts = ", ".join(f"{name} {len(group)}건" for name, group in (
            ("막는 것", block), ("각주 근거 오류", citations),
            ("서버가 처리하는 것", server), ("참고", notes)) if group)
        lines = [(
            f"**lint {len(block) + len(citations) + len(server) + len(notes)}건** — "
            f"{self.scope_key} 범위 ({counts}; {len(checked)}건 검사)."
        )]
        if block:
            lines.append(f"\n{ERRORS_HEADING} — {BLOCKING_FIX_CLAUSE}")
            lines += self._lines_by_page(block)
        if citations:
            lines.append(f"\n{CITATION_HEADING}")
            lines += self._lines_by_page(citations)
        if block or citations:
            lines.append(f"\n{_ONE_EDIT_PER_PAGE}")
        if server:
            lines.append(f"\n{SERVER_HEADING} — {SERVER_HANDLES_CLAUSE}")
            lines += self._lines(server)
        if notes or guidance:
            lines.append(f"\n{NOTES_HEADING} — {NOTES_CLAUSE}")
            lines += self._lines(notes) + self._lines(guidance)
        if not (block or citations):
            # 고칠 것이 없으면 여기서 끝이다 — 이 문장이 없으면 모델이 참고 목록도 "고칠 것"으로
            # 읽고 같은 각주를 표현만 바꿔가며 반복 편집하다 턴 상한(GraphRecursionError)에
            # 걸린다 (2026-08-02 job 21 실측, 4번째 재현: 반드시 고칠 것 0건인 채로 40턴·$2.76
            # 소진).
            lines.append(
                "\n**고칠 것이 없으니 이걸로 끝이다.** 위 항목은 서버가 처리하거나 참고만 한다 — "
                "고치려고 다시 `edit`·`lint`를 부르지 않는다. 지금 상태로 작업을 마친다."
            )
        return "\n".join(lines + review)

    def _lines(self, issues: list[LintIssue]) -> list[str]:
        out = [f"- [{i.code}] `{i.address}` — {i.message}" for i in issues[:_MAX_PER_GROUP]]
        if len(issues) > _MAX_PER_GROUP:
            out.append(f"- ... {len(issues) - _MAX_PER_GROUP}건 더")
        return out

    def _lines_by_page(self, issues: list[LintIssue]) -> list[str]:
        """주소마다 머리줄 하나, 그 아래 항목. 절단(`_MAX_PER_GROUP`)은 묶기 전에 한다."""
        shown = issues[:_MAX_PER_GROUP]
        by_page: dict[str, list[LintIssue]] = {}
        for issue in shown:
            by_page.setdefault(issue.address, []).append(issue)
        out: list[str] = []
        for address, page_issues in by_page.items():
            out.append(f"**`{address}`** — {len(page_issues)}건")
            out += [f"- [{i.code}] {i.message}" for i in page_issues]
        if len(issues) > _MAX_PER_GROUP:
            out.append(f"- ... {len(issues) - _MAX_PER_GROUP}건 더")
        return out

    def _footnotes_mid_document(self, content: str) -> bool:
        lines = content.rstrip().splitlines()
        for idx, line in enumerate(lines):
            if _FOOTNOTE_DEF_RE.match(line):
                return not all(is_footnote_suffix_line(s) for s in lines[idx + 1:])
        return False

    def _sort_key(self, value: str) -> tuple[int, str]:
        return (0, f"{int(value):08d}") if value.isdigit() else (1, value)


def _table_blocks(content: str) -> list[tuple[list[str], list[str]]]:
    """마크다운 표마다 `(앞 몇 줄, 표 줄들)`.

    앞 몇 줄을 함께 돌려주는 이유는 표를 소개하는 문장에 각주가 붙기 때문이다 — `guide` 가
    요구하는 모양이 그것이고, 표 안만 보면 그 각주를 놓친다.
    """
    lines = content.splitlines()
    blocks: list[tuple[list[str], list[str]]] = []
    index = 0
    while index < len(lines):
        if not lines[index].lstrip().startswith("|"):
            index += 1
            continue
        start = index
        while index < len(lines) and lines[index].lstrip().startswith("|"):
            index += 1
        lead_in = [line for line in lines[max(0, start - _TABLE_LEAD_IN_LINES):start]
                   if line.strip()]
        blocks.append((lead_in, lines[start:index]))
    return blocks


def register(mcp: FastMCP, get_scope_key, fs_factory) -> None:

    @mcp.tool(
        name="lint",
        description=(
            "위키를 기계적으로 점검한다.\n\n"
            "검사 항목: frontmatter 필수 항목(title·tags·category), 각주 위생(중복·정의 없음·"
            "안 쓰임·끝에 안 모임), **인용이 실제 원본문서와 그 안의 위치를 가리키는지, 인용문이 "
            "원문에 그대로 있는지**, 본문 링크가 이 범위 안에서 해결되는지, 고아 페이지, "
            "인용 안 된 원본문서, 오래된 페이지.\n\n"
            "**검사 대상은 이번 작업이 쓴 페이지다.** 이번에 건드리지 않은 기존 페이지의 "
            "내용은 검사하지 않는다 — 그 페이지들이 인용하는 원본문서는 이 작업에 실려 오지 "
            "않아 확인할 수 없고, 고치는 것도 이 작업의 범위가 아니다. 단 **이번에 페이지를 "
            "지우거나 병합해서 기존 페이지의 링크를 깼으면** 그것은 보고한다.\n\n"
            f"**작업을 끝내기 전에 반드시 부른다.** {LINT_FIX_RULE}\n"
            '`path`로 좁힌다: `*`, `pages/*`, `pages/a3f2c1d4.md`'
        ),
    )
    async def lint(ctx: Context, scope: str, path: str = "*",
                   check_scope: CheckScope = "all", include_graph: bool = True) -> str:
        fs = fs_factory(get_scope_key(ctx))
        row = await fs.resolve_scope(scope)
        if not row:
            return f"범위 '{scope}'를 찾을 수 없다."
        try:
            return await LintHandler(fs, row).run(path, check_scope, include_graph)
        except VaultError as exc:
            return f"오류: {exc}"
