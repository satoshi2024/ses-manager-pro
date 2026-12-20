-- テスト用(冪等): V230__issuer_profile_and_invoice_form_columns.sql 相当を共有インメモリH2へ適用する。
-- 複数コンテキストで再実行されても失敗しないよう IF NOT EXISTS を用いる（#823 / #824）。

CREATE TABLE IF NOT EXISTS t_issuer_profile (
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

CREATE TABLE IF NOT EXISTS t_issuer_bank_account (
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
CREATE INDEX IF NOT EXISTS idx_issuer_bank_account_legal_entity
  ON t_issuer_bank_account(legal_entity_id, deleted_flag, sort_order);

-- V230: status ENUMへ返還済（一部入金も含む）を追加する相当。H2回放では
-- V5のENUM（未送付/送付済/入金済）のままのため、VARCHARへ広げて全状態を扱えるようにする
-- （実MySQL側のENUM定義はV230で検証する。engineer-schema-h2.sqlもVARCHAR）。
ALTER TABLE t_invoice ALTER COLUMN status SET DATA TYPE VARCHAR(20);
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS subject VARCHAR(200);
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS invoice_type VARCHAR(10) NOT NULL DEFAULT 'NORMAL';
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS original_invoice_id BIGINT;
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS issuer_snapshot_json TEXT;
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS billing_contact_snapshot_json TEXT;
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS bank_account_snapshot_json TEXT;
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS tax_rounding_mode VARCHAR(10);
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS taxable_10 DECIMAL(14,0);
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS tax_10 DECIMAL(14,0);
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS taxable_8 DECIMAL(14,0);
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS tax_8 DECIMAL(14,0);
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS exempt_amount DECIMAL(14,0);
-- V230: 有効な返還請求書は原請求書ごとに1枚だけ（生成列+一意制約）
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS active_return_original_id BIGINT
  GENERATED ALWAYS AS (CASE WHEN invoice_type = 'RETURN' AND COALESCE(deleted_flag, 0) = 0
                            THEN original_invoice_id ELSE NULL END);
CREATE UNIQUE INDEX IF NOT EXISTS uk_invoice_active_return_original
  ON t_invoice(active_return_original_id);

-- t_invoice_item は work_record_id の単列UNIQUE（V5）を (invoice_id, work_record_id, line_type) へ替える必要があるが、
-- H2ではインラインUNIQUEの制約名が固定できないため表を作り直す。
-- schema-locations の再実行では V1/V5 が t_invoice 等を作り直す前提のため、明細の作り直しも同じ扱いにする。
DROP TABLE IF EXISTS t_invoice_item;
CREATE TABLE t_invoice_item (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  invoice_id            BIGINT NOT NULL,
  work_record_id        BIGINT,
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
CREATE UNIQUE INDEX uk_invoice_item_work_record_line ON t_invoice_item(invoice_id, work_record_id, line_type);
CREATE UNIQUE INDEX uk_invoice_item_active_work_record ON t_invoice_item(active_work_record_id);
CREATE INDEX idx_invoice_item_work_record ON t_invoice_item(work_record_id);

ALTER TABLE t_work_record ADD COLUMN IF NOT EXISTS applied_selling_price DECIMAL(14,0);
ALTER TABLE t_work_record ADD COLUMN IF NOT EXISTS over_hours DECIMAL(6,2);
ALTER TABLE t_work_record ADD COLUMN IF NOT EXISTS under_hours DECIMAL(6,2);
ALTER TABLE t_work_record ADD COLUMN IF NOT EXISTS over_unit_price DECIMAL(14,2);
ALTER TABLE t_work_record ADD COLUMN IF NOT EXISTS under_unit_price DECIMAL(14,2);

ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS payment_closing_day INT;
ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS payment_month_offset INT;
ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS payment_day INT;
ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS default_subject VARCHAR(200);
ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS bank_name_override VARCHAR(100);
ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS branch_name_override VARCHAR(100);
ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS account_type_override VARCHAR(20);
ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS account_number_override VARCHAR(20);
ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS account_holder_kana_override VARCHAR(100);

ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS issuer_snapshot_json TEXT;
ALTER TABLE t_sales_order ADD COLUMN IF NOT EXISTS issuer_snapshot_json TEXT;
