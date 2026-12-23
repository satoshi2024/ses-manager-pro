-- ============================================================
-- V247: 派遣先通知書・就業条件明示書・個別契約書の法定項目（#1024 HK-05）
--
-- 1. 契約詳細へ長文項目と限定の有無を足す（profile と snapshot）。
--    苦情の処理の方法と連携、契約解除時の雇用の安定の措置、
--    紛争を防ぐ措置、協定対象の人に限るか、無期・60歳以上に限るか。
--    既存行は NULL（未入力）のままで、推測で埋めない。
--    必須項目が空の本番帳票は生成を止める。
-- 2. 派遣元事業所へ長文項目の既定文の列を足す。初期値は空で、
--    法的な文案をシステムが勝手に決めない。契約詳細へ入れて
--    契約ごとに直せる。
-- 3. snapshot へ休憩の印字値（複数休憩と合計）と、個別契約書と
--    違う就業条件の比較結果を固定する列を足す。複数休憩そのものは
--    既存の t_compliance_break_detail（append-only）へ書く。
-- 4. 交付記録へ、就業条件明示書をFAX・メールで渡すときの
--    本人希望の確認の印と確認日を足す。
-- 5. 様式を作り直した3帳票の template version を2へ上げる
--    （既に2以上へ上げている環境の値は下げない）。
-- ============================================================

ALTER TABLE t_contract_compliance_profile
  ADD COLUMN complaint_handling_detail TEXT
    COMMENT '苦情の処理の方法と派遣元・派遣先の連携（#1024）'
    AFTER employment_stability_preference,
  ADD COLUMN contract_termination_stability_detail TEXT
    COMMENT '派遣契約を途中で解除するときの雇用の安定の措置（#1024）'
    AFTER complaint_handling_detail,
  ADD COLUMN dispute_prevention_detail TEXT
    COMMENT '派遣が終わった後に派遣先が雇うときの紛争を防ぐ措置（#1024）'
    AFTER contract_termination_stability_detail,
  ADD COLUMN agreement_target_only_flag TINYINT
    COMMENT '協定対象派遣労働者に限るか（1=限る、0=限らない、NULL=未入力）'
    AFTER dispute_prevention_detail,
  ADD COLUMN indefinite_or_over_60_only_flag TINYINT
    COMMENT '無期雇用・60歳以上の者に限るか（1=限る、0=限らない、NULL=未入力）'
    AFTER agreement_target_only_flag;

ALTER TABLE t_contract_compliance_snapshot
  ADD COLUMN complaint_handling_detail TEXT
    COMMENT '苦情の処理の方法と連携（生成時点、#1024）'
    AFTER employment_stability_preference,
  ADD COLUMN contract_termination_stability_detail TEXT
    COMMENT '契約解除時の雇用の安定の措置（生成時点、#1024）'
    AFTER complaint_handling_detail,
  ADD COLUMN dispute_prevention_detail TEXT
    COMMENT '紛争を防ぐ措置（生成時点、#1024）'
    AFTER contract_termination_stability_detail,
  ADD COLUMN agreement_target_only_flag TINYINT
    COMMENT '協定対象派遣労働者に限るか（生成時点）'
    AFTER dispute_prevention_detail,
  ADD COLUMN indefinite_or_over_60_only_flag TINYINT
    COMMENT '無期雇用・60歳以上の者に限るか（生成時点）'
    AFTER agreement_target_only_flag,
  ADD COLUMN break_details_snapshot TEXT
    COMMENT '休憩の印字値（複数休憩の時刻と合計、生成時点、#1024）'
    AFTER indefinite_or_over_60_only_flag,
  ADD COLUMN notification_difference_detail TEXT
    COMMENT '個別契約書と違う就業条件の比較結果（生成時点、#1024）'
    AFTER break_details_snapshot;

ALTER TABLE m_dispatch_office
  ADD COLUMN default_complaint_handling_detail TEXT
    COMMENT '苦情の処理の方法と連携の既定文（初期値は空、#1024）',
  ADD COLUMN default_contract_termination_stability_detail TEXT
    COMMENT '契約解除時の雇用の安定の措置の既定文（初期値は空、#1024）',
  ADD COLUMN default_dispute_prevention_detail TEXT
    COMMENT '紛争を防ぐ措置の既定文（初期値は空、#1024）';

ALTER TABLE t_document_delivery
  ADD COLUMN recipient_wish_confirmed_flag TINYINT
    COMMENT '就業条件明示書のFAX・メール交付の本人希望確認（1=確認済み、#1024）'
    AFTER delivery_method,
  ADD COLUMN recipient_wish_confirmed_date DATE
    COMMENT '本人の希望を確認した日（#1024）'
    AFTER recipient_wish_confirmed_flag;

INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('compliance.template.EMPLOYMENT_CONDITIONS_STATEMENT.version', '2',
   '就業条件明示書の様式の版（#1024で法定項目を追加）'),
  ('compliance.template.DISPATCH_NOTICE.version', '2',
   '派遣先通知書の様式の版（#1024で法定項目を追加）'),
  ('compliance.template.INDIVIDUAL_CONTRACT.version', '2',
   '個別契約書の様式の版（#1024で法定項目を追加）');

UPDATE m_system_config
   SET config_value = '2'
 WHERE config_key IN (
         'compliance.template.EMPLOYMENT_CONDITIONS_STATEMENT.version',
         'compliance.template.DISPATCH_NOTICE.version',
         'compliance.template.INDIVIDUAL_CONTRACT.version')
   AND CAST(config_value AS UNSIGNED) < 2;
