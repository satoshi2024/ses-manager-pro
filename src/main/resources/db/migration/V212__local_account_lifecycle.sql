-- ============================================================
-- V207: local の口座の発行・再設定（設定コード）・ログインの節流・知っている送信元・口座の安全の記録（ENT-AUTH-E）
-- trigger・routine は作らない。既にある行は変えない。
-- ============================================================

-- 設定コード（一度だけ使う。初期設定・パスワードの再設定・認証アプリの再設定）。コードは HMAC だけを持つ。
-- active_purpose は有効な間だけ purpose と同じ値で、使用・取消し・期限切れで NULL にする（利用者と目的ごとに有効なのは1つ）。
CREATE TABLE t_user_activation (
  id                  BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
  tenant_id           VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT '論理tenant識別子',
  user_id             BIGINT NOT NULL COMMENT 'sys_user.id',
  purpose             VARCHAR(20) NOT NULL COMMENT 'INITIAL/PASSWORD_RESET/MFA_RESET',
  active_purpose      VARCHAR(20) NULL COMMENT '有効な間だけpurpose（終わったらNULL）',
  code_hash           CHAR(64) NOT NULL COMMENT '設定コードのHMAC',
  hash_key_version    VARCHAR(64) NOT NULL COMMENT 'HMACの鍵のversion',
  issued_by           BIGINT NOT NULL COMMENT '発行した管理者のsys_user.id',
  bootstrap           TINYINT NOT NULL DEFAULT 0 COMMENT '1:本番初回のbootstrapの間の発行（使用を冷却に数えない）',
  issued_at           DATETIME NOT NULL COMMENT '発行日時',
  expires_at          DATETIME NOT NULL COMMENT '期限',
  closed_at           DATETIME NULL COMMENT '使用・取消し・期限切れの日時',
  closed_reason       VARCHAR(20) NULL COMMENT 'CONSUMED/REVOKED/REISSUED/EXPIRED',
  closed_by           BIGINT NULL COMMENT '取り消した管理者のsys_user.id',
  pending_totp_secret VARCHAR(1024) NULL COMMENT '設定の途中のTOTP secret（暗号化。完了まで認証に使わない）',
  pending_key_version VARCHAR(64) NULL COMMENT '設定の途中のsecretの暗号鍵version',
  pending_created_at  DATETIME NULL COMMENT '設定の途中のsecretを作った日時',
  created_at          DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at          DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag        TINYINT NOT NULL DEFAULT 0 COMMENT '論理削除フラグ',
  CONSTRAINT uk_user_activation_active UNIQUE (tenant_id, user_id, active_purpose),
  CONSTRAINT uk_user_activation_code UNIQUE (code_hash),
  CONSTRAINT fk_user_activation_user FOREIGN KEY (user_id) REFERENCES sys_user(id),
  INDEX idx_user_activation_expiry (active_purpose, expires_at),
  INDEX idx_user_activation_closed (closed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='口座の設定コード';

-- ログイン等の節流（送信元と、送信元×口座）。値は全て鍵付きの hash で、利用者名・IP を持たない。古い行は定期に消す。
CREATE TABLE t_login_throttle (
  id                BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
  tenant_id         VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT '論理tenant識別子',
  kind              VARCHAR(20) NOT NULL COMMENT 'LOGIN/ACTIVATION/REAUTH',
  account_hash      CHAR(64) NOT NULL COMMENT '口座の鍵付きhash（送信元だけの行は固定値）',
  source_hash       CHAR(64) NOT NULL COMMENT '送信元の鍵付きhash',
  window_started_at DATETIME NULL COMMENT '窓の開始',
  attempt_count     INT NOT NULL DEFAULT 0 COMMENT '窓の中の試行（先払い。成功で戻す）',
  blocked_until     DATETIME NULL COMMENT '受け付けない期限',
  touched_at        DATETIME NOT NULL COMMENT '最後に数えた日時（掃除の基準）',
  CONSTRAINT uk_login_throttle_scope UNIQUE (tenant_id, kind, account_hash, source_hash),
  INDEX idx_login_throttle_account (tenant_id, account_hash),
  INDEX idx_login_throttle_touched (touched_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ログイン等の節流';

-- 本人がログインに成功した送信元（鍵付きの hash）。他の送信元からの誤りによる停止に、本人を巻き込まないために使う。
CREATE TABLE t_login_known_source (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT '論理tenant識別子',
  user_id         BIGINT NOT NULL COMMENT 'sys_user.id',
  source_hash     CHAR(64) NOT NULL COMMENT '送信元の鍵付きhash',
  last_success_at DATETIME NOT NULL COMMENT '最後にログインに成功した日時',
  CONSTRAINT uk_login_known_source UNIQUE (tenant_id, user_id, source_hash),
  INDEX idx_login_known_source_at (last_success_at),
  CONSTRAINT fk_login_known_source_user FOREIGN KEY (user_id) REFERENCES sys_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='本人がログインに成功した送信元';

-- 口座の資格情報・権限・停止を管理者が変えた記録（誰が・いつ・何を・なぜ）。二人の確認の2人目の冷却（24時間）の判定に使う。
CREATE TABLE t_account_security_event (
  id               BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
  tenant_id        VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT '論理tenant識別子',
  user_id          BIGINT NOT NULL COMMENT '変えられた利用者のsys_user.id',
  event_type       VARCHAR(40) NOT NULL COMMENT '出来事の種類',
  operator_user_id BIGINT NULL COMMENT '操作した管理者のsys_user.id',
  reason           VARCHAR(200) NULL COMMENT '理由',
  bootstrap        TINYINT NOT NULL DEFAULT 0 COMMENT '1:本番初回のbootstrapの間の操作（冷却の対象外）',
  occurred_at      DATETIME NOT NULL COMMENT '日時',
  INDEX idx_account_security_event (tenant_id, user_id, occurred_at),
  INDEX idx_account_security_event_at (occurred_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='口座の安全の記録';

-- 第二要素の確認の長い窓（24時間で20回の誤りで止める。短い窓だけでは、止まらない速さの推測を止められない）。
ALTER TABLE t_mfa_attempt_guard
  ADD COLUMN long_window_started_at DATETIME NULL COMMENT '長い窓の開始',
  ADD COLUMN long_failed_count INT NOT NULL DEFAULT 0 COMMENT '長い窓の中の失敗回数';

-- 両方の要素を済ませた browser の cookie（DB には置かない）の版。進めると、それまでの cookie は全て効かなくなる。
ALTER TABLE t_user_mfa
  ADD COLUMN device_generation INT NOT NULL DEFAULT 0 COMMENT '端末のcookieの版';
