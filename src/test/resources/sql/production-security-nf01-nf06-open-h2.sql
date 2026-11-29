-- FE-B01・FE-B02（feature-enablement-console requirements §7「機能を閉じる」、復審 rb-fe-b-656d71b8 の P3-4）: prod の完全な context
-- （ProductionSecurityConfigurationTest）で、NF01 本体・NF01 二者確認・NF06 が DB で開いていて、要る署名は全て有効期間の内
-- （openUntil が未来で、起動の時点の実効値は開）なのに、固有の条件を満たさない状態から起動する。
--   - NF01 二者確認: 証跡種別が許可値の外の行（小文字の dual_confirmation）がテンプレートにある。NF01 と二者確認は署名を要しない
--     （ENT-FE-C1）。
--   - NF06: admission の署名 NF06_ADMISSION に構造化された値が無い（決定 ID・承認 tenant・source code・digest が無い）。行参照の鍵は
--     test 用の鍵で prod では使えない。以前は ImportAdmissionStartupValidator・ImportRowReferenceKeyStartupValidator が起動を止めた。
-- 値は全て合成。class 専用の H2 へ context の初期化で1回だけ投入する（冪等）。ID は段階 C の seed（980001・980201〜・980301）と
-- 重ならない範囲にする。
INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, version, opened_by, opened_at, updated_at)
SELECT 'default', v.feature_key, 'OPEN', 1, 980101, TIMESTAMP '2026-11-20 10:00:00', TIMESTAMP '2026-11-20 10:00:00'
FROM (VALUES ('NF01'), ('NF01_DUAL_CONFIRMATION'), ('NF06')) AS v(feature_key)
WHERE NOT EXISTS (SELECT 1 FROM t_feature_enablement_state s WHERE s.tenant_id = 'default'
    AND s.feature_key = v.feature_key);

INSERT INTO m_lifecycle_template (template_type, name, version_no, status, valid_from)
SELECT 'FE-PROD-SEED', 'FE-B01 の起動の試験', 1, 'INACTIVE', DATE '2026-11-01'
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM m_lifecycle_template WHERE template_type = 'FE-PROD-SEED');

INSERT INTO m_lifecycle_template_task (template_id, task_code, task_name, assignee_rule, evidence_type)
SELECT t.id, 'DUAL1', '二者確認', 'ROLE', 'dual_confirmation'
FROM m_lifecycle_template t
WHERE t.template_type = 'FE-PROD-SEED'
  AND NOT EXISTS (SELECT 1 FROM m_lifecycle_template_task k WHERE k.template_id = t.id);

INSERT INTO t_feature_sign_off (id, tenant_id, kind_code, reference, signer_role, signed_on, expires_on, kind_class,
    content_sha256, size_bytes, stored_name, status, registered_by, registered_at, confirmed_by, confirmed_at)
SELECT v.id, 'default', v.kind_code, v.reference, v.signer_role, DATE '2020-01-01', DATE '2099-12-31', v.kind_class,
    REPEAT('a', 64), 10, v.stored_name, 'CONFIRMED', 980101, TIMESTAMP '2026-11-01 10:00:00', 980102,
    TIMESTAMP '2026-11-01 11:00:00'
FROM (VALUES
    (980413, 'NF06_ADMISSION', 'DO-NF06-FIXTURE-0001', 'DATA_OWNER', 'DECISION', 'fe-b-nf06-01.pdf'),
    (980414, 'NF06_PRIVACY_RAW_CSV', 'PRV-NF06-FIXTURE-02', 'PRIVACY', 'EVIDENCE', 'fe-b-nf06-02.pdf'),
    (980415, 'NF06_SRE_LB', 'SRE-NF06-FIXTURE-03', 'SRE', 'EVIDENCE', 'fe-b-nf06-03.pdf'),
    (980416, 'NF06_DBA_ACCOUNT', 'DBA-NF06-FIXTURE-04', 'DBA', 'EVIDENCE', 'fe-b-nf06-04.pdf'),
    (980417, 'NF06_STAGING_CHECK', 'STG-NF06-FIXTURE-05', 'PRODUCTION_OWNER', 'EVIDENCE', 'fe-b-nf06-05.pdf')
) AS v(id, kind_code, reference, signer_role, kind_class, stored_name)
WHERE NOT EXISTS (SELECT 1 FROM t_feature_sign_off s WHERE s.id = v.id);
