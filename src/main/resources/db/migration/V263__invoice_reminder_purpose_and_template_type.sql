-- #1217: 一括督促が主担当メールのある顧客でも失敗する問題の修正に伴うスキーマ変更。
--
-- 1) m_email_template.template_type に「請求督促」を追加し、V40でシードした督促雛形
--    （種別「その他」で登録されていた）を「請求督促」へ寄せる。督促画面にはこの種別だけを並べ、
--    要員提案メール等を督促に使えないようにする。
-- 2) t_mail_delivery.purpose を追加し、請求督促（INVOICE_REMINDER）と請求書送付
--    （INVOICE_DELIVERY）を区別する。同日に督促済みの請求書への再送拒否が、
--    同じ invoice_id を持つ請求書送付メールに反応しないようにするため。
--    既存行は NULL（用途不明）のままで、同日判定の対象にしない。

ALTER TABLE m_email_template
    MODIFY COLUMN template_type ENUM('提案','面接依頼','お礼','フォローアップ','請求督促','その他')
        COMMENT 'テンプレート種別';

UPDATE m_email_template
   SET template_type = '請求督促'
 WHERE template_name = '請求督促メール'
   AND template_type = 'その他';

ALTER TABLE t_mail_delivery
    ADD COLUMN purpose VARCHAR(30) NULL COMMENT '送信の用途（INVOICE_REMINDER/INVOICE_DELIVERY）' AFTER invoice_id;

CREATE INDEX idx_mail_delivery_invoice_purpose_queued
    ON t_mail_delivery (invoice_id, purpose, queued_at);
