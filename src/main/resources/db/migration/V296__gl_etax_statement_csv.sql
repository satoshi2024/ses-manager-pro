-- #1577 電子申告用のファイル（財務諸表 HOT010）: 国税庁の勘定科目コード表と、出した記録
--   科目ごとの対応は、既にある m_gl_account.etax_account_code を使う（列は足さない）。

CREATE TABLE m_gl_etax_code (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    table_version   VARCHAR(10)  NOT NULL COMMENT 'コード表の版（国税庁の公表年版）',
    industry_code   CHAR(2)      NOT NULL COMMENT '業種番号（10=一般商工業、00=業種の区別なし）',
    statement_type  VARCHAR(2)   NOT NULL COMMENT 'BS / PL / SS / NT',
    code            VARCHAR(20)  NOT NULL COMMENT '勘定科目コード',
    label           VARCHAR(200) NOT NULL COMMENT '標準の科目名',
    level_no        INT          NOT NULL COMMENT 'コード表の階層番号',
    title_flag      TINYINT      NOT NULL DEFAULT 0 COMMENT '1=タイトル項目（値を入れない）',
    total_flag      TINYINT      NOT NULL DEFAULT 0 COMMENT '1=合計の科目',
    repeat_kind     VARCHAR(10)  NULL COMMENT '繰り返し設定可能: UPPER=上位 / OPTIONAL=任意 / REQUIRED=必須。NULL=1回だけ',
    section_name    VARCHAR(100) NOT NULL COMMENT '勘定科目区分',
    sort_no         INT          NOT NULL COMMENT 'コード表の順番',
    UNIQUE KEY uk_gl_etax_code (table_version, statement_type, code),
    INDEX idx_gl_etax_code_sort (table_version, statement_type, sort_no),
    CONSTRAINT chk_gl_etax_code_type CHECK (statement_type IN ('BS', 'PL', 'SS', 'NT')),
    CONSTRAINT chk_gl_etax_code_repeat CHECK (repeat_kind IS NULL OR repeat_kind IN ('UPPER', 'OPTIONAL', 'REQUIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='国税庁の勘定科目コード表（版ごと・AC-13 #1577）';

CREATE TABLE t_gl_etax_export (
    id               BIGINT        AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id        VARCHAR(100)  NOT NULL COMMENT 'テナントID',
    legal_entity_id  BIGINT        NOT NULL COMMENT '法人ID',
    period_id        BIGINT        NOT NULL COMMENT '会計期間ID',
    statement_id     BIGINT        NOT NULL COMMENT '元にした決算書の版（t_gl_statement.id）',
    export_kind      VARCHAR(20)   NOT NULL COMMENT 'STATEMENT=財務諸表 / DETAIL=勘定科目内訳明細書',
    target_code      VARCHAR(20)   NOT NULL COMMENT 'BS / PL / SS / NT / ALL、または様式の番号',
    format_version   VARCHAR(20)   NOT NULL COMMENT '様式・コード表の版',
    file_name        VARCHAR(125)  NOT NULL COMMENT 'file名',
    file_sha256      CHAR(64)      NOT NULL COMMENT 'fileのSHA-256',
    file_size        BIGINT        NOT NULL COMMENT 'fileの大きさ（byte）',
    input_json       LONGTEXT      NULL COMMENT '財務諸表を作ったときの会社名と科目の対応（同じ版から同じ中身を作るための写し）',
    exported_by      BIGINT        NULL COMMENT '出した人のID',
    exported_by_name VARCHAR(100)  NULL COMMENT '出した人の名前（その時点の写し）',
    exported_at      DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '出した日時',
    INDEX idx_gl_etax_export_period (tenant_id, legal_entity_id, period_id, id),
    INDEX idx_gl_etax_export_statement (statement_id, export_kind, id),
    CONSTRAINT chk_gl_etax_export_kind CHECK (export_kind IN ('STATEMENT', 'DETAIL')),
    CONSTRAINT chk_gl_etax_export_input CHECK (export_kind <> 'STATEMENT' OR input_json IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='電子申告用のファイルを出した記録（追記専用・AC-13/AC-14 #1577 #1578）';

DROP TRIGGER IF EXISTS trg_gl_etax_export_no_update;
CREATE TRIGGER trg_gl_etax_export_no_update BEFORE UPDATE ON t_gl_etax_export
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_etax_export is append-only';

DROP TRIGGER IF EXISTS trg_gl_etax_export_no_delete;
CREATE TRIGGER trg_gl_etax_export_no_delete BEFORE DELETE ON t_gl_etax_export
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_gl_etax_export is append-only';
