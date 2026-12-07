-- ENT-AUTH-F1: ログインの方式 OIDC の本番の起動時検査（実物の ProductionSecurityConfigurationValidator）が起動の前に読む最小の状態。
-- OidcLoginModeProductionIntegrationTest だけが spring.sql.init.data-locations で、専用の in-memory H2 へ1回だけ入れる。
--   設定の tenant・issuer の有効な OIDC provider
--   OIDC でログインできる日常の管理者2名（APPROVED の外部 ID の連携。パスワードは誰も知らない値）
--   緊急の口座1つ（admin と別。認証アプリの登録の行を持つ）
INSERT INTO m_identity_provider (tenant_id, provider_type, issuer_uri, client_id, enabled, deleted_flag)
SELECT 'default', 'OIDC', 'https://idp.invalid/ent-auth-f1-oidc', 'ent-auth-f1-oidc-client', 1, 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM m_identity_provider WHERE issuer_uri = 'https://idp.invalid/ent-auth-f1-oidc');

INSERT INTO sys_user (username, password, real_name, role, email, status, tenant_id, deleted_flag)
SELECT 'f1-oidc-ops-a', 'not-a-hash', '日常の管理者A', '管理者', NULL, 1, 'default', 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'f1-oidc-ops-a');
INSERT INTO sys_user (username, password, real_name, role, email, status, tenant_id, deleted_flag)
SELECT 'f1-oidc-ops-b', 'not-a-hash', '日常の管理者B', '管理者', NULL, 1, 'default', 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'f1-oidc-ops-b');
INSERT INTO sys_user (username, password, real_name, role, email, status, tenant_id, deleted_flag)
SELECT 'f1-oidc-emergency', 'not-a-hash', '緊急の口座', '管理者', NULL, 1, 'default', 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'f1-oidc-emergency');

INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_by, deleted_flag)
SELECT 'default', u.id, 1, 1, 0 FROM sys_user u
WHERE u.username IN ('f1-oidc-emergency')
  AND NOT EXISTS (SELECT 1 FROM t_user_permission_group g WHERE g.user_id = u.id AND g.group_id = 1);
INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_by, deleted_flag)
SELECT 'default', u.id, 6, 1, 0 FROM sys_user u
WHERE u.username IN ('f1-oidc-ops-a', 'f1-oidc-ops-b')
  AND NOT EXISTS (SELECT 1 FROM t_user_permission_group g WHERE g.user_id = u.id AND g.group_id = 6);

INSERT INTO t_user_external_identity (tenant_id, user_id, provider_id, subject, review_status, reviewed_at, reviewed_by, deleted_flag)
SELECT 'default', u.id, p.id, CONCAT('f1-oidc-subject-', u.username), 'APPROVED', TIMESTAMP '2026-11-01 09:00:00', 1, 0
FROM sys_user u, m_identity_provider p
WHERE u.username IN ('f1-oidc-ops-a', 'f1-oidc-ops-b') AND p.issuer_uri = 'https://idp.invalid/ent-auth-f1-oidc'
  AND NOT EXISTS (SELECT 1 FROM t_user_external_identity x WHERE x.user_id = u.id AND x.provider_id = p.id);

INSERT INTO t_user_mfa (tenant_id, user_id, encrypted_totp_secret, secret_key_version, enabled_at)
SELECT 'default', u.id, 'v1:test-iv:test-ciphertext', 'v1', TIMESTAMP '2026-11-01 09:00:00'
FROM sys_user u
WHERE u.username = 'f1-oidc-emergency'
  AND NOT EXISTS (SELECT 1 FROM t_user_mfa m WHERE m.tenant_id = 'default' AND m.user_id = u.id);
