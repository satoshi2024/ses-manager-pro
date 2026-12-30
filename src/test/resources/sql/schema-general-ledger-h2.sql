-- ============================================================
-- 会計帳簿（V283〜V285: #1566 / #1567 / #1569）H2 互換スキーマ
-- H2 は trigger をサポートしないため、追記専用の防御は AppendOnlyMapper / AppendOnlySqlInjector が担う。
-- ============================================================

CREATE TABLE IF NOT EXISTS m_gl_setting (
    id                           BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id                    VARCHAR(100) NOT NULL,
    legal_entity_id              BIGINT       NOT NULL,
    effective_from               DATE         NOT NULL,
    bookkeeping_start_date       DATE         NOT NULL,
    auto_posting_start_date      DATE         NULL,
    tax_accounting_method        VARCHAR(20)  NOT NULL,
    tax_payer_type               VARCHAR(20)  NOT NULL,
    tax_calculation_method       VARCHAR(20)  NOT NULL DEFAULT 'GENERAL',
    small_amount_exception_enabled TINYINT    NOT NULL DEFAULT 1,
    depreciation_posting_frequency VARCHAR(20) NOT NULL DEFAULT 'YEAR_END',
    outsourcing_display_section    VARCHAR(20) NOT NULL DEFAULT 'COST_OF_SALES',
    tax_rounding_mode            VARCHAR(10)  NOT NULL DEFAULT 'DOWN',
    normal_business_cycle_months TINYINT      NOT NULL DEFAULT 2,
    normal_business_cycle_days   INT          NULL,
    created_by                   BIGINT       NULL,
    created_at                   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by                   BIGINT       NULL,
    updated_at                   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version                      INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, effective_from),
    CONSTRAINT chk_gl_setting_tax_method CHECK (tax_accounting_method IN ('EXCLUSIVE', 'INCLUSIVE')),
    CONSTRAINT chk_gl_setting_tax_payer CHECK (tax_payer_type IN ('TAXABLE', 'EXEMPT')),
    CONSTRAINT chk_gl_setting_exempt_inclusive CHECK (NOT (tax_payer_type = 'EXEMPT' AND tax_accounting_method = 'EXCLUSIVE')),
    CONSTRAINT chk_gl_setting_calc_general CHECK (tax_calculation_method = 'GENERAL'),
    CONSTRAINT chk_gl_setting_rounding CHECK (tax_rounding_mode IN ('DOWN', 'HALF_UP', 'UP')),
    CONSTRAINT chk_gl_setting_cycle_months CHECK (normal_business_cycle_months BETWEEN 1 AND 2),
    CONSTRAINT chk_gl_setting_cycle_days CHECK (normal_business_cycle_days IS NULL OR normal_business_cycle_days BETWEEN 1 AND 60)
);

CREATE TABLE IF NOT EXISTS t_gl_period (
    id                    BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id             VARCHAR(100) NOT NULL,
    legal_entity_id       BIGINT       NOT NULL,
    period_number         INT          NOT NULL,
    name                  VARCHAR(100) NOT NULL,
    start_date            DATE         NOT NULL,
    end_date              DATE         NOT NULL,
    status                VARCHAR(20)  NOT NULL DEFAULT 'OPEN',
    finalized_at          DATETIME(3)  NULL,
    finalized_by          BIGINT       NULL,
    tax_filed_date        DATE         NULL,
    tax_filed_recorded_at DATETIME(3)  NULL,
    tax_filed_recorded_by BIGINT       NULL,
    created_by            BIGINT       NULL,
    created_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by            BIGINT       NULL,
    updated_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version               INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, period_number),
    CONSTRAINT chk_gl_period_dates CHECK (end_date >= start_date),
    CONSTRAINT chk_gl_period_number CHECK (period_number >= 1),
    CONSTRAINT chk_gl_period_status CHECK (status IN ('OPEN', 'CLOSED', 'FINALIZED'))
);

CREATE TABLE IF NOT EXISTS m_gl_account (
    id                    BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id             VARCHAR(100) NOT NULL,
    legal_entity_id       BIGINT       NOT NULL,
    code                  VARCHAR(20)  NOT NULL,
    name                  VARCHAR(100) NOT NULL,
    name_kana             VARCHAR(100) NULL,
    category              VARCHAR(20)  NOT NULL,
    display_section       VARCHAR(40)  NOT NULL,
    normal_balance        VARCHAR(10)  NOT NULL,
    subledger_type        VARCHAR(20)  NOT NULL DEFAULT 'NONE',
    default_tax_code      VARCHAR(40)  NULL,
    etax_account_code     VARCHAR(20)  NULL,
    detail_statement_type VARCHAR(30)  NULL,
    valid_from            DATE         NOT NULL DEFAULT '2000-01-01',
    valid_to              DATE         NULL,
    sort_order            INT          NOT NULL DEFAULT 0,
    enabled               TINYINT      NOT NULL DEFAULT 1,
    created_by            BIGINT       NULL,
    created_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by            BIGINT       NULL,
    updated_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version               INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, code)
);

CREATE TABLE IF NOT EXISTS m_gl_tax_code (
    id                   BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id            VARCHAR(100) NOT NULL,
    code                 VARCHAR(40)  NOT NULL,
    name                 VARCHAR(100) NOT NULL,
    tax_category         VARCHAR(30)  NOT NULL,
    tax_rate             DECIMAL(6,4) NOT NULL,
    national_rate        DECIMAL(6,4) NOT NULL,
    local_rate           DECIMAL(6,4) NOT NULL,
    deductible_ratio     DECIMAL(5,4) NOT NULL DEFAULT 1.0000,
    requires_invoice_reg TINYINT      NOT NULL DEFAULT 0,
    effective_from       DATE         NOT NULL,
    effective_to         DATE         NULL,
    sort_order           INT          NOT NULL DEFAULT 0,
    enabled              TINYINT      NOT NULL DEFAULT 1,
    created_at           DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at           DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, code, effective_from)
);

CREATE TABLE IF NOT EXISTS m_gl_master_history (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NULL,
    master_type     VARCHAR(20)  NOT NULL,
    master_id       BIGINT       NOT NULL,
    operation       VARCHAR(20)  NOT NULL,
    before_json     LONGTEXT     NULL,
    after_json      LONGTEXT     NOT NULL,
    changed_by      BIGINT       NULL,
    changed_by_name VARCHAR(100) NULL,
    changed_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    reason          VARCHAR(500) NULL
);

CREATE TABLE IF NOT EXISTS t_gl_draft (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    transaction_date DATE         NOT NULL,
    entry_type       VARCHAR(20)  NOT NULL DEFAULT 'NORMAL',
    summary          VARCHAR(500) NOT NULL,
    prior_month_flag TINYINT      NOT NULL DEFAULT 0,
    template_id      BIGINT       NULL,
    source_type      VARCHAR(40)  NULL,
    source_id        BIGINT       NULL,
    source_event     VARCHAR(40)  NULL,
    created_by       BIGINT       NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by       BIGINT       NULL,
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version          INT          NOT NULL DEFAULT 0,
    deleted_flag     TINYINT      NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS t_gl_draft_line (
    id                  BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id           VARCHAR(100)  NOT NULL,
    draft_id            BIGINT        NOT NULL,
    line_no             INT           NOT NULL,
    side                VARCHAR(10)   NOT NULL,
    account_id          BIGINT        NOT NULL,
    subledger_type      VARCHAR(20)   NOT NULL DEFAULT 'NONE',
    subledger_id        BIGINT        NULL,
    subledger_name      VARCHAR(200)  NULL,
    amount              DECIMAL(18,0) NOT NULL,
    tax_code            VARCHAR(40)   NULL,
    tax_amount          DECIMAL(18,0) NOT NULL DEFAULT 0,
    counterparty_reg_no VARCHAR(20)   NULL,
    invoice_registered  TINYINT       NULL,
    description         VARCHAR(500)  NULL,
    quantity            DECIMAL(14,2) NULL,
    unit_price          DECIMAL(18,2) NULL,
    UNIQUE (draft_id, line_no)
);

CREATE TABLE IF NOT EXISTS t_gl_period_sequence (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    period_id       BIGINT       NOT NULL,
    next_number     INT          NOT NULL DEFAULT 1,
    UNIQUE (tenant_id, legal_entity_id, period_id)
);

CREATE TABLE IF NOT EXISTS t_gl_entry (
    id                 BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id          VARCHAR(100)  NOT NULL,
    legal_entity_id    BIGINT        NOT NULL,
    period_id          BIGINT        NOT NULL,
    entry_number       INT           NOT NULL,
    transaction_date   DATE          NOT NULL,
    entered_at         DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    entered_by         BIGINT        NULL,
    entered_by_name    VARCHAR(100)  NULL,
    confirmed_by       BIGINT        NULL,
    confirmed_by_name  VARCHAR(100)  NULL,
    summary            VARCHAR(500)  NOT NULL,
    entry_type         VARCHAR(20)   NOT NULL,
    source_type        VARCHAR(40)   NULL,
    source_id          BIGINT        NULL,
    source_event       VARCHAR(40)   NULL,
    original_entry_id  BIGINT        NULL,
    reversal_entry_id  BIGINT        NULL,
    reversed_target_id BIGINT        NULL,
    opening_period_key BIGINT        NULL,
    late_entry_flag    TINYINT       NOT NULL DEFAULT 0,
    prior_month_flag   TINYINT       NOT NULL DEFAULT 0,
    reason             VARCHAR(500)  NULL,
    draft_id           BIGINT        NULL,
    total_debit        DECIMAL(18,0) NOT NULL,
    total_credit       DECIMAL(18,0) NOT NULL,
    UNIQUE (tenant_id, legal_entity_id, period_id, entry_number),
    UNIQUE (tenant_id, reversed_target_id),
    CONSTRAINT chk_gl_entry_balanced CHECK (total_debit = total_credit AND total_debit > 0)
);

CREATE TABLE IF NOT EXISTS t_gl_line (
    id                  BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id           VARCHAR(100)  NOT NULL,
    entry_id            BIGINT        NOT NULL,
    line_no             INT           NOT NULL,
    side                VARCHAR(10)   NOT NULL,
    account_id          BIGINT        NOT NULL,
    account_code        VARCHAR(20)   NOT NULL,
    account_name        VARCHAR(100)  NOT NULL,
    account_category    VARCHAR(20)   NOT NULL,
    display_section     VARCHAR(40)   NOT NULL,
    normal_balance      VARCHAR(10)   NOT NULL,
    subledger_type      VARCHAR(20)   NOT NULL DEFAULT 'NONE',
    subledger_id        BIGINT        NULL,
    subledger_name      VARCHAR(200)  NULL,
    amount              DECIMAL(18,0) NOT NULL,
    tax_code            VARCHAR(40)   NULL,
    tax_code_name       VARCHAR(100)  NULL,
    tax_rate            DECIMAL(6,4)  NULL,
    deductible_ratio    DECIMAL(5,4)  NULL,
    tax_amount          DECIMAL(18,0) NOT NULL DEFAULT 0,
    counterparty_reg_no VARCHAR(20)   NULL,
    invoice_registered  TINYINT       NULL,
    description         VARCHAR(500)  NULL,
    quantity            DECIMAL(14,2) NULL,
    unit_price          DECIMAL(18,2) NULL,
    UNIQUE (entry_id, line_no),
    CONSTRAINT chk_gl_line_side CHECK (side IN ('DEBIT', 'CREDIT')),
    CONSTRAINT chk_gl_line_amount CHECK (amount > 0)
);

CREATE TABLE IF NOT EXISTS t_gl_entry_attachment (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    draft_id        BIGINT       NULL,
    entry_id        BIGINT       NULL,
    stored_name     VARCHAR(255) NOT NULL,
    original_name   VARCHAR(255) NOT NULL,
    content_type    VARCHAR(100) NULL,
    file_size       BIGINT       NOT NULL DEFAULT 0,
    uploaded_by     BIGINT       NULL,
    uploaded_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (stored_name)
);

CREATE TABLE IF NOT EXISTS m_gl_template (
    id                BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id         VARCHAR(100) NOT NULL,
    legal_entity_id   BIGINT       NULL,
    template_code     VARCHAR(50)  NOT NULL,
    name              VARCHAR(100) NOT NULL,
    default_summary   VARCHAR(500) NOT NULL,
    recurring_monthly TINYINT      NOT NULL DEFAULT 0,
    recurring_day     TINYINT      NULL,
    sort_order        INT          NOT NULL DEFAULT 0,
    enabled           TINYINT      NOT NULL DEFAULT 1,
    created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, template_code)
);

CREATE TABLE IF NOT EXISTS m_gl_template_line (
    id             BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id      VARCHAR(100) NOT NULL,
    template_id    BIGINT       NOT NULL,
    line_no        INT          NOT NULL,
    side           VARCHAR(10)  NOT NULL,
    account_code   VARCHAR(20)  NOT NULL,
    tax_code       VARCHAR(40)  NULL,
    description    VARCHAR(200) NULL,
    UNIQUE (template_id, line_no)
);

CREATE TABLE IF NOT EXISTS t_gl_recurring_draft_log (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    template_id     BIGINT       NOT NULL,
    work_month      VARCHAR(7)   NOT NULL,
    draft_id        BIGINT       NULL,
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, legal_entity_id, template_id, work_month)
);

CREATE TABLE IF NOT EXISTS t_gl_period_month (
    id                        BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id                 VARCHAR(100) NOT NULL,
    legal_entity_id           BIGINT       NOT NULL,
    period_id                 BIGINT       NOT NULL,
    work_month                VARCHAR(7)   NOT NULL,
    status                    VARCHAR(20)  NOT NULL DEFAULT 'OPEN',
    closed_at                 DATETIME(3)  NULL,
    closed_by                 BIGINT       NULL,
    bank_diff_override_reason VARCHAR(500) NULL,
    version                   INT          NOT NULL DEFAULT 0,
    created_at                DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at                DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, legal_entity_id, work_month)
);

CREATE TABLE IF NOT EXISTS t_gl_period_event (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    period_id       BIGINT       NOT NULL,
    work_month      VARCHAR(7)   NULL,
    event_type      VARCHAR(30)  NOT NULL,
    from_status     VARCHAR(20)  NULL,
    to_status       VARCHAR(20)  NOT NULL,
    actor_id        BIGINT       NULL,
    actor_name      VARCHAR(100) NULL,
    event_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    reason          VARCHAR(500) NULL
);

CREATE TABLE IF NOT EXISTS t_gl_auto_journal_pending (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NULL,
    work_month      VARCHAR(7)   NOT NULL,
    source_type     VARCHAR(40)  NOT NULL,
    source_id       BIGINT       NOT NULL,
    source_event    VARCHAR(40)  NOT NULL,
    posting_request_id BIGINT    NULL,
    reason_code     VARCHAR(50)  NOT NULL,
    reason_message  VARCHAR(500) NOT NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    resolution_note VARCHAR(500) NULL,
    resolved_at     DATETIME(3)  NULL,
    resolved_by     BIGINT       NULL,
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

-- 初期税区分 seed
INSERT IGNORE INTO m_gl_tax_code
    (tenant_id, code, name, tax_category, tax_rate, national_rate, local_rate, deductible_ratio, requires_invoice_reg, effective_from, effective_to, sort_order, enabled)
VALUES
    ('default', 'SALE_10', '課税売上 10%', 'TAXABLE_SALES', 0.1000, 0.0780, 0.0220, 1.0000, 0, '2019-10-01', NULL, 10, 1),
    ('default', 'SALE_8_REDUCED', '課税売上 8%（軽減）', 'TAXABLE_SALES', 0.0800, 0.0624, 0.0176, 1.0000, 0, '2019-10-01', NULL, 20, 1),
    ('default', 'SALE_RETURN_10', '売上返還 10%', 'SALES_REFUND', 0.1000, 0.0780, 0.0220, 1.0000, 0, '2019-10-01', NULL, 30, 1),
    ('default', 'SALE_RETURN_8', '売上返還 8%（軽減）', 'SALES_REFUND', 0.0800, 0.0624, 0.0176, 1.0000, 0, '2019-10-01', NULL, 35, 1),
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

-- 初期メニューとロール・権限 seed
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'general-ledger', '会計帳簿', '/general-ledger', '/api/general-ledger', 99
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'general-ledger');

INSERT INTO t_role_menu (role, menu_id)
SELECT '管理者', m.id FROM m_menu m
WHERE m.menu_key = 'general-ledger'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu tr WHERE tr.role = '管理者' AND tr.menu_id = m.id);

INSERT INTO t_role_menu (role, menu_id)
SELECT 'マネージャー', m.id FROM m_menu m
WHERE m.menu_key = 'general-ledger'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu tr WHERE tr.role = 'マネージャー' AND tr.menu_id = m.id);

INSERT INTO m_permission_group (tenant_id, group_key, group_name, description, enabled, deleted_flag)
SELECT g.tenant_id, 'gl-viewer', '会計閲覧', '会計帳簿の閲覧専用権限', 1, 0
FROM m_permission_group g
WHERE g.group_key = 'role-admin'
  AND NOT EXISTS (SELECT 1 FROM m_permission_group e WHERE e.tenant_id = g.tenant_id AND e.group_key = 'gl-viewer');

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT 'default', g.id, 'general-ledger.*', 0, 0
FROM m_permission_group g
WHERE g.tenant_id = 'default'
  AND g.group_key IN ('role-admin', 'role-manager')
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = 'default' AND x.group_id = g.id AND x.action_key = 'general-ledger.*');

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, 'general-ledger.view', 0, 0
FROM m_permission_group g
WHERE g.group_key = 'gl-viewer'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'general-ledger.view');

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, 'general-ledger.create', 1, 0
FROM m_permission_group g
WHERE g.group_key = 'gl-viewer'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'general-ledger.create');

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, 'general-ledger.update', 1, 0
FROM m_permission_group g
WHERE g.group_key = 'gl-viewer'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'general-ledger.update');

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, 'general-ledger.delete', 1, 0
FROM m_permission_group g
WHERE g.group_key = 'gl-viewer'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'general-ledger.delete');

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, 'privacy.*', 1, 0
FROM m_permission_group g
WHERE g.group_key = 'gl-viewer'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'privacy.*');

-- 初期ひな形 seed
INSERT IGNORE INTO m_gl_template (tenant_id, legal_entity_id, template_code, name, default_summary, recurring_monthly, recurring_day, sort_order, enabled)
VALUES
    ('default', NULL, 'CAPITAL_CONTRIBUTION', '資本金の払込', '設立資本金払込', 0, NULL, 10, 1),
    ('default', NULL, 'FOUNDING_COST', '創立費', '会社設立に伴う創立費', 0, NULL, 20, 1),
    ('default', NULL, 'PAYROLL_SOCIAL_INS', '給与と社会保険', '月次給与・社会保険料計上', 1, 25, 30, 1),
    ('default', NULL, 'WITHHOLDING_TAX_PAY', '源泉所得税の納付', '源泉所得税納付', 1, 10, 40, 1),
    ('default', NULL, 'OFFICE_RENT', '地代家賃', '事務所家賃支払', 1, 27, 50, 1),
    ('default', NULL, 'BANK_FEE', '銀行の手数料', '振込・口座維持手数料', 0, NULL, 60, 1),
    ('default', NULL, 'DIRECTOR_LOAN_IN', '役員からの借入れ', '役員借入金受入', 0, NULL, 70, 1),
    ('default', NULL, 'DIRECTOR_LOAN_REPAY', '役員借入金の返済', '役員借入金返済', 0, NULL, 80, 1),
    ('default', NULL, 'TAX_PAYMENT', '税金の納付', '法人税等納付', 0, NULL, 90, 1);

INSERT INTO m_gl_template_line (tenant_id, template_id, line_no, side, account_code, tax_code, description)
SELECT 'default', t.id, v.line_no, v.side, v.account_code, v.tax_code, v.description
FROM m_gl_template t
JOIN (
    SELECT 'CAPITAL_CONTRIBUTION' AS code, 1 AS line_no, 'DEBIT' AS side, '1120' AS account_code, NULL AS tax_code, '普通預金' AS description
    UNION ALL SELECT 'CAPITAL_CONTRIBUTION', 2, 'CREDIT', '3110', 'OUT_OF_SCOPE', '資本金'
    UNION ALL SELECT 'FOUNDING_COST', 1, 'DEBIT', '1310', 'OUT_OF_SCOPE', '創立費'
    UNION ALL SELECT 'FOUNDING_COST', 2, 'CREDIT', '1120', NULL, '普通預金'
    UNION ALL SELECT 'PAYROLL_SOCIAL_INS', 1, 'DEBIT', '6120', 'OUT_OF_SCOPE', '給料手当（総額）'
    UNION ALL SELECT 'PAYROLL_SOCIAL_INS', 2, 'DEBIT', '6130', 'OUT_OF_SCOPE', '法定福利費（会社負担）'
    UNION ALL SELECT 'PAYROLL_SOCIAL_INS', 3, 'CREDIT', '2160', 'OUT_OF_SCOPE', '預り金（源泉・社保本人負担）'
    UNION ALL SELECT 'PAYROLL_SOCIAL_INS', 4, 'CREDIT', '1120', NULL, '普通預金（差引支給額）'
    UNION ALL SELECT 'WITHHOLDING_TAX_PAY', 1, 'DEBIT', '2160', 'OUT_OF_SCOPE', '預り金（源泉所得税）'
    UNION ALL SELECT 'WITHHOLDING_TAX_PAY', 2, 'CREDIT', '1120', NULL, '普通預金'
    UNION ALL SELECT 'OFFICE_RENT', 1, 'DEBIT', '6200', 'PUR_10_INV', '地代家賃（税抜）'
    UNION ALL SELECT 'OFFICE_RENT', 2, 'DEBIT', '1170', NULL, '仮払消費税等'
    UNION ALL SELECT 'OFFICE_RENT', 3, 'CREDIT', '1120', NULL, '普通預金'
    UNION ALL SELECT 'BANK_FEE', 1, 'DEBIT', '6180', 'PUR_10_INV', '支払手数料（税抜）'
    UNION ALL SELECT 'BANK_FEE', 2, 'DEBIT', '1170', NULL, '仮払消費税等'
    UNION ALL SELECT 'BANK_FEE', 3, 'CREDIT', '1120', NULL, '普通預金'
    UNION ALL SELECT 'DIRECTOR_LOAN_IN', 1, 'DEBIT', '1120', NULL, '普通預金'
    UNION ALL SELECT 'DIRECTOR_LOAN_IN', 2, 'CREDIT', '2190', 'OUT_OF_SCOPE', '短期借入金（役員）'
    UNION ALL SELECT 'DIRECTOR_LOAN_REPAY', 1, 'DEBIT', '2190', 'OUT_OF_SCOPE', '短期借入金（役員）'
    UNION ALL SELECT 'DIRECTOR_LOAN_REPAY', 2, 'CREDIT', '1120', NULL, '普通預金'
    UNION ALL SELECT 'TAX_PAYMENT', 1, 'DEBIT', '2140', 'OUT_OF_SCOPE', '未払法人税等'
    UNION ALL SELECT 'TAX_PAYMENT', 2, 'CREDIT', '1120', NULL, '普通預金'
) v ON v.code = t.template_code
WHERE t.tenant_id = 'default'
  AND NOT EXISTS (SELECT 1 FROM m_gl_template_line x WHERE x.template_id = t.id AND x.line_no = v.line_no);

-- ============================================================
-- 段2（V286〜V288: #1570 / #1571 / #1572）H2 互換スキーマ
-- ============================================================
CREATE TABLE IF NOT EXISTS m_gl_posting_rule (
    id                  BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id           VARCHAR(100) NOT NULL,
    legal_entity_id     BIGINT       NOT NULL DEFAULT 0,
    rule_code           VARCHAR(50)  NOT NULL,
    event_type          VARCHAR(40)  NOT NULL,
    name                VARCHAR(120) NOT NULL,
    debit_account_code  VARCHAR(20)  NULL,
    credit_account_code VARCHAR(20)  NULL,
    tax_code            VARCHAR(40)  NULL,
    date_basis          VARCHAR(40)  NOT NULL,
    sort_order          INT          NOT NULL DEFAULT 0,
    enabled             TINYINT      NOT NULL DEFAULT 1,
    updated_by          BIGINT       NULL,
    updated_at          DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version             INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, rule_code)
);

CREATE TABLE IF NOT EXISTS t_gl_posting_request (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NULL,
    source_type      VARCHAR(40)  NOT NULL,
    source_id        BIGINT       NOT NULL,
    source_event     VARCHAR(40)  NOT NULL,
    event_seq        INT          NOT NULL DEFAULT 1,
    work_month       VARCHAR(7)   NOT NULL,
    transaction_date DATE         NULL,
    payload_json     LONGTEXT     NULL,
    status           VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    entry_id         BIGINT       NULL,
    reason_code      VARCHAR(50)  NULL,
    reason_message   VARCHAR(500) NULL,
    attempt_count    INT          NOT NULL DEFAULT 0,
    next_attempt_at  DATETIME(3)  NULL,
    created_by       BIGINT       NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, source_type, source_id, source_event, event_seq)
);

CREATE TABLE IF NOT EXISTS m_gl_expense_category (
    id                          BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id                   VARCHAR(100) NOT NULL,
    legal_entity_id             BIGINT       NOT NULL DEFAULT 0,
    category_code               VARCHAR(30)  NOT NULL,
    name                        VARCHAR(100) NOT NULL,
    account_code                VARCHAR(20)  NOT NULL,
    default_tax_code            VARCHAR(40)  NULL,
    default_ledger_only_reason  VARCHAR(30)  NULL,
    requires_account_selection  TINYINT      NOT NULL DEFAULT 0,
    sort_order                  INT          NOT NULL DEFAULT 0,
    enabled                     TINYINT      NOT NULL DEFAULT 1,
    created_at                  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at                  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, legal_entity_id, category_code)
);

ALTER TABLE m_gl_setting ADD COLUMN IF NOT EXISTS auto_posting_start_date DATE NULL;
ALTER TABLE m_gl_setting ADD COLUMN IF NOT EXISTS small_amount_exception_enabled TINYINT NOT NULL DEFAULT 1;
ALTER TABLE t_gl_auto_journal_pending ADD COLUMN IF NOT EXISTS posting_request_id BIGINT NULL;

INSERT IGNORE INTO m_gl_posting_rule
    (tenant_id, legal_entity_id, rule_code, event_type, name, debit_account_code, credit_account_code, tax_code, date_basis, sort_order, enabled)
VALUES
    ('default', 0, 'AR_REVENUE_10', 'INVOICE_SENT', '売上計上（10%）', '1130', '4110', 'SALE_10', 'CONTRACT_PERIOD_OVERLAP_END', 10, 1),
    ('default', 0, 'AR_REVENUE_8', 'INVOICE_SENT', '売上計上（軽減8%）', '1130', '4110', 'SALE_8_REDUCED', 'CONTRACT_PERIOD_OVERLAP_END', 20, 1),
    ('default', 0, 'AR_REVENUE_EXEMPT', 'INVOICE_SENT', '売上計上（非課税・対象外）', '1130', '4110', 'NON_TAXABLE', 'CONTRACT_PERIOD_OVERLAP_END', 30, 1),
    ('default', 0, 'AR_OUTPUT_TAX', 'INVOICE_SENT', '仮受消費税等', '1130', '2180', 'SALE_10', 'CONTRACT_PERIOD_OVERLAP_END', 40, 1),
    ('default', 0, 'AR_RETURN_REVENUE', 'INVOICE_RETURN_SENT', '売上返還', '4110', '1130', 'SALE_RETURN_10', 'RETURN_ISSUED_DATE', 50, 1),
    ('default', 0, 'AR_PAYMENT_RECEIPT', 'INVOICE_PAYMENT_RECEIVED', '売掛金入金', '1120', '1130', NULL, 'PAID_DATE', 60, 1),
    ('default', 0, 'AR_PAYMENT_FEE', 'INVOICE_PAYMENT_RECEIVED', '振込手数料（対価の返還等）', '6180', '1130', 'SALE_RETURN_10', 'PAID_DATE', 70, 1),
    ('default', 0, 'AR_PAYMENT_FEE_TAX', 'INVOICE_PAYMENT_RECEIVED', '振込手数料消費税（対価の返還等）', '2180', '1130', 'SALE_RETURN_10', 'PAID_DATE', 80, 1),
    ('default', 0, 'BP_ACCRUAL_EXPENSE', 'BP_PAYMENT_ACCRUED', '外注費計上（売上原価）', '5110', '2110', 'PUR_10_INV', 'CONTRACT_PERIOD_OVERLAP_END', 110, 1),
    ('default', 0, 'BP_ACCRUAL_INPUT_TAX', 'BP_PAYMENT_ACCRUED', '仮払消費税等（外注費）', '1170', '2110', 'PUR_10_INV', 'CONTRACT_PERIOD_OVERLAP_END', 120, 1),
    ('default', 0, 'BP_PAYMENT_SETTLE', 'BP_PAYMENT_PAID', '買掛金支払', '2110', '1120', NULL, 'PAID_DATE', 130, 1),
    ('default', 0, 'BP_PAYMENT_FEE', 'BP_PAYMENT_PAID', '振込手数料（BP支払・自社負担）', '6180', '1120', 'PUR_10_INV', 'PAID_DATE', 140, 1),
    ('default', 0, 'BP_PAYMENT_FEE_TAX', 'BP_PAYMENT_PAID', '仮払消費税等（振込手数料）', '1170', '1120', 'PUR_10_INV', 'PAID_DATE', 150, 1),
    ('default', 0, 'EXPENSE_ACCRUAL_DEBIT', 'EXPENSE_APPROVED', '経費計上（費用）', '6150', '2120', 'PUR_10_INV', 'EXPENSE_DATE', 210, 1),
    ('default', 0, 'EXPENSE_ACCRUAL_INPUT_TAX', 'EXPENSE_APPROVED', '仮払消費税等（経費）', '1170', '2120', 'PUR_10_INV', 'EXPENSE_DATE', 220, 1),
    ('default', 0, 'EXPENSE_PAYMENT_SETTLE', 'EXPENSE_PAID', '未払金（従業員）支払', '2120', '1120', NULL, 'PAID_DATE', 230, 1);

INSERT IGNORE INTO m_gl_expense_category
    (tenant_id, legal_entity_id, category_code, name, account_code, default_tax_code, default_ledger_only_reason, requires_account_selection, sort_order, enabled)
VALUES
    ('default', 0, '交通費', '交通費', '6150', 'PUR_10_INV', 'PUBLIC_TRANSIT', 0, 10, 1),
    ('default', 0, '研修費', '研修費', '6220', 'PUR_10_INV', NULL, 0, 20, 1),
    ('default', 0, '立替経費', '立替経費', '6170', 'PUR_10_INV', NULL, 1, 30, 1);

-- V291（#1573）: 銀行明細CSV取込・対応づけ・摘要規則
ALTER TABLE t_issuer_bank_account ADD COLUMN IF NOT EXISTS branch_number VARCHAR(10);
ALTER TABLE t_issuer_bank_account ADD COLUMN IF NOT EXISTS deposit_source VARCHAR(10) NOT NULL DEFAULT 'FREEE';
ALTER TABLE t_issuer_bank_account ADD COLUMN IF NOT EXISTS freee_walletable_id BIGINT NULL;
ALTER TABLE t_bank_deposit ADD COLUMN IF NOT EXISTS tenant_id VARCHAR(100);
ALTER TABLE t_bank_deposit ADD COLUMN IF NOT EXISTS legal_entity_id BIGINT;
ALTER TABLE t_bank_deposit ADD COLUMN IF NOT EXISTS bank_account_id BIGINT;
ALTER TABLE t_bank_deposit ADD COLUMN IF NOT EXISTS statement_line_id BIGINT;
ALTER TABLE t_bank_deposit ADD COLUMN IF NOT EXISTS source_type VARCHAR(10) NOT NULL DEFAULT 'FREEE';
ALTER TABLE t_bank_deposit ALTER COLUMN freee_deposit_id SET NULL;
CREATE UNIQUE INDEX IF NOT EXISTS uk_bank_deposit_statement_line ON t_bank_deposit(statement_line_id);

CREATE TABLE IF NOT EXISTS t_bank_statement_import (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT NOT NULL,
    bank_account_id BIGINT NOT NULL,
    format_code VARCHAR(40) NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    file_sha256 VARCHAR(64) NOT NULL,
    stored_name VARCHAR(255) NOT NULL,
    file_size BIGINT NOT NULL,
    period_from DATE NOT NULL,
    period_to DATE NOT NULL,
    opening_balance DECIMAL(18,0) NOT NULL,
    closing_balance DECIMAL(18,0) NOT NULL,
    line_count INT NOT NULL,
    imported_line_count INT NOT NULL,
    duplicate_line_count INT NOT NULL,
    imported_by BIGINT,
    imported_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, bank_account_id, file_sha256)
);
CREATE TABLE IF NOT EXISTS t_bank_statement_line (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT NOT NULL,
    bank_account_id BIGINT NOT NULL,
    import_id BIGINT NOT NULL,
    line_no INT NOT NULL,
    tx_date DATE NOT NULL,
    direction VARCHAR(10) NOT NULL,
    amount DECIMAL(18,0) NOT NULL,
    balance_after DECIMAL(18,0) NOT NULL,
    description VARCHAR(500) NOT NULL DEFAULT '',
    counterparty_name VARCHAR(255),
    status VARCHAR(20) NOT NULL DEFAULT 'UNPROCESSED',
    exclude_reason VARCHAR(500),
    gl_entry_id BIGINT,
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
CREATE TABLE IF NOT EXISTS t_bank_statement_line_link (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT NOT NULL,
    line_id BIGINT NOT NULL,
    link_type VARCHAR(30) NOT NULL,
    target_id BIGINT NOT NULL,
    amount DECIMAL(18,0) NOT NULL,
    fee_amount DECIMAL(18,0) NOT NULL DEFAULT 0,
    gl_entry_id BIGINT,
    created_by_statement TINYINT NOT NULL DEFAULT 0,
    created_by BIGINT,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (line_id, link_type, target_id),
    UNIQUE (tenant_id, link_type, target_id)
);
CREATE TABLE IF NOT EXISTS m_bank_rule (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    tenant_id VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT NOT NULL,
    bank_account_id BIGINT NOT NULL DEFAULT 0,
    direction VARCHAR(10) NOT NULL,
    match_type VARCHAR(10) NOT NULL DEFAULT 'CONTAINS',
    pattern VARCHAR(255) NOT NULL,
    normalized_pattern VARCHAR(255) NOT NULL,
    account_code VARCHAR(20) NOT NULL,
    tax_code VARCHAR(40),
    priority INT NOT NULL DEFAULT 100,
    enabled TINYINT NOT NULL DEFAULT 1,
    created_by BIGINT,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version INT NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, bank_account_id, direction, match_type, normalized_pattern)
);
INSERT IGNORE INTO m_gl_posting_rule
    (tenant_id, legal_entity_id, rule_code, event_type, name, debit_account_code, credit_account_code, tax_code, date_basis, sort_order, enabled)
VALUES
    ('default', 0, 'BANK_STATEMENT_FEE', 'BANK_STATEMENT_LINE', '振込手数料（銀行明細）', '6180', '1120', 'PUR_10_INV', 'TX_DATE', 310, 1),
    ('default', 0, 'BANK_FEE_REFUND', 'BANK_STATEMENT_LINE', '振込手数料の戻り（支払手数料の減額）', '1120', '6180', 'PUR_RETURN_10', 'TX_DATE', 320, 1);
-- V290（#1574）: freee との月次比較
CREATE TABLE IF NOT EXISTS m_gl_freee_account_mapping (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, legal_entity_id BIGINT NOT NULL,
    freee_account_item_id BIGINT NULL, freee_account_name VARCHAR(200) NOT NULL, gl_account_id BIGINT NOT NULL,
    created_by BIGINT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by BIGINT NULL, updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version INT NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, freee_account_item_id)
);
CREATE TABLE IF NOT EXISTS t_gl_freee_trial_snapshot (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, legal_entity_id BIGINT NOT NULL,
    target_month VARCHAR(7) NOT NULL, source VARCHAR(20) NOT NULL, up_to_date TINYINT NOT NULL DEFAULT 1,
    up_to_date_reasons VARCHAR(1000) NULL, included_report_types VARCHAR(10) NULL, freee_company_id BIGINT NULL,
    fetched_at DATETIME(3) NOT NULL, fetched_by BIGINT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
CREATE TABLE IF NOT EXISTS t_gl_freee_trial_row (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, snapshot_id BIGINT NOT NULL,
    report_type VARCHAR(10) NOT NULL, freee_account_item_id BIGINT NULL, freee_account_name VARCHAR(200) NOT NULL,
    opening_balance DECIMAL(18,0) NOT NULL DEFAULT 0, debit_amount DECIMAL(18,0) NOT NULL DEFAULT 0,
    credit_amount DECIMAL(18,0) NOT NULL DEFAULT 0, closing_balance DECIMAL(18,0) NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS t_gl_freee_journal_import (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, legal_entity_id BIGINT NOT NULL,
    target_month VARCHAR(7) NOT NULL, source VARCHAR(20) NOT NULL DEFAULT 'CSV',
    fetched_at DATETIME(3) NOT NULL, fetched_by BIGINT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
CREATE TABLE IF NOT EXISTS t_gl_freee_journal_line (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, import_id BIGINT NOT NULL,
    line_no INT NOT NULL, transaction_date DATE NOT NULL, side VARCHAR(10) NOT NULL,
    freee_account_item_id BIGINT NULL, freee_account_name VARCHAR(200) NOT NULL,
    amount DECIMAL(18,0) NOT NULL, summary VARCHAR(500) NULL
);
CREATE TABLE IF NOT EXISTS t_gl_freee_comparison (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, legal_entity_id BIGINT NOT NULL,
    target_month VARCHAR(7) NOT NULL, status VARCHAR(20) NOT NULL DEFAULT 'IN_PROGRESS',
    agreed_at DATETIME(3) NULL, agreed_by BIGINT NULL, agreed_snapshot_id BIGINT NULL,
    agreed_fingerprint VARCHAR(64) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), version INT NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, target_month)
);
CREATE TABLE IF NOT EXISTS t_gl_freee_diff_reason (
    id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_id VARCHAR(100) NOT NULL, legal_entity_id BIGINT NOT NULL,
    target_month VARCHAR(7) NOT NULL, target_type VARCHAR(20) NOT NULL, target_key VARCHAR(100) NOT NULL,
    reason_code VARCHAR(30) NOT NULL, memo VARCHAR(1000) NULL, diff_fingerprint VARCHAR(64) NOT NULL,
    created_by BIGINT NULL, created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by BIGINT NULL, updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, legal_entity_id, target_month, target_type, target_key)
);

-- V293（#1575）: 固定資産台帳・償却率表・前払費用・繰延資産
CREATE TABLE IF NOT EXISTS m_gl_depreciation_rate (
    useful_life          INT          PRIMARY KEY,
    sl_rate              DECIMAL(6,3) NOT NULL,
    db200_rate           DECIMAL(6,3) NOT NULL,
    db200_revised_rate   DECIMAL(6,3) NULL,
    db200_guarantee_rate DECIMAL(7,5) NULL
);

MERGE INTO m_gl_depreciation_rate (useful_life, sl_rate, db200_rate, db200_revised_rate, db200_guarantee_rate) KEY (useful_life) VALUES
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

CREATE TABLE IF NOT EXISTS t_fixed_asset (
    id                     BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id              VARCHAR(100)  NOT NULL,
    legal_entity_id        BIGINT        NOT NULL,
    asset_code             VARCHAR(40)   NOT NULL,
    name                   VARCHAR(200)  NOT NULL,
    asset_kind             VARCHAR(20)   NOT NULL,
    asset_category         VARCHAR(30)   NOT NULL,
    acquisition_date       DATE          NOT NULL,
    in_service_date        DATE          NOT NULL,
    acquisition_cost       DECIMAL(18,0) NOT NULL,
    account_id             BIGINT        NOT NULL,
    accum_depr_account_id  BIGINT        NULL,
    expense_account_id     BIGINT        NOT NULL,
    depreciation_treatment VARCHAR(30)   NOT NULL,
    depreciation_method    VARCHAR(30)   NOT NULL,
    useful_life_years      INT           NULL,
    deferred_amort_years   INT           NULL DEFAULT 5,
    residual_value         DECIMAL(18,0) NOT NULL DEFAULT 1,
    posting_mode           VARCHAR(20)   NOT NULL DEFAULT 'INDIRECT',
    location               VARCHAR(200)  NULL,
    m_asset_id             BIGINT        NULL,
    acquisition_entry_id   BIGINT        NULL,
    status                 VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
    disposal_date          DATE          NULL,
    disposal_type          VARCHAR(20)   NULL,
    sale_price_excl_tax    DECIMAL(18,0) NULL,
    sale_tax_code          VARCHAR(40)   NULL,
    sale_tax_amount        DECIMAL(18,0) NULL,
    disposal_draft_id      BIGINT        NULL,
    disposal_entry_id      BIGINT        NULL,
    disposal_note          VARCHAR(500)  NULL,
    note                   VARCHAR(500)  NULL,
    elt_depreciable_type       INT          NULL,
    elt_submission_group_code  VARCHAR(5)   NULL,
    elt_submission_office_code VARCHAR(3)   NULL,
    elt_submission_name        VARCHAR(100) NULL,
    elt_report_flag            TINYINT      NULL,
    elt_report_reason          VARCHAR(200) NULL,
    elt_quantity               INT          NOT NULL DEFAULT 1,
    elt_owner_code             VARCHAR(20)  NULL,
    created_by             BIGINT        NULL,
    created_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by             BIGINT        NULL,
    updated_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version                INT           NOT NULL DEFAULT 0,
    deleted_flag           TINYINT       NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, asset_code)
);

CREATE TABLE IF NOT EXISTS t_fixed_asset_depreciation (
    id                       BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id                VARCHAR(100)  NOT NULL,
    legal_entity_id          BIGINT        NOT NULL,
    fixed_asset_id           BIGINT        NOT NULL,
    period_id                BIGINT        NOT NULL,
    run_scope                VARCHAR(20)   NOT NULL DEFAULT 'YEAR_END',
    target_month_key         VARCHAR(20)   NOT NULL,
    opening_book_value       DECIMAL(18,0) NOT NULL,
    depreciation_limit       DECIMAL(18,0) NOT NULL,
    depreciation_amount      DECIMAL(18,0) NOT NULL,
    closing_book_value       DECIMAL(18,0) NOT NULL,
    revised_acquisition_cost DECIMAL(18,0) NULL,
    revised_rate_applied     TINYINT       NOT NULL DEFAULT 0,
    period_months            INT           NOT NULL,
    used_months              INT           NOT NULL,
    applied_rate             DECIMAL(8,5)  NULL,
    draft_id                 BIGINT        NULL,
    entry_id                 BIGINT        NULL,
    status                   VARCHAR(20)   NOT NULL DEFAULT 'DRAFT',
    created_by               BIGINT        NULL,
    created_at               DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at               DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version                  INT           NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, fixed_asset_id, period_id, run_scope, target_month_key)
);

CREATE TABLE IF NOT EXISTS t_deferral_schedule (
    id                       BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id                VARCHAR(100)  NOT NULL,
    legal_entity_id          BIGINT        NOT NULL,
    name                     VARCHAR(200)  NOT NULL,
    source_entry_id          BIGINT        NULL,
    prepaid_account_id       BIGINT        NOT NULL,
    expense_account_id       BIGINT        NOT NULL,
    total_amount             DECIMAL(18,0) NOT NULL,
    start_month              VARCHAR(7)    NOT NULL,
    end_month                VARCHAR(7)    NOT NULL,
    payment_date             DATE          NULL,
    short_term_expense_flag  TINYINT       NOT NULL DEFAULT 0,
    contract_group_key       VARCHAR(100)  NULL,
    consistency_warning_note VARCHAR(500)  NULL,
    status                   VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
    note                     VARCHAR(500)  NULL,
    created_by               BIGINT        NULL,
    created_at               DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by               BIGINT        NULL,
    updated_at               DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version                  INT           NOT NULL DEFAULT 0,
    deleted_flag             TINYINT       NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS t_deferral_schedule_line (
    id              BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100)  NOT NULL,
    schedule_id     BIGINT        NOT NULL,
    work_month      VARCHAR(7)    NOT NULL,
    amount          DECIMAL(18,0) NOT NULL,
    remaining_after DECIMAL(18,0) NOT NULL,
    draft_id        BIGINT        NULL,
    entry_id        BIGINT        NULL,
    status          VARCHAR(20)   NOT NULL DEFAULT 'PLANNED',
    created_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (schedule_id, work_month)
);

-- V294（#1576）: 決算書スナップショット（追記専用）・個別注記表・繰越管理
CREATE TABLE IF NOT EXISTS t_gl_statement (
    id                          BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id                   VARCHAR(100)  NOT NULL,
    legal_entity_id             BIGINT        NOT NULL,
    period_id                   BIGINT        NOT NULL,
    version_no                  INT           NOT NULL,
    statement_status            VARCHAR(20)   NOT NULL,
    outsourcing_display_section VARCHAR(20)   NOT NULL,
    tax_accounting_method       VARCHAR(20)   NOT NULL,
    total_assets                DECIMAL(18,0) NOT NULL,
    total_liabilities           DECIMAL(18,0) NOT NULL,
    total_equity                DECIMAL(18,0) NOT NULL,
    net_income                  DECIMAL(18,0) NOT NULL,
    operating_income            DECIMAL(18,0) NOT NULL,
    ordinary_income             DECIMAL(18,0) NOT NULL,
    bs_json                     LONGTEXT      NOT NULL,
    pl_json                     LONGTEXT      NOT NULL,
    sce_json                    LONGTEXT      NOT NULL,
    notes_json                  LONGTEXT      NOT NULL,
    tax_summary_json            LONGTEXT      NULL,
    validation_json             LONGTEXT      NOT NULL,
    generated_by                BIGINT        NULL,
    generated_by_name           VARCHAR(100)  NULL,
    generated_at                DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, legal_entity_id, period_id, version_no)
);

CREATE TABLE IF NOT EXISTS t_gl_statement_note (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    period_id       BIGINT       NOT NULL,
    notes_json      LONGTEXT     NOT NULL,
    updated_by      BIGINT       NULL,
    updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version         INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, period_id)
);

CREATE TABLE IF NOT EXISTS t_gl_carry_forward (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    from_period_id   BIGINT       NOT NULL,
    to_period_id     BIGINT       NULL,
    is_provisional   TINYINT      NOT NULL DEFAULT 1,
    closing_entry_id BIGINT       NULL,
    statement_id     BIGINT       NULL,
    balances_json    LONGTEXT     NOT NULL,
    executed_by      BIGINT       NULL,
    executed_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version          INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, from_period_id)
);

-- V295（#1579）: 調査用ZIPの出力・期ごとの保存の記録（追記専用）
CREATE TABLE IF NOT EXISTS t_gl_audit_export (
    id                BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id         VARCHAR(100)  NOT NULL,
    legal_entity_id   BIGINT        NOT NULL,
    export_kind       VARCHAR(20)   NOT NULL,
    period_id         BIGINT        NULL,
    finalize_event_id BIGINT        NULL,
    date_from         DATE          NOT NULL,
    date_to           DATE          NOT NULL,
    file_name         VARCHAR(255)  NOT NULL,
    file_sha256       CHAR(64)      NOT NULL,
    file_size         BIGINT        NOT NULL,
    entry_count       BIGINT        NOT NULL,
    line_count        BIGINT        NOT NULL,
    total_debit       DECIMAL(18,0) NOT NULL,
    total_credit      DECIMAL(18,0) NOT NULL,
    document_id       BIGINT        NULL,
    manual_version    VARCHAR(20)   NOT NULL,
    exported_by       BIGINT        NULL,
    exported_by_name  VARCHAR(100)  NULL,
    exported_at       DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE (tenant_id, finalize_event_id)
);

-- V295（#1579）: 期ごとの帳簿ZIPの文書種別と catalog 行
INSERT INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported)
SELECT 'GL_PERIOD_ARCHIVE', '会計帳簿の期別保存ZIP', 'INTERNAL', 10, 'TRANSACTION_DATE', 1
WHERE NOT EXISTS (SELECT 1 FROM m_document_type WHERE code = 'GL_PERIOD_ARCHIVE');
INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'DOCUMENT:GL_PERIOD_ARCHIVE', 'FILE_OBJECT', 't_document_version.storage_key', 'document-file',
       'NOT_ATTRIBUTABLE', 'pii-inventory.md#DB-017'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'DOCUMENT:GL_PERIOD_ARCHIVE');

-- V296（#1577）: 国税庁の勘定科目コード表と、電子申告用のファイルを出した記録（追記専用）。コード表の行は V297 を使うtestだけが入れる
CREATE TABLE IF NOT EXISTS m_gl_etax_code (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    table_version   VARCHAR(10)  NOT NULL,
    industry_code   CHAR(2)      NOT NULL,
    statement_type  VARCHAR(2)   NOT NULL,
    code            VARCHAR(20)  NOT NULL,
    label           VARCHAR(200) NOT NULL,
    level_no        INT          NOT NULL,
    title_flag      TINYINT      NOT NULL DEFAULT 0,
    total_flag      TINYINT      NOT NULL DEFAULT 0,
    repeat_kind     VARCHAR(10)  NULL,
    section_name    VARCHAR(100) NOT NULL,
    sort_no         INT          NOT NULL,
    UNIQUE (table_version, statement_type, code)
);
CREATE TABLE IF NOT EXISTS t_gl_etax_export (
    id               BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100)  NOT NULL,
    legal_entity_id  BIGINT        NOT NULL,
    period_id        BIGINT        NOT NULL,
    statement_id     BIGINT        NOT NULL,
    export_kind      VARCHAR(20)   NOT NULL,
    target_code      VARCHAR(20)   NOT NULL,
    format_version   VARCHAR(20)   NOT NULL,
    file_name        VARCHAR(125)  NOT NULL,
    file_sha256      CHAR(64)      NOT NULL,
    file_size        BIGINT        NOT NULL,
    input_json       LONGTEXT      NULL,
    exported_by      BIGINT        NULL,
    exported_by_name VARCHAR(100)  NULL,
    exported_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

-- V298（#1578）: 勘定科目内訳明細書の様式と、人が入れる行。様式の行は V299 を使うtestだけが入れる
CREATE TABLE IF NOT EXISTS m_etax_form (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    form_code       VARCHAR(10)  NOT NULL,
    form_version    VARCHAR(10)  NOT NULL,
    effective_from  DATE         NOT NULL,
    section_code    VARCHAR(10)  NOT NULL,
    section_name    VARCHAR(100) NOT NULL,
    column_no       INT          NOT NULL,
    column_name     VARCHAR(100) NOT NULL,
    data_type       VARCHAR(20)  NOT NULL,
    max_length      INT          NOT NULL,
    required_flag   TINYINT      NOT NULL DEFAULT 0,
    total_row_flag  TINYINT      NOT NULL DEFAULT 0,
    allowed_values  VARCHAR(1000) NULL,
    UNIQUE (form_code, form_version, section_code, column_no)
);
CREATE TABLE IF NOT EXISTS t_gl_etax_form_row (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id       VARCHAR(100) NOT NULL,
    legal_entity_id BIGINT       NOT NULL,
    period_id       BIGINT       NOT NULL,
    form_code       VARCHAR(10)  NOT NULL,
    section_code    VARCHAR(10)  NOT NULL,
    row_kind        VARCHAR(20)  NOT NULL,
    source_key      VARCHAR(300) NULL,
    values_json     LONGTEXT     NOT NULL,
    always_list     TINYINT      NOT NULL DEFAULT 0,
    route_section   VARCHAR(10)  NULL,
    created_by      BIGINT       NULL,
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_by      BIGINT       NULL,
    updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version         INT          NOT NULL DEFAULT 0,
    deleted_flag    TINYINT      NOT NULL DEFAULT 0,
    CONSTRAINT chk_gl_etax_form_row_kind CHECK ((row_kind = 'MANUAL' AND source_key IS NULL)
        OR (row_kind = 'SUPPLEMENT' AND source_key IS NOT NULL))
);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'GL_ETAX_FORM_ROW', 'DB_COLUMN', 't_gl_etax_form_row', NULL, 'UNKNOWN', 'pii-inventory.md#DB-193'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'GL_ETAX_FORM_ROW');

-- V300（#1580）: 償却資産の種類別明細書CSVを出した記録と増減行の写し（追記専用）
CREATE TABLE IF NOT EXISTS t_eltax_asset_export (
    id                     BIGINT        AUTO_INCREMENT PRIMARY KEY,
    tenant_id              VARCHAR(100)  NOT NULL,
    legal_entity_id        BIGINT        NOT NULL,
    report_year            INT           NOT NULL,
    submission_group_code  VARCHAR(5)    NOT NULL,
    submission_office_code VARCHAR(3)    NOT NULL,
    submission_name        VARCHAR(100)  NULL,
    owner_code             VARCHAR(20)   NULL,
    file_name              VARCHAR(125)  NOT NULL,
    sha256                 CHAR(64)      NOT NULL,
    file_size              BIGINT        NOT NULL,
    line_count             INT           NOT NULL,
    exported_by            BIGINT        NULL,
    exported_by_name       VARCHAR(100)  NULL,
    exported_at            DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    created_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);
CREATE TABLE IF NOT EXISTS t_eltax_asset_export_line (
    id                BIGINT        AUTO_INCREMENT PRIMARY KEY,
    export_id         BIGINT        NOT NULL,
    tenant_id         VARCHAR(100)  NOT NULL,
    legal_entity_id   BIGINT        NOT NULL,
    asset_id          BIGINT        NOT NULL,
    asset_code        VARCHAR(40)   NOT NULL,
    change_type       TINYINT       NOT NULL,
    change_reason     TINYINT       NULL,
    asset_name        VARCHAR(200)  NOT NULL,
    depreciable_type  INT           NULL,
    quantity          INT           NOT NULL,
    acquisition_date  DATE          NULL,
    acquisition_cost  DECIMAL(18,0) NULL,
    useful_life_years INT           NULL,
    reason            VARCHAR(500)  NULL,
    created_at        DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

-- V301（#1574 切り替え部分）: 正式帳簿の切り替え状態・確認表の手動項目・追記専用履歴
CREATE TABLE IF NOT EXISTS t_gl_ledger_switch (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    period_id        BIGINT       NOT NULL,
    status           VARCHAR(20)  NOT NULL DEFAULT 'PREPARING',
    switched_at      DATETIME(3)  NULL,
    switched_by      BIGINT       NULL,
    reverted_at      DATETIME(3)  NULL,
    reverted_by      BIGINT       NULL,
    revert_reason    VARCHAR(1000) NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version          INT          NOT NULL DEFAULT 0,
    UNIQUE (tenant_id, legal_entity_id, period_id),
    CONSTRAINT chk_gl_ledger_switch_status CHECK (status IN ('PREPARING', 'SWITCHED', 'REVERTED'))
);
CREATE TABLE IF NOT EXISTS t_gl_switch_check (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    switch_id        BIGINT       NOT NULL,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    item_key         VARCHAR(50)  NOT NULL,
    done_flag        TINYINT      NOT NULL DEFAULT 0,
    done_at          DATETIME(3)  NULL,
    done_by          BIGINT       NULL,
    note             VARCHAR(1000) NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    version          INT          NOT NULL DEFAULT 0,
    UNIQUE (switch_id, item_key),
    CONSTRAINT chk_gl_switch_check_done CHECK (done_flag IN (0, 1))
);
CREATE TABLE IF NOT EXISTS t_gl_switch_event (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    switch_id        BIGINT       NOT NULL,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    event_type       VARCHAR(20)  NOT NULL,
    item_key         VARCHAR(50)  NULL,
    detail           VARCHAR(1000) NULL,
    actor_id         BIGINT       NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT chk_gl_switch_event_type CHECK (event_type IN ('CHECK', 'SWITCH', 'REVERT'))
);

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

-- V302（GL-R02 #1646）: 元データごとの今の自動仕訳（二重計上の防止）
CREATE TABLE IF NOT EXISTS t_gl_active_source_entry (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    source_type      VARCHAR(40)  NOT NULL,
    source_key       VARCHAR(80)  NOT NULL,
    entry_id         BIGINT       NOT NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_gl_active_source UNIQUE (tenant_id, legal_entity_id, source_type, source_key),
    CONSTRAINT uk_gl_active_source_entry UNIQUE (entry_id)
);

-- V303（GL-R16 #1646）: 仕訳の即時確定の依頼番号
CREATE TABLE IF NOT EXISTS t_gl_direct_post_request (
    id               BIGINT       AUTO_INCREMENT PRIMARY KEY,
    tenant_id        VARCHAR(100) NOT NULL,
    legal_entity_id  BIGINT       NOT NULL,
    request_key      VARCHAR(64)  NOT NULL,
    entry_id         BIGINT       NULL,
    created_at       DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_gl_direct_post_request UNIQUE (tenant_id, legal_entity_id, request_key)
);
