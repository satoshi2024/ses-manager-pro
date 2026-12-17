-- V224（#697）: t_engineer.resigned_at（退社日、NULLは在籍）の H2 変種。
-- 資格番号の保存期限の破棄（#698）が起算日に使うため、#697 の統合前から列を用意する。
ALTER TABLE t_engineer ADD COLUMN IF NOT EXISTS resigned_at DATE;
