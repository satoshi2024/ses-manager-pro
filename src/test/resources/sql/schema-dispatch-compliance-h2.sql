-- T061 F1 R5 H2 schema. Mirrors the V1/V84 MySQL shape; document/contact/sys_user/engineer
-- FKs and DB triggers are omitted for H2 (immutability enforced by mapper INSERT/SELECT-only boundary).
DROP TABLE IF EXISTS t_dispatch_report_submission CASCADE;
DROP TABLE IF EXISTS t_dispatch_annual_report_snapshot CASCADE;
DROP TABLE IF EXISTS t_dispatch_annual_report_draft CASCADE;
DROP TABLE IF EXISTS m_dispatch_report_field_layout CASCADE;
DROP TABLE IF EXISTS m_dispatch_business_classification CASCADE;
DROP TABLE IF EXISTS t_engineer_dispatch_employment CASCADE;
DROP TABLE IF EXISTS t_compliance_reviewer_qualification CASCADE;
DROP TABLE IF EXISTS m_compliance_verification_method CASCADE;
DROP TABLE IF EXISTS m_compliance_verification_source CASCADE;
DROP TABLE IF EXISTS t_document_delivery CASCADE;
DROP TABLE IF EXISTS t_compliance_operation_ledger CASCADE;
DROP TABLE IF EXISTS t_compliance_mapping_status_event CASCADE;
DROP TABLE IF EXISTS t_compliance_external_review_event CASCADE;
DROP TABLE IF EXISTS t_compliance_mapping_approval_event CASCADE;
DROP TABLE IF EXISTS t_compliance_responsible_assignment CASCADE;
DROP TABLE IF EXISTS m_compliance_mapping_review_requirement_type CASCADE;
DROP TABLE IF EXISTS m_compliance_mapping_review_requirement_group CASCADE;
DROP TABLE IF EXISTS m_compliance_external_reviewer_type CASCADE;
DROP TABLE IF EXISTS m_compliance_mapping_source CASCADE;
DROP TABLE IF EXISTS m_compliance_mapping_version CASCADE;
DROP TABLE IF EXISTS t_compliance_finding CASCADE;
DROP TABLE IF EXISTS t_ledger_work_snapshot CASCADE;
DROP TABLE IF EXISTS t_notification_difference_history CASCADE;
DROP TABLE IF EXISTS t_direct_hire_dispute_history CASCADE;
DROP TABLE IF EXISTS t_planned_introduction_history CASCADE;
DROP TABLE IF EXISTS t_planned_introduction_terms CASCADE;
DROP TABLE IF EXISTS t_career_consulting_history CASCADE;
DROP TABLE IF EXISTS t_training_history CASCADE;
DROP TABLE IF EXISTS t_employment_stability_history CASCADE;
DROP TABLE IF EXISTS t_compliance_complaint_history CASCADE;
DROP TABLE IF EXISTS t_compliance_break_detail CASCADE;
DROP TABLE IF EXISTS t_compliance_work_calendar CASCADE;
DROP TABLE IF EXISTS t_compliance_snapshot_operation CASCADE;
DROP TABLE IF EXISTS t_engineer_dispatch_employment CASCADE;
DROP TABLE IF EXISTS t_contract_compliance_worker_state CASCADE;
DROP TABLE IF EXISTS t_contract_compliance_worker_snapshot CASCADE;
DROP TABLE IF EXISTS t_contract_compliance_profile CASCADE;
DROP TABLE IF EXISTS m_dispatch_office CASCADE;
DROP TABLE IF EXISTS t_contract_compliance_snapshot CASCADE;
DROP TABLE IF EXISTS t_workplace_limitation_notice CASCADE;
DROP TABLE IF EXISTS m_workplace_unit CASCADE;
DROP TABLE IF EXISTS m_dispatch_office CASCADE;
DROP TABLE IF EXISTS m_workplace CASCADE;
CREATE TABLE m_workplace (
  id                BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id         VARCHAR(100) NOT NULL DEFAULT 'default',
  customer_id       BIGINT NOT NULL,
  organization_id   BIGINT,
  name              VARCHAR(200) NOT NULL,
  address           VARCHAR(500),
  organization_unit VARCHAR(200),
  phone             VARCHAR(50),
  valid_from        DATE NOT NULL DEFAULT '1970-01-01',
  valid_to          DATE,
  status            VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  version           INT NOT NULL DEFAULT 0,
  created_at        DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at        DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag      TINYINT NOT NULL DEFAULT 0,
  active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END),
  CONSTRAINT uk_workplace_period UNIQUE (customer_id, name, valid_from, active_slot),
  CONSTRAINT uk_workplace_tenant_id UNIQUE (tenant_id, id),
  CONSTRAINT chk_workplace_period CHECK (valid_to IS NULL OR valid_from <= valid_to)
);
CREATE INDEX idx_workplace_scope ON m_workplace (tenant_id, customer_id, organization_id);
CREATE INDEX idx_workplace_period ON m_workplace (valid_from, valid_to);

-- V242（#1020）: 組織単位・抵触日通知・派遣元事業所。m_workplace の直後に作る（profile のFKのため）。
CREATE TABLE m_workplace_unit (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id     VARCHAR(100) NOT NULL DEFAULT 'default',
  workplace_id  BIGINT NOT NULL,
  name          VARCHAR(200) NOT NULL,
  head_title    VARCHAR(100),
  phone         VARCHAR(50),
  valid_from    DATE NOT NULL DEFAULT '1970-01-01',
  valid_to      DATE,
  status        VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  version       INT NOT NULL DEFAULT 0,
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END),
  CONSTRAINT uk_workplace_unit_period UNIQUE (workplace_id, name, valid_from, active_slot),
  CONSTRAINT chk_workplace_unit_period CHECK (valid_to IS NULL OR valid_from <= valid_to),
  CONSTRAINT fk_workplace_unit_workplace FOREIGN KEY (workplace_id) REFERENCES m_workplace(id)
    ON DELETE RESTRICT
);
CREATE INDEX idx_workplace_unit_workplace ON m_workplace_unit (workplace_id);

CREATE TABLE t_workplace_limitation_notice (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  workplace_id          BIGINT NOT NULL,
  notice_received_date  DATE NOT NULL,
  period_start_date     DATE,
  limitation_date       DATE NOT NULL,
  extension_flag        TINYINT NOT NULL DEFAULT 0,
  notice_method         VARCHAR(50),
  note                  CLOB,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT fk_limitation_notice_workplace FOREIGN KEY (workplace_id) REFERENCES m_workplace(id)
    ON DELETE RESTRICT
);
CREATE INDEX idx_workplace_limitation_notice_workplace ON t_workplace_limitation_notice (workplace_id);

CREATE TABLE m_dispatch_office (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  legal_entity_id       BIGINT,
  name                  VARCHAR(200) NOT NULL,
  address               VARCHAR(500),
  phone                 VARCHAR(50),
  license_number        VARCHAR(100),
  license_valid_to      DATE,
  fiscal_year_end_month INT,
  default_complaint_handling_detail CLOB,
  default_contract_termination_stability_detail CLOB,
  default_dispute_prevention_detail CLOB,
  default_flag          TINYINT NOT NULL DEFAULT 0,
  status                VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_dispatch_office_tenant_id UNIQUE (tenant_id, id),
  CONSTRAINT chk_dispatch_office_fiscal_month CHECK (fiscal_year_end_month IS NULL OR fiscal_year_end_month BETWEEN 1 AND 12),
  CONSTRAINT chk_dispatch_office_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
);
CREATE INDEX idx_dispatch_office_scope ON m_dispatch_office (tenant_id, legal_entity_id, default_flag);
-- V243（#1021）: 派遣労働者の雇用条件（要員別履歴）。t_engineer へのFKはH2では張らない
-- （このschema単体で流す試験があり、t_engineer が無い場合があるため。MySQL側はV243が張る）。
CREATE TABLE t_engineer_dispatch_employment (
  id                               BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                        VARCHAR(100) NOT NULL DEFAULT 'default',
  engineer_id                      BIGINT NOT NULL,
  employment_term_type             VARCHAR(20) NOT NULL,
  employment_start_date            DATE,
  employment_end_date              DATE,
  continuous_employment_start_date DATE,
  valid_from                       DATE NOT NULL,
  valid_to                         DATE,
  version                          INT NOT NULL DEFAULT 0,
  created_at                       DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                       DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag                     TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_dispatch_employment_term_type
    CHECK (employment_term_type IN ('INDEFINITE', 'FIXED_TERM')),
  CONSTRAINT chk_dispatch_employment_period
    CHECK (employment_end_date IS NULL OR employment_start_date IS NULL
           OR employment_start_date <= employment_end_date),
  CONSTRAINT chk_dispatch_employment_valid
    CHECK (valid_to IS NULL OR valid_from <= valid_to)
);
CREATE INDEX idx_dispatch_employment_engineer
  ON t_engineer_dispatch_employment (tenant_id, engineer_id, valid_from);

CREATE TABLE t_contract_compliance_snapshot (
  id                                BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                         VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id                       BIGINT NOT NULL,
  snapshot_version                  INT NOT NULL,
  snapshot_hash                     VARCHAR(64) NOT NULL,
  operation_id                      VARCHAR(64),
  snapshot_at                       DATETIME,
  contract_no                       VARCHAR(100),
  contract_date                     DATE,
  party_name                        VARCHAR(200),
  party_address                     VARCHAR(500),
  party_representative              VARCHAR(200),
  dispatch_from                     DATE,
  dispatch_to                       DATE,
  workplace_name                    VARCHAR(200),
  workplace_address                 VARCHAR(500),
  workplace_department              VARCHAR(200),
  workplace_phone                   VARCHAR(50),
  organization_unit                 VARCHAR(200),
  organization_head_title           VARCHAR(100),
  organization_unit_phone           VARCHAR(50),
  customer_name                     VARCHAR(200),
  dispatch_office_name              VARCHAR(200),
  dispatch_office_address           VARCHAR(500),
  dispatch_office_phone             VARCHAR(50),
  dispatch_license_number           VARCHAR(100),
  work_description                  CLOB,
  statutory_job_flag                TINYINT,
  statutory_job_reference           VARCHAR(200),
  responsibility_level              VARCHAR(50),
  responsibility_detail             CLOB,
  command_person_department         VARCHAR(100),
  command_person_title              VARCHAR(100),
  command_person_name               VARCHAR(100),
  command_person_phone              VARCHAR(50),
  client_responsible_department     VARCHAR(100),
  client_responsible_title          VARCHAR(100),
  client_responsible_name           VARCHAR(100),
  client_responsible_phone          VARCHAR(50),
  dispatch_responsible_department   VARCHAR(100),
  dispatch_responsible_title        VARCHAR(100),
  dispatch_responsible_name         VARCHAR(100),
  dispatch_responsible_phone        VARCHAR(50),
  work_start_minute                 INT,
  work_end_minute                   INT,
  work_span_next_day_flag           TINYINT,
  break_start_minute                INT,
  break_end_minute                  INT,
  work_day_code                     VARCHAR(30),
  holiday_calendar_code             VARCHAR(30),
  agreement_reference_id            BIGINT,
  overtime_daily_limit              INT,
  overtime_monthly_limit            INT,
  overtime_yearly_limit             INT,
  holiday_work_detail               CLOB,
  overtime_period_from              DATE,
  overtime_period_to                DATE,
  workplace_limitation_date         DATE,
  organization_limitation_date      DATE,
  safety_responsibility_detail      CLOB,
  safety_rule_reference             VARCHAR(200),
  benefits_detail                   CLOB,
  benefits_provided_flag            TINYINT,
  dispatch_headcount                INT,
  agreement_target_flag             TINYINT,
  treatment_scheme                  VARCHAR(100),
  source_complaint_contact_department VARCHAR(100),
  source_complaint_contact_title    VARCHAR(100),
  source_complaint_contact_name     VARCHAR(100),
  source_complaint_contact_phone    VARCHAR(50),
  client_complaint_contact_department VARCHAR(100),
  client_complaint_contact_title    VARCHAR(100),
  client_complaint_contact_name     VARCHAR(100),
  client_complaint_contact_phone    VARCHAR(50),
  employment_stability_preference   CLOB,
  complaint_handling_detail   CLOB,
  contract_termination_stability_detail   CLOB,
  dispute_prevention_detail   CLOB,
  agreement_target_only_flag   TINYINT,
  indefinite_or_over_60_only_flag   TINYINT,
  break_details_snapshot   CLOB,
  notification_difference_detail   CLOB,
  limitation_exemption_type         VARCHAR(50),
  limitation_exemption_detail       CLOB,
  limitation_exemption_basis        VARCHAR(200),
  limitation_exemption_from         DATE,
  limitation_exemption_to           DATE,
  dispatch_fee_amount               DECIMAL(14,2),
  dispatch_fee_basis                VARCHAR(20),
  dispatch_fee_currency             VARCHAR(3) DEFAULT 'JPY',
  social_insurance_procedure_incomplete_reason CLOB,
  health_insurance_status           VARCHAR(20),
  health_insurance_missing_reason   VARCHAR(500),
  health_insurance_expected_date    DATE,
  pension_insurance_status          VARCHAR(20),
  pension_insurance_missing_reason  VARCHAR(500),
  pension_insurance_expected_date   DATE,
  employment_insurance_status       VARCHAR(20),
  employment_insurance_missing_reason VARCHAR(500),
  employment_insurance_expected_date DATE,
  instruction_route                 CLOB,
  subcontract_allowed               TINYINT,
  acceptance_method                 VARCHAR(255),
  retention_due_date                DATE,
  legal_hold_flag                   TINYINT,
  version                           INT NOT NULL DEFAULT 0,
  created_at                        DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                        DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag                      TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_compliance_snapshot_version UNIQUE (contract_id, snapshot_version),
  CONSTRAINT uk_compliance_snapshot_tenant_id UNIQUE (tenant_id, id),
  CONSTRAINT fk_snapshot_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE
);
CREATE INDEX idx_compliance_snapshot_hash ON t_contract_compliance_snapshot (snapshot_hash);
CREATE INDEX idx_compliance_snapshot_contract ON t_contract_compliance_snapshot (contract_id);

CREATE TABLE t_contract_compliance_profile (
  id                                BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                         VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id                       BIGINT NOT NULL,
  contract_type_detail              VARCHAR(50),
  workplace_id                      BIGINT,
  workplace_unit_id                 BIGINT,
  dispatch_office_id                BIGINT,
  business_classification_code      VARCHAR(10),
  work_description                  CLOB,
  statutory_job_flag                TINYINT,
  statutory_job_reference           VARCHAR(200),
  responsibility_level              VARCHAR(50),
  responsibility_detail             CLOB,
  command_person_contact_id         BIGINT,
  command_person_department         VARCHAR(100),
  command_person_title              VARCHAR(100),
  command_person_name               VARCHAR(100),
  command_person_phone              VARCHAR(50),
  client_responsible_contact_id     BIGINT,
  client_responsible_department     VARCHAR(100),
  client_responsible_title          VARCHAR(100),
  client_responsible_name           VARCHAR(100),
  client_responsible_phone          VARCHAR(50),
  dispatch_responsible_user_id      BIGINT,
  dispatch_responsible_department   VARCHAR(100),
  dispatch_responsible_title        VARCHAR(100),
  dispatch_responsible_name         VARCHAR(100),
  dispatch_responsible_phone        VARCHAR(50),
  work_start_minute                 INT,
  work_end_minute                   INT,
  work_span_next_day_flag           TINYINT,
  break_start_minute                INT,
  break_end_minute                  INT,
  work_day_code                     VARCHAR(30),
  holiday_calendar_code             VARCHAR(30),
  agreement_reference_id            BIGINT,
  overtime_daily_limit              INT,
  overtime_monthly_limit            INT,
  overtime_yearly_limit             INT,
  holiday_work_detail               CLOB,
  overtime_period_from              DATE,
  overtime_period_to                DATE,
  workplace_limitation_date         DATE,
  organization_limitation_date      DATE,
  safety_responsibility_detail      CLOB,
  safety_rule_reference             VARCHAR(200),
  benefits_detail                   CLOB,
  benefits_provided_flag            TINYINT,
  dispatch_headcount                INT,
  agreement_target_flag             TINYINT,
  treatment_scheme                  VARCHAR(100),
  source_complaint_contact_department VARCHAR(100),
  source_complaint_contact_title    VARCHAR(100),
  source_complaint_contact_name     VARCHAR(100),
  source_complaint_contact_phone    VARCHAR(50),
  client_complaint_contact_department VARCHAR(100),
  client_complaint_contact_title    VARCHAR(100),
  client_complaint_contact_name     VARCHAR(100),
  client_complaint_contact_phone    VARCHAR(50),
  employment_stability_preference   CLOB,
  complaint_handling_detail   CLOB,
  contract_termination_stability_detail   CLOB,
  dispute_prevention_detail   CLOB,
  agreement_target_only_flag   TINYINT,
  indefinite_or_over_60_only_flag   TINYINT,
  limitation_exemption_type         VARCHAR(50),
  limitation_exemption_detail       CLOB,
  limitation_exemption_basis        VARCHAR(200),
  limitation_exemption_from         DATE,
  limitation_exemption_to           DATE,
  dispatch_fee_amount               DECIMAL(14,2),
  dispatch_fee_basis                VARCHAR(20),
  dispatch_fee_currency             VARCHAR(3) DEFAULT 'JPY',
  social_insurance_procedure_incomplete_reason CLOB,
  health_insurance_status           VARCHAR(20),
  health_insurance_missing_reason   VARCHAR(500),
  health_insurance_expected_date    DATE,
  pension_insurance_status          VARCHAR(20),
  pension_insurance_missing_reason  VARCHAR(500),
  pension_insurance_expected_date   DATE,
  employment_insurance_status       VARCHAR(20),
  employment_insurance_missing_reason VARCHAR(500),
  employment_insurance_expected_date DATE,
  instruction_route                 CLOB,
  subcontract_allowed               TINYINT,
  acceptance_method                 VARCHAR(255),
  dispatch_period_start             DATE,
  dispatch_period_end               DATE,
  retention_due_date                DATE,
  legal_hold_flag                   TINYINT,
  current_snapshot_id               BIGINT,
  current_snapshot_version          INT,
  version                           INT NOT NULL DEFAULT 0,
  created_at                        DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                        DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag                      TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_contract_compliance_profile_contract UNIQUE (contract_id),
  CONSTRAINT chk_profile_period CHECK (dispatch_period_end IS NULL OR dispatch_period_start IS NULL OR dispatch_period_start <= dispatch_period_end),
  CONSTRAINT chk_profile_dispatch_count CHECK (dispatch_headcount IS NULL OR dispatch_headcount >= 0),
  CONSTRAINT chk_profile_fee CHECK (dispatch_fee_amount IS NULL OR dispatch_fee_amount >= 0),
  CONSTRAINT fk_profile_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE,
  CONSTRAINT fk_profile_workplace FOREIGN KEY (workplace_id) REFERENCES m_workplace(id)
    ON DELETE SET NULL,
  CONSTRAINT fk_profile_workplace_unit FOREIGN KEY (workplace_unit_id) REFERENCES m_workplace_unit(id)
    ON DELETE SET NULL,
  CONSTRAINT fk_profile_dispatch_office FOREIGN KEY (dispatch_office_id) REFERENCES m_dispatch_office(id)
    ON DELETE SET NULL,
  CONSTRAINT fk_profile_current_snapshot FOREIGN KEY (current_snapshot_id) REFERENCES t_contract_compliance_snapshot(id)
    ON DELETE SET NULL
);
CREATE INDEX idx_profile_workplace ON t_contract_compliance_profile (workplace_id);
CREATE INDEX idx_profile_dispatch_office ON t_contract_compliance_profile (dispatch_office_id);
CREATE INDEX idx_profile_limitation ON t_contract_compliance_profile (workplace_limitation_date, organization_limitation_date);
CREATE INDEX idx_profile_dispatch_period ON t_contract_compliance_profile (dispatch_period_start, dispatch_period_end);

-- #1021 HK-02: t_engineer_dispatch_employment は上の定義（tenant_id付き）を使う。
-- #1021 HK-02: 派遣労働者の雇用条件の履歴（本番 migration V243 は担当A。列名は前提で統一）。
-- 上（V243）で既に作成済みのため IF NOT EXISTS（重複作成でcontext初期化が落ちていた）。
CREATE TABLE IF NOT EXISTS t_engineer_dispatch_employment (
  id                               BIGINT AUTO_INCREMENT PRIMARY KEY,
  engineer_id                      BIGINT NOT NULL,
  employment_term_type             VARCHAR(20) NOT NULL,
  employment_start_date            DATE,
  employment_end_date              DATE,
  continuous_employment_start_date DATE,
  valid_from                       DATE NOT NULL,
  valid_to                         DATE,
  version                          INT NOT NULL DEFAULT 0,
  created_at                       DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                       DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag                     TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_dispatch_employment_term CHECK (employment_term_type IN ('INDEFINITE', 'FIXED_TERM')),
  CONSTRAINT chk_dispatch_employment_valid CHECK (valid_to IS NULL OR valid_from <= valid_to)
);
CREATE INDEX IF NOT EXISTS idx_dispatch_employment_engineer
  ON t_engineer_dispatch_employment(engineer_id, valid_from);
-- #1021 HK-02: t_engineer_dispatch_employment は上のV243定義（tenant_id付き）が正。
-- 担当Bの前提版定義が重複していたため削除（#1025検証時にSpring contextが起動しなかった）。

CREATE TABLE t_contract_compliance_worker_snapshot (
  id                            BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                     VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id                   BIGINT NOT NULL,
  worker_id                     BIGINT NOT NULL,
  snapshot_version              INT NOT NULL,
  snapshot_hash                 VARCHAR(64) NOT NULL,
  operation_id                  VARCHAR(64),
  snapshot_at                   DATETIME,
  worker_name                   VARCHAR(100),
  employer_name                 VARCHAR(200),
  employer_address              VARCHAR(500),
  employer_title                VARCHAR(100),
  gender                        VARCHAR(20),
  age_band                      VARCHAR(30),
  age_at_reference_date         DATE,
  employment_term_type          VARCHAR(20),
  employment_from               DATE,
  employment_to                 DATE,
  indefinite_worker_flag        TINYINT,
  age_over_60_flag              TINYINT,
  worker_restriction_type       VARCHAR(30),
  health_insurance_status       VARCHAR(20),
  health_insurance_missing_reason VARCHAR(500),
  health_insurance_expected_date DATE,
  pension_insurance_status      VARCHAR(20),
  pension_insurance_missing_reason VARCHAR(500),
  pension_insurance_expected_date DATE,
  employment_insurance_status   VARCHAR(20),
  employment_insurance_missing_reason VARCHAR(500),
  employment_insurance_expected_date DATE,
  version                       INT NOT NULL DEFAULT 0,
  created_at                    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                    DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag                  TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_worker_snapshot_version UNIQUE (contract_id, worker_id, snapshot_version),
  CONSTRAINT uk_worker_snapshot_tenant_id UNIQUE (tenant_id, id),
  CONSTRAINT fk_worker_snapshot_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE
);
CREATE INDEX idx_worker_snapshot_hash ON t_contract_compliance_worker_snapshot (snapshot_hash);
CREATE INDEX idx_worker_snapshot_worker ON t_contract_compliance_worker_snapshot (worker_id);

CREATE TABLE t_contract_compliance_worker_state (
  id                          BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                   VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id                 BIGINT NOT NULL,
  worker_id                   BIGINT NOT NULL,
  current_snapshot_id         BIGINT,
  current_snapshot_version    INT,
  version                     INT NOT NULL DEFAULT 0,
  created_at                  DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                  DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag                TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_worker_state_contract_worker UNIQUE (contract_id, worker_id),
  CONSTRAINT fk_worker_state_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE,
  CONSTRAINT fk_worker_state_snapshot FOREIGN KEY (current_snapshot_id) REFERENCES t_contract_compliance_worker_snapshot(id)
    ON DELETE SET NULL
);

CREATE TABLE t_compliance_snapshot_operation (
  id                            BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                     VARCHAR(100) NOT NULL DEFAULT 'default',
  operation_id                  VARCHAR(64) NOT NULL,
  scope_type                    VARCHAR(20) NOT NULL,
  contract_id                   BIGINT NOT NULL,
  worker_id                     BIGINT,
  expected_version              INT,
  resulting_snapshot_id         BIGINT,
  resulting_worker_snapshot_id  BIGINT,
  request_hash                  VARCHAR(64),
  status                        VARCHAR(20) NOT NULL DEFAULT 'SUCCEEDED',
  version                       INT NOT NULL DEFAULT 0,
  created_at                    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                    DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag                  TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_snapshot_operation UNIQUE (operation_id),
  CONSTRAINT fk_snapshot_operation_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE
);
CREATE INDEX idx_snapshot_operation_contract ON t_compliance_snapshot_operation (contract_id, scope_type);

CREATE TABLE t_compliance_work_calendar (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id           BIGINT NOT NULL,
  worker_id             BIGINT,
  event_id              VARCHAR(64) NOT NULL,
  event_type            VARCHAR(20) NOT NULL DEFAULT 'CREATED',
  supersedes_event_id   VARCHAR(64),
  correction_reason     VARCHAR(500),
  actor_user_id         BIGINT,
  occurred_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  effective_from        DATE,
  effective_to          DATE,
  work_day_code         VARCHAR(30),
  holiday_calendar_code VARCHAR(30),
  excluded_date         DATE,
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_compliance_work_calendar_event UNIQUE (event_id),
  CONSTRAINT fk_work_calendar_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE
);
CREATE INDEX idx_work_calendar_contract ON t_compliance_work_calendar (contract_id, effective_from);

CREATE TABLE t_compliance_break_detail (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id           BIGINT NOT NULL,
  worker_id             BIGINT,
  event_id              VARCHAR(64) NOT NULL,
  event_type            VARCHAR(20) NOT NULL DEFAULT 'CREATED',
  supersedes_event_id   VARCHAR(64),
  correction_reason     VARCHAR(500),
  actor_user_id         BIGINT,
  occurred_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  effective_from        DATE,
  effective_to          DATE,
  break_no              INT NOT NULL,
  start_offset_minute   INT NOT NULL,
  end_offset_minute     INT NOT NULL,
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_compliance_break_detail_event UNIQUE (event_id),
  CONSTRAINT chk_break_detail_offset CHECK (start_offset_minute >= 0 AND end_offset_minute > start_offset_minute),
  CONSTRAINT fk_break_detail_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE
);
CREATE INDEX idx_break_detail_contract ON t_compliance_break_detail (contract_id, effective_from);

CREATE TABLE t_compliance_complaint_history (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id           BIGINT NOT NULL,
  worker_id             BIGINT,
  event_id              VARCHAR(64) NOT NULL,
  event_type            VARCHAR(20) NOT NULL DEFAULT 'CREATED',
  supersedes_event_id   VARCHAR(64),
  correction_reason     VARCHAR(500),
  actor_user_id         BIGINT,
  occurred_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  effective_from        DATE,
  effective_to          DATE,
  case_id               VARCHAR(64),
  complaint_type        VARCHAR(20),
  received_at           DATE,
  content               CLOB,
  action                CLOB,
  resolution            CLOB,
  notified_at           DATE,
  processed_on          DATE,
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_compliance_complaint_event UNIQUE (event_id),
  CONSTRAINT uk_complaint_supersedes UNIQUE (supersedes_event_id),
  CONSTRAINT fk_complaint_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE RESTRICT
);
CREATE INDEX idx_complaint_contract ON t_compliance_complaint_history (contract_id, received_at);

CREATE TABLE t_employment_stability_history (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id           BIGINT NOT NULL,
  worker_id             BIGINT,
  event_id              VARCHAR(64) NOT NULL,
  event_type            VARCHAR(20) NOT NULL DEFAULT 'CREATED',
  supersedes_event_id   VARCHAR(64),
  correction_reason     VARCHAR(500),
  actor_user_id         BIGINT,
  occurred_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  effective_from        DATE,
  effective_to          DATE,
  request_at            DATE,
  request_method        VARCHAR(100),
  response_at           DATE,
  response_content      CLOB,
  action                CLOB,
  outcome               VARCHAR(100),
  record_kind           VARCHAR(20),
  hearing_on            DATE,
  hearing_content       CLOB,
  measure_type          VARCHAR(40),
  implemented_on        DATE,
  client_accepted       TINYINT,
  expected_period_band  VARCHAR(1),
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_employment_stability_event UNIQUE (event_id),
  CONSTRAINT uk_employment_stability_supersedes UNIQUE (supersedes_event_id),
  CONSTRAINT fk_employment_stability_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE RESTRICT
);
CREATE INDEX idx_employment_stability_contract ON t_employment_stability_history (contract_id, request_at);

CREATE TABLE t_training_history (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id           BIGINT,
  worker_id             BIGINT,
  event_id              VARCHAR(64) NOT NULL,
  event_type            VARCHAR(20) NOT NULL DEFAULT 'CREATED',
  supersedes_event_id   VARCHAR(64),
  correction_reason     VARCHAR(500),
  actor_user_id         BIGINT,
  occurred_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  effective_from        DATE,
  effective_to          DATE,
  training_date         DATE,
  minutes               INT,
  content               CLOB,
  started_at            DATETIME,
  ended_at              DATETIME,
  method                VARCHAR(20),
  paid_flag             TINYINT,
  free_flag             TINYINT,
  category              VARCHAR(30),
  at_hiring_flag        TINYINT,
  course_id             BIGINT,
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_training_event UNIQUE (event_id),
  CONSTRAINT uk_training_supersedes UNIQUE (supersedes_event_id),
  CONSTRAINT fk_training_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE RESTRICT
);
CREATE INDEX idx_training_contract ON t_training_history (contract_id, training_date);

CREATE TABLE t_career_consulting_history (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id           BIGINT,
  worker_id             BIGINT,
  event_id              VARCHAR(64) NOT NULL,
  event_type            VARCHAR(20) NOT NULL DEFAULT 'CREATED',
  supersedes_event_id   VARCHAR(64),
  correction_reason     VARCHAR(500),
  actor_user_id         BIGINT,
  occurred_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  effective_from        DATE,
  effective_to          DATE,
  consulting_date       DATE,
  content               CLOB,
  requested_on          DATE,
  consultant_name       VARCHAR(100),
  method                VARCHAR(50),
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_career_consulting_event UNIQUE (event_id),
  CONSTRAINT uk_career_consulting_supersedes UNIQUE (supersedes_event_id),
  CONSTRAINT fk_career_consulting_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE RESTRICT
);
CREATE INDEX idx_career_consulting_contract ON t_career_consulting_history (contract_id, consulting_date);

CREATE TABLE t_planned_introduction_terms (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id           BIGINT NOT NULL,
  worker_id             BIGINT,
  event_id              VARCHAR(64) NOT NULL,
  event_type            VARCHAR(20) NOT NULL DEFAULT 'CREATED',
  supersedes_event_id   VARCHAR(64),
  correction_reason     VARCHAR(500),
  actor_user_id         BIGINT,
  occurred_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  effective_from        DATE,
  effective_to          DATE,
  contract_period_from  DATE,
  contract_period_to    DATE,
  renewal_rule          VARCHAR(100),
  renewal_limit         INT,
  work_change_scope     VARCHAR(500),
  trial_period          VARCHAR(200),
  wage_detail           VARCHAR(500),
  insurance_detail      VARCHAR(500),
  smoking_measure       VARCHAR(500),
  employer_name         VARCHAR(200),
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_planned_introduction_terms_event UNIQUE (event_id),
  CONSTRAINT fk_planned_terms_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE
);
CREATE INDEX idx_planned_terms_contract ON t_planned_introduction_terms (contract_id, effective_from);

CREATE TABLE t_planned_introduction_history (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id           BIGINT NOT NULL,
  worker_id             BIGINT,
  event_id              VARCHAR(64) NOT NULL,
  event_type            VARCHAR(20) NOT NULL DEFAULT 'CREATED',
  supersedes_event_id   VARCHAR(64),
  correction_reason     VARCHAR(500),
  actor_user_id         BIGINT,
  occurred_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  effective_from        DATE,
  effective_to          DATE,
  introduction_date     DATE,
  outcome               VARCHAR(30),
  reason                CLOB,
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_planned_introduction_event UNIQUE (event_id),
  CONSTRAINT fk_planned_introduction_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE
);
CREATE INDEX idx_planned_introduction_contract ON t_planned_introduction_history (contract_id, introduction_date);

CREATE TABLE t_direct_hire_dispute_history (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id           BIGINT NOT NULL,
  worker_id             BIGINT,
  event_id              VARCHAR(64) NOT NULL,
  event_type            VARCHAR(20) NOT NULL DEFAULT 'CREATED',
  supersedes_event_id   VARCHAR(64),
  correction_reason     VARCHAR(500),
  actor_user_id         BIGINT,
  occurred_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  effective_from        DATE,
  effective_to          DATE,
  measure               VARCHAR(500),
  fee_detail            VARCHAR(500),
  request_method        VARCHAR(200),
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_direct_hire_dispute_event UNIQUE (event_id),
  CONSTRAINT fk_direct_hire_dispute_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE
);
CREATE INDEX idx_direct_hire_dispute_contract ON t_direct_hire_dispute_history (contract_id, effective_from);

CREATE TABLE t_notification_difference_history (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id           BIGINT NOT NULL,
  worker_id             BIGINT,
  event_id              VARCHAR(64) NOT NULL,
  event_type            VARCHAR(20) NOT NULL DEFAULT 'CREATED',
  supersedes_event_id   VARCHAR(64),
  correction_reason     VARCHAR(500),
  actor_user_id         BIGINT,
  occurred_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  effective_from        DATE,
  effective_to          DATE,
  difference_type       VARCHAR(50),
  contract_snapshot_id  BIGINT,
  notice_snapshot_id    BIGINT,
  difference_detail     CLOB,
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_notification_difference_event UNIQUE (event_id),
  CONSTRAINT fk_notification_difference_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE
);
CREATE INDEX idx_notification_difference_contract ON t_notification_difference_history (contract_id, occurred_at);

CREATE TABLE t_ledger_work_snapshot (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id           BIGINT NOT NULL,
  worker_id             BIGINT,
  event_id              VARCHAR(64) NOT NULL,
  event_type            VARCHAR(20) NOT NULL DEFAULT 'CREATED',
  supersedes_event_id   VARCHAR(64),
  correction_reason     VARCHAR(500),
  actor_user_id         BIGINT,
  occurred_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  effective_from        DATE,
  effective_to          DATE,
  work_month            DATE,
  work_days             INT,
  work_hours            INT,
  overtime_hours        INT,
  absence_days          INT,
  gross_amount          DECIMAL(14,2),
  closed_at             DATETIME,
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_ledger_work_event UNIQUE (event_id),
  CONSTRAINT fk_ledger_work_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE
);
CREATE INDEX idx_ledger_work_contract ON t_ledger_work_snapshot (contract_id, work_month);

CREATE TABLE t_compliance_finding (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id           BIGINT NOT NULL,
  code                  VARCHAR(80) NOT NULL,
  severity              VARCHAR(20) NOT NULL DEFAULT 'WARNING',
  status                VARCHAR(30) NOT NULL DEFAULT 'OPEN',
  condition_fingerprint VARCHAR(128) NOT NULL,
  detected_at           DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  due_date              DATE,
  acknowledged_by      BIGINT,
  acknowledged_at       DATETIME,
  resolution_note       VARCHAR(2000),
  evidence_document_id  BIGINT,
  exception_expires_at  DATETIME,
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_compliance_finding UNIQUE (contract_id, code, condition_fingerprint),
  CONSTRAINT fk_finding_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE CASCADE
);
CREATE INDEX idx_finding_status_due ON t_compliance_finding (status, due_date);
CREATE INDEX idx_finding_contract ON t_compliance_finding (contract_id, detected_at);

CREATE TABLE t_document_delivery (
  id                       BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id              BIGINT,
  document_id              BIGINT NOT NULL,
  document_type            VARCHAR(50),
  template_version         VARCHAR(50),
  effective_from           DATE,
  effective_to             DATE,
  snapshot_hash            VARCHAR(64),
  recipient_contact_id     BIGINT,
  recipient_name_snapshot  VARCHAR(200),
  recipient_email_snapshot VARCHAR(255),
  delivery_method          VARCHAR(30) NOT NULL,
  recipient_wish_confirmed_flag TINYINT,
  recipient_wish_confirmed_date DATE,
  delivery_status          VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  delivered_at             DATETIME,
  confirmed_at             DATETIME,
  confirmation_note        VARCHAR(1000),
  idempotency_key          VARCHAR(200),
  version                  INT NOT NULL DEFAULT 0,
  created_at               DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at               DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag             TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_document_delivery_idempotency UNIQUE (tenant_id, idempotency_key),
  CONSTRAINT fk_delivery_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON DELETE SET NULL
);
CREATE INDEX idx_delivery_document ON t_document_delivery (document_id, delivered_at);
CREATE INDEX idx_delivery_contract ON t_document_delivery (contract_id, delivered_at);
CREATE INDEX idx_delivery_confirmation ON t_document_delivery (confirmed_at);

-- T066/R19-P1-01 G2 gate schema（H2ではtriggerを省略し、MySQL V102で強制する）
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS mapping_version_id BIGINT;
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS mapping_version VARCHAR(50);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS mapping_hash CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS review_policy_hash CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS gate_evaluated_at TIMESTAMP(6);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS gate_snapshot_hash CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS profile_snapshot_id BIGINT;
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS profile_snapshot_hash CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS worker_snapshot_id BIGINT;
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS worker_snapshot_hash CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS workplace_id BIGINT;
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS render_input_hash CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS recipient_display_snapshot_hash CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS company_config_snapshot_hash CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS field_mask_policy_hash CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS render_engine_version VARCHAR(100);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS rendition_group_id VARCHAR(36);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS full_document_version_id BIGINT;
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS full_document_sha256 CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS mask_document_version_id BIGINT;
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS mask_document_sha256 CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS limited_document_version_id BIGINT;
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS limited_document_sha256 CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS delivery_business_key CHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS generation_state VARCHAR(20);
-- V248（#1023）: 台帳の記録・実績hashと保存期限
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS ledger_content_hash VARCHAR(64);
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS ledger_retention_due_date DATE;
CREATE UNIQUE INDEX IF NOT EXISTS uk_delivery_business_key ON t_document_delivery(tenant_id, delivery_business_key);
CREATE INDEX IF NOT EXISTS idx_delivery_mapping_version ON t_document_delivery(tenant_id, mapping_version_id);
CREATE INDEX IF NOT EXISTS idx_delivery_gate_evaluated ON t_document_delivery(tenant_id, gate_evaluated_at);
CREATE INDEX IF NOT EXISTS idx_delivery_rendition_group ON t_document_delivery(tenant_id, rendition_group_id);

CREATE TABLE IF NOT EXISTS m_compliance_mapping_version (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', mapping_code VARCHAR(100) NOT NULL,
  mapping_version VARCHAR(50) NOT NULL, mapping_hash CHAR(64) NOT NULL, review_policy_hash CHAR(64) NOT NULL,
  effective_from DATE NOT NULL, effective_to DATE, status VARCHAR(30) NOT NULL, active_slot TINYINT, future_slot TINYINT,
  activated_at TIMESTAMP(6), activated_by BIGINT, version INT NOT NULL DEFAULT 0, created_by BIGINT,
  created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_by BIGINT, updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0, UNIQUE(tenant_id, mapping_version), UNIQUE(tenant_id, mapping_code, active_slot),
   UNIQUE(tenant_id, mapping_code, future_slot), UNIQUE(tenant_id, id), CHECK(status IN ('DRAFT','PROVISIONAL_REVIEWED','ACTIVE','SUPERSEDED')),
   CHECK((status = 'ACTIVE' AND active_slot = 1) OR (status <> 'ACTIVE' AND active_slot IS NULL)), CHECK(future_slot IS NULL OR future_slot = 1)
);
CREATE INDEX IF NOT EXISTS idx_g2_mapping_effective ON m_compliance_mapping_version(tenant_id, mapping_code, status, effective_from, effective_to);

CREATE TABLE IF NOT EXISTS m_compliance_mapping_source (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', mapping_id BIGINT NOT NULL,
  source_code VARCHAR(100) NOT NULL, source_url VARCHAR(1000) NOT NULL, source_version VARCHAR(100) NOT NULL,
  confirmed_on DATE NOT NULL, effective_from DATE NOT NULL, effective_to DATE, created_by BIGINT,
  created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_by BIGINT, updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
   deleted_flag TINYINT NOT NULL DEFAULT 0, UNIQUE(tenant_id, mapping_id, source_code), UNIQUE(tenant_id, id),
   CONSTRAINT fk_g2_source_mapping FOREIGN KEY (tenant_id, mapping_id) REFERENCES m_compliance_mapping_version(tenant_id, id)
);
CREATE INDEX IF NOT EXISTS idx_g2_mapping_source_lookup ON m_compliance_mapping_source(tenant_id, source_code, confirmed_on);

CREATE TABLE IF NOT EXISTS m_compliance_external_reviewer_type (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', type_code VARCHAR(100) NOT NULL,
  display_name VARCHAR(200) NOT NULL, description VARCHAR(1000), credential_label VARCHAR(200) NOT NULL,
  credential_required TINYINT NOT NULL DEFAULT 0, enabled TINYINT NOT NULL DEFAULT 1, sort_order INT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0, created_by BIGINT, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_by BIGINT,
  updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE(tenant_id, type_code), UNIQUE(tenant_id, id), CHECK(credential_required IN (0,1)), CHECK(enabled IN (0,1))
);
-- V102_3: dynamic policy列（§8 NULL=UNCONFIGURED）
ALTER TABLE m_compliance_external_reviewer_type ADD COLUMN IF NOT EXISTS qualification_verification_required TINYINT NULL;
ALTER TABLE m_compliance_external_reviewer_type ADD COLUMN IF NOT EXISTS active_status_verification_required TINYINT NULL;
ALTER TABLE m_compliance_external_reviewer_type ADD COLUMN IF NOT EXISTS verification_source_id BIGINT NULL;
ALTER TABLE m_compliance_external_reviewer_type ADD COLUMN IF NOT EXISTS verification_method_id BIGINT NULL;
ALTER TABLE m_compliance_external_reviewer_type ADD COLUMN IF NOT EXISTS max_age_days INT NULL;
ALTER TABLE m_compliance_external_reviewer_type ADD COLUMN IF NOT EXISTS effective_from DATE NULL;
ALTER TABLE m_compliance_external_reviewer_type ADD COLUMN IF NOT EXISTS effective_to DATE NULL;
CREATE TABLE IF NOT EXISTS m_compliance_verification_source (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  source_code VARCHAR(50) NOT NULL, source_name VARCHAR(200) NOT NULL, official_url VARCHAR(1000),
  enabled TINYINT NOT NULL DEFAULT 1, effective_from DATE, effective_to DATE, sort_order INT NOT NULL DEFAULT 0,
  created_by BIGINT, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_by BIGINT,
  updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE(tenant_id, source_code), UNIQUE(tenant_id, id), CHECK(enabled IN (0,1))
);
CREATE TABLE IF NOT EXISTS m_compliance_verification_method (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  method_code VARCHAR(50) NOT NULL, method_name VARCHAR(200) NOT NULL, description VARCHAR(1000),
  enabled TINYINT NOT NULL DEFAULT 1, effective_from DATE, effective_to DATE, sort_order INT NOT NULL DEFAULT 0,
  created_by BIGINT, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_by BIGINT,
  updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE(tenant_id, method_code), UNIQUE(tenant_id, id), CHECK(enabled IN (0,1))
);
CREATE INDEX IF NOT EXISTS idx_g2_reviewer_type_enabled ON m_compliance_external_reviewer_type(tenant_id, enabled, sort_order);

CREATE TABLE IF NOT EXISTS m_compliance_mapping_review_requirement_group (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', mapping_id BIGINT NOT NULL,
  requirement_group_code VARCHAR(100) NOT NULL, display_name VARCHAR(200) NOT NULL, minimum_distinct_reviewers INT NOT NULL,
  sort_order INT NOT NULL DEFAULT 0, version INT NOT NULL DEFAULT 0, created_by BIGINT, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT, updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0,
   UNIQUE(tenant_id, mapping_id, requirement_group_code), UNIQUE(tenant_id, id), CHECK(minimum_distinct_reviewers >= 1),
   CONSTRAINT fk_g2_review_group_mapping FOREIGN KEY (tenant_id, mapping_id) REFERENCES m_compliance_mapping_version(tenant_id, id)
);
CREATE INDEX IF NOT EXISTS idx_g2_review_group_mapping ON m_compliance_mapping_review_requirement_group(tenant_id, mapping_id, sort_order);

CREATE TABLE IF NOT EXISTS m_compliance_mapping_review_requirement_type (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', requirement_group_id BIGINT NOT NULL,
  reviewer_type_id BIGINT NOT NULL, reviewer_type_code_snapshot VARCHAR(100) NOT NULL, reviewer_type_name_snapshot VARCHAR(200) NOT NULL,
  credential_label_snapshot VARCHAR(200) NOT NULL, credential_required_snapshot TINYINT NOT NULL, created_by BIGINT,
  created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_by BIGINT, updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
   deleted_flag TINYINT NOT NULL DEFAULT 0, UNIQUE(tenant_id, requirement_group_id, reviewer_type_id), UNIQUE(tenant_id, id),
   CONSTRAINT fk_g2_review_type_group FOREIGN KEY (tenant_id, requirement_group_id) REFERENCES m_compliance_mapping_review_requirement_group(tenant_id, id),
   CONSTRAINT fk_g2_review_type_reviewer FOREIGN KEY (tenant_id, reviewer_type_id) REFERENCES m_compliance_external_reviewer_type(tenant_id, id)
);
-- V102_3: frozen snapshot列（freeze時確定・§8）
ALTER TABLE m_compliance_mapping_review_requirement_type ADD COLUMN IF NOT EXISTS qualification_verification_required_snapshot TINYINT NOT NULL DEFAULT 0;
ALTER TABLE m_compliance_mapping_review_requirement_type ADD COLUMN IF NOT EXISTS active_status_verification_required_snapshot TINYINT NOT NULL DEFAULT 0;
CREATE INDEX IF NOT EXISTS idx_g2_review_type_reviewer ON m_compliance_mapping_review_requirement_type(tenant_id, reviewer_type_id);

CREATE TABLE IF NOT EXISTS t_compliance_responsible_assignment (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', workplace_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
   role_code VARCHAR(40) NOT NULL DEFAULT 'COMPLIANCE_RESPONSIBLE', effective_from TIMESTAMP(6) NOT NULL, effective_to TIMESTAMP(6), active_slot TINYINT,
  assigned_by BIGINT NOT NULL, ended_by BIGINT, end_reason VARCHAR(500), version INT NOT NULL DEFAULT 0,
  created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE(tenant_id, workplace_id, active_slot), UNIQUE(tenant_id, id), CHECK(role_code = 'COMPLIANCE_RESPONSIBLE'),
  CHECK(effective_to IS NULL OR effective_from < effective_to),
   CHECK((effective_to IS NULL AND active_slot = 1 AND ended_by IS NULL AND end_reason IS NULL) OR (effective_to IS NOT NULL AND active_slot IS NULL AND ended_by IS NOT NULL AND end_reason IS NOT NULL)),
   CONSTRAINT fk_g2_assignment_workplace FOREIGN KEY (tenant_id, workplace_id) REFERENCES m_workplace(tenant_id, id)
);
CREATE INDEX IF NOT EXISTS idx_g2_assignment_period ON t_compliance_responsible_assignment(tenant_id, workplace_id, effective_from, effective_to);
CREATE INDEX IF NOT EXISTS idx_g2_assignment_user_period ON t_compliance_responsible_assignment(tenant_id, user_id, effective_from, effective_to);

CREATE TABLE IF NOT EXISTS t_compliance_mapping_approval_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', mapping_id BIGINT NOT NULL,
  mapping_version VARCHAR(50) NOT NULL, mapping_hash CHAR(64) NOT NULL, review_policy_hash CHAR(64) NOT NULL, assignment_id BIGINT NOT NULL,
  workplace_id_snapshot BIGINT NOT NULL, actor_id BIGINT NOT NULL, actor_display_name_snapshot VARCHAR(200) NOT NULL, actor_role_snapshot VARCHAR(50) NOT NULL,
  action VARCHAR(20) NOT NULL, event_chain_id VARCHAR(36) NOT NULL, target_event_id BIGINT, supersedes_event_id BIGINT, occurred_at TIMESTAMP(6) NOT NULL,
  reason VARCHAR(1000), evidence_document_id BIGINT, evidence_document_version_id BIGINT, evidence_document_version VARCHAR(100), evidence_document_hash CHAR(64), evidence_scan_status VARCHAR(30),
   operation_id VARCHAR(36) NOT NULL, correlation_id VARCHAR(100) NOT NULL, idempotency_key VARCHAR(200) NOT NULL, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
   UNIQUE(tenant_id, idempotency_key), UNIQUE(tenant_id, id), CHECK(action IN ('APPROVE','REJECT','REVOKE')),
   CONSTRAINT fk_g2_approval_mapping FOREIGN KEY (tenant_id, mapping_id) REFERENCES m_compliance_mapping_version(tenant_id, id),
   CONSTRAINT fk_g2_approval_assignment FOREIGN KEY (tenant_id, assignment_id) REFERENCES t_compliance_responsible_assignment(tenant_id, id),
   CONSTRAINT fk_g2_approval_workplace FOREIGN KEY (tenant_id, workplace_id_snapshot) REFERENCES m_workplace(tenant_id, id),
   CONSTRAINT fk_g2_approval_target FOREIGN KEY (tenant_id, target_event_id) REFERENCES t_compliance_mapping_approval_event(tenant_id, id),
   CONSTRAINT fk_g2_approval_supersedes FOREIGN KEY (tenant_id, supersedes_event_id) REFERENCES t_compliance_mapping_approval_event(tenant_id, id)
);
CREATE INDEX IF NOT EXISTS idx_g2_approval_scope ON t_compliance_mapping_approval_event(tenant_id, mapping_id, workplace_id_snapshot, assignment_id, occurred_at, id);
CREATE INDEX IF NOT EXISTS idx_g2_approval_chain ON t_compliance_mapping_approval_event(tenant_id, event_chain_id, occurred_at, id);

CREATE TABLE IF NOT EXISTS t_compliance_external_review_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', mapping_id BIGINT NOT NULL, mapping_version VARCHAR(50) NOT NULL,
  mapping_hash CHAR(64) NOT NULL, review_policy_hash CHAR(64) NOT NULL, requirement_group_id BIGINT NOT NULL, requirement_group_code_snapshot VARCHAR(100) NOT NULL,
  reviewer_type_id BIGINT NOT NULL, reviewer_type_code_snapshot VARCHAR(100) NOT NULL, reviewer_type_name_snapshot VARCHAR(200) NOT NULL,
  reviewer_name_snapshot VARCHAR(200) NOT NULL, organization_snapshot VARCHAR(255), credential_snapshot_encrypted CLOB, credential_key_version VARCHAR(64),
  credential_cipher_format VARCHAR(20), credential_masked_snapshot VARCHAR(255), reviewer_identity_hash CHAR(64) NOT NULL, action VARCHAR(20) NOT NULL,
  review_chain_id VARCHAR(36) NOT NULL, target_event_id BIGINT, supersedes_event_id BIGINT, reviewed_at TIMESTAMP(6) NOT NULL, valid_until TIMESTAMP(6), recorded_at TIMESTAMP(6) NOT NULL,
  evidence_document_id BIGINT, evidence_document_version_id BIGINT, evidence_document_version VARCHAR(100), evidence_document_hash CHAR(64), recorded_by BIGINT NOT NULL,
  operation_id VARCHAR(36) NOT NULL, correlation_id VARCHAR(100) NOT NULL, idempotency_key VARCHAR(200) NOT NULL, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
   UNIQUE(tenant_id, idempotency_key), UNIQUE(tenant_id, id), CHECK(action IN ('SUBMITTED','APPROVED','REJECTED','REVOKED')),
   CONSTRAINT fk_g2_external_mapping FOREIGN KEY (tenant_id, mapping_id) REFERENCES m_compliance_mapping_version(tenant_id, id),
   CONSTRAINT fk_g2_external_group FOREIGN KEY (tenant_id, requirement_group_id) REFERENCES m_compliance_mapping_review_requirement_group(tenant_id, id),
   CONSTRAINT fk_g2_external_reviewer_type FOREIGN KEY (tenant_id, reviewer_type_id) REFERENCES m_compliance_external_reviewer_type(tenant_id, id),
   CONSTRAINT fk_g2_external_target FOREIGN KEY (tenant_id, target_event_id) REFERENCES t_compliance_external_review_event(tenant_id, id),
   CONSTRAINT fk_g2_external_supersedes FOREIGN KEY (tenant_id, supersedes_event_id) REFERENCES t_compliance_external_review_event(tenant_id, id),
   CHECK((credential_snapshot_encrypted IS NULL AND credential_key_version IS NULL AND credential_cipher_format IS NULL AND credential_masked_snapshot IS NULL) OR (credential_snapshot_encrypted IS NOT NULL AND credential_key_version IS NOT NULL AND credential_cipher_format IS NOT NULL AND credential_masked_snapshot IS NOT NULL))
);
CREATE INDEX IF NOT EXISTS idx_g2_external_review_scope ON t_compliance_external_review_event(tenant_id, mapping_id, requirement_group_id, reviewer_identity_hash, recorded_at, id);
CREATE INDEX IF NOT EXISTS idx_g2_external_review_chain ON t_compliance_external_review_event(tenant_id, review_chain_id, recorded_at, id);

CREATE TABLE IF NOT EXISTS t_compliance_mapping_status_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', mapping_id BIGINT NOT NULL, mapping_version VARCHAR(50) NOT NULL,
  mapping_hash CHAR(64) NOT NULL, review_policy_hash CHAR(64) NOT NULL, before_status VARCHAR(30), after_status VARCHAR(30) NOT NULL,
  actor_id BIGINT NOT NULL, actor_display_name_snapshot VARCHAR(200) NOT NULL, actor_role_snapshot VARCHAR(50) NOT NULL, occurred_at TIMESTAMP(6) NOT NULL,
  expected_version INT NOT NULL, gate_snapshot_hash CHAR(64), operation_id VARCHAR(36) NOT NULL, correlation_id VARCHAR(100) NOT NULL, reason VARCHAR(1000),
   created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, UNIQUE(tenant_id, id), CHECK(after_status IN ('DRAFT','PROVISIONAL_REVIEWED','ACTIVE','SUPERSEDED')),
   CONSTRAINT fk_g2_status_mapping FOREIGN KEY (tenant_id, mapping_id) REFERENCES m_compliance_mapping_version(tenant_id, id)
);
CREATE INDEX IF NOT EXISTS idx_g2_status_mapping ON t_compliance_mapping_status_event(tenant_id, mapping_id, occurred_at, id);
CREATE INDEX IF NOT EXISTS idx_g2_status_correlation ON t_compliance_mapping_status_event(tenant_id, correlation_id);

CREATE TABLE IF NOT EXISTS t_compliance_operation_ledger (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', operation_id VARCHAR(36) NOT NULL,
  operation_type VARCHAR(60) NOT NULL, idempotency_key VARCHAR(200) NOT NULL, request_hash CHAR(64) NOT NULL, state VARCHAR(20) NOT NULL,
  retryable_flag TINYINT NOT NULL DEFAULT 0, attempt_count INT NOT NULL DEFAULT 1, started_at TIMESTAMP(6) NOT NULL, lease_until TIMESTAMP(6), finished_at TIMESTAMP(6),
  result_reference_type VARCHAR(80), result_reference_id BIGINT, result_reference_version VARCHAR(100), result_summary_canonical CLOB, result_http_status INT,
  result_hash CHAR(64), failure_code VARCHAR(100), correlation_id VARCHAR(100) NOT NULL, expires_at TIMESTAMP(6), version INT NOT NULL DEFAULT 0,
  created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE(tenant_id, operation_type, idempotency_key), UNIQUE(tenant_id, operation_id), CHECK(state IN ('PROCESSING','SUCCEEDED','FAILED')), CHECK(retryable_flag IN (0,1)),
  CHECK((state = 'SUCCEEDED' AND finished_at IS NOT NULL AND failure_code IS NULL
      AND result_summary_canonical IS NOT NULL AND result_http_status IS NOT NULL AND result_hash IS NOT NULL)
    OR (state = 'PROCESSING' AND finished_at IS NULL AND failure_code IS NULL
      AND result_reference_type IS NULL AND result_reference_id IS NULL AND result_reference_version IS NULL
      AND result_summary_canonical IS NULL AND result_http_status IS NULL AND result_hash IS NULL)
    OR (state = 'FAILED' AND finished_at IS NOT NULL AND failure_code IS NOT NULL
      AND result_reference_type IS NULL AND result_reference_id IS NULL AND result_reference_version IS NULL
      AND result_summary_canonical IS NULL AND result_http_status IS NULL AND result_hash IS NULL))
);
CREATE INDEX IF NOT EXISTS idx_g2_operation_lease ON t_compliance_operation_ledger(tenant_id, state, lease_until);
CREATE INDEX IF NOT EXISTS idx_g2_operation_result ON t_compliance_operation_ledger(tenant_id, result_reference_type, result_reference_id);
-- R23-P1-01: reviewer subject / verification / adoption events (H2 mirror of V102_1)
CREATE TABLE IF NOT EXISTS t_compliance_external_reviewer_subject (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  subject_code VARCHAR(100) NOT NULL, display_name VARCHAR(200) NOT NULL, organization_name VARCHAR(200) NOT NULL,
  person_fingerprint_snapshot CHAR(64) NOT NULL, fingerprint_key_version VARCHAR(64) NOT NULL,
  created_by BIGINT, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_by BIGINT, updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0, UNIQUE(tenant_id, subject_code), UNIQUE(tenant_id, id),
  CHECK(CHAR_LENGTH(person_fingerprint_snapshot) = 64)
);
-- V102_3: subject×資格association（subject CREATE後に定義）
CREATE TABLE IF NOT EXISTS t_compliance_reviewer_qualification (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  reviewer_subject_id BIGINT NOT NULL, reviewer_type_id BIGINT NOT NULL,
  registration_identifier_masked_snapshot VARCHAR(255), registration_identifier_label VARCHAR(200),
  enabled TINYINT NOT NULL DEFAULT 1, created_by BIGINT, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
  updated_by BIGINT, updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE(tenant_id, reviewer_subject_id, reviewer_type_id), UNIQUE(tenant_id, id), CHECK(enabled IN (0,1)),
  CONSTRAINT fk_g2_qualification_subject FOREIGN KEY (tenant_id, reviewer_subject_id) REFERENCES t_compliance_external_reviewer_subject(tenant_id, id),
  CONSTRAINT fk_g2_qualification_type FOREIGN KEY (tenant_id, reviewer_type_id) REFERENCES m_compliance_external_reviewer_type(tenant_id, id)
);
CREATE TABLE IF NOT EXISTS t_compliance_external_reviewer_verification_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  reviewer_type_id BIGINT NOT NULL, reviewer_type_code_snapshot VARCHAR(100) NOT NULL, reviewer_type_name_snapshot VARCHAR(200) NOT NULL,
  reviewer_subject_id BIGINT NOT NULL, person_fingerprint_snapshot CHAR(64) NOT NULL, qualification_fingerprint_snapshot CHAR(64) NOT NULL,
  fingerprint_key_version VARCHAR(64) NOT NULL, verification_kind VARCHAR(20) NOT NULL, result VARCHAR(20) NOT NULL,
  method_code VARCHAR(50) NOT NULL, authority_source_code VARCHAR(50) NOT NULL, authority_source_name VARCHAR(200) NOT NULL,
  official_url_reference_snapshot VARCHAR(1000), registration_identifier_encrypted CLOB,
  registration_identifier_key_version VARCHAR(64), registration_identifier_cipher_format VARCHAR(20), registration_identifier_masked_snapshot VARCHAR(255),
  checked_at TIMESTAMP(6) NOT NULL, source_data_as_of TIMESTAMP(6), max_age_days_snapshot INT, valid_until TIMESTAMP(6), checked_by BIGINT NOT NULL,
  evidence_document_id BIGINT, evidence_document_version_id BIGINT, evidence_document_version VARCHAR(100), evidence_document_hash CHAR(64),
  review_policy_version VARCHAR(50), review_policy_hash CHAR(64), mapping_id BIGINT, mapping_version VARCHAR(50), mapping_hash CHAR(64),
  external_review_event_id BIGINT, external_review_chain_id VARCHAR(36), submitted_review_event_id BIGINT NOT NULL,
  revoked_verification_event_id BIGINT, supersedes_verification_event_id BIGINT,
  operation_id VARCHAR(36) NOT NULL, correlation_id VARCHAR(100) NOT NULL, idempotency_key VARCHAR(200) NOT NULL,
  created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
  UNIQUE(tenant_id, idempotency_key), UNIQUE(tenant_id, id),
  CHECK(verification_kind IN ('IDENTITY','QUALIFICATION','ACTIVE_STATUS','REVIEW_AUTHORSHIP')),
  CHECK(result IN ('VERIFIED','FAILED','INCONCLUSIVE','REVOKED')),
  CHECK(CHAR_LENGTH(person_fingerprint_snapshot) = 64 AND CHAR_LENGTH(qualification_fingerprint_snapshot) = 64),
  CHECK((registration_identifier_encrypted IS NULL AND registration_identifier_key_version IS NULL
      AND registration_identifier_cipher_format IS NULL AND registration_identifier_masked_snapshot IS NULL)
    OR (registration_identifier_encrypted IS NOT NULL AND registration_identifier_key_version IS NOT NULL
      AND registration_identifier_cipher_format IS NOT NULL AND registration_identifier_masked_snapshot IS NOT NULL)),
  CHECK((evidence_document_id IS NULL AND evidence_document_version_id IS NULL
      AND evidence_document_version IS NULL AND evidence_document_hash IS NULL)
    OR (evidence_document_id IS NOT NULL AND evidence_document_version_id IS NOT NULL
      AND evidence_document_version IS NOT NULL AND evidence_document_hash IS NOT NULL)),
  CHECK((result = 'REVOKED' AND revoked_verification_event_id IS NOT NULL)
    OR (result <> 'REVOKED' AND revoked_verification_event_id IS NULL)),
  CHECK((verification_kind = 'REVIEW_AUTHORSHIP'
      AND review_policy_version IS NOT NULL AND review_policy_hash IS NOT NULL
      AND mapping_id IS NOT NULL AND mapping_version IS NOT NULL AND mapping_hash IS NOT NULL
      AND external_review_event_id IS NOT NULL AND external_review_chain_id IS NOT NULL)
    OR (verification_kind <> 'REVIEW_AUTHORSHIP'
      AND review_policy_version IS NULL AND review_policy_hash IS NULL
      AND mapping_id IS NULL AND mapping_version IS NULL AND mapping_hash IS NULL
      AND external_review_event_id IS NULL AND external_review_chain_id IS NULL)),
  CONSTRAINT fk_g2_verification_subject FOREIGN KEY (tenant_id, reviewer_subject_id) REFERENCES t_compliance_external_reviewer_subject(tenant_id, id),
  CONSTRAINT fk_g2_verification_submitted FOREIGN KEY (tenant_id, submitted_review_event_id) REFERENCES t_compliance_external_review_event(tenant_id, id),
  CONSTRAINT fk_g2_verification_revoked FOREIGN KEY (tenant_id, revoked_verification_event_id) REFERENCES t_compliance_external_reviewer_verification_event(tenant_id, id),
  CONSTRAINT fk_g2_verification_supersedes FOREIGN KEY (tenant_id, supersedes_verification_event_id) REFERENCES t_compliance_external_reviewer_verification_event(tenant_id, id),
  CONSTRAINT fk_g2_verification_mapping FOREIGN KEY (tenant_id, mapping_id) REFERENCES m_compliance_mapping_version(tenant_id, id),
  CONSTRAINT fk_g2_verification_review FOREIGN KEY (tenant_id, external_review_event_id) REFERENCES t_compliance_external_review_event(tenant_id, id)
);
CREATE TABLE IF NOT EXISTS t_compliance_external_review_adoption_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  action VARCHAR(20) NOT NULL, review_chain_id VARCHAR(36) NOT NULL, submitted_review_event_id BIGINT NOT NULL, revoked_adoption_event_id BIGINT,
  identity_verification_event_id BIGINT, qualification_verification_event_id BIGINT, active_status_verification_event_id BIGINT,
  authorship_verification_event_id BIGINT, mapping_id BIGINT, mapping_version VARCHAR(50), mapping_hash CHAR(64),
  review_policy_version VARCHAR(50), review_policy_hash CHAR(64),
  evidence_document_id BIGINT, evidence_document_version_id BIGINT, evidence_document_version VARCHAR(100), evidence_document_hash CHAR(64),
  adopted_at TIMESTAMP(6) NOT NULL, adopted_by BIGINT NOT NULL,
  operation_id VARCHAR(36) NOT NULL, correlation_id VARCHAR(100) NOT NULL, idempotency_key VARCHAR(200) NOT NULL,
  created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
  -- V102_3 R23-R1-P1-01: 初回adoption一意化（APPROVED/REJECTEDのみ非NULLの生成列）
  first_slot BIGINT GENERATED ALWAYS AS (CASE WHEN action IN ('APPROVED','REJECTED') THEN submitted_review_event_id ELSE NULL END),
  UNIQUE(tenant_id, idempotency_key), UNIQUE(tenant_id, id), UNIQUE(tenant_id, first_slot),
  CHECK(action IN ('SUBMITTED','APPROVED','REJECTED','REVOKED')),
  CHECK((action = 'APPROVED'
      AND identity_verification_event_id IS NOT NULL AND authorship_verification_event_id IS NOT NULL
      AND mapping_id IS NOT NULL AND mapping_version IS NOT NULL AND mapping_hash IS NOT NULL
      AND review_policy_version IS NOT NULL AND review_policy_hash IS NOT NULL
      AND evidence_document_id IS NOT NULL AND evidence_document_version_id IS NOT NULL
      AND evidence_document_version IS NOT NULL AND evidence_document_hash IS NOT NULL)
    OR (action <> 'APPROVED'
      AND identity_verification_event_id IS NULL AND authorship_verification_event_id IS NULL
      AND mapping_id IS NULL AND mapping_version IS NULL AND mapping_hash IS NULL
      AND review_policy_version IS NULL AND review_policy_hash IS NULL
      AND evidence_document_id IS NULL AND evidence_document_version_id IS NULL
      AND evidence_document_version IS NULL AND evidence_document_hash IS NULL)),
  CHECK((action = 'REVOKED' AND revoked_adoption_event_id IS NOT NULL)
    OR (action <> 'REVOKED' AND revoked_adoption_event_id IS NULL)),
  CONSTRAINT fk_g2_adoption_submitted FOREIGN KEY (tenant_id, submitted_review_event_id) REFERENCES t_compliance_external_review_event(tenant_id, id),
  CONSTRAINT fk_g2_adoption_revoked FOREIGN KEY (tenant_id, revoked_adoption_event_id) REFERENCES t_compliance_external_review_adoption_event(tenant_id, id),
  CONSTRAINT fk_g2_adoption_identity FOREIGN KEY (tenant_id, identity_verification_event_id) REFERENCES t_compliance_external_reviewer_verification_event(tenant_id, id),
  CONSTRAINT fk_g2_adoption_qualification FOREIGN KEY (tenant_id, qualification_verification_event_id) REFERENCES t_compliance_external_reviewer_verification_event(tenant_id, id),
  CONSTRAINT fk_g2_adoption_active_status FOREIGN KEY (tenant_id, active_status_verification_event_id) REFERENCES t_compliance_external_reviewer_verification_event(tenant_id, id),
  CONSTRAINT fk_g2_adoption_authorship FOREIGN KEY (tenant_id, authorship_verification_event_id) REFERENCES t_compliance_external_reviewer_verification_event(tenant_id, id),
  CONSTRAINT fk_g2_adoption_mapping FOREIGN KEY (tenant_id, mapping_id) REFERENCES m_compliance_mapping_version(tenant_id, id)
);

-- V246（#1026）: 均等・均衡待遇（労使協定台帳・派遣先情報・説明記録・明示書）
CREATE TABLE IF NOT EXISTS m_labor_agreement (
  id                        BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                 VARCHAR(100) NOT NULL DEFAULT 'default',
  dispatch_office_id        BIGINT,
  target_scope              CLOB,
  valid_from                DATE NOT NULL,
  valid_to                  DATE NOT NULL,
  counterparty_type         VARCHAR(30) NOT NULL,
  counterparty_name         VARCHAR(200),
  concluded_date            DATE,
  notified_date             DATE,
  notification_method       VARCHAR(500),
  general_wage_fiscal_year  INT,
  concluded_wage_fiscal_year INT,
  document_id               BIGINT,
  agreement_file_name       VARCHAR(255),
  status                    VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  version                   INT NOT NULL DEFAULT 0,
  created_at                DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag              TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_labor_agreement_period CHECK (valid_from <= valid_to),
  CONSTRAINT chk_labor_agreement_counterparty
    CHECK (counterparty_type IN ('MAJORITY_UNION', 'MAJORITY_REPRESENTATIVE')),
  CONSTRAINT chk_labor_agreement_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
);

-- V278（#1519）: 労使協定の一般賃金の年度ごとの確認
CREATE TABLE IF NOT EXISTS t_labor_agreement_wage_check (
  id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id           VARCHAR(100) NOT NULL DEFAULT 'default',
  labor_agreement_id  BIGINT NOT NULL,
  fiscal_year         INT NOT NULL,
  confirmed_date      DATE NOT NULL,
  confirmed_by        BIGINT,
  result              VARCHAR(20) NOT NULL,
  document_id         BIGINT,
  file_name           VARCHAR(255),
  created_at          DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at          DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag        TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_labor_agreement_wage_check_result CHECK (result IN ('EQUAL_OR_ABOVE', 'BELOW'))
);
CREATE TABLE IF NOT EXISTS t_client_treatment_info (
  id               BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id        VARCHAR(100) NOT NULL DEFAULT 'default',
  contract_id      BIGINT NOT NULL,
  treatment_scheme VARCHAR(30) NOT NULL,
  received_date    DATE NOT NULL,
  summary          CLOB,
  document_id      BIGINT,
  file_name        VARCHAR(255),
  created_at       DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at       DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag     TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_client_treatment_scheme
    CHECK (treatment_scheme IN ('LABOR_AGREEMENT', 'CLIENT_EQUAL_BALANCED'))
);
CREATE TABLE IF NOT EXISTS t_treatment_explanation_history (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  engineer_id           BIGINT NOT NULL,
  contract_id           BIGINT,
  requested_date        DATE NOT NULL,
  explained_date        DATE,
  explainer_name        VARCHAR(200),
  content               CLOB,
  material_document_id  BIGINT,
  material_file_name    VARCHAR(255),
  correction_of_id      BIGINT,
  correction_reason     VARCHAR(500),
  recorded_by           BIGINT,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_treatment_explanation_correction UNIQUE (correction_of_id)
);
ALTER TABLE t_contract_compliance_profile ADD COLUMN IF NOT EXISTS labor_agreement_id BIGINT;
ALTER TABLE t_contract_compliance_snapshot ADD COLUMN IF NOT EXISTS labor_agreement_id BIGINT;
ALTER TABLE t_contract_compliance_snapshot ADD COLUMN IF NOT EXISTS labor_agreement_valid_to DATE;
ALTER TABLE t_engineer_dispatch_employment ADD COLUMN IF NOT EXISTS salary_raise_flag TINYINT;
ALTER TABLE t_engineer_dispatch_employment ADD COLUMN IF NOT EXISTS retirement_allowance_flag TINYINT;
ALTER TABLE t_engineer_dispatch_employment ADD COLUMN IF NOT EXISTS bonus_flag TINYINT;
ALTER TABLE t_engineer_dispatch_employment ADD COLUMN IF NOT EXISTS wage_determination_detail VARCHAR(1000);
ALTER TABLE t_engineer_dispatch_employment ADD COLUMN IF NOT EXISTS leave_detail VARCHAR(1000);
ALTER TABLE t_engineer_dispatch_employment ADD COLUMN IF NOT EXISTS complaint_handling_detail VARCHAR(1000);
ALTER TABLE t_engineer_dispatch_employment ADD COLUMN IF NOT EXISTS explanation_contact_detail VARCHAR(500);
ALTER TABLE t_engineer_dispatch_employment ADD COLUMN IF NOT EXISTS agreement_target_flag TINYINT;
ALTER TABLE t_engineer_dispatch_employment ADD COLUMN IF NOT EXISTS labor_agreement_id BIGINT;
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS engineer_id BIGINT;

-- V249（#1027）: マージン率等の情報提供（賃金月次・確定snapshot）
CREATE TABLE IF NOT EXISTS t_dispatch_wage_monthly (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id     VARCHAR(100) NOT NULL DEFAULT 'default',
  engineer_id   BIGINT NOT NULL,
  contract_id   BIGINT,
  target_month  VARCHAR(7) NOT NULL,
  wage_amount   DECIMAL(14,2) NOT NULL,
  labor_hours   DECIMAL(10,2) NOT NULL DEFAULT 0,
  source        VARCHAR(20) NOT NULL,
  note          CLOB,
  import_key    VARCHAR(64),
  version       INT NOT NULL DEFAULT 0,
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_dispatch_wage_source CHECK (source IN ('CSV', 'MANUAL', 'FREEE')),
  CONSTRAINT chk_dispatch_wage_amount CHECK (wage_amount >= 0),
  CONSTRAINT chk_dispatch_wage_hours CHECK (labor_hours >= 0)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_dispatch_wage_import_key ON t_dispatch_wage_monthly(import_key);
CREATE TABLE IF NOT EXISTS t_dispatch_margin_snapshot (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default',
  dispatch_office_id    BIGINT NOT NULL,
  office_name           VARCHAR(200) NOT NULL,
  fiscal_year           INT NOT NULL,
  period_start_month    VARCHAR(7) NOT NULL,
  period_end_month      VARCHAR(7) NOT NULL,
  version_no            INT NOT NULL,
  no_result_flag        TINYINT NOT NULL DEFAULT 0,
  worker_count          INT NOT NULL DEFAULT 0,
  worker_count_as_of    DATE NOT NULL,
  worker_count_basis    VARCHAR(20) NOT NULL,
  client_count          INT NOT NULL DEFAULT 0,
  fee_total             DECIMAL(16,2) NOT NULL DEFAULT 0,
  wage_total            DECIMAL(16,2) NOT NULL DEFAULT 0,
  labor_hours_total     DECIMAL(12,2) NOT NULL DEFAULT 0,
  wage_hours_total      DECIMAL(12,2) NOT NULL DEFAULT 0,
  fee_average           BIGINT,
  wage_average          BIGINT,
  margin_rate           DECIMAL(5,1),
  fee_tax_included_flag TINYINT NOT NULL DEFAULT 1,
  fee_tax_rate_percent  DECIMAL(5,2) NOT NULL DEFAULT 0,
  labor_agreement_id    BIGINT,
  agreement_flag        TINYINT NOT NULL DEFAULT 0,
  agreement_scope       CLOB,
  agreement_valid_to    DATE,
  training_content      CLOB,
  consultation_contact  CLOB,
  other_note            CLOB,
  source_hash           VARCHAR(64) NOT NULL,
  confirmed_by          BIGINT,
  confirmed_by_name     VARCHAR(200),
  confirmed_at          DATETIME NOT NULL,
  published_date        DATE,
  published_url         VARCHAR(1000),
  published_by          BIGINT,
  published_by_name     VARCHAR(200),
  version               INT NOT NULL DEFAULT 0,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_dispatch_margin_worker_basis CHECK (worker_count_basis IN ('LATEST', 'JUNE1'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_dispatch_margin_snapshot_version
  ON t_dispatch_margin_snapshot(tenant_id, dispatch_office_id, fiscal_year, version_no);
-- V280（#1523）: 公開の記録
CREATE TABLE IF NOT EXISTS t_dispatch_margin_publication (
  id                BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id         VARCHAR(100) NOT NULL DEFAULT 'default',
  snapshot_id       BIGINT NOT NULL,
  place_type        VARCHAR(30) NOT NULL,
  published_date    DATE,
  published_url     VARCHAR(1000),
  published_by      BIGINT,
  published_by_name VARCHAR(200),
  created_at        DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at        DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag      TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT fk_dispatch_margin_publication_snapshot
    FOREIGN KEY (snapshot_id) REFERENCES t_dispatch_margin_snapshot(id),
  CONSTRAINT chk_dispatch_margin_publication_place
    CHECK (place_type IN ('COMPANY_SITE', 'JINZAI_SERVICE_SITE', 'OTHER', 'UNSPECIFIED'))
);
-- V250（#1028）: 事業報告書の業務分類・欄並び・下書き・確定snapshot・提出記録
CREATE TABLE IF NOT EXISTS m_dispatch_business_classification (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  form_year INT NOT NULL,
  code VARCHAR(10) NOT NULL,
  name VARCHAR(200) NOT NULL,
  face_no INT NOT NULL,
  sort_order INT NOT NULL DEFAULT 0,
  active_flag TINYINT NOT NULL DEFAULT 1,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_dispatch_business_classification
  ON m_dispatch_business_classification(tenant_id, form_year, code);
CREATE TABLE IF NOT EXISTS m_dispatch_report_field_layout (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  form_year INT NOT NULL,
  report_kind VARCHAR(20) NOT NULL,
  face_no INT NOT NULL,
  field_key VARCHAR(100) NOT NULL,
  label VARCHAR(300) NOT NULL,
  sort_order INT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_dispatch_report_layout_kind CHECK (report_kind IN ('FORM11', 'FORM12', 'FORM12_2'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_dispatch_report_field_layout
  ON m_dispatch_report_field_layout(tenant_id, form_year, report_kind, field_key);
CREATE TABLE IF NOT EXISTS t_dispatch_annual_report_draft (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  dispatch_office_id BIGINT NOT NULL,
  fiscal_year INT NOT NULL,
  manual_json CLOB,
  adjustment_json CLOB,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_dispatch_annual_report_draft
  ON t_dispatch_annual_report_draft(tenant_id, dispatch_office_id, fiscal_year);
CREATE TABLE IF NOT EXISTS t_dispatch_annual_report_snapshot (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  dispatch_office_id BIGINT NOT NULL,
  office_name VARCHAR(200) NOT NULL,
  fiscal_year INT NOT NULL,
  form_year INT NOT NULL,
  version_no INT NOT NULL,
  no_result_flag TINYINT NOT NULL DEFAULT 0,
  period_start_date DATE NOT NULL,
  period_end_date DATE NOT NULL,
  june1_as_of_date DATE NOT NULL,
  deadline_date DATE NOT NULL,
  cells_json CLOB NOT NULL,
  manual_json CLOB,
  adjustment_json CLOB,
  layout_json CLOB,
  source_hash VARCHAR(64) NOT NULL,
  confirmed_by BIGINT,
  confirmed_by_name VARCHAR(200),
  confirmed_at DATETIME NOT NULL,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_dispatch_annual_report_snapshot_version
  ON t_dispatch_annual_report_snapshot(tenant_id, dispatch_office_id, fiscal_year, version_no);
CREATE TABLE IF NOT EXISTS t_dispatch_report_submission (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  dispatch_office_id BIGINT NOT NULL DEFAULT 0,
  report_kind VARCHAR(20) NOT NULL,
  fiscal_year INT NOT NULL,
  deadline_date DATE,
  submitted_date DATE NOT NULL,
  receipt_number VARCHAR(100) NOT NULL,
  submitted_by BIGINT,
  submitted_by_name VARCHAR(200),
  note CLOB,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END),
  CONSTRAINT chk_dispatch_report_submission_kind CHECK (report_kind IN ('FORM11', 'FORM12', 'FORM12_2'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_dispatch_report_submission
  ON t_dispatch_report_submission(tenant_id, dispatch_office_id, report_kind, fiscal_year, active_slot);
DELETE FROM m_dispatch_business_classification WHERE tenant_id='default';
DELETE FROM m_dispatch_report_field_layout WHERE tenant_id='default';
INSERT INTO m_dispatch_business_classification
  (tenant_id, form_year, code, name, face_no, sort_order) VALUES
  ('default', 2026, '01', '管理的公務員', 3, 1),
  ('default', 2026, '02', '法人・団体役員', 3, 2),
  ('default', 2026, '03', '法人・団体管理職員', 3, 3),
  ('default', 2026, '04', 'その他の管理的職業従事者', 3, 4),
  ('default', 2026, '05', '研究者', 3, 5),
  ('default', 2026, '06', '農林水産技術者', 3, 6),
  ('default', 2026, '07', '製造技術者（開発）', 3, 7),
  ('default', 2026, '08', '製造技術者（開発を除く）', 3, 8),
  ('default', 2026, '09', '建築・土木・測量技術者', 3, 9),
  ('default', 2026, '10', '情報処理・通信技術者', 3, 10),
  ('default', 2026, '11', 'その他の技術者', 3, 11),
  ('default', 2026, '12-1', '医師', 3, 12),
  ('default', 2026, '12-2', '薬剤師', 3, 13),
  ('default', 2026, '12-3', '歯科医師・獣医師', 3, 14),
  ('default', 2026, '13-1', '看護師', 3, 15),
  ('default', 2026, '13-2', '准看護師', 3, 16),
  ('default', 2026, '13-3', '保健師・助産師', 3, 17),
  ('default', 2026, '14-1', '診療放射線技師', 3, 18),
  ('default', 2026, '14-2', '臨床検査技師', 3, 19),
  ('default', 2026, '14-3', 'その他の医療技術者', 3, 20),
  ('default', 2026, '15', 'その他の保健医療従事者', 3, 21),
  ('default', 2026, '16', '社会福祉専門職業従事者', 3, 22),
  ('default', 2026, '17', '法務従事者', 3, 23),
  ('default', 2026, '18', '経営・金融・保険専門職業従事者', 3, 24),
  ('default', 2026, '19', '教員', 3, 25),
  ('default', 2026, '20', '宗教家', 3, 26),
  ('default', 2026, '21', '著述家・記者・編集者', 3, 27),
  ('default', 2026, '22', '美術家・デザイナー・写真家・映像撮影者', 3, 28),
  ('default', 2026, '23', '音楽家・舞台芸術家', 3, 29),
  ('default', 2026, '24', 'その他の専門的職業従事者', 3, 30),
  ('default', 2026, '25', '一般事務従事者', 3, 31),
  ('default', 2026, '26', '会計事務従事者', 3, 32),
  ('default', 2026, '27', '生産関連事務従事者', 3, 33),
  ('default', 2026, '28', '営業・販売事務従事者', 3, 34),
  ('default', 2026, '29', '外勤事務従事者', 3, 35),
  ('default', 2026, '30', '運輸・郵便事務従事者', 3, 36),
  ('default', 2026, '31', '事務用機器操作員', 3, 37),
  ('default', 2026, '32', '商品販売従事者', 4, 38),
  ('default', 2026, '33', '販売類似職業従事者', 4, 39),
  ('default', 2026, '34', '営業職業従事者', 4, 40),
  ('default', 2026, '35', '家庭生活支援サービス職業従事者', 4, 41),
  ('default', 2026, '36', '介護サービス職業従事者', 4, 42),
  ('default', 2026, '37', '保健医療サービス職業従事者', 4, 43),
  ('default', 2026, '38', '生活衛生サービス職業従事者', 4, 44),
  ('default', 2026, '39', '飲食物調理従事者', 4, 45),
  ('default', 2026, '40', '接客・給仕職業従事者', 4, 46),
  ('default', 2026, '41', '居住施設・ビル等管理人', 4, 47),
  ('default', 2026, '42', 'その他のサービス職業従事者', 4, 48),
  ('default', 2026, '43-45', '自衛官・司法警察職員等', 4, 49),
  ('default', 2026, '46', '農業従事者', 4, 50),
  ('default', 2026, '47', '林業従事者', 4, 51),
  ('default', 2026, '48', '漁業従事者', 4, 52),
  ('default', 2026, '49-50', '生産設備制御・監視従事者', 4, 53),
  ('default', 2026, '51-52', '機械組立設備制御・監視従事者', 4, 54),
  ('default', 2026, '53', '製品製造・加工処理従事者', 4, 55),
  ('default', 2026, '54', '機械組立従事者', 4, 56),
  ('default', 2026, '55', '機械整備・修理従事者', 4, 57),
  ('default', 2026, '56-57', '製品検査従事者', 4, 58),
  ('default', 2026, '58', '機械検査従事者', 4, 59),
  ('default', 2026, '59', '生産関連・生産類似作業従事者', 4, 60),
  ('default', 2026, '60', '鉄道運転従事者', 4, 61),
  ('default', 2026, '61', '自動車運転従事者', 4, 62),
  ('default', 2026, '62', '船舶・航空機運転従事者', 4, 63),
  ('default', 2026, '63', 'その他の輸送従事者', 4, 64),
  ('default', 2026, '64', '定置・建設機械運転従事者', 4, 65),
  ('default', 2026, '65', '建設躯体工事従事者', 4, 66),
  ('default', 2026, '66', '建設従事者（建設躯体工事従事者を除く）', 4, 67),
  ('default', 2026, '67', '電気工事従事者', 4, 68),
  ('default', 2026, '68', '土木作業従事者', 4, 69),
  ('default', 2026, '69', '採掘従事者', 4, 70),
  ('default', 2026, '70', '運搬従事者', 4, 71),
  ('default', 2026, '71', '清掃従事者', 4, 72),
  ('default', 2026, '72', '包装従事者', 4, 73),
  ('default', 2026, '73', 'その他の運搬・清掃・包装等従事者', 4, 74),
  ('default', 2026, '99', '分類不能の職業', 4, 75),
  ('default', 2027, '01', '管理的公務員', 3, 1),
  ('default', 2027, '02', '法人・団体役員', 3, 2),
  ('default', 2027, '03', '法人・団体管理職員', 3, 3),
  ('default', 2027, '04', 'その他の管理的職業従事者', 3, 4),
  ('default', 2027, '05', '研究者', 3, 5),
  ('default', 2027, '06', '農林水産技術者', 3, 6),
  ('default', 2027, '07', '製造技術者（開発）', 3, 7),
  ('default', 2027, '08', '製造技術者（開発を除く）', 3, 8),
  ('default', 2027, '09', '建築・土木・測量技術者', 3, 9),
  ('default', 2027, '10', '情報処理・通信技術者', 3, 10),
  ('default', 2027, '11', 'その他の技術者', 3, 11),
  ('default', 2027, '12-1', '医師', 3, 12),
  ('default', 2027, '12-2', '薬剤師', 3, 13),
  ('default', 2027, '12-3', '歯科医師・獣医師', 3, 14),
  ('default', 2027, '13-1', '看護師', 3, 15),
  ('default', 2027, '13-2', '准看護師', 3, 16),
  ('default', 2027, '13-3', '保健師・助産師', 3, 17),
  ('default', 2027, '14-1', '診療放射線技師', 3, 18),
  ('default', 2027, '14-2', '臨床検査技師', 3, 19),
  ('default', 2027, '14-3', 'その他の医療技術者', 3, 20),
  ('default', 2027, '15', 'その他の保健医療従事者', 3, 21),
  ('default', 2027, '16', '社会福祉専門職業従事者', 3, 22),
  ('default', 2027, '17', '法務従事者', 3, 23),
  ('default', 2027, '18', '経営・金融・保険専門職業従事者', 3, 24),
  ('default', 2027, '19', '教員', 3, 25),
  ('default', 2027, '20', '宗教家', 3, 26),
  ('default', 2027, '21', '著述家・記者・編集者', 3, 27),
  ('default', 2027, '22', '美術家・デザイナー・写真家・映像撮影者', 3, 28),
  ('default', 2027, '23', '音楽家・舞台芸術家', 3, 29),
  ('default', 2027, '24', 'その他の専門的職業従事者', 3, 30),
  ('default', 2027, '25', '一般事務従事者', 3, 31),
  ('default', 2027, '26', '会計事務従事者', 3, 32),
  ('default', 2027, '27', '生産関連事務従事者', 3, 33),
  ('default', 2027, '28', '営業・販売事務従事者', 3, 34),
  ('default', 2027, '29', '外勤事務従事者', 3, 35),
  ('default', 2027, '30', '運輸・郵便事務従事者', 3, 36),
  ('default', 2027, '31', '事務用機器操作員', 3, 37),
  ('default', 2027, '32', '商品販売従事者', 4, 38),
  ('default', 2027, '33', '販売類似職業従事者', 4, 39),
  ('default', 2027, '34', '営業職業従事者', 4, 40),
  ('default', 2027, '35', '家庭生活支援サービス職業従事者', 4, 41),
  ('default', 2027, '36', '介護サービス職業従事者', 4, 42),
  ('default', 2027, '37', '保健医療サービス職業従事者', 4, 43),
  ('default', 2027, '38', '生活衛生サービス職業従事者', 4, 44),
  ('default', 2027, '39', '飲食物調理従事者', 4, 45),
  ('default', 2027, '40', '接客・給仕職業従事者', 4, 46),
  ('default', 2027, '41', '居住施設・ビル等管理人', 4, 47),
  ('default', 2027, '42', 'その他のサービス職業従事者', 4, 48),
  ('default', 2027, '43-45', '自衛官・司法警察職員等', 4, 49),
  ('default', 2027, '46', '農業従事者', 4, 50),
  ('default', 2027, '47', '林業従事者', 4, 51),
  ('default', 2027, '48', '漁業従事者', 4, 52),
  ('default', 2027, '49-50', '生産設備制御・監視従事者', 4, 53),
  ('default', 2027, '51-52', '機械組立設備制御・監視従事者', 4, 54),
  ('default', 2027, '53', '製品製造・加工処理従事者', 4, 55),
  ('default', 2027, '54', '機械組立従事者', 4, 56),
  ('default', 2027, '55', '機械整備・修理従事者', 4, 57),
  ('default', 2027, '56-57', '製品検査従事者', 4, 58),
  ('default', 2027, '58', '機械検査従事者', 4, 59),
  ('default', 2027, '59', '生産関連・生産類似作業従事者', 4, 60),
  ('default', 2027, '60', '鉄道運転従事者', 4, 61),
  ('default', 2027, '61', '自動車運転従事者', 4, 62),
  ('default', 2027, '62', '船舶・航空機運転従事者', 4, 63),
  ('default', 2027, '63', 'その他の輸送従事者', 4, 64),
  ('default', 2027, '64', '定置・建設機械運転従事者', 4, 65),
  ('default', 2027, '65', '建設躯体工事従事者', 4, 66),
  ('default', 2027, '66', '建設従事者（建設躯体工事従事者を除く）', 4, 67),
  ('default', 2027, '67', '電気工事従事者', 4, 68),
  ('default', 2027, '68', '土木作業従事者', 4, 69),
  ('default', 2027, '69', '採掘従事者', 4, 70),
  ('default', 2027, '70', '運搬従事者', 4, 71),
  ('default', 2027, '71', '清掃従事者', 4, 72),
  ('default', 2027, '72', '包装従事者', 4, 73),
  ('default', 2027, '73', 'その他の運搬・清掃・包装等従事者', 4, 74),
  ('default', 2027, '99', '分類不能の職業', 4, 75);

INSERT INTO m_dispatch_report_field_layout
  (tenant_id, form_year, report_kind, face_no, field_key, label, sort_order) VALUES
  ('default', 2026, 'FORM11', 1, 'FACE_1', '第1面 事業所・報告対象期間', 100),
  ('default', 2026, 'FORM11', 2, 'FACE_2', '第2面 年度報告（人数・売上・派遣先・訓練・紹介予定・雇用安定措置）', 200),
  ('default', 2026, 'FORM11', 3, 'FACE_3', '第3面 業務別派遣料金・賃金', 300),
  ('default', 2026, 'FORM11', 4, 'FACE_4', '第4面 業務別派遣料金・賃金（続）', 400),
  ('default', 2026, 'FORM11', 5, 'FACE_5', '第5面 日雇派遣・情報提供', 500),
  ('default', 2026, 'FORM11', 6, 'FACE_6', '第6面 キャリアアップ措置', 600),
  ('default', 2026, 'FORM11', 7, 'FACE_7', '第7面 6月1日現在の状況', 700),
  ('default', 2026, 'FORM11', 8, 'FACE_8', '第8面 6月1日現在の状況（続）', 800),
  ('default', 2026, 'FORM11', 9, 'FACE_9', '第9面 6月1日現在の状況（日雇・登録者・保険）', 900),
  ('default', 2026, 'FORM12_2', 1, 'FACE_1', '様式第12号-2 関係派遣先派遣割合', 100),
  ('default', 2027, 'FORM11', 1, 'FACE_1', '第1面 事業所・報告対象期間', 100),
  ('default', 2027, 'FORM11', 2, 'FACE_2', '第2面 年度報告（人数・売上・派遣先・訓練・紹介予定・雇用安定措置）', 200),
  ('default', 2027, 'FORM11', 3, 'FACE_3', '第3面 業務別派遣料金・賃金', 300),
  ('default', 2027, 'FORM11', 4, 'FACE_4', '第4面 業務別派遣料金・賃金（続）', 400),
  ('default', 2027, 'FORM11', 5, 'FACE_5', '第5面 日雇派遣・情報提供', 500),
  ('default', 2027, 'FORM11', 6, 'FACE_6', '第6面 キャリアアップ措置', 600),
  ('default', 2027, 'FORM11', 7, 'FACE_7', '第7面 6月1日現在の状況', 700),
  ('default', 2027, 'FORM11', 8, 'FACE_8', '第8面 6月1日現在の状況（続）', 800),
  ('default', 2027, 'FORM11', 9, 'FACE_9', '第9面 6月1日現在の状況（日雇・登録者・保険）', 900),
  ('default', 2027, 'FORM12_2', 1, 'FACE_1', '様式第12号-2 関係派遣先派遣割合', 100);

-- V267（#1258）: 労働条件通知書の交付列。表を作り直すfixtureでもentityと列を合わせる。
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS candidate_id BIGINT;
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS labor_condition_id BIGINT;
ALTER TABLE t_document_delivery ADD COLUMN IF NOT EXISTS notice_form VARCHAR(20);
