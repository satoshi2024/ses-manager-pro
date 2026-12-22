-- V236（#858 項目2・14）H2版: 契約の精算方式・直接指定単価と価格協議記録の拡充列
ALTER TABLE t_contract ADD COLUMN IF NOT EXISTS settlement_method VARCHAR(20) DEFAULT '上下割';
ALTER TABLE t_contract ADD COLUMN IF NOT EXISTS over_unit_price DECIMAL(10,0);
ALTER TABLE t_contract ADD COLUMN IF NOT EXISTS under_unit_price DECIMAL(10,0);
ALTER TABLE t_contract ADD COLUMN IF NOT EXISTS cost_over_unit_price DECIMAL(10,0);
ALTER TABLE t_contract ADD COLUMN IF NOT EXISTS cost_under_unit_price DECIMAL(10,0);
ALTER TABLE t_bp_price_negotiation ADD COLUMN IF NOT EXISTS negotiated_at DATETIME;
ALTER TABLE t_bp_price_negotiation ADD COLUMN IF NOT EXISTS counterpart_name VARCHAR(200);
ALTER TABLE t_bp_price_negotiation ADD COLUMN IF NOT EXISTS current_amount DECIMAL(15,2);
ALTER TABLE t_bp_price_negotiation ADD COLUMN IF NOT EXISTS result_summary TEXT;
ALTER TABLE t_bp_price_negotiation ADD COLUMN IF NOT EXISTS contract_id BIGINT;
ALTER TABLE t_bp_price_negotiation ADD COLUMN IF NOT EXISTS recorded_by VARCHAR(100);
ALTER TABLE t_bp_price_negotiation ADD COLUMN IF NOT EXISTS responded_by VARCHAR(100);
