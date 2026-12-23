-- ============================================================
-- V242: 就業事業所の組織単位・抵触日通知・派遣元事業所（#1020 HK-01）
--
-- 1. m_workplace は事業所1件を1行とし、組織単位は子の m_workplace_unit に分ける。
--    既存の m_workplace.organization_unit の値は子の表へ写す。列は消さない
--    （過去の snapshot と既存データのため）。
-- 2. 派遣先からの抵触日の通知（派遣法26条4項）は追記専用の
--    t_workplace_limitation_notice に残す。更新・削除のAPIは作らず、triggerでも拒否する。
-- 3. 派遣元の事業所は m_dispatch_office に持つ（許可番号・事業年度の末月を含む）。
-- 4. profile に workplace_unit_id / dispatch_office_id、snapshot に印字値の固定列を足す。
-- 5. 「派遣管理」メニュー（管理者とHRだけ）と dispatch-management.* の権限seed。
--    sort_order は既存最大（265）の次。
-- 6. 事業所・組織単位の一意制約は有効な行だけに効かせる（active_slot。論理削除した行はNULLで
--    重複とみなさない）。削除した名前を登録し直せるようにするため。
-- ============================================================

CREATE TABLE m_workplace_unit (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '組織単位ID',
  tenant_id     VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  workplace_id  BIGINT NOT NULL COMMENT '就業事業所ID（m_workplace.id）',
  name          VARCHAR(200) NOT NULL COMMENT '組織単位名',
  head_title    VARCHAR(100) COMMENT '組織の長の職名',
  phone         VARCHAR(50) COMMENT '組織単位の電話',
  valid_from    DATE NOT NULL DEFAULT '1970-01-01' COMMENT '有効開始日',
  valid_to      DATE COMMENT '有効終了日（NULL=無期限）',
  status        VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT '状態（ACTIVE/INACTIVE）',
  version       INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  active_slot   TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END) STORED
    COMMENT '有効な行だけを一意にするための生成列',
  UNIQUE KEY uk_workplace_unit_period (workplace_id, name, valid_from, active_slot),
  INDEX idx_workplace_unit_workplace (workplace_id),
  CONSTRAINT chk_workplace_unit_period CHECK (valid_to IS NULL OR valid_from <= valid_to),
  CONSTRAINT fk_workplace_unit_workplace FOREIGN KEY (workplace_id) REFERENCES m_workplace(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='就業事業所の組織単位';

-- m_workplace（V84）の一意制約も有効な行だけに効かせる。
ALTER TABLE m_workplace
  ADD COLUMN active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END) STORED
    COMMENT '有効な行だけを一意にするための生成列',
  DROP INDEX uk_workplace_period,
  ADD UNIQUE KEY uk_workplace_period (customer_id, name, valid_from, active_slot);

-- 既存の organization_unit を子の表へ写す。長の職名・電話は値が無いのでNULLのままにする。
INSERT INTO m_workplace_unit
  (tenant_id, workplace_id, name, head_title, phone, valid_from, valid_to, status, version, deleted_flag)
SELECT tenant_id, id, TRIM(organization_unit), NULL, NULL, valid_from, valid_to, status, 0, deleted_flag
FROM m_workplace
WHERE organization_unit IS NOT NULL AND TRIM(organization_unit) <> '';

CREATE TABLE t_workplace_limitation_notice (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '抵触日通知ID',
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  workplace_id          BIGINT NOT NULL COMMENT '就業事業所ID（m_workplace.id）',
  notice_received_date  DATE NOT NULL COMMENT '通知を受けた日',
  period_start_date     DATE COMMENT '起算日',
  limitation_date       DATE NOT NULL COMMENT '事業所単位の抵触日',
  extension_flag        TINYINT NOT NULL DEFAULT 0 COMMENT '延長に係る通知か（1=延長）',
  notice_method         VARCHAR(50) COMMENT '通知の方法',
  note                  TEXT COMMENT '備考',
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  INDEX idx_workplace_limitation_notice_workplace (workplace_id),
  CONSTRAINT fk_limitation_notice_workplace FOREIGN KEY (workplace_id) REFERENCES m_workplace(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='派遣先からの抵触日の通知（派遣法26条4項、追記専用）';

CREATE TRIGGER trg_workplace_limitation_notice_no_update BEFORE UPDATE ON t_workplace_limitation_notice
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_workplace_limitation_notice is append-only';

CREATE TRIGGER trg_workplace_limitation_notice_no_delete BEFORE DELETE ON t_workplace_limitation_notice
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 't_workplace_limitation_notice is append-only';

CREATE TABLE m_dispatch_office (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '派遣元事業所ID',
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  legal_entity_id       BIGINT COMMENT '法人ID（発行法人プロフィールの法人）',
  name                  VARCHAR(200) NOT NULL COMMENT '事業所名',
  address               VARCHAR(500) COMMENT '所在地',
  phone                 VARCHAR(50) COMMENT '電話',
  license_number        VARCHAR(100) COMMENT '派遣事業の許可番号',
  license_valid_to      DATE COMMENT '許可の有効期間の末日',
  fiscal_year_end_month INT COMMENT '事業年度の末月（1〜12）',
  default_flag          TINYINT NOT NULL DEFAULT 0 COMMENT '既定の事業所か（1=既定）',
  status                VARCHAR(20) NOT NULL DEFAULT 'ACTIVE' COMMENT '状態（ACTIVE/INACTIVE）',
  version               INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  INDEX idx_dispatch_office_legal_entity (legal_entity_id),
  CONSTRAINT chk_dispatch_office_fiscal_month
    CHECK (fiscal_year_end_month IS NULL OR (fiscal_year_end_month >= 1 AND fiscal_year_end_month <= 12))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='派遣元事業所マスタ';

ALTER TABLE t_contract_compliance_profile
  ADD COLUMN workplace_unit_id BIGINT COMMENT '組織単位ID（m_workplace_unit.id）',
  ADD COLUMN dispatch_office_id BIGINT COMMENT '派遣元事業所ID（m_dispatch_office.id）',
  ADD INDEX idx_profile_workplace_unit (workplace_unit_id),
  ADD INDEX idx_profile_dispatch_office (dispatch_office_id),
  ADD CONSTRAINT fk_profile_workplace_unit FOREIGN KEY (workplace_unit_id)
    REFERENCES m_workplace_unit(id) ON UPDATE CASCADE ON DELETE SET NULL,
  ADD CONSTRAINT fk_profile_dispatch_office FOREIGN KEY (dispatch_office_id)
    REFERENCES m_dispatch_office(id) ON UPDATE CASCADE ON DELETE SET NULL;

-- 既存のprofileへ、写した組織単位（事業所ごとに1件）を設定する。設定しないと旧列の組織単位名が
-- 印字され続け、画面で組織単位の名前を直しても帳票に出ない。更新日時は変えない。
UPDATE t_contract_compliance_profile p
JOIN m_workplace_unit u ON u.workplace_id = p.workplace_id AND u.deleted_flag = 0
SET p.workplace_unit_id = u.id,
    p.updated_at = p.updated_at;

ALTER TABLE t_contract_compliance_snapshot
  ADD COLUMN customer_name VARCHAR(200) COMMENT '派遣先の会社名typed snapshot',
  ADD COLUMN dispatch_office_name VARCHAR(200) COMMENT '派遣元事業所名typed snapshot',
  ADD COLUMN dispatch_office_address VARCHAR(500) COMMENT '派遣元事業所所在地typed snapshot',
  ADD COLUMN dispatch_office_phone VARCHAR(50) COMMENT '派遣元事業所電話typed snapshot',
  ADD COLUMN dispatch_license_number VARCHAR(100) COMMENT '派遣事業の許可番号typed snapshot',
  ADD COLUMN organization_unit_phone VARCHAR(50) COMMENT '組織単位の電話typed snapshot';

-- 「派遣管理」メニュー。賃金・待遇・苦情を扱うため管理者とHRだけに付ける。
INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'dispatch-management', '派遣管理', '/dispatch-management', '/api/dispatch-management', 266
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'dispatch-management');

INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM m_menu m
CROSS JOIN (SELECT '管理者' AS role UNION ALL SELECT 'HR') r
WHERE m.menu_key = 'dispatch-management'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu x WHERE x.role = r.role AND x.menu_id = m.id);

-- fail-closed action permission: HRへ dispatch-management.* を明示付与（管理者は role-admin の * で到達）。
INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, deny_flag, deleted_flag)
SELECT g.tenant_id, g.id, 'dispatch-management.*', 0, 0
FROM m_permission_group g
WHERE g.group_key = 'role-hr'
  AND NOT EXISTS (SELECT 1 FROM t_permission_group_action x
                  WHERE x.tenant_id = g.tenant_id AND x.group_id = g.id
                    AND x.action_key = 'dispatch-management.*');
