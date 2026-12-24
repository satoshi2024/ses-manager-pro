-- ============================================================
-- V262: 派遣の雇用条件・賃金・記録・説明の8表を NF07 の data element catalog へ登録する（#1210）。
--
-- 対象は t_engineer_dispatch_employment（V243）・t_dispatch_wage_monthly（V249）・
-- t_compliance_complaint_history / t_employment_stability_history / t_training_history /
-- t_career_consulting_history（V84・V244）・t_treatment_explanation_history（V246）・
-- t_training_enrollment（V118）。いずれも個人のデータを持つが catalog に行が無く、保全の
-- 「データの種類」でも保存期間のルール（dataElementId）でも選べなかった。派遣で入っていたのは
-- 文書のファイル5種（DOCUMENT:*）だけだった。
--
-- 形式は V196・V198 と同じ（構造の行と subject_attribution だけ。owner・データ分類・inventory 状態は
-- 既定の UNKNOWN のまま、保持期間・起算 trigger・法的根拠・処分方式は持たない。I-1）。値の正本は
-- pii-inventory.md（inventory_ref で行を示す。DB-161〜DB-168）で、保存期間等の値は本 migration では決めない。
--
-- 分類の規則（V198 の「それ以外の未登録の data element」と同じ）:
--   - この8表を読む F2 provider は無いため provider_id は NULL とし、coverage report で
--     PROVIDER_UNREGISTERED として報告させる。
--   - この8表を自動で消す処理は無く、hold の gate に接続する破壊的経路（plan §3.4.1 D1〜D7・D9）も
--     持たない。そのため subject_attribution は UNKNOWN（fail-closed）のままにする。本人の導出規則
--     （engineer_id、記録4種は worker_id）は provider を登録する batch で宣言する。保存期間の処理を
--     後で足す時は、その前に分類と provider を決めること（保全の対象から漏らさないため）。
--
-- tenant は sys_user に存在する tenant から取る。行が既にあれば入れない（NOT EXISTS。論理削除済みの行も
-- 既存として扱い、復活させない）。後から作られた tenant の行はこの seed では入らない（V196 と同じ）。
-- H2 の test schema は本 migration をそのまま replay する（application-test.yml）。
-- ============================================================

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, d.storage_kind, d.storage_ref, d.provider_id, d.subject_attribution,
       d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'ENGINEER_DISPATCH_EMPLOYMENT' AS data_element_id, 'DB_COLUMN' AS storage_kind,
         't_engineer_dispatch_employment' AS storage_ref, NULL AS provider_id,
         'UNKNOWN' AS subject_attribution, 'pii-inventory.md#DB-161' AS inventory_ref
  UNION ALL SELECT 'DISPATCH_WAGE_MONTHLY', 'DB_COLUMN', 't_dispatch_wage_monthly',
         NULL, 'UNKNOWN', 'pii-inventory.md#DB-162'
  UNION ALL SELECT 'COMPLIANCE_COMPLAINT_HISTORY', 'DB_COLUMN', 't_compliance_complaint_history',
         NULL, 'UNKNOWN', 'pii-inventory.md#DB-163'
  UNION ALL SELECT 'EMPLOYMENT_STABILITY_HISTORY', 'DB_COLUMN', 't_employment_stability_history',
         NULL, 'UNKNOWN', 'pii-inventory.md#DB-164'
  UNION ALL SELECT 'TRAINING_HISTORY', 'DB_COLUMN', 't_training_history',
         NULL, 'UNKNOWN', 'pii-inventory.md#DB-165'
  UNION ALL SELECT 'CAREER_CONSULTING_HISTORY', 'DB_COLUMN', 't_career_consulting_history',
         NULL, 'UNKNOWN', 'pii-inventory.md#DB-166'
  UNION ALL SELECT 'TREATMENT_EXPLANATION_HISTORY', 'DB_COLUMN', 't_treatment_explanation_history',
         NULL, 'UNKNOWN', 'pii-inventory.md#DB-167'
  UNION ALL SELECT 'TRAINING_ENROLLMENT', 'DB_COLUMN', 't_training_enrollment',
         NULL, 'UNKNOWN', 'pii-inventory.md#DB-168'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);
