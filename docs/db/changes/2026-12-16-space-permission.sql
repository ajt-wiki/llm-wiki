-- 이유: 볼 수 있는 자료가 소속 부서로만 정해져 여러 부서가 함께 하는 일이나 한 부서 안의 비공개 자료를 다룰 수 없어서,
--       공간마다 구성원을 두고 "들어가 있으면 보고, 그 공간의 관리자면 고친다"로 바꾼다.
--
-- 적용: 백엔드를 멈춘 뒤 최고관리자 이메일을 넣어 한 번 실행하고 새 버전을 띄운다.
--         psql -v ON_ERROR_STOP=1 -v super_admin_email=superadmin@ajt.com -f 2026-12-16-space-permission.sql
-- 순서: ai-job-queue, document-version 다음에 적용한다.
--
-- 옮기는 규칙
--   공간   : 이미 있는 공간을 그대로 쓰고 부서 이름을 공간 이름으로 붙인다(여러 부서 공간은 "개발부 + 인사부").
--   구성원 : 그 부서 사람은 구성원, 그 부서의 부서장은 공간 관리자가 된다. 전과 같은 자료를 보고 고친다.
--   최고관리자 : 지금까지 모든 공간을 봤으므로 모든 공간의 관리자로 넣는다. 필요 없는 공간은 화면에서 나가면 된다.
--   달라지는 것 : 부서를 맡지 않은 관리자(ADMIN)는 일반 구성원이 된다. 자기가 올린 자료도 공간 관리자만 고친다.

BEGIN;

SELECT set_config('ajt.super_admin_email', :'super_admin_email', true);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM member
        WHERE lower(email) = lower(current_setting('ajt.super_admin_email'))
          AND signup_status = 'APPROVED' AND account_status = 'ACTIVE'
    ) THEN
        RAISE EXCEPTION '최고관리자로 쓸 활성 계정이 없습니다: %', current_setting('ajt.super_admin_email');
    END IF;
END $$;

-- 일정은 공간이 없는 부서에도 공개할 수 있었다. 그런 부서의 공간을 먼저 만든다.
INSERT INTO wiki_scope (scope_key, visibility_type, department_refs, index_path)
SELECT DISTINCT 'D' || department_id, 'DEPARTMENT', jsonb_build_array(department_id), 'wiki/D' || department_id || '/index.md'
FROM schedule_department
ON CONFLICT (scope_key) DO NOTHING;

-- 공간 이름
ALTER TABLE wiki_scope ADD COLUMN name VARCHAR(50) NULL;

WITH named AS (
    SELECT s.scope_key,
           CASE WHEN s.scope_key = 'ALL' THEN '전체 공개'
                ELSE left(coalesce(string_agg(d.name, ' + ' ORDER BY d.department_id), s.scope_key), 50)
           END AS name
    FROM wiki_scope s
    LEFT JOIN LATERAL jsonb_array_elements_text(s.department_refs) ref(department_id) ON TRUE
    LEFT JOIN department d ON d.department_id = ref.department_id::bigint
    GROUP BY s.scope_key
), numbered AS (
    SELECT scope_key, name, row_number() OVER (PARTITION BY name ORDER BY scope_key <> 'ALL', scope_key) AS nth
    FROM named
)
UPDATE wiki_scope s
SET name = CASE WHEN n.nth = 1 THEN n.name
                ELSE left(n.name, 50 - length(' (' || n.nth || ')')) || ' (' || n.nth || ')' END
FROM numbered n
WHERE n.scope_key = s.scope_key;

-- 구성원
CREATE TABLE space_member (
    scope_key VARCHAR(255) NOT NULL,
    member_id BIGINT NOT NULL,
    role VARCHAR(30) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (scope_key, member_id),
    CONSTRAINT fk_space_member_space
        FOREIGN KEY (scope_key) REFERENCES wiki_scope (scope_key)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT fk_space_member_member
        FOREIGN KEY (member_id) REFERENCES member (member_id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_space_member_role
        CHECK (role IN ('MANAGER', 'MEMBER')),
    CONSTRAINT chk_space_member_not_all
        CHECK (scope_key <> 'ALL')
);
CREATE INDEX idx_space_member_member ON space_member (member_id);

INSERT INTO space_member (scope_key, member_id, role)
SELECT s.scope_key, m.member_id, 'MANAGER'
FROM wiki_scope s CROSS JOIN member m
WHERE s.scope_key <> 'ALL' AND lower(m.email) = lower(current_setting('ajt.super_admin_email'));

INSERT INTO space_member (scope_key, member_id, role)
SELECT s.scope_key, d.manager_id, 'MANAGER'
FROM wiki_scope s
CROSS JOIN LATERAL jsonb_array_elements_text(s.department_refs) ref(department_id)
JOIN department d ON d.department_id = ref.department_id::bigint
JOIN member m ON m.member_id = d.manager_id AND m.role = 'ADMIN' AND m.signup_status = 'APPROVED'
WHERE s.scope_key <> 'ALL'
ON CONFLICT DO NOTHING;

-- '미지정'은 아직 부서를 정하지 않은 사람의 자리라 공개 범위로 쓰지 않았다.
INSERT INTO space_member (scope_key, member_id, role)
SELECT s.scope_key, m.member_id, 'MEMBER'
FROM wiki_scope s
CROSS JOIN LATERAL jsonb_array_elements_text(s.department_refs) ref(department_id)
JOIN department d ON d.department_id = ref.department_id::bigint AND d.name <> '미지정'
JOIN member m ON m.department_id = d.department_id AND m.signup_status = 'APPROVED'
WHERE s.scope_key <> 'ALL'
ON CONFLICT DO NOTHING;

-- 일정의 공개 부서 → 공개 공간
CREATE TABLE schedule_space (
    schedule_id BIGINT NOT NULL,
    scope_key VARCHAR(255) NOT NULL,
    PRIMARY KEY (schedule_id, scope_key),
    CONSTRAINT fk_schedule_space_schedule
        FOREIGN KEY (schedule_id) REFERENCES schedule (schedule_id)
        ON UPDATE RESTRICT ON DELETE CASCADE,
    CONSTRAINT fk_schedule_space_space
        FOREIGN KEY (scope_key) REFERENCES wiki_scope (scope_key)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_schedule_space_not_all
        CHECK (scope_key <> 'ALL')
);
CREATE INDEX idx_schedule_space_space ON schedule_space (scope_key);

INSERT INTO schedule_space (schedule_id, scope_key)
SELECT schedule_id, 'D' || department_id FROM schedule_department;

ALTER TABLE schedule DROP CONSTRAINT chk_schedule_visibility;
UPDATE schedule SET visibility_type = 'SPACE' WHERE visibility_type = 'DEPARTMENT';
ALTER TABLE schedule ADD CONSTRAINT chk_schedule_visibility
    CHECK (visibility_type IN ('ALL', 'SPACE', 'PERSONAL'));

-- 최고관리자를 설정 파일의 이메일이 아니라 회원의 역할로 구분한다.
ALTER TABLE member DROP CONSTRAINT chk_member_role;
UPDATE member
SET role = CASE WHEN lower(email) = lower(current_setting('ajt.super_admin_email'))
                THEN 'SUPER_ADMIN' ELSE 'MEMBER' END;
ALTER TABLE member ADD CONSTRAINT chk_member_role CHECK (role IN ('MEMBER', 'SUPER_ADMIN'));

-- 옮기고 나서 쓰지 않는 것
DROP TABLE schedule_department;
ALTER TABLE department DROP COLUMN manager_id;
ALTER TABLE wiki_scope
    DROP COLUMN visibility_type,
    DROP COLUMN department_refs,
    ALTER COLUMN name SET NOT NULL,
    ADD CONSTRAINT uk_wiki_scope_name UNIQUE (name);

COMMIT;

-- 확인: 공간마다 사람 수와 관리자 수를 본다.
SELECT s.name, count(m.member_id) AS people, count(*) FILTER (WHERE m.role = 'MANAGER') AS managers
FROM wiki_scope s LEFT JOIN space_member m ON m.scope_key = s.scope_key
GROUP BY s.name ORDER BY s.name;
