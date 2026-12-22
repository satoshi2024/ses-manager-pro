-- ============================================================
-- V236: 精算方式（中間割・超過控除単価の直接指定）と価格協議記録の拡充（#858 項目2・14）
--
-- 項目2: 見積・注文の settlement_method は既存列（V233）の値域を
--        「上下割／中間割／直接指定」へ広げる（列変更なし）。契約には
--        方式と直接指定単価（売単価側・原価側）の列を新設する。
--        見積・注文明細の over/under_unit_price は従来どおり保存単価で、
--        直接指定時は手入力値、中間割時は単価÷((上限＋下限)÷2) の円未満切捨てを入れる。
-- 項目14: BP価格協議に協議日時・相手担当者・結果・記録者・対象契約・協議前単価を足し、
--        取適法観点で「いつ・誰と・何を協議し・どうなったか」を辿れるようにする。
--        既存 summary は協議内容（要請内容）として残し、結果は result_summary に分ける。
-- ============================================================

ALTER TABLE t_contract
    ADD COLUMN settlement_method VARCHAR(20) NOT NULL DEFAULT '上下割'
        COMMENT '精算方式（上下割/中間割/直接指定。#858）',
    ADD COLUMN over_unit_price DECIMAL(10,0) NULL
        COMMENT '超過単価（円/h。直接指定時の売単価側。#858）',
    ADD COLUMN under_unit_price DECIMAL(10,0) NULL
        COMMENT '控除単価（円/h。直接指定時の売単価側。#858）',
    ADD COLUMN cost_over_unit_price DECIMAL(10,0) NULL
        COMMENT '超過単価（円/h。直接指定時の原価側。未設定は上下割で算出。#858）',
    ADD COLUMN cost_under_unit_price DECIMAL(10,0) NULL
        COMMENT '控除単価（円/h。直接指定時の原価側。未設定は上下割で算出。#858）';

ALTER TABLE t_bp_price_negotiation
    ADD COLUMN negotiated_at DATETIME NULL
        COMMENT '協議日時（#858。未設定の旧行は requested_at を使う）',
    ADD COLUMN counterpart_name VARCHAR(200) NULL
        COMMENT '相手担当者名（#858）',
    ADD COLUMN current_amount DECIMAL(15,2) NULL
        COMMENT '協議前の単価（円。#858）',
    ADD COLUMN result_summary TEXT NULL
        COMMENT '協議結果の内容（#858。summary は協議内容として残す）',
    ADD COLUMN contract_id BIGINT NULL
        COMMENT '対象契約ID（任意。#858）',
    ADD COLUMN recorded_by VARCHAR(100) NULL
        COMMENT '記録者（ユーザー名。#858）',
    ADD COLUMN responded_by VARCHAR(100) NULL
        COMMENT '回答記録者（ユーザー名。#858）',
    ADD INDEX idx_bp_price_neg_contract (contract_id);
