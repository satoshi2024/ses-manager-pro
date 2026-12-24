-- V1のDROP TABLEより先に、共有H2 DBに残り得る文書参照FKを解放する。
ALTER TABLE IF EXISTS t_import_job DROP CONSTRAINT IF EXISTS fk_import_job_document;
ALTER TABLE IF EXISTS t_import_job DROP CONSTRAINT IF EXISTS fk_import_job_document_version;
-- NF01 B0（V195相当）: V1が作り直す sys_user・m_organization_unit・t_document_version へのFKを解放する。
-- 付け直しは schema-nf01-dual-confirmation-h2.sql が行う（t_lifecycle_case・t_lifecycle_task はV1が作り直さない）。
ALTER TABLE IF EXISTS t_lifecycle_dual_submission DROP CONSTRAINT IF EXISTS fk_dual_submission_submitter;
ALTER TABLE IF EXISTS t_lifecycle_dual_submission_document DROP CONSTRAINT IF EXISTS fk_dual_doc_version;
ALTER TABLE IF EXISTS t_lifecycle_dual_submission_org_fence DROP CONSTRAINT IF EXISTS fk_dual_org_unit;
ALTER TABLE IF EXISTS t_lifecycle_dual_confirmation DROP CONSTRAINT IF EXISTS fk_dual_confirmation_confirmer;
ALTER TABLE IF EXISTS t_lifecycle_dual_idempotency DROP CONSTRAINT IF EXISTS fk_dual_idem_actor;
-- V242（#1020）: V1が m_workplace をDROPする前に、後段schemaが作るFK付き表を落とす（再初期化対策）。
-- V243（#1021）: 派遣雇用条件の履歴表も、V1が t_engineer を作り直す前に落とす。
DROP TABLE IF EXISTS t_engineer_dispatch_employment CASCADE;
DROP TABLE IF EXISTS t_workplace_limitation_notice CASCADE;
DROP TABLE IF EXISTS m_workplace_unit CASCADE;
DROP TABLE IF EXISTS m_dispatch_office CASCADE;
-- engineer-schema-h2.sql が作るFK付き表と #1021 の雇用条件表（再初期化対策）。
DROP TABLE IF EXISTS t_allocation_plan CASCADE;
DROP TABLE IF EXISTS t_engineer_dispatch_employment CASCADE;
-- V244（#1022）: 派遣の記録4表は契約へのFKがRESTRICTのため、V1が t_contract を
-- 作り直す前に落とす（再初期化対策。表は schema-dispatch-compliance-h2.sql が作り直す）。
DROP TABLE IF EXISTS t_compliance_complaint_history CASCADE;
DROP TABLE IF EXISTS t_training_history CASCADE;
DROP TABLE IF EXISTS t_career_consulting_history CASCADE;
DROP TABLE IF EXISTS t_employment_stability_history CASCADE;
-- V261（#1200）: t_portal_user へのFKを持つ再設定token表。V1が t_portal_user を
-- 作り直す前に落とす（再初期化対策。表は schema-portal-h2.sql 等が作り直す）。
DROP TABLE IF EXISTS t_portal_password_reset CASCADE;
