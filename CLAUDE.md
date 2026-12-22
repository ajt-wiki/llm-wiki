# S15P11B106 — 사내 LLM Wiki 및 일정 관리 시스템

관리자가 업로드한 원본문서를 위키 편집자 에이전트가 LLM Wiki로 변환하고, 전체·공간·개인 일정을 관리하며, 챗봇으로 권한 내 지식·일정에 질의응답하는 서비스.

## 저장소 구성

| 경로 | 내용 |
| --- | --- |
| `backend/` | Spring Boot (Gradle, Java) API 서버 |
| `frontend/` | React 19 + Vite + Tailwind 4 |
| `ai/` | FastAPI (Python, uv) AI 서버 |
| `docs/` | 공통 문서 단일 관리 지점 (Single Source of Truth) |
| `docs/api/` | API 계약 (Postman Collection) |
| `.github/workflows/ci.yml` | PR·develop 검사 (GitHub Actions: 백엔드·화면·AI 시험, API 계약·산출물 정합성) |
| `Jenkinsfile` | 빌드·시험·배포 파이프라인 |

## 공통 문서 (docs/)

모든 분야(백엔드·프론트·AI)는 아래 문서를 기준으로 개발한다.
문서 내용은 다른 곳에 복사하지 않으며, 수정은 `docs/`에서만 한다.

- `docs/conventions/git-convention.md` — 브랜치·커밋·PR 규칙. **브랜치 생성·커밋·PR 전 반드시 읽는다.** 승인은 기다리지 않고 PR로 알린 뒤 직접 합친다.
- `docs/conventions/rest-api-convention.md` — REST API 설계 규칙. API 추가·수정 전 읽는다.
- `docs/requirements/요구사항정의서.md` — 기능·데이터 요구사항 확정본. 기능 구현 전 해당 FR/DR 항목을 확인한다.
- `docs/db/erd.sql` — DB 스키마 SSOT (현재 PostgreSQL 17 + `pg_bigm` 기준).
- `docs/ai-handoff.md` — 2026-07-31 챗봇 합치기 때의 인수인계 기록. 지금 상태는 `README.md`의 「프로젝트가 끝난 뒤 고친 것」을 본다.

> ⚠️ **DB 스키마 변경 원칙** (2026-12-15 변경 — 예전에는 팀원 합의 없이 바꿀 수 없었다)
> 합의 없이 바꿀 수 있다. 대신 아래를 **한 PR에서 모두** 지킨다.
>
> 1. `docs/db/erd.sql`, 엔티티 매핑, **이미 데이터가 있는 DB에 적용할 변경 SQL 파일**을 함께 고친다.
> 2. 변경 SQL 파일 첫머리에 바꾸는 이유를 한 줄로 적는다.
> 3. 전체 테스트를 통과시키고, 바꾼 부분은 H2가 아니라 **실제 PostgreSQL**에서도 시험한다. (예: `WikiSearchChunkPgBigmTest`)
> 4. PR 본문에 상대가 자기 DB에 적용할 방법을 적는다.
>
> 바꾸려던 것이 아닌데 코드와 ERD가 어긋나 있으면 **ERD를 정답으로 보고 코드(엔티티)를 ERD에 맞춘다.**
> AI 작업자는 사용자가 정한 범위 밖의 스키마를 스스로 바꾸지 않고 먼저 묻는다.

## 더 이상 적용하지 않는 규칙

여러 명이 분야를 나눠 일할 때 정한 것이다. 다른 문서에 남아 있어도 이 절이 우선한다.

- Jira 티켓 생성·상태 변경, Notion 공유
- PR 승인과 리뷰 대기 (`docs/conventions/rest-api-convention.md`의 사전 리뷰 포함)
- 분야별 담당자만 수정할 수 있다는 제한과 확인 절차 (`ai/CLAUDE.md`의 「담당 범위」). 범위 대신 PR로 알린다.

## API 계약 (docs/api/)

`docs/api/` 컬렉션은 프론트·Spring Boot·FastAPI가 함께 쓰는 개발 계약이다.
계약과 다르게 구현하지 않으며, 변경은 `docs/api/README.md`의 계약 변경 절차를 따른다.
CI는 `node docs/api/generate-postman-collections.mjs --check`, `node docs/api/validate-postman-collections.mjs`, `node scripts/validate-artifact-consistency.mjs`(지금 PostgreSQL ERD·문서 기준)가 모두 통과해야 한다.
