-- FE-B01・FE-B02（feature-enablement-console requirements §7「機能を閉じる」、復審 rb-fe-b-656d71b8 の P3-4）: prod の完全な context
-- （ProductionSecurityConfigurationTest）で、NF01 本体・NF01 二者確認・NF06 が DB で開いていて、要る署名は全て有効期間の内
-- （openUntil が未来で、起動の時点の実効値は開）なのに、固有の条件を満たさない状態から起動する。
--   - NF01 二者確認: 証跡種別が許可値の外の行（小文字の dual_confirmation）がテンプレートにある。NF01 と二者確認は署名を要しない
--     （ENT-FE-C1）。
--   - NF06: 取り込みを許す元のシステムの名単（設定）が無い。行参照の鍵は test 用の鍵で prod では使えない。以前は
--     ImportAdmissionStartupValidator・ImportRowReferenceKeyStartupValidator が起動を止めた。NF06 は署名を要しない（ENT-FE-C2）。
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
