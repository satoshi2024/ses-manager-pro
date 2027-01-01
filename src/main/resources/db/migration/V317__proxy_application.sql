-- V317（#1757）: 勤怠・休暇・経費の代行申請。
-- 管理者・HRが対象者を指定して代行申請できるようにし、申請者（対象者本人）と
-- 代行者（操作者）の両方を履歴に残す。代行者は承認候補から除外され自己承認できない
-- （承認engine側の統制）。本人申請の行は代行者列がNULLのまま。
--
-- t_approval_request.proxy_applicant_id: 代行者（sys_user.id）。applicant_idは対象者本人。
-- t_leave_request.proxy_user_id / t_expense_request.proxy_user_id: 同じ代行者。
-- t_attendance_month.proxy_submitted_by: 代行提出の代行者（submitted_byは操作者）。
-- t_employee_attendance.proxy_input_by: 代行入力の代行者。

ALTER TABLE t_approval_request
    ADD COLUMN proxy_applicant_id BIGINT NULL COMMENT '代行申請の代行者(sys_user.id)。本人申請はNULL' AFTER applicant_id,
    ADD INDEX idx_approval_request_proxy (proxy_applicant_id, status),
    ADD CONSTRAINT fk_approval_request_proxy FOREIGN KEY (proxy_applicant_id) REFERENCES sys_user (id)
        ON UPDATE CASCADE ON DELETE RESTRICT;

ALTER TABLE t_leave_request
    ADD COLUMN proxy_user_id BIGINT NULL COMMENT '代行申請の代行者(sys_user.id)。本人申請はNULL' AFTER created_by,
    ADD INDEX idx_leave_request_proxy (proxy_user_id),
    ADD CONSTRAINT fk_leave_request_proxy FOREIGN KEY (proxy_user_id) REFERENCES sys_user (id)
        ON UPDATE CASCADE ON DELETE RESTRICT;

ALTER TABLE t_expense_request
    ADD COLUMN proxy_user_id BIGINT NULL COMMENT '代行申請の代行者(sys_user.id)。本人申請はNULL',
    ADD INDEX idx_expense_request_proxy (proxy_user_id),
    ADD CONSTRAINT fk_expense_request_proxy FOREIGN KEY (proxy_user_id) REFERENCES sys_user (id)
        ON UPDATE CASCADE ON DELETE RESTRICT;

ALTER TABLE t_attendance_month
    ADD COLUMN proxy_submitted_by BIGINT NULL COMMENT '代行提出の代行者(sys_user.id)。本人提出はNULL' AFTER submitted_by,
    ADD INDEX idx_attendance_month_proxy_submitted (proxy_submitted_by),
    ADD CONSTRAINT fk_attendance_month_proxy_submitted FOREIGN KEY (proxy_submitted_by) REFERENCES sys_user (id)
        ON UPDATE CASCADE ON DELETE RESTRICT;

ALTER TABLE t_employee_attendance
    ADD COLUMN proxy_input_by BIGINT NULL COMMENT '代行入力の代行者(sys_user.id)。本人入力・取込はNULL' AFTER remarks,
    ADD INDEX idx_employee_attendance_proxy_input (proxy_input_by),
    ADD CONSTRAINT fk_employee_attendance_proxy_input FOREIGN KEY (proxy_input_by) REFERENCES sys_user (id)
        ON UPDATE CASCADE ON DELETE RESTRICT;

-- 経費管理画面は管理者・マネージャーだけだった（V105）。代行申請の入口をHRにも開くため、
-- HRへ expenseManagement メニューと expense-request.* を付与する。
-- 一覧・詳細・支払済登録の可視範囲は従来どおり管理者・マネージャーだけ（service側で拒否）で、
-- HRが使えるのは代行申請の作成・領収書添付・提出だけ。
INSERT IGNORE INTO t_role_menu (role, menu_id)
SELECT 'HR', m.id
FROM m_menu m
WHERE m.menu_key = 'expenseManagement';

INSERT IGNORE INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag)
SELECT 'default', g.id, 'expense-request.*', 0
FROM m_permission_group g
WHERE g.tenant_id = 'default'
  AND g.enabled = 1
  AND g.group_key = 'role-hr';
