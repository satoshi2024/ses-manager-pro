-- ===================================================================
-- V225: NF03 資格番号・証憑の保存期間を5年にする（#698。2026-12-17 利用者決定）
-- ===================================================================
-- 証憑（CERTIFICATION_EVIDENCE）は V117 の7年から5年へ短縮する。既に確定して
-- retention_until が入っている証憑も、同じ起算日（transaction_date）から5年で
-- 算出し直す。legal hold 中（legal_hold_flag = 1）の文書と、既に処分した文書
-- （status = 'DISPOSED'）は変えない。retention_until が NULL の文書（未確定）は
-- 起算が確定していないため変えない。
-- 算出し直す件数は環境ごとに異なる（新規導入では0件）。適用前に次で数えられる:
--   SELECT COUNT(*) FROM t_document
--    WHERE document_type = 'CERTIFICATION_EVIDENCE' AND legal_hold_flag = 0
--      AND status <> 'DISPOSED' AND transaction_date IS NOT NULL
--      AND retention_until IS NOT NULL;
-- 資格番号（CERTIFICATION_PII）の破棄は定期処理
-- （CertificationNumberRetentionService。起算日から設定
-- certification.number-retention-years、既定5年）が行う。NF07 保全hold の
-- gate（D19）が判定できるよう、data element の catalog 行もここで入れる
-- （分類 ATTRIBUTABLE。本人の導出は EngineerProfileProvider の宣言
-- ENGINEER ← t_engineer_certification.engineer_id。保持期間の値は持たない）。

UPDATE m_document_type
   SET retention_years = 5
 WHERE code = 'CERTIFICATION_EVIDENCE';

UPDATE t_document
   SET retention_until = transaction_date + INTERVAL '5' YEAR
 WHERE document_type = 'CERTIFICATION_EVIDENCE'
   AND legal_hold_flag = 0
   AND status <> 'DISPOSED'
   AND transaction_date IS NOT NULL
   AND retention_until IS NOT NULL;

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'CERTIFICATION_PII', 'DB_COLUMN',
       't_engineer_certification.certificate_number_encrypted', 'engineer-profile',
       'ATTRIBUTABLE', 'pii-inventory.md#DB-160'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'CERTIFICATION_PII');
