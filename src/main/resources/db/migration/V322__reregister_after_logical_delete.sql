-- V322: 削除した後に、同じ日付・同じ組合せで登録し直せるようにする（#1872 と同じ原因の横展開）
-- 一意キーが削除済み（deleted_flag=1）の行も数えていたため、登録し直しが一意キー違反（500）になっていた。
-- 削除していない行だけを一意にする。削除済みの行は、過去の記録として残す。
-- これまでの一意キーの方が厳しいため、既存の行が新しいキーに当たることはない。

-- 36協定
ALTER TABLE m_overtime_agreement
    ADD COLUMN active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END) STORED
        COMMENT '削除していない行だけを一意にするための生成列',
    DROP INDEX uk_overtime_agreement_period,
    ADD UNIQUE KEY uk_overtime_agreement_period (legal_entity_id, valid_from, active_slot);

-- 利用者の所属期間
ALTER TABLE t_user_organization
    ADD COLUMN active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END) STORED
        COMMENT '削除していない行だけを一意にするための生成列',
    DROP INDEX uk_user_org_period,
    ADD UNIQUE KEY uk_user_org_period (user_id, organization_id, valid_from, active_slot);

-- 要員の外注先への所属
ALTER TABLE t_engineer_bp_affiliation
    ADD COLUMN active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END) STORED
        COMMENT '削除していない行だけを一意にするための生成列',
    DROP INDEX uk_affiliation_eng_from,
    ADD UNIQUE KEY uk_affiliation_eng_from (engineer_id, valid_from, active_slot);

-- 組織
ALTER TABLE m_organization_unit
    ADD COLUMN active_slot TINYINT GENERATED ALWAYS AS (CASE WHEN deleted_flag = 0 THEN 1 ELSE NULL END) STORED
        COMMENT '削除していない行だけを一意にするための生成列',
    DROP INDEX uk_organization_code,
    ADD UNIQUE KEY uk_organization_code (legal_entity_key, code, valid_from, active_slot);
