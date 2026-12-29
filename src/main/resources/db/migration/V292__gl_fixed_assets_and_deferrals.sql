-- ============================================================
-- V292: 固定資産台帳・減価償却率表・前払費用・繰延資産（AC-11 #1575）
--   - m_gl_setting.depreciation_posting_frequency（既定 YEAR_END）
--   - m_gl_depreciation_rate（耐用年数省令 別表第八・別表第十 2〜100年 全99行）
--   - t_fixed_asset（固定資産・繰延資産台帳）
--   - t_fixed_asset_depreciation（期・月・除売却ごとの償却記録）
--   - t_deferral_schedule / t_deferral_schedule_line（前払費用スケジュール）
-- ============================================================

ALTER TABLE m_gl_setting
    ADD COLUMN depreciation_posting_frequency VARCHAR(20) NOT NULL DEFAULT 'YEAR_END'
        COMMENT '償却実行頻度（YEAR_END=期末一括 / MONTHLY=毎月見積）',
    ADD CONSTRAINT chk_gl_setting_depr_freq
        CHECK (depreciation_posting_frequency IN ('YEAR_END', 'MONTHLY'));

-- 耐用年数省令（昭和40年大蔵省令第15号）別表第八（定額法）・別表第十（200%定率法）
-- e-Gov 法令API（340M50000040015）原文 XML 照合済（2026-12-29）
CREATE TABLE m_gl_depreciation_rate (
    useful_life          INT          PRIMARY KEY COMMENT '耐用年数（年、2〜100）',
    sl_rate              DECIMAL(6,3) NOT NULL COMMENT '定額法の償却率（別表第八）',
    db200_rate           DECIMAL(6,3) NOT NULL COMMENT '200%定率法の償却率（別表第十）',
    db200_revised_rate   DECIMAL(6,3) NULL COMMENT '200%定率法の改定償却率（別表第十、2年はなし）',
    db200_guarantee_rate DECIMAL(7,5) NULL COMMENT '200%定率法の保証率（別表第十、2年はなし）',
    CONSTRAINT chk_gl_depr_rate_life CHECK (useful_life BETWEEN 2 AND 100)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='減価償却資産の償却率表（別表第八・別表第十）';

INSERT INTO m_gl_depreciation_rate (useful_life, sl_rate, db200_rate, db200_revised_rate, db200_guarantee_rate) VALUES
    (2,   0.500, 1.000, NULL,  NULL),
    (3,   0.334, 0.667, 1.000, 0.11089),
    (4,   0.250, 0.500, 1.000, 0.12499),
    (5,   0.200, 0.400, 0.500, 0.10800),
    (6,   0.167, 0.333, 0.334, 0.09911),
    (7,   0.143, 0.286, 0.334, 0.08680),
    (8,   0.125, 0.250, 0.334, 0.07909),
    (9,   0.112, 0.222, 0.250, 0.07126),
    (10,  0.100, 0.200, 0.250, 0.06552),
    (11,  0.091, 0.182, 0.200, 0.05992),
    (12,  0.084, 0.167, 0.200, 0.05566),
    (13,  0.077, 0.154, 0.167, 0.05180),
    (14,  0.072, 0.143, 0.167, 0.04854),
    (15,  0.067, 0.133, 0.143, 0.04565),
    (16,  0.063, 0.125, 0.143, 0.04294),
    (17,  0.059, 0.118, 0.125, 0.04038),
    (18,  0.056, 0.111, 0.112, 0.03884),
    (19,  0.053, 0.105, 0.112, 0.03693),
    (20,  0.050, 0.100, 0.112, 0.03486),
    (21,  0.048, 0.095, 0.100, 0.03335),
    (22,  0.046, 0.091, 0.100, 0.03182),
    (23,  0.044, 0.087, 0.091, 0.03052),
    (24,  0.042, 0.083, 0.084, 0.02969),
    (25,  0.040, 0.080, 0.084, 0.02841),
    (26,  0.039, 0.077, 0.084, 0.02716),
    (27,  0.038, 0.074, 0.077, 0.02624),
    (28,  0.036, 0.071, 0.072, 0.02568),
    (29,  0.035, 0.069, 0.072, 0.02463),
    (30,  0.034, 0.067, 0.072, 0.02366),
    (31,  0.033, 0.065, 0.067, 0.02286),
    (32,  0.032, 0.063, 0.067, 0.02216),
    (33,  0.031, 0.061, 0.063, 0.02161),
    (34,  0.030, 0.059, 0.063, 0.02097),
    (35,  0.029, 0.057, 0.059, 0.02051),
    (36,  0.028, 0.056, 0.059, 0.01974),
    (37,  0.028, 0.054, 0.056, 0.01950),
    (38,  0.027, 0.053, 0.056, 0.01882),
    (39,  0.026, 0.051, 0.053, 0.01860),
    (40,  0.025, 0.050, 0.053, 0.01791),
    (41,  0.025, 0.049, 0.050, 0.01741),
    (42,  0.024, 0.048, 0.050, 0.01694),
    (43,  0.024, 0.047, 0.048, 0.01664),
    (44,  0.023, 0.045, 0.046, 0.01664),
    (45,  0.023, 0.044, 0.046, 0.01634),
    (46,  0.022, 0.043, 0.044, 0.01601),
    (47,  0.022, 0.043, 0.044, 0.01532),
    (48,  0.021, 0.042, 0.044, 0.01499),
    (49,  0.021, 0.041, 0.042, 0.01475),
    (50,  0.020, 0.040, 0.042, 0.01440),
    (51,  0.020, 0.039, 0.040, 0.01422),
    (52,  0.020, 0.038, 0.039, 0.01422),
    (53,  0.019, 0.038, 0.039, 0.01370),
    (54,  0.019, 0.037, 0.038, 0.01370),
    (55,  0.019, 0.036, 0.038, 0.01337),
    (56,  0.018, 0.036, 0.038, 0.01288),
    (57,  0.018, 0.035, 0.036, 0.01281),
    (58,  0.018, 0.034, 0.035, 0.01281),
    (59,  0.017, 0.034, 0.035, 0.01240),
    (60,  0.017, 0.033, 0.034, 0.01240),
    (61,  0.017, 0.033, 0.034, 0.01201),
    (62,  0.017, 0.032, 0.033, 0.01201),
    (63,  0.016, 0.032, 0.033, 0.01165),
    (64,  0.016, 0.031, 0.032, 0.01165),
    (65,  0.016, 0.031, 0.032, 0.01130),
    (66,  0.016, 0.030, 0.031, 0.01130),
    (67,  0.015, 0.030, 0.031, 0.01097),
    (68,  0.015, 0.029, 0.030, 0.01097),
    (69,  0.015, 0.029, 0.030, 0.01065),
    (70,  0.015, 0.029, 0.030, 0.01034),
    (71,  0.015, 0.028, 0.029, 0.01034),
    (72,  0.014, 0.028, 0.029, 0.01006),
    (73,  0.014, 0.027, 0.027, 0.01063),
    (74,  0.014, 0.027, 0.027, 0.01035),
    (75,  0.014, 0.027, 0.027, 0.01007),
    (76,  0.014, 0.026, 0.027, 0.00980),
    (77,  0.013, 0.026, 0.027, 0.00954),
    (78,  0.013, 0.026, 0.027, 0.00929),
    (79,  0.013, 0.025, 0.026, 0.00929),
    (80,  0.013, 0.025, 0.026, 0.00907),
    (81,  0.013, 0.025, 0.026, 0.00884),
    (82,  0.013, 0.024, 0.024, 0.00929),
    (83,  0.013, 0.024, 0.024, 0.00907),
    (84,  0.012, 0.024, 0.024, 0.00885),
    (85,  0.012, 0.024, 0.024, 0.00864),
    (86,  0.012, 0.023, 0.023, 0.00885),
    (87,  0.012, 0.023, 0.023, 0.00864),
    (88,  0.012, 0.023, 0.023, 0.00844),
    (89,  0.012, 0.022, 0.022, 0.00863),
    (90,  0.012, 0.022, 0.022, 0.00844),
    (91,  0.011, 0.022, 0.022, 0.00825),
    (92,  0.011, 0.022, 0.022, 0.00807),
    (93,  0.011, 0.022, 0.022, 0.00790),
    (94,  0.011, 0.021, 0.021, 0.00807),
    (95,  0.011, 0.021, 0.021, 0.00790),
    (96,  0.011, 0.021, 0.021, 0.00773),
    (97,  0.011, 0.021, 0.021, 0.00757),
    (98,  0.011, 0.020, 0.020, 0.00773),
    (99,  0.011, 0.020, 0.020, 0.00757),
    (100, 0.010, 0.020, 0.020, 0.00742);

CREATE TABLE t_fixed_asset (
    id                     BIGINT        AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id              VARCHAR(100)  NOT NULL COMMENT 'テナントID',
    legal_entity_id        BIGINT        NOT NULL COMMENT '法人ID',
    asset_code             VARCHAR(40)   NOT NULL COMMENT '資産管理番号',
    name                   VARCHAR(200)  NOT NULL COMMENT '資産名',
    asset_kind             VARCHAR(20)   NOT NULL COMMENT 'TANGIBLE/INTANGIBLE/DEFERRED',
    asset_category         VARCHAR(30)   NOT NULL COMMENT 'TOOLS_EQUIPMENT/SOFTWARE/FACILITIES/FOUNDING_COST/OPENING_COST/OTHER',
    acquisition_date       DATE          NOT NULL COMMENT '取得日（支出日）',
    in_service_date        DATE          NOT NULL COMMENT '事業供用開始日',
    acquisition_cost       DECIMAL(18,0) NOT NULL COMMENT '取得価額（経理方式に合わせて税抜/税込の整数円）',
    account_id             BIGINT        NOT NULL COMMENT '資産勘定科目ID',
    accum_depr_account_id  BIGINT        NULL COMMENT '減価償却累計額勘定科目ID（間接法）',
    expense_account_id     BIGINT        NOT NULL COMMENT '償却費勘定科目ID',
    depreciation_treatment VARCHAR(30)   NOT NULL COMMENT 'NORMAL/LUMP_SUM_3Y/SME_IMMEDIATE/EXPENSE/DEFERRED_ARBITRARY',
    depreciation_method    VARCHAR(30)   NOT NULL COMMENT 'DECLINING_BALANCE_200/STRAIGHT_LINE/LUMP_SUM_3Y/IMMEDIATE/ARBITRARY',
    useful_life_years      INT           NULL COMMENT '法定耐用年数（通常償却時）',
    deferred_amort_years   INT           NULL DEFAULT 5 COMMENT '繰延資産の参考償却年数（既定5年）',
    residual_value         DECIMAL(18,0) NOT NULL DEFAULT 1 COMMENT '備忘価額（有形通常=1、無形・一括・繰延・特例=0）',
    posting_mode           VARCHAR(20)   NOT NULL DEFAULT 'INDIRECT' COMMENT 'INDIRECT=間接法 / DIRECT=直接法',
    location               VARCHAR(200)  NULL COMMENT '設置場所・拠点',
    m_asset_id             BIGINT        NULL COMMENT '備品管理マスタ（m_asset）ID（任意連携）',
    acquisition_entry_id   BIGINT        NULL COMMENT '取得仕訳ID（任意連携）',
    status                 VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/FULLY_DEPRECIATED/RETIRED/SOLD',
    disposal_date          DATE          NULL COMMENT '除却・売却日',
    disposal_type          VARCHAR(20)   NULL COMMENT 'RETIREMENT/SALE',
    sale_price_excl_tax    DECIMAL(18,0) NULL COMMENT '売却価格（税抜整数円）',
    sale_tax_code          VARCHAR(40)   NULL COMMENT '売却時の税区分コード',
    sale_tax_amount        DECIMAL(18,0) NULL COMMENT '売却時の消費税額（整数円）',
    disposal_draft_id      BIGINT        NULL COMMENT '除却・売却仕訳下書きID',
    disposal_entry_id      BIGINT        NULL COMMENT '除却・売却確定仕訳ID',
    disposal_note          VARCHAR(500)  NULL COMMENT '除却・売却備考',
    note                   VARCHAR(500)  NULL COMMENT '備考',
    created_by             BIGINT        NULL,
    created_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by             BIGINT        NULL,
    updated_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version                INT           NOT NULL DEFAULT 0,
    deleted_flag           TINYINT       NOT NULL DEFAULT 0,
    UNIQUE KEY uk_fixed_asset_code (tenant_id, legal_entity_id, asset_code),
    INDEX idx_fixed_asset_entity_status (tenant_id, legal_entity_id, deleted_flag, status),
    INDEX idx_fixed_asset_masset (tenant_id, m_asset_id),
    CONSTRAINT chk_fa_kind CHECK (asset_kind IN ('TANGIBLE', 'INTANGIBLE', 'DEFERRED')),
    CONSTRAINT chk_fa_treatment CHECK (depreciation_treatment IN ('NORMAL', 'LUMP_SUM_3Y', 'SME_IMMEDIATE', 'EXPENSE', 'DEFERRED_ARBITRARY')),
    CONSTRAINT chk_fa_method CHECK (depreciation_method IN ('DECLINING_BALANCE_200', 'STRAIGHT_LINE', 'LUMP_SUM_3Y', 'IMMEDIATE', 'ARBITRARY')),
    CONSTRAINT chk_fa_posting_mode CHECK (posting_mode IN ('INDIRECT', 'DIRECT')),
    CONSTRAINT chk_fa_status CHECK (status IN ('ACTIVE', 'FULLY_DEPRECIATED', 'RETIRED', 'SOLD')),
    CONSTRAINT chk_fa_cost CHECK (acquisition_cost > 0),
    CONSTRAINT chk_fa_dates CHECK (in_service_date >= acquisition_date),
    CONSTRAINT chk_fa_residual CHECK (residual_value >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='固定資産・繰延資産台帳（AC-11 #1575）';

CREATE TABLE t_fixed_asset_depreciation (
    id                      BIGINT        AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id               VARCHAR(100)  NOT NULL COMMENT 'テナントID',
    legal_entity_id         BIGINT        NOT NULL COMMENT '法人ID',
    fixed_asset_id          BIGINT        NOT NULL COMMENT '固定資産ID',
    period_id               BIGINT        NOT NULL COMMENT '会計期間ID',
    run_scope               VARCHAR(20)   NOT NULL DEFAULT 'YEAR_END' COMMENT 'YEAR_END/MONTHLY/DISPOSAL',
    target_month_key        VARCHAR(20)   NOT NULL COMMENT 'YEAR_END / YYYY-MM / DISPOSAL',
    opening_book_value      DECIMAL(18,0) NOT NULL COMMENT '期首（実行前）帳簿価額',
    depreciation_limit      DECIMAL(18,0) NOT NULL COMMENT '償却限度額（任意償却時は期首残高）',
    depreciation_amount     DECIMAL(18,0) NOT NULL COMMENT '当期計上償却費',
    closing_book_value      DECIMAL(18,0) NOT NULL COMMENT '期末（実行後）帳簿価額',
    revised_acquisition_cost DECIMAL(18,0) NULL COMMENT '改定取得価額（定率法切替後）',
    revised_rate_applied    TINYINT       NOT NULL DEFAULT 0 COMMENT '1=改定償却率適用済',
    period_months           INT           NOT NULL COMMENT '事業年度の月数',
    used_months             INT           NOT NULL COMMENT '当期供用月数',
    applied_rate            DECIMAL(8,5)  NULL COMMENT '適用償却率',
    draft_id                BIGINT        NULL COMMENT '作成した下書きID',
    entry_id                BIGINT        NULL COMMENT '確定した仕訳ID',
    status                  VARCHAR(20)   NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/POSTED/REVERSED',
    created_by              BIGINT        NULL,
    created_at              DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at              DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version                 INT           NOT NULL DEFAULT 0,
    UNIQUE KEY uk_fa_depr_once (tenant_id, fixed_asset_id, period_id, run_scope, target_month_key),
    INDEX idx_fa_depr_period (tenant_id, legal_entity_id, period_id, status),
    INDEX idx_fa_depr_draft (tenant_id, draft_id),
    INDEX idx_fa_depr_entry (tenant_id, entry_id),
    CONSTRAINT fk_fa_depr_asset FOREIGN KEY (fixed_asset_id) REFERENCES t_fixed_asset(id)
        ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_fa_depr_scope CHECK (run_scope IN ('YEAR_END', 'MONTHLY', 'DISPOSAL')),
    CONSTRAINT chk_fa_depr_status CHECK (status IN ('DRAFT', 'POSTED', 'REVERSED')),
    CONSTRAINT chk_fa_depr_amount CHECK (depreciation_amount >= 0),
    CONSTRAINT chk_fa_depr_closing CHECK (closing_book_value >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='固定資産・繰延資産の償却履歴（AC-11 #1575）';

CREATE TABLE t_deferral_schedule (
    id                      BIGINT        AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id               VARCHAR(100)  NOT NULL COMMENT 'テナントID',
    legal_entity_id         BIGINT        NOT NULL COMMENT '法人ID',
    name                    VARCHAR(200)  NOT NULL COMMENT '契約・費用名称（例: 年払保険料）',
    source_entry_id         BIGINT        NULL COMMENT '元仕訳ID（任意連携）',
    prepaid_account_id      BIGINT        NOT NULL COMMENT '前払費用科目ID（1140）',
    expense_account_id      BIGINT        NOT NULL COMMENT '費用科目ID（保険料・家賃等）',
    total_amount            DECIMAL(18,0) NOT NULL COMMENT '総額（整数円）',
    start_month             VARCHAR(7)    NOT NULL COMMENT '開始月（YYYY-MM）',
    end_month               VARCHAR(7)    NOT NULL COMMENT '終了月（YYYY-MM）',
    payment_date            DATE          NULL COMMENT '支払日（短期前払費用1年以内判定用）',
    short_term_expense_flag TINYINT       NOT NULL DEFAULT 0 COMMENT '1=短期前払費用として支払時費用処理（No.5380）',
    contract_group_key      VARCHAR(100)  NULL COMMENT '継続性確認用の契約グループキー',
    consistency_warning_note VARCHAR(500) NULL COMMENT '前期と扱いが異なる場合の注意内容',
    status                  VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/COMPLETED/CANCELLED',
    note                    VARCHAR(500)  NULL COMMENT '備考',
    created_by              BIGINT        NULL,
    created_at              DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by              BIGINT        NULL,
    updated_at              DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    version                 INT           NOT NULL DEFAULT 0,
    deleted_flag            TINYINT       NOT NULL DEFAULT 0,
    INDEX idx_deferral_entity (tenant_id, legal_entity_id, deleted_flag, status),
    INDEX idx_deferral_group (tenant_id, legal_entity_id, contract_group_key),
    CONSTRAINT chk_deferral_amount CHECK (total_amount > 0),
    CONSTRAINT chk_deferral_status CHECK (status IN ('ACTIVE', 'COMPLETED', 'CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='前払費用スケジュール（AC-11 #1575）';

CREATE TABLE t_deferral_schedule_line (
    id              BIGINT        AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id       VARCHAR(100)  NOT NULL COMMENT 'テナントID',
    schedule_id     BIGINT        NOT NULL COMMENT 'スケジュールID',
    work_month      VARCHAR(7)    NOT NULL COMMENT '振替対象月（YYYY-MM）',
    amount          DECIMAL(18,0) NOT NULL COMMENT '月次振替額（整数円）',
    remaining_after DECIMAL(18,0) NOT NULL COMMENT '振替後残高（最終月は0）',
    draft_id        BIGINT        NULL COMMENT '作成した下書きID',
    entry_id        BIGINT        NULL COMMENT '確定仕訳ID',
    status          VARCHAR(20)   NOT NULL DEFAULT 'PLANNED' COMMENT 'PLANNED/DRAFT/POSTED/SKIPPED',
    created_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_deferral_line_month (schedule_id, work_month),
    INDEX idx_deferral_line_month (tenant_id, work_month, status),
    INDEX idx_deferral_line_draft (tenant_id, draft_id),
    INDEX idx_deferral_line_entry (tenant_id, entry_id),
    CONSTRAINT fk_deferral_line_sched FOREIGN KEY (schedule_id) REFERENCES t_deferral_schedule(id)
        ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT chk_deferral_line_status CHECK (status IN ('PLANNED', 'DRAFT', 'POSTED', 'SKIPPED')),
    CONSTRAINT chk_deferral_line_amt CHECK (amount >= 0),
    CONSTRAINT chk_deferral_line_rem CHECK (remaining_after >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='前払費用の月次振替明細（AC-11 #1575）';

-- 既存法人の初期勘定科目へ固定資産除売却科目（7210/7310/7320）を補完（重複時はスキップ）
INSERT IGNORE INTO m_gl_account (
    tenant_id, legal_entity_id, code, name, name_kana, category, display_section,
    normal_balance, subledger_type, default_tax_code, valid_from, sort_order, enabled, version
)
SELECT DISTINCT a.tenant_id, a.legal_entity_id,
       v.code, v.name, v.name_kana, v.category, v.display_section,
       v.normal_balance, 'FIXED_ASSET', 'OUT_OF_SCOPE', '2000-01-01', v.sort_order, 1, 0
FROM m_gl_account a
CROSS JOIN (
    SELECT '7210' AS code, '固定資産売却益' AS name, 'コテイシサンバイキャクエキ' AS name_kana, 'REVENUE' AS category, 'EXTRAORDINARY_INCOME' AS display_section, 'CREDIT' AS normal_balance, 7210 AS sort_order
    UNION ALL SELECT '7310', '固定資産除却損', 'コテイシサンジョキャクソン', 'EXPENSE', 'EXTRAORDINARY_EXPENSE', 'DEBIT', 7310
    UNION ALL SELECT '7320', '固定資産売却損', 'コテイシサンバイキャクソン', 'EXPENSE', 'EXTRAORDINARY_EXPENSE', 'DEBIT', 7320
) v;
