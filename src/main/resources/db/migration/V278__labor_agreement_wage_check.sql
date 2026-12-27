-- ============================================================
-- V278: 労使協定の一般賃金の年度ごとの確認（#1519）
--
-- 1. 年度ごとの確認の記録 t_labor_agreement_wage_check。年度・確認した日・
--    確認した人・結果（同等以上／下回る）・確認書PDFを持つ。追記だけで、
--    同じ年度の記録が複数あれば一番新しい記録を使う（直しても前の記録は残る）。
--    確認書は文書台帳へ協定書と同じ種別（LABOR_AGREEMENT）・同じ起算
--    （有効期間の末日）で入れ、保存名 file_name は孤児の清掃から守るために持つ。
-- 2. m_labor_agreement.concluded_wage_fiscal_year: 締結したときの一般賃金の年度。
--    登録時に固定し、編集では進めない。編集できる general_wage_fiscal_year だけを
--    書き換えても、確認の記録が無ければ指摘が消えないようにする。
--    既存の協定は、いまの年度の欄の値を締結したときの年度とみなす。
-- ============================================================

ALTER TABLE m_labor_agreement
  ADD COLUMN concluded_wage_fiscal_year INT NULL
    COMMENT '締結したときの一般賃金の年度（登録時に固定。編集では進めない）' AFTER general_wage_fiscal_year;

UPDATE m_labor_agreement
   SET concluded_wage_fiscal_year = general_wage_fiscal_year
 WHERE general_wage_fiscal_year IS NOT NULL;

CREATE TABLE t_labor_agreement_wage_check (
  id                  BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '確認記録ID',
  tenant_id           VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  labor_agreement_id  BIGINT NOT NULL COMMENT '労使協定ID（m_labor_agreement.id）',
  fiscal_year         INT NOT NULL COMMENT '確認した一般賃金の年度（例: 2027）',
  confirmed_date      DATE NOT NULL COMMENT '確認した日',
  confirmed_by        BIGINT COMMENT '確認した人（sys_user.id）',
  result              VARCHAR(20) NOT NULL COMMENT '結果（EQUAL_OR_ABOVE=同等以上 / BELOW=下回る）',
  document_id         BIGINT COMMENT '確認書PDFの文書台帳ID（LABOR_AGREEMENT）',
  file_name           VARCHAR(255) COMMENT '確認書の保存名（FileReferenceProvider照合用）',
  created_at          DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at          DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag        TINYINT NOT NULL DEFAULT 0,
  INDEX idx_labor_agreement_wage_check (tenant_id, labor_agreement_id, fiscal_year),
  INDEX idx_labor_agreement_wage_check_file (file_name),
  CONSTRAINT fk_labor_agreement_wage_check_agreement
    FOREIGN KEY (labor_agreement_id) REFERENCES m_labor_agreement(id),
  CONSTRAINT chk_labor_agreement_wage_check_result CHECK (result IN ('EQUAL_OR_ABOVE', 'BELOW'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='労使協定の一般賃金の年度ごとの確認';
