-- schema-document-archive-h2.sql を @Sql で流し直した後に、必ず続けて流す補充seed（#1543）。
-- 同scriptは m_document_type を作り直して commit するため、起動時に他のH2 schemaが足した種別が消え、
-- 共有H2の後続テストへ残る。文書の登録は NOT_SUPPORTED（テストのtransactionの外）で種別を読むので、
-- 後続テストが自分のtransaction内でINSERTしても見えず、実行順で error.document.invalidType になる。
-- DDLを含まないので、@SqlConfig(transactionMode = ISOLATED) で流してcommitすること（既定ではrollbackされる）。
-- 種別を足した時はここにも足す（DocumentTypeReseedH2ScriptTest が抜けを検出する）。
INSERT INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported)
SELECT v.code, v.name, v.direction, v.retention_years, v.retention_start_rule, v.legal_hold_supported
FROM (VALUES
  ('BP_ORDER', '注文書(BP向け)', 'OUTGOING', 10, 'TRANSACTION_DATE', 1),
  ('BP_ORDER_ACK', '注文請書(BP受領)', 'INCOMING', 10, 'TRANSACTION_DATE', 1),
  ('CERTIFICATION_EVIDENCE', '資格証憑', 'INCOMING', 5, 'TRANSACTION_DATE', 1),
  ('CHANGE_REQUEST_ATTACHMENT', '変更申請添付', 'INCOMING', 7, 'TRANSACTION_DATE', 1),
  ('GL_PERIOD_ARCHIVE', '会計帳簿の期別保存ZIP', 'INTERNAL', 10, 'TRANSACTION_DATE', 1),
  ('HEALTH_CHECKUP_RECORD', '健康診断個人票', 'INCOMING', 5, 'TRANSACTION_DATE', 1),
  ('HEALTH_DOCTOR_REPORT', '面接指導の報告書', 'INCOMING', 5, 'TRANSACTION_DATE', 1),
  ('HEALTH_POLICY', '健康情報の取扱規程', 'INTERNAL', 5, 'TRANSACTION_DATE', 1),
  ('HEALTH_STRESS_GROUP', 'ストレスチェック集団分析', 'INCOMING', 5, 'TRANSACTION_DATE', 1),
  ('HEALTH_STRESS_RULE', 'ストレスチェック社内ルール', 'INTERNAL', 5, 'TRANSACTION_DATE', 1),
  ('ISSUER_IMAGE', '発行法人ロゴ・角印画像', 'INTERNAL', 10, 'TRANSACTION_DATE', 1),
  ('LABOR_CONDITION_NOTICE', '労働条件通知書', 'OUTGOING', 5, 'RESIGNATION_DATE', 1),
  ('MANAGEMENT_REPORT', '月次管理レポート', 'INTERNAL', 7, 'TRANSACTION_DATE', 1),
  ('PRIVATE_NOTE', '1on1相談メモ', 'INTERNAL', 3, 'TRANSACTION_DATE', 1),
  ('RECEIPT', '経費領収書', 'INCOMING', 7, 'TRANSACTION_DATE', 1),
  ('SKILL_SHEET', 'スキルシート', 'INTERNAL', 3, 'TRANSACTION_DATE', 1)
) v(code, name, direction, retention_years, retention_start_rule, legal_hold_supported)
WHERE NOT EXISTS (SELECT 1 FROM m_document_type e WHERE e.code = v.code);
