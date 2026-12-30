-- ============================================================
-- V301: 正式帳簿の切り替え確認表と切り替え・戻しの記録（AC-10 #1574 切り替え部分・段8）
--   - t_gl_ledger_switch  法人×第1期ごとの切り替え状態（PREPARING / SWITCHED / REVERTED）
--   - t_gl_switch_check   確認表の手動項目のチェック（自動項目は保存せず、都度実データで判定する）
--   - t_gl_switch_event   チェック・切り替え・戻しの追記専用履歴（監査用）
-- 第1期は freee が正式な帳簿で、本システムは控え。全項目が揃った時点で切り替え、
-- 以後は本システムが正式な帳簿になる。戻しは理由必須で、履歴は消さない。
-- ============================================================

CREATE TABLE t_gl_ledger_switch (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id        VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id  BIGINT       NOT NULL COMMENT '法人ID',
    period_id        BIGINT       NOT NULL COMMENT '切り替え対象の会計期間ID（第1期）',
    status           VARCHAR(20)  NOT NULL DEFAULT 'PREPARING' COMMENT 'PREPARING / SWITCHED / REVERTED',
    switched_at      DATETIME(3)  NULL COMMENT '切り替えた日時（戻した後も直近の値を残す）',
    switched_by      BIGINT       NULL COMMENT '切り替えた人のID',
    reverted_at      DATETIME(3)  NULL COMMENT '戻した日時',
    reverted_by      BIGINT       NULL COMMENT '戻した人のID',
    revert_reason    VARCHAR(1000) NULL COMMENT '戻した理由（自由記述）',
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    version          INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    UNIQUE KEY uk_gl_ledger_switch_period (tenant_id, legal_entity_id, period_id),
    CONSTRAINT chk_gl_ledger_switch_status CHECK (status IN ('PREPARING', 'SWITCHED', 'REVERTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='正式帳簿の切り替え状態（法人×第1期・AC-10 #1574）';

CREATE TABLE t_gl_switch_check (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    switch_id        BIGINT       NOT NULL COMMENT '切り替え記録ID',
    tenant_id        VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id  BIGINT       NOT NULL COMMENT '法人ID',
    item_key         VARCHAR(50)  NOT NULL COMMENT '確認項目キー（手動項目のみ保存する）',
    done_flag        TINYINT      NOT NULL DEFAULT 0 COMMENT '1=確認済み / 0=未確認',
    done_at          DATETIME(3)  NULL COMMENT '確認した日時',
    done_by          BIGINT       NULL COMMENT '確認した人のID',
    note             VARCHAR(1000) NULL COMMENT 'メモ（自由記述）',
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    version          INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    UNIQUE KEY uk_gl_switch_check_item (switch_id, item_key),
    INDEX idx_gl_switch_check_scope (tenant_id, legal_entity_id, switch_id),
    CONSTRAINT fk_gl_switch_check_switch FOREIGN KEY (switch_id) REFERENCES t_gl_ledger_switch(id)
        ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_gl_switch_check_done CHECK (done_flag IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='切り替え確認表の手動項目（AC-10 #1574）';

CREATE TABLE t_gl_switch_event (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    switch_id        BIGINT       NOT NULL COMMENT '切り替え記録ID',
    tenant_id        VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id  BIGINT       NOT NULL COMMENT '法人ID',
    event_type       VARCHAR(20)  NOT NULL COMMENT 'CHECK / SWITCH / REVERT',
    item_key         VARCHAR(50)  NULL COMMENT 'CHECK のときの確認項目キー',
    detail           VARCHAR(1000) NULL COMMENT '詳細（戻し理由・メモ等。自由記述）',
    actor_id         BIGINT       NULL COMMENT '操作した人のID',
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    INDEX idx_gl_switch_event_switch (switch_id, id),
    INDEX idx_gl_switch_event_scope (tenant_id, legal_entity_id, id),
    CONSTRAINT fk_gl_switch_event_switch FOREIGN KEY (switch_id) REFERENCES t_gl_ledger_switch(id)
        ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_gl_switch_event_type CHECK (event_type IN ('CHECK', 'SWITCH', 'REVERT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='切り替え確認・切り替え・戻しの履歴（追記専用・AC-10 #1574）';

DROP TRIGGER IF EXISTS trg_gl_switch_event_no_update;
CREATE TRIGGER trg_gl_switch_event_no_update BEFORE UPDATE ON t_gl_switch_event
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_switch_event is append-only';

DROP TRIGGER IF EXISTS trg_gl_switch_event_no_delete;
CREATE TRIGGER trg_gl_switch_event_no_delete BEFORE DELETE ON t_gl_switch_event
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_switch_event is append-only';

-- 理由・メモの自由記述に個人名が入り得るため、個人情報の catalog に登録する（V298 と同じ扱い）
INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'GL_LEDGER_SWITCH', 'DB_COLUMN', 't_gl_ledger_switch', NULL, 'UNKNOWN', 'pii-inventory.md#DB-194'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'GL_LEDGER_SWITCH');

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'GL_SWITCH_CHECK', 'DB_COLUMN', 't_gl_switch_check', NULL, 'UNKNOWN', 'pii-inventory.md#DB-195'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'GL_SWITCH_CHECK');

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'GL_SWITCH_EVENT', 'DB_COLUMN', 't_gl_switch_event', NULL, 'UNKNOWN', 'pii-inventory.md#DB-196'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'GL_SWITCH_EVENT');
