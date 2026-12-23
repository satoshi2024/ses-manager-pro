-- ============================================================
-- V251: 事業報告書の保存容量と、削除した賃金・提出記録の入れ直し（#1027 / #1028）
--
-- 1. 事業報告書のJSON列を LONGTEXT にする。確定snapshotは面・欄ごとに数えた元の一覧も
--    持つため、派遣労働者が数十人の事業所では TEXT（64KB）を超えて確定できない。
-- 2. 論理削除した提出記録を一意制約から外し、同じ報告を記録し直せるようにする
--    （active_slot は V242 の事業所・組織単位と同じ形）。
-- 3. 論理削除した賃金月次のCSVの自然キーを消し、同じ行を取り込み直せるようにする
--    （以後は削除のときに app が消す）。
-- 4. 労使協定書は特定の派遣労働者を対象としないため、個人データの catalog の分類を
--    DocumentFileProvider の宣言と同じ NOT_ATTRIBUTABLE に直す（V246 は ATTRIBUTABLE で入れた。#1026）。
-- ============================================================

ALTER TABLE t_dispatch_annual_report_draft
  MODIFY COLUMN manual_json     LONGTEXT COMMENT '手入力欄のJSON',
  MODIFY COLUMN adjustment_json LONGTEXT COMMENT '手修正（理由付き）のJSON';

ALTER TABLE t_dispatch_annual_report_snapshot
  MODIFY COLUMN cells_json      LONGTEXT NOT NULL COMMENT '面・欄番号付きの数字と元の一覧のJSON',
  MODIFY COLUMN manual_json     LONGTEXT COMMENT '手入力欄のJSON',
  MODIFY COLUMN adjustment_json LONGTEXT COMMENT '手修正（理由付き）のJSON',
  MODIFY COLUMN layout_json     LONGTEXT COMMENT '欄並びのJSON';

ALTER TABLE t_dispatch_report_submission
  ADD COLUMN active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END) STORED
    COMMENT '有効な行だけを一意にするための生成列',
  DROP INDEX uk_dispatch_report_submission,
  ADD UNIQUE KEY uk_dispatch_report_submission
    (tenant_id, dispatch_office_id, report_kind, fiscal_year, active_slot);

UPDATE t_dispatch_wage_monthly
   SET import_key = NULL
 WHERE deleted_flag = 1
   AND import_key IS NOT NULL;

UPDATE m_pii_data_element
   SET subject_attribution = 'NOT_ATTRIBUTABLE'
 WHERE data_element_id = 'DOCUMENT:LABOR_AGREEMENT'
   AND subject_attribution = 'ATTRIBUTABLE';
