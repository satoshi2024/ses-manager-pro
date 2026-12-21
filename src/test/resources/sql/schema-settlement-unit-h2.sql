-- V232（#828）H2版: t_contract.settlement_unit_minutes
ALTER TABLE t_contract ADD COLUMN IF NOT EXISTS settlement_unit_minutes INT;
