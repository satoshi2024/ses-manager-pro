-- ============================================================
-- V261: ポータル招待の取消・パスワード再設定・利用規約本文（#1200/#1202/#1204）
--
-- 1) t_portal_invitation.cancelled_at: 管理者が招待を取り消した日時。
--    期限切れと区別して一覧・受諾拒否の理由を出せるようにする。
-- 2) t_portal_password_reset: パスワード再設定token（1時間有効・1回限り・
--    SHA-256 hashのみ保存。招待tokenと同じ方式。一回性はDB CASで保証する）。
-- 3) t_portal_terms_version: 利用規約の版ごとの本文（append-only）。
--    従来は版番号だけを system config で上げ、本文はプログラム固定だった。
-- 4) t_portal_terms_consent.terms_body_hash: 同意した本文のSHA-256 hash。
--    「どの利用者がどの本文に同意したか」を版番号だけでなく本文でも残す。
-- ============================================================

ALTER TABLE t_portal_invitation
  ADD COLUMN cancelled_at DATETIME NULL COMMENT '取消日時（管理者が取り消した招待。NULL=未取消）';

CREATE TABLE t_portal_password_reset (
  id            BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
  user_id       BIGINT       NOT NULL COMMENT 'portal user ID',
  token_hash    CHAR(64)     NOT NULL COMMENT '再設定tokenのSHA-256 hash（平文は保存しない）',
  expires_at    DATETIME     NOT NULL COMMENT '有効期限（発行から1時間）',
  used_at       DATETIME     COMMENT '使用日時。NULL=未使用（期限は別途確認）',
  requested_by  VARCHAR(20)  NOT NULL DEFAULT 'SELF' COMMENT '発行経路: SELF（本人申請）/ ADMIN（管理者送信）',
  created_at    DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '作成日時',
  UNIQUE KEY uk_portal_password_reset_token_hash (token_hash),
  INDEX idx_portal_password_reset_user (user_id, used_at, expires_at),
  CONSTRAINT chk_portal_password_reset_requested_by CHECK (requested_by IN ('SELF','ADMIN')),
  CONSTRAINT fk_portal_password_reset_user FOREIGN KEY (user_id) REFERENCES t_portal_user (id)
    ON UPDATE CASCADE ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ポータルパスワード再設定token';

CREATE TABLE t_portal_terms_version (
  id            BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
  version       VARCHAR(50)  NOT NULL COMMENT '利用規約version（数字文字列）',
  body          TEXT         NOT NULL COMMENT '利用規約本文（管理者が画面で編集して発行した版の本文）',
  body_hash     CHAR(64)     NOT NULL COMMENT '本文のSHA-256 hash',
  published_by  BIGINT       COMMENT '発行者（内部sys_user ID。取得できない場合はNULL）',
  published_at  DATETIME     NOT NULL COMMENT '発行日時',
  created_at    DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '作成日時',
  UNIQUE KEY uk_portal_terms_version (version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ポータル利用規約の版と本文（append-only）';

ALTER TABLE t_portal_terms_consent
  ADD COLUMN terms_body_hash CHAR(64) NULL COMMENT '同意した本文のSHA-256 hash（V261以前の同意はNULL）';
