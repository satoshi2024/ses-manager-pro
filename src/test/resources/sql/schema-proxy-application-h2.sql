-- V317（#1757）の H2 変種: 勤怠・休暇・経費の代行申請の代行者列と、HRへの経費管理メニュー・権限。
ALTER TABLE t_approval_request ADD COLUMN IF NOT EXISTS proxy_applicant_id BIGINT;
ALTER TABLE t_leave_request ADD COLUMN IF NOT EXISTS proxy_user_id BIGINT;
ALTER TABLE t_expense_request ADD COLUMN IF NOT EXISTS proxy_user_id BIGINT;
ALTER TABLE t_attendance_month ADD COLUMN IF NOT EXISTS proxy_submitted_by BIGINT;
ALTER TABLE t_employee_attendance ADD COLUMN IF NOT EXISTS proxy_input_by BIGINT;

INSERT INTO t_role_menu (role, menu_id)
SELECT 'HR', m.id
FROM m_menu m
WHERE m.menu_key = 'expenseManagement'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu x WHERE x.role = 'HR' AND x.menu_id = m.id);

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, 'expense-request.*', 0, 0
FROM m_permission_group g
WHERE g.group_key = 'role-hr'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id
                    AND x.action_key = 'expense-request.*');
