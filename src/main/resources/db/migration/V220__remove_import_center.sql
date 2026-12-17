-- V220: データ移行・取込センター（NF-06）の画面と API を撤去したあとの後始末
-- 取込センターの menu（V193）・role の割当て・明示 action（import.metadata.manage）を消す。
-- 顧客・案件・契約などの旧データの取込は、別の方法（DB への直接の投入の手順など）で行う。
-- t_import_* の表と既存の行、取込の原本（t_document の IMPORT_JOB の紐付け）は残す
-- （適用済み migration と文書台帳の参照を壊さないため。DROP は別の判断とする）。

DELETE FROM t_role_menu
WHERE menu_id IN (
    SELECT id FROM (SELECT id FROM m_menu WHERE menu_key = 'import-center') x
);

DELETE FROM t_permission_group_action
WHERE action_key IN ('import.metadata.manage', 'import.metadata.*', 'import.*');

DELETE FROM m_menu
WHERE menu_key = 'import-center';
