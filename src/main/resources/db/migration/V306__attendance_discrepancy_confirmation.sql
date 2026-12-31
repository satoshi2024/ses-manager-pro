-- V306: 客先工数差異の確認記録を専用表へ移す（#1689）。
-- 旧方式は全要員・全月の確認が m_system_config の attendance.discrepancy.confirmed
-- 1行のJSONに入っており、確認のたびに全体を読んで書き戻すため、同時保存で
-- 片方の理由・確認者・日時が消えた。tenant×要員×月で1行の表にし、既存JSONを移す。
-- 旧キーの行は消さない（移行できなかった壊れたJSONも元のまま残し、手で復旧できるようにする）。
-- アプリは旧キーをもう読み書きしない。

CREATE TABLE t_attendance_discrepancy_confirmation (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '確認記録ID',
    tenant_id    VARCHAR(100) NOT NULL COMMENT 'テナント境界（要員の所有tenant）',
    engineer_id  BIGINT       NOT NULL COMMENT '要員ID',
    work_month   VARCHAR(7)   NOT NULL COMMENT '対象月(YYYY-MM)',
    reason       VARCHAR(500) NOT NULL COMMENT '確認理由',
    confirmed_by BIGINT       NULL COMMENT '確認者 user id',
    confirmed_at DATETIME(6)  NULL COMMENT '確認日時（移行元が不正な行だけNULL）',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_attendance_discrepancy_confirmation (tenant_id, engineer_id, work_month),
    KEY idx_attendance_discrepancy_confirmation_month (tenant_id, work_month)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='客先工数差異の確認記録（tenant×要員×月、#1689）';

-- 既存JSON配列を移す。壊れたJSON・非配列は移さず、旧行をそのまま残す（上のとおり）。
-- 要員が特定できない・月がYYYY-MMでない要素は移さない。重複要素は後の要素で上書きする
-- （旧方式のMap化と同じく、同じ要員・月は最後の1件が有効だった）。
INSERT INTO t_attendance_discrepancy_confirmation
    (tenant_id, engineer_id, work_month, reason, confirmed_by, confirmed_at)
SELECT
    COALESCE(e.tenant_id, 'default') AS tenant_id,
    jt.engineer_id,
    jt.work_month,
    LEFT(COALESCE(jt.reason, ''), 500) AS reason,
    CASE
        WHEN jt.confirmed_by REGEXP '^[0-9]+$' THEN CAST(jt.confirmed_by AS UNSIGNED)
        ELSE NULL
    END AS confirmed_by,
    -- 旧コードは LocalDateTime.now().toString() を保存しており、小数は最大9桁
    -- （例 2026-12-31T07:32:08.856656113）。9桁まで受け付け、DATETIME(6) に
    -- 合わせて小数6桁で切ってからCASTする（'YYYY-MM-DD HH:MM:SS.ffffff' は26文字。
    -- それより短い形はLEFTで変わらない）。6桁までしか通さないと9桁の行がNULLになる。
    CASE
        WHEN REPLACE(jt.confirmed_at, 'T', ' ') REGEXP '^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}(:[0-9]{2}(\\.[0-9]{1,9})?)?$'
        THEN CAST(LEFT(REPLACE(jt.confirmed_at, 'T', ' '), 26) AS DATETIME(6))
        ELSE NULL
    END AS confirmed_at
FROM m_system_config c
JOIN JSON_TABLE(
    CASE
        WHEN c.config_value IS NOT NULL
         AND JSON_VALID(c.config_value)
         AND JSON_TYPE(c.config_value) = 'ARRAY'
        THEN c.config_value
        ELSE '[]'
    END,
    '$[*]' COLUMNS (
        engineer_id  BIGINT       PATH '$.engineerId',
        work_month   VARCHAR(7)   PATH '$.workMonth',
        reason       VARCHAR(1000) PATH '$.reason',
        confirmed_at VARCHAR(40)  PATH '$.confirmedAt',
        confirmed_by VARCHAR(40)  PATH '$.confirmedBy'
    )
) AS jt
LEFT JOIN t_engineer e ON e.id = jt.engineer_id
WHERE c.config_key = 'attendance.discrepancy.confirmed'
  AND jt.engineer_id IS NOT NULL
  AND jt.work_month REGEXP '^[0-9]{4}-(0[1-9]|1[0-2])$'
ON DUPLICATE KEY UPDATE
    reason = VALUES(reason),
    confirmed_by = VALUES(confirmed_by),
    confirmed_at = VALUES(confirmed_at);

-- 旧キーは参照しないが、画面からの誤編集を防ぐため system-managed legacy として残す。
UPDATE m_system_config
SET description = '【移行済・参照禁止】旧・客先工数差異の確認JSON（V306で t_attendance_discrepancy_confirmation へ移行）'
WHERE config_key = 'attendance.discrepancy.confirmed';
