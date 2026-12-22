# 위키 업로드·수정 안정화 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 멈춘 모델 호출·전역 잠금·짧은 상위 대기 시간·각주 고치기 반복 때문에 업로드와 관리자 수정이 실패하는 것을 막는다.

**Architecture:** 지금 구조(요청마다 임시 작업 공간 → 변경안 반환)를 유지한다. 모델 호출마다 시간 제한과 절대 상한을 걸고, 전체 실행은 포기할 수 있는 마감으로 감싼다. 전역 잠금은 범위별 잠금과 동시 4건 한도로 바꾼다. Spring·nginx 대기 시간을 AI 상한보다 길게 맞춘다. 마지막으로 실제 구성(docker-compose)에서 고치기 전과 후를 비교하는 도구를 만든다.

**Tech Stack:** Python 3.12, FastAPI, LangChain 1.3.14, deepagents 0.6.12, langchain-anthropic 1.5.2, anthropic 0.120.0, httpx 0.28.1, aiosqlite, pytest. Spring Boot(설정만), nginx(설정만), docker compose.

**Spec:** `ai/docs/superpowers/specs/2026-12-07-agent-reliability-design.md`

## Global Constraints

- `docs/db/erd.sql`과 엔티티 매핑을 바꾸지 않는다.
- 내부 API 계약(`docs/api/`)을 바꾸지 않는다. 오류 코드와 `failureStage` 값은 기존 것(`wiki_api/errors.py`의 `FailureStage`, `wiki_api/answer.py`의 코드 이름)만 쓴다.
- 설정은 가장자리(`wiki_api/settings.py`의 `ServerSettings`)에서만 읽고 인자로 내린다. 안쪽 코드는 `os.environ`을 읽지 않는다.
- 실제 판정은 Spring·DB·AI·nginx를 모두 띄운 실제 구성에서 한다. `experiments/backend_sim.py`와 `query_gateway.py`는 판정에 쓰지 않는다.
- 주석과 문서는 한국어로, 기존 파일의 문체를 따른다. 설정값을 바꿀 때는 근거를 주석에 적는다(설계 §5).
- 테스트: `cd ai && uv run pytest -q`. 시작 시점 기준선은 904 passed, 3 skipped.
- 커밋 형식: `<타입>(<범위>): <한국어 설명>`. Jira 키는 쓰지 않는다. 끝에 `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. 푸시하지 않는다.
- 설정값: 편집 턴 상한 25, 각주 고치기 2회, 모델 호출 절대 상한 600초, 스트리밍 읽기 간격 120초, 재시도 1회(챗봇 0회 + 자체 1회), 실행 마감 유예 60초, 요약 시작 100,000토큰 / 유지 20,000토큰, 동시 위키 작업 4건, 챗봇 턴 8, Spring `AI_READ_TIMEOUT` 35m, nginx `proxy_read_timeout`·`proxy_send_timeout` 2160s, 표시 문구 `(원문 확인 필요)`.

## Review Focus

1. **같은 범위에 업로드가 도는 중 수정이 들어온다** → 수정은 실패하지 않고 업로드가 끝날 때까지 기다린다. (Task 3 `test_same_scope_sessions_run_one_after_another`)
2. **5번째 동시 요청** → 오류 없이 자리가 날 때까지 기다린다. (Task 3 `test_fifth_session_waits_for_a_free_slot`)
3. **GMS가 스트리밍을 전달하지 않아 `AI_MODEL_STREAMING=false`로 끈 경우** → 호출은 여전히 600초 절대 상한에서 끊긴다. (Task 1 `test_non_streaming_model_uses_call_timeout`, `test_call_deadline_cuts_a_hanging_call`)
4. **취소를 삼키는 호출** → 실행은 상한 + 유예 안에 포기되고 TimeoutError가 난다. (Task 2 `test_abandons_a_task_that_swallows_cancellation`)
5. **표시가 붙은 각주가 있는 페이지를 다시 반영한다** → 표시가 두 번 붙지 않는다. (Task 6 `test_marking_is_idempotent`)

---

### Task 1: 모든 모델 호출에 시간 제한·재시도·절대 상한 (W1)

**Files:**
- Create: `ai/src/agent_runtime/call_deadline.py`
- Modify: `ai/src/agent_runtime/deep_agents.py` (`__init__`, `_chat_model`, `_summarization_middleware`, `complete`, `arun`, `arun_with_tools`)
- Modify: `ai/src/agent_runtime/__init__.py` (`load_runtime`)
- Modify: `ai/src/wiki_api/settings.py`, `ai/src/wiki_api/serve.py`
- Test: `ai/tests/runtime/test_call_deadline.py`, `ai/tests/api/test_deepagents_complete.py`(기존 파일에 추가), `ai/tests/api/test_settings.py`

**Interfaces:**
- Produces: `ModelTimeouts` dataclass(`call_seconds: float = 600.0`, `idle_seconds: float = 120.0`, `streaming: bool = True`, `max_retries: int = 1`) in `agent_runtime/call_deadline.py`.
- Produces: `CallDeadlineMiddleware(seconds: float)`, a LangChain `AgentMiddleware` whose `awrap_model_call` wraps `handler(request)` in `asyncio.timeout(seconds)` and raises `TimeoutError`.
- Produces: `DeepAgentsRuntime(..., timeouts: ModelTimeouts | None = None)` and `load_runtime(..., timeouts: ModelTimeouts | None = None)`.
- Produces: `DeepAgentsRuntime._model_kwargs(*, retries: int | None = None) -> dict`, which returns `timeout`, `streaming` and `max_retries` for `init_chat_model`. With streaming on, `timeout = idle_seconds`, because httpx's float timeout is the gap between chunks. With streaming off, `timeout = call_seconds`.
- Produces: settings fields `model_streaming: bool` (`AI_MODEL_STREAMING`, default True), `model_idle_timeout_seconds: float` (`AI_MODEL_IDLE_TIMEOUT_SECONDS`, 120), `model_call_timeout_seconds: float` (`AI_MODEL_CALL_TIMEOUT_SECONDS`, 600).

- [ ] **Step 1: Write the failing tests**

```python
# tests/runtime/test_call_deadline.py
async def test_call_deadline_cuts_a_hanging_call():
    mw = CallDeadlineMiddleware(0.2)
    async def hang(_request):
        await asyncio.sleep(10)
    started = time.monotonic()
    with pytest.raises(TimeoutError):
        await mw.awrap_model_call(object(), hang)
    assert time.monotonic() - started < 1.0

async def test_call_deadline_passes_a_normal_call_through():
    mw = CallDeadlineMiddleware(1.0)
    async def ok(_request):
        return "reply"
    assert await mw.awrap_model_call(object(), ok) == "reply"

# tests/api/test_deepagents_complete.py (추가)
def test_summary_model_has_a_timeout():
    rt = DeepAgentsRuntime(model="anthropic:claude-sonnet-4-6",
                           credentials={"anthropic": ("k", "http://x")})
    mw = rt._summarization_middleware(backend=None)
    assert mw.model.default_request_timeout == 120
    assert mw.model.streaming is True
    assert mw.model.max_retries == 1

def test_non_streaming_model_uses_call_timeout():
    rt = DeepAgentsRuntime(model="anthropic:claude-sonnet-4-6",
                           credentials={"anthropic": ("k", "http://x")},
                           timeouts=ModelTimeouts(streaming=False))
    model = rt._chat_model()
    assert model.default_request_timeout == 600
    assert model.streaming is False

def test_chat_answer_model_does_not_retry_in_the_sdk():
    rt = DeepAgentsRuntime(model="anthropic:claude-sonnet-4-6",
                           credentials={"anthropic": ("k", "http://x")})
    assert rt._chat_model(retries=0).max_retries == 0

# tests/api/test_settings.py (추가)
def test_model_timeout_settings_defaults():
    s = ServerSettings(_env_file=None)
    assert (s.model_streaming, s.model_idle_timeout_seconds,
            s.model_call_timeout_seconds) == (True, 120, 600)
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `cd ai && uv run pytest tests/runtime/test_call_deadline.py tests/api/test_deepagents_complete.py tests/api/test_settings.py -q`
Expected: FAIL (`ImportError: CallDeadlineMiddleware`, unexpected keyword `timeouts`, summary model timeout `None`)

- [ ] **Step 3: Implement**

- `call_deadline.py`: `ModelTimeouts` and `CallDeadlineMiddleware`. In the module docstring, cite the httpx per-chunk read timeout (httpx#1450) and `wait_for` overrun as the reason for a separate absolute cap.
- `deep_agents.py`: `_chat_model(self, timeout=None, *, retries=None)`. The `timeout` argument is kept for existing callers and ignored in favor of `_model_kwargs`; if any caller passes the run limit, stop passing it. Both the summary model and `complete()` use `_model_kwargs()`. `arun` and `arun_with_tools` add `CallDeadlineMiddleware(self._timeouts.call_seconds)` to `middleware`. `arun_with_tools` (chatbot) builds its model with `retries=0`.
- Remove the old `max_retries=0` budget comment and add the new rationale in its place: SDK default 2, Google SRE at most 3 attempts, retry in one place only.
- `settings.py`: add the three fields. `serve.py` builds `ModelTimeouts` from settings and passes it to `load_runtime`. The `claude-code` runtime ignores it.

- [ ] **Step 4: Run tests to verify they pass**

Run: `cd ai && uv run pytest -q`
Expected: all pass (904 + new)

- [ ] **Step 5: Commit**

```bash
git add ai/src/agent_runtime ai/src/wiki_api/settings.py ai/src/wiki_api/serve.py ai/tests
git commit -m "fix(ai): 요약 모델까지 모든 모델 호출에 시간 제한과 절대 상한을 건다"
```

---

### Task 2: 포기할 수 있는 실행 마감 (W2)

**Files:**
- Create: `ai/src/agent_runtime/deadline.py`
- Modify: `ai/src/agent_runtime/deep_agents.py` (replace `asyncio.wait_for` in `arun` and `arun_with_tools`)
- Test: `ai/tests/runtime/test_deadline.py`

**Interfaces:**
- Produces: `async def run_with_deadline(coro: Awaitable[T], *, limit: float, grace: float = 60.0) -> T`. It runs `coro` as a task and waits up to `limit`. If the task isn't done, it cancels it and waits up to `grace` more. If it is still not done, it logs `"실행을 포기했다"` with the elapsed seconds at WARNING on logger `llmwiki.runtime` and raises `TimeoutError` without awaiting the task again.
- Consumes: nothing from Task 1.

- [ ] **Step 1: Write the failing tests**

```python
async def test_returns_the_result_inside_the_limit():
    async def quick(): return 7
    assert await run_with_deadline(quick(), limit=1) == 7

async def test_times_out_at_the_limit():
    started = time.monotonic()
    with pytest.raises(TimeoutError):
        await run_with_deadline(asyncio.sleep(10), limit=0.2, grace=0.2)
    assert time.monotonic() - started < 1.0

async def test_abandons_a_task_that_swallows_cancellation(caplog):
    async def stubborn():
        while True:
            try:
                await asyncio.sleep(10)
            except asyncio.CancelledError:
                continue
    started = time.monotonic()
    with pytest.raises(TimeoutError):
        await run_with_deadline(stubborn(), limit=0.2, grace=0.2)
    assert time.monotonic() - started < 1.0
    assert "실행을 포기했다" in caplog.text
```

- [ ] **Step 2: Run to verify they fail** — `cd ai && uv run pytest tests/runtime/test_deadline.py -q` → FAIL (ImportError)

- [ ] **Step 3: Implement `run_with_deadline` and use it in place of both `asyncio.wait_for(agent.ainvoke(...), timeout=...)` calls in `deep_agents.py`.** Keep the existing `except (TimeoutError, asyncio.TimeoutError)` handling and messages. Cite the Python 3.12 `wait_for` overrun note in the docstring.

- [ ] **Step 4: Run** `cd ai && uv run pytest -q` → all pass

- [ ] **Step 5: Commit** — `fix(ai): 취소를 삼키는 실행도 마감에서 포기하게 한다`

---

### Task 3: 전역 잠금을 범위별 잠금과 동시 4건 한도로 (W3)

**Files:**
- Modify: `ai/src/wiki_mcp/vaultfs/local.py` (module globals `_db`, `_root` → `contextvars.ContextVar`)
- Modify: `ai/src/wiki_mcp/vaultfs/federated.py` (`close` clears only its own scope's catalog)
- Modify: `ai/src/wiki_api/session.py` (`_SESSION_LOCK` → per-scope locks + semaphore)
- Test: `ai/tests/mcp/test_vault_isolation.py`, `ai/tests/api/test_session_concurrency.py`

**Interfaces:**
- Produces: in `local.py`, `_DB: ContextVar[aiosqlite.Connection | None]` and `_ROOT: ContextVar[Path | None]`. `LocalVaultFS.open/open_readonly/close/_conn` and the module functions (`bootstrap_scope`, `register_source`, `commit_job`, `discard_job`, `write_job_state`) read and write these instead of the globals. Public signatures don't change.
- Produces: `FederatedVaultFS.close(scope_key: str | None = None)`. With a key, it pops only that catalog; with `None`, it clears all (old behavior, kept for tests).
- Produces: in `session.py`, `MAX_CONCURRENT_WIKI_SESSIONS = 4`, `_SLOTS = asyncio.Semaphore(4)`, `_SCOPE_LOCKS: dict[str, asyncio.Lock]`. `__aenter__` acquires the scope lock first, then a slot; `_teardown` releases both in reverse order, keeping the existing `BaseException` safety.
- Why the scope lock comes first: a request waiting for a busy scope must not hold one of the 4 slots.

- [ ] **Step 1: Write the failing tests**

```python
# tests/mcp/test_vault_isolation.py
async def test_two_tasks_keep_their_own_index(tmp_path):
    async def work(name):
        scope_id = await LocalVaultFS.open(tmp_path / name, name, job_id="j")
        await asyncio.sleep(0.05)          # 다른 작업이 open 할 틈
        fs = LocalVaultFS(name, "j")
        row = await fs.resolve_scope(name)
        await LocalVaultFS.close()
        return row["scope_key"]
    assert await asyncio.gather(work("A"), work("B")) == ["A", "B"]

async def test_closing_one_task_does_not_close_the_other(tmp_path): ...
    # A 가 close 한 뒤에도 B 의 fs.resolve_scope 가 VaultError 없이 동작한다

# tests/api/test_session_concurrency.py — WikiSession 의 __aenter__ 에서
# 하이드레이션을 가짜로 바꿔(기존 tests/api/test_federated_session.py 의 MockTransport 방식) 잰다
async def test_same_scope_sessions_run_one_after_another(): ...
    # 같은 scopeKey 세션 2개: 두 번째의 진입 시각 >= 첫 번째의 퇴장 시각
async def test_different_scopes_run_at_the_same_time(): ...
    # 다른 scopeKey 세션 2개: 둘 다 안에 있는 순간이 있다
async def test_fifth_session_waits_for_a_free_slot(): ...
    # 서로 다른 scopeKey 5개: 동시에 안에 있는 수의 최댓값 == 4, 다섯 번째도 결국 성공
```

- [ ] **Step 2: Run to verify they fail** — `cd ai && uv run pytest tests/mcp/test_vault_isolation.py tests/api/test_session_concurrency.py -q` → FAIL (interleaved results / max concurrency 1)

- [ ] **Step 3: Implement.** Replace the module comment above `_SESSION_LOCK` with the new rule (sqlite connection per request, per-scope ordering so a finished edit can't invalidate a running upload via `scopeVersion`, and the reason for 4, which is a starting value to tune by measurement). Update `_teardown` to call `FederatedVaultFS.close(self.scope_key)`.

- [ ] **Step 4: Run** `cd ai && uv run pytest -q` → all pass. If an existing test relied on the global connection, update it to open inside its own task.

- [ ] **Step 5: Commit** — `fix(ai): 위키 작업을 범위별로 잠그고 서로 다른 범위는 동시에 처리한다`

---

### Task 4: Spring·nginx 대기 시간을 AI 상한보다 길게 (W4)

**Files:**
- Modify: `backend/src/main/resources/application.yml:39` (`${AI_READ_TIMEOUT:10m}` → `35m`)
- Modify: `docker-compose.yml:82` (`${AI_READ_TIMEOUT:-10m}` → `35m`)
- Modify: `frontend/nginx.conf` `/api/` block: `proxy_read_timeout 2160s;` `proxy_send_timeout 2160s;`
- Test: `backend/src/test/java/com/ajt/backend/global/ai/config/AiApiPropertiesTest.java` (기본값 바인딩 테스트가 있으면 35분으로, 없으면 `application.yml` 기본값을 읽는 테스트 하나 추가)

**Interfaces:** none (configuration only).

- [ ] **Step 1:** Add or adjust the test so that the default `readTimeout` binds to `Duration.ofMinutes(35)` when `AI_READ_TIMEOUT` is unset. Run `cd backend && ./gradlew test --tests '*AiApiPropertiesTest*'` and confirm it fails.
- [ ] **Step 2:** Change the three files. Above each value, add a comment: AI runs can take up to 30 min (`agent_runtime/limits.py` ceiling 1800 s); the outer waits must be longer (35 min Spring, 36 min nginx); AWS Builders' Library says to set timeouts from downstream worst-case latency.
- [ ] **Step 3:** Run `cd backend && ./gradlew test --tests '*AiApiPropertiesTest*'` → PASS. Then run `docker run --rm --add-host backend:127.0.0.1 -v "$PWD/frontend/nginx.conf:/etc/nginx/conf.d/default.conf:ro" nginx:1.27-alpine nginx -t` → `syntax is ok`. If the conf needs TLS files that are missing, check only the edited block's syntax and say so in the commit body.
- [ ] **Step 4: Commit** — `fix: Spring·nginx 의 AI 응답 대기 시간을 AI 작업 상한보다 길게 맞춘다`

---

### Task 5: 편집 에이전트 턴 상한 25, 남은 턴 알림, 요약 기준 (W5, W7)

**Files:**
- Create: `ai/src/agent_runtime/turn_budget.py`
- Modify: `ai/src/agent_runtime/deep_agents.py` (`MAX_TURNS`, `COMPACTION_TRIGGER`, `COMPACTION_KEEP`, `arun` middleware list and limit handling)
- Test: `ai/tests/runtime/test_turn_budget.py`, `ai/tests/api/test_wiki_agent_fake_model.py`(기존 파일에 추가)

**Interfaces:**
- Produces: `TurnBudgetMiddleware(max_turns: int)`. Before each model call, `awrap_model_call` counts the `AIMessage`s already in `request.messages` (= turns used). It appends **one transient** `HumanMessage` to the end of the request messages: `f"[남은 모델 호출 {remaining}회 / 상한 {max_turns}회] 남은 횟수 안에 끝낸다."`. It never changes `request.system_prompt` (prompt-cache prefix) and never writes to graph state.
- Produces: `MAX_TURNS = 25`, `COMPACTION_TRIGGER = ("tokens", 100_000)`, `COMPACTION_KEEP = ("tokens", 20_000)`.
- `arun` adds `ModelCallLimitMiddleware(run_limit=MAX_TURNS, exit_behavior="error")` and `TurnBudgetMiddleware(MAX_TURNS)`, and sets `recursion_limit` to `MAX_TURNS * 4` as a backstop only. `ModelCallLimitExceededError` becomes `RunResult(error=f"턴 상한({MAX_TURNS}회)에 도달했다", tool_calls=counts, ...)`. Check that `wiki_api/session.py::failure_stage_for_error` maps that sentence to `FailureStage.AGENT_ERROR`; adjust only that function's keyword table if it doesn't.

- [ ] **Step 1: Write the failing tests**

```python
# tests/runtime/test_turn_budget.py
async def test_note_counts_down_and_leaves_system_prompt_alone():
    mw = TurnBudgetMiddleware(25)
    seen = []
    async def handler(req):
        seen.append(req)
        return "ok"
    req = fake_request(messages=[HumanMessage("일"), AIMessage("a"), ToolMessage("t", tool_call_id="1")],
                       system_prompt="SYS")
    await mw.awrap_model_call(req, handler)
    sent = seen[0]
    assert sent.system_prompt == "SYS"
    assert "남은 모델 호출 24회 / 상한 25회" in sent.messages[-1].content
    assert len(req.messages) == 3            # 원래 요청(상태)은 그대로

# tests/api/test_wiki_agent_fake_model.py (추가) — 기존 가짜 모델 하네스 사용
async def test_editor_stops_at_25_model_calls():
    # 끝없이 read 도구만 부르는 가짜 모델로 arun → RunResult.error 에 "턴 상한(25회)" , 모델 호출 수 == 25

def test_compaction_settings():
    assert COMPACTION_TRIGGER == ("tokens", 100_000)
    assert COMPACTION_KEEP == ("tokens", 20_000)
```

- [ ] **Step 2: Run to verify they fail** — `cd ai && uv run pytest tests/runtime/test_turn_budget.py tests/api/test_wiki_agent_fake_model.py -q` → FAIL

- [ ] **Step 3: Implement.** Replace the old comments with the new rationale. For the turn cap: framework defaults 10–25; SWE-agent median 12 and 75% within 18 turns (arXiv 2405.15793); user set 25 on 2026-12-07. For the note: BATS (arXiv 2511.17006). For compaction: GMS size wall gone; Anthropic context-editing 100k and compaction 150k defaults; deepagents 170k; long-context degradation studies.

- [ ] **Step 4: Run** `cd ai && uv run pytest -q` → all pass

- [ ] **Step 5: Commit** — `fix(ai): 편집 에이전트 턴 상한을 25로 두고 남은 턴을 알린다`

---

### Task 6: 각주 고치기 2회, 페이지별 묶음 보고, 남은 각주 오류 표시 (W6)

**Files:**
- Modify: `ai/src/wiki_mcp/tools/lint.py` (`_report`, `_lint_citations`, new constant)
- Modify: `ai/src/agent_runtime/wiki_tools.py` (`wiki_agent_tools`, new `limit_lint_rounds`)
- Modify: `ai/src/wiki_api/session.py` (`assert_lint_clean`, new `_mark_unverified`)
- Test: `ai/tests/mcp/test_lint.py`, `ai/tests/agent_runtime/test_wiki_tools.py`, `ai/tests/api/test_lint_gate_marking.py`

**Interfaces:**
- Produces: `lint.ERRORS_HEADING = "**반드시 고칠 것**"`. `_report` uses this constant for the error section. Under it, errors are grouped by `address` with one header line per page, then the line `"페이지마다 위 항목을 모두 한 번의 \`edit\`으로 고친다 — 각주 하나씩 고치지 않는다."`.
- Produces: every `citation-location-not-found` `LintIssue` gets `footnote=footnote` (today only `unresolved-citation` sets it).
- Produces: `limit_lint_rounds(tool: AgentTool, max_rounds: int = 2) -> AgentTool`. It wraps `call` and counts results containing `ERRORS_HEADING`. Once that count is greater than `max_rounds`, it appends: `"\n\n**고치기 횟수({max_rounds}회)를 다 썼다.** 더 고치지 말고 지금 상태로 작업을 마친다. 남은 근거 오류는 서버가 각주에 `(원문 확인 필요)`를 붙인다."`. `wiki_agent_tools` applies it to the tool named `lint`. The count is per `wiki_agent_tools` call, which is one run.
- Produces: in `session.py`, `UNVERIFIED_MARK = "(원문 확인 필요)"` and `_MARKABLE_CODES = frozenset({"citation-location-not-found", "unresolved-citation"})`. In `assert_lint_clean`, a work-layer issue whose code is in `_MARKABLE_CODES` (after the legacy-footnote exemption) goes to `to_mark: dict[address, set[label]]` instead of `blocking`. If `blocking` is empty after the loop, it calls `await self._mark_unverified(to_mark)` and returns. If `blocking` is non-empty, it raises as today and marks nothing.
- Produces: `async def _mark_unverified(self, to_mark: dict[str, set[str]]) -> None`. For each address, it reads the current work-layer content, appends `" " + UNVERIFIED_MARK` to each listed footnote definition line (`_FOOTNOTE_DEF_RE`) that doesn't already end with it, and writes the page back with `self.fs.write(...)`, keeping the existing write's metadata arguments.

- [ ] **Step 1: Write the failing tests**

```python
# tests/mcp/test_lint.py (추가)
async def test_report_groups_errors_by_page_and_asks_for_one_edit(...):
    # 오류가 있는 페이지 2장 → 보고서에 ERRORS_HEADING, 페이지 주소별 머리줄 2개, "한 번의 `edit`" 문장
async def test_location_error_carries_the_footnote_label(...):
    # 위치가 틀린 각주 ^3 → issue.code == "citation-location-not-found" and issue.footnote == "3"

# tests/agent_runtime/test_wiki_tools.py (추가)
async def test_third_failing_lint_round_tells_the_agent_to_stop():
    calls = iter([f"{ERRORS_HEADING} ..."] * 3)
    tool = limit_lint_rounds(AgentTool("lint", "", {}, call=fake_async(lambda **k: next(calls))), 2)
    first, second, third = [await tool.call() for _ in range(3)]
    assert "고치기 횟수(2회)를 다 썼다" not in first + second
    assert "고치기 횟수(2회)를 다 썼다" in third
async def test_passing_lint_is_untouched(): ...   # "**lint 통과**" 결과는 그대로

# tests/api/test_lint_gate_marking.py — 기존 tests/api/test_api_wiki.py 의 세션 픽스처 방식 사용
async def test_bad_citation_is_marked_and_passes(): ...
    # 작업 층 페이지의 ^1 위치가 원문에 없음 → assert_lint_clean 이 예외 없이 끝나고
    # 그 페이지 본문의 "[^1]:" 줄이 "(원문 확인 필요)" 로 끝나며 다른 각주 줄은 그대로
async def test_missing_title_still_blocks(): ...
    # 같은 상황 + title 없음 → InternalError, failure_stage == LINT_FAILED, 아무 표시도 안 붙음
async def test_footnote_without_definition_still_blocks(): ...
async def test_marking_is_idempotent(): ...
    # 이미 "(원문 확인 필요)" 로 끝나는 줄 → 두 번 붙지 않는다
```

- [ ] **Step 2: Run to verify they fail** — `cd ai && uv run pytest tests/mcp/test_lint.py tests/agent_runtime/test_wiki_tools.py tests/api/test_lint_gate_marking.py -q` → FAIL

- [ ] **Step 3: Implement.** In the `assert_lint_clean` docstring, add the new rule and its basis: DDI arXiv 2506.18403; Self-Refine; SWE-agent's drop after a failed edit; user decision 2026-12-07, reversible. Update the `lint` tool description sentence "`error`는 전부 고친다" to say fixes are limited to 2 rounds and must be batched per page.

- [ ] **Step 4: Run** `cd ai && uv run pytest -q` → all pass

- [ ] **Step 5: Commit** — `fix(ai): 각주 고치기를 2회로 묶고 남은 근거 오류는 표시해 반영한다`

---

### Task 7: 챗봇 턴 8과 남은 시간을 보는 재시도 1회 (W8)

**Files:**
- Modify: `ai/src/wiki_api/answer.py` (`MAX_TURNS`, `_run`, new helper)
- Test: `ai/tests/api/test_answer_retry.py`

**Interfaces:**
- Consumes: Task 1's `arun_with_tools` building the chat model with `retries=0`.
- Produces: `MAX_TURNS = 8`, `RETRY_MIN_REMAINING_SECONDS = 8`, `def is_transient_model_error(exc: BaseException) -> bool`. It is True for `anthropic.APIConnectionError`, `anthropic.RateLimitError`, `anthropic.InternalServerError`, any `anthropic.APIStatusError` with `status_code >= 500`, and the same classes found anywhere in the `__cause__`/`__context__` chain.
- `_run(runtime, guide, question, *, tools)` measures time with `time.monotonic()`. If the first attempt raises a transient error and `TIMEOUT_SECONDS - elapsed >= RETRY_MIN_REMAINING_SECONDS`, it calls again once with `timeout = remaining`. Otherwise it re-raises. Non-transient errors and `TimeoutError` are never retried.

- [ ] **Step 1: Write the failing tests**

```python
async def test_retries_once_on_a_transient_error_with_time_left():
    rt = FlakyRuntime(fail_times=1, error=anthropic.InternalServerError(...))
    result = await _run(rt, "g", "q", tools=[])
    assert rt.calls == 2 and rt.timeouts[1] <= TIMEOUT_SECONDS
async def test_no_retry_when_less_than_eight_seconds_remain(monkeypatch): ...
    # time.monotonic 을 첫 시도 뒤 20초 지난 것으로 → 예외 그대로, calls == 1
async def test_no_retry_on_a_non_transient_error(): ...   # ValueError → calls == 1
def test_chat_turn_cap_is_eight():
    assert MAX_TURNS == 8
```

- [ ] **Step 2: Run** `cd ai && uv run pytest tests/api/test_answer_retry.py -q` → FAIL
- [ ] **Step 3: Implement.** Replace the `MAX_TURNS` comment. Basis: Anthropic says simple fact-finding takes 3–10 tool calls; the OpenAI Agents SDK default is 10; Nielsen's 10 s limit; retry in one place only.
- [ ] **Step 4: Run** `cd ai && uv run pytest -q` → all pass
- [ ] **Step 5: Commit** — `fix(ai): 챗봇 턴을 8로 늘리고 남은 시간이 있을 때만 한 번 재시도한다`

---

### Task 8: 실제 구성 측정 도구와 안정성 데이터셋 (W9)

**Files:**
- Create: `ai/experiments/stability/README.md` — how to bring up the stack, how to run each case, how to compare.
- Create: `ai/experiments/stability/cases.json` — case list (spec §8).
- Create: `ai/experiments/stability/make_docs.py` — builds the big-document cases by concatenating `corpus-ko-wiki/sources-realistic/*.md` into 20 KB and 30 KB files under `ai/experiments/stability/docs/`.
- Create: `ai/experiments/stability/hang_proxy.py` — HTTP proxy between the AI server and the model API.
- Create: `ai/experiments/stability/run.py` — drives the real Spring public API through nginx.
- Test: `ai/tests/experiments/test_stability_tools.py` (pure functions only)

**Interfaces:**
- `cases.json`: list of `{"id": str, "group": "upload"|"big"|"many-wikis"|"edit"|"edit-during-upload"|"hang", "scopeKey": str, "documents": [path], "edit": {"wikiTitle": str, "instruction": str} | null, "proxy": {"hang": "none"|"all"|"nth:<k>"}, "paid": bool}`. Cases: 9 uploads from `corpus-ko-wiki/sources-realistic` (8 + amendment re-upload), 2 big, 1 many-wikis (seed `corpus-ko/pages` via the upload API first), 5 edits written against wiki titles that the base uploads produce (value fix, merge two pages, delete a section, add a fact with no source, an ambiguous instruction), 1 edit-during-upload in the same scope, 1 upload+upload in different scopes, 2 hang (`nth:1`, `all`).
- `hang_proxy.py`: `def should_hang(rule: str, call_index: int) -> bool` (pure). It is an aiohttp or FastAPI app on `--port`, forwarding to `--upstream` (GMS URL). It streams responses through unchanged, except that calls matching the rule never get an answer. It appends one JSON line per request to `--log`: `{"index", "arrived_at", "finished_at", "hung": bool, "status"}`. To use it, point the AI container's `ANTHROPIC_BASE_URL` at it.
- `run.py --case <id> --base-url https://localhost:<port> --label before|after --out ai/experiments/stability/results/<label>/<id>.json` logs in as the seeded admin, uploads or sends the edit through the public API (endpoints from `docs/api/` Postman collection), polls the AI job until it finishes, and writes `{"case", "label", "ok": bool, "failureStage": str|null, "httpStatus", "elapsedSeconds", "turns"|null, "inputTokens"|null, "outputTokens"|null, "cacheReadTokens"|null}`. Token and turn fields come from the AI container log line written by `_log_usage` (`docker compose logs ai`); if missing, null.
- `def summarize(results: list[dict]) -> dict` (pure, in `run.py`) gives counts per group of ok and fail, failure stages, and median elapsed. `run.py --summarize before after` prints a markdown table comparing the two labels.

- [ ] **Step 1: Write the failing tests** — `should_hang("none", 1) is False`, `should_hang("all", 5) is True`, `should_hang("nth:2", 2) is True`, `should_hang("nth:2", 3) is False`. `summarize` on 3 fake results (2 ok and 1 `lint_failed` in group `upload`) gives `{"upload": {"ok": 2, "fail": 1, "stages": {"lint_failed": 1}, ...}}`.
- [ ] **Step 2: Run** `cd ai && uv run pytest tests/experiments/test_stability_tools.py -q` → FAIL
- [ ] **Step 3: Implement** the files. In the README, write down: the stack runs from locally built images with `IMAGE_TAG=local` (see `scripts/tests/compose-ai-test.sh` and `exec/` for how images and env files are prepared); measurement goes through the frontend container (nginx); and the before run uses `develop` built into images tagged `before`.
- [ ] **Step 4: Run** `cd ai && uv run pytest -q` → all pass. Bring up the stack with this branch's images and run case `hang-all` with `--label after`. With the key currently invalid, the proxy still receives the call. Expected: the AI job ends with a failure within about 120 s + 60 s, not 10 min. Record the result file.
- [ ] **Step 5: Commit** — `test(ai): 실제 구성에서 업로드·수정 안정성을 재는 도구와 사례를 추가한다`

---

### Task 9: 측정 실행과 기록

**Files:**
- Create: `ai/docs/findings/2026-12-<dd>-agent-reliability-measurement.md`
- Modify: `ai/experiments/stability/results/` (result JSON)

- [ ] **Step 1: Zero-cost cases (no valid key needed).** Run `hang-nth1`, `hang-all`, and `upload+upload` (different scopes; measure when the second scope's first model call arrives at the proxy) on the `before` stack (develop images) and the `after` stack.
- [ ] **Step 2: Paid cases (needs a valid GMS key in `ai/src/.env`; skip and record "키 대기" if absent).** First, send one streaming request through GMS and confirm the stream comes through chunked. If it doesn't, set `AI_MODEL_STREAMING=false` for the run and note it. Then run each paid case once on `before` and once on `after`.
- [ ] **Step 3:** Write the findings doc. Include the comparison table from `run.py --summarize before after`, the commands actually run, which cases were skipped and why, and any large-document case that failed only because of the 25-turn cap (report it; do not raise the cap).
- [ ] **Step 4: Commit** — `docs(ai): 안정화 전후 실제 구성 측정 결과를 기록한다`
