package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.HealthCheckup;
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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
    void 未指名者はserviceでも拒否される() {
        authenticate(9007L, "管理者");
        BusinessException denied = assertThrows(BusinessException.class, () -> healthService.workers(null));
        assertEquals(403, denied.getCode());
        authenticate(9002L, "HR");
        assertThrows(BusinessException.class, () -> healthService.stressRounds());
    }
}
