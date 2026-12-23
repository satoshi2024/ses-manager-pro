-- V242（#1020）相当の H2 seed。「派遣管理」メニュー（管理者とHRだけ）と
-- HR への dispatch-management.* の付与。表は schema-dispatch-compliance-h2.sql が作るため、
-- ここでは menu・role・権限の行だけを作る。共有 H2 への再実行に耐えるよう存在確認付きで書く。
-- ActionPermissionMatrixTest 等の group fixture は permission-group-seed-h2.sql が同じ内容を作る。

INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'dispatch-management', '派遣管理', '/dispatch-management', '/api/dispatch-management', 266
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'dispatch-management');

INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM m_menu m
CROSS JOIN (SELECT '管理者' AS role UNION ALL SELECT 'HR') r
WHERE m.menu_key = 'dispatch-management'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu x WHERE x.role = r.role AND x.menu_id = m.id);

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, 'dispatch-management.*', 0, 0
FROM m_permission_group g
WHERE g.group_key = 'role-hr'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id
                    AND x.action_key = 'dispatch-management.*');

-- V250（#1028）: 関係派遣先の印。m_customer は共有H2の基盤schemaが作るためここで列を足す。
ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS related_dispatch_client_flag TINYINT NOT NULL DEFAULT 0;

-- V251（#1026）: 労使協定書の catalog の分類（V196 の seed より後に実行する）
UPDATE m_pii_data_element
   SET subject_attribution = 'NOT_ATTRIBUTABLE'
 WHERE data_element_id = 'DOCUMENT:LABOR_AGREEMENT'
   AND subject_attribution = 'ATTRIBUTABLE';
