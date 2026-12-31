-- #1716: 会計APIの1日の呼び出し回数を接続ごとに数える。
-- 事業所とアプリごとに1日3,000回（プランで異なる）までのため、
-- 設定した割合を超えたら管理者へ知らせる。通知は1日1回まで。
ALTER TABLE m_integration_connection
    ADD COLUMN api_call_date DATE NULL COMMENT 'API呼び出し回数の集計日',
    ADD COLUMN api_call_count INT NOT NULL DEFAULT 0 COMMENT '集計日のAPI呼び出し回数',
    ADD COLUMN api_daily_limit_alerted_date DATE NULL COMMENT '日次上限の通知を出した日';
