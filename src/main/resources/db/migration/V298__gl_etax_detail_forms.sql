-- #1578 勘定科目内訳明細書: 様式の定義（版ごと）と、期ごとに人が入れる行
--   行は V299 で入れる。

CREATE TABLE m_etax_form (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    form_code       VARCHAR(10)  NOT NULL COMMENT '様式ID（HOI010 など）',
    form_version    VARCHAR(10)  NOT NULL COMMENT '様式の版（file名に使う）',
    effective_from  DATE         NOT NULL COMMENT 'この日以後に終わる事業年度に使う',
    section_code    VARCHAR(10)  NOT NULL COMMENT 'フォーマット区分（1、4-1 など）',
    section_name    VARCHAR(100) NOT NULL COMMENT 'フォーマット区分の名前',
    column_no       INT          NOT NULL COMMENT '項番',
    column_name     VARCHAR(100) NOT NULL COMMENT '項目名',
    data_type       VARCHAR(20)  NOT NULL COMMENT '値の種類（ZENKAKU / AMOUNT / REG_NO など）',
    max_length      INT          NOT NULL COMMENT '文字数の上限',
    required_flag   TINYINT      NOT NULL DEFAULT 0 COMMENT '1=必ず書く列',
    total_row_flag  TINYINT      NOT NULL DEFAULT 0 COMMENT '1=合計の行にも書く列',
    allowed_values  VARCHAR(1000) NULL COMMENT '選べる値（値:名前 のカンマ区切り）',
    UNIQUE KEY uk_etax_form_column (form_code, form_version, section_code, column_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='e-Tax 勘定科目内訳明細書の様式（AC-14 #1578）';

CREATE TABLE t_gl_etax_form_row (
    id              BIGINT       AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id       VARCHAR(100) NOT NULL COMMENT 'テナントID',
    legal_entity_id BIGINT       NOT NULL COMMENT '法人ID',
    period_id       BIGINT       NOT NULL COMMENT '会計期間ID',
    form_code       VARCHAR(10)  NOT NULL COMMENT '様式ID',
    section_code    VARCHAR(10)  NOT NULL COMMENT 'フォーマット区分',
    row_kind        VARCHAR(20)  NOT NULL COMMENT 'MANUAL=人が足した行 / SUPPLEMENT=帳簿から作る行への補い',
    source_key      VARCHAR(300) NULL COMMENT '補う行の鍵（科目コードと相手先）。MANUAL は NULL',
    values_json     LONGTEXT     NOT NULL COMMENT '項番ごとの値（役員の氏名・給与などを含む）',
    always_list     TINYINT      NOT NULL DEFAULT 0 COMMENT '1=金額によらず1行ずつ書く（役員・株主・関係会社、税金の還付金）',
    route_section   VARCHAR(10)  NULL COMMENT 'この相手の額を、人が足した行で内訳にするフォーマット区分',
    created_by      BIGINT       NULL COMMENT '作成者ID',
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    updated_by      BIGINT       NULL COMMENT '更新者ID',
    updated_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '更新日時',
    version         INT          NOT NULL DEFAULT 0 COMMENT '楽観ロック',
    deleted_flag    TINYINT      NOT NULL DEFAULT 0 COMMENT '論理削除',
    INDEX idx_gl_etax_form_row_period (tenant_id, legal_entity_id, period_id, form_code, section_code),
    CONSTRAINT chk_gl_etax_form_row_kind CHECK ((row_kind = 'MANUAL' AND source_key IS NULL)
        OR (row_kind = 'SUPPLEMENT' AND source_key IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='勘定科目内訳明細書に人が入れた値（期ごと・AC-14 #1578）';

-- 役員の氏名・住所・給与、個人の貸主・借入先を含むため、個人情報の catalog に登録する
INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'GL_ETAX_FORM_ROW', 'DB_COLUMN', 't_gl_etax_form_row', NULL, 'UNKNOWN', 'pii-inventory.md#DB-193'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'GL_ETAX_FORM_ROW');
