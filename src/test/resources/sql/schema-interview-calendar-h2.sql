-- V269〜V271（#1254〜#1256）相当のH2 schema。共有H2への再実行に耐える。
-- V269 (#1254 MR-01): 面談の共通予定（提案・候補者・1on1）
CREATE TABLE IF NOT EXISTS t_interview_schedule (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  subject_type VARCHAR(20) NOT NULL,
  subject_id BIGINT NOT NULL,
  kind VARCHAR(30) NOT NULL,
  round_no INT NOT NULL DEFAULT 1,
  expected_contract_form VARCHAR(20) NULL,
  worker_requested_flag TINYINT NOT NULL DEFAULT 0,
  worker_requested_date DATE NULL,
  start_at DATETIME NOT NULL,
  end_at DATETIME NOT NULL,
  location_type VARCHAR(20) NOT NULL DEFAULT 'ONSITE',
  location_text VARCHAR(500) NULL,
  meeting_url VARCHAR(1000) NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'ADJUSTING',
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
);

CREATE TABLE IF NOT EXISTS t_interview_participant (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  schedule_id BIGINT NOT NULL,
  participant_type VARCHAR(20) NOT NULL,
  participant_id BIGINT NULL,
  display_name VARCHAR(200) NOT NULL,
  email VARCHAR(320) NULL,
  initial_name VARCHAR(100) NULL,
  external_flag TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_interview_participant_schedule (schedule_id),
  KEY idx_interview_participant_person (tenant_id, participant_type, participant_id)
);

CREATE TABLE IF NOT EXISTS t_interview_history (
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
);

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

-- V270 (#1255 MR-02): 候補日・案内メール・前日/直前通知・1on1時刻
CREATE TABLE IF NOT EXISTS t_interview_slot (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  schedule_id BIGINT NOT NULL,
  start_at DATETIME NOT NULL,
  end_at DATETIME NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'CANDIDATE',
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_interview_slot_schedule (schedule_id, start_at)
);

CREATE TABLE IF NOT EXISTS t_interview_mail (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  schedule_id BIGINT NOT NULL,
  participant_id BIGINT NULL,
  mail_delivery_id BIGINT NULL,
  mail_kind VARCHAR(20) NOT NULL,
  recipient VARCHAR(320) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'QUEUED',
  sent_at DATETIME NULL,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_interview_mail_schedule (schedule_id, id)
);

ALTER TABLE t_interview_schedule
  ADD COLUMN IF NOT EXISTS last_mail_delivery_id BIGINT NULL;

-- 通知の二重送信防止（2台同時でも unique で1回だけ）。start_at の写しで日時変更後の旧通知を出さない。
CREATE TABLE IF NOT EXISTS t_interview_reminder (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  schedule_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  reminder_kind VARCHAR(20) NOT NULL,
  schedule_start_at DATETIME NOT NULL,
  notified_at DATETIME NOT NULL,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_interview_reminder (schedule_id, user_id, reminder_kind, schedule_start_at),
  KEY idx_interview_reminder_schedule (schedule_id)
);

-- メールひな型の種別追加と初期ひな型（H2ではENUM制約を外す。本番はV270のMODIFY）
ALTER TABLE m_email_template ALTER COLUMN template_type VARCHAR(30);

INSERT INTO m_email_template (template_name, subject_template, body_template, template_type)
SELECT '面談の案内', '【面談のご案内】{interview_datetime}',
       '{participant_name}様\n\n面談の日程をご案内いたします。\n日時: {interview_datetime}\n場所: {interview_location}\n参加者: {participant_names}\n対象: {engineer_initial}様\n\nよろしくお願いいたします。',
       '面談案内'
WHERE NOT EXISTS (SELECT 1 FROM m_email_template WHERE template_type = '面談案内');

INSERT INTO m_email_template (template_name, subject_template, body_template, template_type)
SELECT '面談の日程変更', '【面談日程変更のご案内】{interview_datetime}',
       '{participant_name}様\n\n面談の日程が変更になりました。\n新しい日時: {interview_datetime}\n場所: {interview_location}\n参加者: {participant_names}\n対象: {engineer_initial}様\n\nよろしくお願いいたします。',
       '面談変更'
WHERE NOT EXISTS (SELECT 1 FROM m_email_template WHERE template_type = '面談変更');

INSERT INTO m_email_template (template_name, subject_template, body_template, template_type)
SELECT '面談の取消', '【面談取消のご案内】{interview_datetime}',
       '{participant_name}様\n\n予定しておりました面談（{interview_datetime}）は取消となりました。\n対象: {engineer_initial}様\n\nご迷惑をおかけし申し訳ございません。',
       '面談取消'
WHERE NOT EXISTS (SELECT 1 FROM m_email_template WHERE template_type = '面談取消');

INSERT INTO m_email_template (template_name, subject_template, body_template, template_type)
SELECT '採用面接の案内', '【採用面接のご案内】{interview_datetime}',
       '{participant_name}様\n\n採用面接の日程をご案内いたします。\n日時: {interview_datetime}\n場所: {interview_location}\n参加者: {participant_names}\n\nよろしくお願いいたします。',
       '採用面接案内'
WHERE NOT EXISTS (SELECT 1 FROM m_email_template WHERE template_type = '採用面接案内');

INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('interview.reminder-minutes-before', '60', '面談開始前の通知（分前）'),
  ('interview.reminder-day-before-hour', '17', '面談前日の通知時刻（時・日本時間）');

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, 'DB_COLUMN', d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'INTERVIEW_SLOT' AS data_element_id, 't_interview_slot' AS storage_ref, 'pii-inventory.md#DB-177' AS inventory_ref
  UNION ALL SELECT 'INTERVIEW_MAIL', 't_interview_mail', 'pii-inventory.md#DB-178'
  UNION ALL SELECT 'INTERVIEW_REMINDER', 't_interview_reminder', 'pii-inventory.md#DB-179'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);

-- V271 (#1256 MR-03): 購読URL・利用者ごとのカレンダー接続・同期job
CREATE TABLE IF NOT EXISTS t_user_calendar_subscription (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  token_hash VARCHAR(128) NULL,
  enabled_flag TINYINT NOT NULL DEFAULT 0,
  include_customer_name_flag TINYINT NOT NULL DEFAULT 0,
  include_engineer_name_flag TINYINT NOT NULL DEFAULT 0,
  include_meeting_url_flag TINYINT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_calendar_subscription_user (tenant_id, user_id),
  KEY idx_calendar_subscription_hash (token_hash)
);

CREATE TABLE IF NOT EXISTS t_user_calendar_connection (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  provider VARCHAR(20) NOT NULL,
  encrypted_tokens TEXT NULL,
  granted_scopes VARCHAR(1000) NULL,
  external_calendar_id VARCHAR(500) NULL,
  status VARCHAR(30) NOT NULL DEFAULT 'DISCONNECTED',
  expires_at DATETIME NULL,
  last_error_kind VARCHAR(60) NULL,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_calendar_connection_user_provider (tenant_id, user_id, provider)
);

CREATE TABLE IF NOT EXISTS t_calendar_sync_job (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  schedule_id BIGINT NOT NULL,
  connection_id BIGINT NOT NULL,
  action VARCHAR(20) NOT NULL,
  calendar_sequence INT NOT NULL DEFAULT 0,
  external_event_id VARCHAR(500) NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  attempt_count INT NOT NULL DEFAULT 0,
  next_attempt_at DATETIME NULL,
  last_error_kind VARCHAR(60) NULL,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_calendar_sync_job (schedule_id, connection_id),
  KEY idx_calendar_sync_due (status, next_attempt_at)
);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, 'DB_COLUMN', d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'USER_CALENDAR_SUBSCRIPTION' AS data_element_id, 't_user_calendar_subscription' AS storage_ref, 'pii-inventory.md#DB-180' AS inventory_ref
  UNION ALL SELECT 'USER_CALENDAR_CONNECTION', 't_user_calendar_connection', 'pii-inventory.md#DB-181'
  UNION ALL SELECT 'CALENDAR_SYNC_JOB', 't_calendar_sync_job', 'pii-inventory.md#DB-182'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);

-- 案内メールの送信記録（本番はV26。H2 replayに無い環境でも面談メールが動くよう補う）
CREATE TABLE IF NOT EXISTS t_mail_delivery (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  recipient VARCHAR(320) NOT NULL,
  subject VARCHAR(500) NOT NULL,
  body TEXT NOT NULL,
  status VARCHAR(20) NOT NULL,
  attempt_count INT NOT NULL DEFAULT 0,
  error_message VARCHAR(1000),
  invoice_id BIGINT,
  purpose VARCHAR(30),
  contact_id BIGINT,
  opportunity_id BIGINT,
  queued_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  sent_at DATETIME,
  failed_at DATETIME,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP
);
