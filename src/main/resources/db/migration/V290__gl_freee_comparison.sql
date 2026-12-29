-- ============================================================
-- V290: freee との月次比較（AC-10 #1574 比較部分のみ）
--   - m_gl_freee_account_mapping  freee 科目と m_gl_account の対応表
--   - t_gl_freee_trial_snapshot   試算表（trial_bs / trial_pl / CSV）の取込値と取込日時
--   - t_gl_freee_trial_row        取込値の科目行（取込時点の値をそのまま残す）
--   - t_gl_freee_journal_import   freee 仕訳帳 CSV の取込
--   - t_gl_freee_journal_line     freee 仕訳帳 CSV の明細行
--   - t_gl_freee_comparison       法人×月の比較状態（一致の記録・再確認）
--   - t_gl_freee_diff_reason      差の理由とメモ（対象ごとの指紋つき）
-- 切り替え確認表・送信停止・保存手順（段8）は含まない。
-- API の根は既存の /api/general-ledger 配下のため、メニュー・権限 seed の追加は無い
-- （general-ledger.* は V283 で登録済み）。
-- ============================================================

CREATE TABLE m_gl_freee_account_mapping (
    id                    BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id             VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id       BIGINT       NOT NULL COMMENT '法人ID',
    freee_account_item_id BIGINT       NULL COMMENT 'freee 勘定科目ID（CSV取込のみの場合はNULL可）',
    freee_account_name    VARCHAR(200) NOT NULL COMMENT 'freee 勘定科目名（取込時点の名称）',
    gl_account_id         BIGINT       NOT NULL COMMENT '対応する m_gl_account.id',
    created_by            BIGINT       NULL COMMENT '作成者',
    created_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_by            BIGINT       NULL COMMENT '更新者',
    updated_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    version               INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    UNIQUE KEY uk_gl_freee_map_item (tenant_id, legal_entity_id, freee_account_item_id),
    INDEX idx_gl_freee_map_name (tenant_id, legal_entity_id, freee_account_name),
    INDEX idx_gl_freee_map_gl (tenant_id, legal_entity_id, gl_account_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='freee 科目と自社科目の対応表（法人ごと）';

CREATE TABLE t_gl_freee_trial_snapshot (
    id                BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id         VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id   BIGINT       NOT NULL COMMENT '法人ID',
    target_month      VARCHAR(7)   NOT NULL COMMENT '対象月（yyyy-MM）',
    source            VARCHAR(20)  NOT NULL COMMENT 'API / CSV',
    up_to_date        TINYINT      NOT NULL DEFAULT 1 COMMENT 'freee 集計が最新か（CSV取込は1）',
    up_to_date_reasons VARCHAR(1000) NULL COMMENT 'up_to_date=false の理由（code: message を連結）',
    included_report_types VARCHAR(10)  NULL COMMENT 'この取込が対象にした区分（BS / PL / BS,PL。NULL時はAPIなら両方・CSVなら行のある区分）',
    freee_company_id  BIGINT       NULL COMMENT 'freee 事業所ID（API取込時）',
    fetched_at        DATETIME(3)  NOT NULL COMMENT '取込日時（後で freee 側が直されたときに分かるよう残す）',
    fetched_by        BIGINT       NULL COMMENT '取込実行者',
    created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    INDEX idx_gl_freee_trial_snap (tenant_id, legal_entity_id, target_month, fetched_at),
    CONSTRAINT chk_gl_freee_trial_source CHECK (source IN ('API', 'CSV')),
    CONSTRAINT chk_gl_freee_trial_included CHECK (included_report_types IS NULL OR included_report_types IN ('BS', 'PL', 'BS,PL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='freee 試算表の取込スナップショット（月ごと・取込のたびに追記）';

CREATE TABLE t_gl_freee_trial_row (
    id                    BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id             VARCHAR(100) NOT NULL COMMENT 'テナントID',
    snapshot_id           BIGINT       NOT NULL COMMENT 't_gl_freee_trial_snapshot.id',
    report_type           VARCHAR(10)  NOT NULL COMMENT 'BS / PL',
    freee_account_item_id BIGINT       NULL COMMENT 'freee 勘定科目ID（CSVで不明な場合はNULL）',
    freee_account_name    VARCHAR(200) NOT NULL COMMENT 'freee 勘定科目名',
    opening_balance       DECIMAL(18,0) NOT NULL DEFAULT 0 COMMENT '期首残高（freee の表示符号のまま）',
    debit_amount          DECIMAL(18,0) NOT NULL DEFAULT 0 COMMENT '期間借方金額',
    credit_amount         DECIMAL(18,0) NOT NULL DEFAULT 0 COMMENT '期間貸方金額',
    closing_balance       DECIMAL(18,0) NOT NULL DEFAULT 0 COMMENT '期末残高（freee の表示符号のまま）',
    INDEX idx_gl_freee_trial_row_snap (tenant_id, snapshot_id),
    CONSTRAINT chk_gl_freee_trial_report CHECK (report_type IN ('BS', 'PL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='freee 試算表の取込行（科目ごと）';

CREATE TABLE t_gl_freee_journal_import (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id       VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id BIGINT       NOT NULL COMMENT '法人ID',
    target_month    VARCHAR(7)   NOT NULL COMMENT '対象月（yyyy-MM）',
    source          VARCHAR(20)  NOT NULL DEFAULT 'CSV' COMMENT 'CSV（仕訳帳CSV取込）',
    fetched_at      DATETIME(3)  NOT NULL COMMENT '取込日時',
    fetched_by      BIGINT       NULL COMMENT '取込実行者',
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    INDEX idx_gl_freee_journal_imp (tenant_id, legal_entity_id, target_month, fetched_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='freee 仕訳帳CSVの取込（月ごと・取込のたびに追記）';

CREATE TABLE t_gl_freee_journal_line (
    id                    BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id             VARCHAR(100) NOT NULL COMMENT 'テナントID',
    import_id             BIGINT       NOT NULL COMMENT 't_gl_freee_journal_import.id',
    line_no               INT          NOT NULL COMMENT 'CSV行番号（1始まり）',
    transaction_date      DATE         NOT NULL COMMENT '取引日',
    side                  VARCHAR(10)  NOT NULL COMMENT 'DEBIT / CREDIT',
    freee_account_item_id BIGINT       NULL COMMENT 'freee 勘定科目ID（CSVに無い場合はNULL）',
    freee_account_name    VARCHAR(200) NOT NULL COMMENT 'freee 勘定科目名',
    amount                DECIMAL(18,0) NOT NULL COMMENT '金額（円、正の値）',
    summary               VARCHAR(500) NULL COMMENT '摘要',
    INDEX idx_gl_freee_journal_line_imp (tenant_id, import_id),
    CONSTRAINT chk_gl_freee_journal_side CHECK (side IN ('DEBIT', 'CREDIT')),
    CONSTRAINT chk_gl_freee_journal_amount CHECK (amount > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='freee 仕訳帳CSVの明細行';

CREATE TABLE t_gl_freee_comparison (
    id                  BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id           VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id     BIGINT       NOT NULL COMMENT '法人ID',
    target_month        VARCHAR(7)   NOT NULL COMMENT '対象月（yyyy-MM）',
    status              VARCHAR(20)  NOT NULL DEFAULT 'IN_PROGRESS' COMMENT 'IN_PROGRESS / AGREED / RECHECK',
    agreed_at           DATETIME(3)  NULL COMMENT '一致と記録した日時',
    agreed_by           BIGINT       NULL COMMENT '一致と記録した人',
    agreed_snapshot_id  BIGINT       NULL COMMENT '一致記録時の試算表スナップショットID',
    agreed_fingerprint  VARCHAR(64)  NULL COMMENT '一致記録時の数値の指紋（SHA-256 hex）',
    created_at          DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_at          DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    version             INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    UNIQUE KEY uk_gl_freee_comparison_month (tenant_id, legal_entity_id, target_month),
    CONSTRAINT chk_gl_freee_comparison_status CHECK (status IN ('IN_PROGRESS', 'AGREED', 'RECHECK'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='freee との月次比較の状態（法人×月）';

CREATE TABLE t_gl_freee_diff_reason (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id       VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id BIGINT       NOT NULL COMMENT '法人ID',
    target_month    VARCHAR(7)   NOT NULL COMMENT '対象月（yyyy-MM）',
    target_type     VARCHAR(20)  NOT NULL COMMENT 'ACCOUNT / JOURNAL_FREEE / JOURNAL_LOCAL',
    target_key      VARCHAR(100) NOT NULL COMMENT '科目ID / freee明細行ID / 自社仕訳ID',
    reason_code     VARCHAR(30)  NOT NULL COMMENT 'DATE_BASIS / TAX_CALC / LOCAL_MISSING / FREEE_MISSING / LOCAL_BUG / FREEE_INPUT_ERROR',
    memo            VARCHAR(1000) NULL COMMENT 'メモ',
    diff_fingerprint VARCHAR(64) NOT NULL COMMENT '理由を付けた時点の差の指紋（数値が変わると理由は効かなくなる）',
    created_by      BIGINT       NULL COMMENT '作成者',
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_by      BIGINT       NULL COMMENT '更新者',
    updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    UNIQUE KEY uk_gl_freee_diff_reason (tenant_id, legal_entity_id, target_month, target_type, target_key),
    CONSTRAINT chk_gl_freee_diff_type CHECK (target_type IN ('ACCOUNT', 'JOURNAL_FREEE', 'JOURNAL_LOCAL')),
    CONSTRAINT chk_gl_freee_diff_reason CHECK (reason_code IN
        ('DATE_BASIS', 'TAX_CALC', 'LOCAL_MISSING', 'FREEE_MISSING', 'LOCAL_BUG', 'FREEE_INPUT_ERROR'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='freee との差の理由とメモ';
