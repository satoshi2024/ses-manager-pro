-- ============================================================
-- V317: 営業・HRの標準の権限の境界（#1770・#1776）
--
-- 営業: 要員の削除とメールテンプレートの登録・変更・削除をできなくする。集計の数字は本人の担当分だけにする。
-- HR  : 顧客・案件・提案・契約は参照だけにする（給与・月次締め・派遣の労務管理は変えない）。
--
-- 変えるのは標準の group（role-sales / role-hr）だけ。ほかの group の許可・拒否の結果は変えない。
-- ============================================================

-- ------------------------------------------------------------
-- 1. これまで親の action に含まれていた操作を別の action に分けた（ActionPermissionResolver）。
--    親の action を明示している group へ同じ許可・拒否を写し、分ける前と同じ結果にする。
--    '*' と 'contract.*' 等の wildcard は新しい action にもそのまま効くので写さない。
-- ------------------------------------------------------------
INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, created_at, updated_at, deleted_flag)
SELECT a.tenant_id, a.group_id, m.new_key, a.deny_flag, NOW(), NOW(), 0
FROM t_permission_group_action a
JOIN (
  SELECT 'engineer.delete' AS old_key, 'engineer.detail.delete' AS new_key UNION ALL
  SELECT 'customer.create', 'customer.workplace.create' UNION ALL
  SELECT 'customer.update', 'customer.workplace.update' UNION ALL
  SELECT 'customer.delete', 'customer.workplace.delete' UNION ALL
  SELECT 'contract.create', 'contract.labor.create' UNION ALL
  SELECT 'contract.update', 'contract.labor.update' UNION ALL
  SELECT 'contract.delete', 'contract.labor.delete'
) m ON m.old_key = a.action_key
WHERE a.deleted_flag = 0
  AND NOT EXISTS (SELECT 1 FROM (SELECT tenant_id, group_id, action_key FROM t_permission_group_action) x
                  WHERE x.tenant_id = a.tenant_id AND x.group_id = a.group_id AND x.action_key = m.new_key);

-- ------------------------------------------------------------
-- 2. 標準の group への拒否指定。同じ key の許可の行があれば拒否に変える。
-- ------------------------------------------------------------
INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, g.id, d.action_key, 1, NOW(), NOW(), 0
FROM m_permission_group g
JOIN (
  SELECT 'role-sales' AS group_key, 'engineer.delete' AS action_key UNION ALL
  SELECT 'role-sales', 'email.create' UNION ALL
  SELECT 'role-sales', 'email.update' UNION ALL
  SELECT 'role-sales', 'email.delete' UNION ALL
  SELECT 'role-hr', 'customer.create' UNION ALL
  SELECT 'role-hr', 'customer.update' UNION ALL
  SELECT 'role-hr', 'customer.delete' UNION ALL
  SELECT 'role-hr', 'project.create' UNION ALL
  SELECT 'role-hr', 'project.update' UNION ALL
  SELECT 'role-hr', 'project.delete' UNION ALL
  SELECT 'role-hr', 'proposal.create' UNION ALL
  SELECT 'role-hr', 'proposal.update' UNION ALL
  SELECT 'role-hr', 'proposal.delete' UNION ALL
  SELECT 'role-hr', 'contract.create' UNION ALL
  SELECT 'role-hr', 'contract.update' UNION ALL
  SELECT 'role-hr', 'contract.delete'
) d ON d.group_key = g.group_key
ON DUPLICATE KEY UPDATE deny_flag = 1, deleted_flag = 0, updated_at = NOW();

-- ------------------------------------------------------------
-- 3. 営業の集計の数字の範囲。システム設定で false に戻せる。一覧の範囲（scope.sales-own-data-only）は変えない。
-- ------------------------------------------------------------
INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('scope.sales-own-figures-only', 'true', '営業ロールの集計の数字（ダッシュボード・営業成績・月次売上Excel等）を本人の担当分だけにする(true/false)');
