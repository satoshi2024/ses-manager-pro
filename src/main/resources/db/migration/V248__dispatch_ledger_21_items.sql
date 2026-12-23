-- ============================================================
-- V248: 派遣元管理台帳の21項目・就業実績・保存期限（#1023 HK-04）
--
-- 1. 就業日以外の日の就業の定め（施行規則31条の項目15）を
--    profile と snapshot へ足す。既存行は NULL（未登録）のままで、
--    推測で埋めない。必須項目が空の本番台帳は生成を止める。
-- 2. 交付記録へ、台帳の記録・就業実績の内容hashと保存期限を足す。
--    苦情・訓練・相談・雇用安定措置の記録や確定月の実績が変わると
--    hashが変わり、古い台帳PDFを返さない。保存期限は派遣終了日
--    （同事業所・組織単位で3か月以内の継続は最後の終了日）から3年、
--    訓練・相談記録がある場合は労働契約終了から3年と遅い方。
--    期限が来ても自動で消さない（廃棄は文書台帳の既存の流れ）。
-- 3. 台帳の様式を作り直したため template version を2へ上げる
--    （既に2以上へ上げている環境の値は下げない）。
--
-- V249（#1027）適用済みの環境では、Flywayの out-of-order 適用が
-- 必要になる。運用手順（deploy-runbook）の欠番表記も更新済み。
-- ============================================================

ALTER TABLE t_contract_compliance_profile
  ADD COLUMN holiday_work_detail TEXT
    COMMENT '就業日以外の日の就業の定め（#1023。NULL=未登録）'
    AFTER overtime_yearly_limit;

ALTER TABLE t_contract_compliance_snapshot
  ADD COLUMN holiday_work_detail TEXT
    COMMENT '就業日以外の日の就業の定め（生成時点、#1023）'
    AFTER overtime_yearly_limit;

ALTER TABLE t_document_delivery
  ADD COLUMN ledger_content_hash VARCHAR(64)
    COMMENT '台帳の有効な記録と就業実績の内容hash（#1023。台帳以外はNULL）',
  ADD COLUMN ledger_retention_due_date DATE
    COMMENT '台帳の保存期限（確定して保管した時点の計算値、#1023）';

INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('compliance.template.DISPATCH_LEDGER.version', '2',
   '派遣元管理台帳の様式の版（#1023で21項目・就業実績・保存期限を追加）');

UPDATE m_system_config
   SET config_value = '2'
 WHERE config_key = 'compliance.template.DISPATCH_LEDGER.version'
   AND CAST(config_value AS UNSIGNED) < 2;
