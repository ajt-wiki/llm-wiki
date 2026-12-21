-- 이유: 배포로 서버를 다시 켤 때마다 처리하던 AI 작업의 시도 횟수가 늘어, 세 번 배포하면 작업이
--       「서버가 여러 번 중단됨」으로 실패했다. 꺼지기 전에 대기로 돌려놓은 횟수를 따로 세어 시도에서 뺀다.
--
-- 기존 행은 0 으로 채워진다. 지금까지의 시도는 그대로 센다.
ALTER TABLE ai_job ADD COLUMN IF NOT EXISTS restart_count INT NOT NULL DEFAULT 0;
