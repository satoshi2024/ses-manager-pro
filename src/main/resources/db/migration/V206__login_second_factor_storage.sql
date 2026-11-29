-- ============================================================
-- V206: 認証アプリ（TOTP）の登録し直し・回復コードの hash の鍵の版・第二要素の前の session（ENT-AUTH-D）
-- V204・V205 は機能の開放の別の変更が使う。trigger・routine は作らない。既にある行は変えない。
-- ============================================================

-- 登録し直しは pending に置き、確認（新しい認証アプリの6桁）が成功した時だけ本番の列へ切り替える。
-- 登録の途中で今の TOTP が使えなくなる空白を作らない。pending は 30 分で無効（判定はアプリ）。
ALTER TABLE t_user_mfa
  ADD COLUMN pending_totp_secret VARCHAR(1024) NULL COMMENT '登録の途中のTOTP secret（version付き暗号化。確認が済むまで認証には使わない）',
  ADD COLUMN pending_key_version VARCHAR(64) NULL COMMENT '登録の途中のsecretの暗号鍵version',
  ADD COLUMN pending_created_at DATETIME NULL COMMENT '登録の途中のsecretを作った日時（30分で無効）';

-- 今の登録の由来と、その日時。回復コードで入った session から登録し直した登録は、24 時間は権限の高い操作の確認に使えない
-- （パスワードと回復コード1つを知る者が、登録し直して入り直すだけで制限を外せないようにする）。判定はアプリ。
-- ADMIN_RESET は管理者が登録を解除した印で、次の登録までは secret が無い。NULL は由来を記録する前の登録。
ALTER TABLE t_user_mfa
  ADD COLUMN enrollment_origin VARCHAR(20) NULL COMMENT '登録の由来（INITIAL/TOTP/RECOVERY_CODE/ADMIN_RESET）',
  ADD COLUMN enrollment_origin_at DATETIME NULL COMMENT '登録の由来を記録した日時';

-- 回復コードの hash に使う鍵（MFA の鍵から導出）の version。NULL は旧い形式（鍵なしの SHA-256）。
ALTER TABLE t_mfa_recovery_code
  ADD COLUMN hash_key_version VARCHAR(64) NULL COMMENT 'hashの鍵のversion（旧い形式はNULL）';

-- 第一要素（パスワード）だけが済んだ session。同時 session の上限に数えず、expires_at（10分）で切れる。
-- 既にある session は両要素が済んでいる（0）。
ALTER TABLE t_user_session
  ADD COLUMN second_factor_pending TINYINT NOT NULL DEFAULT 0 COMMENT '1:第二要素が未完了 0:完了（または不要）';
