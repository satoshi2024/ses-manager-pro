-- V314（#1714）: 外部勤怠同期の実行・人ごと結果・リース（H2変種）。
CREATE TABLE IF NOT EXISTS t_attendance_sync_run (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL,
  legal_entity_id BIGINT,
  work_month VARCHAR(7) NOT NULL,
  direction VARCHAR(10) NOT NULL,
  provider VARCHAR(30),
  status VARCHAR(20) NOT NULL,
  correlation_id VARCHAR(64),
  lease_token VARCHAR(64),
  requested_by BIGINT,
  total_count INT NOT NULL DEFAULT 0,
  success_count INT NOT NULL DEFAULT 0,
  failed_count INT NOT NULL DEFAULT 0,
  started_at DATETIME,
  finished_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_attendance_sync_run_month
  ON t_attendance_sync_run (tenant_id, work_month, direction, status);
CREATE TABLE IF NOT EXISTS t_attendance_sync_person (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL,
  run_id BIGINT,
  legal_entity_id BIGINT,
  engineer_id BIGINT NOT NULL,
  work_month VARCHAR(7) NOT NULL,
  direction VARCHAR(10) NOT NULL,
  status VARCHAR(20) NOT NULL,
  outcome VARCHAR(20),
  payload_hash VARCHAR(100),
  payload_snapshot TEXT,
  attempt_count INT NOT NULL DEFAULT 0,
  error_message VARCHAR(500),
  pulled_count INT NOT NULL DEFAULT 0,
  matched_count INT NOT NULL DEFAULT 0,
  diff_count INT NOT NULL DEFAULT 0,
  unmatched_count INT NOT NULL DEFAULT 0,
  rejected_count INT NOT NULL DEFAULT 0,
  differences_snapshot TEXT,
  attempted_at DATETIME,
  sent_at DATETIME,
  finished_at DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0,
  UNIQUE (tenant_id, engineer_id, work_month, direction)
);
CREATE INDEX IF NOT EXISTS idx_attendance_sync_person_run
  ON t_attendance_sync_person (run_id, status);
CREATE TABLE IF NOT EXISTS t_attendance_sync_lease (
  tenant_id VARCHAR(100) NOT NULL,
  legal_entity_key BIGINT NOT NULL,
  work_month VARCHAR(7) NOT NULL,
  direction VARCHAR(10) NOT NULL,
  run_id BIGINT,
  lease_token VARCHAR(64) NOT NULL,
  expires_at DATETIME NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (tenant_id, legal_entity_key, work_month, direction)
);

-- V315（#1715）: 裏ジョブの再開予定と制限待機回数
ALTER TABLE t_attendance_sync_run ADD COLUMN IF NOT EXISTS next_attempt_at DATETIME;
ALTER TABLE t_attendance_sync_run ADD COLUMN IF NOT EXISTS rate_limit_pause_count INT NOT NULL DEFAULT 0;
-- V316（#1711）: 制限待機の合計上限の起算点
ALTER TABLE t_attendance_sync_run ADD COLUMN IF NOT EXISTS send_wait_started_at DATETIME;
ALTER TABLE t_attendance_sync_run ADD COLUMN IF NOT EXISTS scope_snapshot TEXT;
