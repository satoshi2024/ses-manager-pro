-- ===========================================
-- V310: 入金消込の振込手数料と振込名義の学習（#1709 / #1712）
-- ===========================================
-- #1709: 顧客が振込手数料を引いて入金した場合に、差額を手数料として消し込めるようにする。
--   - 手数料候補とみなす差額の上限（既定1000円）をシステム設定に置く。
--   - freeeへ差額取引（adjustment_deal）を送ったとき、その取引ID（new_deal_id）を
--     反映ジョブに保存し、月次照合でEXTERNAL_ONLYに出さない。
-- #1712: 人が対応づけた振込名義を顧客ごとに覚え、次から候補にする。
--   - 正規化した振込名義（alias_key）と顧客の対応を保存する。

INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('reconciliation.fee-limit-yen', '1000', '入金消込で手数料の差の可能性として提示する差額の上限（円）');

ALTER TABLE t_integration_job
  ADD COLUMN adjustment_external_id VARCHAR(128) NULL
  COMMENT '入金消込の反映で作られた差額取引（手数料）の外部取引ID（#1709）';

CREATE TABLE t_payer_name_alias (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NOT NULL COMMENT 'テナントID',
    customer_id BIGINT NOT NULL COMMENT '顧客ID（t_customer.id）',
    alias_key VARCHAR(200) NOT NULL COMMENT '正規化した振込名義（法人格・略号・前置きを除去）',
    payer_name VARCHAR(200) NULL COMMENT '学習元の振込名義（表示・確認用）',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_payer_name_alias (tenant_id, customer_id, alias_key),
    INDEX idx_payer_name_alias_key (tenant_id, alias_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='入金消込で人が対応づけた振込名義の学習（#1712）';
