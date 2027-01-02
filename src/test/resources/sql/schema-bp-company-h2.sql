-- H2 schema for BP Company Master and Procurement Compliance (V70 + V71)

CREATE TABLE IF NOT EXISTS `m_bp_company` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `tenant_id` BIGINT NOT NULL DEFAULT 1,
    `legal_name` VARCHAR(255) NOT NULL,
    `name_kana` VARCHAR(255),
    `normalized_name` VARCHAR(255),
    `entity_type` VARCHAR(50) NOT NULL,
    `corporate_number` VARCHAR(13),
    `invoice_registration_number` VARCHAR(14),
    `invoice_reg_date` DATE,
    `invoice_cancel_date` DATE,
    `capital_band` VARCHAR(50),
    `employee_band` VARCHAR(50),
    `address` VARCHAR(500),
    `representative` VARCHAR(100),
    `status` VARCHAR(50) NOT NULL DEFAULT 'ACTIVE',
    `suspension_reason` VARCHAR(500),
    `suspension_start_date` DATE,
    `suspension_end_date` DATE,
    `suspension_approved_by` BIGINT,
    `rating` INT DEFAULT 0,
    `primary_sales_user_id` BIGINT,
    `compliance_applicability` VARCHAR(50),
    `applicability_checked_by` BIGINT,
    `applicability_checked_at` DATETIME,
    `applicability_note` TEXT,
    `version` INT NOT NULL DEFAULT 1,
    `created_by` BIGINT,
    `deleted_flag` INT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY `uk_bp_company_normalized` (`tenant_id`, `normalized_name`)
);

CREATE TABLE IF NOT EXISTS `t_bp_contact` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `tenant_id` BIGINT NOT NULL DEFAULT 1,
    `bp_company_id` BIGINT NOT NULL,
    `name` VARCHAR(100) NOT NULL,
    `department` VARCHAR(100),
    `role` VARCHAR(100),
    `email` VARCHAR(255),
    `phone` VARCHAR(50),
    `primary_flag` INT NOT NULL DEFAULT 0,
    `deleted_flag` INT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS `t_bp_bank_account` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `tenant_id` BIGINT NOT NULL DEFAULT 1,
    `bp_company_id` BIGINT NOT NULL,
    `bank_name` VARCHAR(100),
    `branch_name` VARCHAR(100),
    `account_type` VARCHAR(20) DEFAULT 'ORDINARY',
    `encrypted_account_number` VARCHAR(500),
    `account_holder` VARCHAR(100),
    `masked_label` VARCHAR(100) NOT NULL,
    `valid_from` DATE NOT NULL,
    `valid_to` DATE,
    `approval_status` VARCHAR(50) NOT NULL DEFAULT 'PENDING',
    `registered_by` BIGINT,
    `approved_by` BIGINT,
    `approved_at` DATETIME,
    `deleted_flag` INT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS `t_bp_terms` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `tenant_id` BIGINT NOT NULL DEFAULT 1,
    `bp_company_id` BIGINT NOT NULL,
    `effective_from` DATE NOT NULL,
    `effective_to` DATE,
    `closing_day` INT NOT NULL DEFAULT 31,
    `payment_month_offset` INT NOT NULL DEFAULT 1,
    `payment_day` INT NOT NULL DEFAULT 30,
    `fee_bearer` VARCHAR(20) NOT NULL DEFAULT 'PAYEE',
    `payment_method` VARCHAR(50) NOT NULL DEFAULT 'BANK_TRANSFER',
    `fee_bearer_exception_reason` VARCHAR(500),
    `fee_bearer_approved_by` BIGINT,
    `fee_bearer_approved_at` DATETIME,
    `max_payment_days` INT NOT NULL DEFAULT 60,
    `version` INT NOT NULL DEFAULT 1,
    `deleted_flag` INT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS `t_engineer_bp_affiliation` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `tenant_id` BIGINT NOT NULL DEFAULT 1,
    `engineer_id` BIGINT NOT NULL,
    `bp_company_id` BIGINT NOT NULL,
    `valid_from` DATE NOT NULL,
    `valid_to` DATE,
    `deleted_flag` INT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END),
    UNIQUE KEY `uk_affiliation_eng_from` (`engineer_id`, `valid_from`, `active_slot`),
    -- V240（#1002）: 終了日なし所属は要員ごとに1行だけ
    `open_engineer_id` BIGINT GENERATED ALWAYS AS (CASE WHEN `deleted_flag` = 0 AND `valid_to` IS NULL THEN `engineer_id` ELSE NULL END),
    UNIQUE KEY `uk_affiliation_open_engineer` (`open_engineer_id`)
);

CREATE TABLE IF NOT EXISTS `t_bp_evaluation` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `tenant_id` BIGINT NOT NULL DEFAULT 1,
    `bp_company_id` BIGINT NOT NULL,
    `period` VARCHAR(20) NOT NULL,
    `quality_score` INT DEFAULT 0,
    `response_score` INT DEFAULT 0,
    `retention_score` INT DEFAULT 0,
    `compliance_score` INT DEFAULT 0,
    `billing_accuracy_score` INT DEFAULT 0,
    `comment` TEXT,
    `evaluated_by` BIGINT,
    `deleted_flag` INT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS `t_bp_price_negotiation` (
    `id` BIGINT AUTO_INCREMENT PRIMARY KEY,
    `tenant_id` BIGINT NOT NULL DEFAULT 1,
    `bp_company_id` BIGINT NOT NULL,
    `requested_at` DATE NOT NULL,
    `responded_at` DATE,
    `status` VARCHAR(50) NOT NULL DEFAULT 'REQUESTED',
    `requested_amount` DECIMAL(15, 2),
    `agreed_amount` DECIMAL(15, 2),
    `summary` TEXT,
    `document_id` BIGINT,
    `negotiated_at` DATETIME,
    `counterpart_name` VARCHAR(200),
    `current_amount` DECIMAL(15, 2),
    `result_summary` TEXT,
    `contract_id` BIGINT,
    `recorded_by` VARCHAR(100),
    `responded_by` VARCHAR(100),
    `deleted_flag` INT NOT NULL DEFAULT 0,
    `created_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    `updated_at` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS bp_company_id BIGINT;
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS bp_company_name_snapshot VARCHAR(255);
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS terms_snapshot_json TEXT;
ALTER TABLE m_bp_company ADD COLUMN IF NOT EXISTS invoice_reg_date DATE;
ALTER TABLE m_bp_company ADD COLUMN IF NOT EXISTS invoice_cancel_date DATE;
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS cost_center_id BIGINT;
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS tax_rate DECIMAL(6,4);
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS tax_amount DECIMAL(18,0);
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS tax_inclusive_amount DECIMAL(18,0);
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS tax_confirmed_flag TINYINT NOT NULL DEFAULT 0;
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS tax_amount_from_invoice TINYINT NOT NULL DEFAULT 0;
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS service_end_date DATE;
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS invoice_reg_no_snapshot VARCHAR(20);
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS invoice_registered_flag TINYINT;
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS deductible_ratio DECIMAL(5,4);
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS transitional_measure_flag TINYINT NOT NULL DEFAULT 0;
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS company_bears_payment_flag TINYINT NOT NULL DEFAULT 1;
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS paid_bank_account_id BIGINT;
ALTER TABLE t_bp_payment ADD COLUMN IF NOT EXISTS bank_transfer_fee DECIMAL(18,0) NOT NULL DEFAULT 0;

MERGE INTO `m_system_config` (`config_key`, `config_value`, `description`)
KEY (`config_key`) VALUES ('procurement.payment-max-days', '60', '発注支払期日の法務設定上限（受領日からの日数）');

MERGE INTO `m_menu` (`menu_key`, `menu_name`, `path_prefix`, `api_prefix`, `sort_order`)
KEY (`menu_key`) VALUES ('bp-company', 'BP会社管理', '/bp-company', '/api/bp-companies', 45);
