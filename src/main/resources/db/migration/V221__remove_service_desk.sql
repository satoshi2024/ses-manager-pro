-- V221: カスタマーサクセス・サービスデスク（NF-02）と顧客ポータルのお問い合わせを撤去したあとの後始末
-- サービスデスク・カスタマーサクセスの menu（V147）・role の割当て・明示 action・顧客ポータルの既定の権限を消す。
-- 顧客ポータルと BP ポータルそのもの（検収・契約・請求・見積・注文請）は残す。
-- t_service_request などの表と既存の行、添付の文書（SERVICE_REQUEST_ATTACHMENT）は残す
-- （適用済み migration と文書台帳・file の清掃の参照を壊さないため。DROP は別の判断とする）。

DELETE FROM t_role_menu
WHERE menu_id IN (
    SELECT id FROM (SELECT id FROM m_menu WHERE menu_key IN ('service-desk', 'customer-success')) x
);

DELETE FROM t_permission_group_action
WHERE action_key LIKE 'service-desk.%'
   OR action_key LIKE 'customer-health.%'
   OR action_key LIKE 'customer-qbr.%'
   OR action_key LIKE 'customer-success.%';

DELETE FROM t_portal_user_permission
WHERE permission_key IN ('service-desk.view', 'service-desk.create');

DELETE FROM m_menu WHERE menu_key = 'service-desk';

DELETE FROM m_menu WHERE menu_key = 'customer-success';
