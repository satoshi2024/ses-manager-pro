package com.ses.migration;

import com.ses.test.SharedMySqlTestContainer;
import com.ses.dto.lifecycle.CompleteLifecycleTaskCommand;
import com.ses.dto.lifecycle.CreateLifecycleCaseCommand;
import com.ses.dto.lifecycle.LifecycleCaseDto;
import com.ses.dto.lifecycle.LifecycleTemplateDto;
import com.ses.dto.lifecycle.LifecycleTemplateTaskDto;
import com.ses.entity.Engineer;
import com.ses.entity.LifecycleCase;
import com.ses.entity.LifecycleTask;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LifecycleCaseMapper;
import com.ses.mapper.LifecycleTaskMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.lifecycle.LifecycleCaseService;
import com.ses.service.lifecycle.LifecycleTaskService;
import com.ses.service.lifecycle.LifecycleTemplateService;
import com.ses.test.TenantTestSecurity;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.ses.service.accounting.AccountingTenantContextHolder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.TestSecurityContextHolder;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 実MySQL 8コンテナ上でのライフサイクルDDL・Flywayマイグレーション・状態整合性テスト
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("mysql")
@EnableDefaultTenantTestContext
class LifecycleMySqlIntegrationTest {

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        SharedMySqlTestContainer.registerMigratedDatabase(registry, "lifecycle_my_sql");
    }

    @Autowired
    private LifecycleTemplateService templateService;

    @Autowired
    private LifecycleCaseService caseService;

    @Autowired
    private LifecycleTaskService taskService;

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private OrganizationUnitMapper organizationUnitMapper;

    @Autowired
    private LifecycleCaseMapper caseMapper;

    @Autowired
    private LifecycleTaskMapper taskMapper;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Autowired
    private com.ses.mapper.DocumentMapper documentMapper;

    @Autowired
    private com.ses.mapper.DocumentDeliveryMapper documentDeliveryMapper;

    @Test
    void 実MySQLで該当案件がない一覧検索は空配列を返す() {
        SysUser admin = SysUser.builder()
                .tenantId("default")
                .username("admin_mysql_lc_empty")
                .password("pass")
                .realName("管理者MySQL空検索")
                .role("管理者")
                .status(1)
                .build();
        sysUserMapper.insert(admin);

        assertTrue(caseService.listCases(null, "__存在しないステータス__", null, null, null, admin).isEmpty());
        assertTrue(caseService.listCases(null, null, Long.MAX_VALUE, null, null, admin).isEmpty());
    }

    @Test
    @DisplayName("MySQL-1: Flyway V109マイグレーション適用と実MySQL上でのライフサイクルフロー実行")
    void testLifecycleWorkflowOnRealMySql() {
        SysUser admin = SysUser.builder()
                .tenantId("default")
                .username("admin_mysql_lc")
                .password("pass")
                .realName("管理者MySQL")
                .role("管理者")
                .status(1)
                .build();
        sysUserMapper.insert(admin);

        // ROLE:HR 担当解決用（必須タスクは userId 解決に失敗すると createCase が落ちる）
        SysUser hr = SysUser.builder()
                .tenantId("default")
                .username("hr_mysql_lc")
                .password("pass")
                .realName("人事MySQL")
                .role("HR")
                .status(1)
                .build();
        sysUserMapper.insert(hr);

        OrganizationUnit org = OrganizationUnit.builder()
                .code("ORG-MYSQL-LC")
                .name("開発本部")
                .type("DEPARTMENT")
                .status("ACTIVE")
                .validFrom(LocalDate.now().minusYears(1))
                .build();
        organizationUnitMapper.insert(org);

        Engineer eng = Engineer.builder()
                .tenantId("default")
                .fullName("MySQL要員")
                .status("稼動中")
                .employmentType("正社員")
                .build();
        eng.setOrganizationId(org.getId());
        engineerMapper.insert(eng);

        LifecycleTemplateDto template = templateService.createTemplate(LifecycleTemplateDto.builder()
                .templateType("JOIN")
                .name("MySQL入社フロー")
                .validFrom(LocalDate.now().minusDays(1))
                .tasks(List.of(
                        LifecycleTemplateTaskDto.builder()
                                .taskCode("MYSQL_TASK_01")
                                .taskName("PC手配・セットアップ")
                                .assigneeRule("ROLE")
                                .assigneeRuleValue("HR")
                                .sortOrder(1)
                                .isMandatory(1)
                                .isBlocking(1)
                                .build()
                ))
                .build(), admin.getId());

        LifecycleCaseDto caseDto = caseService.createCase(admin.getId(), CreateLifecycleCaseCommand.builder()
                .engineerId(eng.getId())
                .lifecycleType("JOIN")
                .templateId(template.getId())
                .anchorDate(LocalDate.now())
                .title("MySQL入社案件")
                .build());

        assertNotNull(caseDto.getId());
        assertEquals("ACTIVE", caseDto.getStatus());
        // RB-POSTLAUNCH B-3: 一覧の進捗は case_id IN (...) の1回の検索（判定に使う列だけの select）で数える。
        // 実MySQLでもその検索が通り、完了前は 0/2 と数えること（review P3-10: 空の一覧だけではこの検索を通らない）。
        // 2件はテンプレートの1課題＋起票時に補う労働条件通知書の課題（#1353）。
        LifecycleCaseDto listedBefore = caseService.listCases(null, null, eng.getId(), null, null, admin).stream()
                .filter(c -> c.getId().equals(caseDto.getId())).findFirst().orElseThrow();
        assertEquals(2, listedBefore.getTotalTasks());
        assertEquals(0, listedBefore.getCompletedTasks());

        List<LifecycleTask> tasks = taskMapper.selectByCaseId(caseDto.getId());
        assertEquals(2, tasks.size());
        LifecycleTask task = tasks.stream()
                .filter(t -> "MYSQL_TASK_01".equals(t.getTaskCode())).findFirst().orElseThrow();
        LifecycleTask noticeTask = tasks.stream()
                .filter(t -> "LABOR_CONDITION_NOTICE_DELIVERY".equals(t.getTaskCode()))
                .findFirst().orElseThrow();
        assertNotNull(noticeTask.getAssigneeUserId());
        assertEquals("HR", noticeTask.getAssigneeRole());
        taskService.completeTask(task.getId(), admin.getId(), CompleteLifecycleTaskCommand.builder()
                .completionComment("MySQLコンテナ上で正常完了")
                .build());

        // 労働条件通知書の課題（阻害）が残っている間は案件を完了できない
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> caseService.completeCase(caseDto.getId(), admin.getId()));
        // 交付記録を残して通知書課題を完了する
        insertNoticeDelivery(eng.getId(), admin.getId());
        taskService.completeTask(noticeTask.getId(), hr.getId(), CompleteLifecycleTaskCommand.builder()
                .completionComment("労働条件通知書を交付済み")
                .build());

        caseService.completeCase(caseDto.getId(), admin.getId());

        LifecycleCase finalCase = caseMapper.selectById(caseDto.getId());
        assertEquals("COMPLETED", finalCase.getStatus());
        LifecycleCaseDto listedAfter = caseService.listCases(null, null, eng.getId(), null, null, admin).stream()
                .filter(c -> c.getId().equals(caseDto.getId())).findFirst().orElseThrow();
        assertEquals(2, listedAfter.getTotalTasks());
        assertEquals(2, listedAfter.getCompletedTasks());
        assertEquals(100, listedAfter.getProgressPercent());

        // 完了通知はcommit後の独立transactionで永続化される（NF01 batch 0: afterCommit + REQUIRES_NEW）。
        Integer completedNotifications = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE dedupe_key = ? AND recipient_user_id = ?",
                Integer.class, "lifecycle-case-completed-" + caseDto.getId() + "#u" + admin.getId(), admin.getId());
        assertEquals(1, completedNotifications, "案件完了のcommit後に起票者宛の完了通知が1件だけ確定していること");
    }

    @Test
    @DisplayName("MySQL-P2: tenant・月の初期化をまたぐ同時案件起票で番号が重複しない")
    void concurrentCaseCreationInitializesTenantMonthlySequenceAtomically() throws Exception {
        String tenantA = "lc-sequence-a-" + System.nanoTime();
        String tenantB = "lc-sequence-b-" + System.nanoTime();
        SysUser adminA = createAdmin(tenantA, "a");
        SysUser adminB = createAdmin(tenantB, "b");
        Engineer engineerA1 = createEngineer(tenantA, "a1");
        Engineer engineerA2 = createEngineer(tenantA, "a2");
        Engineer engineerB1 = createEngineer(tenantB, "b1");
        Engineer engineerB2 = createEngineer(tenantB, "b2");
        LocalDate anchorDate = LocalDate.of(2088, 5, 15);

        TenantTestSecurity.bindAs(adminA.getId(), adminA.getUsername(), tenantA, "管理者");
        LifecycleTemplateDto template = templateService.createTemplate(LifecycleTemplateDto.builder()
                .templateType("JOIN").name("並行採番-" + tenantA).validFrom(anchorDate.minusDays(1))
                .tasks(List.of(LifecycleTemplateTaskDto.builder().taskCode("SEQ_" + tenantA.substring(tenantA.length() - 8))
                        .taskName("並行採番確認").assigneeRule("APPLICANT").isMandatory(1).isBlocking(0).build()))
                .build(), adminA.getId());

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch ready = new CountDownLatch(4);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<LifecycleCaseDto>> futures = new ArrayList<>();
            futures.add(pool.submit(createCaseAtBarrier(adminA, engineerA1, template.getId(), tenantA, anchorDate, ready, start)));
            futures.add(pool.submit(createCaseAtBarrier(adminA, engineerA2, template.getId(), tenantA, anchorDate, ready, start)));
            futures.add(pool.submit(createCaseAtBarrier(adminB, engineerB1, template.getId(), tenantB, anchorDate, ready, start)));
            futures.add(pool.submit(createCaseAtBarrier(adminB, engineerB2, template.getId(), tenantB, anchorDate, ready, start)));

            assertTrue(ready.await(20, TimeUnit.SECONDS), "全workerがDB採番直前で待機すること");
            start.countDown();
            List<LifecycleCaseDto> cases = new ArrayList<>();
            for (Future<LifecycleCaseDto> future : futures) {
                cases.add(future.get(60, TimeUnit.SECONDS));
            }

            assertEquals(4, cases.stream().map(LifecycleCaseDto::getCaseNo).distinct().count());
            assertNotEquals(cases.get(0).getCaseNo(), cases.get(1).getCaseNo());
            assertNotEquals(cases.get(2).getCaseNo(), cases.get(3).getCaseNo());
            // どちらのtenantにもHRは居ないが、起票時に補う労働条件通知書の課題（#1353）で
            // 起票は止まらず、担当は管理者へ倒れること
            for (LifecycleCaseDto created : cases) {
                assertEquals(2, created.getTasks().size());
                var noticeTask = created.getTasks().stream()
                        .filter(t -> "LABOR_CONDITION_NOTICE_DELIVERY".equals(t.getTaskCode()))
                        .findFirst().orElseThrow();
                assertEquals("管理者", noticeTask.getAssigneeRole());
                assertNotNull(noticeTask.getAssigneeUserId());
                assertEquals(1, noticeTask.getIsMandatory());
                assertEquals(1, noticeTask.getIsBlocking());
            }
            assertTrue(cases.get(0).getCaseNo().startsWith(monthlyTenantPrefix(anchorDate, tenantA)));
            assertTrue(cases.get(1).getCaseNo().startsWith(monthlyTenantPrefix(anchorDate, tenantA)));
            assertTrue(cases.get(2).getCaseNo().startsWith(monthlyTenantPrefix(anchorDate, tenantB)));
            assertTrue(cases.get(3).getCaseNo().startsWith(monthlyTenantPrefix(anchorDate, tenantB)));
        } finally {
            start.countDown();
            pool.shutdownNow();
            pool.awaitTermination(10, TimeUnit.SECONDS);
            SecurityContextHolder.clearContext();
            TestSecurityContextHolder.clearContext();
            AccountingTenantContextHolder.clear();
        }
    }

    private java.util.concurrent.Callable<LifecycleCaseDto> createCaseAtBarrier(
            SysUser admin, Engineer engineer, Long templateId, String tenant, LocalDate anchorDate,
            CountDownLatch ready, CountDownLatch start) {
        return () -> {
            ready.countDown();
            if (!start.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("採番開始barrierが解放されませんでした");
            }
            TenantTestSecurity.bindAs(admin.getId(), admin.getUsername(), tenant, "管理者");
            try {
                return caseService.createCase(admin.getId(), CreateLifecycleCaseCommand.builder()
                        .engineerId(engineer.getId()).lifecycleType("JOIN").templateId(templateId)
                        .anchorDate(anchorDate).build());
            } finally {
                SecurityContextHolder.clearContext();
                TestSecurityContextHolder.clearContext();
                AccountingTenantContextHolder.clear();
            }
        };
    }

    private SysUser createAdmin(String tenant, String suffix) {
        SysUser admin = SysUser.builder().tenantId(tenant).username("lc_seq_admin_" + suffix + "_" + System.nanoTime())
                .password("pass").realName("採番管理者").role("管理者").status(1).build();
        sysUserMapper.insert(admin);
        return admin;
    }

    private Engineer createEngineer(String tenant, String suffix) {
        Engineer engineer = Engineer.builder().tenantId(tenant).fullName("採番要員" + suffix)
                .status("稼動中").employmentType("正社員").build();
        engineerMapper.insert(engineer);
        return engineer;
    }

    /** 労働条件通知書の交付記録（文書＋交付履歴）を最小構成で残す。 */
    private void insertNoticeDelivery(Long engineerId, Long createdBy) {
        com.ses.entity.Document document = new com.ses.entity.Document();
        document.setTenantId("default");
        document.setDocumentType("LABOR_CONDITION_NOTICE");
        document.setTitle("労働条件通知書");
        document.setCurrency("JPY");
        document.setDirection("INTERNAL");
        document.setStatus("CONFIRMED");
        document.setLegalHoldFlag(0);
        document.setCreatedBy(createdBy);
        documentMapper.insert(document);

        com.ses.entity.DocumentDelivery delivery = new com.ses.entity.DocumentDelivery();
        delivery.setTenantId("default");
        delivery.setEngineerId(engineerId);
        delivery.setDocumentId(document.getId());
        delivery.setDocumentType("LABOR_CONDITION_NOTICE");
        delivery.setDeliveryMethod("PAPER");
        delivery.setDeliveryStatus("DELIVERED");
        delivery.setDeliveredAt(java.time.LocalDateTime.now());
        delivery.setVersion(0);
        documentDeliveryMapper.insert(delivery);
    }

    private String monthlyTenantPrefix(LocalDate anchorDate, String tenant) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(tenant.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String key = java.util.HexFormat.of().formatHex(digest, 0, 12);
        return "LC-" + anchorDate.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMM")) + "-" + key + "-";
    }
}
