-- ============================================================
-- V237: 帳票の再発行判定・発行時snapshotと作業報告書の確定者（#858 項目3・4・5・8）
-- ============================================================
-- 項目4・5: 請求書・見積書・注文請書・BP注文書・作業報告書の発行回数と
--   初回発行日時を t_form_issue_history に持ち、2回目以降のPDFに
--   「再発行（初回発行日）」を印字する。あわせて初回発行時点の担当者名と
--   基本契約名・締結日を snapshot として固定し、再発行ではマスタ現在値で
--   なくこの値を使う（snapshot_captured=1 の行は上書きしない）。
--   既存帳票は履歴が無いため、移行後の最初の出力が初回として記録される。
-- 項目8: 作業報告書の確定操作ユーザー（ID・表示名snapshot・確定日時）を
--   t_work_record に持つ。既存の確定済み行は NULL のまま（推測で埋めない）。
-- 項目3: ロゴ・角印アップロードの文書種別 ISSUER_IMAGE を台帳へ足す。
--   画像実体は文書台帳（scan CLEAN 必須）に置き、プロフィールは ID だけを持つ。
--   NF07 の data element catalog（V196）は文書種別ごとに DOCUMENT:<code> を
--   持つため、新種別の行も足す。ロゴ・角印は発行法人の画像で本人へ帰属
--   できないため、分類は NOT_ATTRIBUTABLE（DocumentFileProvider の残余宣言と一致）。
-- ============================================================

CREATE TABLE t_form_issue_history (
    id                           BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id                    VARCHAR(64) NOT NULL DEFAULT 'default' COMMENT 'テナントID',
    form_type                    VARCHAR(32) NOT NULL COMMENT '帳票種別 INVOICE/QUOTATION/SALES_ORDER/BP_ORDER/WORK_REPORT',
    form_id                      BIGINT NOT NULL COMMENT '帳票ID（各帳票テーブルのid）',
    issue_count                  INT NOT NULL DEFAULT 0 COMMENT '発行回数（PDF生成・交付成功時のみ加算）',
    first_issued_at              DATETIME NULL COMMENT '初回発行日時',
    last_issued_at               DATETIME NULL COMMENT '直近発行日時',
    staff_name_snapshot          VARCHAR(200) NULL COMMENT '初回発行時点の担当者名（#858項目5）',
    basic_contract_name_snapshot VARCHAR(200) NULL COMMENT '初回発行時点の基本契約名（#858項目5）',
    basic_contract_date_snapshot DATE NULL COMMENT '初回発行時点の基本契約締結日（#858項目5）',
    snapshot_captured            TINYINT NOT NULL DEFAULT 0 COMMENT 'snapshot取得済み（NULL値の固定と未取得を区別）',
    created_at                   DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '作成日時',
    updated_at                   DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新日時',
    UNIQUE KEY uk_form_issue_history_form (tenant_id, form_type, form_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='帳票発行履歴（#858。再発行判定と発行時snapshot）';

ALTER TABLE t_work_record
    ADD COLUMN confirmed_by      BIGINT NULL COMMENT '確定操作ユーザーID（sys_user.id。既存確定済みはNULL）',
    ADD COLUMN confirmed_by_name VARCHAR(100) NULL COMMENT '確定者表示名snapshot（確定時点のreal_name）',
    ADD COLUMN confirmed_at      DATETIME NULL COMMENT '確定日時';

INSERT IGNORE INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported) VALUES
  ('ISSUER_IMAGE', '発行法人ロゴ・角印画像', 'INTERNAL', 10, 'TRANSACTION_DATE', 1);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, CONCAT('DOCUMENT:', dt.code), 'FILE_OBJECT', 't_document_version.storage_key', 'document-file',
       'NOT_ATTRIBUTABLE', 'pii-inventory.md#DB-017'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (SELECT code FROM m_document_type WHERE code IN ('ISSUER_IMAGE')) dt
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = CONCAT('DOCUMENT:', dt.code));
