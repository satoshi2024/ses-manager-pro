-- ============================================================
-- V204: 機能の開放を管理者1名の操作にする（ENT-FE-C1。.kiro/specs/feature-enablement-console/requirements.md §2 の D-11〜D-14）
--
-- 開放状態（t_feature_enablement_state）と設定（t_feature_enablement_setting）から、申請の参照・申請者と承認者の別の CHECK・
-- 申請の行への複合 FK を外し、開いた（変えた）管理者1名だけを持つ形に作り直す。
--   - 開放状態: open_request_id・approved_by を無くし、開いた管理者（opened_by）・理由（open_reason）・条件の要約
--     （open_condition_summary）・設定の指紋（config_fingerprint・config_fingerprint_format）を持つ。
--   - 設定: request_id・requested_by・approved_by・approved_at を無くし、変えた管理者（changed_by）と時刻（changed_at）を持つ。
--     値は VARCHAR(4000)。key の CHECK は NF06・NF07 の設定を含める（値を書く経路は後の変更で足す）。
--   - 履歴（t_feature_enablement_event）: 開いた・閉じた・設定を変えた理由の列（reason）を足す。開放状態の open_reason は最後に開いた
--     理由だけを持ち、開き直すと上書きするため、理由の履歴の正はこの列（監査にも同じ本文を残す。ENT-FE-C1b）。
--
-- 規則:
--   - 開いている行（OPEN・OPEN_PENDING_RESTART）は引き継がない（二人の承認で開いた状態を、1名の操作の規則で開いたことにしない）。
--     消す前に履歴へ AUTO_CLOSED（理由 SCHEMA_V204）を残し、tenant の世代を1つ上げる。行の無い開放単位は CLOSED として扱うため、
--     管理者が画面で開き直す。閉じている行の理由は履歴（t_feature_enablement_event）に残っている。
--   - lock の順は application と同じ（世代の行 → 開放状態 → 設定）。世代と履歴の書込みは最初の DDL の前に終える
--     （MySQL の DDL は暗黙に commit する）。
--   - 設定の値は移す（旧い表の CHECK と FK を外して名前を変え、新しい表へ写してから消す。途中で止まっても値は残る）。
--   - 新規導入では2表とも空のため、どの文も行を書かない。
--   - 申請・署名・署名の延長・署名の組の表と trigger は変えない（trigger の件数は変わらない。履歴に足す列も追記専用の trigger の対象）。
--   - 時刻の列に DEFAULT を付けない。FK を持たない（参照動作も無い）。
-- 規約（決定XB-6）: V1・V203 へ書き戻さない。H2 の schema-feature-enablement-h2.sql と engineer-schema-h2.sql は V203 と本 migration を
-- 重ねた結果の定義を持ち、FeatureEnablementSchemaContractTest が一致を固定する。
-- ============================================================

-- 1. 世代を1つ上げ、開いている行を履歴へ残す
INSERT INTO t_feature_enablement_generation (tenant_id, generation, updated_at)
SELECT DISTINCT s.tenant_id, 1, NOW(6)
FROM t_feature_enablement_state s
ON DUPLICATE KEY UPDATE generation = t_feature_enablement_generation.generation + 1, updated_at = NOW(6);

INSERT INTO t_feature_enablement_event (tenant_id, subject_type, subject_key, subject_id, event_type, from_state, to_state,
                                        reason_code, condition_summary, actor_type, actor_user_id, correlation_id,
                                        generation, occurred_at)
SELECT s.tenant_id, 'FEATURE', s.feature_key, s.id, 'AUTO_CLOSED', s.state, 'AUTO_CLOSED',
       'SCHEMA_V204', NULL, 'SYSTEM', NULL, NULL, g.generation, NOW(6)
FROM t_feature_enablement_state s
JOIN t_feature_enablement_generation g ON g.tenant_id = s.tenant_id
WHERE s.state IN ('OPEN', 'OPEN_PENDING_RESTART')
ORDER BY s.id;

-- 2. 履歴に理由の列を足す
ALTER TABLE t_feature_enablement_event
    ADD COLUMN reason VARCHAR(500) NULL COMMENT '管理者が書いた理由（開いた・閉じた・設定を変えた。個人名・連絡先を書かない）';

-- 3. 開放状態を作り直す
DROP TABLE t_feature_enablement_state;

CREATE TABLE t_feature_enablement_state (
    id                        BIGINT        NOT NULL AUTO_INCREMENT COMMENT '行の番号',
    tenant_id                 VARCHAR(100)  NOT NULL COMMENT '設定の tenant',
    feature_key               VARCHAR(64)   NOT NULL COMMENT '開放単位の key',
    state                     VARCHAR(30)   NOT NULL COMMENT 'CLOSED / OPEN / OPEN_PENDING_RESTART / AUTO_CLOSED / MANUALLY_CLOSED',
    version                   INT           NOT NULL DEFAULT 0 COMMENT '楽観 lock の版',
    opened_by                 BIGINT        NULL     COMMENT '開いた管理者 sys_user.id',
    opened_at                 DATETIME(6)   NULL     COMMENT '開放の時刻',
    open_reason               VARCHAR(500)  NULL     COMMENT '開いた理由（個人名・連絡先を書かない）',
    open_condition_summary    VARCHAR(2000) NULL     COMMENT '開いた時の条件の code と成否だけ（値・氏名を含めない）',
    config_fingerprint        CHAR(64)      NULL     COMMENT '開いた時の設定の指紋（設定の変化の検出に使う開放単位だけ）',
    config_fingerprint_format VARCHAR(64)   NULL     COMMENT '設定の指紋の正規形の版',
    restart_applied_at        DATETIME(6)   NULL     COMMENT 'NF05: 起動で反映した時刻',
    closed_reason             VARCHAR(64)   NULL     COMMENT '閉鎖・自動閉鎖の理由の code',
    closed_by                 BIGINT        NULL     COMMENT '手動閉鎖の管理者（自動閉鎖は NULL）',
    closed_at                 DATETIME(6)   NULL     COMMENT '閉鎖の時刻',
    unverifiable_since        DATETIME(6)   NULL     COMMENT '評価できない状態の始まり（全 instance が共有する一時の閉鎖）',
    unverifiable_reason       VARCHAR(64)   NULL     COMMENT '評価できない理由の code',
    updated_at                DATETIME(6)   NOT NULL COMMENT '最後に変えた時刻',
    PRIMARY KEY (id),
    CONSTRAINT uk_fe_state UNIQUE (tenant_id, feature_key),
    CONSTRAINT ck_fe_state_key CHECK (feature_key IN ('NF01', 'NF01_DUAL_CONFIRMATION', 'NF02', 'NF02_CUSTOMER_PORTAL',
        'NF03', 'NF03_CERTIFICATION_PII', 'NF04', 'NF05_INBOUND', 'NF05_OUTBOUND', 'NF06', 'NF07_RETENTION', 'NF07_DSAR',
        'NF10')),
    CONSTRAINT ck_fe_state_value CHECK (state IN ('CLOSED', 'OPEN', 'OPEN_PENDING_RESTART', 'AUTO_CLOSED',
        'MANUALLY_CLOSED')),
    CONSTRAINT ck_fe_state_open CHECK (state NOT IN ('OPEN', 'OPEN_PENDING_RESTART')
        OR (opened_by IS NOT NULL AND opened_at IS NOT NULL)),
    CONSTRAINT ck_fe_state_restart CHECK (state <> 'OPEN_PENDING_RESTART' OR feature_key IN ('NF05_INBOUND',
        'NF05_OUTBOUND')),
    CONSTRAINT ck_fe_state_closed CHECK (state NOT IN ('AUTO_CLOSED', 'MANUALLY_CLOSED')
        OR (closed_reason IS NOT NULL AND closed_at IS NOT NULL)),
    CONSTRAINT ck_fe_state_manual CHECK (state <> 'MANUALLY_CLOSED' OR closed_by IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='機能の開放状態';

-- 4. 設定を作り直し、値を移す（CHECK と FK の名前は schema で一意のため、旧い表から先に外す）
ALTER TABLE t_feature_enablement_setting
    DROP FOREIGN KEY fk_fe_setting_request,
    DROP CHECK ck_fe_setting_key,
    DROP CHECK ck_fe_setting_separation;

RENAME TABLE t_feature_enablement_setting TO t_feature_enablement_setting_v203;

CREATE TABLE t_feature_enablement_setting (
    id            BIGINT        NOT NULL AUTO_INCREMENT COMMENT '行の番号',
    tenant_id     VARCHAR(100)  NOT NULL COMMENT '設定の tenant',
    setting_key   VARCHAR(64)   NOT NULL COMMENT '設定の key',
    setting_value VARCHAR(4000) NULL     COMMENT '値（NULL は未設定）',
    version       INT           NOT NULL DEFAULT 0 COMMENT '楽観 lock の版',
    changed_by    BIGINT        NOT NULL COMMENT '変えた管理者 sys_user.id',
    changed_at    DATETIME(6)   NOT NULL COMMENT '変えた時刻',
    PRIMARY KEY (id),
    CONSTRAINT uk_fe_setting UNIQUE (tenant_id, setting_key),
    CONSTRAINT ck_fe_setting_key CHECK (setting_key IN ('nf02-customer-portal.visible-since',
        'nf06.import-admission.source-codes', 'nf07.dsar.due-days', 'nf07.dsar.package-max-age',
        'nf07.dsar.identity-rule-ref'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='管理者が画面で変える機能の設定';

INSERT INTO t_feature_enablement_setting (tenant_id, setting_key, setting_value, version, changed_by, changed_at)
SELECT o.tenant_id, o.setting_key, o.setting_value, o.version, o.approved_by, o.approved_at
FROM t_feature_enablement_setting_v203 o
ORDER BY o.id;

DROP TABLE t_feature_enablement_setting_v203;
