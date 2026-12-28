-- ============================================================
-- V285: 会計の月の締め・期の確定・遅入力印（AC-05 #1569）
--   - t_gl_period_month          法人×月の会計締め状態（排他ロック起点）
--   - t_gl_period_event          締め・解除・期確定・申告日記録の追記専用履歴
--   - t_gl_auto_journal_pending  自動仕訳「止まった一覧」（#1570〜#1572 が投入）
-- ============================================================

CREATE TABLE t_gl_period_month (
    id                        BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id                 VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id           BIGINT       NOT NULL COMMENT '法人ID',
    period_id                 BIGINT       NOT NULL COMMENT '会計期間ID',
    work_month                VARCHAR(7)   NOT NULL COMMENT '対象月（YYYY-MM）',
    status                    VARCHAR(20)  NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN/CLOSED/FINALIZED',
    closed_at                 DATETIME(3)  NULL COMMENT '月締め日時',
    closed_by                 BIGINT       NULL COMMENT '月締め実行者ID',
    bank_diff_override_reason VARCHAR(500) NULL COMMENT '銀行残高差額の上書き理由（#1573用）',
    version                   INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    created_at                DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at                DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_gl_period_month (tenant_id, legal_entity_id, work_month),
    INDEX idx_gl_period_month_period (tenant_id, period_id, work_month),
    CONSTRAINT chk_gl_period_month_status CHECK (status IN ('OPEN', 'CLOSED', 'FINALIZED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='法人×月ごとの会計締め状態';

CREATE TABLE t_gl_period_event (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id       VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id BIGINT       NOT NULL COMMENT '法人ID',
    period_id       BIGINT       NOT NULL COMMENT '会計期間ID',
    work_month      VARCHAR(7)   NULL COMMENT '対象月（期全体のイベントはNULL）',
    event_type      VARCHAR(30)  NOT NULL COMMENT 'MONTH_CLOSE/MONTH_REOPEN/PERIOD_FINALIZE/PERIOD_REOPEN/TAX_FILED_RECORD',
    from_status     VARCHAR(20)  NULL COMMENT '変更前状態',
    to_status       VARCHAR(20)  NOT NULL COMMENT '変更後状態',
    actor_id        BIGINT       NULL COMMENT '実行者ID',
    actor_name      VARCHAR(100) NULL COMMENT '実行者名スナップショット',
    event_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '発生日時',
    reason          VARCHAR(500) NULL COMMENT '理由',
    INDEX idx_gl_period_event_lookup (tenant_id, legal_entity_id, period_id, event_at),
    CONSTRAINT chk_gl_period_event_type CHECK (event_type IN (
        'MONTH_CLOSE', 'MONTH_REOPEN', 'PERIOD_FINALIZE', 'PERIOD_REOPEN', 'TAX_FILED_RECORD'
    ))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='会計締め・再開・期確定の追記専用履歴';

DROP TRIGGER IF EXISTS trg_gl_period_event_no_update;
CREATE TRIGGER trg_gl_period_event_no_update BEFORE UPDATE ON t_gl_period_event
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_period_event is append-only';

DROP TRIGGER IF EXISTS trg_gl_period_event_no_delete;
CREATE TRIGGER trg_gl_period_event_no_delete BEFORE DELETE ON t_gl_period_event
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_period_event is append-only';

CREATE TABLE t_gl_auto_journal_pending (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id       VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id BIGINT       NOT NULL COMMENT '法人ID',
    work_month      VARCHAR(7)   NOT NULL COMMENT '対象月（YYYY-MM）',
    source_type     VARCHAR(40)  NOT NULL COMMENT '業務データ種別',
    source_id       BIGINT       NOT NULL COMMENT '業務データID',
    source_event    VARCHAR(40)  NOT NULL COMMENT 'イベント種別',
    reason_code     VARCHAR(50)  NOT NULL COMMENT '停止理由コード',
    reason_message  VARCHAR(500) NOT NULL COMMENT '停止理由メッセージ',
    status          VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/RESOLVED/IGNORED',
    resolution_note VARCHAR(500) NULL COMMENT '解消メモ',
    resolved_at     DATETIME(3)  NULL COMMENT '解消日時',
    resolved_by     BIGINT       NULL COMMENT '解消者ID',
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_gl_pending_entity_month (tenant_id, legal_entity_id, work_month, status),
    CONSTRAINT chk_gl_pending_status CHECK (status IN ('PENDING', 'RESOLVED', 'IGNORED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='自動仕訳の止まった一覧';
