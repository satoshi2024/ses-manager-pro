-- V316（#1711）: 外部勤怠同期の実行が制限（429・制限の可能性がある403）で待つ
-- 合計時間に上限（72時間、会計側の t_integration_job.send_wait_started_at と同じ考え方）を
-- 置くための待機開始日時。最初の待機で刻み、再開後も引き継ぐ。
-- 上限を超えたら WAITING のまま終わらなくならないよう、残りを失敗として確定する。

ALTER TABLE t_attendance_sync_run
    ADD COLUMN send_wait_started_at DATETIME NULL COMMENT '制限による待機の開始日時（合計待機の上限判定）' AFTER rate_limit_pause_count;
