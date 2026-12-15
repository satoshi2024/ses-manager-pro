-- テスト用(冪等): V215__invoice_sent_at.sql の t_invoice.sent_at 追加相当を
-- 共有インメモリH2へ適用する。複数コンテキストで再実行されても失敗しないよう IF NOT EXISTS を用いる。
ALTER TABLE t_invoice ADD COLUMN IF NOT EXISTS sent_at DATETIME;
