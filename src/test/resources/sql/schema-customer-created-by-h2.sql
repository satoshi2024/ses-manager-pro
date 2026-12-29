-- V292（#1599）の H2 変種: 顧客の登録者
ALTER TABLE m_customer ADD COLUMN IF NOT EXISTS created_by BIGINT;
CREATE INDEX IF NOT EXISTS idx_customer_created_by ON m_customer (created_by);
