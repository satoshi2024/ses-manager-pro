-- ============================================================
-- V210: 企業の管理者が画面だけで始めるための設定（ENT-UI-A・ENT-UI-B）。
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

-- ------------------------------------------------------------
-- 2. 権限グループの割当の画面: 既定の group の名称を業務の言葉に直す（seed の文言のままの行だけ。group_key・権限の行・説明は
--    変えない。説明は運用で書き足している場合があるため。画面の4言語の表示名は group_key から引く）。
-- ------------------------------------------------------------
UPDATE m_permission_group SET group_name = '個人情報の管理（管理者専用）'
WHERE group_key = 'privacy-admin' AND group_name = 'プライバシー管理（管理者専用）';

UPDATE m_permission_group SET group_name = '管理者（標準）'
WHERE group_key = 'role-admin' AND group_name = '管理者既定権限';

UPDATE m_permission_group SET group_name = '営業（標準）'
WHERE group_key = 'role-sales' AND group_name = '営業既定権限';

UPDATE m_permission_group SET group_name = 'HR（標準）'
WHERE group_key = 'role-hr' AND group_name = 'HR既定権限';

UPDATE m_permission_group SET group_name = 'マネージャー（標準）'
WHERE group_key = 'role-manager' AND group_name = 'マネージャー既定権限';

UPDATE m_permission_group SET group_name = '要員（標準）'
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

-- ------------------------------------------------------------
-- 4. 休暇: 承認した時に月の休暇へ加えた分。取消は今の休日の表で計算し直さずこの値を戻す（承認の後に休日の表を変えると、取消で
--    戻す分が合わず、月に残るか取り消せなくなるため）。NULL は V210 より前の承認で、取消の時に従来どおり計算する。
-- ------------------------------------------------------------
ALTER TABLE t_leave_request
    ADD COLUMN approved_month_minutes VARCHAR(1000) NULL
        COMMENT '承認した時に月の休暇へ加えた分（年月=分 をコンマで並べる。例 2027-04=960,2027-05=480）';
