-- ============================================================
-- V284: 仕訳・不変元帳・ひな形・証憑（AC-03 #1567）
--   - t_gl_draft / t_gl_draft_line     下書き（編集・削除可、帳簿に出ない）
--   - t_gl_period_sequence             法人×期の採番カウンタ（FOR UPDATE で欠番防止）
--   - t_gl_entry / t_gl_line           確定仕訳（追記専用＋trigger）
--   - t_gl_entry_attachment            証憑添付（FileReferenceProvider 対象）
--   - m_gl_template / m_gl_template_line 仕訳ひな形（初期9件を seed）
-- ============================================================

CREATE TABLE t_gl_draft (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id        VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id  BIGINT       NOT NULL COMMENT '法人ID',
    transaction_date DATE         NOT NULL COMMENT '取引日',
    entry_type       VARCHAR(20)  NOT NULL DEFAULT 'NORMAL' COMMENT 'NORMAL/OPENING/CLOSING_ADJ/CARRY_FORWARD',
    summary          VARCHAR(500) NOT NULL COMMENT '摘要',
    prior_month_flag TINYINT      NOT NULL DEFAULT 0 COMMENT '前月分計上フラグ',
    template_id      BIGINT       NULL COMMENT '作成元ひな形ID',
    source_type      VARCHAR(40)  NULL COMMENT '元業務データ種別（MANUAL等）',
    source_id        BIGINT       NULL COMMENT '元業務データID',
    source_event     VARCHAR(40)  NULL COMMENT '元業務イベント',
    created_by       BIGINT       NULL COMMENT '作成者',
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_by       BIGINT       NULL COMMENT '更新者',
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    version          INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    deleted_flag     TINYINT      NOT NULL DEFAULT 0 COMMENT '論理削除フラグ',
    INDEX idx_gl_draft_entity_date (tenant_id, legal_entity_id, deleted_flag, transaction_date),
    CONSTRAINT chk_gl_draft_type CHECK (entry_type IN ('NORMAL', 'OPENING', 'CLOSING_ADJ', 'CARRY_FORWARD'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='仕訳下書き（編集・削除可能）';

CREATE TABLE t_gl_draft_line (
    id                  BIGINT        AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id           VARCHAR(100)  NOT NULL COMMENT 'テナントID',
    draft_id            BIGINT        NOT NULL COMMENT '下書きID',
    line_no             INT           NOT NULL COMMENT '行番号',
    side                VARCHAR(10)   NOT NULL COMMENT 'DEBIT/CREDIT',
    account_id          BIGINT        NOT NULL COMMENT '勘定科目ID',
    subledger_type      VARCHAR(20)   NOT NULL DEFAULT 'NONE' COMMENT '補助区分',
    subledger_id        BIGINT        NULL COMMENT '補助対象ID',
    subledger_name      VARCHAR(200)  NULL COMMENT '補助対象名',
    amount              DECIMAL(18,0) NOT NULL COMMENT '金額（正の整数円）',
    tax_code            VARCHAR(40)   NULL COMMENT '税区分コード',
    tax_amount          DECIMAL(18,0) NOT NULL DEFAULT 0 COMMENT '消費税額（整数円）',
    counterparty_reg_no VARCHAR(20)   NULL COMMENT '相手方適格請求書登録番号',
    invoice_registered  TINYINT       NULL COMMENT '相手方登録有無（1=登録済/0=未登録/NULL=不明）',
    description         VARCHAR(500)  NULL COMMENT '行摘要',
    quantity            DECIMAL(14,2) NULL COMMENT '数量（別表二十四対応）',
    unit_price          DECIMAL(18,2) NULL COMMENT '単価（別表二十四対応）',
    UNIQUE KEY uk_gl_draft_line_no (draft_id, line_no),
    INDEX idx_gl_draft_line_acct (tenant_id, account_id),
    CONSTRAINT fk_gl_draft_line_draft FOREIGN KEY (draft_id) REFERENCES t_gl_draft(id)
        ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT chk_gl_draft_line_side CHECK (side IN ('DEBIT', 'CREDIT')),
    CONSTRAINT chk_gl_draft_line_amt CHECK (amount >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='仕訳下書き明細';

CREATE TABLE t_gl_period_sequence (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id       VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id BIGINT       NOT NULL COMMENT '法人ID',
    period_id       BIGINT       NOT NULL COMMENT '会計期間ID',
    next_number     INT          NOT NULL DEFAULT 1 COMMENT '次回採番番号',
    UNIQUE KEY uk_gl_period_seq (tenant_id, legal_entity_id, period_id),
    CONSTRAINT chk_gl_period_seq_next CHECK (next_number >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='仕訳番号採番カウンタ（法人×会計期間）';

CREATE TABLE t_gl_entry (
    id                 BIGINT        AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id          VARCHAR(100)  NOT NULL COMMENT 'テナントID',
    legal_entity_id    BIGINT        NOT NULL COMMENT '法人ID',
    period_id          BIGINT        NOT NULL COMMENT '会計期間ID',
    entry_number       INT           NOT NULL COMMENT '仕訳番号（法人×期ごとの連番）',
    transaction_date   DATE          NOT NULL COMMENT '取引日',
    entered_at         DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '入力日時（DB時刻）',
    entered_by         BIGINT        NULL COMMENT '入力者ID',
    entered_by_name    VARCHAR(100)  NULL COMMENT '入力者名スナップショット',
    confirmed_by       BIGINT        NULL COMMENT '確定者ID',
    confirmed_by_name  VARCHAR(100)  NULL COMMENT '確定者名スナップショット',
    summary            VARCHAR(500)  NOT NULL COMMENT '摘要',
    entry_type         VARCHAR(20)   NOT NULL COMMENT 'NORMAL/OPENING/CLOSING_ADJ/CARRY_FORWARD/REVERSAL/CORRECTION',
    source_type        VARCHAR(40)   NULL COMMENT '元業務データ種別（MANUAL/INVOICE/PAYMENT/BP_PAYMENT/EXPENSE等）',
    source_id          BIGINT        NULL COMMENT '元業務データID',
    source_event       VARCHAR(40)   NULL COMMENT '元業務イベント',
    original_entry_id  BIGINT        NULL COMMENT '元の仕訳ID（取消・訂正時）',
    reversal_entry_id  BIGINT        NULL COMMENT '対応する取消仕訳ID（訂正時）',
    reversed_target_id BIGINT        NULL COMMENT '取消対象の元仕訳ID（REVERSAL行のみ設定、一意制約で1回のみ取消）',
    opening_period_key BIGINT        NULL COMMENT '開始残高対象の期ID（OPENING行のみ設定、期ごと1件制限）',
    late_entry_flag    TINYINT       NOT NULL DEFAULT 0 COMMENT '遅入力印（通常業務処理サイクル超過）',
    prior_month_flag   TINYINT       NOT NULL DEFAULT 0 COMMENT '前月分計上フラグ',
    reason             VARCHAR(500)  NULL COMMENT '取消・訂正理由',
    draft_id           BIGINT        NULL COMMENT '確定元下書きID',
    total_debit        DECIMAL(18,0) NOT NULL COMMENT '借方合計（整数円）',
    total_credit       DECIMAL(18,0) NOT NULL COMMENT '貸方合計（整数円）',
    UNIQUE KEY uk_gl_entry_number (tenant_id, legal_entity_id, period_id, entry_number),
    UNIQUE KEY uk_gl_entry_reversal_once (tenant_id, reversed_target_id),
    INDEX idx_gl_entry_opening (tenant_id, legal_entity_id, opening_period_key),
    INDEX idx_gl_entry_entity_date_type (tenant_id, legal_entity_id, transaction_date, entry_type, id),
    INDEX idx_gl_entry_source (tenant_id, source_type, source_id),
    INDEX idx_gl_entry_orig (tenant_id, original_entry_id),
    INDEX idx_gl_entry_entered (tenant_id, legal_entity_id, entered_at),
    CONSTRAINT chk_gl_entry_type CHECK (entry_type IN ('NORMAL', 'OPENING', 'CLOSING_ADJ', 'CARRY_FORWARD', 'REVERSAL', 'CORRECTION')),
    CONSTRAINT chk_gl_entry_balanced CHECK (total_debit = total_credit AND total_debit > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='確定仕訳見出し（追記専用）';

CREATE TABLE t_gl_line (
    id                  BIGINT        AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id           VARCHAR(100)  NOT NULL COMMENT 'テナントID',
    entry_id            BIGINT        NOT NULL COMMENT '確定仕訳ID',
    line_no             INT           NOT NULL COMMENT '行番号',
    side                VARCHAR(10)   NOT NULL COMMENT 'DEBIT/CREDIT',
    account_id          BIGINT        NOT NULL COMMENT '勘定科目ID',
    account_code        VARCHAR(20)   NOT NULL COMMENT '確定時点の科目コード',
    account_name        VARCHAR(100)  NOT NULL COMMENT '確定時点の科目名',
    account_category    VARCHAR(20)   NOT NULL COMMENT '確定時点の科目区分',
    display_section     VARCHAR(40)   NOT NULL COMMENT '確定時点の表示区分',
    normal_balance      VARCHAR(10)   NOT NULL COMMENT '確定時点の正常残高側',
    subledger_type      VARCHAR(20)   NOT NULL DEFAULT 'NONE' COMMENT '補助区分',
    subledger_id        BIGINT        NULL COMMENT '補助対象ID',
    subledger_name      VARCHAR(200)  NULL COMMENT '確定時点の補助対象名',
    amount              DECIMAL(18,0) NOT NULL COMMENT '金額（正の整数円）',
    tax_code            VARCHAR(40)   NULL COMMENT '税区分コード',
    tax_code_name       VARCHAR(100)  NULL COMMENT '確定時点の税区分名',
    tax_rate            DECIMAL(6,4)  NULL COMMENT '確定時点の税率',
    deductible_ratio    DECIMAL(5,4)  NULL COMMENT '確定時点の控除割合',
    tax_amount          DECIMAL(18,0) NOT NULL DEFAULT 0 COMMENT '消費税額（整数円）',
    counterparty_reg_no VARCHAR(20)   NULL COMMENT '相手方登録番号',
    invoice_registered  TINYINT       NULL COMMENT '相手方登録有無',
    description         VARCHAR(500)  NULL COMMENT '行摘要',
    quantity            DECIMAL(14,2) NULL COMMENT '数量（別表二十四対応）',
    unit_price          DECIMAL(18,2) NULL COMMENT '単価（別表二十四対応）',
    UNIQUE KEY uk_gl_line_entry_no (entry_id, line_no),
    INDEX idx_gl_line_entry_acct (entry_id, account_id, side, amount),
    INDEX idx_gl_line_tenant_acct (tenant_id, account_id, entry_id),
    INDEX idx_gl_line_subledger (tenant_id, subledger_type, subledger_name),
    CONSTRAINT fk_gl_line_entry FOREIGN KEY (entry_id) REFERENCES t_gl_entry(id)
        ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_gl_line_side CHECK (side IN ('DEBIT', 'CREDIT')),
    CONSTRAINT chk_gl_line_amount CHECK (amount > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='確定仕訳明細（追記専用）';

-- 確定仕訳と明細は追記専用。UPDATE / DELETE を trigger で拒否する。
DROP TRIGGER IF EXISTS trg_gl_entry_no_update;
CREATE TRIGGER trg_gl_entry_no_update BEFORE UPDATE ON t_gl_entry
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_entry is append-only';

DROP TRIGGER IF EXISTS trg_gl_entry_no_delete;
CREATE TRIGGER trg_gl_entry_no_delete BEFORE DELETE ON t_gl_entry
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_entry is append-only';

DROP TRIGGER IF EXISTS trg_gl_line_no_update;
CREATE TRIGGER trg_gl_line_no_update BEFORE UPDATE ON t_gl_line
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_line is append-only';

DROP TRIGGER IF EXISTS trg_gl_line_no_delete;
CREATE TRIGGER trg_gl_line_no_delete BEFORE DELETE ON t_gl_line
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_line is append-only';

CREATE TABLE t_gl_entry_attachment (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id       VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id BIGINT       NOT NULL COMMENT '法人ID',
    draft_id        BIGINT       NULL COMMENT '下書きID',
    entry_id        BIGINT       NULL COMMENT '確定仕訳ID',
    stored_name     VARCHAR(255) NOT NULL COMMENT '保存ファイル名',
    original_name   VARCHAR(255) NOT NULL COMMENT '元ファイル名',
    content_type    VARCHAR(100) NULL COMMENT 'Content-Type',
    file_size       BIGINT       NOT NULL DEFAULT 0 COMMENT 'ファイルサイズ（バイト）',
    uploaded_by     BIGINT       NULL COMMENT 'アップロード者ID',
    uploaded_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT 'アップロード日時',
    UNIQUE KEY uk_gl_att_stored_name (stored_name),
    INDEX idx_gl_att_draft (tenant_id, draft_id),
    INDEX idx_gl_att_entry (tenant_id, entry_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='仕訳証憑ファイル';

CREATE TABLE m_gl_template (
    id                BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id         VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id   BIGINT       NULL COMMENT '法人ID（NULLはテナント共通ひな形）',
    template_code     VARCHAR(50)  NOT NULL COMMENT 'ひな形コード',
    name              VARCHAR(100) NOT NULL COMMENT 'ひな形名称',
    default_summary   VARCHAR(500) NOT NULL COMMENT '既定摘要',
    recurring_monthly TINYINT      NOT NULL DEFAULT 0 COMMENT '毎月下書き生成対象（1=対象）',
    recurring_day     TINYINT      NULL COMMENT '毎月下書き生成の取引日（1〜28）',
    sort_order        INT          NOT NULL DEFAULT 0 COMMENT '表示順',
    enabled           TINYINT      NOT NULL DEFAULT 1 COMMENT '1=有効',
    created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_gl_template_code (tenant_id, template_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='仕訳ひな形';

CREATE TABLE m_gl_template_line (
    id             BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id      VARCHAR(100) NOT NULL COMMENT 'テナントID',
    template_id    BIGINT       NOT NULL COMMENT 'ひな形ID',
    line_no        INT          NOT NULL COMMENT '行番号',
    side           VARCHAR(10)  NOT NULL COMMENT 'DEBIT/CREDIT',
    account_code   VARCHAR(20)  NOT NULL COMMENT '勘定科目コード',
    tax_code       VARCHAR(40)  NULL COMMENT '既定税区分コード',
    description    VARCHAR(200) NULL COMMENT '行摘要',
    UNIQUE KEY uk_gl_template_line_no (template_id, line_no),
    CONSTRAINT fk_gl_template_line_tpl FOREIGN KEY (template_id) REFERENCES m_gl_template(id)
        ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT chk_gl_template_line_side CHECK (side IN ('DEBIT', 'CREDIT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='仕訳ひな形明細';

-- 毎月下書き生成の重複防止記録（確定・削除・日付移動後も同じひな形×月を二重生成しない）
CREATE TABLE t_gl_recurring_draft_log (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id       VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id BIGINT       NOT NULL COMMENT '法人ID',
    template_id     BIGINT       NOT NULL COMMENT 'ひな形ID',
    work_month      VARCHAR(7)   NOT NULL COMMENT '対象月（YYYY-MM）',
    draft_id        BIGINT       NULL COMMENT '作成した下書きID',
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    UNIQUE KEY uk_gl_recurring_draft (tenant_id, legal_entity_id, template_id, work_month)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='毎月下書き生成ログ（重複防止）';

-- 初期ひな形 9件（#1567）
INSERT IGNORE INTO m_gl_template (tenant_id, legal_entity_id, template_code, name, default_summary, recurring_monthly, recurring_day, sort_order, enabled)
VALUES
    ('default', NULL, 'CAPITAL_CONTRIBUTION', '資本金の払込', '設立資本金払込', 0, NULL, 10, 1),
    ('default', NULL, 'FOUNDING_COST', '創立費', '会社設立に伴う創立費', 0, NULL, 20, 1),
    ('default', NULL, 'PAYROLL_SOCIAL_INS', '給与と社会保険', '月次給与・社会保険料計上', 1, 25, 30, 1),
    ('default', NULL, 'WITHHOLDING_TAX_PAY', '源泉所得税の納付', '源泉所得税納付', 1, 10, 40, 1),
    ('default', NULL, 'OFFICE_RENT', '地代家賃', '事務所家賃支払', 1, 27, 50, 1),
    ('default', NULL, 'BANK_FEE', '銀行の手数料', '振込・口座維持手数料', 0, NULL, 60, 1),
    ('default', NULL, 'DIRECTOR_LOAN_IN', '役員からの借入れ', '役員借入金受入', 0, NULL, 70, 1),
    ('default', NULL, 'DIRECTOR_LOAN_REPAY', '役員借入金の返済', '役員借入金返済', 0, NULL, 80, 1),
    ('default', NULL, 'TAX_PAYMENT', '税金の納付', '法人税等納付', 0, NULL, 90, 1);

INSERT IGNORE INTO m_gl_template_line (tenant_id, template_id, line_no, side, account_code, tax_code, description)
SELECT 'default', t.id, v.line_no, v.side, v.account_code, v.tax_code, v.description
FROM m_gl_template t
JOIN (
    SELECT 'CAPITAL_CONTRIBUTION' AS code, 1 AS line_no, 'DEBIT' AS side, '1120' AS account_code, NULL AS tax_code, '普通預金' AS description
    UNION ALL SELECT 'CAPITAL_CONTRIBUTION', 2, 'CREDIT', '3110', 'OUT_OF_SCOPE', '資本金'
    UNION ALL SELECT 'FOUNDING_COST', 1, 'DEBIT', '1310', 'OUT_OF_SCOPE', '創立費'
    UNION ALL SELECT 'FOUNDING_COST', 2, 'CREDIT', '1120', NULL, '普通預金'
    UNION ALL SELECT 'PAYROLL_SOCIAL_INS', 1, 'DEBIT', '6120', 'OUT_OF_SCOPE', '給料手当（総額）'
    UNION ALL SELECT 'PAYROLL_SOCIAL_INS', 2, 'DEBIT', '6130', 'OUT_OF_SCOPE', '法定福利費（会社負担）'
    UNION ALL SELECT 'PAYROLL_SOCIAL_INS', 3, 'CREDIT', '2160', 'OUT_OF_SCOPE', '預り金（源泉・社保本人負担）'
    UNION ALL SELECT 'PAYROLL_SOCIAL_INS', 4, 'CREDIT', '1120', NULL, '普通預金（差引支給額）'
    UNION ALL SELECT 'WITHHOLDING_TAX_PAY', 1, 'DEBIT', '2160', 'OUT_OF_SCOPE', '預り金（源泉所得税）'
    UNION ALL SELECT 'WITHHOLDING_TAX_PAY', 2, 'CREDIT', '1120', NULL, '普通預金'
    UNION ALL SELECT 'OFFICE_RENT', 1, 'DEBIT', '6200', 'PUR_10_INV', '地代家賃（税抜）'
    UNION ALL SELECT 'OFFICE_RENT', 2, 'DEBIT', '1170', NULL, '仮払消費税等'
    UNION ALL SELECT 'OFFICE_RENT', 3, 'CREDIT', '1120', NULL, '普通預金'
    UNION ALL SELECT 'BANK_FEE', 1, 'DEBIT', '6180', 'PUR_10_INV', '支払手数料（税抜）'
    UNION ALL SELECT 'BANK_FEE', 2, 'DEBIT', '1170', NULL, '仮払消費税等'
    UNION ALL SELECT 'BANK_FEE', 3, 'CREDIT', '1120', NULL, '普通預金'
    UNION ALL SELECT 'DIRECTOR_LOAN_IN', 1, 'DEBIT', '1120', NULL, '普通預金'
    UNION ALL SELECT 'DIRECTOR_LOAN_IN', 2, 'CREDIT', '2190', 'OUT_OF_SCOPE', '短期借入金（役員）'
    UNION ALL SELECT 'DIRECTOR_LOAN_REPAY', 1, 'DEBIT', '2190', 'OUT_OF_SCOPE', '短期借入金（役員）'
    UNION ALL SELECT 'DIRECTOR_LOAN_REPAY', 2, 'CREDIT', '1120', NULL, '普通預金'
    UNION ALL SELECT 'TAX_PAYMENT', 1, 'DEBIT', '2140', 'OUT_OF_SCOPE', '未払法人税等'
    UNION ALL SELECT 'TAX_PAYMENT', 2, 'CREDIT', '1120', NULL, '普通預金'
) v ON v.code = t.template_code
WHERE t.tenant_id = 'default';
