-- ============================================================
-- V268: 有期契約の更新・雇止め予告・無期転換の期限（#1259 MR-06）
-- 更新判断と無期転換申込みの記録、「雇用契約の期限」画面（人事の区分。
-- 管理者・HR・マネージャー。営業には出さない）。
-- ============================================================

CREATE TABLE t_labor_contract_decision (
  id                          BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '判断ID',
  tenant_id                   VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  labor_condition_id          BIGINT NOT NULL COMMENT '対象の版ID',
  engineer_id                 BIGINT COMMENT '要員ID',
  decision                    VARCHAR(20) NOT NULL COMMENT 'RENEW/NOT_RENEW/UNDER_REVIEW',
  worker_wish                 VARCHAR(1000) COMMENT '本人の希望',
  notified_date               DATE COMMENT '伝えた日',
  notified_method             VARCHAR(200) COMMENT '伝えた方法',
  reason                      VARCHAR(2000) COMMENT '理由',
  assignee_user_id            BIGINT COMMENT '担当者',
  non_renewal_notice_date     DATE COMMENT '雇止めの予告日',
  certificate_requested_date  DATE COMMENT '理由の証明書を求められた日',
  certificate_delivered_date  DATE COMMENT '理由の証明書を渡した日',
  cooling_judgment            VARCHAR(20) COMMENT 'クーリング判断 RESET/CONTINUOUS',
  cooling_judgment_detail     VARCHAR(1000) COMMENT 'クーリング判断の内容',
  cooling_judged_by           BIGINT COMMENT '判断した人',
  cooling_judged_date         DATE COMMENT '判断した日',
  version                     INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at                  DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                  DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag                TINYINT NOT NULL DEFAULT 0,
  INDEX idx_labor_decision_condition (tenant_id, labor_condition_id),
  INDEX idx_labor_decision_engineer (tenant_id, engineer_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='有期契約の更新判断・雇止め予告の記録';

CREATE TABLE t_labor_conversion_application (
  id                        BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '申込みID',
  tenant_id                 VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  labor_condition_id        BIGINT NOT NULL COMMENT '対象の版ID',
  engineer_id               BIGINT COMMENT '要員ID',
  applied_date              DATE COMMENT '申込日',
  received_date             DATE COMMENT '受け付けた日',
  indefinite_start_date     DATE COMMENT '無期の始まる日',
  draft_labor_condition_id  BIGINT COMMENT '作った無期転換の下書き版ID',
  status                    VARCHAR(20) NOT NULL DEFAULT 'RECEIVED' COMMENT '状態',
  remarks                   VARCHAR(1000) COMMENT '備考',
  version                   INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at                DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at                DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag              TINYINT NOT NULL DEFAULT 0,
  INDEX idx_labor_conversion_engineer (tenant_id, engineer_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='無期転換の申込み記録';

INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order)
SELECT 'labor-contract-deadlines', '雇用契約の期限',
       '/labor-contract-deadlines', '/api/labor-conditions', 268
WHERE NOT EXISTS (SELECT 1 FROM m_menu WHERE menu_key = 'labor-contract-deadlines');

INSERT INTO t_role_menu (role, menu_id)
SELECT r.role, m.id
FROM m_menu m
CROSS JOIN (SELECT '管理者' AS role UNION ALL SELECT 'HR' UNION ALL SELECT 'マネージャー') r
WHERE m.menu_key = 'labor-contract-deadlines'
  AND NOT EXISTS (SELECT 1 FROM t_role_menu x WHERE x.role = r.role AND x.menu_id = m.id);

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, 'DB_COLUMN', d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'LABOR_CONTRACT_DECISION' AS data_element_id, 't_labor_contract_decision' AS storage_ref,
         'pii-inventory.md#DB-172' AS inventory_ref
  UNION ALL SELECT 'LABOR_CONVERSION_APPLICATION', 't_labor_conversion_application',
         'pii-inventory.md#DB-173'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);
