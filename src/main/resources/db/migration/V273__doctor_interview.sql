-- ============================================================
-- V273: 長時間労働の面接指導（#1262 MR-09）。ストレスチェックの申出も同じ表。
-- 面接で話した中身・病名・症状の列は作らない。意見は就業に必要なことだけ。
-- t_overtime_followup.health_action_status は使わない（警告画面の閲覧者に
-- 面接指導の有無が分かってしまうため）。列は残し、commentで明示する。
-- ============================================================

ALTER TABLE t_overtime_followup
  MODIFY COLUMN health_action_status VARCHAR(30)
    COMMENT '使わない（#1262。面接指導はt_doctor_interviewで管理し、警告画面へ出さない）';

CREATE TABLE t_doctor_interview (
  id                    BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '面接指導ID',
  tenant_id             VARCHAR(100) NOT NULL DEFAULT 'default' COMMENT 'テナント境界',
  worker_id             BIGINT NOT NULL COMMENT '対象者ID',
  trigger_type          VARCHAR(30) NOT NULL COMMENT 'LONG_HOURS / STRESS_CHECK',
  target_month          DATE COMMENT '対象月（月初。長時間労働）',
  stress_round_id       BIGINT COMMENT 'ストレスチェックの回ID（申出の場合）',
  excess_minutes        INT COMMENT '80時間を超えた分（分）',
  provisional_flag      TINYINT NOT NULL DEFAULT 0 COMMENT '締める前の月の暫定（1）',
  mandatory_flag        TINYINT NOT NULL DEFAULT 0 COMMENT '申出が無くても行う（研究開発100時間超等）',
  notified_worker_date  DATE COMMENT '本人に時間を知らせた日',
  notified_physician_date DATE COMMENT '産業医に知らせた日',
  requested_flag        TINYINT COMMENT '申出の有無（1/0/NULL=未回答）',
  requested_date        DATE COMMENT '申出の日',
  scheduled_at          DATETIME COMMENT '予定日時（面談一覧には出さない）',
  implemented_date      DATE COMMENT '実施日',
  doctor_name           VARCHAR(200) COMMENT '医師の名前',
  doctor_affiliation    VARCHAR(300) COMMENT '医師の所属',
  work_category         VARCHAR(30) COMMENT '就業の区分 NORMAL/RESTRICTED/LEAVE',
  doctor_opinion        TEXT COMMENT '医師の意見（就業に必要な範囲だけ）',
  opinion_date          DATE COMMENT '意見を聴いた日',
  measure_text          TEXT COMMENT 'とった措置',
  measure_date          DATE COMMENT '措置の日',
  document_id           BIGINT COMMENT '報告書の文書ID',
  status                VARCHAR(30) NOT NULL DEFAULT 'BEFORE_NOTICE'
    COMMENT 'BEFORE_NOTICE/NOTIFIED/REQUESTED/SCHEDULED/IMPLEMENTED/OPINION_HEARD/MEASURED/DECLINED',
  version               INT NOT NULL DEFAULT 0 COMMENT '楽観ロック版',
  created_at            DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at            DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted_flag          TINYINT NOT NULL DEFAULT 0,
  active_slot           TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END) STORED,
  UNIQUE KEY uk_doctor_interview_month (tenant_id, worker_id, trigger_type, target_month, active_slot),
  INDEX idx_doctor_interview_list (tenant_id, status, target_month),
  CONSTRAINT fk_doctor_interview_worker FOREIGN KEY (worker_id) REFERENCES t_health_worker(id)
    ON UPDATE CASCADE ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='医師の面接指導（中身・病名の列なし）';

-- 期限の初期値（申出から1か月以内に実施、実施から1か月以内に意見）。設定で変えられる。
INSERT IGNORE INTO m_system_config (config_key, config_value, description) VALUES
  ('health.doctor-interview.implement-months', '1', '面接指導: 申出から実施までの期限（月）'),
  ('health.doctor-interview.opinion-months', '1', '面接指導: 実施から医師の意見を聴くまでの期限（月）');

INSERT INTO m_pii_data_element (tenant_id, data_element_id, storage_kind, storage_ref, provider_id,
                                subject_attribution, inventory_ref)
SELECT t.tenant_id, 'DOCTOR_INTERVIEW', 'DB_COLUMN', 't_doctor_interview', NULL, 'UNKNOWN',
       'pii-inventory.md#DB-189'
FROM (SELECT DISTINCT tenant_id FROM sys_user WHERE tenant_id IS NOT NULL AND tenant_id <> '') t
WHERE NOT EXISTS (SELECT 1 FROM m_pii_data_element e
                  WHERE e.tenant_id = t.tenant_id AND e.data_element_id = 'DOCTOR_INTERVIEW');
