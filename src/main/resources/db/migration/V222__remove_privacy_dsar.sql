-- V222: NF07 本人請求（DSAR）の画面と流れを撤去したあとの後始末
-- 本人請求の menu（V191）・role の割当て・明示の privacy.dsar.* action を消す。
-- 保持・保全（privacy-retention の menu・hold・保存期間の規則）と privacy-admin の group・privacy.* の行は残す。
-- t_privacy_request などの表と既存の行は残す（適用済み migration と監査の参照を壊さないため。DROP は別の判断とする）。
-- 撤去の前に作られた開示 package（t_privacy_export_package）は、application の scheduler が期限の後に実体ごと消す。

DELETE FROM t_role_menu
WHERE menu_id IN (
    SELECT id FROM (SELECT id FROM m_menu WHERE menu_key = 'privacy-dsar') x
);

DELETE FROM t_permission_group_action
WHERE action_key LIKE 'privacy.dsar.%';

DELETE FROM m_menu WHERE menu_key = 'privacy-dsar';
