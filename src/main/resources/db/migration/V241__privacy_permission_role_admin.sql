-- #1017: 個人情報の権限（privacy.*。保存ポリシー・catalog・保全の参照と全操作）を、管理者（標準）の group（role-admin）へ開く。
-- 管理者は privacy-admin へ付け替えなくても使える。privacy-admin の group と割当は変えない。
--
-- privacy の判定では '*' を許可の根拠に数えない（AuthorizationServiceImpl）ため、V191 の拒否行を外すだけでは開かず、
-- 明示の 'privacy.*' の許可行が要る。V191 の拒否行を許可へ変え、行が無い tenant には足す（全 tenant。論理削除の行も許可で戻す）。
-- ほかの group の privacy.* の拒否行は変えない。prod の起動時検査（ProductionSecurityConfigurationValidator）は、
-- 本 migration と同じ commit で role-admin を拒否行の必須から外した（古い版のアプリはこの DB では起動しない）。
UPDATE t_permission_group_action
SET deny_flag = 0, deleted_flag = 0, updated_at = NOW()
WHERE action_key = 'privacy.*'
  AND group_id IN (SELECT id FROM m_permission_group WHERE group_key = 'role-admin');

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, g.id, 'privacy.*', 0, NOW(), NOW(), 0
FROM m_permission_group g
WHERE g.group_key = 'role-admin'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'privacy.*');
