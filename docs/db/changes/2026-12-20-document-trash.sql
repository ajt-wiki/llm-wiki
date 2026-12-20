-- 이유: 자료를 지우면 바로 파일째 사라져, 잘못 지운 자료를 되살릴 수 없었다.
--       지운 자료를 위키에서 뺀 뒤 30일 동안 「지운 자료」에 남겨 공간 관리자가 되살릴 수 있게 하고, 30일이 지나면
--       지난 버전까지 파일째 지운다. 지운 자료는 그사이 같은 파일을 다시 올리는 것을 막지 않는다.
--
-- 적용: 백엔드를 멈추고 적용한 뒤 새 백엔드를 띄운다. 열만 더하고 지금 있는 자료는 모두 지우지 않은 자료로 남는다.
--       유니크 인덱스는 같은 이름으로 다시 만든다. 지금 있는 자료는 모두 deleted_at 이 NULL 이라 걸리는 행이 같다.

BEGIN;

ALTER TABLE document
    ADD COLUMN deleted_at TIMESTAMP(6) NULL,
    ADD COLUMN deleted_by BIGINT NULL;

ALTER TABLE document
    ADD CONSTRAINT fk_document_deleted_by
        FOREIGN KEY (deleted_by) REFERENCES member (member_id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    ADD CONSTRAINT chk_document_deleted
        CHECK ((deleted_at IS NULL) = (deleted_by IS NULL));

DROP INDEX uk_document_scope_content;
CREATE UNIQUE INDEX uk_document_scope_content ON document (scope_key, content_hash)
    WHERE content_hash IS NOT NULL AND document_category_id IS NOT NULL AND approval_status <> 'REJECTED'
        AND deleted_at IS NULL;

CREATE INDEX idx_document_deleted_at ON document (deleted_at) WHERE deleted_at IS NOT NULL;

COMMIT;
