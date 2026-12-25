-- V270 (#1255 MR-02): 候補日・案内メール・前日/直前通知・1on1時刻
CREATE TABLE t_interview_slot (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  schedule_id BIGINT NOT NULL,
  start_at DATETIME NOT NULL,
  end_at DATETIME NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'CANDIDATE' COMMENT 'CANDIDATE/CONFIRMED/DECLINED',
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_interview_slot_schedule (schedule_id, start_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE t_interview_mail (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  schedule_id BIGINT NOT NULL,
  participant_id BIGINT NULL,
  mail_delivery_id BIGINT NULL,
  mail_kind VARCHAR(20) NOT NULL COMMENT 'INVITE/CHANGE/CANCEL',
  recipient VARCHAR(320) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'QUEUED',
  sent_at DATETIME NULL,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  KEY idx_interview_mail_schedule (schedule_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE t_interview_schedule
  ADD COLUMN last_mail_delivery_id BIGINT NULL COMMENT '直近の案内メールの配信履歴ID';

-- 通知の二重送信防止（2台同時でも unique で1回だけ）。start_at の写しで日時変更後の旧通知を出さない。
CREATE TABLE t_interview_reminder (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  schedule_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  reminder_kind VARCHAR(20) NOT NULL COMMENT 'DAY_BEFORE/BEFORE_START',
  schedule_start_at DATETIME NOT NULL,
  notified_at DATETIME NOT NULL,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_interview_reminder (schedule_id, user_id, reminder_kind, schedule_start_at),
  KEY idx_interview_reminder_schedule (schedule_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- メールひな型の種別追加と初期ひな型
ALTER TABLE m_email_template
  MODIFY COLUMN template_type ENUM('提案','面接依頼','お礼','フォローアップ','請求督促','面談案内','面談変更','面談取消','採用面接案内','その他')
  COMMENT 'テンプレート種別';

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
