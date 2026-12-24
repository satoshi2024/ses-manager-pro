-- V269 (#1254 MR-01): 面談の共通予定（提案・候補者・1on1）
CREATE TABLE t_interview_schedule (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  subject_type VARCHAR(20) NOT NULL COMMENT 'PROPOSAL/CANDIDATE/ONE_ON_ONE',
  subject_id BIGINT NOT NULL,
  kind VARCHAR(30) NOT NULL COMMENT 'CLIENT_MEETING/WORKPLACE_VISIT/RECRUIT_INTERVIEW/ONE_ON_ONE',
  round_no INT NOT NULL DEFAULT 1,
  expected_contract_form VARCHAR(20) NULL COMMENT 'OUTSOURCING/DISPATCH/TEMP_TO_PERM/UNDECIDED',
  worker_requested_flag TINYINT NOT NULL DEFAULT 0 COMMENT '派遣の職場見学: 本人が希望したか',
  worker_requested_date DATE NULL,
  start_at DATETIME NOT NULL,
  end_at DATETIME NOT NULL,
  location_type VARCHAR(20) NOT NULL DEFAULT 'ONSITE' COMMENT 'ONSITE/ONLINE/PHONE',
  location_text VARCHAR(500) NULL,
  meeting_url VARCHAR(1000) NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'ADJUSTING' COMMENT 'ADJUSTING/CONFIRMED/DONE/CANCELLED/NO_SHOW',
  organizer_user_id BIGINT NULL,
  internal_memo TEXT NULL,
  result_memo TEXT NULL,
  calendar_uid VARCHAR(200) NOT NULL,
  calendar_sequence INT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_interview_calendar_uid (calendar_uid),
  KEY idx_interview_tenant_start (tenant_id, start_at, status),
  KEY idx_interview_subject (tenant_id, subject_type, subject_id, start_at),
  KEY idx_interview_organizer (tenant_id, organizer_user_id, start_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE t_interview_participant (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  schedule_id BIGINT NOT NULL,
  participant_type VARCHAR(20) NOT NULL COMMENT 'USER/ENGINEER/CANDIDATE/CUSTOMER_CONTACT/OTHER',
  participant_id BIGINT NULL,
  display_name VARCHAR(200) NOT NULL,
  email VARCHAR(320) NULL,
  initial_name VARCHAR(100) NULL COMMENT '要員の社外向け表示（initialNameの写し）',
  external_flag TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_interview_participant_schedule (schedule_id),
  KEY idx_interview_participant_person (tenant_id, participant_type, participant_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE t_interview_history (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  schedule_id BIGINT NOT NULL,
  actor_user_id BIGINT NULL,
  action VARCHAR(40) NOT NULL,
  before_summary VARCHAR(2000) NULL,
  after_summary VARCHAR(2000) NULL,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_interview_history_schedule (schedule_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 面談メニュー（sidebar では営業区分・提案の直後。sort_order は既存の契約=6 と衝突しない 267）
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'interview', '面談の予定', '/interview', '/api/interviews', 267
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'interview');

INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id FROM m_menu m
CROSS JOIN (SELECT '管理者' AS role UNION ALL SELECT '営業' UNION ALL SELECT 'HR' UNION ALL SELECT 'マネージャー') r
WHERE m.menu_key = 'interview'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu x WHERE x.role = r.role AND x.menu_id = m.id);

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, 'interview.*', 0, 0 FROM m_permission_group g
WHERE g.group_key IN ('role-sales','role-hr','role-manager')
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'interview.*');

-- PII台帳（参加者の氏名・メール、社内/結果メモ）
INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, 'DB_COLUMN', d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'INTERVIEW_SCHEDULE' AS data_element_id, 't_interview_schedule' AS storage_ref, 'pii-inventory.md#DB-174' AS inventory_ref
  UNION ALL SELECT 'INTERVIEW_PARTICIPANT', 't_interview_participant', 'pii-inventory.md#DB-175'
  UNION ALL SELECT 'INTERVIEW_HISTORY', 't_interview_history', 'pii-inventory.md#DB-176'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);
