-- 移行用の image（migrator）の事後の確認の原本。1件が「-- @title」から始まり、SQL の文1つで終わる。
-- 配備の手順書の「適用結果の確認」の SQL と、文・順序・期待の値が同じであることを試験（VerificationChecksTest）が確かめる。
--   @title    何を確かめるか（業務の言葉。log と証拠の JSON に出す）
--   @scope    fresh = 初回の作成の直後だけ（app を起動する前）、always = 更新の後も
--   @expect   期待の行（列は「 | 」で区切る。行が複数なら複数書く）。{latest}・{versioned} は製品の JAR の最新の版と件数、
--             「~」で始まる列は正規表現、NULL は値が無いこと
--   @record   合否を問わず記録する
--   @distinct 同じ行の繰返しを1つとして比べる（更新のたびに増える記録）
--   @mask     実測の値を出さない（行数だけを出す）
--   @fix      不合格の時の直し方（企業の IT が自分で直せるものだけ）

-- @title 変更の適用の記録に失敗が無い
-- @scope always
-- @expect 0
SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0;

-- @title 既存の schema を途中の版まで適用済みと見なした記録が無い
-- @scope always
-- @expect 0
SELECT COUNT(*) FROM flyway_schema_history WHERE type = 'BASELINE';

-- @title 最初の版から適用した
-- @scope always
-- @expect 1
SELECT version FROM flyway_schema_history ORDER BY installed_rank LIMIT 1;

-- @title 最新の版がこの製品の版と同じ
-- @scope always
-- @expect {latest}
SELECT version FROM flyway_schema_history WHERE version IS NOT NULL
 ORDER BY installed_rank DESC LIMIT 1;

-- @title 適用した変更の件数がこの製品の件数と同じ
-- @scope always
-- @expect {versioned}
SELECT COUNT(*) FROM flyway_schema_history WHERE version IS NOT NULL AND success = 1;

-- @title 繰返しの変更が全て適用された
-- @scope always
-- @expect R__crm_contact_reconciliation.sql
-- @expect R__remove_v2_sample_data.sql
-- @expect R__update_admin_password_bcrypt.sql
-- @distinct
SELECT script FROM flyway_schema_history WHERE version IS NULL AND success = 1 ORDER BY script;

-- @title 利用者は初期管理者の1人だけで、password は hash で保存され、初回の login で変更を求める
-- @scope fresh
-- @expect admin | ~[$]2[aby][$](1[0-9]|2[0-9]|3[01])[$] | 1 | 0 | NULL
-- @mask
SELECT username, LEFT(password, 7) AS hash_prefix, password_change_required, failed_count, locked_until
  FROM sys_user;

-- @title 公開されている初期の password を持つ利用者がいない
-- @scope always
-- @expect 0
SELECT COUNT(*) FROM sys_user WHERE password IN ('admin123',
  '$2a$10$b4R.5YvbxFPJ5C39IEFE/ua.G9F82I11lOAyGGNBvWJuLSVFUl41y');

-- @title 見本の顧客・案件・要員・提案・契約と、その派生の data が無い
-- @scope fresh
-- @expect 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0
SELECT (SELECT COUNT(*) FROM m_customer) AS customers, (SELECT COUNT(*) FROM t_project) AS projects,
       (SELECT COUNT(*) FROM t_engineer) AS engineers, (SELECT COUNT(*) FROM t_proposal) AS proposals,
       (SELECT COUNT(*) FROM t_contract) AS contracts,
       (SELECT COUNT(*) FROM t_customer_contact) AS contacts,
       (SELECT COUNT(*) FROM t_engineer_accounting_history) AS engineer_history,
       (SELECT COUNT(*) FROM nf02_nf03_ownership_repair_queue) AS ownership_queue,
       (SELECT COUNT(*) FROM t_legal_entity_backfill_audit) AS legal_entity_audit,
       (SELECT COUNT(*) FROM t_nf09_scope_repair_queue) AS nf09_queue;

-- @title 契約の検収の移行が完了している（完了の目印の1行だけ）
-- @scope fresh
-- @expect 0
SELECT contract_id FROM t_contract_acceptance_backfill;

-- @title 組織は既存 data の移行用の1件だけ
-- @scope fresh
-- @expect LEGACY
SELECT code FROM m_organization_unit WHERE deleted_flag = 0;

-- @title 個人情報の管理者の権限の group がある
-- @scope fresh
-- @expect 1
SELECT COUNT(*) FROM m_permission_group WHERE group_key = 'privacy-admin';

-- @title 個人情報の操作は、個人情報の管理者の group の外では全て拒否されている
-- @scope fresh
-- @expect 5
SELECT COUNT(*) FROM t_permission_group_action a JOIN m_permission_group g ON g.id = a.group_id
 WHERE a.action_key = 'privacy.*' AND a.deny_flag = 1 AND g.group_key <> 'privacy-admin';

-- @title 個人情報の管理者の group に、個人情報の操作の許可がある
-- @scope fresh
-- @expect 2
SELECT COUNT(*) FROM t_permission_group_action a JOIN m_permission_group g ON g.id = a.group_id
 WHERE g.group_key = 'privacy-admin' AND a.deny_flag = 0 AND a.action_key IN ('*', 'privacy.*');

-- @title 個人情報の管理者の group に割り当てられた利用者がいない
-- @scope fresh
-- @expect 0
SELECT COUNT(*) FROM t_user_permission_group u JOIN m_permission_group g ON g.id = u.group_id
 WHERE g.group_key = 'privacy-admin';

-- @title 個人情報の保持と開示の menu がある
-- @scope fresh
-- @expect privacy-retention | 260
-- @expect privacy-dsar | 261
SELECT menu_key, sort_order FROM m_menu WHERE menu_key IN ('privacy-retention', 'privacy-dsar') ORDER BY sort_order;

-- @title 取込センターの menu は管理者だけに見える
-- @scope fresh
-- @expect import-center | 262 | 管理者
SELECT m.menu_key, m.sort_order, r.role FROM m_menu m JOIN t_role_menu r ON r.menu_id = m.id
 WHERE m.menu_key = 'import-center';

-- @title 取込の記録の管理の許可は管理用の group だけにある
-- @scope fresh
-- @expect privacy-admin
-- @expect role-admin
SELECT g.group_key FROM t_permission_group_action a JOIN m_permission_group g ON g.id = a.group_id
 WHERE a.action_key = 'import.metadata.manage' AND a.deny_flag = 0 ORDER BY g.group_key;

-- @title 取込の記録の管理は、その外の group では拒否されている
-- @scope fresh
-- @expect 4
SELECT COUNT(*) FROM t_permission_group_action a JOIN m_permission_group g ON g.id = a.group_id
 WHERE a.action_key = 'import.metadata.manage' AND a.deny_flag = 1
   AND g.group_key NOT IN ('role-admin', 'privacy-admin');

-- @title 個人情報の保持と開示の表がある
-- @scope always
-- @expect 8
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name IN
 ('m_pii_data_element', 'm_retention_policy', 't_legal_hold', 't_privacy_projection_state', 't_privacy_request',
  't_privacy_request_subject_link', 't_privacy_action', 't_privacy_export_package');

-- @title 保持期間・保全・開示請求の data が無い
-- @scope fresh
-- @expect 0
SELECT (SELECT COUNT(*) FROM m_retention_policy) + (SELECT COUNT(*) FROM t_legal_hold)
     + (SELECT COUNT(*) FROM t_privacy_request);

-- @title 個人情報の状態を検査する制約がある
-- @scope always
-- @expect 4
SELECT COUNT(*) FROM information_schema.table_constraints WHERE constraint_schema = DATABASE()
   AND constraint_type = 'CHECK' AND constraint_name IN ('chk_privacy_request_status',
   'chk_privacy_request_channel', 'chk_privacy_request_delivery_method', 'chk_legal_hold_kind');

-- @title 個人情報の項目の一覧（文書の外）の件数
-- @scope fresh
-- @expect 38
SELECT COUNT(*) FROM m_pii_data_element
 WHERE tenant_id = 'default' AND data_element_id NOT LIKE 'DOCUMENT:%';

-- @title 全ての文書の種別が個人情報の項目の一覧にある
-- @scope fresh
-- @expect 0
SELECT COUNT(*) FROM m_document_type dt WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
 WHERE e.tenant_id = 'default' AND e.data_element_id = CONCAT('DOCUMENT:', dt.code));

-- @title 取込に使う文書の種別がある
-- @scope fresh
-- @expect IMPORT | INCOMING
-- @expect RESUME_INGESTION | INCOMING
SELECT code, direction FROM m_document_type WHERE code IN ('IMPORT', 'RESUME_INGESTION')
   AND deleted_flag = 0 ORDER BY code;

-- @title 本人を特定できない文書の種別
-- @scope fresh
-- @expect DOCUMENT:IMPORT
-- @expect DOCUMENT:MANAGEMENT_REPORT
-- @expect DOCUMENT:SERVICE_REQUEST_ATTACHMENT
SELECT data_element_id FROM m_pii_data_element WHERE tenant_id = 'default' AND data_element_id LIKE 'DOCUMENT:%'
   AND subject_attribution = 'NOT_ATTRIBUTABLE' ORDER BY data_element_id;

-- @title 個人情報の項目の責任者・分類・棚卸は全て未設定
-- @scope fresh
-- @expect 0
SELECT COUNT(*) FROM m_pii_data_element WHERE owner_state <> 'UNKNOWN' OR data_class <> 'UNKNOWN'
    OR inventory_status <> 'UNKNOWN' OR owner_ref IS NOT NULL;

-- @title 個人情報の項目の本人の特定の方法が全て決まっている
-- @scope fresh
-- @expect 0
SELECT COUNT(*) FROM m_pii_data_element WHERE subject_attribution = 'UNKNOWN'
   AND (provider_id IS NOT NULL OR data_element_id LIKE 'DOCUMENT:%' OR data_element_id LIKE 'INTEGRATION_HUB_%'
        OR data_element_id = 'EXTERNAL_API_READ_SNAPSHOT');

-- @title 退社の二者確認の個人情報の項目がある
-- @scope fresh
-- @expect 9
SELECT COUNT(*) FROM m_pii_data_element WHERE tenant_id = 'default' AND data_element_id LIKE 'LIFECYCLE_DUAL_%'
   AND provider_id IS NULL AND subject_attribution = 'UNKNOWN';

-- @title AI の外部送信の費用の表がある
-- @scope always
-- @expect 2
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name IN
 ('t_ai_external_send_cost_bucket', 't_ai_external_send_cost_entry');

-- @title AI の外部送信の費用の記録が無い
-- @scope fresh
-- @expect 0
SELECT (SELECT COUNT(*) FROM t_ai_external_send_cost_bucket)
     + (SELECT COUNT(*) FROM t_ai_external_send_cost_entry);

-- @title AI の外部送信の対象になった記録が無い
-- @scope fresh
-- @expect 0
SELECT COUNT(*) FROM t_ai_recommendation_run WHERE dispatch_state <> 'NOT_APPLICABLE';

-- @title 監査の記録を照会する索引がある
-- @scope always
-- @expect 3
SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE()
   AND table_name = 't_audit_log' AND index_name = 'idx_audit_dispatch_key';

-- @title 退社の二者確認の表がある
-- @scope always
-- @expect 7
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name IN
 ('t_lifecycle_dual_submission', 't_lifecycle_dual_submission_document', 't_lifecycle_dual_submission_org_fence',
  't_lifecycle_dual_confirmation', 't_lifecycle_dual_projection', 't_lifecycle_dual_idempotency',
  't_lifecycle_dual_event');

-- @title 退社の二者確認の data が無い
-- @scope fresh
-- @expect 0
SELECT (SELECT COUNT(*) FROM t_lifecycle_dual_submission) + (SELECT COUNT(*) FROM t_lifecycle_dual_submission_document)
     + (SELECT COUNT(*) FROM t_lifecycle_dual_submission_org_fence) + (SELECT COUNT(*) FROM t_lifecycle_dual_confirmation)
     + (SELECT COUNT(*) FROM t_lifecycle_dual_projection) + (SELECT COUNT(*) FROM t_lifecycle_dual_idempotency)
     + (SELECT COUNT(*) FROM t_lifecycle_dual_event);

-- @title 退社の二者確認の記録の変更と削除を拒む trigger がある
-- @scope always
-- @expect 12
SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = DATABASE()
   AND event_object_table LIKE 't\_lifecycle\_dual\_%';

-- @title 退社の二者確認の集計の表には trigger が無い
-- @scope always
-- @expect 0
SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = DATABASE()
   AND event_object_table = 't_lifecycle_dual_projection';

-- @title 退社の二者確認の重複を防ぐ制約がある
-- @scope always
-- @expect 1
SELECT COUNT(*) FROM information_schema.check_constraints WHERE constraint_schema = DATABASE()
   AND constraint_name = 'ck_dual_idem_key';

-- @title 文書の保存先を照会する索引がある
-- @scope always
-- @expect 1
SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE()
   AND table_name = 't_document_version' AND index_name = 'idx_dv_storage_key'
   AND column_name = 'storage_key' AND non_unique = 1;

-- @title backup の書込み静止の表がある
-- @scope always
-- @expect 3
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name IN
 ('sys_backup_quiesce_request', 'sys_backup_quiesce_instance', 'sys_backup_quiesce_ack');

-- @title backup の書込み静止の記録が無い
-- @scope fresh
-- @expect 0
SELECT (SELECT COUNT(*) FROM sys_backup_quiesce_request) + (SELECT COUNT(*) FROM sys_backup_quiesce_instance)
     + (SELECT COUNT(*) FROM sys_backup_quiesce_ack);

-- @title 書込み静止の要求を1つに限る列がある
-- @scope always
-- @expect 1
SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE()
   AND table_name = 'sys_backup_quiesce_request' AND column_name = 'active_slot'
   AND extra LIKE '%STORED GENERATED%';

-- @title 書込み静止の要求を1つに限る索引がある
-- @scope always
-- @expect 1
SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE()
   AND table_name = 'sys_backup_quiesce_request' AND index_name = 'uk_bq_request_active'
   AND column_name = 'active_slot' AND non_unique = 0;

-- @title 機能の開放の表がある
-- @scope always
-- @expect 9
SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name LIKE 't\_feature\_%';

-- @title 機能の開放の記録が無い
-- @scope fresh
-- @expect 0
SELECT (SELECT COUNT(*) FROM t_feature_enablement_generation) + (SELECT COUNT(*) FROM t_feature_enablement_request)
     + (SELECT COUNT(*) FROM t_feature_enablement_state) + (SELECT COUNT(*) FROM t_feature_enablement_setting)
     + (SELECT COUNT(*) FROM t_feature_sign_off) + (SELECT COUNT(*) FROM t_feature_sign_off_extension)
     + (SELECT COUNT(*) FROM t_feature_sign_off_bundle) + (SELECT COUNT(*) FROM t_feature_sign_off_bundle_member)
     + (SELECT COUNT(*) FROM t_feature_enablement_event);

-- @title 機能の開放の申請と署名を1つに限る列がある
-- @scope always
-- @expect 3
SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE()
   AND table_name LIKE 't\_feature\_%' AND column_name IN ('pending_slot', 'active_slot')
   AND extra LIKE '%STORED GENERATED%';

-- @title 機能の開放の記録の変更と削除を拒む trigger がある
-- @scope always
-- @expect 6
SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = DATABASE()
   AND event_object_table IN ('t_feature_enablement_event', 't_feature_sign_off_bundle_member',
   't_feature_sign_off_extension');

-- @title 機能の開放の menu は管理者だけに見える
-- @scope fresh
-- @expect 1
SELECT COUNT(*) FROM m_menu m JOIN t_role_menu r ON r.menu_id = m.id WHERE m.menu_key = 'feature-enablement';

-- @title 作業用の procedure が残っていない
-- @scope always
-- @expect 0
-- @fix 前の変更の途中で残った作業用の procedure なら、DB の管理者が、名前が __ses_ で始まる procedure を DROP PROCEDURE で消してから、verify を実行し直してください。それ以外の名前なら消さずに、証拠の行を製品の提供元へ送ってください
SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema = DATABASE();

-- @title trigger の件数がこの製品の件数と同じ
-- @scope always
-- @expect 73
SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = DATABASE();

-- @title 表ごとの trigger の件数
-- @scope always
-- @record
SELECT event_object_table, COUNT(*) FROM information_schema.triggers WHERE trigger_schema = DATABASE()
 GROUP BY event_object_table ORDER BY event_object_table;
