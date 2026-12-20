-- 이유: 직원은 문의에 답이 와도, 올린 자료가 반려돼도 알 길이 없었다. 메뉴에 「새 답변」과
--       「반려된 자료」를 띄우려고 쓴 사람이 답을, 올린 사람이 반려를 본 때를 적는다.
--
-- 적용: 백엔드를 멈춘 뒤 한 번 실행하고 새 버전을 띄운다. 2026-12-16-version-retention.sql 다음이다.
--       이미 답을 받은 문의와 이미 반려된 자료는 본 것으로 채워, 적용한 날 알림이 한꺼번에 뜨지 않는다.

BEGIN;

ALTER TABLE inquiry
    ADD COLUMN author_read_at TIMESTAMP(6) NULL;

UPDATE inquiry
SET author_read_at = updated_at
WHERE status = 'DONE';

CREATE INDEX idx_inquiry_unread_answer ON inquiry (member_id) WHERE status = 'DONE' AND author_read_at IS NULL;

ALTER TABLE document
    ADD COLUMN rejection_seen_at TIMESTAMP(6) NULL;

UPDATE document
SET rejection_seen_at = COALESCE(reviewed_at, updated_at)
WHERE approval_status = 'REJECTED';

COMMIT;
