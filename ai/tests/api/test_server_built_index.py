"""목차 항목(`indexEntries`)은 서버가 만든다 — 조회 API 경로 전체 (점검 2026-12-07 항목 2).

실제 구성에서 업로드 11건 중 2건이 Spring `INVALID_RESPONSE` 로 버려졌다. 에이전트가 쓴
자유 형식 `index.md` 를 정규식으로 읽어 `indexEntries` 를 만들었고, 요약 없는 줄 하나가
빈 `summary` 가 됐다 — Spring 은 항목마다 `wikiRef`·`order`·`title`·`summary` 를 요구한다
(`RestClientAiClient.java:253-312`). 이제 서버가 보이는 페이지 전부로 목차를 만들고
에이전트는 목차를 고칠 수 없다.
"""

from fastapi.testclient import TestClient

from agent_runtime.base import RunResult
from wiki_api.app import create_app

from .test_api_wiki import (API_KEY, BACKEND_URL, EMPTY_INDEX_MD, LEGACY_PAGE, LIVE_PAGE,
                            PAGE_ADDRESS, SOURCE_MD, FakeRuntime, _post, make_gateway,
                            request_with)

NEW_PAGE_MD = (
    "---\ntitle: 정례 회의\ndescription: 주간 회의 운영 기준\n"
    "tags: [회의, 운영]\ncategory: 근무 정책\n---\n\n주간 회의는 30분을 넘기지 않는다.\n"
)
NO_DESCRIPTION_MD = (
    "---\ntitle: 회의록 양식\ntags: [회의, 양식]\ncategory: 근무 정책\n---\n\n"
    "## 기록 항목\n\n참석자와 결정 사항을 적는다.\n"
)


def _client(runtime, gateway) -> TestClient:
    app = create_app(api_key=API_KEY, backend_base_url=BACKEND_URL)
    app.state.runtime = runtime
    app.state.query_transport = gateway
    return TestClient(app, raise_server_exceptions=False)


async def _create(fs, scope_id, content: str, title: str) -> str:
    address = await fs.allocate_page(scope_id)
    await fs.write(scope_id, address, content, title=title, category="근무 정책",
                   tags=["회의", "운영"])
    return address


class FirstUploadRuntime(FakeRuntime):
    """빈 범위에 페이지 두 장을 만들고 목차는 건드리지 않는다."""

    async def arun(self, instruction, *, fs, scope_id, **_) -> RunResult:
        self.instructions.append(instruction)
        await _create(fs, scope_id, NEW_PAGE_MD, "정례 회의")
        await _create(fs, scope_id, NO_DESCRIPTION_MD, "회의록 양식")
        return RunResult(text="만들었다", tool_calls={"guide": 1, "read": 1, "create": 2})


def test_a_first_upload_into_an_empty_scope_gives_every_entry_a_title_and_summary():
    response = _post(_client(FirstUploadRuntime(),
                                 make_gateway([], index_markdown=EMPTY_INDEX_MD)))

    assert response.status_code == 200, response.json()
    body = response.json()
    temp_ids = {c["title"]: c["tempWikiId"] for c in body["wikiChanges"]}
    assert body["indexEntries"] == [
        {"wikiRef": temp_ids["정례 회의"], "order": 1, "title": "정례 회의",
         "summary": "주간 회의 운영 기준"},
        {"wikiRef": temp_ids["회의록 양식"], "order": 2, "title": "회의록 양식",
         "summary": "기록 항목"},
    ]


class EditOneAndCreateRuntime(FakeRuntime):
    """기존 페이지 하나만 읽고 고친 뒤 새 페이지를 만든다. 다른 기존 페이지는 읽지 않는다."""

    async def arun(self, instruction, *, fs, scope_id, **_) -> RunResult:
        self.instructions.append(instruction)
        current = (await fs.get(scope_id, PAGE_ADDRESS))["content"]
        await fs.write(scope_id, PAGE_ADDRESS, current + "\n비동기 소통을 먼저 쓴다.\n",
                       title="커뮤니케이션 가이드", category="근무 정책",
                       tags=["커뮤니케이션", "회의"])
        await _create(fs, scope_id, NEW_PAGE_MD, "정례 회의")
        return RunResult(text="반영했다", tool_calls={"guide": 1, "read": 1, "edit": 1,
                                                      "create": 1})


def test_existing_order_is_kept_and_an_unread_page_keeps_its_index_summary():
    """안 읽은 기존 페이지(102)는 본문이 비어 있다 — 요약은 기존 목차에서 온다."""
    index = ("# 목차\n\n- [취업규칙 요약](pages/102.md) — 목차에 적힌 근로시간 요약\n"
             "- [커뮤니케이션 가이드](pages/101.md) — 비동기 우선 소통\n")
    response = _post(_client(EditOneAndCreateRuntime(),
                                 make_gateway([LIVE_PAGE, LEGACY_PAGE], index_markdown=index)))

    assert response.status_code == 200, response.json()
    assert response.json()["indexEntries"] == [
        {"wikiRef": "102", "order": 1, "title": "취업규칙 요약",
         "summary": "목차에 적힌 근로시간 요약"},
        {"wikiRef": "101", "order": 2, "title": "커뮤니케이션 가이드",
         "summary": "비동기 우선 소통"},
        {"wikiRef": "wiki-temp-1", "order": 3, "title": "정례 회의",
         "summary": "주간 회의 운영 기준"},
    ]


def test_an_unread_page_missing_from_the_index_keeps_its_catalog_summary():
    """예전 목차 버그로 Spring 목차에서 빠진 기존 페이지(102)가 다시 실린다. 요약은 조회 API
    목록의 `summary`(Spring `wiki.summary`)다 — 「제목 관련 내용.」으로 덮지 않는다."""
    index = "# 목차\n\n- [커뮤니케이션 가이드](pages/101.md) — 비동기 우선 소통\n"
    response = _post(_client(EditOneAndCreateRuntime(),
                             make_gateway([LIVE_PAGE, LEGACY_PAGE], index_markdown=index)))

    assert response.status_code == 200, response.json()
    assert [(e["wikiRef"], e["order"], e["summary"]) for e in response.json()["indexEntries"]] == [
        ("101", 1, "비동기 우선 소통"),
        ("102", 2, "근로시간과 휴게"),
        ("wiki-temp-1", 3, "주간 회의 운영 기준"),
    ]


class RemovePageRuntime(FakeRuntime):
    """목차가 가리키는 기존 페이지를 지운다. 목차는 고치지 않는다 (고칠 수 없다)."""

    async def arun(self, instruction, *, fs, scope_id, **_) -> RunResult:
        self.instructions.append(instruction)
        await fs.get(scope_id, PAGE_ADDRESS)
        await fs.remove(scope_id, PAGE_ADDRESS)
        return RunResult(text="지웠다", tool_calls={"guide": 1, "read": 1, "delete": 1})


def test_removing_a_page_the_live_index_links_to_passes_the_gate():
    """라이브 목차의 링크가 지운 페이지를 가리켜도 막지 않는다 — 목차는 서버가 다시 만든다.

    목차를 에이전트가 고치던 때는 그 줄을 빼는 것이 에이전트 몫이었고, 빼지 않으면
    `dangling-link` 로 막혔다. 이제 에이전트는 목차를 고칠 수 없으므로 막으면 지우기와
    병합이 전부 실패한다."""
    index = ("# 목차\n\n- [커뮤니케이션 가이드](pages/101.md) — 비동기 우선 소통\n"
             "- [취업규칙 요약](pages/102.md) — 근로시간과 휴게\n")
    response = _post(_client(RemovePageRuntime(),
                                 make_gateway([LIVE_PAGE, LEGACY_PAGE], index_markdown=index)),
                     request_with(changeType="document_removed",
                                  removedParsedMarkdown=SOURCE_MD, parsedMarkdown=""))

    assert response.status_code == 200, response.json()
    body = response.json()
    assert [(c["action"], c["wikiId"]) for c in body["wikiChanges"]] == [("delete", "101")]
    assert body["indexEntries"] == [
        {"wikiRef": "102", "order": 1, "title": "취업규칙 요약", "summary": "근로시간과 휴게"},
    ]
