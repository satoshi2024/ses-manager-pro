-- ============================================================
-- V300: eLTAX 償却資産の種類別明細書（AC-16 #1580）
--   - t_fixed_asset へ償却資産申告用の列を追加（種類・提出先・申告可否の上書き・数量・所有者コード）
--   - t_eltax_asset_export / t_eltax_asset_export_line（出した記録。追記専用。
--     翌年の増減は、この記録の増減を積み上げて前回までの保有を復元して比べる）
-- 資産コードは既存の t_fixed_asset.asset_code を使う（列は足さない）。
-- ============================================================

ALTER TABLE t_fixed_asset
    ADD COLUMN elt_depreciable_type       INT          NULL COMMENT '償却資産の種類（1=構築物 2=機械 3=船舶 4=航空機 5=車両 6=工具・器具・備品）',
    ADD COLUMN elt_submission_group_code  VARCHAR(5)   NULL COMMENT '提出先の団体コード（5桁）',
    ADD COLUMN elt_submission_office_code VARCHAR(3)   NULL COMMENT '提出先の区・事務所コード（3桁）',
    ADD COLUMN elt_submission_name        VARCHAR(100) NULL COMMENT '提出先の名前（表示用）',
    ADD COLUMN elt_report_flag            TINYINT      NULL COMMENT '申告に出すかどうかの上書き（1=出す 0=出さない NULL=初期値判定）',
    ADD COLUMN elt_report_reason          VARCHAR(200) NULL COMMENT '上書きした理由',
    ADD COLUMN elt_quantity               INT          NOT NULL DEFAULT 1 COMMENT '数量',
    ADD COLUMN elt_owner_code             VARCHAR(20)  NULL COMMENT '所有者コード（自治体から通知されたもの。初めての年は空）',
    ADD CONSTRAINT chk_fa_elt_type CHECK (elt_depreciable_type IS NULL OR elt_depreciable_type BETWEEN 1 AND 6),
    ADD CONSTRAINT chk_fa_elt_report_flag CHECK (elt_report_flag IS NULL OR elt_report_flag IN (0, 1)),
    ADD CONSTRAINT chk_fa_elt_quantity CHECK (elt_quantity BETWEEN 1 AND 999);

CREATE TABLE t_eltax_asset_export (
    id                     BIGINT        AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    tenant_id              VARCHAR(100)  NOT NULL COMMENT 'テナントID',
    legal_entity_id        BIGINT        NOT NULL COMMENT '法人ID',
    report_year            INT           NOT NULL COMMENT '申告年度（1月1日現在の年）',
    submission_group_code  VARCHAR(5)    NOT NULL COMMENT '提出先の団体コード（5桁）',
    submission_office_code VARCHAR(3)    NOT NULL COMMENT '提出先の区・事務所コード（3桁）',
    submission_name        VARCHAR(100)  NULL COMMENT '提出先の名前（出した時点の写し）',
    owner_code             VARCHAR(20)   NULL COMMENT '所有者コード（出した時点の写し）',
    file_name              VARCHAR(125)  NOT NULL COMMENT 'file名',
    sha256                 CHAR(64)      NOT NULL COMMENT 'fileのSHA-256',
    file_size              BIGINT        NOT NULL COMMENT 'fileの大きさ（byte）',
    line_count             INT           NOT NULL COMMENT '増減の行数（0件の年も記録する）',
    exported_by            BIGINT        NULL COMMENT '出した人のID',
    exported_by_name       VARCHAR(100)  NULL COMMENT '出した人の名前（その時点の写し）',
    exported_at            DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '出した日時',
    created_at             DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    INDEX idx_eltax_asset_export_scope (tenant_id, legal_entity_id, report_year, submission_group_code, submission_office_code, id),
    CONSTRAINT chk_eltax_asset_export_year CHECK (report_year BETWEEN 2000 AND 2100),
    CONSTRAINT chk_eltax_asset_export_lines CHECK (line_count >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='償却資産の種類別明細書CSVを出した記録（追記専用・AC-16 #1580）';

CREATE TABLE t_eltax_asset_export_line (
    id                BIGINT        AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    export_id         BIGINT        NOT NULL COMMENT '出した記録ID',
    tenant_id         VARCHAR(100)  NOT NULL COMMENT 'テナントID',
    legal_entity_id   BIGINT        NOT NULL COMMENT '法人ID',
    asset_id          BIGINT        NOT NULL COMMENT '固定資産ID',
    asset_code        VARCHAR(40)   NOT NULL COMMENT '資産コード（出した時点の写し）',
    change_type       TINYINT       NOT NULL COMMENT '増減区分（1=増加・全資産 2=減少）',
    change_reason     TINYINT       NULL COMMENT '減少の事由（1=売却 2=減失 3=移動 4=その他）',
    asset_name        VARCHAR(200)  NOT NULL COMMENT '名称（出した時点の写し）',
    depreciable_type  INT           NULL COMMENT '償却資産の種類（出した時点の写し）',
    quantity          INT           NOT NULL COMMENT '数量（出した時点の写し）',
    acquisition_date  DATE          NULL COMMENT '取得日（出した時点の写し）',
    acquisition_cost  DECIMAL(18,0) NULL COMMENT '取得価額・整数円（出した時点の写し）',
    useful_life_years INT           NULL COMMENT '耐用年数（出した時点の写し）',
    reason            VARCHAR(500)  NULL COMMENT '増減の理由（画面表示用）',
    created_at        DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '作成日時',
    INDEX idx_eltax_asset_line_export (export_id, id),
    INDEX idx_eltax_asset_line_asset (tenant_id, legal_entity_id, asset_id),
    CONSTRAINT fk_eltax_asset_line_export FOREIGN KEY (export_id) REFERENCES t_eltax_asset_export(id)
        ON UPDATE CASCADE ON DELETE RESTRICT,
    CONSTRAINT chk_eltax_asset_line_change CHECK (change_type IN (1, 2)),
    CONSTRAINT chk_eltax_asset_line_reason CHECK (change_reason IS NULL OR change_reason BETWEEN 1 AND 4),
    CONSTRAINT chk_eltax_asset_line_type CHECK (depreciable_type IS NULL OR depreciable_type BETWEEN 1 AND 6)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='償却資産の種類別明細書CSVの増減行の写し（追記専用・AC-16 #1580）';

DROP TRIGGER IF EXISTS trg_eltax_asset_export_no_update;
CREATE TRIGGER trg_eltax_asset_export_no_update BEFORE UPDATE ON t_eltax_asset_export
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_eltax_asset_export is append-only';

DROP TRIGGER IF EXISTS trg_eltax_asset_export_no_delete;
CREATE TRIGGER trg_eltax_asset_export_no_delete BEFORE DELETE ON t_eltax_asset_export
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_eltax_asset_export is append-only';

DROP TRIGGER IF EXISTS trg_eltax_asset_line_no_update;
CREATE TRIGGER trg_eltax_asset_line_no_update BEFORE UPDATE ON t_eltax_asset_export_line
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_eltax_asset_export_line is append-only';

DROP TRIGGER IF EXISTS trg_eltax_asset_line_no_delete;
CREATE TRIGGER trg_eltax_asset_line_no_delete BEFORE DELETE ON t_eltax_asset_export_line
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_eltax_asset_export_line is append-only';
