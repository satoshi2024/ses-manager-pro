-- V224: NF01 退社済みの非表示（t_engineer.resigned_at）と紐付け解除の履歴表（H2変種）。
-- contextごとの再実行で重複しないよう IF NOT EXISTS で足す。
ALTER TABLE t_engineer ADD COLUMN IF NOT EXISTS resigned_at DATE;
CREATE INDEX IF NOT EXISTS idx_engineer_tenant_resigned ON t_engineer (tenant_id, resigned_at);
CREATE TABLE IF NOT EXISTS t_engineer_account_link_history (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    engineer_id      BIGINT NOT NULL,
    sys_user_id      BIGINT NOT NULL,
    linked_by        BIGINT,
    linked_at        DATETIME,
    unlinked_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    original_link_id BIGINT
);
CREATE INDEX IF NOT EXISTS idx_engineer_account_link_history_tenant_engineer
    ON t_engineer_account_link_history (tenant_id, engineer_id, unlinked_at);
CREATE INDEX IF NOT EXISTS idx_engineer_account_link_history_tenant_user
    ON t_engineer_account_link_history (tenant_id, sys_user_id, unlinked_at);
