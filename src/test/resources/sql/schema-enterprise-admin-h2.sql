-- V210（企業の管理者の画面）相当の H2 seed。
-- 列の追加（m_work_calendar_day.day_name）は schema-attendance-h2.sql と engineer-schema-h2.sql の表の定義に含めるため、ここでは
-- menu・role・権限の行だけを作る。schema-locations の最後に置き、共有 H2 への再実行に耐えるよう全て存在確認付きで書く。
-- ActionPermissionMatrixTest 等の group fixture は permission-group-seed-h2.sql が同じ内容を明示 id で作る。

INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'work-calendar', '休日の設定', '/work-calendar', '/api/work-calendars', 264
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'work-calendar');

INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM m_menu m
CROSS JOIN (SELECT '管理者' AS role UNION ALL SELECT 'HR') r
WHERE m.menu_key = 'work-calendar'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu x WHERE x.role = r.role AND x.menu_id = m.id);

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, 'work-calendar.*', 0, 0
FROM m_permission_group g
WHERE g.group_key = 'role-hr'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'work-calendar.*');
