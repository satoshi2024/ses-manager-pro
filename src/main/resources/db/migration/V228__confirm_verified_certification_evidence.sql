-- ===================================================================
-- V228: 承認済み資格証憑の確定と保存期限の回填（#759）
-- ===================================================================
-- 資格の確認（verify）は証憑文書（CERTIFICATION_EVIDENCE）を確定せず DRAFT のまま
-- 残していたため、V225 の5年保存（retention_until = transaction_date + 5年）が
-- 効かず、DocumentRetentionJob の対象に入らなかった。verify 側は同じ transaction で
-- 文書を確定するよう直し、ここでは既に VERIFY event がある証憑だけを回填する。
-- 未承認（VERIFY event の無い）証憑は確認前の候補なので DRAFT のまま残し、
-- 確認時に確定される。legal hold 中の文書は V225 と同じく変えない
-- （hold が解けた後の手動確定、または再確認で確定される）。
-- 対象の数え方（適用前）:
--   SELECT COUNT(*) FROM t_document d
--    WHERE d.document_type = 'CERTIFICATION_EVIDENCE' AND d.legal_hold_flag = 0
--      AND d.deleted_flag = 0 AND d.transaction_date IS NOT NULL
--      AND d.retention_until IS NULL AND d.status IN ('DRAFT', 'CONFIRMED', 'AMENDED')
--      AND EXISTS (SELECT 1 FROM t_certification_event e
--                   WHERE e.tenant_id = d.tenant_id AND e.event_type = 'VERIFY'
--                     AND e.evidence_document_id = d.id);

UPDATE t_document
   SET status = 'CONFIRMED',
       retention_until = transaction_date + INTERVAL '5' YEAR,
       `version` = `version` + 1
 WHERE document_type = 'CERTIFICATION_EVIDENCE'
   AND status = 'DRAFT'
   AND retention_until IS NULL
   AND transaction_date IS NOT NULL
   AND legal_hold_flag = 0
   AND deleted_flag = 0
   AND EXISTS (SELECT 1 FROM t_certification_event e
                WHERE e.tenant_id = t_document.tenant_id
                  AND e.event_type = 'VERIFY'
                  AND e.evidence_document_id = t_document.id);

-- 手動確定済みだが保存期限だけ欠けている承認済み証憑も同じ起算で補う。
UPDATE t_document
   SET retention_until = transaction_date + INTERVAL '5' YEAR,
       `version` = `version` + 1
 WHERE document_type = 'CERTIFICATION_EVIDENCE'
   AND status IN ('CONFIRMED', 'AMENDED')
   AND retention_until IS NULL
   AND transaction_date IS NOT NULL
   AND legal_hold_flag = 0
   AND deleted_flag = 0
   AND EXISTS (SELECT 1 FROM t_certification_event e
                WHERE e.tenant_id = t_document.tenant_id
                  AND e.event_type = 'VERIFY'
                  AND e.evidence_document_id = t_document.id);
