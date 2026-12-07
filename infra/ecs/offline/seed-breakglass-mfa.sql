-- SIMULATION-ONLY seed for offline ECS-like prod boot (break-glass MFA).
-- Role copied from admin row to avoid client charset truncation of ENUM literals.
INSERT INTO sys_user (username, password, real_name, role, email, status)
SELECT 'breakglass2', 'sim-only-password-not-prod', 'breakglass2', u.role, 'breakglass2@sim.invalid', 1
FROM sys_user u
WHERE u.username = 'admin' AND IFNULL(u.deleted_flag, 0) = 0
  AND NOT EXISTS (SELECT 1 FROM sys_user x WHERE x.username = 'breakglass2' AND IFNULL(x.deleted_flag, 0) = 0);

INSERT INTO t_user_mfa (tenant_id, user_id, encrypted_totp_secret, secret_key_version, enabled_at)
SELECT 'default', u.id, 'v1:sim-iv:sim-ciphertext-not-prod', 'v1', CURRENT_TIMESTAMP
FROM sys_user u
WHERE u.username = 'breakglass2' AND IFNULL(u.deleted_flag, 0) = 0
  AND NOT EXISTS (SELECT 1 FROM t_user_mfa m WHERE m.tenant_id = 'default' AND m.user_id = u.id);

-- ENT-AUTH-F1: OIDC でログインできる日常の管理者2名（緊急の口座 breakglass2 と admin は数えない）と、設定の issuer の provider。
INSERT INTO m_identity_provider (tenant_id, provider_type, issuer_uri, client_id, enabled, deleted_flag)
SELECT 'default', 'OIDC', 'https://idp.sim.invalid/tenant/v2.0', 'sim-client-not-real', 1, 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM m_identity_provider p WHERE p.issuer_uri = 'https://idp.sim.invalid/tenant/v2.0');

INSERT INTO sys_user (username, password, real_name, role, email, status)
SELECT d.name, 'sim-only-password-not-prod', d.name, u.role, CONCAT(d.name, '@sim.invalid'), 1
FROM sys_user u
JOIN (SELECT 'sim-daily-1' AS name UNION ALL SELECT 'sim-daily-2') d
WHERE u.username = 'admin' AND IFNULL(u.deleted_flag, 0) = 0
  AND NOT EXISTS (SELECT 1 FROM sys_user x WHERE x.username = d.name AND IFNULL(x.deleted_flag, 0) = 0);

INSERT INTO t_user_external_identity (tenant_id, user_id, provider_id, subject, review_status, reviewed_at, reviewed_by, deleted_flag)
SELECT 'default', u.id, p.id, CONCAT('sim-subject-', u.username), 'APPROVED', CURRENT_TIMESTAMP, u.id, 0
FROM sys_user u, m_identity_provider p
WHERE u.username IN ('sim-daily-1', 'sim-daily-2') AND IFNULL(u.deleted_flag, 0) = 0
  AND p.issuer_uri = 'https://idp.sim.invalid/tenant/v2.0'
  AND NOT EXISTS (SELECT 1 FROM t_user_external_identity x WHERE x.user_id = u.id AND x.provider_id = p.id);
