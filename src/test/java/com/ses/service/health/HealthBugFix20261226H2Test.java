package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.DoctorInterview;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 結合テストR6 健康保存APIの状態跳躍・付け替え（#1438）の回帰。
 * 架空の名前・日付だけを使う。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class HealthBugFix20261226H2Test {

    @Autowired
    private HealthServiceImpl healthService;
    @Autowired
    private UserPermissionGroupMapper userPermissionGroupMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbc;

    private int sequence;

    @BeforeEach
    void setUp() {
        SysUser officer = insertUser("bug1438-officer", "HR");
        for (Long groupId : List.of(7L, 8L)) {
            UserPermissionGroup assignment = new UserPermissionGroup();
            assignment.setTenantId("default");
            assignment.setUserId(officer.getId());
            assignment.setGroupId(groupId);
            userPermissionGroupMapper.insert(assignment);
        }
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new LoginUser(officer, List.of()), null,
                        List.of(new SimpleGrantedAuthority("ROLE_HR"))));
        HealthPolicy policy = new HealthPolicy();
        policy.setVersionLabel("v1");
        policy.setDecidedOn(LocalDate.now().minusDays(30));
        policy.setNotifiedOn(LocalDate.now().minusDays(20));
        healthService.savePolicy(policy, null);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private SysUser insertUser(String username, String role) {
        SysUser user = new SysUser();
        user.setUsername(username + "-" + (++sequence));
        user.setPassword("x");
        user.setRealName(username);
        user.setRole(role);
        user.setTenantId("default");
        user.setStatus(1);
        sysUserMapper.insert(user);
        return user;
    }

    private LaborWorkplace workplace() {
        LaborWorkplace input = new LaborWorkplace();
        input.setName("架空事業場" + (++sequence));
        input.setConfirmedHeadcount(60);
        return healthService.saveWorkplace(input);
    }

    private HealthWorker worker(LaborWorkplace workplace) {
        HealthWorker worker = new HealthWorker();
        worker.setUserId(insertUser("bug1438-worker", "営業").getId());
        worker.setWorkplaceId(workplace.getId());
        worker.setBirthDate(LocalDate.of(1990, 4, 1));
        worker.setHireDate(LocalDate.of(2024, 4, 1));
        worker.setWeeklyScheduledMinutes(2400);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        return healthService.saveWorker(worker);
    }

    private HealthCheckup checkup(HealthWorker worker, LaborWorkplace workplace, String status) {
        HealthCheckup checkup = new HealthCheckup();
        checkup.setWorkerId(worker.getId());
        checkup.setWorkplaceId(workplace.getId());
        checkup.setCheckupType("PERIODIC");
        checkup.setFiscalYear(2026);
        checkup.setStatus(status);
        return checkup;
    }

    /** 手順がそろった実施回（状態は呼び出し側で付ける）。 */
    private StressCheckRound round(LaborWorkplace workplace, int fiscalYear) {
        StressCheckRound round = new StressCheckRound();
        round.setWorkplaceId(workplace.getId());
        round.setFiscalYear(fiscalYear);
        round.setPolicyNotifiedDate(LocalDate.of(2026, 4, 1));
        round.setOpinionHeardDate(LocalDate.of(2026, 4, 5));
        round.setOpinionMethod("衛生委員会");
        round.setRuleNotifiedDate(LocalDate.of(2026, 4, 10));
        round.setVendorName("委託先");
        round.setImplementerName("実施者");
        round.setImplementerQualification("医師");
        return round;
    }

    @Test
    void ストレス回は新規で終了や実施中にできず報告提出日も本文から入らない() {
        LaborWorkplace workplace = workplace();

        // 再現手順1: 手順未了の回を最初から終了・報告提出済みにできない。
        StressCheckRound finished = new StressCheckRound();
        finished.setWorkplaceId(workplace.getId());
        finished.setFiscalYear(2030);
        finished.setStatus("FINISHED");
        finished.setReportSubmittedDate(LocalDate.of(2026, 1, 1));
        BusinessException jump = assertThrows(BusinessException.class,
                () -> healthService.saveStressRound(finished, null));
        assertEquals(400, jump.getCode());
        assertEquals("error.health.stressStatusTransitionInvalid", jump.getMessageKey());

        // 手順がそろっていても、新規は計画中から始める（実施中へ跳べない）。
        StressCheckRound inProgress = round(workplace, 2030);
        inProgress.setStatus("IN_PROGRESS");
        BusinessException skip = assertThrows(BusinessException.class,
                () -> healthService.saveStressRound(inProgress, null));
        assertEquals("error.health.stressStatusTransitionInvalid", skip.getMessageKey());

        // 決まりに無い語も保存しない。
        StressCheckRound done = round(workplace, 2030);
        done.setStatus("DONE");
        BusinessException invalid = assertThrows(BusinessException.class,
                () -> healthService.saveStressRound(done, null));
        assertEquals("error.health.stressStatusInvalid", invalid.getMessageKey());

        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_stress_check_round WHERE workplace_id = ?",
                Integer.class, workplace.getId()));

        // 計画中の新規保存では、本文の報告提出日・終了日は受け取らない。
        StressCheckRound planning = round(workplace, 2030);
        planning.setStatus("PLANNING");
        planning.setReportSubmittedDate(LocalDate.of(2026, 1, 1));
        planning.setFinishedDate(LocalDate.of(2026, 1, 2));
        StressCheckRound saved = healthService.saveStressRound(planning, null);
        assertEquals("PLANNING", saved.getStatus());
        assertNull(saved.getReportSubmittedDate());
        assertNull(saved.getFinishedDate());
        assertNull(healthService.requireRound(saved.getId()).getReportSubmittedDate());
    }

    @Test
    void ストレス回は順番にだけ進み終了日と報告提出日はサーバーが決める() {
        LaborWorkplace workplace = workplace();
        StressCheckRound saved = healthService.saveStressRound(round(workplace, 2026), null);
        assertEquals("PLANNING", saved.getStatus());

        // 計画中から終了へは跳べない。
        saved.setStatus("FINISHED");
        StressCheckRound jumpInput = saved;
        BusinessException jump = assertThrows(BusinessException.class,
                () -> healthService.saveStressRound(jumpInput, null));
        assertEquals("error.health.stressStatusTransitionInvalid", jump.getMessageKey());
        assertEquals("PLANNING", healthService.requireRound(saved.getId()).getStatus());

        // 計画中→実施中は手順がそろっていれば進める。
        saved = healthService.requireRound(saved.getId());
        saved.setStatus("IN_PROGRESS");
        saved = healthService.saveStressRound(saved, null);
        assertEquals("IN_PROGRESS", saved.getStatus());
        assertNull(saved.getFinishedDate());

        // 実施中のまま手順を空に戻す保存は止める。
        saved.setVendorName(null);
        StressCheckRound stepsInput = saved;
        BusinessException steps = assertThrows(BusinessException.class,
                () -> healthService.saveStressRound(stepsInput, null));
        assertEquals("error.health.stressStepsIncomplete", steps.getMessageKey());

        // 実施中→終了。本文の報告提出日・終了日は受け取らず、終了日は当日になる。
        saved = healthService.requireRound(saved.getId());
        saved.setStatus("FINISHED");
        saved.setReportSubmittedDate(LocalDate.of(2026, 1, 1));
        saved.setFinishedDate(LocalDate.of(2020, 1, 1));
        saved = healthService.saveStressRound(saved, null);
        assertEquals("FINISHED", saved.getStatus());
        assertEquals(LocalDate.now(), saved.getFinishedDate());
        assertNull(saved.getReportSubmittedDate());

        // 専用経路で記録した報告提出日は、通常の保存で書き換えられない。
        healthService.recordStressReportSubmitted(saved.getId(), LocalDate.of(2026, 6, 30));
        saved = healthService.requireRound(saved.getId());
        saved.setVendorName("別の委託先");
        saved.setReportSubmittedDate(LocalDate.of(2026, 1, 1));
        saved = healthService.saveStressRound(saved, null);
        assertEquals(LocalDate.of(2026, 6, 30), saved.getReportSubmittedDate());
        assertEquals(LocalDate.now(), saved.getFinishedDate());

        // 終了から実施中・計画中へは戻れない。
        saved.setStatus("IN_PROGRESS");
        StressCheckRound backInput = saved;
        BusinessException back = assertThrows(BusinessException.class,
                () -> healthService.saveStressRound(backInput, null));
        assertEquals("error.health.stressStatusTransitionInvalid", back.getMessageKey());
        assertEquals("FINISHED", healthService.requireRound(saved.getId()).getStatus());
    }

    @Test
    void 健診の状態は正規の語だけを受け付け対象者は付け替えられない() {
        LaborWorkplace workplace = workplace();
        HealthWorker worker = worker(workplace);
        HealthWorker other = worker(workplace);

        // 再現手順2: 決まりに無い語（DONE）で新規登録できない。
        BusinessException invalid = assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(checkup(worker, workplace, "DONE"), null, null));
        assertEquals(400, invalid.getCode());
        assertEquals("error.health.checkupStatusInvalid", invalid.getMessageKey());

        HealthCheckup saved = healthService.saveCheckup(
                checkup(worker, workplace, "BOOKED"), null, null);

        // 更新でも決まりに無い語は受け付けず、既存の状態は変わらない。
        saved.setStatus("DONE");
        BusinessException invalidUpdate = assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(saved, null, null));
        assertEquals("error.health.checkupStatusInvalid", invalidUpdate.getMessageKey());
        assertEquals("BOOKED", healthService.requireCheckup(saved.getId()).getStatus());

        // 再現手順3: 対象者を別の人へ付け替えられない。
        HealthCheckup moved = healthService.requireCheckup(saved.getId());
        moved.setWorkerId(other.getId());
        BusinessException immutable = assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(moved, null, null));
        assertEquals(400, immutable.getCode());
        assertEquals("error.health.workerImmutable", immutable.getMessageKey());
        assertEquals(worker.getId(), healthService.requireCheckup(saved.getId()).getWorkerId());

        // 同じ対象者のままの通常更新は従来どおりできる。
        HealthCheckup edit = healthService.requireCheckup(saved.getId());
        edit.setStatus("TAKEN");
        edit.setTakenDate(LocalDate.of(2026, 6, 1));
        assertEquals("TAKEN", healthService.saveCheckup(edit, null, null).getStatus());
    }

    @Test
    void 面接指導の対象者と集団分析の実施回も付け替えられない() {
        LaborWorkplace workplace = workplace();
        HealthWorker worker = worker(workplace);
        HealthWorker other = worker(workplace);

        DoctorInterview interview = new DoctorInterview();
        interview.setWorkerId(worker.getId());
        DoctorInterview savedInterview = healthService.saveInterview(interview, null);
        savedInterview.setWorkerId(other.getId());
        BusinessException interviewMoved = assertThrows(BusinessException.class,
                () -> healthService.saveInterview(savedInterview, null));
        assertEquals("error.health.workerImmutable", interviewMoved.getMessageKey());
        assertEquals(worker.getId(),
                healthService.requireInterview(savedInterview.getId()).getWorkerId());

        StressCheckRound round = healthService.saveStressRound(round(workplace, 2026), null);
        StressCheckRound otherRound = healthService.saveStressRound(round(workplace, 2027), null);
        StressCheckGroupAnalysis group = new StressCheckGroupAnalysis();
        group.setRoundId(round.getId());
        group.setGroupName("全部門");
        group.setTakenCount(10);
        StressCheckGroupAnalysis savedGroup = healthService.saveGroupAnalysis(group, null);
        savedGroup.setRoundId(otherRound.getId());
        BusinessException groupMoved = assertThrows(BusinessException.class,
                () -> healthService.saveGroupAnalysis(savedGroup, null));
        assertEquals("error.health.groupRoundImmutable", groupMoved.getMessageKey());
        assertEquals(round.getId(), jdbc.queryForObject(
                "SELECT round_id FROM t_stress_check_group_analysis WHERE id = ?",
                Long.class, savedGroup.getId()));
    }
}
