-- ============================================================
-- V303: 仕訳の即時確定の依頼番号（GL-R16 #1646）
--   画面が作った番号を先に取り、同じ番号の計上を 1 回だけにする（ダブルクリック・再送の二重計上の防止）。
--   番号と仕訳の ID だけを持ち、摘要・取引先などの個人情報は入れない。
-- ============================================================

CREATE TABLE t_gl_direct_post_request (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id        VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id  BIGINT       NOT NULL COMMENT '法人ID',
    request_key      VARCHAR(64)  NOT NULL COMMENT '画面が作る依頼番号（UUID）',
    entry_id         BIGINT       NULL COMMENT '計上した仕訳のID',
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    UNIQUE KEY uk_gl_direct_post_request (tenant_id, legal_entity_id, request_key),
    CONSTRAINT fk_gl_direct_post_entry FOREIGN KEY (entry_id) REFERENCES t_gl_entry(id)
        ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='仕訳の即時確定の依頼番号（二重送信の防止・GL-R16 #1646）';
