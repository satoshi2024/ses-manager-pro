-- V305（#1689）: 客先工数差異の確認記録（tenant×要員×月で1行）。
-- 本番migrationはJSON移行とENGINE・COMMENTを含むためH2変種を使う。
CREATE TABLE IF NOT EXISTS t_attendance_discrepancy_confirmation (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL,
  engineer_id BIGINT NOT NULL,
  work_month VARCHAR(7) NOT NULL,
  reason VARCHAR(500) NOT NULL,
  confirmed_by BIGINT,
  confirmed_at DATETIME(6),
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE (tenant_id, engineer_id, work_month)
);
CREATE INDEX IF NOT EXISTS idx_attendance_discrepancy_confirmation_month
  ON t_attendance_discrepancy_confirmation (tenant_id, work_month);
