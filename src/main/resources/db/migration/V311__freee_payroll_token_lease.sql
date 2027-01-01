-- #1717: 給与・勤怠の接続（t_freee_connection）に、会計接続と同じ
-- トークン更新リースと token_version を追加する。
-- アプリを2台以上で動かしても、同じリフレッシュトークンを同時に使わず、
-- 遅れた台の invalid_grant で有効な接続を再認証必要にしないため。
ALTER TABLE t_freee_connection
    ADD COLUMN token_version INT NOT NULL DEFAULT 1 COMMENT 'トークン更新世代番号（リース獲得・確定CAS・401観測版照合）',
    ADD COLUMN refresh_lease_token VARCHAR(64) NULL COMMENT 'トークン更新排他リースUUID（NULL=非保有）',
    ADD COLUMN refresh_lease_expires_at DATETIME NULL COMMENT 'トークン更新排他リース期限';
