-- ============================================================
-- V283: 会計帳簿（AC-02 #1566）の土台
--   - m_gl_setting        会計設定（法人×適用開始日）
--   - t_gl_period         会計期間（法人×期番号、短期間の第1期を許容）
--   - m_gl_account        勘定科目（法人ごと）
--   - m_gl_tax_code       日付つき税区分（経過措置・飲食料品1%に対応）
--   - m_gl_master_history マスタ変更履歴（追記専用＋trigger）
--   - メニュー・ロール・権限グループ（gl-viewer）
-- ============================================================

CREATE TABLE m_gl_setting (
    id                           BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id                    VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id              BIGINT       NOT NULL COMMENT '法人ID（m_organization_unit.legal_entity_id）',
    effective_from               DATE         NOT NULL COMMENT '適用開始日',
    bookkeeping_start_date       DATE         NOT NULL COMMENT '記帳開始日',
    tax_accounting_method        VARCHAR(20)  NOT NULL COMMENT '経理方式（EXCLUSIVE=税抜 / INCLUSIVE=税込）',
    tax_payer_type               VARCHAR(20)  NOT NULL COMMENT '事業者区分（TAXABLE=課税 / EXEMPT=免税）',
    tax_calculation_method       VARCHAR(20)  NOT NULL DEFAULT 'GENERAL' COMMENT '消費税計算方式（GENERAL=一般課税のみ）',
    tax_rounding_mode            VARCHAR(10)  NOT NULL DEFAULT 'DOWN' COMMENT '端数処理（DOWN/HALF_UP/UP）',
    normal_business_cycle_months TINYINT      NOT NULL DEFAULT 2 COMMENT '通常業務処理サイクル（月、1〜2）',
    normal_business_cycle_days   INT          NULL COMMENT '通常業務処理サイクル（日、任意指定。上限60）',
    created_by                   BIGINT       NULL COMMENT '作成者',
    created_at                   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_by                   BIGINT       NULL COMMENT '更新者',
    updated_at                   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    version                      INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    UNIQUE KEY uk_gl_setting_entity_from (tenant_id, legal_entity_id, effective_from),
    INDEX idx_gl_setting_entity_lookup (tenant_id, legal_entity_id, effective_from DESC),
    CONSTRAINT chk_gl_setting_tax_method CHECK (tax_accounting_method IN ('EXCLUSIVE', 'INCLUSIVE')),
    CONSTRAINT chk_gl_setting_tax_payer CHECK (tax_payer_type IN ('TAXABLE', 'EXEMPT')),
    CONSTRAINT chk_gl_setting_exempt_inclusive CHECK (NOT (tax_payer_type = 'EXEMPT' AND tax_accounting_method = 'EXCLUSIVE')),
    CONSTRAINT chk_gl_setting_calc_general CHECK (tax_calculation_method = 'GENERAL'),
    CONSTRAINT chk_gl_setting_rounding CHECK (tax_rounding_mode IN ('DOWN', 'HALF_UP', 'UP')),
    CONSTRAINT chk_gl_setting_cycle_months CHECK (normal_business_cycle_months BETWEEN 1 AND 2),
    CONSTRAINT chk_gl_setting_cycle_days CHECK (normal_business_cycle_days IS NULL OR normal_business_cycle_days BETWEEN 1 AND 60)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='会計帳簿の設定（法人×適用開始日）';

CREATE TABLE t_gl_period (
    id                    BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id             VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id       BIGINT       NOT NULL COMMENT '法人ID',
    period_number         INT          NOT NULL COMMENT '期番号（1, 2, ...）',
    name                  VARCHAR(100) NOT NULL COMMENT '期名称（例: 第1期）',
    start_date            DATE         NOT NULL COMMENT '期首日',
    end_date              DATE         NOT NULL COMMENT '期末日',
    status                VARCHAR(20)  NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN / CLOSED / FINALIZED',
    finalized_at          DATETIME(3)  NULL COMMENT '期確定日時',
    finalized_by          BIGINT       NULL COMMENT '期確定実行者',
    tax_filed_date        DATE         NULL COMMENT '確定申告提出日（記録後は再開不可）',
    tax_filed_recorded_at DATETIME(3)  NULL COMMENT '申告日記録日時',
    tax_filed_recorded_by BIGINT       NULL COMMENT '申告日記録者',
    created_by            BIGINT       NULL COMMENT '作成者',
    created_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_by            BIGINT       NULL COMMENT '更新者',
    updated_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    version               INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    UNIQUE KEY uk_gl_period_entity_num (tenant_id, legal_entity_id, period_number),
    INDEX idx_gl_period_entity_dates (tenant_id, legal_entity_id, start_date, end_date),
    CONSTRAINT chk_gl_period_dates CHECK (end_date >= start_date),
    CONSTRAINT chk_gl_period_number CHECK (period_number >= 1),
    CONSTRAINT chk_gl_period_status CHECK (status IN ('OPEN', 'CLOSED', 'FINALIZED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='会計期間（法人×期番号）';

CREATE TABLE m_gl_account (
    id                    BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id             VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id       BIGINT       NOT NULL COMMENT '法人ID',
    code                  VARCHAR(20)  NOT NULL COMMENT '勘定科目コード',
    name                  VARCHAR(100) NOT NULL COMMENT '勘定科目名',
    name_kana             VARCHAR(100) NULL COMMENT 'カナ名称（検索用）',
    category              VARCHAR(20)  NOT NULL COMMENT 'ASSET/LIABILITY/EQUITY/REVENUE/EXPENSE',
    display_section       VARCHAR(40)  NOT NULL COMMENT '表示区分（流動資産/売上原価/販管費 等）',
    normal_balance        VARCHAR(10)  NOT NULL COMMENT '正常残高側（DEBIT/CREDIT）',
    subledger_type        VARCHAR(20)  NOT NULL DEFAULT 'NONE' COMMENT '補助区分（NONE/PARTNER/BANK_ACCOUNT/EMPLOYEE/FIXED_ASSET）',
    default_tax_code      VARCHAR(40)  NULL COMMENT '既定税区分コード',
    etax_account_code     VARCHAR(20)  NULL COMMENT 'e-Tax勘定科目コード（#1577）',
    detail_statement_type VARCHAR(30)  NULL COMMENT '勘定科目内訳明細書区分（#1578）',
    valid_from            DATE         NOT NULL DEFAULT '2000-01-01' COMMENT '使用開始日',
    valid_to              DATE         NULL COMMENT '使用終了日（NULLは無期限）',
    sort_order            INT          NOT NULL DEFAULT 0 COMMENT '表示順',
    enabled               TINYINT      NOT NULL DEFAULT 1 COMMENT '1=有効 / 0=無効',
    created_by            BIGINT       NULL COMMENT '作成者',
    created_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_by            BIGINT       NULL COMMENT '更新者',
    updated_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    version               INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    UNIQUE KEY uk_gl_account_entity_code (tenant_id, legal_entity_id, code),
    INDEX idx_gl_account_entity_cat (tenant_id, legal_entity_id, category, sort_order, code),
    CONSTRAINT chk_gl_account_cat CHECK (category IN ('ASSET', 'LIABILITY', 'EQUITY', 'REVENUE', 'EXPENSE')),
    CONSTRAINT chk_gl_account_normal CHECK (normal_balance IN ('DEBIT', 'CREDIT')),
    CONSTRAINT chk_gl_account_subledger CHECK (subledger_type IN ('NONE', 'PARTNER', 'BANK_ACCOUNT', 'EMPLOYEE', 'FIXED_ASSET')),
    CONSTRAINT chk_gl_account_section CHECK (display_section IN (
        'CURRENT_ASSET', 'FIXED_ASSET', 'DEFERRED_ASSET',
        'CURRENT_LIABILITY', 'FIXED_LIABILITY', 'EQUITY',
        'REVENUE', 'COST_OF_SALES', 'SGA',
        'NON_OPERATING_INCOME', 'NON_OPERATING_EXPENSE',
        'EXTRAORDINARY_INCOME', 'EXTRAORDINARY_EXPENSE', 'INCOME_TAX'
    )),
    CONSTRAINT chk_gl_account_valid_dates CHECK (valid_to IS NULL OR valid_to >= valid_from)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='勘定科目マスタ（法人ごと）';

CREATE TABLE m_gl_tax_code (
    id                   BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id            VARCHAR(100) NOT NULL COMMENT 'テナントID',
    code                 VARCHAR(40)  NOT NULL COMMENT '税区分コード',
    name                 VARCHAR(100) NOT NULL COMMENT '税区分名',
    tax_category         VARCHAR(30)  NOT NULL COMMENT 'TAXABLE_SALES/TAXABLE_PURCHASE/SALES_REFUND/PURCHASE_REFUND/NON_TAXABLE/EXEMPT_EXPORT/OUT_OF_SCOPE',
    tax_rate             DECIMAL(6,4) NOT NULL COMMENT '合計税率（例: 0.1000=10%）',
    national_rate        DECIMAL(6,4) NOT NULL COMMENT '国税税率（例: 0.0780）',
    local_rate           DECIMAL(6,4) NOT NULL COMMENT '地方消費税率（例: 0.0220）',
    deductible_ratio     DECIMAL(5,4) NOT NULL DEFAULT 1.0000 COMMENT '仕入税額控除割合（例: 0.7000=70%）',
    requires_invoice_reg TINYINT      NOT NULL DEFAULT 0 COMMENT '適格請求書登録番号要否',
    effective_from       DATE         NOT NULL COMMENT '有効開始日（当日を含む）',
    effective_to         DATE         NULL COMMENT '有効終了日（当日を含む、NULLは無期限）',
    sort_order           INT          NOT NULL DEFAULT 0 COMMENT '表示順',
    enabled              TINYINT      NOT NULL DEFAULT 1 COMMENT '1=有効 / 0=無効',
    created_at           DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_at           DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    UNIQUE KEY uk_gl_tax_code_effective (tenant_id, code, effective_from),
    INDEX idx_gl_tax_code_lookup (tenant_id, code, effective_from, effective_to),
    CONSTRAINT chk_gl_tax_cat CHECK (tax_category IN (
        'TAXABLE_SALES', 'TAXABLE_PURCHASE', 'SALES_REFUND', 'PURCHASE_REFUND',
        'NON_TAXABLE', 'EXEMPT_EXPORT', 'OUT_OF_SCOPE'
    )),
    CONSTRAINT chk_gl_tax_rate_sum CHECK (tax_rate = national_rate + local_rate),
    CONSTRAINT chk_gl_tax_deductible CHECK (deductible_ratio >= 0 AND deductible_ratio <= 1),
    CONSTRAINT chk_gl_tax_dates CHECK (effective_to IS NULL OR effective_to >= effective_from)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='日付つき税区分マスタ';

CREATE TABLE m_gl_master_history (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id       VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id BIGINT       NULL COMMENT '法人ID（テナント共通マスタはNULL）',
    master_type     VARCHAR(20)  NOT NULL COMMENT 'SETTING/PERIOD/ACCOUNT/TAX_CODE/TEMPLATE',
    master_id       BIGINT       NOT NULL COMMENT '対象マスタID',
    operation       VARCHAR(20)  NOT NULL COMMENT 'CREATE/UPDATE/DISABLE/INIT',
    before_json     LONGTEXT     NULL COMMENT '変更前スナップショットJSON',
    after_json      LONGTEXT     NOT NULL COMMENT '変更後スナップショットJSON',
    changed_by      BIGINT       NULL COMMENT '変更者ID',
    changed_by_name VARCHAR(100) NULL COMMENT '変更者名スナップショット',
    changed_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '変更日時',
    reason          VARCHAR(500) NULL COMMENT '変更理由',
    INDEX idx_gl_master_history_lookup (tenant_id, legal_entity_id, master_type, master_id, changed_at),
    CONSTRAINT chk_gl_master_history_type CHECK (master_type IN ('SETTING', 'PERIOD', 'ACCOUNT', 'TAX_CODE', 'TEMPLATE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='会計マスタ変更履歴（追記専用・電帳法一問一答 問18）';

-- m_gl_master_history は追記専用。更新・削除を trigger で拒否する。
DROP TRIGGER IF EXISTS trg_gl_master_history_no_update;
CREATE TRIGGER trg_gl_master_history_no_update BEFORE UPDATE ON m_gl_master_history
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'm_gl_master_history is append-only';

DROP TRIGGER IF EXISTS trg_gl_master_history_no_delete;
CREATE TRIGGER trg_gl_master_history_no_delete BEFORE DELETE ON m_gl_master_history
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'm_gl_master_history is append-only';

-- ------------------------------------------------------------
-- 初期税区分（default テナント）
--   ・インボイス経過措置（登録なし）: No.6375 / インボイス制度Q&A
--       2023-10-01〜2026-09-30: 80%
--       2026-10-01〜2028-09-30: 70%
--       2028-10-01〜2030-09-30: 50%
--       2030-10-01〜2031-09-30: 30%
--       2031-10-01〜          :  0%
--   ・飲食料品1%時限措置: 令和8年法律第102号 / 国税庁特設サイト・令和8年12月リーフレット
--       〜2027-03-31          : 8%（国税6.24% / 地方1.76%）
--       2027-04-01〜2029-03-31: 1%（国税0.78% / 地方0.22%）
--       2029-04-01〜          : 8%（国税6.24% / 地方1.76%）
--   ・定期購読新聞は 8% のまま
-- ------------------------------------------------------------
INSERT IGNORE INTO m_gl_tax_code
    (tenant_id, code, name, tax_category, tax_rate, national_rate, local_rate, deductible_ratio, requires_invoice_reg, effective_from, effective_to, sort_order, enabled)
VALUES
    ('default', 'SALE_10', '課税売上 10%', 'TAXABLE_SALES', 0.1000, 0.0780, 0.0220, 1.0000, 0, '2019-10-01', NULL, 10, 1),
    ('default', 'SALE_8_REDUCED', '課税売上 8%（軽減）', 'TAXABLE_SALES', 0.0800, 0.0624, 0.0176, 1.0000, 0, '2019-10-01', NULL, 20, 1),
    ('default', 'SALE_RETURN_10', '売上返還 10%', 'SALES_REFUND', 0.1000, 0.0780, 0.0220, 1.0000, 0, '2019-10-01', NULL, 30, 1),

    ('default', 'PUR_10_INV', '課税仕入 10%（適格）', 'TAXABLE_PURCHASE', 0.1000, 0.0780, 0.0220, 1.0000, 1, '2023-10-01', NULL, 40, 1),
    ('default', 'PUR_10_NO_INV', '課税仕入 10%（登録なし・経過措置）', 'TAXABLE_PURCHASE', 0.1000, 0.0780, 0.0220, 0.8000, 0, '2023-10-01', '2026-09-30', 50, 1),
    ('default', 'PUR_10_NO_INV', '課税仕入 10%（登録なし・経過措置）', 'TAXABLE_PURCHASE', 0.1000, 0.0780, 0.0220, 0.7000, 0, '2026-10-01', '2028-09-30', 50, 1),
    ('default', 'PUR_10_NO_INV', '課税仕入 10%（登録なし・経過措置）', 'TAXABLE_PURCHASE', 0.1000, 0.0780, 0.0220, 0.5000, 0, '2028-10-01', '2030-09-30', 50, 1),
    ('default', 'PUR_10_NO_INV', '課税仕入 10%（登録なし・経過措置）', 'TAXABLE_PURCHASE', 0.1000, 0.0780, 0.0220, 0.3000, 0, '2030-10-01', '2031-09-30', 50, 1),
    ('default', 'PUR_10_NO_INV', '課税仕入 10%（登録なし・経過措置）', 'TAXABLE_PURCHASE', 0.1000, 0.0780, 0.0220, 0.0000, 0, '2031-10-01', NULL, 50, 1),

    ('default', 'PUR_FOOD_INV', '課税仕入 飲食料品（適格）', 'TAXABLE_PURCHASE', 0.0800, 0.0624, 0.0176, 1.0000, 1, '2019-10-01', '2027-03-31', 60, 1),
    ('default', 'PUR_FOOD_INV', '課税仕入 飲食料品（適格）', 'TAXABLE_PURCHASE', 0.0100, 0.0078, 0.0022, 1.0000, 1, '2027-04-01', '2029-03-31', 60, 1),
    ('default', 'PUR_FOOD_INV', '課税仕入 飲食料品（適格）', 'TAXABLE_PURCHASE', 0.0800, 0.0624, 0.0176, 1.0000, 1, '2029-04-01', NULL, 60, 1),

    ('default', 'PUR_FOOD_NO_INV', '課税仕入 飲食料品（登録なし・経過措置）', 'TAXABLE_PURCHASE', 0.0800, 0.0624, 0.0176, 0.8000, 0, '2023-10-01', '2026-09-30', 70, 1),
    ('default', 'PUR_FOOD_NO_INV', '課税仕入 飲食料品（登録なし・経過措置）', 'TAXABLE_PURCHASE', 0.0800, 0.0624, 0.0176, 0.7000, 0, '2026-10-01', '2027-03-31', 70, 1),
    ('default', 'PUR_FOOD_NO_INV', '課税仕入 飲食料品（登録なし・経過措置）', 'TAXABLE_PURCHASE', 0.0100, 0.0078, 0.0022, 0.7000, 0, '2027-04-01', '2028-09-30', 70, 1),
    ('default', 'PUR_FOOD_NO_INV', '課税仕入 飲食料品（登録なし・経過措置）', 'TAXABLE_PURCHASE', 0.0100, 0.0078, 0.0022, 0.5000, 0, '2028-10-01', '2029-03-31', 70, 1),
    ('default', 'PUR_FOOD_NO_INV', '課税仕入 飲食料品（登録なし・経過措置）', 'TAXABLE_PURCHASE', 0.0800, 0.0624, 0.0176, 0.5000, 0, '2029-04-01', '2030-09-30', 70, 1),
    ('default', 'PUR_FOOD_NO_INV', '課税仕入 飲食料品（登録なし・経過措置）', 'TAXABLE_PURCHASE', 0.0800, 0.0624, 0.0176, 0.3000, 0, '2030-10-01', '2031-09-30', 70, 1),
    ('default', 'PUR_FOOD_NO_INV', '課税仕入 飲食料品（登録なし・経過措置）', 'TAXABLE_PURCHASE', 0.0800, 0.0624, 0.0176, 0.0000, 0, '2031-10-01', NULL, 70, 1),

    ('default', 'PUR_NEWSPAPER_8', '課税仕入 新聞（8%・定期購読）', 'TAXABLE_PURCHASE', 0.0800, 0.0624, 0.0176, 1.0000, 1, '2019-10-01', NULL, 80, 1),
    ('default', 'PUR_8_REDUCED', '課税仕入 8%（軽減・汎用）', 'TAXABLE_PURCHASE', 0.0800, 0.0624, 0.0176, 1.0000, 1, '2019-10-01', NULL, 85, 1),
    ('default', 'PUR_RETURN_10', '仕入返還 10%', 'PURCHASE_REFUND', 0.1000, 0.0780, 0.0220, 1.0000, 0, '2023-10-01', NULL, 90, 1),
    ('default', 'NON_TAXABLE', '非課税', 'NON_TAXABLE', 0.0000, 0.0000, 0.0000, 0.0000, 0, '2019-10-01', NULL, 100, 1),
    ('default', 'EXEMPT_EXPORT', '免税（輸出等）', 'EXEMPT_EXPORT', 0.0000, 0.0000, 0.0000, 0.0000, 0, '2019-10-01', NULL, 110, 1),
    ('default', 'OUT_OF_SCOPE', '不課税（対象外）', 'OUT_OF_SCOPE', 0.0000, 0.0000, 0.0000, 0.0000, 0, '2019-10-01', NULL, 120, 1);

-- ------------------------------------------------------------
-- メニューと権限（.claude/rules/permissions.md に準拠）
--   ・管理者とマネージャーのみアクセス可能（営業・HR・要員は403）
--   ・閲覧専用グループ gl-viewer を新設（参照のみ許可、更新系は明示拒否）
-- ------------------------------------------------------------
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'general-ledger', '会計帳簿', '/general-ledger', '/api/general-ledger', 99
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'general-ledger');

INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM (SELECT '管理者' AS role UNION ALL SELECT 'マネージャー') r
CROSS JOIN m_menu m
WHERE m.menu_key = 'general-ledger'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu tr WHERE tr.role = r.role AND tr.menu_id = m.id);

INSERT IGNORE INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag)
SELECT 'default', g.id, 'general-ledger.*', 0
FROM m_permission_group g
WHERE g.tenant_id = 'default'
  AND g.enabled = 1
  AND g.group_key IN ('ADMIN', 'EXECUTIVE', 'MANAGER', 'role-admin', 'role-manager');

INSERT INTO m_permission_group (tenant_id, group_key, group_name, description, enabled, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, 'gl-viewer', '会計閲覧', '会計帳簿の閲覧専用権限（税理士・監査・税務調査対応用。登録・変更・削除は不可）', 1, NOW(), NOW(), 0
FROM m_permission_group g
WHERE g.group_key = 'role-admin'
  AND NOT EXISTS (SELECT 1 FROM m_permission_group e WHERE e.tenant_id = g.tenant_id AND e.group_key = 'gl-viewer');

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, g.id, 'general-ledger.view', 0, NOW(), NOW(), 0
FROM m_permission_group g
WHERE g.group_key = 'gl-viewer'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'general-ledger.view');

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, g.id, a.action_key, 1, NOW(), NOW(), 0
FROM m_permission_group g
CROSS JOIN (
    SELECT 'general-ledger.create' AS action_key
    UNION ALL SELECT 'general-ledger.update'
    UNION ALL SELECT 'general-ledger.delete'
    UNION ALL SELECT 'privacy.*'
) a
WHERE g.group_key = 'gl-viewer'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = a.action_key);
