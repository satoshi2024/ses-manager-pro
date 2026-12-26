package com.ses.expense;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.ApprovalRoute;
import com.ses.entity.ApprovalRouteStep;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.ExpenseAccountingJob;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.Notification;
import com.ses.entity.NotificationOutbox;
import com.ses.entity.SysUser;
import com.ses.entity.UserOrganization;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.ApprovalRouteMapper;
import com.ses.mapper.ApprovalRouteStepMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseAccountingJobMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.NotificationOutboxMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.expense.ExpenseAccountingJobScheduler;
import com.ses.service.expense.ExpenseAccountingSender;
import com.ses.service.expense.ExpenseRequestService;
import com.ses.service.expense.impl.MockExpenseAccountingSender;
import com.ses.service.notification.NotificationOutboxService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 経費申請フロー（T091 B1）の統合テスト。
 * 実approval engine・route・schedulerを経て、下書き→申請→承認→会計連携→支払済の
 * 全状態遷移と二重連携防止・receipt ACL・管理母集団を検証する。
 * schedulerのREQUIRES_NEW commitのためクラス単位で@DirtiesContext(AFTER_CLASS)にする
 * （NotificationOutboxSchedulerIntegrationTestと同様）。
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:expense-request-flow-test;DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ExpenseRequestFlowIntegrationTest {

    private static final String EICAR = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*";

    /** route version_no採番。 */
    static final java.util.concurrent.atomic.AtomicInteger ROUTE_SEQ = new java.util.concurrent.atomic.AtomicInteger(1000);

    @Autowired
    private ExpenseRequestService expenseRequestService;
    @Autowired
    private ExpenseAccountingJobScheduler scheduler;
    @Autowired
    private ApprovalEngineService approvalEngineService;
    @Autowired
    private MockExpenseAccountingSender mockSender;
    @Autowired
    private ExpenseRequestMapper expenseRequestMapper;
    @Autowired
    private ExpenseAccountingJobMapper jobMapper;
    @Autowired
    private ApprovalRequestMapper approvalRequestMapper;
    @Autowired
    private ApprovalRouteMapper approvalRouteMapper;
    @Autowired
    private ApprovalRouteStepMapper approvalRouteStepMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private EngineerMapper engineerMapper;
    @Autowired
    private EngineerAccountLinkMapper engineerAccountLinkMapper;
    @Autowired
    private UserOrganizationMapper userOrganizationMapper;
    @Autowired
    private NotificationMapper notificationMapper;
    @Autowired
    private NotificationOutboxMapper outboxMapper;
    @Autowired
    private NotificationOutboxService outboxService;
    @Autowired
    private SystemConfigService systemConfigService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void ensureReceiptDocumentType() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM m_document_type WHERE code = 'RECEIPT' AND deleted_flag = 0",
                Integer.class);
        if (count == null || count == 0) {
            jdbcTemplate.update("""
                    INSERT INTO m_document_type
                        (code, name, direction, retention_years, retention_start_rule,
                         legal_hold_supported, deleted_flag)
                    VALUES ('RECEIPT', '経費領収書', 'INCOMING', 7, 'TRANSACTION_DATE', 1, 0)
                    """);
        }
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 金額が0以下や未指定は拒否され科目allowlist外も拒否される() {
        long applicant = insertUser("管理者");
        long engineerId = createEngineer(null);
        link(engineerId, applicant);
        authenticate(applicant, "要員");

        assertThrows(BusinessException.class, () -> expenseRequestService.createDraft(engineerId,
                cmd(null, "交通費", new BigDecimal("100"))));
        assertThrows(BusinessException.class, () -> expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 10), "交通費", null)));
        assertThrows(BusinessException.class, () -> expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 10), "交通費", BigDecimal.ZERO)));
        assertThrows(BusinessException.class, () -> expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 10), "交通費", new BigDecimal("-100"))));
        // 桁外れの金額は500でなく400の入力エラーにする（#475の物理上限に加え、#640で1件1,000万円まで）
        BusinessException tooLarge = assertThrows(BusinessException.class, () ->
                expenseRequestService.createDraft(engineerId,
                        cmd(LocalDate.of(2026, 8, 10), "交通費", new BigDecimal("99999999999"))));
        assertEquals(400, tooLarge.getCode());
        assertEquals("error.expense.amountTooLarge", tooLarge.getMessageKey());
        assertThrows(BusinessException.class, () -> expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 10), "交通費", new BigDecimal("10000001"))));
        // 上限ちょうどは受け付ける
        assertNotNull(expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 10), "交通費", new BigDecimal("10000000"))).id());
        // #640: 未来の経費日は下書きでも拒否し、当日は受け付ける。学習計画の予定費用だけ未来日を許し、
        // その下書きを本人の申請経路から出すことはできない。
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Tokyo"));
        BusinessException future = assertThrows(BusinessException.class, () ->
                expenseRequestService.createDraft(engineerId,
                        cmd(today.plusDays(1), "交通費", new BigDecimal("1000"))));
        assertEquals("error.expense.futureDate", future.getMessageKey());
        assertNotNull(expenseRequestService.createDraft(engineerId,
                cmd(today, "交通費", new BigDecimal("1000"))).id());
        ExpenseRequestService.ExpenseRequestDto planned = expenseRequestService.createPlannedDraft(engineerId,
                cmd(today.plusMonths(1), "研修費", new BigDecimal("100000")));
        assertEquals("error.expense.futureDate", assertThrows(BusinessException.class,
                () -> expenseRequestService.submit(engineerId, planned.id())).getMessageKey());
        // 理由1001文字も400
        BusinessException longReason = assertThrows(BusinessException.class, () ->
                expenseRequestService.createDraft(engineerId, new ExpenseRequestService.ExpenseDraftCommand(
                        LocalDate.of(2026, 8, 10), "交通費", new BigDecimal("100"), null, null, "あ".repeat(1001))));
        assertEquals(400, longReason.getCode());
        // 任意の科目code（allowlist外）は拒否される
        assertThrows(BusinessException.class, () -> expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 10), "接待費", new BigDecimal("1000"))));
    }

    @Test
    void 下書き作成から承認を経て会計連携と支払済まで一気通貫で動き二重連携しない() {
        long applicant = insertUser("管理者");
        long approver = insertUser("管理者");
        long engineerId = createEngineer(null);
        link(engineerId, applicant);
        insertRoute(List.of(List.of(approver)));
        authenticate(applicant, "要員");

        ExpenseRequestService.ExpenseRequestDto draft = expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 10), "交通費", new BigDecimal("1200")));
        ExpenseRequestService.ExpenseRequestDto withReceipt = expenseRequestService.attachReceipt(
                engineerId, draft.id(), "receipt.pdf", "application/pdf",
                new java.io.ByteArrayInputStream("%PDF-1.4 test receipt\n%%EOF".getBytes(StandardCharsets.UTF_8)));
        assertNotNull(withReceipt.receiptDocumentId());

        ExpenseRequestService.ExpenseRequestDto applied = expenseRequestService.submit(engineerId, draft.id());
        assertEquals("申請中", applied.status());
        assertEquals("EX-" + draft.id(), applied.expenseNo());
        assertNotNull(applied.approvalRequestId());

        ApprovalRequest approval = approvalRequestMapper.selectById(applied.approvalRequestId());
        assertNotNull(approval);
        assertEquals("expense.request", approval.getRequestType());
        assertEquals("in_review", approval.getStatus());

        authenticate(approver, "管理者");
        approvalEngineService.approve(approval.getId(), approver, "承認します");
        assertEquals("承認済", expenseRequestMapper.selectById(draft.id()).getStatus());

        // scheduler 1回目: job 1件がSUCCEEDED、経費は会計連携済
        scheduler.processDue(100);
        List<ExpenseAccountingJob> jobs = jobMapper.selectList(new LambdaQueryWrapper<ExpenseAccountingJob>()
                .eq(ExpenseAccountingJob::getExpenseRequestId, draft.id()));
        assertEquals(1, jobs.size());
        assertEquals("SUCCEEDED", jobs.get(0).getStatus());
        assertNotNull(jobs.get(0).getCorrelationId());
        ExpenseRequest after = expenseRequestMapper.selectById(draft.id());
        assertEquals("会計連携済", after.getStatus());
        assertEquals(jobs.get(0).getId(), after.getAccountingJobId());

        assertEquals(1, countNotification(applicant, "EXPENSE_ACCOUNTING_SENT", "expense-accounting-sent:" + draft.id()));

        // scheduler 2回目: 二重連携しない（job 1件のまま・会計連携済のまま）
        scheduler.processDue(100);
        List<ExpenseAccountingJob> jobsAfter = jobMapper.selectList(new LambdaQueryWrapper<ExpenseAccountingJob>()
                .eq(ExpenseAccountingJob::getExpenseRequestId, draft.id()));
        assertEquals(1, jobsAfter.size());
        assertEquals("SUCCEEDED", jobsAfter.get(0).getStatus());
        assertEquals("会計連携済", expenseRequestMapper.selectById(draft.id()).getStatus());
        assertEquals(1, countNotification(applicant, "EXPENSE_ACCOUNTING_SENT", "expense-accounting-sent:" + draft.id()));

        // 送信側もpayload_hash一致なら再送しない（同一hashは同一correlation_idを返す）
        ExpenseAccountingJob jobForSend = jobsAfter.get(0);
        ExpenseRequest expenseForSend = expenseRequestMapper.selectById(draft.id());
        ExpenseAccountingSender.SendResult replayed = mockSender.send(expenseForSend, jobForSend);
        assertTrue(replayed.success());
        assertEquals(jobForSend.getCorrelationId(), replayed.correlationId());
        assertEquals(1, mockSender.sentPayloadHashes().values().stream()
                .filter(jobForSend.getCorrelationId()::equals).count());

        // 支払済遷移とEXPENSE_PAID通知
        ExpenseRequestService.ExpenseRequestDto paid = expenseRequestService.markPaid(draft.id());
        assertEquals("支払済", paid.status());
        assertNotNull(paid.paidAt());
        assertEquals(1, countNotification(applicant, "EXPENSE_PAID", "expense-paid:" + draft.id()));
    }

    @Test
    void 会計送信成功後の通知配信失敗でもjobはSUCCEEDEDのままoutboxが再送し通知は1件だけ() {
        // 通知配信（Webhook）を初回失敗させる設定（R1-P1-05）
        systemConfigService.put("notification.webhook-url", "http://127.0.0.1:1/notify", "テスト用");
        systemConfigService.put("notification.webhook-types", "EXPENSE_ACCOUNTING_SENT", "テスト用");
        try {
            long applicant = insertUser("管理者");
            long approver = insertUser("管理者");
            long engineerId = createEngineer(null);
            link(engineerId, applicant);
            insertRoute(List.of(List.of(approver)));
            authenticate(applicant, "要員");

            ExpenseRequestService.ExpenseRequestDto draft = expenseRequestService.createDraft(engineerId,
                    cmd(LocalDate.of(2026, 8, 15), "交通費", new BigDecimal("1100")));
            expenseRequestService.attachReceipt(engineerId, draft.id(), "receipt.pdf", "application/pdf",
                    new java.io.ByteArrayInputStream("%PDF-1.4 ok\n%%EOF".getBytes(StandardCharsets.UTF_8)));
            ExpenseRequestService.ExpenseRequestDto applied = expenseRequestService.submit(engineerId, draft.id());
            authenticate(approver, "管理者");
            approvalEngineService.approve(applied.approvalRequestId(), approver, "承認します");

            // scheduler 1回目: 外部senderは1回だけ呼ばれ、jobはSUCCEEDED。
            // 通知はexpense/jobと同じtransactionで永続化され、outbox配信だけが失敗してRETRYになる。
            scheduler.processDue(100);
            List<ExpenseAccountingJob> jobs = jobMapper.selectList(new LambdaQueryWrapper<ExpenseAccountingJob>()
                    .eq(ExpenseAccountingJob::getExpenseRequestId, draft.id()));
            assertEquals(1, jobs.size());
            assertEquals("SUCCEEDED", jobs.get(0).getStatus(), "通知配信失敗が会計jobのSUCCEEDEDを巻き戻さない（R1-P1-05）");
            assertNotNull(jobs.get(0).getCorrelationId());
            assertEquals("会計連携済", expenseRequestMapper.selectById(draft.id()).getStatus());

            // 外部sender呼出しはpayload_hash由来の冪等キーで1回だけ（design §6.3）
            assertEquals(1, mockSender.sentPayloadHashes().values().stream()
                    .filter(jobs.get(0).getCorrelationId()::equals).count(),
                    "外部sender呼出しは1回であるべき");

            // 通知は1件だけ永続化され、outboxはRETRY（retry対象）
            assertEquals(1, countNotification(applicant, "EXPENSE_ACCOUNTING_SENT",
                    "expense-accounting-sent:" + draft.id()));
            List<NotificationOutbox> outboxes = outboxMapper.selectList(new LambdaQueryWrapper<NotificationOutbox>()
                    .eq(NotificationOutbox::getType, "EXPENSE_ACCOUNTING_SENT")
                    .eq(NotificationOutbox::getDedupeKey, "expense-accounting-sent:" + draft.id() + "#u" + applicant));
            assertEquals(1, outboxes.size());
            // 即時配達は別thread（#1244）で結果を書くため、PENDINGの間は期限付きで読み直して待つ。
            // 固定sleepで済ませず、配達結果が確定した時点で次へ進む。
            NotificationOutbox settled = awaitOutboxSettled(outboxes.get(0).getId());
            assertEquals("RETRY", settled.getStatus(), "通知配信失敗はoutbox RETRYで再送対象になる");

            // scheduler 2回目: 外部senderは再呼び出しされずjobはSUCCEEDEDのまま
            scheduler.processDue(100);
            assertEquals(1, mockSender.sentPayloadHashes().values().stream()
                    .filter(jobs.get(0).getCorrelationId()::equals).count(),
                    "scheduler再実行で外部senderが再呼び出しされない");
            assertEquals("SUCCEEDED", jobMapper.selectById(jobs.get(0).getId()).getStatus());

            // 配信障害復旧後: outboxを再送するとSENTになり、通知は1件のまま（重複作成なし）
            outboxMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<NotificationOutbox>()
                    .eq("id", outboxes.get(0).getId())
                    .set("next_attempt_at", java.time.LocalDateTime.now().minusMinutes(5)));
            systemConfigService.put("notification.webhook-url", "", "テスト用");
            outboxService.dispatchDue(100);
            NotificationOutbox after = outboxMapper.selectById(outboxes.get(0).getId());
            assertEquals("SENT", after.getStatus(), "復旧後のoutbox再送でSENTになる");
            assertEquals(1, countNotification(applicant, "EXPENSE_ACCOUNTING_SENT",
                            "expense-accounting-sent:" + draft.id()),
                    "後続retryでも通知は1件だけ作成される（重複なし）");
        } finally {
            systemConfigService.put("notification.webhook-url", "", "テスト用");
            systemConfigService.put("notification.webhook-types", "", "テスト用");
        }
    }

    @Test
    void 差戻し後の再申請が動き最終承認まで成立する() {
        long applicant = insertUser("管理者");
        long approver = insertUser("管理者");
        long engineerId = createEngineer(null);
        link(engineerId, applicant);
        insertRoute(List.of(List.of(approver)));
        authenticate(applicant, "要員");

        ExpenseRequestService.ExpenseRequestDto draft = expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 12), "立替経費", new BigDecimal("5400")));
        attachReceipt(engineerId, draft.id());
        ExpenseRequestService.ExpenseRequestDto applied = expenseRequestService.submit(engineerId, draft.id());

        authenticate(approver, "管理者");
        approvalEngineService.returnForRevision(applied.approvalRequestId(), approver, "金額を確認してください");
        assertEquals("returned", approvalRequestMapper.selectById(applied.approvalRequestId()).getStatus());

        authenticate(applicant, "要員");
        expenseRequestService.resubmit(engineerId, draft.id());
        assertEquals("in_review", approvalRequestMapper.selectById(applied.approvalRequestId()).getStatus());

        authenticate(approver, "管理者");
        approvalEngineService.approve(applied.approvalRequestId(), approver, "再承認");
        assertEquals("承認済", expenseRequestMapper.selectById(draft.id()).getStatus());
        assertEquals("approved", approvalRequestMapper.selectById(applied.approvalRequestId()).getStatus());
    }

    @Test
    void 却下された経費は却下で絞り込め直して再申請できる() {
        // #645: 却下後も経費の行は申請中のため、一覧が「申請中」のままで編集も再申請もできなかった。
        long applicant = insertUser("管理者");
        long approver = insertUser("管理者");
        long engineerId = createEngineer(null);
        link(engineerId, applicant);
        insertRoute(List.of(List.of(approver)));
        authenticate(applicant, "要員");
        ExpenseRequestService.ExpenseRequestDto draft = expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 12), "交通費", new BigDecimal("5400")));
        attachReceipt(engineerId, draft.id());
        ExpenseRequestService.ExpenseRequestDto applied = expenseRequestService.submit(engineerId, draft.id());

        authenticate(approver, "管理者");
        approvalEngineService.reject(applied.approvalRequestId(), approver, "領収書が不足しています");

        authenticate(applicant, "要員");
        ExpenseRequestService.ExpenseRequestDto row = expenseRequestService
                .pageForEngineer(engineerId, "rejected", 1, 100).getRecords().stream()
                .filter(d -> d.id().equals(draft.id())).findFirst().orElseThrow();
        assertEquals("rejected", row.approvalStatus());
        // #734: 却下理由が本人画面のDTOと本人向け通知（myExpenses）に出る。
        assertEquals("領収書が不足しています", row.approvalComment());
        List<Notification> rejectedNotices = notificationMapper.selectList(
                new LambdaQueryWrapper<Notification>()
                        .eq(Notification::getType, "EXPENSE_REJECTED")
                        .eq(Notification::getRecipientUserId, applicant));
        assertEquals(1, rejectedNotices.size());
        assertEquals("myExpenses", rejectedNotices.get(0).getMenuKey());
        assertTrue(rejectedNotices.get(0).getMessage().contains("領収書が不足しています"));
        assertFalse(expenseRequestService.pageForEngineer(engineerId, "申請中", 1, 100)
                .getRecords().stream().anyMatch(d -> d.id().equals(draft.id())));
        authenticate(applicant, "管理者");
        assertTrue(expenseRequestService.pageManagement(null, "rejected", 1, 100).getRecords().stream()
                .anyMatch(d -> d.id().equals(draft.id())));
        assertFalse(expenseRequestService.pageManagement(null, "申請中", 1, 100).getRecords().stream()
                .anyMatch(d -> d.id().equals(draft.id())));

        // 編集で下書きへ戻り、古い承認申請との紐付けが切れて新しい承認申請で出し直せる。
        authenticate(applicant, "要員");
        ExpenseRequestService.ExpenseRequestDto edited = expenseRequestService.updateDraft(engineerId, draft.id(),
                cmd(LocalDate.of(2026, 8, 12), "交通費", new BigDecimal("4400")));
        assertEquals("下書き", edited.status());
        assertNull(edited.approvalRequestId());
        ExpenseRequestService.ExpenseRequestDto reapplied = expenseRequestService.submit(engineerId, draft.id());
        assertEquals("申請中", reapplied.status());
        assertNotNull(reapplied.approvalRequestId());
        assertFalse(reapplied.approvalRequestId().equals(applied.approvalRequestId()));
        assertEquals("in_review", approvalRequestMapper.selectById(reapplied.approvalRequestId()).getStatus());
    }

    @Test
    void 差戻しと競合で絞り込め申請中には差戻しが混ざらない() {
        long applicant = insertUser("管理者");
        long approver = insertUser("管理者");
        long engineerId = createEngineer(null);
        link(engineerId, applicant);
        insertRoute(List.of(List.of(approver)));
        authenticate(applicant, "要員");
        ExpenseRequestService.ExpenseRequestDto returned = expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 13), "交通費", new BigDecimal("1000")));
        attachReceipt(engineerId, returned.id());
        ExpenseRequestService.ExpenseRequestDto applied = expenseRequestService.submit(engineerId, returned.id());
        ExpenseRequestService.ExpenseRequestDto inReview = expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 14), "交通費", new BigDecimal("2000")));
        attachReceipt(engineerId, inReview.id());
        expenseRequestService.submit(engineerId, inReview.id());

        authenticate(approver, "管理者");
        approvalEngineService.returnForRevision(applied.approvalRequestId(), approver, "確認してください");

        authenticate(applicant, "要員");
        Page<ExpenseRequestService.ExpenseRequestDto> returnedPage =
                expenseRequestService.pageForEngineer(engineerId, "returned", 1, 100);
        assertTrue(returnedPage.getRecords().stream().anyMatch(d -> d.id().equals(returned.id())));
        assertTrue(returnedPage.getRecords().stream().noneMatch(d -> d.id().equals(inReview.id())));
        Page<ExpenseRequestService.ExpenseRequestDto> appliedPage =
                expenseRequestService.pageForEngineer(engineerId, "申請中", 1, 100);
        assertTrue(appliedPage.getRecords().stream().anyMatch(d -> d.id().equals(inReview.id())));
        assertTrue(appliedPage.getRecords().stream().noneMatch(d -> d.id().equals(returned.id())));
        Page<ExpenseRequestService.ExpenseRequestDto> conflictPage =
                expenseRequestService.pageForEngineer(engineerId, "conflict", 1, 100);
        assertTrue(conflictPage.getRecords().stream()
                .noneMatch(d -> d.id().equals(returned.id()) || d.id().equals(inReview.id())));
        // 詳細確認に必要な理由・支払日時がDTOに含まれる
        ExpenseRequestService.ExpenseRequestDto row = returnedPage.getRecords().stream()
                .filter(d -> d.id().equals(returned.id())).findFirst().orElseThrow();
        assertEquals("出張交通費", row.description());
        // #734: 差戻し理由も本人画面のDTOに出る。
        assertEquals("確認してください", row.approvalComment());
        assertNull(row.paidAt());
        authenticate(applicant, "管理者");
        // 管理一覧側も同じ母集団で絞れる（#396）
        assertTrue(expenseRequestService.pageManagement(null, "returned", 1, 100).getRecords().stream()
                .anyMatch(d -> d.id().equals(returned.id())));
        assertFalse(expenseRequestService.pageManagement(null, "申請中", 1, 100).getRecords().stream()
                .anyMatch(d -> d.id().equals(returned.id())));
        assertFalse(expenseRequestService.pageManagement(null, "conflict", 1, 100).getRecords().stream()
                .anyMatch(d -> d.id().equals(returned.id())));

        jdbcTemplate.update("UPDATE t_approval_request SET status = 'conflict' WHERE id = ?",
                applied.approvalRequestId());
        assertTrue(expenseRequestService.pageManagement(null, "conflict", 1, 100).getRecords().stream()
                .anyMatch(d -> d.id().equals(returned.id())));
        assertFalse(expenseRequestService.pageManagement(null, "returned", 1, 100).getRecords().stream()
                .anyMatch(d -> d.id().equals(returned.id())));
    }

    @Test
    void 感染スキャンで領収書登録が拒否され承認後は差替え不可() {
        long applicant = insertUser("管理者");
        long approver = insertUser("管理者");
        long engineerId = createEngineer(null);
        link(engineerId, applicant);
        insertRoute(List.of(List.of(approver)));
        authenticate(applicant, "要員");

        ExpenseRequestService.ExpenseRequestDto draft = expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 12), "交通費", new BigDecimal("800")));

        // EICAR（感染相当）は実体検証（PDFでない）で登録拒否される。scan fail-closedは文書台帳側でも担保される
        BusinessException scan = assertThrows(BusinessException.class, () ->
                expenseRequestService.attachReceipt(engineerId, draft.id(), "eicar.pdf", "application/pdf",
                        new java.io.ByteArrayInputStream(EICAR.getBytes(StandardCharsets.US_ASCII))));
        assertEquals(400, scan.getCode());
        assertNull(expenseRequestMapper.selectById(draft.id()).getReceiptDocumentId());

        // 申請→承認後は領収書差替え不可（R3.3。#735で申請には領収書が必須）
        attachReceipt(engineerId, draft.id());
        ExpenseRequestService.ExpenseRequestDto applied = expenseRequestService.submit(engineerId, draft.id());
        authenticate(approver, "管理者");
        approvalEngineService.approve(applied.approvalRequestId(), approver, "承認します");
        authenticate(applicant, "要員");
        BusinessException locked = assertThrows(BusinessException.class, () ->
                expenseRequestService.attachReceipt(engineerId, draft.id(), "r2.pdf", "application/pdf",
                        new java.io.ByteArrayInputStream("%PDF-1.4 ok\n%%EOF".getBytes(StandardCharsets.UTF_8))));
        assertEquals(400, locked.getCode());
    }

    @Test
    void 領収書は許可外拡張子とMIME不一致を拒否し再添付で差し替わる() {
        long user = insertUser("管理者");
        long other = insertUser("管理者");
        long engineerId = createEngineer(null);
        long otherEngineerId = createEngineer(null);
        link(engineerId, user);
        link(otherEngineerId, other);
        authenticate(user, "要員");
        ExpenseRequestService.ExpenseRequestDto draft = expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 22), "交通費", new BigDecimal("2000")));

        BusinessException txt = assertThrows(BusinessException.class, () ->
                expenseRequestService.attachReceipt(engineerId, draft.id(), "bad_script.txt", "text/plain",
                        new java.io.ByteArrayInputStream("bad".getBytes(StandardCharsets.UTF_8))));
        assertEquals(400, txt.getCode());
        // 拡張子だけPDFへ偽装しMIMEが合わないものも拒否する
        BusinessException spoofed = assertThrows(BusinessException.class, () ->
                expenseRequestService.attachReceipt(engineerId, draft.id(), "receipt.pdf", "text/plain",
                        new java.io.ByteArrayInputStream("bad".getBytes(StandardCharsets.UTF_8))));
        assertEquals(400, spoofed.getCode());
        // HTMLを.pdfへ改名し宣言MIMEもpdfに偽った実体偽装もmagic検証で400（#474横掃）。
        BusinessException htmlSpoofed = assertThrows(BusinessException.class, () ->
                expenseRequestService.attachReceipt(engineerId, draft.id(), "receipt.pdf", "application/pdf",
                        new java.io.ByteArrayInputStream(
                                "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8))));
        assertEquals(400, htmlSpoofed.getCode());
        assertNull(expenseRequestMapper.selectById(draft.id()).getReceiptDocumentId());

        ExpenseRequestService.ExpenseRequestDto first = expenseRequestService.attachReceipt(
                engineerId, draft.id(), "first.pdf", "application/pdf",
                new java.io.ByteArrayInputStream("%PDF-1.4 first\n%%EOF".getBytes(StandardCharsets.UTF_8)));
        ExpenseRequestService.ExpenseRequestDto replaced = expenseRequestService.attachReceipt(
                engineerId, draft.id(), "second.pdf", "application/pdf",
                new java.io.ByteArrayInputStream("%PDF-1.4 second\n%%EOF".getBytes(StandardCharsets.UTF_8)));
        assertNotNull(first.receiptDocumentId());
        assertNotNull(replaced.receiptDocumentId());
        assertFalse(first.receiptDocumentId().equals(replaced.receiptDocumentId()),
                "再添付で新しい文書へ差し替わること");
        assertEquals(replaced.receiptDocumentId(),
                expenseRequestMapper.selectById(draft.id()).getReceiptDocumentId());

        // 本人以外は差し替えもできない（本人scope）
        authenticate(other, "要員");
        BusinessException denied = assertThrows(BusinessException.class, () ->
                expenseRequestService.attachReceipt(otherEngineerId, draft.id(), "evil.pdf", "application/pdf",
                        new java.io.ByteArrayInputStream("%PDF-1.4 evil\n%%EOF".getBytes(StandardCharsets.UTF_8))));
        assertEquals(404, denied.getCode());
    }

    @Test
    void 本人以外は領収書をダウンロードできず一覧にも出ない() {
        long userA = insertUser("管理者");
        long userB = insertUser("管理者");
        long engineerA = createEngineer(null);
        long engineerB = createEngineer(null);
        link(engineerA, userA);
        link(engineerB, userB);

        authenticate(userA, "要員");
        ExpenseRequestService.ExpenseRequestDto draft = expenseRequestService.createDraft(engineerA,
                cmd(LocalDate.of(2026, 8, 20), "立替経費", new BigDecimal("3200")));
        expenseRequestService.attachReceipt(engineerA, draft.id(), "receipt.pdf", "application/pdf",
                new java.io.ByteArrayInputStream("%PDF-1.4 a\n%%EOF".getBytes(StandardCharsets.UTF_8)));

        authenticate(userB, "要員");
        BusinessException denied = assertThrows(BusinessException.class, () ->
                expenseRequestService.downloadReceipt(engineerB, draft.id()));
        assertEquals(404, denied.getCode());

        Page<ExpenseRequestService.ExpenseRequestDto> mine = expenseRequestService.pageForEngineer(engineerB, null, 1, 100);
        assertTrue(mine.getRecords().stream().noneMatch(d -> d.id().equals(draft.id())));
    }

    @Test
    void 本人は領収書をダウンロードできアクセスログが記録される() throws Exception {
        long user = insertUser("管理者");
        long engineerId = createEngineer(null);
        link(engineerId, user);
        authenticate(user, "要員");
        ExpenseRequestService.ExpenseRequestDto draft = expenseRequestService.createDraft(engineerId,
                cmd(LocalDate.of(2026, 8, 21), "交通費", new BigDecimal("1500")));
        ExpenseRequestService.ExpenseRequestDto withReceipt = expenseRequestService.attachReceipt(
                engineerId, draft.id(), "receipt-473.pdf", "application/pdf",
                new java.io.ByteArrayInputStream("%PDF-1.4 receipt-473\n%%EOF".getBytes(StandardCharsets.UTF_8)));

        ExpenseRequestService.ReceiptDownload download = expenseRequestService.downloadReceipt(engineerId, draft.id());
        assertEquals("application/pdf", download.contentType());
        assertEquals("receipt-473.pdf", download.originalName());
        try (java.io.InputStream stream = download.stream()) {
            assertEquals("%PDF-1.4 receipt-473\n%%EOF", new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
        Integer logs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_document_access_log WHERE document_id = ? AND action = 'DOWNLOAD'",
                Integer.class, withReceipt.receiptDocumentId());
        assertNotNull(logs);
        assertTrue(logs >= 1, "ダウンロードのアクセスログが記録されること");
    }

    @Test
    void 管理一覧の母集団が管理者全件とマネージャー配下に分かれ営業は403() {
        long admin = insertUser("管理者");
        long approver = insertUser("管理者");
        long manager = insertUser("マネージャー");
        long sales = insertUser("営業");
        insertRoute(List.of(List.of(approver)));

        long org1 = createOrg();
        long org2 = createOrg();
        long engineer1 = createEngineer(org1);
        long engineer2 = createEngineer(org2);
        // マネージャーはorg1を主所属として管理する（組織scope=org1配下）
        insertManagerAssignment(manager, org1);
        // 管理一覧のownership正本（要員account link→sys_user→tenant）もfixtureへ明示する。
        link(engineer1, admin);
        link(engineer2, approver);

        authenticate(sales, "要員");
        ExpenseRequestService.ExpenseRequestDto e1 = expenseRequestService.createDraft(engineer1,
                cmd(LocalDate.of(2026, 8, 1), "交通費", new BigDecimal("500")));
        ExpenseRequestService.ExpenseRequestDto e2 = expenseRequestService.createDraft(engineer2,
                cmd(LocalDate.of(2026, 8, 2), "立替経費", new BigDecimal("900")));

        // 管理者=全件
        authenticate(admin, "管理者");
        Page<ExpenseRequestService.ExpenseRequestDto> all = expenseRequestService.pageManagement(null, null, 1, 100);
        assertTrue(all.getRecords().stream().anyMatch(d -> d.id().equals(e1.id())));
        assertTrue(all.getRecords().stream().anyMatch(d -> d.id().equals(e2.id())));

        // マネージャー=組織scope配下のみ（org1のengineer1だけ）
        authenticate(manager, "マネージャー");
        Page<ExpenseRequestService.ExpenseRequestDto> scoped = expenseRequestService.pageManagement(null, null, 1, 100);
        assertTrue(scoped.getRecords().stream().anyMatch(d -> d.id().equals(e1.id())));
        assertFalse(scoped.getRecords().stream().anyMatch(d -> d.id().equals(e2.id())));
        BusinessException notInScope = assertThrows(BusinessException.class, () ->
                expenseRequestService.detailManagement(e2.id()));
        assertEquals(404, notInScope.getCode());

        // 営業・HRは管理一覧を参照できない（service層でもfail-closed）
        authenticate(sales, "営業");
        BusinessException denied = assertThrows(BusinessException.class, () ->
                expenseRequestService.pageManagement(null, null, 1, 10));
        assertEquals(403, denied.getCode());
    }

    @Test
    void 管理詳細は要員名と関連顧客案件名と承認状態を返し他tenantの名称は出さない() {
        long admin = insertUser("管理者");
        long approver = insertUser("管理者");
        long engineerId = createEngineer(null);
        link(engineerId, admin);
        insertRoute(List.of(List.of(approver)));
        String suffix = String.valueOf(System.nanoTime());
        jdbcTemplate.update("INSERT INTO m_customer (company_name, tenant_id, deleted_flag) VALUES (?, 'default', 0)",
                "経費詳細顧客-" + suffix);
        long customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = ?", Long.class, "経費詳細顧客-" + suffix);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id, status, deleted_flag) VALUES (?, ?, '募集中', 0)",
                "経費詳細案件-" + suffix, customerId);
        long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name = ?", Long.class, "経費詳細案件-" + suffix);
        jdbcTemplate.update("INSERT INTO m_customer (company_name, tenant_id, deleted_flag) VALUES (?, 'other-tenant', 0)",
                "他tenant顧客-" + suffix);
        long otherCustomerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = ?", Long.class, "他tenant顧客-" + suffix);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id, status, deleted_flag) VALUES (?, ?, '募集中', 0)",
                "他tenant案件-" + suffix, otherCustomerId);
        long otherProjectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name = ?", Long.class, "他tenant案件-" + suffix);

        authenticate(admin, "要員");
        ExpenseRequestService.ExpenseRequestDto draft = expenseRequestService.createDraft(engineerId,
                new ExpenseRequestService.ExpenseDraftCommand(LocalDate.of(2026, 8, 3), "交通費",
                        new BigDecimal("1200"), customerId, projectId, "顧客訪問の交通費"));
        attachReceipt(engineerId, draft.id());
        expenseRequestService.submit(engineerId, draft.id());
        ExpenseRequestService.ExpenseRequestDto other = expenseRequestService.createDraft(engineerId,
                new ExpenseRequestService.ExpenseDraftCommand(LocalDate.of(2026, 8, 4), "交通費",
                        new BigDecimal("800"), otherCustomerId, otherProjectId, "他tenant参照"));

        authenticate(admin, "管理者");
        ExpenseRequestService.ExpenseRequestDto detail = expenseRequestService.detailManagement(draft.id());
        assertTrue(detail.engineerName() != null && detail.engineerName().startsWith("経費テスト要員-"));
        assertEquals("経費詳細顧客-" + suffix, detail.customerName());
        assertEquals("経費詳細案件-" + suffix, detail.projectName());
        assertEquals("顧客訪問の交通費", detail.description());
        assertNotNull(detail.approvalRequestId());
        assertEquals("in_review", detail.approvalStatus());

        ExpenseRequestService.ExpenseRequestDto otherDetail = expenseRequestService.detailManagement(other.id());
        assertNull(otherDetail.customerName());
        assertNull(otherDetail.projectName());
    }

    @Test
    void provider_manualでは承認しても自動連携せず会計連携済にも通知にもならない() {
        systemConfigService.put("expense.accounting.provider", "manual", "テスト用");
        try {
            long applicant = insertUser("管理者");
            long approver = insertUser("管理者");
            long engineerId = createEngineer(null);
            link(engineerId, applicant);
            insertRoute(List.of(List.of(approver)));
            long expenseId = approvedExpense(engineerId, applicant, approver, LocalDate.of(2026, 8, 20), "1300");

            assertEquals(0, scheduler.processDue(100));

            assertEquals(0, jobMapper.selectCount(new LambdaQueryWrapper<ExpenseAccountingJob>()
                    .eq(ExpenseAccountingJob::getExpenseRequestId, expenseId)), "送れないjobを作らない");
            assertEquals("承認済", expenseRequestMapper.selectById(expenseId).getStatus());
            assertEquals(0, countNotification(applicant, "EXPENSE_ACCOUNTING_SENT", "expense-accounting-sent:" + expenseId));
        } finally {
            systemConfigService.put("expense.accounting.provider", "mock", "テスト用");
        }
    }

    @Test
    void provider_freeeではfreee取引の作成を待ってから会計連携済にし通知は1件だけ() {
        systemConfigService.put("expense.accounting.provider", "freee", "テスト用");
        Long integrationJobId = null;
        try {
            long applicant = insertUser("管理者");
            long approver = insertUser("管理者");
            long engineerId = createEngineer(null);
            link(engineerId, applicant);
            insertRoute(List.of(List.of(approver)));
            long expenseId = approvedExpense(engineerId, applicant, approver, LocalDate.of(2026, 8, 21), "1400");

            // 会計・支払連携の送信ジョブが処理中（freee取引はまだ無い）
            integrationJobId = insertExpenseSendJob(expenseId, "RUNNING", null);
            scheduler.createAccountingJobs(100);
            assertFalse(scheduler.dispatchOne(expenseId));

            ExpenseAccountingJob waiting = jobMapper.selectOne(new LambdaQueryWrapper<ExpenseAccountingJob>()
                    .eq(ExpenseAccountingJob::getExpenseRequestId, expenseId));
            assertEquals("PENDING", waiting.getStatus());
            assertEquals(0, waiting.getAttemptCount(), "処理待ちは試行回数を消費しない");
            assertEquals(ExpenseAccountingSender.PENDING, waiting.getLastErrorCode());
            assertEquals("承認済", expenseRequestMapper.selectById(expenseId).getStatus(), "freee取引の作成前に会計連携済にしない");
            assertEquals(0, countNotification(applicant, "EXPENSE_ACCOUNTING_SENT", "expense-accounting-sent:" + expenseId));

            // 送信ジョブが成功（会計側が経費を会計連携済へ進めた）
            jdbcTemplate.update("UPDATE t_integration_job SET status = 'SUCCEEDED', external_id = '4401' WHERE id = ?",
                    integrationJobId);
            jdbcTemplate.update("UPDATE t_expense_request SET status = '会計連携済' WHERE id = ?", expenseId);
            jdbcTemplate.update("UPDATE t_expense_accounting_job SET next_attempt_at = ? WHERE expense_request_id = ?",
                    java.time.LocalDateTime.now().minusMinutes(1), expenseId);

            assertTrue(scheduler.dispatchOne(expenseId));
            ExpenseAccountingJob sent = jobMapper.selectById(waiting.getId());
            assertEquals("SUCCEEDED", sent.getStatus());
            assertEquals("4401", sent.getCorrelationId());
            ExpenseRequest after = expenseRequestMapper.selectById(expenseId);
            assertEquals("会計連携済", after.getStatus());
            assertEquals(waiting.getId(), after.getAccountingJobId());
            assertEquals(1, countNotification(applicant, "EXPENSE_ACCOUNTING_SENT", "expense-accounting-sent:" + expenseId));
        } finally {
            systemConfigService.put("expense.accounting.provider", "mock", "テスト用");
            if (integrationJobId != null) {
                jdbcTemplate.update("DELETE FROM t_integration_job WHERE id = ?", integrationJobId);
            }
        }
    }

    @Test
    void provider_freeeで管理者が送信ジョブを取消すと自動で作り直さず終端にする() {
        systemConfigService.put("expense.accounting.provider", "freee", "テスト用");
        Long integrationJobId = null;
        try {
            long applicant = insertUser("管理者");
            long approver = insertUser("管理者");
            long engineerId = createEngineer(null);
            link(engineerId, applicant);
            insertRoute(List.of(List.of(approver)));
            long expenseId = approvedExpense(engineerId, applicant, approver, LocalDate.of(2026, 8, 22), "1600");

            // 管理者が会計・支払連携の連携ジョブ画面で送信ジョブを取消した
            integrationJobId = insertExpenseSendJob(expenseId, "CANCELLED", null);
            scheduler.createAccountingJobs(100);
            assertFalse(scheduler.dispatchOne(expenseId));

            ExpenseAccountingJob stopped = jobMapper.selectOne(new LambdaQueryWrapper<ExpenseAccountingJob>()
                    .eq(ExpenseAccountingJob::getExpenseRequestId, expenseId));
            assertEquals("FAILED", stopped.getStatus(), "取消は終端（再試行しない）");
            assertEquals(ExpenseAccountingSender.CANCELLED, stopped.getLastErrorCode());
            assertNull(stopped.getNextAttemptAt());

            // 次の実行でも送信ジョブを作り直さない（取消が無効にならない）
            scheduler.createAccountingJobs(100);
            assertFalse(scheduler.dispatchOne(expenseId), "終端のjobは再びclaimされない");
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM t_integration_job WHERE target_type = 'EXPENSE_REQUEST' AND target_id = ? "
                            + "AND job_type = 'EXPENSE_DEAL_SYNC'", Integer.class, expenseId),
                    "取消後に新しい送信ジョブを作らない");
            assertEquals("FAILED", jobMapper.selectById(stopped.getId()).getStatus());
            assertEquals("承認済", expenseRequestMapper.selectById(expenseId).getStatus());
            assertEquals(0, countNotification(applicant, "EXPENSE_ACCOUNTING_SENT", "expense-accounting-sent:" + expenseId));
        } finally {
            systemConfigService.put("expense.accounting.provider", "mock", "テスト用");
            if (integrationJobId != null) {
                jdbcTemplate.update("DELETE FROM t_integration_job WHERE id = ?", integrationJobId);
            }
        }
    }

    /** #735: 領収書必須のため、申請前に領収書を添付する。 */
    private void attachReceipt(long engineerId, long expenseId) {
        expenseRequestService.attachReceipt(engineerId, expenseId, "receipt.pdf", "application/pdf",
                new java.io.ByteArrayInputStream("%PDF-1.4 ok\n%%EOF".getBytes(StandardCharsets.UTF_8)));
    }

    /** 下書き→申請→承認まで進めた経費IDを返す（schedulerは呼ばない）。 */
    private long approvedExpense(long engineerId, long applicant, long approver, LocalDate date, String amount) {
        authenticate(applicant, "要員");
        ExpenseRequestService.ExpenseRequestDto draft = expenseRequestService.createDraft(engineerId,
                cmd(date, "交通費", new BigDecimal(amount)));
        expenseRequestService.attachReceipt(engineerId, draft.id(), "receipt.pdf", "application/pdf",
                new java.io.ByteArrayInputStream("%PDF-1.4 ok\n%%EOF".getBytes(StandardCharsets.UTF_8)));
        ExpenseRequestService.ExpenseRequestDto applied = expenseRequestService.submit(engineerId, draft.id());
        authenticate(approver, "管理者");
        approvalEngineService.approve(applied.approvalRequestId(), approver, "承認します");
        assertEquals("承認済", expenseRequestMapper.selectById(draft.id()).getStatus());
        return draft.id();
    }

    /** 会計・支払連携の経費送信ジョブ（EXPENSE_DEAL_SYNC）を直接置く。schedulerはtest profileで止まっている。 */
    private Long insertExpenseSendJob(long expenseId, String status, String externalId) {
        String key = "EXPENSE:" + expenseId + ":test-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO t_integration_job (connection_id, job_type, target_type, target_id, tenant_id, "
                        + "legal_entity_id, idempotency_key, payload_hash, status, attempt_count, max_attempts, external_id) "
                        + "VALUES (999999, 'EXPENSE_DEAL_SYNC', 'EXPENSE_REQUEST', ?, 'default', 1, ?, ?, ?, 1, 5, ?)",
                expenseId, key, "0".repeat(64), status, externalId);
        return jdbcTemplate.queryForObject("SELECT id FROM t_integration_job WHERE idempotency_key = ?", Long.class, key);
    }

    // ----------------------------------------------------------------
    // ヘルパー
    // ----------------------------------------------------------------

    private ExpenseRequestService.ExpenseDraftCommand cmd(LocalDate date, String category, BigDecimal amount) {
        return new ExpenseRequestService.ExpenseDraftCommand(date, category, amount, null, null, "出張交通費");
    }

    private long countNotification(Long userId, String type, String dedupeKeyBase) {
        // publishInternalは宛先userごとに dedupeKey + "#u" + userId を付与する（R3R-33）。
        return notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getType, type)
                .eq(Notification::getDedupeKey, dedupeKeyBase + "#u" + userId)
                .eq(Notification::getRecipientUserId, userId));
    }

    /**
     * 非同期の即時配達（notificationOutboxExecutor）が結果を書くまで待つ。
     * PENDINGでなくなった行を返す。期限を過ぎたら最後に読んだ行を返し、
     * 呼出し側の状態assertが期待値と実際の値で失敗する（skip・固定sleepはしない）。
     */
    private NotificationOutbox awaitOutboxSettled(Long outboxId) {
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(10).toNanos();
        NotificationOutbox current = outboxMapper.selectById(outboxId);
        while (current != null && "PENDING".equals(current.getStatus())
                && System.nanoTime() - deadline < 0) {
            java.util.concurrent.locks.LockSupport.parkNanos(
                    java.time.Duration.ofMillis(10).toNanos());
            current = outboxMapper.selectById(outboxId);
        }
        assertNotNull(current, "outbox行が消えている");
        return current;
    }

    long insertUser(String role) {
        SysUser user = SysUser.builder()
                .username("exp-" + role + "-" + System.nanoTime())
                .password("x")
                .realName("経費テスト")
                .role(role)
                .tenantId("default")
                .status(1)
                .build();
        sysUserMapper.insert(user);
        return user.getId();
    }

    long createEngineer(Long organizationId) {
        Engineer engineer = Engineer.builder()
                .tenantId("default")
                .fullName("経費テスト要員-" + System.nanoTime())
                .employmentType("正社員")
                .status("Bench")
                .organizationId(organizationId)
                .build();
        engineerMapper.insert(engineer);
        jdbcTemplate.update("DELETE FROM t_engineer_accounting_history WHERE engineer_id = ?", engineer.getId());
        return engineer.getId();
    }

    void link(Long engineerId, Long sysUserId) {
        // 同一テスト内の再実行でも一意になるよう、該当engineer/userの既存linkを先に削除する
        engineerAccountLinkMapper.delete(new LambdaQueryWrapper<EngineerAccountLink>()
                .eq(EngineerAccountLink::getEngineerId, engineerId));
        engineerAccountLinkMapper.delete(new LambdaQueryWrapper<EngineerAccountLink>()
                .eq(EngineerAccountLink::getSysUserId, sysUserId));
        EngineerAccountLink link = new EngineerAccountLink();
        link.setEngineerId(engineerId);
        link.setSysUserId(sysUserId);
        link.setTenantId("default");
        engineerAccountLinkMapper.insert(link);
    }

    long createOrg() {
        String code = "EXPORG-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 70001, ?, ?, '部門', '2026-01-01', '有効')", code, "経費テスト組織-" + System.nanoTime());
        return jdbcTemplate.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
    }

    void insertManagerAssignment(Long managerUserId, Long organizationId) {
        UserOrganization row = new UserOrganization();
        row.setUserId(managerUserId);
        row.setOrganizationId(organizationId);
        row.setPrimaryFlag(1);
        row.setValidFrom(LocalDate.of(2026, 1, 1));
        row.setValidTo(null);
        userOrganizationMapper.insert(row);
    }

    void insertRoute(List<List<Long>> steps) {
        // RouteResolverがversion_no降順で採用するため、routeごとに一意の値を採番する。
        ApprovalRoute route = ApprovalRoute.builder()
                .tenantId("default")
                .requestType("expense.request")
                .organizationId(null)
                .minAmount(null)
                .maxAmount(null)
                .versionNo(ROUTE_SEQ.incrementAndGet())
                .validFrom(LocalDate.now().minusDays(1))
                .activeFlag(1)
                .build();
        approvalRouteMapper.insert(route);
        for (int i = 0; i < steps.size(); i++) {
            int stepNo = i + 1;
            for (Long approverId : steps.get(i)) {
                ApprovalRouteStep step = ApprovalRouteStep.builder()
                        .routeId(route.getId())
                        .stepNo(stepNo)
                        .parallelGroup(stepNo)
                        .approverType("USER")
                        .approverValue(String.valueOf(approverId))
                        .build();
                approvalRouteStepMapper.insert(step);
            }
        }
    }

    void authenticate(long userId, String role) {
        SysUser user = sysUserMapper.selectById(userId);
        user.setRole(role);
        user.setTenantId("default");
        LoginUser principal = new LoginUser(user,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, "n/a", principal.getAuthorities()));
        AccountingTenantContextHolder.setTenantId("default");
    }
}
