-- #1579 電子帳簿保存法と会社法に合わせた保存と、税務調査で出せる形
--   1. マスタ履歴の対象を、顧客・BP会社・法人・発行法人口座・BP口座・固定資産台帳へ広げる（一問一答 問18・問27）
--   2. 調査用ZIPの出力と期確定時の自動保存の記録（追記専用）
--   3. 期ごとの帳簿ZIPを文書台帳へ保存する文書種別 GL_PERIOD_ARCHIVE

ALTER TABLE m_gl_master_history
    DROP CHECK chk_gl_master_history_type;

ALTER TABLE m_gl_master_history
    ADD CONSTRAINT chk_gl_master_history_type CHECK (master_type IN (
        'SETTING', 'PERIOD', 'ACCOUNT', 'TAX_CODE', 'TEMPLATE',
        'CUSTOMER', 'BP_COMPANY', 'LEGAL_ENTITY', 'ISSUER_BANK_ACCOUNT', 'BP_BANK_ACCOUNT',
        'FIXED_ASSET'));

CREATE TABLE t_gl_audit_export (
    id                BIGINT        AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id         VARCHAR(100)  NOT NULL COMMENT 'テナントID',
    legal_entity_id   BIGINT        NOT NULL COMMENT '法人ID',
    export_kind       VARCHAR(20)   NOT NULL COMMENT 'MANUAL=画面から出力 / PERIOD_ARCHIVE=期の確定による保存',
    period_id         BIGINT        NULL COMMENT '会計期間ID（PERIOD_ARCHIVEのみ）',
    finalize_event_id BIGINT        NULL COMMENT '対象の期確定イベントID（PERIOD_ARCHIVEのみ。再開して確定し直すと別になる）',
    date_from         DATE          NOT NULL COMMENT '取引日の始まり',
    date_to           DATE          NOT NULL COMMENT '取引日の終わり',
    file_name         VARCHAR(255)  NOT NULL COMMENT 'ZIPのfile名',
    file_sha256       CHAR(64)      NOT NULL COMMENT 'ZIPのSHA-256',
    file_size         BIGINT        NOT NULL COMMENT 'ZIPの大きさ（byte）',
    entry_count       BIGINT        NOT NULL COMMENT '仕訳の件数',
    line_count        BIGINT        NOT NULL COMMENT '仕訳明細の行数',
    total_debit       DECIMAL(18,0) NOT NULL COMMENT '仕訳帳の借方合計（損益振替を含む）',
    total_credit      DECIMAL(18,0) NOT NULL COMMENT '仕訳帳の貸方合計（損益振替を含む）',
    document_id       BIGINT        NULL COMMENT '文書台帳ID（PERIOD_ARCHIVEのみ）',
    manual_version    VARCHAR(20)   NOT NULL COMMENT '同梱した4つの書類の版',
    exported_by       BIGINT        NULL COMMENT '出力した人のID',
    exported_by_name  VARCHAR(100)  NULL COMMENT '出力した人の名前（その時点の写し）',
    exported_at       DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '出力した日時',
    INDEX idx_gl_audit_export_entity (tenant_id, legal_entity_id, exported_at),
    UNIQUE KEY uk_gl_audit_export_finalize (tenant_id, finalize_event_id),
    CONSTRAINT chk_gl_audit_export_kind CHECK (
        (export_kind = 'MANUAL' AND period_id IS NULL AND finalize_event_id IS NULL AND document_id IS NULL)
        OR (export_kind = 'PERIOD_ARCHIVE' AND period_id IS NOT NULL AND finalize_event_id IS NOT NULL
            AND document_id IS NOT NULL)),
    CONSTRAINT chk_gl_audit_export_range CHECK (date_to >= date_from),
    CONSTRAINT chk_gl_audit_export_balanced CHECK (total_debit = total_credit)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='調査用ZIPの出力・期ごとの保存の記録（追記専用・AC-15 #1579）';

DROP TRIGGER IF EXISTS trg_gl_audit_export_no_update;
CREATE TRIGGER trg_gl_audit_export_no_update BEFORE UPDATE ON t_gl_audit_export
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_audit_export is append-only';

DROP TRIGGER IF EXISTS trg_gl_audit_export_no_delete;
CREATE TRIGGER trg_gl_audit_export_no_delete BEFORE DELETE ON t_gl_audit_export
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_audit_export is append-only';

INSERT IGNORE INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported) VALUES
  ('GL_PERIOD_ARCHIVE', '会計帳簿の期別保存ZIP', 'INTERNAL', 10, 'TRANSACTION_DATE', 1);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'DOCUMENT:GL_PERIOD_ARCHIVE', 'FILE_OBJECT', 't_document_version.storage_key', 'document-file',
       'NOT_ATTRIBUTABLE', 'pii-inventory.md#DB-017'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'DOCUMENT:GL_PERIOD_ARCHIVE');
