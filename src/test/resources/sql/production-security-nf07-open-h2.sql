-- FE-C06（feature-enablement-console design §8.5 の 6）: prod の完全な context（ProductionSecurityConfigurationTest）で、
-- NF07 保持・保全が DB で開いていて、その技術の条件（privacy-admin・Journal・鍵）を満たさない状態から起動する。起動時検査の validator が
-- 開いている capability として検査する（以前は prod で起動を止めた）。値は全て合成。class 専用の H2 へ context の初期化で1回だけ
-- 投入する（冪等）。
INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, version, opened_by, opened_at, updated_at)
SELECT 'default', 'NF07_RETENTION', 'OPEN', 1, 980101, TIMESTAMP '2026-11-20 10:00:00',
    TIMESTAMP '2026-11-20 10:00:00'
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM t_feature_enablement_state WHERE tenant_id = 'default'
    AND feature_key = 'NF07_RETENTION');
