-- ============================================================
-- V244: 苦情・教育訓練・キャリアコンサルティング・雇用安定措置の記録（#1022 HK-03）
--
-- 1. V84 の4表（追記専用。UPDATE／DELETE は既存triggerが拒否する）へ、
--    台帳と事業報告書に要る列を足す。既存行の値は推測で埋めずNULLのままにする。
-- 2. 教育訓練とキャリアコンサルティングは派遣の前・合間にも行うため
--    contract_id をNULL可にする（worker_id はserviceで必須にする）。
-- 3. 記録のある契約を消せないよう、契約への外部キーを ON DELETE CASCADE から
--    RESTRICT へ変える。論理削除の停止は ContractServiceImpl#removeById が行う。
--    MySQLは1つのALTERの中で同じ名前の外部キーをDROPとADDできないため、DROPを先に分ける。
-- 4. supersedes_event_id の一意制約で、同じ行への同時訂正・取消を
--    DBでも1件に限る（もう一方は409になる）。NULL同士は競合しない。
-- 5. 雇用安定措置の measure_type は、様式第11号で欄が分かれる4号の3区分
--    （教育訓練／紹介予定派遣／その他）を分けて持つ。
-- ============================================================

-- 苦情: 受付とその後の処理を case_id でつなぐ。処理の追加は新しい行にする。
ALTER TABLE t_compliance_complaint_history DROP FOREIGN KEY fk_complaint_contract;
ALTER TABLE t_compliance_complaint_history
  ADD COLUMN case_id VARCHAR(64) COMMENT '苦情の案件ID（受付と処理をつなぐ）' AFTER worker_id,
  ADD INDEX idx_complaint_case (case_id, received_at),
  ADD UNIQUE KEY uk_complaint_supersedes (supersedes_event_id),
  ADD CONSTRAINT fk_complaint_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON UPDATE CASCADE ON DELETE RESTRICT;

-- 教育訓練: 日時・OFF-JT／OJT・有給・無償・区分・入職時・講座を足す。
ALTER TABLE t_training_history DROP FOREIGN KEY fk_training_contract;
ALTER TABLE t_training_history
  MODIFY COLUMN contract_id BIGINT NULL COMMENT '契約ID（派遣の前・合間の訓練はNULL）',
  ADD COLUMN started_at DATETIME COMMENT '開始日時' AFTER training_date,
  ADD COLUMN ended_at DATETIME COMMENT '終了日時' AFTER started_at,
  ADD COLUMN method VARCHAR(20) COMMENT '方法（OFF_JT/OJT）' AFTER ended_at,
  ADD COLUMN paid_flag TINYINT COMMENT '有給か（1=有給）' AFTER method,
  ADD COLUMN free_flag TINYINT COMMENT '無償か（1=無償）' AFTER paid_flag,
  ADD COLUMN category VARCHAR(30) COMMENT '区分（CAREER_PLAN/SAFETY_HEALTH/OTHER）' AFTER free_flag,
  ADD COLUMN at_hiring_flag TINYINT COMMENT '入職時の訓練か（1=入職時）' AFTER category,
  ADD COLUMN course_id BIGINT COMMENT '訓練講座ID（m_training_course.id、任意）' AFTER at_hiring_flag,
  ADD INDEX idx_training_worker (worker_id, started_at),
  ADD UNIQUE KEY uk_training_supersedes (supersedes_event_id),
  ADD CONSTRAINT chk_training_method CHECK (method IS NULL OR method IN ('OFF_JT', 'OJT')),
  ADD CONSTRAINT chk_training_category
    CHECK (category IS NULL OR category IN ('CAREER_PLAN', 'SAFETY_HEALTH', 'OTHER')),
  ADD CONSTRAINT chk_training_flags CHECK (
    (paid_flag IS NULL OR paid_flag IN (0, 1))
    AND (free_flag IS NULL OR free_flag IN (0, 1))
    AND (at_hiring_flag IS NULL OR at_hiring_flag IN (0, 1))),
  ADD CONSTRAINT chk_training_period
    CHECK (started_at IS NULL OR ended_at IS NULL OR ended_at > started_at),
  ADD CONSTRAINT fk_training_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON UPDATE CASCADE ON DELETE RESTRICT;

-- キャリアコンサルティング: 希望を受けた日・相談担当者・方法を足す。
ALTER TABLE t_career_consulting_history DROP FOREIGN KEY fk_career_consulting_contract;
ALTER TABLE t_career_consulting_history
  MODIFY COLUMN contract_id BIGINT NULL COMMENT '契約ID（派遣の前・合間の相談はNULL）',
  ADD COLUMN requested_on DATE COMMENT '希望を受けた日' AFTER consulting_date,
  ADD COLUMN consultant_name VARCHAR(100) COMMENT '相談担当者名' AFTER requested_on,
  ADD COLUMN method VARCHAR(50) COMMENT '方法' AFTER consultant_name,
  ADD INDEX idx_career_consulting_worker (worker_id, consulting_date),
  ADD UNIQUE KEY uk_career_consulting_supersedes (supersedes_event_id),
  ADD CONSTRAINT fk_career_consulting_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON UPDATE CASCADE ON DELETE RESTRICT;

-- 雇用安定措置: 希望聴取と措置を分け、措置の種類（1号〜4号）と
-- 同じ組織単位で働く見込みの期間の区分（A／B／C）を持つ。
ALTER TABLE t_employment_stability_history DROP FOREIGN KEY fk_employment_stability_contract;
ALTER TABLE t_employment_stability_history
  ADD COLUMN record_kind VARCHAR(20) COMMENT '記録の種類（HEARING=希望聴取/MEASURE=措置）' AFTER effective_to,
  ADD COLUMN hearing_on DATE COMMENT '希望を聴いた日' AFTER record_kind,
  ADD COLUMN hearing_content TEXT COMMENT '希望の内容' AFTER hearing_on,
  ADD COLUMN measure_type VARCHAR(40) COMMENT '措置の種類（1号〜4号。4号は教育訓練/紹介予定派遣/その他を分ける）' AFTER hearing_content,
  ADD COLUMN implemented_on DATE COMMENT '措置を行った日' AFTER measure_type,
  ADD COLUMN client_accepted TINYINT COMMENT '派遣先が直接雇用を受け入れたか（1=受け入れた）' AFTER implemented_on,
  ADD COLUMN expected_period_band VARCHAR(1) COMMENT '同じ組織単位で働く見込みの期間の区分（A/B/C）' AFTER client_accepted,
  ADD INDEX idx_employment_stability_worker (worker_id, implemented_on),
  ADD UNIQUE KEY uk_employment_stability_supersedes (supersedes_event_id),
  ADD CONSTRAINT chk_stability_record_kind
    CHECK (record_kind IS NULL OR record_kind IN ('HEARING', 'MEASURE')),
  ADD CONSTRAINT chk_stability_measure_type CHECK (measure_type IS NULL OR measure_type IN (
    'DIRECT_HIRE_REQUEST', 'NEW_DISPATCH_DESTINATION', 'INDEFINITE_EMPLOYMENT_SOURCE',
    'CONTINUED_EMPLOYMENT_TRAINING', 'PLANNED_INTRODUCTION_DISPATCH', 'OTHER_MEASURE')),
  ADD CONSTRAINT chk_stability_period_band
    CHECK (expected_period_band IS NULL OR expected_period_band IN ('A', 'B', 'C')),
  ADD CONSTRAINT chk_stability_client_accepted
    CHECK (client_accepted IS NULL OR client_accepted IN (0, 1)),
  ADD CONSTRAINT fk_employment_stability_contract FOREIGN KEY (contract_id) REFERENCES t_contract(id)
    ON UPDATE CASCADE ON DELETE RESTRICT;
