# 문서 관리 — 라우트/상태 확정 문서

문서 관리 와이어프레임 16화면 중 실제로 URL을 가지는 라우트와, 모달·다이얼로그·로컬 state로
처리해야 하는 화면을 구분하기 위한 문서입니다. 코드는 포함하지 않습니다.

**판단 기준**: 브라우저 뒤로가기로 돌아갈 수 있어야 하면 라우트, 아니면 상태(모달·다이얼로그·로컬 state)입니다.

상태값은 [ERD](db/erd.sql)의 `document.status`와 `ai_job.status`를, 동작은 [요구사항](requirements/요구사항정의서.md)의 문서 관리와 비동기 Wiki 작업 항목을 따릅니다.

---

## 1. 문서 처리 상태 전이도

`document.status` (`docs/db/erd.sql`의 `document` 표): `UPLOADED`, `PARSING`, `PROCESSING`, `COMPLETED`, `FAILED`, `DELETING`, `CANCELLED`.
`DELETING`은 삭제 요청을 받아 위키에서 내용을 빼는 동안의 상태이며, 다 빼면 분류·승인이 끝난 문서는 「지운 자료」로 옮기고 그 밖의 문서는 바로 지웁니다.

```mermaid
stateDiagram-v2
    [*] --> UPLOADED: 업로드 완료 (FR-DOC-001)

    UPLOADED --> PARSING: AI 작업 시작, 텍스트 추출 개시
    PARSING --> PROCESSING: 텍스트 추출 완료, Wiki 변환 개시
    PROCESSING --> COMPLETED: 변환 결과 Wiki에 즉시 반영 (FR-WIKI-003)

    PARSING --> FAILED: 추출 실패 (OCR 대체도 실패, FR-DOC-002)
    PROCESSING --> FAILED: 변환 실패 (근거 부족·타임아웃 등)
    UPLOADED --> CANCELLED: 작업 중단 시점에 아직 처리 시작 전 (FR-AI-007)
    PARSING --> CANCELLED: 작업 중단, 처리 중이던 문서는 완료까지 진행 후 이 문서부터 중단
    PROCESSING --> CANCELLED: 작업 중단, 처리 중이던 문서는 완료까지 진행 후 이 문서부터 중단

    FAILED --> PARSING: 재처리, 기존 파싱 파일 없음 (FR-DOC-005)
    FAILED --> PROCESSING: 재처리, 유효한 기존 파싱 파일 재사용 (FR-DOC-005)
    CANCELLED --> PARSING: 재처리, 기존 파싱 파일 없음
    CANCELLED --> PROCESSING: 재처리, 유효한 기존 파싱 파일 재사용

    COMPLETED --> [*]
```

**주의**
- `FAILED`·`CANCELLED`만 재처리 가능합니다(FR-DOC-005). 공간 이동 후 옛 공간에서 내용을 빼는 작업(`removalPending`)은 별개이며 문서 상태와 무관하게 재시도할 수 있습니다.
- OCR은 `PARSING` 내부 처리이며 별도 상태로 노출하지 않습니다(FR-DOC-002).
- 교체가 `completed`까지 가면 옛 파일은 지난 버전(`document_version`)으로 남습니다. 지난 버전으로 되돌리기와 따로 올린 문서를 새 버전으로 합치기도 교체와 같은 길을 갑니다.
- 보관 설정에서 남길 개수를 정하면 하루에 한 번 오래된 지난 버전의 파일만 지우고 `file_removed_at`을 적습니다. 기록은 남지만 그 버전을 내려받거나 되돌릴 수는 없습니다(`VERSION_FILE_REMOVED`).
- 문서 교체·삭제(FR-DOC-003)는 해당 `scope_key`의 최신 원본문서 기준으로 재처리를 트리거하며, 이때도 이 전이도를 따릅니다.

---

## 1-1. 승인 상태

`document.approval_status` (`docs/db/erd.sql`): `PENDING`, `APPROVED`, `REJECTED`. 처리 상태와 따로 움직입니다.

```mermaid
stateDiagram-v2
    [*] --> APPROVED: 공간 관리자가 자기 공간에 올림
    [*] --> PENDING: 구성원이 올림
    PENDING --> APPROVED: 공간 관리자가 승인 (AI 작업이 만들어짐)
    PENDING --> APPROVED: 이미 있는 자료의 새 버전으로 합침
    PENDING --> REJECTED: 공간 관리자가 이유를 적고 반려
    REJECTED --> PENDING: 올린 사람이 파일을 바꿈
```

- 승인 전 자료의 `document.status`는 늘 `UPLOADED`입니다. 화면은 승인 상태를 먼저 보고, 승인된 뒤에만 처리 상태를 보여 줍니다(`features/document/uploadState.js`).
- 승인 전 자료는 올린 사람과 그 공간의 관리자에게만 보이고, AI가 읽지 않습니다.
- 승인과 합치기 요청에는 관리자가 **열어 본 파일의 `contentHash`**를 담습니다. 그사이 올린 사람이 파일을 바꿨으면 `409 DOCUMENT_CHANGED`로 거절되어, 보지 않은 파일이 승인되지 않습니다. 미리보기 캐시도 `contentHash`별로 나눕니다.
- 공간과 카테고리를 아직 정하지 않은 자료는 올린 사람에게만 보이고 승인 대상이 아닙니다.

---

## 2. AI 작업 상태 전이도

`ai_job.status` (`docs/db/erd.sql`의 `ai_job`): `WAITING`, `PROCESSING`, `COMPLETED`, `FAILED`, `CANCELLED`

```mermaid
stateDiagram-v2
    [*] --> WAITING: 문서별 공간을 확정하고 작업 생성 (POST /ai-jobs, 202 응답)

    WAITING --> PROCESSING: 작업자가 대기열에서 집음
    PROCESSING --> WAITING: 처리하던 서버가 멈춤 (남은 문서부터 다시 처리)
    WAITING --> CANCELLED: 시작 전에 중단
    PROCESSING --> COMPLETED: document_ids 전체를 순서대로 처리 완료

    PROCESSING --> FAILED: 모든 문서 실패, 또는 처리하던 서버가 세 번 멈춤
    PROCESSING --> CANCELLED: 관리자가 진행 중 작업을 중단 (FR-AI-007)

    FAILED --> [*]
    CANCELLED --> [*]
    COMPLETED --> [*]
```

**도메인 규칙 (반드시 반영)**
- 작업은 만들어지는 순간 대기열(`ai_job` 테이블)에 들어가고 작업자가 순서대로 집어 처리합니다. 공간 관리자가 공간을 정해 올리면(`POST /documents`) 바로 작업이 생깁니다. 공간을 정하지 않고 올린 자료는 공간을 정한 뒤 `POST /ai-jobs`를 불러야, 구성원이 올린 자료는 관리자가 승인해야 생깁니다. `POST /ai-jobs/{jobId}/start`는 작업자를 깨우기만 하므로 여러 번 불러도 안전합니다(끝난 작업은 409).
- 재처리(`POST /documents/{id}/retry`), 파일 교체, 삭제·공간 이동으로 생기는 작업도 같은 대기열에 들어갑니다.
- 작업 1건은 `document_ids`에 담긴 문서를 업로드 순서대로 1건씩 처리합니다(FR-AI-003). **같은 공간**의 두 작업이 함께 `PROCESSING`일 수 없습니다(`uk_ai_job_scope_processing`). 공간이 다르면 함께 처리합니다.
- 개별 문서 실패는 작업 전체 실패가 아닙니다. 실패한 문서만 `document.status = FAILED`로 기록하고 나머지는 계속 진행하며, 작업은 `COMPLETED`로 끝날 수 있습니다(FR-AI-004).
- 작업 중단(`PROCESSING → CANCELLED`) 시 처리 중이던 문서는 강제 중단하지 않고 완료 후 멈춥니다. 이미 반영된 문서분은 유지하고, 남은 미처리 문서만 `document.status = CANCELLED`로 기록합니다(FR-AI-007). UI에서 "즉시 중단"으로 표현하면 안 됩니다.
- 처리하던 서버가 멈춰도 작업은 사라지지 않습니다. 작업자는 처리하는 동안 `lease_expires_at`을 계속 늘리고, 이 시각이 지나면 다른 작업자가 이어받아 결과가 남지 않은 문서부터 처리합니다. 세 번 이어받아도 끝나지 않으면 `FAILED`로 멈춥니다.
- 이어받을 때마다 `attempt`가 늘어납니다. 오래 멈췄다 깨어난 작업자는 자기 번호가 최신이 아니므로 위키에 반영하지 못합니다. 위키 반영과 문서 결과 기록은 한 트랜잭션이라 같은 문서가 두 번 반영되지 않습니다.
- 문서가 여러 건인 작업은 일부가 실패해도 `COMPLETED`로 끝나고, 모두 실패하면 `FAILED`로 끝납니다.

---

## 3. 16화면 라우트/상태 매핑표 (초기 와이어프레임 기록)

아래 화면 번호와 경로는 최초 설계 기록입니다. 현재 경로는 프론트엔드 라우터에서 확인합니다.

| 화면 ID | 화면명 | 구분 | 근거 |
|---|---|---|---|
| 4R | 문서 관리 목록 | **라우트** | 최초 진입점, 뒤로가기로 복귀해야 함 |
| 4-1R | 업로드 진행 중 | 상태 (모달) | 4R에서 여는 `DocumentUploadModal`. 업로드 중 닫기 불가 — 별도 URL 불필요 |
| 4-2R | AI 작업 대기 | **라우트** | 작업(`jobId`) 단위 화면. 새로고침·뒤로가기로 복귀 가능해야 함 |
| 4-2-1R | 공간 선택 | 상태 (4-2R의 행) | 4-2R 행 안의 공간·카테고리 선택 칸 |
| 4-3R | 지정 완료 | 상태 (4-2R과 동일 라우트) | 모든 문서에 공간 지정이 끝난 4-2R의 로컬 상태. 별도 라우트 아님 |
| 4-4R | 작업 시작 확인 | 상태 (다이얼로그) | `AiJobStartDialog`. 확인 즉시 진행 화면으로 전환되므로 URL 불필요 |
| 4-5R | 처리 중 | **라우트** | `ai_job.status = PROCESSING` 표시 화면. 폴링 중 새로고침해도 복귀해야 함 |
| 4-6R | 작업 요약 목록 | **라우트** | `ai_job.status`가 종료 상태(`COMPLETED`/`FAILED`/`CANCELLED`)일 때의 결과 화면 |
| 4-7R | 원본 문서 목록 | **라우트** | 검색·필터형 목록(FR-DOC-004), 뒤로가기로 복귀해야 함 |
| 4-7-1R | 원본 문서 상세 | **라우트** | `documentId` 단위 상세, 직접 링크·뒤로가기 필요 |
| 4-7-2R | 삭제 확인 | 상태 (다이얼로그) | 상세 화면 위 `ConfirmDialog`의 `confirm` 상태 |
| 4-7-3R | 삭제 처리 중 | 상태 (다이얼로그) | 같은 다이얼로그의 `processing` 상태. 닫기 불가 |
| 4-7-4R | 삭제 완료 | 상태 (다이얼로그) | 같은 다이얼로그의 `done` 상태. 확인 시 4-7R로 이동 |
| 4-8R | 카테고리 관리 | **라우트** | `scopeKey` 선택형 목록, 뒤로가기로 복귀해야 함 |
| 4-8-1R | 카테고리 추가·수정 | 상태 (모달) | 4-8R에서 여는 단일 모달, 추가/수정 모드만 다름 |
| 4-8-2R | 카테고리 삭제 확인 | 상태 (다이얼로그) | 4-8R 행 액션에서 여는 `ConfirmDialog` |
| - | 내 자료 (`/my-documents`) | **라우트** | 누구나. 올리기, 승인 상태 확인, 승인 전 파일 바꾸기·거두기 |
| - | 자료 승인 (`/admin/reviews`) | **라우트** | 공간 관리자. 내용과 비슷한 자료를 보고 승인·새 버전으로 합치기·반려 |
| - | 저장 공간 (`/admin/storage`) | **라우트** | 최고관리자. 지난 버전이 쓰는 용량을 보고 자료마다 남길 개수를 정하기 |

**요약**: 와이어프레임 16화면 중 **라우트 7개**, **상태(모달/다이얼로그/로컬 state) 9개**.

---

## 4. 확정 라우트 목록과 하위 상태

| # | 라우트 | 화면 | 하위 상태 |
|---|---|---|---|
| 1 | `/documents` | 4R | 목록 로딩/빈 목록(`EmptyState`)/필터링됨 · 업로드 모달(4-1R: idle/uploading/error) |
| 2 | `/documents/jobs/:jobId` | 4-2R / 4-3R | 공간 미지정(4-2R) ↔ 지정 완료(4-3R, 모든 문서에 공간·카테고리 지정됨) · 시작 확인 다이얼로그(4-4R) |
| 3 | `/documents/jobs/:jobId/progress` | 4-5R | `ai_job.status = PROCESSING`일 때만 유효. 문서별 진행률 폴링 · 작업 중단 확인 다이얼로그 |
| 4 | `/documents/jobs/:jobId/summary` | 4-6R | `ai_job.status ∈ {COMPLETED, FAILED, CANCELLED}`일 때 진입. 문서별 요약/실패 사유 + 재처리 버튼 |
| 5 | `/documents/source` | 4-7R | 목록 로딩/빈 목록/검색·필터링됨 |
| 6 | `/documents/source/:documentId` | 4-7-1R | 상세 조회 · 파일 교체 진행 · 삭제 다이얼로그(4-7-2R confirm → 4-7-3R processing → 4-7-4R done) |
| 7 | `/documents/categories` | 4-8R | 목록(`scopeKey` 선택 전/후) · 추가·수정 모달(4-8-1R) · 삭제 확인 다이얼로그(4-8-2R) |

**주의**
- `/documents/jobs/:jobId`, `/.../progress`, `/.../summary`는 같은 `jobId`를 공유하지만 `ai_job.status`에 따라 서로 다른 라우트로 분리했습니다. 진행 중(`PROCESSING`)이거나 종료된 작업으로 잘못된 라우트에 진입하면 올바른 라우트로 리다이렉트해야 합니다.
- `/documents`(4R, 관리 목록)와 `/documents/source`(4-7R, 원본 문서 목록)는 같은 `GET /documents` API를 쓰지만 목적이 다릅니다: 4R은 업로드·작업 상태 중심의 관리 뷰, 4-7R은 완료된 원본문서를 검색·열람하는 뷰입니다(FR-DOC-004).
