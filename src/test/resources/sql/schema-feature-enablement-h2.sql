-- 機能の開放の4表（V203・V204・V211 を重ねた結果。FE-A01・ENT-FE-C1・ENT-FE-C4）の H2 変種。
-- 各 migration は ENGINE・COMMENT・trigger・旧い表の DROP・RENAME と値の移行を含むため H2 では流さず、同じ表・列・型・NULL 可否・主キー・
-- 一意 key・索引・CHECK を置く（trigger は作らない）。V223 で画面「機能の開放」を撤去した後も表は残すため、表の定義は残す。
-- 共有H2（DB_CLOSE_DELAY=-1）は context ごとに schema-locations を再実行するため、表・索引とも IF NOT EXISTS で
-- 冪等にする。engineer-schema-h2.sql も同じ定義を持つ。重ねた結果との一致は FeatureEnablementSchemaContractTest が固定する。
CREATE TABLE IF NOT EXISTS t_feature_enablement_generation (
    tenant_id   VARCHAR(100) NOT NULL,
    generation  BIGINT       NOT NULL,
    updated_at  DATETIME(6)  NOT NULL,
    PRIMARY KEY (tenant_id)
);

CREATE TABLE IF NOT EXISTS t_feature_enablement_state (
    id                        BIGINT        NOT NULL AUTO_INCREMENT,
    tenant_id                 VARCHAR(100)  NOT NULL,
    feature_key               VARCHAR(64)   NOT NULL,
    state                     VARCHAR(30)   NOT NULL,
    version                   INT           NOT NULL DEFAULT 0,
    opened_by                 BIGINT        NULL,
    opened_at                 DATETIME(6)   NULL,
    open_reason               VARCHAR(500)  NULL,
    open_condition_summary    VARCHAR(2000) NULL,
    config_fingerprint        CHAR(64)      NULL,
    config_fingerprint_format VARCHAR(64)   NULL,
    restart_applied_at        DATETIME(6)   NULL,
    closed_reason             VARCHAR(64)   NULL,
    closed_by                 BIGINT        NULL,
    closed_at                 DATETIME(6)   NULL,
    unverifiable_since        DATETIME(6)   NULL,
    unverifiable_reason       VARCHAR(64)   NULL,
    updated_at                DATETIME(6)   NOT NULL,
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
    CONSTRAINT ck_fe_state_manual CHECK (state <> 'MANUALLY_CLOSED' OR closed_by IS NOT NULL),
    CONSTRAINT ck_fe_state_fingerprint CHECK (feature_key NOT IN ('NF05_INBOUND', 'NF05_OUTBOUND')
        OR state NOT IN ('OPEN', 'OPEN_PENDING_RESTART')
        OR (config_fingerprint IS NOT NULL AND config_fingerprint_format IS NOT NULL))
);

CREATE TABLE IF NOT EXISTS t_feature_enablement_setting (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    tenant_id     VARCHAR(100)  NOT NULL,
    setting_key   VARCHAR(64)   NOT NULL,
    setting_value VARCHAR(4000) NULL,
    version       INT           NOT NULL DEFAULT 0,
    changed_by    BIGINT        NOT NULL,
    changed_at    DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_fe_setting UNIQUE (tenant_id, setting_key),
    CONSTRAINT ck_fe_setting_key CHECK (setting_key IN ('nf02-customer-portal.visible-since',
        'nf06.import-admission.source-codes', 'nf07.dsar.due-days', 'nf07.dsar.package-max-age',
        'nf07.dsar.identity-rule-ref'))
);

CREATE TABLE IF NOT EXISTS t_feature_enablement_event (
    id                BIGINT        NOT NULL AUTO_INCREMENT,
    tenant_id         VARCHAR(100)  NOT NULL,
    subject_type      VARCHAR(20)   NOT NULL,
    subject_key       VARCHAR(64)   NOT NULL,
    subject_id        BIGINT        NULL,
    event_type        VARCHAR(40)   NOT NULL,
    from_state        VARCHAR(30)   NULL,
    to_state          VARCHAR(30)   NULL,
    reason_code       VARCHAR(64)   NULL,
    condition_summary VARCHAR(2000) NULL,
    actor_type        VARCHAR(10)   NOT NULL,
    actor_user_id     BIGINT        NULL,
    correlation_id    VARCHAR(64)   NULL,
    generation        BIGINT        NOT NULL,
    occurred_at       DATETIME(6)   NOT NULL,
    reason            VARCHAR(500)  NULL,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_fe_event_subject ON t_feature_enablement_event (tenant_id, subject_type, subject_key, id);
CREATE INDEX IF NOT EXISTS idx_fe_event_time ON t_feature_enablement_event (tenant_id, occurred_at);

-- V203 の menu `feature-enablement` の seed は置かない（V223 で画面「機能の開放」を撤去し、menu と付与の行を消す）。
