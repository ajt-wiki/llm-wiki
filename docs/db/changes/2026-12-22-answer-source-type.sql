-- 이유: 답변 출처의 종류를 번호(wiki_id·schedule_id)로만 알 수 있어서, 근거였던 위키가 지워져 번호가 비면
--       지난 답의 출처가 「일정」으로 잘못 나왔다. 종류를 따로 적어 지워진 뒤에도 남긴다.
--
-- 적용: 백엔드를 멈춘 뒤 한 번 실행하고 새 버전을 띄운다. 순서는 다른 변경 파일과 상관없다.
--       이미 번호가 빈 출처는 질문 유형으로 채운다. 위키와 일정을 함께 물은 질문(MIXED)의 출처는 무엇이었는지
--       알 길이 없어 위키로 적는다. 위키는 AI 가 문서를 정리하면서도 지우지만, 일정은 사람이 지울 때만 없어진다.
--       옛 버전으로 되돌리면 이 열을 채우지 못해 새 답변이 저장되지 않는다. 그때는 먼저 이 열을 지운다.
--         ALTER TABLE answer_source DROP COLUMN source_type;

BEGIN;

ALTER TABLE answer_source
    ADD COLUMN source_type VARCHAR(30) NULL;

UPDATE answer_source source
SET source_type = CASE
        WHEN source.wiki_id IS NOT NULL THEN 'WIKI'
        WHEN source.schedule_id IS NOT NULL THEN 'SCHEDULE'
        WHEN question.question_type = 'SCHEDULE' THEN 'SCHEDULE'
        ELSE 'WIKI'
    END
FROM ai_answer answer
JOIN ai_question question ON question.ai_question_id = answer.ai_question_id
WHERE answer.ai_answer_id = source.ai_answer_id;

ALTER TABLE answer_source
    ALTER COLUMN source_type SET NOT NULL,
    ADD CONSTRAINT chk_answer_source_type CHECK (source_type IN ('WIKI', 'SCHEDULE'));

COMMIT;
