-- 保全の記録の DB（Journal）の事後の確認の原本。書き方は verify-checks.sql と同じ。
-- 配備の手順書の Journal の「適用結果の確認」の SQL と同じであることを試験（JournalCommandsTest）が確かめる
-- （手順書は schema の名前を書き、ここでは接続している schema（DATABASE()）で書く）。

-- @title 適用した変更がこの製品の変更だけで、全て成功した
-- @scope always
-- @expect 1 | V1__privacy_journal_core.sql | 1
SELECT version, script, success FROM flyway_schema_history_privacy_journal ORDER BY installed_rank;

-- @title 保全の記録の表だけがあり、全て InnoDB で保存される
-- @scope always
-- @expect flyway_schema_history_privacy_journal | InnoDB
-- @expect pj_action | InnoDB
-- @expect pj_command | InnoDB
-- @expect pj_event | InnoDB
-- @expect pj_head | InnoDB
-- @expect pj_lease | InnoDB
SELECT table_name, engine FROM information_schema.tables WHERE table_schema = DATABASE() ORDER BY table_name;

-- @title 保全の記録がまだ無い
-- @scope fresh
-- @expect 0
SELECT COUNT(*) FROM pj_head;
