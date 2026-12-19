-- ============================================================
-- V227: 初期履歴より前の月のNULL凍結勤怠を初期履歴の組織へ回填する（#731/#732）
-- 要員の会計履歴（t_engineer_accounting_history）の初期履歴は登録・移行投入日に
-- valid_from を持つため、登録日より前の月の勤怠は対象月を覆う履歴が無く、
-- accounting_dimension_frozen = 1 / organization_id = NULL で残っていた
-- （V217は対象月を覆う履歴だけを回填したため、初期履歴が対象月より後に
-- 始まる949行が残存した）。初期履歴より前の所属変更は記録上存在しないため、
-- 対象月が最古の履歴の開始日より前の場合に限り、その初期履歴（KNOWN・
-- 組織あり）の組織を帰属とする。初期履歴がUNKNOWN・組織NULLの要員と、
-- 履歴の空白期間（対象月以前に始まった行がある月）は未配賦のまま残す。
-- 原価部門も同じ履歴行からNULLの場合だけ補う。mapper側のfallback・
-- 凍結処理（freezeAccountingDimension）も同じ規則に揃えてあるが、
-- 本migrationで実データ自体を直し、月次snapshot等の直接参照も揃える。
-- ============================================================

UPDATE t_work_record w
JOIN t_contract c ON c.id = w.contract_id
SET w.organization_id = (
        SELECT eh.organization_id
          FROM t_engineer_accounting_history eh
         WHERE eh.engineer_id = c.engineer_id
           AND eh.deleted_flag = 0
           AND ((eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)
                 AND (eh.valid_to IS NULL
                      OR eh.valid_to >= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)))
                OR (eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)
                    AND NOT EXISTS (
                        SELECT 1 FROM t_engineer_accounting_history eh0
                         WHERE eh0.engineer_id = eh.engineer_id
                           AND eh0.deleted_flag = 0
                           AND eh0.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))))
         ORDER BY CASE WHEN eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN 0 ELSE 1 END,
                  CASE WHEN eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END DESC,
                  CASE WHEN eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END ASC,
                  CASE WHEN eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END DESC,
                  CASE WHEN eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END ASC
         LIMIT 1),
    w.cost_center_id = COALESCE(w.cost_center_id, (
        SELECT eh.cost_center_id
          FROM t_engineer_accounting_history eh
         WHERE eh.engineer_id = c.engineer_id
           AND eh.deleted_flag = 0
           AND ((eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)
                 AND (eh.valid_to IS NULL
                      OR eh.valid_to >= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)))
                OR (eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)
                    AND NOT EXISTS (
                        SELECT 1 FROM t_engineer_accounting_history eh0
                         WHERE eh0.engineer_id = eh.engineer_id
                           AND eh0.deleted_flag = 0
                           AND eh0.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))))
         ORDER BY CASE WHEN eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN 0 ELSE 1 END,
                  CASE WHEN eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END DESC,
                  CASE WHEN eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.valid_from END ASC,
                  CASE WHEN eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END DESC,
                  CASE WHEN eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh.id END ASC
         LIMIT 1))
WHERE w.accounting_dimension_frozen = 1
  AND w.organization_id IS NULL
  -- 00・13以降を通さない（strict modeでは不正な日付変換でmigration全体が失敗しうる）
  AND w.work_month REGEXP '^[0-9]{4}-(0[1-9]|1[0-2])$'
  AND EXISTS (
        SELECT 1
          FROM t_engineer_accounting_history eh
         WHERE eh.engineer_id = c.engineer_id
           AND eh.deleted_flag = 0
           AND ((eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)
                 AND (eh.valid_to IS NULL
                      OR eh.valid_to >= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)))
                OR (eh.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)
                    AND NOT EXISTS (
                        SELECT 1 FROM t_engineer_accounting_history eh0
                         WHERE eh0.engineer_id = eh.engineer_id
                           AND eh0.deleted_flag = 0
                           AND eh0.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))))
           AND eh.organization_history_status <> 'UNKNOWN'
           AND eh.organization_id IS NOT NULL
           AND eh.id = (
                SELECT eh2.id
                  FROM t_engineer_accounting_history eh2
                 WHERE eh2.engineer_id = c.engineer_id
                   AND eh2.deleted_flag = 0
                   AND ((eh2.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)
                         AND (eh2.valid_to IS NULL
                              OR eh2.valid_to >= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)))
                        OR (eh2.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)
                            AND NOT EXISTS (
                                SELECT 1 FROM t_engineer_accounting_history eh0
                                 WHERE eh0.engineer_id = eh2.engineer_id
                                   AND eh0.deleted_flag = 0
                                   AND eh0.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))))
                 ORDER BY CASE WHEN eh2.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN 0 ELSE 1 END,
                          CASE WHEN eh2.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh2.valid_from END DESC,
                          CASE WHEN eh2.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh2.valid_from END ASC,
                          CASE WHEN eh2.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh2.id END DESC,
                          CASE WHEN eh2.valid_from > CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE) THEN eh2.id END ASC
                 LIMIT 1));

-- 既にNULL帰属で固定された月次snapshotも、回填済みの勤怠行に揃える。
UPDATE t_monthly_accounting_dimension d
JOIN t_work_record w ON w.id = d.source_id
SET d.organization_id = w.organization_id,
    d.cost_center_id = COALESCE(d.cost_center_id, w.cost_center_id)
WHERE d.source_type = 'work-record'
  AND d.organization_id IS NULL
  AND w.accounting_dimension_frozen = 1
  AND w.organization_id IS NOT NULL;
