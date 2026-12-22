# Wiki editor agent: structural trap audit (2026-12-07)

Read-only audit. No model calls, no source edits. Scope: everything the `arun` wiki editor
(`ai/src/agent_runtime/deep_agents.py:477`) sees or must produce, on branch
`fix/ai-agent-reliability` (worktree `agent-reliability`), plus repair commit `5a9b15f`
(`fix/ai-dangling-link-repair`).

Evidence used:
- source reading (file:line below);
- container logs `ajt-reliability-ai-1`, `ajt-reliability-before-ai-1` and both backends;
- MySQL `ai_job` / `document` rows, `performance_schema` digest stats, and read-only `MATCH ... AGAINST` probes on both stacks;
- live wiki files in the backend volume (`/data/ajt/documents/wiki/ALL`);
- proxy timing logs `ai/experiments/stability/results/{before,after}/*.proxy.jsonl`;
- one offline probe script that builds a temp SQLite vault and runs the real `LintHandler` and `parse_index_entries`. It made no network or model calls. Script: `/private/tmp/claude-501/-Users-wolyong-workspace-ajt-llm-wiki/696b841f-a626-4058-8cec-350e889893a1/scratchpad/probe_lint.py`.

---

## 0. The three real failures

### Failure 1: after job 1 (`01-service-rules-v1.md`) got Spring `INVALID_RESPONSE` although the AI returned 200

**Which rule fired.** It was almost certainly `indexEntries[].summary` blank (null). I established this by ruling out every other rule in the code:

| Spring rule (`RestClientAiClient.java:253-312`) | Can the AI emit it? |
| --- | --- |
| `summary` blank | No. `routers/wiki.py:136` replaces blank with `"변경이 없습니다."`. |
| change `action` blank | No. Wiki actions come from `_WIKI_CHANGE_ACTION[...]` (`changes.py:207`); an unknown type would raise KeyError, which is an assemble 500, not a 200. Category actions are always `"create"` (`changes.py:153`). Relation actions are always `add`/`remove` (`changes.py:222`). |
| `indexEntries.wikiRef` blank / `order` null | No. An entry is only built when `ref` resolves (`changes.py:121-127`), and `order=len(entries)+1`. |
| `indexEntries.title` blank | Only if the link text is whitespace (`[ ](pages/x.md)`). Unlikely. |
| **`indexEntries.summary` blank** | **Yes, routinely.** `IndexEntry.summary: str \| None = None` (`schemas.py:250`). `parse_index_entries` sets `summary=None` whenever the line has no dash-separated tail after the link (`changes.py:22,78-79,96-98,125-127`). |

**Probe (real parser, `probe_lint.py`).** 7 of 9 plausible index line shapes produce `summary=None`, and one shape is dropped entirely:

| Line shape | Result |
| --- | --- |
| `- [휴가 규정](pages/k1.md) — 연차 기준` (Spring's format) | OK |
| `- [휴가 규정](pages/k1.md): 연차 기준` | summary None |
| `- [휴가 규정](pages/k1.md)` | summary None |
| `- 2024-03-29: [휴가 규정](pages/k1.md) 신규 생성` ("최근 변경" line) | summary None |
| `- **[휴가 규정](pages/k1.md)**: 연차 기준` | summary None |
| `\| 휴가 \| [휴가 규정](pages/k1.md) \|` | summary None |
| `\| 연차 기준 \| [휴가 규정](pages/k1.md) \|` (summary cell before link) | summary None |
| `- 휴가: [휴가 규정](pages/k1.md), [출장](pages/k2.md)` | summary None; 2nd link lost |
| `- [휴가 규정](pages/k1.md#연차) — …` | DROPPED |

**Why job 1 specifically.**
- Job 1 was the first upload into an empty scope (`ALL`). The hydrated `index.md` was Spring's empty `# 목차`, so the agent had no example line to copy.
- The guide prescribes sections (overview, source/page counts, "핵심 내용", "최근 변경 5~10건") (`guide.py:48-58`), but never the line format Spring needs (`WikiIndex.java:17-27`: `- [title](pages/id.md) — summary`).
- Later jobs see Spring's rendered flat list in the hydrated index and copy it. They passed.
- Job 1's index had 6 links (`references index.md: cites 0, links 6` in the after AI log). Any one of those lines without a dash tail is enough.

**Not provable from stored data.**
- The rejected response is not persisted. `ai_job.document_results` only says `INVALID_RESPONSE`.
- Spring's `invalidResponse()` (`RestClientAiClient.java:242-251`) carries no field name.
- The AI's temp workspace for job 1 is gone.

**Capture on the next run (no extra model cost):**
1. In `routers/wiki.py::_assemble`, after `build_response`, log at WARNING for each `indexEntries` item whose `summary` or `title` is blank: `ref`, `title`, and the source line. Also log the first ~40 lines of the work-layer `index.md` when any entry is blank.
2. In Spring `validateResponse`, put the failing field (`indexEntries[i].summary`, etc.) into the `AiClientException` message or log it. Right now three different rules collapse into one code.

### Failure 2: before jobs 3 and 9 (`03-service-rules-amendment.md`) hit `GraphRecursionError` around 65 s with "last stage `search`"

**What happened.**
- Proxy logs `before/upload-03.proxy.jsonl` and `before/upload-03-again.proxy.jsonl`: 40 model calls each, 39 of them under 3 s. These are single small tool calls.
- The before AI log shows only hydration reads of the one live page (`pages/5248a97e38c9.md`) and no write (`references …` lines appear only on reads). The agent never wrote anything.
- Before had `recursion_limit = MAX_TURNS*2 = 120` (before image `deep_agents.py:510`) and no `ModelCallLimitMiddleware`. About 3 supersteps per call means 120 supersteps run out at about 40 calls.
- "마지막 도달 단계: search" is misleading. It is `max(counts, key=counts.get)` (`deep_agents.py:607`), so it names the **most-called** tool, not the last one. `search` dominated the 40 calls.

**Why an amendment loops on search.** The amendment says it amends "복무규정 v1.0 제5조". That base page does not exist in either stack because job 1 failed in both (before: dangling-link lint; after: INVALID_RESPONSE). The agent goes looking for it, and nothing in the environment lets it conclude "not there":

1. **Live search is exact-phrase.**
   - Spring wraps the whole query in quotes (`InternalWikiQueryService.java:178,190-192`) and runs `MATCH … AGAINST (… IN BOOLEAN MODE)` with ngram=2.
   - Read-only probes on the before DB: `"복무규정"` returns 8 chunks, `"복무규정 개정"` 1, `"복무규정 제5조 연차일수"` 0, `"연차유급휴가 20일 상향"` 0, `"연차 휴가 개정 경과규정"` 0. After DB: 14 / 3 / 0 / 0 / 0.
   - Natural multi-word queries return nothing.
   - The local FTS path was fixed for exactly this in D8 (`local.py:338-346`), but the live path is stricter than the bug that fix addressed.
2. **Sources are invisible to search.**
   - The staged source is a live-layer row (`spring.py:129-138`).
   - `FederatedVaultFS.search_chunks` keeps only `layer == "work"` rows from the local index (`federated.py:403-409`), so source chunks are dropped.
   - Live API results ignore `kind_filter` (`federated.py:413`). `path="sources/*"` therefore yields live wiki rows, which the glob filter then removes (`search.py:87-88`). Result: always 0.
   - Searching for words the agent just read in the source returns "없다". This contradicts the tool description ("범위 안의 원본문서와 위키를 … 검색한다", `search.py:217`).
   - Other documents' sources are never loaded at all.
3. **The empty result is a dead end.** `"`{query}`에 해당하는 것이 {scope} 범위에 없다."` (`search.py:98-99`) gives no hint (try one word, or stop).
4. **The instructions push for more searching, with no stop rule.**
   - "키워드를 바꿔 여러 번 부른다" (`guide.py:196-197`).
   - "아무것도 하지 않는 것은 … 이미 위키에 있을 때만 유효" (`guide.py:78-80`).
   - "겹치는 기존 페이지가 있는데도 … 3·4번을 제대로 하지 않은 것" (`guide.py:207-208`).
   - No rule says what to do when the document being amended is absent.

**MySQL evidence** (`performance_schema.events_statements_summary_by_digest`, search digest):
- before: 78 live searches over the whole session, 59 rows returned in total;
- after: 36 searches, 26 rows.
Most searches return 0 or 1 row.

**The after branch still has every part of this trap.** `search.py`, the federated search path and guide step 3 are unchanged versus develop. After survived only because of `ModelCallLimitMiddleware(25)`, the `TurnBudgetMiddleware` footer and `recursion_limit=250`:
- after job 3: 17 calls, 12 short;
- after job 9: 21 calls, 17 short.
These are the two highest short-call counts of all after uploads. The others: job 1: 6, job 2: 5, job 4: 7, job 5: 16, job 6: 8, job 7: 7, job 8: 5.

### Failure 3: before job 1 failed lint on a dangling `index.md` → `pages/d8f7b92e3c01.md`

Already addressed by `5a9b15f`: the gate rewrites a dangling link to the page whose title equals the link text, or unlinks it. Remaining opaque-value burdens are listed in §3. Two residual issues with the repair:
- The agent-facing `lint` still reports `dangling-link` as "반드시 고칠 것" (`lint.py:421-425,470-473`), while the new guide line says not to spend turns on it. The two contradict each other.
- If the repaired link is in `index.md` and gets unlinked, that line is no longer parsed by `parse_index_entries`. Spring replaces the whole index with `indexEntries` (`WikiTransformationApplier.java:332-334`), so the new page silently disappears from the index. Item 2 (server-side index) removes both issues.

---

## 1. Prioritized traps (most damaging first)

### 1. Agent-facing lint flags *legacy* footnotes of an edited live page as "반드시 고칠 것"; the agent "fixes" them by re-pointing them at the current document (provenance falsified)

**What the agent sees:**
- `lint.py:301-310`: every footnote whose name is not a loaded source becomes `unresolved-citation` (error). Only the current request's source is loaded (`lint.py:31-34` says so).
- `lint.py:529-532` (tool description) claims pages not touched this run are not checked. Once a page is touched, all of its old footnotes are checked.
- The report header (`lint.py:470-473`) plus `_ONE_EDIT_PER_PAGE` tells the agent to fix them all in one edit.
- The gate exempts exactly these footnotes via `_is_legacy_footnote` (`session.py:604-606, 659-684`), but the agent is never told.

**Probe output** (real `LintHandler`, live page citing `02-…md`, amendment source `03-…md` loaded, one correct new footnote added):
```
**반드시 고칠 것** — 각주 근거 오류는 2회까지만 고치고, 구조 오류(frontmatter, 각주 정의 누락·중복)는 횟수와 상관없이 고친다
**`index.md`** — 1건
- [missing-frontmatter] frontmatter가 없다
**`pages/c5917c7226cc.md`** — 2건
- [unresolved-citation] 각주 `^1`가 `02-hr-committee-minutes-2024-03.md`을 가리키는데 그런 원본문서가 없다
- [unresolved-citation] 각주 `^2`가 `02-hr-committee-minutes-2024-03.md`을 가리키는데 그런 원본문서가 없다
```

**Real damage, observed in the after stack's live wiki** (`/data/ajt/documents/wiki/ALL/pages`):
- `c5917c7226cc.md` was created from `02-hr-committee-minutes-2024-03.md` (job 2 log: `cites 16`). It now has **25/25 footnotes naming `03-service-rules-amendment.md`**. Job 3 log sequence: `cites 0` (read) → `cites 2` → `cites 6` → `cites 22` (6 new + 16 re-pointed).
- `00cf6d191421.md` (출장 관리 지침) was created from `04-business-trip-guide.md` (11 cites). It now has **20/20 naming `05-expense-faq.md`**. Job 5 log: `cites 9` → `cites 20`, and the second page edit comes right after the index edit, consistent with a lint-driven batch fix.
- The before stack's equivalent page `a35489bfcdc1.md` keeps mixed provenance (18× `04-…`, 9× `05-…`).
- Each such fix also costs an edit plus a lint round per touched page.

**Fix:** In `LintHandler._lint_citations`, skip (or demote to an info line "기존 각주 — 고치지 않는다") any footnote whose definition line exists verbatim in `fs.live_content(address)`. This is the same test as `_is_legacy_footnote`; move that helper into `wiki_mcp` so both use one function.

**Size:** ~25 lines plus 1 test (`test_lint_layers.py` covers only *untouched* pages, lines 149-167 and 270-290).

**Also:** the corrupted live pages need a data repair. Spring `document_refs` still lists the original docs, but the footnotes now lie.

### 2. `index.md` is a free-form agent output that the server regex-parses into a strictly validated contract field (Failure 1; also the source of Failure 3)

**What the agent sees:**
- The guide index spec (`guide.py:48-58`) demands an overview, counts, "핵심 내용" and "최근 변경" sections, with no line format.
- Spring keeps only `- [t](pages/id.md) — s` entries (`WikiIndex.java:17-27,68-74`) and replaces the whole index (`WikiTransformationApplier.java:332-334`). Everything else the agent writes is discarded.
- The parser accepts many shapes but emits `summary=None` for most (§0 probe). Spring rejects blank summaries.
- A page omitted from the agent's index vanishes from Spring's index, and its `wiki.summary` is never set (`WikiTransformationApplier.java:371`).
- Every run must also read and edit `index.md` (`guide.py:50,203`; `base.py:162,213,239`).
- Editing it triggers `missing-frontmatter` (item 6).
- Hallucinated keys in it caused Failure 3.

**Fix (server-side determinism, no contract change):** `build_response` generates `indexEntries` itself for every visible page (live plus work, minus removed/merged):
- `title` = DB/frontmatter title;
- `summary` = frontmatter `description` (`write.py:58-59` already stores it), falling back to `_default_description` (`write.py:203-213`), then the title;
- order = previous index order, then new pages.

Then remove index editing from the guide and the three instructions, and make `index.md` read-only to `edit`/`append` (or ignore agent edits). Stopgap: in `parse_index_entries`, fall back to the page description when summary is None, and append unlisted pages.

**Size:** full fix ~60-80 lines plus text deletions; stopgap ~15 lines. It removes 1-3 turns per run (read index, edit index, index frontmatter fix plus re-lint).

### 3. Live `search` is exact-phrase, its empty result gives no next step, and the guide says to keep varying keywords (Failure 2)

**Evidence:** §0 failure 2, points 1, 3 and 4 (`InternalWikiQueryService.java:178,190-192`; `search.py:98-99`; `guide.py:196-197`; probes and digest counts).

**Fix:**
- (a) Make live search term-based. Either drop `quotePhrase` in Spring (one line; boolean mode without quotes is OR-of-terms with relevance), or, on the AI side, have `FederatedVaultFS.search_chunks` re-query each whitespace term (≥2 chars) when the phrase search is short of `limit`, and merge.
- (b) Empty-result text: "검색은 낱말 단위다. 한 낱말로 다시 찾는다. 두 번 찾아도 없으면 그 내용은 위키에 없다 — 새로 만든다."
- (c) Guide step 3: replace "여러 번" with an explicit cap (for example, at most 3 searches).

**Size:**
- (a) Spring: 1 line, but needs the backend owner. AI side: ~25 lines, watch the query budget (`query_client.note_catalog_size`).
- (b) and (c): 2 lines.

### 4. `search` promises source search but cannot return sources in federated mode, and nothing tells the agent the amended base is missing (Failure 2)

**Evidence:**
- `federated.py:403-409` (source rows dropped);
- `federated.py:413` (live results ignore `kind_filter`) together with `search.py:87-88`, so `path="sources/*"` always returns 0;
- `search.py:217,226` (description lists `sources/*`);
- `guide.py:194-197` (step 2 "list", step 3 "search");
- only the current source is loaded (`lint.py:31-34`, `session.py:59-61`);
- `search(mode="list")` shows "원본문서 (1)" for a scope that has many.

**Fix:**
- Put the hydrated catalog straight into the instruction: page address, title, category and description per page, the category list, and the footnote file name of this source. The catalog is already in memory after `_hydrate_catalog`, so absence is visible without searching, and the keys to copy are right there.
- Change the `search` description to "위키 페이지 본문만 검색한다; 원본문서는 이번 작업의 문서 하나뿐이고 `read`로 읽는다."
- Add one guide line: "개정·후속 문서가 가리키는 원래 문서의 페이지가 목록에 없으면 찾지 말고 이 문서 내용으로 페이지를 만든다."

**Size:** ~30 lines (instruction builder needs `fs` catalog access in `routers/wiki.py`) plus 3 text lines. It also removes the `search(mode="list")` turn.

### 5. The guide lives behind a tool call, and the real system prompt is deepagents' foreign scaffolding that contradicts the toolset

**What the agent sees:**
- `system_prompt` is one Korean line (`deep_agents.py:539`).
- `create_deep_agent` appends `BASE_AGENT_PROMPT` (2,258 chars, English; `deepagents/graph.py:71,857-863`). It says "The user can see your responses" and "ask … followup". Before job 5 ended with "이어서 작업할 내용이 있으시면 말씀해 주세요" and did not report.
- `TodoListMiddleware` adds 1,370 chars about `write_todos`, which is excluded.
- `FilesystemMiddleware` (cannot be excluded: `_REQUIRED_MIDDLEWARE`, `graph.py:230-233`) adds 1,182 chars:
  - it advertises `ls/read_file/write_file/edit_file/glob/grep`, all excluded (`deep_agents.py:67-70`);
  - it says "All file paths must start with a /";
  - its large-tool-result eviction (any tool result ≥ 20,000 tokens ≈ 80,000 chars, `filesystem.py:831`, `TOOLS_EXCLUDED_FROM_EVICTION` does not include our tools) replaces the result with "read it with the read_file tool". That is a dead end: `read(path="pages/*")` may return up to 120,000 chars (`read.py:25`).
- The tool exclusion only filters tools, not prompt sections (`middleware/_tool_exclusion.py:45-64`).
- Every run spends model call #1 just to call `guide`. Proxy logs show call 1 at 0.8-1.4 s in every run.

**Fix:**
- Build with langchain `create_agent` directly. We already exclude subagents, todos, filesystem tools and the default summarizer. Pass `system_prompt=GUIDE_TEXT` (static) and the same middleware list (`_summarization_middleware`, retry, deadline, call limit, budget) plus `ToolStrategy(AgentReport)`. Drop the `guide` tool and the "guide를 먼저 불러" lines.
- Minimal alternative: `HarnessProfile(base_system_prompt=GUIDE_TEXT)`, `excluded_middleware` += `TodoListMiddleware`. The FS prompt remains in this variant.

**Size:** ~40 lines. Removes 1 turn per run and ~4.8K chars of contradictory system text. The guide moves into the cached system prefix.

### 6. The agent-facing lint and the gate disagree on what blocks (wasted rounds, wrong "structural" claims)

All of these are labelled "반드시 고칠 것" for the agent, but the gate does not block on them:
- **`index.md` `missing-frontmatter`.** Spring's index has no frontmatter, and `_lint_page` runs `_lint_frontmatter` on it (`lint.py:234`). The report header calls frontmatter errors structural, "횟수와 상관없이 고친다" (`lint.py:89,470-471`). The 2-round stop note even says "고치지 않으면 페이지가 반영되지 않는다" (`wiki_tools.py:82-86`). The gate ignores these codes for `index.md` (`session.py:52-56,600-603`). Confirmed by probe (above). Every run edits `index.md`, so every run gets this error and spends an edit plus a re-lint adding frontmatter that Spring throws away.
- **`uncited-source`.** Error in the report (`lint.py:437-445`), ignored by the gate (`session.py:597`). On a legitimate unchanged re-upload (FR-DOC-012) the agent is pushed to change something.
- **`dangling-link`.** Error in the report; the gate repairs it after `5a9b15f`.
- **Citation errors after 2 rounds.** Still "error"; the gate marks them.

**Fix:** One classifier for both. `LintHandler.run()` renders three groups: "막는 것" (gate-blocking only), "서버가 처리하는 것" (repairs/marks), and "참고". The session gate calls the same function, so an issue the gate would not block is never labelled must-fix. Also skip frontmatter checks for `index.md` in `_lint_page`.

**Size:** ~60-80 lines (move `assert_lint_clean`'s classification into `wiki_mcp/tools/lint.py`, pass `work_addresses` / live content).

### 7. Every tool requires an opaque `scope` argument the server already knows

**Evidence:**
- All 9 non-guide tools require `scope` (measured schemas: `search`, `read`, `create`, `edit`, `append`, `merge`, `delete`, `lint`). Example: `search.py:231`, `write.py:390-432`.
- `wiki_tools.py:51-56` binds the scope in a closure anyway. A mismatch returns "범위 'X'를 찾을 수 없다." (`write.py:363`), because `resolve_scope` looks up by exact key (`local.py:238-247`).
- The guide spends a section on scopes and `list_scopes` (`guide.py:36-37`). `list_scopes` is a whole tool for a value that is fixed per job.

**Fix:** In `_as_agent_tool` (`wiki_tools.py:102-118`), delete `scope` from `input_schema` and inject `scope_key` in `call`. Drop `list_scopes` from the agent toolset (keep it for the human MCP) and drop the guide's scope paragraph.

**Size:** ~15 lines.

### 8. The final step can fail or come out blank because of format/turn accounting the agent can't see

**Evidence:**
- `TurnBudgetMiddleware` says only "[남은 모델 호출 N회 / 상한 25회] 남은 횟수 안에 끝낸다." (`turn_budget.py:32-33`). The final `AgentReport` structured call is itself a model call. At 0 remaining the next call raises `ModelCallLimitExceededError` and the whole upload fails (`deep_agents.py:574-576`), even if every write and lint was done.
- The instructions say "마지막 답변으로 … 문장을 쓴다" (`base.py:164`) and never name the `AgentReport` tool.
- `AgentReport.summary` has no `min_length` (`deep_agents.py:169`).
- `/wiki-edits` sends `agentMessage=result.text.strip()` with no fallback (`routers/wiki.py:174`). A blank message means Spring `INVALID_RESPONSE` (`RestClientAiClient.java:274-276`).
- The fallback path uses `str(messages[-1].content)` (`deep_agents.py:621`). For block-list content this yields a Python list repr instead of text (`_text_of` exists at `:781`).

**Fix:**
- Budget note at ≤2 remaining: "다음 호출에서 `AgentReport`로 보고만 한다."
- On `ModelCallLimitExceededError` after writes, run the gate and synthesize the summary server-side from `pending_changes` titles instead of failing.
- `Field(min_length=1)`.
- Fallback for `agentMessage`.
- `_text_of` at `:621`.

**Size:** ~30 lines.

### 9. `edit` demands an exact `old_text` match with no recovery information

**Evidence:**
- `write.py:250-254`: the miss message is "오류: old_text와 일치하는 곳이 없다." with no candidates.
- The agent's copy drifts from the stored text because `_save` silently moves footnote blocks (`tidy_footnotes`, `write.py:307`).
- `read` output mixes a header and a `---` separator directly before the page's own frontmatter `---` (`read.py:120-138`), which invites copying header text into `old_text`.

**Fix:** On a miss, return the 1-3 closest lines (difflib) with line numbers. Optionally accept `old_text` matching after whitespace normalisation when it is unique.

**Size:** ~20 lines.

### 10. Glob `read` is advertised as the efficient way to see the wiki, but live bodies are lazy and come back empty

**Evidence:**
- `read.py:152-153` ("glob 읽기를 아끼지 말 것. 위키 전체를 한 번에 보는 게 …").
- In federated mode live pages are inserted with `""` bodies until `get()` (`federated.py:176-179`). `_batch` skips empty content: "N건 제외 — 개별로 읽는다" (`read.py:91-94,106-107`).
- A big glob over work pages can exceed the 80K-char eviction threshold (item 5).

**Fix:** Have `_batch` call `fs.get` per address (hydrates bodies) up to the budget, or remove the glob advice from the description.

**Size:** ~10 lines.

### 11. Contradictory or duplicated rule text across surfaces

- `LINT_FIX_RULE` and its variants appear in 6 places with drifting wording: instruction `base.py:163,215,240`; guide `guide.py:162,204-205`; lint description `lint.py:533-536`; report header `lint.py:470-471`; stop note `wiki_tools.py:82-86`.
- The final-reply rules appear twice (`base.py:164-176` ~700 chars; `deep_agents.py:169-174`).
- `delete` says "되돌릴 수단이 없다" (`delete.py:70`), while the guide says every change goes to a work layer first and can be rewritten freely (`guide.py:45-46`).
- `create`: "`category`는 기본값이 있지만 생략하면 대개 실패한다" (`write.py:381-383`), a schema default (`""`) that is a trap by design. `title` exists both as an argument and in frontmatter, two sources of truth (`write.py:236-239` uses the argument for the DB title; frontmatter can differ).
- Guide "질문에 답하기" (`guide.py:221-226`) is chatbot text, irrelevant to the editor. Its "제공된 문서에서 확인할 수 없음" can leak into reports.
- Every page write appends a citation boilerplate line (`write.py:326`). Every edit of an indexed page appends a "같이 손볼지 확인: index.md" nudge (`write.py:329-339`), which pushes yet another index edit.

**Fix:** Keep one copy of each rule (the system prompt / guide). Remove it from instructions, descriptions and reports. Make `category` required (or frontmatter-only). Drop the `title` argument (read from frontmatter). Delete the Q&A section. With item 2 done, drop the index nudge.

**Size:** text-only, ~-2 KB.

### 12. Footnote source name is an opaque exact value

**Evidence:**
- The name must equal the uploaded file name shown by `read` ("각주에 쓸 문서명", `read.py:126-127`), resolved by `find_source` (`references.py:125`, `lint.py:303`).
- A natural choice like the document's H1 ("복무규정 개정 공지") becomes `unresolved-citation` and, after 2 rounds, is permanently marked "(원문 확인 필요)".
- The name is split at the first comma (`references.py:76`), so a filename containing a comma cannot be cited.
- Two uploads with the same filename (jobs 3 and 9) are indistinguishable.
- Without a file name the fallback is `document-{id}` (`spring.py:134`), which the reply sanitizer strips and the `AgentReport` forbids, yet it must appear in public footnotes.

**Fix:** The lint message names the expected file name ("이 작업의 원본문서 이름은 `03-…md`다"). For an ingest with one staged source, the gate rewrites an unresolved name to that source when the location/quote is found in it.

**Size:** ~15-30 lines.

### 13. Smaller issues

- `relationChanges` only ever emits `add` for current links (`changes.py:222-239`), so removed links are never retracted.
- Page-number footnotes (`12쪽`) are never verified for parsed markdown (`page_count` 0, `lint.py:347-356`). This is a hole, not a trap.
- Category names must be reused exactly (`guide.py:69-71`). `CategoryRefs` creates a new category for any spelling variant (`changes.py:146-156`). The browse output shows categories only through pages, so empty Spring categories are invisible.

---

## 2. Fixed payload per turn and removable turns

Measured string lengths in characters (Python `len`, branch code):

| Payload | Chars | When |
| --- | --- | --- |
| Our system prompt line | ~50 | every call |
| deepagents `BASE_AGENT_PROMPT` | 2,258 | every call |
| `TodoListMiddleware` prompt (tool excluded) | 1,370 | every call |
| `FilesystemMiddleware` prompt (tools excluded) | 1,182 | every call |
| 10 tool descriptions + JSON schemas | 5,841 | every call |
| `AgentReport` structured-output schema | 747 | every call |
| Ingest instruction | 1,052 | every call (first user message) |
| Edit instruction (no history) | 876 + history | every call |
| Reconcile instruction (0 affected) | 514 + affected lines | every call |
| `guide` result (`GUIDE_TEXT`) | 6,304 + scope list | every call from turn 2 (tool result in history) |
| Turn-budget footer | 37 per tool result | accumulates |
| Write boilerplate (`write.py:326`) | ~50 per page write | accumulates |

Per-tool description+schema: lint 984, search 1,033, create 893, read 800, merge 536, delete 471, edit 459, append 359, list_scopes 181, guide 125.

Fixed payload from turn 2 is about 18.8K chars before any document or page text. About 4.8K of it is foreign scaffolding that contradicts the toolset, and about 2K is duplicated rule text.

Measured average input tokens per model call in after runs (`deepagents usage` log lines; this includes growing history):

| Job | Avg input tokens per call |
| --- | --- |
| 1 | 23.4K |
| 2 | 16.9K |
| 3 | 22.5K |
| 4 | 19.3K |
| 5 | 27.3K |
| 6 | 23.3K |
| 7 | 24.7K |
| 8 | 19.3K |
| 9 | 22.7K |
| 10 | 31.3K |

Turns a structural change removes:

| Step | Turns | Change |
| --- | --- | --- |
| `guide` call | 1 every run | guide text in the system prompt (item 5) |
| `search(mode="list")` | ~1 | catalog plus footnote file name in the instruction (item 4) |
| `read` of the source | 1 | inline the source in the instruction; it is ≤ ~36K chars by the size ceiling (`limits.py`) and sits in history after the read anyway, so token cost is the same |
| `read index.md` + `edit index.md` | 1-2 | server-generated index (item 2) |
| `index.md` frontmatter fix + re-lint | 2 every run that edits the index | item 2 or item 6 |
| Legacy-footnote fix round | 1 edit + 1 lint per touched existing page | item 1 |
| Amendment search loop | after job 9 used 17 short calls of 21 | items 3 and 4 |
| Explicit final `lint` call (optional) | 1 | append page-scoped blocking lint items to each write result |

Proxy logs show 4-7 short (<3 s) calls before the first long write call in every after upload. Items 2, 4 and 5 target exactly those.

---

## 3. Every opaque value the agent must reproduce

| Value | Where the agent must copy it | Strict check | Status |
| --- | --- | --- | --- |
| Page key `pages/{12hex}.md` in body links | `create` result, `search`/`list` output | lint `dangling-link` (error) | Repaired by gate (`5a9b15f`) via title match or unlink. The agent-facing lint still says must-fix (item 6). |
| Page key in `index.md` links | same | dangling-link; `parse_index_entries` drops unknown keys | Removed by item 2. |
| Page key as tool `path` (`edit/append/merge/delete/read`) | same | "`x`를 찾을 수 없다." (`write.py:247,270,279,289`, `read.py:65`) | No repair. Fix: resolve a unique title or list near matches in the error. |
| `scope` argument (9 tools) | instruction text | "범위 'X'를 찾을 수 없다." | Item 7: inject server-side. |
| Footnote source name (upload file name) | `read` header | `unresolved-citation`, then marked after 2 rounds | Item 12. |
| Footnote location text | source headings | `citation-location-not-found` (lenient word match, `lint.py:358-368`) | OK. |
| Category name | `search(mode="list")` page groups | exact-name map, else a new category (`changes.py:146-156`) | Drift risk only. Put the category list in the instruction (item 4). |
| `old_text` for `edit` | page body | exact unique match (`write.py:250-254`) | Item 9. |
| `merge.into` / `absorbed` addresses | listings | "찾을 수 없는 페이지" | Same as tool `path`. |
| Spring `wikiId` | never shown to the agent | n/a | Good: mapped server-side (`federated.py:166-175`, `changes.py:47-64`). |
| Final report | `AgentReport` tool call | Spring rejects a blank summary / agentMessage | Item 8. |
