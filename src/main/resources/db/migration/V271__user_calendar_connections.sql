-- V271 (#1256 MR-03): 購読URL・利用者ごとのカレンダー接続・同期job
CREATE TABLE t_user_calendar_subscription (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  token_hash VARCHAR(128) NULL COMMENT 'SHA-256 hex。平文は保存しない',
  enabled_flag TINYINT NOT NULL DEFAULT 0,
  include_customer_name_flag TINYINT NOT NULL DEFAULT 0,
  include_engineer_name_flag TINYINT NOT NULL DEFAULT 0,
  include_meeting_url_flag TINYINT NOT NULL DEFAULT 0,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_calendar_subscription_user (tenant_id, user_id),
  KEY idx_calendar_subscription_hash (token_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE t_user_calendar_connection (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  provider VARCHAR(20) NOT NULL COMMENT 'GOOGLE/MICROSOFT',
  encrypted_tokens TEXT NULL COMMENT 'AES-256-GCM暗号文（access/refresh token JSON）',
  granted_scopes VARCHAR(1000) NULL,
  external_calendar_id VARCHAR(500) NULL,
  status VARCHAR(30) NOT NULL DEFAULT 'DISCONNECTED' COMMENT 'CONNECTED/RECONNECT_REQUIRED/DISCONNECTED/ERROR',
  expires_at DATETIME NULL,
  last_error_kind VARCHAR(60) NULL,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_calendar_connection_user_provider (tenant_id, user_id, provider)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE t_calendar_sync_job (
  id BIGINT NOT NULL AUTO_INCREMENT,
  tenant_id VARCHAR(64) NOT NULL,
  schedule_id BIGINT NOT NULL,
  connection_id BIGINT NOT NULL,
  action VARCHAR(20) NOT NULL COMMENT 'UPSERT/CANCEL',
  calendar_sequence INT NOT NULL DEFAULT 0,
  external_event_id VARCHAR(500) NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/SUCCEEDED/FAILED/DEAD',
  attempt_count INT NOT NULL DEFAULT 0,
  next_attempt_at DATETIME NULL,
  last_error_kind VARCHAR(60) NULL,
  version INT NOT NULL DEFAULT 0,
  created_at DATETIME NULL,
  updated_at DATETIME NULL,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_calendar_sync_job (schedule_id, connection_id),
  KEY idx_calendar_sync_due (status, next_attempt_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, 'DB_COLUMN', d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'USER_CALENDAR_SUBSCRIPTION' AS data_element_id, 't_user_calendar_subscription' AS storage_ref, 'pii-inventory.md#DB-180' AS inventory_ref
  UNION ALL SELECT 'USER_CALENDAR_CONNECTION', 't_user_calendar_connection', 'pii-inventory.md#DB-181'
  UNION ALL SELECT 'CALENDAR_SYNC_JOB', 't_calendar_sync_job', 'pii-inventory.md#DB-182'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);
