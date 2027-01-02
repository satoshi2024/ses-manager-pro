-- 削除機能検証用の最小スキーマ（H2 / MySQLモード互換）
-- 本番の 001_create_tables.sql は ENUM / ENGINE=InnoDB / インライン INDEX など
-- H2 が解釈できない構文を含むため、検証に必要な列だけを持つ簡易版を用意する。
SET REFERENTIAL_INTEGRITY FALSE;
DROP TABLE IF EXISTS t_dispatch_report_submission CASCADE;
DROP TABLE IF EXISTS t_dispatch_annual_report_snapshot CASCADE;
DROP TABLE IF EXISTS t_dispatch_annual_report_draft CASCADE;
DROP TABLE IF EXISTS m_dispatch_report_field_layout CASCADE;
DROP TABLE IF EXISTS m_dispatch_business_classification CASCADE;
DROP TABLE IF EXISTS t_mail_delivery CASCADE;
CREATE TABLE t_mail_delivery (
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
DROP TABLE IF EXISTS m_customer CASCADE;
CREATE TABLE m_customer (
  id                BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id   BIGINT DEFAULT 1,
  tenant_id         VARCHAR(100) DEFAULT 'default',
  company_name      VARCHAR(200) NOT NULL,
  company_name_kana VARCHAR(200),
  contact_person    VARCHAR(100),
  contact_email     VARCHAR(100),
  contact_phone     VARCHAR(20),
  address           VARCHAR(500),
  commercial_flow   VARCHAR(50),
  trust_level       VARCHAR(10) DEFAULT 'B',
  delivery_preference VARCHAR(20) DEFAULT 'PDF',
  remarks           TEXT,
  -- V230（#824）: 支払サイト・既定件名・振込先上書き
  payment_closing_day INT,
  payment_month_offset INT,
  payment_day         INT,
  default_subject     VARCHAR(200),
  bank_name_override  VARCHAR(100),
  branch_name_override VARCHAR(100),
  account_type_override VARCHAR(20),
  account_number_override VARCHAR(20),
  account_holder_kana_override VARCHAR(100),
  -- V233（#826）: 基本契約の名称・締結日
  basic_contract_name VARCHAR(200),
  basic_contract_date DATE,
  related_dispatch_client_flag TINYINT NOT NULL DEFAULT 0,
  -- V292（#1599）: 登録者
  created_by        BIGINT,
  created_at        DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at        DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag      TINYINT DEFAULT 0,
  version           INT NOT NULL DEFAULT 0
);

DROP TABLE IF EXISTS t_engineer CASCADE;

CREATE TABLE t_engineer (
  id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id     BIGINT DEFAULT 1,
  tenant_id           VARCHAR(100) DEFAULT 'default',
  full_name           VARCHAR(100),
  full_name_kana      VARCHAR(100),
  initial_name        VARCHAR(10),
  gender              VARCHAR(10),
  birth_date          DATE,
  nationality         VARCHAR(50),
  nearest_station     VARCHAR(100),
  phone               VARCHAR(50),
  prefecture          VARCHAR(50),
  railway_company     VARCHAR(150),
  employment_type     VARCHAR(20),
  status              VARCHAR(20),
  expected_unit_price DECIMAL(10,0),
  cost_center_id      BIGINT,
  organization_id     BIGINT,
  overtime_exempt_flag TINYINT,
  available_date      DATE,
  experience_years    INT,
  japanese_level      VARCHAR(20),
  resume_summary      TEXT,
  career_summary      TEXT,
  self_pr             TEXT,
  photo_url           VARCHAR(500),
  remarks             TEXT,
  created_by          BIGINT,
  created_at          DATETIME,
  updated_at          DATETIME,
  deleted_flag        TINYINT DEFAULT 0,
  version             INT NOT NULL DEFAULT 0,
  -- V189: 要員単位のscope世代（entityへは写像しない。NF01 epoch A）
  engineer_scope_epoch BIGINT NOT NULL DEFAULT 0,
  -- V224（#697）: 退社日。NULLは在籍。資格番号の保存期限の起算に使う（#698）
  resigned_at         DATE,
  CONSTRAINT ck_engineer_scope_epoch CHECK (engineer_scope_epoch >= 0)
);

DROP TABLE IF EXISTS m_skill_tag CASCADE;
CREATE TABLE m_skill_tag (
  id         BIGINT       AUTO_INCREMENT PRIMARY KEY,
  skill_name VARCHAR(100) NOT NULL,
  category   VARCHAR(50) CHECK (category IS NULL OR category IN ('言語','FW','DB','クラウド','OS','ツール','その他')),
  created_at DATETIME
);

DROP TABLE IF EXISTS t_engineer_skill CASCADE;
CREATE TABLE t_engineer_skill (
  id               BIGINT AUTO_INCREMENT PRIMARY KEY,
  engineer_id      BIGINT NOT NULL,
  skill_id         BIGINT NOT NULL,
  proficiency      VARCHAR(20),
  experience_years INT
);

DROP TABLE IF EXISTS t_engineer_sales CASCADE;
CREATE TABLE t_engineer_sales (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  engineer_id   BIGINT NOT NULL,
  sales_user_id BIGINT NOT NULL,
  primary_flag  TINYINT NOT NULL DEFAULT 0,
  assigned_at   DATE NOT NULL,
  released_at   DATE,
  remarks       VARCHAR(500),
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0
);

DROP TABLE IF EXISTS t_engineer_followup CASCADE;
CREATE TABLE t_engineer_followup (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  engineer_id   BIGINT NOT NULL,
  followup_type VARCHAR(20) NOT NULL,
  followup_date DATE NOT NULL,
  satisfaction  TINYINT,
  topic         VARCHAR(200),
  content       TEXT,
  next_date     DATE,
  created_by    BIGINT,
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0
);

DROP TABLE IF EXISTS t_engineer_career CASCADE;
CREATE TABLE t_engineer_career (
  id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
  engineer_id     BIGINT       NOT NULL,
  period_from     DATE,
  period_to       DATE,
  project_name    VARCHAR(200),
  client_industry VARCHAR(100),
  role            VARCHAR(100),
  description     TEXT,
  tech_stack      VARCHAR(500),
  team_size       INT,
  -- V235（#830）: 担当工程・環境
  phases          VARCHAR(200),
  os              VARCHAR(200),
  db              VARCHAR(200),
  framework       VARCHAR(200)
);

DROP TABLE IF EXISTS t_project_skill CASCADE;
CREATE TABLE t_project_skill (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  project_id     BIGINT NOT NULL,
  skill_id       BIGINT NOT NULL,
  required_level VARCHAR(20),
  is_must        TINYINT DEFAULT 1
);

DROP TABLE IF EXISTS t_notification CASCADE;
CREATE TABLE t_notification (
  id          BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id   VARCHAR(100) NOT NULL DEFAULT 'default',
  type        VARCHAR(30)  NOT NULL,
  title       VARCHAR(200) NOT NULL,
  message     VARCHAR(500),
  link_url    VARCHAR(300),
  menu_key    VARCHAR(50),
  organization_id BIGINT,
  recipient_user_id BIGINT,
  dedupe_key  VARCHAR(200) NOT NULL,
  created_at  DATETIME DEFAULT CURRENT_TIMESTAMP
);
CREATE UNIQUE INDEX uk_notification_tenant_dedupe ON t_notification(tenant_id, dedupe_key);

DROP TABLE IF EXISTS t_notification_read CASCADE;
CREATE TABLE t_notification_read (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  notification_id BIGINT NOT NULL,
  user_id         BIGINT NOT NULL,
  read_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_notification_read (notification_id, user_id)
);

DROP TABLE IF EXISTS t_project CASCADE;
CREATE TABLE t_project (
  id                BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id   BIGINT DEFAULT 1,
  project_name      VARCHAR(200) NOT NULL,
  customer_id       BIGINT,
  commercial_flow   VARCHAR(50),
  description       TEXT,
  required_count    INT DEFAULT 1,
  unit_price_min    DECIMAL(10,0),
  unit_price_max    DECIMAL(10,0),
  work_location     VARCHAR(200),
  remote_type       VARCHAR(20),
  status            VARCHAR(30) DEFAULT '募集中',
  priority          VARCHAR(20) DEFAULT '通常',
  start_date        DATE,
  end_date          DATE,
  remarks           TEXT,
  source_opportunity_id BIGINT,
  version                INT NOT NULL DEFAULT 0,
  created_by        BIGINT,
  created_at        DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at        DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag      TINYINT DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_project_source_opportunity ON t_project(source_opportunity_id);

DROP TABLE IF EXISTS t_contract CASCADE;
CREATE TABLE t_contract (
  id                      BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id         BIGINT DEFAULT 1,
  tenant_id               VARCHAR(100) DEFAULT 'default',
  contract_no             VARCHAR(50),
  proposal_id             BIGINT,
  engineer_id             BIGINT,
  project_id              BIGINT,
  customer_id             BIGINT,
  contract_type           VARCHAR(20),
  start_date              DATE,
  end_date                DATE,
  selling_price           DECIMAL(10,2),
  cost_price              DECIMAL(10,2),
  cost_center_id          BIGINT,
  settlement_hours_min    DECIMAL(5,1),
  settlement_hours_max    DECIMAL(5,1),
  settlement_unit_minutes INT,
  settlement_method       VARCHAR(20) DEFAULT '上下割',
  over_unit_price         DECIMAL(10,0),
  under_unit_price        DECIMAL(10,0),
  cost_over_unit_price    DECIMAL(10,0),
  cost_under_unit_price   DECIMAL(10,0),
  fraction_rule           VARCHAR(50),
  auto_renew              TINYINT DEFAULT 0,
  status                  VARCHAR(20) DEFAULT '稼動中',
  contract_date           DATE,
  job_description         VARCHAR(2000),
  work_location           VARCHAR(500),
  inspection_due_date     DATE,
  payment_due_date        DATE,
  payment_method          VARCHAR(50),
  remarks                 TEXT,
  direct_command_flag     TINYINT NOT NULL DEFAULT 0,
  sales_user_id           BIGINT,
  commission_base_type    VARCHAR(10),
  commission_rate         DECIMAL(5,2),
  renewed_from_contract_id BIGINT,
  quotation_id            BIGINT,
  renewal_decision        VARCHAR(20),
  order_line_id           BIGINT,
  quotation_line_id       BIGINT,
  acceptance_required     TINYINT NOT NULL DEFAULT 1,
  acceptance_exemption_reason VARCHAR(500),
  created_by              BIGINT,
  created_at              DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at              DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag            TINYINT DEFAULT 0,
  version                 INT NOT NULL DEFAULT 0,
  CONSTRAINT chk_contract_acceptance_exemption CHECK (acceptance_required = 1 OR (acceptance_exemption_reason IS NOT NULL AND TRIM(acceptance_exemption_reason) != ''))
);
-- R09-P2-04: 本番のuk_contract_order_line（1明細→1契約）をH2統合testでも検証できるようにする
CREATE UNIQUE INDEX IF NOT EXISTS uk_contract_order_line ON t_contract(order_line_id);

CREATE TABLE IF NOT EXISTS t_document_hash_claim (
  tenant_id     VARCHAR(100) NOT NULL,
  document_type VARCHAR(50)  NOT NULL,
  sha256        VARCHAR(64)  NOT NULL,
  document_id   BIGINT       NOT NULL,
  created_at    DATETIME     DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (tenant_id, document_type, sha256)
);

DROP TABLE IF EXISTS t_quotation CASCADE;

DROP TABLE IF EXISTS t_acceptance CASCADE;
DROP TABLE IF EXISTS t_sales_order_line CASCADE;
DROP TABLE IF EXISTS t_sales_order CASCADE;
CREATE TABLE t_sales_order (
  id                       BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                VARCHAR(100) NOT NULL DEFAULT 'default',
  legal_entity_id          BIGINT,
  order_no                 VARCHAR(30) NOT NULL,
  customer_po_no           VARCHAR(100),
  customer_id              BIGINT NOT NULL,
  contact_id               BIGINT,
  quotation_id             BIGINT,
  order_date               DATE NOT NULL,
  start_date               DATE,
  end_date                 DATE,
  status                   VARCHAR(20) NOT NULL DEFAULT '下書き',
  total_amount_snapshot    DECIMAL(15,0),
  payment_terms_snapshot   VARCHAR(200),
  source_document_id       BIGINT,
  acknowledgement_document_id BIGINT,
  issuer_snapshot_json     TEXT,
  -- V233（#826）: 請書日・顧客注文書日・作業場所・契約形態・精算単位/方式・宛名snapshot
  acknowledged_date        DATE,
  customer_po_date         DATE,
  work_location            VARCHAR(200),
  contract_type            VARCHAR(50),
  settlement_unit_minutes  INT,
  settlement_method        VARCHAR(20) DEFAULT '上下割',
  customer_contact_snapshot_json TEXT,
  version                  INT NOT NULL DEFAULT 0,
  created_by               BIGINT,
  created_at               DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at               DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag             TINYINT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sales_order_no ON t_sales_order(order_no);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sales_order_quotation ON t_sales_order(quotation_id);
CREATE TABLE t_sales_order_line (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  order_id       BIGINT NOT NULL,
  line_no        INT NOT NULL,
  project_id     BIGINT,
  engineer_id    BIGINT NOT NULL,
  quantity       INT NOT NULL DEFAULT 1,
  unit_price     DECIMAL(12,0) NOT NULL,
  settlement_min DECIMAL(5,1),
  settlement_max DECIMAL(5,1),
  amount         DECIMAL(12,0),
  remarks        VARCHAR(500),
  -- V233（#826）: 作業内容・行期間・超過/控除単価
  work_description VARCHAR(500),
  period_from    DATE,
  period_to      DATE,
  over_unit_price DECIMAL(10,0),
  under_unit_price DECIMAL(10,0),
  created_at     DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at     DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag   TINYINT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_sales_order_line ON t_sales_order_line(order_id, line_no);
CREATE TABLE t_acceptance (
  id                   BIGINT AUTO_INCREMENT PRIMARY KEY,
  contract_id          BIGINT NOT NULL,
  work_record_id       BIGINT,
  work_month           CHAR(7) NOT NULL,
  status               VARCHAR(20) NOT NULL DEFAULT '未提出',
  submitted_at         DATETIME,
  submitted_by         BIGINT,
  customer_contact_id  BIGINT,
  customer_contact_name_snapshot VARCHAR(100),
  accepted_at          DATETIME,
  reject_comment       VARCHAR(500),
  document_id          BIGINT,
  hours_snapshot       DECIMAL(6,2),
  amount_snapshot      DECIMAL(12,0),
  work_record_updated_at DATETIME,
  version              INT NOT NULL DEFAULT 0,
  created_by           BIGINT,
  created_at           DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at           DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag         TINYINT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_acceptance_contract_month ON t_acceptance(contract_id, work_month);

CREATE TABLE t_quotation (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  quotation_no          VARCHAR(30) NOT NULL UNIQUE,
  customer_id           BIGINT NOT NULL,
  project_id            BIGINT,
  engineer_id           BIGINT,
  proposal_id           BIGINT,
  title                 VARCHAR(200) NOT NULL,
  unit_price            DECIMAL(10,0) NOT NULL,
  settlement_hours_min  DECIMAL(5,1),
  settlement_hours_max  DECIMAL(5,1),
  valid_until           DATE,
  status                VARCHAR(20) NOT NULL DEFAULT '下書き',
  remarks               VARCHAR(500),
  issuer_snapshot_json  TEXT,
  source_opportunity_id BIGINT,
  issued_date           DATE,
  contact_id            BIGINT,
  customer_contact_snapshot_json TEXT,
  contract_type         VARCHAR(50),
  work_period_from      DATE,
  work_period_to        DATE,
  renewal_note          VARCHAR(200),
  work_location         VARCHAR(200),
  remote_note           VARCHAR(200),
  payment_terms         VARCHAR(200),
  settlement_unit_minutes INT,
  settlement_method     VARCHAR(20) DEFAULT '上下割',
  show_age_gender       TINYINT DEFAULT 0,
  show_period_total     TINYINT DEFAULT 0,
  sales_user_id         BIGINT,
  created_by            BIGINT,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT DEFAULT 0,
  version               INT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_quotation_source_opportunity ON t_quotation(source_opportunity_id);
DROP TABLE IF EXISTS t_quotation_line CASCADE;
CREATE TABLE t_quotation_line (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, quotation_id BIGINT NOT NULL, line_no INT NOT NULL,
  engineer_id BIGINT, work_description VARCHAR(500), skill_summary VARCHAR(500),
  unit_price DECIMAL(10,0) NOT NULL, settlement_min DECIMAL(5,1), settlement_max DECIMAL(5,1),
  over_unit_price DECIMAL(10,0), under_unit_price DECIMAL(10,0),
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0);
CREATE UNIQUE INDEX IF NOT EXISTS uk_quotation_line ON t_quotation_line(quotation_id, line_no);
CREATE UNIQUE INDEX IF NOT EXISTS uk_contract_quotation_line ON t_contract(quotation_line_id);

DROP TABLE IF EXISTS t_proposal CASCADE;

CREATE TABLE t_proposal (
  id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
  project_id          BIGINT NOT NULL,
  engineer_id         BIGINT NOT NULL,
  status              VARCHAR(30) NOT NULL,
  proposed_unit_price DECIMAL(10,0),
  skill_sheet_path    VARCHAR(500),
  proposal_email_text TEXT,
  ai_match_score      DECIMAL(5,2),
  match_reason        TEXT,
  proposed_by         BIGINT,
  source_opportunity_id BIGINT,
  proposed_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  closed_at           DATETIME,
  remarks             TEXT,
  updated_at          DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag        TINYINT DEFAULT 0
);

DROP TABLE IF EXISTS t_proposal_history CASCADE;
CREATE TABLE t_proposal_history (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  proposal_id     BIGINT NOT NULL,
  from_status     VARCHAR(30),
  to_status       VARCHAR(30) NOT NULL,
  changed_by      BIGINT,
  changed_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  remarks         TEXT
);

DROP TABLE IF EXISTS t_work_record CASCADE;
CREATE TABLE t_work_record (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  contract_id    BIGINT NOT NULL,
  work_month     CHAR(7) NOT NULL,
  actual_hours   DECIMAL(6,2) NOT NULL,
  billing_amount DECIMAL(12,0),
  payment_amount DECIMAL(12,0),
  organization_id BIGINT,
  cost_center_id BIGINT,
  -- V230（#824）: 超過/控除の内訳
  applied_selling_price DECIMAL(14,0),
  over_hours      DECIMAL(6,2),
  under_hours     DECIMAL(6,2),
  over_unit_price DECIMAL(14,2),
  under_unit_price DECIMAL(14,2),
  accounting_dimension_frozen TINYINT DEFAULT 0,
  reject_comment VARCHAR(500),
  -- V237（#858）: 確定操作ユーザー
  confirmed_by BIGINT,
  confirmed_by_name VARCHAR(100),
  confirmed_at DATETIME,
  status         VARCHAR(20) DEFAULT '入力中',
  remarks        VARCHAR(500),
  created_by     BIGINT,
  created_at     DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at     DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  version        INT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_work_record (contract_id, work_month)
);

DROP TABLE IF EXISTS t_invoice CASCADE;
CREATE TABLE t_invoice (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id BIGINT DEFAULT 1,
  invoice_no    VARCHAR(30) NOT NULL UNIQUE,
  customer_id   BIGINT NOT NULL,
  billing_month CHAR(7) NOT NULL,
  subtotal      DECIMAL(12,0) NOT NULL,
  tax           DECIMAL(12,0) NOT NULL,
  total         DECIMAL(12,0) NOT NULL,
  cost_center_id BIGINT,
  tax_rate      DECIMAL(4,3),
  status        VARCHAR(20) DEFAULT '未送付',
  issued_date   DATE,
  paid_date     DATE,
  due_date      DATE,
  sent_at       DATETIME,
  received_confirmed_at DATETIME,
  payment_expected_date DATE,
  portal_inquiry VARCHAR(1000),
  remarks       VARCHAR(500),
  -- V230（#823/#824）: 件名・返還・snapshot・税率別集計
  subject       VARCHAR(200),
  invoice_type  VARCHAR(10) NOT NULL DEFAULT 'NORMAL',
  original_invoice_id BIGINT,
  issuer_snapshot_json TEXT,
  billing_contact_snapshot_json TEXT,
  bank_account_snapshot_json TEXT,
  tax_rounding_mode VARCHAR(10),
  taxable_10    DECIMAL(14,0),
  tax_10        DECIMAL(14,0),
  taxable_8     DECIMAL(14,0),
  tax_8         DECIMAL(14,0),
  exempt_amount DECIMAL(14,0),
  created_by    BIGINT,
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag  TINYINT DEFAULT 0,
  version       INT NOT NULL DEFAULT 0,
  -- V239（#858-11）: 返還請求書の純粋取消印（部分返還のため返還1枚制約は撤去）
  rebill_excluded_flag TINYINT NOT NULL DEFAULT 0
);

DROP TABLE IF EXISTS t_invoice_item CASCADE;
-- V230（#824）: 1実績から基本+超過/控除行を作るため work_record_id はNULL可・単列UNIQUEなし
CREATE TABLE t_invoice_item (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  invoice_id            BIGINT NOT NULL,
  work_record_id        BIGINT,
  -- V239（#858-10）: 返還明細の原明細ID
  original_invoice_item_id BIGINT,
  -- V230: 二重請求防止の請求権（有効な請求書の基本行のみ）
  active_work_record_id BIGINT,
  description           VARCHAR(300),
  amount                DECIMAL(12,0) NOT NULL,
  line_type             VARCHAR(10),
  line_no               INT,
  item_name             VARCHAR(200),
  detail_text           VARCHAR(1000),
  quantity              DECIMAL(10,2),
  unit                  VARCHAR(20),
  unit_price            DECIMAL(14,2),
  tax_category          VARCHAR(10),
  engineer_display_name VARCHAR(100),
  work_period_from      DATE,
  work_period_to        DATE,
  actual_hours          DECIMAL(6,2),
  settlement_min        DECIMAL(6,2),
  settlement_max        DECIMAL(6,2)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_invoice_item_work_record_line
  ON t_invoice_item(invoice_id, work_record_id, line_type);
CREATE UNIQUE INDEX IF NOT EXISTS uk_invoice_item_active_work_record
  ON t_invoice_item(active_work_record_id);

-- V230（#823）: 発行法人プロフィールと振込先口座
DROP TABLE IF EXISTS t_issuer_bank_account CASCADE;
DROP TABLE IF EXISTS t_issuer_profile CASCADE;
CREATE TABLE t_issuer_profile (
  id                   BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id      BIGINT NOT NULL,
  legal_name           VARCHAR(200) NOT NULL,
  postal_code          VARCHAR(10),
  address_line1        VARCHAR(200),
  address_line2        VARCHAR(200),
  phone                VARCHAR(20),
  fax                  VARCHAR(20),
  representative_title VARCHAR(50),
  representative_name  VARCHAR(100),
  registration_number  VARCHAR(14),
  logo_document_id     BIGINT,
  seal_document_id     BIGINT,
  default_remarks_json TEXT,
  staff_name           VARCHAR(100),
  effective_from       DATE,
  effective_to         DATE,
  profile_version      INT NOT NULL DEFAULT 1,
  created_at           DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at           DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag         TINYINT NOT NULL DEFAULT 0,
  version              INT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_issuer_profile_legal_entity
  ON t_issuer_profile(legal_entity_id, deleted_flag);
CREATE TABLE t_issuer_bank_account (
  id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id     BIGINT NOT NULL,
  bank_name           VARCHAR(100) NOT NULL,
  branch_name         VARCHAR(100),
  account_type        VARCHAR(20),
  account_number      VARCHAR(20),
  account_holder_kana VARCHAR(100),
  default_flag        TINYINT NOT NULL DEFAULT 0,
  sort_order          INT NOT NULL DEFAULT 0,
  created_at          DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at          DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag        TINYINT NOT NULL DEFAULT 0
);

DROP TABLE IF EXISTS t_invoice_payment CASCADE;
CREATE TABLE t_invoice_payment (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  invoice_id      BIGINT NOT NULL,
  paid_date       DATE NOT NULL,
  amount          DECIMAL(12,0) NOT NULL,
  fee             DECIMAL(12,0) NOT NULL DEFAULT 0,
  bank_account_id BIGINT,
  remarks         VARCHAR(300),
  cancelled_flag  TINYINT NOT NULL DEFAULT 0,
  cancelled_at    DATETIME(3),
  cancelled_by    BIGINT,
  cancel_reason   VARCHAR(500),
  transfer_source_payment_id BIGINT,
  created_by      BIGINT,
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP
);

DROP TABLE IF EXISTS t_bp_payment CASCADE;
CREATE TABLE t_bp_payment (
  id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
  work_record_id     BIGINT NOT NULL,
  layer_order        INT NOT NULL DEFAULT 1,
  payee_company_name VARCHAR(200),
  bp_company_id      BIGINT,
  bp_company_name_snapshot VARCHAR(255),
  terms_snapshot_json TEXT,
  parent_payment_id  BIGINT,
  amount             DECIMAL(12,0) NOT NULL,
  tax_rate           DECIMAL(6,4),
  tax_amount         DECIMAL(18,0),
  tax_inclusive_amount DECIMAL(18,0),
  tax_confirmed_flag TINYINT NOT NULL DEFAULT 0,
  tax_amount_from_invoice TINYINT NOT NULL DEFAULT 0,
  service_end_date   DATE,
  invoice_reg_no_snapshot VARCHAR(20),
  invoice_registered_flag TINYINT,
  deductible_ratio   DECIMAL(5,4),
  transitional_measure_flag TINYINT NOT NULL DEFAULT 0,
  company_bears_payment_flag TINYINT NOT NULL DEFAULT 1,
  cost_center_id     BIGINT,
  status             VARCHAR(20) DEFAULT '未払',
  paid_date          DATE,
  paid_bank_account_id BIGINT,
  bank_transfer_fee  DECIMAL(18,0) NOT NULL DEFAULT 0,
  remarks            VARCHAR(500),
  deleted_flag       TINYINT NOT NULL DEFAULT 0,
  created_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  version            INT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_work_record_layer (work_record_id, layer_order),
  received_confirmed_at DATETIME,
  CONSTRAINT fk_bp_payment_parent FOREIGN KEY (parent_payment_id) REFERENCES t_bp_payment(id)
);

DROP TABLE IF EXISTS t_sales_activity CASCADE;
CREATE TABLE t_sales_activity (
  id               BIGINT AUTO_INCREMENT PRIMARY KEY,
  customer_id      BIGINT NOT NULL,
  contact_id       BIGINT,
  opportunity_id   BIGINT,
  activity_type    VARCHAR(20) NOT NULL,
  activity_date    DATE NOT NULL,
  title            VARCHAR(200) NOT NULL,
  content          TEXT,
  next_action_date DATE,
  completed_flag   TINYINT DEFAULT 0,
  assignee_user_id BIGINT,
  version          INT DEFAULT 1,
  created_by       BIGINT,
  created_at       DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at       DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag     TINYINT DEFAULT 0
);

-- ============================================================
-- CRM: 顧客担当者 / リード / 商機 (V73)
-- 本ファイルは他テーブル同様にFKを張らない方針のため、CRMもFK無しで揃える。
-- 主担当一意(uk_customer_contact_active_primary)は業務不変条件なので生成列ごと再現する。
-- ============================================================
DROP TABLE IF EXISTS t_opportunity CASCADE;
DROP TABLE IF EXISTS t_lead CASCADE;
DROP TABLE IF EXISTS t_customer_contact CASCADE;

CREATE TABLE t_customer_contact (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  customer_id   BIGINT NOT NULL,
  name          VARCHAR(100) NOT NULL,
  name_kana     VARCHAR(100),
  department    VARCHAR(100),
  position      VARCHAR(100),
  roles_json    CLOB,
  email         VARCHAR(255),
  phone         VARCHAR(50),
  primary_flag  TINYINT DEFAULT 0,
  valid_from    DATE NOT NULL,
  valid_to      DATE,
  status        VARCHAR(20) NOT NULL DEFAULT '有効',
  version       INT NOT NULL DEFAULT 1,
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag  TINYINT DEFAULT 0,
  active_primary_customer_id BIGINT GENERATED ALWAYS AS (
    CASE WHEN primary_flag = 1 AND valid_to IS NULL AND status = '有効' AND deleted_flag = 0
         THEN customer_id ELSE NULL END
  ),
  CONSTRAINT uk_customer_contact_active_primary UNIQUE (active_primary_customer_id)
);

CREATE TABLE t_lead (
  id                       BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id          BIGINT,
  company_name             VARCHAR(200) NOT NULL,
  company_name_normalized  VARCHAR(200),
  contact_name             VARCHAR(100),
  contact_email            VARCHAR(255),
  contact_email_normalized VARCHAR(255),
  contact_phone            VARCHAR(50),
  contact_phone_normalized VARCHAR(50),
  source                   VARCHAR(100),
  source_cost              DECIMAL(14,0),
  owner_user_id            BIGINT,
  status                   VARCHAR(20) NOT NULL DEFAULT '未対応',
  converted_customer_id    BIGINT,
  converted_opportunity_id BIGINT,
  version                  INT NOT NULL DEFAULT 1,
  created_at               DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at               DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag             TINYINT DEFAULT 0
);

CREATE TABLE t_opportunity (
  id                     BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id        BIGINT,
  customer_id            BIGINT NOT NULL,
  title                  VARCHAR(200) NOT NULL,
  stage                  VARCHAR(30) NOT NULL DEFAULT '見込',
  expected_start_month   VARCHAR(7),
  duration_months        INT,
  required_count         INT DEFAULT 1,
  unit_price             DECIMAL(12,0),
  expected_amount        DECIMAL(14,0),
  probability            INT,
  probability_override_reason VARCHAR(500),
  stage_changed_at       DATETIME,
  owner_user_id          BIGINT,
  next_action_date       DATE,
  competitor             VARCHAR(500),
  lost_reason            VARCHAR(500),
  converted_project_id   BIGINT,
  converted_quotation_id BIGINT,
  version                INT NOT NULL DEFAULT 1,
  created_at             DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at             DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag           TINYINT DEFAULT 0
);

DROP TABLE IF EXISTS t_candidate_activity CASCADE;
DROP TABLE IF EXISTS t_candidate CASCADE;
CREATE TABLE t_candidate (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(100) DEFAULT 'default',
  name                  VARCHAR(100) NOT NULL,
  contact_email         VARCHAR(200),
  contact_phone         VARCHAR(20),
  skill_summary         VARCHAR(1000),
  desired_rate          DECIMAL(10,0),
  source                VARCHAR(50),
  current_stage         VARCHAR(20) NOT NULL DEFAULT '応募受付',
  next_action_date      DATE,
  converted_engineer_id BIGINT,
  version               INT NOT NULL DEFAULT 0,
  remarks               VARCHAR(1000),
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  created_by            BIGINT,
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

CREATE TABLE t_candidate_activity (
  id           BIGINT AUTO_INCREMENT PRIMARY KEY,
  candidate_id BIGINT NOT NULL,
  stage        VARCHAR(20) NOT NULL,
  reason       VARCHAR(500),
  changed_by   BIGINT,
  changed_at   DATETIME DEFAULT CURRENT_TIMESTAMP,
  remarks      VARCHAR(500),
  CONSTRAINT fk_candidate_activity_candidate FOREIGN KEY (candidate_id) REFERENCES t_candidate(id)
);

-- m_menu: H2 DDL is not rolled back; keep shared table. Re-seed keys below.
DELETE FROM t_role_menu WHERE menu_id IN (SELECT id FROM m_menu WHERE menu_key IN ('dashboard','engineer','customer','project','proposal','contract','ai','ai-evaluation','email','user','compliance-gate','lifecycle','myLifecycle'));
DELETE FROM m_menu WHERE menu_key IN ('dashboard','engineer','customer','project','proposal','contract','ai','ai-evaluation','email','user','compliance-gate','lifecycle','myLifecycle');
-- @Sqlで共有H2 schemaを再構築した後も、画面レンダリングに必要な管理者メニューを保持する。
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order) VALUES
  ('dashboard', 'ダッシュボード', '/dashboard', '/api/dashboard', 1),
  ('engineer',  '要員管理',       '/engineer',  '/api/engineers', 2),
  ('customer',  '顧客管理',       '/customer',  '/api/customers', 3),
  ('project',   '案件管理',       '/project',   '/api/projects', 4),
  ('proposal',  '提案管理',       '/proposal',  '/api/proposals', 5),
  ('contract',  '契約管理',       '/contract',  '/api/contracts', 6),
  ('ai',        'AI機能',         '/ai',        '/api/ai', 7),
  ('ai-evaluation', 'AI評価',     '/ai/evaluation', '/api/ai/evaluations', 73),
  ('email',     'メールテンプレート', '/email/template', '/api/email-templates', 8),
  ('user',      'ユーザー管理',   '/user',       '/api/users', 9),
  ('compliance-gate', '派遣コンプライアンスG2', '/compliance-gate', '/api/compliance-gate', 73),
  ('lifecycle', 'ライフサイクル管理', '/lifecycle', '/api/lifecycle', 25),
  ('myLifecycle', 'マイライフサイクル', '/my/lifecycle', '/api/my/lifecycle', 26);

-- t_role_menu: H2 DDL is not rolled back; keep shared table. Idempotent seed only.
INSERT INTO t_role_menu (role, menu_id)
SELECT '管理者', m.id FROM m_menu m
WHERE m.menu_key IN ('dashboard','engineer','customer','project','proposal','contract','ai','ai-evaluation','email','user','compliance-gate','lifecycle','myLifecycle')
  AND NOT EXISTS (SELECT 1 FROM t_role_menu rm WHERE rm.role = '管理者' AND rm.menu_id = m.id);
INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM m_menu m
CROSS JOIN (SELECT '営業' AS role UNION ALL SELECT 'HR' UNION ALL SELECT 'マネージャー') r
WHERE m.menu_key IN ('dashboard','engineer','customer','project','proposal','contract','ai','ai-evaluation','email','user','compliance-gate','lifecycle')
  AND m.menu_key <> 'user' AND m.menu_key <> 'ai-evaluation'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu rm WHERE rm.role = r.role AND rm.menu_id = m.id);
INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM m_menu m
CROSS JOIN (SELECT '営業' AS role UNION ALL SELECT 'マネージャー') r
WHERE m.menu_key = 'ai-evaluation'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu rm WHERE rm.role = r.role AND rm.menu_id = m.id);
INSERT INTO t_role_menu (role, menu_id)
SELECT '要員', m.id FROM m_menu m
WHERE m.menu_key = 'myLifecycle'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu rm WHERE rm.role = '要員' AND rm.menu_id = m.id);

-- V242（#1020）: 派遣管理メニュー（管理者とHRだけ）。権限の行は schema-dispatch-management-h2.sql。
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'dispatch-management', '派遣管理', '/dispatch-management', '/api/dispatch-management', 266
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'dispatch-management');
INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM m_menu m
CROSS JOIN (SELECT '管理者' AS role UNION ALL SELECT 'HR') r
WHERE m.menu_key = 'dispatch-management'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu rm WHERE rm.role = r.role AND rm.menu_id = m.id);

DROP TABLE IF EXISTS sys_user CASCADE;
CREATE TABLE sys_user (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id     VARCHAR(100) NOT NULL DEFAULT 'default',
  username      VARCHAR(50) NOT NULL UNIQUE,
  password      VARCHAR(255) NOT NULL,
  real_name     VARCHAR(50),
  role          VARCHAR(50) NOT NULL,
  email         VARCHAR(100),
  status        TINYINT DEFAULT 1,
  failed_count  INT DEFAULT 0,
  locked_until  DATETIME,
  -- V186: 初回ログイン時のパスワード変更要求
  password_change_required TINYINT NOT NULL DEFAULT 0,
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag  TINYINT DEFAULT 0,
  -- V189: 利用者単位の認可世代（entityへは写像しない。NF01 epoch A）
  actor_authz_epoch BIGINT NOT NULL DEFAULT 0,
  CONSTRAINT ck_sys_user_actor_authz_epoch CHECK (actor_authz_epoch >= 0)
);

INSERT INTO sys_user (username, password, real_name, role, email, status)
VALUES ('admin', 'admin123', 'システム管理者', '管理者', 'admin@ses.local', 1);

DROP TABLE IF EXISTS m_system_config CASCADE;
CREATE TABLE m_system_config (
  config_key   VARCHAR(100) PRIMARY KEY,
  config_value TEXT,
  description  VARCHAR(200)
);

DROP TABLE IF EXISTS t_ai_log CASCADE;
CREATE TABLE t_ai_log (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  request_type   VARCHAR(30),
  request_params TEXT,
  response_text  TEXT,
  tokens_used    INT,
  cost_jpy       DECIMAL(10,4),
  created_by     BIGINT,
  created_at     DATETIME DEFAULT CURRENT_TIMESTAMP
);

DROP TABLE IF EXISTS m_email_template CASCADE;
CREATE TABLE m_email_template (
  id               BIGINT AUTO_INCREMENT PRIMARY KEY,
  template_name    VARCHAR(100) NOT NULL,
  subject_template VARCHAR(500) NOT NULL,
  body_template    TEXT NOT NULL,
  template_type    VARCHAR(30),
  created_at       DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at       DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

DROP TABLE IF EXISTS t_audit_log CASCADE;
CREATE TABLE t_audit_log (
  id         BIGINT AUTO_INCREMENT PRIMARY KEY,
  username   VARCHAR(50),
  method     VARCHAR(10) NOT NULL,
  uri        VARCHAR(500) NOT NULL,
  status     INT NOT NULL,
  application_code VARCHAR(64),
  success_flag BOOLEAN NOT NULL DEFAULT TRUE,
  reference_type VARCHAR(64),
  reference_id BIGINT,
  actor_type VARCHAR(32),
  confirmation_source VARCHAR(32),
  human_user_id BIGINT,
  before_state VARCHAR(255),
  after_state VARCHAR(255),
  correlation_id VARCHAR(128),
  idempotency_key VARCHAR(128),
  invoice_id VARCHAR(100),
  digital_invoice_id VARCHAR(100),
  job_id VARCHAR(100),
  provider_operation_id VARCHAR(128),
  error_code VARCHAR(64),
  error_category VARCHAR(32),
  CONSTRAINT ck_engineer_audit_actor_type CHECK (actor_type IS NULL OR actor_type IN ('HUMAN', 'SYSTEM', 'PROVIDER', 'LEGACY_UNRESOLVED')),
  CONSTRAINT ck_engineer_audit_confirmation_source CHECK (confirmation_source IS NULL OR confirmation_source IN ('MANUAL_API', 'SCHEDULER_POLL', 'PROVIDER_SYNC', 'PROVIDER_CALLBACK', 'LEGACY_UNRESOLVED')),
  CONSTRAINT ck_engineer_audit_actor_pair CHECK (
    actor_type IS NULL AND confirmation_source IS NULL AND human_user_id IS NULL
    OR actor_type IS NOT NULL AND confirmation_source IS NOT NULL AND (
      actor_type = 'HUMAN' AND confirmation_source = 'MANUAL_API' AND human_user_id IS NOT NULL AND human_user_id > 0
      OR actor_type = 'SYSTEM' AND confirmation_source = 'SCHEDULER_POLL' AND human_user_id IS NULL
      OR actor_type = 'PROVIDER' AND confirmation_source IN ('PROVIDER_SYNC', 'PROVIDER_CALLBACK') AND human_user_id IS NULL
      OR actor_type = 'LEGACY_UNRESOLVED' AND confirmation_source = 'LEGACY_UNRESOLVED' AND human_user_id IS NULL
    )
  ),
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_engineer_audit_reference ON t_audit_log(reference_type, reference_id);
-- V194（NF08 C-1）: ATTEMPT / RESULT 監査の存在照会（claim IDの完全一致）
CREATE INDEX idx_audit_dispatch_key ON t_audit_log(idempotency_key, application_code, id);

DROP TABLE IF EXISTS t_external_api_audit CASCADE;
CREATE TABLE t_external_api_audit (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  pre_auth_principal VARCHAR(64) NOT NULL,
  post_auth_principal VARCHAR(128) NOT NULL,
  client_id VARCHAR(100), credential_version INT, key_id VARCHAR(100),
  correlation_id VARCHAR(128) NOT NULL, method VARCHAR(16) NOT NULL,
  route_template VARCHAR(200) NOT NULL,
  authentication_decision VARCHAR(64) NOT NULL, scope_decision VARCHAR(64) NOT NULL,
  data_scope_decision VARCHAR(64) NOT NULL, command_decision VARCHAR(64) NOT NULL,
  rate_decision VARCHAR(64) NOT NULL, status SMALLINT NOT NULL,
  result_code VARCHAR(64) NOT NULL, success_flag BOOLEAN NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  retention_expires_at DATETIME NOT NULL,
  CONSTRAINT chk_external_audit_principal CHECK (pre_auth_principal = 'UNAUTHENTICATED'),
  CONSTRAINT chk_external_audit_status CHECK (status >= 100 AND status <= 599)
);
CREATE INDEX idx_external_audit_created ON t_external_api_audit (created_at, id);
CREATE INDEX idx_external_audit_client ON t_external_api_audit (client_id, created_at, id);

CREATE INDEX idx_external_audit_retention ON t_external_api_audit (retention_expires_at, id);

DROP TABLE IF EXISTS t_freee_connection CASCADE;
CREATE TABLE t_freee_connection (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, company_id BIGINT, company_name VARCHAR(200),
 access_token_encrypted TEXT NOT NULL, refresh_token_encrypted TEXT, token_expires_at DATETIME,
 connected_by BIGINT, connection_status VARCHAR(32) NOT NULL DEFAULT 'CONNECTED',
 token_version INT NOT NULL DEFAULT 1, refresh_lease_token VARCHAR(64),
 refresh_lease_expires_at DATETIME,
 send_suspended_until DATETIME, send_suspension_kind VARCHAR(32),
 created_at DATETIME DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
 deleted_flag TINYINT DEFAULT 0
);
DROP TABLE IF EXISTS t_freee_employee_link CASCADE;
CREATE TABLE t_freee_employee_link (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, engineer_id BIGINT NOT NULL, freee_employee_id VARCHAR(100) NOT NULL,
 freee_company_id BIGINT, confirmed_at DATETIME, confirmed_by BIGINT,
 created_at DATETIME DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
 deleted_flag TINYINT DEFAULT 0, UNIQUE(engineer_id), UNIQUE(freee_company_id, freee_employee_id)
);

DROP TABLE IF EXISTS t_engineer_account_link CASCADE;
CREATE TABLE t_engineer_account_link (
  id          BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id   VARCHAR(100) NOT NULL DEFAULT 'default',
  engineer_id BIGINT NOT NULL UNIQUE,
  sys_user_id BIGINT NOT NULL UNIQUE,
  linked_by   BIGINT,
  linked_at   DATETIME DEFAULT CURRENT_TIMESTAMP
);

DROP TABLE IF EXISTS t_engineer_account_link_history CASCADE;
CREATE TABLE t_engineer_account_link_history (
  id               BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id        VARCHAR(100) NOT NULL DEFAULT 'default',
  engineer_id      BIGINT NOT NULL,
  sys_user_id      BIGINT NOT NULL,
  linked_by        BIGINT,
  linked_at        DATETIME,
  unlinked_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  original_link_id BIGINT
);

DROP TABLE IF EXISTS t_work_record_daily CASCADE;
CREATE TABLE t_work_record_daily (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  work_record_id BIGINT NOT NULL,
  work_date      DATE NOT NULL,
  start_time     TIME,
  end_time       TIME,
  break_minutes  INT NOT NULL DEFAULT 0,
  worked_hours   DECIMAL(6,2) NOT NULL,
  remarks        VARCHAR(200),
  created_at     DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at     DATETIME DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uq_wr_daily (work_record_id, work_date)
);

DROP TABLE IF EXISTS t_contract_price_history CASCADE;
CREATE TABLE t_contract_price_history (
  id               BIGINT AUTO_INCREMENT PRIMARY KEY,
  contract_id      BIGINT NOT NULL,
  apply_from_month CHAR(7) NOT NULL,
  selling_price    DECIMAL(10,0) NOT NULL,
  cost_price       DECIMAL(10,0) NOT NULL,
  reason           VARCHAR(300),
  created_by       BIGINT,
  created_at       DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at       DATETIME DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uq_cph (contract_id, apply_from_month)
);

DROP TABLE IF EXISTS t_resume_ingestion;
CREATE TABLE t_resume_ingestion (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id       BIGINT DEFAULT 1,
  tenant_id             VARCHAR(100) DEFAULT 'default',
  original_file_name    VARCHAR(255),
  stored_file_name      VARCHAR(120),
  file_ext              VARCHAR(10),
  status                VARCHAR(20)  NOT NULL DEFAULT '取込待ち',
  extracted_text        LONGTEXT,
  parsed_json           LONGTEXT,
  ai_provider           VARCHAR(30),
  ai_model              VARCHAR(60),
  error_message         VARCHAR(500),
  converted_engineer_id BIGINT,
  candidate_id          BIGINT,
  version               INT NOT NULL DEFAULT 0,
  review_note           VARCHAR(500),
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  created_by            BIGINT
);
CREATE INDEX IF NOT EXISTS idx_resume_ingestion_tenant_status_file
    ON t_resume_ingestion (tenant_id, status, stored_file_name, deleted_flag);

DROP TABLE IF EXISTS t_project_ingestion;
CREATE TABLE t_project_ingestion (
  id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id     BIGINT DEFAULT 1,
  tenant_id           VARCHAR(100) DEFAULT 'default',
  source_type         VARCHAR(10) NOT NULL,
  original_file_name  VARCHAR(255),
  stored_file_name    VARCHAR(120),
  raw_text            LONGTEXT,
  status              VARCHAR(20) NOT NULL DEFAULT '取込待ち',
  parsed_json         LONGTEXT,
  ai_provider         VARCHAR(30),
  ai_model            VARCHAR(60),
  error_message       VARCHAR(500),
  converted_project_id BIGINT,
  review_note         VARCHAR(500),
  created_at          DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at          DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag        TINYINT NOT NULL DEFAULT 0,
  created_by          BIGINT,
  version             INT NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_project_ingestion_tenant_status
    ON t_project_ingestion (tenant_id, status, deleted_flag, id);

DROP TABLE IF EXISTS t_bp_availability;
CREATE TABLE t_bp_availability (
  id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id    BIGINT DEFAULT 1,
  tenant_id          VARCHAR(100) DEFAULT 'default',
  initial_name       VARCHAR(50),
  bp_company         VARCHAR(120),
  bp_company_id      BIGINT,
  skills_json        LONGTEXT,
  unit_price         BIGINT,
  available_from     DATE,
  experience_years   INT,
  status             VARCHAR(20) NOT NULL DEFAULT '提案可能',
  promoted_engineer_id BIGINT,
  remarks            VARCHAR(500),
  created_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag       TINYINT NOT NULL DEFAULT 0,
  created_by         BIGINT,
  version            INT NOT NULL DEFAULT 0
);

DROP TABLE IF EXISTS t_bp_availability_ingestion;
CREATE TABLE t_bp_availability_ingestion (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id       BIGINT,
  original_file_name    VARCHAR(255),
  stored_file_name      VARCHAR(120),
  file_ext              VARCHAR(10)  NOT NULL,
  status                VARCHAR(20)  NOT NULL DEFAULT '取込待ち',
  extracted_text        LONGTEXT,
  parsed_json           LONGTEXT,
  ai_provider           VARCHAR(30),
  ai_model              VARCHAR(60),
  error_message         VARCHAR(500),
  converted_availability_id BIGINT,
  review_note           VARCHAR(500),
  content_hash          CHAR(64),
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  created_by            BIGINT,
  version               INT NOT NULL DEFAULT 0
);

DROP TABLE IF EXISTS m_bp_company CASCADE;
CREATE TABLE m_bp_company (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    legal_name VARCHAR(255) NOT NULL,
    name_kana VARCHAR(255),
    normalized_name VARCHAR(255),
    entity_type VARCHAR(50) NOT NULL,
    corporate_number VARCHAR(13),
    invoice_registration_number VARCHAR(14),
    invoice_reg_date DATE,
    invoice_cancel_date DATE,
    capital_band VARCHAR(50),
    employee_band VARCHAR(50),
    address VARCHAR(500),
    representative VARCHAR(100),
    status VARCHAR(50) NOT NULL DEFAULT 'ACTIVE',
    suspension_reason VARCHAR(500),
    suspension_start_date DATE,
    suspension_end_date DATE,
    suspension_approved_by BIGINT,
    rating INT DEFAULT 0,
    primary_sales_user_id BIGINT,
    compliance_applicability VARCHAR(50),
    applicability_checked_by BIGINT,
    applicability_checked_at DATETIME,
    applicability_note TEXT,
    basic_contract_name VARCHAR(200),
    basic_contract_date DATE,
    version INT NOT NULL DEFAULT 1,
    created_by BIGINT,
    deleted_flag INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE (tenant_id, normalized_name)
);

DROP TABLE IF EXISTS t_bp_contact CASCADE;
CREATE TABLE t_bp_contact (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    bp_company_id BIGINT NOT NULL,
    name VARCHAR(100) NOT NULL,
    department VARCHAR(100),
    role VARCHAR(100),
    email VARCHAR(255),
    phone VARCHAR(50),
    primary_flag INT NOT NULL DEFAULT 0,
    deleted_flag INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

DROP TABLE IF EXISTS t_bp_bank_account CASCADE;
CREATE TABLE t_bp_bank_account (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    bp_company_id BIGINT NOT NULL,
    bank_name VARCHAR(100),
    branch_name VARCHAR(100),
    account_type VARCHAR(20) DEFAULT 'ORDINARY',
    encrypted_account_number VARCHAR(500),
    account_holder VARCHAR(100),
    masked_label VARCHAR(100) NOT NULL,
    valid_from DATE NOT NULL,
    valid_to DATE,
    approval_status VARCHAR(50) NOT NULL DEFAULT 'PENDING',
    registered_by BIGINT,
    approved_by BIGINT,
    approved_at DATETIME,
    deleted_flag INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

DROP TABLE IF EXISTS t_bp_terms CASCADE;
CREATE TABLE t_bp_terms (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    bp_company_id BIGINT NOT NULL,
    effective_from DATE NOT NULL,
    effective_to DATE,
    closing_day INT NOT NULL DEFAULT 31,
    payment_month_offset INT NOT NULL DEFAULT 1,
    payment_day INT NOT NULL DEFAULT 30,
    fee_bearer VARCHAR(20) NOT NULL DEFAULT 'PAYEE',
    payment_method VARCHAR(50) NOT NULL DEFAULT 'BANK_TRANSFER',
    fee_bearer_exception_reason VARCHAR(500),
    fee_bearer_approved_by BIGINT,
    fee_bearer_approved_at DATETIME,
    max_payment_days INT NOT NULL DEFAULT 60,
    version INT NOT NULL DEFAULT 1,
    deleted_flag INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

DROP TABLE IF EXISTS t_engineer_bp_affiliation CASCADE;
CREATE TABLE t_engineer_bp_affiliation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    engineer_id BIGINT NOT NULL,
    bp_company_id BIGINT NOT NULL,
    valid_from DATE NOT NULL,
    valid_to DATE,
    deleted_flag INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    open_engineer_id BIGINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 AND valid_to IS NULL THEN engineer_id ELSE NULL END),
    active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END),
    UNIQUE (engineer_id, valid_from, active_slot),
    UNIQUE (open_engineer_id)
);

DROP TABLE IF EXISTS t_bp_evaluation CASCADE;
CREATE TABLE t_bp_evaluation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    bp_company_id BIGINT NOT NULL,
    period VARCHAR(20) NOT NULL,
    quality_score INT DEFAULT 0,
    response_score INT DEFAULT 0,
    retention_score INT DEFAULT 0,
    compliance_score INT DEFAULT 0,
    billing_accuracy_score INT DEFAULT 0,
    comment TEXT,
    evaluated_by BIGINT,
    deleted_flag INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

DROP TABLE IF EXISTS t_bp_price_negotiation CASCADE;
CREATE TABLE t_bp_price_negotiation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id BIGINT NOT NULL DEFAULT 1,
    bp_company_id BIGINT NOT NULL,
    requested_at DATE NOT NULL,
    responded_at DATE,
    status VARCHAR(50) NOT NULL DEFAULT 'REQUESTED',
    requested_amount DECIMAL(15, 2),
    agreed_amount DECIMAL(15, 2),
    summary TEXT,
    document_id BIGINT,
    negotiated_at DATETIME,
    counterpart_name VARCHAR(200),
    current_amount DECIMAL(15, 2),
    result_summary TEXT,
    contract_id BIGINT,
    recorded_by VARCHAR(100),
    responded_by VARCHAR(100),
    deleted_flag INT NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

DROP TABLE IF EXISTS t_bank_deposit;
CREATE TABLE t_bank_deposit (
  id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
  freee_deposit_id    VARCHAR(64) NOT NULL,
  deposit_date        DATE NOT NULL,
  amount              DECIMAL(12,0) NOT NULL,
  payer_name          VARCHAR(200),
  status              VARCHAR(10) NOT NULL DEFAULT '未消込',
  matched_invoice_id  BIGINT,
  matched_payment_id  BIGINT,
  remarks             VARCHAR(300),
  created_at          DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at          DATETIME DEFAULT CURRENT_TIMESTAMP,
  UNIQUE (freee_deposit_id)
);

DROP TABLE IF EXISTS shedlock;
CREATE TABLE shedlock (
  name       VARCHAR(64)  NOT NULL,
  lock_until TIMESTAMP(3) NOT NULL,
  locked_at  TIMESTAMP(3) NOT NULL,
  locked_by  VARCHAR(255) NOT NULL,
  PRIMARY KEY (name)
);

DROP TABLE IF EXISTS t_engineer_accounting_history CASCADE;
DROP TABLE IF EXISTS t_organization_relation_history CASCADE;
DROP TABLE IF EXISTS t_monthly_accounting_dimension CASCADE;
DROP TABLE IF EXISTS t_management_budget CASCADE;
DROP TABLE IF EXISTS t_user_organization CASCADE;
DROP TABLE IF EXISTS m_cost_center CASCADE;
DROP TABLE IF EXISTS m_organization_unit CASCADE;

CREATE TABLE t_organization_relation_history (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  organization_id BIGINT NOT NULL,
  parent_id BIGINT,
  status VARCHAR(20) NOT NULL,
  valid_from DATE NOT NULL,
  valid_to DATE,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0
);

CREATE TABLE t_engineer_accounting_history (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  engineer_id BIGINT NOT NULL,
  organization_id BIGINT,
  organization_history_status VARCHAR(20) NOT NULL DEFAULT 'KNOWN',
  cost_center_id BIGINT,
  expected_unit_price DECIMAL(12,0),
  valid_from DATE NOT NULL,
  valid_to DATE,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0
);

CREATE TABLE m_organization_unit (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id BIGINT,
  legal_entity_id BIGINT,
  code VARCHAR(50) NOT NULL,
  name VARCHAR(200) NOT NULL,
  type VARCHAR(20) NOT NULL,
  parent_id BIGINT,
  valid_from DATE NOT NULL,
  valid_to DATE,
  status VARCHAR(20) NOT NULL DEFAULT '有効',
  merged_into BIGINT,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  legal_entity_key BIGINT AS (COALESCE(legal_entity_id, 0)),
  -- V189: 組織部分木単位のscope世代（entityへは写像しない。NF01 epoch A）
  org_scope_epoch BIGINT NOT NULL DEFAULT 0,
  active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END),
  UNIQUE (legal_entity_key, code, valid_from, active_slot),
  CONSTRAINT ck_org_scope_epoch CHECK (org_scope_epoch >= 0)
);

CREATE TABLE t_user_organization (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  user_id BIGINT NOT NULL,
  organization_id BIGINT NOT NULL,
  position_name VARCHAR(100),
  manager_user_id BIGINT,
  primary_flag TINYINT NOT NULL DEFAULT 0,
  valid_from DATE NOT NULL,
  valid_to DATE,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  active_primary_user_id BIGINT AS (CASE WHEN primary_flag = 1 AND valid_to IS NULL AND deleted_flag = 0
                                         THEN user_id ELSE NULL END),
  UNIQUE (active_primary_user_id),
  active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END),
  UNIQUE (user_id, organization_id, valid_from, active_slot)
);

CREATE TABLE m_cost_center (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id BIGINT,
  code VARCHAR(50) NOT NULL,
  name VARCHAR(200) NOT NULL,
  organization_id BIGINT,
  valid_from DATE NOT NULL,
  valid_to DATE,
  status VARCHAR(20) NOT NULL DEFAULT '有効',
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0
);

CREATE TABLE t_management_budget (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  organization_id BIGINT NOT NULL,
  cost_center_id BIGINT,
  budget_month DATE NOT NULL,
  revenue DECIMAL(15,0) NOT NULL DEFAULT 0,
  gross_profit DECIMAL(15,0) NOT NULL DEFAULT 0,
  utilization_count INT NOT NULL DEFAULT 0,
  hire_count INT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  cost_center_key BIGINT AS (COALESCE(cost_center_id, 0)),
  UNIQUE (organization_id, cost_center_key, budget_month)
);

CREATE TABLE t_monthly_accounting_dimension (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  work_month DATE NOT NULL,
  source_type VARCHAR(50) NOT NULL,
  source_id BIGINT NOT NULL,
  organization_id BIGINT,
  cost_center_id BIGINT,
  sales_user_id BIGINT,
  revenue DECIMAL(15,0) NOT NULL DEFAULT 0,
  cost DECIMAL(15,0) NOT NULL DEFAULT 0,
  snapshot_at DATETIME NOT NULL,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP
);

-- V181相当。月次締め（tenant×月）。confirmed_at NULL = 未締め。
DROP TABLE IF EXISTS t_monthly_closing CASCADE;
CREATE TABLE t_monthly_closing (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100),
  work_month VARCHAR(7) NOT NULL,
  confirmed_by BIGINT,
  confirmed_at DATETIME,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE (tenant_id, work_month)
);
CREATE INDEX IF NOT EXISTS idx_monthly_closing_tenant_confirmed
  ON t_monthly_closing (tenant_id, confirmed_at, work_month);

-- V306相当（#1689）。客先工数差異の確認記録（tenant×要員×月で1行）。
DROP TABLE IF EXISTS t_attendance_discrepancy_confirmation CASCADE;
CREATE TABLE t_attendance_discrepancy_confirmation (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL,
  engineer_id BIGINT NOT NULL,
  work_month VARCHAR(7) NOT NULL,
  reason VARCHAR(500) NOT NULL,
  confirmed_by BIGINT,
  confirmed_at DATETIME(6),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE (tenant_id, engineer_id, work_month)
);
CREATE INDEX IF NOT EXISTS idx_attendance_discrepancy_confirmation_month
  ON t_attendance_discrepancy_confirmation (tenant_id, work_month);

DROP TABLE IF EXISTS t_break_glass_incident CASCADE;
CREATE TABLE t_break_glass_incident (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  incident_key VARCHAR(64) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  reason VARCHAR(500) NOT NULL,
  idp_outage_confirmed TINYINT NOT NULL DEFAULT 0,
  correlation_id VARCHAR(100) NOT NULL,
  allowed_actions VARCHAR(1000) NOT NULL DEFAULT 'dashboard.view',
  requested_by BIGINT NOT NULL,
  approved_by_1 BIGINT,
  approved_at_1 DATETIME,
  approved_by_2 BIGINT,
  approved_at_2 DATETIME,
  enabled_from DATETIME,
  enabled_until DATETIME NOT NULL,
  closed_by BIGINT,
  closed_at DATETIME,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE (tenant_id, incident_key)
);

DROP TABLE IF EXISTS t_mfa_attempt_guard CASCADE;
CREATE TABLE t_mfa_attempt_guard (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  user_id BIGINT NOT NULL,
  session_key_hash VARCHAR(128),
  source_hash VARCHAR(128),
  failed_count INT NOT NULL DEFAULT 0,
  window_started_at DATETIME,
  locked_until DATETIME,
  long_window_started_at DATETIME,
  long_failed_count INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE (user_id)
);

DROP TABLE IF EXISTS t_persistent_session CASCADE;
CREATE TABLE t_persistent_session (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  session_id VARCHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  auth_type VARCHAR(20) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  revoked_at DATETIME,
  revoked_by BIGINT,
  revoke_reason VARCHAR(200),
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  expires_at DATETIME NOT NULL,
  UNIQUE (session_id)
);

-- 承認責任者entityのMyBatis生成SELECTが孤立schemaでも失敗しないよう最終形を再現する。
CREATE TABLE IF NOT EXISTS t_approval_responsibility (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id BIGINT NOT NULL DEFAULT 1,
  responsibility_type VARCHAR(30) NOT NULL,
  organization_id BIGINT,
  user_id BIGINT NOT NULL,
  valid_from DATE NOT NULL,
  valid_to DATE,
  active_flag TINYINT NOT NULL DEFAULT 1,
  created_by BIGINT,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0
);

DROP TABLE IF EXISTS t_contract_acceptance_backfill CASCADE;
CREATE TABLE t_contract_acceptance_backfill (
  contract_id   BIGINT PRIMARY KEY,
  backfilled_at DATETIME DEFAULT CURRENT_TIMESTAMP
);

-- R09-P1-05: 孤児 order_line_id の拒否（t_sales_order_line 作成後にFKを追加）
ALTER TABLE t_contract ADD CONSTRAINT IF NOT EXISTS fk_contract_order_line
  FOREIGN KEY (order_line_id) REFERENCES t_sales_order_line(id);

-- S11/T068: engineer-schema-h2でも雇用勤怠entityのSELECT列を再現する。
DROP TABLE IF EXISTS t_leave_ledger CASCADE;
DROP TABLE IF EXISTS t_overtime_followup CASCADE;
DROP TABLE IF EXISTS m_overtime_agreement CASCADE;
DROP TABLE IF EXISTS t_leave_request CASCADE;
DROP TABLE IF EXISTS t_attendance_month CASCADE;
DROP TABLE IF EXISTS t_employee_attendance_break CASCADE;
DROP TABLE IF EXISTS t_employee_attendance CASCADE;
DROP TABLE IF EXISTS m_work_calendar_day CASCADE;
DROP TABLE IF EXISTS m_work_calendar CASCADE;

CREATE TABLE m_work_calendar (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id BIGINT,
  organization_id BIGINT,
  engineer_id BIGINT,
  name VARCHAR(200) NOT NULL,
  valid_from DATE NOT NULL,
  valid_to DATE,
  status VARCHAR(20) NOT NULL DEFAULT '有効',
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_work_calendar_period CHECK (valid_to IS NULL OR valid_from <= valid_to)
);
CREATE TABLE m_work_calendar_day (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  calendar_id BIGINT NOT NULL,
  calendar_date DATE NOT NULL,
  day_type VARCHAR(30) NOT NULL,
  scheduled_minutes INT,
  day_name VARCHAR(100),
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uk_work_calendar_day UNIQUE (calendar_id, calendar_date),
  CONSTRAINT chk_work_calendar_day_minutes CHECK (scheduled_minutes IS NULL OR scheduled_minutes >= 0)
);
CREATE TABLE t_employee_attendance (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  engineer_id BIGINT NOT NULL,
  legal_entity_id BIGINT,
  organization_id BIGINT,
  work_calendar_id BIGINT,
  work_date DATE NOT NULL,
  clock_in TIME,
  clock_out TIME,
  break_minutes INT NOT NULL DEFAULT 0,
  regular_minutes INT NOT NULL DEFAULT 0,
  overtime_minutes INT NOT NULL DEFAULT 0,
  holiday_minutes INT NOT NULL DEFAULT 0,
  late_night_minutes INT NOT NULL DEFAULT 0,
  work_type VARCHAR(30) NOT NULL DEFAULT '通常',
  workplace_type VARCHAR(30),
  source VARCHAR(20) NOT NULL DEFAULT 'manual',
  source_external_id VARCHAR(200),
  status VARCHAR(20) NOT NULL DEFAULT '入力中',
  remarks VARCHAR(500),
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_employee_attendance_source UNIQUE (source, source_external_id),
  CONSTRAINT chk_employee_attendance_source CHECK (
    (source IN ('manual', 'system') AND source_external_id IS NULL)
    OR (source IN ('freee', 'import') AND source_external_id IS NOT NULL)
  ),
  CONSTRAINT chk_employee_attendance_minutes CHECK (
    break_minutes >= 0 AND regular_minutes >= 0 AND overtime_minutes >= 0
    AND holiday_minutes >= 0 AND late_night_minutes >= 0
  )
);
CREATE TABLE t_employee_attendance_break (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  attendance_id BIGINT NOT NULL,
  sequence_no INT NOT NULL,
  start_offset_minutes INT NOT NULL,
  end_offset_minutes INT NOT NULL,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uk_employee_attendance_break UNIQUE (attendance_id, sequence_no),
  CONSTRAINT chk_employee_attendance_break_offset CHECK (
    start_offset_minutes >= 0 AND end_offset_minutes > start_offset_minutes
  )
);
CREATE TABLE t_attendance_month (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  engineer_id BIGINT NOT NULL,
  legal_entity_id BIGINT,
  organization_id BIGINT,
  work_month DATE NOT NULL,
  scheduled_minutes INT NOT NULL DEFAULT 0,
  worked_minutes INT NOT NULL DEFAULT 0,
  regular_minutes INT NOT NULL DEFAULT 0,
  overtime_minutes INT NOT NULL DEFAULT 0,
  holiday_minutes INT NOT NULL DEFAULT 0,
  late_night_minutes INT NOT NULL DEFAULT 0,
  leave_minutes INT NOT NULL DEFAULT 0,
  status VARCHAR(20) NOT NULL DEFAULT '入力中',
  submitted_at DATETIME,
  submitted_by BIGINT,
  approved_at DATETIME,
  approved_by BIGINT,
  closed_at DATETIME,
  closed_by BIGINT,
  close_reason VARCHAR(500),
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_attendance_month_engineer UNIQUE (engineer_id, work_month),
  CONSTRAINT chk_attendance_month_month_start CHECK (DAYOFMONTH(work_month) = 1),
  CONSTRAINT chk_attendance_month_minutes CHECK (
    scheduled_minutes >= 0 AND worked_minutes >= 0 AND regular_minutes >= 0
    AND overtime_minutes >= 0 AND holiday_minutes >= 0 AND late_night_minutes >= 0
    AND leave_minutes >= 0
  )
);
CREATE TABLE t_leave_request (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  engineer_id BIGINT NOT NULL,
  legal_entity_id BIGINT,
  organization_id BIGINT,
  leave_type VARCHAR(30) NOT NULL,
  start_date DATE NOT NULL,
  end_date DATE NOT NULL,
  start_time TIME,
  end_time TIME,
  requested_minutes INT NOT NULL,
  reason VARCHAR(500),
  status VARCHAR(20) NOT NULL DEFAULT '申請中',
  approval_request_id BIGINT,
  approved_month_minutes VARCHAR(1000),
  version INT NOT NULL DEFAULT 0,
  created_by BIGINT,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_leave_request_period CHECK (start_date <= end_date),
  CONSTRAINT chk_leave_request_minutes CHECK (requested_minutes > 0)
);
CREATE TABLE t_leave_ledger (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  engineer_id BIGINT NOT NULL,
  legal_entity_id BIGINT,
  leave_type VARCHAR(30) NOT NULL,
  ledger_type VARCHAR(20) NOT NULL,
  amount_minutes INT NOT NULL,
  entry_date DATE NOT NULL,
  leave_request_id BIGINT,
  source VARCHAR(20) NOT NULL DEFAULT 'manual',
  source_external_id VARCHAR(200),
  remarks VARCHAR(500),
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_leave_ledger_source UNIQUE (source, source_external_id),
  CONSTRAINT chk_leave_ledger_type CHECK (ledger_type IN ('GRANT', 'CONSUME')),
  CONSTRAINT chk_leave_ledger_amount CHECK (amount_minutes > 0),
  CONSTRAINT chk_leave_ledger_source CHECK (
    (source IN ('manual', 'system') AND source_external_id IS NULL)
    OR (source = 'import' AND source_external_id IS NOT NULL)
  )
);
CREATE TABLE m_overtime_agreement (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  legal_entity_id BIGINT NOT NULL,
  valid_from DATE NOT NULL,
  valid_to DATE,
  special_clause TINYINT NOT NULL DEFAULT 0,
  normal_month_limit_minutes INT,
  normal_year_limit_minutes INT,
  special_year_limit_minutes INT,
  total_month_limit_minutes INT,
  multi_month_average_limit_minutes INT,
  exceed_month_count_limit INT,
  warning_threshold_percent INT,
  warning_recipients VARCHAR(100),
  config_json TEXT,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END),
  CONSTRAINT uk_overtime_agreement_period UNIQUE (legal_entity_id, valid_from, active_slot),
  CONSTRAINT chk_overtime_agreement_month_start CHECK (DAYOFMONTH(valid_from) = 1),
  CONSTRAINT chk_overtime_agreement_period CHECK (valid_to IS NULL OR valid_from <= valid_to),
  CONSTRAINT chk_overtime_agreement_limits CHECK (
    (normal_month_limit_minutes IS NULL OR normal_month_limit_minutes >= 0)
    AND (normal_year_limit_minutes IS NULL OR normal_year_limit_minutes >= 0)
    AND (special_year_limit_minutes IS NULL OR special_year_limit_minutes >= 0)
    AND (total_month_limit_minutes IS NULL OR total_month_limit_minutes >= 0)
    AND (multi_month_average_limit_minutes IS NULL OR multi_month_average_limit_minutes >= 0)
    AND (exceed_month_count_limit IS NULL OR exceed_month_count_limit >= 0)
    AND (warning_threshold_percent IS NULL OR warning_threshold_percent BETWEEN 0 AND 100)
  )
);
CREATE TABLE t_overtime_followup (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  engineer_id BIGINT NOT NULL,
  period_month DATE NOT NULL,
  warning_code VARCHAR(50) NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT '未対応',
  notified_at DATETIME,
  health_action_status VARCHAR(30),
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_overtime_followup UNIQUE (engineer_id, period_month, warning_code),
  CONSTRAINT chk_overtime_followup_month_start CHECK (DAYOFMONTH(period_month) = 1)
);
INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('overtime.limit.month-normal', '2700', '月時間外上限（分）'),
  ('overtime.limit.year-normal', '21600', '年時間外上限（分）'),
  ('overtime.limit.year-special', '43200', '特別条項年時間外上限（分）'),
  ('overtime.limit.month-total', '6000', '月合計上限（分）'),
  ('overtime.limit.multi-month-average', '4800', '複数月平均上限（分）'),
  ('overtime.limit.exceed-month-count', '6', '45時間超過月数上限（回）'),
  ('overtime.prorate-partial-month', 'false', '月中入社・退職の按分有無'),
  ('overtime.warning.threshold-percent', '80', '予兆警告閾値（%）'),
  ('overtime.warning.recipients', 'self,manager,hr', '時間外警告の通知先');

-- ============================================================
-- 派遣・準委任コンプライアンス台帳（T061 F1）
-- application-test.ymlの専用schemaと同じ列shapeを再現する。
-- ============================================================
-- ============================================================
-- 派遣・準委任コンプライアンス台豌 (T061 F1 R5)
-- application-test.yml no specialized schema (schema-dispatch-compliance-h2.sql) to same column shape.
-- ============================================================
-- ============================================================
-- 派遣・準委任コンプライアンス台豌 (T061 F1 R5)
-- application-test.yml no specialized schema (schema-dispatch-compliance-h2.sql) to same column shape.
-- ============================================================
-- ============================================================
-- 派遣・準委任コンプライアンス台豌 (T061 F1 R5)
-- application-test.yml no specialized schema (schema-dispatch-compliance-h2.sql) to same column shape.
-- ============================================================
DROP TABLE IF EXISTS t_engineer_dispatch_employment CASCADE;
DROP TABLE IF EXISTS t_document_delivery CASCADE;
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
-- ============================================================
-- 派遣・準委任コンプライアンス台豌 (T061 F1 R5)
-- application-test.yml no specialized schema (schema-dispatch-compliance-h2.sql) to same column shape.
-- ============================================================
DROP TABLE IF EXISTS t_engineer_dispatch_employment CASCADE;
DROP TABLE IF EXISTS t_document_delivery CASCADE;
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
CREATE TABLE IF NOT EXISTS m_workplace (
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
CREATE INDEX IF NOT EXISTS idx_workplace_scope ON m_workplace(tenant_id, customer_id, organization_id);
CREATE INDEX IF NOT EXISTS idx_workplace_period ON m_workplace(valid_from, valid_to);

-- V242（#1020）: 組織単位・抵触日通知・派遣元事業所。m_workplace の直後に作る（profile のFKのため）。
CREATE TABLE IF NOT EXISTS m_workplace_unit (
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
CREATE INDEX IF NOT EXISTS idx_workplace_unit_workplace ON m_workplace_unit (workplace_id);

CREATE TABLE IF NOT EXISTS t_workplace_limitation_notice (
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
CREATE INDEX IF NOT EXISTS idx_workplace_limitation_notice_workplace ON t_workplace_limitation_notice (workplace_id);

CREATE TABLE IF NOT EXISTS m_dispatch_office (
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
CREATE INDEX IF NOT EXISTS idx_dispatch_office_scope ON m_dispatch_office(tenant_id, legal_entity_id, default_flag);
-- V243（#1021）: 派遣労働者の雇用条件（要員別履歴）。t_engineer へのFKはH2では張らない
-- （このschema単体で流す試験があり、t_engineer が無い場合があるため。MySQL側はV243が張る）。
CREATE TABLE IF NOT EXISTS t_engineer_dispatch_employment (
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
CREATE INDEX IF NOT EXISTS idx_dispatch_employment_engineer
  ON t_engineer_dispatch_employment (tenant_id, engineer_id, valid_from);

CREATE TABLE IF NOT EXISTS t_contract_compliance_snapshot (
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
CREATE INDEX IF NOT EXISTS idx_compliance_snapshot_hash ON t_contract_compliance_snapshot(snapshot_hash);
CREATE INDEX IF NOT EXISTS idx_compliance_snapshot_contract ON t_contract_compliance_snapshot(contract_id);

CREATE TABLE IF NOT EXISTS t_contract_compliance_profile (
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
CREATE INDEX IF NOT EXISTS idx_profile_workplace ON t_contract_compliance_profile(workplace_id);
CREATE INDEX IF NOT EXISTS idx_profile_dispatch_office ON t_contract_compliance_profile(dispatch_office_id);
CREATE INDEX IF NOT EXISTS idx_profile_limitation ON t_contract_compliance_profile(workplace_limitation_date, organization_limitation_date);
CREATE INDEX IF NOT EXISTS idx_profile_dispatch_period ON t_contract_compliance_profile(dispatch_period_start, dispatch_period_end);

-- #1021 HK-02: 派遣労働者の雇用条件の履歴（本番 migration V243 は担当A。列名は前提で統一）。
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

CREATE TABLE IF NOT EXISTS t_contract_compliance_worker_snapshot (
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
CREATE INDEX IF NOT EXISTS idx_worker_snapshot_hash ON t_contract_compliance_worker_snapshot(snapshot_hash);
CREATE INDEX IF NOT EXISTS idx_worker_snapshot_worker ON t_contract_compliance_worker_snapshot(worker_id);

CREATE TABLE IF NOT EXISTS t_contract_compliance_worker_state (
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

CREATE TABLE IF NOT EXISTS t_compliance_snapshot_operation (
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
CREATE INDEX IF NOT EXISTS idx_snapshot_operation_contract ON t_compliance_snapshot_operation(contract_id, scope_type);

CREATE TABLE IF NOT EXISTS t_compliance_work_calendar (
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
CREATE INDEX IF NOT EXISTS idx_work_calendar_contract ON t_compliance_work_calendar(contract_id, effective_from);

CREATE TABLE IF NOT EXISTS t_compliance_break_detail (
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
CREATE INDEX IF NOT EXISTS idx_break_detail_contract ON t_compliance_break_detail(contract_id, effective_from);

CREATE TABLE IF NOT EXISTS t_compliance_complaint_history (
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
CREATE INDEX IF NOT EXISTS idx_complaint_contract ON t_compliance_complaint_history(contract_id, received_at);

CREATE TABLE IF NOT EXISTS t_employment_stability_history (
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
CREATE INDEX IF NOT EXISTS idx_employment_stability_contract ON t_employment_stability_history(contract_id, request_at);

CREATE TABLE IF NOT EXISTS t_training_history (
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
CREATE INDEX IF NOT EXISTS idx_training_contract ON t_training_history(contract_id, training_date);

CREATE TABLE IF NOT EXISTS t_career_consulting_history (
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
CREATE INDEX IF NOT EXISTS idx_career_consulting_contract ON t_career_consulting_history(contract_id, consulting_date);

CREATE TABLE IF NOT EXISTS t_planned_introduction_terms (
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
CREATE INDEX IF NOT EXISTS idx_planned_terms_contract ON t_planned_introduction_terms(contract_id, effective_from);

CREATE TABLE IF NOT EXISTS t_planned_introduction_history (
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
CREATE INDEX IF NOT EXISTS idx_planned_introduction_contract ON t_planned_introduction_history(contract_id, introduction_date);

CREATE TABLE IF NOT EXISTS t_direct_hire_dispute_history (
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
CREATE INDEX IF NOT EXISTS idx_direct_hire_dispute_contract ON t_direct_hire_dispute_history(contract_id, effective_from);

CREATE TABLE IF NOT EXISTS t_notification_difference_history (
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
CREATE INDEX IF NOT EXISTS idx_notification_difference_contract ON t_notification_difference_history(contract_id, occurred_at);

CREATE TABLE IF NOT EXISTS t_ledger_work_snapshot (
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
CREATE INDEX IF NOT EXISTS idx_ledger_work_contract ON t_ledger_work_snapshot(contract_id, work_month);

CREATE TABLE IF NOT EXISTS t_compliance_finding (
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
CREATE INDEX IF NOT EXISTS idx_finding_status_due ON t_compliance_finding(status, due_date);
CREATE INDEX IF NOT EXISTS idx_finding_contract ON t_compliance_finding(contract_id, detected_at);

CREATE TABLE IF NOT EXISTS t_document_delivery (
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
CREATE INDEX IF NOT EXISTS idx_delivery_document ON t_document_delivery(document_id, delivered_at);
CREATE INDEX IF NOT EXISTS idx_delivery_contract ON t_document_delivery(contract_id, delivered_at);
CREATE INDEX IF NOT EXISTS idx_delivery_confirmation ON t_document_delivery(confirmed_at);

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
   deleted_flag TINYINT NOT NULL DEFAULT 0, UNIQUE(tenant_id, mapping_version), UNIQUE(tenant_id, mapping_code, active_slot), UNIQUE(tenant_id, mapping_code, future_slot), UNIQUE(tenant_id, id),
   CHECK((status = 'ACTIVE' AND active_slot = 1) OR (status <> 'ACTIVE' AND active_slot IS NULL))
);
CREATE TABLE IF NOT EXISTS m_compliance_mapping_source (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', mapping_id BIGINT NOT NULL,
  source_code VARCHAR(100) NOT NULL, source_url VARCHAR(1000) NOT NULL, source_version VARCHAR(100) NOT NULL,
  confirmed_on DATE NOT NULL, effective_from DATE NOT NULL, effective_to DATE, created_by BIGINT,
  created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_by BIGINT, updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
   deleted_flag TINYINT NOT NULL DEFAULT 0, UNIQUE(tenant_id, mapping_id, source_code), UNIQUE(tenant_id, id),
   CONSTRAINT fk_g2_source_mapping FOREIGN KEY (tenant_id, mapping_id) REFERENCES m_compliance_mapping_version(tenant_id, id)
);
CREATE TABLE IF NOT EXISTS m_compliance_external_reviewer_type (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', type_code VARCHAR(100) NOT NULL,
  display_name VARCHAR(200) NOT NULL, description VARCHAR(1000), credential_label VARCHAR(200) NOT NULL,
  credential_required TINYINT NOT NULL DEFAULT 0, enabled TINYINT NOT NULL DEFAULT 1, sort_order INT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0, created_by BIGINT, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_by BIGINT,
  updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0, UNIQUE(tenant_id, type_code), UNIQUE(tenant_id, id)
);
-- V102_3: dynamic policy列（§8 NULL=UNCONFIGURED）
ALTER TABLE m_compliance_external_reviewer_type
  ADD COLUMN IF NOT EXISTS qualification_verification_required TINYINT NULL AFTER credential_required;
ALTER TABLE m_compliance_external_reviewer_type
  ADD COLUMN IF NOT EXISTS active_status_verification_required TINYINT NULL AFTER qualification_verification_required;
ALTER TABLE m_compliance_external_reviewer_type
  ADD COLUMN IF NOT EXISTS verification_source_id BIGINT NULL AFTER active_status_verification_required;
ALTER TABLE m_compliance_external_reviewer_type
  ADD COLUMN IF NOT EXISTS verification_method_id BIGINT NULL AFTER verification_source_id;
ALTER TABLE m_compliance_external_reviewer_type
  ADD COLUMN IF NOT EXISTS max_age_days INT NULL AFTER verification_method_id;
ALTER TABLE m_compliance_external_reviewer_type
  ADD COLUMN IF NOT EXISTS effective_from DATE NULL AFTER max_age_days;
ALTER TABLE m_compliance_external_reviewer_type
  ADD COLUMN IF NOT EXISTS effective_to DATE NULL AFTER effective_from;
CREATE TABLE IF NOT EXISTS m_compliance_verification_source (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  source_code VARCHAR(50) NOT NULL, source_name VARCHAR(200) NOT NULL, official_url VARCHAR(1000),
  enabled TINYINT NOT NULL DEFAULT 1, effective_from DATE, effective_to DATE, sort_order INT NOT NULL DEFAULT 0,
  created_by BIGINT, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_by BIGINT,
  updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE(tenant_id, source_code), UNIQUE(tenant_id, id)
);
CREATE TABLE IF NOT EXISTS m_compliance_verification_method (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  method_code VARCHAR(50) NOT NULL, method_name VARCHAR(200) NOT NULL, description VARCHAR(1000),
  enabled TINYINT NOT NULL DEFAULT 1, effective_from DATE, effective_to DATE, sort_order INT NOT NULL DEFAULT 0,
  created_by BIGINT, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_by BIGINT,
  updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE(tenant_id, method_code), UNIQUE(tenant_id, id)
);
CREATE TABLE IF NOT EXISTS m_compliance_mapping_review_requirement_group (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', mapping_id BIGINT NOT NULL,
  requirement_group_code VARCHAR(100) NOT NULL, display_name VARCHAR(200) NOT NULL, minimum_distinct_reviewers INT NOT NULL,
  sort_order INT NOT NULL DEFAULT 0, version INT NOT NULL DEFAULT 0, created_by BIGINT, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
   updated_by BIGINT, updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0,
   UNIQUE(tenant_id, mapping_id, requirement_group_code), UNIQUE(tenant_id, id),
   CONSTRAINT fk_g2_review_group_mapping FOREIGN KEY (tenant_id, mapping_id) REFERENCES m_compliance_mapping_version(tenant_id, id)
);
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
ALTER TABLE m_compliance_mapping_review_requirement_type
  ADD COLUMN IF NOT EXISTS qualification_verification_required_snapshot TINYINT NOT NULL DEFAULT 0 AFTER credential_required_snapshot;
ALTER TABLE m_compliance_mapping_review_requirement_type
  ADD COLUMN IF NOT EXISTS active_status_verification_required_snapshot TINYINT NOT NULL DEFAULT 0 AFTER qualification_verification_required_snapshot;
CREATE TABLE IF NOT EXISTS t_compliance_responsible_assignment (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', workplace_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
   role_code VARCHAR(40) NOT NULL DEFAULT 'COMPLIANCE_RESPONSIBLE', effective_from TIMESTAMP(6) NOT NULL, effective_to TIMESTAMP(6), active_slot TINYINT,
  assigned_by BIGINT NOT NULL, ended_by BIGINT, end_reason VARCHAR(500), version INT NOT NULL DEFAULT 0,
  created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0,
   UNIQUE(tenant_id, workplace_id, active_slot), UNIQUE(tenant_id, id),
   CHECK((effective_to IS NULL AND active_slot = 1 AND ended_by IS NULL AND end_reason IS NULL) OR (effective_to IS NOT NULL AND active_slot IS NULL AND ended_by IS NOT NULL AND end_reason IS NOT NULL)),
   CONSTRAINT fk_g2_assignment_workplace FOREIGN KEY (tenant_id, workplace_id) REFERENCES m_workplace(tenant_id, id)
);
CREATE TABLE IF NOT EXISTS t_compliance_mapping_approval_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', mapping_id BIGINT NOT NULL, mapping_version VARCHAR(50) NOT NULL,
  mapping_hash CHAR(64) NOT NULL, review_policy_hash CHAR(64) NOT NULL, assignment_id BIGINT NOT NULL, workplace_id_snapshot BIGINT NOT NULL,
  actor_id BIGINT NOT NULL, actor_display_name_snapshot VARCHAR(200) NOT NULL, actor_role_snapshot VARCHAR(50) NOT NULL, action VARCHAR(20) NOT NULL,
  event_chain_id VARCHAR(36) NOT NULL, target_event_id BIGINT, supersedes_event_id BIGINT, occurred_at TIMESTAMP(6) NOT NULL, reason VARCHAR(1000),
  evidence_document_id BIGINT, evidence_document_version_id BIGINT, evidence_document_version VARCHAR(100), evidence_document_hash CHAR(64), evidence_scan_status VARCHAR(30),
   operation_id VARCHAR(36) NOT NULL, correlation_id VARCHAR(100) NOT NULL, idempotency_key VARCHAR(200) NOT NULL, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
   UNIQUE(tenant_id, idempotency_key), UNIQUE(tenant_id, id),
   CONSTRAINT fk_g2_approval_mapping FOREIGN KEY (tenant_id, mapping_id) REFERENCES m_compliance_mapping_version(tenant_id, id),
   CONSTRAINT fk_g2_approval_assignment FOREIGN KEY (tenant_id, assignment_id) REFERENCES t_compliance_responsible_assignment(tenant_id, id),
   CONSTRAINT fk_g2_approval_workplace FOREIGN KEY (tenant_id, workplace_id_snapshot) REFERENCES m_workplace(tenant_id, id),
   CONSTRAINT fk_g2_approval_target FOREIGN KEY (tenant_id, target_event_id) REFERENCES t_compliance_mapping_approval_event(tenant_id, id),
   CONSTRAINT fk_g2_approval_supersedes FOREIGN KEY (tenant_id, supersedes_event_id) REFERENCES t_compliance_mapping_approval_event(tenant_id, id)
);
CREATE TABLE IF NOT EXISTS t_compliance_external_review_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', mapping_id BIGINT NOT NULL, mapping_version VARCHAR(50) NOT NULL,
  mapping_hash CHAR(64) NOT NULL, review_policy_hash CHAR(64) NOT NULL, requirement_group_id BIGINT NOT NULL, requirement_group_code_snapshot VARCHAR(100) NOT NULL,
  reviewer_type_id BIGINT NOT NULL, reviewer_type_code_snapshot VARCHAR(100) NOT NULL, reviewer_type_name_snapshot VARCHAR(200) NOT NULL,
  reviewer_name_snapshot VARCHAR(200) NOT NULL, organization_snapshot VARCHAR(255), credential_snapshot_encrypted CLOB, credential_key_version VARCHAR(64),
  credential_cipher_format VARCHAR(20), credential_masked_snapshot VARCHAR(255), reviewer_identity_hash CHAR(64) NOT NULL, action VARCHAR(20) NOT NULL,
  review_chain_id VARCHAR(36) NOT NULL, target_event_id BIGINT, supersedes_event_id BIGINT, reviewed_at TIMESTAMP(6) NOT NULL, valid_until TIMESTAMP(6), recorded_at TIMESTAMP(6) NOT NULL,
  evidence_document_id BIGINT, evidence_document_version_id BIGINT, evidence_document_version VARCHAR(100), evidence_document_hash CHAR(64), recorded_by BIGINT NOT NULL,
   operation_id VARCHAR(36) NOT NULL, correlation_id VARCHAR(100) NOT NULL, idempotency_key VARCHAR(200) NOT NULL, created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
   UNIQUE(tenant_id, idempotency_key), UNIQUE(tenant_id, id),
   CONSTRAINT fk_g2_external_mapping FOREIGN KEY (tenant_id, mapping_id) REFERENCES m_compliance_mapping_version(tenant_id, id),
   CONSTRAINT fk_g2_external_group FOREIGN KEY (tenant_id, requirement_group_id) REFERENCES m_compliance_mapping_review_requirement_group(tenant_id, id),
   CONSTRAINT fk_g2_external_reviewer_type FOREIGN KEY (tenant_id, reviewer_type_id) REFERENCES m_compliance_external_reviewer_type(tenant_id, id),
   CONSTRAINT fk_g2_external_target FOREIGN KEY (tenant_id, target_event_id) REFERENCES t_compliance_external_review_event(tenant_id, id),
   CONSTRAINT fk_g2_external_supersedes FOREIGN KEY (tenant_id, supersedes_event_id) REFERENCES t_compliance_external_review_event(tenant_id, id)
);
CREATE TABLE IF NOT EXISTS t_compliance_mapping_status_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', mapping_id BIGINT NOT NULL, mapping_version VARCHAR(50) NOT NULL,
  mapping_hash CHAR(64) NOT NULL, review_policy_hash CHAR(64) NOT NULL, before_status VARCHAR(30), after_status VARCHAR(30) NOT NULL,
  actor_id BIGINT NOT NULL, actor_display_name_snapshot VARCHAR(200) NOT NULL, actor_role_snapshot VARCHAR(50) NOT NULL, occurred_at TIMESTAMP(6) NOT NULL,
  expected_version INT NOT NULL, gate_snapshot_hash CHAR(64), operation_id VARCHAR(36) NOT NULL, correlation_id VARCHAR(100) NOT NULL, reason VARCHAR(1000),
   created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, UNIQUE(tenant_id, id),
   CONSTRAINT fk_g2_status_mapping FOREIGN KEY (tenant_id, mapping_id) REFERENCES m_compliance_mapping_version(tenant_id, id)
);
CREATE TABLE IF NOT EXISTS t_compliance_operation_ledger (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL DEFAULT 'default', operation_id VARCHAR(36) NOT NULL,
  operation_type VARCHAR(60) NOT NULL, idempotency_key VARCHAR(200) NOT NULL, request_hash CHAR(64) NOT NULL, state VARCHAR(20) NOT NULL,
  retryable_flag TINYINT NOT NULL DEFAULT 0, attempt_count INT NOT NULL DEFAULT 1, started_at TIMESTAMP(6) NOT NULL, lease_until TIMESTAMP(6), finished_at TIMESTAMP(6),
  result_reference_type VARCHAR(80), result_reference_id BIGINT, result_reference_version VARCHAR(100), result_summary_canonical CLOB, result_http_status INT,
  result_hash CHAR(64), failure_code VARCHAR(100), correlation_id VARCHAR(100) NOT NULL, expires_at TIMESTAMP(6), version INT NOT NULL DEFAULT 0,
  created_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP, deleted_flag TINYINT NOT NULL DEFAULT 0,
  UNIQUE(tenant_id, operation_type, idempotency_key), UNIQUE(tenant_id, operation_id),
  CHECK((state = 'SUCCEEDED' AND finished_at IS NOT NULL AND failure_code IS NULL
      AND result_summary_canonical IS NOT NULL AND result_http_status IS NOT NULL AND result_hash IS NOT NULL)
    OR (state = 'PROCESSING' AND finished_at IS NULL AND failure_code IS NULL
      AND result_reference_type IS NULL AND result_reference_id IS NULL AND result_reference_version IS NULL
      AND result_summary_canonical IS NULL AND result_http_status IS NULL AND result_hash IS NULL)
    OR (state = 'FAILED' AND finished_at IS NOT NULL AND failure_code IS NOT NULL
      AND result_reference_type IS NULL AND result_reference_id IS NULL AND result_reference_version IS NULL
      AND result_summary_canonical IS NULL AND result_http_status IS NULL AND result_hash IS NULL))
);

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
  UNIQUE(tenant_id, reviewer_subject_id, reviewer_type_id), UNIQUE(tenant_id, id),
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


-- ============================================================
-- S12 staffing-capacity-planning（T075 F1・V103相当）: 案件ポジション/配置計画/シナリオ
-- ============================================================
ALTER TABLE t_proposal ADD COLUMN IF NOT EXISTS position_id BIGINT;
ALTER TABLE t_contract ADD COLUMN IF NOT EXISTS position_id BIGINT;

DROP TABLE IF EXISTS t_staffing_scenario_allocation CASCADE;
DROP TABLE IF EXISTS t_staffing_scenario CASCADE;
DROP TABLE IF EXISTS t_allocation_plan CASCADE;
DROP TABLE IF EXISTS t_project_position CASCADE;

CREATE TABLE t_project_position (
  id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
  project_id         BIGINT NOT NULL,
  position_no        VARCHAR(50) NOT NULL,
  role_name          VARCHAR(200) NOT NULL,
  required_count     INT NOT NULL DEFAULT 1,
  skills_json        TEXT,
  unit_price_min     DECIMAL(10,0),
  unit_price_max     DECIMAL(10,0),
  start_date         DATE,
  end_date           DATE,
  location           VARCHAR(255),
  allocation_percent DECIMAL(5,2) NOT NULL DEFAULT 100,
  priority           VARCHAR(20),
  status             VARCHAR(20) NOT NULL DEFAULT '募集中',
  version            INT NOT NULL DEFAULT 0,
  created_by         BIGINT,
  created_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag       TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_project_position_count CHECK (required_count >= 1),
  CONSTRAINT chk_project_position_percent CHECK (allocation_percent > 0 AND allocation_percent <= 100),
  CONSTRAINT chk_project_position_price CHECK (unit_price_min IS NULL OR unit_price_max IS NULL OR unit_price_min <= unit_price_max),
  CONSTRAINT chk_project_position_period CHECK (end_date IS NULL OR start_date IS NULL OR start_date <= end_date),
  CONSTRAINT chk_project_position_status CHECK (status IN ('募集中','候補選定','充足','保留','取消'))
);
CREATE UNIQUE INDEX uk_project_position_no ON t_project_position(project_id, position_no);
CREATE INDEX idx_project_position_status ON t_project_position(status);
CREATE INDEX idx_project_position_period ON t_project_position(start_date, end_date);

CREATE TABLE t_allocation_plan (
  id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
  engineer_id        BIGINT NOT NULL,
  position_id        BIGINT,
  allocation_type    VARCHAR(20) NOT NULL DEFAULT '案件',
  start_date         DATE NOT NULL,
  end_date           DATE,
  allocation_percent DECIMAL(5,2) NOT NULL,
  status             VARCHAR(20) NOT NULL DEFAULT '下書き',
  source_contract_id BIGINT,
  exception_reason   VARCHAR(1000),
  approval_request_id BIGINT,
  version            INT NOT NULL DEFAULT 0,
  created_by         BIGINT,
  created_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag       TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_allocation_plan_period CHECK (end_date IS NULL OR start_date <= end_date),
  CONSTRAINT chk_allocation_plan_percent CHECK (allocation_percent > 0 AND allocation_percent <= 100),
  CONSTRAINT chk_allocation_plan_status CHECK (status IN ('下書き','確定','破棄')),
  CONSTRAINT chk_allocation_plan_type CHECK (
    (allocation_type = '案件' AND position_id IS NOT NULL)
    OR (allocation_type IN ('社内','待機') AND position_id IS NULL))
);
CREATE INDEX idx_allocation_plan_engineer_period ON t_allocation_plan(engineer_id, start_date, end_date);
CREATE INDEX idx_allocation_plan_position ON t_allocation_plan(position_id);
CREATE INDEX idx_allocation_plan_status ON t_allocation_plan(status);
CREATE INDEX idx_allocation_plan_source_contract ON t_allocation_plan(source_contract_id);

CREATE TABLE t_staffing_scenario (
  id               BIGINT AUTO_INCREMENT PRIMARY KEY,
  owner_user_id    BIGINT NOT NULL,
  name             VARCHAR(200) NOT NULL,
  base_date        DATE NOT NULL,
  shared_flag      TINYINT NOT NULL DEFAULT 0,
  assumptions_json TEXT,
  created_at       DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at       DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag     TINYINT NOT NULL DEFAULT 0
);
CREATE INDEX idx_staffing_scenario_owner ON t_staffing_scenario(owner_user_id);

CREATE TABLE t_staffing_scenario_allocation (
  id          BIGINT AUTO_INCREMENT PRIMARY KEY,
  scenario_id BIGINT NOT NULL,
  engineer_id BIGINT NOT NULL,
  position_id BIGINT,
  dates       TEXT NOT NULL,
  percent     DECIMAL(5,2) NOT NULL,
  created_at  DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at  DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT chk_scenario_alloc_percent CHECK (percent > 0 AND percent <= 100)
);
CREATE INDEX idx_scenario_alloc_scenario ON t_staffing_scenario_allocation(scenario_id);
CREATE INDEX idx_scenario_alloc_engineer ON t_staffing_scenario_allocation(engineer_id);

-- ============================================================
-- 顧客・BP外部ポータル (V104, S13 external-customer-bp-portal)
-- 本ファイルはFKを張る方針（既存t_engineer等と同じ）のため、portalもFK付きで再現する。
-- ============================================================
DROP TABLE IF EXISTS t_portal_access_log CASCADE;
DROP TABLE IF EXISTS t_portal_session CASCADE;
DROP TABLE IF EXISTS t_portal_password_reset CASCADE;
DROP TABLE IF EXISTS t_portal_terms_version CASCADE;
DROP TABLE IF EXISTS t_portal_terms_consent CASCADE;
DROP TABLE IF EXISTS t_portal_user_permission CASCADE;
DROP TABLE IF EXISTS t_portal_invitation CASCADE;
DROP TABLE IF EXISTS t_portal_user CASCADE;
DROP TABLE IF EXISTS m_portal_organization CASCADE;

CREATE TABLE m_portal_organization (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id     VARCHAR(64) NOT NULL DEFAULT 'default',
  type          VARCHAR(20) NOT NULL,
  customer_id   BIGINT,
  bp_company_id BIGINT,
  status        VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_portal_org_customer (customer_id),
  UNIQUE KEY uk_portal_org_bp (bp_company_id),
  CONSTRAINT chk_portal_org_type CHECK (type IN ('CUSTOMER','BP')),
  CONSTRAINT chk_portal_org_status CHECK (status IN ('ACTIVE','SUSPENDED')),
  CONSTRAINT fk_portal_org_customer FOREIGN KEY (customer_id) REFERENCES m_customer(id),
  CONSTRAINT fk_portal_org_bp FOREIGN KEY (bp_company_id) REFERENCES m_bp_company(id)
);

CREATE TABLE t_portal_user (
  id                     BIGINT AUTO_INCREMENT PRIMARY KEY,
  portal_org_id          BIGINT NOT NULL,
  email                  VARCHAR(255) NOT NULL,
  display_name           VARCHAR(255),
  password_hash          VARCHAR(255),
  status                 VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  mfa_policy             VARCHAR(20) NOT NULL DEFAULT 'REQUIRED',
  notify_email           TINYINT NOT NULL DEFAULT 1,
  totp_secret_encrypted  VARCHAR(255),
  totp_secret_key_version VARCHAR(64),
  mfa_enabled_at         DATETIME,
  recovery_code_hash     VARCHAR(255),
  recovery_code_used_at  DATETIME,
  last_used_step         BIGINT,
  last_login_at          DATETIME,
  version                INT NOT NULL DEFAULT 0,
  created_at             DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at             DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag           TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_portal_user_email (email),
  CONSTRAINT chk_portal_user_status CHECK (status IN ('ACTIVE','SUSPENDED')),
  CONSTRAINT chk_portal_user_mfa_policy CHECK (mfa_policy IN ('REQUIRED','OPTIONAL')),
  CONSTRAINT fk_portal_user_org FOREIGN KEY (portal_org_id) REFERENCES m_portal_organization(id)
);

CREATE TABLE t_portal_invitation (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  portal_org_id BIGINT NOT NULL,
  email         VARCHAR(255) NOT NULL,
  role          VARCHAR(50) NOT NULL DEFAULT 'MEMBER',
  token_hash    CHAR(64) NOT NULL,
  expires_at    DATETIME NOT NULL,
  used_at       DATETIME,
  cancelled_at  DATETIME,
  accepted_by   BIGINT,
  invited_by    BIGINT,
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_portal_invite_token_hash (token_hash),
  CONSTRAINT chk_portal_invite_role CHECK (role IN ('MEMBER','ADMIN')),
  CONSTRAINT fk_portal_invite_org FOREIGN KEY (portal_org_id) REFERENCES m_portal_organization(id)
);

CREATE TABLE t_portal_user_permission (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id        BIGINT NOT NULL,
  permission_key VARCHAR(100) NOT NULL,
  created_at     DATETIME DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_portal_user_permission (user_id, permission_key),
  CONSTRAINT fk_portal_user_perm_user FOREIGN KEY (user_id) REFERENCES t_portal_user(id)
);

CREATE TABLE t_portal_terms_consent (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id       BIGINT NOT NULL,
  terms_version VARCHAR(50) NOT NULL,
  consented_at  DATETIME NOT NULL,
  ip_hash       VARCHAR(64),
  terms_body_hash CHAR(64),
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_portal_terms_consent (user_id, terms_version),
  CONSTRAINT fk_portal_terms_user FOREIGN KEY (user_id) REFERENCES t_portal_user(id)
);

-- V261: パスワード再設定token・利用規約の版と本文（#1202/#1204）
CREATE TABLE t_portal_password_reset (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id       BIGINT NOT NULL,
  token_hash    CHAR(64) NOT NULL,
  expires_at    DATETIME NOT NULL,
  used_at       DATETIME,
  requested_by  VARCHAR(20) NOT NULL DEFAULT 'SELF',
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_portal_password_reset_token_hash (token_hash),
  CONSTRAINT chk_portal_password_reset_requested_by CHECK (requested_by IN ('SELF','ADMIN')),
  CONSTRAINT fk_portal_password_reset_user FOREIGN KEY (user_id) REFERENCES t_portal_user(id)
);
CREATE INDEX idx_portal_password_reset_user ON t_portal_password_reset(user_id, used_at, expires_at);

CREATE TABLE t_portal_terms_version (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  version       VARCHAR(50) NOT NULL,
  body          TEXT NOT NULL,
  body_hash     CHAR(64) NOT NULL,
  published_by  BIGINT,
  published_at  DATETIME NOT NULL,
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_portal_terms_version (version)
);

CREATE TABLE t_portal_session (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY,
  user_id       BIGINT NOT NULL,
  token_hash    CHAR(64) NOT NULL,
  issued_at     DATETIME NOT NULL,
  last_seen_at  DATETIME NOT NULL,
  idle_expires_at DATETIME NOT NULL,
  expires_at    DATETIME NOT NULL,
  ip_hash       VARCHAR(64),
  user_agent    VARCHAR(512),
  revoked_at    DATETIME,
  revoked_reason VARCHAR(100),
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_portal_session_token_hash (token_hash),
  CONSTRAINT fk_portal_session_user FOREIGN KEY (user_id) REFERENCES t_portal_user(id)
);

CREATE TABLE t_portal_access_log (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  portal_user_id BIGINT NOT NULL,
  portal_org_id  BIGINT NOT NULL,
  email          VARCHAR(255) NOT NULL,
  org_type       VARCHAR(20) NOT NULL,
  action         VARCHAR(50) NOT NULL,
  target_type    VARCHAR(50),
  target_id      BIGINT,
  ip_hash        VARCHAR(64),
  user_agent     VARCHAR(512),
  created_at     DATETIME DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_portal_access_log_org ON t_portal_access_log(portal_org_id, created_at);
CREATE INDEX idx_portal_access_log_user ON t_portal_access_log(portal_user_id, created_at);
CREATE INDEX idx_portal_access_log_action ON t_portal_access_log(action, created_at);

-- V188: ポータルユーザーと要員の紐付け（NF01 退社自動処理の対象特定）。
-- FKは置かない（共有H2のschema再投入でt_portal_user・t_engineerのDROPを妨げないため。schema-portal-user-engineer-link-h2.sqlと同じ）。
DROP TABLE IF EXISTS t_portal_user_engineer_link CASCADE;
CREATE TABLE t_portal_user_engineer_link (
  id             BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id      VARCHAR(100) NOT NULL,
  portal_user_id BIGINT NOT NULL,
  engineer_id    BIGINT NOT NULL,
  linked_by      BIGINT NOT NULL,
  linked_at      DATETIME NOT NULL,
  released_by    BIGINT,
  released_at    DATETIME,
  created_at     DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at     DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag   TINYINT NOT NULL DEFAULT 0,
  active_portal_user_id BIGINT GENERATED ALWAYS AS (
    CASE WHEN released_at IS NULL AND deleted_flag = 0 THEN portal_user_id ELSE NULL END
  )
);
CREATE UNIQUE INDEX uk_portal_user_engineer_link_active ON t_portal_user_engineer_link(active_portal_user_id);
CREATE INDEX idx_portal_user_engineer_link_engineer ON t_portal_user_engineer_link(tenant_id, engineer_id, released_at);
CREATE INDEX idx_portal_user_engineer_link_user ON t_portal_user_engineer_link(portal_user_id);

-- S15: 会計・支払連携テーブル (m_integration_connection, m_external_mapping, t_integration_job, t_integration_job_event)
DROP TABLE IF EXISTS t_integration_job_event CASCADE;
DROP TABLE IF EXISTS t_integration_job CASCADE;
DROP TABLE IF EXISTS m_external_mapping CASCADE;
DROP TABLE IF EXISTS m_integration_connection CASCADE;

CREATE TABLE m_integration_connection (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    legal_entity_id BIGINT,
    provider VARCHAR(32) NOT NULL,
    product VARCHAR(32) NOT NULL,
    external_company_id BIGINT,
    external_company_key BIGINT AS (COALESCE(external_company_id, 0)),
    company_name VARCHAR(255),
    encrypted_tokens TEXT,
    expires_at DATETIME,
    status VARCHAR(32) NOT NULL DEFAULT 'CONNECTED',
    connected_by BIGINT,
    connected_at TIMESTAMP,
    last_refreshed_at TIMESTAMP,
    token_version INT NOT NULL DEFAULT 1,
    refresh_lease_token VARCHAR(64),
    refresh_lease_expires_at DATETIME,
    send_suspended_until DATETIME,
    send_suspension_kind VARCHAR(32),
    api_call_date DATE,
    api_call_count INT NOT NULL DEFAULT 0,
    api_daily_limit_alerted_date DATE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    deleted_flag INT NOT NULL DEFAULT 0,
    version INT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uk_int_conn ON m_integration_connection (tenant_id, legal_entity_id, external_company_key, provider, product, deleted_flag);

CREATE TABLE m_external_mapping (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    connection_id BIGINT NULL,
    object_type VARCHAR(64) NOT NULL,
    internal_id BIGINT,
    internal_code VARCHAR(64) NOT NULL,
    external_id VARCHAR(64) NOT NULL,
    external_code VARCHAR(64),
    payload_snapshot TEXT,
    verified_at DATETIME,
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    deleted_flag INT NOT NULL DEFAULT 0,
    version INT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uk_ext_mapping ON m_external_mapping (connection_id, object_type, internal_code, deleted_flag);
CREATE INDEX idx_ext_mapping_conn ON m_external_mapping (connection_id, object_type);

CREATE TABLE t_integration_job (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    connection_id BIGINT NULL,
    job_type VARCHAR(64) NOT NULL,
    target_type VARCHAR(64) NOT NULL,
    target_id BIGINT NOT NULL,
    tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
    legal_entity_id BIGINT,
    organization_id BIGINT,
    idempotency_key VARCHAR(128) NOT NULL,
    payload_snapshot TEXT,
    payload_hash VARCHAR(64) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    lease_token VARCHAR(64),
    lease_expires_at DATETIME,
    attempt_count INT NOT NULL DEFAULT 0,
    max_attempts INT NOT NULL DEFAULT 5,
    next_retry_at DATETIME,
    send_wait_started_at DATETIME,
    external_id VARCHAR(128),
    adjustment_external_id VARCHAR(128),
    provider_request_id VARCHAR(128),
    correlation_id VARCHAR(100),
    provider_operation_id VARCHAR(128),
    error_code VARCHAR(64),
    error_category VARCHAR(32),
    error_message_safe VARCHAR(500),
    sent_at DATETIME,
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    deleted_flag INT NOT NULL DEFAULT 0,
    version INT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uk_int_job_idempotency ON t_integration_job (idempotency_key, deleted_flag);
CREATE INDEX idx_int_job_status ON t_integration_job (status, next_retry_at);
CREATE INDEX idx_int_job_target ON t_integration_job (target_type, target_id);

CREATE TABLE t_integration_job_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    job_id BIGINT NOT NULL,
    from_status VARCHAR(32),
    to_status VARCHAR(32) NOT NULL,
    occurred_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    safe_detail VARCHAR(1000),
    correlation_id VARCHAR(100)
);
CREATE INDEX idx_job_event_job_id ON t_integration_job_event (job_id);
-- H2 Schema for JP PINT Digital Invoice (T103)

CREATE TABLE IF NOT EXISTS t_peppol_participant (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NULL,
    legal_entity_id BIGINT NULL,
    owner_type VARCHAR(50) NOT NULL,
    owner_id BIGINT NOT NULL,
    scheme_id VARCHAR(50) NOT NULL,
    participant_id VARCHAR(100) NOT NULL,
    provider VARCHAR(50) NOT NULL,
    status VARCHAR(20) NOT NULL,
    verified_at DATETIME NULL,
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    created_by VARCHAR(50) NULL,
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    updated_by VARCHAR(50) NULL,
    deleted_flag TINYINT(1) DEFAULT 0,
    callback_active_slot TINYINT AS (CASE WHEN deleted_flag = 0 AND status = 'VERIFIED' THEN 1 ELSE NULL END),
    UNIQUE KEY uk_peppol_scope_owner (tenant_id, legal_entity_id, owner_type, owner_id),
    UNIQUE KEY uk_peppol_callback_active (provider, scheme_id, participant_id, callback_active_slot)
);

CREATE TABLE IF NOT EXISTS t_digital_invoice (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NULL,
    legal_entity_id BIGINT NULL,
    invoice_id BIGINT NULL,
    direction VARCHAR(20) NOT NULL,
    profile VARCHAR(50) NOT NULL,
    specification_version VARCHAR(20) NOT NULL,
    message_id VARCHAR(100) NOT NULL,
    provider_message_id VARCHAR(100) NULL,
    xml_document_id BIGINT NULL,
    validation_document_id BIGINT NULL,
    status VARCHAR(20) NOT NULL,
    sent_at DATETIME NULL,
    received_at DATETIME NULL,
    version BIGINT NOT NULL DEFAULT 0,
    supplier_company_id BIGINT NULL,
    purchase_order_id BIGINT NULL,
    contract_id BIGINT NULL,
    match_status VARCHAR(20) NULL,
    actor_type VARCHAR(20) NULL,
    confirmation_source VARCHAR(40) NULL,
    human_user_id BIGINT NULL,
    correlation_id VARCHAR(128) NULL,
    idempotency_key VARCHAR(190) NULL,
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    created_by VARCHAR(50) NULL,
    updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    updated_by VARCHAR(50) NULL,
    deleted_flag TINYINT(1) DEFAULT 0,
    send_active_slot TINYINT GENERATED ALWAYS AS (
        CASE
            WHEN direction = 'SEND'
             AND deleted_flag = 0
             AND status NOT IN ('CANCELLED', 'REVOKED')
            THEN 1
            ELSE NULL
        END
    ),
    UNIQUE KEY uk_digital_invoice_scope_message (tenant_id, legal_entity_id, message_id),
    UNIQUE KEY uk_digital_invoice_provider_message (provider_message_id),
    UNIQUE KEY uk_digital_invoice_scope_send (tenant_id, legal_entity_id, invoice_id, direction, profile, specification_version, send_active_slot),
    UNIQUE KEY uk_digital_invoice_scope_id (tenant_id, legal_entity_id, id),
    CONSTRAINT ck_digital_invoice_actor_pair CHECK (
        actor_type IS NOT NULL AND confirmation_source IS NOT NULL AND (
            (actor_type = 'HUMAN' AND confirmation_source = 'MANUAL_API' AND human_user_id IS NOT NULL AND human_user_id > 0)
            OR (actor_type = 'SYSTEM' AND confirmation_source = 'SCHEDULER_POLL' AND human_user_id IS NULL)
            OR (actor_type = 'PROVIDER' AND confirmation_source IN ('PROVIDER_SYNC', 'PROVIDER_CALLBACK') AND human_user_id IS NULL)
            OR (actor_type = 'LEGACY_UNRESOLVED' AND confirmation_source = 'LEGACY_UNRESOLVED' AND human_user_id IS NULL)
        )
    )
);

CREATE TABLE IF NOT EXISTS t_digital_invoice_event (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NULL,
    legal_entity_id BIGINT NULL,
    digital_invoice_id BIGINT NOT NULL,
    provider_event_id VARCHAR(100) NOT NULL,
    event_type VARCHAR(50) NOT NULL,
    event_at DATETIME NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    canonical_payload_hash VARCHAR(64),
    signature_valid TINYINT(1) NOT NULL,
    actor_type VARCHAR(20) NULL,
    confirmation_source VARCHAR(40) NULL,
    human_user_id BIGINT NULL,
    correlation_id VARCHAR(128) NULL,
    idempotency_key VARCHAR(190) NULL,
    created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    created_by VARCHAR(50) NULL,
    UNIQUE KEY uk_digital_invoice_event_provider (provider_event_id),
    CONSTRAINT fk_digital_invoice_event_scope
        FOREIGN KEY (tenant_id, legal_entity_id, digital_invoice_id)
        REFERENCES t_digital_invoice (tenant_id, legal_entity_id, id),
    CONSTRAINT ck_digital_invoice_event_actor_pair CHECK (
        actor_type IS NOT NULL AND confirmation_source IS NOT NULL AND (
            (actor_type = 'HUMAN' AND confirmation_source = 'MANUAL_API' AND human_user_id IS NOT NULL AND human_user_id > 0)
            OR (actor_type = 'SYSTEM' AND confirmation_source = 'SCHEDULER_POLL' AND human_user_id IS NULL)
            OR (actor_type = 'PROVIDER' AND confirmation_source IN ('PROVIDER_SYNC', 'PROVIDER_CALLBACK') AND human_user_id IS NULL)
            OR (actor_type = 'LEGACY_UNRESOLVED' AND confirmation_source = 'LEGACY_UNRESOLVED' AND human_user_id IS NULL)
        )
    )
);

CREATE TABLE IF NOT EXISTS t_nf09_scope_repair_queue (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    entity_type VARCHAR(40) NOT NULL,
    entity_id BIGINT NOT NULL,
    reason VARCHAR(80) NOT NULL,
    candidate_tenant_id VARCHAR(100) NULL,
    candidate_legal_entity_id BIGINT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    version INT NOT NULL DEFAULT 0,
    resolved_at DATETIME NULL,
    resolved_by BIGINT NULL,
    resolution_note VARCHAR(500) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_nf09_scope_repair_entity UNIQUE (entity_type, entity_id)
);

ALTER TABLE t_proposal ADD COLUMN IF NOT EXISTS ai_trace_id VARCHAR(36);
ALTER TABLE t_proposal ADD COLUMN IF NOT EXISTS ai_item_id BIGINT;

DROP TABLE IF EXISTS t_pwa_client_mutation CASCADE;
CREATE TABLE t_pwa_client_mutation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    client_request_id VARCHAR(80) NOT NULL,
    user_id BIGINT NOT NULL,
    user_scope_hash CHAR(64) NOT NULL,
    operation VARCHAR(160),
    screen VARCHAR(40) NOT NULL,
    work_month CHAR(7),
    payload_hash CHAR(64) NOT NULL,
    base_version INT,
    status VARCHAR(20) NOT NULL,
    response_json LONGTEXT,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at DATETIME,
    CONSTRAINT uk_pwa_client_mutation_user_request UNIQUE (user_id, client_request_id)
);
CREATE TABLE IF NOT EXISTS t_legal_entity_backfill_audit (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    entity_type VARCHAR(40) NOT NULL,
    entity_id BIGINT NOT NULL,
    previous_legal_entity_id BIGINT,
    resolved_legal_entity_id BIGINT,
    decision VARCHAR(20) NOT NULL,
    reason VARCHAR(255) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_legal_entity_backfill_audit UNIQUE (entity_type, entity_id, decision)
);

-- NF06 F1aのH2 schemaもこのisolated test schemaへ含める。
-- NF06 F1aのH2 counterpart。schema-locationsの再実行に耐える。`r`n-- validationは業務domain tableへ書き込まず、candidate registryは独立操作のみを許可する。

CREATE TABLE IF NOT EXISTS t_import_source_system (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(100)  NOT NULL,
    source_code VARCHAR(64)  NOT NULL,
    display_name VARCHAR(120) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    version_no BIGINT NOT NULL DEFAULT 1,
    lookup_key_version VARCHAR(64) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_by BIGINT NOT NULL,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_import_source_tenant_code (tenant_id, source_code),
    UNIQUE KEY uk_import_source_tenant_id (tenant_id, id),
    CONSTRAINT chk_import_source_status CHECK (status IN ('ACTIVE', 'DISABLED')),
    CONSTRAINT chk_import_source_version CHECK (version_no > 0)
);

CREATE TABLE IF NOT EXISTS t_import_mapping (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(100)  NOT NULL,
    source_system_id BIGINT NOT NULL,
    entity_type VARCHAR(24) NOT NULL,
    schema_version VARCHAR(32) NOT NULL,
    mapping_version INT NOT NULL,
    canonical_bytes BLOB NOT NULL,
    mapping_sha256 BINARY(32) NOT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_import_mapping_tenant_id (tenant_id, id),
    UNIQUE KEY uk_import_mapping_namespace (tenant_id, source_system_id, entity_type, schema_version, mapping_version),
    UNIQUE KEY uk_import_mapping_snapshot (tenant_id, id, source_system_id, entity_type, schema_version, mapping_version, mapping_sha256),
    CONSTRAINT chk_import_mapping_entity CHECK (entity_type IN ('CUSTOMER', 'ENGINEER', 'PROJECT', 'PROPOSAL', 'CONTRACT')),
    CONSTRAINT chk_import_mapping_version CHECK (mapping_version > 0),
    CONSTRAINT chk_import_mapping_size CHECK (OCTET_LENGTH(canonical_bytes) <= 32768),
    CONSTRAINT fk_import_mapping_source FOREIGN KEY (tenant_id, source_system_id)
        REFERENCES t_import_source_system (tenant_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS t_import_job (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(100)  NOT NULL,
    source_system_id BIGINT NOT NULL,
    source_version BIGINT NOT NULL,
    entity_type VARCHAR(24) NOT NULL,
    schema_version VARCHAR(32) NOT NULL,
    source_encoding VARCHAR(16) NOT NULL,
    source_sha256 BINARY(32) NOT NULL,
    legal_entity_id VARCHAR(100) NOT NULL,
    document_id BIGINT NOT NULL,
    document_version_id BIGINT NOT NULL,
    document_version_no INT NOT NULL,
    document_sha256 BINARY(32) NOT NULL,
    mapping_id BIGINT NULL,
    mapping_version INT NULL,
    mapping_sha256 BINARY(32) NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'UPLOADED',
    version_no BIGINT NOT NULL DEFAULT 1,
    lease_owner VARCHAR(128) NULL,
    lease_generation BIGINT NOT NULL DEFAULT 0,
    lease_expires_at DATETIME(6) NULL,
    active_validation_run_id BIGINT NULL,
    current_validation_run_id BIGINT NULL,
    created_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_import_job_tenant_id (tenant_id, id),
    UNIQUE KEY uk_import_job_identity (tenant_id, source_system_id, entity_type, schema_version, source_sha256),
    UNIQUE KEY uk_import_job_source_snapshot (tenant_id, id, source_system_id, source_version, entity_type),
    UNIQUE KEY uk_import_job_mapping_snapshot (tenant_id, id, mapping_id, source_system_id, entity_type, schema_version, mapping_version, mapping_sha256),
    KEY idx_import_job_state (tenant_id, state, updated_at, id),
    CONSTRAINT chk_import_job_entity CHECK (entity_type IN ('CUSTOMER', 'ENGINEER', 'PROJECT', 'PROPOSAL', 'CONTRACT')),
    CONSTRAINT chk_import_job_encoding CHECK (source_encoding IN ('UTF8', 'SHIFT_JIS')),
    CONSTRAINT chk_import_job_state CHECK (state IN ('UPLOADED', 'MAPPED', 'VALIDATING', 'VALIDATED', 'BLOCKED')),
    CONSTRAINT chk_import_job_mapping_nulls CHECK ((mapping_id IS NULL AND mapping_version IS NULL AND mapping_sha256 IS NULL) OR (mapping_id IS NOT NULL AND mapping_version IS NOT NULL AND mapping_sha256 IS NOT NULL)),
    CONSTRAINT chk_import_job_lease_pair CHECK ((lease_owner IS NULL AND lease_expires_at IS NULL) OR (lease_owner IS NOT NULL AND lease_expires_at IS NOT NULL)),
    CONSTRAINT fk_import_job_source FOREIGN KEY (tenant_id, source_system_id)
        REFERENCES t_import_source_system (tenant_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT fk_import_job_document FOREIGN KEY (tenant_id, document_id)
        REFERENCES t_document (tenant_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT fk_import_job_document_version FOREIGN KEY (tenant_id, document_version_id)
        REFERENCES t_document_version (tenant_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT fk_import_job_mapping_snapshot FOREIGN KEY (tenant_id, mapping_id, source_system_id, entity_type, schema_version, mapping_version, mapping_sha256)
        REFERENCES t_import_mapping (tenant_id, id, source_system_id, entity_type, schema_version, mapping_version, mapping_sha256)
        ON UPDATE RESTRICT ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS t_import_validation_run (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(100)  NOT NULL,
    job_id BIGINT NOT NULL,
    run_no INT NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'BUILDING',
    created_lease_generation BIGINT NOT NULL,
    last_resumed_lease_generation BIGINT NOT NULL,
    active_slot TINYINT NULL DEFAULT 1,
    published_slot TINYINT NULL,
    actor_user_id BIGINT NOT NULL,
    source_system_id BIGINT NOT NULL,
    source_version BIGINT NOT NULL,
    source_code_snapshot VARCHAR(64) NOT NULL,
    entity_type VARCHAR(24) NOT NULL,
    schema_version VARCHAR(32) NOT NULL,
    source_encoding VARCHAR(16) NOT NULL,
    source_sha256 BINARY(32) NOT NULL,
    document_id BIGINT NOT NULL,
    document_version_id BIGINT NOT NULL,
    document_version_no INT NOT NULL,
    document_sha256 BINARY(32) NOT NULL,
    mapping_id BIGINT NOT NULL,
    mapping_version INT NOT NULL,
    mapping_sha256 BINARY(32) NOT NULL,
    validation_fingerprint BINARY(32) NOT NULL,
    source_row_count BIGINT NULL,
    physical_row_count BIGINT NULL,
    empty_row_count BIGINT NULL,
    accepted_row_count BIGINT NULL,
    rejected_row_count BIGINT NULL,
    finding_summary_bytes VARBINARY(8192) NULL,
    finding_summary_sha256 BINARY(32) NULL,
    expected_unit_price_accepted_known_count BIGINT NULL,
    expected_unit_price_accepted_sum_yen DECIMAL(38,0) NULL,
    expected_unit_price_rejected_known_count BIGINT NULL,
    expected_unit_price_rejected_sum_yen DECIMAL(38,0) NULL,
    expected_unit_price_excluded_count BIGINT NULL,
    unit_price_min_accepted_known_count BIGINT NULL,
    unit_price_min_accepted_sum_yen DECIMAL(38,0) NULL,
    unit_price_min_rejected_known_count BIGINT NULL,
    unit_price_min_rejected_sum_yen DECIMAL(38,0) NULL,
    unit_price_min_excluded_count BIGINT NULL,
    unit_price_max_accepted_known_count BIGINT NULL,
    unit_price_max_accepted_sum_yen DECIMAL(38,0) NULL,
    unit_price_max_rejected_known_count BIGINT NULL,
    unit_price_max_rejected_sum_yen DECIMAL(38,0) NULL,
    unit_price_max_excluded_count BIGINT NULL,
    selling_price_accepted_known_count BIGINT NULL,
    selling_price_accepted_sum_yen DECIMAL(38,0) NULL,
    selling_price_rejected_known_count BIGINT NULL,
    selling_price_rejected_sum_yen DECIMAL(38,0) NULL,
    selling_price_excluded_count BIGINT NULL,
    cost_price_accepted_known_count BIGINT NULL,
    cost_price_accepted_sum_yen DECIMAL(38,0) NULL,
    cost_price_rejected_known_count BIGINT NULL,
    cost_price_rejected_sum_yen DECIMAL(38,0) NULL,
    cost_price_excluded_count BIGINT NULL,
    amount_excluded_reason_counts VARBINARY(8192) NULL,
    amount_excluded_reason_sha256 BINARY(32) NULL,
    row_set_sha256 BINARY(32) NULL,
    summary_sha256 BINARY(32) NULL,
    started_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    sealed_at DATETIME(6) NULL,
    completed_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_import_run_tenant_id (tenant_id, id),
    UNIQUE KEY uk_import_run_job_id (tenant_id, job_id, id),
    UNIQUE KEY uk_import_run_number (tenant_id, job_id, run_no),
    UNIQUE KEY uk_import_run_active_slot (tenant_id, job_id, active_slot),
    UNIQUE KEY uk_import_run_published_slot (tenant_id, job_id, published_slot),
    UNIQUE KEY uk_import_run_provenance (tenant_id, job_id, id, source_system_id, entity_type),
    KEY idx_import_run_source (tenant_id, source_system_id, source_version),
    CONSTRAINT chk_import_run_state CHECK (state IN ('BUILDING', 'SEALED', 'COMPLETED', 'ABORTED')),
    CONSTRAINT chk_import_run_entity CHECK (entity_type IN ('CUSTOMER', 'ENGINEER', 'PROJECT', 'PROPOSAL', 'CONTRACT')),
    CONSTRAINT chk_import_run_encoding CHECK (source_encoding IN ('UTF8', 'SHIFT_JIS')),
    CONSTRAINT chk_import_run_slots CHECK ((state IN ('BUILDING', 'SEALED') AND active_slot IS NOT NULL AND active_slot = 1 AND published_slot IS NULL) OR (state = 'COMPLETED' AND active_slot IS NULL AND (published_slot IS NULL OR published_slot = 1)) OR (state = 'ABORTED' AND active_slot IS NULL AND published_slot IS NULL)),
    CONSTRAINT chk_import_run_counts CHECK ((source_row_count IS NULL OR source_row_count >= 0) AND (physical_row_count IS NULL OR physical_row_count >= 0) AND (empty_row_count IS NULL OR empty_row_count >= 0) AND (accepted_row_count IS NULL OR accepted_row_count >= 0) AND (rejected_row_count IS NULL OR rejected_row_count >= 0)),
    CONSTRAINT chk_import_run_summary_counts CHECK (
        (expected_unit_price_accepted_known_count IS NULL OR expected_unit_price_accepted_known_count >= 0) AND
        (expected_unit_price_rejected_known_count IS NULL OR expected_unit_price_rejected_known_count >= 0) AND
        (expected_unit_price_excluded_count IS NULL OR expected_unit_price_excluded_count >= 0) AND
        (unit_price_min_accepted_known_count IS NULL OR unit_price_min_accepted_known_count >= 0) AND
        (unit_price_min_rejected_known_count IS NULL OR unit_price_min_rejected_known_count >= 0) AND
        (unit_price_min_excluded_count IS NULL OR unit_price_min_excluded_count >= 0) AND
        (unit_price_max_accepted_known_count IS NULL OR unit_price_max_accepted_known_count >= 0) AND
        (unit_price_max_rejected_known_count IS NULL OR unit_price_max_rejected_known_count >= 0) AND
        (unit_price_max_excluded_count IS NULL OR unit_price_max_excluded_count >= 0) AND
        (selling_price_accepted_known_count IS NULL OR selling_price_accepted_known_count >= 0) AND
        (selling_price_rejected_known_count IS NULL OR selling_price_rejected_known_count >= 0) AND
        (selling_price_excluded_count IS NULL OR selling_price_excluded_count >= 0) AND
        (cost_price_accepted_known_count IS NULL OR cost_price_accepted_known_count >= 0) AND
        (cost_price_rejected_known_count IS NULL OR cost_price_rejected_known_count >= 0) AND
        (cost_price_excluded_count IS NULL OR cost_price_excluded_count >= 0)
    ),
    CONSTRAINT chk_import_run_amount_nulls CHECK (
        (expected_unit_price_accepted_known_count IS NULL OR ((expected_unit_price_accepted_known_count = 0 AND expected_unit_price_accepted_sum_yen IS NULL) OR (expected_unit_price_accepted_known_count > 0 AND expected_unit_price_accepted_sum_yen IS NOT NULL))) AND
        (expected_unit_price_rejected_known_count IS NULL OR ((expected_unit_price_rejected_known_count = 0 AND expected_unit_price_rejected_sum_yen IS NULL) OR (expected_unit_price_rejected_known_count > 0 AND expected_unit_price_rejected_sum_yen IS NOT NULL))) AND
        (unit_price_min_accepted_known_count IS NULL OR ((unit_price_min_accepted_known_count = 0 AND unit_price_min_accepted_sum_yen IS NULL) OR (unit_price_min_accepted_known_count > 0 AND unit_price_min_accepted_sum_yen IS NOT NULL))) AND
        (unit_price_min_rejected_known_count IS NULL OR ((unit_price_min_rejected_known_count = 0 AND unit_price_min_rejected_sum_yen IS NULL) OR (unit_price_min_rejected_known_count > 0 AND unit_price_min_rejected_sum_yen IS NOT NULL))) AND
        (unit_price_max_accepted_known_count IS NULL OR ((unit_price_max_accepted_known_count = 0 AND unit_price_max_accepted_sum_yen IS NULL) OR (unit_price_max_accepted_known_count > 0 AND unit_price_max_accepted_sum_yen IS NOT NULL))) AND
        (unit_price_max_rejected_known_count IS NULL OR ((unit_price_max_rejected_known_count = 0 AND unit_price_max_rejected_sum_yen IS NULL) OR (unit_price_max_rejected_known_count > 0 AND unit_price_max_rejected_sum_yen IS NOT NULL))) AND
        (selling_price_accepted_known_count IS NULL OR ((selling_price_accepted_known_count = 0 AND selling_price_accepted_sum_yen IS NULL) OR (selling_price_accepted_known_count > 0 AND selling_price_accepted_sum_yen IS NOT NULL))) AND
        (selling_price_rejected_known_count IS NULL OR ((selling_price_rejected_known_count = 0 AND selling_price_rejected_sum_yen IS NULL) OR (selling_price_rejected_known_count > 0 AND selling_price_rejected_sum_yen IS NOT NULL))) AND
        (cost_price_accepted_known_count IS NULL OR ((cost_price_accepted_known_count = 0 AND cost_price_accepted_sum_yen IS NULL) OR (cost_price_accepted_known_count > 0 AND cost_price_accepted_sum_yen IS NOT NULL))) AND
        (cost_price_rejected_known_count IS NULL OR ((cost_price_rejected_known_count = 0 AND cost_price_rejected_sum_yen IS NULL) OR (cost_price_rejected_known_count > 0 AND cost_price_rejected_sum_yen IS NOT NULL)))
    ),
    CONSTRAINT chk_import_run_completed_summary CHECK (state <> 'COMPLETED' OR (
        source_row_count IS NOT NULL AND physical_row_count IS NOT NULL AND empty_row_count IS NOT NULL AND
        accepted_row_count IS NOT NULL AND rejected_row_count IS NOT NULL AND
        physical_row_count = source_row_count + empty_row_count AND
        source_row_count = accepted_row_count + rejected_row_count AND
        finding_summary_bytes IS NOT NULL AND finding_summary_sha256 IS NOT NULL AND
        expected_unit_price_accepted_known_count IS NOT NULL AND expected_unit_price_rejected_known_count IS NOT NULL AND expected_unit_price_excluded_count IS NOT NULL AND
        unit_price_min_accepted_known_count IS NOT NULL AND unit_price_min_rejected_known_count IS NOT NULL AND unit_price_min_excluded_count IS NOT NULL AND
        unit_price_max_accepted_known_count IS NOT NULL AND unit_price_max_rejected_known_count IS NOT NULL AND unit_price_max_excluded_count IS NOT NULL AND
        selling_price_accepted_known_count IS NOT NULL AND selling_price_rejected_known_count IS NOT NULL AND selling_price_excluded_count IS NOT NULL AND
        cost_price_accepted_known_count IS NOT NULL AND cost_price_rejected_known_count IS NOT NULL AND cost_price_excluded_count IS NOT NULL AND
        amount_excluded_reason_counts IS NOT NULL AND amount_excluded_reason_sha256 IS NOT NULL AND
        row_set_sha256 IS NOT NULL AND summary_sha256 IS NOT NULL
    )),
    CONSTRAINT fk_import_run_job_snapshot FOREIGN KEY (tenant_id, job_id, source_system_id, source_version, entity_type)
        REFERENCES t_import_job (tenant_id, id, source_system_id, source_version, entity_type) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT fk_import_run_mapping_snapshot FOREIGN KEY (tenant_id, job_id, mapping_id, source_system_id, entity_type, schema_version, mapping_version, mapping_sha256)
        REFERENCES t_import_job (tenant_id, id, mapping_id, source_system_id, entity_type, schema_version, mapping_version, mapping_sha256)
        ON UPDATE RESTRICT ON DELETE RESTRICT
);

ALTER TABLE t_import_job
    ADD CONSTRAINT IF NOT EXISTS fk_import_job_active_run FOREIGN KEY (tenant_id, id, active_validation_run_id)
        REFERENCES t_import_validation_run (tenant_id, job_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT;

ALTER TABLE t_import_job
    ADD CONSTRAINT IF NOT EXISTS fk_import_job_current_run FOREIGN KEY (tenant_id, id, current_validation_run_id)
        REFERENCES t_import_validation_run (tenant_id, job_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT;

CREATE TABLE IF NOT EXISTS t_import_validation_row (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(100)  NOT NULL,
    job_id BIGINT NOT NULL,
    validation_run_id BIGINT NOT NULL,
    source_row_number BIGINT NOT NULL,
    source_row_sha256 BINARY(32) NOT NULL,
    canonical_fingerprint BINARY(32) NOT NULL,
    disposition VARCHAR(8) NOT NULL,
    finding_codes VARBINARY(4096) NOT NULL,
    row_commit_sha256 BINARY(32) NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_import_row_run_number (tenant_id, validation_run_id, source_row_number),
    KEY idx_import_row_job_run_order (tenant_id, job_id, validation_run_id, source_row_number),
    CONSTRAINT chk_import_row_number CHECK (source_row_number > 0),
    CONSTRAINT chk_import_row_disposition CHECK (disposition IN ('ACCEPTED', 'REJECTED')),
    CONSTRAINT fk_import_row_run FOREIGN KEY (tenant_id, job_id, validation_run_id)
        REFERENCES t_import_validation_run (tenant_id, job_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT
);

CREATE TABLE IF NOT EXISTS t_import_identity_registry (
    id BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(100)  NOT NULL,
    source_system_id BIGINT NOT NULL,
    entity_type VARCHAR(24) NOT NULL,
    lookup_key_version VARCHAR(64) NOT NULL,
    lookup_digest BINARY(32) NOT NULL,
    cipher_format_version SMALLINT NOT NULL DEFAULT 1,
    encryption_key_version VARCHAR(64) NOT NULL,
    nonce BINARY(12) NOT NULL,
    identity_ciphertext VARBINARY(512) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'CANDIDATE',
    first_job_id BIGINT NOT NULL,
    first_validation_run_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_import_identity_namespace (tenant_id, source_system_id, entity_type, lookup_digest),
    UNIQUE KEY uk_import_identity_tenant_id (tenant_id, id),
    KEY idx_import_identity_first_job (tenant_id, first_job_id),
    CONSTRAINT chk_import_identity_entity CHECK (entity_type IN ('CUSTOMER', 'ENGINEER', 'PROJECT', 'PROPOSAL', 'CONTRACT')),
    CONSTRAINT chk_import_identity_candidate CHECK (status = 'CANDIDATE'),
    CONSTRAINT chk_import_identity_format CHECK (cipher_format_version = 1),
    CONSTRAINT fk_import_identity_source FOREIGN KEY (tenant_id, source_system_id)
        REFERENCES t_import_source_system (tenant_id, id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT fk_import_identity_provenance FOREIGN KEY (tenant_id, first_job_id, first_validation_run_id, source_system_id, entity_type)
        REFERENCES t_import_validation_run (tenant_id, job_id, id, source_system_id, entity_type) ON UPDATE RESTRICT ON DELETE RESTRICT
);

-- V190: NF07 F1（catalog / policy / hold projection / DSAR request）。schema-privacy-f1-h2.sql と同じ定義。
-- 共有H2で既存表を落とさないよう CREATE TABLE IF NOT EXISTS とする（DSAR表は相互FKを持つため DROP しない）。
CREATE TABLE IF NOT EXISTS m_pii_data_element (
  id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id           VARCHAR(100) NOT NULL DEFAULT 'default',
  data_element_id     VARCHAR(128) NOT NULL,
  storage_kind        VARCHAR(20)  NOT NULL,
  storage_ref         VARCHAR(255) NOT NULL,
  data_class          VARCHAR(50)  NOT NULL DEFAULT 'UNKNOWN',
  owner_state         VARCHAR(20)  NOT NULL DEFAULT 'UNKNOWN',
  owner_ref           VARCHAR(100),
  provider_id         VARCHAR(100),
  subject_attribution VARCHAR(20)  NOT NULL DEFAULT 'UNKNOWN',
  third_party_flag    TINYINT      NOT NULL DEFAULT 1,
  inventory_status    VARCHAR(30)  NOT NULL DEFAULT 'UNKNOWN',
  inventory_ref       VARCHAR(255),
  created_at          DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at          DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  deleted_flag        TINYINT      NOT NULL DEFAULT 0,
  CONSTRAINT uk_pii_data_element UNIQUE (tenant_id, data_element_id),
  CONSTRAINT chk_pii_data_element_attribution
    CHECK (subject_attribution IN ('ATTRIBUTABLE', 'NOT_ATTRIBUTABLE', 'NO_PERSONAL_DATA', 'UNKNOWN')),
  CONSTRAINT chk_pii_data_element_storage_kind
    CHECK (storage_kind IN ('DB_COLUMN', 'FILE_OBJECT', 'AI_PAYLOAD', 'LOG_OR_BACKUP')),
  CONSTRAINT chk_pii_data_element_inventory
    CHECK (inventory_status IN ('CONFIRMED_TECHNICAL', 'PROVISIONAL', 'UNKNOWN'))
);

CREATE TABLE IF NOT EXISTS m_retention_policy (
  id                      BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id               VARCHAR(100) NOT NULL,
  policy_id               VARCHAR(128) NOT NULL,
  policy_revision         VARCHAR(64)  NOT NULL,
  module_code             VARCHAR(50)  NOT NULL,
  legal_entity_id         BIGINT,
  data_element_id         VARCHAR(128) NOT NULL,
  target_action           VARCHAR(50)  NOT NULL,
  target_provider         VARCHAR(100) NOT NULL,
  status                  VARCHAR(20)  NOT NULL DEFAULT 'CANDIDATE',
  current_key             VARCHAR(512) GENERATED ALWAYS AS (
                            CASE WHEN status = 'CURRENT'
                                 THEN CONCAT_WS('|', tenant_id, module_code,
                                                CAST(COALESCE(legal_entity_id, 0) AS VARCHAR(20)),
                                                data_element_id, target_action, target_provider)
                                 ELSE NULL END),
  envelope_schema_version INT          NOT NULL,
  envelope_canonical      BLOB         NOT NULL,
  envelope_signature      VARBINARY(1024) NOT NULL,
  envelope_digest         CHAR(64)     NOT NULL,
  authority_id            VARCHAR(100) NOT NULL,
  key_id                  VARCHAR(100) NOT NULL,
  registered_by           BIGINT       NOT NULL,
  registered_at           DATETIME(6)  NOT NULL,
  activated_by            BIGINT,
  activated_at            DATETIME(6),
  row_version             BIGINT       NOT NULL DEFAULT 0,
  CONSTRAINT uk_retention_policy_revision UNIQUE (tenant_id, policy_id, policy_revision),
  CONSTRAINT uk_retention_policy_current UNIQUE (current_key),
  CONSTRAINT chk_retention_policy_status CHECK (status IN ('CANDIDATE', 'CURRENT', 'SUPERSEDED', 'REVOKED')),
  CONSTRAINT chk_retention_policy_activation
    CHECK (status <> 'CURRENT' OR (activated_by IS NOT NULL AND activated_at IS NOT NULL)),
  CONSTRAINT chk_retention_policy_digest CHECK (CHAR_LENGTH(envelope_digest) = 64)
);

CREATE INDEX IF NOT EXISTS idx_retention_policy_lookup
  ON m_retention_policy (tenant_id, module_code, data_element_id, target_action, target_provider, status);

CREATE TABLE IF NOT EXISTS t_legal_hold (
  id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id           VARCHAR(100) NOT NULL,
  hold_id             VARCHAR(64)  NOT NULL,
  target_type         VARCHAR(20)  NOT NULL,
  subject_ref         VARCHAR(128),
  data_element_id     VARCHAR(128),
  hold_kind           VARCHAR(20)  NOT NULL DEFAULT 'UNKNOWN',
  status              VARCHAR(20)  NOT NULL,
  reason_code         VARCHAR(50)  NOT NULL,
  reason_hash         CHAR(64)     NOT NULL,
  ticket_ref          VARCHAR(100) NOT NULL,
  requested_by        BIGINT       NOT NULL,
  requested_at        DATETIME(6)  NOT NULL,
  journal_revision    BIGINT       NOT NULL,
  journal_event_hash  CHAR(64)     NOT NULL,
  released_at         DATETIME(6),
  CONSTRAINT uk_legal_hold UNIQUE (tenant_id, hold_id),
  CONSTRAINT chk_legal_hold_target
    CHECK ((target_type = 'SUBJECT' AND subject_ref IS NOT NULL AND data_element_id IS NULL)
        OR (target_type = 'DATA_ELEMENT' AND data_element_id IS NOT NULL AND subject_ref IS NULL)),
  CONSTRAINT chk_legal_hold_status CHECK (status IN ('ACTIVE', 'RELEASED')),
  CONSTRAINT chk_legal_hold_release CHECK ((status = 'RELEASED') = (released_at IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS idx_legal_hold_subject ON t_legal_hold (tenant_id, subject_ref, status);
CREATE INDEX IF NOT EXISTS idx_legal_hold_element ON t_legal_hold (tenant_id, data_element_id, status);

CREATE TABLE IF NOT EXISTS t_privacy_projection_state (
  tenant_id            VARCHAR(100) NOT NULL,
  journal_id           VARCHAR(64)  NOT NULL,
  engaged_at           DATETIME(6)  NOT NULL,
  last_applied_seq     BIGINT       NOT NULL DEFAULT 0,
  last_applied_hash    CHAR(64),
  pending_command_id   VARCHAR(64),
  pending_since        DATETIME(6),
  verified_at          DATETIME(6),
  row_version          BIGINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (tenant_id, journal_id),
  CONSTRAINT chk_projection_pending CHECK ((pending_command_id IS NULL) = (pending_since IS NULL)),
  CONSTRAINT chk_projection_seq CHECK (last_applied_seq >= 0)
);

CREATE TABLE IF NOT EXISTS t_privacy_request (
  id                       BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id                VARCHAR(100) NOT NULL,
  request_no               VARCHAR(40)  NOT NULL,
  request_type             VARCHAR(20)  NOT NULL,
  status                   VARCHAR(30)  NOT NULL,
  channel                  VARCHAR(20)  NOT NULL,
  received_at              DATETIME(6)  NOT NULL,
  due_date                 DATE,
  intake_ticket_ref        VARCHAR(128) NOT NULL,
  identity_state           VARCHAR(20)  NOT NULL DEFAULT 'UNVERIFIED',
  identity_evidence_ref    VARCHAR(128),
  identity_rule_ref        VARCHAR(128),
  identity_verified_by     BIGINT,
  identity_verified_at     DATETIME(6),
  case_owner_id            BIGINT,
  scope_snapshot_hash      CHAR(64),
  prepared_by              BIGINT,
  approved_by              BIGINT,
  approved_at              DATETIME(6),
  approved_package_id      BIGINT,
  approved_content_sha256  CHAR(64),
  delivered_by             BIGINT,
  delivered_at             DATETIME(6),
  delivery_method          VARCHAR(20),
  delivery_evidence_ref    VARCHAR(128),
  reopen_of_request_id     BIGINT,
  row_version              BIGINT       NOT NULL DEFAULT 0,
  created_by               BIGINT       NOT NULL,
  created_at               DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at               DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  deleted_flag             TINYINT      NOT NULL DEFAULT 0,
  CONSTRAINT uk_privacy_request_no UNIQUE (tenant_id, request_no),
  CONSTRAINT uk_privacy_request_tenant_id UNIQUE (tenant_id, id),
  CONSTRAINT chk_privacy_request_sod
    CHECK (approved_by IS NULL OR (prepared_by IS NOT NULL AND approved_by <> prepared_by)),
  CONSTRAINT chk_privacy_request_approval_binding
    CHECK ((approved_by IS NULL AND approved_at IS NULL AND approved_package_id IS NULL AND approved_content_sha256 IS NULL)
        OR (approved_by IS NOT NULL AND approved_at IS NOT NULL AND approved_package_id IS NOT NULL
            AND approved_content_sha256 IS NOT NULL)),
  CONSTRAINT chk_privacy_request_type
    CHECK (request_type IN ('ACCESS', 'CORRECTION', 'DELETION', 'RESTRICTION', 'OBJECTION')),
  CONSTRAINT chk_privacy_request_identity CHECK (identity_state IN ('UNVERIFIED', 'AMBIGUOUS', 'VERIFIED'))
);

ALTER TABLE t_privacy_request ADD CONSTRAINT IF NOT EXISTS fk_privacy_request_reopen
  FOREIGN KEY (tenant_id, reopen_of_request_id) REFERENCES t_privacy_request (tenant_id, id);

CREATE INDEX IF NOT EXISTS idx_privacy_request_status ON t_privacy_request (tenant_id, status, due_date);

CREATE TABLE IF NOT EXISTS t_privacy_request_subject_link (
  id                BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id         VARCHAR(100) NOT NULL,
  request_id        BIGINT       NOT NULL,
  subject_ref       VARCHAR(128) NOT NULL,
  link_state        VARCHAR(20)  NOT NULL,
  resolved_by       BIGINT,
  resolved_at       DATETIME(6),
  resolution_code   VARCHAR(50),
  CONSTRAINT uk_privacy_subject_link UNIQUE (tenant_id, request_id, subject_ref),
  CONSTRAINT chk_privacy_subject_link_state CHECK (link_state IN ('CANDIDATE', 'SELECTED', 'REJECTED')),
  CONSTRAINT fk_privacy_subject_link_request FOREIGN KEY (tenant_id, request_id)
    REFERENCES t_privacy_request (tenant_id, id)
);

CREATE TABLE IF NOT EXISTS t_privacy_action (
  id                BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id         VARCHAR(100) NOT NULL,
  request_id        BIGINT       NOT NULL,
  action_type       VARCHAR(20)  NOT NULL,
  provider_id       VARCHAR(100),
  data_element_id   VARCHAR(128),
  status            VARCHAR(20)  NOT NULL,
  idempotency_key   VARCHAR(128) NOT NULL,
  claim_token       VARCHAR(64),
  lease_until       DATETIME(6),
  result_count      INT,
  result_hash       CHAR(64),
  blocked_reason    VARCHAR(50),
  evidence_ref      VARCHAR(128),
  row_version       BIGINT       NOT NULL DEFAULT 0,
  created_at        DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT uk_privacy_action_idem UNIQUE (tenant_id, idempotency_key),
  CONSTRAINT chk_privacy_action_type CHECK (action_type IN ('SEARCH', 'EXPORT_DRAFT', 'MANUAL_ACTION')),
  CONSTRAINT chk_privacy_action_status
    CHECK (status IN ('PENDING', 'CLAIMED', 'SUCCEEDED', 'BLOCKED', 'UNKNOWN', 'FAILED')),
  CONSTRAINT fk_privacy_action_request FOREIGN KEY (tenant_id, request_id)
    REFERENCES t_privacy_request (tenant_id, id)
);

CREATE INDEX IF NOT EXISTS idx_privacy_action_request ON t_privacy_action (tenant_id, request_id, status);

CREATE TABLE IF NOT EXISTS t_privacy_export_package (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id       VARCHAR(100) NOT NULL,
  request_id      BIGINT       NOT NULL,
  stored_name     VARCHAR(255) NOT NULL,
  content_sha256  CHAR(64)     NOT NULL,
  size_bytes      BIGINT       NOT NULL,
  status          VARCHAR(20)  NOT NULL,
  purge_after     DATETIME(6)  NOT NULL,
  created_by      BIGINT       NOT NULL,
  created_at      DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  approved_by     BIGINT,
  approved_at     DATETIME(6),
  purged_at       DATETIME(6),
  CONSTRAINT uk_privacy_export_package UNIQUE (tenant_id, stored_name),
  CONSTRAINT uk_privacy_export_package_tenant_id UNIQUE (tenant_id, id),
  CONSTRAINT uk_privacy_export_package_request UNIQUE (tenant_id, id, request_id),
  CONSTRAINT chk_privacy_export_package_sod CHECK (approved_by IS NULL OR approved_by <> created_by),
  CONSTRAINT chk_privacy_export_package_approval CHECK ((approved_by IS NULL) = (approved_at IS NULL)),
  CONSTRAINT chk_privacy_export_package_status CHECK (status IN ('DRAFT', 'APPROVED', 'DELIVERED', 'PURGED')),
  CONSTRAINT chk_privacy_export_package_size CHECK (size_bytes >= 0),
  CONSTRAINT fk_privacy_export_request FOREIGN KEY (tenant_id, request_id)
    REFERENCES t_privacy_request (tenant_id, id)
);

CREATE INDEX IF NOT EXISTS idx_privacy_export_package_stored_name ON t_privacy_export_package (stored_name);

ALTER TABLE t_privacy_request ADD CONSTRAINT IF NOT EXISTS fk_privacy_request_approved_package
  FOREIGN KEY (tenant_id, approved_package_id, id) REFERENCES t_privacy_export_package (tenant_id, id, request_id);

-- V195（NF01 B0 / W3-18）: 二者確認coordinatorの7表。schema-nf01-dual-confirmation-h2.sql と同じ定義（triggerは置かない）。
-- 本fileが sys_user・m_organization_unit を DROP ... CASCADE で作り直すと、それらへのB0のFKも外れるため、
-- 表の作成と分けた ADD CONSTRAINT IF NOT EXISTS で付け直す（t_lifecycle_case・t_lifecycle_task・t_document_version はreplayが作る）。
CREATE TABLE IF NOT EXISTS t_lifecycle_dual_submission (
    id                      BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id               VARCHAR(100)  NOT NULL,
    case_id                 BIGINT        NOT NULL,
    task_id                 BIGINT        NOT NULL,
    engineer_id             BIGINT        NOT NULL,
    task_generation         BIGINT        NOT NULL,
    revision                INT           NOT NULL,
    submitter_user_id       BIGINT        NOT NULL,
    submitter_role_snapshot VARCHAR(30)   NOT NULL,
    global_epoch            BIGINT        NOT NULL,
    submitter_actor_epoch   BIGINT        NOT NULL,
    engineer_scope_epoch    BIGINT        NOT NULL,
    task_version_snapshot   INT           NOT NULL,
    evidence_canonical_json LONGTEXT      NOT NULL,
    evidence_sha256         CHAR(64)      NOT NULL,
    request_sha256          CHAR(64)      NOT NULL,
    business_comment        VARCHAR(1000),
    created_at              DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT uk_dual_submission_revision UNIQUE (tenant_id, task_id, task_generation, revision),
    CONSTRAINT uk_dual_submission_binding UNIQUE (tenant_id, task_id, task_generation, revision, id, evidence_sha256),
    CONSTRAINT uk_dual_submission_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT ck_dual_submission_nonneg CHECK (task_generation >= 0 AND revision > 0
        AND global_epoch >= 0 AND submitter_actor_epoch >= 0 AND engineer_scope_epoch >= 0)
);

CREATE TABLE IF NOT EXISTS t_lifecycle_dual_submission_document (
    tenant_id                  VARCHAR(100) NOT NULL,
    submission_id              BIGINT       NOT NULL,
    document_id                BIGINT       NOT NULL,
    document_version_id        BIGINT       NOT NULL,
    version_no                 INT          NOT NULL,
    sha256                     CHAR(64)     NOT NULL,
    evidence_eligibility_epoch BIGINT       NOT NULL,
    PRIMARY KEY (submission_id, document_id)
);

CREATE TABLE IF NOT EXISTS t_lifecycle_dual_submission_org_fence (
    tenant_id       VARCHAR(100) NOT NULL,
    submission_id   BIGINT       NOT NULL,
    organization_id BIGINT       NOT NULL,
    org_scope_epoch BIGINT       NOT NULL,
    PRIMARY KEY (submission_id, organization_id)
);

CREATE TABLE IF NOT EXISTS t_lifecycle_dual_confirmation (
    id                      BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id               VARCHAR(100)  NOT NULL,
    case_id                 BIGINT        NOT NULL,
    task_id                 BIGINT        NOT NULL,
    task_generation         BIGINT        NOT NULL,
    submission_id           BIGINT        NOT NULL,
    submission_revision     INT           NOT NULL,
    evidence_sha256         CHAR(64)      NOT NULL,
    confirmer_user_id       BIGINT        NOT NULL,
    confirmer_role_snapshot VARCHAR(30)   NOT NULL,
    global_epoch            BIGINT        NOT NULL,
    confirmer_actor_epoch   BIGINT        NOT NULL,
    decision                VARCHAR(10)   NOT NULL,
    decision_comment        VARCHAR(1000),
    decided_at              DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT uk_dual_confirmation_submission UNIQUE (tenant_id, submission_id),
    CONSTRAINT ck_dual_confirmation_decision CHECK (decision IN ('CONFIRMED', 'REJECTED'))
);

CREATE TABLE IF NOT EXISTS t_lifecycle_dual_projection (
    tenant_id          VARCHAR(100) NOT NULL,
    task_id            BIGINT       NOT NULL,
    case_id            BIGINT       NOT NULL,
    task_generation    BIGINT       NOT NULL,
    revision           INT          NOT NULL,
    submission_id      BIGINT       NOT NULL,
    evidence_sha256    CHAR(64)     NOT NULL,
    state              VARCHAR(12)  NOT NULL,
    projection_version BIGINT       NOT NULL DEFAULT 0,
    updated_at         DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (tenant_id, task_id),
    CONSTRAINT ck_dual_projection_state CHECK (state IN ('PENDING', 'CONFIRMED', 'REJECTED'))
);

CREATE TABLE IF NOT EXISTS t_lifecycle_dual_idempotency (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    case_id         BIGINT       NOT NULL,
    task_id         BIGINT       NOT NULL,
    task_generation BIGINT       NOT NULL,
    operation       VARCHAR(10)  NOT NULL,
    actor_user_id   BIGINT       NOT NULL,
    idempotency_key VARCHAR(190) NOT NULL,
    request_sha256  CHAR(64)     NOT NULL,
    submission_id   BIGINT       NOT NULL,
    confirmation_id BIGINT,
    created_at      DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT uk_dual_idempotency UNIQUE (tenant_id, task_id, task_generation, operation, actor_user_id, idempotency_key),
    CONSTRAINT ck_dual_idem_operation CHECK (operation IN ('SUBMIT', 'CONFIRM')),
    CONSTRAINT ck_dual_idem_key CHECK (CHAR_LENGTH(idempotency_key) >= 1
        AND NOT REGEXP_LIKE(idempotency_key, '[^A-Za-z0-9._~-]', 'c'))
);

CREATE TABLE IF NOT EXISTS t_lifecycle_dual_event (
    id                      BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id               VARCHAR(100) NOT NULL,
    case_id                 BIGINT,
    task_id                 BIGINT,
    task_generation         BIGINT,
    submission_id           BIGINT,
    requested_task_id       BIGINT,
    requested_submission_id BIGINT,
    actor_user_id           BIGINT       NOT NULL,
    operation               VARCHAR(10)  NOT NULL,
    event_type              VARCHAR(20)  NOT NULL,
    reason_code             VARCHAR(60),
    http_status             SMALLINT,
    attempt_count           TINYINT,
    occurred_at             DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT ck_dual_event_type CHECK (event_type IN ('SUBMITTED', 'SUPERSEDED', 'CONFIRMED', 'REJECTED', 'DENIED'))
);

CREATE INDEX IF NOT EXISTS idx_dual_event_task ON t_lifecycle_dual_event (tenant_id, task_id, occurred_at);

-- sys_user (tenant_id, id) の一意制約を明示する（MySQLのV165 uk_sys_user_tenant_id に対応。H2のMySQL modeが参照列へ
-- 暗黙に作る一意制約に頼らない）。sys_user はV1のreplayと engineer-schema-h2.sql が作り直すため、FKより先に毎回付ける。
ALTER TABLE sys_user ADD CONSTRAINT IF NOT EXISTS uk_sys_user_tenant_id UNIQUE (tenant_id, id);

-- 提出
ALTER TABLE t_lifecycle_dual_submission ADD CONSTRAINT IF NOT EXISTS fk_dual_submission_case
    FOREIGN KEY (tenant_id, case_id) REFERENCES t_lifecycle_case (tenant_id, id);
ALTER TABLE t_lifecycle_dual_submission ADD CONSTRAINT IF NOT EXISTS fk_dual_submission_task
    FOREIGN KEY (case_id, task_id) REFERENCES t_lifecycle_task (case_id, id);
ALTER TABLE t_lifecycle_dual_submission ADD CONSTRAINT IF NOT EXISTS fk_dual_submission_submitter
    FOREIGN KEY (tenant_id, submitter_user_id) REFERENCES sys_user (tenant_id, id);
-- 提出文書
ALTER TABLE t_lifecycle_dual_submission_document ADD CONSTRAINT IF NOT EXISTS fk_dual_doc_submission
    FOREIGN KEY (tenant_id, submission_id) REFERENCES t_lifecycle_dual_submission (tenant_id, id);
ALTER TABLE t_lifecycle_dual_submission_document ADD CONSTRAINT IF NOT EXISTS fk_dual_doc_version
    FOREIGN KEY (tenant_id, document_id, document_version_id) REFERENCES t_document_version (tenant_id, document_id, id);
-- 提出時の組織集合
ALTER TABLE t_lifecycle_dual_submission_org_fence ADD CONSTRAINT IF NOT EXISTS fk_dual_org_submission
    FOREIGN KEY (tenant_id, submission_id) REFERENCES t_lifecycle_dual_submission (tenant_id, id);
ALTER TABLE t_lifecycle_dual_submission_org_fence ADD CONSTRAINT IF NOT EXISTS fk_dual_org_unit
    FOREIGN KEY (organization_id) REFERENCES m_organization_unit (id);
-- 確認・差戻し
ALTER TABLE t_lifecycle_dual_confirmation ADD CONSTRAINT IF NOT EXISTS fk_dual_confirmation_submission
    FOREIGN KEY (tenant_id, task_id, task_generation, submission_revision, submission_id, evidence_sha256)
    REFERENCES t_lifecycle_dual_submission (tenant_id, task_id, task_generation, revision, id, evidence_sha256);
ALTER TABLE t_lifecycle_dual_confirmation ADD CONSTRAINT IF NOT EXISTS fk_dual_confirmation_confirmer
    FOREIGN KEY (tenant_id, confirmer_user_id) REFERENCES sys_user (tenant_id, id);
-- 現在状態
ALTER TABLE t_lifecycle_dual_projection ADD CONSTRAINT IF NOT EXISTS fk_dual_projection_case
    FOREIGN KEY (tenant_id, case_id) REFERENCES t_lifecycle_case (tenant_id, id);
ALTER TABLE t_lifecycle_dual_projection ADD CONSTRAINT IF NOT EXISTS fk_dual_projection_task
    FOREIGN KEY (case_id, task_id) REFERENCES t_lifecycle_task (case_id, id);
ALTER TABLE t_lifecycle_dual_projection ADD CONSTRAINT IF NOT EXISTS fk_dual_projection_submission
    FOREIGN KEY (tenant_id, task_id, task_generation, revision, submission_id, evidence_sha256)
    REFERENCES t_lifecycle_dual_submission (tenant_id, task_id, task_generation, revision, id, evidence_sha256);
-- 冪等性
ALTER TABLE t_lifecycle_dual_idempotency ADD CONSTRAINT IF NOT EXISTS fk_dual_idem_case
    FOREIGN KEY (tenant_id, case_id) REFERENCES t_lifecycle_case (tenant_id, id);
ALTER TABLE t_lifecycle_dual_idempotency ADD CONSTRAINT IF NOT EXISTS fk_dual_idem_actor
    FOREIGN KEY (tenant_id, actor_user_id) REFERENCES sys_user (tenant_id, id);

-- V212 の H2 変種（ENGINE・COMMENT・索引を除く。V203 の節は file の末尾までを契約の試験が読むため、その前に置く）。
DROP TABLE IF EXISTS t_user_activation;
DROP TABLE IF EXISTS t_login_throttle;
DROP TABLE IF EXISTS t_login_known_source;
DROP TABLE IF EXISTS t_account_security_event;

CREATE TABLE t_user_activation (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  user_id BIGINT NOT NULL,
  purpose VARCHAR(20) NOT NULL,
  active_purpose VARCHAR(20),
  code_hash CHAR(64) NOT NULL,
  hash_key_version VARCHAR(64) NOT NULL,
  issued_by BIGINT NOT NULL,
  bootstrap TINYINT NOT NULL DEFAULT 0,
  issued_at TIMESTAMP NOT NULL,
  expires_at TIMESTAMP NOT NULL,
  closed_at TIMESTAMP,
  closed_reason VARCHAR(20),
  closed_by BIGINT,
  pending_totp_secret VARCHAR(1024),
  pending_key_version VARCHAR(64),
  pending_created_at TIMESTAMP,
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_user_activation_active UNIQUE (tenant_id, user_id, active_purpose),
  CONSTRAINT uk_user_activation_code UNIQUE (code_hash)
);

CREATE TABLE t_login_throttle (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  kind VARCHAR(20) NOT NULL,
  account_hash CHAR(64) NOT NULL,
  source_hash CHAR(64) NOT NULL,
  window_started_at TIMESTAMP,
  attempt_count INT NOT NULL DEFAULT 0,
  blocked_until TIMESTAMP,
  touched_at TIMESTAMP NOT NULL,
  CONSTRAINT uk_login_throttle_scope UNIQUE (tenant_id, kind, account_hash, source_hash)
);

CREATE TABLE t_login_known_source (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  user_id BIGINT NOT NULL,
  source_hash CHAR(64) NOT NULL,
  last_success_at TIMESTAMP NOT NULL,
  CONSTRAINT uk_login_known_source UNIQUE (tenant_id, user_id, source_hash)
);

CREATE TABLE t_account_security_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  user_id BIGINT NOT NULL,
  event_type VARCHAR(40) NOT NULL,
  operator_user_id BIGINT,
  reason VARCHAR(200),
  bootstrap TINYINT NOT NULL DEFAULT 0,
  occurred_at TIMESTAMP NOT NULL
);

-- V201（NF07 F1 の状態・区分の列の CHECK）。schema-privacy-status-check-h2.sql と同じ定義（共有H2での再実行に備え IF NOT EXISTS）。
ALTER TABLE t_privacy_request ADD CONSTRAINT IF NOT EXISTS chk_privacy_request_status
  CHECK (status IN ('REQUESTED', 'IDENTITY_VERIFIED', 'SCOPED', 'PREVIEWED', 'APPROVAL_PENDING', 'APPROVED', 'CLAIMED',
                    'DISPATCH_AUTHORIZED', 'EXECUTING', 'CONFIRMED', 'BLOCKED', 'UNKNOWN', 'PARTIAL_FAILED', 'CANCELLED'));
ALTER TABLE t_privacy_request ADD CONSTRAINT IF NOT EXISTS chk_privacy_request_channel
  CHECK (channel IN ('EMAIL', 'POSTAL', 'WEB_FORM', 'PHONE', 'IN_PERSON', 'OTHER'));
ALTER TABLE t_privacy_request ADD CONSTRAINT IF NOT EXISTS chk_privacy_request_delivery_method
  CHECK (delivery_method IS NULL OR delivery_method IN ('EMAIL', 'POSTAL', 'IN_PERSON', 'SECURE_TRANSFER', 'OTHER'));
ALTER TABLE t_legal_hold ADD CONSTRAINT IF NOT EXISTS chk_legal_hold_kind CHECK (hold_kind IN ('UNKNOWN'));

-- V202（backup の書込み静止の信号表。RB-QUIESCE BWQ-001）。schema-backup-quiesce-h2.sql と同じ定義（ack → instance → request の順に消して作り直す）。
CREATE ALIAS IF NOT EXISTS UTC_TIMESTAMP FOR 'com.ses.test.H2MySqlTimeFunctions.utcTimestamp';
CREATE ALIAS IF NOT EXISTS CONNECTION_ID FOR 'com.ses.test.H2MySqlTimeFunctions.connectionId';
DROP TABLE IF EXISTS sys_backup_quiesce_ack CASCADE;
DROP TABLE IF EXISTS sys_backup_quiesce_instance CASCADE;
DROP TABLE IF EXISTS sys_backup_quiesce_request CASCADE;
CREATE TABLE sys_backup_quiesce_request (
    id                  BIGINT       NOT NULL AUTO_INCREMENT,
    request_token       CHAR(32)     NOT NULL,
    mode                VARCHAR(16)  NOT NULL,
    job_kind            VARCHAR(16)  NOT NULL,
    status              VARCHAR(16)  NOT NULL,
    active_slot         TINYINT GENERATED ALWAYS AS (CASE WHEN status = 'REQUESTED' THEN 1 ELSE NULL END),
    lease_seconds       INT          NOT NULL,
    requested_by        VARCHAR(64)  NOT NULL,
    protocol_version    SMALLINT     NOT NULL,
    requested_at        DATETIME(6)  NOT NULL,
    lease_expires_at    DATETIME(6)  NOT NULL,
    verify_requested_at DATETIME(6)  NULL,
    released_at         DATETIME(6)  NULL,
    release_reason      VARCHAR(32)  NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_bq_request_token UNIQUE (request_token),
    CONSTRAINT uk_bq_request_active UNIQUE (active_slot),
    CONSTRAINT ck_bq_request_mode CHECK (mode IN ('ONLINE', 'APP_STOPPED')),
    CONSTRAINT ck_bq_request_kind CHECK (job_kind IN ('FULL', 'CHECKPOINT')),
    CONSTRAINT ck_bq_request_status CHECK (status IN ('REQUESTED', 'RELEASED', 'ABORTED', 'EXPIRED')),
    CONSTRAINT ck_bq_request_reason CHECK (release_reason IS NULL
        OR release_reason IN ('COMPLETED', 'ABORTED', 'VERIFY_FAILED', 'EXPIRED', 'NEW_INSTANCE'))
);
CREATE INDEX idx_bq_request_requested_at ON sys_backup_quiesce_request (requested_at);

CREATE TABLE sys_backup_quiesce_instance (
    instance_id            CHAR(36)     NOT NULL,
    host_name              VARCHAR(255) NOT NULL,
    db_client_host         VARCHAR(255) NOT NULL,
    db_connection_id       BIGINT       NOT NULL,
    app_commit             VARCHAR(64)  NOT NULL,
    protocol_version       SMALLINT     NOT NULL,
    poll_interval_ms       INT          NOT NULL,
    heartbeat_interval_ms  INT          NOT NULL,
    fence_after_ms         INT          NOT NULL,
    max_hold_checkpoint_ms INT          NOT NULL,
    max_hold_full_ms       INT          NOT NULL,
    scheduling_enabled     TINYINT      NOT NULL,
    status                 VARCHAR(16)  NOT NULL,
    gate_state             VARCHAR(16)  NOT NULL,
    started_at             DATETIME(6)  NOT NULL,
    last_beat_at           DATETIME(6)  NOT NULL,
    stopped_at             DATETIME(6)  NULL,
    PRIMARY KEY (instance_id),
    CONSTRAINT ck_bq_instance_status CHECK (status IN ('STARTING', 'RUNNING', 'STOPPED')),
    CONSTRAINT ck_bq_instance_gate CHECK (gate_state IN ('UNARMED', 'OPEN', 'CLOSING', 'CLOSED', 'FENCED',
        'SHUTDOWN', 'DISABLED'))
);
CREATE INDEX idx_bq_instance_last_beat ON sys_backup_quiesce_instance (last_beat_at);

CREATE TABLE sys_backup_quiesce_ack (
    request_id         BIGINT        NOT NULL,
    instance_id        CHAR(36)      NOT NULL,
    state              VARCHAR(16)   NOT NULL,
    scheduler_state    VARCHAR(16)   NOT NULL,
    drain_millis       INT           NOT NULL,
    hold_until         DATETIME(6)   NULL,
    observed_app_hosts VARCHAR(1024) NOT NULL,
    observed_at        DATETIME(6)   NOT NULL,
    refuse_reason      VARCHAR(64)   NULL,
    acked_at           DATETIME(6)   NOT NULL,
    resumed_at         DATETIME(6)   NULL,
    resume_reason      VARCHAR(32)   NULL,
    PRIMARY KEY (request_id, instance_id),
    CONSTRAINT fk_bq_ack_request FOREIGN KEY (request_id) REFERENCES sys_backup_quiesce_request (id) ON DELETE CASCADE,
    CONSTRAINT ck_bq_ack_state CHECK (state IN ('QUIESCED', 'REFUSED', 'RESUMED')),
    CONSTRAINT ck_bq_ack_scheduler CHECK (scheduler_state IN ('PAUSED', 'DISABLED')),
    CONSTRAINT ck_bq_ack_refuse CHECK (refuse_reason IS NULL
        OR refuse_reason IN ('DRAIN_TIMEOUT', 'ERROR', 'UNSUPPORTED_PROTOCOL', 'DISABLED')),
    CONSTRAINT ck_bq_ack_resume CHECK (resume_reason IS NULL
        OR resume_reason IN ('RELEASED', 'LEASE_EXPIRED', 'MAX_HOLD', 'REQUEST_GONE', 'SHUTDOWN'))
);

-- V203（機能の開放を system 内で行う。FE-A01）。schema-feature-enablement-h2.sql と同じ表の定義（trigger と seed は置かない。V203 に
-- V204・V211 を重ねた結果の4表。event → setting → state → generation の順に消して作り直す）。
DROP TABLE IF EXISTS t_feature_enablement_event CASCADE;
DROP TABLE IF EXISTS t_feature_enablement_setting CASCADE;
DROP TABLE IF EXISTS t_feature_enablement_state CASCADE;
DROP TABLE IF EXISTS t_feature_enablement_generation CASCADE;
CREATE TABLE t_feature_enablement_generation (
    tenant_id   VARCHAR(100) NOT NULL,
    generation  BIGINT       NOT NULL,
    updated_at  DATETIME(6)  NOT NULL,
    PRIMARY KEY (tenant_id)
);

CREATE TABLE t_feature_enablement_state (
    id                        BIGINT        NOT NULL AUTO_INCREMENT,
    tenant_id                 VARCHAR(100)  NOT NULL,
    feature_key               VARCHAR(64)   NOT NULL,
    state                     VARCHAR(30)   NOT NULL,
    version                   INT           NOT NULL DEFAULT 0,
    opened_by                 BIGINT        NULL,
    opened_at                 DATETIME(6)   NULL,
    open_reason               VARCHAR(500)  NULL,
    open_condition_summary    VARCHAR(2000) NULL,
    config_fingerprint        CHAR(64)      NULL,
    config_fingerprint_format VARCHAR(64)   NULL,
    restart_applied_at        DATETIME(6)   NULL,
    closed_reason             VARCHAR(64)   NULL,
    closed_by                 BIGINT        NULL,
    closed_at                 DATETIME(6)   NULL,
    unverifiable_since        DATETIME(6)   NULL,
    unverifiable_reason       VARCHAR(64)   NULL,
    updated_at                DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_fe_state UNIQUE (tenant_id, feature_key),
    CONSTRAINT ck_fe_state_key CHECK (feature_key IN ('NF01', 'NF01_DUAL_CONFIRMATION', 'NF02', 'NF02_CUSTOMER_PORTAL',
        'NF03', 'NF03_CERTIFICATION_PII', 'NF04', 'NF05_INBOUND', 'NF05_OUTBOUND', 'NF06', 'NF07_RETENTION', 'NF07_DSAR',
        'NF10')),
    CONSTRAINT ck_fe_state_value CHECK (state IN ('CLOSED', 'OPEN', 'OPEN_PENDING_RESTART', 'AUTO_CLOSED',
        'MANUALLY_CLOSED')),
    CONSTRAINT ck_fe_state_open CHECK (state NOT IN ('OPEN', 'OPEN_PENDING_RESTART')
        OR (opened_by IS NOT NULL AND opened_at IS NOT NULL)),
    CONSTRAINT ck_fe_state_restart CHECK (state <> 'OPEN_PENDING_RESTART' OR feature_key IN ('NF05_INBOUND',
        'NF05_OUTBOUND')),
    CONSTRAINT ck_fe_state_closed CHECK (state NOT IN ('AUTO_CLOSED', 'MANUALLY_CLOSED')
        OR (closed_reason IS NOT NULL AND closed_at IS NOT NULL)),
    CONSTRAINT ck_fe_state_manual CHECK (state <> 'MANUALLY_CLOSED' OR closed_by IS NOT NULL),
    CONSTRAINT ck_fe_state_fingerprint CHECK (feature_key NOT IN ('NF05_INBOUND', 'NF05_OUTBOUND')
        OR state NOT IN ('OPEN', 'OPEN_PENDING_RESTART')
        OR (config_fingerprint IS NOT NULL AND config_fingerprint_format IS NOT NULL))
);

CREATE TABLE t_feature_enablement_setting (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    tenant_id     VARCHAR(100)  NOT NULL,
    setting_key   VARCHAR(64)   NOT NULL,
    setting_value VARCHAR(4000) NULL,
    version       INT           NOT NULL DEFAULT 0,
    changed_by    BIGINT        NOT NULL,
    changed_at    DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_fe_setting UNIQUE (tenant_id, setting_key),
    CONSTRAINT ck_fe_setting_key CHECK (setting_key IN ('nf02-customer-portal.visible-since',
        'nf06.import-admission.source-codes', 'nf07.dsar.due-days', 'nf07.dsar.package-max-age',
        'nf07.dsar.identity-rule-ref'))
);

CREATE TABLE t_feature_enablement_event (
    id                BIGINT        NOT NULL AUTO_INCREMENT,
    tenant_id         VARCHAR(100)  NOT NULL,
    subject_type      VARCHAR(20)   NOT NULL,
    subject_key       VARCHAR(64)   NOT NULL,
    subject_id        BIGINT        NULL,
    event_type        VARCHAR(40)   NOT NULL,
    from_state        VARCHAR(30)   NULL,
    to_state          VARCHAR(30)   NULL,
    reason_code       VARCHAR(64)   NULL,
    condition_summary VARCHAR(2000) NULL,
    actor_type        VARCHAR(10)   NOT NULL,
    actor_user_id     BIGINT        NULL,
    correlation_id    VARCHAR(64)   NULL,
    generation        BIGINT        NOT NULL,
    occurred_at       DATETIME(6)   NOT NULL,
    reason            VARCHAR(500)  NULL,
    PRIMARY KEY (id)
);
CREATE INDEX idx_fe_event_subject ON t_feature_enablement_event (tenant_id, subject_type, subject_key, id);
CREATE INDEX idx_fe_event_time ON t_feature_enablement_event (tenant_id, occurred_at);

-- V231（#827）: BP注文書
DROP TABLE IF EXISTS t_bp_order CASCADE;
CREATE TABLE t_bp_order (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(64) NOT NULL DEFAULT 'default',
  legal_entity_id       BIGINT,
  contract_id           BIGINT NOT NULL,
  bp_company_id         BIGINT NOT NULL,
  order_no              VARCHAR(32),
  version_no            INT NOT NULL,
  order_date            DATE NOT NULL,
  status                VARCHAR(16) NOT NULL DEFAULT 'ISSUED',
  content_snapshot_json TEXT NOT NULL,
  undecided_items_json  TEXT,
  document_id           BIGINT,
  ack_document_id       BIGINT,
  delivered_at          DATETIME,
  delivery_method       VARCHAR(16) NOT NULL DEFAULT 'PORTAL',
  acknowledged_at       DATETIME,
  acknowledged_by       BIGINT,
  ack_method            VARCHAR(16),
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  version               INT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX uk_bp_order_contract_version ON t_bp_order(contract_id, version_no);
CREATE UNIQUE INDEX uk_bp_order_legal_entity_no_version ON t_bp_order(legal_entity_id, order_no, version_no);
CREATE INDEX idx_bp_order_bp_status ON t_bp_order(bp_company_id, status);

-- V237（#858）: 帳票発行履歴（再発行判定・発行時snapshot）
DROP TABLE IF EXISTS t_form_issue_history CASCADE;
CREATE TABLE t_form_issue_history (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(64) NOT NULL DEFAULT 'default',
  form_type VARCHAR(32) NOT NULL,
  form_id BIGINT NOT NULL,
  issue_count INT NOT NULL DEFAULT 0,
  first_issued_at DATETIME,
  last_issued_at DATETIME,
  staff_name_snapshot VARCHAR(200),
  basic_contract_name_snapshot VARCHAR(200),
  basic_contract_date_snapshot DATE,
  snapshot_captured TINYINT NOT NULL DEFAULT 0,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_form_issue_history_form (tenant_id, form_type, form_id)
);
-- V238（#858 項目6）: BP注文書番号の発行法人×年連番
DROP TABLE IF EXISTS t_bp_order_number_sequence CASCADE;
CREATE TABLE t_bp_order_number_sequence (
  tenant_id       VARCHAR(64) NOT NULL,
  legal_entity_id BIGINT NOT NULL,
  order_year      INT NOT NULL,
  last_number     BIGINT NOT NULL DEFAULT 0,
  created_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (tenant_id, legal_entity_id, order_year)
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

-- V269〜V271 面談・カレンダー（#1254〜#1256）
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

-- V272〜V275 健康管理（#1260〜#1263）。schema-health-h2.sql と同じ最終状態。
-- V272〜V275 健康管理（#1260〜#1263）のH2変種。表・seedは本体migrationと同じ最終状態。
-- 共有H2への再実行に耐えるよう CREATE TABLE IF NOT EXISTS と存在確認付きINSERTで書く。

-- ============================================================
-- V272: 健康情報の土台（#1260 MR-07）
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
       'pii-inventory.md#DB-172'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (SELECT code FROM m_document_type
            WHERE code IN ('HEALTH_POLICY', 'HEALTH_CHECKUP_RECORD', 'HEALTH_DOCTOR_REPORT',
                           'HEALTH_STRESS_GROUP', 'HEALTH_STRESS_RULE')) dt
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = CONCAT('DOCUMENT:', dt.code));

-- ============================================================
-- V273: 健康診断（#1261 MR-08）。数値は持たない（した/省いた・所見の有無だけ）。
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
  UNION ALL SELECT 'CHEST_XRAY', '胸部エックス線検査', 1, NULL, 39, '20,25,30,35', NULL, NULL, 40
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
  active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 AND checkup_type <> 'SPECIFIC' THEN 1 ELSE NULL END),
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


-- ============================================================
-- V274: 長時間労働の面接指導（#1262 MR-09）。ストレスチェックの申出も同じ表。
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
       'pii-inventory.md#DB-175'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'DOCTOR_INTERVIEW');

-- ============================================================
-- V275: ストレスチェックの実施管理（#1263 MR-10）。外部委託の計画と状況だけ。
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

-- V283〜V285: 自社向け会計帳簿（#1566 / #1567 / #1569）
CREATE TABLE IF NOT EXISTS m_gl_setting (
    id                           BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id                    VARCHAR(100) NOT NULL,
    legal_entity_id              BIGINT       NOT NULL,
    effective_from               DATE         NOT NULL,
    bookkeeping_start_date       DATE         NOT NULL,
    auto_posting_start_date      DATE         NULL,
    tax_accounting_method        VARCHAR(20)  NOT NULL,
    tax_payer_type               VARCHAR(20)  NOT NULL,
    tax_calculation_method       VARCHAR(20)  NOT NULL DEFAULT 'GENERAL',
    small_amount_exception_enabled TINYINT    NOT NULL DEFAULT 1,
    depreciation_posting_frequency VARCHAR(20) NOT NULL DEFAULT 'YEAR_END',
    outsourcing_display_section    VARCHAR(20) NOT NULL DEFAULT 'COST_OF_SALES',
    tax_rounding_mode            VARCHAR(10)  NOT NULL DEFAULT 'DOWN',
    normal_business_cycle_months TINYINT      NOT NULL DEFAULT 2,
    normal_business_cycle_days   INT          NULL,
    created_by                   BIGINT       NULL,
    created_at                   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by                   BIGINT       NULL,
    updated_at                   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version                      INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, effective_from)
);
CREATE TABLE IF NOT EXISTS t_gl_period (
    id                    BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id             VARCHAR(100) NOT NULL,
    legal_entity_id       BIGINT       NOT NULL,
    period_number         INT          NOT NULL,
    name                  VARCHAR(100) NOT NULL,
    start_date            DATE         NOT NULL,
    end_date              DATE         NOT NULL,
    status                VARCHAR(20)  NOT NULL DEFAULT 'OPEN',
    finalized_at          DATETIME(3)  NULL,
    finalized_by          BIGINT       NULL,
    tax_filed_date        DATE         NULL,
    tax_filed_recorded_at DATETIME(3)  NULL,
    tax_filed_recorded_by BIGINT       NULL,
    created_by            BIGINT       NULL,
    created_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by            BIGINT       NULL,
    updated_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version               INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, period_number)
);
CREATE TABLE IF NOT EXISTS m_gl_account (
    id                    BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id             VARCHAR(100) NOT NULL,
    legal_entity_id       BIGINT       NOT NULL,
    code                  VARCHAR(20)  NOT NULL,
    name                  VARCHAR(100) NOT NULL,
    name_kana             VARCHAR(100) NULL,
    category              VARCHAR(20)  NOT NULL,
    display_section       VARCHAR(40)  NOT NULL,
    normal_balance        VARCHAR(10)  NOT NULL,
    subledger_type        VARCHAR(20)  NOT NULL DEFAULT 'NONE',
    default_tax_code      VARCHAR(40)  NULL,
    etax_account_code     VARCHAR(20)  NULL,
    detail_statement_type VARCHAR(30)  NULL,
    valid_from            DATE         NOT NULL DEFAULT '2000-01-01',
    valid_to              DATE         NULL,
    sort_order            INT          NOT NULL DEFAULT 0,
    enabled               TINYINT      NOT NULL DEFAULT 1,
    created_by            BIGINT       NULL,
    created_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by            BIGINT       NULL,
    updated_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version               INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, code)
);
CREATE TABLE IF NOT EXISTS m_gl_tax_code (
    id                   BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id            VARCHAR(100) NOT NULL,
    code                 VARCHAR(40)  NOT NULL,
    name                 VARCHAR(100) NOT NULL,
    tax_category         VARCHAR(30)  NOT NULL,
    tax_rate             DECIMAL(6,4) NOT NULL,
    national_rate        DECIMAL(6,4) NOT NULL,
    local_rate           DECIMAL(6,4) NOT NULL,
    deductible_ratio     DECIMAL(5,4) NOT NULL DEFAULT 1.0000,
    requires_invoice_reg TINYINT      NOT NULL DEFAULT 0,
    effective_from       DATE         NOT NULL,
    effective_to         DATE         NULL,
    sort_order           INT          NOT NULL DEFAULT 0,
    enabled              TINYINT      NOT NULL DEFAULT 1,
    created_at           DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at           DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, code, effective_from)
);
CREATE TABLE IF NOT EXISTS m_gl_master_history (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NULL,
    master_type     VARCHAR(20)  NOT NULL,
    master_id       BIGINT       NOT NULL,
    operation       VARCHAR(20)  NOT NULL,
    before_json     LONGTEXT     NULL,
    after_json      LONGTEXT     NOT NULL,
    changed_by      BIGINT       NULL,
    changed_by_name VARCHAR(100) NULL,
    changed_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    reason          VARCHAR(500) NULL
);
CREATE TABLE IF NOT EXISTS t_gl_draft (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    transaction_date DATE         NOT NULL,
    entry_type       VARCHAR(20)  NOT NULL DEFAULT 'NORMAL',
    summary          VARCHAR(500) NOT NULL,
    prior_month_flag TINYINT      NOT NULL DEFAULT 0,
    template_id      BIGINT       NULL,
    source_type      VARCHAR(40)  NULL,
    source_id        BIGINT       NULL,
    source_event     VARCHAR(40)  NULL,
    created_by       BIGINT       NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by       BIGINT       NULL,
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version          INT          NOT NULL DEFAULT 0,
    deleted_flag     TINYINT      NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS t_gl_draft_line (
    id                  BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id           VARCHAR(100)  NOT NULL,
    draft_id            BIGINT        NOT NULL,
    line_no             INT           NOT NULL,
    side                VARCHAR(10)   NOT NULL,
    account_id          BIGINT        NOT NULL,
    subledger_type      VARCHAR(20)   NOT NULL DEFAULT 'NONE',
    subledger_id        BIGINT        NULL,
    subledger_name      VARCHAR(200)  NULL,
    amount              DECIMAL(18,0) NOT NULL,
    tax_code            VARCHAR(40)   NULL,
    tax_amount          DECIMAL(18,0) NOT NULL DEFAULT 0,
    counterparty_reg_no VARCHAR(20)   NULL,
    invoice_registered  TINYINT       NULL,
    description         VARCHAR(500)  NULL,
    quantity            DECIMAL(14,2) NULL,
    unit_price          DECIMAL(18,2) NULL,
    UNIQUE (draft_id, line_no)
);
CREATE TABLE IF NOT EXISTS t_gl_period_sequence (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    period_id       BIGINT       NOT NULL,
    next_number     INT          NOT NULL DEFAULT 1,
    UNIQUE (tenant_id, legal_entity_id, period_id)
);
CREATE TABLE IF NOT EXISTS t_gl_entry (
    id                 BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id          VARCHAR(100)  NOT NULL,
    legal_entity_id    BIGINT        NOT NULL,
    period_id          BIGINT        NOT NULL,
    entry_number       INT           NOT NULL,
    transaction_date   DATE          NOT NULL,
    entered_at         DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    entered_by         BIGINT        NULL,
    entered_by_name    VARCHAR(100)  NULL,
    confirmed_by       BIGINT        NULL,
    confirmed_by_name  VARCHAR(100)  NULL,
    summary            VARCHAR(500)  NOT NULL,
    entry_type         VARCHAR(20)   NOT NULL,
    source_type        VARCHAR(40)   NULL,
    source_id          BIGINT        NULL,
    source_event       VARCHAR(40)   NULL,
    original_entry_id  BIGINT        NULL,
    reversal_entry_id  BIGINT        NULL,
    reversed_target_id BIGINT        NULL,
    opening_period_key BIGINT        NULL,
    late_entry_flag    TINYINT       NOT NULL DEFAULT 0,
    prior_month_flag   TINYINT       NOT NULL DEFAULT 0,
    reason             VARCHAR(500)  NULL,
    draft_id           BIGINT        NULL,
    total_debit        DECIMAL(18,0) NOT NULL,
    total_credit       DECIMAL(18,0) NOT NULL,
    UNIQUE (tenant_id, legal_entity_id, period_id, entry_number),
    UNIQUE (tenant_id, reversed_target_id)
);
CREATE TABLE IF NOT EXISTS t_gl_line (
    id                  BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id           VARCHAR(100)  NOT NULL,
    entry_id            BIGINT        NOT NULL,
    line_no             INT           NOT NULL,
    side                VARCHAR(10)   NOT NULL,
    account_id          BIGINT        NOT NULL,
    account_code        VARCHAR(20)   NOT NULL,
    account_name        VARCHAR(100)  NOT NULL,
    account_category    VARCHAR(20)   NOT NULL,
    display_section     VARCHAR(40)   NOT NULL,
    normal_balance      VARCHAR(10)   NOT NULL,
    subledger_type      VARCHAR(20)   NOT NULL DEFAULT 'NONE',
    subledger_id        BIGINT        NULL,
    subledger_name      VARCHAR(200)  NULL,
    amount              DECIMAL(18,0) NOT NULL,
    tax_code            VARCHAR(40)   NULL,
    tax_code_name       VARCHAR(100)  NULL,
    tax_rate            DECIMAL(6,4)  NULL,
    deductible_ratio    DECIMAL(5,4)  NULL,
    tax_amount          DECIMAL(18,0) NOT NULL DEFAULT 0,
    counterparty_reg_no VARCHAR(20)   NULL,
    invoice_registered  TINYINT       NULL,
    description         VARCHAR(500)  NULL,
    quantity            DECIMAL(14,2) NULL,
    unit_price          DECIMAL(18,2) NULL,
    UNIQUE (entry_id, line_no)
);
CREATE TABLE IF NOT EXISTS t_gl_entry_attachment (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    draft_id        BIGINT       NULL,
    entry_id        BIGINT       NULL,
    stored_name     VARCHAR(255) NOT NULL,
    original_name   VARCHAR(255) NOT NULL,
    content_type    VARCHAR(100) NULL,
    file_size       BIGINT       NOT NULL DEFAULT 0,
    uploaded_by     BIGINT       NULL,
    uploaded_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (stored_name)
);
CREATE TABLE IF NOT EXISTS m_gl_template (
    id                BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id         VARCHAR(100) NOT NULL,
    legal_entity_id   BIGINT       NULL,
    template_code     VARCHAR(50)  NOT NULL,
    name              VARCHAR(100) NOT NULL,
    default_summary   VARCHAR(500) NOT NULL,
    recurring_monthly TINYINT      NOT NULL DEFAULT 0,
    recurring_day     TINYINT      NULL,
    sort_order        INT          NOT NULL DEFAULT 0,
    enabled           TINYINT      NOT NULL DEFAULT 1,
    created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, template_code)
);
CREATE TABLE IF NOT EXISTS m_gl_template_line (
    id             BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id      VARCHAR(100) NOT NULL,
    template_id    BIGINT       NOT NULL,
    line_no        INT          NOT NULL,
    side           VARCHAR(10)  NOT NULL,
    account_code   VARCHAR(20)  NOT NULL,
    tax_code       VARCHAR(40)  NULL,
    description    VARCHAR(200) NULL,
    UNIQUE (template_id, line_no)
);
CREATE TABLE IF NOT EXISTS t_gl_recurring_draft_log (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    template_id     BIGINT       NOT NULL,
    work_month      VARCHAR(7)   NOT NULL,
    draft_id        BIGINT       NULL,
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, legal_entity_id, template_id, work_month)
);
CREATE TABLE IF NOT EXISTS t_gl_period_month (
    id                        BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id                 VARCHAR(100) NOT NULL,
    legal_entity_id           BIGINT       NOT NULL,
    period_id                 BIGINT       NOT NULL,
    work_month                VARCHAR(7)   NOT NULL,
    status                    VARCHAR(20)  NOT NULL DEFAULT 'OPEN',
    closed_at                 DATETIME(3)  NULL,
    closed_by                 BIGINT       NULL,
    bank_diff_override_reason VARCHAR(500) NULL,
    version                   INT          NOT NULL DEFAULT 0,
    created_at                DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at                DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, legal_entity_id, work_month)
);
CREATE TABLE IF NOT EXISTS t_gl_period_event (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    period_id       BIGINT       NOT NULL,
    work_month      VARCHAR(7)   NULL,
    event_type      VARCHAR(30)  NOT NULL,
    from_status     VARCHAR(20)  NULL,
    to_status       VARCHAR(20)  NOT NULL,
    actor_id        BIGINT       NULL,
    actor_name      VARCHAR(100) NULL,
    event_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    reason          VARCHAR(500) NULL
);
CREATE TABLE IF NOT EXISTS t_gl_auto_journal_pending (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    work_month      VARCHAR(7)   NOT NULL,
    source_type     VARCHAR(40)  NOT NULL,
    source_id       BIGINT       NOT NULL,
    source_event    VARCHAR(40)  NOT NULL,
    posting_request_id BIGINT    NULL,
    reason_code     VARCHAR(50)  NOT NULL,
    reason_message  VARCHAR(500) NOT NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    resolution_note VARCHAR(500) NULL,
    resolved_at     DATETIME(3)  NULL,
    resolved_by     BIGINT       NULL,
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

CREATE TABLE IF NOT EXISTS m_gl_posting_rule (
    id                  BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id           VARCHAR(100) NOT NULL,
    legal_entity_id     BIGINT       NOT NULL DEFAULT 0,
    rule_code           VARCHAR(50)  NOT NULL,
    event_type          VARCHAR(40)  NOT NULL,
    name                VARCHAR(120) NOT NULL,
    debit_account_code  VARCHAR(20)  NULL,
    credit_account_code VARCHAR(20)  NULL,
    tax_code            VARCHAR(40)  NULL,
    date_basis          VARCHAR(40)  NOT NULL,
    sort_order          INT          NOT NULL DEFAULT 0,
    enabled             TINYINT      NOT NULL DEFAULT 1,
    updated_by          BIGINT       NULL,
    updated_at          DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version             INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, rule_code)
);

CREATE TABLE IF NOT EXISTS t_gl_posting_request (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    source_type      VARCHAR(40)  NOT NULL,
    source_id        BIGINT       NOT NULL,
    source_event     VARCHAR(40)  NOT NULL,
    event_seq        INT          NOT NULL DEFAULT 1,
    work_month       VARCHAR(7)   NOT NULL,
    transaction_date DATE         NULL,
    payload_json     LONGTEXT     NULL,
    status           VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    entry_id         BIGINT       NULL,
    reason_code      VARCHAR(50)  NULL,
    reason_message   VARCHAR(500) NULL,
    attempt_count    INT          NOT NULL DEFAULT 0,
    next_attempt_at  DATETIME(3)  NULL,
    created_by       BIGINT       NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, source_type, source_id, source_event, event_seq)
);

CREATE TABLE IF NOT EXISTS m_gl_expense_category (
    id                          BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id                   VARCHAR(100) NOT NULL,
    legal_entity_id             BIGINT       NOT NULL DEFAULT 0,
    category_code               VARCHAR(30)  NOT NULL,
    name                        VARCHAR(100) NOT NULL,
    account_code                VARCHAR(20)  NOT NULL,
    default_tax_code            VARCHAR(40)  NULL,
    default_ledger_only_reason  VARCHAR(30)  NULL,
    requires_account_selection  TINYINT      NOT NULL DEFAULT 0,
    sort_order                  INT          NOT NULL DEFAULT 0,
    enabled                     TINYINT      NOT NULL DEFAULT 1,
    created_at                  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at                  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, legal_entity_id, category_code)
);

-- V291（#1573）: 銀行明細CSV取込・対応づけ・摘要規則
ALTER TABLE t_issuer_bank_account ADD COLUMN IF NOT EXISTS branch_number VARCHAR(10);
ALTER TABLE t_issuer_bank_account ADD COLUMN IF NOT EXISTS deposit_source VARCHAR(10) NOT NULL DEFAULT 'FREEE';
ALTER TABLE t_issuer_bank_account ADD COLUMN IF NOT EXISTS freee_walletable_id BIGINT NULL;
ALTER TABLE t_bank_deposit ADD COLUMN IF NOT EXISTS tenant_id VARCHAR(100);
ALTER TABLE t_bank_deposit ADD COLUMN IF NOT EXISTS legal_entity_id BIGINT;
ALTER TABLE t_bank_deposit ADD COLUMN IF NOT EXISTS bank_account_id BIGINT;
ALTER TABLE t_bank_deposit ADD COLUMN IF NOT EXISTS statement_line_id BIGINT;
ALTER TABLE t_bank_deposit ADD COLUMN IF NOT EXISTS source_type VARCHAR(10) NOT NULL DEFAULT 'FREEE';
ALTER TABLE t_bank_deposit ALTER COLUMN freee_deposit_id SET NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uk_bank_deposit_statement_line ON t_bank_deposit(statement_line_id);

CREATE TABLE IF NOT EXISTS t_bank_statement_import (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT NOT NULL,
    bank_account_id BIGINT NOT NULL,
    format_code VARCHAR(40) NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    file_sha256 VARCHAR(64) NOT NULL,
    stored_name VARCHAR(255) NOT NULL,
    file_size BIGINT NOT NULL,
    period_from DATE NOT NULL,
    period_to DATE NOT NULL,
    opening_balance DECIMAL(18,0) NOT NULL,
    closing_balance DECIMAL(18,0) NOT NULL,
    line_count INT NOT NULL,
    imported_line_count INT NOT NULL,
    duplicate_line_count INT NOT NULL,
    imported_by BIGINT,
    imported_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, bank_account_id, file_sha256)
);
CREATE TABLE IF NOT EXISTS t_bank_statement_line (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT NOT NULL,
    bank_account_id BIGINT NOT NULL,
    import_id BIGINT NOT NULL,
    line_no INT NOT NULL,
    tx_date DATE NOT NULL,
    direction VARCHAR(10) NOT NULL,
    amount DECIMAL(18,0) NOT NULL,
    balance_after DECIMAL(18,0) NOT NULL,
    description VARCHAR(500) NOT NULL DEFAULT '',
    counterparty_name VARCHAR(255),
    status VARCHAR(20) NOT NULL DEFAULT 'UNPROCESSED',
    exclude_reason VARCHAR(500),
    gl_entry_id BIGINT,
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
CREATE TABLE IF NOT EXISTS t_bank_statement_line_link (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT NOT NULL,
    line_id BIGINT NOT NULL,
    link_type VARCHAR(30) NOT NULL,
    target_id BIGINT NOT NULL,
    amount DECIMAL(18,0) NOT NULL,
    fee_amount DECIMAL(18,0) NOT NULL DEFAULT 0,
    gl_entry_id BIGINT,
    created_by_statement TINYINT NOT NULL DEFAULT 0,
    created_by BIGINT,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (line_id, link_type, target_id),
    UNIQUE (tenant_id, link_type, target_id)
);
CREATE TABLE IF NOT EXISTS m_bank_rule (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT NOT NULL,
    bank_account_id BIGINT NOT NULL DEFAULT 0,
    direction VARCHAR(10) NOT NULL,
    match_type VARCHAR(10) NOT NULL DEFAULT 'CONTAINS',
    pattern VARCHAR(255) NOT NULL,
    normalized_pattern VARCHAR(255) NOT NULL,
    account_code VARCHAR(20) NOT NULL,
    tax_code VARCHAR(40),
    priority INT NOT NULL DEFAULT 100,
    enabled TINYINT NOT NULL DEFAULT 1,
    created_by BIGINT,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version INT NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, bank_account_id, direction, match_type, normalized_pattern)
);
INSERT IGNORE INTO m_gl_posting_rule
    (tenant_id, legal_entity_id, rule_code, event_type, name, debit_account_code, credit_account_code, tax_code, date_basis, sort_order, enabled)
VALUES
    ('default', 0, 'BANK_STATEMENT_FEE', 'BANK_STATEMENT_LINE', '振込手数料（銀行明細）', '6180', '1120', 'PUR_10_INV', 'TX_DATE', 310, 1),
    ('default', 0, 'BANK_FEE_REFUND', 'BANK_STATEMENT_LINE', '振込手数料の戻り（支払手数料の減額）', '1120', '6180', 'PUR_RETURN_10', 'TX_DATE', 320, 1);
-- V290（#1574）: freee との月次比較
CREATE TABLE IF NOT EXISTS m_gl_freee_account_mapping (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, legal_entity_id BIGINT NOT NULL,
    freee_account_item_id BIGINT NULL, freee_account_name VARCHAR(200) NOT NULL, gl_account_id BIGINT NOT NULL,
    created_by BIGINT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by BIGINT NULL, updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version INT NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, freee_account_item_id)
);
CREATE TABLE IF NOT EXISTS t_gl_freee_trial_snapshot (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, legal_entity_id BIGINT NOT NULL,
    target_month VARCHAR(7) NOT NULL, source VARCHAR(20) NOT NULL, up_to_date TINYINT NOT NULL DEFAULT 1,
    up_to_date_reasons VARCHAR(1000) NULL, included_report_types VARCHAR(10) NULL, freee_company_id BIGINT NULL,
    fetched_at DATETIME(3) NOT NULL, fetched_by BIGINT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
CREATE TABLE IF NOT EXISTS t_gl_freee_trial_row (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, snapshot_id BIGINT NOT NULL,
    report_type VARCHAR(10) NOT NULL, freee_account_item_id BIGINT NULL, freee_account_name VARCHAR(200) NOT NULL,
    opening_balance DECIMAL(18,0) NOT NULL DEFAULT 0, debit_amount DECIMAL(18,0) NOT NULL DEFAULT 0,
    credit_amount DECIMAL(18,0) NOT NULL DEFAULT 0, closing_balance DECIMAL(18,0) NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS t_gl_freee_journal_import (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, legal_entity_id BIGINT NOT NULL,
    target_month VARCHAR(7) NOT NULL, source VARCHAR(20) NOT NULL DEFAULT 'CSV',
    fetched_at DATETIME(3) NOT NULL, fetched_by BIGINT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
CREATE TABLE IF NOT EXISTS t_gl_freee_journal_line (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, import_id BIGINT NOT NULL,
    line_no INT NOT NULL, transaction_date DATE NOT NULL, side VARCHAR(10) NOT NULL,
    freee_account_item_id BIGINT NULL, freee_account_name VARCHAR(200) NOT NULL,
    amount DECIMAL(18,0) NOT NULL, summary VARCHAR(500) NULL
);
CREATE TABLE IF NOT EXISTS t_gl_freee_comparison (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, legal_entity_id BIGINT NOT NULL,
    target_month VARCHAR(7) NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'IN_PROGRESS',
    agreed_at DATETIME(3) NULL, agreed_by BIGINT NULL, agreed_snapshot_id BIGINT NULL,
    agreed_fingerprint VARCHAR(64) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), version INT NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, target_month)
);
CREATE TABLE IF NOT EXISTS t_gl_freee_diff_reason (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, legal_entity_id BIGINT NOT NULL,
    target_month VARCHAR(7) NOT NULL, target_type VARCHAR(20) NOT NULL, target_key VARCHAR(100) NOT NULL,
    reason_code VARCHAR(30) NOT NULL, memo VARCHAR(1000) NULL, diff_fingerprint VARCHAR(64) NOT NULL,
    created_by BIGINT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by BIGINT NULL, updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, legal_entity_id, target_month, target_type, target_key)
);

-- V293（#1575）: 固定資産台帳・償却率表・前払費用・繰延資産
CREATE TABLE IF NOT EXISTS m_gl_depreciation_rate (
    useful_life          INT          PRIMARY KEY,
    sl_rate              DECIMAL(6,3) NOT NULL,
    db200_rate           DECIMAL(6,3) NOT NULL,
    db200_revised_rate   DECIMAL(6,3) NULL,
    db200_guarantee_rate DECIMAL(7,5) NULL
);

MERGE INTO m_gl_depreciation_rate (useful_life, sl_rate, db200_rate, db200_revised_rate, db200_guarantee_rate) KEY (useful_life) VALUES
    (2,   0.500, 1.000, NULL,  NULL),
    (3,   0.334, 0.667, 1.000, 0.11089),
    (4,   0.250, 0.500, 1.000, 0.12499),
    (5,   0.200, 0.400, 0.500, 0.10800),
    (6,   0.167, 0.333, 0.334, 0.09911),
    (7,   0.143, 0.286, 0.334, 0.08680),
    (8,   0.125, 0.250, 0.334, 0.07909),
    (9,   0.112, 0.222, 0.250, 0.07126),
    (10,  0.100, 0.200, 0.250, 0.06552),
    (11,  0.091, 0.182, 0.200, 0.05992),
    (12,  0.084, 0.167, 0.200, 0.05566),
    (13,  0.077, 0.154, 0.167, 0.05180),
    (14,  0.072, 0.143, 0.167, 0.04854),
    (15,  0.067, 0.133, 0.143, 0.04565),
    (16,  0.063, 0.125, 0.143, 0.04294),
    (17,  0.059, 0.118, 0.125, 0.04038),
    (18,  0.056, 0.111, 0.112, 0.03884),
    (19,  0.053, 0.105, 0.112, 0.03693),
    (20,  0.050, 0.100, 0.112, 0.03486),
    (21,  0.048, 0.095, 0.100, 0.03335),
    (22,  0.046, 0.091, 0.100, 0.03182),
    (23,  0.044, 0.087, 0.091, 0.03052),
    (24,  0.042, 0.083, 0.084, 0.02969),
    (25,  0.040, 0.080, 0.084, 0.02841),
    (26,  0.039, 0.077, 0.084, 0.02716),
    (27,  0.038, 0.074, 0.077, 0.02624),
    (28,  0.036, 0.071, 0.072, 0.02568),
    (29,  0.035, 0.069, 0.072, 0.02463),
    (30,  0.034, 0.067, 0.072, 0.02366),
    (31,  0.033, 0.065, 0.067, 0.02286),
    (32,  0.032, 0.063, 0.067, 0.02216),
    (33,  0.031, 0.061, 0.063, 0.02161),
    (34,  0.030, 0.059, 0.063, 0.02097),
    (35,  0.029, 0.057, 0.059, 0.02051),
    (36,  0.028, 0.056, 0.059, 0.01974),
    (37,  0.028, 0.054, 0.056, 0.01950),
    (38,  0.027, 0.053, 0.056, 0.01882),
    (39,  0.026, 0.051, 0.053, 0.01860),
    (40,  0.025, 0.050, 0.053, 0.01791),
    (41,  0.025, 0.049, 0.050, 0.01741),
    (42,  0.024, 0.048, 0.050, 0.01694),
    (43,  0.024, 0.047, 0.048, 0.01664),
    (44,  0.023, 0.045, 0.046, 0.01664),
    (45,  0.023, 0.044, 0.046, 0.01634),
    (46,  0.022, 0.043, 0.044, 0.01601),
    (47,  0.022, 0.043, 0.044, 0.01532),
    (48,  0.021, 0.042, 0.044, 0.01499),
    (49,  0.021, 0.041, 0.042, 0.01475),
    (50,  0.020, 0.040, 0.042, 0.01440),
    (51,  0.020, 0.039, 0.040, 0.01422),
    (52,  0.020, 0.038, 0.039, 0.01422),
    (53,  0.019, 0.038, 0.039, 0.01370),
    (54,  0.019, 0.037, 0.038, 0.01370),
    (55,  0.019, 0.036, 0.038, 0.01337),
    (56,  0.018, 0.036, 0.038, 0.01288),
    (57,  0.018, 0.035, 0.036, 0.01281),
    (58,  0.018, 0.034, 0.035, 0.01281),
    (59,  0.017, 0.034, 0.035, 0.01240),
    (60,  0.017, 0.033, 0.034, 0.01240),
    (61,  0.017, 0.033, 0.034, 0.01201),
    (62,  0.017, 0.032, 0.033, 0.01201),
    (63,  0.016, 0.032, 0.033, 0.01165),
    (64,  0.016, 0.031, 0.032, 0.01165),
    (65,  0.016, 0.031, 0.032, 0.01130),
    (66,  0.016, 0.030, 0.031, 0.01130),
    (67,  0.015, 0.030, 0.031, 0.01097),
    (68,  0.015, 0.029, 0.030, 0.01097),
    (69,  0.015, 0.029, 0.030, 0.01065),
    (70,  0.015, 0.029, 0.030, 0.01034),
    (71,  0.015, 0.028, 0.029, 0.01034),
    (72,  0.014, 0.028, 0.029, 0.01006),
    (73,  0.014, 0.027, 0.027, 0.01063),
    (74,  0.014, 0.027, 0.027, 0.01035),
    (75,  0.014, 0.027, 0.027, 0.01007),
    (76,  0.014, 0.026, 0.027, 0.00980),
    (77,  0.013, 0.026, 0.027, 0.00954),
    (78,  0.013, 0.026, 0.027, 0.00929),
    (79,  0.013, 0.025, 0.026, 0.00929),
    (80,  0.013, 0.025, 0.026, 0.00907),
    (81,  0.013, 0.025, 0.026, 0.00884),
    (82,  0.013, 0.024, 0.024, 0.00929),
    (83,  0.013, 0.024, 0.024, 0.00907),
    (84,  0.012, 0.024, 0.024, 0.00885),
    (85,  0.012, 0.024, 0.024, 0.00864),
    (86,  0.012, 0.023, 0.023, 0.00885),
    (87,  0.012, 0.023, 0.023, 0.00864),
    (88,  0.012, 0.023, 0.023, 0.00844),
    (89,  0.012, 0.022, 0.022, 0.00863),
    (90,  0.012, 0.022, 0.022, 0.00844),
    (91,  0.011, 0.022, 0.022, 0.00825),
    (92,  0.011, 0.022, 0.022, 0.00807),
    (93,  0.011, 0.022, 0.022, 0.00790),
    (94,  0.011, 0.021, 0.021, 0.00807),
    (95,  0.011, 0.021, 0.021, 0.00790),
    (96,  0.011, 0.021, 0.021, 0.00773),
    (97,  0.011, 0.021, 0.021, 0.00757),
    (98,  0.011, 0.020, 0.020, 0.00773),
    (99,  0.011, 0.020, 0.020, 0.00757),
    (100, 0.010, 0.020, 0.020, 0.00742);

CREATE TABLE IF NOT EXISTS t_fixed_asset (
    id                     BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id              VARCHAR(100)  NOT NULL,
    legal_entity_id        BIGINT        NOT NULL,
    asset_code             VARCHAR(40)   NOT NULL,
    name                   VARCHAR(200)  NOT NULL,
    asset_kind             VARCHAR(20)   NOT NULL,
    asset_category         VARCHAR(30)   NOT NULL,
    acquisition_date       DATE          NOT NULL,
    in_service_date        DATE          NOT NULL,
    acquisition_cost       DECIMAL(18,0) NOT NULL,
    account_id             BIGINT        NOT NULL,
    accum_depr_account_id  BIGINT        NULL,
    expense_account_id     BIGINT        NOT NULL,
    depreciation_treatment VARCHAR(30)   NOT NULL,
    depreciation_method    VARCHAR(30)   NOT NULL,
    useful_life_years      INT           NULL,
    deferred_amort_years   INT           NULL DEFAULT 5,
    residual_value         DECIMAL(18,0) NOT NULL DEFAULT 1,
    posting_mode           VARCHAR(20)   NOT NULL DEFAULT 'INDIRECT',
    location               VARCHAR(200)  NULL,
    m_asset_id             BIGINT        NULL,
    acquisition_entry_id   BIGINT        NULL,
    status                 VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
    disposal_date          DATE          NULL,
    disposal_type          VARCHAR(20)   NULL,
    sale_price_excl_tax    DECIMAL(18,0) NULL,
    sale_tax_code          VARCHAR(40)   NULL,
    sale_tax_amount        DECIMAL(18,0) NULL,
    disposal_draft_id      BIGINT        NULL,
    disposal_entry_id      BIGINT        NULL,
    disposal_note          VARCHAR(500)  NULL,
    note                   VARCHAR(500)  NULL,
    elt_depreciable_type       INT          NULL,
    elt_submission_group_code  VARCHAR(5)   NULL,
    elt_submission_office_code VARCHAR(3)   NULL,
    elt_submission_name        VARCHAR(100) NULL,
    elt_report_flag            TINYINT      NULL,
    elt_report_reason          VARCHAR(200) NULL,
    elt_quantity               INT          NOT NULL DEFAULT 1,
    elt_owner_code             VARCHAR(20)  NULL,
    created_by             BIGINT        NULL,
    created_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by             BIGINT        NULL,
    updated_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version                INT           NOT NULL DEFAULT 0,
    deleted_flag           TINYINT       NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, asset_code)
);

CREATE TABLE IF NOT EXISTS t_fixed_asset_depreciation (
    id                       BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id                VARCHAR(100)  NOT NULL,
    legal_entity_id          BIGINT        NOT NULL,
    fixed_asset_id           BIGINT        NOT NULL,
    period_id                BIGINT        NOT NULL,
    run_scope                VARCHAR(20)   NOT NULL DEFAULT 'YEAR_END',
    target_month_key         VARCHAR(20)   NOT NULL,
    opening_book_value       DECIMAL(18,0) NOT NULL,
    depreciation_limit       DECIMAL(18,0) NOT NULL,
    depreciation_amount      DECIMAL(18,0) NOT NULL,
    closing_book_value       DECIMAL(18,0) NOT NULL,
    revised_acquisition_cost DECIMAL(18,0) NULL,
    revised_rate_applied     TINYINT       NOT NULL DEFAULT 0,
    period_months            INT           NOT NULL,
    used_months              INT           NOT NULL,
    applied_rate             DECIMAL(8,5)  NULL,
    draft_id                 BIGINT        NULL,
    entry_id                 BIGINT        NULL,
    status                   VARCHAR(20)   NOT NULL DEFAULT 'DRAFT',
    created_by               BIGINT        NULL,
    created_at               DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at               DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version                  INT           NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, fixed_asset_id, period_id, run_scope, target_month_key)
);

CREATE TABLE IF NOT EXISTS t_deferral_schedule (
    id                       BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id                VARCHAR(100)  NOT NULL,
    legal_entity_id          BIGINT        NOT NULL,
    name                     VARCHAR(200)  NOT NULL,
    source_entry_id          BIGINT        NULL,
    prepaid_account_id       BIGINT        NOT NULL,
    expense_account_id       BIGINT        NOT NULL,
    total_amount             DECIMAL(18,0) NOT NULL,
    start_month              VARCHAR(7)    NOT NULL,
    end_month                VARCHAR(7)    NOT NULL,
    payment_date             DATE          NULL,
    short_term_expense_flag  TINYINT       NOT NULL DEFAULT 0,
    contract_group_key       VARCHAR(100)  NULL,
    consistency_warning_note VARCHAR(500)  NULL,
    status                   VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
    note                     VARCHAR(500)  NULL,
    created_by               BIGINT        NULL,
    created_at               DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by               BIGINT        NULL,
    updated_at               DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version                  INT           NOT NULL DEFAULT 0,
    deleted_flag             TINYINT       NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS t_deferral_schedule_line (
    id              BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100)  NOT NULL,
    schedule_id     BIGINT        NOT NULL,
    work_month      VARCHAR(7)    NOT NULL,
    amount          DECIMAL(18,0) NOT NULL,
    remaining_after DECIMAL(18,0) NOT NULL,
    draft_id        BIGINT        NULL,
    entry_id        BIGINT        NULL,
    status          VARCHAR(20)   NOT NULL DEFAULT 'PLANNED',
    created_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (schedule_id, work_month)
);

-- V294（#1576）: 決算書スナップショット（追記専用）・個別注記表・繰越管理
CREATE TABLE IF NOT EXISTS t_gl_statement (
    id                          BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id                   VARCHAR(100)  NOT NULL,
    legal_entity_id             BIGINT        NOT NULL,
    period_id                   BIGINT        NOT NULL,
    version_no                  INT           NOT NULL,
    statement_status            VARCHAR(20)   NOT NULL,
    outsourcing_display_section VARCHAR(20)   NOT NULL,
    tax_accounting_method       VARCHAR(20)   NOT NULL,
    total_assets                DECIMAL(18,0) NOT NULL,
    total_liabilities           DECIMAL(18,0) NOT NULL,
    total_equity                DECIMAL(18,0) NOT NULL,
    net_income                  DECIMAL(18,0) NOT NULL,
    operating_income            DECIMAL(18,0) NOT NULL,
    ordinary_income             DECIMAL(18,0) NOT NULL,
    bs_json                     LONGTEXT      NOT NULL,
    pl_json                     LONGTEXT      NOT NULL,
    sce_json                    LONGTEXT      NOT NULL,
    notes_json                  LONGTEXT      NOT NULL,
    tax_summary_json            LONGTEXT      NULL,
    validation_json             LONGTEXT      NOT NULL,
    generated_by                BIGINT        NULL,
    generated_by_name           VARCHAR(100)  NULL,
    generated_at                DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, legal_entity_id, period_id, version_no)
);

CREATE TABLE IF NOT EXISTS t_gl_statement_note (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    period_id       BIGINT       NOT NULL,
    notes_json      LONGTEXT     NOT NULL,
    updated_by      BIGINT       NULL,
    updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version         INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, period_id)
);

CREATE TABLE IF NOT EXISTS t_gl_carry_forward (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    from_period_id   BIGINT       NOT NULL,
    to_period_id     BIGINT       NULL,
    is_provisional   TINYINT      NOT NULL DEFAULT 1,
    closing_entry_id BIGINT       NULL,
    statement_id     BIGINT       NULL,
    balances_json    LONGTEXT     NOT NULL,
    executed_by      BIGINT       NULL,
    executed_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version          INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, from_period_id)
);

-- V295（#1579）: 調査用ZIPの出力・期ごとの保存の記録（追記専用）
CREATE TABLE IF NOT EXISTS t_gl_audit_export (
    id                BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id         VARCHAR(100)  NOT NULL,
    legal_entity_id   BIGINT        NOT NULL,
    export_kind       VARCHAR(20)   NOT NULL,
    period_id         BIGINT        NULL,
    finalize_event_id BIGINT        NULL,
    date_from         DATE          NOT NULL,
    date_to           DATE          NOT NULL,
    file_name         VARCHAR(255)  NOT NULL,
    file_sha256       CHAR(64)      NOT NULL,
    file_size         BIGINT        NOT NULL,
    entry_count       BIGINT        NOT NULL,
    line_count        BIGINT        NOT NULL,
    total_debit       DECIMAL(18,0) NOT NULL,
    total_credit      DECIMAL(18,0) NOT NULL,
    document_id       BIGINT        NULL,
    manual_version    VARCHAR(20)   NOT NULL,
    exported_by       BIGINT        NULL,
    exported_by_name  VARCHAR(100)  NULL,
    exported_at       DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, finalize_event_id)
);

-- V296（#1577）: 国税庁の勘定科目コード表と、電子申告用のファイルを出した記録（追記専用）。コード表の行は V297 を使うtestだけが入れる
CREATE TABLE IF NOT EXISTS m_gl_etax_code (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    table_version   VARCHAR(10)  NOT NULL,
    industry_code   CHAR(2)      NOT NULL,
    statement_type  VARCHAR(2)   NOT NULL,
    code            VARCHAR(20)  NOT NULL,
    label           VARCHAR(200) NOT NULL,
    level_no        INT          NOT NULL,
    title_flag      TINYINT      NOT NULL DEFAULT 0,
    total_flag      TINYINT      NOT NULL DEFAULT 0,
    repeat_kind     VARCHAR(10)  NULL,
    section_name    VARCHAR(100) NOT NULL,
    sort_no         INT          NOT NULL,
    UNIQUE (table_version, statement_type, code)
);
CREATE TABLE IF NOT EXISTS t_gl_etax_export (
    id               BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100)  NOT NULL,
    legal_entity_id  BIGINT        NOT NULL,
    period_id        BIGINT        NOT NULL,
    statement_id     BIGINT        NOT NULL,
    export_kind      VARCHAR(20)   NOT NULL,
    target_code      VARCHAR(20)   NOT NULL,
    format_version   VARCHAR(20)   NOT NULL,
    file_name        VARCHAR(125)  NOT NULL,
    file_sha256      CHAR(64)      NOT NULL,
    file_size        BIGINT        NOT NULL,
    input_json       LONGTEXT      NULL,
    exported_by      BIGINT        NULL,
    exported_by_name VARCHAR(100)  NULL,
    exported_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

-- V298（#1578）: 勘定科目内訳明細書の様式と、人が入れる行。様式の行は V299 を使うtestだけが入れる
CREATE TABLE IF NOT EXISTS m_etax_form (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    form_code       VARCHAR(10)  NOT NULL,
    form_version    VARCHAR(10)  NOT NULL,
    effective_from  DATE         NOT NULL,
    section_code    VARCHAR(10)  NOT NULL,
    section_name    VARCHAR(100) NOT NULL,
    column_no       INT          NOT NULL,
    column_name     VARCHAR(100) NOT NULL,
    data_type       VARCHAR(20)  NOT NULL,
    max_length      INT          NOT NULL,
    required_flag   TINYINT      NOT NULL DEFAULT 0,
    total_row_flag  TINYINT      NOT NULL DEFAULT 0,
    allowed_values  VARCHAR(1000) NULL,
    UNIQUE (form_code, form_version, section_code, column_no)
);
CREATE TABLE IF NOT EXISTS t_gl_etax_form_row (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    period_id       BIGINT       NOT NULL,
    form_code       VARCHAR(10)  NOT NULL,
    section_code    VARCHAR(10)  NOT NULL,
    row_kind        VARCHAR(20)  NOT NULL,
    source_key      VARCHAR(300) NULL,
    values_json     LONGTEXT     NOT NULL,
    always_list     TINYINT      NOT NULL DEFAULT 0,
    route_section   VARCHAR(10)  NULL,
    created_by      BIGINT       NULL,
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by      BIGINT       NULL,
    updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version         INT          NOT NULL DEFAULT 0,
    deleted_flag    TINYINT      NOT NULL DEFAULT 0,
    CONSTRAINT chk_gl_etax_form_row_kind CHECK ((row_kind = 'MANUAL' AND source_key IS NULL)
        OR (row_kind = 'SUPPLEMENT' AND source_key IS NOT NULL))
);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'GL_ETAX_FORM_ROW', 'DB_COLUMN', 't_gl_etax_form_row', NULL, 'UNKNOWN', 'pii-inventory.md#DB-193'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'GL_ETAX_FORM_ROW');

-- V300（#1580）: 償却資産の種類別明細書CSVを出した記録と増減行の写し（追記専用）
CREATE TABLE IF NOT EXISTS t_eltax_asset_export (
    id                     BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id              VARCHAR(100)  NOT NULL,
    legal_entity_id        BIGINT        NOT NULL,
    report_year            INT           NOT NULL,
    submission_group_code  VARCHAR(5)    NOT NULL,
    submission_office_code VARCHAR(3)    NOT NULL,
    submission_name        VARCHAR(100)  NULL,
    owner_code             VARCHAR(20)   NULL,
    file_name              VARCHAR(125)  NOT NULL,
    sha256                 CHAR(64)      NOT NULL,
    file_size              BIGINT        NOT NULL,
    line_count             INT           NOT NULL,
    exported_by            BIGINT        NULL,
    exported_by_name       VARCHAR(100)  NULL,
    exported_at            DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    created_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
CREATE TABLE IF NOT EXISTS t_eltax_asset_export_line (
    id                BIGINT        AUTO_INCREMENT PRIMARY KEY,
    export_id         BIGINT        NOT NULL,
    tenant_id         VARCHAR(100)  NOT NULL,
    legal_entity_id   BIGINT        NOT NULL,
    asset_id          BIGINT        NOT NULL,
    asset_code        VARCHAR(40)   NOT NULL,
    change_type       TINYINT       NOT NULL,
    change_reason     TINYINT       NULL,
    asset_name        VARCHAR(200)  NOT NULL,
    depreciable_type  INT           NULL,
    quantity          INT           NOT NULL,
    acquisition_date  DATE          NULL,
    acquisition_cost  DECIMAL(18,0) NULL,
    useful_life_years INT           NULL,
    reason            VARCHAR(500)  NULL,
    created_at        DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

-- V301（#1574 切り替え部分）: 正式帳簿の切り替え状態・確認表の手動項目・追記専用履歴
CREATE TABLE IF NOT EXISTS t_gl_ledger_switch (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    period_id        BIGINT       NOT NULL,
    status           VARCHAR(20)  NOT NULL DEFAULT 'PREPARING',
    switched_at      DATETIME(3)  NULL,
    switched_by      BIGINT       NULL,
    reverted_at      DATETIME(3)  NULL,
    reverted_by      BIGINT       NULL,
    revert_reason    VARCHAR(1000) NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version          INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, period_id),
    CONSTRAINT chk_gl_ledger_switch_status CHECK (status IN ('PREPARING', 'SWITCHED', 'REVERTED'))
);
CREATE TABLE IF NOT EXISTS t_gl_switch_check (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    switch_id        BIGINT       NOT NULL,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    item_key         VARCHAR(50)  NOT NULL,
    done_flag        TINYINT      NOT NULL DEFAULT 0,
    done_at          DATETIME(3)  NULL,
    done_by          BIGINT       NULL,
    note             VARCHAR(1000) NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version          INT          NOT NULL DEFAULT 0,
    UNIQUE (switch_id, item_key),
    CONSTRAINT chk_gl_switch_check_done CHECK (done_flag IN (0, 1))
);
CREATE TABLE IF NOT EXISTS t_gl_switch_event (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    switch_id        BIGINT       NOT NULL,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    event_type       VARCHAR(20)  NOT NULL,
    item_key         VARCHAR(50)  NULL,
    detail           VARCHAR(1000) NULL,
    actor_id         BIGINT       NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT chk_gl_switch_event_type CHECK (event_type IN ('CHECK', 'SWITCH', 'REVERT'))
);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'GL_LEDGER_SWITCH', 'DB_COLUMN', 't_gl_ledger_switch', NULL, 'UNKNOWN', 'pii-inventory.md#DB-194'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'GL_LEDGER_SWITCH');
INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'GL_SWITCH_CHECK', 'DB_COLUMN', 't_gl_switch_check', NULL, 'UNKNOWN', 'pii-inventory.md#DB-195'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'GL_SWITCH_CHECK');
INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'GL_SWITCH_EVENT', 'DB_COLUMN', 't_gl_switch_event', NULL, 'UNKNOWN', 'pii-inventory.md#DB-196'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'GL_SWITCH_EVENT');

-- V302（GL-R02 #1646）: 元データごとの今の自動仕訳（二重計上の防止）
CREATE TABLE IF NOT EXISTS t_gl_active_source_entry (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    source_type      VARCHAR(40)  NOT NULL,
    source_key       VARCHAR(80)  NOT NULL,
    entry_id         BIGINT       NOT NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_gl_active_source UNIQUE (tenant_id, legal_entity_id, source_type, source_key),
    CONSTRAINT uk_gl_active_source_entry UNIQUE (entry_id)
);

-- V303（GL-R16 #1646）: 仕訳の即時確定の依頼番号
CREATE TABLE IF NOT EXISTS t_gl_direct_post_request (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    request_key      VARCHAR(64)  NOT NULL,
    entry_id         BIGINT       NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_gl_direct_post_request UNIQUE (tenant_id, legal_entity_id, request_key)
);

-- V308（#1696）: 編集画面の楽観ロック版列（m_external_account_system はこのschemaに無い）
ALTER TABLE t_proposal ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0;
ALTER TABLE m_email_template ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0;
ALTER TABLE t_engineer_career ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0;
ALTER TABLE t_engineer_followup ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0;
ALTER TABLE sys_user ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0;
ALTER TABLE m_skill_tag ADD COLUMN IF NOT EXISTS version INT NOT NULL DEFAULT 0;

-- V310（#1709 / #1712）: 入金消込の振込名義の学習表
CREATE TABLE IF NOT EXISTS t_payer_name_alias (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NOT NULL,
    customer_id BIGINT NOT NULL,
    alias_key VARCHAR(200) NOT NULL,
    payer_name VARCHAR(200),
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_payer_name_alias UNIQUE (tenant_id, customer_id, alias_key)
);
CREATE INDEX IF NOT EXISTS idx_payer_name_alias_key ON t_payer_name_alias (tenant_id, alias_key);
-- V314（#1714）: 外部勤怠同期の実行・人ごと結果・リース
CREATE TABLE IF NOT EXISTS t_attendance_sync_run (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL,
  legal_entity_id BIGINT,
  work_month VARCHAR(7) NOT NULL,
  direction VARCHAR(10) NOT NULL,
  provider VARCHAR(30),
  status VARCHAR(20) NOT NULL,
  correlation_id VARCHAR(64),
  lease_token VARCHAR(64),
  requested_by BIGINT,
  total_count INT NOT NULL DEFAULT 0,
  success_count INT NOT NULL DEFAULT 0,
  failed_count INT NOT NULL DEFAULT 0,
  started_at DATETIME,
  finished_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_attendance_sync_run_month
  ON t_attendance_sync_run (tenant_id, work_month, direction, status);
CREATE TABLE IF NOT EXISTS t_attendance_sync_person (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL,
  run_id BIGINT,
  legal_entity_id BIGINT,
  engineer_id BIGINT NOT NULL,
  work_month VARCHAR(7) NOT NULL,
  direction VARCHAR(10) NOT NULL,
  status VARCHAR(20) NOT NULL,
  outcome VARCHAR(20),
  payload_hash VARCHAR(100),
  payload_snapshot TEXT,
  attempt_count INT NOT NULL DEFAULT 0,
  error_message VARCHAR(500),
  pulled_count INT NOT NULL DEFAULT 0,
  matched_count INT NOT NULL DEFAULT 0,
  diff_count INT NOT NULL DEFAULT 0,
  unmatched_count INT NOT NULL DEFAULT 0,
  rejected_count INT NOT NULL DEFAULT 0,
  differences_snapshot TEXT,
  attempted_at DATETIME,
  sent_at DATETIME,
  finished_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0,
  UNIQUE (tenant_id, engineer_id, work_month, direction)
);
CREATE INDEX IF NOT EXISTS idx_attendance_sync_person_run
  ON t_attendance_sync_person (run_id, status);
CREATE TABLE IF NOT EXISTS t_attendance_sync_lease (
  tenant_id VARCHAR(100) NOT NULL,
  legal_entity_key BIGINT NOT NULL,
  work_month VARCHAR(7) NOT NULL,
  direction VARCHAR(10) NOT NULL,
  run_id BIGINT,
  lease_token VARCHAR(64) NOT NULL,
  expires_at DATETIME NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (tenant_id, legal_entity_key, work_month, direction)
);

-- V315（#1715）: 裏ジョブの再開予定と制限待機回数
ALTER TABLE t_attendance_sync_run ADD COLUMN IF NOT EXISTS next_attempt_at DATETIME;
ALTER TABLE t_attendance_sync_run ADD COLUMN IF NOT EXISTS rate_limit_pause_count INT NOT NULL DEFAULT 0;
-- V316（#1711）: 制限待機の合計上限の起算点
ALTER TABLE t_attendance_sync_run ADD COLUMN IF NOT EXISTS send_wait_started_at DATETIME;
ALTER TABLE t_attendance_sync_run ADD COLUMN IF NOT EXISTS scope_snapshot TEXT;

-- V318（#1757）: 代行申請の代行者列（このschemaにある表だけ）
ALTER TABLE t_leave_request ADD COLUMN IF NOT EXISTS proxy_user_id BIGINT;
ALTER TABLE t_attendance_month ADD COLUMN IF NOT EXISTS proxy_submitted_by BIGINT;
ALTER TABLE t_employee_attendance ADD COLUMN IF NOT EXISTS proxy_input_by BIGINT;
