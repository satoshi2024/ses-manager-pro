-- V212 の H2 変種（ENGINE・COMMENT・索引を除く）。
DROP TABLE IF EXISTS t_user_activation;
DROP TABLE IF EXISTS t_login_throttle;
DROP TABLE IF EXISTS t_login_known_source;
DROP TABLE IF EXISTS t_account_security_event;

CREATE TABLE t_user_activation (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  user_id BIGINT NOT NULL,
  purpose VARCHAR(20) NOT NULL,
  active_purpose VARCHAR(20),
  code_hash CHAR(64) NOT NULL,
  hash_key_version VARCHAR(64) NOT NULL,
  issued_by BIGINT NOT NULL,
  bootstrap TINYINT NOT NULL DEFAULT 0,
  issued_at TIMESTAMP NOT NULL,
  expires_at TIMESTAMP NOT NULL,
  closed_at TIMESTAMP,
  closed_reason VARCHAR(20),
  closed_by BIGINT,
  pending_totp_secret VARCHAR(1024),
  pending_key_version VARCHAR(64),
  pending_created_at TIMESTAMP,
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  deleted_flag TINYINT NOT NULL DEFAULT 0,
  CONSTRAINT uk_user_activation_active UNIQUE (tenant_id, user_id, active_purpose),
  CONSTRAINT uk_user_activation_code UNIQUE (code_hash)
);

CREATE TABLE t_login_throttle (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  kind VARCHAR(20) NOT NULL,
  account_hash CHAR(64) NOT NULL,
  source_hash CHAR(64) NOT NULL,
  window_started_at TIMESTAMP,
  attempt_count INT NOT NULL DEFAULT 0,
  blocked_until TIMESTAMP,
  touched_at TIMESTAMP NOT NULL,
  CONSTRAINT uk_login_throttle_scope UNIQUE (tenant_id, kind, account_hash, source_hash)
);

CREATE TABLE t_login_known_source (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  user_id BIGINT NOT NULL,
  source_hash CHAR(64) NOT NULL,
  last_success_at TIMESTAMP NOT NULL,
  CONSTRAINT uk_login_known_source UNIQUE (tenant_id, user_id, source_hash)
);

CREATE TABLE t_account_security_event (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  tenant_id VARCHAR(100) NOT NULL DEFAULT 'default',
  user_id BIGINT NOT NULL,
  event_type VARCHAR(40) NOT NULL,
  operator_user_id BIGINT,
  reason VARCHAR(200),
  bootstrap TINYINT NOT NULL DEFAULT 0,
  occurred_at TIMESTAMP NOT NULL
);
