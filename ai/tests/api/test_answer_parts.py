"""챗봇 워크플로의 부품 — 지침, 이전 대화 자르기, 조회 함수, 장부, 일시 오류 판정."""

from __future__ import annotations

from datetime import date

import anthropic
import httpx

from agent_runtime.transient import is_transient_model_error
from wiki_api.answer import trim_history
from wiki_api.answer_guide import (
    AnswerDraft,
    AnswerPlan,
    Material,
    answer_system,
    draft_schema,
    materials_message,
    plan_schema,
    plan_system,
)
from wiki_api.answer_tools import (
    ChatQueryClient,
    ReadLedger,
    index_wiki_ids,
    read_schedules,
    read_wiki,
    search_wiki_ids,
)

TODAY = date(2026, 12, 10)
INDEXES = [{"scopeKey": "ALL", "indexMarkdown": "- [휴가 규정](pages/101.md)"},
           {"scopeKey": "D1", "indexMarkdown": "- [당직](pages/207.md)\n- [회고](pages/208.md)"}]
HISTORY = [{"role": "user", "content": "연차 신청 방법을 알려줘."},
           {"role": "assistant", "content": "신청서를 내면 돼요."}]


# ---- 이전 대화 ---------------------------------------------------------------

def test_history_keeps_the_most_recent_items():
    messages = [{"role": "user", "content": str(i)} for i in range(20)]
    assert [m["content"] for m in trim_history(messages, max_items=3)] == ["17", "18", "19"]


def test_history_also_respects_the_character_limit():
    messages = [{"role": "user", "content": "가" * 30} for _ in range(5)]
    assert len(trim_history(messages, max_chars=70)) == 2


def test_a_single_oversized_message_is_kept():
    assert len(trim_history([{"role": "user", "content": "가" * 10_000}])) == 1


# ---- 지침 --------------------------------------------------------------------

def test_plan_carries_indexes_today_and_history_but_not_the_question():
    text = plan_system(HISTORY, INDEXES, today=TODAY)
    assert "### 범위 `ALL`" in text and "pages/207.md" in text
    assert "2026-12-10" in text
    assert "신청서를 내면 돼요." in text
    assert "답은 쓰지 않는다" in text


def test_plan_without_indexes_says_so():
    assert "목차가 없다" in plan_system([], [], today=TODAY)


def test_answer_carries_no_index():
    text = answer_system(HISTORY, today=TODAY)
    assert "pages/" not in text
    assert "신청서를 내면 돼요." in text
    assert "coverage" in text


def test_materials_are_numbered_so_the_model_can_report_them():
    text = materials_message([Material("wiki", "101", "휴가 규정", "연차 15일"),
                              Material("schedule", "31", "워크샵", "시작: ...")], "연차는?")
    assert "### 위키 번호 101 — 휴가 규정" in text
    assert "### 일정 번호 31 — 워크샵" in text
    assert text.rstrip().endswith("연차는?")


def test_no_materials_is_stated():
    assert "가져온 자료가 없다" in materials_message([], "질문")


# ---- 조회 --------------------------------------------------------------------

def test_index_links_are_wiki_ids_per_scope():
    assert index_wiki_ids(INDEXES) == {"ALL": {"101"}, "D1": {"207", "208"}}


def test_ledger_records_in_order_without_duplicates():
    ledger = ReadLedger()
    ledger.note_wiki("101", "휴가 규정")
    ledger.note_wiki("101", "휴가 규정")
    ledger.note_wiki("108", "육아휴직")
    assert ledger.wikis == [("101", "휴가 규정"), ("108", "육아휴직")]
    assert ledger.title_of_wiki("999") is None


def _client(handler) -> ChatQueryClient:
    return ChatQueryClient("http://backend", api_key="k", question_id="500",
                           capabilities={"ALL": "cap-all", "D1": "cap-d1"},
                           transport=httpx.MockTransport(handler))


def test_read_wiki_sends_the_capability_of_that_scope_and_notes_it():
    seen: dict = {}

    def handler(request):
        seen["capability"] = request.headers.get("X-Wiki-Capability")
        return httpx.Response(200, json={"title": "당직", "contentMarkdown": "월요일 교대"})

    ledger = ReadLedger()
    found = read_wiki(_client(handler), ledger, "D1", "207")
    assert found == Material("wiki", "207", "당직", "월요일 교대")
    assert seen["capability"] == "cap-d1"
    assert ledger.title_of_wiki("207") == "당직"


def test_a_failed_read_is_not_noted_and_leaks_nothing(caplog):
    def handler(request):
        return httpx.Response(403, json={"message": "cap-d1 거절"})

    ledger = ReadLedger()
    assert read_wiki(_client(handler), ledger, "D1", "207") is None
    assert ledger.is_empty()
    assert "cap-d1" not in caplog.text


def test_a_scope_without_capability_is_never_called():
    def handler(request):
        raise AssertionError("부르면 안 된다")

    assert read_wiki(_client(handler), ReadLedger(), "D9", "1") is None


def test_search_dedupes_chunks_of_the_same_page_in_rank_order():
    def handler(request):
        return httpx.Response(200, json={"items": [{"wikiId": 5}, {"wikiId": 3}, {"wikiId": 5}]})

    assert search_wiki_ids(_client(handler), "ALL", "연차") == ["5", "3"]


def test_a_network_error_is_a_failed_query_not_a_crash():
    def handler(request):
        raise httpx.ConnectError("끊김", request=request)

    assert search_wiki_ids(_client(handler), "ALL", "연차") == []


def test_schedules_beyond_the_detail_limit_keep_list_fields_only():
    details = []

    def handler(request):
        path = request.url.path
        if path.endswith("/schedules"):
            return httpx.Response(200, json={"items": [
                {"scheduleId": i, "title": f"일정{i}", "startAt": "2026-12-10T01:00:00Z",
                 "endAt": "2026-12-10T02:00:00Z"} for i in (1, 2, 3)]})
        details.append(path)
        return httpx.Response(200, json={"content": "상세"})

    ledger = ReadLedger()
    shown = read_schedules(_client(handler), ledger, start="2026-12-01", end="2026-12-31",
                           max_details=2)
    assert [m.id for m in shown] == ["1", "2", "3"]
    assert len(details) == 2
    assert "내용: 상세" in shown[0].body and "상세" not in shown[2].body
    assert "2026-12-10 10:00 (KST)" in shown[2].body
    assert [i for i, _ in ledger.schedules] == ["1", "2", "3"]


# ---- 일시 오류 판정 (그래프 노드의 RetryPolicy 가 쓴다) -------------------------

_REQUEST = httpx.Request("POST", "https://example.invalid/v1/messages")


def _status_error(cls, status: int):
    return cls("boom", response=httpx.Response(status, request=_REQUEST), body=None)


def test_transient_classification():
    assert is_transient_model_error(_status_error(anthropic.InternalServerError, 500))
    assert is_transient_model_error(_status_error(anthropic.RateLimitError, 429))
    assert is_transient_model_error(anthropic.APIConnectionError(request=_REQUEST))
    assert not is_transient_model_error(_status_error(anthropic.BadRequestError, 400))
    assert not is_transient_model_error(ValueError("x"))
    assert not is_transient_model_error(anthropic.APITimeoutError(request=_REQUEST))
    assert not is_transient_model_error(TimeoutError())


def test_transient_error_is_found_in_the_cause_chain():
    try:
        try:
            raise _status_error(anthropic.InternalServerError, 500)
        except anthropic.InternalServerError as inner:
            raise RuntimeError("wrapped") from inner
    except RuntimeError as outer:
        assert is_transient_model_error(outer)


# ---- 관련 절만 넣기 (작은 모델용, 2026-12-12) ------------------------------------
#
# 로컬 Qwen3.5 4B·9B 실패의 대부분이 「정답 페이지를 읽고도 틀림」이었다(25·15건). 답 단계에 페이지를 통째로
# 넣으면 작은 모델이 긴 입력 속 문장을 놓친다 — 질문과 겹치는 절만 넣는다.

from wiki_api.answer_tools import focus_materials  # noqa: E402

LEAVE = """휴가 제도 전반을 안내한다.

## 연차유급휴가

연간 20일의 연차를 부여한다.[^1]

## 반차

### 신청

반차는 사용일 전날까지 팀장 승인을 받는다.[^2]

## 경조사 휴가

본인 결혼 5일.[^3]

[^1]: 03.md, 1조 — "연간 20일"
[^2]: 01.md, 2조 — "전날까지"
[^3]: 01.md, 3조 — "결혼 5일"
"""


def test_only_sections_that_share_words_with_the_question_are_kept():
    kept = focus_materials([Material("wiki", "1", "휴가 제도", LEAVE)], "반차는 언제까지 신청해?",
                           budget_chars=200)
    body = kept[0].body
    assert "전날까지 팀장 승인" in body and "## 반차" in body
    assert "결혼 5일" not in body
    assert "[^2]:" not in body          # 각주 정의 줄은 본문을 되풀이할 뿐이다


def test_the_budget_spans_all_pages_and_page_order_is_kept():
    pages = [Material("wiki", "1", "휴가 제도", LEAVE),
             Material("wiki", "2", "출장", "## 숙박비\n\n광역시 1박 10만 원.\n\n## 반차 출장\n\n반차 사용 시 출장비 없음.")]
    kept = focus_materials(pages, "반차", budget_chars=150)
    assert [m.id for m in kept] == ["1", "2"]
    assert sum(len(m.body) for m in kept) <= 150 + 80 * len(kept)


def test_a_page_with_no_matching_section_is_dropped_but_schedules_stay():
    pages = [Material("wiki", "1", "휴가 제도", LEAVE), Material("schedule", "9", "워크샵", "시작: 12-20")]
    kept = focus_materials(pages, "출장 숙박비 한도", budget_chars=500)
    assert [m.id for m in kept] == ["9"]


def test_no_budget_means_untouched():
    pages = [Material("wiki", "1", "휴가 제도", LEAVE)]
    assert focus_materials(pages, "반차", budget_chars=0) == pages


# ---- 요청마다 좁힌 스키마 (2026-12-12, 작은 모델용) ------------------------------

def _defs(schema):
    return schema.model_json_schema()["$defs"]


def test_plan_schema_offers_only_the_index_ids_and_scopes():
    schema = plan_schema(index_wiki_ids(INDEXES))
    pick = _defs(schema)["PagePick"]["properties"]
    assert pick["wikiId"]["enum"] == ["101", "207", "208"]
    assert pick["scopeKey"]["enum"] == ["ALL", "D1"]
    assert schema.model_json_schema()["properties"]["pages"]["maxItems"] == 4
    assert "pattern" in _defs(schema)["ScheduleRange"]["properties"]["start"]
    # 도구 호출 이름이 클래스 이름이라 이름이 그대로여야 한다.
    assert schema.__name__ == "AnswerPlan" and issubclass(schema, AnswerPlan)


def test_the_narrowed_schema_still_parses_values_outside_it():
    """문법을 강제하지 않는 런타임이 목록 밖 값을 내도 파싱은 된다 — 거르는 일은 코드가 한다."""
    schema = plan_schema(index_wiki_ids(INDEXES))
    plan = schema.model_validate({"questionType": "wiki",
                                  "pages": [{"scopeKey": "", "wikiId": "pages/9.md"}] * 6,
                                  "schedules": {"start": "2026-12-32", "end": "x"}})
    assert len(plan.pages) == 6


def test_without_an_index_the_plan_schema_is_the_default():
    assert plan_schema({}) is AnswerPlan
    assert plan_schema({"ALL": set()}) is AnswerPlan


def test_draft_schema_offers_only_the_shown_ids():
    shown = [Material("wiki", "101", "휴가", "..."), Material("wiki", "7", "출장", "..."),
             Material("schedule", "31", "워크샵", "...")]
    props = draft_schema(shown).model_json_schema()["properties"]
    assert props["usedWikiIds"]["items"]["enum"] == ["101", "7"]
    assert props["usedScheduleIds"]["items"]["enum"] == ["31"]
    assert draft_schema(shown).__name__ == "AnswerDraft"


def test_draft_schema_without_schedules_allows_only_an_empty_list():
    props = draft_schema([Material("wiki", "101", "휴가", "...")]).model_json_schema()["properties"]
    assert props["usedScheduleIds"]["maxItems"] == 0
    assert issubclass(draft_schema([]), AnswerDraft)


# ---- 기간 종류 → 날짜 (2026-12-12, 날짜 계산은 코드가 한다) ----------------------

def test_period_ranges_from_a_saturday():
    from wiki_api.answer_flow import period_range
    saturday = date(2026, 12, 12)
    expected = {
        "today": ("2026-12-12", "2026-12-12"),
        "tomorrow": ("2026-12-13", "2026-12-13"),
        "this_week": ("2026-12-07", "2026-12-13"),
        "next_week": ("2026-12-14", "2026-12-20"),
        "last_week": ("2026-11-30", "2026-12-06"),
        "this_month": ("2026-12-01", "2026-12-31"),
        "next_month": ("2027-01-01", "2027-01-31"),
        "last_month": ("2026-11-01", "2026-11-30"),
        "upcoming": ("2026-12-12", "2027-03-12"),
        "around": ("2026-11-12", "2027-03-12"),
    }
    for period, (start, end) in expected.items():
        got = period_range(period, saturday)
        assert (got[0].isoformat(), got[1].isoformat()) == (start, end), period


def test_the_plan_schema_offers_periods_and_allows_blank_dates():
    import re
    props = _defs(plan_schema(index_wiki_ids(INDEXES)))["ScheduleRange"]["properties"]
    assert "next_week" in props["period"]["enum"] and "custom" in props["period"]["enum"]
    pattern = re.compile(props["start"]["pattern"])
    assert pattern.match("") and pattern.match("2026-12-18")
    assert not pattern.match("3006-12-12") and not pattern.match("-30d")


def test_periods_written_in_the_question_win_over_the_model():
    from wiki_api.answer_flow import schedule_range
    from wiki_api.answer_guide import ScheduleRange
    saturday = date(2026, 12, 12)
    model = ScheduleRange(period="custom", start="2026-12-15", end="2026-12-21")
    assert schedule_range(model, saturday, "이번 주 우리 팀 일정 알려줘") == ("2026-12-07", "2026-12-13")
    assert schedule_range(model, saturday, "이번달 전사 일정") == ("2026-12-01", "2026-12-31")
    # 둘 다 적혀 있으면 둘 다 덮는다.
    assert schedule_range(model, saturday, "오늘이랑 다음 주 일정") == ("2026-12-12", "2026-12-20")


def test_custom_dates_without_any_date_in_the_question_are_ignored():
    from wiki_api.answer_flow import schedule_range
    from wiki_api.answer_guide import ScheduleRange
    saturday = date(2026, 12, 12)
    invented = ScheduleRange(period="custom", start="2026-12-12", end="2026-12-18")
    assert schedule_range(invented, saturday, "전사 보안 점검의 날 행사는 어디서 해?") \
        == ("2026-11-12", "2027-03-12")
    # 질문에 날짜가 있으면 모델의 날짜를 쓴다.
    march = ScheduleRange(period="custom", start="2027-03-01", end="2027-03-31")
    assert schedule_range(march, saturday, "3월 워크숍 언제야?") == ("2027-03-01", "2027-03-31")
