-- ============================================================
-- V302: 元データごとの「今の自動仕訳」（GL-R02 #1646）
--   同じ元データ・同じ種類の自動仕訳が 2 本できないことを、アプリの行 lock に加えて DB の一意キーでも守る。
--   t_gl_entry は追記専用で、取り消した時に印を外せない（生成列＋一意キーにできない）ため、別の表に持つ。
--   自動仕訳を計上した時に 1 行入れ、その仕訳を取り消した時に消す。帳簿の数字はこの表から作らない。
--   ID とイベント名だけを持ち、名前・摘要などの個人情報は入れない。
-- ============================================================

CREATE TABLE t_gl_active_source_entry (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id        VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id  BIGINT       NOT NULL COMMENT '法人ID',
    source_type      VARCHAR(40)  NOT NULL COMMENT '元業務データ種別',
    source_key       VARCHAR(80)  NOT NULL COMMENT 'イベントに元データのIDを含むもの（PAYMENT:ID 等）はイベント名、それ以外は「元データID:イベント名」',
    entry_id         BIGINT       NOT NULL COMMENT '取り消されていない自動仕訳のID',
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    UNIQUE KEY uk_gl_active_source (tenant_id, legal_entity_id, source_type, source_key),
    UNIQUE KEY uk_gl_active_source_entry (entry_id),
    CONSTRAINT fk_gl_active_source_entry FOREIGN KEY (entry_id) REFERENCES t_gl_entry(id)
        ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='元データごとの今の自動仕訳（二重計上の防止・GL-R02 #1646）';

-- 既にある自動仕訳を写す。もし二重に計上された物があれば古い方の 1 本を登録する
-- （残りは今までどおり帳簿にあり、画面の照合と取消で直す。ここで勝手に取り消さない）。
INSERT INTO t_gl_active_source_entry (tenant_id, legal_entity_id, source_type, source_key, entry_id)
SELECT e.tenant_id, e.legal_entity_id, e.source_type,
       CASE WHEN e.source_event LIKE '%:%' THEN e.source_event ELSE CONCAT(e.source_id, ':', e.source_event) END,
       MIN(e.id)
FROM t_gl_entry e
WHERE e.source_type IN ('INVOICE', 'INVOICE_RETURN', 'INVOICE_PAYMENT', 'INVOICE_PAYMENT_TRANSFER',
                        'BP_PAYMENT', 'EXPENSE_REQUEST', 'BANK_STATEMENT_LINE', 'CARRY_FORWARD')
  AND e.source_id IS NOT NULL AND e.source_event IS NOT NULL
  AND e.entry_type <> 'REVERSAL'
  AND NOT EXISTS (SELECT 1 FROM t_gl_entry r WHERE r.reversed_target_id = e.id)
GROUP BY e.tenant_id, e.legal_entity_id, e.source_type,
         CASE WHEN e.source_event LIKE '%:%' THEN e.source_event ELSE CONCAT(e.source_id, ':', e.source_event) END;
