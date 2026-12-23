-- #1002: 所属BPを未来日で変更すると前の所属が終了日なしのまま残り、
-- 2社に同時所属している履歴になっていた。
-- まず既存の重なりを直す: 次の所属が始まる日以降まで開いている区間は、
-- 次の開始日の前日で閉じる（読み側が新しい行を優先していたため、
-- 所属の判定・支払宛先は変わらない）。
UPDATE t_engineer_bp_affiliation a
JOIN t_engineer_bp_affiliation nxt
  ON nxt.engineer_id = a.engineer_id
 AND nxt.deleted_flag = 0
 AND nxt.valid_from > a.valid_from
 AND NOT EXISTS (
       SELECT 1 FROM t_engineer_bp_affiliation mid
        WHERE mid.engineer_id = a.engineer_id
          AND mid.deleted_flag = 0
          AND mid.valid_from > a.valid_from
          AND mid.valid_from < nxt.valid_from)
SET a.valid_to = DATE_SUB(nxt.valid_from, INTERVAL 1 DAY)
WHERE a.deleted_flag = 0
  AND (a.valid_to IS NULL OR a.valid_to >= nxt.valid_from);

-- 終了日なし（開いている）所属は要員ごとに1行だけ、をDBでも保証する。
-- アプリ側の区間代数（EngineerBpAffiliationServiceImpl）と二重に守る。
ALTER TABLE t_engineer_bp_affiliation
    ADD COLUMN open_engineer_id BIGINT
        GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 AND valid_to IS NULL
                                  THEN engineer_id ELSE NULL END) STORED
        COMMENT '終了日なし所属の一意化用生成列（#1002）',
    ADD UNIQUE KEY uk_affiliation_open_engineer (open_engineer_id);
