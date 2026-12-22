# 위키 편집 에이전트 구조 정리 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 에이전트가 헷갈리거나 서버가 엄격히 검사하는 형식·값을 에이전트에게 맡기는 구조적 함정을 없애, 실제 구성 측정에서 난 실패(근거 출처 바꿔치기, `INVALID_RESPONSE`, 검색 반복)를 막는다.

**Architecture:** 에이전트가 맞춰 써야 하던 것(목차 형식, 범위 키, 기존 각주 보존)을 서버가 결정적으로 처리하고, 에이전트가 보는 지시·검사 결과·도구 설명이 서버의 실제 판단과 같도록 맞춘다. 마지막에 런타임을 deepagents 기본 껍데기 없이 지침을 시스템 프롬프트로 쓰는 구성으로 바꾼다.

**Tech Stack:** Python 3.12, FastAPI, LangChain 1.3.14, deepagents 0.6.12, pytest. Spring Boot(검색 쿼리 한 곳).

**Spec:** `ai/docs/findings/2026-12-07-agent-structure-audit.md` (구조 점검, 항목 1–8과 §0 실패 분석). 상위 설계: `ai/docs/superpowers/specs/2026-12-07-agent-reliability-design.md`.

사용자 결정 (2026-12-07): 점검 항목 1–8을 모두 고친 뒤 다시 잰다. 순서는 1 → 3·4 → 2 → 8 → 6 → 7 → 5. 깨진 링크 자동 수정(`fix/ai-dangling-link-repair`, 5a9b15f)을 먼저 합친다. GMS 캐시는 손대지 않는다.

## Global Constraints

- `docs/db/erd.sql`·엔티티 매핑을 바꾸지 않는다. 내부 API 계약(`docs/api/`)과 오류 코드·`failureStage` 값을 바꾸지 않는다.
- 설정은 `ServerSettings`에서만 읽는다. 주석·문서는 한국어, 기존 문체.
- 에이전트에게 지시를 더 얹는 것보다 서버가 결정적으로 처리하는 쪽을 택한다. 같은 규칙 문장은 한 곳에 둔다(`wiki_mcp/tools/lint.py`의 `LINT_FIX_RULE` 같은 공용 상수).
- 테스트: `cd ai && uv run pytest -q` (시작 기준선은 Task 0 이후 수치). Spring은 `cd backend && ./gradlew test --tests '<대상>'`.
- 커밋: `<타입>(<범위>): <한국어 설명>`, Jira 키 없음, `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`, 푸시 안 함.
- 모델 호출이 드는 측정은 이 계획의 태스크에서 하지 않는다(마지막 재측정은 컨트롤러가 한다).

## Review Focus

1. 기존 페이지를 고치는 개정 문서 업로드에서 예전 각주가 그대로 남는다 (Task 1 테스트).
2. 첫 업로드(빈 범위)에서도 `indexEntries`의 제목·요약이 비지 않는다 (Task 3 테스트).
3. 여러 낱말 검색이 결과를 낸다 (Task 2 Spring 테스트).
4. 턴 상한 직전에 작업을 다 했으면 업로드가 실패하지 않는다 (Task 4 테스트).
5. 런타임 교체 뒤에도 기존 미들웨어 순서(재시도 → 호출 상한 → 턴 상한·알림)와 요약이 그대로 동작한다 (Task 7 테스트).

---

### Task 0: 깨진 링크 자동 수정 합치기

**Files:** merge `fix/ai-dangling-link-repair` (5a9b15f) into `fix/ai-agent-reliability`.

- [ ] 리뷰어가 5a9b15f를 리뷰한다 (컨트롤러가 디스패치).
- [ ] `git merge --no-ff fix/ai-dangling-link-repair` (충돌 시 양쪽 의도를 살려 해결), 전체 테스트 통과 확인.

### Task 1: 검사가 기존 각주를 고칠 대상으로 보여 주지 않는다 (점검 항목 1)

**Files:** `ai/src/wiki_mcp/tools/lint.py` (`_lint_citations`), `ai/src/wiki_api/session.py` (`_is_legacy_footnote` → 공용 함수로 이동), 새 공용 위치 예: `ai/src/wiki_mcp/tools/footnotes.py`. Test: `ai/tests/mcp/test_lint_layers.py`.

**Interfaces:**
- Produces: `async def is_legacy_footnote(fs, scope_id: str, address: str, label: str) -> bool` in `wiki_mcp` — 같은 각주 정의 줄이 라이브 본문에 그대로 있으면 True. `session.py`와 `LintHandler`가 함께 쓴다.
- `_lint_citations`는 legacy 각주를 오류로 내지 않고, 보고서에 "기존 각주 N개 — 고치지 않는다" 한 줄만 남긴다.

- [ ] 테스트: 라이브 페이지(각주가 `02-….md`)를 이번 작업이 고치고 원본은 `03-….md`만 올라온 상태에서 `lint` 보고서에 `unresolved-citation`이 없고 "기존 각주" 줄이 있다. 새로 쓴 각주가 틀리면 여전히 오류다. 게이트도 같은 함수를 쓴다(기존 게이트 테스트 통과).
- [ ] 구현, 전체 테스트, 커밋 `fix(ai): 검사가 이미 반영된 기존 각주를 고칠 대상으로 보여 주지 않는다`

### Task 2: 검색이 낱말 단위로 찾고, 빈 결과가 다음 행동을 알려 준다 (점검 항목 3·4)

**Files:** `backend/src/main/java/com/ajt/backend/domain/wiki/service/InternalWikiQueryService.java` (`quotePhrase` 제거 또는 낱말 단위로), 그 테스트. `ai/src/wiki_mcp/tools/search.py` (빈 결과 문구, 도구 설명), `ai/src/wiki_mcp/tools/guide.py` (검색 횟수 상한, 개정 대상이 없을 때 규칙), `ai/src/agent_runtime/base.py` + `ai/src/wiki_api/routers/wiki.py` (지시문에 이미 받은 페이지 목록 넣기).

**Decisions:**
- Spring: 여러 낱말 질의가 구절 일치가 아니라 낱말 기준(boolean mode, 따옴표 없이)으로 찾는다. 특수문자 이스케이프는 유지. 테스트: "복무규정 제5조 연차일수"가 "복무규정"이 든 청크를 찾는다.
- 빈 결과 문구(점검 3(b)): "검색은 낱말 단위다. 한 낱말로 다시 찾는다. 두 번 찾아도 없으면 그 내용은 위키에 없다 — 새로 만든다."
- `search` 설명: 위키 페이지 본문만 검색한다. 원본문서는 이번 작업 문서 하나뿐이고 `read`로 읽는다. `path="sources/*"` 안내를 지운다.
- 지침: 검색은 최대 3번. "개정·후속 문서가 가리키는 원래 페이지가 목록에 없으면 찾지 말고 이 문서 내용으로 페이지를 만든다."
- 지시문(ingest·edit·reconcile)에 하이드레이션이 이미 받은 페이지 목록(주소·제목·카테고리·설명, 최대 200줄)과 이 원본문서의 각주용 파일명을 넣는다.

- [ ] 테스트(Spring 1, AI: 빈 결과 문구·설명·지시문에 목록 포함) → 구현 → 전체 테스트 → 커밋 `fix: 위키 검색을 낱말 단위로 바꾸고 에이전트에게 페이지 목록을 먼저 준다`

### Task 3: 목차 항목은 서버가 만든다 (점검 항목 2)

**Files:** `ai/src/wiki_api/changes.py` (`build_response`), `ai/src/wiki_mcp/tools/write.py` (`index.md` 쓰기 거절 또는 무시), `ai/src/wiki_mcp/tools/guide.py`, `ai/src/agent_runtime/base.py`.

**Decisions:**
- `indexEntries`를 서버가 모든 보이는 페이지(라이브 + 작업 층, 지워지거나 병합된 것 제외)에 대해 만든다. `title` = 제목, `summary` = frontmatter `description` → 없으면 `_default_description` → 없으면 제목. 순서 = 기존 목차 순서, 새 페이지는 뒤에.
- `edit`·`append`가 `index.md`를 대상으로 오면 "목차는 서버가 만든다 — 고치지 않는다"를 돌려주고 쓰지 않는다.
- 지침·지시문에서 목차 읽기·고치기 단계를 지운다. 페이지 frontmatter `description`을 꼭 쓰라고 한 줄 남긴다.
- `IndexEntry.summary`가 비는 경로가 없어야 한다.

- [ ] 테스트: 빈 범위 첫 업로드 응답의 모든 `indexEntries`가 제목·요약을 가진다. 기존 목차 순서가 유지된다. `index.md` 편집 시도가 거절된다. → 구현 → 커밋 `fix(ai): 목차 항목을 서버가 페이지 제목과 설명으로 만든다`

### Task 4: 마지막 단계가 실패하거나 비지 않는다 (점검 항목 8)

**Files:** `ai/src/agent_runtime/turn_budget.py`, `ai/src/agent_runtime/deep_agents.py` (`AgentReport`, 상한 처리, 621행 대체 경로), `ai/src/wiki_api/routers/wiki.py` (`agentMessage` 대체 문구), `ai/src/wiki_api/session.py` 또는 라우터 (상한 도달 시 요약 합성).

**Decisions:**
- 남은 호출이 2 이하이면 알림에 "다음 호출에서 `AgentReport`로 보고만 한다"를 붙인다.
- 턴 상한에 걸렸어도 쓰기가 있었으면 실패시키지 않고 게이트를 돌린 뒤, 요약을 서버가 `pending_changes`의 페이지 제목으로 만든다. 쓰기가 없었으면 지금처럼 실패.
- `AgentReport.summary`에 `min_length=1`. `agentMessage`가 비면 서버 요약으로 대체. 대체 경로의 `str(...)`을 `_text_of`로.

- [ ] 테스트(4개 결정 각각) → 구현 → 커밋 `fix(ai): 턴 상한 직전에도 보고가 비거나 업로드가 실패하지 않게 한다`

### Task 5: 검사와 마지막 검사가 같은 기준으로 판단한다 (점검 항목 6)

**Files:** `ai/src/wiki_mcp/tools/lint.py` (분류 함수, 보고서 그룹), `ai/src/wiki_api/session.py` (`assert_lint_clean`이 같은 분류 사용).

**Decisions:** 공용 분류 `classify(issue, *, work_addresses, ...) -> Literal["block", "server", "info"]`. 보고서는 "막는 것" / "서버가 처리하는 것"(표시·링크 수정) / "참고"로 나눈다. `index.md`에는 frontmatter 검사를 하지 않는다. `uncited-source`는 참고. 게이트는 "block"만 막는다.

- [ ] 테스트: 게이트가 막지 않는 이슈는 보고서에서 "막는 것"에 나오지 않는다(코드별 표). → 구현 → 커밋 `fix(ai): 검사 보고와 반영 전 검사가 같은 분류를 쓴다`

### Task 6: 도구에서 `scope` 입력을 없앤다 (점검 항목 7)

**Files:** `ai/src/agent_runtime/wiki_tools.py` (`_as_agent_tool`), `ai/src/wiki_mcp/tools/guide.py` (범위 단락).

**Decisions:** 에이전트용 도구 스키마에서 `scope`를 지우고 호출 때 서버가 넣는다. `list_scopes`는 에이전트 도구에서 뺀다(사람용 MCP에는 유지).

- [ ] 테스트: 에이전트 도구 스키마에 `scope`가 없고, 호출이 올바른 범위로 간다. → 구현 → 커밋 `fix(ai): 에이전트 도구에서 서버가 이미 아는 범위 입력을 없앤다`

### Task 7: 지침을 시스템 프롬프트로, deepagents 기본 껍데기를 걷어낸다 (점검 항목 5)

**Files:** `ai/src/agent_runtime/deep_agents.py` (`arun`), `ai/src/wiki_mcp/tools/guide.py`, `ai/src/agent_runtime/base.py`.

**Decisions:** `arun`을 langchain `create_agent`로 직접 만든다. `system_prompt` = 지침 본문(정적). 미들웨어 목록과 순서는 지금과 같게(요약 → 재시도 → 호출 상한 → 호출 수 상한 → 턴 알림), `response_format=ToolStrategy(AgentReport)`. `guide` 도구와 "guide를 먼저 불러" 문장을 없앤다. 큰 도구 결과를 `read_file`로 돌리는 deepagents 동작이 없어진다.

- [ ] 테스트: 시스템 프롬프트에 지침이 있고 deepagents 기본 문구(`write_todos`, `read_file`)가 없다. 도구 목록에 `guide`가 없다. 기존 미들웨어 테스트(재시도·상한·알림·요약)가 통과한다. → 구현 → 커밋 `refactor(ai): 편집 에이전트를 지침을 시스템 프롬프트로 쓰는 구성으로 바꾼다`

### Task 8 (컨트롤러): 재측정

고친 뒤 이미지로 빈 DB에서 업로드 01·03·03 다시 올리기·큰 문서 30KB·수정 5건을 돌려 이전 `after` 결과와 비교한다(턴·토큰·성공·출처 보존). 측정 문서에 추가한다.
