-- #1196: 検収を提出した社内利用者を記録する。
-- 顧客ポータルで検収・差戻しされた時、担当営業と提出者へ社内通知を出すための宛先。
-- 既存行は作成者（created_by）で補う（提出時に行が作られる運用のため近似）。
ALTER TABLE t_acceptance ADD COLUMN submitted_by BIGINT NULL COMMENT '提出した社内利用者ID';

UPDATE t_acceptance
SET submitted_by = created_by
WHERE submitted_by IS NULL AND submitted_at IS NOT NULL AND created_by IS NOT NULL;
