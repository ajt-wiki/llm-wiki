-- 이유: 자료를 다른 공간으로 옮긴 뒤 옛 공간의 위키에서 그 내용을 빼지 못하면 아무 데도 남지 않아 다시 시도할 수 없었다.
--       빼지 못한 공간을 자료에 적어 화면에 알리고 「다시 시도」가 그 공간에서 다시 빼게 한다.
--       그 공간의 위키에 든 본문도 함께 적어 둔다. 그 사이 자료의 본문이 바뀌어도 옛 공간에 든 것을 뺄 수 있다.
--
-- 적용: 백엔드를 멈추지 않아도 된다. 열만 더하므로 이미 있는 자료는 그대로다(모두 NULL).

BEGIN;

ALTER TABLE document
    ADD COLUMN pending_removal_scope_key VARCHAR(255) NULL,
    ADD COLUMN pending_removal_markdown TEXT NULL;

-- 공간을 지우면 그 공간에서 뺄 위키도 없어지므로 함께 비운다.
ALTER TABLE document
    ADD CONSTRAINT fk_document_pending_removal_scope
        FOREIGN KEY (pending_removal_scope_key) REFERENCES wiki_scope (scope_key)
        ON UPDATE RESTRICT ON DELETE SET NULL;

COMMIT;
