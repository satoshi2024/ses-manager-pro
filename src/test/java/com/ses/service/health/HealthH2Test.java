package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.DoctorInterview;
import com.ses.entity.HealthCheckup;
import com.ses.entity.HealthCheckupItemResult;
import com.ses.entity.HealthPolicy;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.StressCheckGroupAnalysis;
import com.ses.entity.StressCheckRound;
import com.ses.entity.SysUser;
import com.ses.entity.UserPermissionGroup;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.service.security.AuthorizationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 健康管理のH2統合（#1260〜#1263）。seedの指名group（7=health-officer、8=stress-check-operator）と
 * 標準groupの割当で、未指名の管理者・HRが見られないことと、担当者の基本の流れを確かめる。
 * 実在の個人・健康情報は使わない。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class HealthH2Test {

    @Autowired
    private AuthorizationService authorizationService;
    @Autowired
    private HealthServiceImpl healthService;
    @Autowired
    private UserPermissionGroupMapper userPermissionGroupMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbc;

    /**
     * seedの割当先（9001=営業、9002=HR、9007=管理者）は sys_user 行が無いと
     * 「有効な担当者」として数えられず（groupMemberIds の JOIN）、閲覧権の付与先としても
     * 見つからない。実在の利用者と同じく行を用意する。
     */
    @BeforeEach
    void seedUsers() {
        for (Object[] user : new Object[][]{{9001L, "営業"}, {9002L, "HR"}, {9007L, "管理者"}}) {
            jdbc.update("INSERT INTO sys_user (id, tenant_id, username, password, real_name, role, status) "
                            + "SELECT ?, 'default', ?, 'x', ?, ?, 1 "
                            + "WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE id = ?)",
                    user[0], "health-test-" + user[0], "health-test-" + user[0], user[1], user[0]);
        }
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private Authentication authenticate(Long id, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername("health-test-" + id);
        user.setRole(role);
        user.setTenantId("default");
        Authentication authentication =
                new UsernamePasswordAuthenticationToken(new LoginUser(user, List.of()), null, List.of());
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return authentication;
    }

    private void assign(Long userId, Long groupId) {
        UserPermissionGroup assignment = new UserPermissionGroup();
        assignment.setTenantId("default");
        assignment.setUserId(userId);
        assignment.setGroupId(groupId);
        userPermissionGroupMapper.insert(assignment);
    }

    private SysUser insertUser(String username, String role) {
        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPassword("x");
        user.setRealName(username);
        user.setRole(role);
        user.setTenantId("default");
        user.setStatus(1);
        sysUserMapper.insert(user);
        return user;
    }

    @Test
    void 未指名の管理者とHRは見られず_指名者だけが開く() {
        // 9007=管理者(role-admin)、9002=HR(role-hr)。どちらも健康groupは無い。
        for (String action : List.of("health-worker.view", "health-check.view",
                "doctor-interview.view", "stress-check.view")) {
            assertFalse(authorizationService.isAllowed(authenticate(9007L, "管理者"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9002L, "HR"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9003L, "マネージャー"), action), action);
            assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"), action), action);
        }
        // HRに health-officer を足すと健診・面接は開くが、ストレスは開かない。
        assign(9002L, 7L);
        assertTrue(authorizationService.isAllowed(authenticate(9002L, "HR"), "health-check.view"));
        assertTrue(authorizationService.isAllowed(authenticate(9002L, "HR"), "doctor-interview.view"));
        assertFalse(authorizationService.isAllowed(authenticate(9002L, "HR"), "stress-check.view"));
        // 営業に stress-check-operator を足すとストレスだけ開く。
        assign(9001L, 8L);
        assertTrue(authorizationService.isAllowed(authenticate(9001L, "営業"), "stress-check.view"));
        assertFalse(authorizationService.isAllowed(authenticate(9001L, "営業"), "health-check.view"));
        // 標準の操作は従来どおり。
        assertTrue(authorizationService.isAllowed(authenticate(9001L, "営業"), "proposal.view"));
    }

    @Test
    void 担当者の流れ_事業場_対象者_規程gate_計画_結果() {
        assign(9002L, 7L);
        authenticate(9002L, "HR");

        LaborWorkplace workplace = new LaborWorkplace();
        workplace.setName("本社事業場");
        workplace.setConfirmedHeadcount(60);
        workplace.setHeadcountConfirmedOn(LocalDate.now());
        workplace = healthService.saveWorkplace(workplace);

        SysUser workerUser = insertUser("health-worker-user", "営業");
        HealthWorker worker = new HealthWorker();
        worker.setUserId(workerUser.getId());
        worker.setWorkplaceId(workplace.getId());
        worker.setBirthDate(LocalDate.of(1990, 4, 1));
        worker.setHireDate(LocalDate.of(2024, 4, 1));
        worker.setWeeklyScheduledMinutes(2400);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        worker = healthService.saveWorker(worker);
        assertEquals("ELIGIBLE", healthService.workerView(worker).checkupEligibility());

        // 規程が無い間、結果は登録できない。予定（未予約）は作れる。
        int created = healthService.createCheckupPlan(workplace.getId(), 2026, "PERIODIC");
        assertEquals(1, created);
        // 同じ計画をもう一度作っても増えない。
        assertEquals(0, healthService.createCheckupPlan(workplace.getId(), 2026, "PERIODIC"));

        HealthCheckup checkup = healthService.checkups(workplace.getId(), 2026, null).checkups().get(0).checkup();
        checkup.setStatus("TAKEN");
        checkup.setTakenDate(LocalDate.of(2026, 6, 1));
        checkup.setFindingFlag(0);
        BusinessException blocked = assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(checkup, null, null));
        assertEquals("error.health.policyRequired", blocked.getMessageKey());

        HealthPolicy policy = new HealthPolicy();
        policy.setVersionLabel("v1");
        policy.setDecidedOn(LocalDate.of(2026, 4, 1));
        policy.setNotifiedOn(LocalDate.of(2026, 4, 10));
        healthService.savePolicy(policy, null);

        checkup.setStatus("COMPLETED");
        // 本人への結果通知日が無いと完了できない。
        BusinessException noNotice = assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(checkup, null, null));
        assertEquals("error.health.notifiedDateRequired", noNotice.getMessageKey());

        checkup.setNotifiedDate(LocalDate.of(2026, 6, 20));
        HealthCheckup saved = healthService.saveCheckup(checkup, null, null);
        assertEquals("COMPLETED", saved.getStatus());

        // 報告集計（50人以上の事業場）。
        var report = healthService.checkupReport(workplace.getId(), 2026);
        assertTrue(report.reportRequired());
        assertEquals(1, report.takenCount());
    }

    @Test
    void ストレスチェック_手順gateと集団分析10人とCSV拒否() {
        assign(9001L, 8L);
        assign(9002L, 7L);
        authenticate(9002L, "HR");
        LaborWorkplace workplace = new LaborWorkplace();
        workplace.setName("支社事業場");
        workplace.setConfirmedHeadcount(60);
        workplace.setHeadcountConfirmedOn(LocalDate.now());
        workplace = healthService.saveWorkplace(workplace);
        SysUser workerUser = insertUser("stress-worker-user", "営業");
        HealthWorker worker = new HealthWorker();
        worker.setUserId(workerUser.getId());
        worker.setWorkplaceId(workplace.getId());
        worker.setHireDate(LocalDate.of(2024, 4, 1));
        worker.setWeeklyScheduledMinutes(2400);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        worker = healthService.saveWorker(worker);

        authenticate(9001L, "営業");
        StressCheckRound round = new StressCheckRound();
        round.setWorkplaceId(workplace.getId());
        round.setFiscalYear(2026);
        round.setStatus("IN_PROGRESS");
        // 手順（方針周知・意見聴取・規程周知・委託先・実施者）が未了なら開始できない。
        StressCheckRound blockedRound = round;
        BusinessException blocked = assertThrows(BusinessException.class,
                () -> healthService.saveStressRound(blockedRound, null));
        assertEquals("error.health.stressStepsIncomplete", blocked.getMessageKey());

        round.setStatus("PLANNING");
        round.setPolicyNotifiedDate(LocalDate.of(2026, 4, 1));
        round.setOpinionHeardDate(LocalDate.of(2026, 4, 5));
        round.setOpinionMethod("衛生委員会");
        round.setRuleNotifiedDate(LocalDate.of(2026, 4, 10));
        round.setVendorName("委託先");
        round.setImplementerName("実施者");
        round.setImplementerQualification("医師");
        round = healthService.saveStressRound(round, null);
        round.setStatus("IN_PROGRESS");
        round = healthService.saveStressRound(round, null);

        assertEquals(1, healthService.confirmStressTargets(round.getId()));
        // 点数の列があるCSVは全体を拒む。
        String badCsv = "worker_id,taken,score\n" + worker.getId() + ",1,42\n";
        Long roundId = round.getId();
        assertThrows(BusinessException.class, () -> healthService.importStressCsv(roundId, badCsv));
        String goodCsv = "worker_id,taken,taken_date\n" + worker.getId() + ",1,2026-06-01\n";
        assertEquals(1, healthService.importStressCsv(round.getId(), goodCsv).imported());

        // 集団分析は9人では登録できず、10人でできる。
        StressCheckGroupAnalysis group = new StressCheckGroupAnalysis();
        group.setRoundId(round.getId());
        group.setGroupName("全部門");
        group.setTakenCount(9);
        BusinessException tooSmall = assertThrows(BusinessException.class,
                () -> healthService.saveGroupAnalysis(group, null));
        assertEquals("error.health.groupTooSmall", tooSmall.getMessageKey());
        group.setTakenCount(10);
        healthService.saveGroupAnalysis(group, null);
    }

    @Test
    void 文書番号は画面から受け取らず_自己grantを断り_種類違いの文書を開けない() {
        assign(9002L, 7L);
        assign(9001L, 8L);
        authenticate(9002L, "HR");
        LaborWorkplace workplace = new LaborWorkplace();
        workplace.setName("文書事業場");
        workplace.setConfirmedHeadcount(60);
        workplace = healthService.saveWorkplace(workplace);
        SysUser workerUser = insertUser("doc-worker-user", "営業");
        HealthWorker worker = new HealthWorker();
        worker.setUserId(workerUser.getId());
        worker.setWorkplaceId(workplace.getId());
        worker.setHireDate(LocalDate.of(2024, 4, 1));
        worker.setWeeklyScheduledMinutes(2400);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        worker.setPriorCheckupDate(LocalDate.of(2025, 6, 1));
        worker = healthService.saveWorker(worker);
        // 前回健診日は空に戻せる（中3）。
        worker.setPriorCheckupDate(null);
        healthService.saveWorker(worker);
        assertNull(healthService.requireWorker(worker.getId()).getPriorCheckupDate());

        // 規程が無くても、受診予定日と空の項目だけなら保存できる（中2）。
        // 画面から送った文書番号は保存されない（高4）。
        HealthCheckup checkup = new HealthCheckup();
        checkup.setWorkerId(worker.getId());
        checkup.setCheckupType("PERIODIC");
        checkup.setFiscalYear(2026);
        checkup.setStatus("BOOKED");
        checkup.setAppointmentDate(LocalDate.of(2026, 7, 1));
        checkup.setDocumentId(999999L);
        checkup.setSubmittedDocumentId(888888L);
        HealthCheckupItemResult blankItem = new HealthCheckupItemResult();
        blankItem.setItemCode("HISTORY");
        HealthCheckup savedCheckup = healthService.saveCheckup(checkup, List.of(blankItem), null);
        assertNull(savedCheckup.getDocumentId());
        assertNull(savedCheckup.getSubmittedDocumentId());
        assertEquals(LocalDate.of(2026, 7, 1),
                healthService.requireCheckup(savedCheckup.getId()).getAppointmentDate());
        // 予約日も空に戻せる（中3）。
        savedCheckup.setAppointmentDate(null);
        healthService.saveCheckup(savedCheckup, null, null);
        assertNull(healthService.requireCheckup(savedCheckup.getId()).getAppointmentDate());

        // 面接指導の文書番号も画面から受け取らず、医師名は空に戻せる。
        DoctorInterview interview = new DoctorInterview();
        interview.setWorkerId(worker.getId());
        interview.setStatus("SCHEDULED");
        interview.setDoctorName("医師A");
        interview.setDocumentId(777777L);
        DoctorInterview savedInterview = healthService.saveInterview(interview, null);
        assertNull(savedInterview.getDocumentId());
        savedInterview.setDoctorName(null);
        healthService.saveInterview(savedInterview, null);
        assertNull(healthService.requireInterview(savedInterview.getId()).getDoctorName());

        // ストレスチェック担当者: 規程文書・集団分析文書の番号も受け取らない。
        authenticate(9001L, "営業");
        StressCheckRound round = new StressCheckRound();
        round.setWorkplaceId(workplace.getId());
        round.setFiscalYear(2026);
        round.setVendorName("委託先");
        round.setRuleDocumentId(666666L);
        round = healthService.saveStressRound(round, null);
        assertNull(round.getRuleDocumentId());
        round.setVendorName(null);
        healthService.saveStressRound(round, null);
        assertNull(healthService.requireRound(round.getId()).getVendorName());

        StressCheckGroupAnalysis group = new StressCheckGroupAnalysis();
        group.setRoundId(round.getId());
        group.setGroupName("全部門");
        group.setTakenCount(10);
        group.setDocumentId(555555L);
        group = healthService.saveGroupAnalysis(group, null);
        assertNull(group.getDocumentId());

        // 自分自身への閲覧権付与は403。他人へは付けられる。
        Long groupId = group.getId();
        BusinessException selfGrant = assertThrows(BusinessException.class,
                () -> healthService.grantGroupViewer(groupId, 9001L, LocalDate.now().plusDays(30)));
        assertEquals(403, selfGrant.getCode());
        healthService.grantGroupViewer(groupId, 9002L, LocalDate.now().plusDays(30));

        // 既存行に健診文書の番号が差し込まれていても、集団分析経由では開けない。
        jdbc.update("INSERT INTO t_document (tenant_id, document_type, title, direction, status) "
                + "VALUES ('default', 'HEALTH_CHECKUP_RECORD', 'x', 'INCOMING', 'CONFIRMED')");
        Long checkupDocumentId = jdbc.queryForObject("SELECT MAX(id) FROM t_document", Long.class);
        jdbc.update("UPDATE t_stress_check_group_analysis SET document_id = ? WHERE id = ?",
                checkupDocumentId, groupId);
        authenticate(9002L, "HR");
        BusinessException wrongType = assertThrows(BusinessException.class,
                () -> healthService.openGroupAnalysisDocument(groupId));
        assertEquals(404, wrongType.getCode());
    }

    @Test
    void 特定業務健診は年度内に2回計画でき_期限切れ通知は繰り返さない() {
        assign(9002L, 7L);
        authenticate(9002L, "HR");
        LaborWorkplace workplace = new LaborWorkplace();
        workplace.setName("特定事業場");
        workplace.setConfirmedHeadcount(60);
        workplace = healthService.saveWorkplace(workplace);
        SysUser workerUser = insertUser("specific-worker-user", "営業");
        HealthWorker worker = new HealthWorker();
        worker.setUserId(workerUser.getId());
        worker.setWorkplaceId(workplace.getId());
        worker.setHireDate(LocalDate.of(2024, 4, 1));
        worker.setWeeklyScheduledMinutes(2400);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        worker.setSpecificWorkFlag(1);
        worker = healthService.saveWorker(worker);

        assertEquals(1, healthService.createCheckupPlan(workplace.getId(), 2026, "SPECIFIC"));
        // 未受診の予定が残る間は2回目を作らない。
        assertEquals(0, healthService.createCheckupPlan(workplace.getId(), 2026, "SPECIFIC"));
        HealthCheckup first = healthService.checkups(workplace.getId(), 2026, null)
                .checkups().get(0).checkup();
        first.setStatus("TAKEN");
        first.setTakenDate(LocalDate.of(2026, 5, 1));
        healthService.saveCheckup(first, null, null);
        // 1回目が受診済みなら年度内に2回目を作れる（中1）。
        assertEquals(1, healthService.createCheckupPlan(workplace.getId(), 2026, "SPECIFIC"));
        assertEquals(2, healthService.checkups(workplace.getId(), 2026, null).checkups().size());
        assertEquals(0, healthService.createCheckupPlan(workplace.getId(), 2026, "SPECIFIC"));

        // 期限切れの担当者通知は、判定を繰り返しても増えない（中5）。
        HealthCheckup second = healthService.checkups(workplace.getId(), 2026, null).checkups()
                .stream().map(v -> v.checkup())
                .filter(c -> !c.getId().equals(first.getId())).findFirst().orElseThrow();
        second.setDueDate(LocalDate.now().minusDays(1));
        healthService.saveCheckup(second, null, null);
        healthService.dispatchNotifications();
        Long afterFirst = jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE ?",
                Long.class, "%health-checkup-officer:" + second.getId() + ":OVERDUE%");
        healthService.dispatchNotifications();
        Long afterSecond = jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key LIKE ?",
                Long.class, "%health-checkup-officer:" + second.getId() + ":OVERDUE%");
        assertTrue(afterFirst > 0, "期限切れ通知が担当者へ届く");
        assertEquals(afterFirst, afterSecond, "同じ期限切れで毎日通知しない");
    }

    @Test
    void 面談希望を繰り返し押しても申込みは増えない() {
        assign(9002L, 7L);
        authenticate(9002L, "HR");
        LaborWorkplace workplace = new LaborWorkplace();
        workplace.setName("希望事業場");
        workplace.setConfirmedHeadcount(60);
        workplace.setHeadcountConfirmedOn(LocalDate.now());
        workplace = healthService.saveWorkplace(workplace);
        SysUser workerUser = insertUser("wish-worker-user", "営業");
        HealthWorker worker = new HealthWorker();
        worker.setUserId(workerUser.getId());
        worker.setWorkplaceId(workplace.getId());
        worker.setHireDate(LocalDate.of(2024, 4, 1));
        worker.setWeeklyScheduledMinutes(2400);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        healthService.saveWorker(worker);

        authenticate(workerUser.getId(), "営業");
        var first = healthService.requestOwnInterview(null, "STRESS_CHECK", null);
        var second = healthService.requestOwnInterview(null, "STRESS_CHECK", null);
        assertEquals(first.getId(), second.getId(), "同じ申出が返る");
        var third = healthService.requestOwnInterview(first.getId(), "STRESS_CHECK", null);
        assertEquals(first.getId(), third.getId());
    }

    @Test
    void 未指名者はserviceでも拒否される() {
        authenticate(9007L, "管理者");
        BusinessException denied = assertThrows(BusinessException.class, () -> healthService.workers(null));
        assertEquals(403, denied.getCode());
        authenticate(9002L, "HR");
        assertThrows(BusinessException.class, () -> healthService.stressRounds());
    }
}
