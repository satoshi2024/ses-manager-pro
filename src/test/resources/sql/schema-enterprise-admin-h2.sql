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

-- ------------------------------------------------------------
-- 2. 権限グループの割当の画面: 既定の group の名称・説明を業務の言葉に直す（seed の文言のままの行だけ。group_key と権限の行は
--    変えない。画面の4言語の表示名は group_key から引く）。
-- ------------------------------------------------------------
UPDATE m_permission_group
SET group_name = '個人情報の管理（管理者専用）',
    description = '個人情報の保全と本人からの請求を扱う管理者に、管理者（標準）の代わりに割り当てる'
WHERE group_key = 'privacy-admin' AND group_name = 'プライバシー管理（管理者専用）';

UPDATE m_permission_group SET group_name = '管理者（標準）', description = '管理者の全ての操作'
WHERE group_key = 'role-admin' AND group_name = '管理者既定権限';

UPDATE m_permission_group SET group_name = '営業（標準）', description = '営業の標準の操作'
WHERE group_key = 'role-sales' AND group_name = '営業既定権限';

UPDATE m_permission_group SET group_name = 'HR（標準）', description = 'HR の標準の操作'
WHERE group_key = 'role-hr' AND group_name = 'HR既定権限';

UPDATE m_permission_group SET group_name = 'マネージャー（標準）', description = 'マネージャーの標準の操作'
WHERE group_key = 'role-manager' AND group_name = 'マネージャー既定権限';

UPDATE m_permission_group SET group_name = '要員（標準）', description = '要員本人の操作'
WHERE group_key = 'role-member' AND group_name = '要員既定権限';

-- ------------------------------------------------------------
-- 3. 隔離中のファイル（検査できなかった file の一覧と再検査）の menu。管理者だけ。role-admin は '*' を持つため action の行は足さない。
-- ------------------------------------------------------------
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'file-quarantine', '隔離中のファイル', '/file-quarantine', '/api/file-quarantine', 265
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'file-quarantine');

INSERT INTO t_role_menu (role, menu_id)
SELECT '管理者', m.id
FROM m_menu m
WHERE m.menu_key = 'file-quarantine'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu r WHERE r.role = '管理者' AND r.menu_id = m.id);
