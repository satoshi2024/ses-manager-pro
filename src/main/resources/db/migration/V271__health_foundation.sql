-- ============================================================
-- V271: 健康情報の土台（#1260 MR-07）
-- 事業場・対象者・取扱規程・保存期間・閲覧記録と、指名者だけの権限group。
-- health-officer / stress-check-operator は誰にも割り当てない（割当は管理者が画面で行う）。
-- 管理者・HRも役割だけでは見られない（AuthorizationServiceImpl が短絡許可しない）。
-- ============================================================

CREATE TABLE m_labor_workplace (
  id                       BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '事業場ID',
  tenant_id                VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  legal_entity_id          BIGINT COMMENT '法人ID',
  name                     VARCHAR(200) NOT NULL COMMENT '事業場名',
  address                  VARCHAR(500) COMMENT '所在地',
  industry                 VARCHAR(200) COMMENT '業種',
  valid_from               DATE COMMENT '有効開始日',
  valid_to                 DATE COMMENT '有効終了日',
  industrial_physician_name VARCHAR(200) COMMENT '産業医の名前（任意）',
  industrial_physician_affiliation VARCHAR(300) COMMENT '産業医の所属（任意）',
  referral_name            VARCHAR(300) COMMENT '産業医がいない場合の依頼先（地域産業保健センター等）',
  confirmed_headcount      INT COMMENT '常時使用する人数の確定値（人が確定する。自動で決めない）',
  headcount_confirmed_on   DATE COMMENT '人数を確定した日',
  status                   VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT '状態',
  version                  INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at               DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at               DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag             TINYINT NOT NULL DEFAULT 0,
  INDEX idx_labor_workplace_tenant (tenant_id, status),
  CONSTRAINT chk_labor_workplace_period CHECK (valid_to IS NULL OR valid_from IS NULL OR valid_from <= valid_to),
  CONSTRAINT chk_labor_workplace_headcount CHECK (confirmed_headcount IS NULL OR confirmed_headcount >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='自社の事業場（健康管理）';

CREATE TABLE t_health_worker (
  id                       BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '健康管理の対象者ID',
  tenant_id                VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  worker_type              VARCHAR(20) NOT NULL COMMENT 'ENGINEER / USER',
  engineer_id              BIGINT COMMENT '要員ID（worker_type=ENGINEER）',
  user_id                  BIGINT COMMENT '社内利用者ID（worker_type=USER。要員と紐付く場合は両方）',
  display_name             VARCHAR(200) NOT NULL COMMENT '氏名（健康担当だけが見る台帳内の表示）',
  birth_date               DATE COMMENT '生年月日',
  hire_date                DATE COMMENT '雇入れ日',
  workplace_id             BIGINT COMMENT '事業場ID',
  weekly_scheduled_minutes INT COMMENT '週の所定労働時間（分）',
  standard_weekly_minutes  INT COMMENT '通常の人の週の所定労働時間（分）',
  expected_employment_months INT COMMENT '雇用の見込み期間（月。無期は大きな値ではなくNULL+indefinite_flag）',
  indefinite_flag          TINYINT NOT NULL DEFAULT 0 COMMENT '期間の定めなし（1）',
  specific_work_flag       TINYINT NOT NULL DEFAULT 0 COMMENT '深夜業等の特定業務（1）',
  specific_work_since      DATE COMMENT '特定業務に移った日',
  retirement_date          DATE COMMENT '退職日',
  prior_checkup_date       DATE COMMENT '導入前の前回健診受診日',
  prior_stress_check_date  DATE COMMENT '導入前の前回ストレスチェック実施日',
  override_checkup         VARCHAR(20) COMMENT '健診対象の上書き ELIGIBLE/INELIGIBLE',
  override_stress          VARCHAR(20) COMMENT 'ストレスチェック対象の上書き ELIGIBLE/INELIGIBLE',
  override_specific        VARCHAR(20) COMMENT '特定業務健診対象の上書き ELIGIBLE/INELIGIBLE',
  override_reason          VARCHAR(1000) COMMENT '上書きの理由（上書き時は必須）',
  version                  INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at               DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at               DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag             TINYINT NOT NULL DEFAULT 0,
  active_slot              TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END) STORED
    COMMENT '有効な行だけを一意にするための生成列',
  UNIQUE KEY uk_health_worker_engineer (tenant_id, engineer_id, active_slot),
  UNIQUE KEY uk_health_worker_user (tenant_id, user_id, active_slot),
  INDEX idx_health_worker_workplace (tenant_id, workplace_id),
  CONSTRAINT chk_health_worker_type CHECK (
    (worker_type = 'ENGINEER' AND engineer_id IS NOT NULL)
    OR (worker_type = 'USER' AND user_id IS NOT NULL)),
  CONSTRAINT fk_health_worker_workplace FOREIGN KEY (workplace_id) REFERENCES m_labor_workplace(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='健康管理の対象者';

CREATE TABLE t_health_policy (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '取扱規程ID',
  tenant_id     VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  version_label VARCHAR(100) NOT NULL COMMENT '規程の版',
  decided_on    DATE NOT NULL COMMENT '決めた日',
  notified_on   DATE COMMENT '労働者に知らせた日（無い間は有効にしない）',
  effective_from DATE COMMENT '適用開始日',
  effective_to  DATE COMMENT '適用終了日',
  document_id   BIGINT COMMENT '規程ファイルの文書ID（HEALTH_POLICY）',
  status        VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT '状態',
  version       INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  INDEX idx_health_policy_tenant (tenant_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='健康情報の取扱規程の登録（文は会社が作る）';

CREATE TABLE t_health_retention_setting (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '保存期間設定ID',
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  record_kind     VARCHAR(50) NOT NULL COMMENT 'CHECKUP / DOCTOR_INTERVIEW / STRESS_CHECK / ACCESS_LOG',
  retention_years INT NOT NULL DEFAULT 5 COMMENT '保存期間（年）',
  version         INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag    TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_health_retention_kind (tenant_id, record_kind),
  CONSTRAINT chk_health_retention_years CHECK (retention_years >= 1 AND retention_years <= 50)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='健康記録の保存期間（種類ごと）';

-- 見た記録。値は残さない（誰が・いつ・誰の・どの種類かだけ）。本人は自分の分を見られる。
CREATE TABLE t_health_access_log (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '閲覧記録ID',
  tenant_id     VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  actor_user_id BIGINT COMMENT '見た人の利用者ID',
  actor_name    VARCHAR(200) COMMENT '見た人の表示名（本人への開示用）',
  worker_id     BIGINT COMMENT '対象者ID（集団分析等はNULL）',
  category      VARCHAR(50) NOT NULL COMMENT 'WORKER/CHECKUP/DOCTOR_INTERVIEW/STRESS_CHECK/GROUP_ANALYSIS/POLICY',
  action_kind   VARCHAR(20) NOT NULL COMMENT 'VIEW / DOWNLOAD / EXPORT',
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  INDEX idx_health_access_worker (tenant_id, worker_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='健康情報の閲覧記録（値は残さない）';

-- 保存期間の初期値（5年）。tenantは既存の権限groupから取る。
INSERT INTO t_health_retention_setting (tenant_id, record_kind, retention_years)
SELECT t.tenant_id, k.record_kind, 5
FROM (SELECT DISTINCT tenant_id FROM m_permission_group WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (SELECT 'CHECKUP' AS record_kind UNION ALL SELECT 'DOCTOR_INTERVIEW'
            UNION ALL SELECT 'STRESS_CHECK' UNION ALL SELECT 'ACCESS_LOG') k
WHERE NOT EXISTS (SELECT 1 FROM t_health_retention_setting e
                  WHERE e.tenant_id = t.tenant_id AND e.record_kind = k.record_kind);

-- 指名者だけの権限group（誰にも割り当てない）。標準groupに足して使う。
INSERT INTO m_permission_group (tenant_id, group_key, group_name, description, enabled, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, 'health-officer', '健康診断・面接指導の担当',
       '健康情報（対象者・健診・面接指導）の指名担当。管理者・HRも割当てが無ければ見られない', 1, NOW(), NOW(), 0
FROM m_permission_group g
WHERE g.group_key = 'role-admin'
  AND NOT EXISTS (SELECT 1 FROM m_permission_group e WHERE e.tenant_id = g.tenant_id AND e.group_key = 'health-officer');

INSERT INTO m_permission_group (tenant_id, group_key, group_name, description, enabled, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, 'stress-check-operator', 'ストレスチェック実施の事務',
       'ストレスチェックの計画・受検状況の指名担当。解雇・昇進・異動を決める人は入れない', 1, NOW(), NOW(), 0
FROM m_permission_group g
WHERE g.group_key = 'role-admin'
  AND NOT EXISTS (SELECT 1 FROM m_permission_group e WHERE e.tenant_id = g.tenant_id AND e.group_key = 'stress-check-operator');

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, g.id, a.action_key, 0, NOW(), NOW(), 0
FROM m_permission_group g
JOIN (SELECT 'health-worker.*' AS action_key UNION ALL SELECT 'health-check.*'
      UNION ALL SELECT 'doctor-interview.*') a
WHERE g.group_key = 'health-officer'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = a.action_key);

INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, g.id, 'stress-check.*', 0, NOW(), NOW(), 0
FROM m_permission_group g
WHERE g.group_key = 'stress-check-operator'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'stress-check.*');

-- 新groupにも privacy.* のdenyを入れる（prod起動時検査。V191の決まり）。
INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, created_at, updated_at, deleted_flag)
SELECT g.tenant_id, g.id, 'privacy.*', 1, NOW(), NOW(), 0
FROM m_permission_group g
WHERE g.group_key IN ('health-officer', 'stress-check-operator')
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id AND x.action_key = 'privacy.*');

-- メニュー。割当てのある人にだけ出す（GlobalControllerAdvice がactionで絞る）。
-- 役割は管理者・HR・マネージャー・営業に付ける（指名された人の役割で403にしないため）。
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'health-worker', '健康管理（対象者）', '/health', '/api/health-workers', 280
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'health-worker');
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'health-checkup', '健康診断', '/health/checkups', '/api/health-checks', 281
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'health-checkup');
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'health-doctor-interview', '面接指導', '/health/doctor-interviews', '/api/doctor-interviews', 282
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'health-doctor-interview');
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'health-stress-check', 'ストレスチェック', '/health/stress-checks', '/api/stress-checks', 283
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'health-stress-check');

INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM m_menu m
CROSS JOIN (SELECT '管理者' AS role UNION ALL SELECT 'HR' UNION ALL SELECT 'マネージャー' UNION ALL SELECT '営業') r
WHERE m.menu_key IN ('health-worker', 'health-checkup', 'health-doctor-interview', 'health-stress-check')
  AND NOT EXISTS (SELECT 1 FROM t_role_menu x WHERE x.role = r.role AND x.menu_id = m.id);

-- 健康の文書種別（文書台帳の一覧・検索・CSVには出さない。保存5年）。
INSERT IGNORE INTO m_document_type (code, name, direction, retention_years, retention_start_rule, legal_hold_supported) VALUES
  ('HEALTH_POLICY', '健康情報の取扱規程', 'INTERNAL', 5, 'TRANSACTION_DATE', 1),
  ('HEALTH_CHECKUP_RECORD', '健康診断個人票', 'INCOMING', 5, 'TRANSACTION_DATE', 1),
  ('HEALTH_DOCTOR_REPORT', '面接指導の報告書', 'INCOMING', 5, 'TRANSACTION_DATE', 1),
  ('HEALTH_STRESS_GROUP', 'ストレスチェック集団分析', 'INCOMING', 5, 'TRANSACTION_DATE', 1),
  ('HEALTH_STRESS_RULE', 'ストレスチェック社内ルール', 'INTERNAL', 5, 'TRANSACTION_DATE', 1);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, d.storage_kind, d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'HEALTH_WORKER' AS data_element_id, 'DB_COLUMN' AS storage_kind,
         't_health_worker' AS storage_ref, 'pii-inventory.md#DB-183' AS inventory_ref
  UNION ALL SELECT 'HEALTH_ACCESS_LOG', 'DB_COLUMN', 't_health_access_log', 'pii-inventory.md#DB-184'
  UNION ALL SELECT 'LABOR_WORKPLACE', 'DB_COLUMN', 'm_labor_workplace', 'pii-inventory.md#DB-185'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, CONCAT('DOCUMENT:', dt.code), 'FILE_OBJECT', 't_document_version.storage_key', 'document-file',
       CASE WHEN dt.code IN ('HEALTH_CHECKUP_RECORD', 'HEALTH_DOCTOR_REPORT')
            THEN 'ATTRIBUTABLE' ELSE 'NOT_ATTRIBUTABLE' END,
       'pii-inventory.md#DB-186'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (SELECT code FROM m_document_type
            WHERE code IN ('HEALTH_POLICY', 'HEALTH_CHECKUP_RECORD', 'HEALTH_DOCTOR_REPORT',
                           'HEALTH_STRESS_GROUP', 'HEALTH_STRESS_RULE')) dt
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = CONCAT('DOCUMENT:', dt.code));
