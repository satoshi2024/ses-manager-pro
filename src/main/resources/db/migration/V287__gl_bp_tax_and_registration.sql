-- ============================================================
-- V287: 自動仕訳② BPの計上・支払・消費税列・経過措置（AC-07 #1571）
--   - m_bp_company: 適格請求書発行事業者の登録日・登録取消日
--   - t_bp_payment: 税率・税額・税込額・税確認済・役務提供終了日・
--                   登録番号スナップショット・控除割合・経過措置印・
--                   自社支払印・支払口座・自社負担振込手数料
--   - m_gl_posting_rule: BP計上・支払規則のseed
-- ※ 既存 t_bp_payment 行の税額は推測せず tax_confirmed_flag=0 のまま残す。
-- ============================================================

ALTER TABLE m_bp_company
    ADD COLUMN invoice_reg_date    DATE NULL COMMENT '適格請求書発行事業者の登録日' AFTER invoice_registration_number,
    ADD COLUMN invoice_cancel_date DATE NULL COMMENT '適格請求書発行事業者の登録取消日（当日以後を未登録扱い）' AFTER invoice_reg_date;

ALTER TABLE t_bp_payment
    ADD COLUMN tax_rate                   DECIMAL(6,4)  NULL COMMENT '消費税率（NULL=未確認）' AFTER amount,
    ADD COLUMN tax_amount                 DECIMAL(18,0) NULL COMMENT '消費税額（届いた請求書額優先、NULL=未確認）' AFTER tax_rate,
    ADD COLUMN tax_inclusive_amount       DECIMAL(18,0) NULL COMMENT '税込額（税抜額+消費税額）' AFTER tax_amount,
    ADD COLUMN tax_confirmed_flag         TINYINT       NOT NULL DEFAULT 0 COMMENT '1=税確認済 / 0=未確認' AFTER tax_inclusive_amount,
    ADD COLUMN tax_amount_from_invoice    TINYINT       NOT NULL DEFAULT 0 COMMENT '1=相手請求書の税額を採用' AFTER tax_confirmed_flag,
    ADD COLUMN service_end_date           DATE          NULL COMMENT '役務提供終了日（経過措置割合の判定日）' AFTER tax_amount_from_invoice,
    ADD COLUMN invoice_reg_no_snapshot    VARCHAR(20)   NULL COMMENT '計上時点の適格請求書登録番号' AFTER service_end_date,
    ADD COLUMN invoice_registered_flag    TINYINT       NULL COMMENT '1=登録あり / 0=登録なし / NULL=未確認' AFTER invoice_reg_no_snapshot,
    ADD COLUMN deductible_ratio           DECIMAL(5,4)  NULL COMMENT '仕入税額控除割合' AFTER invoice_registered_flag,
    ADD COLUMN transitional_measure_flag  TINYINT       NOT NULL DEFAULT 0 COMMENT '1=経過措置適用' AFTER deductible_ratio,
    ADD COLUMN company_bears_payment_flag TINYINT       NOT NULL DEFAULT 1 COMMENT '1=自社支払（2階層目以降は初期値0）' AFTER transitional_measure_flag,
    ADD COLUMN paid_bank_account_id       BIGINT        NULL COMMENT '支払口座（t_issuer_bank_account.id）' AFTER paid_date,
    ADD COLUMN bank_transfer_fee          DECIMAL(18,0) NOT NULL DEFAULT 0 COMMENT '自社負担振込手数料（税込）' AFTER paid_bank_account_id;

-- 既存の多段BP（2階層目以降）は明示確認されるまで自社支払対象外とする。
UPDATE t_bp_payment
   SET company_bears_payment_flag = CASE WHEN layer_order = 1 THEN 1 ELSE 0 END;

INSERT IGNORE INTO m_gl_posting_rule
    (tenant_id, legal_entity_id, rule_code, event_type, name, debit_account_code, credit_account_code, tax_code, date_basis, sort_order, enabled)
VALUES
    ('default', 0, 'BP_ACCRUAL_EXPENSE', 'BP_PAYMENT_ACCRUED', '外注費計上（売上原価）', '5110', '2110', 'PUR_10_INV', 'CONTRACT_PERIOD_OVERLAP_END', 110, 1),
    ('default', 0, 'BP_ACCRUAL_INPUT_TAX', 'BP_PAYMENT_ACCRUED', '仮払消費税等（外注費）', '1170', '2110', 'PUR_10_INV', 'CONTRACT_PERIOD_OVERLAP_END', 120, 1),
    ('default', 0, 'BP_PAYMENT_SETTLE', 'BP_PAYMENT_PAID', '買掛金支払', '2110', '1120', NULL, 'PAID_DATE', 130, 1),
    ('default', 0, 'BP_PAYMENT_FEE', 'BP_PAYMENT_PAID', '振込手数料（BP支払・自社負担）', '6180', '1120', 'PUR_10_INV', 'PAID_DATE', 140, 1),
    ('default', 0, 'BP_PAYMENT_FEE_TAX', 'BP_PAYMENT_PAID', '仮払消費税等（振込手数料）', '1170', '1120', 'PUR_10_INV', 'PAID_DATE', 150, 1);
