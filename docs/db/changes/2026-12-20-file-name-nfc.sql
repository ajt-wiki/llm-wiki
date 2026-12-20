-- 이유: 맥의 브라우저는 한글 파일 이름을 자모로 풀어(NFD) 보낸다. 그대로 저장된 이름은 화면에서는 같아 보여도
--       「연차」로 검색하거나 같은 이름의 자료를 찾을 때 걸리지 않았다. 이제 서버가 올릴 때 붙인 꼴(NFC)로 맞추므로,
--       이미 저장된 자료·옛 버전·일정 원본·문의 첨부의 이름도 한 번 붙인 꼴로 고쳐 쓴다.
--
-- 적용: 백엔드를 멈추지 않아도 된다. 표 구조는 그대로이고 이름 글자만 바꾼다. 여러 번 실행해도 결과가 같다.
--       PostgreSQL 13 이상, UTF8 데이터베이스의 normalize() 를 쓴다.

BEGIN;

UPDATE document
SET original_file_name = normalize(original_file_name, NFC)
WHERE original_file_name IS NOT NFC NORMALIZED;

UPDATE document_version
SET original_file_name = normalize(original_file_name, NFC)
WHERE original_file_name IS NOT NFC NORMALIZED;

UPDATE schedule
SET source_original_file_name = normalize(source_original_file_name, NFC)
WHERE source_original_file_name IS NOT NFC NORMALIZED;

-- 문의 첨부는 JSON 배열(attachment_refs)의 originalFileName 에 이름이 있다. 순서는 그대로 둔다.
UPDATE inquiry
SET attachment_refs = (
    SELECT jsonb_agg(
               CASE
                   WHEN jsonb_typeof(ref -> 'originalFileName') = 'string'
                       THEN jsonb_set(ref, '{originalFileName}',
                                      to_jsonb(normalize(ref ->> 'originalFileName', NFC)))
                   ELSE ref
               END
               ORDER BY position)
    FROM jsonb_array_elements(attachment_refs) WITH ORDINALITY AS refs(ref, position)
)
WHERE jsonb_array_length(attachment_refs) > 0
  AND attachment_refs::text IS NOT NFC NORMALIZED;

COMMIT;
