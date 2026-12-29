-- ============================================================
-- V291: 銀行明細CSV取込・対応づけ・残高照合（AC-09 #1573）
--   - t_bank_statement_import  取込file（元fileは文書保管へ、SHA-256で重複拒否）
--   - t_bank_statement_line    明細行（入金/出金・取引後残高・摘要・状態）
--   - t_bank_statement_line_link 明細と業務データ/仕訳の対応づけ（二重防止）
--   - m_bank_rule              摘要の規則（科目候補。45円手数料戻りは組込み候補）
--   - t_issuer_bank_account    店番号と入金取込元（freee/CSV）の口座ごと選択
--   - t_bank_deposit           CSV由来の入金も同じ消込画面で扱えるよう列追加
--   APIは既存 /api/general-ledger 配下のため、新しい権限seed・menuは不要
--   （general-ledger.* と general-ledger menu は V283 で登録済み）。
-- ============================================================

ALTER TABLE t_issuer_bank_account
    ADD COLUMN branch_number       VARCHAR(10) NULL COMMENT '店番号（銀行CSVの口座一致確認用）' AFTER branch_name,
    ADD COLUMN deposit_source      VARCHAR(10) NOT NULL DEFAULT 'FREEE'
        COMMENT '入金消込の取込元（FREEE/CSV。口座ごとにどちらか1つ）' AFTER account_holder_kana,
    ADD COLUMN freee_walletable_id BIGINT NULL
        COMMENT 'freeeの銀行口座ID（walletable_id。口座ごとのfreee取得で他口座を混ぜないため）' AFTER deposit_source;

CREATE TABLE t_bank_statement_import (
    id                    BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id             VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id       BIGINT       NOT NULL COMMENT '法人ID',
    bank_account_id       BIGINT       NOT NULL COMMENT '法人の口座（t_issuer_bank_account.id）',
    format_code           VARCHAR(40)  NOT NULL COMMENT '形式（TRUNK_WEB_PASSBOOK_CSV 等）',
    file_name             VARCHAR(255) NOT NULL COMMENT '元のfile名',
    file_sha256           CHAR(64)     NOT NULL COMMENT '元fileのSHA-256（同じfileの再取込拒否）',
    stored_name           VARCHAR(255) NOT NULL COMMENT '文書保管の保存名（元file再取得用）',
    file_size             BIGINT       NOT NULL COMMENT '元fileの大きさ（byte）',
    period_from           DATE         NOT NULL COMMENT '対象日（自）',
    period_to             DATE         NOT NULL COMMENT '対象日（至）',
    opening_balance       DECIMAL(18,0) NOT NULL COMMENT '始まりの残高',
    closing_balance       DECIMAL(18,0) NOT NULL COMMENT '終わりの残高',
    line_count            INT          NOT NULL COMMENT 'file内の明細件数（始まり残高行を除く）',
    imported_line_count   INT          NOT NULL COMMENT '新規に取り込んだ明細件数',
    duplicate_line_count  INT          NOT NULL COMMENT '重なりとして除いた明細件数',
    imported_by           BIGINT       NULL COMMENT '取り込んだ人',
    imported_at           DATETIME(3)  NOT NULL COMMENT '取り込んだ日時',
    created_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_at            DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    UNIQUE KEY uk_bank_stmt_import_sha (tenant_id, bank_account_id, file_sha256),
    INDEX idx_bank_stmt_import_account (tenant_id, bank_account_id, period_from, period_to),
    CONSTRAINT chk_bank_stmt_import_period CHECK (period_to >= period_from),
    CONSTRAINT chk_bank_stmt_import_counts CHECK (line_count >= 0 AND imported_line_count >= 0 AND duplicate_line_count >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='銀行明細CSVの取込記録（元fileは文書保管に元のまま保存）';

CREATE TABLE t_bank_statement_line (
    id                BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id         VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id   BIGINT       NOT NULL COMMENT '法人ID',
    bank_account_id   BIGINT       NOT NULL COMMENT '法人の口座（t_issuer_bank_account.id）',
    import_id         BIGINT       NOT NULL COMMENT '最初に取り込んだfile（t_bank_statement_import.id）',
    line_no           INT          NOT NULL COMMENT 'fileの中の行の順番（見出しを除く1始まり）',
    tx_date           DATE         NOT NULL COMMENT '取引日（対象日の範囲から年を決める）',
    direction         VARCHAR(10)  NOT NULL COMMENT 'DEPOSIT=入金 / WITHDRAWAL=出金',
    amount            DECIMAL(18,0) NOT NULL COMMENT '金額（円、正の値）',
    balance_after     DECIMAL(18,0) NOT NULL COMMENT '取引の後の残高',
    description       VARCHAR(500) NOT NULL DEFAULT '' COMMENT '摘要（空白を整えたもの）',
    counterparty_name VARCHAR(255) NULL COMMENT '摘要から取り出した相手',
    status            VARCHAR(20)  NOT NULL DEFAULT 'UNPROCESSED'
                      COMMENT 'UNPROCESSED=未処理 / POSTED=仕訳済 / EXCLUDED=対象外',
    exclude_reason    VARCHAR(500) NULL COMMENT '対象外にした理由',
    gl_entry_id       BIGINT       NULL COMMENT '直接作った確定仕訳（科目選択・振替・手数料）',
    version           INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    created_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_at        DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    INDEX idx_bank_stmt_line_account_date (tenant_id, bank_account_id, tx_date, id),
    INDEX idx_bank_stmt_line_status (tenant_id, legal_entity_id, status, tx_date),
    INDEX idx_bank_stmt_line_dedupe (tenant_id, bank_account_id, tx_date, direction, amount, balance_after),
    INDEX idx_bank_stmt_line_gl_entry (tenant_id, gl_entry_id),
    CONSTRAINT chk_bank_stmt_line_direction CHECK (direction IN ('DEPOSIT', 'WITHDRAWAL')),
    CONSTRAINT chk_bank_stmt_line_status CHECK (status IN ('UNPROCESSED', 'POSTED', 'EXCLUDED')),
    CONSTRAINT chk_bank_stmt_line_amount CHECK (amount > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='銀行明細の行（重なりは日付・入出金・金額・摘要・取引後残高の件数比較で除く）';

CREATE TABLE t_bank_statement_line_link (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id       VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id BIGINT       NOT NULL COMMENT '法人ID',
    line_id         BIGINT       NOT NULL COMMENT '明細行（t_bank_statement_line.id）',
    link_type       VARCHAR(30)  NOT NULL
                    COMMENT 'INVOICE_PAYMENT/BP_PAYMENT/EXPENSE_REQUEST/GL_ENTRY/TRANSFER_LINE',
    target_id       BIGINT       NOT NULL COMMENT '対応先ID（入金行/BP支払/経費/仕訳/相手明細行）',
    amount          DECIMAL(18,0) NOT NULL COMMENT '対応づけた金額（円）',
    fee_amount      DECIMAL(18,0) NOT NULL DEFAULT 0 COMMENT 'この対応に含む振込手数料（円）',
    gl_entry_id          BIGINT       NULL COMMENT '対応する確定仕訳（分かる場合）',
    created_by_statement TINYINT      NOT NULL DEFAULT 0 COMMENT '1=この明細の対応づけで業務データを作成/支払済にした / 0=既存へつないだだけ',
    created_by           BIGINT       NULL COMMENT '対応づけた人',
    created_at           DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    UNIQUE KEY uk_bank_stmt_link_line_target (line_id, link_type, target_id),
    UNIQUE KEY uk_bank_stmt_link_target (tenant_id, link_type, target_id),
    INDEX idx_bank_stmt_link_line (line_id),
    INDEX idx_bank_stmt_link_gl_entry (tenant_id, gl_entry_id),
    CONSTRAINT chk_bank_stmt_link_type CHECK (link_type IN
        ('INVOICE_PAYMENT', 'BP_PAYMENT', 'EXPENSE_REQUEST', 'GL_ENTRY', 'TRANSFER_LINE')),
    CONSTRAINT chk_bank_stmt_link_created CHECK (created_by_statement IN (0, 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='銀行明細と業務データ・仕訳の対応づけ（同じ業務データを2つの明細へつけない）';

CREATE TABLE m_bank_rule (
    id                 BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id          VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id    BIGINT       NOT NULL COMMENT '法人ID',
    bank_account_id    BIGINT       NOT NULL DEFAULT 0 COMMENT '口座ID（0=法人の全口座）',
    direction          VARCHAR(10)  NOT NULL COMMENT 'DEPOSIT/WITHDRAWAL/BOTH',
    match_type         VARCHAR(10)  NOT NULL DEFAULT 'CONTAINS' COMMENT 'CONTAINS/EXACT/PREFIX',
    pattern            VARCHAR(255) NOT NULL COMMENT '摘要の照合文字列（入力どおり）',
    normalized_pattern VARCHAR(255) NOT NULL COMMENT '正規化した照合文字列',
    account_code       VARCHAR(20)  NOT NULL COMMENT '候補の勘定科目コード',
    tax_code           VARCHAR(40)  NULL COMMENT '候補の税区分コード（NULLは科目の既定）',
    priority           INT          NOT NULL DEFAULT 100 COMMENT '小さいほど先に当てる',
    enabled            TINYINT      NOT NULL DEFAULT 1 COMMENT '1=有効 / 0=無効',
    created_by         BIGINT       NULL COMMENT '作成者',
    created_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_at         DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    version            INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
    UNIQUE KEY uk_bank_rule_pattern
        (tenant_id, legal_entity_id, bank_account_id, direction, match_type, normalized_pattern),
    INDEX idx_bank_rule_lookup (tenant_id, legal_entity_id, enabled, priority),
    CONSTRAINT chk_bank_rule_direction CHECK (direction IN ('DEPOSIT', 'WITHDRAWAL', 'BOTH')),
    CONSTRAINT chk_bank_rule_match CHECK (match_type IN ('CONTAINS', 'EXACT', 'PREFIX'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='銀行明細の摘要規則（例: 家賃→地代家賃。候補提示のみで自動確定しない）';

-- 入金消込（FR-09）へCSV由来の入金を載せる。freee由来の既存行は source_type=FREEE のまま。
ALTER TABLE t_bank_deposit
    MODIFY freee_deposit_id VARCHAR(64) NULL COMMENT 'freee側の入金明細ID（CSV由来はNULL）',
    ADD COLUMN tenant_id         VARCHAR(100) NULL COMMENT 'テナントID（CSV由来のみ）' AFTER id,
    ADD COLUMN legal_entity_id   BIGINT NULL COMMENT '法人ID（CSV由来のみ）' AFTER tenant_id,
    ADD COLUMN bank_account_id   BIGINT NULL COMMENT '入金口座（t_issuer_bank_account.id）' AFTER legal_entity_id,
    ADD COLUMN statement_line_id BIGINT NULL COMMENT '銀行明細行（t_bank_statement_line.id）' AFTER bank_account_id,
    ADD COLUMN source_type       VARCHAR(10) NOT NULL DEFAULT 'FREEE' COMMENT 'FREEE/CSV' AFTER statement_line_id,
    ADD UNIQUE KEY uk_bank_deposit_statement_line (statement_line_id);

-- 銀行明細から直接作る手数料・手数料戻りの仕訳規則（科目は画面の仕訳規則で変更可）
INSERT IGNORE INTO m_gl_posting_rule
    (tenant_id, legal_entity_id, rule_code, event_type, name, debit_account_code, credit_account_code, tax_code, date_basis, sort_order, enabled)
VALUES
    ('default', 0, 'BANK_STATEMENT_FEE', 'BANK_STATEMENT_LINE', '振込手数料（銀行明細）', '6180', '1120', 'PUR_10_INV', 'TX_DATE', 310, 1),
    ('default', 0, 'BANK_FEE_REFUND', 'BANK_STATEMENT_LINE', '振込手数料の戻り（支払手数料の減額）', '1120', '6180', 'PUR_RETURN_10', 'TX_DATE', 320, 1);
