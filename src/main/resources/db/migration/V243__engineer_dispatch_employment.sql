-- ============================================================
-- V243: 派遣労働者の雇用条件の履歴（#1021 HK-02）
--
-- 1. 無期／有期の別・雇用期間・派遣元での通算雇用の開始日は、要員の
--    employment_type（正社員／契約社員／BP）から推測せず、要員ごとの
--    履歴表 t_engineer_dispatch_employment へ明示登録する。
--    正社員だから無期、契約社員だから有期とは決めない。
-- 2. employment_term_type の値は INDEFINITE（無期）／FIXED_TERM（有期）。
--    worker snapshot（t_contract_compliance_worker_snapshot）の
--    employment_term_type にも同じ値を写す（帳票側で日本語へ変換する）。
-- 3. 適用期間（valid_from〜valid_to）の重なりは service で拒否する。
--    論理削除済みの行と重なる再登録を許すため、DBの一意制約は置かない。
-- 4. 保険3種の理由・提出予定日の列は V84 で profile／snapshot の両方に
--    既にある（health/pension/employment_insurance_missing_reason・
--    *_expected_date）。ここでは足さない。既存の自由入力の状態値は
--    消さず、画面で「要確認」として原文を表示し、次回保存で
--    SUBMITTED（提出済み）／NOT_SUBMITTED（未提出）へ選び直させる。
-- ============================================================

CREATE TABLE t_engineer_dispatch_employment (
  id                               BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '派遣雇用条件ID',
  tenant_id                        VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  engineer_id                      BIGINT NOT NULL COMMENT '要員ID（t_engineer.id）',
  employment_term_type             VARCHAR(20) NOT NULL COMMENT '無期/有期（INDEFINITE/FIXED_TERM）',
  employment_start_date            DATE COMMENT '雇用期間の開始日',
  employment_end_date              DATE COMMENT '雇用期間の終了日（有期のみ）',
  continuous_employment_start_date DATE COMMENT '派遣元での通算雇用の開始日',
  valid_from                       DATE NOT NULL COMMENT 'この雇用条件の適用開始日',
  valid_to                         DATE COMMENT 'この雇用条件の適用終了日（NULL=無期限）',
  version                          INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at                       DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                       DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag                     TINYINT NOT NULL DEFAULT 0,
  INDEX idx_dispatch_employment_engineer (tenant_id, engineer_id, valid_from),
  CONSTRAINT chk_dispatch_employment_term_type
    CHECK (employment_term_type IN ('INDEFINITE', 'FIXED_TERM')),
  CONSTRAINT chk_dispatch_employment_period
    CHECK (employment_end_date IS NULL OR employment_start_date IS NULL
           OR employment_start_date <= employment_end_date),
  CONSTRAINT chk_dispatch_employment_valid
    CHECK (valid_to IS NULL OR valid_from <= valid_to),
  CONSTRAINT fk_dispatch_employment_engineer FOREIGN KEY (engineer_id) REFERENCES t_engineer(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='派遣労働者の雇用条件（要員別履歴）';
