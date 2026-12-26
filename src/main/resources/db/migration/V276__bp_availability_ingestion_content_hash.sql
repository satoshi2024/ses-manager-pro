-- ===========================================
-- V276: 外部要員在庫メール取込の同一メール二重取込検知（#1447）
-- ===========================================
-- content_hash は貼付本文（正規化後）またはアップロード実体の SHA-256。
-- 一意制約は付けない: 既に二重登録された行がある環境で migration が失敗し
-- 起動できなくなるため。重複の抑止はアプリ側の確認（tenant・法人一致、
-- 却下済みを除く）で行い、既存の二重行はそのまま残して新規取込だけ止める。
ALTER TABLE t_bp_availability_ingestion
  ADD COLUMN content_hash CHAR(64) NULL COMMENT '同一メール二重取込検知用SHA-256(#1447)';

CREATE INDEX idx_bpai_content_hash
  ON t_bp_availability_ingestion (legal_entity_id, content_hash, deleted_flag, status);

-- 既存の貼付行へ回填する。正規化はアプリ側（改行コード統一＋前後空白除去）と同じ規則。
-- MySQL の TRIM は半角空白しか除かないため、Java の String.strip()
-- （Character.isWhitespace の集合: タブ・改行・全角空白 U+3000 等を含む）と
-- 同じ集合を REGEXP_REPLACE で明示して前後を除く。\s は ICU の空白集合が
-- Java と一致しない（U+00A0 等を含む）ため使わない。
-- ファイル取込行は実体バイト列が無いため回填しない（新規アップロード分から検知する）。
UPDATE t_bp_availability_ingestion
   SET content_hash = SHA2(CONCAT('PASTE\n',
       REGEXP_REPLACE(
           REPLACE(REPLACE(extracted_text, '\r\n', '\n'), '\r', '\n'),
           '^[ \\t\\n\\x0B\\f\\r\\x1C-\\x1F\\x{1680}\\x{2000}-\\x{2006}\\x{2008}-\\x{200A}\\x{2028}\\x{2029}\\x{205F}\\x{3000}]+|[ \\t\\n\\x0B\\f\\r\\x1C-\\x1F\\x{1680}\\x{2000}-\\x{2006}\\x{2008}-\\x{200A}\\x{2028}\\x{2029}\\x{205F}\\x{3000}]+$',
           '')), 256)
 WHERE file_ext = 'PASTE' AND extracted_text IS NOT NULL
   AND REGEXP_REPLACE(
           REPLACE(REPLACE(extracted_text, '\r\n', '\n'), '\r', '\n'),
           '^[ \\t\\n\\x0B\\f\\r\\x1C-\\x1F\\x{1680}\\x{2000}-\\x{2006}\\x{2008}-\\x{200A}\\x{2028}\\x{2029}\\x{205F}\\x{3000}]+|[ \\t\\n\\x0B\\f\\r\\x1C-\\x1F\\x{1680}\\x{2000}-\\x{2006}\\x{2008}-\\x{200A}\\x{2028}\\x{2029}\\x{205F}\\x{3000}]+$',
           '') <> '';
