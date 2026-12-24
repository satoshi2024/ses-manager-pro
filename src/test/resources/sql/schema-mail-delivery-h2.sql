-- テスト用(冪等): V26・V38・V263 の t_mail_delivery 相当を共有インメモリH2へ適用する（#1266・#1285）。
-- 列は engineer-schema-h2.sql の表の定義と同じにする。
CREATE TABLE IF NOT EXISTS t_mail_delivery (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  recipient VARCHAR(320) NOT NULL,
  subject VARCHAR(500) NOT NULL,
  body TEXT NOT NULL,
  status VARCHAR(20) NOT NULL,
  attempt_count INT NOT NULL DEFAULT 0,
  error_message VARCHAR(1000),
  invoice_id BIGINT,
  purpose VARCHAR(30),
  contact_id BIGINT,
  opportunity_id BIGINT,
  queued_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  sent_at DATETIME,
  failed_at DATETIME,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP
);
