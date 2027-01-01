-- V310（#1709 / #1712）: 入金消込の手数料差額取引IDと振込名義の学習表（H2互換・冪等）
ALTER TABLE t_integration_job ADD COLUMN IF NOT EXISTS adjustment_external_id VARCHAR(128);

CREATE TABLE IF NOT EXISTS t_payer_name_alias (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NOT NULL,
    customer_id BIGINT NOT NULL,
    alias_key VARCHAR(200) NOT NULL,
    payer_name VARCHAR(200),
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_payer_name_alias UNIQUE (tenant_id, customer_id, alias_key)
);
CREATE INDEX IF NOT EXISTS idx_payer_name_alias_key ON t_payer_name_alias (tenant_id, alias_key);
