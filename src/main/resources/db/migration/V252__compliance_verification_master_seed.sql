-- ============================================================
-- V252: 本人・資格・作成者確認の確認手法・照会元の候補を初期登録する（#1086）
--
-- 「確認手法コード」「照会元コード」は必須なのに、候補のマスタ
-- （m_compliance_verification_method / m_compliance_verification_source）が
-- 空で、登録する画面も無かった。利用者は意味の無い値を入れるしかなかった。
-- 汎用的な候補を既存tenantごとに初期登録し、画面の候補から選べるようにする。
-- 既に同コードがあるtenantでは上書きしない（INSERT IGNORE）。
-- ============================================================

INSERT IGNORE INTO m_compliance_verification_method
  (tenant_id, method_code, method_name, description, enabled, sort_order)
SELECT tenants.tenant_id, seed.method_code, seed.method_name, seed.description, 1, seed.sort_order
FROM (
  SELECT 'default' AS tenant_id
  UNION
  SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL
) tenants
CROSS JOIN (
  SELECT 'DOCUMENT_CHECK' AS method_code, '書面で確認' AS method_name,
         '資格証・身分証などの書面を見て確認した' AS description, 10 AS sort_order
  UNION ALL
  SELECT 'OFFICIAL_REGISTRY_LOOKUP', '公的登録を照会',
         '公的機関・資格団体の登録・名簿を照会して確認した', 20
  UNION ALL
  SELECT 'IN_PERSON', '対面で確認',
         '本人と対面し、書面と照合して確認した', 30
  UNION ALL
  SELECT 'VIDEO_CALL', 'ビデオ通話で確認',
         'ビデオ通話で本人と書面を照合して確認した', 40
) seed;

INSERT IGNORE INTO m_compliance_verification_source
  (tenant_id, source_code, source_name, enabled, sort_order)
SELECT tenants.tenant_id, seed.source_code, seed.source_name, 1, seed.sort_order
FROM (
  SELECT 'default' AS tenant_id
  UNION
  SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL
) tenants
CROSS JOIN (
  SELECT 'OFFICIAL_REGISTRY' AS source_code, '公的登録・公的機関の名簿' AS source_name, 10 AS sort_order
  UNION ALL
  SELECT 'PROFESSIONAL_ASSOCIATION', '資格団体の名簿・登録簿', 20
  UNION ALL
  SELECT 'SUBJECT_DOCUMENT', '本人が提出した書面', 30
  UNION ALL
  SELECT 'EMPLOYER_RECORD', '所属組織の記録', 40
) seed;
