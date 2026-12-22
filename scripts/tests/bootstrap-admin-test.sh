#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
BOOTSTRAP_SCRIPT="${REPO_ROOT}/scripts/bootstrap-admin.sh"
TEST_ROOT="$(mktemp -d)"
trap 'rm -rf "$TEST_ROOT"' EXIT

FAKE_BIN="${TEST_ROOT}/bin"
FAKE_DOCKER_LOG="${TEST_ROOT}/docker.log"
FAKE_OPENSSL_LOG="${TEST_ROOT}/openssl.log"
ENV_FILE="${TEST_ROOT}/deploy.env"
COMPOSE_FILE="${TEST_ROOT}/compose.yml"
STATE_DIR="${TEST_ROOT}/state"
mkdir -p "$FAKE_BIN" "$STATE_DIR"
touch "$ENV_FILE"
printf 'services: {}\n' > "$COMPOSE_FILE"
printf '0123456789ab\n' > "${STATE_DIR}/current-image-tag"

cat > "${FAKE_BIN}/docker" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail

printf '%s\n' "$*" >> "$FAKE_DOCKER_LOG"
sql="$(cat)"
printf '%s\n%s\n' '---SQL---' "$sql" >> "$FAKE_DOCKER_LOG"

if [[ "$sql" == *"SELECT COUNT(*)"* ]]; then
  printf '%s\n' "${FAKE_MEMBER_EXISTS:-0}"
fi
EOF

cat > "${FAKE_BIN}/openssl" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
printf 'called\n' >> "$FAKE_OPENSSL_LOG"
printf '0123456789abcdef0123456789abcdef\n'
EOF

cat > "${FAKE_BIN}/htpasswd" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
printf ':%s\n' '$2y$12$abcdefghijklmnopqrstuv12345678901234567890123456789'
EOF

chmod +x "${FAKE_BIN}/docker" "${FAKE_BIN}/openssl" "${FAKE_BIN}/htpasswd"

export PATH="${FAKE_BIN}:${PATH}"
export FAKE_DOCKER_LOG
export FAKE_OPENSSL_LOG
export DEPLOY_ENV_FILE="$ENV_FILE"
export DEPLOY_COMPOSE_FILE="$COMPOSE_FILE"
export DEPLOY_STATE_DIR="$STATE_DIR"
export COMPOSE_PROJECT_NAME=ajt-prod

fail() {
  printf 'FAIL: %s\n' "$*" >&2
  exit 1
}

assert_equals() {
  local expected="$1"
  local actual="$2"
  local message="$3"
  [[ "$actual" == "$expected" ]] || fail "${message}: expected=${expected}, actual=${actual}"
}

test_rejects_invalid_email_before_database_call() {
  : > "$FAKE_DOCKER_LOG"

  set +e
  bash "$BOOTSTRAP_SCRIPT" "invalid'@example.com" >/dev/null 2>&1
  local status=$?
  set -e

  assert_equals "2" "$status" "잘못된 이메일의 종료 코드"
  [[ ! -s "$FAKE_DOCKER_LOG" ]] || fail "잘못된 이메일로 DB를 호출함"
}

test_requires_email_before_database_call() {
  : > "$FAKE_DOCKER_LOG"

  set +e
  bash "$BOOTSTRAP_SCRIPT" >/dev/null 2>&1
  local status=$?
  set -e

  assert_equals "2" "$status" "이메일을 빠뜨렸을 때의 종료 코드"
  [[ ! -s "$FAKE_DOCKER_LOG" ]] || fail "이메일 없이 DB를 호출함"
}

test_existing_admin_does_not_generate_new_password() {
  : > "$FAKE_DOCKER_LOG"
  : > "$FAKE_OPENSSL_LOG"

  set +e
  FAKE_MEMBER_EXISTS=1 bash "$BOOTSTRAP_SCRIPT" admin@ajt.local >/dev/null 2>&1
  local status=$?
  set -e

  assert_equals "3" "$status" "이미 존재하는 관리자의 종료 코드"
  [[ ! -s "$FAKE_OPENSSL_LOG" ]] || fail "기존 관리자에게 새 비밀번호를 생성함"
}

test_creates_one_admin_with_random_password() {
  local output="${TEST_ROOT}/bootstrap.out"
  local normalized_sql
  : > "$FAKE_DOCKER_LOG"
  : > "$FAKE_OPENSSL_LOG"

  FAKE_MEMBER_EXISTS=0 bash "$BOOTSTRAP_SCRIPT" admin@ajt.local > "$output"

  assert_equals "1" "$(grep -c '^called$' "$FAKE_OPENSSL_LOG")" "랜덤 비밀번호 생성 횟수"
  assert_equals "1" "$(grep -c '^이메일: admin@ajt.local$' "$output")" "이메일 출력 횟수"
  assert_equals "1" "$(grep -c '^초기 비밀번호: 0123456789abcde$' "$output")" \
    "초기 비밀번호 출력 횟수"
  grep -q "INSERT INTO member" "$FAKE_DOCKER_LOG" || fail "member INSERT가 없음"
  grep -q "VALUES ('최고관리자')" "$FAKE_DOCKER_LOG" \
    || fail "최고관리자 전용 부서를 생성하지 않음"
  tr -d '[:space:]' < "$FAKE_DOCKER_LOG" | grep -q "'SUPER_ADMIN','APPROVED','ACTIVE'" \
    || fail "최고관리자 상태값이 잘못됨"

  normalized_sql="$(tr -d '[:space:]' < "$FAKE_DOCKER_LOG")"
  grep -q "INSERT INTO wiki_scope" "$FAKE_DOCKER_LOG" \
    || fail "ALL Wiki 공간 INSERT가 없음"
  grep -q "VALUES('ALL','전체공개','wiki/ALL/index.md',0)" <<< "$normalized_sql" \
    || fail "ALL Wiki 공간 값이 잘못됨"
  grep -q "INSERT INTO document_category" "$FAKE_DOCKER_LOG" \
    || fail "ALL 기본 문서 카테고리 INSERT가 없음"
  grep -q "VALUES('ALL','일반','전체공개문서기본카테고리')" <<< "$normalized_sql" \
    || fail "ALL 기본 문서 카테고리 값이 잘못됨"
  # 백엔드가 이름으로 찾는 분류다. 이름은 코드의 상수에서 읽어 둘이 어긋나면 여기서 걸린다.
  local admin_instruction
  admin_instruction="$(sed -n 's/.*ADMIN_INSTRUCTION = "\(.*\)";/\1/p' \
    "${REPO_ROOT}/backend/src/main/java/com/ajt/backend/domain/document/model/DocumentCategory.java")"
  [[ -n "$admin_instruction" ]] || fail "관리자 지시 분류 이름을 코드에서 읽지 못함"
  grep -q "('ALL', '${admin_instruction}'," "$FAKE_DOCKER_LOG" \
    || fail "ALL 공간에 「${admin_instruction}」 분류가 없음 — 전체 공개 위키를 AI 로 고칠 수 없다"
  assert_equals "1" "$(grep -c '^BEGIN;' "$FAKE_DOCKER_LOG")" "트랜잭션 시작 횟수"
  assert_equals "1" "$(grep -c '^COMMIT;' "$FAKE_DOCKER_LOG")" "트랜잭션 커밋 횟수"
  if grep -Eiq '(^|[[:space:];])(DELETE|TRUNCATE|DROP)([[:space:]]|$)' "$FAKE_DOCKER_LOG"; then
    fail "부트스트랩 SQL에 파괴적 명령이 포함됨"
  fi
}

# README 의 처음 띄우기는 deploy.sh 를 거치지 않아 배포 상태 파일이 없다. 태그를 직접 주면 그것으로 충분하다.
test_uses_given_image_tag_without_deploy_state() {
  : > "$FAKE_DOCKER_LOG"

  DEPLOY_STATE_DIR="${TEST_ROOT}/no-state" IMAGE_TAG=fedcba987654 \
    bash "$BOOTSTRAP_SCRIPT" admin@ajt.local >/dev/null \
    || fail "IMAGE_TAG를 줬는데 배포 상태 파일을 요구함"
  grep -q "INSERT INTO member" "$FAKE_DOCKER_LOG" || fail "member INSERT가 없음"
}

test_requires_deploy_state_without_image_tag() {
  : > "$FAKE_DOCKER_LOG"

  set +e
  env -u IMAGE_TAG DEPLOY_STATE_DIR="${TEST_ROOT}/no-state" \
    bash "$BOOTSTRAP_SCRIPT" admin@ajt.local >/dev/null 2>&1
  local status=$?
  set -e

  assert_equals "2" "$status" "배포 상태 파일도 태그도 없을 때의 종료 코드"
  [[ ! -s "$FAKE_DOCKER_LOG" ]] || fail "배포한 이미지를 모르는데 DB를 호출함"
}

test_rejects_invalid_email_before_database_call
test_requires_email_before_database_call
test_existing_admin_does_not_generate_new_password
test_creates_one_admin_with_random_password
test_uses_given_image_tag_without_deploy_state
test_requires_deploy_state_without_image_tag

printf 'PASS: bootstrap-admin.sh behavior\n'
