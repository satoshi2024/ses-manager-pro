-- ============================================================
-- V266: 労働条件台帳（#1257 MR-04）
-- 自社で雇う要員（BP以外）と内定を出す候補者の労働条件を、雇入れ・更新・
-- 変更・無期転換・導入前移行のたびに1版ずつ残す。確定した版は変えない・消さない
-- （serviceで拒否）。候補者は最終面談以後だけ登録でき、要員へ結び付けると
-- 同じ行へ engineer_id が入る。手当は子表、会社の決まった値は法人ひな型から入れる。
-- APIは /api/labor-conditions（resource=labor-condition）。role-hr と
-- role-manager だけに seed し、営業・要員には付けない（groupの無い利用者は
-- legacyRoleAllows でも営業を拒む）。マネージャーの応答に賃金等は入れない。
-- 長い自由記述列は TEXT（utf8mb4 の長い VARCHAR を並べると MySQL の
-- 1行上限 65,535 バイトを超え ERROR 1118 で適用できないため。#1283 review 高1）。
-- ============================================================

CREATE TABLE t_labor_condition (
  id                                   BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '労働条件版ID',
  tenant_id                              VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  candidate_id                           BIGINT COMMENT '候補者ID',
  engineer_id                            BIGINT COMMENT '要員ID',
  legal_entity_id                        BIGINT COMMENT '法人ID',
  previous_id                            BIGINT COMMENT '前の版ID',
  revision_reason                        VARCHAR(30) NOT NULL COMMENT '理由 HIRE/RENEWAL/CHANGE/INDEFINITE_CONVERSION/MIGRATION',
  contract_conclusion_date               DATE COMMENT '労働契約を結ぶ日',
  effective_from                         DATE NOT NULL COMMENT '適用開始日',
  effective_to                           DATE COMMENT '適用終了日',
  status                                 VARCHAR(20) NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/CONFIRMED',
  confirmed_at                           DATETIME COMMENT '確定日時',
  confirmed_by                           BIGINT COMMENT '確定者',
  term_type                              VARCHAR(20) COMMENT 'INDEFINITE/FIXED_TERM',
  contract_start_date                    DATE COMMENT '契約開始日',
  contract_end_date                      DATE COMMENT '契約終了日',
  continuous_start_date                  DATE COMMENT '通算開始日',
  probation_flag                         TINYINT COMMENT '試用期間有無',
  probation_detail                       TEXT          COMMENT '試用期間内容',
  renewal_type                           VARCHAR(20) COMMENT 'AUTOMATIC/POSSIBLE/NONE/OTHER',
  renewal_criteria                       TEXT          COMMENT '更新判断基準',
  renewal_limit_type                     VARCHAR(20) COMMENT 'NONE/COUNT/TOTAL_YEARS',
  renewal_limit_value                    DECIMAL(10,2) COMMENT '更新上限値',
  renewal_limit_explanation_date         DATE COMMENT '上限理由説明日',
  conversion_opportunity_detail          TEXT          COMMENT '無期転換申込み機会',
  conversion_condition_change_flag       TINYINT COMMENT '転換後条件変更有無',
  conversion_condition_detail            TEXT          COMMENT '転換後条件',
  special_exception_type                 VARCHAR(30) COMMENT 'NONE/HIGHLY_SKILLED/POST_RETIREMENT',
  special_exception_detail               TEXT          COMMENT '特例期間・認定',
  special_exception_end_date             DATE COMMENT '特例終了日',
  workplace_initial                      TEXT          COMMENT '就業場所（雇入れ直後）',
  workplace_scope                        TEXT          COMMENT '就業場所変更範囲',
  job_initial                            TEXT          COMMENT '業務（雇入れ直後）',
  job_scope                              TEXT          COMMENT '業務変更範囲',
  work_start_time                        VARCHAR(20) COMMENT '始業時刻',
  work_end_time                          VARCHAR(20) COMMENT '終業時刻',
  break_minutes                          INT COMMENT '休憩分',
  break_detail                           TEXT          COMMENT '休憩内容',
  work_style                             VARCHAR(20) COMMENT 'FIXED/VARIABLE/FLEX/DEEMED/DISCRETIONARY/SHIFT',
  weekly_scheduled_hours                 DECIMAL(6,2) COMMENT '週所定労働時間',
  short_time_flag                        TINYINT COMMENT '短時間労働者か',
  dispatch_worker_flag                   TINYINT COMMENT '派遣労働者か',
  overtime_flag                          TINYINT COMMENT '所定外労働有無',
  overtime_detail                        TEXT          COMMENT '所定外労働内容',
  holidays_detail                        TEXT          COMMENT '休日',
  leave_detail                           TEXT          COMMENT '休暇',
  wage_type                              VARCHAR(20) COMMENT 'MONTHLY/DAILY/HOURLY/ANNUAL/PIECE',
  wage_amount                            DECIMAL(14,2) COMMENT '基本賃金額',
  overtime_premium_rate                  DECIMAL(6,2) COMMENT '時間外割増率%',
  holiday_premium_rate                   DECIMAL(6,2) COMMENT '休日割増率%',
  late_night_premium_rate                DECIMAL(6,2) COMMENT '深夜割増率%',
  wage_closing_day                       VARCHAR(50) COMMENT '賃金締切日',
  wage_payment_day                       VARCHAR(50) COMMENT '賃金支払日',
  wage_payment_method                    VARCHAR(500) COMMENT '賃金支払方法',
  deduction_flag                         TINYINT COMMENT '控除有無',
  deduction_detail                       TEXT          COMMENT '控除内容',
  salary_raise_flag                      TINYINT COMMENT '昇給有無',
  salary_raise_detail                    TEXT          COMMENT '昇給内容',
  bonus_flag                             TINYINT COMMENT '賞与有無',
  bonus_detail                           TEXT          COMMENT '賞与内容',
  retirement_allowance_flag              TINYINT COMMENT '退職手当有無',
  retirement_allowance_detail            TEXT          COMMENT '退職手当内容',
  retirement_age                         INT COMMENT '定年年齢',
  retirement_detail                      TEXT          COMMENT '定年・退職規定',
  continued_employment_detail            TEXT          COMMENT '継続雇用',
  resignation_notice_days                INT COMMENT '自己都合届出日数',
  dismissal_grounds_detail               TEXT          COMMENT '解雇事由',
  social_insurance_detail                TEXT          COMMENT '社会保険',
  employment_insurance_detail            TEXT          COMMENT '雇用保険等',
  consultation_contact_detail            TEXT          COMMENT '相談窓口',
  explanation_request_contact_detail     TEXT          COMMENT '説明を求める先',
  work_rules_location                    TEXT          COMMENT '就業規則閲覧場所',
  migration_paper_delivered_date         DATE COMMENT '移行時紙交付日',
  migration_delivery_method              VARCHAR(100) COMMENT '移行時交付方法',
  remarks                                TEXT          COMMENT '自由記述',
  version                              INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at                           DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                           DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag                         TINYINT NOT NULL DEFAULT 0,
  INDEX idx_labor_condition_engineer (tenant_id, engineer_id, effective_from),
  INDEX idx_labor_condition_candidate (tenant_id, candidate_id, effective_from),
  CONSTRAINT chk_labor_condition_target CHECK (candidate_id IS NOT NULL OR engineer_id IS NOT NULL),
  CONSTRAINT chk_labor_condition_reason CHECK (revision_reason IN
    ('HIRE','RENEWAL','CHANGE','INDEFINITE_CONVERSION','MIGRATION')),
  CONSTRAINT chk_labor_condition_status CHECK (status IN ('DRAFT','CONFIRMED')),
  CONSTRAINT chk_labor_condition_term CHECK (term_type IS NULL OR term_type IN ('INDEFINITE','FIXED_TERM')),
  CONSTRAINT chk_labor_condition_period CHECK (effective_to IS NULL OR effective_from <= effective_to)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='労働条件台帳（版ごと）';

CREATE TABLE t_labor_condition_allowance (
  id                 BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '手当ID',
  tenant_id          VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  labor_condition_id BIGINT NOT NULL COMMENT '労働条件版ID',
  name               VARCHAR(200) NOT NULL COMMENT '手当名',
  amount             DECIMAL(14,2) COMMENT '額',
  calculation_method TEXT          COMMENT '計算方法',
  fixed_overtime_hours DECIMAL(6,2) COMMENT '固定残業代の時間',
  sort_order         INT COMMENT '表示順',
  version            INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at         DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at         DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag       TINYINT NOT NULL DEFAULT 0,
  INDEX idx_labor_allowance_condition (tenant_id, labor_condition_id, sort_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='労働条件の手当';

CREATE TABLE m_labor_condition_template (
  id                             BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT 'ひな型ID',
  tenant_id                      VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  legal_entity_id                BIGINT COMMENT '法人ID',
  name                           VARCHAR(200) NOT NULL COMMENT 'ひな型名',
  wage_closing_day               VARCHAR(50) COMMENT '賃金締切日',
  wage_payment_day               VARCHAR(50) COMMENT '賃金支払日',
  wage_payment_method            VARCHAR(500) COMMENT '賃金支払方法',
  holidays_detail                TEXT          COMMENT '休日',
  leave_detail                   TEXT          COMMENT '休暇',
  retirement_detail              TEXT          COMMENT '退職規定',
  continued_employment_detail    TEXT          COMMENT '継続雇用',
  dismissal_grounds_detail       TEXT          COMMENT '解雇事由',
  consultation_contact_detail    TEXT          COMMENT '相談窓口',
  explanation_request_contact_detail TEXT          COMMENT '説明を求める先',
  work_rules_location            TEXT          COMMENT '就業規則閲覧場所',
  social_insurance_detail        TEXT          COMMENT '社会保険',
  employment_insurance_detail    TEXT          COMMENT '雇用保険等',
  active_flag                    TINYINT NOT NULL DEFAULT 1 COMMENT '有効か',
  version                        INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at                     DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                     DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag                   TINYINT NOT NULL DEFAULT 0,
  INDEX idx_labor_template_tenant (tenant_id, legal_entity_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='法人ごとの労働条件ひな型';

-- fail-closed action permission: HRとマネージャーへ labor-condition.* を明示付与
-- （管理者は role-admin の * で到達。営業・要員のgroupには付けない）。
INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, 'labor-condition.*', 0, 0
FROM m_permission_group g
WHERE g.group_key IN ('role-hr', 'role-manager')
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id
                    AND x.action_key = 'labor-condition.*');

-- 個人情報の台帳（#1210と同じ漏れを作らない）。
INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, 'DB_COLUMN', d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'LABOR_CONDITION' AS data_element_id, 't_labor_condition' AS storage_ref,
         'pii-inventory.md#DB-169' AS inventory_ref
  UNION ALL SELECT 'LABOR_CONDITION_ALLOWANCE', 't_labor_condition_allowance', 'pii-inventory.md#DB-170'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);
