-- V219: 電子インボイス（JP PINT・Peppol）の送信と受信インボイスの画面を撤去したあとの後始末
-- 1. 顧客の送付方法が PEPPOL のままだと送付の画面で選べない値になるため、PDF（手動送付）へ寄せる。
--    メール送付へは寄せない（宛先の確認をしていない顧客へ自動でメールが出るのを避ける）。
-- 2. 受信インボイスの画面（/inbound-invoice）と API（/api/inbound-invoices）の menu・role・権限を消す。
--    請求書の送付（/api/digital-invoices の preview・dispatch）は残るため、digital-invoice の menu は消さない。
-- t_digital_invoice・t_digital_invoice_event・t_peppol_participant 等の表と既存の行は残す
-- （適用済み migration と監査・文書の参照を壊さないため。DROP は別の判断とする）。

UPDATE m_customer
SET delivery_preference = 'PDF'
WHERE delivery_preference = 'PEPPOL';

DELETE FROM t_role_menu
WHERE menu_id IN (
    SELECT id FROM (SELECT id FROM m_menu WHERE menu_key = 'inbound-invoice') x
);

DELETE FROM t_permission_group_action
WHERE action_key = 'inbound-invoice.*'
   OR action_key LIKE 'inbound-invoice.%';

DELETE FROM m_menu
WHERE menu_key = 'inbound-invoice';
