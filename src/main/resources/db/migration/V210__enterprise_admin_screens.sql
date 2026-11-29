-- ============================================================
-- V210: 企業の管理者が画面だけで始めるための設定（ENT-UI-A）。
--
-- 1. 休日の設定（勤務の暦）: 日の名称の列、menu、参照の権限。
--    参照は管理者と HR、登録・変更は管理者だけ（SecurityConfig の method 別の静的制限と、AuthorizationServiceImpl が
--    work-calendar.view 以外を管理者以外へ拒む）。role-admin は '*' を持つため、HR の group だけに resource の行を足す。
-- ============================================================
ALTER TABLE m_work_calendar_day
    ADD COLUMN day_name VARCHAR(100) NULL
        COMMENT '日の名称（祝日の名称など。画面の表示だけに使い、勤怠・期限の計算には使わない）';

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
