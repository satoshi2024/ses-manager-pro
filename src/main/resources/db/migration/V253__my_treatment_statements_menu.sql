-- ===================================================================
-- V253: 本人に交付された明示書の画面（#1091）
-- 雇入れ時・派遣時の待遇明示書と就業条件明示書を本人が開ける入口。
-- API は既存の /api/my/treatment-statements。
-- ===================================================================

INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'myTreatmentStatements', '待遇明示書・就業条件明示書',
       '/my/treatment-statements', '/api/my/treatment-statements', 87
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'myTreatmentStatements');

INSERT INTO t_role_menu (role, menu_id)
SELECT '要員', id FROM m_menu WHERE menu_key = 'myTreatmentStatements'
AND NOT EXISTS (SELECT 1 FROM t_role_menu rm JOIN m_menu m ON m.id = rm.menu_id
                WHERE rm.role = '要員' AND m.menu_key = 'myTreatmentStatements');
