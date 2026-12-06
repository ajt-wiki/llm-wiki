# 2026-12-08 에이전트 안정화 전후 실제 구성 측정 — 비용 없는 사례

> 설계 [`2026-12-07-agent-reliability-design.md`](../superpowers/specs/2026-12-07-agent-reliability-design.md)
> §8 의 측정 가운데 **유효한 모델 키 없이 돌릴 수 있는 사례만** 돌린 기록이다(계획 Task 9 Step 1).
> 측정 당시 `ai/src/.env` 의 키는 공식 API·GMS 모두 401 이어서 모델이 실제로 답하는 사례는 하나도
> 돌릴 수 없었다. **이 문서의 숫자는 "멈춘 모델 호출을 얼마나 빨리, 어떤 단계로 포기하는가" 와
> "다른 범위 두 업로드가 언제 모델에 닿는가" 뿐이다. 성공률·턴·토큰에 대한 주장은 없다.**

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
