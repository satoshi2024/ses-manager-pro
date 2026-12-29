-- ============================================================
-- V293: 決算整理・決算書スナップショット・個別注記表・消費税集計・次期繰越（AC-12 #1576）
--   - m_gl_setting.outsourcing_display_section（既定 COST_OF_SALES=売上原価）
--   - t_gl_statement（確定決算書スナップショット。追記専用＋trigger 2件）
--   - t_gl_statement_note（個別注記表の編集内容）
--   - t_gl_carry_forward（次期繰越の仮／本ステータスと繰越残高）
-- ============================================================

ALTER TABLE m_gl_setting
    ADD COLUMN outsourcing_display_section VARCHAR(20) NOT NULL DEFAULT 'COST_OF_SALES'
        COMMENT '外注費の表示区分（COST_OF_SALES=売上原価 / SGA=販管費）',
    ADD CONSTRAINT chk_gl_setting_outsourcing_sec
        CHECK (outsourcing_display_section IN ('COST_OF_SALES', 'SGA'));

CREATE TABLE t_gl_statement (
    id                          BIGINT        AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id                   VARCHAR(100)  NOT NULL COMMENT 'テナントID',
    legal_entity_id             BIGINT        NOT NULL COMMENT '法人ID',
    period_id                   BIGINT        NOT NULL COMMENT '会計期間ID',
    version_no                  INT           NOT NULL COMMENT '版番号（1, 2, ...）',
    statement_status            VARCHAR(20)   NOT NULL COMMENT 'SNAPSHOT / FINALIZED',
    outsourcing_display_section VARCHAR(20)   NOT NULL COMMENT '作成時点の外注費表示区分',
    tax_accounting_method       VARCHAR(20)   NOT NULL COMMENT '作成時点の消費税経理方式',
    total_assets                DECIMAL(18,0) NOT NULL COMMENT '資産合計',
    total_liabilities           DECIMAL(18,0) NOT NULL COMMENT '負債合計',
    total_equity                DECIMAL(18,0) NOT NULL COMMENT '純資産合計',
    net_income                  DECIMAL(18,0) NOT NULL COMMENT '当期純利益（赤字は負）',
    operating_income            DECIMAL(18,0) NOT NULL COMMENT '営業利益',
    ordinary_income             DECIMAL(18,0) NOT NULL COMMENT '経常利益',
    bs_json                     LONGTEXT      NOT NULL COMMENT '貸借対照表スナップショットJSON',
    pl_json                     LONGTEXT      NOT NULL COMMENT '損益計算書・販管費内訳スナップショットJSON',
    sce_json                    LONGTEXT      NOT NULL COMMENT '株主資本等変動計算書スナップショットJSON',
    notes_json                  LONGTEXT      NOT NULL COMMENT '個別注記表スナップショットJSON',
    tax_summary_json            LONGTEXT      NULL COMMENT '消費税集計表スナップショットJSON',
    validation_json             LONGTEXT      NOT NULL COMMENT '4つの検証式の結果JSON',
    generated_by                BIGINT        NULL COMMENT '作成者ID',
    generated_by_name           VARCHAR(100)  NULL COMMENT '作成者名スナップショット',
    generated_at                DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    UNIQUE KEY uk_gl_statement_period_ver (tenant_id, legal_entity_id, period_id, version_no),
    INDEX idx_gl_statement_period (tenant_id, legal_entity_id, period_id, generated_at),
    CONSTRAINT chk_gl_stmt_status CHECK (statement_status IN ('SNAPSHOT', 'FINALIZED')),
    CONSTRAINT chk_gl_stmt_ver CHECK (version_no >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='確定決算書スナップショット（追記専用・AC-12 #1576）';

-- t_gl_statement は追記専用。更新・削除を trigger で拒否する。
DROP TRIGGER IF EXISTS trg_gl_statement_no_update;
CREATE TRIGGER trg_gl_statement_no_update BEFORE UPDATE ON t_gl_statement
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_statement is append-only';

DROP TRIGGER IF EXISTS trg_gl_statement_no_delete;
CREATE TRIGGER trg_gl_statement_no_delete BEFORE DELETE ON t_gl_statement
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_statement is append-only';

CREATE TABLE t_gl_statement_note (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id       VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id BIGINT       NOT NULL COMMENT '法人ID',
    period_id       BIGINT       NOT NULL COMMENT '会計期間ID',
    notes_json      LONGTEXT     NOT NULL COMMENT '個別注記表本文JSON',
    updated_by      BIGINT       NULL,
    updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version         INT          NOT NULL DEFAULT 0,
    UNIQUE KEY uk_gl_stmt_note_period (tenant_id, legal_entity_id, period_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='個別注記表（編集用下書き・AC-12 #1576）';

CREATE TABLE t_gl_carry_forward (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id        VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id  BIGINT       NOT NULL COMMENT '法人ID',
    from_period_id   BIGINT       NOT NULL COMMENT '繰越元の会計期間ID',
    to_period_id     BIGINT       NULL COMMENT '繰越先の会計期間ID（未作成時はNULL）',
    is_provisional   TINYINT      NOT NULL DEFAULT 1 COMMENT '1=仮繰越 / 0=確定繰越',
    closing_entry_id BIGINT       NULL COMMENT '損益振替（CARRY_FORWARD）仕訳ID',
    statement_id     BIGINT       NULL COMMENT '確定決算書スナップショットID',
    balances_json    LONGTEXT     NOT NULL COMMENT '繰越時点のBS科目別残高JSON',
    executed_by      BIGINT       NULL,
    executed_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version          INT          NOT NULL DEFAULT 0,
    UNIQUE KEY uk_gl_carry_forward_from (tenant_id, legal_entity_id, from_period_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='会計期間の繰越管理（仮繰越・確定繰越・AC-12 #1576）';

-- 既存法人の初期勘定科目へ未収消費税等（1180）を補完（重複時はスキップ）
INSERT IGNORE INTO m_gl_account (
    tenant_id, legal_entity_id, code, name, name_kana, category, display_section,
    normal_balance, subledger_type, default_tax_code, valid_from, sort_order, enabled, version
)
SELECT DISTINCT a.tenant_id, a.legal_entity_id,
       '1180', '未収消費税等', 'ミシュウショウヒゼイトウ', 'ASSET', 'CURRENT_ASSET',
       'DEBIT', 'NONE', 'OUT_OF_SCOPE', '2000-01-01', 1180, 1, 0
FROM m_gl_account a;

-- 既存法人の初期勘定科目へ未収収益（1135）を補完（未請求売上用、重複時はスキップ）
INSERT IGNORE INTO m_gl_account (
    tenant_id, legal_entity_id, code, name, name_kana, category, display_section,
    normal_balance, subledger_type, default_tax_code, valid_from, sort_order, enabled, version
)
SELECT DISTINCT a.tenant_id, a.legal_entity_id,
       '1135', '未収収益', 'ミシュウシュウエキ', 'ASSET', 'CURRENT_ASSET',
       'DEBIT', 'PARTNER', 'OUT_OF_SCOPE', '2000-01-01', 1135, 1, 0
FROM m_gl_account a;
