-- ============================================================
-- V286: 自動仕訳の共通基盤・請求/返還/入金（AC-06 #1570）
--   - m_gl_posting_rule      自動仕訳規則（法人別上書き可、0=テナント既定）
--   - t_gl_posting_request   仕訳依頼（業務と同一トランザクションで記録・冪等）
--   - t_gl_auto_journal_pending.posting_request_id 連携列
--   - m_gl_setting.auto_posting_start_date 自動仕訳開始日
--   - t_invoice_payment      入金口座・非破壊取消（行を消さない）
-- ============================================================

CREATE TABLE m_gl_posting_rule (
    id                  BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id           VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id     BIGINT       NOT NULL DEFAULT 0 COMMENT '法人ID（0=テナント既定）',
    rule_code           VARCHAR(50)  NOT NULL COMMENT '規則コード',
    event_type          VARCHAR(40)  NOT NULL COMMENT '対象イベント',
    name                VARCHAR(120) NOT NULL COMMENT '規則名称',
    debit_account_code  VARCHAR(20)  NULL COMMENT '借方科目コード',
    credit_account_code VARCHAR(20)  NULL COMMENT '貸方科目コード',
    tax_code            VARCHAR(40)  NULL COMMENT '既定税区分コード',
    date_basis          VARCHAR(40)  NOT NULL COMMENT '計上日基準',
    sort_order          INT          NOT NULL DEFAULT 0 COMMENT '表示順',
    enabled             TINYINT      NOT NULL DEFAULT 1 COMMENT '1=有効',
    updated_by          BIGINT       NULL COMMENT '更新者',
    updated_at          DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    version             INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    UNIQUE KEY uk_gl_posting_rule (tenant_id, legal_entity_id, rule_code),
    INDEX idx_gl_posting_rule_event (tenant_id, legal_entity_id, event_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='自動仕訳規則（出来事別の科目・税区分・計上日基準）';

CREATE TABLE t_gl_posting_request (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id        VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id  BIGINT       NOT NULL COMMENT '法人ID',
    source_type      VARCHAR(40)  NOT NULL COMMENT '元業務データ種別',
    source_id        BIGINT       NOT NULL COMMENT '元業務データID',
    source_event     VARCHAR(40)  NOT NULL COMMENT 'イベント種別',
    event_seq        INT          NOT NULL DEFAULT 1 COMMENT '同一データの発生通番',
    work_month       VARCHAR(7)   NOT NULL COMMENT '対象月（YYYY-MM）',
    transaction_date DATE         NULL COMMENT '解決済み取引日',
    payload_json     LONGTEXT     NULL COMMENT 'スナップショットJSON',
    status           VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/PROCESSING/POSTED/STOPPED/SKIPPED',
    entry_id         BIGINT       NULL COMMENT '作成された確定仕訳ID',
    reason_code      VARCHAR(50)  NULL COMMENT '停止/スキップ理由コード',
    reason_message   VARCHAR(500) NULL COMMENT '停止/スキップ理由メッセージ',
    attempt_count    INT          NOT NULL DEFAULT 0 COMMENT '試行回数',
    next_attempt_at  DATETIME(3)  NULL COMMENT '次回再試行日時',
    created_by       BIGINT       NULL COMMENT '作成者ID',
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    UNIQUE KEY uk_gl_posting_req_event (tenant_id, source_type, source_id, source_event, event_seq),
    INDEX idx_gl_posting_req_status (tenant_id, status, next_attempt_at),
    INDEX idx_gl_posting_req_entity_month (tenant_id, legal_entity_id, work_month, status),
    INDEX idx_gl_posting_req_source (tenant_id, source_type, source_id),
    CONSTRAINT chk_gl_posting_req_status CHECK (status IN ('PENDING', 'PROCESSING', 'POSTED', 'STOPPED', 'SKIPPED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='自動仕訳の依頼（業務更新と同一トランザクションで記録・冪等）';

ALTER TABLE t_gl_auto_journal_pending
    ADD COLUMN posting_request_id BIGINT NULL COMMENT '対応する仕訳依頼ID' AFTER source_event,
    ADD INDEX idx_gl_pending_req (posting_request_id);

ALTER TABLE m_gl_setting
    ADD COLUMN auto_posting_start_date DATE NULL COMMENT '自動仕訳開始日（NULLは記帳開始日を使用）' AFTER bookkeeping_start_date;

ALTER TABLE t_invoice_payment
    ADD COLUMN bank_account_id BIGINT NULL COMMENT '入金口座（t_issuer_bank_account.id）' AFTER fee,
    ADD COLUMN cancelled_flag  TINYINT NOT NULL DEFAULT 0 COMMENT '1=取消済（行を消さない）' AFTER remarks,
    ADD COLUMN cancelled_at    DATETIME(3) NULL COMMENT '取消日時' AFTER cancelled_flag,
    ADD COLUMN cancelled_by    BIGINT NULL COMMENT '取消実行者ID' AFTER cancelled_at,
    ADD COLUMN cancel_reason   VARCHAR(500) NULL COMMENT '取消理由' AFTER cancelled_by,
    ADD INDEX idx_invoice_payment_active (invoice_id, cancelled_flag, paid_date);

-- 初期規則（請求・返還・入金、defaultテナント共通: legal_entity_id=0）
INSERT IGNORE INTO m_gl_posting_rule
    (tenant_id, legal_entity_id, rule_code, event_type, name, debit_account_code, credit_account_code, tax_code, date_basis, sort_order, enabled)
VALUES
    ('default', 0, 'AR_REVENUE_10', 'INVOICE_SENT', '売上計上（10%）', '1130', '4110', 'SALE_10', 'CONTRACT_PERIOD_OVERLAP_END', 10, 1),
    ('default', 0, 'AR_REVENUE_8', 'INVOICE_SENT', '売上計上（軽減8%）', '1130', '4110', 'SALE_8_REDUCED', 'CONTRACT_PERIOD_OVERLAP_END', 20, 1),
    ('default', 0, 'AR_REVENUE_EXEMPT', 'INVOICE_SENT', '売上計上（非課税・対象外）', '1130', '4110', 'NON_TAXABLE', 'CONTRACT_PERIOD_OVERLAP_END', 30, 1),
    ('default', 0, 'AR_OUTPUT_TAX', 'INVOICE_SENT', '仮受消費税等', '1130', '2180', 'SALE_10', 'CONTRACT_PERIOD_OVERLAP_END', 40, 1),
    ('default', 0, 'AR_RETURN_REVENUE', 'INVOICE_RETURN_SENT', '売上返還', '4110', '1130', 'SALE_RETURN_10', 'RETURN_ISSUED_DATE', 50, 1),
    ('default', 0, 'AR_PAYMENT_RECEIPT', 'INVOICE_PAYMENT_RECEIVED', '売掛金入金', '1120', '1130', NULL, 'PAID_DATE', 60, 1),
    ('default', 0, 'AR_PAYMENT_FEE', 'INVOICE_PAYMENT_RECEIVED', '振込手数料（対価の返還等）', '6180', '1130', 'SALE_RETURN_10', 'PAID_DATE', 70, 1),
    ('default', 0, 'AR_PAYMENT_FEE_TAX', 'INVOICE_PAYMENT_RECEIVED', '振込手数料消費税（対価の返還等）', '2180', '1130', 'SALE_RETURN_10', 'PAID_DATE', 80, 1);
