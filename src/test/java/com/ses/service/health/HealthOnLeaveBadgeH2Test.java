package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.health.HealthDtos;
import com.ses.entity.Engineer;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.LifecycleCase;
import com.ses.entity.StressCheckRound;
import com.ses.entity.SysUser;
import com.ses.entity.UserPermissionGroup;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.HealthWorkerMapper;
import com.ses.mapper.LifecycleCaseMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.service.lifecycle.EngineerOnLeaveResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** #1511: 健康管理の対象者・健診の下見・ストレスチェックの対象者に休職中の印が出て、対象の判定は変わらない。 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class HealthOnLeaveBadgeH2Test {

    private static final String REASON = "休職の理由は出さない";

    @Autowired
    private HealthServiceImpl healthService;
    @Autowired
    private EngineerMapper engineerMapper;
    @Autowired
    private HealthWorkerMapper healthWorkerMapper;
    @Autowired
    private LifecycleCaseMapper lifecycleCaseMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private UserPermissionGroupMapper userPermissionGroupMapper;
    @MockitoSpyBean
    private EngineerOnLeaveResolver engineerOnLeaveResolver;

    private Long workplaceId;

    @BeforeEach
    void setUp() {
        login("HR", 7L, 8L);
        LaborWorkplace workplace = new LaborWorkplace();
        workplace.setName("休職確認事業場");
        workplace.setConfirmedHeadcount(60);
        workplace.setHeadcountConfirmedOn(LocalDate.now());
        workplaceId = healthService.saveWorkplace(workplace).getId();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 休職中の人にだけ印が出て対象からは外れず復職で消える() {
        HealthWorker onLeave = worker(engineer());
        HealthWorker future = worker(engineer());
        HealthWorker noEngineer = worker(null);
        List<String> before = eligibility();
        lifecycle(onLeave, "LEAVE", LocalDate.now().minusDays(1));
        lifecycle(future, "LEAVE", LocalDate.now().plusDays(1));

        assertThat(marked()).containsExactly(onLeave.getId());
        assertThat(eligibility()).as("対象・対象外の判定は変わらない").isEqualTo(before);
        HealthDtos.PlanPreview preview = healthService.checkupPlanPreview(workplaceId, "PERIODIC", 2026);
        assertThat(preview.targets()).extracting(v -> v.worker().getId())
                .contains(onLeave.getId(), future.getId(), noEngineer.getId());
        assertThat(previewMarked(preview.targets())).containsExactly(onLeave.getId());
        // 対象外の欄でも同じ印が出る（特定業務の印が無いので全員が対象外）
        HealthDtos.PlanPreview specific = healthService.checkupPlanPreview(workplaceId, "SPECIFIC", 2026);
        assertThat(previewMarked(specific.excluded())).containsExactly(onLeave.getId());
        assertThat(healthService.workerDetail(onLeave.getId()).onLeave()).isTrue();

        lifecycle(onLeave, "REINSTATEMENT", LocalDate.now());
        assertThat(marked()).isEmpty();
    }

    @Test
    void ストレスチェックの対象者にも印が出て確定する人数は変わらず理由は返さない() throws Exception {
        HealthWorker onLeave = worker(engineer());
        HealthWorker active = worker(engineer());
        lifecycle(onLeave, "LEAVE", LocalDate.now());
        StressCheckRound round = new StressCheckRound();
        round.setWorkplaceId(workplaceId);
        round.setFiscalYear(2026);
        round.setStatus("PLANNING");
        Long roundId = healthService.saveStressRound(round, null).getId();
        assertThat(healthService.confirmStressTargets(roundId)).isEqualTo(2);

        HealthDtos.StressRoundView view = healthService.stressRoundDetail(roundId);
        assertThat(view.targets()).extracting("workerId").contains(onLeave.getId(), active.getId());
        assertThat(view.onLeaveWorkerIds()).containsExactly(onLeave.getId());

        var json = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        assertThat(json.writeValueAsString(view)).doesNotContain(REASON);
        assertThat(json.writeValueAsString(healthService.workers(workplaceId))).doesNotContain(REASON);
    }

    @Test
    void 人数が増えても休職の判定は1回だけ読む() {
        for (int i = 0; i < 5; i++) {
            lifecycle(worker(engineer()), "LEAVE", LocalDate.now());
        }
        clearInvocations(engineerOnLeaveResolver);
        assertThat(marked()).hasSize(5);
        verify(engineerOnLeaveResolver, times(1)).onLeaveEngineerIds(any(), any());
    }

    @Test
    void 担当でない人は今までどおり開けない() {
        for (String role : List.of("管理者", "営業", "HR", "マネージャー", "要員")) {
            login(role);
            for (org.junit.jupiter.api.function.Executable open : List.<org.junit.jupiter.api.function.Executable>of(
                    () -> healthService.workers(workplaceId),
                    () -> healthService.checkupPlanPreview(workplaceId, "PERIODIC", 2026),
                    () -> healthService.stressRoundDetail(1L))) {
                assertThat(assertThrows(BusinessException.class, open).getCode()).as(role).isEqualTo(403);
            }
        }
    }

    private List<Long> marked() {
        return healthService.workers(workplaceId).stream().filter(HealthDtos.WorkerView::onLeave)
                .map(v -> v.worker().getId()).toList();
    }

    private static List<Long> previewMarked(List<HealthDtos.WorkerView> views) {
        return views.stream().filter(HealthDtos.WorkerView::onLeave).map(v -> v.worker().getId()).toList();
    }

    private List<String> eligibility() {
        return healthService.workers(workplaceId).stream().flatMap(v -> Stream.of(v.checkupEligibility(),
                v.checkupReason(), v.stressEligibility(), v.stressReason(), v.specificEligibility())).toList();
    }

    private Long engineer() {
        Engineer engineer = Engineer.builder().tenantId("default").fullName("休職確認-" + System.nanoTime())
                .employmentType("正社員").status("Bench").build();
        engineerMapper.insert(engineer);
        return engineer.getId();
    }

    private HealthWorker worker(Long engineerId) {
        HealthWorker worker = new HealthWorker();
        worker.setTenantId("default");
        worker.setEngineerId(engineerId);
        if (engineerId == null) {
            worker.setUserId(insertUser("HR").getId());
        }
        worker.setDisplayName("対象者-" + System.nanoTime());
        worker.setWorkerType(engineerId == null ? "USER" : "ENGINEER");
        worker.setWorkplaceId(workplaceId);
        worker.setHireDate(LocalDate.of(2024, 4, 1));
        worker.setWeeklyScheduledMinutes(2400);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        healthWorkerMapper.insert(worker);
        return worker;
    }

    private void lifecycle(HealthWorker worker, String type, LocalDate anchorDate) {
        LifecycleCase lifecycleCase = new LifecycleCase();
        lifecycleCase.setTenantId("default");
        lifecycleCase.setCaseNo("LC-1511-" + System.nanoTime());
        lifecycleCase.setLifecycleType(type);
        lifecycleCase.setEngineerId(worker.getEngineerId());
        lifecycleCase.setTemplateId(1L);
        lifecycleCase.setTemplateVersion(1);
        lifecycleCase.setAnchorDate(anchorDate);
        lifecycleCase.setEngineerSnapshotJson("{}");
        lifecycleCase.setStatus("COMPLETED");
        lifecycleCase.setTitle(REASON);
        lifecycleCase.setRemarks(REASON);
        lifecycleCase.setApplicantUserId(1L);
        lifecycleCaseMapper.insert(lifecycleCase);
    }

    private void login(String role, Long... groupIds) {
        SysUser user = insertUser(role);
        for (Long groupId : groupIds) {
            UserPermissionGroup assignment = new UserPermissionGroup();
            assignment.setTenantId("default");
            assignment.setUserId(user.getId());
            assignment.setGroupId(groupId);
            userPermissionGroupMapper.insert(assignment);
        }
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new LoginUser(user, List.of()), null, List.of()));
    }

    private SysUser insertUser(String role) {
        SysUser user = SysUser.builder().username("issue1511-" + System.nanoTime()).password("x").realName("確認")
                .role(role).tenantId("default").status(1).build();
        sysUserMapper.insert(user);
        return user;
    }
}
