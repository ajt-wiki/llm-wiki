"""챗봇 조회 — Spring 내부 조회 API 와 읽은 것 장부.

**조회는 코드가 한다.** 모델은 무엇을 열지 고르기만 하고(`answer_flow` 의 plan), 실제로 여는
것은 여기 함수들이다. 그래서 「모델이 같은 검색을 되풀이하다 턴 상한에 걸린다」가 일어날 자리가
없다 (2026-12-10 기준 측정: 실패 16회 중 5회가 그것이었다).

**장부는 출처의 화이트리스트다.** 모델에게 보여 준 것만 장부에 오르고, 모델이 「이걸 썼다」고
신고한 것을 이 기록과 대조해 걸러낸다(`answer.build_response`). 안 보여 준 페이지를 출처로
신고해도 통과하지 못한다.

**조회 실패는 요청 실패가 아니다.** 한 페이지를 못 열어도 나머지로 답한다 — 실패는 로그로만
남긴다. **허가값은 절대 찍지 않는다.**
"""

from __future__ import annotations

import logging
import re
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from zoneinfo import ZoneInfo

import httpx

from .answer_guide import Material

logger = logging.getLogger("llmwiki.chat")

QUERY_TIMEOUT_SECONDS = 15
# 범위 하나에서 받아 볼 검색 행. 검색은 본문 조각 단위라 한 페이지가 여러 행일 수 있다.
SEARCH_ROWS_PER_SCOPE = 10
# 일정 목록 상한. 백엔드도 자르지만(응답의 `truncated`) 우리 쪽에서도 막는다.
MAX_SCHEDULE_ROWS = 50

KST = ZoneInfo("Asia/Seoul")
# 목차 링크 `pages/{번호}.md` 의 번호가 wikiId 다 (Spring `WikiIndex.render`).
_INDEX_LINK = re.compile(r"pages/(\d+)\.md")


class QueryFailed(RuntimeError):
    """백엔드 조회가 실패했다."""


class ReadLedger:
    """한 요청 동안 모델에게 무엇을 보여 줬는지. 순서를 지키고 중복을 지운다."""

    def __init__(self) -> None:
        self._wikis: dict[str, str] = {}
        self._schedules: dict[str, str] = {}

    def note_wiki(self, wiki_id: str, title: str) -> None:
        self._wikis.setdefault(str(wiki_id), title)

    def note_schedule(self, schedule_id: str, title: str) -> None:
        self._schedules.setdefault(str(schedule_id), title)

    @property
    def wikis(self) -> list[tuple[str, str]]:
        return list(self._wikis.items())

    @property
    def schedules(self) -> list[tuple[str, str]]:
        return list(self._schedules.items())

    def is_empty(self) -> bool:
        return not self._wikis and not self._schedules

    def has_wiki(self, wiki_id: str) -> bool:
        return str(wiki_id) in self._wikis

    def title_of_wiki(self, wiki_id: str) -> str | None:
        return self._wikis.get(str(wiki_id))

    def title_of_schedule(self, schedule_id: str) -> str | None:
        return self._schedules.get(str(schedule_id))


class ChatQueryClient:
    """챗봇 전용 조회 클라이언트. **위키 편집용 클라이언트를 쓰지 않는다** —
    참조 그래프 재동기화와 범위 버전 대조가 딸려오고, 읽기에는 둘 다 필요 없다.

    `capabilities` 는 범위 → 허가값이다. 요청에 실려 온 목차 행마다 하나씩 온다.
    **허가값이 없는 범위는 부르지 않는다.**
    """

    def __init__(self, base_url: str, *, api_key: str, question_id: str,
                 capabilities: dict[str, str], transport=None) -> None:
        self.question_id = question_id
        self._capabilities = dict(capabilities)
        self._http = httpx.Client(
            base_url=base_url.rstrip("/"),
            headers={"X-Internal-API-Key": api_key},
            timeout=QUERY_TIMEOUT_SECONDS,
            transport=transport,
        )

    def close(self) -> None:
        self._http.close()

    @property
    def scopes(self) -> list[str]:
        return list(self._capabilities)

    def get(self, path: str, *, scope_key: str | None = None,
            params: dict | None = None) -> dict:
        headers = {}
        if scope_key is not None:
            capability = self._capabilities.get(scope_key)
            if not capability:
                raise QueryFailed(f"허가값이 없는 범위입니다: {scope_key}")
            headers["X-Wiki-Capability"] = capability
        try:
            response = self._http.get(path, params=params or {}, headers=headers)
        except httpx.HTTPError as broke:
            raise QueryFailed(f"조회 실패 {type(broke).__name__} — {path}") from broke
        if response.status_code >= 400:
            # 본문을 그대로 싣지 않는다 — 허가값이 되돌아올 여지를 남기지 않는다.
            raise QueryFailed(f"조회 실패 {response.status_code} — {path}")
        return response.json()


def index_wiki_ids(indexes: list[dict]) -> dict[str, set[str]]:
    """범위 → 그 목차에 링크된 wikiId. 모델이 고른 번호가 목차에 있는지 대조하는 데 쓴다."""
    return {str(entry.get("scopeKey")): set(_INDEX_LINK.findall(entry.get("indexMarkdown") or ""))
            for entry in indexes}


def read_wiki(client: ChatQueryClient, ledger: ReadLedger, scope_key: str,
              wiki_id: str) -> Material | None:
    """위키 한 장. 못 읽으면 `None` 이고 로그만 남긴다."""
    try:
        body = client.get(f"/internal/v1/wikis/{wiki_id}/content",
                          scope_key=scope_key, params={"scopeKey": scope_key})
    except QueryFailed as failed:
        logger.warning("위키 읽기 실패 — scope=%s wikiId=%s: %s", scope_key, wiki_id, failed)
        return None
    title = str(body.get("title") or wiki_id)
    ledger.note_wiki(wiki_id, title)
    return Material(kind="wiki", id=str(wiki_id), title=title,
                    body=str(body.get("contentMarkdown") or ""))


_SECTION_HEADING_RE = re.compile(r"^(#{2,6})\s")
_FOOTNOTE_DEF_LINE_RE = re.compile(r"^\s*\[\^[^\]]+\]:")


def _bigrams(text: str) -> set[str]:
    """공백·문장부호를 뺀 2글자 조각. 한국어는 조사가 붙어 낱말로 맞대기 어렵다 — 백엔드 검색(pg_bigm)과
    같은 2글자 단위로 본다."""
    flat = re.sub(r"[\W_]+", "", text.lower())
    return {flat[i:i + 2] for i in range(len(flat) - 1)}


def _sections(body: str) -> list[str]:
    """`##` 이하 제목으로 나눈 절. 하위 절에는 상위 제목 줄을 앞에 붙인다(읽는 사람에게 하위 절은 상위
    제목의 일부다). 각주 정의 줄은 원문 인용을 되풀이할 뿐이라 뺀다."""
    lines = [line for line in body.splitlines() if not _FOOTNOTE_DEF_LINE_RE.match(line)]
    sections: list[list[str]] = [[]]
    stack: list[tuple[int, str]] = []
    for line in lines:
        heading = _SECTION_HEADING_RE.match(line)
        if heading:
            level = len(heading.group(1))
            stack = [(lvl, text) for lvl, text in stack if lvl < level]
            sections.append([text for _, text in stack] + [line])
            stack.append((level, line))
        else:
            sections[-1].append(line)
    return [text for text in ("\n".join(lines).strip() for lines in sections) if text]


def focus_materials(materials: list[Material], query: str, *,
                    budget_chars: int) -> list[Material]:
    """위키 자료에서 `query` 와 2글자 조각이 겹치는 절만, 전체 `budget_chars` 안에서 남긴다.

    로컬 Qwen3.5 4B·9B 의 실패 대부분이 「정답 페이지를 읽고도 틀림」이었다(2026-12-12, 25·15건) — 페이지를
    통째로 최대 7장 넣으면 작은 모델이 긴 입력 속 문장을 놓친다. 업계 RAG 의 기본형(문서가 아니라 관련 조각)을
    따른다. 겹침이 많은 절부터 고르고, 고른 절은 페이지 안의 원래 순서로 되돌린다. 고른 절이 없는 위키 자료는
    빠지고, 일정은 짧아서 그대로 둔다. `budget_chars` 가 0 이면 손대지 않는다(Sonnet 기본 경로).
    """
    wanted = _bigrams(query)
    if budget_chars <= 0 or not wanted:
        return materials
    candidates = []
    for page, material in enumerate(materials):
        if material.kind != "wiki":
            continue
        for position, section in enumerate(_sections(material.body)):
            score = len(wanted & _bigrams(section))
            if score:
                candidates.append((-score, page, position, section))
    chosen: dict[int, list[tuple[int, str]]] = {}
    used = 0
    for _, page, position, section in sorted(candidates):
        if used >= budget_chars:
            break
        piece = section[:budget_chars - used]
        chosen.setdefault(page, []).append((position, piece))
        used += len(piece)
    focused: list[Material] = []
    for page, material in enumerate(materials):
        if material.kind != "wiki":
            focused.append(material)
        elif page in chosen:
            body = "\n\n".join(text for _, text in sorted(chosen[page]))
            focused.append(Material(kind=material.kind, id=material.id, title=material.title,
                                    body=body))
    return focused


PARALLEL_READS = 4


def in_parallel(fn, items: list) -> list:
    """`fn` 을 항목마다 스레드로 동시에 부르고 **입력 순서대로** 결과를 돌려준다.

    조회 클라이언트(`httpx.Client`)는 스레드 사이에서 공유해도 된다(httpx 문서). 장부 기록 순서는
    스레드에 따라 달라질 수 있다 — 출처는 답이 신고한 번호로 정하므로 순서에 기대지 않는다."""
    if len(items) <= 1:
        return [fn(item) for item in items]
    with ThreadPoolExecutor(max_workers=min(PARALLEL_READS, len(items))) as pool:
        return list(pool.map(fn, items))


def search_wiki_ids(client: ChatQueryClient, scope_key: str, query: str) -> list[str]:
    """본문 검색. 백엔드는 질의를 낱말로 나눠 하나라도 든 조각을 유사도순으로 준다.
    조각 단위라 같은 페이지가 여러 번 나오므로 순서를 지켜 중복을 지운다."""
    try:
        body = client.get("/internal/v1/wiki-search", scope_key=scope_key,
                          params={"scopeKey": scope_key, "query": query,
                                  "limit": SEARCH_ROWS_PER_SCOPE})
    except QueryFailed as failed:
        logger.warning("위키 검색 실패 — scope=%s: %s", scope_key, failed)
        return []
    seen: list[str] = []
    for row in body.get("items") or []:
        wiki_id = str(row.get("wikiId") or "")
        if wiki_id and wiki_id not in seen:
            seen.append(wiki_id)
    return seen


def _kst(value) -> str:
    """UTC ISO 시각 → 사람이 읽는 KST. 모델에게 UTC 를 주면 9시간 틀린 시각을 말할 수 있다."""
    if not value:
        return ""
    try:
        moment = datetime.fromisoformat(str(value))
    except ValueError:
        return str(value)
    if moment.tzinfo is None:
        return str(value)
    return moment.astimezone(KST).strftime("%Y-%m-%d %H:%M")


def _schedule_body(row: dict) -> str:
    lines = [f"시작: {_kst(row.get('startAt'))} (KST)", f"끝: {_kst(row.get('endAt'))} (KST)"]
    for label, key in (("대상", "targetText"), ("장소", "location"), ("내용", "content")):
        if row.get(key):
            lines.append(f"{label}: {row[key]}")
    return "\n".join(lines)


def read_schedules(client: ChatQueryClient, ledger: ReadLedger, *, start: str, end: str,
                   keyword: str = "", max_details: int) -> list[Material]:
    """기간 안의 일정. 앞의 `max_details` 건은 내용까지 읽고, 나머지는 목록의 시각·대상만 싣는다.

    일정 권한은 백엔드가 `questionId`(묻는 사람)로 거른다 — 여기서 거르지 않는다.
    """
    params = {"questionId": client.question_id, "from": start, "to": end,
              "limit": MAX_SCHEDULE_ROWS}
    if keyword:
        params["keyword"] = keyword
    try:
        body = client.get("/internal/v1/schedules", params=params)
    except QueryFailed as failed:
        logger.warning("일정 목록 실패 — %s", failed)
        return []
    rows = (body.get("items") or [])[:MAX_SCHEDULE_ROWS]
    if body.get("truncated"):
        logger.info("일정 목록이 잘렸다 — %s~%s keyword=%r", start, end, keyword)
    rows = [row for row in rows if str(row.get("scheduleId") or "")]

    def detail_of(row: dict) -> dict:
        schedule_id = str(row["scheduleId"])
        try:
            return {**row, **client.get(f"/internal/v1/schedules/{schedule_id}",
                                        params={"questionId": client.question_id})}
        except QueryFailed as failed:
            logger.warning("일정 읽기 실패 — scheduleId=%s: %s", schedule_id, failed)
            return row

    # 상세는 동시에 읽는다 — 차례로 읽으면 10건이 25초 예산을 잡아먹는다.
    details = in_parallel(detail_of, rows[:max_details]) + rows[max_details:]
    materials: list[Material] = []
    for detail in details:
        schedule_id = str(detail["scheduleId"])
        title = str(detail.get("title") or schedule_id)
        ledger.note_schedule(schedule_id, title)
        materials.append(Material(kind="schedule", id=schedule_id, title=title,
                                  body=_schedule_body(detail)))
    return materials
