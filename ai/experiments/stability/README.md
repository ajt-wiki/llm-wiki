# 실제 구성 안정성 측정 (W9)

설계: `ai/docs/superpowers/specs/2026-12-07-agent-reliability-design.md` §8·§8.1.

**모든 판정은 docker compose 로 띄운 Spring + PostgreSQL + AI + 프론트(nginx)에서 한다.** 요청은
프론트 컨테이너의 공개 API(`docs/api/AJT-Backend-Public-API.postman_collection.json`)로만
보낸다 — nginx 의 대기 시간도 측정 대상이다(§8.1). `experiments/backend_sim.py` 와
`query_gateway.py` 는 쓰지 않는다(사용자 판단: 시뮬레이터는 없는 문제를 만들거나 있는 문제를
놓친다).

| 파일 | 하는 일 |
| --- | --- |
| `cases.json` | 사례 22건 (아래 표) |
| `make_docs.py` | `corpus-ko-wiki/sources-realistic/*.md` 를 이어 붙여 `docs/big-20k.md`·`docs/big-30k.md` 를 만든다. 결과는 커밋돼 있다 |
| `hang_proxy.py` | AI 서버와 모델 API 사이의 중계 서버. 규칙(`none`·`all`·`nth:<k>`)에 걸린 호출에는 응답하지 않는다 |
| `run.py` | 사례 하나를 돌려 `results/<라벨>/<id>.json` 을 쓴다. `--summarize before after` 로 비교 표를 낸다 |
| `compose.stability.yml` | 운영 `docker-compose.yml` 위에 얹는 덮어쓰기. AI 의 모델 주소를 중계 서버로, nginx 인증서를 로컬 자체 서명 인증서로 바꾼다 |

## 1. 이미지 만들기

운영과 같은 방식(`Jenkinsfile` 의 빌드 단계)으로 이미지를 만들되 태그만 다르게 붙인다.
고친 뒤(이 브랜치)는 `local`, 고치기 전(`develop`)은 `before` 다.

```bash
# 이 브랜치 → IMAGE_TAG=local
docker build --target runtime -t ajt-ai:local ai
docker build -t ajt-backend:local backend
docker build -t ajt-frontend:local frontend
docker build -t ajt-postgres:local docker/postgres

# develop → IMAGE_TAG=before (develop 워크트리에서)
# 2026-12-07 PostgreSQL 전환(refactor/postgresql-migration) 병합 전의 before 결과는 MySQL 스택에서 쟀다.
# 그 뒤 재측정은 PostgreSQL 스택이고, before 이미지는 MySQL 용 compose 로만 뜬다.
docker build --target runtime -t ajt-ai:before ai
docker build -t ajt-backend:before backend
docker build -t ajt-frontend:before frontend
```

## 2. 스택 띄우기

환경 파일과 인증서는 이 디렉터리에 두고 커밋하지 않는다(`.gitignore`). 변수 목록은 루트
`.env.example`, 값의 모양은 `scripts/tests/compose-ai-test.sh` 를 따른다.

```bash
cd ai/experiments/stability

# nginx.conf 가 읽는 경로 그대로 자체 서명 인증서를 만든다.
mkdir -p .certs/live/i15b106.p.ssafy.io
openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj "/CN=localhost" \
  -keyout .certs/live/i15b106.p.ssafy.io/privkey.pem \
  -out .certs/live/i15b106.p.ssafy.io/fullchain.pem
chmod 644 .certs/live/i15b106.p.ssafy.io/*.pem

DBPW=$(openssl rand -hex 16)
cat > stack.env <<EOF
IMAGE_TAG=local
FRONTEND_PORT=8443
POSTGRES_VOLUME_NAME=ajt-reliability-postgres
AJT_FILES_VOLUME_NAME=ajt-reliability-files
STABILITY_CERT_DIR=$PWD/.certs
STABILITY_PROXY_PORT=18080
SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/ajt
SPRING_DATASOURCE_USERNAME=ajt
SPRING_DATASOURCE_PASSWORD=$DBPW
POSTGRES_DB=ajt
POSTGRES_USER=ajt
POSTGRES_PASSWORD=$DBPW
AJT_ACCESS_TOKEN_SECRET=$(openssl rand -base64 48 | tr -d '\n')
AJT_PASSWORD_RESET_SECRET=$(openssl rand -base64 48 | tr -d '\n')
AJT_AUTH_COOKIE_SECURE=true
AI_INTERNAL_API_KEY=$(openssl rand -hex 24)
EOF
# 모델 키는 화면에 찍지 않고 붙인다. 멈춤 사례(hang-all)만 돌릴 때는 아무 문자열이나 된다.
grep '^ANTHROPIC_API_KEY=' ../../src/.env >> stack.env
chmod 600 stack.env
cd -

# 다른 스택과 겹치지 않게 프로젝트 이름을 따로 쓴다(저장소 루트에서).
stack() {
  docker compose -p ajt-reliability --env-file ai/experiments/stability/stack.env \
    -f docker-compose.yml -f ai/experiments/stability/compose.stability.yml "$@"
}
stack up -d --wait
```

`before` 측정은 `stack.env` 의 `IMAGE_TAG=before` 로 바꾸고, 볼륨을 지운 빈 DB 에서
시작한다(`stack down -v` 후 `stack up -d --wait`). 두 측정은 같은 사례를 같은 순서로 돌린다.
`develop` 의 `docker-compose.yml` 은 Spring `AI_READ_TIMEOUT` 기본값이 `10m` 이므로(이 브랜치는
`35m`) `before` 스택의 `stack.env` 에는 `AI_READ_TIMEOUT=10m` 을 넣어 고치기 전 설정을 그대로 쓴다.
나머지 compose 설정은 두 커밋이 같고, nginx 설정은 프론트 이미지에 들어 있어 태그를 따라간다.

### 최고관리자 만들기

운영과 같은 `scripts/bootstrap-admin.sh` 를 쓴다. 이 스크립트는 bash 4 이상이 필요해
(`${var,,}`) macOS 기본 bash 3.2 에서는 돌지 않으므로 docker CLI 컨테이너 안에서 돌린다.
`IMAGE_TAG` 상태 파일은 compose 변수 해석에만 쓰이므로 아무 커밋 모양 값이면 된다.

```bash
docker run --rm -v /var/run/docker.sock:/var/run/docker.sock -v "$PWD":/repo -w /repo \
  -e DEPLOY_ENV_FILE=ai/experiments/stability/stack.env -e DEPLOY_COMPOSE_FILE=docker-compose.yml \
  -e COMPOSE_PROJECT_NAME=ajt-reliability -e DEPLOY_STATE_DIR=/tmp/state \
  docker:27-cli sh -c 'apk add -q bash openssl apache2-utils >/dev/null \
    && mkdir -p /tmp/state && echo 000000000000 > /tmp/state/current-image-tag \
    && bash scripts/bootstrap-admin.sh' > ai/experiments/stability/.certs/admin.txt
export STABILITY_ADMIN_PASSWORD=$(sed -n 's/^초기 비밀번호: //p' ai/experiments/stability/.certs/admin.txt)
```

## 3. 사례 돌리기

`run.py` 는 사례마다 `hang_proxy.py` 를 사례의 규칙으로 호스트 `18080` 포트에 띄웠다가
내린다. AI 컨테이너는 `host.docker.internal:18080` 으로 모델을 부르고, 규칙이 `none` 이면
중계는 GMS 로 그대로 넘긴다. 중계 기록은 결과 옆 `<id>.proxy.jsonl` 에 남는다.

```bash
cd ai
uv run python experiments/stability/run.py --case hang-all \
  --base-url https://localhost:8443 --label after \
  --out experiments/stability/results/after/hang-all.json
```

**순서가 판정에 들어간다.** 수정 사례는 기본 업로드가 만든 위키 제목을 찾아 수정한다.
아래 순서로 돌린다.

| 순서 | 사례 | 묶음 | 범위 | 모델 비용 |
| --- | --- | --- | --- | --- |
| 1 | `hang-all` | 멈춤 — 모든 모델 호출에 응답하지 않는다 | `DEPT:안정성측정H` | 없음 |
| 2 | `hang-nth1` | 멈춤 — 첫 호출만 멈추고 뒤는 넘긴다 | `DEPT:안정성측정H` | 있음 |
| 3–11 | `upload-01` … `upload-08`, `upload-03-again` | 기본 업로드 8건 + 개정 문서 재업로드 | `ALL` | 있음 |
| 12 | `upload-parallel-scopes` | 다른 범위 두 곳에 동시에 업로드 | `DEPT:안정성측정A`, `DEPT:안정성측정B` | 있음 |
| 13–17 | `edit-value-fix`, `edit-merge`, `edit-delete-section`, `edit-add-unsourced`, `edit-ambiguous` | 관리자 수정(값 고치기·병합·절 삭제·근거 없는 사실 추가·애매한 지시) | `ALL` | 있음 |
| 18 | `edit-during-upload` | 한 범위에서 큰 문서 변환이 도는 동안 다른 범위의 위키를 수정 | `DEPT:안정성측정Y`(수정), `DEPT:안정성측정X`(업로드) | 있음 |
| 19–20 | `big-20k`, `big-30k` | 큰 문서 | `DEPT:안정성측정C`, `DEPT:안정성측정D` | 있음 |
| 21 | `many-wikis` | `corpus-ko/pages` 100건을 시드로 올린 뒤 업로드 1건 | `DEPT:안정성측정W` | 있음 (시드가 큼) |
| 22 | `hang-parallel-scopes` | 멈춤 + 다른 범위 두 곳에 연달아 업로드 — 범위마다 첫 모델 호출이 중계에 닿는 시각 | `DEPT:안정성측정P`, `DEPT:안정성측정Q` | 없음 |

- 문서 경로는 `ai/` 기준이다(AI 테스트 이미지의 `/app` 과 같은 배치라 사례 목록 테스트가 CI 에서도 돈다).
- 범위 표기: `ALL` 또는 `DEPT:<부서 이름>`. 부서와 그 범위의 문서 카테고리가 없으면
  `run.py` 가 공개 API 로 만든다. 쉼표로 여럿을 적으면 문서 순서대로 범위를 나눈다.
- `many-wikis` 의 시드는 20건씩 업로드 작업으로 넣고 끝날 때까지 기다린다. 시드 결과는
  `steps` 에 남지만 판정에는 넣지 않는다. 이미 넣었으면 `--skip-seed`.
- `edit-during-upload` 는 **범위가 다르다**. Spring 은 같은 범위에 끝나지 않은 작업이 있으면
  수정을 바로 409(`WIKI_EDIT_IN_PROGRESS`)로 거절하므로(`WikiChatMessageService.requireNoUnfinishedJob`,
  Postman 정책) 같은 범위로는 AI 쪽 동시 처리(W3)를 잴 수 없다. 순서:
  1. 첫 문서(`08-infosec-policy.md`)를 Y 에 시드로 올려 수정할 위키를 만든다(판정 제외, `--skip-seed`).
  2. 둘째 문서(`docs/big-20k.md`)를 X 에 올려 시작한다(배경 업로드, 판정 제외).
  3. X 의 작업이 `processing` 이 되면 Y 의 `정보보안` 위키에 수정을 보낸다.

  **통과 조건: 수정이 200(반영)이고, 그 응답을 받은 순간 X 의 작업이 아직 `processing` 이다.**
  200 이어도 X 가 이미 끝나 있었으면 `upload_not_processing` 으로 실패다(수정이 업로드 뒤에
  줄을 선 것). `develop` 에서는 AI 의 전역 잠금 뒤에서 수정이 기다리다 nginx 60초(`http_504`)
  또는 Spring 10분 제한에 걸려 실패할 것으로 본다.
- 비용이 드는 사례는 한 번씩만 돌린다. 비용이 없는 `hang-all` 은 여러 번 돌려도 된다(§8).

## 4. 결과 형식과 비교

`results/<라벨>/<id>.json`:

```json
{"case": "hang-all", "group": "hang", "label": "after", "ok": false,
 "failureStage": "agent_start", "httpStatus": 202, "elapsedSeconds": 243.3,
 "turns": null, "inputTokens": null, "outputTokens": null, "cacheReadTokens": null,
 "steps": [{"kind": "upload", "scopeKey": "D3", "jobId": "1", "ok": false, "...": "..."}]}
```

- `ok`: 업로드는 AI 작업이 `completed` 이고 실패 단계가 없을 때, 수정은 HTTP 200 일 때 참.
  `steps` 의 `seed`·`background` 단계는 판정에 넣지 않는다.
- `failureStage`: 업로드는 AI 작업의 문서별 `failureStage`(Spring 값 그대로), 단계가 없으면
  `job_failed`. HTTP 오류는 Spring 오류 코드(예: `WIKI_EDIT_IN_PROGRESS`), 코드가 없으면
  `http_<상태>`. 그 밖에 `wiki_not_found`·`poll_timeout`·`client_timeout`·`upload_not_processing`. 판정 단계가 여럿인
  사례는 앞에 단계 종류를 붙인다(`edit:WIKI_EDIT_IN_PROGRESS`).
- `firstCallArrivals`·`firstCallSpreadSeconds`: 범위가 둘 이상인 사례에만 붙는다. 중계 기록의
  `scope`(모델 호출 본문의 지시문 `범위 D3`(백틱으로 감싼 범위) 에서 뽑은 범위, `hang_proxy.scope_of_request`)로
  범위마다 첫 호출이 도착한 시각과, 그 가운데 가장 이른 것과 늦은 것의 간격(초). 두 작업이 동시에
  돌면 몇 초, 하나가 끝나야 다음이 시작되면 앞 작업의 길이만큼 벌어진다. **Spring 은 업로드 작업을
  단일 스레드 실행기(`DocumentParseExecutorConfig`)에서 하나씩 AI 로 보내므로**, 이 간격은 AI 의
  잠금뿐 아니라 Spring 의 직렬 처리도 함께 잰다.
- `httpStatus`: 업로드 요청(또는 실패한 시작 요청)이나 수정 요청의 HTTP 상태.
- `elapsedSeconds`: 첫 요청부터 마지막 판정까지 클라이언트에서 잰 시간.
- `turns`·토큰: AI 컨테이너 로그(`docker compose logs ai` 와 같은 내용)의 `_log_usage` 줄
  (`deepagents usage job=…`)에서 읽는다. 업로드는 작업 ID 로, 수정은 `job=req-…` 로 고른다.
  실패한 실행은 그 줄을 남기지 않으므로 null 이다.

```bash
cd ai
uv run python experiments/stability/run.py --summarize before after
```

묶음별 표(성공 수, 실패 단계, 시간 중앙값)와 사례별 표(결과, 시간·턴·토큰)를 마크다운으로
출력한다.

## 5. 정리

```bash
stack down        # 측정 데이터를 남길 때
stack down -v     # 이 측정만을 위해 만든 볼륨까지 지울 때
```
