-- ============================================================
-- V279: 待遇の書類の保存期間を、退職・派遣の終わりから数える（#1520）
-- 雇入れ時の待遇明示書と待遇の説明資料は退職の日（RESIGNATION_DATE）、
-- 派遣時の待遇明示書は派遣の終わり（DISPATCH_END）から数える。年数は3年のまま。
-- 起算の日が決まるまで期限は空にし、廃棄の候補にしない。
--
-- 登録済みの文書（確定・版追加済み）の期限も直す。
--   在職中・派遣中（終了日が今日以後、または未登録）: 空に戻す。
--   終わっているもの: 終わりの日＋3年。今の期限より早くなる場合は今の期限を残す。
-- 廃棄済み・取消済み・下書きの文書は変えない。法的保全中の文書も期限はそろえる
-- （保全中は廃棄できず、解除した後に古い期限で候補になるのを防ぐため）。
-- 要員・契約の行が論理削除済みで終わりの日が分からない文書は、今の期限を残す。
-- 出してある廃棄申請は残すが、期限が空・期限前の文書の執行はアプリが拒む。
-- ============================================================

UPDATE m_document_type
   SET retention_start_rule = 'RESIGNATION_DATE'
 WHERE code IN ('HIRING_TREATMENT_STATEMENT', 'TREATMENT_EXPLANATION_MATERIAL');

UPDATE m_document_type
   SET retention_start_rule = 'DISPATCH_END'
 WHERE code = 'DISPATCH_TREATMENT_STATEMENT';

-- 雇入れ時の待遇明示書・説明資料: 要員へのリンクから退職日を読む。
UPDATE t_document d
  JOIN (SELECT l.document_id, MAX(l.target_id) AS engineer_id
          FROM t_document_link l
         WHERE l.target_type = 'ENGINEER' AND l.deleted_flag = 0
         GROUP BY l.document_id) x ON x.document_id = d.id
  JOIN t_engineer e ON e.id = x.engineer_id AND e.tenant_id = d.tenant_id
  JOIN m_document_type t ON t.code = d.document_type
   SET d.retention_until = CASE
         WHEN e.resigned_at IS NULL THEN NULL
         ELSE GREATEST(COALESCE(d.retention_until, '1000-01-01'),
                       DATE_ADD(e.resigned_at, INTERVAL t.retention_years YEAR)) END,
       d.version = d.version + 1
 WHERE d.document_type IN ('HIRING_TREATMENT_STATEMENT', 'TREATMENT_EXPLANATION_MATERIAL')
   AND d.status IN ('CONFIRMED', 'AMENDED')
   AND d.deleted_flag = 0
   AND (e.resigned_at IS NOT NULL OR e.deleted_flag = 0);

-- 派遣時の待遇明示書: 文書は要員へだけ紐付くため、契約は版の業務キー
-- （COMPLIANCE:{契約ID}:DISPATCH_TREATMENT_STATEMENT:{版の区分}）から読む。
UPDATE t_document d
  JOIN (SELECT v.document_id,
               MAX(CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(v.business_key, ':', 2), ':', -1) AS UNSIGNED)) AS contract_id
          FROM t_document_version v
         WHERE v.source_type = 'COMPLIANCE_DELIVERY_RENDITION'
           AND v.business_key LIKE 'COMPLIANCE:%:DISPATCH_TREATMENT_STATEMENT:%'
           AND v.deleted_flag = 0
         GROUP BY v.document_id) x ON x.document_id = d.id
  JOIN t_contract c ON c.id = x.contract_id AND c.tenant_id = d.tenant_id
  JOIN m_document_type t ON t.code = d.document_type
   SET d.retention_until = CASE
         WHEN c.end_date IS NULL OR c.end_date >= CURRENT_DATE THEN NULL
         ELSE GREATEST(COALESCE(d.retention_until, '1000-01-01'),
                       DATE_ADD(c.end_date, INTERVAL t.retention_years YEAR)) END,
       d.version = d.version + 1
 WHERE d.document_type = 'DISPATCH_TREATMENT_STATEMENT'
   AND d.status IN ('CONFIRMED', 'AMENDED')
   AND d.deleted_flag = 0
   AND (c.deleted_flag = 0 OR c.end_date < CURRENT_DATE);
