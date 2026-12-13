-- ============================================================
-- V214: 管理レポート配布時に確認したプレビューを別列へ保存し、生成時プレビューを保持する
-- ============================================================

ALTER TABLE t_report_run
    ADD COLUMN confirmed_preview_hash VARCHAR(128) NULL COMMENT '配布時に確認したプレビューHash',
    ADD COLUMN confirmed_recipient_snapshot_json JSON NULL COMMENT '配布時に確認したプレビューJSON';
