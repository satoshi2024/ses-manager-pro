-- ===========================================
-- V308: BP空き要員取込の楽観ロック用 version（#1694）
-- ===========================================
-- レビューの一時保存は parsed_json を丸ごと書くため、version が無いと
-- 後の一時保存が先の人の修正を全部消していた。案件・スキルシート取込と
-- 同じく version を持ち、画面が開いた時の値を条件に CAS する。
-- 既存行は 0 から始める。
ALTER TABLE t_bp_availability_ingestion
  ADD COLUMN version INT NOT NULL DEFAULT 0 COMMENT '楽観ロックバージョン(#1694)';
