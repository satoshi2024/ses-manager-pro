-- V319（#1630）・V320（#1757）の H2 変種: 支払口座の登録者、要員の「社内」、営業・HR・マネージャー本人の休暇・経費申請メニュー。
ALTER TABLE t_bp_bank_account ADD COLUMN IF NOT EXISTS registered_by BIGINT;
ALTER TABLE t_engineer ALTER COLUMN status SET DATA TYPE ENUM('稼動中','退場予定','Bench','提案中','社内');
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'myLeave', '休暇申請', '/my/leave', '/api/my/leave', 60
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'myLeave');

INSERT INTO t_role_menu (role, menu_id)
SELECT '要員', m.id FROM m_menu m WHERE m.menu_key = 'myLeave'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu x WHERE x.role = '要員' AND x.menu_id = m.id);

INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM (SELECT '営業' AS role UNION ALL SELECT 'HR' UNION ALL SELECT 'マネージャー') r
CROSS JOIN m_menu m
WHERE m.menu_key IN ('myLeave', 'myExpenses')
  AND NOT EXISTS (SELECT 1 FROM t_role_menu x WHERE x.role = r.role AND x.menu_id = m.id);
