# 2026-12-08 에이전트 안정화 전후 실제 구성 측정 — 비용 없는 사례

> 설계 [`2026-12-07-agent-reliability-design.md`](../superpowers/specs/2026-12-07-agent-reliability-design.md)
> §8 의 측정 가운데 **유효한 모델 키 없이 돌릴 수 있는 사례만** 돌린 기록이다(계획 Task 9 Step 1).
> 측정 당시 `ai/src/.env` 의 키는 공식 API·GMS 모두 401 이어서 모델이 실제로 답하는 사례는 하나도
> 돌릴 수 없었다. **이 문서의 숫자는 "멈춘 모델 호출을 얼마나 빨리, 어떤 단계로 포기하는가" 와
> "다른 범위 두 업로드가 언제 모델에 닿는가" 뿐이다. 성공률·턴·토큰에 대한 주장은 없다.**
>
> **추가(2026-12-07 오전, 키 도착 후):** 비용이 드는 사례의 측정 기록은 [§7](#7-비용이-드는-사례--키-도착-후)에
> 있다. §1–§6 은 위 무비용 측정 그대로다.

## 환경

| 항목 | 값 |
| --- | --- |
| 고치기 전(`before`) | `develop` `1280e2e` — 임시 워크트리(`/private/tmp/claude-501/ajt-before-1280e2e`)에서 이미지를 만들고 측정 뒤 지웠다 |
| 고친 뒤(`after`) | `fix/ai-agent-reliability` `884ff03`(측정 대상 코드). 측정 도구 보강은 `4203deb`(코드 변경 없음, 아래 §3) |
| 이미지 | `ajt-{ai,backend,frontend}:before` / `:local`. AI 컨테이너 안의 `session.py`·`deep_agents.py`·`settings.py` 가 각 커밋의 파일과 md5 로 같음을 확인했다 |
| 구성 | 운영 `docker-compose.yml` + `ai/experiments/stability/compose.stability.yml`. Spring + MySQL 8.4 + AI + nginx(프론트). 요청은 모두 nginx 공개 API 로 보냈다 |
| 두 스택 | 동시에 띄웠다. `after`: 프로젝트 `ajt-reliability`, `https://localhost:8443`, 중계 `18080`. `before`: 프로젝트 `ajt-reliability-before`, `https://localhost:8444`, 중계 `18081`, 볼륨 `ajt-reliability-before-{mysql,files}`. 둘 다 빈 볼륨에서 시작했다 |
| Spring 대기 시간 | `after` 35분(이 브랜치 compose 기본값). `before` 는 `stack.env` 에 `AI_READ_TIMEOUT=10m` — `develop` compose 의 기본값과 같게 맞췄다 |
| nginx | 설정이 프론트 이미지에 들어 있어 태그를 따라간다. `after` 는 `/api/` 에 `proxy_read_timeout 2160s`, `before` 는 지정 없음(기본 60초) |
| 모델 주소 | 두 AI 컨테이너 모두 `ANTHROPIC_BASE_URL=http://host.docker.internal:<중계 포트>` 임을 확인했다. `develop` 도 `ANTHROPIC_BASE_URL` 을 읽는다(`wiki_api/settings.py`) |
| 모델 키 | `stack.env` 의 키는 자리표시 문자열이다(실제 키 아님). 멈춤 사례는 모델에 닿지 않으므로 상관없다 |
| 스트리밍 | `AI_MODEL_STREAMING` 은 설정하지 않았다(`after` 기본값 켜짐) |

## 1. 결과 — `run.py --summarize before after`

```
uv run python experiments/stability/run.py --summarize before after
```

| 묶음 | before 성공 | before 실패 단계 | before 시간 중앙값(초) | after 성공 | after 실패 단계 | after 시간 중앙값(초) |
| --- | --- | --- | --- | --- | --- | --- |
| hang | 0/2 | agent_timeout 1, job_failed 1 | 603.1 | 0/2 | agent_timeout 2 | 121.45 |
| hang-parallel | 0/1 | upload:agent_timeout 1 | 1200.8 | 0/1 | upload:agent_timeout 1 | 243.1 |

| 사례 | before 결과 | after 결과 | before 시간·턴·토큰(입/출/캐시) | after 시간·턴·토큰(입/출/캐시) |
| --- | --- | --- | --- | --- |
| hang-all | 실패(job_failed) | 실패(agent_timeout) | 603.5s · - · -/-/- | 121.6s · - · -/-/- |
| hang-nth1 | 실패(agent_timeout) | 실패(agent_timeout) | 602.7s · - · -/-/- | 121.3s · - · -/-/- |
| hang-parallel-scopes | 실패(upload:agent_timeout) | 실패(upload:agent_timeout) | 1200.8s · - · -/-/- | 243.1s · - · -/-/- |

세 사례 모두 모델이 응답하지 않게 만든 사례라 **실패가 정상이다.** 비교할 것은 실패까지 걸린
시간과 실패 단계다. 결과 파일: `ai/experiments/stability/results/{before,after}/*.json`, 중계 기록은
같은 이름의 `.proxy.jsonl`.

`after` 의 `hang-all` 은 같은 조건으로 두 번 더 돌렸다(결과 파일은 남기지 않음): **121.8초 · 121.8초,
둘 다 `agent_timeout`, 모델 호출 1회**. 세 번이 0.5초 안에서 같다.

### 1.1 멈춤 — 모든 호출이 멈출 때(`hang-all`), 첫 호출만 멈출 때(`hang-nth1`)

| | before `hang-all` | before `hang-nth1` | after `hang-all` | after `hang-nth1` |
| --- | --- | --- | --- | --- |
| 작업이 실패로 끝난 시간(클라이언트) | 603.5초 | 602.7초 | 121.6초 | 121.3초 |
| 실패 단계(Spring `failureStage`) | **없음**(`job_failed`) | `agent_timeout` | `agent_timeout` | `agent_timeout` |
| 실패 사유(Spring `failureReason`) | `Error while extracting response for type [...WikiTransformationResponse] and content type [application/octet-stream]` | `문서 분석이 제한 시간(600초)을 초과했습니다.` | `모델이 120초 동안 아무것도 보내지 않아 ... (APITimeoutError)` | 같음 |
| 중계에 닿은 모델 호출 | 1회 | 1회 | 1회 | 1회 |
| AI 가 멈춘 연결을 붙잡은 시간 | 598.5초 | 600.2초 | 120.0초 | 120.0초 |
| Spring 이 작업을 끝낸 시각 − AI 가 연결을 놓은 시각 | Spring 이 **0.4초 먼저** 포기 | AI 가 먼저 500(`agent_timeout`) 응답, 0.2초 뒤 연결을 놓음 | AI 가 먼저(같은 초) | 같음 |

읽는 법:

- **after 는 무응답 120초에서 끊고 `agent_timeout` 으로 알린다.** 120초는 설계 §5 의 읽기 간격
  제한(`read=120`)이다. 재시도 수정(`70ba8bf`) 이전에 같은 사례가 243.3초(호출 2회 × 120초)였던
  것이 호출 1회 · 121초로 줄었다 — 시간 초과는 재시도하지 않는다는 규칙대로다. `hang-nth1` 도
  첫 호출의 시간 초과에서 끝나므로 둘째 호출(중계가 GMS 로 넘길 호출)은 나가지 않았다.
- **before 는 600초에서 끝나고, 실패 단계가 경주로 갈린다.** `develop` 에서 작은 문서의 실행
  제한은 하한값 600초(`limits.py` `FLOOR_SECONDS`)이고, 모델 클라이언트 시간 제한도 같은 600초,
  Spring 대기도 10분 = 600초다. 같은 길이의 시계 셋 가운데 누가 먼저 울리느냐에 따라
  - Spring 이 먼저면(`hang-all`) 실패 단계가 비고 사유가 응답 해석 오류로 남는다. 관리자 화면에서
    원인을 알 수 없는 실패다.
  - AI 가 먼저면(`hang-nth1`) `agent_timeout` 으로 남는다.
- **"before 는 AI 가 잠금을 계속 쥔다" 는 이번 문서 크기에서는 보이지 않았다.** AI 가 연결을 놓은
  것은 Spring 이 포기한 뒤 0.4초였다. 실행 제한이 600초보다 긴 큰 문서(`(1.9분 + 5분×글자수/1만) × 1.5`
  가 600초를 넘는 약 9,500자 이상)라면 Spring 이 10분에 포기한 뒤에도 AI 가 남은
  시간만큼 잠금을 쥐겠지만, **그 경우는 재지 않았다.**
- **설계의 "상한 + 60초 감시자" 는 이 사례로 확인되지 않는다.** 호출마다의 무응답 120초 제한이
  먼저 끊기 때문이다. 감시자가 실제로 끊는 경우(취소가 끝나지 않는 실행)는 단위 테스트로만 확인돼
  있다.

### 1.2 다른 범위 두 곳에 연달아 업로드 + 모든 호출 멈춤(`hang-parallel-scopes`)

범위 `안정성측정P`(05-expense-faq.md)와 `안정성측정Q`(08-infosec-policy.md)에 업로드를 연달아
시작하고, 중계 기록의 `scope`(호출 본문의 지시문에서 뽑은 범위)로 범위마다 첫 모델 호출이 닿은
시각을 쟀다.

| | before | after |
| --- | --- | --- |
| P 첫 호출 도착(UTC) | 20:46:16.225 | 20:30:12.704 |
| Q 첫 호출 도착(UTC) | 20:56:16.374 | 20:32:12.984 |
| **간격 `firstCallSpreadSeconds`** | **600.1초** | **120.3초** |
| P 작업 | 601.8초, `agent_timeout`(AI 600초 제한) | 121.9초, `agent_timeout` |
| Q 작업(업로드 시작부터) | 1200.7초, 단계 없음 — Spring 10분 대기가 먼저 울려 `Error while extracting response ...` | 243.0초, `agent_timeout` |
| 사례 전체 | 1200.8초 | 243.1초 |

before 의 Q 는 1.1 의 경주가 한 번 더 나타난 것이다(Spring 이 0.2초 먼저 포기). before 에서
실패한 작업 4건 가운데 2건이 이렇게 실패 단계 없이 남았다. after 는 4건 모두 `agent_timeout` 이다.

**예상과 다르게 after 에서도 두 범위가 동시에 돌지 않았다. 원인은 AI 가 아니라 Spring 이다.**
Spring 은 업로드 작업을 단일 스레드 실행기(`DocumentParseExecutorConfig` —
`Executors.newSingleThreadExecutor()`)에 넣고, 그 스레드가 AI 변환 요청을 동기로 보낸 뒤 응답을
기다린다(`DocumentParseWorker.transformWiki`). 그래서 둘째 범위의 작업은 첫 작업이 Spring 에서
끝나야 AI 로 간다. 두 줄의 간격은 **첫 작업의 길이** 이고, 그 길이가 before 600초 → after
120초로 줄어든 것이 간격 차이의 전부다.

- 이 사례는 **AI 의 범위별 잠금(W3)을 재지 못한다.** 업로드끼리는 Spring 이 먼저 줄을 세우므로
  AI 의 잠금까지 가지 않는다.
- W3 이 실제로 효과를 내는 경로는 **업로드가 도는 동안 다른 범위의 관리자 수정** 이다. 수정은
  요청 스레드에서 동기로 AI 를 부르므로 Spring 의 단일 스레드를 거치지 않는다
  (`edit-during-upload` 사례). 그 사례는 수정할 위키를 시드 업로드로 만들어야 해서 유효한 키가
  필요하다(§4).
- 업로드끼리 동시에 돌게 하려면 Spring 실행기를 바꿔야 한다. 이번 작업 범위(설계 §3 제약)
  밖이라 고치지 않았다. **판단이 필요한 사항으로 남긴다.**

## 2. 실제로 실행한 명령

저장소 루트는 `/Users/wolyong/workspace/worktrees/ajt-llm-wiki/agent-reliability`.

```bash
# before 이미지: develop 커밋을 임시 워크트리로 꺼내 만든다(측정 뒤 git worktree remove)
git worktree add --detach /private/tmp/claude-501/ajt-before-1280e2e 1280e2e
docker build -q --target runtime -t ajt-ai:local ai
docker build -q --target runtime -t ajt-ai:before /private/tmp/claude-501/ajt-before-1280e2e/ai
docker build -q -t ajt-backend:local backend
docker build -q -t ajt-backend:before /private/tmp/claude-501/ajt-before-1280e2e/backend
docker build -q -t ajt-frontend:local frontend
docker build -q -t ajt-frontend:before /private/tmp/claude-501/ajt-before-1280e2e/frontend

# before 환경 파일: after 의 stack.env 를 복사해 다음만 바꿨다(비밀값은 같은 모양의 무작위 값)
#   IMAGE_TAG=before  FRONTEND_PORT=8444  STABILITY_PROXY_PORT=18081
#   MYSQL_VOLUME_NAME=ajt-reliability-before-mysql  AJT_FILES_VOLUME_NAME=ajt-reliability-before-files
#   AI_READ_TIMEOUT=10m   (develop compose 기본값)

# 스택 (after 는 README 의 stack 함수 그대로, before 는 -p ajt-reliability-before --env-file <before 환경 파일>)
docker compose -p ajt-reliability --env-file ai/experiments/stability/stack.env \
  -f docker-compose.yml -f ai/experiments/stability/compose.stability.yml up -d --wait
docker compose -p ajt-reliability-before --env-file <before 환경 파일> \
  -f docker-compose.yml -f ai/experiments/stability/compose.stability.yml up -d --wait

# 최고관리자: README 의 bootstrap-admin.sh 명령을 스택마다(COMPOSE_PROJECT_NAME·DEPLOY_ENV_FILE 만 다름)
```

사례 하나는 아래처럼 돌렸다. **중계 서버를 `run.py` 가 아니라 따로 띄우고 `--no-proxy` 로 돌린
이유**: `run.py` 는 작업이 Spring 에서 끝나면 바로 중계를 내리는데, 그러면 AI 가 멈춘 연결을
스스로 놓은 시각(중계 기록의 `finished_at`)이 중계를 내린 시각으로 덮인다. "Spring 이 포기한
뒤에도 AI 가 붙잡고 있는가" 를 보려면 AI 가 놓을 때까지 중계를 살려 둬야 한다. 판정과 결과 파일
형식은 그대로다.

```bash
cd ai
# 사례마다: (side, port, base, project) = (after, 18080, https://localhost:8443, ajt-reliability)
#                                       | (before, 18081, https://localhost:8444, ajt-reliability-before)
uv run python experiments/stability/hang_proxy.py --port $port \
  --upstream https://gms.ssafy.io/gmsapi/api.anthropic.com --rule $rule \
  --log experiments/stability/results/$side/$case.proxy.jsonl &
uv run python experiments/stability/run.py --case $case --base-url $base --label $side \
  --out experiments/stability/results/$side/$case.json --no-proxy --compose-project $project
# 중계 포트에 연결이 30초 동안 하나도 없을 때까지 기다린 뒤 중계를 내린다(최대 40분)
```

순서는 양쪽 모두 `hang-all`(rule `all`) → `hang-nth1`(rule `nth:1`) → `hang-parallel-scopes`(rule
`all`) 이고, 두 스택은 동시에 돌렸다. `after` `hang-all` 반복 2회는 `run.py` 내장 중계로 돌렸다
(`--out` 을 임시 경로로).

실패 사유는 공개 API `GET /api/v1/ai-jobs/{jobId}` 의 `documentResults` 에서 읽었다.

## 3. 측정 도구 보강 (`4203deb`)

계획의 "업로드 + 업로드(다른 범위), 둘째 범위의 첫 호출이 중계에 닿는 시각" 을 재는 사례가 없어서
더했다. 측정 대상 코드는 바꾸지 않았다.

- `hang_proxy.scope_of_request`: 호출 본문(Messages API JSON)의 사용자 메시지에서
  "범위 \`<scopeKey>\`" 를 뽑아 중계 기록에 `scope` 로 남긴다. 헤더와 본문은 여전히 남기지 않는다.
- `run.first_call_arrivals`·`arrival_spread_seconds`: 범위마다 첫 호출 시각과 그 간격. 범위가
  둘 이상인 사례의 결과에 `firstCallArrivals`·`firstCallSpreadSeconds` 로 붙는다.
- 사례 `hang-parallel-scopes`(묶음 `hang-parallel`, 비용 없음). 순수 함수 테스트 5건과 사례 목록
  테스트를 더했다(`tests/experiments/test_stability_tools.py` 43건 통과).

## 4. 하지 않은 것과 이유

| 사례 | 이유 |
| --- | --- |
| `upload-01` … `upload-08`, `upload-03-again`, `upload-parallel-scopes` | 모델이 답해야 한다. 키 대기 |
| `big-20k`, `big-30k` | 같음. 턴 25 상한 때문에만 실패하는지(설계 §8.1)도 키가 와야 본다 |
| `many-wikis` | 시드 100건이 모두 모델을 쓴다. 키 대기 |
| `edit-value-fix`, `edit-merge`, `edit-delete-section`, `edit-add-unsourced`, `edit-ambiguous` | 수정할 위키를 기본 업로드가 만들어야 한다. 키 대기 |
| `edit-during-upload` | 수정할 위키를 시드 업로드(모델 필요)로 만든다. 키 없이는 시드가 실패해 `wiki_not_found` 로 끝나므로 돌리지 않았다. **W3 효과를 실제 구성에서 보일 수 있는 유일한 사례**라 키가 오면 우선한다 |
| 큰 문서로 하는 멈춤 사례 | before 에서 Spring 이 10분에 포기한 뒤 AI 가 잠금을 계속 쥐는지는 실행 제한이 600초를 넘는 문서에서만 보인다. 계획에 없는 사례라 이번에는 만들지 않았다 |
| AI 내부 API 를 직접 불러 범위별 잠금만 재기 | Spring 을 우회하면 Spring 의 단일 스레드 직렬화를 피할 수 있지만, 변환 요청에는 Spring 이 작업마다 발급하는 `wikiCapability` 가 필요하다. 실제 구성 원칙(공개 API 로만)에서도 벗어나 하지 않았다 |
| `run.py --summarize` 의 턴·토큰 열 | 실패한 실행은 `_log_usage` 줄을 남기지 않으므로 모두 비어 있다(정상) |

## 5. 키가 오면 할 일

1. **GMS 가 SSE 스트리밍을 그대로 흘려보내는지 먼저 본다.** 스트리밍 요청 하나를 GMS 로 보내
   `content_block_delta` 이벤트가 조각으로 나뉘어 도착하는지 확인한다. 응답이 끝에 한 덩어리로
   오면 120초 무응답 제한이 "120초 안에 전체 응답이 와야 한다" 로 바뀌어 긴 응답이 잘린다 —
   그때는 `AI_MODEL_STREAMING=false` 로 돌리고 기록한다(호출마다 600초 절대 상한은 그대로 남는다,
   설계 §8.1).
2. 비용이 드는 사례를 README 순서대로 before·after 각 1회 돌린다. `edit-during-upload` 를 꼭
   포함한다.
3. 큰 문서가 턴 25 때문에만 실패하면 상한을 올리지 말고 보고한다(설계 §8.1).

## 6. 정리

- 두 스택 모두 `down` 했다. `before` 스택의 볼륨(`ajt-reliability-before-mysql`·`-files`)과
  `after` 스택의 볼륨(`ajt-reliability-mysql`·`-files`)은 이번 측정을 위해 빈 상태로 새로 만든
  것이라 `down -v` 로 지웠다.
- 임시 워크트리 `/private/tmp/claude-501/ajt-before-1280e2e` 는 `git worktree remove` 로 지웠다.
  `before` 이미지는 남겨 두었다(키가 오면 같은 이미지로 비용 사례를 돌린다).

## 7. 비용이 드는 사례 — 키 도착 후

> 2026-12-07 09:12 부터 측정. **사례마다 쪽마다 한 번씩만 돌렸다(n=1).** 아래 숫자는 성공 "횟수" 이지
> 성공 "률" 이 아니다. 한 번 성공·실패한 사례가 다음에도 같다는 근거는 없다.
>
> **현재 상태: 일시정지(09:56, 토큰 사용 우려로 컨트롤러 지시).** 기본 업로드 묶음 9건은 양쪽 모두
> 끝났다. 큰 문서·수정·업로드 중 수정·다른 범위 동시 업로드 사례는 아직 결과가 없거나 일부만 있다
> (§7.4). 두 스택과 DB 는 재개를 위해 띄워 둔 채다.

### 7.1 환경 (§ 환경 표와 다른 점만)

| 항목 | 값 |
| --- | --- |
| `after` 이미지 | `ajt-ai:local` 을 HEAD `98df368` 에서 다시 만들었다(`ba8c27489f11`). `98df368`·`4203deb` 는 `ai/src` 를 바꾸지 않았고, 컨테이너 안 `deep_agents.py`·`session.py`·`settings.py` 가 HEAD 파일과 md5 로 같다. `ajt-backend:local`·`ajt-frontend:local` 은 다시 만들어도 캐시로 같은 이미지였다 |
| `before` 이미지 | 어제 만든 `ajt-*:before`(`develop` `1280e2e`) 그대로 |
| 모델 키 | `ai/src/.env` 의 유효한 GMS 키를 두 `stack.env` 에 넣었다(화면에 찍지 않음). 같은 날 GMS 에서 haiku-4-5·sonnet-4-6·opus-4-6 이 답하고, SSE 가 조각으로 흘러온다는 것을 먼저 확인했다 → `AI_MODEL_STREAMING` 은 기본값(켜짐) |
| 모델 | 두 AI 컨테이너 모두 `AI_MODEL=anthropic:claude-sonnet-4-6`, `AI_MODEL_FAST=anthropic:claude-haiku-4-5-20251001` (compose 기본값) |
| 중계 | 사례마다 `run.py` 가 규칙 `none` 으로 띄운다(그대로 GMS 로 넘김). `after` 18080, `before` 18081 |
| DB | 두 스택 모두 빈 볼륨에서 새로 시작했다(어제 볼륨은 `down -v` 로 지웠다). 관리자는 README 의 `bootstrap-admin.sh` 로 |
| 동시 실행 | 두 스택을 동시에 돌렸다. 한 스택 안에서는 사례를 하나씩 차례로 돌렸다(앞 사례가 끝나야 다음 사례 시작) |

### 7.2 기본 업로드 묶음 (`upload-01` … `upload-08`, `upload-03-again`) — 범위 `ALL`, 같은 순서

| 사례 | before 결과 | before 시간·턴·토큰(입/출/캐시읽기) | after 결과 | after 시간·턴·토큰(입/출/캐시읽기) |
| --- | --- | --- | --- | --- |
| upload-01 | 실패(`lint_failed`) | 188.9s · 22 · 440,084/11,526/141,349 | 실패(`job_failed`) | 158.7s · 15 · 350,967/9,985/88,480 |
| upload-02 | 성공 | 82.6s · 13 · 219,114/4,919/82,730 | 성공 | 64.4s · 8 · 135,336/4,007/43,967 |
| upload-03 | 실패(`agent_error`) | 67.9s · (모델 호출 40회) · -/-/- | 성공 | 113.3s · 17 · 383,197/6,346/162,897 |
| upload-04 | 성공 | 110.0s · 18 · 396,856/6,153/196,263 | 성공 | 83.0s · 10 · 192,565/5,074/95,738 |
| upload-05 | 성공 | 113.1s · **37** · 869,957/5,598/408,121 | 성공 | 128.4s · 20 · 546,917/8,062/251,885 |
| upload-06 | 성공 | 137.8s · 17 · 352,439/8,884/182,077 | 성공 | 91.9s · 11 · 255,837/5,392/129,568 |
| upload-07 | 성공 | 88.4s · 15 · 322,543/5,081/136,701 | 성공 | 88.5s · 10 · 246,816/5,535/90,749 |
| upload-08 | 성공 | 118.7s · 10 · 210,230/7,491/87,186 | 성공 | 100.4s · 8 · 154,134/6,155/52,299 |
| upload-03-again | 실패(`agent_error`) | 73.3s · (모델 호출 40회) · -/-/- | 성공 | 58.2s · 21 · 475,929/2,834/271,231 |

| | before | after |
| --- | --- | --- |
| 성공 | **6/9** | **8/9** |
| 실패 단계 | `agent_error` 2, `lint_failed` 1 | `job_failed` 1 |
| 시간 중앙값(9건, 실패 포함) | 110.0초 | 91.9초 |
| 턴 중앙값(사용량 줄이 남은 실행) | 17 (7건) | 11 (9건) |
| 최대 턴 | 37 (`upload-05`, 성공) | 21 |
| 중계에 닿은 모델 호출 합 | 212회 | 120회 |
| 토큰 합(사용량 줄이 남은 실행만) — 입력/출력/캐시읽기 | 2,811,223 / 49,652 / 1,234,427 (7건) | 2,741,698 / 53,390 / 1,186,814 (9건) |
| **양쪽 모두 성공한 6건**(02·04·05·06·07·08) — 시간 중앙값 · 턴 중앙값 | 111.6초 · 16 | 90.2초 · 10 |
| 같은 6건 — 입력/출력/캐시읽기 합 | 2,371,139 / 38,126 / 1,093,078 | 1,531,605 / 34,225 / 664,206 |

- 턴·토큰은 AI 로그의 `deepagents usage job=<jobId> …` 줄(`_log_usage`)에서 `run.py` 가 읽었다.
  `after` 의 첫 업로드(`upload-01`)로 `turns`·`inputTokens`·`outputTokens`·`cacheReadTokens` 가
  실제 로그에서 채워지는 것을 먼저 확인했다 — 파서는 고칠 필요가 없었다. `develop` 도 같은 형식의
  줄을 남긴다.
- **`input` 은 캐시 읽기·캐시 쓰기를 포함한 전체 입력이다.** 예: `after` `upload-01` 은
  `input=350967`, `cache_read=88480`, `cache_creation=262244`(88,480 + 262,244 = 350,724).
  `develop` 의 줄은 `cache_creation=0` 으로 찍혀 캐시 쓰기 양을 비교할 수 없다.
- **중계 호출 수 = 턴 수** 였다(사용량 줄이 남은 16건 모두 같음). 그래서 실패해 사용량 줄이 없는
  `before` 의 `upload-03`·`upload-03-again` 은 중계 기록으로 호출 수(각 40회)만 안다. 이 두 실행의
  토큰은 위 합에 **들어 있지 않다** — `before` 의 토큰 합은 실제보다 작다.

#### 실패 하나하나

| 쪽 · 사례 | 실패 단계 | Spring `failureReason`(공개 API `GET /api/v1/ai-jobs/{jobId}`) | AI 로그 |
| --- | --- | --- | --- |
| before `upload-01` | `lint_failed` | `검증에 실패했습니다 — [dangling-link] index.md — 본문 링크 pages/d8f7b92e3c01.md가 이 범위의 어떤 페이지도 가리키지 않는다` | 22턴 뒤 `deepagents usage … turns=22` 를 남기고 `POST /internal/v1/wiki-transformations` 500 |
| before `upload-03` | `agent_error` | `에이전트 실행에 실패했습니다 — GraphRecursionError (마지막 도달 단계: search): Recursion limit of 120 reached without hitting a stop condition.` | 사용량 줄 없음. `wiki-search` 를 검색어만 바꿔 계속 부르다가 `wiki-transformations` 500. 중계 호출 40회, 67.9초 |
| before `upload-03-again` | `agent_error` | 위와 같은 `GraphRecursionError … Recursion limit of 120` | 같음. 중계 호출 40회, 73.3초 |
| after `upload-01` | `job_failed`(문서별 단계 없음) | `INVALID_RESPONSE` | **AI 는 성공으로 끝냈다** — `deepagents usage job=1 turns=15 …` 뒤 `POST /internal/v1/wiki-transformations` **200 OK**. Spring 이 응답 검사(`RestClientAiClient.validateResponse(WikiTransformationResponse)`)에서 거절했다. Spring 로그에는 오류 줄이 없다 |

- `after` `upload-01` 의 원인은 **확인하지 못했다.** Spring 은 어느 필드를 거절했는지 남기지 않고, AI 는
  응답 본문을 남기지 않는다. 가능성이 있는 것 하나: AI 의 `IndexEntry.summary` 는 `None` 을 허용하고
  (`wiki_api/schemas.py`, 목차 줄에 요약이 없으면 `changes.parse_index_entries` 가 `None` 을 넣는다),
  Spring 은 목차 항목의 `summary` 가 비면 `INVALID_RESPONSE` 로 본다. **이 응답 조립 코드
  (`changes.py`·`schemas.py`)는 `develop` 과 이 브랜치가 같다** — 맞다면 이 브랜치가 만든 회귀가 아니라
  원래 있던 계약 불일치이고, 어느 쪽에서든 다시 날 수 있다. 가설일 뿐 재현하지 않았다.
- `before` 의 `GraphRecursionError` 2건은 같은 개정 문서(`03-service-rules-amendment.md`)에서 났다.
  `develop` 은 턴 상한 없이 LangGraph 재귀 한도(120 단계 ≈ 모델 호출 40회)에 닿아야 멈춘다.
  `after` 는 같은 문서를 17턴·21턴에 성공했다. `before` 의 `upload-05` 도 37턴을 써서 `after` 의 25턴
  상한이었다면 넘었을 길이지만, `before` 에서는 성공했다.
- `before` 의 `upload-01` 실패와 `after` 의 `upload-01` 실패는 원인이 다르다. 둘 다 첫 문서라 `ALL`
  범위가 비어 있는 상태에서 났다.

#### 숫자가 보여 주는 것과 보여 주지 않는 것

- 보여 주는 것: 이 9건을 한 번씩 돌렸을 때 `before` 는 6건, `after` 는 8건이 끝까지 반영됐다.
  `before` 의 실패 3건 가운데 2건은 턴이 끝없이 늘어나는 실패(재귀 한도)였고, `after` 에서는 그런
  실패가 없었다. 양쪽 모두 성공한 6건에서 `after` 가 턴(중앙값 16 → 10)과 입력 토큰(합 237만 →
  153만)을 덜 썼다.
- 보여 주지 않는 것: 성공률 차이. 9건 n=1 로 6 대 8 은 우연으로도 충분히 나올 수 있다. 같은 사례를
  다시 돌리면 결과가 바뀔 수 있다(모델 출력이 실행마다 다르다 — `parse_index_entries` 의 주석이 이미
  "실행마다 갈린다" 고 적어 둔 부분이다). 턴·토큰 차이도 사례 6건의 한 번씩이라 크기를 일반화할 수
  없다. 캐시 읽기 비율(캐시 읽기 ÷ 입력)은 두 쪽이 0.44·0.43 으로 거의 같아서, "남은 턴 알림을 꼬리말로
  옮겨 캐시 접두를 지킨다"(`ebf8f16`)의 효과는 이 데이터로 드러나지 않는다.
- 두 쪽의 위키 상태는 같은 순서로 쌓였지만 같지 않다. `before` 는 01·03 이 반영되지 않아 뒤 사례가 더
  적은 위키 위에서 돌았다. 뒤 사례의 시간·턴 비교에는 이 차이가 섞여 있다.

### 7.3 실제로 실행한 명령

저장소 루트는 `/Users/wolyong/workspace/worktrees/ajt-llm-wiki/agent-reliability`.

```bash
# after 이미지 다시 만들기 (HEAD)
docker build -q --target runtime -t ajt-ai:local ai
docker build -q -t ajt-backend:local backend
docker build -q -t ajt-frontend:local frontend

# 환경 파일: stack.env 의 ANTHROPIC_API_KEY 줄을 ai/src/.env 의 줄로 바꿨다(값은 찍지 않음).
# before 환경 파일은 stack.env 를 복사해 §2 와 같은 줄만 바꿨다
#   IMAGE_TAG=before FRONTEND_PORT=8444 STABILITY_PROXY_PORT=18081
#   MYSQL_VOLUME_NAME=ajt-reliability-before-mysql AJT_FILES_VOLUME_NAME=ajt-reliability-before-files
#   AI_READ_TIMEOUT=10m
#   (커밋하지 않는 ai/experiments/stability/.certs/stack-before.env)

docker compose -p ajt-reliability --env-file ai/experiments/stability/stack.env \
  -f docker-compose.yml -f ai/experiments/stability/compose.stability.yml up -d --wait
docker compose -p ajt-reliability-before --env-file ai/experiments/stability/.certs/stack-before.env \
  -f docker-compose.yml -f ai/experiments/stability/compose.stability.yml up -d --wait
# 관리자: README 의 bootstrap-admin.sh 명령을 스택마다(COMPOSE_PROJECT_NAME·DEPLOY_ENV_FILE 만 다름)

# 사례 하나 (ai/ 에서). (side, port, base, project) =
#   (after, 18080, https://localhost:8443, ajt-reliability) | (before, 18081, https://localhost:8444, ajt-reliability-before)
uv run python experiments/stability/run.py --case $case --base-url $base --label $side \
  --out experiments/stability/results/$side/$case.json --proxy-port $port --compose-project $project
```

쪽마다 위 명령을 사례 순서대로 하나씩 돌리는 작은 셸 반복문을 썼고, 두 쪽 반복문은 동시에 돌렸다.
순서: `upload-01` → `upload-02` … `upload-08` → `upload-03-again` → `big-20k` → `big-30k` → 수정 5건 →
`edit-during-upload` → `upload-parallel-scopes`. `upload-01` 은 두 쪽에서 먼저 돌리고 사용량 파싱을
확인한 뒤 나머지를 시작했다. 실패 사유는 공개 API `GET /api/v1/ai-jobs/{jobId}` 의
`documentResults[].failureStage·failureReason` 에서 읽었다.

- 운영 실수 한 번: 본 묶음의 첫 시작(09:28)은 셸 반복문에 사례 목록이 한 인자로 넘어가 `run.py` 가
  하나도 돌지 않았다(모델 호출 없음). 09:40 에 같은 목록으로 다시 시작했다. 재시도한 사례는 없다.

### 7.4 남은 사례 (일시정지 시점)

| 사례 | before | after |
| --- | --- | --- |
| `big-20k` | 실패(`lint_failed`) · 191.6s · 20턴 · 398,047/12,253/202,335 (일시정지 때 진행 중이던 것을 끝까지 둠) | 성공 · 231.0s · 18턴 · 562,709/14,063/213,508 |
| `big-30k` | 시작하지 않음 | 실패(`job_failed`) · 254.7s · 22턴 · 1,258,381/15,098/584,832 (일시정지 때 진행 중이던 것을 끝까지 둠) |
| 수정 5건, `edit-during-upload`, `upload-parallel-scopes` | 시작하지 않음 | 시작하지 않음 |
| `many-wikis` | **건너뜀** — 시드 100건을 에이전트로 넣어 느리고 비용이 크다(지시) | 같음 |
| 멈춤 사례 3건 | 어제 돌림(§1). 다시 돌리지 않음 | 같음 |

큰 문서 실패 두 건:

| 쪽 · 사례 | 실패 단계 | Spring `failureReason` | AI 로그 |
| --- | --- | --- | --- |
| before `big-20k` | `lint_failed` | `검증에 실패했습니다 — [citation-location-not-found] pages/e21b8e52ccc9.md — 각주 ^1: big-20k.md에서 복무규정 개정 공지(인사-2024-017)을 찾을 수 없다` | `deepagents usage job=10 turns=20 …` 뒤 `wiki-transformations` 500 |
| after `big-30k` | `job_failed`(문서별 단계 없음) | `INVALID_RESPONSE` | `deepagents usage job=11 turns=22 …` 뒤 `wiki-transformations` **200 OK**. 22턴이라 **턴 25 상한 때문에 실패한 것이 아니다** |

- `before` `big-20k` 는 각주 근거 오류 하나로 반영 전체가 막혔다. 설계 §8.1 의 "남은 오류가 각주 근거
  오류뿐이면 `(원문 확인 필요)` 를 붙이고 통과" 가 겨냥한 실패 모양이다. 같은 문서가 `after` 에서는
  성공했지만, `after` 실행에서 그 규칙이 실제로 쓰였는지는 확인하지 않았다(n=1, 같은 각주가 나왔다는
  보장도 없다).
- **`after` 의 `INVALID_RESPONSE` 는 이제 2건이다**(`upload-01`, `big-30k`, `after` 업로드 11건 중).
  `before` 업로드 10건에서는 0건이다. 둘 다 AI 가 200 으로 끝낸 응답을 Spring 이 거절한 것이고, 어느
  필드인지는 남지 않는다. 응답 조립 코드는 두 쪽이 같지만(§7.2), 0 대 2 를 우연으로 볼지 이 브랜치가
  에이전트가 쓰는 목차 모양을 바꾼 결과로 볼지는 이 데이터로 가를 수 없다. **다음 판단 전에 원인을
  찾아야 할 항목**으로 남긴다(AI 가 보내는 응답의 거절 필드를 Spring 이나 AI 에서 로그로 남기면
  비용 없이 다음 실행에서 보인다).
- 큰 문서 묶음 n=1: `before` 0/1(`big-30k` 미실행), `after` 1/2.

### 7.5 토큰 합계 (일시정지 시점까지, 두 쪽 모든 실행)

두 AI 컨테이너의 로그 전체에서 `deepagents usage` 줄을 모두 더했다(10:10 기준).

| | 사용량 줄 | 입력(캐시 포함) | 출력 | 캐시 읽기 | 캐시 쓰기 | 중계에 닿은 모델 호출 |
| --- | --- | --- | --- | --- | --- | --- |
| after | 11 | 4,562,788 | 82,551 | 1,985,154 | 2,575,041 | 160 |
| before | 8 | 3,209,270 | 61,905 | 1,436,762 | (0 으로 찍힘) | 232 |
| **합** | 19 | **7,772,058** | **144,456** | 3,421,916 | — | 392 |

- **모자라게 센 것:** `before` 의 실패 2건(`upload-03`·`upload-03-again`)은 사용량 줄이 없어 모델 호출
  80회분의 토큰이 빠져 있다. 중계 호출 수는 모든 사용량 줄에서 턴 수와 같았으므로, 다른 모델 호출
  (일정 추출 등)은 이 측정 중에 없었다. 호출마다 어느 모델이 쓰였는지는 중계 기록에 남지 않아
  확인하지 않았다(설정은 `AI_MODEL=anthropic:claude-sonnet-4-6`).

## 8. 구조 수정 + PostgreSQL 병합 뒤 재측정 (`after-pg`, 2026-12-07 19:14–19:31)

### 8.1 무엇이 달라졌나

`after`(§7) 와 비교하면 두 가지가 함께 바뀌었다. **둘의 효과를 나눠 재지 않았다.**

1. 구조 감사(`ai/docs/findings/2026-12-07-agent-structure-audit.md`) 8항목 수정 — 각주 근거 오류
   2회 한도와 표시, 옛 각주 보존(본문 비교), 서버가 만드는 색인, 페이지 목록을 지시문에 넣기,
   끊긴 링크 서버 정리, 턴 한도 뒤 요약 서버 합성 등.
2. `refactor/postgresql-migration` 병합(e3ae3dc) — DB 가 PostgreSQL 16 + pg_bigm 1.2, Wiki 검색이
   구절 일치에서 낱말 OR 로(`ai/experiments/INDEX.md` 「질의 방식 변경」).

이미지는 `e3ae3dc` 에서 만든 `*:pg` 네 개(ai·backend·frontend·postgres), 스택은
`-p ajt-reliability-pg --env-file ai/experiments/stability/stack-pg.env`, 빈 DB. 모델·GMS 경로는 §7 과
같다. 사례마다 한 번씩(n=1).

### 8.2 결과 — `run.py --summarize before after after-pg`

| 묶음 | before | after | after-pg |
| --- | --- | --- | --- |
| upload (9건) | 6/9 | 8/9 | **9/9** |
| big-30k | — | 실패(`job_failed`) | **성공** |
| edit (5건) | — | — | 4/5 (실패 1건은 사례 전제 오류, 아래) |

업로드 9건, `after` → `after-pg`:

| 사례 | 결과 | 턴 | 입력 토큰(캐시 포함) | 시간 |
| --- | --- | --- | --- | --- |
| upload-01 | 실패 → **성공** | 15 → 13 | 350,967 → 254,228 | 159s → 164s |
| upload-02 | 성공 → 성공 | 8 → 8 | 135,336 → 144,190 | 64s → 43s |
| upload-03 | 성공 → 성공 | 17 → 7 | 383,197 → 110,420 | 113s → 34s |
| upload-04 | 성공 → 성공 | 10 → 4 | 192,565 → 76,157 | 83s → 76s |
| upload-05 | 성공 → 성공 | 20 → 6 | 546,917 → 110,309 | 128s → 58s |
| upload-06 | 성공 → 성공 | 11 → 9 | 255,837 → 171,550 | 92s → 58s |
| upload-07 | 성공 → 성공 | 10 → 8 | 246,816 → 160,238 | 89s → 58s |
| upload-08 | 성공 → 성공 | **8 → 19** | **154,134 → 550,671** | 100s → 131s |
| upload-03-again | 성공 → 성공 | 21 → 6 | 475,929 → 96,738 | 58s → 19s |
| **합 / 중앙값** | 8/9 → 9/9 | 중앙값 11 → 8 | **2,741,698 → 1,674,501 (−39%)** | 중앙값 92s → 58s |

수정 5건(`after-pg` 만):

| 사례 | 결과 | 턴 | 입력 토큰 | 확인한 것 |
| --- | --- | --- | --- | --- |
| edit-value-fix | 성공 | 6 | 113,516 | 「출장 및 경비 정산」 표의 광역시 1박 한도가 110,000원 |
| edit-merge | `wiki_not_found` | — | — | AI 호출 없음. 사례가 「연차」 제목 위키를 찾는데 이번 위키는 연차·반차가 「휴가 제도」 한 페이지다 — **사례 전제 오류** |
| edit-delete-section | 성공 | 7 | 98,882 | 「재택근무 시범 운영」에서 「의결 개요」 절이 사라졌고 나머지 절은 남았다 |
| edit-add-unsourced | 성공(HTTP 200) | 8 | 152,487 | 위키 어디에도 USB 문장이 없다. 답변이 원본에 근거가 없어 추가하지 않았다고 설명한다 |
| edit-ambiguous | 성공 | 7 | 133,674 | 「신입사원 온보딩 안내」를 재배치. 각주 10개 |

토큰 합계(AI 로그의 `deepagents usage` 14줄): 입력 3,081,885 · 출력 60,453.

### 8.3 본문을 직접 열어 본 것

- **출처 보존:** `upload-03` 뒤 「휴가 제도」의 01 문서 각주 `[^1]`~`[^5]` 는 01 을 그대로 가리키고, 03 에서
  온 새 내용은 03 을 가리키는 새 각주 `[^7]`~`[^10]` 이 붙었다. §7 에서 본 「옛 각주가 새 문서로 바뀌는」
  문제는 이번에 나오지 않았다.
- **새로 드러난 문제 — 값이 바뀐 문장에 옛 각주가 남는다.** 「휴가 제도」 13행
  「연간 **20일**의 연차유급휴가를 부여한다`[^1]`」의 `[^1]` 은 01 문서의 「연간 15일」 문장을 인용한다.
  `upload-02`(회의록) 작업 요약이 「15일에서 20일로 수정」이라고 적는다. 그 작업이 문장의 값만 바꾸고
  각주는 남겼고, `upload-03` 도 고치지 않았다. 옛 각주 판정이 「본문이 이미 있던 각주와 같으면 옛
  각주」(I3)라 이 각주는 검사를 통과한다. 각주 자체는 맞는 인용이라 지금 검사로는 잡을 수 없다.
  설계 §「실패로 볼 것」의 「근거가 틀린 각주가 표시 없이 들어가는 것」에 해당한다.
- **`upload-03-again`:** 바꾼 것이 없다. 작업 요약이 「이미 모두 반영되어 있어 추가로 고칠 내용이
  없었다」고 적는다.
- **`upload-08` 이 19턴:** 「정보보안 지침」 페이지를 새로 만들고 「신입사원 온보딩 안내」에 연결을
  더했다(작업 요약). AI 로그에는 작업별 합계만 남아 턴이 어디에 쓰였는지 이 측정으로는 알 수 없다.
  `after` 에서는 8턴이었다(n=1).

### 8.4 측정 도구 버그 — 고침

`run.py` 가 수정 사례의 사용량을 「기간(앞뒤 5초 여유) 안의 모든 `req-…` 줄의 합」으로 셌다. 수정
사례를 연달아 돌리면 앞 사례의 줄이 섞인다. 처음 기록된 값은 `edit-merge` 6턴(실제 AI 호출 없음),
`edit-delete-section` 13턴(실제 7), `edit-add-unsourced` 15턴(실제 8), `edit-ambiguous` 15턴(실제 7)이었다.
사례 시작 전에 이미 로그에 있던 job 값을 빼도록 고쳤다(`parse_usage(exclude=…)`, 테스트 2건). 위 표의
수정 사례 값은 AI 로그의 사례별 줄로 바로잡은 것이고, 결과 JSON 에 `usageCorrection` 으로 고치기 전
값을 남겼다. 업로드 사례는 Spring 작업 ID 로 고르므로 영향이 없다.

### 8.5 이 결과로 말할 수 있는 것과 없는 것

- 업로드 9건 9/9, 큰 문서 30KB 성공, 업로드 입력 토큰 −39%(같은 9건 합)는 **한 번씩 돌린 값**이다.
  `upload-08` 처럼 한 사례가 8 → 19턴으로 튀는 변동이 있다.
- 구조 수정과 DB·검색 변경의 효과를 나누지 않았다. 검색 변경만의 효과는 검색 평가(질의 40건,
  R@5 0.47 → 0.62)에서만 따로 쟀다.
- 멈춤 사례(`hang-*`)는 이번에 돌리지 않았다. 바뀐 코드가 시간 제한 경로를 건드리지 않았다.

### 8.6 `stale-citation` 추가 뒤 같은 두 사례 (`after-stale`, e30be77)

§8.3 의 「값이 바뀐 문장에 옛 각주가 남는」 문제를 lint `stale-citation` 과 지침 한 줄로 고친 뒤,
문제가 처음 생긴 순서(`upload-01` → `upload-02`)만 빈 DB 에서 다시 돌렸다. ai 이미지만 새로 만들고
나머지는 `*:pg` 와 같다(`-p ajt-reliability-pg2`).

| 사례 | after-pg | after-stale |
| --- | --- | --- |
| upload-01 | 성공 · 13턴 · 254,228 / 10,388 | 성공 · 13턴 · 260,373 / 10,818 |
| upload-02 | 성공 · 8턴 · 144,190 / 2,275 | 성공 · 7턴 · 128,443 / 3,037 |

(턴 · 입력 토큰 / 출력 토큰)

`upload-02` 뒤 「휴가 규정」 13행은 「연간 **20일**의 연차유급휴가를 부여한다.`[^1]` `[^9]`」이고, 새
각주 `[^9]` 가 02 회의록의 「연차유급휴가를 15일에서 20일로 상향한다」를 인용한다. 옛 각주 `[^1]` 은
01 문서 그대로다. `(원문 확인 필요)` 표시는 0건 — 반영 전에 에이전트가 새 각주를 달았다. 지침을 보고
처음부터 달았는지 lint 를 보고 고쳤는지는 도구 호출 기록이 없어 가르지 못한다. 턴·토큰은 늘지 않았다(n=1).

### 8.7 LangSmith 트레이스를 켜고 이어서 돈 upload-03~08 (`after-stale`, a94cfbe)

같은 스택(`ajt-reliability-pg2`, §8.6 의 upload-01·02 뒤)에서 AI 이미지만 트레이스 설정을 넣어 다시 띄우고
03~08 을 이어 돌렸다. 트레이스는 LangSmith 에이전트 `ajt` 의 development 환경 프로젝트(`ajt-development`)에
도구 호출 단위로 남는다.

> 첫 시도는 에이전트 주소 변수(`LANGSMITH_AGENT_ID`·`ENVIRONMENT`, langsmith 0.16)로 보냈다가 6건 모두 4초
> 만에 `agent_start` 로 실패했다(LangChain 트레이서가 프로젝트를 늘 명시해 SDK 가 거절). 모델 호출은 없었다.
> 프로젝트 이름 방식으로 바꾸고 기동 시 주소 변수를 지우게 했다(a94cfbe). 그 실패 작업 6건은 DB 에 남아
> 있고, 같은 문서를 새 문서 ID 로 다시 올렸다 — 위키 상태는 01·02 뒤 그대로였다.

| 사례 | after-pg | after-stale |
| --- | --- | --- |
| upload-01 | 13턴 · 254,228 | 13턴 · 260,373 |
| upload-02 | 8턴 · 144,190 | 7턴 · 128,443 |
| upload-03 | 7턴 · 110,420 | 6턴 · 92,183 |
| upload-04 | 4턴 · 76,157 | 7턴 · 160,669 |
| upload-05 | 6턴 · 110,309 | 6턴 · 112,087 |
| upload-06 | 9턴 · 171,550 | 7턴 · 131,235 |
| upload-07 | 8턴 · 160,238 | 8턴 · 147,668 |
| upload-08 | **19턴 · 550,671** | **8턴 · 164,776** |
| 합 / 턴 중앙값 | 1,577,763 / 8 | 1,197,434 / 7 |

(입력 토큰, 캐시 포함. 8건 모두 성공)

- **`upload-08` 의 19턴은 다시 나오지 않았다.** 이번 트레이스: 원본 읽기 → 「보안 및 자산 관리」 읽기 → 검색 1회 →
  관련 페이지 2장 읽기 → 「정보보안 지침」 생성(6,154자) → 「보안 및 자산 관리」에 연결 편집 → lint 통과. §8 의 19턴은
  트레이스가 없던 실행이라 원인을 알 수 없고, 한 번씩 돌린 값의 변동으로 본다. 이제는 튀는 실행이 나오면 트레이스로 본다.
- **트레이스로 처음 보인 낭비 — `edit` 불일치.** `upload-04` 가 4,733자짜리 `edit` 을 보냈다가 「old_text 와 일치하는 곳이
  없다」로 실패하고, 페이지를 다시 읽고 두 번에 나눠 고쳤다(+2턴, 이 실행의 입력 토큰이 after-pg 의 두 배). 큰 블록을
  `old_text` 로 통째로 맞추려는 편집이 한 글자만 달라도 실패한다. 다음 개선 후보다.

### 8.8 트레이스로 찾은 것과 고친 것 (2026-12-07 오후)

| 항목 | 근거 | 고친 것 | 커밋 |
| --- | --- | --- | --- |
| `edit` 불일치 뒤 다시 읽기 | upload-04 트레이스: 1,743자 old_text 의 앞 1,693자가 맞고 끝에서 문구를 한 번 더 베낌 → 다시 읽고 나눠 고쳐 +2턴 | 불일치 응답에 갈라진 자리(앞 몇 자가 같은지, 양쪽 30자)를 싣는다. 공백·줄바꿈·폭 없는 문자·정규화 차이는 그렇다고 말하고 기호로 드러낸다. 바꾸기는 여전히 정확히 일치할 때만 | dc99f5a, 7cfb137, a7d5b4d, bc23d42 (검토 4회, 최종 승인) |
| 병합 수정 500 | 측정 사례 edit-merge 를 실제로 있는 두 페이지(「정보보안 지침」·자산 관리·보안)로 고쳐 돌리자 Spring 이 「같은 Wiki 공간에서 찾을 수 없는 Wiki입니다: 6」으로 거절 | 지워지는(삭제·병합) 페이지가 낀 위키 관계 변경을 보내지 않는다. Spring 은 페이지 변경 뒤에 관계 변경을 반영하고, 지운 Wiki 의 참조는 스스로 지운다. 같은 사례 재실행: 성공 10턴, 흡수된 내용의 01 문서 각주 2개 보존, 표시 0개 | 6eb3b17 |
| 계약 검증기 14건 실패 | PostgreSQL 병합 뒤 MySQL 문법을 기대 | PostgreSQL ERD 기준으로 다시 썼다. 스냅샷(MySQL 표기)은 고치지 않고 타입을 대응시켜 비교. 변이 시험: 열 삭제·타입 변경·CHECK 값 누락·FK 대상 변경·확장 누락·ENGINE·UNSIGNED 를 모두 잡음 | 4cd1fb4, aafd25a (검토 승인) |

**제목 기반 링크(사용자 결정 대기).** 서버의 끊긴 링크 수리(538b007) 뒤 실제 구성 실행 33번에서 깨진 링크는 1번(PostgreSQL 측정의 「징계 규정」 링크)이었고 서버가 같은 제목의 페이지로 바로잡아 실패는 0건이다. 그 전 `develop` 측정에서는 9번 중 1번이 깨진 링크로 실패했다. 제목 기반 링크로 바꾸려면 Spring 링크 검증·프론트 렌더링·관계 그래프까지 바꿔야 하므로, 측정된 이득이 없는 지금은 하지 않는 쪽을 권한다.

**다음 개선 후보(트레이스).** 병합 실행에서 같은 페이지를 연달아 두 번 읽었고, 원본 경로를 짐작해(`sources/08-infosec-policy.md`) 없는 주소를 읽었다(각 1턴).

## 9. 병합 전 최종 측정 (`final`, 2026-12-07 22:30–23:30, 빈 DB)

이미지: AI 4dad4b8(그 뒤 고친 것은 §9.3 의 확인 측정), 백엔드·프론트·DB 는 PostgreSQL 병합(e3ae3dc) 그대로.
스택 `-p ajt-reliability-pg3`. many-wikis 하나만 뺀 사례 21건(`run.py`)과 병합 전 점검(`final_checks.py`).

### 9.1 사례 21건

| 묶음 | 결과 | 비고 |
| --- | --- | --- |
| 업로드(9건 + 두 범위 동시 1건) | 10/10 | 턴 중앙값 7 |
| 관리자 수정 5건 | 5/5 (HTTP) | **edit-add-unsourced 는 근거 없는 USB 문장이 무관한 각주와 함께 들어갔다** — §9.3 |
| 업로드 중 다른 범위 수정 | 1/1 | 263초 |
| 큰 문서 20KB·30KB | 2/2 | 30KB 는 19턴·135.9만 토큰(원본을 6번 나눠 읽음) |
| 멈춤(hang-all·hang-nth1·hang-parallel) | 의도대로 실패 | 122·122·243초. hang-nth1 은 §9.3 에서 고침 |

사례 토큰 합: 입력 4,119,563 · 출력 91,608.

### 9.2 병합 전 점검 39항목 — 37 통과 (`results/final-checks/final-checks.json`)

- AI 가 아닌 기능: 가입 신청·승인·로그인, 사용자 역할 변경, 일정 생성·조회·수정·삭제, 문의 등록·지정 관리자 답변·확인,
  위키 제목 검색, 다른 부서 위키 차단 — 모두 통과.
- 챗봇: 연차 20일(개정 반영), 광역시 숙박비 110,000원(수정 반영), 이번 달 일정, 근거 없음(숫자를 지어내지 않음),
  후속 질문, 모든 질문의 출처에 다른 부서 위키 없음 — 통과. **혼합 질문 1건이 503** — §9.3.
- 원본 교체(01, 근무시간 09:00~18:00 → 10:00~19:00): 작업 완료, 위키에 새 시각 반영, **다른 문서가 바꾼 연차 20일을
  되돌리지 않음.** 「옛 시각이 남지 않음」 실패는 점검 기준 오류였다(원본의 반차 표 09:00~14:00 은 바꾸지 않았다).
- 원본 삭제(06): 걷어내기 작업 완료, 문서 행 삭제, 위키에 06 인용 각주 0개.
- 첫 실행에서 점검 스크립트가 모델 중계 서버를 띄우지 않아 모델을 부르는 항목이 전부 연결 실패했다 — 스크립트를
  고쳐 다시 돌렸다(위 수치). 제품 문제가 아니다.
- 알려진 한계(참고): 공개 위키 검색(`GET /api/v1/wikis?keyword=`)은 제목만 본다(`WikiQueryService` 주석). 계약은
  「제목과 본문」이다. 이 브랜치 전부터 그랬다.

### 9.3 최종 측정에서 찾아 고친 것과 확인 측정

| 찾은 것 | 고친 것 (검토 승인) | 확인 |
| --- | --- | --- |
| hang-nth1: 첫 호출 하나만 멈춰도 작업 실패 | 멈춘 호출은 실행당 한 번, 남은 시간이 기다릴 시간의 두 배 이상일 때 다시 보낸다(e8aafc7·89d3055·b2024c9) | hang-nth1 **성공**(195초·5턴), hang-all 243초 실패(예상 ≈241) |
| edit-add-unsourced: 원본에 없는 USB 조항을 「무선망 기기 등록」 각주로 붙임 | lint `unsupported-claim`(새 각주 문장의 영문 낱말·숫자가 인용 원본 어디에도 없으면 근거 오류), 지시문 「요청해도 쓰지 않는다·비슷한 조항을 끌어다 붙이지 않는다」, 원본을 파일 이름 경로로도 읽기(abdd880·e9cd98e·428d71f·4dad4b8). 실제 위키 129문장 대조: 잡힘 1(진짜), 오탐 0 | 같은 요청 **거절**, 위키에 USB 없음, 10→5턴 |
| 챗봇이 조회 없이 신고 도구로 바로 답해 503 | 첫 모델 호출은 신고 도구를 빼고 조회 도구 중 하나를 반드시 부르게 한다(ae2c2a4). 그 전 단계로 조회 안내 재실행(134e17e·291e65e) | 혼합 질문 8회: 고치기 전 7/8 → **8/8** |

### 9.4 남은 것

- **챗봇 출처 누락:** 혼합 질문 8회 중 6회가 위키를 검색 발췌(`search_wiki`)만 보고 답해(값은 맞음) 위키가 출처에 빠졌다.
  지침은 「본문을 읽은 것만 근거」다. 검색으로 본 위키를 출처로 인정할지, 본문 읽기를 강제할지는 정책 결정이다.
- **공개 위키 본문 검색:** 위 「알려진 한계」. 이제 pg_bigm 검색 표(`wiki_search_chunk`)가 있어 붙일 수 있다.
- **큰 문서:** 30KB 문서를 6번에 나눠 읽어 토큰이 직전 측정보다 1.5배였다(n=1).

### 9.5 챗봇: 목차가 주 경로, 검색은 보조 (2026-12-08, 084b424·6407169)

§9.4 의 「챗봇 출처 누락」은 정책 문제가 아니라 지침 오류였다. 지침이 「목차 링크(`pages/….md`)는 파일 이름이고
wikiId 가 아니다 — search_wiki 로 찾아 read_wiki 하라」고 했는데, 이는 7월(링크가 무작위 파일 이름)의 사실이다.
지금은 Spring 이 목차를 wikiId 로 렌더하고(`WikiIndex.render`, 회귀 테스트 90b6751 — 병합 안 된
`fix/chatbot-index-drilldown` 에서 가져옴), 챗봇이 받는 목차는 모두 그 렌더 결과다(검토 확인). 옛 지침 때문에
챗봇이 목차 → 검색 → (가끔) 본문을 돌다 검색 발췌만 보고 답했다. 도구 설명(「목차에서 못 찾을 때 검색」)과
지침(「어떤 질문이든 먼저 검색」)도 어긋나 있었다.

지침을 「목차에서 골라 그 번호(와 그 목차의 범위)로 바로 read_wiki, 목차 제목·요약으로 알 수 없을 때만 검색,
발췌만 보고 답하지 않는다」로 고치고 도구 설명과 같은 문장을 쓰게 했다. 같은 혼합 질문 8회(실제 구성):

| | 고치기 전 | 고친 뒤 |
| --- | --- | --- |
| 답함 | 8/8 | 8/8 |
| 위키·일정 출처 둘 다 | 2/8 | **8/8** |
| 응답 시간 평균 | 14.5초 | 13.3초 |

가짜 조회 서버로 재는 하네스(`399da54`)는 가져오지 않았다 — 측정은 실제 구성에서만 한다.
