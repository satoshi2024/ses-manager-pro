-- テスト用(冪等): V231__bp_order.sql 相当を共有インメモリH2へ適用する。
-- 複数コンテキストで再実行されても失敗しないよう IF NOT EXISTS / NOT EXISTS を用いる（#827）。

CREATE TABLE IF NOT EXISTS t_bp_order (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id             VARCHAR(64) NOT NULL DEFAULT 'default',
  legal_entity_id       BIGINT,
  contract_id           BIGINT NOT NULL,
  bp_company_id         BIGINT NOT NULL,
  order_no              VARCHAR(32),
  version_no            INT NOT NULL,
  order_date            DATE NOT NULL,
  status                VARCHAR(16) NOT NULL DEFAULT 'ISSUED',
  content_snapshot_json TEXT NOT NULL,
  undecided_items_json  TEXT,
  document_id           BIGINT,
  ack_document_id       BIGINT,
  delivered_at          DATETIME,
  delivery_method       VARCHAR(16) NOT NULL DEFAULT 'PORTAL',
  acknowledged_at       DATETIME,
  acknowledged_by       BIGINT,
  ack_method            VARCHAR(16),
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  version               INT NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_bp_order_contract_version
  ON t_bp_order(contract_id, version_no);
CREATE UNIQUE INDEX IF NOT EXISTS uk_bp_order_legal_entity_no_version
  ON t_bp_order(legal_entity_id, order_no, version_no);
CREATE INDEX IF NOT EXISTS idx_bp_order_bp_status
  ON t_bp_order(bp_company_id, status);

INSERT INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported)
SELECT 'BP_ORDER', '注文書(BP向け)', 'OUTGOING', 10, 'TRANSACTION_DATE', 1
WHERE NOT EXISTS (SELECT 1 FROM m_document_type WHERE code = 'BP_ORDER');

INSERT INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported)
SELECT 'BP_ORDER_ACK', '注文請書(BP受領)', 'INCOMING', 10, 'TRANSACTION_DATE', 1
WHERE NOT EXISTS (SELECT 1 FROM m_document_type WHERE code = 'BP_ORDER_ACK');

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, CONCAT('DOCUMENT:', dt.code), 'FILE_OBJECT', 't_document_version.storage_key', 'document-file',
       'ATTRIBUTABLE', 'pii-inventory.md#DB-017'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (SELECT code FROM m_document_type WHERE code IN ('BP_ORDER', 'BP_ORDER_ACK')) dt
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = CONCAT('DOCUMENT:', dt.code));

-- V238（#858 項目6・7）: BP注文書番号の発行法人×年連番とBP会社の基本契約列。
-- 複数コンテキストで再実行されても失敗しないよう IF NOT EXISTS を用いる。
CREATE TABLE IF NOT EXISTS t_bp_order_number_sequence (
  tenant_id       VARCHAR(64) NOT NULL,
  legal_entity_id BIGINT NOT NULL,
  order_year      INT NOT NULL,
  last_number     BIGINT NOT NULL DEFAULT 0,
  created_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (tenant_id, legal_entity_id, order_year)
);
ALTER TABLE m_bp_company ADD COLUMN IF NOT EXISTS basic_contract_name VARCHAR(200);
ALTER TABLE m_bp_company ADD COLUMN IF NOT EXISTS basic_contract_date DATE;
