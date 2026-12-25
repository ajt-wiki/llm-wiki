# AJT — 사내 LLM Wiki 및 일정 관리 시스템

관리자가 올린 원본문서를 AI가 위키로 바꾸고, 전체·공간·개인 일정을 관리하며, 챗봇이 권한 안의 위키와 일정으로 답하는 서비스다.

| 경로 | 내용 | 지침 |
| --- | --- | --- |
| `backend/` | Spring Boot API 서버 | `backend/AGENTS.md` |
| `frontend/` | React 화면 | `frontend/AGENTS.md` |
| `ai/` | FastAPI AI 서버 | `ai/AGENTS.md` |
| `docs/` | 요구사항, 규칙, API 계약, DB 스키마 | 아래 표 |

폴더 안을 고치기 전에 그 폴더의 `AGENTS.md`를 읽는다. 자동으로 읽히지 않는 도구가 있다.

## 일하는 방식

- 문제의 원인이 있는 곳을 고친다. 백엔드·화면·AI 어느 쪽이든 필요하면 함께 고치고, 변경은 PR로 알린다.
- 요구사항은 의도한 동작, 코드와 테스트는 구현 상태를 확인하는 근거다. 둘이 다르면 차이를 먼저 밝힌다. 구조가 틀렸으면 우회하지 않고 고친다. 오래된 주석과 참조는 바로잡되 구현에 맞추려고 요구사항을 바꾸지 않는다.
- 결과를 알릴 때는 무엇으로 확인했는지 밝힌다. 단위 테스트, 서버를 띄운 HTTP 호출, 전체 구성(Spring + PostgreSQL + AI) 연동은 서로 다른 근거다.

## 기준 문서

| 할 일 | 볼 문서 |
| --- | --- |
| 기능의 의도와 범위 확인 | `docs/requirements/요구사항정의서.md`의 해당 FR·NFR 항목 |
| API 추가·변경 | `docs/conventions/rest-api-convention.md`, `docs/api/README.md` |
| DB 확인·변경 | `docs/db/erd.sql`, 아래 「DB 스키마 변경」 |
| 브랜치·커밋·PR | `docs/conventions/git-convention.md` |
| 최근에 바뀐 것과 남은 한계 | `README.md`의 「프로젝트가 끝난 뒤 고친 것」 |

`superpowers/`의 설계 문서와 `exec/`는 작성 당시의 기록이다. 지금의 규칙이나 구조로 읽지 않는다.

## API 계약

`docs/api/`의 Postman 컬렉션은 화면·Spring·FastAPI가 함께 쓰는 계약이다. 구현과 계약이 다르면 둘 중 틀린 쪽을 고쳐 맞춘다.
컬렉션 JSON은 생성 결과이므로 생성기를 고친다. 순서는 `docs/api/README.md`의 「계약 변경 절차」에 있다.

## DB 스키마 변경

`docs/db/erd.sql`이 기준이다. 의도하지 않은 차이라면 엔티티를 ERD에 맞춘다. 요청받은 범위를 넘는 스키마 변경은 먼저 사용자에게 묻는다.

스키마를 바꿀 때는 한 PR에 다음을 함께 담는다.

1. `docs/db/erd.sql`, 엔티티 매핑, 이미 데이터가 있는 DB에 적용할 `docs/db/changes/`의 SQL 파일. SQL 파일 첫머리에 바꾸는 이유를 한 줄로 적는다.
2. 바꾼 부분을 실제 PostgreSQL에서 확인하는 시험. H2는 PostgreSQL과 동작이 다르다.
3. 상대가 자기 DB에 적용할 방법(PR 본문).

## 검사

CI(`.github/workflows/ci.yml`)는 세 서버와 배포 스크립트의 시험, 그리고 다음을 확인한다. 계약·ERD·요구사항을 고쳤으면 루트에서 돌린다.

```bash
node docs/api/generate-postman-collections.mjs --check
node docs/api/validate-postman-collections.mjs
node scripts/validate-artifact-consistency.mjs
```

## 이 지침을 고칠 때

- 여러 작업에 계속 쓰이고, 코드나 검사만 봐서는 알기 어려운 사실과 판단 기준만 적는다.
- 한 번 겪은 실수는 금지 문장으로 옮기지 않는다. 시험·검사·코드로 막고, 사연은 커밋이나 설계 기록에 남긴다.
- 규칙이 바뀌면 원래 문장을 고치거나 지운다. 예외나 무효 목록을 덧붙이지 않는다.
- 작업 계획은 그 작업이 끝나면 지운다. 계획에 적은 제약은 그 작업에만 맞는다. 오래 남길 설계 이유는 설계 문서에 적는다.
- Claude와 Codex가 `AGENTS.md` 하나를 함께 읽는다. `CLAUDE.md`가 있으면 Claude는 `AGENTS.md` 대신 그것을 읽으므로 따로 두지 않는다.
