package com.ses.service.impl;

import com.ses.dto.compliance.ComplianceMappingSourceInput;
import com.ses.entity.ComplianceMappingApprovalEvent;
import com.ses.entity.ComplianceMappingVersion;
import com.ses.mapper.ComplianceMappingVersionMapper;
import com.ses.service.ComplianceApprovalService;
import com.ses.service.ComplianceGateAdminService;
import com.ses.service.ComplianceMappingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * G2 mapping version service（Phase A step 3）のL2〜L3検証。
 *  - create: canonicalizerでmapping_hash計算・DRAFT登録
 *  - DRAFT→PROVISIONAL_REVIEWED: source completeness必須・freeze
 *  - ACTIVE化は証跡gateで保留
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@org.springframework.security.test.context.support.WithMockUser(username = "1", roles = "管理者")
class ComplianceMappingServiceImplTest {

    private static final LocalDate TEST_AS_OF =
            LocalDate.now(java.time.ZoneId.of("Asia/Tokyo"));

    private static LocalDate testAsOf() {
        return TEST_AS_OF;
    }

    private static LocalDate currentFrom() {
        return testAsOf().minusYears(1);
    }

    private static LocalDate currentTo() {
        return testAsOf().plusYears(1);
    }

    private static LocalDate nextFrom() {
        return testAsOf().minusMonths(6);
    }

    private static LocalDate nextTo() {
        return testAsOf().plusYears(2);
    }

    @Autowired
    private ComplianceMappingService complianceMappingService;

    @Autowired
    private ComplianceGateAdminService complianceGateAdminService;

    @Autowired
    private ComplianceMappingVersionMapper versionMapper;

    @Autowired
    private ComplianceApprovalService complianceApprovalService;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Test
    void createはcanonicalizerでhashを計算しDRAFTで登録する() {
        ComplianceMappingVersion version = complianceMappingService.create(
                "G2-MAPPING", "MAPPING-2026-07",
                currentFrom(), currentTo(),
                allSources());

        assertNotNull(version.getId());
        assertEquals("DRAFT", version.getStatus());
        assertEquals(64, version.getMappingHash().length());
        assertEquals(version.getMappingHash(), versionMapper.selectById(version.getId()).getMappingHash());
    }

    @Test
    void DRAFTからPROVISIONAL_REVIEWEDへはsourceCompletenessとpolicy非空を検証して遷移する() {
        // source不足（SRC-INDEX欠落）→ 400
        List<ComplianceMappingSourceInput> incomplete = new java.util.ArrayList<>(allSources());
        incomplete.removeIf(s -> "SRC-INDEX".equals(s.getSourceCode()));
        ComplianceMappingVersion incompleteVersion = complianceMappingService.create(
                "G2-MAPPING", "MAPPING-2026-07-TEST-1",
                currentFrom(), currentTo(), incomplete);
        setupPolicy(incompleteVersion.getId());
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> complianceMappingService.transition(incompleteVersion.getId(), "PROVISIONAL_REVIEWED"));

        // policy未設定（Requirement Groupなし） → 400 (P2-N1)
        ComplianceMappingVersion noPolicyVersion = complianceMappingService.create(
                "G2-MAPPING", "MAPPING-2026-07-TEST-NOPOLICY",
                currentFrom(), currentTo(), allSources());
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> complianceMappingService.transition(noPolicyVersion.getId(), "PROVISIONAL_REVIEWED"),
                "policy未設定のままPROVISIONAL化は不可");

        // source完全＋policy設定あり → 遷移成功・freeze（status変更でhash不変）
        ComplianceMappingVersion complete = complianceMappingService.create(
                "G2-MAPPING", "MAPPING-2026-07-TEST-2",
                currentFrom(), currentTo(), allSources());
        setupPolicy(complete.getId());
        String draftHash = complete.getMappingHash();
        ComplianceMappingVersion reviewed = complianceMappingService.transition(complete.getId(), "PROVISIONAL_REVIEWED");
        assertEquals("PROVISIONAL_REVIEWED", reviewed.getStatus());
        assertEquals(draftHash, reviewed.getMappingHash(), "freeze: hash不変");

        // PROVISIONAL_REVIEWED→PROVISIONAL_REVIEWEDは不正遷移
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> complianceMappingService.transition(reviewed.getId(), "PROVISIONAL_REVIEWED"));
    }

    @Test
    void ACTIVE化は承認eventが無ければ証跡gateで保留される() {
        ComplianceMappingVersion version = complianceMappingService.create(
                "G2-MAPPING", "MAPPING-2026-07-TEST-3",
                currentFrom(), currentTo(), allSources());
        setupPolicy(version.getId());
        complianceMappingService.transition(version.getId(), "PROVISIONAL_REVIEWED");
        // 承認eventなし → approvalRequiredで保留
        com.ses.common.exception.BusinessException ex = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> complianceMappingService.transition(version.getId(), "ACTIVE"));
        assertEquals("compliance.gate.approvalRequired", ex.getMessageKey());
    }

    @Test
    void ACTIVE化は承認eventとopenAssignmentとhash一致で成立しstatusEventが記録される() {
        // workplace + open assignment（指名者=currentUserId 1）
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES ('active customer')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='active customer'", Long.class);
        jdbcTemplate.update("INSERT INTO m_workplace (tenant_id, customer_id, name, organization_unit) "
                + "VALUES ('default', ?, 'active workplace', '開発部')", customerId);
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name='active workplace'", Long.class);
        jdbcTemplate.update("INSERT INTO t_compliance_responsible_assignment "
                + "(tenant_id, workplace_id, user_id, role_code, effective_from, active_slot, assigned_by) "
                + "VALUES ('default', ?, 1, 'COMPLIANCE_RESPONSIBLE', '2026-08-01 00:00:00.000000', 1, 1)",
                workplaceId);

        ComplianceMappingVersion version = complianceMappingService.create(
                "G2-MAPPING", "MAPPING-2026-07-TEST-4",
                currentFrom(), currentTo(), allSources());
        setupPolicy(version.getId());
        complianceMappingService.transition(version.getId(), "PROVISIONAL_REVIEWED");

        // 実actor（指名者=1）が承認
        ComplianceMappingApprovalEvent approval = complianceApprovalService.approve(
                version.getId(), workplaceId, "一次source確認済み", insertEvidenceVersion()[0], insertEvidenceVersion()[1]);
        assertEquals(64, approval.getMappingHash().length());

        // §3.2 event順序: SUBMITTED review → verification（IDENTITY/AUTHORSHIP）→ APPROVED adoption
        setupExternalReviewGate(version.getId());

        // ACTIVE化成立: active_slot=1・activatedAt・status event記録
        ComplianceMappingVersion active = complianceMappingService.transition(version.getId(), "ACTIVE", approval.getId());
        assertEquals("ACTIVE", active.getStatus());
        assertEquals(1, active.getActiveSlot());
        assertNotNull(active.getActivatedAt());
        Integer eventCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_compliance_mapping_status_event WHERE mapping_id=? AND after_status='ACTIVE'",
                Integer.class, version.getId());
        assertEquals(1, eventCount, "status event（append-only）が記録される");
    }

    @Test
    void ACTIVE化はREVOKE済みの承認やapprovalEventId未指定を拒否する() {
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES ('revoke customer')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='revoke customer'", Long.class);
        jdbcTemplate.update("INSERT INTO m_workplace (tenant_id, customer_id, name, organization_unit) "
                + "VALUES ('default', ?, 'revoke workplace', '開発部')", customerId);
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name='revoke workplace'", Long.class);
        jdbcTemplate.update("INSERT INTO t_compliance_responsible_assignment "
                + "(tenant_id, workplace_id, user_id, role_code, effective_from, active_slot, assigned_by) "
                + "VALUES ('default', ?, 1, 'COMPLIANCE_RESPONSIBLE', '2026-08-01 00:00:00.000000', 1, 1)",
                workplaceId);

        ComplianceMappingVersion version = complianceMappingService.create(
                "G2-MAPPING", "MAPPING-2026-07-REVOKE-TEST",
                currentFrom(), currentTo(), allSources());
        setupPolicy(version.getId());
        complianceMappingService.transition(version.getId(), "PROVISIONAL_REVIEWED");

        ComplianceMappingApprovalEvent approval = complianceApprovalService.approve(
                version.getId(), workplaceId, "一次source確認済み", insertEvidenceVersion()[0], insertEvidenceVersion()[1]);

        // approvalEventId未指定は拒否
        com.ses.common.exception.BusinessException missingApproval = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> complianceMappingService.transition(version.getId(), "ACTIVE", null));
        assertEquals("compliance.gate.approvalRequired", missingApproval.getMessageKey());

        // 後続REVOKEイベントを挿入
        jdbcTemplate.update("INSERT INTO t_compliance_mapping_approval_event "
                + "(tenant_id, mapping_id, mapping_version, mapping_hash, review_policy_hash, assignment_id, "
                + "workplace_id_snapshot, actor_id, actor_display_name_snapshot, actor_role_snapshot, action, "
                + "event_chain_id, target_event_id, occurred_at, reason, operation_id, correlation_id, idempotency_key) VALUES "
                + "('default', ?, 'MAPPING-2026-07-REVOKE-TEST', ?, ?, ?, ?, 1, '1名', '管理者', 'REVOKE', "
                + "'chain-1', ?, CURRENT_TIMESTAMP, '取消', 'op-1', 'corr-1', 'idempotency-revoke-1')",
                version.getId(), approval.getMappingHash(), approval.getReviewPolicyHash(),
                approval.getAssignmentId(), approval.getWorkplaceIdSnapshot(), approval.getId());

        // 取消済みの承認イベントでのACTIVE化は拒否
        com.ses.common.exception.BusinessException revokedApproval = assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> complianceMappingService.transition(version.getId(), "ACTIVE", approval.getId()));
        assertEquals("compliance.gate.approvalRevoked", revokedApproval.getMessageKey());
    }

    @Test
    void futureSlotの昇格経路と単一slot制約を検証する() {
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES ('future customer')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='future customer'", Long.class);
        jdbcTemplate.update("INSERT INTO m_workplace (tenant_id, customer_id, name, organization_unit) "
                + "VALUES ('default', ?, 'future workplace', '開発部')", customerId);
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name='future workplace'", Long.class);
        jdbcTemplate.update("INSERT INTO t_compliance_responsible_assignment "
                + "(tenant_id, workplace_id, user_id, role_code, effective_from, active_slot, assigned_by) "
                + "VALUES ('default', ?, 1, 'COMPLIANCE_RESPONSIBLE', '2026-08-01 00:00:00.000000', 1, 1)",
                workplaceId);

        // Version 1 (現在版)
        ComplianceMappingVersion v1 = complianceMappingService.create(
                "G2-MAPPING", "MAPPING-2026-07-V1",
                currentFrom(), currentTo(), allSources());
        setupPolicy(v1.getId());
        complianceMappingService.transition(v1.getId(), "PROVISIONAL_REVIEWED");
        ComplianceMappingApprovalEvent app1 = complianceApprovalService.approve(v1.getId(), workplaceId, "v1確認", insertEvidenceVersion()[0], insertEvidenceVersion()[1]);
        setupExternalReviewGate(v1.getId());
        complianceMappingService.transition(v1.getId(), "ACTIVE", app1.getId());

        // Version 2 (future保留版)
        ComplianceMappingVersion v2 = complianceMappingService.create(
                "G2-MAPPING", "MAPPING-2026-10-V2",
                nextFrom(), nextTo(), allSources());
        setupPolicy(v2.getId());
        complianceMappingService.transition(v2.getId(), "PROVISIONAL_REVIEWED");
        ComplianceMappingApprovalEvent app2 = complianceApprovalService.approve(v2.getId(), workplaceId, "v2確認", insertEvidenceVersion()[0], insertEvidenceVersion()[1]);
        setupExternalReviewGate(v2.getId());
        ComplianceMappingVersion v2Active = complianceMappingService.transition(v2.getId(), "ACTIVE", app2.getId());
        assertEquals("PROVISIONAL_REVIEWED", v2Active.getStatus(), "active_slotがNULLのためstatus=PROVISIONAL_REVIEWEDを維持");
        assertEquals(1, v2Active.getFutureSlot(), "既存ACTIVEがあるためfuture_slot=1");

        // Version 3: 予約済みの次期版がある間は、2件目を予約できない
        ComplianceMappingVersion v3 = complianceMappingService.create(
                "G2-MAPPING", "MAPPING-2027-01-V3", nextFrom(), nextTo(), allSources());
        setupPolicy(v3.getId());
        complianceMappingService.transition(v3.getId(), "PROVISIONAL_REVIEWED");
        ComplianceMappingApprovalEvent app3 = complianceApprovalService.approve(v3.getId(), workplaceId, "v3確認", insertEvidenceVersion()[0], insertEvidenceVersion()[1]);
        setupExternalReviewGate(v3.getId());
        assertEquals("compliance.gate.futureSlotAlreadyExists", assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> complianceMappingService.transition(v3.getId(), "ACTIVE", app3.getId())).getMessageKey());

        // Promote: v2をactive_slot=1へ昇格、v1はSUPERSEDED化
        ComplianceMappingVersion promoted = complianceMappingService.promoteFutureToActive(v2.getId());
        assertEquals("ACTIVE", promoted.getStatus());
        assertEquals(1, promoted.getActiveSlot());
        assertNull(promoted.getFutureSlot());

        ComplianceMappingVersion oldV1 = complianceMappingService.getById(v1.getId());
        assertEquals("SUPERSEDED", oldV1.getStatus());
        assertNull(oldV1.getActiveSlot());
        assertEquals(v1.getEffectiveTo(), oldV1.getEffectiveTo(), "P1-N1: 旧ACTIVEのeffective_toは不変（決定性保全）");
        assertEquals(v1.getMappingHash(), oldV1.getMappingHash(), "P1-N1: mapping_hashは不変");
    }

    @Test
    void promoteFutureToActiveは承認REVOKE済みの場合昇格を拒否する() {
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES ('promote revoke customer')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='promote revoke customer'", Long.class);
        jdbcTemplate.update("INSERT INTO m_workplace (tenant_id, customer_id, name, organization_unit) "
                + "VALUES ('default', ?, 'promote revoke workplace', '開発部')", customerId);
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name='promote revoke workplace'", Long.class);
        jdbcTemplate.update("INSERT INTO t_compliance_responsible_assignment "
                + "(tenant_id, workplace_id, user_id, role_code, effective_from, active_slot, assigned_by) "
                + "VALUES ('default', ?, 1, 'COMPLIANCE_RESPONSIBLE', '2026-08-01 00:00:00.000000', 1, 1)",
                workplaceId);

        // Active version
        ComplianceMappingVersion v1 = complianceMappingService.create(
                "G2-MAPPING-PRO", "MAPPING-2026-07-P1",
                currentFrom(), currentTo(), allSources());
        setupPolicy(v1.getId());
        complianceMappingService.transition(v1.getId(), "PROVISIONAL_REVIEWED");
        ComplianceMappingApprovalEvent app1 = complianceApprovalService.approve(v1.getId(), workplaceId, "v1確認", insertEvidenceVersion()[0], insertEvidenceVersion()[1]);
        setupExternalReviewGate(v1.getId());
        complianceMappingService.transition(v1.getId(), "ACTIVE", app1.getId());

        // Future candidate version
        ComplianceMappingVersion v2 = complianceMappingService.create(
                "G2-MAPPING-PRO", "MAPPING-2026-10-P2",
                nextFrom(), nextTo(), allSources());
        setupPolicy(v2.getId());
        complianceMappingService.transition(v2.getId(), "PROVISIONAL_REVIEWED");
        ComplianceMappingApprovalEvent app2 = complianceApprovalService.approve(v2.getId(), workplaceId, "v2確認", insertEvidenceVersion()[0], insertEvidenceVersion()[1]);
        setupExternalReviewGate(v2.getId());
        complianceMappingService.transition(v2.getId(), "ACTIVE", app2.getId());

        // 予約後に承認がREVOKEされる（後続REVOKE挿入） (P3-N1)
        jdbcTemplate.update("INSERT INTO t_compliance_mapping_approval_event "
                + "(tenant_id, mapping_id, mapping_version, mapping_hash, review_policy_hash, assignment_id, "
                + "workplace_id_snapshot, actor_id, actor_display_name_snapshot, actor_role_snapshot, action, "
                + "event_chain_id, target_event_id, occurred_at, reason, operation_id, correlation_id, idempotency_key) VALUES "
                + "('default', ?, 'MAPPING-2026-10-P2', ?, ?, ?, ?, 1, '1名', '管理者', 'REVOKE', "
                + "'chain-2', ?, CURRENT_TIMESTAMP, '予約後取消', 'op-2', 'corr-2', 'idempotency-revoke-2')",
                v2.getId(), app2.getMappingHash(), app2.getReviewPolicyHash(),
                app2.getAssignmentId(), app2.getWorkplaceIdSnapshot(), app2.getId());

        // 昇格試行は承認REVOKEにより拒否される
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> complianceMappingService.promoteFutureToActive(v2.getId()),
                "承認REVOKE済みのfuture版は昇格拒否される");
    }

    @Test
    void createはeffectiveToがnullの無期限マスタを許可しcanonicalizerのhashが安定して出力される() {
        ComplianceMappingVersion indefinite = complianceMappingService.create(
                "G2-MAPPING-INDEFINITE", "MAPPING-2026-10",
                currentFrom(), null, allSources());

        assertNotNull(indefinite.getId());
        assertNull(indefinite.getEffectiveTo());
        assertEquals(64, indefinite.getMappingHash().length());
    }

    @Test
    void 開始日が未来の版は枠を取らず間違えても新しい版で登録し直せる() {
        LocalDate futureFrom = testAsOf().plusYears(10);
        for (String mappingVersion : List.of("MAPPING-2099-01", "MAPPING-2099-02")) {
            ComplianceMappingVersion draft = complianceMappingService.create(
                    "G2-MAPPING-FUTURE-RESERVE", mappingVersion, futureFrom, null, allSources());
            assertNull(draft.getFutureSlot(), "枠は審査を終えて有効化した時に取る");
        }
    }

    /** 予約枠があっても、有効化と同じ審査が揃うまで昇格できない（#1059 レビュー高1）。 */
    @Test
    void promoteFutureToActiveは審査が揃わない版を拒否する() {
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES ('promote gate customer')");
        jdbcTemplate.update("INSERT INTO m_workplace (tenant_id, customer_id, name, organization_unit) "
                + "SELECT 'default', id, 'promote gate workplace', '開発部' FROM m_customer WHERE company_name='promote gate customer'");
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name='promote gate workplace'", Long.class);
        Long firstAssignment = complianceGateAdminService.createAssignment(
                workplaceId, 1L, java.time.LocalDateTime.now().minusDays(1)).getId();
        ComplianceMappingVersion version = complianceMappingService.create(
                "G2-MAPPING-PROMOTE-GATE", "MAPPING-PROMOTE-GATE", currentFrom(), currentTo(), allSources());

        assertPromoteRejected(version.getId(), "compliance.gate.promoteNotReviewed"); // 下書き
        setupPolicy(version.getId());
        complianceMappingService.transition(version.getId(), "PROVISIONAL_REVIEWED");
        assertPromoteRejected(version.getId(), "compliance.gate.approvalRequired"); // 承認無し
        Long[] evidence = insertEvidenceVersion();
        complianceApprovalService.approve(version.getId(), workplaceId, "確認", evidence[0], evidence[1]);
        assertPromoteRejected(version.getId(), "compliance.gate.externalReviewIncomplete"); // 採用無し
        setupExternalReviewGate(version.getId());

        // 同じ人を指名し直すと前の承認は使えないが、もう一度承認すれば昇格できる（中1）
        Long secondAssignment = complianceGateAdminService.createAssignment(
                workplaceId, 1L, java.time.LocalDateTime.now().minusMinutes(1)).getId();
        org.junit.jupiter.api.Assertions.assertNotEquals(firstAssignment, secondAssignment);
        assertPromoteRejected(version.getId(), "compliance.gate.assignmentNotOpen");
        complianceApprovalService.approve(version.getId(), workplaceId, "再確認", evidence[0], evidence[1]);
        assertEquals("ACTIVE", complianceMappingService.promoteFutureToActive(version.getId()).getStatus());
    }

    /** requirements R7-2: グループ間はAND、グループごとに確認対象者を重複なく数える（#1059 再レビュー中2）。 */
    @Test
    void 全てのグループで必要な人数分の採用が揃うまで有効化できない() {
        Long workplaceId = insertAssignedWorkplace("policy gate");
        ComplianceMappingVersion version = complianceMappingService.create(
                "G2-MAPPING-POLICY-GATE", "MAPPING-POLICY-GATE", currentFrom(), currentTo(), allSources());
        setupPolicy(version.getId());
        Long reviewerTypeId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_compliance_external_reviewer_type WHERE type_code='LABOR_CONSULTANT'", Long.class);
        Long first = jdbcTemplate.queryForObject("SELECT id FROM m_compliance_mapping_review_requirement_group "
                + "WHERE mapping_id=?", Long.class, version.getId());
        Long second = complianceGateAdminService.createRequirementGroup(version.getId(), "GRP-2", "グループ2", 2).getId();
        complianceGateAdminService.addRequirementType(second, reviewerTypeId);
        complianceMappingService.transition(version.getId(), "PROVISIONAL_REVIEWED");
        Long[] evidence = insertEvidenceVersion();
        Long approvalId = complianceApprovalService.approve(
                version.getId(), workplaceId, "確認", evidence[0], evidence[1]).getId();

        com.ses.test.ComplianceAdoptionFixture.adopt(jdbcTemplate, version.getId(), first, "SUBJ-A");
        assertGroupShort(version.getId(), approvalId); // 2つ目のグループが0人
        com.ses.test.ComplianceAdoptionFixture.adopt(jdbcTemplate, version.getId(), second, "SUBJ-A");
        com.ses.test.ComplianceAdoptionFixture.adopt(jdbcTemplate, version.getId(), second, "SUBJ-A");
        assertGroupShort(version.getId(), approvalId); // 同じ人の2件は1人
        com.ses.test.ComplianceAdoptionFixture.adopt(jdbcTemplate, version.getId(), second, "SUBJ-B");
        assertEquals("ACTIVE", complianceMappingService.transition(version.getId(), "ACTIVE", approvalId).getStatus());
    }

    private void assertGroupShort(Long mappingId, Long approvalId) {
        com.ses.common.exception.BusinessException rejected = assertThrows(com.ses.common.exception.BusinessException.class,
                () -> complianceMappingService.transition(mappingId, "ACTIVE", approvalId));
        assertEquals("compliance.gate.groupReviewersShort", rejected.getMessageKey());
        // 文字列の引数は共通のエラー処理が「入力値」に伏せるため、番号と人数だけを渡す
        assertEquals(List.of(2, 2), List.of(rejected.getArgs()));
    }

    /** 昇格できない版に枠を取らせず、予約は取り消せる（#1059 再レビュー中1）。 */
    @Test
    void 開始日が早い版は予約できず予約は取り消してやり直せる() {
        Long workplaceId = insertAssignedWorkplace("reserve");
        String code = "G2-MAPPING-RESERVE";
        ComplianceMappingVersion active = reviewed(code, "RESERVE-1", currentFrom());
        assertEquals("ACTIVE", activate(active, workplaceId).getStatus());

        ComplianceMappingVersion early = reviewed(code, "RESERVE-EARLY", currentFrom().minusDays(1));
        assertEquals("compliance.gate.startsBeforeActive", assertThrows(
                com.ses.common.exception.BusinessException.class, () -> activate(early, workplaceId)).getMessageKey());
        assertNull(versionMapper.selectById(early.getId()).getFutureSlot());

        ComplianceMappingVersion wrong = reviewed(code, "RESERVE-WRONG", currentFrom());
        ComplianceMappingVersion right = reviewed(code, "RESERVE-RIGHT", currentFrom());
        assertEquals(1, activate(wrong, workplaceId).getFutureSlot());
        complianceMappingService.cancelReservation(wrong.getId());
        ComplianceMappingVersion cancelled = versionMapper.selectById(wrong.getId());
        assertNull(cancelled.getFutureSlot());
        assertEquals("PROVISIONAL_REVIEWED", cancelled.getStatus());
        assertEquals("compliance.gate.notReserved", assertThrows(com.ses.common.exception.BusinessException.class,
                () -> complianceMappingService.cancelReservation(wrong.getId())).getMessageKey());
        assertEquals(1, activate(right, workplaceId).getFutureSlot());

        // 以前の動きで枠を持ったまま残った下書きも、同じ操作で空けられる
        complianceMappingService.cancelReservation(right.getId());
        ComplianceMappingVersion legacy = complianceMappingService.create(code, "RESERVE-LEGACY",
                testAsOf().plusYears(1), null, allSources());
        jdbcTemplate.update("UPDATE m_compliance_mapping_version SET future_slot=1 WHERE id=?", legacy.getId());
        complianceMappingService.cancelReservation(legacy.getId());
        assertEquals("DRAFT", versionMapper.selectById(legacy.getId()).getStatus());
        assertNull(versionMapper.selectById(legacy.getId()).getFutureSlot());
    }

    private Long insertAssignedWorkplace(String name) {
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES (?)", name + " customer");
        jdbcTemplate.update("INSERT INTO m_workplace (tenant_id, customer_id, name, organization_unit) "
                + "SELECT 'default', id, ?, '開発部' FROM m_customer WHERE company_name=?", name, name + " customer");
        Long workplaceId = jdbcTemplate.queryForObject("SELECT id FROM m_workplace WHERE name=?", Long.class, name);
        complianceGateAdminService.createAssignment(workplaceId, 1L, java.time.LocalDateTime.now().minusDays(1));
        return workplaceId;
    }

    private ComplianceMappingVersion reviewed(String code, String mappingVersion, LocalDate from) {
        ComplianceMappingVersion version = complianceMappingService.create(code, mappingVersion, from, null, allSources());
        setupPolicy(version.getId());
        complianceMappingService.transition(version.getId(), "PROVISIONAL_REVIEWED");
        setupExternalReviewGate(version.getId());
        return version;
    }

    private ComplianceMappingVersion activate(ComplianceMappingVersion version, Long workplaceId) {
        Long[] evidence = insertEvidenceVersion();
        return complianceMappingService.transition(version.getId(), "ACTIVE", complianceApprovalService.approve(
                version.getId(), workplaceId, "確認", evidence[0], evidence[1]).getId());
    }

    private void assertPromoteRejected(Long mappingId, String messageKey) {
        jdbcTemplate.update("UPDATE m_compliance_mapping_version SET future_slot=1 WHERE id=?", mappingId);
        assertEquals(messageKey, assertThrows(com.ses.common.exception.BusinessException.class,
                () -> complianceMappingService.promoteFutureToActive(mappingId)).getMessageKey());
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM m_compliance_mapping_version "
                + "WHERE id=? AND status='ACTIVE'", Integer.class, mappingId));
    }

    @Test
    void promoteFutureToActiveは単一のoperationIdとcorrelationIdを記録しhash不一致時に拒否する() {
        jdbcTemplate.update("INSERT INTO m_customer (company_name) VALUES ('uuid customer')");
        Long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name='uuid customer'", Long.class);
        jdbcTemplate.update("INSERT INTO m_workplace (tenant_id, customer_id, name, organization_unit) "
                + "VALUES ('default', ?, 'uuid workplace', '開発部')", customerId);
        Long workplaceId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_workplace WHERE name='uuid workplace'", Long.class);
        jdbcTemplate.update("INSERT INTO t_compliance_responsible_assignment "
                + "(tenant_id, workplace_id, user_id, role_code, effective_from, active_slot, assigned_by) "
                + "VALUES ('default', ?, 1, 'COMPLIANCE_RESPONSIBLE', '2026-08-01 00:00:00.000000', 1, 1)",
                workplaceId);

        // Version 1 (現在版)
        ComplianceMappingVersion v1 = complianceMappingService.create(
                "G2-MAPPING-UUID", "MAPPING-2026-07-UUID1",
                currentFrom(), currentTo(), allSources());
        setupPolicy(v1.getId());
        complianceMappingService.transition(v1.getId(), "PROVISIONAL_REVIEWED");
        ComplianceMappingApprovalEvent app1 = complianceApprovalService.approve(v1.getId(), workplaceId, "v1確認", insertEvidenceVersion()[0], insertEvidenceVersion()[1]);
        setupExternalReviewGate(v1.getId());
        complianceMappingService.transition(v1.getId(), "ACTIVE", app1.getId());

        // Version 2 (future候補)
        ComplianceMappingVersion v2 = complianceMappingService.create(
                "G2-MAPPING-UUID", "MAPPING-2026-10-UUID2",
                nextFrom(), nextTo(), allSources());
        setupPolicy(v2.getId());
        complianceMappingService.transition(v2.getId(), "PROVISIONAL_REVIEWED");
        ComplianceMappingApprovalEvent app2 = complianceApprovalService.approve(v2.getId(), workplaceId, "v2確認", insertEvidenceVersion()[0], insertEvidenceVersion()[1]);
        setupExternalReviewGate(v2.getId());
        complianceMappingService.transition(v2.getId(), "ACTIVE", app2.getId());

        // Promote昇格
        complianceMappingService.promoteFutureToActive(v2.getId());

        // status eventのoperation_id, correlation_idを取得
        List<java.util.Map<String, Object>> events = jdbcTemplate.queryForList(
                "SELECT operation_id, correlation_id FROM t_compliance_mapping_status_event WHERE mapping_id IN (?, ?) ORDER BY id DESC LIMIT 2",
                v1.getId(), v2.getId());
        assertEquals(2, events.size());
        assertEquals(events.get(0).get("operation_id"), events.get(1).get("operation_id"), "旧SUPERSEDEDと新ACTIVEでoperation_idが一致");
        assertEquals(events.get(0).get("correlation_id"), events.get(1).get("correlation_id"), "旧SUPERSEDEDと新ACTIVEでcorrelation_idが一致");
    }

    /**
     * §4-3（P0-FIX-3）: policyは各group最低1type必須のため、group作成と同時にtypeを追加する。
     */
    private void setupPolicy(Long mappingId) {
        com.ses.entity.ComplianceMappingReviewRequirementGroup group =
                complianceGateAdminService.createRequirementGroup(mappingId, "GRP-1", "グループ1", 1);
        Integer typeCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM m_compliance_external_reviewer_type WHERE type_code='LABOR_CONSULTANT'", Integer.class);
        if (typeCount == null || typeCount == 0) {
            complianceGateAdminService.createReviewerType(
                    "LABOR_CONSULTANT", "社労士", "社会保険労務士", "社労士登録番号", true);
        }
        Long reviewerTypeId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_compliance_external_reviewer_type WHERE type_code='LABOR_CONSULTANT'", Long.class);
        complianceGateAdminService.addRequirementType(group.getId(), reviewerTypeId);
    }

    private List<ComplianceMappingSourceInput> allSources() {
        return List.of(
                source("SRC-C", "https://jsite.mhlw.go.jp/hokkaido-roudoukyoku/content/contents/002722622.pdf", "2026-07"),
                source("SRC-E", "https://jsite.mhlw.go.jp/hokkaido-roudoukyoku/content/contents/002722631.pdf", "2026-07"),
                source("SRC-N", "https://jsite.mhlw.go.jp/hokkaido-roudoukyoku/content/contents/002722633.pdf", "2026-07"),
                source("SRC-L", "https://jsite.mhlw.go.jp/hokkaido-roudoukyoku/content/contents/002722641.pdf", "2026-07"),
                source("SRC-INDEX", "https://jsite.mhlw.go.jp/hokkaido-roudoukyoku/hourei_seido_tetsuzuki/roudousha_haken/newpage_00448.html", "2026-07"));
    }

    /**
     * §3.2 event順序のテストセットアップ: SUBMITTED review → verification（IDENTITY/AUTHORSHIP）→ APPROVED adoption。
     * review/verification/adoption eventを直接INSERTし、gate採用条件（§3.2 K3）を満たすfixtureを作る。
     */
    private void setupExternalReviewGate(Long mappingId) {
        com.ses.test.ComplianceAdoptionFixture.adopt(jdbcTemplate, mappingId);
    }

    /** P0-5: exact CLEAN evidence versionを作成し{documentId, versionId}を返す（既存なら再利用）。 */
    private Long[] insertEvidenceVersion() {
        Long existing = jdbcTemplate.query(
                "SELECT id FROM t_document_version WHERE business_key = 'mapping-approval-ev'",
                rs -> rs.next() ? rs.getLong(1) : null);
        if (existing != null) {
            return new Long[]{910002L, existing};
        }
        String sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        // 根拠文書は親文書と版の組で存在する（#1439で親文書の種別も確かめる）。
        jdbcTemplate.update("INSERT INTO t_document "
                + "(id, tenant_id, document_type, title, direction, status) "
                + "VALUES (910002, 'default', 'OTHER', 'evidence', 'INTERNAL', 'DRAFT')");
        jdbcTemplate.update("INSERT INTO t_document_version "
                + "(tenant_id, document_id, version_no, storage_key, original_name, content_type, "
                + "size_bytes, sha256, source_type, business_key, version_discriminator, scan_status, created_by) "
                + "VALUES ('default', 910002, 1, 'ev/k', 'mapping-ev.pdf', 'application/pdf', 10, ?, "
                + "'UPLOAD', 'mapping-approval-ev', '1', 'CLEAN', 1)", sha);
        Long versionId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_document_version WHERE business_key = 'mapping-approval-ev'", Long.class);
        return new Long[]{910002L, versionId};
    }

    private ComplianceMappingSourceInput source(String code, String url, String version) {
        ComplianceMappingSourceInput input = new ComplianceMappingSourceInput();
        input.setSourceCode(code);
        input.setSourceUrl(url);
        input.setSourceVersion(version);
        input.setConfirmedOn(testAsOf().minusDays(1));
        input.setEffectiveFrom(currentFrom());
        input.setEffectiveTo(currentTo());
        return input;
    }
}
