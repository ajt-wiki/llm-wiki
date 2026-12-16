-- 이유: AI 작업 대기열이 서버 메모리에만 있어 서버가 꺼지면 작업이 사라지거나 멈춰서, ai_job 테이블을 대기열로 쓴다.
--
-- 적용: 백엔드를 모두 멈춘 뒤 한 번 실행하고 새 버전을 띄운다. 멈출 때 처리 중이던 작업은 새 버전이 이어받는다.
-- 주의: 새 버전은 WAITING 작업을 바로 처리한다. 처리하지 않을 작업이 남아 있으면 먼저 CANCELLED 로 바꾼다.
-- 확인: 마지막 SELECT 가 0건이어야 한다.

BEGIN;

ALTER TABLE ai_job
    ADD COLUMN removed_markdown TEXT NULL,
    ADD COLUMN attempt INT NOT NULL DEFAULT 0,
    ADD COLUMN lease_expires_at TIMESTAMP(6) NULL;

-- 예전에는 같은 공간의 작업 두 개가 함께 PROCESSING 으로 남을 수 있었다. 가장 오래된 것만 두고 나머지는 다시 대기시킨다.
UPDATE ai_job later
SET status = 'WAITING'
WHERE later.status = 'PROCESSING'
  AND EXISTS (
      SELECT 1 FROM ai_job earlier
      WHERE earlier.scope_key = later.scope_key
        AND earlier.status = 'PROCESSING'
        AND earlier.job_id < later.job_id
  );

CREATE UNIQUE INDEX uk_ai_job_scope_processing ON ai_job (scope_key) WHERE status = 'PROCESSING';
CREATE INDEX idx_ai_job_waiting ON ai_job (job_id) WHERE status = 'WAITING';
CREATE INDEX idx_ai_job_lease ON ai_job (lease_expires_at) WHERE lease_expires_at IS NOT NULL;

COMMIT;

SELECT scope_key, COUNT(*) FROM ai_job WHERE status = 'PROCESSING' GROUP BY scope_key HAVING COUNT(*) > 1;
