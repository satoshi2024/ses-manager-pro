-- V266〜V268（#1257〜#1259 労働条件台帳・通知書・雇用契約期限）の H2 変種。
-- 共有H2への再実行に耐えるよう IF NOT EXISTS / NOT EXISTS で書く。


CREATE TABLE IF NOT EXISTS t_labor_condition (
  id                                   BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                              VARCHAR(100) NOT NULL DEFAULT 'default',
  candidate_id                           BIGINT,
  engineer_id                            BIGINT,
  legal_entity_id                        BIGINT,
  previous_id                            BIGINT,
  revision_reason                        VARCHAR(30) NOT NULL,
  contract_conclusion_date               DATE,
  effective_from                         DATE NOT NULL,
  effective_to                           DATE,
  status                                 VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
  confirmed_at                           DATETIME,
  confirmed_by                           BIGINT,
  term_type                              VARCHAR(20),
  contract_start_date                    DATE,
  contract_end_date                      DATE,
  continuous_start_date                  DATE,
  probation_flag                         TINYINT,
  probation_detail                       TEXT,
  renewal_type                           VARCHAR(20),
  renewal_criteria                       TEXT,
  renewal_limit_type                     VARCHAR(20),
  renewal_limit_value                    DECIMAL(10,2),
  renewal_limit_explanation_date         DATE,
  conversion_opportunity_detail          TEXT,
  conversion_condition_change_flag       TINYINT,
  conversion_condition_detail            TEXT,
  special_exception_type                 VARCHAR(30),
  special_exception_detail               TEXT,
  special_exception_end_date             DATE,
  workplace_initial                      TEXT,
  workplace_scope                        TEXT,
  job_initial                            TEXT,
  job_scope                              TEXT,
  work_start_time                        VARCHAR(20),
  work_end_time                          VARCHAR(20),
  break_minutes                          INT,
  break_detail                           TEXT,
  work_style                             VARCHAR(20),
  weekly_scheduled_hours                 DECIMAL(6,2),
  short_time_flag                        TINYINT,
  dispatch_worker_flag                   TINYINT,
  overtime_flag                          TINYINT,
  overtime_detail                        TEXT,
  holidays_detail                        TEXT,
  leave_detail                           TEXT,
  wage_type                              VARCHAR(20),
  wage_amount                            DECIMAL(14,2),
  overtime_premium_rate                  DECIMAL(6,2),
  holiday_premium_rate                   DECIMAL(6,2),
  late_night_premium_rate                DECIMAL(6,2),
  wage_closing_day                       VARCHAR(50),
  wage_payment_day                       VARCHAR(50),
  wage_payment_method                    VARCHAR(500),
  deduction_flag                         TINYINT,
  deduction_detail                       TEXT,
  salary_raise_flag                      TINYINT,
  salary_raise_detail                    TEXT,
  bonus_flag                             TINYINT,
  bonus_detail                           TEXT,
  retirement_allowance_flag              TINYINT,
  retirement_allowance_detail            TEXT,
  retirement_age                         INT,
  retirement_detail                      TEXT,
  continued_employment_detail            TEXT,
  resignation_notice_days                INT,
  dismissal_grounds_detail               TEXT,
  social_insurance_detail                TEXT,
  employment_insurance_detail            TEXT,
  consultation_contact_detail            TEXT,
  explanation_request_contact_detail     TEXT,
  work_rules_location                    TEXT,
  migration_paper_delivered_date         DATE,
  migration_delivery_method              VARCHAR(100),
  remarks                                TEXT,
  version                              INT NOT NULL DEFAULT 0,
  created_at                           DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                           DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag                         TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_labor_condition_target CHECK (candidate_id IS NOT NULL OR engineer_id IS NOT NULL),
  CONSTRAINT chk_labor_condition_reason CHECK (revision_reason IN
    ('HIRE','RENEWAL','CHANGE','INDEFINITE_CONVERSION','MIGRATION')),
  CONSTRAINT chk_labor_condition_status CHECK (status IN ('DRAFT','CONFIRMED')),
  CONSTRAINT chk_labor_condition_term CHECK (term_type IS NULL OR term_type IN ('INDEFINITE','FIXED_TERM')),
  CONSTRAINT chk_labor_condition_period CHECK (effective_to IS NULL OR effective_from <= effective_to)
);

CREATE TABLE IF NOT EXISTS t_labor_condition_allowance (
  id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id          VARCHAR(100) NOT NULL DEFAULT 'default',
  labor_condition_id BIGINT NOT NULL,
  name               VARCHAR(200) NOT NULL,
  amount             DECIMAL(14,2),
  calculation_method TEXT,
  fixed_overtime_hours DECIMAL(6,2),
  sort_order         INT,
  version            INT NOT NULL DEFAULT 0,
  created_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag       TINYINT NOT NULL DEFAULT 0);

CREATE TABLE IF NOT EXISTS m_labor_condition_template (
  id                             BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                      VARCHAR(100) NOT NULL DEFAULT 'default',
  legal_entity_id                BIGINT,
  name                           VARCHAR(200) NOT NULL,
  wage_closing_day               VARCHAR(50),
  wage_payment_day               VARCHAR(50),
  wage_payment_method            VARCHAR(500),
  holidays_detail                TEXT,
  leave_detail                   TEXT,
  retirement_detail              TEXT,
  continued_employment_detail    TEXT,
  dismissal_grounds_detail       TEXT,
  consultation_contact_detail    TEXT,
  explanation_request_contact_detail TEXT,
  work_rules_location            TEXT,
  social_insurance_detail        TEXT,
  employment_insurance_detail    TEXT,
  active_flag                    TINYINT NOT NULL DEFAULT 1,
  version                        INT NOT NULL DEFAULT 0,
  created_at                     DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                     DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag                   TINYINT NOT NULL DEFAULT 0);

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, 'labor-condition.*', 0, 0
FROM m_permission_group g
WHERE g.group_key IN ('role-hr', 'role-manager')
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id
                    AND x.action_key = 'labor-condition.*');

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, 'DB_COLUMN', d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'LABOR_CONDITION' AS data_element_id, 't_labor_condition' AS storage_ref,
         'pii-inventory.md#DB-169' AS inventory_ref
  UNION ALL SELECT 'LABOR_CONDITION_ALLOWANCE', 't_labor_condition_allowance', 'pii-inventory.md#DB-170'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);

ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS candidate_id BIGINT;
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS labor_condition_id BIGINT;
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS notice_form VARCHAR(20);

CREATE TABLE IF NOT EXISTS t_labor_reminder_log (
  id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id          VARCHAR(100) NOT NULL DEFAULT 'default',
  reminder_kind      VARCHAR(40) NOT NULL,
  labor_condition_id BIGINT NOT NULL,
  stage              VARCHAR(40) NOT NULL,
  notified_at        DATETIME,
  version            INT NOT NULL DEFAULT 0,
  created_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag       TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_labor_reminder UNIQUE (tenant_id, reminder_kind, labor_condition_id, stage)
);

INSERT IGNORE INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported) VALUES
  ('LABOR_CONDITION_NOTICE', '労働条件通知書', 'OUTGOING', 5, 'RESIGNATION_DATE', 1);

INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('compliance.template.LABOR_CONDITION_NOTICE.version', '1',
   '労働条件通知書の様式の版（2026年10月の様式）'),
  ('labor-notice.electronic.require-wish', 'true',
   '労働条件通知書を電子で渡すときに本人の希望の確認を必須にするか'),
  ('labor-notice.form.reviewed-date', '',
   '労働条件通知書の様式を社労士が確認した日（空の間はPDFに「見本」と出す）'),
  ('labor-notice.form.version', '2026-10',
   '労働条件通知書の様式の版（年月）');

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'DOCUMENT:LABOR_CONDITION_NOTICE', 'FILE_OBJECT',
       't_document_version.storage_key', 'document-file', 'ATTRIBUTABLE', 'pii-inventory.md#DB-171'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id
                    AND e.data_element_id = 'DOCUMENT:LABOR_CONDITION_NOTICE');

CREATE TABLE IF NOT EXISTS t_labor_contract_decision (
  id                          BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                   VARCHAR(100) NOT NULL DEFAULT 'default',
  labor_condition_id          BIGINT NOT NULL,
  engineer_id                 BIGINT,
  decision                    VARCHAR(20) NOT NULL,
  worker_wish                 VARCHAR(1000),
  notified_date               DATE,
  notified_method             VARCHAR(200),
  reason                      VARCHAR(2000),
  assignee_user_id            BIGINT,
  non_renewal_notice_date     DATE,
  certificate_requested_date  DATE,
  certificate_delivered_date  DATE,
  cooling_judgment            VARCHAR(20),
  cooling_judgment_detail     VARCHAR(1000),
  cooling_judged_by           BIGINT,
  cooling_judged_date         DATE,
  version                     INT NOT NULL DEFAULT 0,
  created_at                  DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                  DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag                TINYINT NOT NULL DEFAULT 0);

CREATE TABLE IF NOT EXISTS t_labor_conversion_application (
  id                        BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                 VARCHAR(100) NOT NULL DEFAULT 'default',
  labor_condition_id        BIGINT NOT NULL,
  engineer_id               BIGINT,
  applied_date              DATE,
  received_date             DATE,
  indefinite_start_date     DATE,
  draft_labor_condition_id  BIGINT,
  status                    VARCHAR(20) NOT NULL DEFAULT 'RECEIVED',
  remarks                   VARCHAR(1000),
  version                   INT NOT NULL DEFAULT 0,
  created_at                DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag              TINYINT NOT NULL DEFAULT 0);

INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'labor-contract-deadlines', '雇用契約の期限',
       '/labor-contract-deadlines', '/api/labor-conditions', 268
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'labor-contract-deadlines');

INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM m_menu m
CROSS JOIN (SELECT '管理者' AS role UNION ALL SELECT 'HR' UNION ALL SELECT 'マネージャー') r
WHERE m.menu_key = 'labor-contract-deadlines'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu x WHERE x.role = r.role AND x.menu_id = m.id);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, 'DB_COLUMN', d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'LABOR_CONTRACT_DECISION' AS data_element_id, 't_labor_contract_decision' AS storage_ref,
         'pii-inventory.md#DB-172' AS inventory_ref
  UNION ALL SELECT 'LABOR_CONVERSION_APPLICATION', 't_labor_conversion_application',
         'pii-inventory.md#DB-173'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);