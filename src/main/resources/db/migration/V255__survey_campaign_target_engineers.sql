-- サーベイキャンペーンの対象要員指定（#1155）。
-- NULL = アカウント連携済み全要員（従来動作）。指定時は要員IDのJSON配列。
ALTER TABLE t_survey_campaign
    ADD COLUMN target_engineer_ids_json TEXT NULL COMMENT '対象要員IDのJSON配列（NULL=全員）';
