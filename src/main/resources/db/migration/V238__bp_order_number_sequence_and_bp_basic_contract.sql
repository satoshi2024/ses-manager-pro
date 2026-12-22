-- ============================================================
-- V238: BP注文書の注文番号を発行法人×年連番化し、BP会社に基本契約を持たせる（#858 項目6・7）
-- ============================================================
-- 項目6: 従来は PO-{年}-{t_bp_order.id} の全体id採番だった。発行法人
-- （t_bp_order.legal_entity_id。NULLは旧来の法人未設定で 0 として扱う）×
-- 注文日の年ごとに連番にする。採番は t_bp_order_number_sequence の行を
-- 同一transactionで増分して行ロックで直列化し、既存の
-- uk_bp_order_legal_entity_no_version が一意制約として二重採番を止める。
-- 既存の注文書番号は変更しない。連番の初期値は既存番号の最大末尾から
-- 継続させる（backfill）。これにより、移行前からある PO-2026-0003 の
-- 法人では次が PO-2026-0004 になり、既存番号と衝突しない。既存が無い
-- 法人×年は PO-{年}-0001 から始まる。実行時も採番前に既存最大へ
-- ensureRow で追随させるため、backfill後に旧方式の行が入っても衝突しない。
-- 項目7: BP会社に基本契約名・締結日を持たせ、BP注文書の発行時点snapshotへ
-- 「○年○月○日付 ○○に基づく」行として固定する（顧客側 V233 と同じ列形）。
-- ============================================================

CREATE TABLE t_bp_order_number_sequence (
    tenant_id       VARCHAR(64) NOT NULL COMMENT 'テナントID（t_bp_order.tenant_id）',
    legal_entity_id BIGINT NOT NULL COMMENT '発行法人ID（t_bp_order.legal_entity_id。NULL法人は0）',
    order_year      INT NOT NULL COMMENT '注文日の年',
    last_number     BIGINT NOT NULL DEFAULT 0 COMMENT '最後に採番した連番',
    created_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '作成日時',
    updated_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新日時',
    PRIMARY KEY (tenant_id, legal_entity_id, order_year)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='BP注文書番号の発行法人×年連番採番（#858 項目6）';

-- backfill: 既存注文書番号（論理削除済みも含む。番号の再利用を避ける）の
-- 法人×年ごとの最大末尾を初期値にする。形が PO-{4桁年}-{数字} でない
-- 番号は採番が振る形と一致しないため数えない。
INSERT INTO t_bp_order_number_sequence (tenant_id, legal_entity_id, order_year, last_number)
SELECT tenant_id,
       COALESCE(legal_entity_id, 0),
       CAST(SUBSTRING(order_no, 4, 4) AS UNSIGNED),
       MAX(CAST(SUBSTRING(order_no, 9) AS UNSIGNED))
FROM t_bp_order
WHERE order_no REGEXP '^PO-[0-9]{4}-[0-9]+$'
GROUP BY tenant_id, COALESCE(legal_entity_id, 0), CAST(SUBSTRING(order_no, 4, 4) AS UNSIGNED);

ALTER TABLE m_bp_company
    ADD COLUMN basic_contract_name VARCHAR(200) NULL COMMENT '基本契約の名称（BP注文書の基本契約行用）',
    ADD COLUMN basic_contract_date DATE NULL COMMENT '基本契約の締結日';
