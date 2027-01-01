package com.ses.service.lifecycle;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.lifecycle.*;
import com.ses.entity.*;
import com.ses.mapper.*;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.test.TenantTestSecurity;
import com.ses.service.lifecycle.impl.LifecycleExceptionApprovalAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:lifecycle-domain-test;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL")
@ActiveProfiles("test")
@Transactional
class LifecycleDomainServiceTest {

    @Autowired
    private LifecycleTemplateService templateService;

    @Autowired
    private LifecycleCaseService caseService;

    @Autowired
    private LifecycleTaskService taskService;

    @Autowired
    private LifecycleDagValidator dagValidator;

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private OrganizationUnitMapper organizationUnitMapper;

    @Autowired
    private UserOrganizationMapper userOrganizationMapper;

    @Autowired
    private EngineerSalesMapper engineerSalesMapper;

    @Autowired
    private EngineerAccountLinkMapper engineerAccountLinkMapper;

    @Autowired
    private LifecycleCaseMapper caseMapper;

    @Autowired
    private LifecycleCaseSequenceMapper caseSequenceMapper;

    @Autowired
    private LifecycleTaskMapper taskMapper;

    @Autowired
    private LifecycleEventMapper eventMapper;

    @Autowired
    private com.ses.mapper.ApprovalRequestMapper approvalRequestMapper;

    @Autowired
    private com.ses.mapper.ApprovalActionMapper approvalActionMapper;

    @Autowired
    private com.ses.mapper.AssetOffboardingWaiverMapper assetOffboardingWaiverMapper;

    @Autowired
    private com.ses.mapper.DocumentMapper documentMapper;

    @Autowired
    private DocumentVersionMapper documentVersionMapper;

    @Autowired
    private LifecycleExceptionApprovalAdapter approvalAdapter;

    @Autowired
    private LifecycleScopeService scopeService;

    @Autowired
    private ObjectMapper objectMapper;

    private Engineer testEngineer;
    private SysUser adminUser;
    private SysUser hrUser;
    private SysUser salesUser;
    private SysUser engineerUser;
    private OrganizationUnit testOrg;

    @BeforeEach
    void setUp() {
        TenantTestSecurity.bindAs("default", "管理者");
        long suffix = System.nanoTime();
        // テスト用組織
        testOrg = OrganizationUnit.builder()
                .tenantId(1L)
                .legalEntityId(1L)
                .code("ORG-TECH-" + suffix)
                .name("開発第1部-" + suffix)
                .type("DEPARTMENT")
                .status("ACTIVE")
                .validFrom(LocalDate.now().minusYears(1))
                .build();
        organizationUnitMapper.insert(testOrg);

        // テスト用ユーザー
        adminUser = SysUser.builder()
                .tenantId("default")
                .username("admin_test_" + suffix)
                .password("pass")
                .realName("管理者一郎")
                .role("管理者")
                .status(1)
                .build();
        sysUserMapper.insert(adminUser);

        hrUser = SysUser.builder()
                .tenantId("default")
                .username("hr_test_" + suffix)
                .password("pass")
                .realName("人事花子")
                .role("HR")
                .status(1)
                .build();
        sysUserMapper.insert(hrUser);

        salesUser = SysUser.builder()
                .tenantId("default")
                .username("sales_test_" + suffix)
                .password("pass")
                .realName("営業次郎")
                .role("営業")
                .status(1)
                .build();
        sysUserMapper.insert(salesUser);

        engineerUser = SysUser.builder()
                .tenantId("default")
                .username("eng_test_" + suffix)
                .password("pass")
                .realName("要員三郎")
                .role("要員")
                .status(1)
                .build();
        sysUserMapper.insert(engineerUser);

        // 組織マネージャー設定
        UserOrganization userOrg = UserOrganization.builder()
                .tenantId("default")
                .userId(adminUser.getId())
                .organizationId(testOrg.getId())
                .managerUserId(adminUser.getId())
                .primaryFlag(1)
                .validFrom(LocalDate.now().minusYears(1))
                .build();
        userOrganizationMapper.insert(userOrg);

        // テスト用エンジニア
        testEngineer = Engineer.builder()
                .tenantId("default")
                .legalEntityId(1L)
                .fullName("要員三郎-" + suffix)
                .status("稼動中")
                .employmentType("正社員")
                .build();
        testEngineer.setOrganizationId(testOrg.getId());
        engineerMapper.insert(testEngineer);

        EngineerAccountLink link = new EngineerAccountLink();
        link.setTenantId("default");
        link.setEngineerId(testEngineer.getId());
        link.setSysUserId(engineerUser.getId());
        engineerAccountLinkMapper.insert(link);

        // 担当営業紐付け
        EngineerSales engSales = EngineerSales.builder()
                .engineerId(testEngineer.getId())
                .salesUserId(salesUser.getId())
                .primaryFlag(1)
                .assignedAt(LocalDate.now().minusMonths(1))
                .build();
        engineerSalesMapper.insert(engSales);
    }

    @AfterEach
    void clearTenant() {
        TenantTestSecurity.clear();
    }

    @Test
    @DisplayName("F2-1: DAG循環依存の検出と拒否（自己依存・循環依存）")
    void testDagCycleDetection() {
        // 正常なDAG
        LifecycleTemplateTaskDto t1 = LifecycleTemplateTaskDto.builder().taskCode("T1").taskName("Task 1").build();
        LifecycleTemplateTaskDto t2 = LifecycleTemplateTaskDto.builder().taskCode("T2").taskName("Task 2").predecessorTaskCodes(List.of("T1")).build();
        LifecycleTemplateTaskDto t3 = LifecycleTemplateTaskDto.builder().taskCode("T3").taskName("Task 3").predecessorTaskCodes(List.of("T2")).build();
        assertDoesNotThrow(() -> dagValidator.validateDtoDag(List.of(t1, t2, t3)));

        // 自己依存 T1 -> T1
        LifecycleTemplateTaskDto selfDep = LifecycleTemplateTaskDto.builder().taskCode("T1").taskName("Task 1").predecessorTaskCodes(List.of("T1")).build();
        assertThrows(BusinessException.class, () -> dagValidator.validateDtoDag(List.of(selfDep)));

        // 循環依存 T1 -> T2 -> T3 -> T1
        LifecycleTemplateTaskDto c1 = LifecycleTemplateTaskDto.builder().taskCode("T1").taskName("Task 1").predecessorTaskCodes(List.of("T3")).build();
        LifecycleTemplateTaskDto c2 = LifecycleTemplateTaskDto.builder().taskCode("T2").taskName("Task 2").predecessorTaskCodes(List.of("T1")).build();
        LifecycleTemplateTaskDto c3 = LifecycleTemplateTaskDto.builder().taskCode("T3").taskName("Task 3").predecessorTaskCodes(List.of("T2")).build();
        assertThrows(BusinessException.class, () -> dagValidator.validateDtoDag(List.of(c1, c2, c3)));
    }

    @Test
    @DisplayName("F2-2: テンプレート作成・改定と進行中案件の版保護")
    void testTemplateCreationAndVersionImmutability() {
        LifecycleTemplateDto tpl = LifecycleTemplateDto.builder()
                .templateType("JOIN")
                .name("正社員標準入社フロー")
                .description("入社手続き")
                .status("ACTIVE")
                .validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("J1")
                                .taskName("書類提出")
                                .assigneeRule("ENGINEER_SELF")
                                .isMandatory(1)
                                .isBlocking(1)
                                .sortOrder(10)
                                .build(),
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("J2")
                                .taskName("PC手配")
                                .assigneeRule("ROLE")
                                .assigneeRuleValue("HR")
                                .isMandatory(1)
                                .isBlocking(1)
                                .predecessorTaskCodes(List.of("J1"))
                                .sortOrder(20)
                                .build()
                ))
                .build();
        LifecycleTemplateDto created = templateService.createTemplate(tpl, adminUser.getId());
        assertNotNull(created.getId());
        assertEquals(1, created.getVersionNo());

        // Assert that taskCount is set in listTemplates
        List<LifecycleTemplateDto> allTpls = templateService.listTemplates("JOIN", "ACTIVE");
        assertTrue(allTpls.stream().anyMatch(t -> t.getId().equals(created.getId()) && t.getTaskCount() == 2), "taskCount must be correctly populated in list");

        // Assert invalidDateOrder for createTemplate
        LifecycleTemplateDto invalidTpl = LifecycleTemplateDto.builder()
                .templateType("JOIN").name("Bad").validFrom(LocalDate.now().plusDays(10)).validTo(LocalDate.now())
                .tasks(List.of(LifecycleTemplateTaskDto.builder().taskCode("B").taskName("B").assigneeRule("ROLE").assigneeRuleValue("HR").sortOrder(10).build())).build();
        assertThrows(BusinessException.class, () -> templateService.createTemplate(invalidTpl, adminUser.getId()));

        // 案件を起票 (v1で起票される)
        CreateLifecycleCaseCommand cmd = CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId())
                .lifecycleType("JOIN")
                .templateId(created.getId())
                .anchorDate(LocalDate.now())
                .build();
        LifecycleCaseDto caseDto = caseService.createCase(hrUser.getId(), cmd);
        assertEquals(1, caseDto.getTemplateVersion());

        // テンプレートを改定 (v2を作成)
        tpl.setName("正社員標準入社フロー (改定)");
        tpl.getTasks().get(0).setTaskName("書類提出(電子的)");
        LifecycleTemplateDto v2 = templateService.updateTemplate(created.getId(), tpl, adminUser.getId());
        assertEquals(2, v2.getVersionNo());

        // Check validFrom overlap adjustment logic
        LifecycleTemplate oldTpl = templateService.getById(created.getId());
        assertTrue(oldTpl.getValidTo().isBefore(v2.getValidFrom()), "Old version must end before new version begins");

        // Assert taskCount for v2
        List<LifecycleTemplateDto> allTplsV2 = templateService.listTemplates("JOIN", "ACTIVE");
        assertTrue(allTplsV2.stream().anyMatch(t -> t.getId().equals(v2.getId()) && t.getTaskCount() == 2), "taskCount must be correctly populated in list for v2");

        // 既存案件のバージョンが保護されていることを確認
        LifecycleCase lcCase = caseMapper.selectById(caseDto.getId());
        assertEquals(1, lcCase.getTemplateVersion(), "進行中案件のテンプレート版番号は改定によって変更されてはならない");

        // [P2] 過去版拒否の回帰テスト
        // v2が作成された状態で、過去版となったv1を改定しようとするとエラーになることを検証
        BusinessException notLatestEx = assertThrows(BusinessException.class, () -> {
            templateService.updateTemplate(created.getId(), tpl, adminUser.getId());
        });
        assertEquals(400, notLatestEx.getCode());
        assertEquals("error.lifecycle.notLatestVersion", notLatestEx.getMessageKey());
    }

    @Test
    @DisplayName("F2-3: 担当者自動解決（ROLE, PRIMARY_SALES, ENGINEER_SELF, ORG_MANAGER, APPLICANT）とタスク遷移")
    void testAssigneeResolutionAndTaskProgression() {
        LifecycleTemplateDto tpl = LifecycleTemplateDto.builder()
                .templateType("ASSIGNMENT")
                .name("現場配属フロー")
                .validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("A1_SALES")
                                .taskName("案件条件合意")
                                .assigneeRule("PRIMARY_SALES")
                                .isMandatory(1)
                                .isBlocking(1)
                                .sortOrder(10)
                                .build(),
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("A2_SELF")
                                .taskName("現場入場前確認")
                                .assigneeRule("ENGINEER_SELF")
                                .isMandatory(1)
                                .isBlocking(1)
                                .predecessorTaskCodes(List.of("A1_SALES"))
                                .sortOrder(20)
                                .build(),
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("A3_HR")
                                .taskName("配属通知発行")
                                .assigneeRule("ROLE")
                                .assigneeRuleValue("HR")
                                .isMandatory(1)
                                .isBlocking(1)
                                .predecessorTaskCodes(List.of("A2_SELF"))
                                .sortOrder(30)
                                .build()
                ))
                .build();
        LifecycleTemplateDto created = templateService.createTemplate(tpl, adminUser.getId());

        CreateLifecycleCaseCommand cmd = CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId())
                .lifecycleType("ASSIGNMENT")
                .templateId(created.getId())
                .anchorDate(LocalDate.now())
                .build();
        LifecycleCaseDto caseDto = caseService.createCase(hrUser.getId(), cmd);

        List<LifecycleTaskDto> tasks = caseDto.getTasks();
        assertEquals(3, tasks.size());

        // A1_SALES は PRIMARY_SALES(salesUser) に割り当てられ、先行依存がないため IN_PROGRESS
        LifecycleTaskDto t1 = tasks.stream().filter(t -> "A1_SALES".equals(t.getTaskCode())).findFirst().orElseThrow();
        assertEquals(salesUser.getId(), t1.getAssigneeUserId());
        assertEquals("IN_PROGRESS", t1.getStatus());

        // A2_SELF は ENGINEER_SELF(engineerUser) に割り当てられ、A1未完了のため PENDING
        LifecycleTaskDto t2 = tasks.stream().filter(t -> "A2_SELF".equals(t.getTaskCode())).findFirst().orElseThrow();
        assertEquals(engineerUser.getId(), t2.getAssigneeUserId());
        assertEquals("PENDING", t2.getStatus());

        // A2 を先行完了なしで開始しようとするとエラー
        assertThrows(BusinessException.class, () -> taskService.startTask(t2.getId(), engineerUser.getId()));

        // A1 を営業が完了 -> A2 が自動的に IN_PROGRESS に昇格
        CompleteLifecycleTaskCommand compCmd = CompleteLifecycleTaskCommand.builder()
                .completionComment("契約締結完了")
                .build();
        taskService.completeTask(t1.getId(), salesUser.getId(), compCmd);

        LifecycleTask updatedT2 = taskMapper.selectById(t2.getId());
        assertEquals("IN_PROGRESS", updatedT2.getStatus(), "先行タスク完了に伴い後続タスクがIN_PROGRESSに昇格するはず");

        // A2 を要員本人が完了 -> A3 が IN_PROGRESS に昇格
        taskService.completeTask(t2.getId(), engineerUser.getId(), CompleteLifecycleTaskCommand.builder().completionComment("確認完了").build());
        LifecycleTaskDto t3 = tasks.stream().filter(t -> "A3_HR".equals(t.getTaskCode())).findFirst().orElseThrow();
        LifecycleTask updatedT3 = taskMapper.selectById(t3.getId());
        assertEquals("IN_PROGRESS", updatedT3.getStatus());

        // A3 を HR が完了 -> 案件を完了可能
        taskService.completeTask(t3.getId(), hrUser.getId(), CompleteLifecycleTaskCommand.builder().completionComment("通知発行完了").build());

        caseService.completeCase(caseDto.getId(), hrUser.getId());
        LifecycleCase completedCase = caseMapper.selectById(caseDto.getId());
        assertEquals("COMPLETED", completedCase.getStatus());
        assertNotNull(completedCase.getCompletedAt());
    }

    @Test
    @DisplayName("W3-02 P3-3: 種別は正規の表記との完全一致だけを受け付け、テンプレートの種別と一致しない起票も拒否する")
    void 種別の表記揺れとテンプレートの種別の不一致は400で拒否し案件を作らない() {
        LifecycleTemplateDto created = templateService.createTemplate(LifecycleTemplateDto.builder()
                .templateType("RESIGNATION")
                .name("種別検査用退社フロー-" + System.nanoTime())
                .validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("TYPE_CHECK")
                                .taskName("種別検査")
                                .assigneeRule("ROLE")
                                .assigneeRuleValue("HR")
                                .sortOrder(10)
                                .build(),
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("RESIGN_ASSET_RETURN")
                                .taskName("貸与資産の返却")
                                .assigneeRule("ROLE")
                                .assigneeRuleValue("HR")
                                .sortOrder(20)
                                .build(),
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("RESIGN_DOC_RETENTION")
                                .taskName("退社関連文書の保管")
                                .assigneeRule("ROLE")
                                .assigneeRuleValue("HR")
                                .sortOrder(30)
                                .build()))
                .build(), adminUser.getId());
        Long casesBefore = caseMapper.selectCount(new LambdaQueryWrapper<LifecycleCase>()
                .eq(LifecycleCase::getEngineerId, testEngineer.getId()));

        // DBの照合順序（ci・PAD SPACE）では退社案件に数えられるが、Java側の完全一致では退社gateを通らない表記揺れ
        for (String type : java.util.Arrays.asList("resignation", "RESIGNATION ", " RESIGNATION", "Resignation",
                "ＲＥＳＩＧＮＡＴＩＯＮ", "OFFBOARDING", "", null)) {
            BusinessException ex = assertThrows(BusinessException.class, () -> caseService.createCase(hrUser.getId(),
                    CreateLifecycleCaseCommand.builder()
                            .engineerId(testEngineer.getId())
                            .lifecycleType(type)
                            .templateId(created.getId())
                            .anchorDate(LocalDate.now())
                            .build()), String.valueOf(type));
            assertEquals(400, ex.getCode(), String.valueOf(type));
            assertEquals("error.lifecycle.invalidLifecycleType", ex.getMessageKey(), String.valueOf(type));
        }

        // 退社のテンプレートを他の種別で起票すると、退社のタスクを持ちながら完了時の退社gateを通らない案件になる
        BusinessException mismatch = assertThrows(BusinessException.class, () -> caseService.createCase(hrUser.getId(),
                CreateLifecycleCaseCommand.builder()
                        .engineerId(testEngineer.getId())
                        .lifecycleType("ASSIGNMENT")
                        .templateId(created.getId())
                        .anchorDate(LocalDate.now())
                        .build()));
        assertEquals(400, mismatch.getCode());
        assertEquals("error.lifecycle.templateTypeMismatch", mismatch.getMessageKey());
        assertEquals(casesBefore, caseMapper.selectCount(new LambdaQueryWrapper<LifecycleCase>()
                .eq(LifecycleCase::getEngineerId, testEngineer.getId())), "拒否した起票は案件を作らない");

        // テンプレートの作成も正規の表記だけを受け付ける
        BusinessException template = assertThrows(BusinessException.class, () -> templateService.createTemplate(
                LifecycleTemplateDto.builder()
                        .templateType("resignation")
                        .name("種別検査用表記揺れ-" + System.nanoTime())
                        .validFrom(LocalDate.now().minusDays(1))
                        .tasks(List.of(LifecycleTemplateTaskDto.builder()
                                .taskCode("TYPE_CHECK")
                                .taskName("種別検査")
                                .assigneeRule("ROLE")
                                .assigneeRuleValue("HR")
                                .sortOrder(10)
                                .build()))
                        .build(), adminUser.getId()));
        assertEquals(400, template.getCode());
        assertEquals("error.lifecycle.invalidLifecycleType", template.getMessageKey());
    }

    @Test
    @DisplayName("#346: 証跡種別コメントのタスクは完了コメント空・空白だけでは完了できない")
    void commentEvidenceTaskRequiresCompletionComment() {
        LifecycleTemplateDto tpl = LifecycleTemplateDto.builder()
                .templateType("TRANSFER")
                .name("所属異動コメント証跡フロー")
                .validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(LifecycleTemplateTaskDto.builder()
                        .taskCode("C1_COMMENT")
                        .taskName("異動先確認コメント")
                        .assigneeRule("APPLICANT")
                        .evidenceType("COMMENT")
                        .isMandatory(1)
                        .isBlocking(1)
                        .sortOrder(10)
                        .build()))
                .build();
        LifecycleTemplateDto created = templateService.createTemplate(tpl, adminUser.getId());
        LifecycleCaseDto caseDto = caseService.createCase(adminUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId())
                .lifecycleType("TRANSFER")
                .templateId(created.getId())
                .anchorDate(LocalDate.now())
                .build());
        LifecycleTaskDto task = caseDto.getTasks().get(0);
        assertEquals("IN_PROGRESS", task.getStatus());

        BusinessException empty = assertThrows(BusinessException.class,
                () -> taskService.completeTask(task.getId(), adminUser.getId(),
                        CompleteLifecycleTaskCommand.builder().build()));
        assertEquals("error.lifecycle.evidenceCommentRequired", empty.getMessageKey());
        BusinessException blank = assertThrows(BusinessException.class,
                () -> taskService.completeTask(task.getId(), adminUser.getId(),
                        CompleteLifecycleTaskCommand.builder().completionComment("   ").build()));
        assertEquals("error.lifecycle.evidenceCommentRequired", blank.getMessageKey());
        assertEquals("IN_PROGRESS", taskMapper.selectById(task.getId()).getStatus());

        taskService.completeTask(task.getId(), adminUser.getId(),
                CompleteLifecycleTaskCommand.builder().completionComment("異動先と確認済み").build());
        assertEquals("COMPLETED", taskMapper.selectById(task.getId()).getStatus());
    }

    @Test
    @DisplayName("#347: タスクDTOにテンプレート定義の並び順（stepOrder）が載る")
    void taskDtoCarriesTemplateStepOrder() {
        LifecycleTemplateDto tpl = LifecycleTemplateDto.builder()
                .templateType("TRANSFER")
                .name("所属異動順序フロー")
                .validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(
                        LifecycleTemplateTaskDto.builder().taskCode("S1").taskName("先行確認")
                                .assigneeRule("APPLICANT").sortOrder(10).build(),
                        LifecycleTemplateTaskDto.builder().taskCode("S2").taskName("後続確認")
                                .assigneeRule("APPLICANT").sortOrder(20)
                                .predecessorTaskCodes(List.of("S1")).build()))
                .build();
        LifecycleTemplateDto created = templateService.createTemplate(tpl, adminUser.getId());
        LifecycleCaseDto caseDto = caseService.createCase(adminUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId()).lifecycleType("TRANSFER")
                .templateId(created.getId()).anchorDate(LocalDate.now()).build());

        assertEquals(List.of(10, 20),
                caseDto.getTasks().stream().map(LifecycleTaskDto::getStepOrder).toList());
        assertEquals(List.of(10, 20),
                taskService.getTasksByCaseId(caseDto.getId(), adminUser).stream()
                        .map(LifecycleTaskDto::getStepOrder).toList());
        assertTrue(taskService.getMyPendingTasks(adminUser).stream()
                .filter(t -> caseDto.getId().equals(t.getCaseId()))
                .allMatch(t -> t.getStepOrder() != null));
    }

    @Test
    @DisplayName("#349: 担当変更イベントの状態遷移は内部IDではなく新旧担当者の氏名で返る")
    void reassignedEventCarriesAssigneeNames() {
        LifecycleTemplateDto tpl = LifecycleTemplateDto.builder()
                .templateType("TRANSFER").name("所属異動担当変更フロー")
                .validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(LifecycleTemplateTaskDto.builder().taskCode("R1").taskName("異動手続き")
                        .assigneeRule("APPLICANT").sortOrder(10).build()))
                .build();
        LifecycleTemplateDto created = templateService.createTemplate(tpl, adminUser.getId());
        LifecycleCaseDto caseDto = caseService.createCase(adminUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId()).lifecycleType("TRANSFER")
                .templateId(created.getId()).anchorDate(LocalDate.now()).build());
        taskService.reassignTask(caseDto.getTasks().get(0).getId(), hrUser.getId(), adminUser.getId(), "担当交代");

        LifecycleEventDto event = caseService.getCaseDetail(caseDto.getId(), adminUser).getEvents().stream()
                .filter(e -> "TASK_REASSIGNED".equals(e.getEventType())).findFirst().orElseThrow();
        assertEquals("管理者一郎", event.getBeforeStateLabel());
        assertEquals("人事花子", event.getAfterStateLabel());
        assertEquals("管理者一郎", event.getActorName());
    }

    @Test
    @DisplayName("#351: 自担当タスクに案件番号と対象要員名が載る")
    void myPendingTasksCarryCaseNoAndEngineerName() {
        LifecycleTemplateDto tpl = LifecycleTemplateDto.builder()
                .templateType("TRANSFER").name("所属異動自担当フロー")
                .validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(LifecycleTemplateTaskDto.builder().taskCode("M1").taskName("異動確認")
                        .assigneeRule("APPLICANT").sortOrder(10).build()))
                .build();
        LifecycleTemplateDto created = templateService.createTemplate(tpl, adminUser.getId());
        LifecycleCaseDto caseDto = caseService.createCase(adminUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId()).lifecycleType("TRANSFER")
                .templateId(created.getId()).anchorDate(LocalDate.now()).build());

        LifecycleTaskDto mine = taskService.getMyPendingTasks(adminUser).stream()
                .filter(t -> caseDto.getId().equals(t.getCaseId())).findFirst().orElseThrow();
        assertEquals(caseDto.getCaseNo(), mine.getCaseNo());
        assertEquals(testEngineer.getFullName(), mine.getEngineerName());
    }

    @Test
    @DisplayName("F2-4: 退社ゲート（ResignationGateChecker）と未完了阻害タスクのブロック")
    void testResignationGateAndBlockingTasks() {
        LifecycleTemplateDto tpl = LifecycleTemplateDto.builder()
                .templateType("RESIGNATION")
                .name("正社員退社フロー")
                .validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("RESIGN_SALES_RELEASE")
                                .taskName("担当営業割当解除")
                                .assigneeRule("PRIMARY_SALES")
                                .isMandatory(1)
                                .isBlocking(1)
                                .sortOrder(10)
                                .build(),
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("RESIGN_ASSET_RETURN")
                                .taskName("貸与PC返却")
                                .assigneeRule("ROLE")
                                .assigneeRuleValue("HR")
                                .isMandatory(1)
                                .isBlocking(1)
                                .sortOrder(20)
                                .build(),
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("RESIGN_DOC_RETENTION")
                                .taskName("秘密保持誓約書受理")
                                .assigneeRule("ROLE")
                                .assigneeRuleValue("HR")
                                .isMandatory(1)
                                .isBlocking(1)
                                .evidenceType("DOCUMENT_LINK")
                                .sortOrder(30)
                                .build()
                ))
                .build();
        LifecycleTemplateDto created = templateService.createTemplate(tpl, adminUser.getId());

        CreateLifecycleCaseCommand cmd = CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId())
                .lifecycleType("RESIGNATION")
                .templateId(created.getId())
                .anchorDate(LocalDate.now())
                .build();
        LifecycleCaseDto caseDto = caseService.createCase(hrUser.getId(), cmd);

        // 1. タスク未完了の状態で案件完了を試みる -> ブロックされる
        assertThrows(BusinessException.class, () -> caseService.completeCase(caseDto.getId(), hrUser.getId()),
                "未完了の完了阻害タスクが存在する場合は完了拒否されるはず");

        // 2. ゲート評価: アカウント有効 / 担当営業未解除 / 資産未返却で FAIL
        ResignationGateResultDto gateBefore = caseService.evaluateResignationGate(caseDto.getId(), hrUser);
        assertFalse(gateBefore.isPassed());

        // 3. タスクを完了していく
        List<LifecycleTaskDto> tasks = caseDto.getTasks();
        LifecycleTaskDto salesTask = tasks.stream().filter(t -> "RESIGN_SALES_RELEASE".equals(t.getTaskCode())).findFirst().orElseThrow();
        LifecycleTaskDto assetTask = tasks.stream().filter(t -> "RESIGN_ASSET_RETURN".equals(t.getTaskCode())).findFirst().orElseThrow();
        LifecycleTaskDto docTask = tasks.stream().filter(t -> "RESIGN_DOC_RETENTION".equals(t.getTaskCode())).findFirst().orElseThrow();

        // 現担当の権限内で営業タスクを完了してから割当を解除する。
        taskService.completeTask(salesTask.getId(), salesUser.getId(), CompleteLifecycleTaskCommand.builder().completionComment("引継ぎ完了").build());
        engineerSalesMapper.delete(new LambdaQueryWrapper<EngineerSales>().eq(EngineerSales::getEngineerId, testEngineer.getId()));

        // 貸与PC返却タスクを完了
        taskService.completeTask(assetTask.getId(), hrUser.getId(), CompleteLifecycleTaskCommand.builder().completionComment("PC・カード回収完了").build());

        // 誓約書文書を台帳に登録してタスク完了 (DOCUMENT_LINK 証跡)
        com.ses.entity.Document doc = new com.ses.entity.Document();
        doc.setTenantId("default");
        doc.setDocumentType("LIFECYCLE_EVIDENCE");
        doc.setTitle("秘密保持誓約書");
        doc.setDirection("INTERNAL");
        doc.setStatus("CONFIRMED");
        documentMapper.insert(doc);
        // 版を固定しない証跡は拒否されるため（N1-3）、画面と同じくCLEAN版を選んで完了報告する。
        DocumentVersion docVersion = new DocumentVersion();
        docVersion.setTenantId("default");
        docVersion.setDocumentId(doc.getId());
        docVersion.setVersionNo(1);
        docVersion.setStorageKey("lifecycle-domain/pledge-" + System.nanoTime());
        docVersion.setOriginalName("pledge.pdf");
        docVersion.setContentType("application/pdf");
        docVersion.setSizeBytes(1L);
        docVersion.setSha256("b".repeat(64));
        docVersion.setSourceType("LIFECYCLE_TEST");
        docVersion.setBusinessKey("lifecycle-domain-pledge-" + System.nanoTime());
        docVersion.setVersionDiscriminator("v1");
        docVersion.setScanStatus("CLEAN");
        documentVersionMapper.insert(docVersion);

        taskService.completeTask(docTask.getId(), hrUser.getId(), CompleteLifecycleTaskCommand.builder()
                .documentId(doc.getId())
                .documentVersionId(docVersion.getId())
                .completionComment("誓約書受領確認")
                .build());

        // ユーザーアカウントを無効化 (退社条件)
        engineerUser.setStatus(0);
        sysUserMapper.updateById(engineerUser);

        // 4. ゲート再評価 -> PASS
        ResignationGateResultDto gateAfter = caseService.evaluateResignationGate(caseDto.getId(), hrUser);
        assertTrue(gateAfter.isPassed(), "前提条件充足後は退社ゲートがPASSするはず: " + gateAfter.getSummary());

        // 5. 案件完了確定 -> 自動処理（組織閉鎖、セッション失効）実行と要員ステータス退社化
        caseService.completeCase(caseDto.getId(), hrUser.getId());

        LifecycleCase finalCase = caseMapper.selectById(caseDto.getId());
        assertEquals("COMPLETED", finalCase.getStatus());

        Engineer finalEngineer = engineerMapper.selectById(testEngineer.getId());
        assertEquals("稼動中", finalEngineer.getStatus(), "退社完了でstatusは変えない（#697）");
        assertEquals(java.time.LocalDate.now(), finalEngineer.getResignedAt(), "resigned_atに退社基準日が入るはず");
    }

    @Test
    @DisplayName("F2-5: 例外免除（ApprovalEngine連携）によるタスク免除と案件完了")
    void testTaskWaiveWithApproval() {
        LifecycleTemplateDto tpl = LifecycleTemplateDto.builder()
                .templateType("RESIGNATION")
                .name("退社例外テストフロー")
                .validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("RESIGN_ASSET_RETURN")
                                .taskName("私物回収")
                                .assigneeRule("ROLE")
                                .assigneeRuleValue("HR")
                                .isMandatory(1)
                                .isBlocking(1)
                                .sortOrder(10)
                                .build(),
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("RESIGN_DOC_RETENTION")
                                .taskName("退社関連文書の保管")
                                .assigneeRule("ROLE")
                                .assigneeRuleValue("HR")
                                .isMandatory(1)
                                .isBlocking(1)
                                .sortOrder(20)
                                .build()
                ))
                .build();
        LifecycleTemplateDto created = templateService.createTemplate(tpl, adminUser.getId());

        CreateLifecycleCaseCommand cmd = CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId())
                .lifecycleType("RESIGNATION")
                .templateId(created.getId())
                .anchorDate(LocalDate.now())
                .build();
        LifecycleCaseDto caseDto = caseService.createCase(hrUser.getId(), cmd);
        LifecycleTaskDto task = caseDto.getTasks().get(0);

        // 1. バリデーション検証 (必須項目欠落時は例外)
        ApprovalSnapshot invalidSnapshot = approvalAdapter.snapshot(task.getId(), Map.of("reason", ""));
        assertThrows(BusinessException.class, () -> approvalAdapter.validateBeforeRequest(invalidSnapshot));

        ApprovalSnapshot validSnapshot = approvalAdapter.snapshot(task.getId(), Map.of(
                "reason", "私物なし確認済み",
                "riskOwner", "HR部長",
                "remedyDeadline", LocalDate.now().plusMonths(1).toString()
        ));
        assertDoesNotThrow(() -> approvalAdapter.validateBeforeRequest(validSnapshot));

        // 2. 承認申請なしの直接免除は拒否されること（SoD違反防止）
        BusinessException directEx = assertThrows(BusinessException.class, () ->
                taskService.waiveTask(task.getId(), adminUser.getId(), null, "私物残存なし"));
        assertEquals("error.lifecycle.waiveRequiresApproval", directEx.getMessageKey());

        // 3. 偽造・不一致承認IDによる免除も拒否されること
        BusinessException fakeEx = assertThrows(BusinessException.class, () ->
                taskService.waiveTask(task.getId(), adminUser.getId(), 999999L, "私物残存なし"));
        assertEquals("error.lifecycle.waiveRequiresApproval", fakeEx.getMessageKey());

        // 4. 正当な承認完了（ApprovalRequest APPROVED）経由でのみ WAIVED に遷移すること
        com.ses.entity.ApprovalRequest req = com.ses.entity.ApprovalRequest.builder()
                .requestNo("AR-LC-002")
                .requestType("LIFECYCLE_EXCEPTION")
                .targetType("LIFECYCLE_TASK")
                .targetId(task.getId())
                .targetVersion(0L)
                .applicantId(hrUser.getId())
                .routeSnapshotJson("[]")
                .status("APPROVED")
                .payloadJson("{\"reason\":\"私物なし確認済み\",\"riskOwner\":\"HR部長\",\"remedyDeadline\":\"" + LocalDate.now().plusMonths(1) + "\"}")
                .build();
        approvalRequestMapper.insert(req);

        approvalActionMapper.insert(ApprovalAction.builder()
                .requestId(req.getId())
                .roundNo(1)
                .stepNo(1)
                .slotIndex(0)
                .approverUserId(adminUser.getId())
                .approverSlotUserId(adminUser.getId())
                .action("APPROVE")
                .comment("承認")
                .actedAt(java.time.LocalDateTime.now())
                .build());

        approvalAdapter.applyApproved(req);

        LifecycleTask waivedTask = taskMapper.selectById(task.getId());
        assertEquals("WAIVED", waivedTask.getStatus());
        assertEquals(req.getId(), waivedTask.getApprovalRequestId());
        assertTrue(waivedTask.getCompletionComment().contains("私物なし確認済み"));
        AssetOffboardingWaiver waiver = assetOffboardingWaiverMapper.selectByApprovalRequestId(req.getId());
        assertNotNull(waiver);
        assertEquals(adminUser.getId(), waiver.getApprovedBy(), "申請者ではなく実承認者をapproved_byへ保存すること");
        assertEquals(caseDto.getId(), waiver.getLifecycleCaseId());
        assertEquals(task.getId(), waiver.getLifecycleTaskId());
    }

    @Test
    @DisplayName("免除候補は対象種別・承認済み・自tenantの申請だけを返し、権限のない利用者には返さない")
    void listWaiveApprovalsFiltersByTargetTypeStatusTenantAndEditScope() {
        LifecycleTemplateDto tpl = templateService.createTemplate(LifecycleTemplateDto.builder()
                .templateType("LEAVE").name("免除候補確認フロー").validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(LifecycleTemplateTaskDto.builder()
                        .taskCode("WAIVE_CANDIDATE").taskName("免除候補確認")
                        .assigneeRule("ROLE").assigneeRuleValue("HR")
                        .isMandatory(1).isBlocking(1).isEngineerVisible(1).sortOrder(10).build()))
                .build(), adminUser.getId());
        LifecycleCaseDto caseDto = caseService.createCase(hrUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId()).lifecycleType("LEAVE").templateId(tpl.getId())
                .anchorDate(LocalDate.now()).build());
        Long taskId = caseDto.getTasks().get(0).getId();
        long suffix = System.nanoTime();

        com.ses.entity.ApprovalRequest approved = waiveApproval(
                "AR-WAIVE-OK-" + suffix, "default", "LIFECYCLE_TASK", taskId, "APPROVED");
        com.ses.entity.ApprovalRequest unapproved = waiveApproval(
                "AR-WAIVE-PENDING-" + suffix, "default", "LIFECYCLE_TASK", taskId, "in_review");
        // 同じ種別・同じ数値IDでも資産貸与宛ての申請はこのタスクの免除根拠にならない。
        com.ses.entity.ApprovalRequest otherTargetType = waiveApproval(
                "AR-WAIVE-ASSET-" + suffix, "default", "ASSET_ASSIGNMENT", taskId, "APPROVED");
        com.ses.entity.ApprovalRequest otherTenant = waiveApproval(
                "AR-WAIVE-TENANT-" + suffix, "tenant-b", "LIFECYCLE_TASK", taskId, "APPROVED");

        // 正常: 承認済み・対象種別一致・自tenantの申請だけが候補になる（未承認・他対象・他tenantは出ない）。
        assertEquals(List.of(approved.getId()),
                taskService.listWaiveApprovals(taskId, hrUser.getId()).stream()
                        .map(com.ses.dto.common.OptionDto::getId).toList());

        // 候補に出ない申請を直接指定しても免除できない。
        for (com.ses.entity.ApprovalRequest rejected : List.of(unapproved, otherTargetType, otherTenant)) {
            BusinessException ex = assertThrows(BusinessException.class, () ->
                    taskService.waiveTask(taskId, adminUser.getId(), rejected.getId(), "対象違い"));
            assertEquals("error.lifecycle.waiveRequiresApproval", ex.getMessageKey());
        }
        assertNotEquals("WAIVED", taskMapper.selectById(taskId).getStatus());

        // 編集権限なし: 要員本人でも担当でないタスクの候補は取得できない。
        BusinessException denied = assertThrows(BusinessException.class, () ->
                taskService.listWaiveApprovals(taskId, engineerUser.getId()));
        assertEquals(403, denied.getCode());
        assertEquals("error.lifecycle.notAssignedToYou", denied.getMessageKey());

        // 他テナント: タスク自体が見えず404になる。
        SysUser hrB = SysUser.builder().tenantId("tenant-b").username("hr_waive_b_" + suffix)
                .password("pass").realName("tenant B HR").role("HR").status(1).build();
        sysUserMapper.insert(hrB);
        TenantTestSecurity.bindAs(hrB.getId(), hrB.getUsername(), "tenant-b", "HR");
        try {
            BusinessException notFound = assertThrows(BusinessException.class, () ->
                    taskService.listWaiveApprovals(taskId, hrB.getId()));
            assertEquals(404, notFound.getCode());
            assertEquals("error.lifecycle.taskNotFound", notFound.getMessageKey());
        } finally {
            TenantTestSecurity.bindAs("default", "管理者");
        }

        // 正常な承認申請では免除できる。
        taskService.waiveTask(taskId, adminUser.getId(), approved.getId(), "承認済み例外");
        assertEquals("WAIVED", taskMapper.selectById(taskId).getStatus());
    }

    private com.ses.entity.ApprovalRequest waiveApproval(String requestNo, String tenantId,
                                                          String targetType, Long targetId, String status) {
        com.ses.entity.ApprovalRequest request = com.ses.entity.ApprovalRequest.builder()
                .tenantId(tenantId)
                .requestNo(requestNo)
                .requestType("LIFECYCLE_EXCEPTION")
                .targetType(targetType)
                .targetId(targetId)
                .targetVersion(0L)
                .applicantId(hrUser.getId())
                .routeSnapshotJson("[]")
                .status(status)
                .payloadJson("{}")
                .build();
        approvalRequestMapper.insert(request);
        return request;
    }

    @Test
    @DisplayName("F2-6: スコープ境界（要員本人への非公開タスク隠蔽・案件ステータス編集拒否）")
    void testScopeBoundaryAndEngineerVisibility() {
        LifecycleTemplateDto tpl = LifecycleTemplateDto.builder()
                .templateType("LEAVE")
                .name("休職手続")
                .validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("L_PUBLIC")
                                .taskName("休職届提出")
                                .assigneeRule("ENGINEER_SELF")
                                .isEngineerVisible(1)
                                .build(),
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("L_INTERNAL")
                                .taskName("社内労務評価・産業医面談記録")
                                .assigneeRule("ROLE")
                                .assigneeRuleValue("HR")
                                .isEngineerVisible(0) // 内部限定
                                .build()
                ))
                .build();
        LifecycleTemplateDto created = templateService.createTemplate(tpl, adminUser.getId());

        CreateLifecycleCaseCommand cmd = CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId())
                .lifecycleType("LEAVE")
                .templateId(created.getId())
                .anchorDate(LocalDate.now())
                .build();
        LifecycleCaseDto caseDto = caseService.createCase(hrUser.getId(), cmd);

        // HRユーザーが取得した場合: 2件とも取得できる
        LifecycleCaseDto hrView = caseService.getCaseDetail(caseDto.getId(), hrUser);
        assertEquals(2, hrView.getTasks().size());

        // 要員本人が取得した場合: 本人公開タスクのみ1件取得できる (内部限定タスクは隠蔽)
        LifecycleCaseDto engView = caseService.getCaseDetail(caseDto.getId(), engineerUser);
        assertEquals(1, engView.getTasks().size());
        assertEquals("L_PUBLIC", engView.getTasks().get(0).getTaskCode());

        // 要員本人が案件ステータス変更（保留や完了）を試みると拒否される
        assertThrows(BusinessException.class, () -> caseService.holdCase(caseDto.getId(), engineerUser.getId(), "保留"));
    }

    @Test
    @DisplayName("NF-09: actor_type 未設定の旧イベントは actor_user_id から操作者を表示する")
    void legacyLifecycleEventPreservesHumanActorInDto() {
        LifecycleTemplateDto tpl = LifecycleTemplateDto.builder()
                .templateType("LEAVE")
                .name("休職手続（旧イベント検証）")
                .validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("L_LEGACY")
                                .taskName("休職届提出")
                                .assigneeRule("ENGINEER_SELF")
                                .isEngineerVisible(1)
                                .build()
                ))
                .build();
        LifecycleTemplateDto created = templateService.createTemplate(tpl, adminUser.getId());

        CreateLifecycleCaseCommand cmd = CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId())
                .lifecycleType("LEAVE")
                .templateId(created.getId())
                .anchorDate(LocalDate.now())
                .build();
        LifecycleCaseDto caseDto = caseService.createCase(hrUser.getId(), cmd);

        eventMapper.insert(LifecycleEvent.builder()
                .caseId(caseDto.getId())
                .eventType("TASK_COMPLETED")
                .actorUserId(hrUser.getId())
                .actorRoleSnapshot("HR")
                .beforeState("IN_PROGRESS")
                .afterState("COMPLETED")
                .occurredAt(LocalDateTime.now())
                .build());

        LifecycleCaseDto detail = caseService.getCaseDetail(caseDto.getId(), adminUser);
        LifecycleEventDto legacyEvent = detail.getEvents().stream()
                .filter(event -> "TASK_COMPLETED".equals(event.getEventType()))
                .findFirst()
                .orElseThrow();

        assertEquals("HUMAN", legacyEvent.getActorType());
        assertEquals("MANUAL_API", legacyEvent.getConfirmationSource());
        assertEquals(hrUser.getId(), legacyEvent.getActorUserId());
        assertEquals("人事花子", legacyEvent.getActorName());
    }

    @Test
    @DisplayName("R01a: tenant外の要員・案件を検索・起票できず完了済みタスク冪等応答も越境しない")
    void tenantBoundaryAppliesBeforeCaseTaskReadsAndIdempotentReturn() {
        LifecycleTemplateDto tpl = templateService.createTemplate(LifecycleTemplateDto.builder()
                .templateType("JOIN").name("tenant境界確認").validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(LifecycleTemplateTaskDto.builder().taskCode("TENANT_TASK").taskName("tenant task")
                        .assigneeRule("ROLE").assigneeRuleValue("HR").isEngineerVisible(1).build()))
                .build(), adminUser.getId());
        LifecycleCaseDto tenantACase = caseService.createCase(hrUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId()).lifecycleType("JOIN").templateId(tpl.getId()).anchorDate(LocalDate.now()).build());

        SysUser hrB = SysUser.builder().tenantId("tenant-b").username("hr_tenant_b_" + System.nanoTime())
                .password("pass").realName("tenant B HR").role("HR").status(1).build();
        sysUserMapper.insert(hrB);
        Engineer engineerB = Engineer.builder().tenantId("tenant-b").fullName("tenant B engineer")
                .employmentType("正社員").status("稼動中").build();
        engineerMapper.insert(engineerB);

        assertThrows(BusinessException.class, () -> caseService.createCase(hrUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(engineerB.getId()).lifecycleType("JOIN").templateId(tpl.getId()).anchorDate(LocalDate.now()).build()));

        TenantTestSecurity.bindAs(hrB.getId(), hrB.getUsername(), "tenant-b", "HR");
        try {
            assertTrue(caseService.listCases(null, null, null, null, null, hrB).isEmpty());
            assertThrows(BusinessException.class, () -> caseService.getCaseDetail(tenantACase.getId(), hrB));
            LifecycleCaseDto tenantBCase = caseService.createCase(hrB.getId(), CreateLifecycleCaseCommand.builder()
                    .engineerId(engineerB.getId()).lifecycleType("JOIN").templateId(tpl.getId()).anchorDate(LocalDate.now()).build());
            assertEquals("tenant-b", caseMapper.selectByIdAndTenant(tenantBCase.getId(), "tenant-b").getTenantId());

            Long taskId = tenantACase.getTasks().get(0).getId();
            assertThrows(BusinessException.class, () -> taskService.completeTask(taskId, hrB.getId(), null));
        } finally {
            TenantTestSecurity.bindAs(hrUser.getId(), hrUser.getUsername(), "default", "HR");
        }
    }

    @Test
    @DisplayName("R01a-R02: terminal taskの開始拒否は状態とイベントを変更しない")
    void terminalTasksCannotBeStarted() {
        LifecycleTemplateDto tpl = templateService.createTemplate(LifecycleTemplateDto.builder()
                .templateType("JOIN").name("terminal開始拒否").validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(LifecycleTemplateTaskDto.builder().taskCode("TERMINAL_TASK").taskName("terminal task")
                        .assigneeRule("ROLE").assigneeRuleValue("HR").isEngineerVisible(1).build()))
                .build(), adminUser.getId());
        LifecycleCaseDto lcCase = caseService.createCase(hrUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId()).lifecycleType("JOIN").templateId(tpl.getId()).anchorDate(LocalDate.now()).build());
        LifecycleTask task = taskMapper.selectById(lcCase.getTasks().get(0).getId());
        for (String terminal : List.of("COMPLETED", "WAIVED", "CANCELLED")) {
            task.setStatus(terminal);
            taskMapper.updateById(task);
            int eventCount = eventMapper.selectByCaseId(lcCase.getId()).size();
            assertThrows(BusinessException.class, () -> taskService.startTask(task.getId(), hrUser.getId()));
            assertEquals(terminal, taskMapper.selectById(task.getId()).getStatus());
            assertEquals(eventCount, eventMapper.selectByCaseId(lcCase.getId()).size());
        }
    }

    @Test
    @DisplayName("R01a-P2: DBで無効化されたactorは詳細・開始・完了冪等・免除・案件変更を拒否する")
    void disabledActorCannotReadOrMutateLifecycleState() {
        LifecycleTemplateDto tpl = templateService.createTemplate(LifecycleTemplateDto.builder()
                .templateType("JOIN").name("無効actor境界").validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(LifecycleTemplateTaskDto.builder().taskCode("DISABLED_ACTOR_TASK")
                        .taskName("actor無効化確認").assigneeRule("ROLE").assigneeRuleValue("HR")
                        .isEngineerVisible(1).build()))
                .build(), adminUser.getId());
        LifecycleCaseDto created = caseService.createCase(hrUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId()).lifecycleType("JOIN").templateId(tpl.getId())
                .anchorDate(LocalDate.now()).build());
        LifecycleTask task = taskMapper.selectById(created.getTasks().get(0).getId());
        task.setStatus("COMPLETED");
        taskMapper.updateById(task);
        int eventCount = eventMapper.selectByCaseId(created.getId()).size();
        hrUser.setStatus(0);
        sysUserMapper.updateById(hrUser);

        assertThrows(BusinessException.class, () -> caseService.getCaseDetail(created.getId(), hrUser));
        assertThrows(BusinessException.class, () -> taskService.startTask(task.getId(), hrUser.getId()));
        assertThrows(BusinessException.class, () -> taskService.completeTask(task.getId(), hrUser.getId(), null));
        assertThrows(BusinessException.class, () -> taskService.waiveTask(task.getId(), hrUser.getId(), null, "再生防止"));
        assertThrows(BusinessException.class, () -> caseService.holdCase(created.getId(), hrUser.getId(), "再生防止"));
        assertThrows(BusinessException.class, () -> caseService.getCaseDetail(created.getId(), null));
        assertEquals("COMPLETED", taskMapper.selectById(task.getId()).getStatus());
        assertEquals("ACTIVE", caseMapper.selectById(created.getId()).getStatus());
        assertEquals(eventCount, eventMapper.selectByCaseId(created.getId()).size());
    }

    @Test
    @DisplayName("R01a-P2: 既存番号の最大値から初期化し9999から10000・10001へ進む")
    void caseSequenceContinuesPastFourDigitsFromExistingCases() {
        String month = "207703";
        LifecycleTemplateDto tpl = templateService.createTemplate(LifecycleTemplateDto.builder()
                .templateType("JOIN").name("採番引継ぎ").validFrom(LocalDate.of(2077, 3, 1))
                .tasks(List.of(LifecycleTemplateTaskDto.builder().taskCode("SEQUENCE_TASK")
                        .taskName("採番確認").assigneeRule("ROLE").assigneeRuleValue("HR").build()))
                .build(), adminUser.getId());
        LifecycleCase existing = LifecycleCase.builder().tenantId("default").caseNo("LC-" + month + "-9999")
                .lifecycleType("JOIN").engineerId(testEngineer.getId()).templateId(tpl.getId())
                .templateVersion(1).anchorDate(LocalDate.of(2077, 3, 4)).status("COMPLETED")
                .title("既存番号").applicantUserId(hrUser.getId()).engineerSnapshotJson("{}")
                .version(0).build();
        caseMapper.insert(existing);

        LifecycleCaseDto first = caseService.createCase(hrUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId()).lifecycleType("JOIN").templateId(tpl.getId())
                .anchorDate(LocalDate.of(2077, 3, 5)).build());
        LifecycleCaseDto second = caseService.createCase(hrUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId()).lifecycleType("JOIN").templateId(tpl.getId())
                .anchorDate(LocalDate.of(2077, 3, 6)).build());

        assertTrue(first.getCaseNo().endsWith("-10000"), first.getCaseNo());
        assertTrue(second.getCaseNo().endsWith("-10001"), second.getCaseNo());
        assertNotEquals(first.getCaseNo(), second.getCaseNo());
        assertEquals(10001L, caseSequenceMapper.selectLastNumber("default", month));
    }

    @Test
    @DisplayName("R01a-P2: 案件番号容量上限で失敗しカウンタを折り返さない")
    void caseSequenceFailsClosedAtVarcharCapacity() {
        String month = "207704";
        long maximum = 999_999_999_999_999L;
        caseSequenceMapper.ensureRow("default", month, maximum);
        LifecycleTemplateDto tpl = templateService.createTemplate(LifecycleTemplateDto.builder()
                .templateType("JOIN").name("採番上限").validFrom(LocalDate.of(2077, 4, 1))
                .tasks(List.of(LifecycleTemplateTaskDto.builder().taskCode("CAPACITY_TASK")
                        .taskName("上限確認").assigneeRule("ROLE").assigneeRuleValue("HR").build()))
                .build(), adminUser.getId());

        BusinessException ex = assertThrows(BusinessException.class, () -> caseService.createCase(hrUser.getId(),
                CreateLifecycleCaseCommand.builder().engineerId(testEngineer.getId()).lifecycleType("JOIN")
                        .templateId(tpl.getId()).anchorDate(LocalDate.of(2077, 4, 2)).build()));

        assertEquals("error.lifecycle.caseNumberCapacityExceeded", ex.getMessageKey());
        assertEquals(maximum, caseSequenceMapper.selectLastNumber("default", month));
    }

    @Test
    @DisplayName("R01a-R04: 営業には非公開タスク名・依存コード・イベントが投影されない")
    void salesProjectionOmitsHiddenTaskAndPrerequisiteIdentity() throws Exception {
        LifecycleTemplateDto tpl = templateService.createTemplate(LifecycleTemplateDto.builder()
                .templateType("JOIN").name("営業投影境界").validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(
                        LifecycleTemplateTaskDto.builder().taskCode("SECRET_HR_CODE").taskName("秘密の人事タスク")
                                .assigneeRule("ROLE").assigneeRuleValue("HR").isEngineerVisible(0).build(),
                        LifecycleTemplateTaskDto.builder().taskCode("PUBLIC_TASK").taskName("公開タスク")
                                .assigneeRule("ROLE").assigneeRuleValue("営業").isEngineerVisible(1)
                                .predecessorTaskCodes(List.of("SECRET_HR_CODE")).build()))
                .build(), adminUser.getId());
        LifecycleCaseDto created = caseService.createCase(hrUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId()).lifecycleType("JOIN").templateId(tpl.getId()).anchorDate(LocalDate.now()).build());

        LifecycleCaseDto salesView = caseService.getCaseDetail(created.getId(), salesUser);
        assertEquals(1, salesView.getTotalTasks());
        assertEquals(1, salesView.getTasks().size());
        assertEquals(List.of(), salesView.getTasks().get(0).getPredecessorTaskCodes());
        assertTrue(salesView.getEvents().stream().noneMatch(event -> created.getTasks().get(0).getId().equals(event.getTaskId())));
        String response = objectMapper.writeValueAsString(salesView);
        assertFalse(response.contains("SECRET_HR_CODE"));
        assertFalse(response.contains("秘密の人事タスク"));
    }

    @Test
    @DisplayName("R01a-R05/R06: 営業はテンプレートを変更できず、起票者でも担当解除後に案件へアクセスできない")
    void templateMutationDeniedAndFormerApplicantLosesCurrentScope() {
        LifecycleTemplateDto tpl = LifecycleTemplateDto.builder().templateType("JOIN").name("sales deny")
                .validFrom(LocalDate.now().minusDays(1)).tasks(List.of(
                        LifecycleTemplateTaskDto.builder().taskCode("SALES_DENY").taskName("deny")
                                .assigneeRule("ROLE").assigneeRuleValue("営業").build())).build();
        assertThrows(BusinessException.class, () -> templateService.createTemplate(tpl, salesUser.getId()));
        assertEquals(List.of(), templateService.listTemplates("JOIN", null).stream()
                .filter(item -> "sales deny".equals(item.getName())).toList());

        SysUser unknownRole = SysUser.builder().tenantId("default").username("unknown_role")
                .password("pass").realName("unknown").role("UNKNOWN").status(1).build();
        unknownRole.setId(-1L);
        assertThrows(BusinessException.class, () -> scopeService.requireTenant(unknownRole));

        LifecycleTemplateDto allowed = templateService.createTemplate(LifecycleTemplateDto.builder()
                .templateType("JOIN").name("担当解除").validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(LifecycleTemplateTaskDto.builder().taskCode("UNASSIGN").taskName("unassign")
                        .assigneeRule("ROLE").assigneeRuleValue("HR").build())).build(), hrUser.getId());
        LifecycleCaseDto created = caseService.createCase(salesUser.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(testEngineer.getId()).lifecycleType("JOIN").templateId(allowed.getId()).anchorDate(LocalDate.now()).build());
        EngineerSales assigned = engineerSalesMapper.selectOne(new LambdaQueryWrapper<EngineerSales>()
                .eq(EngineerSales::getEngineerId, testEngineer.getId()).eq(EngineerSales::getSalesUserId, salesUser.getId()));
        assigned.setReleasedAt(LocalDate.now());
        engineerSalesMapper.updateById(assigned);

        LifecycleCase entity = caseMapper.selectByIdAndTenant(created.getId(), "default");
        assertFalse(scopeService.canViewCase(salesUser, entity, testEngineer));
        assertThrows(BusinessException.class, () -> caseService.getCaseDetail(created.getId(), salesUser));
        assertThrows(BusinessException.class, () -> caseService.holdCase(created.getId(), salesUser.getId(), "old applicant"));
    }

    @Test
    @DisplayName("#1072: 退社テンプレートは必須タスクが無いと有効化できず、無効の下書きは作れる")
    void resignationTemplateRequiresGateTasks() {
        java.util.function.Function<List<LifecycleTemplateTaskDto>, LifecycleTemplateDto> dto =
                tasks -> LifecycleTemplateDto.builder()
                        .templateType("RESIGNATION")
                        .name("必須タスク検査-" + System.nanoTime())
                        .validFrom(LocalDate.now().minusDays(1))
                        .tasks(tasks)
                        .build();
        LifecycleTemplateTaskDto asset = LifecycleTemplateTaskDto.builder()
                .taskCode("RESIGN_ASSET_RETURN").taskName("貸与資産の返却")
                .assigneeRule("ROLE").assigneeRuleValue("HR").sortOrder(10).build();
        LifecycleTemplateTaskDto doc = LifecycleTemplateTaskDto.builder()
                .taskCode("RESIGN_DOC_RETENTION").taskName("退社関連文書の保管")
                .assigneeRule("ROLE").assigneeRuleValue("HR").sortOrder(20).build();

        // 有効な退社テンプレートに必須コードが足りなければ、不足コード入りで400
        BusinessException missing = assertThrows(BusinessException.class,
                () -> templateService.createTemplate(dto.apply(List.of(asset)), adminUser.getId()));
        assertEquals(400, missing.getCode());
        assertEquals("error.lifecycle.resignationRequiredTasks", missing.getMessageKey());

        // 対象雇用形態を絞った定義は、他の形態の案件へ展開されないため充足に数えない
        LifecycleTemplateTaskDto restrictedDoc = LifecycleTemplateTaskDto.builder()
                .taskCode("RESIGN_DOC_RETENTION").taskName("退社関連文書の保管")
                .assigneeRule("ROLE").assigneeRuleValue("HR").sortOrder(20)
                .targetEmploymentTypes("正社員").build();
        assertEquals("error.lifecycle.resignationRequiredTasks", assertThrows(BusinessException.class,
                () -> templateService.createTemplate(dto.apply(List.of(asset, restrictedDoc)),
                        adminUser.getId())).getMessageKey());

        // 無効の下書きは不足のまま作れるが、有効化の時点で断る
        LifecycleTemplateDto draft = dto.apply(List.of(asset));
        draft.setStatus("INACTIVE");
        LifecycleTemplateDto createdDraft = templateService.createTemplate(draft, adminUser.getId());
        assertEquals("INACTIVE", createdDraft.getStatus());
        assertEquals("error.lifecycle.resignationRequiredTasks", assertThrows(BusinessException.class,
                () -> templateService.toggleStatus(createdDraft.getId(), "ACTIVE", adminUser.getId()))
                .getMessageKey());

        // 必須2件が全雇用形態向けにあれば有効で作れる（推奨の経費精算は必須ではない）
        LifecycleTemplateDto complete = templateService.createTemplate(
                dto.apply(List.of(asset, doc)), adminUser.getId());
        assertEquals("ACTIVE", complete.getStatus());
    }
}
