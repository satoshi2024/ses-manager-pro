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
