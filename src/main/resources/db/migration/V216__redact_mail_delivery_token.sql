-- ============================================================
-- V216: 配信履歴に残った1回限りtokenの明文を伏せる（#651）
-- 送信時の伏せ字化（MailServiceImpl#redactTokenParameters）は今後の行にしか
-- 効かず、配備前に保存された t_mail_delivery.body にはポータル招待等の
-- 受諾リンクの token が明文で残る。同じpattern・同じ伏せ字（***）で
-- URLクエリの token 値だけを置き換え、本文の他の内容は履歴として残す。
-- 招待そのもの（tokenのhash側）は触らないため、有効な招待は失効しない。
-- ただし既に取得済みの backup・binlog の中の明文は本migrationでは消えない
-- （保持期間と復元時の扱いは運用側で確認すること）。
-- MySQL 8.0+ の REGEXP_REPLACE（ICU）。occurrence=0 は全件、'i' は大文字小文字を区別しない。
-- ============================================================

UPDATE t_mail_delivery
   SET body = REGEXP_REPLACE(body,
               '([?&](?:token|access_token|refresh_token|auth_token|id_token)=)[^[:space:]&#]+',
               '$1***', 1, 0, 'i')
 WHERE REGEXP_LIKE(body,
               '([?&](?:token|access_token|refresh_token|auth_token|id_token)=)[^[:space:]&#]+', 'i');
