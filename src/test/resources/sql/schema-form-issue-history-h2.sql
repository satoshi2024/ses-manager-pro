-- テスト用(冪等): V237__form_issue_history_and_work_record_confirmer.sql 相当を共有インメモリH2へ適用する（#858）。
-- 複数コンテキストで再実行されても失敗しないよう IF NOT EXISTS を用いる。

CREATE TABLE IF NOT EXISTS t_form_issue_history (
    id                           BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id                    VARCHAR(64) NOT NULL DEFAULT 'default',
    form_type                    VARCHAR(32) NOT NULL,
    form_id                      BIGINT NOT NULL,
    issue_count                  INT NOT NULL DEFAULT 0,
    first_issued_at              DATETIME NULL,
    last_issued_at               DATETIME NULL,
    staff_name_snapshot          VARCHAR(200) NULL,
    basic_contract_name_snapshot VARCHAR(200) NULL,
    basic_contract_date_snapshot DATE NULL,
    snapshot_captured            TINYINT NOT NULL DEFAULT 0,
    created_at                   DATETIME DEFAULT CURRENT_TIMESTAMP,
    updated_at                   DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_form_issue_history_form (tenant_id, form_type, form_id)
);

ALTER TABLE t_work_record ADD COLUMN IF NOT EXISTS confirmed_by BIGINT;
ALTER TABLE t_work_record ADD COLUMN IF NOT EXISTS confirmed_by_name VARCHAR(100);
ALTER TABLE t_work_record ADD COLUMN IF NOT EXISTS confirmed_at DATETIME;

INSERT IGNORE INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported) VALUES
  ('ISSUER_IMAGE', '発行法人ロゴ・角印画像', 'INTERNAL', 10, 'TRANSACTION_DATE', 1);

-- V237 の catalog 行（ISSUER_IMAGE は発行法人の画像で本人へ帰属できないため NOT_ATTRIBUTABLE）
INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, CONCAT('DOCUMENT:', dt.code), 'FILE_OBJECT', 't_document_version.storage_key', 'document-file',
       'NOT_ATTRIBUTABLE', 'pii-inventory.md#DB-017'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (SELECT code FROM m_document_type WHERE code IN ('ISSUER_IMAGE')) dt
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = CONCAT('DOCUMENT:', dt.code));
