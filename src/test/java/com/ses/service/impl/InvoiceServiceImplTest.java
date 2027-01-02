package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.invoice.UnbilledWorkRecordDto;
import com.ses.dto.invoice.InvoicePaymentCreateRequest;
import com.ses.entity.Invoice;
import com.ses.entity.InvoiceItem;
import com.ses.entity.InvoicePayment;
import com.ses.entity.BpPayment;
import com.ses.entity.Customer;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.InvoiceItemMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class InvoiceServiceImplTest {

    @Mock
    private InvoiceMapper invoiceMapper;

    @Mock
    private InvoiceItemMapper invoiceItemMapper;

    @Mock
    private CustomerMapper customerMapper;

    @Mock
    private SystemConfigService systemConfigService;

    @Mock
    private com.ses.service.MonthlyClosingService monthlyClosingService;

    @Mock
    private BpPaymentMapper bpPaymentMapper;

    @Mock
    private com.ses.mapper.InvoicePaymentMapper invoicePaymentMapper;

    @Mock
    private com.ses.service.MailService mailService;

    @Mock
    private com.ses.service.security.DataScopeService dataScopeService;

    @Mock
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @Mock
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    @Mock
    private com.ses.mapper.WorkRecordMapper workRecordMapper;

    @Mock
    private com.ses.service.CustomerContactService customerContactService;

    @Mock
    private com.ses.mapper.BankDepositMapper bankDepositMapper;

    /** フィールド名で注入先を決める（同じ型の ObjectProvider フィールドが他にもあるため）。 */
    @Mock
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.accounting.SalesInvoiceIntegrationService>
            salesInvoiceIntegrationProvider;

    @Mock
    private com.ses.service.accounting.SalesInvoiceIntegrationService salesInvoiceIntegrationService;

    @Mock
    private com.ses.service.AuditLogService auditLogService;

    @Mock
    private com.ses.service.IssuerProfileService issuerProfileService;

    @Mock
    private com.ses.service.EmailTemplateService emailTemplateService;

    @Mock
    private com.ses.mapper.MailDeliveryMapper mailDeliveryMapper;

    @InjectMocks
    private InvoiceServiceImpl invoiceService;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        lenient().when(issuerProfileService.resolve(any(), any())).thenReturn(null);
        lenient().when(issuerProfileService.resolveForDocument(any(), any(), any())).thenReturn(null);
        // ServiceImpl の baseMapper フィールドを手動で注入
        ReflectionTestUtils.setField(invoiceService, "baseMapper", invoiceMapper);
        lenient().when(organizationScopeService.hasFullAccess()).thenReturn(true);
        lenient().when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(1L);
        lenient().when(legalEntityContextService.resolveLegalEntityIdForRead()).thenReturn(1L);
        lenient().when(legalEntityContextService.requireCurrentDate()).thenReturn(LocalDate.now());
        // 督促雛形は種別「請求督促」が既定（#1217）。種別違いの検査は個別テストで上書きする。
        com.ses.entity.EmailTemplate reminderTemplate = new com.ses.entity.EmailTemplate();
        reminderTemplate.setTemplateName("請求督促メール");
        reminderTemplate.setTemplateType(com.ses.entity.EmailTemplate.TYPE_INVOICE_REMINDER);
        lenient().when(emailTemplateService.getById(any())).thenReturn(reminderTemplate);
        // 同日に督促済みの履歴は無いのが既定（#1217）。
        lenient().when(mailDeliveryMapper.selectList(any())).thenReturn(java.util.Collections.emptyList());
        Customer customer = new Customer();
        customer.setId(1L);
        customer.setLegalEntityId(1L);
        lenient().when(customerMapper.selectById(anyLong())).thenReturn(customer);
        lenient().when(invoiceMapper.selectLegalEntityIdsByWorkRecordIds(anyList()))
                .thenAnswer(invocation -> ((List<?>) invocation.getArgument(0)).stream().map(id -> 1L).toList());
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void testGenerate_Success() {
        Long customerId = 1L;
        String billingMonth = "2026-07";

        UnbilledWorkRecordDto dto = new UnbilledWorkRecordDto();
        dto.setWorkRecordId(10L);
        dto.setBillingAmount(new BigDecimal("100000"));
        dto.setEngineerName("山田太郎");
        dto.setProjectName("開発案件");

        when(invoiceMapper.selectUnbilledWorkRecords(customerId, billingMonth))
                .thenReturn(Collections.singletonList(dto));

        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));

        Invoice invoice = invoiceService.generate(customerId, billingMonth);

        assertNotNull(invoice);
        assertEquals("INV-202607-0001", invoice.getInvoiceNo());
        assertEquals(new BigDecimal("100000"), invoice.getSubtotal());
        assertEquals(new BigDecimal("10000"), invoice.getTax());
        assertEquals(new BigDecimal("110000"), invoice.getTotal());

        verify(invoiceMapper, times(1)).insert(any(Invoice.class));
        verify(invoiceItemMapper, times(1)).insert(any(InvoiceItem.class));
    }

    @Test
    void testGenerate_ManagerUsesOnlyOrganizationScopedWorkRecords() {
        Long customerId = 1L;
        String billingMonth = "2026-07";
        UnbilledWorkRecordDto scoped = new UnbilledWorkRecordDto();
        scoped.setWorkRecordId(10L);
        scoped.setBillingAmount(new BigDecimal("100000"));
        scoped.setEngineerName("組織A要員");
        scoped.setProjectName("組織A案件");

        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedOrganizationIds(LocalDate.of(2026, 7, 1)))
                .thenReturn(java.util.Set.of(11L));
        when(organizationScopeService.allowedDirectUserIds(LocalDate.of(2026, 7, 1)))
                .thenReturn(java.util.Set.of());
        when(invoiceMapper.selectUnbilledWorkRecordsScoped(any(), any(), any(), any(), any()))
                .thenReturn(Collections.singletonList(scoped));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));

        invoiceService.generate(customerId, billingMonth);

        verify(invoiceMapper).selectUnbilledWorkRecordsScoped(any(), any(), any(), any(), any());
        verify(invoiceMapper, never()).selectUnbilledWorkRecords(customerId, billingMonth);
    }

    @Test
    void testGenerate_NoUnbilledRecords() {
        Long customerId = 1L;
        String billingMonth = "2026-07";

        when(invoiceMapper.selectUnbilledWorkRecords(customerId, billingMonth))
                .thenReturn(Collections.emptyList());

        assertThrows(BusinessException.class, () -> invoiceService.generate(customerId, billingMonth));
    }

    @Test
    void testGenerateInvoiceNo() {
        String billingMonth = "2026-07";

        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn("INV-202607-0002");

        String nextNo = invoiceService.generateInvoiceNo(billingMonth);
        assertEquals("INV-202607-0003", nextNo);
    }

    @Test
    void testGenerateInvoiceNo_Empty() {
        String billingMonth = "2026-07";

        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);

        String nextNo = invoiceService.generateInvoiceNo(billingMonth);
        assertEquals("INV-202607-0001", nextNo);
    }

    @Test
    void testGenerate_RetriesOnDuplicateInvoiceNoAndSucceeds() {
        Long customerId = 1L;
        String billingMonth = "2026-07";

        UnbilledWorkRecordDto dto = new UnbilledWorkRecordDto();
        dto.setWorkRecordId(10L);
        dto.setBillingAmount(new BigDecimal("100000"));
        dto.setEngineerName("山田太郎");
        dto.setProjectName("開発案件");
        when(invoiceMapper.selectUnbilledWorkRecords(customerId, billingMonth))
                .thenReturn(Collections.singletonList(dto));
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);

        // 1回目のinsertは同時採番の衝突でDuplicateKeyException、2回目で成功する
        when(invoiceMapper.insert(any(Invoice.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("duplicate invoice_no"))
                .thenReturn(1);

        Invoice invoice = invoiceService.generate(customerId, billingMonth);

        assertNotNull(invoice);
        verify(invoiceMapper, times(2)).insert(any(Invoice.class));
    }

    @Test
    void testGenerate_FailsAfterMaxRetries() {
        Long customerId = 1L;
        String billingMonth = "2026-07";

        UnbilledWorkRecordDto dto = new UnbilledWorkRecordDto();
        dto.setWorkRecordId(10L);
        dto.setBillingAmount(new BigDecimal("100000"));
        when(invoiceMapper.selectUnbilledWorkRecords(customerId, billingMonth))
                .thenReturn(Collections.singletonList(dto));
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("duplicate invoice_no"));

        assertThrows(BusinessException.class, () -> invoiceService.generate(customerId, billingMonth));
        verify(invoiceMapper, times(3)).insert(any(Invoice.class));
    }

    @Test
    void testVoidInvoice_Success() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setStatus("未送付");

        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        when(invoiceMapper.selectById(invoiceId)).thenReturn(invoice);
        when(invoiceItemMapper.delete(any())).thenReturn(1);
        when(invoiceMapper.deleteById(invoiceId)).thenReturn(1);

        invoiceService.voidInvoice(invoiceId);

        verify(invoiceItemMapper, times(1)).delete(any());
        verify(invoiceMapper, times(1)).deleteById(invoiceId);
    }

    @Test
    void testVoidInvoice_PaidThrowsException() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setStatus("入金済");

        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        
        InvoicePayment existing = new InvoicePayment();
        existing.setAmount(new BigDecimal("100000"));
        when(invoicePaymentMapper.selectList(any())).thenReturn(java.util.List.of(existing));

        BusinessException ex = assertThrows(BusinessException.class, () -> invoiceService.voidInvoice(invoiceId));
        assertTrue(ex.getMessage().contains("error.invoice.cancelPaidInvoice"));
    }

    @Test
    void testVoidInvoice_NotFoundThrowsException() {
        Long invoiceId = 1L;
        when(invoiceMapper.selectOne(any())).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class, () -> invoiceService.voidInvoice(invoiceId));
        assertTrue(ex.getMessage().contains("error.invoice.notFound"));
    }

    @Test
    void testChangeStatus_InvalidTransition() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setStatus("未送付");

        when(invoiceMapper.selectOne(any())).thenReturn(invoice);

        BusinessException ex = assertThrows(BusinessException.class, () -> invoiceService.changeStatus(invoiceId, "入金済", null));
        assertTrue(ex.getMessage().contains("error.invoice.statusTransitionInvalid"));
    }

    @Test
    void testChangeStatus_ManualPaidRejected() {
        // 入金済への手動遷移は廃止。送付済→入金済 は不正遷移として拒否される（入金行から遷移させる）。
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setStatus("送付済");

        when(invoiceMapper.selectOne(any())).thenReturn(invoice);

        BusinessException ex = assertThrows(BusinessException.class, () -> invoiceService.changeStatus(invoiceId, "入金済", null));
        assertTrue(ex.getMessage().contains("error.invoice.statusTransitionInvalid"));
    }

    @Test
    void testChangeStatus_ManualRevertFromPaidRejected() {
        // 入金済→送付済 の手動巻き戻しも廃止（入金行の削除で表現する）。
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setStatus("入金済");

        when(invoiceMapper.selectOne(any())).thenReturn(invoice);

        BusinessException ex = assertThrows(BusinessException.class, () -> invoiceService.changeStatus(invoiceId, "送付済", null));
        assertTrue(ex.getMessage().contains("error.invoice.statusTransitionInvalid"));
    }

    @Test
    void testChangeStatus_SentToUnsent() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setStatus("送付済");

        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        when(invoiceMapper.updateById(any(Invoice.class))).thenReturn(1);

        invoiceService.changeStatus(invoiceId, "未送付", null);

        verify(invoiceMapper, times(1)).updateById(any(Invoice.class));
    }

    // ===== 債権管理（ar-management / P2） =====

    @Test
    void testResolvePaymentStatus_Boundaries() {
        BigDecimal total = new BigDecimal("110000");
        assertEquals("送付済", InvoiceServiceImpl.resolvePaymentStatus(BigDecimal.ZERO, total, "送付済"));
        assertEquals("一部入金", InvoiceServiceImpl.resolvePaymentStatus(new BigDecimal("50000"), total, "送付済"));
        assertEquals("入金済", InvoiceServiceImpl.resolvePaymentStatus(new BigDecimal("110000"), total, "一部入金"));
        // 手数料込みで到達するケースも paidTotal>=total で入金済
        assertEquals("入金済", InvoiceServiceImpl.resolvePaymentStatus(new BigDecimal("110500"), total, "一部入金"));
    }

    @Test
    void testClassifyBucket_Boundaries() {
        LocalDate asOf = LocalDate.of(2026, 7, 17);
        // 経過0日(当日)=期限内
        assertEquals("notDue", InvoiceServiceImpl.classifyBucket(asOf, asOf));
        // 期限が未来=期限内
        assertEquals("notDue", InvoiceServiceImpl.classifyBucket(asOf.plusDays(5), asOf));
        // 1日超過=1-30
        assertEquals("d1to30", InvoiceServiceImpl.classifyBucket(asOf.minusDays(1), asOf));
        assertEquals("d1to30", InvoiceServiceImpl.classifyBucket(asOf.minusDays(30), asOf));
        // 31日=31-60
        assertEquals("d31to60", InvoiceServiceImpl.classifyBucket(asOf.minusDays(31), asOf));
        assertEquals("d61to90", InvoiceServiceImpl.classifyBucket(asOf.minusDays(61), asOf));
        assertEquals("d91plus", InvoiceServiceImpl.classifyBucket(asOf.minusDays(91), asOf));
        // 期限未設定
        assertEquals("noDueDate", InvoiceServiceImpl.classifyBucket(null, asOf));
    }

    @Test
    void testAging_UnsentGoesToUnsentColumnNotOverdue() {
        // 未送付かつ期限超過の請求書は d31to60 ではなく unsent 列に入る（R2-2）。
        com.ses.dto.invoice.InvoiceBalanceDto unsent = new com.ses.dto.invoice.InvoiceBalanceDto();
        unsent.setCustomerId(1L);
        unsent.setCustomerName("客A");
        unsent.setStatus("未送付");
        unsent.setDueDate(LocalDate.now().minusDays(45)); // 期限超過だが未送付
        unsent.setBalance(new BigDecimal("50000"));
        com.ses.dto.invoice.InvoiceBalanceDto sent = new com.ses.dto.invoice.InvoiceBalanceDto();
        sent.setCustomerId(1L);
        sent.setCustomerName("客A");
        sent.setStatus("送付済");
        sent.setDueDate(LocalDate.now().minusDays(45)); // 31-60日
        sent.setBalance(new BigDecimal("30000"));
        when(invoiceMapper.selectOutstandingBalancesForTenant("default", 1L))
                .thenReturn(java.util.List.of(unsent, sent));

        com.ses.dto.invoice.AgingReportDto report = invoiceService.aging(LocalDate.now());
        assertEquals(0, new BigDecimal("50000").compareTo(report.getTotal().getUnsent()));
        assertEquals(0, new BigDecimal("30000").compareTo(report.getTotal().getD31to60()));
    }

    @Test
    void testAging_営業DataScopeを残高SQLへ渡す() {
        LocalDate asOf = LocalDate.of(2026, 7, 17);
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(dataScopeService.isSalesDataScoped()).thenReturn(true);
        when(dataScopeService.allowedCustomerIds()).thenReturn(java.util.Set.of(7L));

        com.ses.dto.invoice.InvoiceBalanceDto balance = new com.ses.dto.invoice.InvoiceBalanceDto();
        balance.setInvoiceId(11L);
        balance.setCustomerId(7L);
        balance.setCustomerName("客A");
        balance.setStatus("送付済");
        balance.setBalance(new BigDecimal("30000"));
        balance.setDueDate(asOf.minusDays(1));
        when(invoiceMapper.selectOutstandingBalancesScoped(any(), any(), any(), any())).thenReturn(java.util.List.of(balance));

        com.ses.dto.invoice.AgingReportDto report = invoiceService.aging(asOf);

        assertEquals(0, new BigDecimal("30000").compareTo(report.getTotal().getD1to30()));
        verify(invoiceMapper).selectOutstandingBalancesScoped(
                eq("default"), eq(1L), isNull(), eq(java.util.List.of(7L)));
        verify(invoiceMapper, never()).selectOutstandingBalancesForTenant(any(), any());
    }

    @Test
    void testReminderBalances_範囲を残高SQLへ渡し残高0も返す() {
        // #1512: 督促画面の請求額・入金済み・残高。範囲外はSQLで落とし、
        // 入金済み（残高0）も送る前に分かるよう返す。
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        // 組織scopeの基準日は請求月（2026-07）の月初日。一覧・詳細・督促と同一。
        Invoice inv11 = new Invoice();
        inv11.setId(11L);
        inv11.setBillingMonth("2026-07");
        Invoice inv12 = new Invoice();
        inv12.setId(12L);
        inv12.setBillingMonth("2026-07");
        Invoice inv99 = new Invoice();
        inv99.setId(99L);
        inv99.setBillingMonth("2026-07");
        when(invoiceMapper.selectBatchIds(any())).thenReturn(java.util.List.of(inv11, inv12, inv99));
        when(organizationScopeService.allowedInvoiceIds(LocalDate.of(2026, 7, 1)))
                .thenReturn(java.util.Set.of(11L, 12L));
        when(dataScopeService.isSalesDataScoped()).thenReturn(true);
        when(dataScopeService.allowedCustomerIds()).thenReturn(java.util.Set.of(7L));
        com.ses.dto.invoice.InvoiceBalanceDto partial = new com.ses.dto.invoice.InvoiceBalanceDto();
        partial.setInvoiceId(11L);
        partial.setTotal(new BigDecimal("100000"));
        partial.setPaidTotal(new BigDecimal("40000"));
        partial.setBalance(new BigDecimal("60000"));
        com.ses.dto.invoice.InvoiceBalanceDto paid = new com.ses.dto.invoice.InvoiceBalanceDto();
        paid.setInvoiceId(12L);
        paid.setTotal(new BigDecimal("50000"));
        paid.setPaidTotal(new BigDecimal("50000"));
        paid.setBalance(BigDecimal.ZERO);
        when(invoiceMapper.selectReminderBalances(any(), any(), any(), any(), any()))
                .thenReturn(java.util.List.of(partial, paid));

        var rows = invoiceService.reminderBalances(java.util.List.of(11L, 12L, 99L, 11L));

        assertEquals(2, rows.size());
        assertEquals(0, BigDecimal.ZERO.compareTo(rows.get(1).getBalance()));
        verify(invoiceMapper).selectReminderBalances(eq("default"), eq(1L),
                eq(java.util.List.of(11L, 12L, 99L)),
                org.mockito.ArgumentMatchers.argThat(ids -> ids != null
                        && new java.util.HashSet<>(ids).equals(java.util.Set.of(11L, 12L))),
                eq(java.util.List.of(7L)));
        verify(organizationScopeService).allowedInvoiceIds(LocalDate.of(2026, 7, 1));
        verify(organizationScopeService, never()).allowedInvoiceIds(LocalDate.now());
    }

    @Test
    void testReminderBalances_請求月ごとに組織scope基準日を変える() {
        // #1512 review 中1: 異動前組織の過去月請求書は当時の基準日で可視、
        // 異動先組織の過去月請求書は当時担当外なら返さない。
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        Invoice past = new Invoice();
        past.setId(21L);
        past.setBillingMonth("2026-01");
        Invoice current = new Invoice();
        current.setId(22L);
        current.setBillingMonth("2026-07");
        Invoice blankMonth = new Invoice();
        blankMonth.setId(23L);
        blankMonth.setBillingMonth(null);
        when(invoiceMapper.selectBatchIds(any()))
                .thenReturn(java.util.List.of(past, current, blankMonth));
        when(organizationScopeService.allowedInvoiceIds(LocalDate.of(2026, 1, 1)))
                .thenReturn(java.util.Set.of(21L));
        when(organizationScopeService.allowedInvoiceIds(LocalDate.of(2026, 7, 1)))
                .thenReturn(java.util.Set.of());
        when(organizationScopeService.allowedInvoiceIds(LocalDate.now()))
                .thenReturn(java.util.Set.of(23L));
        when(dataScopeService.isSalesDataScoped()).thenReturn(false);
        when(invoiceMapper.selectReminderBalances(any(), any(), any(), any(), any()))
                .thenReturn(java.util.List.of());

        invoiceService.reminderBalances(java.util.List.of(21L, 22L, 23L));

        verify(invoiceMapper).selectReminderBalances(eq("default"), eq(1L),
                eq(java.util.List.of(21L, 22L, 23L)),
                org.mockito.ArgumentMatchers.argThat(ids -> ids != null
                        && new java.util.HashSet<>(ids).equals(java.util.Set.of(21L, 23L))),
                isNull());
    }

    @Test
    void testListPayments_他法人の請求書は詳細と同じく拒否する() {
        // #1537: 入金一覧だけ他法人の入金記録・残高が見えていた。
        Invoice invoice = new Invoice();
        invoice.setId(55L);
        invoice.setCustomerId(7L);
        invoice.setLegalEntityId(2L);
        when(invoiceMapper.selectById(55L)).thenReturn(invoice);
        Customer customer = new Customer();
        customer.setId(7L);
        customer.setLegalEntityId(2L);
        when(customerMapper.selectById(7L)).thenReturn(customer);
        // 現在法人は1（setUpの既定）。assertCurrentが詳細と同じく403にする。
        org.mockito.Mockito.doThrow(com.ses.common.exception.BusinessException.of(403, "LEGAL_ENTITY_MISMATCH"))
                .when(legalEntityContextService).assertCurrent(2L);

        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> invoiceService.listPayments(55L));
        verify(invoicePaymentMapper, never()).selectList(any());
    }

    @Test
    void testPageForList_一覧クエリに法人条件を付ける() {
        // #1537: 一覧も詳細と同じ法人範囲。請求書・顧客の両法人・未削除・tenant条件が入る。
        var source = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<Invoice>(1, 20, 0);
        source.setRecords(java.util.List.of());
        when(invoiceMapper.selectPage(any(), any())).thenReturn(source);
        var query = new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Invoice>();

        invoiceService.pageForList(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 20), query);

        String sql = query.getSqlSegment();
        assertTrue(sql.contains("legal_entity_id"), "一覧クエリに法人条件: " + sql);
        assertTrue(sql.contains("EXISTS (SELECT 1 FROM m_customer c WHERE c.id = t_invoice.customer_id"),
                "一覧クエリに顧客法人EXISTS条件: " + sql);
        assertTrue(sql.contains("c.deleted_flag = 0") && sql.contains("c.tenant_id =")
                && sql.contains("c.legal_entity_id ="),
                "顧客の未削除・tenant・法人一致条件: " + sql);
    }

    @Test
    void testListReminders_他法人の請求書は詳細と同じく拒否する() {
        // #1537 review 高3-1: 督促履歴も他法人の宛先・件名・請求番号を漏らさない。
        Invoice invoice = new Invoice();
        invoice.setId(56L);
        invoice.setCustomerId(7L);
        invoice.setLegalEntityId(2L);
        when(invoiceMapper.selectById(56L)).thenReturn(invoice);
        Customer customer = new Customer();
        customer.setId(7L);
        customer.setLegalEntityId(2L);
        when(customerMapper.selectById(7L)).thenReturn(customer);
        org.mockito.Mockito.doThrow(com.ses.common.exception.BusinessException.of(403, "LEGAL_ENTITY_MISMATCH"))
                .when(legalEntityContextService).assertCurrent(2L);

        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> invoiceService.listReminders(56L));
        verify(mailDeliveryMapper, never()).selectList(any());
    }

    @Test
    void testAssertAccessibleLegalEntity_存在しない場合は404他法人は403() {
        when(invoiceMapper.selectById(999L)).thenReturn(null);
        BusinessException notFound = assertThrows(BusinessException.class,
                () -> invoiceService.assertAccessibleLegalEntity(999L));
        assertEquals(404, notFound.getCode());

        Invoice other = new Invoice();
        other.setId(57L);
        other.setCustomerId(7L);
        other.setLegalEntityId(2L);
        when(invoiceMapper.selectById(57L)).thenReturn(other);
        Customer customer = new Customer();
        customer.setId(7L);
        customer.setLegalEntityId(2L);
        when(customerMapper.selectById(7L)).thenReturn(customer);
        org.mockito.Mockito.doThrow(BusinessException.of(403, "LEGAL_ENTITY_MISMATCH"))
                .when(legalEntityContextService).assertCurrent(2L);

        BusinessException forbidden = assertThrows(BusinessException.class,
                () -> invoiceService.assertAccessibleLegalEntity(57L));
        assertEquals(403, forbidden.getCode());
    }

    @Test
    void testSendReminders_他法人請求書の失敗結果に請求番号を含めない() {
        // #1537 review 高3-4: 法人検証前にinvoiceNoを代入すると失敗応答で番号が漏れる。
        Invoice other = new Invoice();
        other.setId(58L);
        other.setInvoiceNo("INV-SECRET-2");
        other.setCustomerId(7L);
        other.setLegalEntityId(2L);
        when(invoiceMapper.selectById(58L)).thenReturn(other);
        Customer customer = new Customer();
        customer.setId(7L);
        customer.setLegalEntityId(2L);
        when(customerMapper.selectById(7L)).thenReturn(customer);
        org.mockito.Mockito.doThrow(BusinessException.of(403, "LEGAL_ENTITY_MISMATCH"))
                .when(legalEntityContextService).assertCurrent(2L);

        var results = invoiceService.sendReminders(java.util.List.of(58L), 7L, LocalDate.now());

        assertEquals(1, results.size());
        assertEquals("FAILED", results.get(0).getStatus());
        assertNull(results.get(0).getInvoiceNo(), "他法人の請求番号を返さない");
        verify(mailService, never()).sendWithTemplate(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void testReminderBalances_法人未確定時は対象請求書の読込前に403で止める() {
        // #1537 review 低1: selectBatchIdsより先に法人判定する。
        when(legalEntityContextService.resolveLegalEntityIdForRead())
                .thenThrow(BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED"));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> invoiceService.reminderBalances(java.util.List.of(11L)));
        assertEquals(403, ex.getCode());
        // #1851: 理由と直し方が分かるkeyにする
        assertEquals("error.invoice.legalEntityAmbiguous", ex.getMessageKey());
        verify(invoiceMapper, never()).selectBatchIds(any());
        verify(invoiceMapper, never()).selectReminderBalances(any(), any(), any(), any(), any());
    }

    @Test
    void testAddPayment_マネージャーは請求対象月の組織scope外を拒否する() {
        Invoice invoice = new Invoice();
        invoice.setId(55L);
        invoice.setCustomerId(7L);
        invoice.setLegalEntityId(1L);
        invoice.setBillingMonth("2026-07");
        invoice.setStatus("送付済");
        invoice.setTotal(new BigDecimal("100000"));
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedInvoiceIds(LocalDate.of(2026, 7, 1)))
                .thenReturn(java.util.Set.of());

        InvoicePaymentCreateRequest request = new InvoicePaymentCreateRequest();
        request.setAmount(new BigDecimal("1000"));
        request.setPaidDate(LocalDate.of(2026, 7, 20));

        assertThrows(BusinessException.class, () -> invoiceService.addPayment(55L, request));

        verify(organizationScopeService).allowedInvoiceIds(LocalDate.of(2026, 7, 1));
        verify(invoicePaymentMapper, never()).insert(any(InvoicePayment.class));
    }

    @Test
    void testAddPayment_PartialSetsPartiallyPaid() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setTotal(new BigDecimal("110000"));
        invoice.setStatus("送付済");
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);

        com.ses.dto.invoice.InvoicePaymentCreateRequest req = new com.ses.dto.invoice.InvoicePaymentCreateRequest();
        req.setAmount(new BigDecimal("50000"));
        req.setPaidDate(LocalDate.of(2026, 7, 10));

        InvoicePayment newPayment = new InvoicePayment();
        newPayment.setAmount(new BigDecimal("50000"));
        newPayment.setPaidDate(LocalDate.of(2026, 7, 10));

        // sumPaid（既存なし）→ insert後 recalc（新1件）
        when(invoicePaymentMapper.selectList(any()))
                .thenReturn(java.util.Collections.emptyList())
                .thenReturn(java.util.List.of(newPayment));
        when(invoicePaymentMapper.insert(any(InvoicePayment.class))).thenReturn(1);

        invoiceService.addPayment(invoiceId, req);

        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Invoice>> cap =
                org.mockito.ArgumentCaptor.captor();
        verify(invoiceMapper).update(any(), cap.capture());
        assertTrue(cap.getValue().getParamNameValuePairs().containsValue("一部入金"));
    }

    @Test
    void testAddPayment_OverPaymentRejected() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setTotal(new BigDecimal("110000"));
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);

        InvoicePayment existing = new InvoicePayment();
        existing.setAmount(new BigDecimal("100000"));
        when(invoicePaymentMapper.selectList(any())).thenReturn(java.util.List.of(existing));

        com.ses.dto.invoice.InvoicePaymentCreateRequest req = new com.ses.dto.invoice.InvoicePaymentCreateRequest();
        req.setAmount(new BigDecimal("20000"));
        req.setPaidDate(LocalDate.now());

        BusinessException ex = assertThrows(BusinessException.class,
                () -> invoiceService.addPayment(invoiceId, req));
        assertTrue(ex.getMessage().contains("error.invoice.overPayment"));
        verify(invoicePaymentMapper, never()).insert(any(InvoicePayment.class));
    }

    @Test
    void testAddPayment_VoidedOrMissingInvoiceRejected() {
        when(invoiceMapper.selectOne(any())).thenReturn(null);
        com.ses.dto.invoice.InvoicePaymentCreateRequest req = new com.ses.dto.invoice.InvoicePaymentCreateRequest();
        req.setAmount(new BigDecimal("1000"));
        req.setPaidDate(LocalDate.now());
        BusinessException ex = assertThrows(BusinessException.class, () -> invoiceService.addPayment(9L, req));
        assertTrue(ex.getMessage().contains("error.invoice.notFound"));
    }

    @Test
    void testAddPayment_OnUnsentAllowed() {
        // 先行入金は実務で発生するため許可され、ステータスは一部入金へ。
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setTotal(new BigDecimal("110000"));
        invoice.setStatus("未送付");
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);

        com.ses.dto.invoice.InvoicePaymentCreateRequest req = new com.ses.dto.invoice.InvoicePaymentCreateRequest();
        req.setAmount(new BigDecimal("30000"));
        req.setPaidDate(LocalDate.now());

        InvoicePayment newPayment = new InvoicePayment();
        newPayment.setAmount(new BigDecimal("30000"));
        newPayment.setPaidDate(LocalDate.now());
        when(invoicePaymentMapper.selectList(any()))
                .thenReturn(java.util.Collections.emptyList())
                .thenReturn(java.util.List.of(newPayment));
        when(invoicePaymentMapper.insert(any(InvoicePayment.class))).thenReturn(1);

        assertDoesNotThrow(() -> invoiceService.addPayment(invoiceId, req));
        verify(invoicePaymentMapper, times(1)).insert(any(InvoicePayment.class));
    }

    @Test
    void testDeletePayment_RollsBackToSent() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setTotal(new BigDecimal("110000"));
        // 送付済みの請求書（sent_atが正本。未送付なら未送付へ戻る。#622）
        invoice.setStatus("一部入金");
        invoice.setSentAt(java.time.LocalDateTime.of(2026, 7, 1, 10, 0));
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);

        InvoicePayment existing = new InvoicePayment();
        existing.setId(5L);
        existing.setInvoiceId(invoiceId);
        when(invoicePaymentMapper.selectById(5L)).thenReturn(existing);
        when(invoicePaymentMapper.update(isNull(), any())).thenReturn(1);
        // recalc: 取消後は有効0件
        when(invoicePaymentMapper.selectList(any())).thenReturn(java.util.Collections.emptyList());

        invoiceService.deletePayment(invoiceId, 5L);

        verify(invoicePaymentMapper, never()).deleteById(5L);
        verify(invoicePaymentMapper).update(isNull(), any());
        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<Invoice>> cap =
                org.mockito.ArgumentCaptor.captor();
        verify(invoiceMapper).update(any(), cap.capture());
        assertTrue(cap.getValue().getParamNameValuePairs().containsValue("送付済"));
    }

    @Test
    void testSendReminder_MissingEmail() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setStatus("送付済");
        invoice.setCustomerId(5L);
        invoice.setLegalEntityId(1L);
        invoice.setTotal(new BigDecimal("110000"));
        invoice.setDueDate(LocalDate.now().minusDays(5));
        when(invoiceMapper.selectById(invoiceId)).thenReturn(invoice);
        com.ses.entity.Customer c = com.ses.entity.Customer.builder()
                .companyName("客A").legalEntityId(1L).build();
        when(customerMapper.selectById(5L)).thenReturn(c);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> invoiceService.sendReminder(invoiceId, 1L));
        assertTrue(ex.getMessage().contains("error.invoice.customerEmailMissing"));
    }

    @Test
    void testSendReminder_NotOverdueRejected() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setStatus("送付済");
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setDueDate(LocalDate.now().plusDays(5));
        when(invoiceMapper.selectById(invoiceId)).thenReturn(invoice);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> invoiceService.sendReminder(invoiceId, 1L));
        assertTrue(ex.getMessage().contains("error.invoice.reminderNotAllowed"));
    }

    @Test
    void testSendReminder_Success() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setStatus("一部入金");
        invoice.setCustomerId(5L);
        invoice.setLegalEntityId(1L);
        invoice.setInvoiceNo("INV-202607-0001");
        invoice.setTotal(new BigDecimal("110000"));
        invoice.setDueDate(LocalDate.now().minusDays(10));
        when(invoiceMapper.selectById(invoiceId)).thenReturn(invoice);
        com.ses.entity.Customer c = com.ses.entity.Customer.builder()
                .companyName("客A").contactEmail("ap@example.com").legalEntityId(1L).build();
        when(customerMapper.selectById(5L)).thenReturn(c);
        when(invoicePaymentMapper.selectList(any())).thenReturn(java.util.Collections.emptyList());
        when(mailService.sendWithTemplate(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new com.ses.dto.mail.MailDispatchResult(1L, "QUEUED"));

        var result = invoiceService.sendReminder(invoiceId, 7L);
        assertEquals("QUEUED", result.getStatus());
        verify(mailService, times(1)).sendWithTemplate(eq(7L), any(), eq("ap@example.com"), eq(1L), isNull(), isNull(),
                eq(com.ses.entity.MailDelivery.PURPOSE_INVOICE_REMINDER));
    }

    @Test
    void testSendReminder_UsesSelectedActiveContact() {
        Long invoiceId = 2L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setStatus("送付済");
        invoice.setCustomerId(5L);
        invoice.setLegalEntityId(1L);
        invoice.setInvoiceNo("INV-202607-0002");
        invoice.setTotal(new BigDecimal("110000"));
        invoice.setDueDate(LocalDate.now().minusDays(10));
        when(invoiceMapper.selectById(invoiceId)).thenReturn(invoice);
        when(customerMapper.selectById(5L)).thenReturn(com.ses.entity.Customer.builder()
                .companyName("客A").contactEmail("legacy@example.com").legalEntityId(1L).build());
        when(customerContactService.resolveRecipientEmail(5L, 88L, LocalDate.now()))
                .thenReturn("current@example.com");
        when(invoicePaymentMapper.selectList(any())).thenReturn(java.util.Collections.emptyList());
        when(mailService.sendWithTemplate(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new com.ses.dto.mail.MailDispatchResult(2L, "QUEUED"));

        var result = invoiceService.sendReminder(invoiceId, 7L, 88L);
        assertEquals("QUEUED", result.getStatus());
        verify(mailService).sendWithTemplate(eq(7L), any(), eq("current@example.com"), eq(invoiceId), eq(88L), isNull(),
                eq(com.ses.entity.MailDelivery.PURPOSE_INVOICE_REMINDER));
    }

    @Test
    void testChangeBpPaymentStatus_NotFound() {
        when(bpPaymentMapper.selectByIdForUpdate(anyLong())).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class, () -> invoiceService.changeBpPaymentStatus(1L, "支払済", null));
        assertTrue(ex.getMessage().contains("error.invoice.bpPaymentNotFound"));
    }

    @Test
    void testChangeBpPaymentStatus_ClearPaidDate() {
        BpPayment bp = new BpPayment();
        bp.setId(1L);
        bp.setStatus("支払済");
        when(bpPaymentMapper.selectByIdForUpdate(1L)).thenReturn(bp);
        when(bpPaymentMapper.update(any(), any())).thenReturn(1);

        invoiceService.changeBpPaymentStatus(1L, "未払", null);

        verify(bpPaymentMapper, times(1)).update(any(), any());
    }

    @Test
    void testChangeBpPaymentStatus_InvalidStatus() {
        BpPayment bp = new BpPayment();
        bp.setId(1L);
        when(bpPaymentMapper.selectByIdForUpdate(1L)).thenReturn(bp);

        BusinessException ex = assertThrows(BusinessException.class, () -> invoiceService.changeBpPaymentStatus(1L, "済", null));
        assertTrue(ex.getMessage().contains("error.invoice.statusInvalid"));
    }

    // ===== WS-F: 支払期限・適格請求書対応 =====

    @Test
    void testCalcDueDate_NextMonthEnd() {
        assertEquals(LocalDate.of(2026, 8, 31), InvoiceServiceImpl.calcDueDate("2026-07", "next-month-end"));
    }

    @Test
    void testCalcDueDate_NextNextMonthEnd() {
        assertEquals(LocalDate.of(2026, 9, 30), InvoiceServiceImpl.calcDueDate("2026-07", "next-next-month-end"));
    }

    @Test
    void testCalcDueDate_InvalidRuleDefaultsToNextMonthEnd() {
        assertEquals(LocalDate.of(2026, 8, 31), InvoiceServiceImpl.calcDueDate("2026-07", "bogus"));
    }

    @Test
    void testCalcDueDate_HandlesMonthEndBoundary() {
        // 2026-01 の翌月末は 2026-02-28（月末補正）
        assertEquals(LocalDate.of(2026, 2, 28), InvoiceServiceImpl.calcDueDate("2026-01", "next-month-end"));
    }

    @Test
    void testGenerate_SetsDueDate() {
        Long customerId = 1L;
        String billingMonth = "2026-07";

        UnbilledWorkRecordDto dto = new UnbilledWorkRecordDto();
        dto.setWorkRecordId(10L);
        dto.setBillingAmount(new BigDecimal("100000"));
        dto.setEngineerName("山田太郎");
        dto.setProjectName("開発案件");
        when(invoiceMapper.selectUnbilledWorkRecords(customerId, billingMonth))
                .thenReturn(Collections.singletonList(dto));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));
        when(systemConfigService.getString(any(), any())).thenReturn("next-month-end");

        Invoice invoice = invoiceService.generate(customerId, billingMonth);

        assertEquals(LocalDate.of(2026, 8, 31), invoice.getDueDate());
    }

// #252: 一覧の各行に顧客名が付き、顧客は一括取得されること。
    @Test
    void testPageForList_PopulatesCustomerNames() {
        Invoice first = new Invoice();
        first.setId(11L);
        first.setCustomerId(29L);
        first.setInvoiceNo("INV-202611-0020");
        Invoice second = new Invoice();
        second.setId(12L);
        second.setCustomerId(30L);
        second.setInvoiceNo("INV-202611-0021");
        var source = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<Invoice>(1, 20, 2);
        source.setRecords(List.of(first, second));
        when(invoiceMapper.selectPage(any(), any())).thenReturn(source);
        Customer c29 = new Customer();
        c29.setId(29L);
        c29.setCompanyName("架空茜台テクノロジーズ株式会社");
        Customer c30 = new Customer();
        c30.setId(30L);
        c30.setCompanyName("検証顧客B株式会社");
        when(customerMapper.selectBatchIds(any())).thenReturn(List.of(c29, c30));

        var result = invoiceService.pageForList(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 20),
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<>());

        assertEquals(2, result.getTotal());
        assertEquals("架空茜台テクノロジーズ株式会社", result.getRecords().get(0).getCustomerName());
        assertEquals("検証顧客B株式会社", result.getRecords().get(1).getCustomerName());
        assertEquals("INV-202611-0020", result.getRecords().get(0).getInvoiceNo());
    }

    // #999: 一部返還した請求書の一覧行は、入金残高の基準になる実効請求額を持つこと。
    @Test
    void testPageForList_EffectiveTotalSubtractsReturns() {
        Invoice original = new Invoice();
        original.setId(11L);
        original.setCustomerId(29L);
        original.setInvoiceNo("INV-202611-0002");
        original.setTotal(new BigDecimal("1431526"));
        original.setStatus("一部返還");
        Invoice returned = new Invoice();
        returned.setId(12L);
        returned.setCustomerId(29L);
        returned.setInvoiceType("RETURN");
        returned.setOriginalInvoiceId(11L);
        returned.setTotal(new BigDecimal("-68750"));
        var source = new com.baomidou.mybatisplus.extension.plugins.pagination.Page<Invoice>(1, 20, 2);
        source.setRecords(List.of(original, returned));
        when(invoiceMapper.selectPage(any(), any())).thenReturn(source);
        Customer customer = new Customer();
        customer.setId(29L);
        customer.setCompanyName("検証顧客株式会社");
        when(customerMapper.selectBatchIds(any())).thenReturn(List.of(customer));
        Invoice returnRow1 = new Invoice();
        returnRow1.setOriginalInvoiceId(11L);
        returnRow1.setTotal(new BigDecimal("-55000"));
        Invoice returnRow2 = new Invoice();
        returnRow2.setOriginalInvoiceId(11L);
        returnRow2.setTotal(new BigDecimal("-13750"));
        when(invoiceMapper.selectList(any())).thenReturn(List.of(returnRow1, returnRow2));

        var result = invoiceService.pageForList(
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 20),
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<>());

        // 1,431,526 - 55,000 - 13,750 = 1,362,776（入金 1,362,776 で残高0になる基準）
        assertEquals(0, new BigDecimal("-68750").compareTo(result.getRecords().get(0).getReturnedTotal()));
        assertEquals(0, new BigDecimal("1362776").compareTo(result.getRecords().get(0).getEffectiveTotal()));
        // 返還請求書自身の実効額はそのままの合計（負額）で、返還合計は0。
        assertEquals(0, BigDecimal.ZERO.compareTo(result.getRecords().get(1).getReturnedTotal()));
        assertEquals(0, new BigDecimal("-68750").compareTo(result.getRecords().get(1).getEffectiveTotal()));
    }

    @Test
    void testDetail_PopulatesQualifiedInvoiceInfo() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(5L);
        invoice.setLegalEntityId(1L);
        when(invoiceMapper.selectById(invoiceId)).thenReturn(invoice);
        when(customerMapper.selectById(5L)).thenReturn(legalCustomer(5L));
        when(invoiceItemMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(systemConfigService.getString("company.name", "")).thenReturn("株式会社テスト");
        when(systemConfigService.getString("company.invoice-registration-number", "")).thenReturn("T1234567890123");
        when(systemConfigService.getString("company.address", "")).thenReturn("東京都千代田区");
        when(systemConfigService.getString("company.bank-info", "")).thenReturn("検証銀行 本店 普通 1234567");
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.08"));

        var detail = invoiceService.detail(invoiceId);

        assertEquals("株式会社テスト", detail.getCompanyName());
        assertEquals("T1234567890123", detail.getCompanyRegistrationNumber());
        assertEquals("東京都千代田区", detail.getCompanyAddress());
        // #254: 印刷画面の振込先はPDFと同じ company.bank-info を返す
        assertEquals("検証銀行 本店 普通 1234567", detail.getCompanyBankInfo());
        // 0.08 → "8"（パーセント表記）
        assertEquals("8", detail.getTaxRatePercent());
    }

    // ===== R8: 請求書への適用税率の保存 =====

    @Test
    void testGenerate_SavesTaxRateAtIssue() {
        Long customerId = 1L;
        String billingMonth = "2026-07";

        UnbilledWorkRecordDto dto = new UnbilledWorkRecordDto();
        dto.setWorkRecordId(10L);
        dto.setBillingAmount(new BigDecimal("100000"));
        when(invoiceMapper.selectUnbilledWorkRecords(customerId, billingMonth))
                .thenReturn(Collections.singletonList(dto));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));

        Invoice invoice = invoiceService.generate(customerId, billingMonth);

        // 生成時点の税率が保存されること
        assertEquals(0, new BigDecimal("0.10").compareTo(invoice.getTaxRate()));
    }

    @Test
    void testDetail_UsesSavedTaxRateOverCurrentConfig() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(5L);
        invoice.setLegalEntityId(1L);
        invoice.setTaxRate(new BigDecimal("0.10")); // 生成時点は10%
        when(invoiceMapper.selectById(invoiceId)).thenReturn(invoice);
        when(customerMapper.selectById(5L)).thenReturn(legalCustomer(5L));
        when(invoiceItemMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(systemConfigService.getString(any(), any())).thenReturn("");
        // 現在の設定は8%に改定済みだが、保存値(10%)が優先されること
        lenient().when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.08"));

        var detail = invoiceService.detail(invoiceId);

        assertEquals("10", detail.getTaxRatePercent());
    }

    @Test
    void testDetail_FallsBackToConfigWhenTaxRateNull() {
        Long invoiceId = 1L;
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(5L);
        invoice.setLegalEntityId(1L);
        invoice.setTaxRate(null); // 本対応以前の既存行
        when(invoiceMapper.selectById(invoiceId)).thenReturn(invoice);
        when(customerMapper.selectById(5L)).thenReturn(legalCustomer(5L));
        when(invoiceItemMapper.selectList(any())).thenReturn(Collections.emptyList());
        when(systemConfigService.getString(any(), any())).thenReturn("");
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));

        var detail = invoiceService.detail(invoiceId);

        assertEquals("10", detail.getTaxRatePercent());
    }

    // ===== payment-reconciliation (FR-09) との整合 =====

    /**
     * 入金消込で作られた入金を削除したら、銀行入金明細の消込も取り消して未消込へ戻す。
     *
     * <p>t_bank_deposit.matched_payment_id は t_invoice_payment を ON DELETE RESTRICT で
     * 参照しており、t_invoice_payment は物理削除。解除せずに削除するとFK違反で500になり、
     * 誤った自動消込を取り消す手段が無くなる（消込解除APIも存在しない）。
     */
    @Test
    void deletePayment_消込済みの銀行入金を未消込へ戻してから削除する() {
        Long invoiceId = 1L;
        Long paymentId = 55L;

        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(9L);
        invoice.setLegalEntityId(1L);
        invoice.setTotal(new BigDecimal("110000"));
        invoice.setStatus("送付済");
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);

        com.ses.entity.InvoicePayment payment = new com.ses.entity.InvoicePayment();
        payment.setId(paymentId);
        payment.setInvoiceId(invoiceId);
        payment.setAmount(new BigDecimal("110000"));
        when(invoicePaymentMapper.selectById(paymentId)).thenReturn(payment);
        when(invoicePaymentMapper.selectList(any())).thenReturn(java.util.List.of());

        invoiceService.deletePayment(invoiceId, paymentId);

        // 消込解除が「入金の非破壊取消より先に」行われること
        org.mockito.InOrder inOrder = inOrder(bankDepositMapper, invoicePaymentMapper);
        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<com.ses.entity.BankDeposit>> captor =
                org.mockito.ArgumentCaptor.captor();
        inOrder.verify(bankDepositMapper).update(isNull(), captor.capture());
        inOrder.verify(invoicePaymentMapper).update(isNull(), any());
        verify(invoicePaymentMapper, never()).deleteById(paymentId);

        String setSql = captor.getValue().getSqlSet();
        assertTrue(setSql.contains("status"), setSql);
        assertTrue(setSql.contains("matched_invoice_id"), setSql);
        assertTrue(setSql.contains("matched_payment_id"), setSql);
    }

    private Invoice sentInvoiceForPaymentDelete(Long invoiceId, Long paymentId) {
        Invoice invoice = new Invoice();
        invoice.setId(invoiceId);
        invoice.setCustomerId(9L);
        invoice.setLegalEntityId(1L);
        invoice.setTotal(new BigDecimal("110000"));
        invoice.setStatus("送付済");
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        InvoicePayment payment = new InvoicePayment();
        payment.setId(paymentId);
        payment.setInvoiceId(invoiceId);
        payment.setAmount(new BigDecimal("110000"));
        when(invoicePaymentMapper.selectById(paymentId)).thenReturn(payment);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of());
        com.ses.entity.BankDeposit deposit = new com.ses.entity.BankDeposit();
        deposit.setId(77L);
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(deposit));
        when(salesInvoiceIntegrationProvider.getIfAvailable()).thenReturn(salesInvoiceIntegrationService);
        return invoice;
    }

    /** F2: freeeへ反映済みの消込を取り消すときは削除を拒否せず、freeeで手動の取消が必要な旨を返して監査に残す。 */
    @Test
    void deletePayment_freeeへ反映済みの消込を取り消すと警告を返して監査に残し削除は続ける() {
        sentInvoiceForPaymentDelete(1L, 56L);
        when(salesInvoiceIntegrationService.releaseDepositReconcile(77L, 56L))
                .thenReturn("accounting.depositReconcile.releasedAfterSync");

        com.ses.dto.invoice.InvoicePaymentDeleteResult result = invoiceService.deletePayment(1L, 56L);

        assertEquals(List.of("accounting.depositReconcile.releasedAfterSync"), result.getWarnings());
        verify(invoicePaymentMapper).update(isNull(), any());
        verify(invoicePaymentMapper, never()).deleteById(56L);
        verify(auditLogService).record(any(), org.mockito.ArgumentMatchers.eq("DELETE"),
                org.mockito.ArgumentMatchers.eq("/api/invoices/1/payments/56"), org.mockito.ArgumentMatchers.eq(200),
                org.mockito.ArgumentMatchers.eq("FREEE_UNRECONCILE_REQUIRED"), org.mockito.ArgumentMatchers.eq(false));
    }

    /** F2: freeeへの反映の後始末が失敗しても入金の削除は止めず、freeeの状態を確認できない旨を安全側で返す。 */
    @Test
    void deletePayment_freee反映の後始末に失敗しても削除は続け確認を促す() {
        sentInvoiceForPaymentDelete(1L, 57L);
        when(salesInvoiceIntegrationService.releaseDepositReconcile(77L, 57L))
                .thenThrow(new IllegalStateException("job table unavailable"));

        com.ses.dto.invoice.InvoicePaymentDeleteResult result = invoiceService.deletePayment(1L, 57L);

        assertEquals(List.of("accounting.depositReconcile.releasedWhileSyncing"), result.getWarnings());
        verify(invoicePaymentMapper).update(isNull(), any());
        verify(invoicePaymentMapper, never()).deleteById(57L);
    }

    /** freeeへの反映が無い（後始末で何もしない）ときは警告も監査も出さない。 */
    @Test
    void deletePayment_freeeへの反映が無ければ警告も監査も出さない() {
        sentInvoiceForPaymentDelete(1L, 58L);
        when(salesInvoiceIntegrationService.releaseDepositReconcile(77L, 58L)).thenReturn(null);

        com.ses.dto.invoice.InvoicePaymentDeleteResult result = invoiceService.deletePayment(1L, 58L);

        assertTrue(result.getWarnings().isEmpty());
        verifyNoInteractions(auditLogService);
    }

    // ===== INV-01: 一括督促の短トランザクション / i18n キー返却 =====

    @Test
    void sendReminders_doesNotLeakExceptionMessageToClient() {
        Invoice invoice = new Invoice();
        invoice.setId(11L);
        invoice.setStatus("送付済");
        invoice.setCustomerId(5L);
        invoice.setLegalEntityId(1L);
        invoice.setInvoiceNo("INV-R-1");
        invoice.setBillingMonth("2026-07");
        invoice.setTotal(new BigDecimal("110000"));
        invoice.setDueDate(LocalDate.now().minusDays(3));
        when(invoiceMapper.selectById(11L)).thenReturn(invoice);
        when(customerMapper.selectById(5L)).thenReturn(com.ses.entity.Customer.builder()
                .companyName("客A").contactEmail("ap@example.com").legalEntityId(1L).build());
        when(invoicePaymentMapper.selectList(any())).thenReturn(java.util.Collections.emptyList());
        when(mailService.sendWithTemplate(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("SMTP host secret leaked"));

        var results = invoiceService.sendReminders(java.util.List.of(11L), 7L, LocalDate.now());

        assertEquals(1, results.size());
        assertEquals("FAILED", results.get(0).getStatus());
        assertEquals("error.invoice.reminderFailed", results.get(0).getReason());
        assertFalse(results.get(0).getReason().contains("SMTP"));
        assertFalse(results.get(0).getReason().contains("secret"));
    }

    @Test
    void sendReminders_returnsI18nKeysForBusinessSkipsAndDuplicates() {
        Invoice paid = new Invoice();
        paid.setId(1L);
        paid.setStatus("入金済");
        paid.setCustomerId(1L);
        paid.setLegalEntityId(1L);
        paid.setDueDate(LocalDate.now().minusDays(1));
        Invoice overdue = new Invoice();
        overdue.setId(2L);
        overdue.setStatus("送付済");
        overdue.setCustomerId(5L);
        overdue.setLegalEntityId(1L);
        overdue.setInvoiceNo("INV-R-2");
        overdue.setBillingMonth("2026-07");
        overdue.setTotal(new BigDecimal("50000"));
        overdue.setDueDate(LocalDate.now().minusDays(2));
        when(invoiceMapper.selectById(1L)).thenReturn(paid);
        when(invoiceMapper.selectById(2L)).thenReturn(overdue);
        when(customerMapper.selectById(5L)).thenReturn(com.ses.entity.Customer.builder()
                .companyName("客B").contactEmail("b@example.com").legalEntityId(1L).build());
        when(invoicePaymentMapper.selectList(any())).thenReturn(java.util.Collections.emptyList());
        when(mailService.sendWithTemplate(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new com.ses.dto.mail.MailDispatchResult(99L, "QUEUED"));

        var results = invoiceService.sendReminders(java.util.List.of(1L, 2L, 2L), 7L, LocalDate.now());

        assertEquals(3, results.size());
        assertEquals("SKIPPED", results.get(0).getStatus());
        assertEquals("error.invoice.reminderAlreadyPaid", results.get(0).getReason());
        assertEquals("QUEUED", results.get(1).getStatus());
        assertEquals("INV-R-2", results.get(1).getInvoiceNo());
        assertEquals("SKIPPED", results.get(2).getStatus());
        assertEquals("INV-R-2", results.get(2).getInvoiceNo());
        assertEquals("error.invoice.reminderDuplicate", results.get(2).getReason());
        verify(mailService, times(1)).sendWithTemplate(eq(7L), any(), eq("b@example.com"), eq(2L), isNull(), isNull(),
                eq(com.ses.entity.MailDelivery.PURPOSE_INVOICE_REMINDER));
    }

    @Test
    void reminderFailureReason_hidesNonErrorMessages() {
        assertEquals("error.invoice.reminderFailed",
                InvoiceServiceImpl.reminderFailureReason(new RuntimeException("db password=secret")));
        assertEquals("error.invoice.notFound",
                InvoiceServiceImpl.reminderFailureReason(BusinessException.of("error.invoice.notFound")));
    }



    // ===== #1217: 一括督促の宛先（主担当→旧連絡先）・雛形種別・同日重複 =====

    private Invoice overdueInvoiceForReminder(Long id, Long customerId, String invoiceNo) {
        Invoice invoice = new Invoice();
        invoice.setId(id);
        invoice.setStatus("送付済");
        invoice.setCustomerId(customerId);
        invoice.setLegalEntityId(1L);
        invoice.setInvoiceNo(invoiceNo);
        invoice.setBillingMonth("2026-07");
        invoice.setTotal(new BigDecimal("110000"));
        invoice.setDueDate(LocalDate.now().minusDays(10));
        return invoice;
    }

    /** 旧連絡先が無く主担当だけ居る顧客（画面で作った顧客）へ一括督促が送れること。 */
    @Test
    void sendReminders_usesPrimaryContactWhenLegacyEmailMissing() {
        when(invoiceMapper.selectById(21L)).thenReturn(overdueInvoiceForReminder(21L, 5L, "INV-202607-0021"));
        when(customerMapper.selectById(5L)).thenReturn(com.ses.entity.Customer.builder()
                .companyName("客A").legalEntityId(1L).build());
        when(customerContactService.resolvePrimaryRecipient(5L, LocalDate.now()))
                .thenReturn(new com.ses.service.CustomerContactService.Recipient(88L, "primary@example.com"));
        when(invoicePaymentMapper.selectList(any())).thenReturn(java.util.Collections.emptyList());
        when(mailService.sendWithTemplate(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new com.ses.dto.mail.MailDispatchResult(31L, "QUEUED"));

        var results = invoiceService.sendReminders(java.util.List.of(21L), 7L, LocalDate.now());

        assertEquals("QUEUED", results.get(0).getStatus());
        // 結果行は内部IDではなく請求書番号を持つ（#1217）
        assertEquals("INV-202607-0021", results.get(0).getInvoiceNo());
        verify(mailService).sendWithTemplate(eq(7L), any(), eq("primary@example.com"), eq(21L), eq(88L), isNull(),
                eq(com.ses.entity.MailDelivery.PURPOSE_INVOICE_REMINDER));
    }

    /** 行督促の既定宛先も主担当。旧連絡先は明示指定のときだけ使う。 */
    @Test
    void sendReminder_defaultsToPrimaryAndHonoursLegacyExplicitChoice() {
        when(invoiceMapper.selectById(22L)).thenReturn(overdueInvoiceForReminder(22L, 5L, "INV-202607-0022"));
        when(customerMapper.selectById(5L)).thenReturn(com.ses.entity.Customer.builder()
                .companyName("客A").contactEmail("legacy@example.com").legalEntityId(1L).build());
        when(customerContactService.resolvePrimaryRecipient(5L, LocalDate.now()))
                .thenReturn(new com.ses.service.CustomerContactService.Recipient(88L, "primary@example.com"));
        when(invoicePaymentMapper.selectList(any())).thenReturn(java.util.Collections.emptyList());
        when(mailService.sendWithTemplate(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new com.ses.dto.mail.MailDispatchResult(32L, "QUEUED"));

        invoiceService.sendReminder(22L, 7L);
        verify(mailService).sendWithTemplate(eq(7L), any(), eq("primary@example.com"), eq(22L), eq(88L), isNull(),
                eq(com.ses.entity.MailDelivery.PURPOSE_INVOICE_REMINDER));

        invoiceService.sendReminder(22L, 7L, null, true);
        verify(mailService).sendWithTemplate(eq(7L), any(), eq("legacy@example.com"), eq(22L), isNull(), isNull(),
                eq(com.ses.entity.MailDelivery.PURPOSE_INVOICE_REMINDER));
    }

    /** 要員提案メール等の督促に使えない雛形は、行督促・一括督促とも送信前に拒否する。 */
    @Test
    void reminder_rejectsNonReminderTemplate() {
        com.ses.entity.EmailTemplate proposal = new com.ses.entity.EmailTemplate();
        proposal.setTemplateName("要員提案メール");
        proposal.setTemplateType("提案");
        when(emailTemplateService.getById(7L)).thenReturn(proposal);
        when(invoiceMapper.selectById(23L)).thenReturn(overdueInvoiceForReminder(23L, 5L, "INV-202607-0023"));

        BusinessException single = assertThrows(BusinessException.class,
                () -> invoiceService.sendReminder(23L, 7L));
        assertTrue(single.getMessage().contains("error.invoice.reminderTemplateInvalid"));
        BusinessException bulk = assertThrows(BusinessException.class,
                () -> invoiceService.sendReminders(java.util.List.of(23L), 7L, LocalDate.now()));
        assertTrue(bulk.getMessage().contains("error.invoice.reminderTemplateInvalid"));
        verifyNoInteractions(mailService);
    }

    /** 同日に督促済み（受付・送信済）なら行督促は409、一括督促はSKIPで二通目を送らない。 */
    @Test
    void reminder_rejectsSecondSendOnSameDay() {
        when(invoiceMapper.selectById(24L)).thenReturn(overdueInvoiceForReminder(24L, 5L, "INV-202607-0024"));
        com.ses.entity.MailDelivery sentToday = new com.ses.entity.MailDelivery();
        sentToday.setInvoiceId(24L);
        sentToday.setPurpose(com.ses.entity.MailDelivery.PURPOSE_INVOICE_REMINDER);
        sentToday.setStatus("SENT");
        when(mailDeliveryMapper.selectList(any())).thenReturn(java.util.List.of(sentToday));

        BusinessException single = assertThrows(BusinessException.class,
                () -> invoiceService.sendReminder(24L, 7L));
        assertEquals(409, single.getCode());
        assertTrue(single.getMessage().contains("error.invoice.reminderSentToday"));

        var results = invoiceService.sendReminders(java.util.List.of(24L), 7L, LocalDate.now());
        assertEquals("SKIPPED", results.get(0).getStatus());
        assertEquals("error.invoice.reminderSentToday", results.get(0).getReason());
        assertEquals("INV-202607-0024", results.get(0).getInvoiceNo());
        verifyNoInteractions(mailService);

        // 判定は督促用途・受付/送信済だけを見る（請求書送付メール・失敗・ドライランで妨げない）
        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<com.ses.entity.MailDelivery>>
                captor = org.mockito.ArgumentCaptor.captor();
        verify(mailDeliveryMapper, atLeastOnce()).selectList(captor.capture());
        // in() の値はCollectionとして保持される。paramNameValuePairsはsqlSegment生成時に
        // 埋まるため、先に生成してから平坦化して見る
        captor.getValue().getSqlSegment();
        java.util.List<Object> params = captor.getValue().getParamNameValuePairs().values().stream()
                .flatMap(v -> v instanceof java.util.Collection<?> c ? c.stream()
                        : java.util.stream.Stream.of(v))
                .toList();
        assertTrue(params.contains(com.ses.entity.MailDelivery.PURPOSE_INVOICE_REMINDER));
        assertTrue(params.contains("QUEUED"));
        assertTrue(params.contains("SENT"));
        assertFalse(params.contains("FAILED"));
        assertFalse(params.contains("DRY_RUN"));
    }

    // ===== #824 基本／超過／控除明細・税率別集計・手入力・返還 =====

    private UnbilledWorkRecordDto unbilled(String selling, String actual, String billing) {
        UnbilledWorkRecordDto dto = new UnbilledWorkRecordDto();
        dto.setWorkRecordId(10L);
        dto.setBillingAmount(new BigDecimal(billing));
        dto.setEngineerName("山田太郎");
        dto.setEngineerInitialName("Y.T");
        dto.setProjectName("基幹刷新");
        dto.setSellingPrice(new BigDecimal(selling));
        dto.setSettlementHoursMin(new BigDecimal("140"));
        dto.setSettlementHoursMax(new BigDecimal("180"));
        dto.setActualHours(new BigDecimal(actual));
        dto.setContractStartDate(LocalDate.of(2026, 7, 16));
        dto.setContractEndDate(null);
        return dto;
    }

    private java.util.List<InvoiceItem> capturedItems() {
        org.mockito.ArgumentCaptor<InvoiceItem> captor =
                org.mockito.ArgumentCaptor.forClass(InvoiceItem.class);
        verify(invoiceItemMapper, atLeastOnce()).insert(captor.capture());
        return captor.getAllValues();
    }

    @Test
    void generate_超過は基本と超過行に分かれ合計が精算計算と一致する() {
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-07"))
                .thenReturn(List.of(unbilled("900000", "190", "950000")));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));

        Invoice invoice = invoiceService.generate(1L, "2026-07");

        java.util.List<InvoiceItem> items = capturedItems();
        assertEquals(2, items.size());
        assertEquals("BASE", items.get(0).getLineType());
        assertEquals(0, new BigDecimal("900000").compareTo(items.get(0).getAmount()));
        assertEquals("Y.T", items.get(0).getEngineerDisplayName());
        assertEquals(LocalDate.of(2026, 7, 16), items.get(0).getWorkPeriodFrom());
        assertEquals(LocalDate.of(2026, 7, 31), items.get(0).getWorkPeriodTo());
        assertEquals("OVER", items.get(1).getLineType());
        assertEquals(0, new BigDecimal("10").compareTo(items.get(1).getQuantity()));
        assertEquals(0, new BigDecimal("5000").compareTo(items.get(1).getUnitPrice()));
        assertEquals(0, new BigDecimal("50000").compareTo(items.get(1).getAmount()));
        assertEquals(0, new BigDecimal("950000").compareTo(invoice.getTaxable10()));
        assertEquals(0, new BigDecimal("95000").compareTo(invoice.getTax10()));
        assertEquals(0, new BigDecimal("1045000").compareTo(invoice.getTotal()));
        assertEquals("2026年7月分 業務委託料", invoice.getSubject());
        assertEquals("NORMAL", invoice.getInvoiceType());
    }

    @Test
    void generate_控除はマイナス単価で残差金額になる() {
        // 900,000 - 10h × (900,000÷140) = 835,714（円未満切捨て）。控除額は残差 -64,286。
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-07"))
                .thenReturn(List.of(unbilled("900000", "130", "835714")));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));

        invoiceService.generate(1L, "2026-07");

        java.util.List<InvoiceItem> items = capturedItems();
        assertEquals(2, items.size());
        assertEquals("UNDER", items.get(1).getLineType());
        assertEquals(0, new BigDecimal("-6428.57").compareTo(items.get(1).getUnitPrice()));
        assertEquals(0, new BigDecimal("-64286").compareTo(items.get(1).getAmount()));
        assertEquals(0, new BigDecimal("835714").compareTo(
                items.get(0).getAmount().add(items.get(1).getAmount())));
    }

    @Test
    void generate_超過単価が割り切れなくても残差で1円一致する() {
        // 600,000÷180=3,333.33…、5h超過の精算額は616,666。超過行は残差16,666。
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-07"))
                .thenReturn(List.of(unbilled("600000", "185", "616666")));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));

        Invoice invoice = invoiceService.generate(1L, "2026-07");

        java.util.List<InvoiceItem> items = capturedItems();
        assertEquals(0, new BigDecimal("3333.33").compareTo(items.get(1).getUnitPrice()));
        assertEquals(0, new BigDecimal("16666").compareTo(items.get(1).getAmount()));
        assertEquals(0, new BigDecimal("616666").compareTo(invoice.getSubtotal()));
    }

    @Test
    void generate_顧客の支払サイトと既定件名を優先する() {
        Customer customer = legalCustomer(1L);
        customer.setDefaultSubject("システム開発支援業務");
        customer.setPaymentClosingDay(31);
        customer.setPaymentMonthOffset(2);
        customer.setPaymentDay(99);
        when(customerMapper.selectById(anyLong())).thenReturn(customer);
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-07"))
                .thenReturn(List.of(unbilled("900000", "160", "900000")));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));

        Invoice invoice = invoiceService.generate(1L, "2026-07");

        assertEquals("2026年7月分 システム開発支援業務", invoice.getSubject());
        assertEquals(LocalDate.of(2026, 9, 30), invoice.getDueDate());
    }

    @Test
    void generate_snapshotを凍結し顧客口座上書きと請求担当者を入れる() {
        Customer customer = legalCustomer(1L);
        customer.setCompanyName("株式会社顧客");
        customer.setAddress("東京都千代田区1-1");
        customer.setBankNameOverride("上書き銀行");
        customer.setAccountNumberOverride("9999999");
        when(customerMapper.selectById(anyLong())).thenReturn(customer);
        com.ses.dto.form.IssuerSnapshot issuer = new com.ses.dto.form.IssuerSnapshot(
                1L, "株式会社自社", "100-0001", "東京都千代田区2-2", null, "03-0000-0000", null,
                "代表取締役", "代表 太郎", "T1234567890123",
                "既定銀行", "本店", "普通", "1234567", "カ）ジシャ", null,
                null, null, "振込手数料は貴社にてご負担ください。", "経理 花子");
        when(issuerProfileService.resolve(1L, "INVOICE")).thenReturn(issuer);
        when(issuerProfileService.toJson(any())).thenReturn("{\"snapshot\":true}");
        com.ses.dto.customer.CustomerContactDto contact = new com.ses.dto.customer.CustomerContactDto();
        contact.setName("請求 太郎");
        contact.setDepartment("経理部");
        contact.setPrimaryFlag(1);
        when(customerContactService.recipientCandidates(eq(1L), any(), eq("請求")))
                .thenReturn(List.of(contact));
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-07"))
                .thenReturn(List.of(unbilled("900000", "160", "900000")));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));

        Invoice invoice = invoiceService.generate(1L, "2026-07");

        org.mockito.ArgumentCaptor<com.ses.dto.form.IssuerSnapshot> captor =
                org.mockito.ArgumentCaptor.forClass(com.ses.dto.form.IssuerSnapshot.class);
        verify(issuerProfileService).toJson(captor.capture());
        assertEquals("上書き銀行", captor.getValue().bankName());
        assertEquals("9999999", captor.getValue().accountNumber());
        // 上書きがある場合は顧客側の項目だけを使い、既定口座と混ぜない。
        assertNull(captor.getValue().branchName());
        assertNull(captor.getValue().accountType());
        assertNull(captor.getValue().accountHolderKana());
        assertEquals("{\"snapshot\":true}", invoice.getIssuerSnapshotJson());
        assertEquals("{\"snapshot\":true}", invoice.getBankAccountSnapshotJson());
        assertTrue(invoice.getBillingContactSnapshotJson().contains("請求 太郎"));
        assertTrue(invoice.getBillingContactSnapshotJson().contains("経理部"));
    }

    @Test
    void recalcTaxSummary_税率ごとに1回だけ端数処理する() {
        InvoiceItem a = taxItem("5", "10");
        InvoiceItem b = taxItem("5", "10");
        InvoiceItem reduced = taxItem("10000", "8R");
        InvoiceItem exempt = taxItem("12000", "EXEMPT");

        var summary = InvoiceServiceImpl.recalcTaxSummary(
                List.of(a, b, reduced, exempt), new BigDecimal("0.10"),
                java.math.RoundingMode.DOWN);

        // 明細ごと（5円×10%=0.5→0）ではなく税率別合計10円×10%=1円。
        assertEquals(0, new BigDecimal("10").compareTo(summary.taxable10()));
        assertEquals(0, new BigDecimal("1").compareTo(summary.tax10()));
        assertEquals(0, new BigDecimal("800").compareTo(summary.tax8()));
        assertEquals(0, new BigDecimal("12000").compareTo(summary.exemptAmount()));
        assertEquals(0, new BigDecimal("22010").compareTo(summary.subtotal()));
        assertEquals(0, new BigDecimal("22811").compareTo(summary.total()));
    }

    @Test
    void recalcTaxSummary_対象外と非課税を分けて集計する() {
        // #1682: EXEMPT=対象外（不課税）と NONTAX=非課税は exempt_amount では
        // 合算されるが、内訳は分かれていなければならない（課税売上割合の分母は非課税だけ）。
        var summary = InvoiceServiceImpl.recalcTaxSummary(
                List.of(taxItem("100000", "10"), taxItem("3000", "EXEMPT"),
                        taxItem("2000", "NONTAX"), taxItem("-500", "NONTAX")),
                new BigDecimal("0.10"), java.math.RoundingMode.DOWN);

        assertEquals(0, new BigDecimal("3000").compareTo(summary.outOfScopeAmount()));
        assertEquals(0, new BigDecimal("1500").compareTo(summary.nonTaxableAmount()));
        assertEquals(0, new BigDecimal("4500").compareTo(summary.exemptAmount()));
        assertEquals(0, new BigDecimal("104500").compareTo(summary.subtotal()));
        assertEquals(0, new BigDecimal("114500").compareTo(summary.total()));
    }

    @Test
    void recalcTaxSummary_端数処理モードを設定どおり適用する() {
        InvoiceItem item = taxItem("100005", "10");
        assertEquals(0, new BigDecimal("10000").compareTo(InvoiceServiceImpl.recalcTaxSummary(
                List.of(item), new BigDecimal("0.10"), java.math.RoundingMode.DOWN).tax10()));
        assertEquals(0, new BigDecimal("10001").compareTo(InvoiceServiceImpl.recalcTaxSummary(
                List.of(item), new BigDecimal("0.10"), java.math.RoundingMode.HALF_UP).tax10()));
        assertEquals(0, new BigDecimal("10001").compareTo(InvoiceServiceImpl.recalcTaxSummary(
                List.of(taxItem("100001", "10")), new BigDecimal("0.10"),
                java.math.RoundingMode.UP).tax10()));
        // 返還（負）でも原請求書の税額の符号反転になる。
        assertEquals(0, new BigDecimal("-10000").compareTo(InvoiceServiceImpl.recalcTaxSummary(
                List.of(taxItem("-100005", "10")), new BigDecimal("0.10"),
                java.math.RoundingMode.DOWN).tax10()));
    }

    private InvoiceItem taxItem(String amount, String category) {
        InvoiceItem item = new InvoiceItem();
        item.setAmount(new BigDecimal(amount));
        item.setTaxCategory(category);
        return item;
    }

    private Invoice editableInvoice() {
        Invoice invoice = new Invoice();
        invoice.setId(1L);
        invoice.setCustomerId(1L);
        invoice.setLegalEntityId(1L);
        invoice.setBillingMonth("2026-07");
        invoice.setStatus("未送付");
        invoice.setVersion(0);
        invoice.setTaxRate(new BigDecimal("0.10"));
        invoice.setTaxRoundingMode("DOWN");
        return invoice;
    }

    @Test
    void addManualItem_立替は対象外既定で税率別集計を再計算する() {
        Invoice invoice = editableInvoice();
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of());
        InvoiceItem base = taxItem("900000", "10");
        base.setLineNo(1);
        InvoiceItem expense = taxItem("12000", "EXEMPT");
        expense.setLineNo(2);
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(base), List.of(base, expense));
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);

        com.ses.dto.invoice.InvoiceItemCreateRequest request =
                new com.ses.dto.invoice.InvoiceItemCreateRequest();
        request.setItemName("立替交通費");
        request.setQuantity(BigDecimal.ONE);
        request.setUnitPrice(new BigDecimal("12000"));
        InvoiceItem added = invoiceService.addManualItem(1L, request);

        assertEquals("EXPENSE", added.getLineType());
        assertEquals("EXEMPT", added.getTaxCategory());
        assertEquals(2, added.getLineNo());
        assertEquals(0, new BigDecimal("912000").compareTo(invoice.getSubtotal()));
        assertEquals(0, new BigDecimal("90000").compareTo(invoice.getTax()));
        assertEquals(0, new BigDecimal("1002000").compareTo(invoice.getTotal()));
        verify(auditLogService).record(any(), eq("POST"), any(), eq(200),
                eq("INVOICE_ITEM_ADD"), eq(true));
    }

    @Test
    void addManualItem_非課税を対象外と分けて選べる() {
        // #1682: 非課税売上は NONTAX として保存され、対象外（EXEMPT）と混ざらない。
        Invoice invoice = editableInvoice();
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of());
        InvoiceItem base = taxItem("900000", "10");
        base.setLineNo(1);
        InvoiceItem nonTax = taxItem("2000", "NONTAX");
        nonTax.setLineNo(2);
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(base), List.of(base, nonTax));
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);

        com.ses.dto.invoice.InvoiceItemCreateRequest request =
                new com.ses.dto.invoice.InvoiceItemCreateRequest();
        request.setItemName("非課税売上");
        request.setQuantity(BigDecimal.ONE);
        request.setUnitPrice(new BigDecimal("2000"));
        request.setTaxCategory("NONTAX");
        InvoiceItem added = invoiceService.addManualItem(1L, request);

        assertEquals("NONTAX", added.getTaxCategory());
        assertEquals(0, new BigDecimal("2000").compareTo(invoice.getExemptAmount()));
        assertEquals(0, new BigDecimal("992000").compareTo(invoice.getTotal()));
    }

    @Test
    void addManualItem_送付済は拒否する() {
        Invoice invoice = editableInvoice();
        invoice.setStatus("送付済");
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);

        com.ses.dto.invoice.InvoiceItemCreateRequest request =
                new com.ses.dto.invoice.InvoiceItemCreateRequest();
        request.setItemName("立替交通費");
        request.setQuantity(BigDecimal.ONE);
        request.setUnitPrice(new BigDecimal("12000"));
        assertThrows(BusinessException.class, () -> invoiceService.addManualItem(1L, request));
        verify(invoiceItemMapper, never()).insert(any(InvoiceItem.class));
    }

    @Test
    void deleteManualItem_基本行は削除できない() {
        Invoice invoice = editableInvoice();
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of());
        InvoiceItem base = taxItem("900000", "10");
        base.setId(5L);
        base.setInvoiceId(1L);
        base.setWorkRecordId(10L);
        base.setLineType("BASE");
        when(invoiceItemMapper.selectById(5L)).thenReturn(base);

        assertThrows(BusinessException.class, () -> invoiceService.deleteManualItem(1L, 5L));
        verify(invoiceItemMapper, never()).deleteById(anyLong());
    }

    @Test
    void updateSubject_未送付なら件名と備考を更新できる() {
        Invoice invoice = editableInvoice();
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of());

        com.ses.dto.invoice.InvoiceSubjectUpdateRequest request =
                new com.ses.dto.invoice.InvoiceSubjectUpdateRequest();
        request.setSubject("2026年7月分 システム開発支援業務");
        request.setRemarks("振込手数料は貴社にてご負担ください。");
        request.setVersion(0);
        when(invoiceMapper.update(any(), any())).thenReturn(1);
        Invoice updated = invoiceService.updateSubject(1L, request);

        assertEquals("2026年7月分 システム開発支援業務", updated.getSubject());
        assertEquals("振込手数料は貴社にてご負担ください。", updated.getRemarks());
    }

    /** #1696: 件名・備考の編集は版なし400、古い版409で先の変更を残す。 */
    @Test
    void updateSubject_版なし400古い版409() {
        Invoice invoice = editableInvoice();
        invoice.setVersion(2);
        invoice.setSubject("先の人の件名");
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of());

        com.ses.dto.invoice.InvoiceSubjectUpdateRequest noVersion =
                new com.ses.dto.invoice.InvoiceSubjectUpdateRequest();
        noVersion.setSubject("版なし");
        assertEquals(400, assertThrows(BusinessException.class,
                () -> invoiceService.updateSubject(1L, noVersion)).getCode());

        com.ses.dto.invoice.InvoiceSubjectUpdateRequest stale =
                new com.ses.dto.invoice.InvoiceSubjectUpdateRequest();
        stale.setSubject("後の人の件名");
        stale.setVersion(1);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> invoiceService.updateSubject(1L, stale)).getCode());
        assertEquals("先の人の件名", invoice.getSubject());
    }

    @Test
    void createReturnInvoice_明細を符号反転して発行月の別番号で発行し原請求書は返還済になる() {
        Invoice original = editableInvoice();
        original.setInvoiceNo("INV-202607-0001");
        original.setStatus("送付済");
        original.setInvoiceType("NORMAL");
        original.setSubject("2026年7月分 業務委託料");
        original.setTotal(new BigDecimal("1045000"));
        when(invoiceMapper.selectOne(any())).thenReturn(original);
        InvoiceItem base = taxItem("900000", "10");
        base.setId(11L);
        base.setLineType("BASE");
        base.setLineNo(1);
        base.setUnitPrice(new BigDecimal("900000"));
        InvoiceItem over = taxItem("50000", "10");
        over.setId(12L);
        over.setLineType("OVER");
        over.setLineNo(2);
        over.setUnitPrice(new BigDecimal("5000"));
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(base, over));
        // 原請求書の月（2026-07）が締め済みでも、返還は発行月で出せる。
        when(legalEntityContextService.requireCurrentDate()).thenReturn(LocalDate.of(2026, 8, 5));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString()))
                .thenReturn("INV-202608-0001");
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);

        Invoice returned = invoiceService.createReturnInvoice(1L, null);

        assertEquals("RETURN", returned.getInvoiceType());
        assertEquals(1L, returned.getOriginalInvoiceId());
        assertEquals("INV-202608-0002", returned.getInvoiceNo());
        assertEquals("2026-08", returned.getBillingMonth());
        assertNull(returned.getDueDate());
        assertEquals(0, new BigDecimal("-950000").compareTo(returned.getSubtotal()));
        assertEquals(0, new BigDecimal("-95000").compareTo(returned.getTax()));
        assertEquals(0, new BigDecimal("-1045000").compareTo(returned.getTotal()));
        java.util.List<InvoiceItem> items = capturedItems();
        assertEquals(0, new BigDecimal("-900000").compareTo(items.get(0).getAmount()));
        assertNull(items.get(0).getWorkRecordId());
        // 原請求書は返還済へ閉じる（金額は不変）。状態更新はUpdateWrapper経由。
        verify(invoiceMapper).update(isNull(), any());
        assertEquals(0, new BigDecimal("1045000").compareTo(original.getTotal()));
    }

    /** 低2: 返還明細は原明細の印字値（「- 様」）をそのまま保存し、現在の表示名で書き換えない。 */
    @Test
    void createReturnInvoice_原明細の表示名をそのまま引き継ぐ() {
        Invoice original = editableInvoice();
        original.setInvoiceNo("INV-202607-0001");
        original.setStatus("送付済");
        original.setInvoiceType("NORMAL");
        when(invoiceMapper.selectOne(any())).thenReturn(original);
        InvoiceItem base = taxItem("900000", "10");
        base.setLineType("BASE");
        base.setLineNo(1);
        base.setWorkRecordId(10L);
        base.setItemName("SES業務委託料（基本） - 様");
        base.setEngineerDisplayName("-");
        base.setUnitPrice(new BigDecimal("900000"));
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(base));
        when(legalEntityContextService.requireCurrentDate()).thenReturn(LocalDate.of(2026, 8, 5));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString()))
                .thenReturn("INV-202608-0001");
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);

        invoiceService.createReturnInvoice(1L, null);

        java.util.List<InvoiceItem> items = capturedItems();
        assertEquals("-", items.get(0).getEngineerDisplayName());
        assertEquals("SES業務委託料（基本） - 様", items.get(0).getItemName());
        // 表示名解決（表示時補正）は返還作成では呼ばない
        verify(invoiceMapper, never()).selectEngineerNamesByWorkRecordIds(anyList());
    }

    @Test
    void createReturnInvoice_未送付と返還請求書には発行できない() {
        Invoice unsent = editableInvoice();
        unsent.setInvoiceType("NORMAL");
        when(invoiceMapper.selectOne(any())).thenReturn(unsent);
        assertThrows(BusinessException.class, () -> invoiceService.createReturnInvoice(1L, null));

        Invoice returned = editableInvoice();
        returned.setStatus("送付済");
        returned.setInvoiceType("RETURN");
        when(invoiceMapper.selectOne(any())).thenReturn(returned);
        assertThrows(BusinessException.class, () -> invoiceService.createReturnInvoice(1L, null));
        verify(invoiceMapper, never()).insert(any(Invoice.class));
    }

    /** 基本行500,000円・控除行-50,000円（税込合計495,000円）の送付済み原請求書を仕込む。 */
    private void stubOriginalWithDeduction() {
        Invoice original = editableInvoice();
        original.setInvoiceNo("INV-202607-0001");
        original.setStatus("送付済");
        original.setInvoiceType("NORMAL");
        original.setTotal(new BigDecimal("495000"));
        when(invoiceMapper.selectOne(any())).thenReturn(original);
        InvoiceItem base = taxItem("500000", "10");
        base.setId(11L);
        base.setLineType("BASE");
        base.setLineNo(1);
        base.setUnitPrice(new BigDecimal("500000"));
        InvoiceItem deduction = taxItem("-50000", "10");
        deduction.setId(12L);
        deduction.setLineType("UNDER");
        deduction.setLineNo(2);
        deduction.setUnitPrice(new BigDecimal("-5000"));
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(base, deduction));
        when(legalEntityContextService.requireCurrentDate()).thenReturn(LocalDate.of(2026, 8, 5));
    }

    private com.ses.dto.invoice.InvoiceReturnRequest returnLines(
            long originalItemId, String amount) {
        com.ses.dto.invoice.InvoiceReturnRequest.Line line =
                new com.ses.dto.invoice.InvoiceReturnRequest.Line();
        line.setOriginalItemId(originalItemId);
        line.setAmount(new BigDecimal(amount));
        com.ses.dto.invoice.InvoiceReturnRequest request =
                new com.ses.dto.invoice.InvoiceReturnRequest();
        request.setLines(List.of(line));
        return request;
    }

    /** PR #961 review 中2: 控除行だけの返還は返還合計が正額になるため拒否する。
     *  明細超過ではないため専用文言を返す（再review 低2）。 */
    @Test
    void createReturnInvoice_控除行のみの部分返還は拒否する() {
        stubOriginalWithDeduction();

        BusinessException ex = assertThrows(BusinessException.class,
                () -> invoiceService.createReturnInvoice(1L, returnLines(12L, "-50000")));
        assertEquals("error.invoice.returnTotalInvalid", ex.getMessage());
        verify(invoiceMapper, never()).insert(any(Invoice.class));
    }

    /** PR #961 review 中2: 基本行だけの返還は実効請求額が負になるため拒否する。 */
    @Test
    void createReturnInvoice_基本行のみで実効請求額が負になる部分返還は拒否する() {
        stubOriginalWithDeduction();

        BusinessException ex = assertThrows(BusinessException.class,
                () -> invoiceService.createReturnInvoice(1L, returnLines(11L, "500000")));
        assertEquals("error.invoice.returnTotalInvalid", ex.getMessage());
        verify(invoiceMapper, never()).insert(any(Invoice.class));
    }

    /** 明細単位の累計超過は従来文言のまま（再review 低2）。 */
    @Test
    void createReturnInvoice_明細金額を超える部分返還は従来文言で拒否する() {
        stubOriginalWithDeduction();

        BusinessException ex = assertThrows(BusinessException.class,
                () -> invoiceService.createReturnInvoice(1L, returnLines(11L, "500001")));
        assertEquals("error.invoice.returnExceedsOriginal", ex.getMessage());
        verify(invoiceMapper, never()).insert(any(Invoice.class));
    }

    /**
     * #1700: 同じ実績の基本行500,000＋控除行-50,000（純額450,000）で、基本行
     * だけ460,000を返還すると明細金額は超えないが控除後純額を超える。
     * 明細超過の文言では直し方が分からないため、控除行も一緒に返還するよう
     * 伝える専用文言で拒否する。
     */
    @Test
    void createReturnInvoice_控除後純額を超える部分返還は専用文言で拒否する() {
        Invoice original = editableInvoice();
        original.setInvoiceNo("INV-202607-0001");
        original.setStatus("送付済");
        original.setInvoiceType("NORMAL");
        original.setTotal(new BigDecimal("495000"));
        when(invoiceMapper.selectOne(any())).thenReturn(original);
        when(legalEntityContextService.requireCurrentDate()).thenReturn(LocalDate.of(2026, 8, 5));
        InvoiceItem base = taxItem("500000", "10");
        base.setId(11L);
        base.setLineType("BASE");
        base.setLineNo(1);
        base.setWorkRecordId(7L);
        InvoiceItem deduction = taxItem("-50000", "10");
        deduction.setId(12L);
        deduction.setLineType("UNDER");
        deduction.setLineNo(2);
        deduction.setWorkRecordId(7L);
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(base, deduction));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> invoiceService.createReturnInvoice(1L, returnLines(11L, "460000")));
        assertEquals(409, ex.getCode());
        assertEquals("error.invoice.returnExceedsNetOfDeductions", ex.getMessage());
        verify(invoiceMapper, never()).insert(any(Invoice.class));
    }

    /** PR #961 review 中2: 正常な部分返還（返還合計が負・実効請求額が0以上）は通る。 */
    @Test
    void createReturnInvoice_正常な部分返還は発行できる() {
        stubOriginalWithDeduction();
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString()))
                .thenReturn("INV-202608-0001");
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);

        Invoice returned = invoiceService.createReturnInvoice(1L, returnLines(11L, "100000"));

        assertEquals("RETURN", returned.getInvoiceType());
        assertEquals(0, new BigDecimal("-100000").compareTo(returned.getSubtotal()));
        assertEquals(0, new BigDecimal("-110000").compareTo(returned.getTotal()));
    }

    @Test
    void voidInvoice_送付済は取消できない() {
        Invoice invoice = editableInvoice();
        invoice.setStatus("送付済");
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of());

        assertThrows(BusinessException.class, () -> invoiceService.voidInvoice(1L));
        verify(invoiceItemMapper, never()).delete(any());
    }

    @Test
    void addPayment_返還請求書は拒否する() {
        Invoice invoice = editableInvoice();
        invoice.setStatus("送付済");
        invoice.setInvoiceType("RETURN");
        invoice.setTotal(new BigDecimal("-1045000"));
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);

        InvoicePaymentCreateRequest request = new InvoicePaymentCreateRequest();
        request.setAmount(new BigDecimal("1000"));
        request.setPaidDate(LocalDate.now());
        assertThrows(BusinessException.class, () -> invoiceService.addPayment(1L, request));
        verify(invoicePaymentMapper, never()).insert(any(InvoicePayment.class));
    }

    @Test
    void detail_snapshot優先で発行者と宛名を返し登録番号があれば警告なし() {
        Invoice invoice = editableInvoice();
        invoice.setIssuerSnapshotJson("{}");
        invoice.setBillingContactSnapshotJson(
                "{\"companyName\":\"株式会社顧客\",\"department\":\"経理部\","
                        + "\"contactName\":\"請求 太郎\",\"postalCode\":null,"
                        + "\"address\":\"東京都千代田区1-1\"}");
        when(invoiceMapper.selectById(1L)).thenReturn(invoice);
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of());
        com.ses.dto.form.IssuerSnapshot issuer = new com.ses.dto.form.IssuerSnapshot(
                1L, "株式会社自社", "100-0001", "東京都千代田区2-2", null, "03-0000-0000", null,
                null, null, "T1234567890123",
                "検証銀行", "本店", "普通", "1234567", "カ）ジシャ", null,
                null, null, null, null);
        when(issuerProfileService.resolveForDocument(any(), any(), any())).thenReturn(issuer);

        var detail = invoiceService.detail(1L);

        assertEquals("株式会社自社", detail.getCompanyName());
        assertEquals("T1234567890123", detail.getCompanyRegistrationNumber());
        assertEquals("検証銀行 本店 普通 1234567 カ）ジシャ", detail.getCompanyBankInfo());
        assertEquals("請求 太郎", detail.getAddressee().contactName());
        assertTrue(detail.getWarnings().isEmpty());
    }

    @Test
    void deliveryWarnings_登録番号と振込先が無ければ警告を返す() {
        Invoice invoice = editableInvoice();
        when(invoiceMapper.selectById(1L)).thenReturn(invoice);

        assertEquals(List.of("invoice.warning.registrationNumberMissing",
                        "invoice.warning.bankAccountMissing"),
                invoiceService.deliveryWarnings(1L));
    }

    @Test
    void detail_返還請求書は元請求書番号と元取引年月日を返す() {
        Invoice returned = editableInvoice();
        returned.setId(2L);
        returned.setInvoiceType("RETURN");
        returned.setOriginalInvoiceId(1L);
        Invoice original = editableInvoice();
        original.setInvoiceNo("INV-202607-0001");
        original.setIssuedDate(LocalDate.of(2026, 7, 31));
        when(invoiceMapper.selectById(2L)).thenReturn(returned);
        when(invoiceMapper.selectById(1L)).thenReturn(original);
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of());

        var detail = invoiceService.detail(2L);

        assertEquals("INV-202607-0001", detail.getOriginalInvoiceNo());
        assertEquals(LocalDate.of(2026, 7, 31), detail.getOriginalTransactionDate());
    }

    @Test
    void generate_請求担当者がscopeで拒否されても会社名宛名で生成できる() {
        // recipientCandidates の CRM scope 拒否で請求生成全体を落とさない（宛名snapshotは補助情報）。
        when(customerContactService.recipientCandidates(eq(1L), any(), eq("請求")))
                .thenThrow(BusinessException.of(404, "error.crm.customerNotFound"));
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-07"))
                .thenReturn(List.of(unbilled("900000", "160", "900000")));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));

        Invoice invoice = invoiceService.generate(1L, "2026-07");

        assertNull(invoice.getBillingContactSnapshotJson());
        assertEquals(0, new BigDecimal("990000").compareTo(invoice.getTotal()));
    }

    @Test
    void buildWorkRecordItems_要員名と期間実績を品目名と詳細へ埋め込まないこと() {
        // #863: 要員名・期間・実績・精算幅は専用列だけに持ち、描画側で1回だけ出す。
        var items = InvoiceServiceImpl.buildWorkRecordItems(
                unbilled("900000", "190", "950000"), java.time.YearMonth.of(2026, 7));
        assertEquals(2, items.size());
        assertEquals("SES業務委託料（基本）", items.get(0).getItemName());
        assertEquals("案件: 基幹刷新", items.get(0).getDetailText());
        assertEquals("Y.T", items.get(0).getEngineerDisplayName());
        assertEquals(LocalDate.of(2026, 7, 16), items.get(0).getWorkPeriodFrom());
        assertEquals(0, new BigDecimal("190").compareTo(items.get(0).getActualHours()));
        assertEquals("超過精算", items.get(1).getItemName());
        assertFalse(items.get(1).getItemName().contains("Y.T"));
        assertEquals("Y.T", items.get(1).getEngineerDisplayName());
    }

    @Test
    void buildWorkRecordItems_イニシャル未設定はカナ1文字フォールバックになること() {
        // #864: 「- 様」にせずカナ先頭1文字＋「.」。フルネームは出さない。
        var dto = unbilled("900000", "190", "950000");
        dto.setEngineerInitialName(null);
        dto.setEngineerName("小林 七海");
        dto.setEngineerNameKana("コバヤシ ナナミ");
        var items = InvoiceServiceImpl.buildWorkRecordItems(dto, java.time.YearMonth.of(2026, 7));
        assertEquals("コ.", items.get(0).getEngineerDisplayName());
        assertEquals("コ.", items.get(1).getEngineerDisplayName());
        assertFalse(items.get(0).getDescription().contains("小林"));
        assertFalse(items.get(0).getDescription().contains("- 様"));
    }

    @Test
    void detail_既存明細のダッシュ表示は実績から辿ってフォールバック表示になること() {
        // #864: 既存請求書（engineer_display_name="-"・品目名埋込み）も表示時に直す。
        Invoice invoice = editableInvoice();
        when(invoiceMapper.selectById(1L)).thenReturn(invoice);
        InvoiceItem item = new InvoiceItem();
        item.setLineType("BASE");
        item.setLineNo(1);
        item.setWorkRecordId(10L);
        item.setItemName("SES業務委託料（基本） - 様");
        item.setEngineerDisplayName("-");
        item.setAmount(new BigDecimal("900000"));
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(item));
        var name = new com.ses.dto.invoice.WorkRecordEngineerNameDto();
        name.setWorkRecordId(10L);
        name.setInitialName(null);
        name.setFullNameKana("コバヤシ ナナミ");
        name.setFullName("小林 七海");
        when(invoiceMapper.selectEngineerNamesByWorkRecordIds(anyList())).thenReturn(List.of(name));

        var detail = invoiceService.detail(1L);

        assertEquals("コ.", detail.getItems().get(0).getEngineerDisplayName());
        assertEquals("SES業務委託料（基本） コ. 様", detail.getItems().get(0).getItemName());
    }

    @Test
    void detail_返還請求書の既存明細も元明細の実績からフォールバック表示になること() {
        Invoice returned = editableInvoice();
        returned.setId(2L);
        returned.setInvoiceType("RETURN");
        returned.setOriginalInvoiceId(1L);
        Invoice original = editableInvoice();
        original.setInvoiceNo("INV-202607-0001");
        original.setIssuedDate(LocalDate.of(2026, 7, 31));
        when(invoiceMapper.selectById(2L)).thenReturn(returned);
        when(invoiceMapper.selectById(1L)).thenReturn(original);
        InvoiceItem returnItem = new InvoiceItem();
        returnItem.setLineType("BASE");
        returnItem.setLineNo(1);
        returnItem.setWorkRecordId(null);
        returnItem.setItemName("SES業務委託料（基本） - 様");
        returnItem.setEngineerDisplayName("-");
        returnItem.setAmount(new BigDecimal("-900000"));
        InvoiceItem originalItem = new InvoiceItem();
        originalItem.setLineType("BASE");
        originalItem.setLineNo(1);
        originalItem.setWorkRecordId(10L);
        originalItem.setEngineerDisplayName("-");
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(returnItem), List.of(originalItem));
        var name = new com.ses.dto.invoice.WorkRecordEngineerNameDto();
        name.setWorkRecordId(10L);
        name.setFullNameKana("コバヤシ ナナミ");
        name.setFullName("小林 七海");
        when(invoiceMapper.selectEngineerNamesByWorkRecordIds(anyList())).thenReturn(List.of(name));

        var detail = invoiceService.detail(2L);

        assertEquals("コ.", detail.getItems().get(0).getEngineerDisplayName());
        assertFalse(detail.getItems().get(0).getItemName().contains("- 様"));
    }

    @Test
    void buildWorkRecordItems_精算幅内で単価がずれても合計はbillingAmountに一致する() {
        // 実績保存時の単価550,000・請求時点の単価600,000（適用単価が無い旧実績）。
        var items = InvoiceServiceImpl.buildWorkRecordItems(
                unbilled("600000", "160", "550000"), java.time.YearMonth.of(2026, 7));
        assertEquals(1, items.size());
        assertEquals(0, new BigDecimal("550000").compareTo(items.get(0).getAmount()));
    }

    @Test
    void buildWorkRecordItems_超過なのに残差が負なら基本行1行へ倒す() {
        var items = InvoiceServiceImpl.buildWorkRecordItems(
                unbilled("600000", "190", "583333"), java.time.YearMonth.of(2026, 7));
        assertEquals(1, items.size());
        assertEquals(0, new BigDecimal("583333").compareTo(items.get(0).getAmount()));
    }

    @Test
    void buildWorkRecordItems_精算単位の丸めで幅内なら超過行を作らない() {
        // #828: 実績180.10h・上限180h・単位15分 → 丸め後180.00hで範囲内。
        // 保存済み超過が無い旧実績でも0円の超過行を作らない。
        var dto = unbilled("600000", "180.10", "600000");
        dto.setSettlementUnitMinutes(15);
        var items = InvoiceServiceImpl.buildWorkRecordItems(dto, java.time.YearMonth.of(2026, 7));
        assertEquals(1, items.size());
        assertEquals(0, new BigDecimal("180.00").compareTo(items.get(0).getActualHours()));
    }

    @Test
    void buildWorkRecordItems_精算単位の丸め後の超過時間で明細を作る() {
        var dto = unbilled("600000", "180.20", "601250");
        dto.setSettlementUnitMinutes(15);
        var items = InvoiceServiceImpl.buildWorkRecordItems(dto, java.time.YearMonth.of(2026, 7));
        assertEquals(2, items.size());
        assertEquals(0, new BigDecimal("0.25").compareTo(items.get(1).getQuantity()));
        assertEquals(0, new BigDecimal("180.25").compareTo(items.get(1).getActualHours()));
    }

    @Test
    void buildWorkRecordItems_中間割と直接指定でも合計は精算計算と一致し単価は方式どおり() {
        // #858 項目2: 中間割（800,000・幅140〜180h・実績190h → 超過5,000円/h×10h）
        var midpoint = unbilled("800000", "190", "850000");
        midpoint.setContractSettlementMethod("中間割");
        var midpointItems = InvoiceServiceImpl.buildWorkRecordItems(
                midpoint, java.time.YearMonth.of(2026, 7));
        assertEquals(2, midpointItems.size());
        assertEquals(0, new BigDecimal("850000").compareTo(
                midpointItems.get(0).getAmount().add(midpointItems.get(1).getAmount())));
        assertEquals(0, new BigDecimal("5000").compareTo(midpointItems.get(1).getUnitPrice()));

        // 直接指定（超過6,000円/h・実績190h → 860,000円）。実績に内訳単価が無い旧実績でも
        // 契約の直接指定単価で明細単価を出す（見積・契約と一致）。
        var direct = unbilled("800000", "190", "860000");
        direct.setContractSettlementMethod("直接指定");
        direct.setContractOverUnitPrice(new BigDecimal("6000"));
        direct.setContractUnderUnitPrice(new BigDecimal("4000"));
        var directItems = InvoiceServiceImpl.buildWorkRecordItems(
                direct, java.time.YearMonth.of(2026, 7));
        assertEquals(2, directItems.size());
        assertEquals(0, new BigDecimal("860000").compareTo(
                directItems.get(0).getAmount().add(directItems.get(1).getAmount())));
        assertEquals(0, new BigDecimal("6000").compareTo(directItems.get(1).getUnitPrice()));

        // 直接指定の控除（4,000円/h・実績130h → 760,000円、単価はマイナス表示）
        var directUnder = unbilled("800000", "130", "760000");
        directUnder.setContractSettlementMethod("直接指定");
        directUnder.setContractOverUnitPrice(new BigDecimal("6000"));
        directUnder.setContractUnderUnitPrice(new BigDecimal("4000"));
        var underItems = InvoiceServiceImpl.buildWorkRecordItems(
                directUnder, java.time.YearMonth.of(2026, 7));
        assertEquals(2, underItems.size());
        assertEquals(0, new BigDecimal("760000").compareTo(
                underItems.get(0).getAmount().add(underItems.get(1).getAmount())));
        assertEquals(0, new BigDecimal("-4000").compareTo(underItems.get(1).getUnitPrice()));
    }

    @Test
    void createReturnInvoice_既に返還済みなら二重発行を拒否する() {
        Invoice original = editableInvoice();
        original.setStatus("返還済");
        original.setInvoiceType("NORMAL");
        when(invoiceMapper.selectOne(any())).thenReturn(original);

        assertThrows(BusinessException.class, () -> invoiceService.createReturnInvoice(1L, null));
        verify(invoiceMapper, never()).insert(any(Invoice.class));
    }

    @Test
    void addPayment_返還済み原請求書は拒否する() {
        Invoice invoice = editableInvoice();
        invoice.setStatus("返還済");
        invoice.setInvoiceType("NORMAL");
        invoice.setTotal(new BigDecimal("1045000"));
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);

        InvoicePaymentCreateRequest request = new InvoicePaymentCreateRequest();
        request.setAmount(new BigDecimal("1000"));
        request.setPaidDate(LocalDate.now());
        assertThrows(BusinessException.class, () -> invoiceService.addPayment(1L, request));
        verify(invoicePaymentMapper, never()).insert(any(InvoicePayment.class));
    }

    @Test
    void generate_基本行だけが二重請求防止の請求権を持つ() {
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-07"))
                .thenReturn(List.of(unbilled("900000", "190", "950000")));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));

        invoiceService.generate(1L, "2026-07");

        java.util.List<InvoiceItem> items = capturedItems();
        assertEquals(10L, items.get(0).getActiveWorkRecordId());
        assertNull(items.get(1).getActiveWorkRecordId());
    }

    @Test
    void generate_請求権が既にあれば二重請求として409になる() {
        // 同時生成の2本目: 実績ロック取得後に1本目の請求権が見える状態。
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-07"))
                .thenReturn(List.of(unbilled("900000", "160", "900000")));
        when(invoiceMapper.selectActiveClaimWorkRecordIdsForUpdate(anyList()))
                .thenReturn(List.of(10L));

        BusinessException e = assertThrows(BusinessException.class,
                () -> invoiceService.generate(1L, "2026-07"));
        assertEquals(409, e.getCode());
        verify(invoiceMapper, never()).insert(any(Invoice.class));
        verify(invoiceItemMapper, never()).insert(any(InvoiceItem.class));
    }

    @Test
    void buildWorkRecordItems_適用単価が無い旧実績は超過でも基本行1行で合計一致する() {
        UnbilledWorkRecordDto dto = unbilled("600000", "190", "583333");
        dto.setSellingPrice(null);
        var items = InvoiceServiceImpl.buildWorkRecordItems(dto, java.time.YearMonth.of(2026, 7));
        assertEquals(1, items.size());
        assertEquals(0, new BigDecimal("583333").compareTo(items.get(0).getAmount()));
        assertEquals(10L, items.get(0).getActiveWorkRecordId());
    }

    @Test
    void createReturnInvoice_原請求書明細の請求権を解放する() {
        Invoice original = editableInvoice();
        original.setInvoiceNo("INV-202607-0001");
        original.setStatus("送付済");
        original.setInvoiceType("NORMAL");
        original.setTotal(new BigDecimal("990000"));
        when(invoiceMapper.selectOne(any())).thenReturn(original);
        InvoiceItem base = taxItem("900000", "10");
        base.setLineType("BASE");
        base.setLineNo(1);
        base.setWorkRecordId(10L);
        base.setActiveWorkRecordId(10L);
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(base));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);

        invoiceService.createReturnInvoice(1L, null);

        // 請求権の解放（active_work_record_id=NULL）と返還済への更新の両方が行われる。
        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.Wrapper<InvoiceItem>>
                captor = org.mockito.ArgumentCaptor.captor();
        verify(invoiceItemMapper).update(isNull(), captor.capture());
        assertTrue(captor.getValue().getSqlSet().contains("active_work_record_id"),
                captor.getValue().getSqlSet());
        // 返還明細自体は請求権を持たない。
        assertNull(capturedItems().get(0).getActiveWorkRecordId());
    }

    @Test
    void voidInvoice_再請求済みの返還請求書は取消できない() {
        Invoice returned = editableInvoice();
        returned.setId(2L);
        returned.setInvoiceType("RETURN");
        returned.setOriginalInvoiceId(1L);
        Invoice original = editableInvoice();
        original.setStatus("返還済");
        original.setInvoiceType("NORMAL");
        when(invoiceMapper.selectOne(any())).thenReturn(returned, original);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of());
        InvoiceItem base = taxItem("900000", "10");
        base.setLineType("BASE");
        base.setWorkRecordId(10L);
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(base));
        // 実績は訂正後の請求書に再請求済み（請求権がそちらにある）。
        when(invoiceMapper.selectActiveClaimWorkRecordIdsForUpdate(anyList()))
                .thenReturn(List.of(10L));

        BusinessException e = assertThrows(BusinessException.class,
                () -> invoiceService.voidInvoice(2L));
        assertEquals(409, e.getCode());
        verify(invoiceItemMapper, never()).delete(any());
        verify(invoiceMapper, never()).deleteById(anyLong());
    }

    @Test
    void addManualItem_返還請求書には手入力行を追加できない() {
        Invoice returned = editableInvoice();
        returned.setInvoiceType("RETURN");
        when(invoiceMapper.selectOne(any())).thenReturn(returned);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of());

        com.ses.dto.invoice.InvoiceItemCreateRequest request =
                new com.ses.dto.invoice.InvoiceItemCreateRequest();
        request.setItemName("調整");
        request.setQuantity(BigDecimal.ONE);
        request.setUnitPrice(new BigDecimal("1000"));
        assertThrows(BusinessException.class, () -> invoiceService.addManualItem(1L, request));
        verify(invoiceItemMapper, never()).insert(any(InvoiceItem.class));
    }

    @Test
    void deliveryWarnings_締め済み月の返還済みは再請求の案内を出す() {
        Invoice original = editableInvoice();
        original.setStatus("返還済");
        when(invoiceMapper.selectById(1L)).thenReturn(original);
        when(monthlyClosingService.isClosed("2026-07")).thenReturn(true);

        assertTrue(invoiceService.deliveryWarnings(1L)
                .contains("invoice.warning.rebillAfterReopen"));
    }

    private Customer legalCustomer(Long id) {
        Customer customer = new Customer();
        customer.setId(id);
        customer.setLegalEntityId(1L);
        return customer;
    }

    // ===== #1129 派遣料金 =====

    @Test
    void buildWorkRecordItems_派遣契約は派遣料金の品目になる() {
        var dto = unbilled("900000", "190", "950000");
        dto.setContractType("派遣");
        var items = InvoiceServiceImpl.buildWorkRecordItems(dto, java.time.YearMonth.of(2026, 10));
        assertEquals("派遣料金（基本）", items.get(0).getItemName());
        assertEquals("派遣料金（超過精算）", items.get(1).getItemName());
        assertTrue(items.get(0).getDescription().startsWith("派遣料金（基本）"));
    }

    @Test
    void defaultSubject_派遣のみ混在業務委託のみで言い分ける() {
        Customer customer = new Customer();
        assertEquals("2026年10月分 派遣料金",
                InvoiceServiceImpl.defaultSubject(customer, "2026-10", true, false));
        assertEquals("2026年10月分 業務委託料・派遣料金",
                InvoiceServiceImpl.defaultSubject(customer, "2026-10", true, true));
        assertEquals("2026年10月分 業務委託料",
                InvoiceServiceImpl.defaultSubject(customer, "2026-10", false, true));
        // 顧客既定件名が「業務委託料」でも派遣が混ざれば補う。独自件名は尊重する。
        customer.setDefaultSubject("業務委託料");
        assertEquals("2026年10月分 業務委託料・派遣料金",
                InvoiceServiceImpl.defaultSubject(customer, "2026-10", true, true));
        customer.setDefaultSubject("システム開発費");
        assertEquals("2026年10月分 システム開発費",
                InvoiceServiceImpl.defaultSubject(customer, "2026-10", true, true));
    }

    @Test
    void generate_派遣と準委任が混ざる請求書の件名と品目() {
        var dispatch = unbilled("900000", "160", "900000");
        dispatch.setWorkRecordId(10L);
        dispatch.setContractType("派遣");
        var quasi = unbilled("800000", "160", "800000");
        quasi.setWorkRecordId(11L);
        quasi.setContractType("準委任");
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-10"))
                .thenReturn(List.of(dispatch, quasi));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenReturn(1);
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));

        Invoice invoice = invoiceService.generate(1L, "2026-10");

        assertEquals("2026年10月分 業務委託料・派遣料金", invoice.getSubject());
        var items = capturedItems();
        assertEquals("派遣料金（基本）", items.get(0).getItemName());
        assertEquals("SES業務委託料（基本）", items.get(1).getItemName());
    }

    // ===== #1145 全額返還後の再請求への入金振替 =====

    @Test
    void generate_全額返還した原請求書の入金を再請求へ振り替える() {
        var dto = unbilled("900000", "160", "900000");
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-10"))
                .thenReturn(List.of(dto));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenAnswer(invocation -> {
            ((Invoice) invocation.getArgument(0)).setId(200L);
            return 1;
        });
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));
        // 原請求書（返還済）の明細が同じ実績を持つ
        InvoiceItem priorItem = new InvoiceItem();
        priorItem.setInvoiceId(100L);
        priorItem.setWorkRecordId(10L);
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(priorItem));
        Invoice original = new Invoice();
        original.setId(100L);
        original.setCustomerId(1L);
        original.setStatus("返還済");
        original.setInvoiceNo("INV-202610-0003");
        when(invoiceMapper.selectOne(any())).thenReturn(original);
        when(invoiceMapper.selectCount(any())).thenReturn(0L);
        InvoicePayment payment = new InvoicePayment();
        payment.setId(300L);
        payment.setInvoiceId(100L);
        payment.setPaidDate(LocalDate.of(2026, 11, 30));
        payment.setAmount(new BigDecimal("990000"));
        payment.setFee(BigDecimal.ZERO);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of(payment));

        Invoice invoice = invoiceService.generate(1L, "2026-10");

        assertEquals(200L, invoice.getId());
        assertEquals("未送付", invoice.getStatus(), "訂正後の請求書を送れるよう未送付のまま");
        // 入金行そのものを新請求書へ移す（複製しないので二重にならない）
        verify(invoicePaymentMapper, times(1)).update(isNull(), any());
        verify(invoicePaymentMapper, never()).insert(any(InvoicePayment.class));
        verify(bankDepositMapper, times(1)).update(isNull(), any());
    }

    @Test
    void generate_再請求額を超える入金は残額を原請求書に残す() {
        var dto = unbilled("800000", "160", "800000");
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-10"))
                .thenReturn(List.of(dto));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenAnswer(invocation -> {
            ((Invoice) invocation.getArgument(0)).setId(200L);
            return 1;
        });
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));
        InvoiceItem priorItem = new InvoiceItem();
        priorItem.setInvoiceId(100L);
        priorItem.setWorkRecordId(10L);
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(priorItem));
        Invoice original = new Invoice();
        original.setId(100L);
        original.setCustomerId(1L);
        original.setStatus("返還済");
        original.setInvoiceNo("INV-202610-0003");
        when(invoiceMapper.selectOne(any())).thenReturn(original);
        when(invoiceMapper.selectCount(any())).thenReturn(0L);
        InvoicePayment payment = new InvoicePayment();
        payment.setId(300L);
        payment.setInvoiceId(100L);
        payment.setPaidDate(LocalDate.of(2026, 11, 30));
        payment.setAmount(new BigDecimal("990000"));
        payment.setFee(BigDecimal.ZERO);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of(payment));

        invoiceService.generate(1L, "2026-10");

        // 新請求総額880,000まで振替し、残額110,000は原請求書へ新規行で残す
        verify(invoicePaymentMapper, times(1)).insert(any(InvoicePayment.class));
        verify(invoicePaymentMapper, times(1)).update(isNull(), any());
    }

    @Test
    void generate_入金日の月が締め済みなら入金振替ごと再請求を止める() {
        var dto = unbilled("900000", "160", "900000");
        when(invoiceMapper.selectUnbilledWorkRecords(1L, "2026-10"))
                .thenReturn(List.of(dto));
        when(invoiceMapper.selectMaxInvoiceNoIncludingDeleted(anyString())).thenReturn(null);
        when(invoiceMapper.insert(any(Invoice.class))).thenAnswer(invocation -> {
            ((Invoice) invocation.getArgument(0)).setId(200L);
            return 1;
        });
        when(invoiceItemMapper.insert(any(InvoiceItem.class))).thenReturn(1);
        when(systemConfigService.getDecimal(any(), any())).thenReturn(new BigDecimal("0.10"));
        InvoiceItem priorItem = new InvoiceItem();
        priorItem.setInvoiceId(100L);
        priorItem.setWorkRecordId(10L);
        when(invoiceItemMapper.selectList(any())).thenReturn(List.of(priorItem));
        Invoice original = new Invoice();
        original.setId(100L);
        original.setCustomerId(1L);
        original.setStatus("返還済");
        original.setInvoiceNo("INV-202610-0003");
        when(invoiceMapper.selectOne(any())).thenReturn(original);
        when(invoiceMapper.selectCount(any())).thenReturn(0L);
        InvoicePayment payment = new InvoicePayment();
        payment.setId(300L);
        payment.setInvoiceId(100L);
        payment.setPaidDate(LocalDate.of(2026, 11, 30));
        payment.setAmount(new BigDecimal("990000"));
        payment.setFee(BigDecimal.ZERO);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of(payment));
        doThrow(BusinessException.of(400, "error.closing.hardLocked"))
                .when(monthlyClosingService).assertOpenForUpdate("2026-11");

        BusinessException e = assertThrows(BusinessException.class,
                () -> invoiceService.generate(1L, "2026-10"));

        assertEquals("error.closing.hardLocked", e.getMessageKey());
        verify(invoicePaymentMapper, never()).update(isNull(), any());
        verify(bankDepositMapper, never()).update(isNull(), any());
    }

    @Test
    void changeStatus_振替入金で完済の再請求書は送付遷移で入金済になる() {
        Invoice invoice = editableInvoice();
        invoice.setTotal(new BigDecimal("990000"));
        when(invoiceMapper.selectOne(any())).thenReturn(invoice);
        InvoicePayment payment = new InvoicePayment();
        payment.setId(300L);
        payment.setInvoiceId(1L);
        payment.setPaidDate(LocalDate.of(2026, 11, 30));
        payment.setAmount(new BigDecimal("990000"));
        payment.setFee(BigDecimal.ZERO);
        when(invoicePaymentMapper.selectList(any())).thenReturn(List.of(payment));
        when(invoiceMapper.selectList(any())).thenReturn(List.of());
        when(invoiceMapper.updateById(any(Invoice.class))).thenReturn(1);

        invoiceService.changeStatus(1L, "送付済", null);

        assertEquals("入金済", invoice.getStatus());
        assertNotNull(invoice.getSentAt());
    }

    /** #1847: 適用できない申請は受付の時点で断る。 */
    @Test
    void validateApprovalRequest_状態に合わない申請を断る() {
        Invoice sent = new Invoice();
        sent.setId(61L);
        sent.setCustomerId(1L);
        sent.setLegalEntityId(1L);
        sent.setBillingMonth("2026-07");
        sent.setStatus("送付済");
        when(invoiceMapper.selectById(61L)).thenReturn(sent);
        assertEquals("error.invoice.voidNotAllowed", assertThrows(BusinessException.class,
                () -> invoiceService.validateApprovalRequest(61L, "void", null)).getMessageKey());
        assertEquals("error.invoice.statusTransitionInvalid", assertThrows(BusinessException.class,
                () -> invoiceService.validateApprovalRequest(61L, "send", "送付済")).getMessageKey());

        sent.setStatus("未送付");
        invoiceService.validateApprovalRequest(61L, "void", null);
        invoiceService.validateApprovalRequest(61L, "send", "送付済");
    }
}
