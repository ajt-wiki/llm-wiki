# AJT Postman 개발 계약

## 계약 버전

- 현재 버전: `2.2.1`
- 기준 요구사항: [현행 요구사항정의서](../requirements/요구사항정의서.md)
- 공개 API: 96개
- Spring Boot → FastAPI 내부 API: 5개
- FastAPI → Spring Boot Wiki 조회 API: 8개
- FastAPI → Spring Boot 일정 조회 API: 2개

> 세 방향 모두 `AJT-FastAPI-Internal-API` 컬렉션에 있다. 조회 API는 FastAPI가 호출자이고
> Spring Boot가 응답한다 — `baseVariable`이 `backendBaseUrl`인 요청이 그것이다.

URL, HTTP 메서드, 필드명, 필드 타입, 상태 코드와 P0 Saved Example은 프론트엔드·Spring Boot·FastAPI가 함께 사용하는 개발 계약이다. 바꿀 때는 아래 「계약 변경 절차」를 따른다.

## Import 순서

Postman에서 아래 파일 3개를 모두 Import한다.

1. `AJT-Backend-Public-API.postman_collection.json`
2. `AJT-FastAPI-Internal-API.postman_collection.json`
3. `AJT-Local.postman_environment.json`

`AJT Local` Environment를 선택하고 다음 값을 설정한다.

- `backendBaseUrl`: Spring Boot 로컬 주소
- `aiBaseUrl`: FastAPI 로컬 주소
- `internalApiKey`: Spring Boot와 FastAPI가 공유하는 내부 API 키
- `wikiCapability`: Wiki 조회 창구를 Postman에서 직접 호출해 볼 때만 채운다. 실제 운영에서는 Spring Boot가 변환·수정 요청마다 발급하므로 사람이 넣는 값이 아니다

Frontend는 `AJT Backend Public API`만 호출한다. `AJT FastAPI Internal API`는 Spring Boot만 호출한다.

공개 API 인증은 `AJT_ACCESS_TOKEN` HttpOnly 쿠키를 사용한다. 로그인 응답의 쿠키를 Postman Cookie Jar에 저장하고, 상태 변경 요청 전 `GET /api/v1/auth/csrf`로 받은 `XSRF-TOKEN` 값을 `csrfToken` 환경 변수와 `X-XSRF-TOKEN` 헤더로 전송한다. 로그아웃은 `POST /api/v1/auth/logout`이 인증 쿠키를 만료한다.

인증 쿠키는 남은 수명이 절반 아래일 때 요청이 오면 새로 내려 활동하는 동안 로그인이 이어진다. 화면이 사람의 조작 없이 저절로 다시 묻는 요청(메뉴 숫자·알림·AI 작업 진행 확인)에는 `X-AJT-Background: 1` 헤더를 붙인다. 서버는 이 요청을 인증만 하고 쿠키를 새로 내리지 않아, 켜 두기만 한 창은 정해진 시간이 지나면 로그아웃된다.

## Saved Example 사용법

P0 Request의 `Examples`에는 성공 응답과 대표 오류 응답이 저장되어 있다.

- 프론트엔드는 성공 Example을 화면 Mock 데이터와 응답 타입 작성 기준으로 사용한다.
- 백엔드는 요청 Docs와 성공·오류 Example을 Controller 응답 기준으로 사용한다.
- AI 서버는 내부 API 5개의 요청 본문과 Example을 Pydantic 모델 기준으로 사용한다.
- 실제 구현 응답이 Example과 다르면 틀린 쪽을 고친다. 계약을 고칠 때는 계약 변경 절차를 따른다.

## 공통 데이터 규칙

- JSON 필드명: `camelCase`
- Enum 값: 소문자 `snake_case`
- 업무 오류 코드: 대문자 `SNAKE_CASE`
- ID: JSON 문자열
- 날짜·시각: RFC 3339 UTC 문자열
- 날짜만 받는 조회 조건(`startDate`·`endDate`, `uploadedFrom`·`uploadedTo`, `createdFrom`·`createdTo`): 회사 시간대(백엔드 설정 `ajt.company.time-zone`, 기본 `Asia/Seoul`)의 하루로 읽는다. 시작일 0시부터 종료일 다음 날 0시 전까지다
- 목록 결과 없음: `[]`
- 단일 선택값 없음: `null`
- 페이지 응답: `items`, `page`, `size`, `totalCount`, `totalPages`
- FastAPI 내부 API 응답: 계약에 정의되지 않은 필드는 소비자가 무시한다. 추가 필드는 하위 호환으로 제공하며, 필수 필드의 삭제·의미 변경은 minor 이상 계약 버전 변경이 필요하다.

Wiki 변환·문맥 선택 오류 응답은 공통 오류 구조에 선택 필드 `failureStage`를 추가할 수 있다. 값은 `context_load`, `agent_timeout`, `agent_error`, `lint_failed`, `assemble`, `scope_changed`이며 Spring Boot는 이를 `ai_job.document_results` JSON의 문서별 실패 단계로 저장한다. `scope_changed`는 변환 중 같은 `scope_key`의 Wiki가 바뀌어 조회 시점의 버전과 일치하지 않아 반영하지 않고 종료한 경우다.

공통 오류 응답은 다음 구조를 사용한다.

```json
{
  "timestamp": "2026-07-27T09:00:00Z",
  "status": 400,
  "error": "Bad Request",
  "code": "INVALID_REQUEST",
  "message": "요청값을 확인해주세요.",
  "path": "/api/v1/example",
  "fieldErrors": [
    {
      "field": "title",
      "reason": "제목은 비어 있을 수 없습니다."
    }
  ]
}
```

필드 오류가 없으면 `fieldErrors`는 빈 배열로 반환한다.

답하지 않은 문의를 맡은 사람이 담당 자격을 잃어 막힌 오류(`INQUIRY_ASSIGNEE_HAS_PENDING`)에는 선택 필드 `pendingAssignees`가 붙는다. 막힌 사람을 모두 담는다: `[{ "userId": "7", "name": "김관리", "pendingCount": 2 }]`. 화면은 이 사람들의 문의만 넘긴 뒤 같은 요청을 다시 보낸다. 다른 오류에는 이 필드가 없다. 승인을 기다리는 자료가 있는 공간에 활성 관리자가 남지 않게 되어 막힌 오류(`SPACE_MANAGER_REQUIRED`)에는 선택 필드 `spacesNeedingManager`가 붙는다: `[{ "scopeKey": "S4f1c2a9b8d7e", "name": "영업", "pendingCount": 3 }]`. 화면은 그 공간에 다른 관리자를 정하게 한 뒤 같은 요청을 다시 보낸다. 권한이 없는 데이터의 존재를 숨겨야 하는 상세 조회는 요구사항에 따라 `404 Not Found`를 사용할 수 있다.

## P0 공개 API

첫 주 병렬 개발 시 다음 API부터 구현한다.

| 영역 | Method | Path |
|---|---|---|
| 인증 | POST | `/api/v1/auth/login` |
| 인증 | POST | `/api/v1/auth/signup` |
| 인증 | GET | `/api/v1/signup-departments` |
| 사용자 | GET | `/api/v1/me` |
| 사용자 | GET | `/api/v1/users` |
| 사용자 | POST | `/api/v1/signup-requests/{userId}/approve` |
| 부서 | GET | `/api/v1/departments` |
| 문서 | POST | `/api/v1/documents` |
| 문서 | GET | `/api/v1/ai-jobs/{jobId}` |
| Wiki | GET | `/api/v1/wiki-spaces` |
| Wiki | GET | `/api/v1/wiki-categories` |
| Wiki | GET | `/api/v1/wikis` |
| Wiki | GET | `/api/v1/wikis/{wikiId}` |
| 질문 | POST | `/api/v1/questions` |
| 질문 | GET | `/api/v1/questions` |
| 일정 | POST | `/api/v1/schedule-sources` |
| 일정 | GET | `/api/v1/schedules` |
| 일정 | POST | `/api/v1/schedules` |
| 일정 | GET | `/api/v1/schedules/{scheduleId}` |
| 문의 | GET | `/api/v1/inquiry-assignees` |
| 문의 | POST | `/api/v1/inquiries` |
| 문의 | GET | `/api/v1/inquiries` |
| 문의 | GET | `/api/v1/inquiries/{inquiryId}` |

FastAPI 내부 API 5개는 모두 P0다.

## 계약 변경 절차

계약과 그것을 쓰는 코드를 한 PR에서 함께 고친다. 영향받는 요청과 상대가 할 일은 PR 본문에 적는다.

1. `generate-postman-collections.mjs` 또는 `postman-contract-examples.mjs`에서 요청·응답과 Example을 고친다.
2. 하위 호환 변경은 patch, 호환되지 않는 변경은 minor 이상으로 `contractVersion`을 올린다. 이 문서의 「계약 버전」 절도 맞춘다.
3. `node docs/api/generate-postman-collections.mjs`로 컬렉션을 다시 만든다.
4. `node docs/api/validate-postman-collections.mjs`와 `node scripts/validate-artifact-consistency.mjs`로 확인한다.

생성된 JSON을 Postman에서 직접 수정한 뒤 생성기를 실행하면 변경 내용이 사라진다. CI는 `node docs/api/generate-postman-collections.mjs --check`로 저장된 JSON이 생성기 결과와 같은지 확인한다.
