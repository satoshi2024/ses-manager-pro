-- テスト用(冪等): V235__skillsheet_career_summary_phases_environment.sql 相当を共有インメモリH2へ適用する。
-- 複数コンテキストで再実行されても失敗しないよう IF NOT EXISTS を用いる（#830）。

ALTER TABLE t_engineer ADD COLUMN IF NOT EXISTS career_summary TEXT;
ALTER TABLE t_engineer ADD COLUMN IF NOT EXISTS self_pr TEXT;
ALTER TABLE t_engineer_career ADD COLUMN IF NOT EXISTS phases VARCHAR(200);
ALTER TABLE t_engineer_career ADD COLUMN IF NOT EXISTS os VARCHAR(200);
ALTER TABLE t_engineer_career ADD COLUMN IF NOT EXISTS db VARCHAR(200);
ALTER TABLE t_engineer_career ADD COLUMN IF NOT EXISTS framework VARCHAR(200);
