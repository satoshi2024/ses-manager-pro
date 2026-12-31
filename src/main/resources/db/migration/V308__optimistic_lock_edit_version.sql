-- ============================================================
-- V308: 編集画面の楽観ロック版列（#1696）
--   版の確認が無かった編集（提案・メール雛形・職務経歴・フォロー記録・
--   利用者・スキルタグ・外部システムのマスタ）で、後から保存した人が
--   先の人の変更を黙って上書きしないよう version 列を足す。
--   既存行は 0 から始める。画面は開いた時の版を送り、未送信は400、
--   古い版は409（他のユーザーによってデータが更新されました）になる。
-- ============================================================
ALTER TABLE t_proposal
  ADD COLUMN version INT NOT NULL DEFAULT 0 COMMENT '楽観ロック（#1696）';
ALTER TABLE m_email_template
  ADD COLUMN version INT NOT NULL DEFAULT 0 COMMENT '楽観ロック（#1696）';
ALTER TABLE t_engineer_career
  ADD COLUMN version INT NOT NULL DEFAULT 0 COMMENT '楽観ロック（#1696）';
ALTER TABLE t_engineer_followup
  ADD COLUMN version INT NOT NULL DEFAULT 0 COMMENT '楽観ロック（#1696）';
ALTER TABLE sys_user
  ADD COLUMN version INT NOT NULL DEFAULT 0 COMMENT '楽観ロック（#1696）';
ALTER TABLE m_skill_tag
  ADD COLUMN version INT NOT NULL DEFAULT 0 COMMENT '楽観ロック（#1696）';
ALTER TABLE m_external_account_system
  ADD COLUMN version INT NOT NULL DEFAULT 0 COMMENT '楽観ロック（#1696）';
