-- V271〜V274 健康管理（#1260〜#1263）のH2変種。表・seedは本体migrationと同じ最終状態。
-- 共有H2への再実行に耐えるよう CREATE TABLE IF NOT EXISTS と存在確認付きINSERTで書く。

-- ============================================================
-- V271: 健康情報の土台（#1260 MR-07）
-- 事業場・対象者・取扱規程・保存期間・閲覧記録と、指名者だけの権限group。
-- health-officer / stress-check-operator は誰にも割り当てない（割当は管理者が画面で行う）。
-- 管理者・HRも役割だけでは見られない（AuthorizationServiceImpl が短絡許可しない）。
-- ============================================================

CREATE TABLE IF NOT EXISTS m_labor_workplace (
  id                       BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                VARCHAR(100) NOT NULL DEFAULT 'default',
  legal_entity_id          BIGINT,
  name                     VARCHAR(200) NOT NULL,
  address                  VARCHAR(500),
  industry                 VARCHAR(200),
  valid_from               DATE,
  valid_to                 DATE,
  industrial_physician_name VARCHAR(200),
  industrial_physician_affiliation VARCHAR(300),
  referral_name            VARCHAR(300),
  confirmed_headcount      INT,
  headcount_confirmed_on   DATE,
  status                   VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  version                  INT NOT NULL DEFAULT 0,
  created_at               DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at               DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag             TINYINT NOT NULL DEFAULT 0,
  INDEX idx_labor_workplace_tenant (tenant_id, status),
  CONSTRAINT chk_labor_workplace_period CHECK (valid_to IS NULL OR valid_from IS NULL OR valid_from <= valid_to),
  CONSTRAINT chk_labor_workplace_headcount CHECK (confirmed_headcount IS NULL OR confirmed_headcount >= 0)
);

CREATE TABLE IF NOT EXISTS t_health_worker (
  id                       BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                VARCHAR(100) NOT NULL DEFAULT 'default',
  worker_type              VARCHAR(20) NOT NULL,
  engineer_id              BIGINT,
  user_id                  BIGINT,
  display_name             VARCHAR(200) NOT NULL,
  birth_date               DATE,
  hire_date                DATE,
  workplace_id             BIGINT,
  weekly_scheduled_minutes INT,
  standard_weekly_minutes  INT,
  expected_employment_months INT,
  indefinite_flag          TINYINT NOT NULL DEFAULT 0,
  specific_work_flag       TINYINT NOT NULL DEFAULT 0,
  specific_work_since      DATE,
  retirement_date          DATE,
  prior_checkup_date       DATE,
  prior_stress_check_date  DATE,
  override_checkup         VARCHAR(20),
  override_stress          VARCHAR(20),
  override_specific        VARCHAR(20),
  override_reason          VARCHAR(1000),
  version                  INT NOT NULL DEFAULT 0,
  created_at               DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at               DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag             TINYINT NOT NULL DEFAULT 0,
  active_slot TINYINT DEFAULT 1,
  UNIQUE KEY uk_health_worker_engineer (tenant_id, engineer_id, active_slot),
  UNIQUE KEY uk_health_worker_user (tenant_id, user_id, active_slot),
  INDEX idx_health_worker_workplace (tenant_id, workplace_id),
  CONSTRAINT chk_health_worker_type CHECK (
    (worker_type = 'ENGINEER' AND engineer_id IS NOT NULL)
    OR (worker_type = 'USER' AND user_id IS NOT NULL)),
  CONSTRAINT fk_health_worker_workplace FOREIGN KEY (workplace_id) REFERENCES m_labor_workplace(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS t_health_policy (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id     VARCHAR(100) NOT NULL DEFAULT 'default',
  version_label VARCHAR(100) NOT NULL,
  decided_on    DATE NOT NULL,
  notified_on   DATE,
  effective_from DATE,
  effective_to  DATE,
  document_id   BIGINT,
  status        VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  version       INT NOT NULL DEFAULT 0,
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  INDEX idx_health_policy_tenant (tenant_id, status)
);

CREATE TABLE IF NOT EXISTS t_health_retention_setting (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default',
  record_kind     VARCHAR(50) NOT NULL,
  retention_years INT NOT NULL DEFAULT 5,
  version         INT NOT NULL DEFAULT 0,
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag    TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_health_retention_kind (tenant_id, record_kind),
  CONSTRAINT chk_health_retention_years CHECK (retention_years >= 1 AND retention_years <= 50)
);

-- 見た記録。値は残さない（誰が・いつ・誰の・どの種類かだけ）。本人は自分の分を見られる。
CREATE TABLE IF NOT EXISTS t_health_access_log (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id     VARCHAR(100) NOT NULL DEFAULT 'default',
  actor_user_id BIGINT,
  actor_name    VARCHAR(200),
  worker_id     BIGINT,
  category      VARCHAR(50) NOT NULL,
  action_kind   VARCHAR(20) NOT NULL,
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  INDEX idx_health_access_worker (tenant_id, worker_id, created_at)
);

-- 保存期間の初期値（5年）。tenantは既存の権限groupから取る。
INSERT INTO t_health_retention_setting (tenant_id, record_kind, retention_years)
SELECT t.tenant_id, k.record_kind, 5
FROM (SELECT DISTINCT tenant_id FROM m_permission_group WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (SELECT 'CHECKUP' AS record_kind UNION ALL SELECT 'DOCTOR_INTERVIEW'
            UNION ALL SELECT 'STRESS_CHECK' UNION ALL SELECT 'ACCESS_LOG') k
WHERE NOT EXISTS (SELECT 1 FROM t_health_retention_setting e
                  WHERE e.tenant_id = t.tenant_id AND e.record_kind = k.record_kind);

-- 指名者だけの権限group（誰にも割り当てない）。標準groupに足して使う。
INSERT INTO m_permission_group (tenant_id, group_key, group_name, description, enabled, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, 'health-officer', '健康診断・面接指導の担当',
       '健康情報（対象者・健診・面接指導）の指名担当。管理者・HRも割当てが無ければ見られない', 1, NOW(), NOW(), 0
FROM m_permission_group g
WHERE g.group_key = 'role-admin'
  AND NOT EXISTS (SELECT 1 FROM m_permission_group e WHERE e.tenant_id = g.tenant_id AND e.group_key = 'health-officer');

INSERT INTO m_permission_group (tenant_id, group_key, group_name, description, enabled, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, 'stress-check-operator', 'ストレスチェック実施の事務',
       'ストレスチェックの計画・受検状況の指名担当。解雇・昇進・異動を決める人は入れない', 1, NOW(), NOW(), 0
FROM m_permission_group g
WHERE g.group_key = 'role-admin'
  AND NOT EXISTS (SELECT 1 FROM m_permission_group e WHERE e.tenant_id = g.tenant_id AND e.group_key = 'stress-check-operator');

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, g.id, a.action_key, 0, NOW(), NOW(), 0
FROM m_permission_group g
JOIN (SELECT 'health-worker.*' AS action_key UNION ALL SELECT 'health-check.*'
      UNION ALL SELECT 'doctor-interview.*') a
WHERE g.group_key = 'health-officer'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = a.action_key);

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, g.id, 'stress-check.*', 0, NOW(), NOW(), 0
FROM m_permission_group g
WHERE g.group_key = 'stress-check-operator'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'stress-check.*');

-- 新groupにも privacy.* のdenyを入れる（prod起動時検査。V191の決まり）。
INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, g.id, 'privacy.*', 1, NOW(), NOW(), 0
FROM m_permission_group g
WHERE g.group_key IN ('health-officer', 'stress-check-operator')
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'privacy.*');

-- メニュー。割当てのある人にだけ出す（GlobalControllerAdvice がactionで絞る）。
-- 役割は管理者・HR・マネージャー・営業に付ける（指名された人の役割で403にしないため）。
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'health-worker', '健康管理（対象者）', '/health', '/api/health-workers', 280
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'health-worker');
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'health-checkup', '健康診断', '/health/checkups', '/api/health-checks', 281
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'health-checkup');
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'health-doctor-interview', '面接指導', '/health/doctor-interviews', '/api/doctor-interviews', 282
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'health-doctor-interview');
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'health-stress-check', 'ストレスチェック', '/health/stress-checks', '/api/stress-checks', 283
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'health-stress-check');

INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM m_menu m
CROSS JOIN (SELECT '管理者' AS role UNION ALL SELECT 'HR' UNION ALL SELECT 'マネージャー' UNION ALL SELECT '営業') r
WHERE m.menu_key IN ('health-worker', 'health-checkup', 'health-doctor-interview', 'health-stress-check')
  AND NOT EXISTS (SELECT 1 FROM t_role_menu x WHERE x.role = r.role AND x.menu_id = m.id);

-- 健康の文書種別（文書台帳の一覧・検索・CSVには出さない。保存5年）。
INSERT INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported)
SELECT v.code, v.name, v.direction, v.retention_years, v.retention_start_rule, v.legal_hold_supported
FROM (VALUES
  ('HEALTH_POLICY', '健康情報の取扱規程', 'INTERNAL', 5, 'TRANSACTION_DATE', 1),
  ('HEALTH_CHECKUP_RECORD', '健康診断個人票', 'INCOMING', 5, 'TRANSACTION_DATE', 1),
  ('HEALTH_DOCTOR_REPORT', '面接指導の報告書', 'INCOMING', 5, 'TRANSACTION_DATE', 1),
  ('HEALTH_STRESS_GROUP', 'ストレスチェック集団分析', 'INCOMING', 5, 'TRANSACTION_DATE', 1),
  ('HEALTH_STRESS_RULE', 'ストレスチェック社内ルール', 'INTERNAL', 5, 'TRANSACTION_DATE', 1)
) v(code, name, direction, retention_years, retention_start_rule, legal_hold_supported)
WHERE NOT EXISTS (SELECT 1 FROM m_document_type e WHERE e.code = v.code);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, d.storage_kind, d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'HEALTH_WORKER' AS data_element_id, 'DB_COLUMN' AS storage_kind,
         't_health_worker' AS storage_ref, 'pii-inventory.md#DB-183' AS inventory_ref
  UNION ALL SELECT 'HEALTH_ACCESS_LOG', 'DB_COLUMN', 't_health_access_log', 'pii-inventory.md#DB-184'
  UNION ALL SELECT 'LABOR_WORKPLACE', 'DB_COLUMN', 'm_labor_workplace', 'pii-inventory.md#DB-185'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, CONCAT('DOCUMENT:', dt.code), 'FILE_OBJECT', 't_document_version.storage_key', 'document-file',
       CASE WHEN dt.code IN ('HEALTH_CHECKUP_RECORD', 'HEALTH_DOCTOR_REPORT')
            THEN 'ATTRIBUTABLE' ELSE 'NOT_ATTRIBUTABLE' END,
       'pii-inventory.md#DB-186'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (SELECT code FROM m_document_type
            WHERE code IN ('HEALTH_POLICY', 'HEALTH_CHECKUP_RECORD', 'HEALTH_DOCTOR_REPORT',
                           'HEALTH_STRESS_GROUP', 'HEALTH_STRESS_RULE')) dt
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = CONCAT('DOCUMENT:', dt.code));

-- ============================================================
-- V272: 健康診断（#1261 MR-08）。数値は持たない（した/省いた・所見の有無だけ）。
-- 項目は受診日で切り替える（2027-04-01: 喀痰検査が無くなり血清クレアチニンが加わる）。
-- ============================================================

CREATE TABLE IF NOT EXISTS m_health_checkup_item (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default',
  item_code       VARCHAR(50) NOT NULL,
  item_name       VARCHAR(200) NOT NULL,
  omittable_flag  TINYINT NOT NULL DEFAULT 0,
  omit_min_age    INT,
  omit_max_age    INT,
  omit_always_ages VARCHAR(100),
  valid_from      DATE,
  valid_to        DATE,
  sort_order      INT NOT NULL DEFAULT 0,
  version         INT NOT NULL DEFAULT 0,
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag    TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_health_checkup_item (tenant_id, item_code, valid_from),
  INDEX idx_health_checkup_item_valid (tenant_id, valid_from, valid_to)
);

-- 定期健診の法定項目。省略の年齢条件は安衛則44条の目安（血液・心電図等は35歳と40歳以上で省略不可）。
-- tenantは既存の権限groupから取る。
INSERT INTO m_health_checkup_item
  (tenant_id, item_code, item_name, omittable_flag, omit_min_age, omit_max_age, omit_always_ages, valid_from, valid_to, sort_order)
SELECT t.tenant_id, i.item_code, i.item_name, i.omittable_flag, i.omit_min_age, i.omit_max_age,
       i.omit_always_ages, i.valid_from, i.valid_to, i.sort_order
FROM (SELECT DISTINCT tenant_id FROM m_permission_group WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'HISTORY' AS item_code, '既往歴及び業務歴の調査' AS item_name, 0 AS omittable_flag,
         NULL AS omit_min_age, NULL AS omit_max_age, NULL AS omit_always_ages,
         NULL AS valid_from, NULL AS valid_to, 10 AS sort_order
  UNION ALL SELECT 'SYMPTOMS', '自覚症状及び他覚症状の有無の検査', 0, NULL, NULL, NULL, NULL, NULL, 20
  UNION ALL SELECT 'BODY', '身長、体重、腹囲、視力及び聴力の検査', 1, NULL, NULL, NULL, NULL, NULL, 30
  UNION ALL SELECT 'CHEST_XRAY', '胸部エックス線検査', 1, NULL, 39, '35', NULL, NULL, 40
  UNION ALL SELECT 'SPUTUM', '喀痰検査', 1, NULL, NULL, NULL, NULL, '2027-03-31', 50
  UNION ALL SELECT 'BLOOD_PRESSURE', '血圧の測定', 0, NULL, NULL, NULL, NULL, NULL, 60
  UNION ALL SELECT 'ANEMIA', '貧血検査（血色素量及び赤血球数）', 1, NULL, 39, '35', NULL, NULL, 70
  UNION ALL SELECT 'LIVER', '肝機能検査（AST・ALT・γ-GT）', 1, NULL, 39, '35', NULL, NULL, 80
  UNION ALL SELECT 'LIPID', '血中脂質検査', 1, NULL, 39, '35', NULL, NULL, 90
  UNION ALL SELECT 'GLUCOSE', '血糖検査', 1, NULL, 39, '35', NULL, NULL, 100
  UNION ALL SELECT 'CREATININE', '血清クレアチニン検査', 1, NULL, 39, '35', '2027-04-01', NULL, 105
  UNION ALL SELECT 'URINE', '尿検査（尿中の糖及び蛋白の有無）', 0, NULL, NULL, NULL, NULL, NULL, 110
  UNION ALL SELECT 'ECG', '心電図検査', 1, NULL, 39, '35', NULL, NULL, 120
) i
WHERE NOT EXISTS (SELECT 1 FROM m_health_checkup_item e
                  WHERE e.tenant_id = t.tenant_id AND e.item_code = i.item_code
                    AND ((e.valid_from IS NULL AND i.valid_from IS NULL) OR e.valid_from = i.valid_from));

CREATE TABLE IF NOT EXISTS t_health_checkup (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  worker_id             BIGINT NOT NULL,
  workplace_id          BIGINT,
  checkup_type          VARCHAR(30) NOT NULL,
  fiscal_year           INT,
  due_date              DATE,
  due_unknown_flag      TINYINT NOT NULL DEFAULT 0,
  status                VARCHAR(30) NOT NULL DEFAULT 'UNBOOKED',
  excluded_reason       VARCHAR(1000),
  appointment_date      DATE,
  taken_date            DATE,
  institution_name      VARCHAR(300),
  result_received_date  DATE,
  notified_date         DATE,
  finding_flag          TINYINT,
  doctor_instruction_flag TINYINT,
  opinion_due_date      DATE,
  opinion_date          DATE,
  doctor_name           VARCHAR(200),
  work_category         VARCHAR(30),
  doctor_opinion        TEXT,
  measure_text          TEXT,
  measure_date          DATE,
  restriction_note      VARCHAR(500),
  document_id           BIGINT,
  submitted_document_id BIGINT,
  submitted_status      VARCHAR(20),
  substitute_date       DATE,
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  active_slot TINYINT DEFAULT 1,
  UNIQUE KEY uk_health_checkup_plan (tenant_id, worker_id, checkup_type, fiscal_year, active_slot),
  INDEX idx_health_checkup_list (tenant_id, workplace_id, fiscal_year, status),
  INDEX idx_health_checkup_due (tenant_id, due_date, status),
  CONSTRAINT fk_health_checkup_worker FOREIGN KEY (worker_id) REFERENCES t_health_worker(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS t_health_checkup_item (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id     VARCHAR(100) NOT NULL DEFAULT 'default',
  checkup_id    BIGINT NOT NULL,
  item_code     VARCHAR(50) NOT NULL,
  result_status VARCHAR(30) NOT NULL,
  omit_reason   VARCHAR(1000),
  finding_flag  TINYINT,
  version       INT NOT NULL DEFAULT 0,
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_health_checkup_item_result (tenant_id, checkup_id, item_code),
  CONSTRAINT fk_health_checkup_item FOREIGN KEY (checkup_id) REFERENCES t_health_checkup(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS t_health_checkup_report (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default',
  workplace_id    BIGINT NOT NULL,
  fiscal_year     INT NOT NULL,
  submitted_date  DATE,
  version         INT NOT NULL DEFAULT 0,
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag    TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_health_checkup_report (tenant_id, workplace_id, fiscal_year),
  CONSTRAINT fk_health_checkup_report_wp FOREIGN KEY (workplace_id) REFERENCES m_labor_workplace(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, 'DB_COLUMN', d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'HEALTH_CHECKUP' AS data_element_id, 't_health_checkup' AS storage_ref, 'pii-inventory.md#DB-187' AS inventory_ref
  UNION ALL SELECT 'HEALTH_CHECKUP_ITEM', 't_health_checkup_item', 'pii-inventory.md#DB-188'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);

-- JOIN テンプレートへ雇入時健診の手配タスクを入れる（#1261）。結果・所見は書かず、
-- 健康管理画面で担当者が扱う。BP要員は対象外（target_employment_types）。
INSERT INTO m_lifecycle_template_task
    (template_id, task_code, task_name, description, relative_due_days, assignee_rule,
     assignee_rule_value, is_mandatory, is_blocking, evidence_type, is_engineer_visible,
     target_employment_types, sort_order)
SELECT t.id, 'JOIN_HEALTH_CHECKUP', '雇入時健康診断の手配',
       '健康情報の担当者が健康管理画面で対象者登録と雇入時健診の計画を行う。結果はこのタスクに書かない。3か月以内の結果による代替も担当者が確認する。',
       0, 'ROLE', 'HR', 1, 0, 'NONE', 1, '正社員,契約社員', 900
FROM m_lifecycle_template t
WHERE t.template_type = 'JOIN' AND t.deleted_flag = 0
  AND NOT EXISTS (SELECT 1 FROM m_lifecycle_template_task x
                  WHERE x.template_id = t.id AND x.task_code = 'JOIN_HEALTH_CHECKUP' AND x.deleted_flag = 0);

-- ============================================================
-- V273: 長時間労働の面接指導（#1262 MR-09）。ストレスチェックの申出も同じ表。
-- 面接で話した中身・病名・症状の列は作らない。意見は就業に必要なことだけ。
-- t_overtime_followup.health_action_status は使わない（警告画面の閲覧者に
-- 面接指導の有無が分かってしまうため）。列は残し、commentで明示する。
-- ============================================================


CREATE TABLE IF NOT EXISTS t_doctor_interview (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  worker_id             BIGINT NOT NULL,
  trigger_type          VARCHAR(30) NOT NULL,
  target_month          DATE,
  stress_round_id       BIGINT,
  excess_minutes        INT,
  provisional_flag      TINYINT NOT NULL DEFAULT 0,
  mandatory_flag        TINYINT NOT NULL DEFAULT 0,
  notified_worker_date  DATE,
  notified_physician_date DATE,
  requested_flag        TINYINT,
  requested_date        DATE,
  scheduled_at          DATETIME,
  implemented_date      DATE,
  doctor_name           VARCHAR(200),
  doctor_affiliation    VARCHAR(300),
  work_category         VARCHAR(30),
  doctor_opinion        TEXT,
  opinion_date          DATE,
  measure_text          TEXT,
  measure_date          DATE,
  document_id           BIGINT,
  status                VARCHAR(30) NOT NULL DEFAULT 'BEFORE_NOTICE',
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  active_slot TINYINT DEFAULT 1,
  UNIQUE KEY uk_doctor_interview_month (tenant_id, worker_id, trigger_type, target_month, active_slot),
  INDEX idx_doctor_interview_list (tenant_id, status, target_month),
  CONSTRAINT fk_doctor_interview_worker FOREIGN KEY (worker_id) REFERENCES t_health_worker(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
);

-- 期限の初期値（申出から1か月以内に実施、実施から1か月以内に意見）。設定で変えられる。
INSERT INTO m_system_config (config_key, config_value, description)
SELECT v.config_key, v.config_value, v.description FROM (VALUES
  ('health.doctor-interview.implement-months', '1', '面接指導: 申出から実施までの期限（月）'),
  ('health.doctor-interview.opinion-months', '1', '面接指導: 実施から医師の意見を聴くまでの期限（月）')
) v(config_key, config_value, description)
WHERE NOT EXISTS (SELECT 1 FROM m_system_config e WHERE e.config_key = v.config_key);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'DOCTOR_INTERVIEW', 'DB_COLUMN', 't_doctor_interview', NULL, 'UNKNOWN',
       'pii-inventory.md#DB-189'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'DOCTOR_INTERVIEW');

-- ============================================================
-- V274: ストレスチェックの実施管理（#1263 MR-10）。外部委託の計画と状況だけ。
-- 回答・点数・高ストレスかどうか・面接指導が必要とされたかどうかの列は作らない。
-- ============================================================

CREATE TABLE IF NOT EXISTS t_stress_check_round (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  workplace_id          BIGINT NOT NULL,
  fiscal_year           INT NOT NULL,
  policy_notified_date  DATE,
  opinion_heard_date    DATE,
  opinion_method        VARCHAR(200),
  rule_notified_date    DATE,
  rule_document_id      BIGINT,
  vendor_name           VARCHAR(300),
  implementer_name      VARCHAR(200),
  implementer_qualification VARCHAR(100),
  operator_user_id      BIGINT,
  period_from           DATE,
  period_to             DATE,
  result_custodian      VARCHAR(300),
  group_analysis_flag   TINYINT NOT NULL DEFAULT 0,
  status                VARCHAR(20) NOT NULL DEFAULT 'PLANNING',
  report_submitted_date DATE,
  finished_date         DATE,
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  active_slot TINYINT DEFAULT 1,
  UNIQUE KEY uk_stress_round (tenant_id, workplace_id, fiscal_year, active_slot),
  CONSTRAINT fk_stress_round_wp FOREIGN KEY (workplace_id) REFERENCES m_labor_workplace(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS t_stress_check_target (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default',
  round_id        BIGINT NOT NULL,
  worker_id       BIGINT NOT NULL,
  target_reason   VARCHAR(500),
  invited_date    DATE,
  taken_flag      TINYINT,
  taken_date      DATE,
  reminder_count  INT NOT NULL DEFAULT 0,
  version         INT NOT NULL DEFAULT 0,
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag    TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_stress_target (tenant_id, round_id, worker_id),
  CONSTRAINT fk_stress_target_round FOREIGN KEY (round_id) REFERENCES t_stress_check_round(id)
    ON UPDATE CASCADE ON DELETE RESTRICT,
  CONSTRAINT fk_stress_target_worker FOREIGN KEY (worker_id) REFERENCES t_health_worker(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS t_stress_check_group_analysis (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default',
  round_id        BIGINT NOT NULL,
  group_name      VARCHAR(300) NOT NULL,
  taken_count     INT NOT NULL,
  document_id     BIGINT,
  improvement_note TEXT,
  version         INT NOT NULL DEFAULT 0,
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag    TINYINT NOT NULL DEFAULT 0,
  INDEX idx_stress_group_round (tenant_id, round_id),
  CONSTRAINT chk_stress_group_min CHECK (taken_count >= 10),
  CONSTRAINT fk_stress_group_round FOREIGN KEY (round_id) REFERENCES t_stress_check_round(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
);

-- 集団分析ファイルを見られる人（health-officer と、担当者が選んだ人だけ・期限付き）。
CREATE TABLE IF NOT EXISTS t_stress_check_group_viewer (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default',
  analysis_id     BIGINT NOT NULL,
  user_id         BIGINT NOT NULL,
  expires_on      DATE NOT NULL,
  version         INT NOT NULL DEFAULT 0,
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag    TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_stress_group_viewer (tenant_id, analysis_id, user_id),
  CONSTRAINT fk_stress_viewer_analysis FOREIGN KEY (analysis_id) REFERENCES t_stress_check_group_analysis(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
);

INSERT INTO m_system_config (config_key, config_value, description)
SELECT v.config_key, v.config_value, v.description FROM (VALUES
  ('health.stress-check.small-workplace-mandatory-from', '2028-04-01',
   'ストレスチェック: 常時50人未満の事業場が義務になる日（法令変更に合わせて変える）'),
  ('health.stress-check.reminder-limit', '2', 'ストレスチェック: 受けていない人への案内の上限回数')
) v(config_key, config_value, description)
WHERE NOT EXISTS (SELECT 1 FROM m_system_config e WHERE e.config_key = v.config_key);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, 'DB_COLUMN', d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'STRESS_CHECK_ROUND' AS data_element_id, 't_stress_check_round' AS storage_ref, 'pii-inventory.md#DB-190' AS inventory_ref
  UNION ALL SELECT 'STRESS_CHECK_TARGET', 't_stress_check_target', 'pii-inventory.md#DB-191'
  UNION ALL SELECT 'STRESS_CHECK_GROUP', 't_stress_check_group_analysis', 'pii-inventory.md#DB-192'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);
