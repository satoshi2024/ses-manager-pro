-- ============================================================
-- V275: ストレスチェックの実施管理（#1263 MR-10）。外部委託の計画と状況だけ。
-- 回答・点数・高ストレスかどうか・面接指導が必要とされたかどうかの列は作らない。
-- ============================================================

CREATE TABLE t_stress_check_round (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT 'ストレスチェックの回ID',
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  workplace_id          BIGINT NOT NULL COMMENT '事業場ID',
  fiscal_year           INT NOT NULL COMMENT '年度',
  policy_notified_date  DATE COMMENT '方針を知らせた日',
  opinion_heard_date    DATE COMMENT '従業員の意見を聴いた日',
  opinion_method        VARCHAR(200) COMMENT '意見を聴いた方法（50人以上は衛生委員会）',
  rule_notified_date    DATE COMMENT '社内ルールを知らせた日',
  rule_document_id      BIGINT COMMENT '社内ルールの文書ID',
  vendor_name           VARCHAR(300) COMMENT '委託先',
  implementer_name      VARCHAR(200) COMMENT '実施者の名前',
  implementer_qualification VARCHAR(100) COMMENT '実施者の資格（医師/保健師/研修を受けた看護師等）',
  operator_user_id      BIGINT COMMENT '実施の事務をする人の利用者ID',
  period_from           DATE COMMENT '実施期間の開始',
  period_to             DATE COMMENT '実施期間の終了',
  result_custodian      VARCHAR(300) COMMENT '結果を保存する人（委託先）',
  group_analysis_flag   TINYINT NOT NULL DEFAULT 0 COMMENT '集団分析をするか',
  status                VARCHAR(20) NOT NULL DEFAULT 'PLANNING' COMMENT 'PLANNING/IN_PROGRESS/FINISHED',
  report_submitted_date DATE COMMENT '報告を提出した日（50人以上。提出は会社が行う）',
  finished_date         DATE COMMENT '終わった日（次回の期限の起算）',
  version               INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  active_slot           TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END) STORED,
  UNIQUE KEY uk_stress_round (tenant_id, workplace_id, fiscal_year, active_slot),
  CONSTRAINT fk_stress_round_wp FOREIGN KEY (workplace_id) REFERENCES m_labor_workplace(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ストレスチェックの回（委託の計画と状況）';

CREATE TABLE t_stress_check_target (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '対象者状況ID',
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  round_id        BIGINT NOT NULL COMMENT '回ID',
  worker_id       BIGINT NOT NULL COMMENT '対象者ID',
  target_reason   VARCHAR(500) COMMENT '対象の理由',
  invited_date    DATE COMMENT '案内した日',
  taken_flag      TINYINT COMMENT '受けたか（1/0/NULL=未確認。結果は持たない）',
  taken_date      DATE COMMENT '受けた日',
  reminder_count  INT NOT NULL DEFAULT 0 COMMENT '受けていない人への案内の回数（上限は設定）',
  version         INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag    TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_stress_target (tenant_id, round_id, worker_id),
  CONSTRAINT fk_stress_target_round FOREIGN KEY (round_id) REFERENCES t_stress_check_round(id)
    ON UPDATE CASCADE ON DELETE RESTRICT,
  CONSTRAINT fk_stress_target_worker FOREIGN KEY (worker_id) REFERENCES t_health_worker(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='ストレスチェックの受検状況（受けたかどうかだけ）';

CREATE TABLE t_stress_check_group_analysis (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '集団分析ID',
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  round_id        BIGINT NOT NULL COMMENT '回ID',
  group_name      VARCHAR(300) NOT NULL COMMENT '集団の名前',
  taken_count     INT NOT NULL COMMENT '受けた人数（10人未満は登録できない）',
  document_id     BIGINT COMMENT '集団分析結果の文書ID',
  improvement_note TEXT COMMENT '改善の記録',
  version         INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag    TINYINT NOT NULL DEFAULT 0,
  INDEX idx_stress_group_round (tenant_id, round_id),
  CONSTRAINT chk_stress_group_min CHECK (taken_count >= 10),
  CONSTRAINT fk_stress_group_round FOREIGN KEY (round_id) REFERENCES t_stress_check_round(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='集団分析（10人以上の集団だけ）';

-- 集団分析ファイルを見られる人（health-officer と、担当者が選んだ人だけ・期限付き）。
CREATE TABLE t_stress_check_group_viewer (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '閲覧許可ID',
  tenant_id       VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  analysis_id     BIGINT NOT NULL COMMENT '集団分析ID',
  user_id         BIGINT NOT NULL COMMENT '見られる人の利用者ID',
  expires_on      DATE NOT NULL COMMENT '期限',
  version         INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at      DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at      DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag    TINYINT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_stress_group_viewer (tenant_id, analysis_id, user_id),
  CONSTRAINT fk_stress_viewer_analysis FOREIGN KEY (analysis_id) REFERENCES t_stress_check_group_analysis(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='集団分析の閲覧許可（期限付き）';

INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('health.stress-check.small-workplace-mandatory-from', '2028-04-01',
   'ストレスチェック: 常時50人未満の事業場が義務になる日（法令変更に合わせて変える）'),
  ('health.stress-check.reminder-limit', '2', 'ストレスチェック: 受けていない人への案内の上限回数');

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, d.data_element_id, 'DB_COLUMN', d.storage_ref, NULL, 'UNKNOWN', d.inventory_ref
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
CROSS JOIN (
  SELECT 'STRESS_CHECK_ROUND' AS data_element_id, 't_stress_check_round' AS storage_ref, 'pii-inventory.md#DB-190' AS inventory_ref
  UNION ALL SELECT 'STRESS_CHECK_TARGET', 't_stress_check_target', 'pii-inventory.md#DB-191'
  UNION ALL SELECT 'STRESS_CHECK_GROUP', 't_stress_check_group_analysis', 'pii-inventory.md#DB-192'
) d
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = d.data_element_id);
