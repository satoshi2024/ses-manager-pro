-- ============================================================
-- V288: 自動仕訳③ 経費の税区分・登録番号・特例理由・種類マスタ（AC-08 #1572）
--   - m_gl_expense_category: 経費種別と勘定科目の対応マスタ（増設可）
--   - m_gl_setting.small_amount_exception_enabled: 少額特例（1万円未満）適用可否
--   - t_expense_request: 支払先・T番号・税区分・税額・特例理由・確定科目・支払日・支払口座
--   - chk_expense_category 制約を解除してマスタ追加を許容
--   - m_gl_posting_rule: 経費承認・支払規則のseed
-- ============================================================

CREATE TABLE m_gl_expense_category (
    id                          BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id                   VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id             BIGINT       NOT NULL DEFAULT 0 COMMENT '法人ID（0=テナント既定）',
    category_code               VARCHAR(30)  NOT NULL COMMENT '経費種別コード（画面・t_expense_request.categoryと一致）',
    name                        VARCHAR(100) NOT NULL COMMENT '表示名',
    account_code                VARCHAR(20)  NOT NULL COMMENT '既定勘定科目コード',
    default_tax_code            VARCHAR(40)  NULL COMMENT '既定税区分コード',
    default_ledger_only_reason  VARCHAR(30)  NULL COMMENT '既定の帳簿保存特例理由',
    requires_account_selection  TINYINT      NOT NULL DEFAULT 0 COMMENT '1=会計担当が科目を選択',
    sort_order                  INT          NOT NULL DEFAULT 0 COMMENT '表示順',
    enabled                     TINYINT      NOT NULL DEFAULT 1 COMMENT '1=有効',
    created_at                  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at                  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_gl_expense_cat (tenant_id, legal_entity_id, category_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='経費種別と勘定科目の対応マスタ';

INSERT IGNORE INTO m_gl_expense_category
    (tenant_id, legal_entity_id, category_code, name, account_code, default_tax_code, default_ledger_only_reason, requires_account_selection, sort_order, enabled)
VALUES
    ('default', 0, '交通費', '交通費', '6150', 'PUR_10_INV', 'PUBLIC_TRANSIT', 0, 10, 1),
    ('default', 0, '研修費', '研修費', '6220', 'PUR_10_INV', NULL, 0, 20, 1),
    ('default', 0, '立替経費', '立替経費', '6170', 'PUR_10_INV', NULL, 1, 30, 1);

ALTER TABLE m_gl_setting
    ADD COLUMN small_amount_exception_enabled TINYINT NOT NULL DEFAULT 1 COMMENT '少額特例（税込1万円未満・〜2029-09-30）適用可否' AFTER tax_calculation_method;

ALTER TABLE t_expense_request
    DROP CHECK chk_expense_category,
    ADD COLUMN counterparty_name    VARCHAR(200)  NULL COMMENT '支払先のお店・会社名' AFTER description,
    ADD COLUMN invoice_reg_no       VARCHAR(20)   NULL COMMENT '領収書の適格請求書登録番号' AFTER counterparty_name,
    ADD COLUMN has_invoice_reg      TINYINT       NULL COMMENT '1=T番号あり / 0=なし / NULL=未回答' AFTER invoice_reg_no,
    ADD COLUMN tax_code             VARCHAR(40)   NULL COMMENT '会計確定税区分コード' AFTER has_invoice_reg,
    ADD COLUMN tax_amount           DECIMAL(18,0) NULL COMMENT '消費税額（整数円）' AFTER tax_code,
    ADD COLUMN ledger_only_reason   VARCHAR(30)   NULL COMMENT '帳簿のみ保存の特例理由（PUBLIC_TRANSIT/BUSINESS_TRIP/SMALL_AMOUNT/NONE）' AFTER tax_amount,
    ADD COLUMN expense_account_code VARCHAR(20)   NULL COMMENT '会計確定勘定科目コード' AFTER ledger_only_reason,
    ADD COLUMN paid_date            DATE          NULL COMMENT '実際の支払日' AFTER paid_at,
    ADD COLUMN paid_bank_account_id BIGINT        NULL COMMENT '支払口座（t_issuer_bank_account.id）' AFTER paid_date;

INSERT IGNORE INTO m_gl_posting_rule
    (tenant_id, legal_entity_id, rule_code, event_type, name, debit_account_code, credit_account_code, tax_code, date_basis, sort_order, enabled)
VALUES
    ('default', 0, 'EXPENSE_ACCRUAL_DEBIT', 'EXPENSE_APPROVED', '経費計上（費用）', '6150', '2120', 'PUR_10_INV', 'EXPENSE_DATE', 210, 1),
    ('default', 0, 'EXPENSE_ACCRUAL_INPUT_TAX', 'EXPENSE_APPROVED', '仮払消費税等（経費）', '1170', '2120', 'PUR_10_INV', 'EXPENSE_DATE', 220, 1),
    ('default', 0, 'EXPENSE_PAYMENT_SETTLE', 'EXPENSE_PAID', '未払金（従業員）支払', '2120', '1120', NULL, 'PAID_DATE', 230, 1);
