-- V226: 保存期間の規則（m_retention_policy）の有効化を、登録者本人でも行えるようにする（NF07、2026-12-17 の利用者決定）。
-- privacy-admin は1名で運用でき、業務の中の二人の確認は既定では求めない
-- （設定 privacy.two-person-rule.enabled / PRIVACY_TWO_PERSON_RULE_ENABLED、既定 false。true にすると
-- application の側で登録者と別の privacy-admin が必要になる）。
-- V190 の chk_retention_policy_activation から activated_by <> registered_by の条件だけを外し、
-- CURRENT には有効化者と有効化日時が要る条件は残す。V190 は変えない。
-- 本人請求（DSAR）の t_privacy_request・t_privacy_export_package の CHECK は変えない。

ALTER TABLE m_retention_policy
    DROP CHECK chk_retention_policy_activation,
    ADD CONSTRAINT chk_retention_policy_activation
        CHECK (status <> 'CURRENT' OR (activated_by IS NOT NULL AND activated_at IS NOT NULL));
