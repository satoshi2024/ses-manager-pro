-- FeatureEnablementSnapshotHolderStartupTest 専用の seed（専用の H2 DB の初期化で流す。共有の testdb には入れない）。
-- NF04 の開放状態を入れ、起動の時点で snapshot が NF04 を開いた状態で読み込まれることを確かめる。
INSERT INTO t_feature_enablement_generation (tenant_id, generation, updated_at)
VALUES ('default', 3, TIMESTAMP '2026-11-20 10:00:00');
INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, version, opened_by, opened_at, updated_at)
VALUES ('default', 'NF04', 'OPEN', 1, 990010, TIMESTAMP '2026-11-20 10:00:00', TIMESTAMP '2026-11-20 10:00:00');
