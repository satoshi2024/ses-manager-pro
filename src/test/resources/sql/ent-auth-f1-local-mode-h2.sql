-- ENT-AUTH-F1: ログインの方式 LOCAL の本番の起動時検査（実物の ProductionSecurityConfigurationValidator）が起動の前に読む最小の利用者。
-- LocalLoginModeProductionIntegrationTest だけが spring.sql.init.data-locations で、専用の in-memory H2 へ1回だけ入れる。
--   日常の管理者2名（初回の設定を一度終えた印として、使い終えた設定コードの行を持つ。認証アプリは解除された状態で、試験の中で
--   設定コードから設定し直す）
--   初回の設定の前の管理者1名（作成の時の誰も知らないパスワードのまま。日常の管理者に数えない。ENT-AUTH-F1b P3-1）
--   緊急の口座1つ（admin と別。認証アプリの登録の行を持つ。値は試験の中で本物の登録に置き換える）
-- パスワードの列は空でない仮の値（誰も知らない）。本物の hash は試験の中で設定コードと本番の encoder（BCrypt）が書く。
INSERT INTO sys_user (username, password, real_name, role, email, status, tenant_id, deleted_flag)
SELECT 'f1-local-ops-a', 'not-a-hash', '日常の管理者A', '管理者', 'f1-local-ops-a@example.invalid', 1, 'default', 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'f1-local-ops-a');
INSERT INTO sys_user (username, password, real_name, role, email, status, tenant_id, deleted_flag)
SELECT 'f1-local-ops-b', 'not-a-hash', '日常の管理者B', '管理者', 'f1-local-ops-b@example.invalid', 1, 'default', 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'f1-local-ops-b');
INSERT INTO sys_user (username, password, real_name, role, email, status, tenant_id, deleted_flag)
SELECT 'f1-local-ops-c', 'not-a-hash', '日常の管理者C', '管理者', NULL, 1, 'default', 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'f1-local-ops-c');
INSERT INTO sys_user (username, password, real_name, role, email, status, tenant_id, deleted_flag)
SELECT 'f1-local-emergency', 'not-a-hash', '緊急の口座', '管理者', NULL, 1, 'default', 0 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'f1-local-emergency');

-- 緊急の口座は管理者の既定の権限 group（role-admin）、日常の管理者2名は privacy-admin だけ（permission-group-seed-h2.sql の id 1・6）。
-- role-admin は privacy の拒否行を持つため、その所属者は privacy-admin に数えない（feature-switches.md §4.7 の「privacy-admin だけを割り当てる」）
INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_by, deleted_flag)
SELECT 'default', u.id, 1, 1, 0 FROM sys_user u
WHERE u.username IN ('f1-local-emergency')
  AND NOT EXISTS (SELECT 1 FROM t_user_permission_group g WHERE g.user_id = u.id AND g.group_id = 1);
INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_by, deleted_flag)
SELECT 'default', u.id, 6, 1, 0 FROM sys_user u
WHERE u.username IN ('f1-local-ops-a', 'f1-local-ops-b', 'f1-local-ops-c')
  AND NOT EXISTS (SELECT 1 FROM t_user_permission_group g WHERE g.user_id = u.id AND g.group_id = 6);

INSERT INTO t_user_activation (tenant_id, user_id, purpose, active_purpose, code_hash, hash_key_version, issued_by, bootstrap,
                               issued_at, expires_at, closed_at, closed_reason, deleted_flag)
SELECT 'default', u.id, 'INITIAL', NULL, CONCAT('f1-local-consumed-', LPAD(CAST(u.id AS VARCHAR), 46, '0')), 'v1', 1, 1,
       TIMESTAMP '2026-11-01 09:00:00', TIMESTAMP '2026-11-04 09:00:00', TIMESTAMP '2026-11-01 10:00:00', 'CONSUMED', 0
FROM sys_user u
WHERE u.username IN ('f1-local-ops-a', 'f1-local-ops-b')
  AND NOT EXISTS (SELECT 1 FROM t_user_activation a WHERE a.user_id = u.id AND a.closed_reason = 'CONSUMED');

INSERT INTO t_user_mfa (tenant_id, user_id, encrypted_totp_secret, secret_key_version, enabled_at)
SELECT 'default', u.id, 'v1:test-iv:test-ciphertext', 'v1', TIMESTAMP '2026-11-01 09:00:00'
FROM sys_user u
WHERE u.username = 'f1-local-emergency'
  AND NOT EXISTS (SELECT 1 FROM t_user_mfa m WHERE m.tenant_id = 'default' AND m.user_id = u.id);
