-- ============================================================
-- V267: 労働条件通知書と交付（#1258 MR-05）
-- 文書種別 LABOR_CONDITION_NOTICE（一般用・派遣用の2用紙）。保存は5年、
-- 起算は退職の日（RESIGNATION_DATE）。在職中は期限が空のままで廃棄申請が拒まれる。
-- 交付先に候補者（内定時）を足し、元になった台帳の版と用紙を残す。
-- 電子交付の本人希望の必須は設定で変えられる。社労士確認日が無い間は「見本」。
-- 渡し漏れ・期限通知を段階ごとに1回だけ出すための記録表もここで作る。
-- ============================================================

ALTER TABLE t_document_delivery
  ADD COLUMN candidate_id BIGINT COMMENT '交付先の候補者（内定時の労働条件通知書）' AFTER engineer_id,
  ADD COLUMN labor_condition_id BIGINT COMMENT '労働条件通知書の元になった台帳の版' AFTER candidate_id,
  ADD COLUMN notice_form VARCHAR(20) COMMENT '労働条件通知書の用紙（GENERAL/DISPATCH）' AFTER labor_condition_id;

CREATE TABLE t_labor_reminder_log (
  id                 BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '通知記録ID',
  tenant_id          VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  reminder_kind      VARCHAR(40) NOT NULL COMMENT 'NOTICE_UNDELIVERED / CONTRACT_DEADLINE',
  labor_condition_id BIGINT NOT NULL COMMENT '労働条件版ID',
  stage              VARCHAR(40) NOT NULL COMMENT '段階（MINUS_7/DAY_0/PLUS_1/DAYS_90等）',
  notified_at        DATETIME COMMENT '通知日時',
  version            INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag       TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_labor_reminder (tenant_id, reminder_kind, labor_condition_id, stage)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='労働条件の通知を段階ごとに1回だけ出す記録';

INSERT IGNORE INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported) VALUES
  ('LABOR_CONDITION_NOTICE', '労働条件通知書', 'OUTGOING', 5, 'RESIGNATION_DATE', 1);

INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('compliance.template.LABOR_CONDITION_NOTICE.version', '1',
   '労働条件通知書の様式の版（2026年10月の様式）'),
  ('labor-notice.electronic.require-wish', 'true',
   '労働条件通知書を電子で渡すときに本人の希望の確認を必須にするか'),
  ('labor-notice.form.reviewed-date', '',
   '労働条件通知書の様式を社労士が確認した日（空の間はPDFに「見本」と出す）'),
  ('labor-notice.form.version', '2026-10',
   '労働条件通知書の様式の版（年月）');

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'DOCUMENT:LABOR_CONDITION_NOTICE', 'FILE_OBJECT',
       't_document_version.storage_key', 'document-file', 'ATTRIBUTABLE', 'pii-inventory.md#DB-171'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id
                    AND e.data_element_id = 'DOCUMENT:LABOR_CONDITION_NOTICE');
