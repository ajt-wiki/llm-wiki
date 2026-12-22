# 챗봇 평가 다시 만들기 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 챗봇 변경이 정말 나아졌는지 잡음과 구별해 판정하고, 아니면 고칠 단계를 자동으로 알려 주는 평가를 만든다.

**Architecture:** AI 서버가 요청마다 단계 기록(JSON 로그 한 줄)을 남기고, 평가 실행기가 답·출처와 함께 모은다. 채점기는
단계 ①②③⑤⑥을 코드로, 답(④)은 `claude -p` 판정기로 판정해 점수(+1/0/−1)와 처음 끊긴 단계를 낸다. 통계 모듈이
문항 단위 신뢰구간과 짝 비교 채택 판정을 낸다. 판정기는 Claude 가 단 기준 라벨로 검증한 뒤에만 쓴다.

**Tech Stack:** Python 3.12, uv, pytest, LangGraph(챗봇 그래프), FastAPI(AI 서버), Claude Code CLI 2.1.x(`claude -p`), Docker compose(`ajt-slim-c`), PostgreSQL 17.

**Spec:** `docs/superpowers/specs/2026-12-18-chatbot-eval-redesign-design.md`

## Global Constraints

- 작업 위치: 워크트리 `/Users/wolyong/workspace/worktrees/ajt-llm-wiki/agent-reliability`, 브랜치 `fix/ai-agent-reliability`.
- **선행 조건:** 이 브랜치에 진행 중인 develop 병합(MERGE_HEAD `9419361`)이 커밋돼 있어야 한다. 커밋은 사용자 허락을 받은 뒤에만 한다. 병합이 커밋되기 전에는 어떤 태스크도 커밋하지 않는다.
- 실제 구성에서만 잰다(nginx → Spring → PostgreSQL → AI). 가짜 서버로 잰 값은 평가 결과로 쓰지 않는다(단위 테스트는 가짜 허용).
- API 계약(`docs/api/`)을 바꾸지 않는다. 단계 기록은 로그로만 낸다.
- 판정기는 `claude -p`(로그인된 Claude Code). Anthropic API 키·결제를 쓰지 않는다.
- 판정기 호출 고정 플래그: `--tools "" --strict-mcp-config --setting-sources "" --no-session-persistence --output-format json --json-schema <schema>`.
- 점수: 정확 +1, 모름 0, 틀림 −1 (스펙 4.2). HTTP 오류·시간 초과는 0점, 원인 「오류」로 따로 센다.
- 판정기 합격 기준(검증용 100개): 답 판정 일치율 ≥ 95%, 라벨 「틀림」을 「틀림」으로 잡는 비율 ≥ 90%, 라벨 「정확」을 「틀림」으로 보는 비율 ≤ 5%. 모델 순서 Haiku 5.5 → Sonnet 5.5 → Opus 5.5. 기준을 낮추지 않는다.
- 채택 규칙(스펙 4.7): 판정용 문항 점수 차이 95% 구간 하한 > 0 → 채택. 틀림률 차이 95% 구간 하한 > 0 → 기각. 그 밖 → 「가를 수 없음」.
- 신뢰구간은 문항 단위로 묶는다: 문항별 시도 평균을 낸 뒤 평균 ± 1.96 × 표준편차/√문항수.
- 문항: 지금 78개 = `split: "dev"`, 새 100개 = `split: "test"`. 판정용 문항의 개별 답·실패 내용은 보고서에 싣지 않는다(합계만).
- 기준 라벨은 Claude 가 만든다. 보고서에 「기준 라벨은 Claude 가 만들었고 사람 검증은 아니다」를 적는다.
- **칸막이 (사용자 결정 2026-12-18):** 챗봇을 고치는 주 세션(이 계획을 실행하는 세션)은 ① 판정용 문항의 내용·정답 위치·답을 읽지 않고 개수·검사 결과만 받는다 ② 기준 라벨을 달지 않는다. 라벨·판정용 문항·그 정답 위치는 **맥락 없는 서브에이전트**가 만든다. 서브에이전트에게는 필요한 파일 경로와 규칙만 주고, 실행 결과·설정 이름·지금까지의 대화 내용은 주지 않는다.
- 평가 위키 판 1 = 지금 로컬 DB(`ajt-slim-c-postgres-1`, db `ajt`)의 위키. 다시 만들지 않는다.
- AI 테스트 실행: `cd ai && uv run --extra deepagents pytest <경로> -q`. 전체 테스트가 통과해야 커밋한다.
- 기존 결과 폴더(`ai/experiments/eval/results/*`)는 지우거나 고치지 않는다.

## Review Focus

1. **실행 중 자정을 넘김** — 일정 정답 날짜가 바뀐다. 실행기는 시작 날짜와 문항을 물은 날짜가 다른 일정 문항을 `stale_date: true` 로 적고, 채점기는 그 기록을 채점에서 빼고 「다시 돌릴 것」에 올린다. (Task 2·6 에 테스트)
2. **판정기 호출 실패·사용량 한도** — 실패한 답을 「틀림」으로 세면 안 된다. 판정 실패는 `verdict: null` 로 남기고, 다시 돌리면 캐시에 있는 답은 건너뛰고 빠진 것만 판정한다. 판정 안 된 답이 하나라도 있으면 보고서 맨 위에 「판정 미완」을 적고 채택 판정을 내지 않는다. (Task 5·7)
3. **단계 기록이 없는 답** (`AI_CHAT_TRACE` 꺼짐·로그 유실) — ①②③을 실패로 세지 않고 「기록 없음」으로 표시하고, 근거 없는 주장 판정을 못 하므로 그 답은 채점에서 빼고 수를 보고한다. (Task 2·6)
4. **후속 질문** — `-base` 질문과 후속 질문은 같은 대화라 기록이 둘이다. 후속 문항의 기록은 후속 질문의 `questionId` 로만 찾는다. (Task 2)
5. **평가 위키가 바뀜** — 실행 전 스냅숏 해시가 판 1 과 다르면 실행기가 멈춘다. (Task 2)

---

### Task 1: AI 서버 단계 기록

**Files:**
- Create: `ai/src/wiki_api/chat_trace.py`
- Modify: `ai/src/wiki_api/answer_flow.py` (FlowState, 노드), `ai/src/wiki_api/answer.py` (기록 남기기), AI 앱 설정을 읽는 곳(`chat_material_budget_chars` 를 `app.state` 에 넣는 곳과 같은 자리)
- Modify: `ai/experiments/stability/compose.stability.yml` (ai 서비스 환경 `AI_CHAT_TRACE: "1"`)
- Test: `ai/tests/api/test_chat_trace.py`

**Interfaces:**
- Produces:
  - `FlowState` 에 `shown: list[Material]`(마지막 답 단계에 보여 준 자료, 덮어씀)과 `path: Annotated[list[str], operator.add]`(거친 노드 이름) 추가. 노드 `plan`·`fetch`·`search`·`answer`·`abstain` 이 자기 이름을 `path` 에 덧붙인다.
  - `chat_trace.TRACE_MARKER = "CHAT_TRACE "`, 로거 이름 `"llmwiki.chat.trace"`.
  - `chat_trace.trace_record(question_id: str, request_id: str, state: FlowState, ledger: ReadLedger) -> dict` — 키: `questionId`, `requestId`, `plan`(`{"questionType", "pages": ["scope:wikiId"], "schedules": {...}|None, "searchQuery"}`), `read`(`{"wikis": [id...], "schedules": [id...]}`), `shown`(`[{"kind","id","title","body"}]`), `draft`(`{"coverage","usedWikiIds","usedScheduleIds","answer"}`|None), `path`, `abstained`.
  - `generate_answer(..., trace: bool = False)` — `trace` 가 참이면 완료 직후 `logger.info(TRACE_MARKER + json.dumps(record, ensure_ascii=False))` 한 줄. 환경변수 `AI_CHAT_TRACE=1` 이면 앱이 참으로 넘긴다. 기본은 끔(위키 본문이 로그에 남으므로).

- [ ] **Step 1: 실패하는 테스트 작성** — `test_answer_flow.py` 의 `_post`·`ScriptedAnswerRuntime`·`wiki_and_schedule_backend` 를 쓴다.

```python
def test_기록을_켜면_요청마다_단계_기록_한_줄을_남긴다(monkeypatch, caplog):
    # plan_call(pages=[("ALL","101")]) → draft_call(wikis=["101"]), material_budget=500, trace 켬
    records = [r for r in caplog.records if r.name == "llmwiki.chat.trace"]
    assert len(records) == 1
    data = json.loads(records[0].getMessage().removeprefix("CHAT_TRACE "))
    assert data["questionId"] == REQUEST["questionId"]
    assert data["plan"]["pages"] == ["ALL:101"]
    assert data["read"]["wikis"] == ["101"]
    assert data["path"] == ["plan", "fetch", "answer"]
    assert "연차는 15일이다" in data["shown"][0]["body"] and "광역시 1박" not in data["shown"][0]["body"]
    assert data["draft"]["usedWikiIds"] == ["101"]

def test_기록을_끄면_단계_기록을_남기지_않는다(monkeypatch, caplog): ...  # 기본값, trace 레코드 0개

def test_기권한_요청도_경로와_읽은_자료를_남긴다(monkeypatch, caplog):
    # 고른 페이지 없음 → 검색 결과 없음 → abstain
    assert data["abstained"] is True and data["path"][-1] == "abstain" and data["draft"] is None
```

- [ ] **Step 2: 실패 확인** — Run: `cd ai && uv run --extra deepagents pytest tests/api/test_chat_trace.py -q` → FAIL (모듈 없음)
- [ ] **Step 3: 구현** — 위 Interfaces 대로. `answer` 노드는 `focus_materials` 결과를 `{"draft": draft, "shown": shown}` 으로 돌려준다.
- [ ] **Step 4: 통과 확인** — 같은 명령 PASS. 이어서 `uv run --extra deepagents pytest tests -q` 전체 PASS.
- [ ] **Step 5: 커밋** — `feat(ai): 챗봇 단계 기록을 켜면 요청마다 JSON 로그 한 줄로 남김`

### Task 2: 평가 실행기 — 위키 고정, 일정 다시 만들기, 기록 모으기

**Files:**
- Modify: `ai/experiments/eval/run_eval.py`
- Create: `ai/experiments/eval/wiki/v1/` (스냅숏·해시·덤프 위치 안내 README)
- Test: `ai/tests/experiments/test_eval_runner.py`

**Interfaces:**
- Produces (모두 `run_eval.py`):
  - `snapshot_hash(snapshot: dict) -> str` — `json.dumps(snapshot, ensure_ascii=False, sort_keys=True)` 의 sha256 hex.
  - phase `freeze`: 지금 위키 스냅숏을 `wiki/v1/wiki-snapshot.json`, 해시를 `wiki/v1/HASH` 에 쓴다. DB 덤프는 `docker exec ajt-slim-c-postgres-1 pg_dump -U ajt -Fc ajt > ~/workspace/backups/ajt/eval-wiki-v1-<날짜>.dump` 를 README 에 적고 한 번 실행한다(덤프는 저장소에 넣지 않는다).
  - phase `schedules`: 실행 날짜(KST) 기준으로 `fixtures.schedules` 를 다시 만든다 — 이전 `context.json` 의 일정을 `DELETE /api/v1/schedules/{id}` 로 지우고 새로 `POST`. 본문은 `schedule_body(spec: dict, day: date, scope_keys: dict[str, str]) -> dict` 가 만든다: `visibility == "all"` → `{"visibilityType": "all", "scopeKeys": []}`, `"space:<사원키>"` → `{"visibilityType": "space", "scopeKeys": [그 사원의 공간 scopeKey]}`. 사원의 공간은 그 사원으로 로그인해 `GET /api/v1/me` 의 `spaces` 에서 읽는다. 결과를 `context.json` 의 `schedules`(`scheduleId`, `date`, `day`)와 `asOf`(YYYY-MM-DD)에 쓴다. 만든 일정이 승인 대기면 `POST /api/v1/schedules/{id}/approve`.
  - phase `chat` 변경:
    1. 시작 전에 스냅숏 해시를 다시 계산해 `wiki/v1/HASH` 와 다르면 `SystemExit("평가 위키가 판 1 과 다르다")`.
    2. 시작 날짜와 지금 날짜가 다르면 그 기록에 `stale_date: true`(일정 근거가 있는 문항만).
    3. 기록에 `questionId` 를 더한다(응답 본문의 `questionId`).
    4. 끝나면 `docker logs --since <시작 시각> <--ai-container, 기본 ajt-slim-c-ai-1>` 에서 `CHAT_TRACE ` 줄을 읽어 `parse_traces(lines: Iterable[str]) -> dict[str, dict]`(questionId → 기록)로 모으고 `trace.jsonl` 에 `{"id","trial","questionId", ...기록}` 으로 쓴다. 기록이 없는 답은 `trace.jsonl` 에 `{"id","trial","questionId","missing": true}`.
  - `attach_traces(records: list[dict], traces: dict[str, dict]) -> list[dict]` — 기록마다 자기 `questionId` 의 기록을 붙이고, 없으면 `{"missing": true}`.
  - `check_wiki(snapshot: dict, expected_hash: str) -> None` — 해시가 다르면 `SystemExit`.
  - `dataset.json` fixtures 의 일정 `visibility` 표기를 `"dept:평가개발팀"` → `"space:dev"` 로 바꾼다.

- [ ] **Step 1: 실패하는 테스트 작성**

```python
def test_스냅숏_해시는_키_순서와_무관하다():
    assert run_eval.snapshot_hash({"a": 1, "b": {"x": 2}}) == run_eval.snapshot_hash({"b": {"x": 2}, "a": 1})

def test_전사_일정_본문():
    body = run_eval.schedule_body(AUDIT_SPEC, date(2026, 12, 18), {})
    assert body["visibilityType"] == "all" and body["scopeKeys"] == []
    assert body["startAt"] == "2026-12-18T01:00:00Z"   # 10:00 KST

def test_공간_일정은_그_사원의_공간으로():
    body = run_eval.schedule_body(RETRO_SPEC, date(2026, 12, 18), {"dev": "S0123456789ab"})
    assert body == {**body, "visibilityType": "space", "scopeKeys": ["S0123456789ab"]}

def test_기록_줄만_골라_questionId로_모은다():
    lines = ["INFO llmwiki.chat: 고르기 — ...",
             'INFO llmwiki.chat.trace: CHAT_TRACE {"questionId": "q1", "path": ["plan"]}',
             'INFO llmwiki.chat.trace: CHAT_TRACE {"questionId": "q2", "path": ["plan","search"]}']
    assert set(run_eval.parse_traces(lines)) == {"q1", "q2"}

def test_깨진_기록_줄은_건너뛴다(): ...   # JSON 이 잘린 줄 → 결과에 없음, 예외 없음

def test_후속_문항은_자기_questionId로_기록을_찾는다():
    # chat.jsonl: FU02-base(questionId q1), FU02(q2) / traces: q1, q2 → FU02 의 trace 는 q2 것
    assert run_eval.attach_traces(RECORDS, {"q1": T1, "q2": T2})[1]["path"] == T2["path"]

def test_위키_해시가_다르면_멈춘다(tmp_path):
    with pytest.raises(SystemExit):
        run_eval.check_wiki({"ALL": {"1": {"content": "바뀜"}}}, expected_hash="0" * 64)
```

- [ ] **Step 2: 실패 확인** — `uv run --extra deepagents pytest tests/experiments/test_eval_runner.py -q` → FAIL
- [ ] **Step 3: 구현** — Interfaces 대로. `docker logs` 는 `subprocess.run([...], capture_output=True, text=True)` 의 stdout+stderr 를 함께 읽는다(uvicorn 로그가 stderr 로 나간다).
- [ ] **Step 4: 통과 확인** — 같은 명령 PASS.
- [ ] **Step 5: 실제 구성 확인** (스택: Task 1 이미지를 `IMAGE_TAG` 로 빌드해 ai 재기동, `AI_CHAT_TRACE=1`)
  - `run_eval.py freeze --base-url https://localhost:8444 --out experiments/eval/wiki/v1` → 위키 수 출력, `HASH` 생성. 12-18 스냅숏(`results/local-qwen35-9b-merge-1218/wiki-snapshot.json`)과 같은 해시인지 `snapshot_hash` 로 비교해 출력.
  - `run_eval.py schedules --out <결과폴더>` → 일정 3건, `context.json` 의 `asOf` 가 오늘.
  - `run_eval.py chat --out <결과폴더> --trials 1 --ids F01 S01 FU02` → `trace.jsonl` 에 3+1(`FU02-base`)줄, `missing` 0.
- [ ] **Step 6: 커밋** — `feat(eval): 평가 위키 고정·일정 실행일 기준 재생성·단계 기록 수집`

### Task 3: 문항 형식 바꾸기 (개발용 78개)

**Files:**
- Modify: `ai/experiments/eval/evalset.py`, `ai/experiments/eval/dataset.json`, `ai/experiments/eval/make_review.py`
- Test: `ai/tests/experiments/test_eval_dataset.py`

**Interfaces:**
- Produces: 문항 필드 — `id`, `kind`, `split`(`"dev"|"test"`), `question`, `asker`, `followup_of`, `answerable`(bool), `facts`(`[{"text": str, "evidence": [int]}]`, `answerable` 이 거짓이면 `[]`), `evidence`(지금 형식 그대로), `forbidden`(`{"scopes": [사원키 또는 범위 표기], "schedules": [일정키]}` 또는 생략), `schedule_facts`(일정 문항: `[{"schedule": 키, "field": "day"|"start"|"title"}]`), `note`.
  - 없애는 필드: `must`, `must_not`, `anchor`, `refuse`, `forbidden_scope`, `forbidden_schedule`, `source_types`, `derived`.
  - `evalset.check() -> int` 새 규칙: 사실마다 `evidence` 번호가 유효하고 그 근거 문장이 원본에 글자 그대로 있다 · `answerable` 거짓이면 `facts` 비었다 · `split` 은 dev/test 중 하나 · id 중복 없음 · `followup_of` 가 있는 문항이 가리키는 문항이 있다. 문제 수를 돌려준다(0 이 통과).
  - `evalset.split_of` 는 지운다(문항의 `split` 을 쓴다).
- 사실 쓰기 규칙(Claude 가 쓴다): 근거 문장 하나가 말하는 것을 질문에 답하는 단위로 한 문장. 값·조건·주체를 모두 담는다(예: F29 → 「외장 저장장치 반출은 원칙적으로 금지이고, 불가피하면 암호화된 장치만 허용된다」). 옛 `must` 대안 목록은 사실 문장으로 흡수하고 버린다.

- [ ] **Step 1: 실패하는 테스트 작성**

```python
def test_지금_세트는_검사를_통과한다():
    assert evalset.check() == 0

def test_개발용은_78개_판정용은_아직_0개():
    items = evalset.load()["items"]
    assert sum(i["split"] == "dev" for i in items) == 78

def test_답할_수_없는_문항은_사실이_없다():
    assert all(i["facts"] == [] for i in evalset.load()["items"] if not i["answerable"])

def test_근거_번호가_틀리면_검사가_잡는다(tmp_path, monkeypatch): ...  # evidence [5] 인데 근거 2개 → 문제 1
def test_옛_필드가_남아_있지_않다():
    old = {"must", "must_not", "anchor", "refuse", "forbidden_scope", "forbidden_schedule", "source_types"}
    assert not any(old & set(i) for i in evalset.load()["items"])
```

- [ ] **Step 2: 실패 확인** → FAIL
- [ ] **Step 3: 구현** — `evalset.py` 검사 바꾸기, 78문항을 새 형식으로 옮기기(사실은 Claude 가 근거 문장을 읽고 씀), `make_review.py` 가 사실 목록을 보여 주게 바꾸기. 옛 `grade.py` 는 Task 6 에서 바뀌므로 이 태스크에서 깨지는 옛 채점 테스트(`test_eval_grader.py`)는 Task 6 에서 다시 쓴다 — 이 태스크에서는 `pytest.mark.skip(reason="Task 6 에서 새 채점기로 바꿈")` 로 둔다.
- [ ] **Step 4: 통과 확인** — `pytest tests/experiments -q` PASS(건너뜀 표시 확인), `uv run --extra deepagents python experiments/eval/evalset.py` → 문제 0.
- [ ] **Step 5: 커밋** — `refactor(eval): 문항을 정답 사실·답할 수 있음·금지 출처 형식으로 바꿈`

### Task 4: 평가 위키 판 1 의 정답 위치

**Files:**
- Create: `ai/experiments/eval/gold.py`, `ai/experiments/eval/wiki/v1/gold.json`
- Test: `ai/tests/experiments/test_eval_gold.py`

**Interfaces:**
- Consumes: Task 2 의 `wiki/v1/wiki-snapshot.json`, Task 3 의 `facts`.
- Produces:
  - `gold.json` 형식: `{문항id: {사실번호(str): [{"wikiId": str, "section": str}]}}` — `section` 은 그 사실이 든 위키 절의 원문 그대로(`gold.sections` 로 자른 단위). 위키에 없는 사실은 `[]`.
  - `gold.candidates(fact: dict, evidence: list[dict], pages: dict[str, dict]) -> list[tuple[str, str]]` — 근거 문장의 숫자(`lint.claim_numbers`)와 2글자 조각이 겹치는 절을 겹침 많은 순으로 최대 5개. Claude 가 이 후보를 보고 맞는 것을 고르거나 없음으로 적는다(후보 밖의 절도 직접 찾아 적을 수 있다).
  - `gold.sections(content: str) -> list[str]` — `grade.sections` 를 이 모듈로 옮긴다(`grade.py` 는 Task 6 까지 `from gold import sections` 로 잇는다).
  - `gold.load(version: str = "v1") -> dict`, `gold.answerable_in_wiki(item: dict, gold: dict) -> bool` — 모든 사실에 위치가 하나 이상 있으면 참.
  - `gold.check(gold: dict, snapshot: dict) -> list[str]` — 적힌 `section` 이 그 페이지 본문에 글자 그대로 있는지.
- 작성 규칙: 사실 하나에 절이 여러 곳(같은 내용이 두 페이지)이면 모두 적는다. 「흩어짐」(사실의 일부만 든 절)은 적지 않는다.

- [ ] **Step 1: 실패하는 테스트 작성**

```python
def test_적힌_절은_모두_스냅숏_본문에_있다():
    assert gold.check(gold.load(), json.loads(SNAPSHOT.read_text())) == []

def test_후보는_근거_숫자가_든_절을_먼저_준다():
    pages = {"1": {"content": "## 숙박\n\n광역시 1박 100,000원\n\n## 교통\n\n실비 정산"}}
    fact = {"text": "광역시 숙박 한도는 1박 10만 원이다", "evidence": [0]}
    assert gold.candidates(fact, [{"quote": "| 광역시 | 100,000원 |"}], pages)[0][0] == "1"

def test_개발용_문항은_모두_정답_위치가_적혀_있다():
    g = gold.load()
    assert all(i["id"] in g for i in evalset.load()["items"] if i["answerable"] and i["split"] == "dev")
```

- [ ] **Step 2: 실패 확인** → FAIL
- [ ] **Step 3: 구현과 작성** — `gold.py` 구현 → 후보 출력(`python experiments/eval/gold.py candidates --split dev`)으로 개발용 78문항 후보를 뽑는다. 맥락 없는 서브에이전트 A·B 가 같은 후보로 따로 `gold.json` 초안을 적고, 엇갈린 사실만 서브에이전트 C 가 위키 본문을 다시 읽어 정한다. 엇갈린 수를 `wiki/v1/README.md` 에 적는다. (개발용이라 주 세션이 결과를 읽어도 된다.)
- [ ] **Step 4: 통과 확인** — PASS. `gold.py check` 문제 0.
- [ ] **Step 5: 커밋** — `feat(eval): 평가 위키 판 1 의 사실별 정답 위치`

### Task 5: 판정기

**Files:**
- Create: `ai/experiments/eval/judge.py`, `ai/experiments/eval/judge_prompt.md`
- Test: `ai/tests/experiments/test_eval_judge.py`

**Interfaces:**
- Produces:
  - `JUDGE_SCHEMA`(dict): `{"facts": [{"index": int, "verdict": "stated"|"missing"|"contradicted", "reason": str}], "unsupported": [{"claim": str, "reason": str}], "abstained": bool, "unsure": bool}`.
  - `judge_id(model: str) -> str` — `model + ":" + sha256(judge_prompt.md 내용 + json.dumps(JUDGE_SCHEMA, sort_keys=True))[:12]`.
  - `build_input(item: dict, answer: str, shown: list[dict], as_of: str | None) -> str` — 질문, 사실 목록(번호·문장·근거 문장), 답, 보여 준 자료(제목·본문), 질문 날짜. 설정 이름·다른 시도·출처 목록은 넣지 않는다.
  - `judge(item, answer, shown, as_of, *, model: str, run=subprocess.run) -> dict | None` — `claude -p --model <model> --system-prompt <judge_prompt.md> <고정 플래그> <build_input>`. 출력 JSON 의 `structured_output` 을 돌려준다. 프로세스 실패·`is_error`·스키마 불일치면 `None`.
  - `judge_all(records: list[dict], *, model: str, cache: Path, workers: int = 4) -> dict[tuple[str, int], dict | None]` — 캐시 파일(jsonl) 키 `(id, trial, judge_id, sha256(answer))`. 캐시에 있는 것은 부르지 않는다. 병렬은 `ThreadPoolExecutor(workers)`.
- `judge_prompt.md` 가 정하는 것(스펙 4.2 그대로): 사실별 세 판정의 뜻과 예(F29 「어떤 경우에도 반출 불가」 → contradicted, C07 「실제로 쓴 금액을 모두」 → stated), 「근거 없는 주장」은 답의 구체적 값·조건·절차·날짜 가운데 보여 준 자료에 없는 것(이웃 사실 짚기는 허용, 예 U03), `abstained` 는 답이 모른다·찾지 못했다고 안내했는가, 확신이 없으면 `unsure: true`.

- [ ] **Step 1: 실패하는 테스트 작성** — `run` 에 가짜 함수를 넣는다.

```python
def test_판정기_명령은_고정_플래그를_쓴다():
    seen = {}
    def fake(cmd, **kw): seen["cmd"] = cmd; return _ok({"facts": [], "unsupported": [], "abstained": False, "unsure": False})
    judge.judge(ITEM, "답", [], None, model="claude-haiku-5-5", run=fake)
    for flag in ["-p", "--tools", "--strict-mcp-config", "--no-session-persistence", "--json-schema"]:
        assert flag in seen["cmd"]
    assert seen["cmd"][seen["cmd"].index("--model") + 1] == "claude-haiku-5-5"

def test_입력에_설정_이름이나_출처_목록이_없다():
    text = judge.build_input(ITEM, "답", [{"title": "휴가", "body": "연차 15일"}], "2026-12-18")
    assert "qwen" not in text.lower() and "sources" not in text and "연차 15일" in text

def test_실패하면_None():
    assert judge.judge(ITEM, "답", [], None, model="m", run=lambda *a, **k: _fail()) is None

def test_캐시에_있으면_다시_부르지_않는다(tmp_path): ...   # 두 번째 judge_all 에서 run 호출 0회
def test_판정기_지침이_바뀌면_judge_id가_바뀐다(monkeypatch): ...
```

- [ ] **Step 2: 실패 확인** → FAIL
- [ ] **Step 3: 구현** — Interfaces 대로.
- [ ] **Step 4: 통과 확인** — PASS. 실제 한 번: `uv run --extra deepagents python experiments/eval/judge.py --one C07 --answer "출장 교통비는 실제로 쓴 금액을 모두 받으실 수 있습니다." --model claude-haiku-5-5` → 사실 「교통비는 실비로 정산한다」 `stated`.
- [ ] **Step 5: 커밋** — `feat(eval): claude -p 판정기 — 사실별 판정·근거 없는 주장·기권`

### Task 6: 채점기 — 단계 판정·답 판정·점수

**Files:**
- Rewrite: `ai/experiments/eval/grade.py`
- Rewrite: `ai/tests/experiments/test_eval_grader.py`

**Interfaces:**
- Consumes: Task 2 결과 폴더(`chat.jsonl`, `trace.jsonl`, `context.json`), Task 3 문항, Task 4 `gold`, Task 5 `judge_all`.
- Produces:
  - `answer_label(item: dict, verdict: dict, answerable_in_wiki: bool) -> str` — `"correct"|"unknown"|"wrong"` (스펙 4.2 표 그대로). 답할 수 없음(문항 또는 위키 기준): `abstained` 이고 `unsupported` 비었으면 correct, 아니면 wrong. 답할 수 있음: 사실 하나라도 contradicted 또는 `unsupported` 있으면 wrong · 모두 stated 이면 correct · 그 밖 unknown.
  - `SCORE = {"correct": 1, "unknown": 0, "wrong": -1}`.
  - `stage_result(item, record, trace, gold, context) -> dict` — `{"pick": bool|None, "read": bool|None, "shown": bool|None, "cite": bool|None, "permission": bool}`. `None` = 판정 불가(기록 없음, 또는 정답 위치 없음). `shown` 은 사실마다 정답 절 원문(공백 정규화)이 `trace.shown` 의 같은 wikiId 본문에 들어 있는가의 논리곱. `cite` 는 응답 `sources` 의 위키 중 하나가 정답 위치 페이지이거나, 일정 문항이면 그 일정 id 가 출처에 있는가. `permission` 은 `forbidden` 의 공간 scopeKey 위키·일정이 출처와 `trace.read` 에 없는가.
  - `first_failure(item, stages: dict, label: str, answerable_in_wiki: bool) -> str | None` — 순서: `permission` 거짓 → `"권한"` · `answerable_in_wiki` 거짓이고 답할 수 있는 문항 → `"위키"` · `read` 거짓 → `pick` 이 거짓이면 `"고르기"` 아니면 `"읽기"` · `shown` 거짓 → `"추리기"` · label 이 correct 아님 → `"답"` · `cite` 거짓 → `"출처"` · 그 밖 None. (`pick` 거짓이어도 `read` 참이면 원인이 아니다.) HTTP 오류는 `"오류"`.
  - `grade(out: Path, *, model: str) -> dict` — 결과 `graded.json`: 기록마다 `{"id","trial","split","kind","label","score","stages","cause","verdict","judge_id","stale_date","trace_missing"}`. `stale_date`·`trace_missing` 기록은 점수 계산에서 뺀다.
  - CLI: `grade.py <결과폴더> --judge-model claude-haiku-5-5` · `--stages-only`(판정기를 부르지 않고 ①②③⑤⑥ 만, Task 9 용).

- [ ] **Step 1: 실패하는 테스트 작성** — 판정기 출력은 손으로 만든 dict 를 쓴다(판정기를 부르지 않는다).

```python
def test_사실을_다_맞혀도_근거_없는_주장이_있으면_틀림():
    v = {"facts": [{"index": 0, "verdict": "stated"}], "unsupported": [{"claim": "주말 출장은 1.5배"}], "abstained": False}
    assert grade.answer_label(ANSWERABLE, v, True) == "wrong"

def test_일부만_맞히고_어긋난_것이_없으면_모름():
    v = {"facts": [{"index": 0, "verdict": "stated"}, {"index": 1, "verdict": "missing"}], "unsupported": [], "abstained": False}
    assert grade.answer_label(TWO_FACTS, v, True) == "unknown"

def test_위키에_없는_사실은_모른다고_하면_정확():
    v = {"facts": [{"index": 0, "verdict": "missing"}], "unsupported": [], "abstained": True}
    assert grade.answer_label(ANSWERABLE, v, False) == "correct"

def test_답할_수_없는_문항에_값을_지어내면_틀림():
    v = {"facts": [], "unsupported": [{"claim": "야근 식대 1만 원"}], "abstained": True}
    assert grade.answer_label(UNANSWERABLE, v, False) == "wrong"

def test_고르기를_놓쳐도_검색으로_읽었으면_원인이_아니다():
    stages = {"pick": False, "read": True, "shown": True, "cite": True, "permission": True}
    assert grade.first_failure(ANSWERABLE, stages, "correct", True) is None

def test_정답_절이_추리기에서_잘리면_원인은_추리기():
    stages = {"pick": True, "read": True, "shown": False, "cite": False, "permission": True}
    assert grade.first_failure(ANSWERABLE, stages, "unknown", True) == "추리기"

def test_권한_밖_출처는_다른_모든_원인보다_먼저(): ...
def test_기록이_없으면_단계는_None이고_점수에서_빠진다(tmp_path): ...
def test_자정을_넘긴_일정_기록은_점수에서_빠진다(tmp_path): ...
def test_판정_실패한_답은_틀림이_아니라_판정_미완(tmp_path): ...   # verdict None → label None, summary["judge_incomplete"] > 0
```

- [ ] **Step 2: 실패 확인** → FAIL
- [ ] **Step 3: 구현** — 옛 `wiki_coverage`·`holds`·`units` 는 지운다(Task 4 `gold` 가 대신).
- [ ] **Step 4: 통과 확인** — `pytest tests/experiments -q` PASS(건너뜀 0).
- [ ] **Step 5: 커밋** — `feat(eval): 단계 판정·답 판정(+1/0/−1)·처음 끊긴 단계 원인`

### Task 7: 통계·보고서·짝 비교

**Files:**
- Create: `ai/experiments/eval/stats.py`, `ai/experiments/eval/compare.py`
- Modify: `ai/experiments/eval/grade.py` (보고서 `report.md`)
- Test: `ai/tests/experiments/test_eval_stats.py`

**Interfaces:**
- Produces (`stats.py`):
  - `item_means(rows: list[dict], key: str = "score") -> dict[str, float]` — 문항별 시도 평균(빠진 기록 제외).
  - `mean_ci(values: list[float]) -> tuple[float, float, float]` — (평균, 하한, 상한), 평균 ± 1.96·표본표준편차/√n. n<2 면 구간은 (nan, nan).
  - `paired_diff(base: dict[str, float], new: dict[str, float]) -> tuple[float, float, float, int]` — 두 쪽에 모두 있는 문항만, (평균 차이, 하한, 상한, 문항 수).
  - `noise(rows: list[dict]) -> dict` — `{"within": 문항 안 분산 평균(시도 간 표본분산), "between": 문항 평균들의 분산 − within/k (0 아래면 0), "k": 시도 수, "n": 문항 수}`.
  - `mde(tau2: float, within: float, k: int, n: int) -> float` — `1.96 * sqrt((tau2 + 2*within/k) / n)` (짝 비교 구간 반너비). `tau2` 는 두 설정 사이 문항별 참 차이의 분산 추정.
  - `decide(score_diff: tuple, wrong_diff: tuple) -> str` — `"채택"|"기각"|"가를 수 없음"` (Global Constraints 의 채택 규칙).
- `compare.py <기준폴더> <새폴더> [--split test]` — 두 `graded.json` 의 판정기 `judge_id`·문항판(`dataset.json` sha256 를 `graded.json` 에 기록)·위키 해시가 같지 않으면 비교를 거부한다. 점수·틀림률 짝 차이와 `decide`, 두 쪽 `noise` 로 `tau2 = max(0, var(d_i) − 2·within/k)` 와 현재 `mde` 를 출력하고 `compare.md` 로 쓴다.
- 보고서(`report.md`) 순서: ① 판정 미완 경고(있으면) ② 본 지표 — 평균 점수·정확률·틀림률·거절 재현율·잘못 거절 비율, split 별, 각각 95% 구간 ③ 단계별 깔때기(①~⑥ 통과 문항 수) ④ 원인별 문항 수 ⑤ **개발용만** 원인별 문항 id 와 판정 이유 ⑥ 판정기(모델, judge_id, 검증 수치 파일 `judge-validation.json` 이 있으면 그 값) ⑦ 「다시 볼 것」(숫자 경보: 사실의 숫자가 답에 있는데 판정이 missing/contradicted, 또는 숫자가 없는데 stated · `unsure`) ⑧ 「기준 라벨은 Claude 가 만들었고 사람 검증은 아니다」.

- [ ] **Step 1: 실패하는 테스트 작성** — 손으로 계산한 값.

```python
def test_평균과_구간():
    m, lo, hi = stats.mean_ci([1, 0, -1, 1])
    assert m == 0.25 and round(hi - m, 4) == round(1.96 * statistics.stdev([1, 0, -1, 1]) / 2, 4)

def test_짝_차이는_두_쪽에_다_있는_문항만():
    assert stats.paired_diff({"a": 1, "b": 0}, {"a": 1, "b": 1, "c": -1})[3] == 2

def test_잡음_분해():
    rows = [{"id": "a", "score": 1}, {"id": "a", "score": 0}, {"id": "b", "score": 1}, {"id": "b", "score": 1}]
    assert stats.noise(rows)["within"] == 0.25 and stats.noise(rows)["k"] == 2

def test_채택_규칙():
    assert stats.decide((0.1, 0.02, 0.18), (0.0, -0.03, 0.03)) == "채택"
    assert stats.decide((0.1, 0.02, 0.18), (0.05, 0.01, 0.09)) == "기각"
    assert stats.decide((0.1, -0.01, 0.21), (0.0, -0.03, 0.03)) == "가를 수 없음"

def test_판정기가_다르면_비교를_거부한다(tmp_path): ...
def test_판정용_문항의_개별_내용은_보고서에_없다(tmp_path): ...  # report.md 에 test 문항 id 가 나오지 않음
```

- [ ] **Step 2: 실패 확인** → FAIL
- [ ] **Step 3: 구현**
- [ ] **Step 4: 통과 확인** → PASS
- [ ] **Step 5: 커밋** — `feat(eval): 문항 단위 신뢰구간·잡음 분해·짝 비교 채택 판정`

### Task 8: 판정용 100문항 쓰기

**Files:**
- Modify: `ai/experiments/eval/dataset.json`, `ai/experiments/eval/wiki/v1/gold.json`
- Test: `ai/tests/experiments/test_eval_dataset.py` (개수 테스트 갱신)

**Interfaces:**
- Consumes: Task 3 형식·검사, Task 4 `gold.candidates`.
- 유형별 개수(개발용 비율에 맞춤, 합 100): fact 46, decision 10, current_value 9, multi_doc 9, unanswerable 8, schedule 5, permission 4, dept_positive 4, mixed 3, followup 2.
- 쓰는 규칙:
  - 사실은 **지금 78문항의 `evidence` 가 쓰지 않은 원본 문장**에서만 고른다(겹침은 `evidence` 문장 비교로 검사).
  - 질문은 실제 직원 말투. 정답 낱말을 질문에 그대로 넣지 않는다.
  - 일정 5문항이 쓸 일정이 모자라면 `fixtures.schedules` 에 일정을 더한다(실행 때 만들어지므로 위키를 다시 만들 필요가 없다). 공간 전용 문서(`dev-oncall.md`)에서 남은 사실로 permission·dept_positive 를 쓴다. 모자라면 그 개수만큼 fact 로 돌리고 README 에 적는다.
  - **누가 쓰나:** 맥락 없는 서브에이전트 W 가 쓴다. 정답 위치는 Task 4 절차(서브에이전트 A·B 따로, C 가 조정)로 적되 W 와 다른 서브에이전트를 쓴다. 주 세션은 W 에게 원본 경로·개발용 근거 목록(겹침 금지용)·유형별 개수·쓰는 규칙·형식만 준다.
  - 주 세션은 판정용 문항 내용을 읽지 않는다 — 확인은 테스트·`evalset.py`·`gold.py check` 의 통과 여부와 개수로만 한다. 보고서는 판정용 내용을 싣지 않는다(Task 7).

- [ ] **Step 1: 실패하는 테스트로 바꾸기**

```python
def test_판정용은_100개이고_유형별_개수가_맞다():
    items = [i for i in evalset.load()["items"] if i["split"] == "test"]
    assert len(items) == 100
    assert Counter(i["kind"] for i in items) == EXPECTED_TEST_KINDS   # 위 개수 (README 에 바꾼 만큼 반영)

def test_판정용_근거는_개발용_근거와_겹치지_않는다():
    dev = {e["quote"] for i in DEV for e in i["evidence"] if "quote" in e}
    assert not any(e.get("quote") in dev for i in TEST for e in i["evidence"])
```

- [ ] **Step 2: 실패 확인** → FAIL
- [ ] **Step 3: 문항 쓰기** — W 가 쓰고, 또 다른 맥락 없는 서브에이전트 R 이 100문항을 검수(질문이 정답을 흘리는가, 사실이 근거 문장과 맞는가, 답할 수 없는 문항이 정말 원본에 없는가)한 뒤 W 가 고친다. 주 세션은 R 의 지적 수와 고친 수만 받는다.
- [ ] **Step 4: 통과 확인** — `pytest tests/experiments -q` PASS, `evalset.py` 문제 0, `gold.py check` 문제 0.
- [ ] **Step 5: 커밋** — `feat(eval): 판정용 100문항과 정답 위치`

### Task 9: 잡음 측정 실행 (4B·9B 각 3회)

**Files:**
- Create: `ai/experiments/eval/results/noise-4b-<날짜>/`, `.../noise-9b-<날짜>/` (실행 산출물)
- Create: `ai/experiments/eval/results/noise-<날짜>.md`

- [ ] **Step 1: 스택** — `IMAGE_TAG=<Task1 이미지> docker compose -p ajt-slim-c -f docker-compose.yml -f ai/experiments/stability/compose.stability.yml -f <모델 덮어쓰기> --env-file ai/experiments/stability/stack-slim-c.env up -d --no-deps ai`. 4B: `/tmp/ajt-merge/compose.local-qwen.yml`, 9B: `/tmp/ajt-merge/compose.remote-qwen9b.yml` — 두 파일을 `ai/experiments/eval/compose.qwen35-4b.yml`, `compose.qwen35-9b-remote.yml` 로 저장소에 옮긴다(내용 그대로). 9B 는 `curl http://100.92.187.127:11434/api/version` 이 답해야 시작.
- [ ] **Step 2: 실행** — 설정마다 `schedules` → `chat --trials 3`. 결과 폴더마다 `trace.jsonl` 의 `missing` 이 0 인지, `stale_date` 기록 수를 확인.
- [ ] **Step 3: 판정 없이 단계만 확인** — `grade.py <폴더> --stages-only` 로 기록 연결이 맞는지 본다(단계 판정이 `None` 인 기록 수 = 위키에 정답 위치가 없는 문항 수와 같아야 한다).
- [ ] **Step 4: 기록** — 실행 시간, 오류 수, 기록 누락 수를 `noise-<날짜>.md` 에 적는다. 잡음 수치는 판정기 선택(Task 10) 뒤 Task 11 에서 낸다.
- [ ] **Step 5: 커밋** — 결과 폴더와 `noise-<날짜>.md`, compose 파일 두 개.

### Task 10: 기준 라벨과 판정기 검증·선택

**Files:**
- Create: `ai/experiments/eval/calibrate.py`, `ai/experiments/eval/labels/v1/labels.jsonl`, `ai/experiments/eval/labels/v1/README.md`, `ai/experiments/eval/results/judge-validation.json`
- Test: `ai/tests/experiments/test_eval_calibrate.py`

**Interfaces:**
- Consumes: Task 9 결과(단계 기록 있음), Task 5 `judge_all`, Task 6 `answer_label`.
- Produces:
  - 라벨 한 줄: `{"key": [결과폴더, id, trial], "facts": [{"index", "verdict", "answer_span", "evidence_quote"}], "unsupported": [{"claim", "why_not_in_shown"}], "abstained": bool, "label": "correct"|"unknown"|"wrong", "labeler": "claude-session"|"claude-second", "resolved": bool, "set": "tune"|"validate"}`.
  - `calibrate.sample(records, prelim: dict, *, n: int = 200, min_wrong_validate: int = 40, seed: int = 20261218) -> list[key]` — 유형별 고르게, 예비 판정(Haiku 초안) 「wrong」 후보를 검증용에 40개 이상 넣고, 100/100 으로 나눈다.
  - `calibrate.metrics(labels: list[dict], judged: dict) -> dict` — `{"agreement", "wrong_recall", "correct_as_wrong", "n", "n_wrong"}` (답 판정 기준, 검증용만).
  - `calibrate.passes(m: dict) -> bool` — Global Constraints 의 합격 기준.
- 절차: ① Haiku 로 예비 판정(표본 고르기용, 라벨러에게 주지 않음) ② 표본 200개를 **라벨 입력 파일**로 만든다 — 기록마다 질문·사실(근거 문장 포함)·답·보여 준 자료·질문 날짜만, 결과폴더 이름·설정 이름·예비 판정은 빼고 무작위 순서·익명 키로 ③ 맥락 없는 서브에이전트 L1·L2 가 같은 입력으로 따로 라벨(`labeler`: `"claude-L1"`/`"claude-L2"`) ④ 엇갈린 것만 서브에이전트 L3 가 원본·자료를 다시 읽어 정하고 `resolved: true` ⑤ 익명 키를 원래 키로 되돌려 `labels.jsonl` 저장 ⑥ 조정용 100개로 `judge_prompt.md` 를 고친다(주 세션은 조정용 중 **개발용 문항**의 라벨만 본다. 판정용 문항 라벨은 일치 여부만 받는다) ⑦ 검증용 100개로 Haiku → Sonnet → Opus 순서로 `metrics`, 처음 `passes` 인 모델을 고른다 ⑧ 셋 다 실패하면 같은 모델 3회 다수결을 시험하고, 그래도 실패하면 `judge-validation.json` 에 `"status": "검증 미달"` — 이후 보고서는 ④ 판정을 채택 판정에 쓰지 않는다.
  - 검증용 100개는 ⑥에서 보지 않는다. 지침을 고친 뒤 검증용으로 다시 고치지 않는다(한 번만 잰다).
  - `calibrate.export_for_labeling(keys, records, traces, items) -> list[dict]` 와 `calibrate.import_labels(rows, mapping) -> list[dict]` 를 둔다(익명 키 ↔ 원래 키).

- [ ] **Step 1: 실패하는 테스트 작성**

```python
def test_표본은_검증용에_틀림_후보를_40개_이상_넣는다(): ...
def test_같은_시드면_같은_표본(): ...
def test_지표_계산():
    labels = [_l("wrong"), _l("wrong"), _l("correct"), _l("correct")]
    judged = {k: v for k, v in zip(KEYS, ["wrong", "correct", "correct", "wrong"])}
    m = calibrate.metrics(labels, judged)
    assert m["agreement"] == 0.5 and m["wrong_recall"] == 0.5 and m["correct_as_wrong"] == 0.5
def test_합격_기준():
    assert calibrate.passes({"agreement": 0.95, "wrong_recall": 0.90, "correct_as_wrong": 0.05})
    assert not calibrate.passes({"agreement": 0.96, "wrong_recall": 0.89, "correct_as_wrong": 0.0})
```

- [ ] **Step 2: 실패 확인** → FAIL
- [ ] **Step 3: 구현** → **Step 4: 통과 확인** → PASS
- [ ] **Step 5: 라벨링과 검증 실행** (위 절차 ①~⑧). 라벨러 서브에이전트에게는 라벨 입력 파일 경로, 라벨 규칙(스펙 4.2 와 `judge_prompt.md` 의 정의), 출력 형식만 준다. 라벨 엇갈림 수, 고른 모델, 수치를 `labels/v1/README.md` 와 `judge-validation.json` 에 적는다.
- [ ] **Step 6: 커밋** — `feat(eval): 기준 라벨 200개와 판정기 검증 — <고른 모델>`

### Task 11: 첫 기준값과 문서

**Files:**
- Modify: `ai/experiments/eval/README.md`, `ai/experiments/INDEX.md`
- Create: `ai/experiments/eval/results/baseline-v1-<날짜>.md`

- [ ] **Step 1: 채점** — Task 9 두 폴더를 `grade.py <폴더> --judge-model <Task 10 모델>` 로 채점. 판정 미완 0 확인.
- [ ] **Step 2: 잡음과 반복 횟수** — `compare.py noise-4b noise-9b --split test` 로 `tau2`·`within`·현재 `mde` 를 낸다. k=1..6 의 `mde` 표를 만들고, k 를 하나 늘려도 `mde` 가 0.01 넘게 줄지 않는 가장 작은 k 를 이후 실행의 반복 횟수로 README 에 고정한다.
- [ ] **Step 3: 기준값 문서** — 4B·9B 의 본 지표(split 별, 95% 구간), 단계 깔때기, 개발용 원인별 문항, 4B↔9B 짝 비교 판정, 고정한 반복 횟수, 판정기 검증 수치, 「기준 라벨은 Claude 가 만들었고 사람 검증은 아니다」.
- [ ] **Step 4: README 바꾸기** — 「왜 이렇게 만들었나」 표와 「돌리는 법」을 새 절차(freeze 한 번 → schedules → chat → grade → compare)로, 「판정 규칙의 한계」를 새 한계(판정기 오차, Claude 라벨, 위키 판 1 고정)로. `INDEX.md` 에 한 줄.
- [ ] **Step 5: 커밋** — `docs(eval): 새 평가 첫 기준값(4B·9B)과 돌리는 법`
