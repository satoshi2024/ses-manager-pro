# mechanical source coverage evidence

> **読み方（2026-12-17）**: 本人請求（DSAR）は PR #695 で撤去した（2026-12-16。V222）。本書の DSAR に関する記述は当時の記録で、今の動きではない。保存期間と保全は今も有効。

実行日: 2026-08-28（Asia/Tokyo）
実行方式: read-only。DB、filesystem、backup/replica、HTTP、外部providerへの接続なし。

## command

```powershell
pwsh -NoProfile -File .\tools\privacy-retention-dsar\inventory-coverage.ps1
```

## result

| field | value |
|---|---:|
| status | `COVERAGE_EXPLICIT_POLICY_UNKNOWN` |
| exit code | `0`（構造coverageのみ。policy unknownは処分BLOCKED） |
| migration file / table / CREATE column record / ALTER column record | `116 / 180 / 4,279 / 153` |
| entity table | `176` |
| provider/gateway/file/backup/restore/export/search/cache/audit/integration/AI/storage candidate file | `424` |
| provider discovery | `filename_or_content_semantic_scan` |
| source coverage unique column refs | `2,652` |
| explicit inventory record（DB / FILE / AI） | `157（140 / 10 / 7）` |
| privacy catalog explicit / unclassified / policy unknown table | `180 / 0 / 78` |
| source coverage unmapped / missing column / extra column / missing entity / missing provider / extra provider | `0 / 0 / 0 / 0 / 0 / 0` |
| providerCallCount / writeCount | `0 / 0` |
| inventory SHA-256 | `dc5ffa99600e5f5e1a7307d12b8aee11807bec7719432b2b0751ae5540fe679c` |
| source coverage SHA-256 | `c0329640bdb4eac9fad688b74d12437643eb475180afe71de53a48b5e882322b` |
| source manifest SHA-256 | `13ad323d76ca1d0dc96de3ff1bce7118338d5060cb3377a5f44e99b4a934ed37` |

inventory SHAは対象inventoryそのもの、source manifest SHAはmigration table/column・entity・provider候補の正規化列をハッシュした値である。固定値をinventory自身へ埋め込まず、同じcommandのstdoutと本ファイルを証跡にする。

## privacy catalog policy unknown tables（全件 UNKNOWN/BLOCKED）

source-coverage manifestは全source table/column/entity/provider候補を明示している。main privacy catalogは全180 tableを個別rowで明示し、未分類は0である。一方、以下の78 tableはpolicy未承認のためowner/purpose/trigger/policy version/hold/disposition/DSAR provider/result evidenceをUNKNOWN/BLOCKEDとして分類しており、処分候補にしない。

```text
m_approval_route
m_approval_route_step
m_compliance_external_reviewer_type
m_compliance_mapping_review_requirement_group
m_compliance_mapping_review_requirement_type
m_compliance_mapping_source
m_compliance_mapping_version
m_compliance_verification_method
m_compliance_verification_source
m_contract_template
m_cost_center
m_document_type
m_external_mapping
m_lifecycle_template
m_lifecycle_template_task
m_lifecycle_template_task_dep
m_menu
m_organization_unit
m_overtime_agreement
m_permission_group
m_portal_organization
m_saved_view
m_survey_template
m_system_config
m_work_calendar
m_work_calendar_day
m_workplace
shedlock
t_ai_evaluation
t_ai_feedback
t_ai_outcome
t_ai_recommendation_item
t_approval_action
t_approval_delegation
t_approval_delegation_type
t_approval_participant
t_approval_request
t_approval_responsibility
t_attendance_month
t_bp_evaluation
t_bp_price_negotiation
t_bp_terms
t_compliance_finding
t_compliance_mapping_approval_event
t_compliance_mapping_status_event
t_compliance_operation_ledger
t_compliance_responsible_assignment
t_compliance_snapshot_operation
t_contract_acceptance_backfill
t_contract_compliance_worker_state
t_digital_invoice
t_digital_invoice_event
t_document_hash_claim
t_employee_attendance_break
t_engineer_accounting_history
t_engineer_bp_affiliation
t_engineer_sales
t_integration_job_event
t_invoice_payment
t_leave_ledger
t_leave_request
t_lifecycle_case
t_lifecycle_event
t_lifecycle_evidence_link
t_lifecycle_task
t_lifecycle_task_dep
t_management_budget
t_monthly_accounting_dimension
t_organization_relation_history
t_overtime_followup
t_peppol_participant
t_permission_group_action
t_portal_user_permission
t_project_skill
t_role_menu
t_survey_campaign
t_task_notification_log
t_user_organization
t_user_permission_group
```

privacy catalogの機械的未分類は0になったが、policy unknownは78件残る。法的保持、owner、purpose、policy version、hold、disposition、DSAR provider、result evidenceを推測で補完せず、PR-R1/0.4、F1-Mを開始しない。承認済みscope/owner/Base、DG-07、外部/社内gateが揃うまで、構造scannerのexit 0をPLAN PASSまたは処分許可と解釈しない。

## 2026-11-28 の再実行（main `90e44ff0`。構造 coverage は閉じていない）

上の節は 2026-08-28 の時点の記録で、現在の値ではない。独立の再確認（2026-11-28。P2-136-1）の指摘を受け、同じ command を main `90e44ff0` と同じ内容の worktree で再実行した（read-only。DB・filesystem・外部への接続なし。`providerCallCount` / `writeCount` は `0 / 0`）。**inventory の登録（件数を埋める作業）は行っていない。**

| field | value |
|---|---:|
| status | `BLOCKED_COVERAGE_INCOMPLETE` |
| exit code | `2（構造 coverage が不足）` |
| migration file / table / CREATE column record / ALTER column record | `202 / 291 / 6,040 / 274` |
| entity table | `269` |
| provider 候補 file | `1,110` |
| source coverage unique column refs | `4,282` |
| explicit inventory record（DB / FILE / AI） | `177（159 / 11 / 7）` |
| privacy catalog explicit / unclassified / policy unknown table | `201 / 90 / 86` |
| source coverage unmapped table / missing column / extra column / missing entity / missing provider / extra provider | `101 / 1,506 / 0 / 86 / 680 / 2` |
| inventory SHA-256 | `0b2c685af153d837320eed250f2effcd629611707a71cb33835f97687d219495` |
| source coverage SHA-256 | `1c8c7a85d5b714c14725b55efb88558267526fc07cb14d89b51f1c759737ac4b` |
| source manifest SHA-256 | `7731aace4a8f74521aa2220d6a09877c257334e69bc732ba5b63fa625562ebcf` |

読み方:

- **`pii-inventory.md` に行が無い表（未登録）は 90 件**（`privacyCatalogUnclassifiedTableCount`。migration の 291 表のうち）。**`source-coverage.md` に mapping が無い表は 101 件**（`sourceCoverageUnmappedTableCount`。未登録の 90 件と、inventory には行があるが source coverage に無い 11 件）。列は 1,506 件、entity は 86 件、provider 候補は 680 件が source coverage に無く、source coverage にだけある provider の行が 2 件ある。
- **`policy unknown 86` は別の数である**: `pii-inventory.md` に行があり `catalogState=UNKNOWN/BLOCKED` と明記した表の数（登録済みで policy が未承認）で、未登録の表の数ではない。2026-08-28 の 78 件から 8 件増えている（その後に inventory へ足した行（DB の記録は 140 → 159 件）のうち、`catalogState=UNKNOWN/BLOCKED` と書いたものの分）。PR #136 の記録（「現行 repo は 86 表」）はこの数だけを書いており、構造の不足（未登録 90・未 mapping 101）を表していなかった。
- 2026-08-28 の時点は `180 / 0 / 78`・不足 0 で構造 coverage が閉じていた。その後に足された migration（migration file は当時の 116 から 202 に、表は 180 から 291 に増えた）の表の多くが inventory・source coverage に登録されていないため、構造 coverage は閉じた状態から退行している。
- **gate の状態**: `gate-evidence-validator.ps1` は、未登録の表が 0 でない、または source coverage の 6 種の不足（unmapped table・missing column・extra column・missing provider・extra provider・missing entity）のどれかが 0 でない時に blocker `STRUCTURAL_COVERAGE_NOT_CLOSED` を出して `HARD_STOP`（exit 2）にする。上の値では未登録 90・不足 5 種のため、**実 repo の `DEV_0_D0` は `STRUCTURAL_COVERAGE_NOT_CLOSED` で `HARD_STOP`** である（validator そのものは今回は実行していない。remote の Head を `git ls-remote` で読むため）。`gate-evidence-validator-test.ps1` の出力の読み方（RB-RECHECK-FIX の code の修正の後）: 途中の `DEV_ONLY_AUTHORIZED` と `validator behaviour checks PASS` は、構造の不足を 0 と書いた stub の coverage と一時の git repository を使う fixture の結果で、検査器の挙動の試験が通ったことだけを示す。実 repo が DEV gate を通ったことを意味しない。実 repo の状態は出力の最後の行に出る（現状は `THIS REPOSITORY: STRUCTURAL_COVERAGE_NOT_CLOSED (DEV gate HARD_STOP)`）。同 test は実 repo について件数を固定せず、「構造の不足が 1 件でもあれば exit 2 と `STRUCTURAL_COVERAGE_NOT_CLOSED` になる」ことを確かめる。
- 影響: `pii-inventory.md` は NF07 の data element catalog の値の正本（V196・V198 の注釈）で、企業が保存期間等の値を決める時の範囲である（D-01・D-02 等の署名は機能を開く条件としては廃止した。[`production-bridge-phased-plan.md`](production-bridge-phased-plan.md) §0）。未登録の表には NF07 自身の表（`t_privacy_request`・`t_legal_hold`・`m_retention_policy` 等）、NF02（`t_service_request`・`t_customer_csat` 等）、NF03（`t_engineer_certification` 等）、NF05（`m_api_client` 等）、NF06（`t_import_validation_row` 等）の表が含まれる。**NF07 を画面で開く前に、この不足を埋める（tasks 0.4）か、不足を企業の個人情報の責任者へ示して扱いを決める必要がある**。担当と時期は未決である（表・列の機械的な登録は実装側でできるが、owner・purpose・保存期間等の値は人が決める。統括の提案（2026-11-29。Privacy Owner と D-02 owner の確認は未取得）が `deploy-runbook.md` §1.7 B にある）。

### 2026-11-30 の再実行（ENT-FE-C4。V211 で署名・申請の 5 表を撤去した後）

同じ command を、V211 を足した worktree で実行した（read-only。`providerCallCount` / `writeCount` は `0 / 0`）。照合は migration の `CREATE TABLE` を数え、`DROP TABLE` を見ないため、撤去した 5 表（`t_feature_enablement_request`・`t_feature_sign_off`・`t_feature_sign_off_extension`・`t_feature_sign_off_bundle`・`t_feature_sign_off_bundle_member`）も 291 表に数える。そのため `pii-inventory.md` の DB-151・152・155〜157 は、列の一覧を残したまま「廃止（撤去済み）」と書いた（行を消すと未登録の表に数えられる）。

| field | 値 |
|---|---:|
| status / exit code | `BLOCKED_COVERAGE_INCOMPLETE` / `2` |
| migration file / table / CREATE column record / ALTER column record | `204 / 291 / 6,065 / 275` |
| entity table | `264`（撤去した 5 entity の分だけ減った） |
| provider 候補 file | `1,104` |
| privacy catalog explicit / unclassified / policy unknown table | `201 / 90 / 85` |
| source coverage unmapped table / missing column / extra column / missing entity / missing provider / extra provider | `101 / 1,512 / 0 / 81 / 674 / 2` |

未登録 90・未 mapping 101 は変わらない（撤去した 5 表は inventory に行があり、source coverage には無い側に数えられ続ける）。

### `pii-inventory.md` に未登録の表（90 件）

```text
m_api_client
m_api_client_scope
m_asset
m_certification
m_certification_alias
m_external_account_system
m_license_plan
m_report_schedule
m_report_template
m_report_template_version
m_retention_policy
m_service_sla_policy
m_training_course
m_webhook_subscription
nf02_nf03_ownership_repair_queue
t_ai_external_send_cost_bucket
t_ai_external_send_cost_entry
t_api_delivery
t_api_delivery_replay_audit
t_api_idempotency_record
t_api_nonce_replay
t_api_purge_checkpoint
t_api_read_snapshot
t_api_read_snapshot_item
t_api_retention_hold
t_api_usage_bucket
t_asset_assignment
t_asset_event
t_asset_inventory_item
t_asset_inventory_run
t_asset_lost_incident
t_asset_offboarding_waiver
t_authorization_global_epoch
t_certification_continuity_group
t_certification_event
t_credential_version
t_customer_csat
t_customer_health_snapshot
t_customer_qbr
t_customer_qbr_action
t_engineer_certification
t_engineer_skill_assessment
t_engineer_skill_event
t_external_account_reference
t_external_api_audit
t_import_identity_registry
t_import_job
t_import_mapping
t_import_source_system
t_import_validation_row
t_import_validation_run
t_inbound_event
t_inbound_event_replay
t_learning_candidate
t_learning_decision_event
t_learning_plan
t_learning_plan_event
t_learning_plan_skill
t_legal_entity_backfill_audit
t_legal_hold
t_license_assignment
t_lifecycle_case_sequence
t_monthly_closing
t_nf09_digital_invoice_provider_message_quarantine
t_nf09_scope_repair_queue
t_portal_user_engineer_link
t_privacy_action
t_privacy_projection_state
t_privacy_request
t_privacy_request_subject_link
t_project_position_event
t_project_skill_event
t_pwa_client_mutation
t_report_delivery
t_report_run
t_report_section_attempt
t_report_section_snapshot
t_service_attachment_compensation
t_service_attachment_link
t_service_comment
t_service_request
t_service_request_sequence
t_service_sla_clock
t_service_sla_escalation
t_service_state_event
t_skill_gap_snapshot
t_skill_tag_alias
t_training_course_skill
t_training_enrollment
t_training_enrollment_expense
```

### inventory には行があるが `source-coverage.md` に mapping が無い表（11 件）

```text
m_pii_data_element
t_feature_enablement_event
t_feature_enablement_generation
t_feature_enablement_request
t_feature_enablement_setting
t_feature_enablement_state
t_feature_sign_off
t_feature_sign_off_bundle
t_feature_sign_off_bundle_member
t_feature_sign_off_extension
t_privacy_export_package
```
