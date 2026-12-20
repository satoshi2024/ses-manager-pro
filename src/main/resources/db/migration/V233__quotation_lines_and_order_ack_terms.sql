-- ============================================================
-- V233: 見積書の複数名明細・取引条件と注文請書の請書日・行条件（#825 / #826）
-- 前提は #823 の共通基盤（V230）のみ。V231（#827 BP注文書）・V232（#828 精算単位）
-- とは独立で、適用順は番号順。
-- 見積: t_quotation_line を新設し既存見積を1行へ移行する。親の engineer_id /
--       unit_price / settlement_hours_* は先頭行の写しとして残す（互換）。
--       年齢・性別は show_age_gender=1 の見積だけ印字（既定は出さない）。
-- 注文請: 請書日・顧客注文書日・作業場所・契約形態・精算単位と、明細の期間・
--       作業内容・超過/控除単価（上下割で自動算出）を持つ。
-- 顧客: 基本契約の名称・締結日（注文請書の備考既定文に差し込む）。
-- ============================================================

ALTER TABLE t_quotation
    ADD COLUMN issued_date DATE NULL COMMENT '発行日（PDF生成時/提出済遷移で固定。以後不変）',
    ADD COLUMN contact_id BIGINT NULL COMMENT '宛名の顧客担当者ID（任意）',
    ADD COLUMN customer_contact_snapshot_json LONGTEXT NULL COMMENT '提出時点の宛名snapshot（AddresseeSnapshot JSON）',
    ADD COLUMN contract_type VARCHAR(50) NULL COMMENT '契約形態（準委任契約等）',
    ADD COLUMN work_period_from DATE NULL COMMENT '作業期間開始日',
    ADD COLUMN work_period_to DATE NULL COMMENT '作業期間終了日',
    ADD COLUMN renewal_note VARCHAR(200) NULL COMMENT '更新条件（以降3か月ごと更新等）',
    ADD COLUMN work_location VARCHAR(200) NULL COMMENT '作業場所',
    ADD COLUMN remote_note VARCHAR(200) NULL COMMENT 'リモート条件（週2日リモート可等）',
    ADD COLUMN payment_terms VARCHAR(200) NULL COMMENT '支払条件（月末締め翌月末払い等）',
    ADD COLUMN settlement_unit_minutes INT NULL COMMENT '精算単位（分。15等。NULLは未設定）',
    ADD COLUMN settlement_method VARCHAR(20) NOT NULL DEFAULT '上下割' COMMENT '精算方式（上下割のみ）',
    ADD COLUMN show_age_gender TINYINT NOT NULL DEFAULT 0 COMMENT '年齢・性別を印字するか（既定0=出さない）',
    ADD COLUMN show_period_total TINYINT NOT NULL DEFAULT 0 COMMENT '期間全体額を印字するか（既定0=月額のみ）',
    ADD COLUMN sales_user_id BIGINT NULL COMMENT '自社担当者（sys_user ID。未設定は発行者profileの担当名）';

CREATE TABLE t_quotation_line (
    id                BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT 'ID',
    quotation_id      BIGINT NOT NULL COMMENT '見積ID',
    line_no           INT NOT NULL COMMENT '明細番号',
    engineer_id       BIGINT NULL COMMENT '要員ID（任意。未定の行も可）',
    work_description  VARCHAR(500) NULL COMMENT '作業内容',
    skill_summary     VARCHAR(500) NULL COMMENT '技術サマリ（Java / Spring等）',
    unit_price        DECIMAL(10,0) NOT NULL COMMENT '月額単価（税抜・円）',
    settlement_min    DECIMAL(5,1) NULL COMMENT '精算下限(h)',
    settlement_max    DECIMAL(5,1) NULL COMMENT '精算上限(h)',
    over_unit_price   DECIMAL(10,0) NULL COMMENT '超過単価（円/h。上下割で自動算出・円未満切捨て）',
    under_unit_price  DECIMAL(10,0) NULL COMMENT '控除単価（円/h。上下割で自動算出・円未満切捨て）',
    created_at        DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '作成日時',
    updated_at        DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新日時',
    deleted_flag      TINYINT NOT NULL DEFAULT 0 COMMENT '論理削除フラグ',
    UNIQUE KEY uk_quotation_line (quotation_id, line_no),
    INDEX idx_quotation_line_engineer (engineer_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='見積明細（#825。複数名の見積）';

-- 既存見積を1行の明細として移行する（超過/控除は上下割・円未満切捨て）。
INSERT INTO t_quotation_line (quotation_id, line_no, engineer_id, work_description,
        unit_price, settlement_min, settlement_max, over_unit_price, under_unit_price)
SELECT id, 1, engineer_id, title, unit_price, settlement_hours_min, settlement_hours_max,
       CASE WHEN settlement_hours_max IS NOT NULL AND settlement_hours_max > 0
            THEN FLOOR(unit_price / settlement_hours_max) END,
       CASE WHEN settlement_hours_min IS NOT NULL AND settlement_hours_min > 0
            THEN FLOOR(unit_price / settlement_hours_min) END
  FROM t_quotation;

-- 見積行ごとの契約生成の冪等キー（#825）。
ALTER TABLE t_contract
    ADD COLUMN quotation_line_id BIGINT NULL COMMENT '生成元見積明細ID（行ごとの契約生成）',
    ADD UNIQUE KEY uk_contract_quotation_line (quotation_line_id);

ALTER TABLE t_sales_order
    ADD COLUMN acknowledged_date DATE NULL COMMENT '請書日（受領確認で固定）',
    ADD COLUMN customer_po_date DATE NULL COMMENT '顧客注文書の日付',
    ADD COLUMN work_location VARCHAR(200) NULL COMMENT '作業場所',
    ADD COLUMN contract_type VARCHAR(50) NULL COMMENT '契約形態（準委任契約等）',
    ADD COLUMN settlement_unit_minutes INT NULL COMMENT '精算単位（分。15等）',
    ADD COLUMN settlement_method VARCHAR(20) NOT NULL DEFAULT '上下割' COMMENT '精算方式（上下割のみ）',
    ADD COLUMN customer_contact_snapshot_json LONGTEXT NULL COMMENT '受領確認時点の宛名snapshot（AddresseeSnapshot JSON）';

ALTER TABLE t_sales_order_line
    ADD COLUMN work_description VARCHAR(500) NULL COMMENT '作業内容',
    ADD COLUMN period_from DATE NULL COMMENT '行の期間開始日',
    ADD COLUMN period_to DATE NULL COMMENT '行の期間終了日',
    ADD COLUMN over_unit_price DECIMAL(10,0) NULL COMMENT '超過単価（円/h。上下割で自動算出）',
    ADD COLUMN under_unit_price DECIMAL(10,0) NULL COMMENT '控除単価（円/h。上下割で自動算出）';

-- 既存注文明細の超過/控除単価を上下割で回填する。
UPDATE t_sales_order_line
   SET over_unit_price = CASE WHEN settlement_max IS NOT NULL AND settlement_max > 0
                              THEN FLOOR(unit_price / settlement_max) END,
       under_unit_price = CASE WHEN settlement_min IS NOT NULL AND settlement_min > 0
                               THEN FLOOR(unit_price / settlement_min) END;

ALTER TABLE m_customer
    ADD COLUMN basic_contract_name VARCHAR(200) NULL COMMENT '基本契約の名称（注文請書の備考既定文用）',
    ADD COLUMN basic_contract_date DATE NULL COMMENT '基本契約の締結日';
