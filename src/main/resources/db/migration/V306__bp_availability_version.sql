-- ===========================================
-- V306: 外部要員在庫の楽観ロック用 version（#1690）
-- ===========================================
-- 編集と要員化が重なると、後の全列更新が先の結果（promoted_engineer_id・
-- 状態・編集内容）を消していた。編集は画面が開いた時の version を条件に
-- CAS し、要員化は行ロック＋promoted_engineer_id IS NULL 条件で更新する。
-- 既存行は 0 から始める。
ALTER TABLE t_bp_availability
  ADD COLUMN version INT NOT NULL DEFAULT 0 COMMENT '楽観ロックバージョン(#1690)';
