-- ===================================================================
-- V229: 終了日より前に「終了」にした契約の end_date を実終了日へ回填（#768）
-- ===================================================================
-- 終了遷移は end_date を書き換えなかったため、終了日（将来日）より前に
-- 「終了」にした契約が将来の end_date を残し、稼働判定・Bench・売上見込みが
-- 終了後の月を数え続けていた。遷移側は実終了日（明示日、未指定なら承認日と
-- 元の終了日の早い方。同月内は元の終了日）を end_date に書くよう直し、
-- ここでは既存行を回填する。
--
-- 実終了日の記録列は無いため、最後に更新された日（updated_at の日付）を
-- 実終了日の近似として使う。終了遷移自体が updated_at を進めるため、
-- 終了後に編集されていない行では遷移日と一致する。終了後に編集された行は
-- 編集日までが稼働月として残る（元の終了日まで数えるよりは実態に近い）。
-- 満了後に「終了」へ変えた行は end_date <= updated_at の日付のため対象外で、
-- 元の終了日がそのまま残る。
--
-- 同月内に数日だけ早く「終了」にした行も対象外にする（#768 review）。
-- 集計月は変わらないのに end_date だけ前倒しされると、同月で既に入力済みの
-- 日次実績（t_work_record_daily）が契約期間外になってしまうため。
-- 遷移側の未指定防御（業務日と元の終了日が同月なら元の終了日を残す）と揃える。
-- また、跨月でも新終了日（updated_at の日付）より後の work_date の日次実績が
-- ある行は変えない。短縮するとその日次実績が期間外に残るため。
--
-- 実終了日（近似）より後の月に確定・検収・請求済みの実績がある行は変えない。
-- 短縮すると請求書だけが契約期間外に残り、後から説明できなくなるため
-- （解約・終了遷移の検査 #630 と同じ扱い）。該当行は実績の確定解除・
-- 請求書の取消の後に手で end_date を直すこと。対象の数え方（適用前）:
--   SELECT COUNT(*) FROM t_contract c
--    WHERE c.status = '終了' AND c.deleted_flag = 0
--      AND c.end_date IS NOT NULL AND c.updated_at IS NOT NULL
--      AND c.end_date > DATE(c.updated_at)
--      AND (YEAR(c.end_date) <> YEAR(c.updated_at)
--           OR MONTH(c.end_date) <> MONTH(c.updated_at))
--      AND DATE(c.updated_at) >= c.start_date;
-- 除外される行（確定済み実績・新終了日より後の日次実績が後ろにある行）は
-- 上の件数から下のUPDATEの更新件数を引いた分で、適用後に同じ条件で数え直すと残る。

UPDATE t_contract
   SET end_date = DATE(updated_at),
       `version` = `version` + 1,
       updated_at = updated_at
 WHERE status = '終了'
   AND deleted_flag = 0
   AND end_date IS NOT NULL
   AND updated_at IS NOT NULL
   AND end_date > DATE(updated_at)
   AND (YEAR(end_date) <> YEAR(updated_at)
        OR MONTH(end_date) <> MONTH(updated_at))
   AND DATE(updated_at) >= start_date
   AND NOT EXISTS (
       SELECT 1 FROM t_work_record_daily d
         JOIN t_work_record dw ON dw.id = d.work_record_id
        WHERE dw.contract_id = t_contract.id
          AND d.work_date > DATE(t_contract.updated_at))
   AND NOT EXISTS (
       SELECT 1 FROM t_work_record w
        WHERE w.contract_id = t_contract.id
          AND w.work_month > CONCAT(YEAR(t_contract.updated_at), '-',
                                            LPAD(MONTH(t_contract.updated_at), 2, '0'))
          AND (w.status = '確定'
               OR EXISTS (SELECT 1 FROM t_acceptance a
                           WHERE a.contract_id = t_contract.id
                             AND a.work_month = w.work_month
                             AND a.status = '検収済'
                             AND a.deleted_flag = 0)
               OR EXISTS (SELECT 1 FROM t_invoice_item it
                           JOIN t_invoice i ON it.invoice_id = i.id
                            AND i.deleted_flag = 0
                          WHERE it.work_record_id = w.id)));
