-- 이유: 파일을 바꿀 때마다 옛 파일이 계속 쌓여서, 남길 개수를 정하고 자료별로 예외를 둘 수 있게 한다.
--
-- 적용: 백엔드를 멈춘 뒤 한 번 실행하고 새 버전을 띄운다. 2026-12-16-document-approval.sql 다음이다.
--       기본은 모두 보관이라, 최고관리자가 개수를 정하기 전에는 아무 파일도 지우지 않는다.

BEGIN;

ALTER TABLE document
    ADD COLUMN keep_all_versions BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE document_version
    ADD COLUMN file_removed_at TIMESTAMP(6) NULL;

CREATE TABLE version_retention (
    setting_id SMALLINT NOT NULL,
    keep_count INT NULL,
    updated_by BIGINT NOT NULL,
    updated_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (setting_id),
    CONSTRAINT chk_version_retention_single CHECK (setting_id = 1),
    CONSTRAINT chk_version_retention_keep_count CHECK (keep_count BETWEEN 1 AND 100),
    CONSTRAINT fk_version_retention_updated_by
        FOREIGN KEY (updated_by) REFERENCES member (member_id)
        ON UPDATE RESTRICT ON DELETE RESTRICT
);

COMMIT;
