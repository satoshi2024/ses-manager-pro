-- ============================================================
-- V246: 均等・均衡待遇（#1026 HK-07）
--
-- 1. 労使協定台帳 m_labor_agreement（派遣法30条の4）。有効期間の
--    終わりから3年は削除できない（serviceで拒否）。協定書PDFは
--    文書台帳（LABOR_AGREEMENT）へ入れ、document_id と保存名
--    （agreement_file_name。FileReferenceProvider の照合用）を持つ。
--    保存期限は文書側で「有効期間の末日（transaction_date）+3年」。
-- 2. 派遣先からの待遇情報 t_client_treatment_info（26条7項）。
--    変更は上書きせず新しい行を足す。
-- 3. 説明の記録 t_treatment_explanation_history（31条の2第4・5項）。
--    追記専用。訂正は correction_of_id を持つ新しい行で表し、
--    元の行は書き換えない（UPDATE・DELETEはtriggerが拒否する）。
--    1つの記録への訂正は1件だけ（correction_of_id の一意制約）。
-- 4. 待遇方式は既存 treatment_scheme 列を選択式にする
--    （LABOR_AGREEMENT=労使協定方式 / CLIENT_EQUAL_BALANCED=
--    派遣先均等・均衡方式）。既存の自由入力文字は消さず残し、
--    画面で選び直しを求める。協定の選択は labor_agreement_id。
-- 5. 待遇の値（昇給・退職手当・賞与の有無、賃金の決め方、休暇、
--    苦情の処理、説明の申出先、協定対象か否かと対象協定）は
--    要員の派遣雇用条件（#1021）へ列を足す。NULL=未登録で、
--    推測で埋めない。明示書の必須項目が空なら生成を止める。
-- 6. 明示書2種（雇入れ時・派遣時、31条の2第2・3項）と協定書・
--    派遣先情報・説明資料の文書種別。保存年数は初期値3年
--    （明示書の保存年数は資料で確かめられていないため。
--    社労士・労働局への確認点）。起算は交付日・受領日等
--    （TRANSACTION_DATE）。NF07 catalog 行も V231 と同じ規則で足す。
-- 7. 雇入れ時の明示書は契約が無くても要員だけで作るため、
--    交付記録へ engineer_id を足す（contract_id は従来どおり任意）。
-- ============================================================

CREATE TABLE m_labor_agreement (
  id                        BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '労使協定ID',
  tenant_id                 VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  dispatch_office_id        BIGINT COMMENT '派遣元事業所（m_dispatch_office.id）',
  target_scope              TEXT COMMENT '協定の対象の範囲',
  valid_from                DATE NOT NULL COMMENT '有効期間の開始日',
  valid_to                  DATE NOT NULL COMMENT '有効期間の末日',
  counterparty_type         VARCHAR(30) NOT NULL COMMENT '締結の相手（MAJORITY_UNION=過半数労働組合 / MAJORITY_REPRESENTATIVE=過半数代表者）',
  counterparty_name         VARCHAR(200) COMMENT '相手の名称・氏名',
  concluded_date            DATE COMMENT '締結日',
  notified_date             DATE COMMENT '雇っている人全員に知らせた日',
  notification_method       VARCHAR(500) COMMENT '周知の方法',
  general_wage_fiscal_year  INT COMMENT '使った一般賃金の年度（例: 2026）',
  document_id               BIGINT COMMENT '協定書PDFの文書台帳ID（LABOR_AGREEMENT）',
  agreement_file_name       VARCHAR(255) COMMENT '協定書ファイルの保存名（FileReferenceProvider照合用）',
  status                    VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT '状態（ACTIVE=有効 / INACTIVE=無効）',
  version                   INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at                DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag              TINYINT NOT NULL DEFAULT 0,
  INDEX idx_labor_agreement_tenant (tenant_id, status, valid_to),
  INDEX idx_labor_agreement_office (tenant_id, dispatch_office_id),
  INDEX idx_labor_agreement_file (agreement_file_name),
  CONSTRAINT chk_labor_agreement_period CHECK (valid_from <= valid_to),
  CONSTRAINT chk_labor_agreement_counterparty
    CHECK (counterparty_type IN ('MAJORITY_UNION', 'MAJORITY_REPRESENTATIVE')),
  CONSTRAINT chk_labor_agreement_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='労使協定台帳（派遣法30条の4）';

CREATE TABLE t_client_treatment_info (
  id               BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '派遣先待遇情報ID',
  tenant_id        VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  contract_id      BIGINT NOT NULL COMMENT '派遣契約ID（t_contract.id）',
  treatment_scheme VARCHAR(30) NOT NULL COMMENT '待遇方式（LABOR_AGREEMENT / CLIENT_EQUAL_BALANCED）',
  received_date    DATE NOT NULL COMMENT '派遣先から受け取った日',
  summary          TEXT COMMENT '内容の要点',
  document_id      BIGINT COMMENT '受領ファイルの文書台帳ID（CLIENT_TREATMENT_INFO）',
  file_name        VARCHAR(255) COMMENT '受領ファイルの保存名（FileReferenceProvider照合用）',
  created_at       DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at       DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag     TINYINT NOT NULL DEFAULT 0,
  INDEX idx_client_treatment_contract (tenant_id, contract_id, received_date),
  INDEX idx_client_treatment_file (file_name),
  CONSTRAINT chk_client_treatment_scheme
    CHECK (treatment_scheme IN ('LABOR_AGREEMENT', 'CLIENT_EQUAL_BALANCED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='派遣先からの待遇情報（派遣法26条7項）';

CREATE TABLE t_treatment_explanation_history (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '説明記録ID',
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  engineer_id           BIGINT NOT NULL COMMENT '派遣労働者（要員ID）',
  contract_id           BIGINT COMMENT '関係する派遣契約ID（任意）',
  requested_date        DATE NOT NULL COMMENT '説明を求められた日',
  explained_date        DATE COMMENT '説明した日',
  explainer_name        VARCHAR(200) COMMENT '説明した人',
  content               TEXT COMMENT '説明の内容',
  material_document_id  BIGINT COMMENT '使った資料の文書台帳ID（TREATMENT_EXPLANATION_MATERIAL）',
  material_file_name    VARCHAR(255) COMMENT '資料ファイルの保存名（FileReferenceProvider照合用）',
  correction_of_id      BIGINT COMMENT '訂正対象の記録ID（訂正行だけ入る）',
  correction_reason     VARCHAR(500) COMMENT '訂正の理由',
  recorded_by           BIGINT COMMENT '記録したユーザーID',
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  INDEX idx_treatment_explanation_engineer (tenant_id, engineer_id, requested_date),
  INDEX idx_treatment_explanation_file (material_file_name),
  UNIQUE KEY uk_treatment_explanation_correction (correction_of_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='待遇の説明の記録（派遣法31条の2第4・5項。追記専用）';

CREATE TRIGGER trg_treatment_explanation_no_update BEFORE UPDATE ON t_treatment_explanation_history
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_treatment_explanation_history is append-only';

CREATE TRIGGER trg_treatment_explanation_no_delete BEFORE DELETE ON t_treatment_explanation_history
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_treatment_explanation_history is append-only';

ALTER TABLE t_contract_compliance_profile
  ADD COLUMN labor_agreement_id BIGINT COMMENT '選択した労使協定（m_labor_agreement.id。協定方式のとき）' AFTER treatment_scheme;

ALTER TABLE t_contract_compliance_snapshot
  ADD COLUMN labor_agreement_id BIGINT COMMENT '選択した労使協定（生成時点）' AFTER treatment_scheme,
  ADD COLUMN labor_agreement_valid_to DATE COMMENT '協定の有効期間の末日（生成時点）' AFTER labor_agreement_id;

ALTER TABLE t_engineer_dispatch_employment
  ADD COLUMN salary_raise_flag          TINYINT COMMENT '昇給の有無（1=有 / 0=無 / NULL=未登録）',
  ADD COLUMN retirement_allowance_flag  TINYINT COMMENT '退職手当の有無（1=有 / 0=無 / NULL=未登録）',
  ADD COLUMN bonus_flag                 TINYINT COMMENT '賞与の有無（1=有 / 0=無 / NULL=未登録）',
  ADD COLUMN wage_determination_detail  VARCHAR(1000) COMMENT '賃金の決定に関する事項',
  ADD COLUMN leave_detail               VARCHAR(1000) COMMENT '休暇に関する事項',
  ADD COLUMN complaint_handling_detail  VARCHAR(1000) COMMENT '苦情の処理に関する事項',
  ADD COLUMN explanation_contact_detail VARCHAR(500) COMMENT '待遇の説明を求める申出先',
  ADD COLUMN agreement_target_flag      TINYINT COMMENT '協定対象派遣労働者か否か（1=対象 / 0=対象でない / NULL=未登録）',
  ADD COLUMN labor_agreement_id         BIGINT COMMENT '対象となる労使協定（m_labor_agreement.id）';

ALTER TABLE t_document_delivery
  ADD COLUMN engineer_id BIGINT COMMENT '交付先の派遣労働者（雇入れ時の明示書は契約なしでも作るため）' AFTER contract_id;

INSERT IGNORE INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported) VALUES
  ('HIRING_TREATMENT_STATEMENT',    '雇入れ時の待遇明示書', 'OUTGOING', 3, 'TRANSACTION_DATE', 1),
  ('DISPATCH_TREATMENT_STATEMENT',  '派遣時の待遇明示書',   'OUTGOING', 3, 'TRANSACTION_DATE', 1),
  ('LABOR_AGREEMENT',               '労使協定書',           'INTERNAL', 3, 'TRANSACTION_DATE', 1),
  ('CLIENT_TREATMENT_INFO',         '派遣先待遇情報',       'INCOMING', 3, 'TRANSACTION_DATE', 1),
  ('TREATMENT_EXPLANATION_MATERIAL','待遇説明資料',         'INTERNAL', 3, 'TRANSACTION_DATE', 1);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, CONCAT('DOCUMENT:', dt.code), 'FILE_OBJECT', 't_document_version.storage_key', 'document-file',
       'ATTRIBUTABLE', 'pii-inventory.md#DB-017'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (SELECT code FROM m_document_type
            WHERE code IN ('HIRING_TREATMENT_STATEMENT', 'DISPATCH_TREATMENT_STATEMENT',
                           'LABOR_AGREEMENT', 'CLIENT_TREATMENT_INFO',
                           'TREATMENT_EXPLANATION_MATERIAL')) dt
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = CONCAT('DOCUMENT:', dt.code));
