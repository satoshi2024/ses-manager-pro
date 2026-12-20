-- テスト用(冪等): V233__quotation_lines_and_order_ack_terms.sql 相当（#825 / #826）。
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS issued_date DATE;
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS contact_id BIGINT;
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS customer_contact_snapshot_json TEXT;
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS contract_type VARCHAR(50);
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS work_period_from DATE;
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS work_period_to DATE;
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS renewal_note VARCHAR(200);
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS work_location VARCHAR(200);
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS remote_note VARCHAR(200);
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS payment_terms VARCHAR(200);
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS settlement_unit_minutes INT;
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS settlement_method VARCHAR(20) DEFAULT '上下割';
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS show_age_gender TINYINT DEFAULT 0;
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS show_period_total TINYINT DEFAULT 0;
ALTER TABLE t_quotation ADD COLUMN IF NOT EXISTS sales_user_id BIGINT;
CREATE TABLE IF NOT EXISTS t_quotation_line (
  id BIGINT AUTO_INCREMENT PRIMARY KEY, quotation_id BIGINT NOT NULL, line_no INT NOT NULL,
  engineer_id BIGINT, work_description VARCHAR(500), skill_summary VARCHAR(500),
  unit_price DECIMAL(10,0) NOT NULL, settlement_min DECIMAL(5,1), settlement_max DECIMAL(5,1),
  over_unit_price DECIMAL(10,0), under_unit_price DECIMAL(10,0),
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP, updated_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0);
CREATE UNIQUE INDEX IF NOT EXISTS uk_quotation_line ON t_quotation_line(quotation_id, line_no);
ALTER TABLE t_contract ADD COLUMN IF NOT EXISTS quotation_line_id BIGINT;
CREATE UNIQUE INDEX IF NOT EXISTS uk_contract_quotation_line ON t_contract(quotation_line_id);
ALTER TABLE t_sales_order ADD COLUMN IF NOT EXISTS acknowledged_date DATE;
ALTER TABLE t_sales_order ADD COLUMN IF NOT EXISTS customer_po_date DATE;
ALTER TABLE t_sales_order ADD COLUMN IF NOT EXISTS work_location VARCHAR(200);
ALTER TABLE t_sales_order ADD COLUMN IF NOT EXISTS contract_type VARCHAR(50);
ALTER TABLE t_sales_order ADD COLUMN IF NOT EXISTS settlement_unit_minutes INT;
ALTER TABLE t_sales_order ADD COLUMN IF NOT EXISTS settlement_method VARCHAR(20) DEFAULT '上下割';
ALTER TABLE t_sales_order ADD COLUMN IF NOT EXISTS customer_contact_snapshot_json TEXT;
ALTER TABLE t_sales_order_line ADD COLUMN IF NOT EXISTS work_description VARCHAR(500);
ALTER TABLE t_sales_order_line ADD COLUMN IF NOT EXISTS period_from DATE;
ALTER TABLE t_sales_order_line ADD COLUMN IF NOT EXISTS period_to DATE;
ALTER TABLE t_sales_order_line ADD COLUMN IF NOT EXISTS over_unit_price DECIMAL(10,0);
ALTER TABLE t_sales_order_line ADD COLUMN IF NOT EXISTS under_unit_price DECIMAL(10,0);
ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS basic_contract_name VARCHAR(200);
ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS basic_contract_date DATE;
