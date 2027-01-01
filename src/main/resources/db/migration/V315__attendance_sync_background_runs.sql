-- V315（#1715）: 外部勤怠同期を裏のジョブとして進めるための列。
-- 画面は受付だけをしてすぐ返り、Workerが人ごとの行を順に処理する。
-- 429（Retry-After）や制限の可能性がある403では、その接続の残りを止め、
-- next_attempt_at の時刻が来たら続きから進む（送信済みの人には送らない）。

ALTER TABLE t_attendance_sync_run
    ADD COLUMN next_attempt_at DATETIME NULL COMMENT '制限で待っている間の再開予定日時' AFTER finished_at,
    ADD COLUMN rate_limit_pause_count INT NOT NULL DEFAULT 0 COMMENT '制限の可能性がある403で待った回数' AFTER next_attempt_at,
    ADD COLUMN scope_snapshot TEXT NULL COMMENT '受付時のcaller scope（対象者を列挙できないproviderの取得用）' AFTER rate_limit_pause_count;
