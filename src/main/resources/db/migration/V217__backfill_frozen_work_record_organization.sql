-- ============================================================
-- V217: NULLで凍結された勤怠の帰属を対象月の要員会計履歴から回填する（#681）
-- 凍結処理が t_engineer_accounting_history を参照せず、アカウント連携の無い
-- 要員の過去月を accounting_dimension_frozen = 1 / organization_id = NULL と
-- していたため、組織scopeの請求書・BP支払・入金消込・資金繰り・勤怠が
-- すべて0件になった。回填は対象月（月初）時点で有効な履歴行という
-- 証明できる帰属だけを使い、履歴が無い・UNKNOWN・NULLの行は未配賦のまま
-- 残す（現在の所属を過去へ推測で書き戻さない）。原価部門も同じ履歴行から
-- NULLの場合だけ補う。mapper側にも同じ規則のfallbackを置いているが、
-- 本migrationで実データ自体を直し、月次snapshot等の直接参照も揃える。
-- ============================================================

UPDATE t_work_record w
JOIN t_contract c ON c.id = w.contract_id
SET w.organization_id = (
        SELECT eh.organization_id
          FROM t_engineer_accounting_history eh
         WHERE eh.engineer_id = c.engineer_id
           AND eh.deleted_flag = 0
           AND eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)
           AND (eh.valid_to IS NULL OR eh.valid_to >= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))
         ORDER BY eh.valid_from DESC, eh.id DESC
         LIMIT 1),
    w.cost_center_id = COALESCE(w.cost_center_id, (
        SELECT eh.cost_center_id
          FROM t_engineer_accounting_history eh
         WHERE eh.engineer_id = c.engineer_id
           AND eh.deleted_flag = 0
           AND eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)
           AND (eh.valid_to IS NULL OR eh.valid_to >= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))
         ORDER BY eh.valid_from DESC, eh.id DESC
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
           AND eh.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)
           AND (eh.valid_to IS NULL OR eh.valid_to >= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))
           AND eh.organization_history_status <> 'UNKNOWN'
           AND eh.organization_id IS NOT NULL
           AND eh.id = (
                SELECT eh2.id
                  FROM t_engineer_accounting_history eh2
                 WHERE eh2.engineer_id = c.engineer_id
                   AND eh2.deleted_flag = 0
                   AND eh2.valid_from <= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE)
                   AND (eh2.valid_to IS NULL OR eh2.valid_to >= CAST(CONCAT(TRIM(w.work_month), '-01') AS DATE))
                 ORDER BY eh2.valid_from DESC, eh2.id DESC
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
