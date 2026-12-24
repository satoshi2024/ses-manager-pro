-- V256: #1172 提案メール変数 / #1173 要員タスク
--
-- #1172:
--   1. 初期テンプレートの「株式会社{customer_name}」は、{customer_name} に会社名全体
--      （例: IT31 東都システム株式会社）が入るため「株式会社IT31 東都システム株式会社」に
--      なっていた。初期テンプレート名の行だけ「{customer_name}」へ直す。
--   2. 「スキルシートを添付しております」と書いてあるのに添付は送られないため、
--      添付を約束しない文面へ直す（初期テンプレート名の行だけ）。
--   3. {sender_phone} の供給元として company.phone 設定行を追加する
--      （未設定の間は送信前プレビューで入力を求め、未入力では送信できない）。
--
-- #1173:
--   タスク担当者に要員を選べるのに、要員は /todo・/api/tasks が403で自分のタスクを
--   見られなかった。要員グループ（role-member）へ task.view / task.update だけを付与し、
--   todo/tasks メニューを要員ロールへ付与する。作成・削除は付与しない
--   （SecurityConfig の method 制限と二重に閉じる）。

UPDATE m_email_template
SET body_template = REPLACE(body_template, '株式会社{customer_name}', '{customer_name}')
WHERE template_name IN ('要員提案メール', '面接日程調整メール', '面接お礼メール',
                        '選考状況確認メール', '契約条件合意メール', '見送り連絡メール');

UPDATE m_email_template
SET body_template = REPLACE(body_template,
        'スキルシートを添付しておりますので、\nご確認いただけますと幸いです。',
        'スキルシートにつきましては、ご要望に応じて送付いたしますので、\nお気軽にお申し付けください。')
WHERE template_name = '要員提案メール';

INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('company.phone', '', '会社電話番号（提案メールの送信者電話）');

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, a.action_key, 0, 0
FROM m_permission_group g
CROSS JOIN (SELECT 'task.view' AS action_key UNION ALL SELECT 'task.update') a
WHERE g.group_key = 'role-member'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id
                    AND x.action_key = a.action_key);

INSERT IGNORE INTO t_role_menu (role, menu_id)
SELECT '要員', m.id FROM m_menu m WHERE m.menu_key IN ('todo', 'tasks');
