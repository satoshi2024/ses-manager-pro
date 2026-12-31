package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.invoice.InvoiceBalanceDto;
import com.ses.dto.invoice.InvoicePaymentCreateRequest;
import com.ses.dto.invoice.InvoicePaymentResponse;
import com.ses.dto.reconciliation.BankDepositDto;
import com.ses.dto.reconciliation.PendingDepositDto;
import com.ses.dto.reconciliation.ReconciliationCandidateDto;
import com.ses.dto.reconciliation.ReconciliationFetchResultDto;
import com.ses.entity.BankDeposit;
import com.ses.mapper.BankDepositMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.billing.BankDepositSource;
import com.ses.service.InvoiceService;
import com.ses.service.billing.PaymentReconciliationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentReconciliationServiceImplTest {

    @Mock
    private BankDepositMapper bankDepositMapper;

    @Mock
    private InvoiceMapper invoiceMapper;

    @Mock
    private BankDepositSource bankDepositSource;

    @Mock
    private InvoiceService invoiceService;

    @Mock
    private ApplicationContext applicationContext;

    @Mock
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.accounting.SalesInvoiceIntegrationService> salesInvoiceIntegration;

    @Mock
    private com.ses.service.accounting.SalesInvoiceIntegrationService salesInvoiceIntegrationService;

    @Mock
    private com.ses.service.AuditLogService auditLogService;

    @Mock
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    @Mock
    private com.ses.mapper.PayerNameAliasMapper payerNameAliasMapper;

    @InjectMocks
    private PaymentReconciliationServiceImpl service;

    @BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        // fetchAndReconcile内の自動消込はSpringプロキシ経由(@Transactional有効化)で自身のapply()を呼ぶため、
        // ApplicationContext#getBean が自分自身を返すようにする（既存のFreeeIntegrationServiceImpl#refresh呼び出しと同じ手法）。
        org.springframework.test.util.ReflectionTestUtils.setField(
                service, "legalEntityContextService", legalEntityContextService);
        org.springframework.test.util.ReflectionTestUtils.setField(
                service, "payerNameAliasMapper", payerNameAliasMapper);
        lenient().when(payerNameAliasMapper.selectList(any())).thenReturn(List.of());
        lenient().when(applicationContext.getBean(PaymentReconciliationService.class)).thenReturn(service);
        lenient().when(legalEntityContextService.resolveLegalEntityIdForRead()).thenReturn(1L);
        lenient().when(legalEntityContextService.isSingleLegalEntityTenant()).thenReturn(true);
    }

    @AfterEach
    void clearTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    private BankDepositDto depositDto(String freeeId, LocalDate date, BigDecimal amount, String payerName) {
        BankDepositDto d = new BankDepositDto();
        d.setFreeeDepositId(freeeId);
        d.setDepositDate(date);
        d.setAmount(amount);
        d.setPayerName(payerName);
        return d;
    }

    private BankDeposit depositEntity(Long id, LocalDate date, BigDecimal amount, String payerName, String status) {
        BankDeposit e = new BankDeposit();
        e.setId(id);
        e.setDepositDate(date);
        e.setAmount(amount);
        e.setPayerName(payerName);
        e.setStatus(status);
        return e;
    }

    private InvoiceBalanceDto invoiceBalance(Long invoiceId, String invoiceNo, Long customerId, String customerName,
                                              BigDecimal balance, LocalDate dueDate) {
        InvoiceBalanceDto b = new InvoiceBalanceDto();
        b.setInvoiceId(invoiceId);
        b.setInvoiceNo(invoiceNo);
        b.setCustomerId(customerId);
        b.setCustomerName(customerName);
        b.setBalance(balance);
        b.setDueDate(dueDate);
        return b;
    }

    // ===== fetchAndReconcile: 高信頼一致(金額＋名義)は自動消込される =====
    @Test
    void fetchAndReconcile_autoMatchesWhenAmountAndNameMatch() {
        LocalDate depositDate = LocalDate.of(2026, 7, 20);
        when(bankDepositSource.fetch(any(), any()))
                .thenReturn(List.of(depositDto("D1", depositDate, new BigDecimal("550000"), "サンプル商事株式会社")));
        when(bankDepositMapper.insert(any(BankDeposit.class))).thenReturn(1);

        BankDeposit unresolved = depositEntity(1L, depositDate, new BigDecimal("550000"), "サンプル商事株式会社", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(unresolved));
        when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of(
                invoiceBalance(55L, "INV-202607-0003", 9L, "サンプル商事", new BigDecimal("550000"), LocalDate.of(2026, 8, 31))
        ));

        // apply()内部のFOR UPDATE取得
        when(bankDepositMapper.selectOne(any())).thenReturn(unresolved);
        InvoicePaymentResponse paymentResponse = new InvoicePaymentResponse();
        paymentResponse.setId(999L);
        when(invoiceService.addPayment(eq(55L), any(InvoicePaymentCreateRequest.class))).thenReturn(paymentResponse);
        when(bankDepositMapper.update(isNull(), any())).thenReturn(1);
        when(bankDepositMapper.selectCount(any())).thenReturn(0L);

        ReconciliationFetchResultDto result = service.fetchAndReconcile(depositDate.minusDays(1), depositDate);

        assertEquals(1, result.getFetchedCount());
        assertEquals(1, result.getNewCount());
        assertEquals(1, result.getAutoMatchedCount());
        assertEquals(0, result.getPendingCount());

        ArgumentCaptor<InvoicePaymentCreateRequest> captor = ArgumentCaptor.forClass(InvoicePaymentCreateRequest.class);
        verify(invoiceService, times(1)).addPayment(eq(55L), captor.capture());
        assertEquals(new BigDecimal("550000"), captor.getValue().getAmount());
        assertEquals(depositDate, captor.getValue().getPaidDate());
    }

    // ===== fetchAndReconcile: 重複したfreee_deposit_idは新規カウントされない(冪等) =====
    @Test
    void fetchAndReconcile_skipsDuplicateFreeeDepositId() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        when(bankDepositSource.fetch(any(), any()))
                .thenReturn(List.of(depositDto("D1", date, new BigDecimal("1000"), "テスト")));
        when(bankDepositMapper.insert(any(BankDeposit.class))).thenThrow(new DuplicateKeyException("dup"));
        when(bankDepositMapper.selectList(any())).thenReturn(List.of());
        when(bankDepositMapper.selectCount(any())).thenReturn(0L);

        ReconciliationFetchResultDto result = service.fetchAndReconcile(date.minusDays(1), date);

        assertEquals(1, result.getFetchedCount());
        assertEquals(0, result.getNewCount());
        assertEquals(0, result.getAutoMatchedCount());
        verify(invoiceService, never()).addPayment(any(), any());
    }

    // ===== fetchAndReconcile: 複数請求書が高信頼一致した場合は取り違え防止のため自動確定しない =====
    @Test
    void fetchAndReconcile_doesNotAutoApplyWhenMultipleHighConfidenceMatches() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        when(bankDepositSource.fetch(any(), any()))
                .thenReturn(List.of(depositDto("D1", date, new BigDecimal("100000"), "サンプル商事株式会社")));
        when(bankDepositMapper.insert(any(BankDeposit.class))).thenReturn(1);

        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("100000"), "サンプル商事株式会社", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(unresolved));
        when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of(
                invoiceBalance(1L, "INV-1", 9L, "サンプル商事", new BigDecimal("100000"), date),
                invoiceBalance(2L, "INV-2", 9L, "サンプル商事", new BigDecimal("100000"), date)
        ));
        when(bankDepositMapper.selectCount(any())).thenReturn(1L);

        ReconciliationFetchResultDto result = service.fetchAndReconcile(date.minusDays(1), date);

        assertEquals(0, result.getAutoMatchedCount());
        assertEquals(1, result.getPendingCount());
        verify(invoiceService, never()).addPayment(any(), any());
    }

    // ===== listPending: 金額のみ一致 → 候補提示（自動確定しない） =====
    @Test
    void listPending_classifiesAsCandidateWhenOnlyAmountMatches() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("300000"), "フリコミ ホゲカブ", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(unresolved));
        when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of(
                invoiceBalance(1L, "INV-1", 1L, "全然違う株式会社", new BigDecimal("300000"), LocalDate.of(2020, 1, 1))
        ));

        List<PendingDepositDto> pending = service.listPending();

        assertEquals(1, pending.size());
        assertEquals("candidate", pending.get(0).getClassification());
        assertEquals(1, pending.get(0).getCandidates().size());
        assertTrue(pending.get(0).getCandidates().get(0).isAmountMatch());
        assertFalse(pending.get(0).getCandidates().get(0).isNameMatch());
    }

    // ===== listPending: 過入金(金額不一致だが名義一致) → 候補止まり。自動消込されない =====
    @Test
    void listPending_overpaymentWithNameMatchIsCandidateNotAuto() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("600000"), "サンプル商事株式会社", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(unresolved));
        when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of(
                invoiceBalance(1L, "INV-1", 1L, "サンプル商事", new BigDecimal("550000"), date)
        ));

        List<PendingDepositDto> pending = service.listPending();

        assertEquals("candidate", pending.get(0).getClassification());
        assertFalse(pending.get(0).getCandidates().get(0).isAmountMatch());
        assertTrue(pending.get(0).getCandidates().get(0).isNameMatch());
    }

    // ===== listPending: 金額・名義とも不一致 → 保留（候補なし） =====
    @Test
    void listPending_classifiesAsPendingWhenNoCandidateFound() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("777"), "不明", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(unresolved));
        when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of(
                invoiceBalance(1L, "INV-1", 1L, "全く関係ない会社", new BigDecimal("999999"), LocalDate.of(2020, 1, 1))
        ));

        List<PendingDepositDto> pending = service.listPending();

        assertEquals("pending", pending.get(0).getClassification());
        assertTrue(pending.get(0).getCandidates().isEmpty());
    }

    // ===== apply: 手動確定で正しくrecalcPaymentStatus連動(addPayment)を呼び、消込済へ遷移する =====
    @Test
    void apply_manuallyConfirmsAndDelegatesToInvoiceServiceAddPayment() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("200000"), "テスト入金", "未消込");
        when(bankDepositMapper.selectOne(any())).thenReturn(unresolved);
        InvoicePaymentResponse resp = new InvoicePaymentResponse();
        resp.setId(42L);
        when(invoiceService.addPayment(eq(10L), any())).thenReturn(resp);
        when(bankDepositMapper.update(isNull(), any())).thenReturn(1);

        service.apply(1L, 10L);

        verify(invoiceService, times(1)).addPayment(eq(10L), any());
        verify(bankDepositMapper, times(1)).update(isNull(), any());
    }

    @Test
    void apply_消込が確定したらfreeeの取引の消込へ反映するジョブを同じトランザクションで登録する() {
        LocalDate date = LocalDate.of(2026, 11, 13);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("889900"), "ｶ)ｸﾛｽﾃﾂｸ", "未消込");
        unresolved.setFreeeDepositId("2542342002");
        when(bankDepositMapper.selectOne(any())).thenReturn(unresolved);
        InvoicePaymentResponse resp = new InvoicePaymentResponse();
        resp.setId(43L);
        when(invoiceService.addPayment(eq(10L), any())).thenReturn(resp);
        when(bankDepositMapper.update(isNull(), any())).thenReturn(1);
        when(salesInvoiceIntegration.getIfAvailable()).thenReturn(salesInvoiceIntegrationService);

        service.apply(1L, 10L);

        verify(salesInvoiceIntegrationService).enqueueDepositReconcile(1L, "2542342002", 10L, 43L, new BigDecimal("889900"), BigDecimal.ZERO);
    }

    @Test
    void apply_freeeへの反映ジョブの登録に失敗してもSESの消込は確定し監査に残す() {
        LocalDate date = LocalDate.of(2026, 11, 13);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("889900"), "ｶ)ｸﾛｽﾃﾂｸ", "未消込");
        unresolved.setFreeeDepositId("2542342003");
        when(bankDepositMapper.selectOne(any())).thenReturn(unresolved);
        InvoicePaymentResponse resp = new InvoicePaymentResponse();
        resp.setId(44L);
        when(invoiceService.addPayment(eq(10L), any())).thenReturn(resp);
        when(bankDepositMapper.update(isNull(), any())).thenReturn(1);
        when(salesInvoiceIntegration.getIfAvailable()).thenReturn(salesInvoiceIntegrationService);
        // 以前はここで409が外へ出て、SESの消込（入金登録・入金明細の消込済み）ごと巻き戻っていた
        when(salesInvoiceIntegrationService.enqueueDepositReconcile(any(), any(), any(), any(), any(), any()))
                .thenThrow(new BusinessException(409, "同一の冪等性キーに対して異なるペイロードでの再送は拒否されます"));

        assertDoesNotThrow(() -> service.apply(1L, 10L));

        verify(invoiceService).addPayment(eq(10L), any());
        verify(bankDepositMapper).update(isNull(), any());
        verify(auditLogService).record(any(), eq("POST"), eq("/api/reconciliation/1/apply"), eq(200),
                eq("FREEE_RECONCILE_NOT_QUEUED"), eq(false));
    }

    @Test
    void apply_切り替え済み法人はfreeeへの反映を試みず正常に終わり失敗監査も残さない() {
        LocalDate date = LocalDate.of(2026, 11, 13);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("889900"), "ｶ)ｸﾛｽﾃﾂｸ", "未消込");
        unresolved.setFreeeDepositId("2542342004");
        when(bankDepositMapper.selectOne(any())).thenReturn(unresolved);
        InvoicePaymentResponse resp = new InvoicePaymentResponse();
        resp.setId(45L);
        when(invoiceService.addPayment(eq(10L), any())).thenReturn(resp);
        when(bankDepositMapper.update(isNull(), any())).thenReturn(1);
        when(salesInvoiceIntegration.getIfAvailable()).thenReturn(salesInvoiceIntegrationService);
        com.ses.service.gl.GlLedgerSwitchService switchService =
                mock(com.ses.service.gl.GlLedgerSwitchService.class);
        when(switchService.isSwitched("default", 1L)).thenReturn(true);
        org.springframework.test.util.ReflectionTestUtils.setField(
                service, "glLedgerSwitchService", switchService);

        assertDoesNotThrow(() -> service.apply(1L, 10L));

        verify(invoiceService).addPayment(eq(10L), any());
        verify(salesInvoiceIntegrationService, never())
                .enqueueDepositReconcile(any(), any(), any(), any(), any(), any());
        verify(auditLogService, never()).record(any(), any(), any(), anyInt(), any(), anyBoolean());
    }

    @Test
    void apply_送信停止の409は失敗監査にしない() {
        LocalDate date = LocalDate.of(2026, 11, 13);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("889900"), "ｶ)ｸﾛｽﾃﾂｸ", "未消込");
        unresolved.setFreeeDepositId("2542342005");
        when(bankDepositMapper.selectOne(any())).thenReturn(unresolved);
        InvoicePaymentResponse resp = new InvoicePaymentResponse();
        resp.setId(46L);
        when(invoiceService.addPayment(eq(10L), any())).thenReturn(resp);
        when(bankDepositMapper.update(isNull(), any())).thenReturn(1);
        when(salesInvoiceIntegration.getIfAvailable()).thenReturn(salesInvoiceIntegrationService);
        when(salesInvoiceIntegrationService.enqueueDepositReconcile(any(), any(), any(), any(), any(), any()))
                .thenThrow(BusinessException.of(409, "error.gl.switch.freeeStopped"));

        assertDoesNotThrow(() -> service.apply(1L, 10L));

        verify(auditLogService, never()).record(any(), any(), any(), anyInt(), any(), anyBoolean());
    }

    @Test
    void apply_消込できなければfreeeへの反映ジョブも登録しない() {
        LocalDate date = LocalDate.of(2026, 11, 13);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("889900"), "ｶ)ｸﾛｽﾃﾂｸ", "未消込");
        when(bankDepositMapper.selectOne(any())).thenReturn(unresolved);
        when(invoiceService.addPayment(eq(10L), any())).thenThrow(BusinessException.of(400, "error.invoice.overpayment"));
        lenient().when(salesInvoiceIntegration.getIfAvailable()).thenReturn(salesInvoiceIntegrationService);

        assertThrows(BusinessException.class, () -> service.apply(1L, 10L));

        verify(salesInvoiceIntegrationService, never()).enqueueDepositReconcile(any(), any(), any(), any(), any(), any());
    }

    @Test
    void apply_請求書scope拒否時は入金を消込済へ更新しない() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("200000"), "組織外入金", "未消込");
        when(bankDepositMapper.selectOne(any())).thenReturn(unresolved);
        when(invoiceService.addPayment(eq(10L), any()))
                .thenThrow(BusinessException.of(404, "error.scope.notFound"));

        assertThrows(BusinessException.class, () -> service.apply(1L, 10L));

        verify(bankDepositMapper, never()).update(isNull(), any());
    }

    @Test
    void fetchAndReconcile_自動消込の請求書scope拒否時は入金を変更しない() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        when(bankDepositSource.fetch(any(), any()))
                .thenReturn(List.of(depositDto("D-SCOPE", date, new BigDecimal("550000"), "組織外商事株式会社")));
        when(bankDepositMapper.insert(any(BankDeposit.class))).thenReturn(1);

        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("550000"), "組織外商事株式会社", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(unresolved));
        when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of(
                invoiceBalance(55L, "INV-202607-0003", 9L, "組織外商事", new BigDecimal("550000"), date)
        ));
        when(bankDepositMapper.selectOne(any())).thenReturn(unresolved);
        when(invoiceService.addPayment(eq(55L), any()))
                .thenThrow(BusinessException.of(404, "error.scope.notFound"));
        when(bankDepositMapper.selectCount(any())).thenReturn(1L);

        ReconciliationFetchResultDto result = service.fetchAndReconcile(date.minusDays(1), date);

        assertEquals(0, result.getAutoMatchedCount());
        assertEquals(1, result.getPendingCount());
        verify(bankDepositMapper, never()).update(isNull(), any());
    }

    // ===== apply: 二重消込防止。既に消込済の入金へ再度applyすると例外になる =====
    @Test
    void apply_rejectsDoubleReconciliation() {
        BankDeposit alreadyDone = depositEntity(1L, LocalDate.now(), new BigDecimal("100"), "x", "消込済");
        when(bankDepositMapper.selectOne(any())).thenReturn(alreadyDone);

        assertThrows(BusinessException.class, () -> service.apply(1L, 10L));
        verify(invoiceService, never()).addPayment(any(), any());
    }

    @Test
    void apply_throwsWhenDepositNotFound() {
        when(bankDepositMapper.selectOne(any())).thenReturn(null);
        assertThrows(BusinessException.class, () -> service.apply(999L, 10L));
    }

    // ===== 突合スコアリングの純関数テスト =====
    @Test
    void normalizeName_stripsCorporateSuffixesAndWhitespace() {
        assertEquals(PaymentReconciliationServiceImpl.normalizeName("サンプル商事"),
                PaymentReconciliationServiceImpl.normalizeName("株式会社サンプル商事"));
        assertEquals("", PaymentReconciliationServiceImpl.normalizeName(null));
    }

    @Test
    void isNameMatch_trueForNormalizedSubstringMatch() {
        assertTrue(PaymentReconciliationServiceImpl.isNameMatch("サンプル商事株式会社", "サンプル商事"));
        assertFalse(PaymentReconciliationServiceImpl.isNameMatch("サンプル商事株式会社", "全く関係ない会社"));
        assertFalse(PaymentReconciliationServiceImpl.isNameMatch(null, "サンプル商事"));
    }

    @Test
    void isKanaNameMatch_matchesBankHalfWidthKanaWithCorporateAbbreviation() {
        // 銀行の振込名義: 半角カナ・小書き文字なし・法人略号付き
        assertTrue(PaymentReconciliationServiceImpl.isKanaNameMatch("サンプルショウジ", "ｶ)ｻﾝﾌﾟﾙｼﾖｳｼﾞ"));
        assertTrue(PaymentReconciliationServiceImpl.isKanaNameMatch("さんぷるしょうじ", "ｻﾝﾌﾟﾙｼﾖｳｼﾞ(ｶ"));
        assertTrue(PaymentReconciliationServiceImpl.isKanaNameMatch("カブシキガイシャ　サンプルショウジ", "ｶ) ｻﾝﾌﾟﾙ ｼﾖｳｼﾞ"));
        assertTrue(PaymentReconciliationServiceImpl.isKanaNameMatch("サンプルショウジ", "ｻﾝﾌﾟﾙ(ｶ)ｼﾖｳｼﾞ"));
        assertTrue(PaymentReconciliationServiceImpl.isKanaNameMatch("エス・イー・エス", "ｴｽｲ-ｴｽ"));
        // 4文字以上の部分一致（支店名付き等）
        assertTrue(PaymentReconciliationServiceImpl.isKanaNameMatch("サンプルショウジ", "ｶ)ｻﾝﾌﾟﾙｼﾖｳｼﾞﾄｳｷﾖｳｼﾃﾝ"));
    }

    @Test
    void isKanaNameMatch_rejectsShortPartialsAndNonKana() {
        assertFalse(PaymentReconciliationServiceImpl.isKanaNameMatch("サン", "ｻﾝﾌﾟﾙｼﾖｳｼﾞ"), "短い部分一致で自動消込しない");
        assertFalse(PaymentReconciliationServiceImpl.isKanaNameMatch("サンプルショウジ", "ｶ)ﾍﾞﾂﾉｶｲｼﾔ"));
        assertFalse(PaymentReconciliationServiceImpl.isKanaNameMatch(null, "ｻﾝﾌﾟﾙｼﾖｳｼﾞ"));
        assertFalse(PaymentReconciliationServiceImpl.isKanaNameMatch("サンプル商事", "ｻﾝﾌﾟﾙ商事"), "漢字はカナ照合の対象外");
        // 法人略号だけの名義は空になり一致しない
        assertFalse(PaymentReconciliationServiceImpl.isKanaNameMatch("カ", "ｶ)"));
    }

    @Test
    void score_usesCustomerKanaForHalfWidthKanaPayerName() {
        BankDeposit deposit = depositEntity(1L, LocalDate.of(2026, 1, 31), new BigDecimal("330000"), "ｶ)ｻﾝﾌﾟﾙｼﾖｳｼﾞ", "未消込");
        InvoiceBalanceDto inv = invoiceBalance(1L, "INV-1", 1L, "株式会社サンプル商事", new BigDecimal("330000"), LocalDate.of(2026, 1, 31));
        inv.setCustomerNameKana("サンプルショウジ");

        ReconciliationCandidateDto candidate = PaymentReconciliationServiceImpl.score(deposit, inv, PaymentReconciliationServiceImpl.configuredFeeLimit(null));

        assertTrue(candidate.isNameMatch(), "漢字の顧客名でも会社名カナで振込名義と一致する");
        assertTrue(candidate.isAmountMatch());
    }

    @Test
    void score_returnsNullWhenNoFactorMatches() {
        BankDeposit deposit = depositEntity(1L, LocalDate.of(2026, 1, 1), new BigDecimal("1"), "不明", "未消込");
        InvoiceBalanceDto inv = invoiceBalance(1L, "INV-1", 1L, "関係ない会社", new BigDecimal("999999999"), LocalDate.of(2000, 1, 1));
        assertNull(PaymentReconciliationServiceImpl.score(deposit, inv, PaymentReconciliationServiceImpl.configuredFeeLimit(null)));
    }

    @Test
    void score_期日近傍だけでは候補にならない() {
        // #421: 金額も名義も一致しない他社請求書が一致度20で候補を占めないこと
        BankDeposit deposit = depositEntity(1L, LocalDate.of(2026, 7, 20), new BigDecimal("401500"), "架空青葉商事カ）", "未消込");
        InvoiceBalanceDto inv = invoiceBalance(1L, "INV-1", 1L, "全く関係ない会社", new BigDecimal("999999"), LocalDate.of(2026, 7, 25));
        assertNull(PaymentReconciliationServiceImpl.score(deposit, inv, PaymentReconciliationServiceImpl.configuredFeeLimit(null)));
    }

    @Test
    void listPending_期日近傍だけの請求書しかなければ保留になる() {
        BankDeposit unresolved = depositEntity(1L, LocalDate.of(2026, 7, 20), new BigDecimal("401500"), "架空青葉商事カ）", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(unresolved));
        when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of(
                invoiceBalance(1L, "INV-1", 1L, "全く関係ない会社", new BigDecimal("999999"), LocalDate.of(2026, 7, 25))
        ));

        List<PendingDepositDto> pending = service.listPending();

        assertEquals("pending", pending.get(0).getClassification());
        assertTrue(pending.get(0).getCandidates().isEmpty());
    }

    @Test
    void listInvoiceOptions_未回収請求書を顧客名と残高付きで返す() {
        InvoiceBalanceDto inv = invoiceBalance(7L, "INV-7", 3L, "サンプル商事", new BigDecimal("120000"), LocalDate.of(2026, 8, 31));
        inv.setBillingMonth("2026-07");
        inv.setStatus("一部入金");
        when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of(inv));

        var options = service.listInvoiceOptions();

        assertEquals(1, options.size());
        assertEquals(7L, options.get(0).invoiceId());
        assertEquals("サンプル商事", options.get(0).customerName());
        assertEquals(new BigDecimal("120000"), options.get(0).balance());
        assertEquals("2026-07", options.get(0).billingMonth());
        verify(invoiceMapper).selectOutstandingBalancesForTenant("default", 1L);
    }

    @Test
    void 複数法人環境ではscope無効の利用者でも強一致しない入金を隠して消込を拒否する() {
        // #1537 review 中2: 法人列のないt_bank_depositから他法人の振込名義・金額を漏らさない。
        when(legalEntityContextService.isSingleLegalEntityTenant()).thenReturn(false);
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit otherLegalSameAmount = depositEntity(1L, date, new BigDecimal("100000"), "他法人顧客株式会社", "未消込");
        BankDeposit ownLegalStrongMatch = depositEntity(2L, date, new BigDecimal("100000"), "サンプル商事株式会社", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(otherLegalSameAmount, ownLegalStrongMatch));
        when(invoiceMapper.selectOutstandingBalancesForTenant(eq("default"), eq(1L))).thenReturn(List.of(
                invoiceBalance(55L, "INV-55", 9L, "サンプル商事", new BigDecimal("100000"), date)));

        List<PendingDepositDto> pending = service.listPending();
        assertEquals(1, pending.size());
        assertEquals(2L, pending.get(0).getDepositId());
        verify(invoiceMapper).selectOutstandingBalancesForTenant("default", 1L);

        when(bankDepositMapper.selectOne(any())).thenReturn(otherLegalSameAmount);
        BusinessException ex = assertThrows(BusinessException.class, () -> service.apply(1L, 55L));
        assertEquals(404, ex.getCode());
        assertEquals("error.reconciliation.depositNotFound", ex.getMessageKey());
        verify(invoiceService, never()).addPayment(any(), any());
    }

    @Test
    void 法人サービス未配線や2法人管理者のfetchは外部取得前に403で止める() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        when(legalEntityContextService.resolveLegalEntityIdForRead())
                .thenThrow(BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED"));

        BusinessException ambiguous = assertThrows(BusinessException.class,
                () -> service.fetchAndReconcile(date.minusDays(1), date));
        assertEquals(403, ambiguous.getCode());
        verify(bankDepositSource, never()).fetch(any(), any());

        org.springframework.test.util.ReflectionTestUtils.setField(service, "legalEntityContextService", null);
        BusinessException unwired = assertThrows(BusinessException.class, () -> service.listInvoiceOptions());
        assertEquals(403, unwired.getCode());
        assertEquals("LEGAL_ENTITY_CONTEXT_REQUIRED", unwired.getMessageKey());
    }

    // ===== #1709: 振込手数料を引かれた入金 =====
    @Test
    void score_名義が合い差が上限以下なら手数料候補として差額を提示する() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit deposit = depositEntity(1L, date, new BigDecimal("549560"), "ｶ)ｻﾝﾌﾟﾙｼﾖｳｼﾞ", "未消込");
        InvoiceBalanceDto inv = invoiceBalance(1L, "INV-1", 1L, "株式会社サンプル商事",
                new BigDecimal("550000"), date);
        inv.setCustomerNameKana("サンプルショウジ");

        ReconciliationCandidateDto candidate = PaymentReconciliationServiceImpl.score(deposit, inv, PaymentReconciliationServiceImpl.configuredFeeLimit(null));

        assertNotNull(candidate);
        assertFalse(candidate.isAmountMatch());
        assertTrue(candidate.isNameMatch());
        assertTrue(candidate.isFeeCandidate());
        assertEquals(new BigDecimal("440"), candidate.getSuggestedFee());
    }

    @Test
    void score_差が上限を超える場合と名義が合わない場合は手数料候補にしない() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        InvoiceBalanceDto inv = invoiceBalance(1L, "INV-1", 1L, "株式会社サンプル商事",
                new BigDecimal("550000"), date);
        inv.setCustomerNameKana("サンプルショウジ");

        // 差1001円（上限1000円超）
        ReconciliationCandidateDto overLimit = PaymentReconciliationServiceImpl.score(
                depositEntity(1L, date, new BigDecimal("548999"), "ｶ)ｻﾝﾌﾟﾙｼﾖｳｼﾞ", "未消込"), inv,
                PaymentReconciliationServiceImpl.configuredFeeLimit(null));
        assertNotNull(overLimit);
        assertFalse(overLimit.isFeeCandidate());
        assertEquals(BigDecimal.ZERO, overLimit.getSuggestedFee());

        // 名義不一致（金額も不一致のため候補自体にならない）
        assertNull(PaymentReconciliationServiceImpl.score(
                depositEntity(2L, date, new BigDecimal("549560"), "ｶ)ﾍﾞﾂﾉｶｲｼﾔ", "未消込"), inv,
                PaymentReconciliationServiceImpl.configuredFeeLimit(null)));
    }

    @Test
    void configuredFeeLimit_システム設定値を返し未配線は既定値負は0に倒す() {
        // 銀行明細画面もこの取得方法を使う（設定を変えたら両画面の候補が同じ上限で出る）
        com.ses.service.SystemConfigService config = mock(com.ses.service.SystemConfigService.class);
        when(config.getInt("reconciliation.fee-limit-yen", 1000)).thenReturn(2000);
        assertEquals(new BigDecimal("2000"), PaymentReconciliationServiceImpl.configuredFeeLimit(config));

        when(config.getInt("reconciliation.fee-limit-yen", 1000)).thenReturn(-500);
        assertEquals(BigDecimal.ZERO, PaymentReconciliationServiceImpl.configuredFeeLimit(config));

        assertEquals(new BigDecimal("1000"), PaymentReconciliationServiceImpl.configuredFeeLimit(null));
    }

    @Test
    void fetchAndReconcile_手数料候補は自動消込しない() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        when(bankDepositSource.fetch(any(), any())).thenReturn(List.of(
                depositDto("D-FEE", date, new BigDecimal("549560"), "サンプル商事株式会社")));
        when(bankDepositMapper.insert(any(BankDeposit.class))).thenReturn(1);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("549560"), "サンプル商事株式会社", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(unresolved));
        when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of(
                invoiceBalance(55L, "INV-55", 9L, "サンプル商事", new BigDecimal("550000"), date)));
        when(bankDepositMapper.selectCount(any())).thenReturn(1L);

        ReconciliationFetchResultDto result = service.fetchAndReconcile(date.minusDays(1), date);

        assertEquals(0, result.getAutoMatchedCount());
        verify(invoiceService, never()).addPayment(any(), any());
    }

    @Test
    void apply_手数料を指定すると入金登録とfreee反映ジョブへ手数料を渡す() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("549560"), "サンプル商事株式会社", "未消込");
        unresolved.setFreeeDepositId("2542342010");
        when(bankDepositMapper.selectOne(any())).thenReturn(unresolved);
        InvoicePaymentResponse resp = new InvoicePaymentResponse();
        resp.setId(47L);
        when(invoiceService.addPayment(eq(55L), any())).thenReturn(resp);
        when(bankDepositMapper.update(isNull(), any())).thenReturn(1);
        when(salesInvoiceIntegration.getIfAvailable()).thenReturn(salesInvoiceIntegrationService);

        service.apply(1L, 55L, new BigDecimal("440"));

        ArgumentCaptor<InvoicePaymentCreateRequest> captor =
                ArgumentCaptor.forClass(InvoicePaymentCreateRequest.class);
        verify(invoiceService).addPayment(eq(55L), captor.capture());
        assertEquals(new BigDecimal("549560"), captor.getValue().getAmount());
        assertEquals(new BigDecimal("440"), captor.getValue().getFee());
        verify(salesInvoiceIntegrationService).enqueueDepositReconcile(
                1L, "2542342010", 55L, 47L, new BigDecimal("549560"), new BigDecimal("440"));
    }

    @Test
    void apply_手数料が負または小数の場合は拒否する() {
        BusinessException negative = assertThrows(BusinessException.class,
                () -> service.apply(1L, 55L, new BigDecimal("-1")));
        assertEquals(400, negative.getCode());
        assertEquals("error.reconciliation.feeInvalid", negative.getMessageKey());

        BusinessException decimal = assertThrows(BusinessException.class,
                () -> service.apply(1L, 55L, new BigDecimal("440.5")));
        assertEquals(400, decimal.getCode());
        verify(invoiceService, never()).addPayment(any(), any());
    }

    @Test
    void 複数法人環境でも手数料を引かれた自法人の入金は一覧に出て消し込める() {
        when(legalEntityContextService.isSingleLegalEntityTenant()).thenReturn(false);
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit ownFeeDeposit = depositEntity(1L, date, new BigDecimal("549560"), "サンプル商事株式会社", "未消込");
        BankDeposit otherLegalDeposit = depositEntity(2L, date, new BigDecimal("549560"), "他法人顧客株式会社", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(ownFeeDeposit, otherLegalDeposit));
        when(invoiceMapper.selectOutstandingBalancesForTenant(eq("default"), eq(1L))).thenReturn(List.of(
                invoiceBalance(55L, "INV-55", 9L, "サンプル商事", new BigDecimal("550000"), date)));

        List<PendingDepositDto> pending = service.listPending();
        assertEquals(1, pending.size());
        assertEquals(1L, pending.get(0).getDepositId());
        assertTrue(pending.get(0).getCandidates().get(0).isFeeCandidate());
        assertEquals(new BigDecimal("440"), pending.get(0).getCandidates().get(0).getSuggestedFee());

        // 自法人の手数料候補は消し込める
        when(bankDepositMapper.selectOne(any())).thenReturn(ownFeeDeposit);
        InvoicePaymentResponse resp = new InvoicePaymentResponse();
        resp.setId(48L);
        when(invoiceService.addPayment(eq(55L), any())).thenReturn(resp);
        when(bankDepositMapper.update(isNull(), any())).thenReturn(1);
        assertDoesNotThrow(() -> service.apply(1L, 55L, new BigDecimal("440")));

        // 他法人の入金は apply も404のまま
        when(bankDepositMapper.selectOne(any())).thenReturn(otherLegalDeposit);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.apply(2L, 55L, new BigDecimal("440")));
        assertEquals(404, ex.getCode());
    }

    // ===== #1712: 振込名義の照合と学習 =====
    @Test
    void 名義照合_issueの表のとおりに一致する() {
        // 一致する行
        assertTrue(nameMatches("株式会社エスイーエス", "カブシキガイシャエスイーエス", "ｶ)ｴｽｲｰｴｽ"));
        assertTrue(nameMatches("株式会社エスイーエス", "エスイーエス", "ｴｽｲｰｴｽ(ｶ"));
        assertTrue(nameMatches("株式会社山田商事", "ヤマダショウジ", "ｶ)ﾔﾏﾀﾞｼﾖｳｼﾞ"));
        assertTrue(nameMatches("株式会社ABCシステム", "ABCシステム", "ｶ)ABCｼｽﾃﾑ"), "英数字を含むカナ");
        assertTrue(nameMatches("株式会社山田商事", "ヤマダショウジ", "振込 ｶ)ﾔﾏﾀﾞｼﾖｳｼﾞ"), "前置き「振込」");
        assertTrue(nameMatches("株式会社山田商事", "ヤマダショウジ", "ﾌﾘｺﾐ ｶ)ﾔﾏﾀﾞｼﾖｳｼﾞ"), "前置き「ﾌﾘｺﾐ」");
        assertTrue(nameMatches("合資会社山田", "ゴウシガイシャヤマダ", "ｼ)ﾔﾏﾀﾞ"), "合資会社の略号");
        // 一致しない行
        assertFalse(nameMatches("株式会社山田商事", null, "ｶ)ﾔﾏﾀﾞｼﾖｳｼﾞ"), "会社名カナ未登録");
        assertFalse(nameMatches("株式会社エス", "エス", "エスイーエス"), "短い会社名の部分一致");
        assertFalse(nameMatches("東", "ヒガシ", "東京商事"), "1文字の会社名の部分一致");
    }

    private boolean nameMatches(String customerName, String customerKana, String payerName) {
        return PaymentReconciliationServiceImpl.isNameMatch(customerName, payerName)
                || PaymentReconciliationServiceImpl.isKanaNameMatch(customerKana, payerName);
    }

    @Test
    void isNameMatch_全角半角と大小文字をそろえ短い名前は完全一致だけにする() {
        assertTrue(PaymentReconciliationServiceImpl.isNameMatch("株式会社ＡＢＣシステム", "abcシステム"));
        assertTrue(PaymentReconciliationServiceImpl.isNameMatch("東", "東"));
        assertFalse(PaymentReconciliationServiceImpl.isNameMatch("東", "東京商事"));
        assertFalse(PaymentReconciliationServiceImpl.isNameMatch("株式会社エス", "エスイーエス"));
    }

    @Test
    void fetchAndReconcile_短い会社名が別の会社の名義に含まれるだけでは自動消込しない() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        when(bankDepositSource.fetch(any(), any())).thenReturn(List.of(
                depositDto("D-SHORT", date, new BigDecimal("550000"), "東京商事")));
        when(bankDepositMapper.insert(any(BankDeposit.class))).thenReturn(1);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("550000"), "東京商事", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(unresolved));
        InvoiceBalanceDto inv = invoiceBalance(55L, "INV-55", 9L, "東", new BigDecimal("550000"), date);
        inv.setCustomerNameKana("ヒガシ");
        when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of(inv));
        when(bankDepositMapper.selectCount(any())).thenReturn(1L);

        ReconciliationFetchResultDto result = service.fetchAndReconcile(date.minusDays(1), date);

        assertEquals(0, result.getAutoMatchedCount());
        verify(invoiceService, never()).addPayment(any(), any());
    }

    @Test
    void 複数法人環境で名義に振込の前置きがある自法人の入金が一覧に出る() {
        when(legalEntityContextService.isSingleLegalEntityTenant()).thenReturn(false);
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit own = depositEntity(1L, date, new BigDecimal("550000"), "振込 ｶ)ﾔﾏﾀﾞｼﾖｳｼﾞ", "未消込");
        BankDeposit other = depositEntity(2L, date, new BigDecimal("550000"), "振込 ｶ)ﾀﾎｳｼﾞﾝ", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(own, other));
        InvoiceBalanceDto inv = invoiceBalance(55L, "INV-55", 9L, "株式会社山田商事",
                new BigDecimal("550000"), date);
        inv.setCustomerNameKana("ヤマダショウジ");
        when(invoiceMapper.selectOutstandingBalancesForTenant(eq("default"), eq(1L)))
                .thenReturn(List.of(inv));

        List<PendingDepositDto> pending = service.listPending();

        assertEquals(1, pending.size());
        assertEquals(1L, pending.get(0).getDepositId());
        assertTrue(pending.get(0).getCandidates().get(0).isNameMatch());
    }

    @Test
    void 会社名カナ未登録の顧客が候補と手動選択肢で分かる() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("550000"), "山田商事株式会社", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(unresolved));
        InvoiceBalanceDto inv = invoiceBalance(55L, "INV-55", 9L, "株式会社山田商事",
                new BigDecimal("550000"), date);
        // customerNameKana は未登録（null）
        when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of(inv));

        List<PendingDepositDto> pending = service.listPending();
        assertTrue(pending.get(0).getCandidates().get(0).isCustomerNameKanaMissing());
        assertTrue(service.listInvoiceOptions().get(0).customerNameKanaMissing());
    }

    @Test
    void apply_手動で対応づけた振込名義を顧客ごとに覚える() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("550000"), "振込 ｶ)ﾔﾏﾀﾞｼﾖｳｼﾞ", "未消込");
        when(bankDepositMapper.selectOne(any())).thenReturn(unresolved);
        InvoicePaymentResponse resp = new InvoicePaymentResponse();
        resp.setId(49L);
        when(invoiceService.addPayment(eq(55L), any())).thenReturn(resp);
        when(bankDepositMapper.update(isNull(), any())).thenReturn(1);
        com.ses.entity.Invoice invoice = new com.ses.entity.Invoice();
        invoice.setId(55L);
        invoice.setCustomerId(9L);
        when(invoiceService.getById(55L)).thenReturn(invoice);

        service.apply(1L, 55L);

        ArgumentCaptor<com.ses.entity.PayerNameAlias> captor =
                ArgumentCaptor.forClass(com.ses.entity.PayerNameAlias.class);
        verify(payerNameAliasMapper).insert(captor.capture());
        assertEquals("default", captor.getValue().getTenantId());
        assertEquals(9L, captor.getValue().getCustomerId());
        assertEquals("ヤマダシヨウジ", captor.getValue().getAliasKey());
    }

    @Test
    void applyAutomatically_自動消込では振込名義を覚えない() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("550000"), "山田商事株式会社", "未消込");
        when(bankDepositMapper.selectOne(any())).thenReturn(unresolved);
        InvoicePaymentResponse resp = new InvoicePaymentResponse();
        resp.setId(50L);
        when(invoiceService.addPayment(eq(55L), any())).thenReturn(resp);
        when(bankDepositMapper.update(isNull(), any())).thenReturn(1);

        service.applyAutomatically(1L, 55L);

        verify(payerNameAliasMapper, never()).insert(any(com.ses.entity.PayerNameAlias.class));
    }

    @Test
    void listPending_学習済みの振込名義は次から候補になるが自動消込の根拠にはしない() {
        LocalDate date = LocalDate.of(2026, 7, 20);
        BankDeposit unresolved = depositEntity(1L, date, new BigDecimal("550000"), "ｶ)ﾔﾏﾀﾞｼﾖｳｼﾞ", "未消込");
        when(bankDepositMapper.selectList(any())).thenReturn(List.of(unresolved));
        // 会社名カナ未登録で名義照合では合わない顧客
        InvoiceBalanceDto inv = invoiceBalance(55L, "INV-55", 9L, "株式会社山田商事",
                new BigDecimal("550000"), date);
        when(invoiceMapper.selectOutstandingBalancesForTenant(any(), any())).thenReturn(List.of(inv));
        com.ses.entity.PayerNameAlias alias = new com.ses.entity.PayerNameAlias();
        alias.setTenantId("default");
        alias.setCustomerId(9L);
        alias.setAliasKey("ヤマダシヨウジ");
        when(payerNameAliasMapper.selectList(any())).thenReturn(List.of(alias));

        List<PendingDepositDto> pending = service.listPending();

        assertEquals(1, pending.size());
        ReconciliationCandidateDto candidate = pending.get(0).getCandidates().get(0);
        assertFalse(candidate.isNameMatch());
        assertTrue(candidate.isLearnedNameMatch());
        assertTrue(candidate.isAmountMatch());
    }
}
