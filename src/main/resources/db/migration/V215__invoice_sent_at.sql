-- ============================================================
-- V215: 請求書の送付の事実をstatusと別に保持する（#622）
-- 入金でstatusが一部入金/入金済へ変わると、入金削除時に未送付/送付済の
-- どちらへ戻すべきか分からなくなり、未送付の請求書が送付の承認を通らず
-- 送付済になっていた。sent_atを送付の正本とする。
-- 既存行: 未送付以外は送付済みとして扱う（従来の削除時の挙動を維持する。
-- 未送付のまま入金されていた既存行は判別できないため送付済み側へ寄せる）。
-- ============================================================

ALTER TABLE t_invoice
    ADD COLUMN sent_at DATETIME NULL COMMENT '送付済へ遷移した日時（未送付はNULL）';

UPDATE t_invoice
   SET sent_at = COALESCE(updated_at, created_at, CURRENT_TIMESTAMP)
 WHERE status <> '未送付' AND sent_at IS NULL;
