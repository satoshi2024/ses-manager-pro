-- ============================================================
-- V231: BP注文書（#827）
-- ============================================================
-- 契約ごとに版を持つ注文書（t_bp_order）。初版で採番した order_no を補充版でも
-- 引き継ぎ、version_no+1・旧版 SUPERSEDED とする。書面内容は発行時点snapshot
-- （content_snapshot_json）に固定し、PDF正本は文書台帳（BP_ORDER / 受領は
-- BP_ORDER_ACK、保存10年・取引日基準）に置く。顧客名・売単価・粗利は持たない。
-- order_no は insert 後に id から採番するため NULL 可（UNIQUE は NULL を区別する）。
-- NF07 の data element catalog（V196）は文書種別ごとに DOCUMENT:<code> を持つため、
-- V197 と同じ規則で新種別の行も足す。
-- ============================================================

CREATE TABLE t_bp_order (
    id                    BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id             VARCHAR(64) NOT NULL DEFAULT 'default' COMMENT 'テナントID（契約のtenant_id）',
    legal_entity_id       BIGINT NULL COMMENT '法人ID（契約のlegal_entity_id。採番の一意範囲）',
    contract_id           BIGINT NOT NULL COMMENT '対象契約ID（t_contract.id）',
    bp_company_id         BIGINT NOT NULL COMMENT '宛先BP会社ID（m_bp_company.id）',
    order_no              VARCHAR(32) NULL COMMENT '注文書番号 PO-{年}-{id}（insert後採番。補充版は同番号）',
    version_no            INT NOT NULL COMMENT '版番号（1=初版、2以降=補充版）',
    order_date            DATE NOT NULL COMMENT '注文日（委託日）',
    status                VARCHAR(16) NOT NULL DEFAULT 'ISSUED' COMMENT 'ISSUED/SUPERSEDED',
    content_snapshot_json TEXT NOT NULL COMMENT '発行時点の書面内容（BpOrderSnapshot JSON）',
    undecided_items_json  TEXT NULL COMMENT '未定事項JSON（理由・決定予定日）',
    document_id           BIGINT NULL COMMENT '注文書PDFの文書台帳ID（BP_ORDER）',
    ack_document_id       BIGINT NULL COMMENT '注文請書PDFの文書台帳ID（BP_ORDER_ACK）',
    delivered_at          DATETIME NULL COMMENT '交付日時（PORTAL=発行時、DOWNLOAD=download時）',
    delivery_method       VARCHAR(16) NOT NULL DEFAULT 'PORTAL' COMMENT '交付方法 PORTAL/DOWNLOAD',
    acknowledged_at       DATETIME NULL COMMENT '受領日時',
    acknowledged_by       BIGINT NULL COMMENT '受領したポータルユーザーID',
    ack_method            VARCHAR(16) NULL COMMENT '受領方法 PORTAL/UPLOAD',
    created_at            DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '作成日時',
    updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新日時',
    deleted_flag          TINYINT NOT NULL DEFAULT 0 COMMENT '論理削除フラグ',
    version               INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    UNIQUE KEY uk_bp_order_contract_version (contract_id, version_no),
    UNIQUE KEY uk_bp_order_legal_entity_no_version (legal_entity_id, order_no, version_no),
    INDEX idx_bp_order_bp_status (bp_company_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='BP注文書（#827。契約ごとの版・補充版、発行時点snapshotと台帳正本）';

INSERT IGNORE INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported) VALUES
  ('BP_ORDER',     '注文書(BP向け)',   'OUTGOING', 10, 'TRANSACTION_DATE', 1),
  ('BP_ORDER_ACK', '注文請書(BP受領)', 'INCOMING', 10, 'TRANSACTION_DATE', 1);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, CONCAT('DOCUMENT:', dt.code), 'FILE_OBJECT', 't_document_version.storage_key', 'document-file',
       'ATTRIBUTABLE', 'pii-inventory.md#DB-017'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (SELECT code FROM m_document_type WHERE code IN ('BP_ORDER', 'BP_ORDER_ACK')) dt
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = CONCAT('DOCUMENT:', dt.code));
