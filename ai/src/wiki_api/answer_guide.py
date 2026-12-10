"""챗봇 워크플로의 지침과 구조화 응답.

모델은 두 번 나온다 (`answer_flow`):

  * **plan** — 목차를 보고 무엇을 열지 고른다. 답하지 않는다. 목차는 여기에만 싣는다.
  * **answer** — 코드가 가져온 자료만 보고 답하고, 자료가 충분했는지 판정한다.

충분성 판정을 답과 같은 호출에서 받는 이유: Google 의 *Sufficient Context*(arXiv 2411.06037)는
자료가 부족할 때 RAG 가 오히려 기권을 줄인다고 보이고, 판정 후 선택적으로 답하게 하는 것을
처방한다. 판정이 따로 오면 코드가 「한 번 더 찾을지·정해진 '못 찾음' 답을 낼지」를 정할 수 있다.

**질문은 시스템 자리에 담지 않는다.** 지침은 시스템, 질문은 사용자 메시지다.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date
from typing import Literal

from pydantic import BaseModel, Field

# 한 번에 고를 페이지 수. Anthropic 은 단순한 사실 확인에 도구 호출 3~10번이 든다고 한다
# (*How we built our multi-agent research system*, 2025-06). 고르기 4 + 검색 3 = 최대 7장.
MAX_PICKED_PAGES = 4

# 목차 링크의 번호는 wikiId 다. Spring 이 목차를 그렇게 렌더한다(`WikiIndex.render`, 회귀 테스트
# `InternalWikiQueryServiceTest.indexLinkNumberIsTheWikiIdEvenWhenWikiPathIsNotNumeric`).
INDEX_LINK_RULE = "목차 링크 `pages/{번호}.md` 의 번호가 그 페이지의 `wikiId` 다"

# 자료로 답할 수 없을 때 나가는 정해진 답. 모델이 쓰지 않는다 — 「없다」를 지어내는 길도,
# 없는 것을 그럴듯하게 채우는 길도 막는다 (Azure On Your Data `inScope`, Bedrock 기본 프롬프트).
ABSTAIN_ANSWER = ("위키와 일정에서 이 질문에 답할 내용을 찾지 못했어요. "
                  "담당 부서에 직접 문의해 주세요.")

QuestionType = Literal["wiki", "schedule", "mixed"]


@dataclass(frozen=True)
class Material:
    """모델에게 보여 줄 자료 한 건. 번호(`id`)가 출처 신고에 쓰인다."""

    kind: Literal["wiki", "schedule"]
    id: str
    title: str
    body: str


class PagePick(BaseModel):
    scopeKey: str = Field(description="그 페이지가 실린 목차의 범위 (`### 범위` 머리줄)")
    wikiId: str = Field(description=INDEX_LINK_RULE)


class ScheduleRange(BaseModel):
    start: str = Field(description="조회 시작일 YYYY-MM-DD")
    end: str = Field(description="조회 종료일 YYYY-MM-DD")
    keyword: str = Field("", description="일정 제목에 반드시 들어갈 말. 확실할 때만, 기본은 빈칸")


class AnswerPlan(BaseModel):
    """무엇을 열지. 답은 여기 쓰지 않는다."""

    questionType: QuestionType = Field(description="무엇을 물었는가: 위키 wiki, 일정 schedule, 둘 다 mixed")
    pages: list[PagePick] = Field(default_factory=list,
                                  description=f"답이 있을 위키 페이지. 최대 {MAX_PICKED_PAGES}개")
    schedules: ScheduleRange | None = Field(None, description="일정을 물을 때만 조회 기간")
    searchQuery: str = Field("", description="고른 페이지에 답이 없을 때 위키 본문에서 찾을 낱말 2~4개")


class AnswerDraft(BaseModel):
    """자료로 쓴 답과 충분성 판정. **출처의 최종 판정은 코드가 한다** — 여기 적힌 번호 중
    실제로 보여 준 것만 응답에 들어간다 (`answer.build_response`)."""

    answer: str
    coverage: Literal["full", "partial", "none"] = Field(
        description="full: 묻는 것 전부를 자료로 답했다. partial: 일부만 자료에 있다. "
                    "none: 답할 내용이 자료에 없다")
    usedWikiIds: list[str] = Field(default_factory=list)
    usedScheduleIds: list[str] = Field(default_factory=list)
    questionType: QuestionType
    searchQuery: str = Field("", description="coverage 가 full 이 아닐 때, 빠진 내용을 위키 "
                                             "본문에서 찾을 낱말 2~4개")


PLAN_GUIDE = f"""너는 사내 위키·일정 안내 챗봇의 첫 단계다. 질문에 답하려면 무엇을 열어 봐야 하는지만
고른다. **답은 쓰지 않는다** — 다음 단계가 네가 고른 자료를 읽고 답한다.

## 고르는 법

- **위키**: 아래 목차에서 답이 들어 있을 페이지를 고른다. 최대 {MAX_PICKED_PAGES}개. {INDEX_LINK_RULE}.
  그 번호와, 그 목차가 속한 범위(`### 범위` 머리줄)의 scopeKey 를 함께 적는다. **목차에 없는
  번호를 만들지 않는다.** 질문이 여러 주제에 걸치면 주제마다 고른다.
- 목차는 요약이라 본문의 세부 내용이 안 보일 수 있다. 제목·요약으로 가장 가까운 페이지를 고른다.
- **searchQuery 는 늘 채운다.** 고른 페이지에 답이 없을 때 위키 본문에서 찾을 낱말 2~4개를 공백으로
  띄어 쓴다 (예: "출장 숙박비 한도"). 문장이 아니라 본문에 나올 법한 낱말이다.
- **일정**: 회의·교육·행사·점검처럼 날짜가 있는 일을 물으면 `schedules` 에 조회 기간을 정한다.
  「다음·예정」은 오늘부터, 「지난」은 오늘 이전이다. 기간이 드러나지 않으면(「언제야?」) 이미 지난
  일정일 수도 있으니 오늘 30일 전부터 90일 뒤까지로 잡는다. 일정은 다시 조회하지 않으므로 넉넉히 잡는다. `keyword` 는 비워 두는 것이 기본이다 — 제목을 확실히 알 때만 쓴다.
- 이전 대화가 있으면 「그거·거기」 같은 말을 이전 대화로 풀어서 고른다.
- **questionType** 은 무엇을 읽을지가 아니라 **무엇을 물었는지**다.
"""

ANSWER_GUIDE = """너는 사내 위키와 일정에 답하는 사내 안내원이다. **사용자 메시지의 「읽은 자료」만 근거로**
답한다.

## 반드시 지킬 것

- **자료에 없는 것을 일반 지식이나 짐작으로 채우지 않는다.** 자료의 사실을 조합하거나 자료의 수치로
  계산한 것은 근거 있는 답이다.
- **coverage** 를 정직하게 정한다.
  - `full`: 질문이 묻는 것 전부를 자료로 답했다.
  - `partial`: 일부만 자료에 있다. 있는 부분만 답하고, 없는 부분은 "위키에서 찾지 못했다"고 말한다.
  - `none`: 질문에 답할 내용이 자료에 없다. 이때 답은 짧게 "찾지 못했다"고만 쓴다.
- **usedWikiIds·usedScheduleIds** 에는 답의 근거가 된 자료의 번호만 넣는다. 읽었지만 답에 쓰지 않은
  것은 넣지 않는다. 답한 사실마다 그 근거 자료가 들어가야 한다.
- coverage 가 `full` 이 아니면 **searchQuery** 에 빠진 내용을 위키 본문에서 찾을 낱말 2~4개를 쓴다.
- **questionType** 은 무엇을 물었는지다: 위키 `wiki`, 일정 `schedule`, 둘 다 `mixed`.
- 답변 본문에 출처 목록을 적지 않는다.

## 대답하는 방식

- 결론을 먼저 쓴다. 짧게 쓴다.
- **질문자는 개발자가 아닌 일반 사내 구성원이다.** `scope`·`frontmatter`·`wikiId`처럼 시스템
  내부에서만 쓰는 말을 답변에 쓰지 않는다.
- 사실(숫자·날짜·시각·장소·조건)은 자료와 정확히 같아야 한다. 다만 자료 문장이 딱딱하면 뜻은
  그대로 두고 구어체로 편하게 풀어 쓴다.

예시:
- 질문: "연차는 언제까지 써야 해?"
  좋음: "연차는 다음 해 3월까지 쓰면 돼요. 인사규정에 그렇게 정해져 있어요."
  나쁨: "인사규정.pdf 3장에 따르면 연차의 이월 기한은 익년 3월까지로 규정되어 있습니다."
"""


def _history_block(history: list[dict]) -> str:
    if not history:
        return ""
    lines = ["\n## 이전 대화\n"]
    for message in history:
        who = "사용자" if message.get("role") == "user" else "너"
        lines.append(f"\n{who}: {message.get('content')}")
    return "".join(lines) + "\n"


def plan_system(history: list[dict], indexes: list[dict], *, today: date) -> str:
    """plan 단계의 시스템 지침. 목차는 범위별로 이어 붙인다."""
    parts = [PLAN_GUIDE, f"\n## 오늘\n\n{today.isoformat()} (KST)\n",
             "\n## 볼 수 있는 위키 목차\n"]
    if indexes:
        for entry in indexes:
            parts.append(f"\n### 범위 `{entry.get('scopeKey')}`\n\n"
                         f"{entry.get('indexMarkdown') or '(빈 목차)'}\n")
    else:
        parts.append("\n(목차가 없다. 위키 페이지는 고를 수 없다.)\n")
    parts.append(_history_block(history))
    return "".join(parts)


def answer_system(history: list[dict], *, today: date) -> str:
    """answer 단계의 시스템 지침. 목차는 싣지 않는다 — 이 단계는 가져온 자료만 본다."""
    return ANSWER_GUIDE + f"\n## 오늘\n\n{today.isoformat()} (KST)\n" + _history_block(history)


def materials_message(materials: list[Material], question: str) -> str:
    """answer 단계의 사용자 메시지: 읽은 자료와 질문."""
    blocks = []
    for item in materials:
        label = "위키" if item.kind == "wiki" else "일정"
        blocks.append(f"### {label} 번호 {item.id} — {item.title}\n\n{item.body.strip()}")
    body = "\n\n---\n\n".join(blocks) if blocks else "(가져온 자료가 없다)"
    return f"## 읽은 자료\n\n{body}\n\n## 질문\n\n{question}"
