-- #1002: 所属BPを未来日で変更すると前の所属が終了日なしのまま残り、
-- 2社に同時所属している履歴になっていた。
-- まず既存の重なりを直す: 次の所属が始まる日以降まで開いている区間は、
-- 次の開始日の前日で閉じる（読み側が新しい行を優先していたため、
-- 所属の判定・支払宛先は変わらない）。
-- 更新対象の表を副問合せで直接読むと MySQL は error 1093 で止まるため、
-- 次の開始日は window 関数の派生表（必ず実体化される）で先に求める。
UPDATE t_engineer_bp_affiliation a
JOIN (
    SELECT id,
           LEAD(valid_from) OVER (PARTITION BY engineer_id ORDER BY valid_from) AS next_from
      FROM t_engineer_bp_affiliation
     WHERE deleted_flag = 0
) n ON n.id = a.id
SET a.valid_to = DATE_SUB(n.next_from, INTERVAL 1 DAY)
WHERE n.next_from IS NOT NULL
  AND (a.valid_to IS NULL OR a.valid_to >= n.next_from);

-- 終了日なし（開いている）所属は要員ごとに1行だけ、をDBでも保証する。
-- アプリ側の区間代数（EngineerBpAffiliationServiceImpl）と二重に守る。
ALTER TABLE t_engineer_bp_affiliation
    ADD COLUMN open_engineer_id BIGINT
        GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 AND valid_to IS NULL
                                  THEN engineer_id ELSE NULL END) STORED
        COMMENT '終了日なし所属の一意化用生成列（#1002）',
    ADD UNIQUE KEY uk_affiliation_open_engineer (open_engineer_id);
