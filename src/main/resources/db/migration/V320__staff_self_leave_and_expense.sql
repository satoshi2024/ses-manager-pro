-- ============================================================
-- V320: 営業・HR・マネージャー本人の休暇・経費申請（#1757）
-- ============================================================
-- 休暇・経費は要員行（t_engineer）へ紐づく。社内の利用者には、提案・稼働率の対象にしない
-- 「社内」の行を1人1件だけ作る（初めて画面を開いた時に作る。この移行では作らない）。
-- ENUM の末尾への追加のため、既存の行は書き換えない。
ALTER TABLE t_engineer
  MODIFY status ENUM('稼動中','退場予定','Bench','提案中','社内') NOT NULL DEFAULT 'Bench' COMMENT '稼動ステータス（社内=社内の利用者本人の申請用。要員の一覧・稼働率・提案には出さない）';

INSERT IGNORE INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM (SELECT '営業' AS role UNION ALL SELECT 'HR' UNION ALL SELECT 'マネージャー') r
CROSS JOIN m_menu m
WHERE m.menu_key IN ('myLeave', 'myExpenses');
