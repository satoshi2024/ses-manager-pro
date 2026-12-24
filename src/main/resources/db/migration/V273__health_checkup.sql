-- ============================================================
-- V273: 健康診断（#1261 MR-08）。数値は持たない（した/省いた・所見の有無だけ）。
-- 項目は受診日で切り替える（2027-04-01: 喀痰検査が無くなり血清クレアチニンが加わる）。
-- ============================================================

CREATE TABLE m_health_checkup_item (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '健診項目ID',
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  item_code       VARCHAR(50) NOT NULL COMMENT '項目コード',
  item_name       VARCHAR(200) NOT NULL COMMENT '項目名',
  omittable_flag  TINYINT NOT NULL DEFAULT 0 COMMENT '医師の判断で省略できるか',
  omit_min_age    INT COMMENT '省略できる年齢の下限（この年齢未満は省略可の条件の一部）',
  omit_max_age    INT COMMENT '省略できる年齢の上限（この年齢以下は省略可の条件の一部）',
  omit_always_ages VARCHAR(100) COMMENT '省略できない年齢（例 35,40。血液検査等）',
  valid_from      DATE COMMENT '適用開始日',
  valid_to        DATE COMMENT '適用終了日',
  sort_order      INT NOT NULL DEFAULT 0 COMMENT '表示順',
  version         INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag    TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_health_checkup_item (tenant_id, item_code, valid_from),
  INDEX idx_health_checkup_item_valid (tenant_id, valid_from, valid_to)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='健康診断の項目（受診日で選ぶ）';

-- 定期健診の法定項目。省略の年齢条件は安衛則44条の目安（血液・心電図等は35歳と40歳以上で省略不可）。
-- tenantは既存の権限groupから取る。
INSERT INTO m_health_checkup_item
  (tenant_id, item_code, item_name, omittable_flag, omit_min_age, omit_max_age, omit_always_ages, valid_from, valid_to, sort_order)
SELECT t.tenant_id, i.item_code, i.item_name, i.omittable_flag, i.omit_min_age, i.omit_max_age,
       i.omit_always_ages, i.valid_from, i.valid_to, i.sort_order
FROM (SELECT DISTINCT tenant_id FROM m_permission_group WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'HISTORY' AS item_code, '既往歴及び業務歴の調査' AS item_name, 0 AS omittable_flag,
         NULL AS omit_min_age, NULL AS omit_max_age, NULL AS omit_always_ages,
         NULL AS valid_from, NULL AS valid_to, 10 AS sort_order
  UNION ALL SELECT 'SYMPTOMS', '自覚症状及び他覚症状の有無の検査', 0, NULL, NULL, NULL, NULL, NULL, 20
  UNION ALL SELECT 'BODY', '身長、体重、腹囲、視力及び聴力の検査', 1, NULL, NULL, NULL, NULL, NULL, 30
  UNION ALL SELECT 'CHEST_XRAY', '胸部エックス線検査', 1, NULL, 39, '35', NULL, NULL, 40
  UNION ALL SELECT 'SPUTUM', '喀痰検査', 1, NULL, NULL, NULL, NULL, '2027-03-31', 50
  UNION ALL SELECT 'BLOOD_PRESSURE', '血圧の測定', 0, NULL, NULL, NULL, NULL, NULL, 60
  UNION ALL SELECT 'ANEMIA', '貧血検査（血色素量及び赤血球数）', 1, NULL, 39, '35', NULL, NULL, 70
  UNION ALL SELECT 'LIVER', '肝機能検査（AST・ALT・γ-GT）', 1, NULL, 39, '35', NULL, NULL, 80
  UNION ALL SELECT 'LIPID', '血中脂質検査', 1, NULL, 39, '35', NULL, NULL, 90
  UNION ALL SELECT 'GLUCOSE', '血糖検査', 1, NULL, 39, '35', NULL, NULL, 100
  UNION ALL SELECT 'CREATININE', '血清クレアチニン検査', 1, NULL, 39, '35', '2027-04-01', NULL, 105
  UNION ALL SELECT 'URINE', '尿検査（尿中の糖及び蛋白の有無）', 0, NULL, NULL, NULL, NULL, NULL, 110
  UNION ALL SELECT 'ECG', '心電図検査', 1, NULL, 39, '35', NULL, NULL, 120
) i
WHERE NOT EXISTS (SELECT 1 FROM m_health_checkup_item e
                  WHERE e.tenant_id = t.tenant_id AND e.item_code = i.item_code
                    AND ((e.valid_from IS NULL AND i.valid_from IS NULL) OR e.valid_from = i.valid_from));

CREATE TABLE t_health_checkup (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '健康診断ID',
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  worker_id             BIGINT NOT NULL COMMENT '対象者ID',
  workplace_id          BIGINT COMMENT '事業場ID（作成時の写し）',
  checkup_type          VARCHAR(30) NOT NULL COMMENT 'HIRE/PERIODIC/SPECIFIC/OVERSEAS_BEFORE/OVERSEAS_AFTER',
  fiscal_year           INT COMMENT '年度',
  due_date              DATE COMMENT '期限（前回が分からない場合はNULL）',
  due_unknown_flag      TINYINT NOT NULL DEFAULT 0 COMMENT '前回が分からない（1）',
  status                VARCHAR(30) NOT NULL DEFAULT 'UNBOOKED' COMMENT 'UNBOOKED/BOOKED/TAKEN/RESULT_RECEIVED/COMPLETED/EXCLUDED',
  excluded_reason       VARCHAR(1000) COMMENT '対象外の理由（必須）',
  appointment_date      DATE COMMENT '予約日',
  taken_date            DATE COMMENT '受診日',
  institution_name      VARCHAR(300) COMMENT '健診機関',
  result_received_date  DATE COMMENT '結果を受け取った日',
  notified_date         DATE COMMENT '本人に結果を知らせた日（無いと完了にできない）',
  finding_flag          TINYINT COMMENT '所見の有無（1=あり 0=なし NULL=未回収）',
  doctor_instruction_flag TINYINT COMMENT '医師の指示の有無',
  opinion_due_date      DATE COMMENT '医師の意見を聴く期限（受診日から3か月）',
  opinion_date          DATE COMMENT '意見を聴いた日',
  doctor_name           VARCHAR(200) COMMENT '医師の名前',
  work_category         VARCHAR(30) COMMENT '就業の区分 NORMAL/RESTRICTED/LEAVE',
  doctor_opinion        TEXT COMMENT '医師の意見（就業に必要な範囲）',
  measure_text          TEXT COMMENT 'とった措置',
  measure_date          DATE COMMENT '措置の日',
  restriction_note      VARCHAR(500) COMMENT '配置に必要な最小限の制限（マネージャーへ伝える分。理由・結果は含めない）',
  document_id           BIGINT COMMENT '個人票の文書ID',
  submitted_document_id BIGINT COMMENT '本人が提出したファイルの文書ID（担当確認前）',
  submitted_status      VARCHAR(20) COMMENT '提出の確認状態 PENDING/CONFIRMED/REJECTED',
  substitute_date       DATE COMMENT '3か月以内の健診結果を提出した日（雇入れ時）',
  version               INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  active_slot           TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END) STORED,
  UNIQUE KEY uk_health_checkup_plan (tenant_id, worker_id, checkup_type, fiscal_year, active_slot),
  INDEX idx_health_checkup_list (tenant_id, workplace_id, fiscal_year, status),
  INDEX idx_health_checkup_due (tenant_id, due_date, status),
  CONSTRAINT fk_health_checkup_worker FOREIGN KEY (worker_id) REFERENCES t_health_worker(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='健康診断（数値は持たない）';

CREATE TABLE t_health_checkup_item (
  id            BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '健診項目結果ID',
  tenant_id     VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  checkup_id    BIGINT NOT NULL COMMENT '健康診断ID',
  item_code     VARCHAR(50) NOT NULL COMMENT '項目コード',
  result_status VARCHAR(30) NOT NULL COMMENT 'DONE/OMITTED_BY_DOCTOR/SUBSTITUTED',
  omit_reason   VARCHAR(1000) COMMENT '省いた理由（医師の判断の場合は必須）',
  finding_flag  TINYINT COMMENT '所見の有無（1/0）',
  version       INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at    DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag  TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_health_checkup_item_result (tenant_id, checkup_id, item_code),
  CONSTRAINT fk_health_checkup_item FOREIGN KEY (checkup_id) REFERENCES t_health_checkup(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='健康診断の項目ごとの実施・所見（数値なし）';

CREATE TABLE t_health_checkup_report (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '報告記録ID',
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  workplace_id    BIGINT NOT NULL COMMENT '事業場ID',
  fiscal_year     INT NOT NULL COMMENT '年度',
  submitted_date  DATE COMMENT '労働基準監督署へ提出した日（提出は会社が行う）',
  version         INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag    TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_health_checkup_report (tenant_id, workplace_id, fiscal_year),
  CONSTRAINT fk_health_checkup_report_wp FOREIGN KEY (workplace_id) REFERENCES m_labor_workplace(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='定期健診結果報告の提出記録（集計は都度算出）';

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, 'DB_COLUMN', d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'HEALTH_CHECKUP' AS data_element_id, 't_health_checkup' AS storage_ref, 'pii-inventory.md#DB-187' AS inventory_ref
  UNION ALL SELECT 'HEALTH_CHECKUP_ITEM', 't_health_checkup_item', 'pii-inventory.md#DB-188'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);

-- JOIN テンプレートへ雇入時健診の手配タスクを入れる（#1261）。結果・所見は書かず、
-- 健康管理画面で担当者が扱う。BP要員は対象外（target_employment_types）。
INSERT INTO m_lifecycle_template_task
    (template_id, task_code, task_name, description, relative_due_days, assignee_rule,
     assignee_rule_value, is_mandatory, is_blocking, evidence_type, is_engineer_visible,
     target_employment_types, sort_order)
SELECT t.id, 'JOIN_HEALTH_CHECKUP', '雇入時健康診断の手配',
       '健康情報の担当者が健康管理画面で対象者登録と雇入時健診の計画を行う。結果はこのタスクに書かない。3か月以内の結果による代替も担当者が確認する。',
       0, 'ROLE', 'HR', 1, 0, 'NONE', 1, '正社員,契約社員', 900
FROM m_lifecycle_template t
WHERE t.template_type = 'JOIN' AND t.deleted_flag = 0
  AND NOT EXISTS (SELECT 1 FROM m_lifecycle_template_task x
                  WHERE x.template_id = t.id AND x.task_code = 'JOIN_HEALTH_CHECKUP' AND x.deleted_flag = 0);
