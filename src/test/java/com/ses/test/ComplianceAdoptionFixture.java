package com.ses.test;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Map;

/** 外部確認の提出・4種の確認・採用を、H2へ1組登録する。 */
public final class ComplianceAdoptionFixture {

    private ComplianceAdoptionFixture() {
    }

    /** rollbackしない試験の後始末。 */
    public static void clear(JdbcTemplate jdbcTemplate) {
        jdbcTemplate.update("DELETE FROM t_compliance_external_review_adoption_event");
        jdbcTemplate.update("DELETE FROM t_compliance_external_reviewer_verification_event");
        jdbcTemplate.update("DELETE FROM t_compliance_external_reviewer_subject");
    }

    public static void adopt(JdbcTemplate jdbcTemplate, Long mappingId) {
        Map<String, Object> version = jdbcTemplate.queryForMap("SELECT mapping_version, mapping_hash, review_policy_hash "
                + "FROM m_compliance_mapping_version WHERE id=?", mappingId);
        // fixture: reviewer type・subject（存在しなければ作成）
        Integer typeCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM m_compliance_external_reviewer_type WHERE type_code='LABOR_CONSULTANT'", Integer.class);
        if (typeCount == null || typeCount == 0) {
            jdbcTemplate.update("INSERT INTO m_compliance_external_reviewer_type "
                    + "(tenant_id, type_code, display_name, credential_label, enabled) VALUES ('default','LABOR_CONSULTANT','社労士','社労士登録番号',1)");
        }
        Integer subjectCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_compliance_external_reviewer_subject WHERE subject_code='SUBJ-TEST'", Integer.class);
        if (subjectCount == null || subjectCount == 0) {
            jdbcTemplate.update("INSERT INTO t_compliance_external_reviewer_subject "
                    + "(tenant_id, subject_code, display_name, organization_name, person_fingerprint_snapshot, fingerprint_key_version, created_by) "
                    + "VALUES ('default','SUBJ-TEST','確認対象者','確認組織', REPEAT('c',64), 'v1', 1)");
        }
        String reviewChainId = "CHAIN-" + mappingId;
        Long reviewerTypeId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_compliance_external_reviewer_type WHERE type_code='LABOR_CONSULTANT'", Long.class);
        Long subjectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_compliance_external_reviewer_subject WHERE subject_code='SUBJ-TEST'", Long.class);
        // グループを作らない生成側のfixtureでは0（H2には外部キーが無い）
        Long groupId = jdbcTemplate.queryForObject(
                "SELECT COALESCE(MAX(id), 0) FROM m_compliance_mapping_review_requirement_group WHERE mapping_id=?",
                Long.class, mappingId);

        // SUBMITTED review event
        jdbcTemplate.update("INSERT INTO t_compliance_external_review_event "
                + "(tenant_id, mapping_id, mapping_version, mapping_hash, review_policy_hash, requirement_group_id, "
                + "requirement_group_code_snapshot, reviewer_type_id, reviewer_type_code_snapshot, reviewer_type_name_snapshot, "
                + "reviewer_name_snapshot, organization_snapshot, reviewer_identity_hash, action, review_chain_id, "
                + "reviewed_at, recorded_at, recorded_by, operation_id, correlation_id, idempotency_key) VALUES "
                + "('default', ?, ?, ?, ?, ?, 'G1', ?, 'LABOR_CONSULTANT', '社労士', '確認対象者', '確認組織', "
                + "REPEAT('d',64), 'SUBMITTED', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 1, ?, ?, ?)",
                mappingId, version.get("mapping_version"), version.get("mapping_hash"), version.get("review_policy_hash"),
                groupId, reviewerTypeId, reviewChainId, "op-sub-" + mappingId, "corr-sub-" + mappingId,
                "review-sub-" + mappingId);
        Long reviewEventId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_compliance_external_review_event WHERE review_chain_id=? AND action='SUBMITTED'",
                Long.class, reviewChainId);
        // verification: IDENTITY（VERIFIED）
        jdbcTemplate.update("INSERT INTO t_compliance_external_reviewer_verification_event "
                + "(tenant_id, reviewer_type_id, reviewer_type_code_snapshot, reviewer_type_name_snapshot, "
                + "reviewer_subject_id, person_fingerprint_snapshot, qualification_fingerprint_snapshot, "
                + "fingerprint_key_version, verification_kind, result, method_code, authority_source_code, "
                + "authority_source_name, checked_at, checked_by, submitted_review_event_id, operation_id, correlation_id, idempotency_key) VALUES "
                + "('default', ?, 'LABOR_CONSULTANT', '社労士', ?, ?, ?, 'v1', "
                + "'IDENTITY', 'VERIFIED', 'MANUAL_OFFICIAL_SOURCE', 'OFFICIAL_1', '公式確認source', CURRENT_TIMESTAMP, 1, "
                + "?, ?, ?, ?)",
                reviewerTypeId, subjectId, "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                reviewEventId, "op-ver-i-" + mappingId, "corr-ver-i-" + mappingId, "ver-i-" + mappingId);
        Long identityVerificationId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_compliance_external_reviewer_verification_event "
                        + "WHERE submitted_review_event_id=? AND verification_kind='IDENTITY'",
                Long.class, reviewEventId);
        // verification: REVIEW_AUTHORSHIP（VERIFIED・binding必須）
        jdbcTemplate.update("INSERT INTO t_compliance_external_reviewer_verification_event "
                + "(tenant_id, reviewer_type_id, reviewer_type_code_snapshot, reviewer_type_name_snapshot, "
                + "reviewer_subject_id, person_fingerprint_snapshot, qualification_fingerprint_snapshot, "
                + "fingerprint_key_version, verification_kind, result, method_code, authority_source_code, "
                + "authority_source_name, checked_at, checked_by, review_policy_version, review_policy_hash, "
                + "mapping_id, mapping_version, mapping_hash, external_review_event_id, external_review_chain_id, "
                + "submitted_review_event_id, operation_id, correlation_id, idempotency_key) VALUES "
                + "('default', ?, 'LABOR_CONSULTANT', '社労士', ?, ?, ?, 'v1', "
                + "'REVIEW_AUTHORSHIP', 'VERIFIED', 'MANUAL_INTERNAL_AUTHORSHIP_CONFIRM', 'INTERNAL', '内部確認', "
                + "CURRENT_TIMESTAMP, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                reviewerTypeId, subjectId, "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                version.get("mapping_version"), version.get("review_policy_hash"), mappingId, version.get("mapping_version"),
                version.get("mapping_hash"), reviewEventId, reviewChainId, reviewEventId,
                "op-ver-a-" + mappingId, "corr-ver-a-" + mappingId, "ver-a-" + mappingId);
        Long authorshipVerificationId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_compliance_external_reviewer_verification_event "
                        + "WHERE submitted_review_event_id=? AND verification_kind='REVIEW_AUTHORSHIP'",
                Long.class, reviewEventId);
        // verification: QUALIFICATION（VERIFIED・frozen policyがcredential_required=trueのため必須）
        jdbcTemplate.update("INSERT INTO t_compliance_external_reviewer_verification_event "
                + "(tenant_id, reviewer_type_id, reviewer_type_code_snapshot, reviewer_type_name_snapshot, "
                + "reviewer_subject_id, person_fingerprint_snapshot, qualification_fingerprint_snapshot, "
                + "fingerprint_key_version, verification_kind, result, method_code, authority_source_code, "
                + "authority_source_name, checked_at, checked_by, submitted_review_event_id, operation_id, correlation_id, idempotency_key) VALUES "
                + "('default', ?, 'LABOR_CONSULTANT', '社労士', ?, ?, ?, 'v1', "
                + "'QUALIFICATION', 'VERIFIED', 'MANUAL_REGISTRY', 'REGISTRY_1', '社労士名簿', CURRENT_TIMESTAMP, 1, "
                + "?, ?, ?, ?)",
                reviewerTypeId, subjectId, "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                reviewEventId, "op-ver-q-" + mappingId, "corr-ver-q-" + mappingId, "ver-q-" + mappingId);
        Long qualificationVerificationId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_compliance_external_reviewer_verification_event "
                        + "WHERE submitted_review_event_id=? AND verification_kind='QUALIFICATION'",
                Long.class, reviewEventId);
        // verification: ACTIVE_STATUS（VERIFIED・業務停止なし）
        jdbcTemplate.update("INSERT INTO t_compliance_external_reviewer_verification_event "
                + "(tenant_id, reviewer_type_id, reviewer_type_code_snapshot, reviewer_type_name_snapshot, "
                + "reviewer_subject_id, person_fingerprint_snapshot, qualification_fingerprint_snapshot, "
                + "fingerprint_key_version, verification_kind, result, method_code, authority_source_code, "
                + "authority_source_name, checked_at, checked_by, submitted_review_event_id, operation_id, correlation_id, idempotency_key) VALUES "
                + "('default', ?, 'LABOR_CONSULTANT', '社労士', ?, ?, ?, 'v1', "
                + "'ACTIVE_STATUS', 'VERIFIED', 'MANUAL_REGISTRY', 'REGISTRY_1', '社労士名簿', CURRENT_TIMESTAMP, 1, "
                + "?, ?, ?, ?)",
                reviewerTypeId, subjectId, "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                reviewEventId, "op-ver-s-" + mappingId, "corr-ver-s-" + mappingId, "ver-s-" + mappingId);
        Long activeStatusVerificationId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_compliance_external_reviewer_verification_event "
                        + "WHERE submitted_review_event_id=? AND verification_kind='ACTIVE_STATUS'",
                Long.class, reviewEventId);
        // APPROVED adoption（identity/qualification/active-status/authorship参照・mapping/policy/evidence snapshot）
        jdbcTemplate.update("INSERT INTO t_compliance_external_review_adoption_event "
                + "(tenant_id, action, review_chain_id, submitted_review_event_id, identity_verification_event_id, "
                + "qualification_verification_event_id, active_status_verification_event_id, "
                + "authorship_verification_event_id, mapping_id, mapping_version, mapping_hash, review_policy_version, "
                + "review_policy_hash, adopted_at, adopted_by, operation_id, correlation_id, idempotency_key) VALUES "
                + "('default', 'APPROVED', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, 1, ?, ?, ?)",
                reviewChainId, reviewEventId, identityVerificationId, qualificationVerificationId,
                activeStatusVerificationId, authorshipVerificationId,
                mappingId, version.get("mapping_version"), version.get("mapping_hash"),
                version.get("mapping_version"), version.get("review_policy_hash"),
                "op-adopt-" + mappingId, "corr-adopt-" + mappingId, "adopt-" + mappingId);
    }
}
