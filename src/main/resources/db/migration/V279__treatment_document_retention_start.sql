-- ============================================================
-- V279: 待遇の書類の保存期間を、退職の日から5年とする（#1520）
-- 雇入れ時と派遣時の待遇明示書・待遇の説明資料は、どれも退職の日（RESIGNATION_DATE）から
-- 数え、年数は3年から5年にする（労働条件通知書と同じ）。派遣が終わっても在職中は数えない。
-- 起算の日が決まるまで期限は空にし、廃棄の候補にしない。
--
-- 登録済みの文書（確定・版追加済み）の期限も直す。
--   在職中: 空に戻す。
--   退職済み: 退職の日＋5年。今の期限より早くなる場合は今の期限を残す。
-- 廃棄済み・取消済み・下書きの文書は変えない。法的保全中の文書も期限はそろえる
-- （保全中は廃棄できず、解除した後に古い期限で候補になるのを防ぐため）。
-- 要員の行が論理削除済みで退職の日が分からない文書は、今の期限を残す。
-- 出してある廃棄申請は残すが、期限が空・期限前の文書の執行はアプリが拒む。
-- ============================================================

UPDATE m_document_type
   SET retention_start_rule = 'RESIGNATION_DATE',
       retention_years = 5
 WHERE code IN ('HIRING_TREATMENT_STATEMENT', 'DISPATCH_TREATMENT_STATEMENT', 'TREATMENT_EXPLANATION_MATERIAL');

-- 3種類とも本人の文書として要員へ紐付くため、要員へのリンクから退職日を読む。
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
 WHERE d.document_type IN ('HIRING_TREATMENT_STATEMENT', 'DISPATCH_TREATMENT_STATEMENT', 'TREATMENT_EXPLANATION_MATERIAL')
   AND d.status IN ('CONFIRMED', 'AMENDED')
   AND d.deleted_flag = 0
   AND (e.resigned_at IS NOT NULL OR e.deleted_flag = 0);
