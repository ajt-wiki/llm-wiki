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

from pydantic import BaseModel, Field, create_model

# 한 번에 고를 페이지 수. Anthropic 은 단순한 사실 확인에 도구 호출 3~10번이 든다고 한다
# (*How we built our multi-agent research system*, 2025-06). 고르기 4 + 검색 3 = 최대 7장.
MAX_PICKED_PAGES = 4

# 모델에게 보여 주는 목차 링크의 번호는 wikiId 다. Spring 목차는 페이지 경로로 링크하므로
# (S15P11B106-280) `answer_tools.resolve_index_links` 가 싣기 전에 `pages/{wikiId}.md` 로 바꾼다.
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


SCOPE_KEY_RULE = "그 페이지가 실린 목차의 범위 (`### 범위` 머리줄)"

# 날짜 형식(빈칸 허용 — 기간 종류를 고르면 날짜는 쓰지 않는다). 스키마에만 싣고 검증하지 않는다 — 형식이
# 맞아도 2월 30일 같은 날은 코드가 거른다(`answer_flow.schedule_range`). `\d` 를 쓰지 않는다: llama.cpp 의
# 문법 변환이 `\d` 를 이해하지 못해 제약 없이 통과시켰다(2026-12-12, 「-30d」가 나왔다). `[0-9]` 는 걸린다.
# 연도는 20xx — 형식만 막았을 때 4B 가 「3006-12-12」를 냈다.
DATE_PATTERN = r"^(20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01]))?$"

# 조회 기간의 종류. **날짜 계산은 코드가 한다**(`answer_flow.schedule_range`) — 2026-12-12 qwen3.5:4b 가
# 토요일에 「다음 주」를 12-19 부터로 잡아 12-18 일정을 놓쳤고, 「이번 달」을 3006년으로 잡았다.
SchedulePeriod = Literal["today", "tomorrow", "this_week", "next_week", "last_week",
                         "this_month", "next_month", "last_month", "upcoming", "around", "custom"]
PERIOD_RULE = ("오늘 today, 내일 tomorrow, 이번 주 this_week, 다음 주 next_week, 지난주 last_week, "
               "이번 달 this_month, 다음 달 next_month, 지난달 last_month, 앞으로·예정 upcoming, "
               "기간이 드러나지 않음(「언제야?」) around, 그 밖의 특정 날짜·달 custom")


class PagePick(BaseModel):
    scopeKey: str = Field(description=SCOPE_KEY_RULE)
    wikiId: str = Field(description=INDEX_LINK_RULE)


class ScheduleRange(BaseModel):
    # 기본값 custom: 기간 종류 없이 날짜만 온 응답(이전 형식)도 그대로 읽는다.
    period: SchedulePeriod = Field("custom", description=PERIOD_RULE)
    start: str = Field("", description="custom 일 때만 조회 시작일 YYYY-MM-DD. 아니면 빈칸",
                       json_schema_extra={"pattern": DATE_PATTERN})
    end: str = Field("", description="custom 일 때만 조회 종료일 YYYY-MM-DD. 아니면 빈칸",
                     json_schema_extra={"pattern": DATE_PATTERN})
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


# ---- 요청마다 좁힌 스키마 -------------------------------------------------------
#
# 고를 수 있는 값(목차의 번호·범위, 보여 준 자료의 번호)을 스키마의 `enum` 에 싣는다. Ollama 는 JSON
# 스키마를 문법으로 바꿔 토큰 샘플링 자체를 막으므로(`format`, llama.cpp GBNF) 작은 모델도 그 밖의
# 값을 낼 수 없다. 2026-12-12 qwen3.5:4b 진단에서 고르기의 wikiId 에 "user_pages/9.md"·"},{"가,
# 출처에 "[5]"가 나왔다 — 형식은 맞고 값이 틀린 것이었다.
#
# **제약은 스키마에만 싣고 검증하지 않는다** (`json_schema_extra`). 문법을 강제하지 않는 런타임
# (Anthropic 도구 호출)이 목록 밖의 값을 내도 응답 파싱이 깨지지 않게 — 그 값은 지금처럼 코드가
# 목차·장부와 대조해 거른다. 클래스 이름은 그대로 둔다(도구 호출 이름이 클래스 이름이다).

def _one_of(values) -> dict:
    return {"enum": sorted(set(values))}


def plan_schema(index_ids: dict[str, set[str]]) -> type[AnswerPlan]:
    """이 요청의 목차로 좁힌 `AnswerPlan`. 목차가 비면 기본 스키마다."""
    ids = set().union(*index_ids.values()) if index_ids else set()
    if not ids:
        return AnswerPlan
    pick = create_model(
        "PagePick", __base__=PagePick,
        scopeKey=(str, Field(description=SCOPE_KEY_RULE, json_schema_extra=_one_of(index_ids))),
        wikiId=(str, Field(description=INDEX_LINK_RULE, json_schema_extra=_one_of(ids))))
    return create_model(
        "AnswerPlan", __base__=AnswerPlan, __doc__=AnswerPlan.__doc__,
        pages=(list[pick], Field(default_factory=list,
                                 json_schema_extra={"maxItems": MAX_PICKED_PAGES},
                                 description=f"답이 있을 위키 페이지. 최대 {MAX_PICKED_PAGES}개")))


def draft_schema(materials: list[Material]) -> type[AnswerDraft]:
    """보여 준 자료의 번호로 좁힌 `AnswerDraft`."""
    fields = {}
    for name, kind in (("usedWikiIds", "wiki"), ("usedScheduleIds", "schedule")):
        ids = {m.id for m in materials if m.kind == kind}
        items = {"type": "string", **_one_of(ids)} if ids else {"type": "string"}
        # 보여 준 것이 없으면 빈 목록만 낼 수 있다.
        extra = {"items": items} if ids else {"items": items, "maxItems": 0}
        fields[name] = (list[str], Field(default_factory=list, json_schema_extra=extra))
    return create_model("AnswerDraft", __base__=AnswerDraft, __doc__=AnswerDraft.__doc__, **fields)


PLAN_GUIDE = f"""너는 사내 위키·일정 안내 챗봇의 첫 단계다. 질문에 답하려면 무엇을 열어 봐야 하는지만
고른다. **답은 쓰지 않는다** — 다음 단계가 네가 고른 자료를 읽고 답한다.

## 고르는 법

- **위키**: 아래 목차에서 답이 들어 있을 페이지를 고른다. 최대 {MAX_PICKED_PAGES}개. {INDEX_LINK_RULE}.
  그 번호와, 그 목차가 속한 범위(`### 범위` 머리줄)의 scopeKey 를 함께 적는다. **목차에 없는
  번호를 만들지 않는다.** 질문이 여러 주제에 걸치면 주제마다 고른다.
- 목차는 요약이라 본문의 세부 내용이 안 보일 수 있다. 제목·요약으로 가장 가까운 페이지를 고른다.
- **searchQuery 는 늘 채운다.** 고른 페이지에 답이 없을 때 위키 본문에서 찾을 낱말 2~4개를 공백으로
  띄어 쓴다 (예: "출장 숙박비 한도"). 문장이 아니라 본문에 나올 법한 낱말이다.
- **일정**: 회의·교육·행사·점검처럼 날짜가 있는 일을 물으면 `schedules` 를 채운다. 날짜를 계산하지
  말고 질문의 표현에 맞는 `period` 를 고른다 — 날짜는 시스템이 계산한다. 「3월 워크숍」처럼 특정
  날짜·달을 말할 때만 `custom` 으로 start·end 를 쓴다. `keyword` 는 비워 두는 것이 기본이다 — 제목을
  확실히 알 때만 쓴다.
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

## 자료를 옮기는 법

- **값은 단위까지 자료에 적힌 그대로 옮긴다.** 숫자·통화·기간 단위(원/달러, 일/영업일, 월/년)를 바꾸지 않는다.
- **조건과 범위를 바꾸지 않는다.** 자료가 「~한 경우」「~일 때만」으로 정한 것은 그 조건을 함께 쓰고,
  더 넓히거나 좁히지 않는다.
- **자료에 없는 말을 덧붙이지 않는다.** 자료에 없는 담당 부서·승인 절차·기한·예외, 「지금도
  시행 중이다」「올해는 ~다」 같은 시점 판단, 요일(자료에 적힌 요일만 쓴다)을 지어내지 않는다.
- **답에 딸린 조건을 빠뜨리지 않는다.** 자료에 있으면 누가(승인·담당), 어떻게·어디서(신청 방법·메뉴),
  누구에게·무엇에(대상), 얼마·언제까지를 함께 쓴다. 짧게 쓰더라도 이것은 뺄 수 없다.
- 질문이 기간·횟수·인원의 **합계**를 물으면 자료의 단가로 계산한 합계를 쓴다
  (예: 1박 5만 원 한도로 3박이면 최대 15만 원).
- 여러 건을 물으면(일정·항목·절차) 자료에 있는 해당 건을 **빠짐없이** 적는다. 「아래와 같다」라고
  해 놓고 목록을 비우지 않는다.

## 대답하는 방식

- 결론을 먼저 쓴다. 군더더기 없이 쓰되 위의 조건은 남긴다.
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
