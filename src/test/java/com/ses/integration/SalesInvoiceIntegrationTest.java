package com.ses.integration;

import com.ses.common.exception.BusinessException;
import com.ses.dto.accounting.IntegrationTokensDto;
import com.ses.entity.*;
import com.ses.service.CustomerService;
import com.ses.service.InvoiceService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.accounting.SalesInvoiceIntegrationService;
import com.ses.service.integration.ExternalMappingService;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@SpringBootTest
@ActiveProfiles("test")
class SalesInvoiceIntegrationTest {

    @Autowired
    private SalesInvoiceIntegrationService salesIntegrationService;

    @Autowired
    private IntegrationConnectionService connectionService;

    @Autowired
    private ExternalMappingService mappingService;

    @Autowired
    private IntegrationJobService jobService;

    @Autowired
    private CustomerService customerService;

    @Autowired
    private InvoiceService invoiceService;

    @Autowired
    private MonthlyClosingService monthlyClosingService;

    @Autowired
    private com.ses.mapper.MonthlyClosingMapper monthlyClosingMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RestTemplate restTemplate;

    @Autowired
    private com.ses.service.accounting.AccountingIntegrationWorker accountingIntegrationWorker;

    private MockRestServiceServer mockServer;
    private IntegrationConnection connection;
    private Customer customer;
    private Invoice invoice;

    @AfterEach
    void cleanupFixtures() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
        if (invoice != null && invoice.getId() != null) {
            jdbcTemplate.update("DELETE FROM t_bank_deposit WHERE matched_invoice_id = ?", invoice.getId());
            invoiceService.removeById(invoice.getId());
            jdbcTemplate.update("DELETE FROM t_invoice_item WHERE invoice_id = ?", invoice.getId());
        }
        if (customer != null && customer.getId() != null) {
            jdbcTemplate.update("DELETE FROM t_invoice_item WHERE invoice_id IN (SELECT id FROM t_invoice WHERE customer_id = ?)", customer.getId());
            jdbcTemplate.update("DELETE FROM t_invoice WHERE customer_id = ?", customer.getId());
            customerService.removeById(customer.getId());
        }
        if (connection != null && connection.getId() != null) {
            jdbcTemplate.update("DELETE FROM t_integration_job_event WHERE job_id IN "
                    + "(SELECT id FROM t_integration_job WHERE connection_id = ?)", connection.getId());
            jdbcTemplate.update("DELETE FROM t_integration_job WHERE connection_id = ?", connection.getId());
            jdbcTemplate.update("DELETE FROM m_external_mapping WHERE connection_id = ?", connection.getId());
            // 架空の token を持つ接続を残すと、「未接続」を前提にする後のテストが本物の freee へ通信しようとする（#1624）
            jdbcTemplate.update("DELETE FROM m_integration_connection WHERE id = ?", connection.getId());
        }
    }

    @BeforeEach
    void setUp() {
        TenantTestSecurity.bindAs(1L, "sales-invoice-test", "default", "営業");
        TenantTestSecurity.ensureLegalEntity(jdbcTemplate, 1L, 1L);
        mockServer = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();

        connection = connectionService.getOrCreateConnection("default", null, "freee", "accounting");
        IntegrationTokensDto tokens = IntegrationTokensDto.builder()
                .accessToken("test-token-sales-001")
                .refreshToken("test-refresh-sales-001")
                .tokenType("Bearer")
                .expiresIn(3600L)
                .build();
        connectionService.saveTokens(connection.getId(), tokens, 99001L, "売上テスト事業所", 1L);

        // 顧客 & 請求書作成
        customer = new Customer();
        customer.setCompanyName("売上連携テスト顧客");
        customerService.save(customer);

        invoice = new Invoice();
        invoice.setInvoiceNo("INV-SALES-" + UUID.randomUUID().toString().substring(0, 8));
        invoice.setCustomerId(customer.getId());
        invoice.setBillingMonth("2026-08");
        invoice.setIssuedDate(LocalDate.of(2026, 8, 1));
        invoice.setDueDate(LocalDate.of(2026, 8, 31));
        invoice.setSubtotal(new BigDecimal("1000000"));
        invoice.setTax(new BigDecimal("100000"));
        invoice.setTotal(new BigDecimal("1100000"));
        invoice.setTaxRate(new BigDecimal("0.100"));
        invoice.setStatus("送付済");
        invoiceService.save(invoice);

        // マッピング登録・検証
        ExternalMapping partnerMap = new ExternalMapping();
        partnerMap.setConnectionId(connection.getId());
        partnerMap.setObjectType("CUSTOMER_PARTNER");
        partnerMap.setInternalCode("CUST-" + customer.getId());
        partnerMap.setExternalId("1001");
        partnerMap.setExternalCode("テスト取引先");
        mappingService.saveOrUpdateMapping(partnerMap);
        ExternalMapping savedPartner = mappingService.getMapping(connection.getId(), "CUSTOMER_PARTNER", "CUST-" + customer.getId());
        mappingService.verifyMapping(savedPartner.getId(), "{\"verified\":true}");

        ExternalMapping salesMap = new ExternalMapping();
        salesMap.setConnectionId(connection.getId());
        salesMap.setObjectType("ACCOUNT_SALES");
        salesMap.setInternalCode("SALES_DEFAULT");
        salesMap.setExternalId("2001");
        salesMap.setExternalCode("売上高");
        mappingService.saveOrUpdateMapping(salesMap);
        ExternalMapping savedSales = mappingService.getMapping(connection.getId(), "ACCOUNT_SALES", "SALES_DEFAULT");
        mappingService.verifyMapping(savedSales.getId(), "{\"verified\":true}");

        ExternalMapping taxMap = new ExternalMapping();
        taxMap.setConnectionId(connection.getId());
        taxMap.setObjectType("TAX_SALES_10");
        taxMap.setInternalCode("TAX_10");
        taxMap.setExternalId("21");
        taxMap.setExternalCode("課税売上10%");
        mappingService.saveOrUpdateMapping(taxMap);
        ExternalMapping savedTax = mappingService.getMapping(connection.getId(), "TAX_SALES_10", "TAX_10");
        mappingService.verifyMapping(savedTax.getId(), "{\"verified\":true}");
    }

    @Test
    @DisplayName("冪等性: 同一請求書に対して10回同時にtriggerSalesSyncを実行してもジョブは1件しか生成されない")
    void triggerSalesSync_concurrent10Times_singleJobCreated() throws Exception {
        int threads = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch latch = new CountDownLatch(1);
        List<Future<IntegrationJob>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(executor.submit(() -> {
                latch.await();
                try {
                    com.ses.test.TenantTestSecurity.bindAs(
                            1L, "admin", "default", "管理者");
                    return salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
                } finally {
                    com.ses.test.TenantTestSecurity.clear();
                }
            }));
        }

        latch.countDown();
        executor.shutdown();
        executor.awaitTermination(5, TimeUnit.SECONDS);

        Long firstJobId = null;
        for (Future<IntegrationJob> f : futures) {
            IntegrationJob job = f.get();
            assertThat(job).isNotNull();
            if (firstJobId == null) {
                firstJobId = job.getId();
            } else {
                assertThat(job.getId()).isEqualTo(firstJobId);
            }
        }
    }

    @Test
    @DisplayName("売上連携成功: Worker実行でfreee APIへ送信されSUCCEEDEDとexternalIdが記録される")
    void processSalesInvoiceJob_success() {
        IntegrationJob job = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        assertThat(job.getStatus()).isEqualTo("PENDING");

        String responseJson = "{\"deal\": {\"id\": 77777, \"company_id\": 99001, \"amount\": 1100000, \"status\": \"unsettled\"}}";
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Freee-Request-ID", "req-sales-success-001");

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                // 照合済みマッピングの外部IDがそのままfreeeへ届く（取引先はIDで、内部コードは送らない）
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.partner_id").value(1001))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.partner_code").doesNotExist())
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.details[0].account_item_id").value(2001))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath("$.details[0].tax_code").value(21))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON).headers(headers));

        // Worker 同期実行
        salesIntegrationService.processSalesInvoiceJob(job.getId());

        mockServer.verify();
        IntegrationJob updated = jobService.getById(job.getId());
        assertThat(updated.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(updated.getExternalId()).isEqualTo("77777");
        assertThat(updated.getProviderRequestId()).isEqualTo("req-sales-success-001");
    }

    @Test
    @DisplayName("NF09: 全社共通接続でも送信ジョブは請求書の法人を持ち、Workerのdispatch経由でfreeeへ送信される")
    void triggerSalesSync_jobCarriesInvoiceLegalEntity_andWorkerDispatches() {
        Long invoiceLegalEntity = invoiceService.getById(invoice.getId()).getLegalEntityId();
        assertThat(connection.getLegalEntityId()).isNull(); // 全社共通接続
        assertThat(invoiceLegalEntity).isNotNull();

        IntegrationJob job = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        assertThat(job.getLegalEntityId()).isEqualTo(invoiceLegalEntity);

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 77778, \"company_id\": 99001, \"amount\": 1100000}}",
                        MediaType.APPLICATION_JSON));

        // 以前はここで job.legal_entity_id が NULL のため SCOPE_MISSING で失敗し、freeeへ一度も送られなかった
        accountingIntegrationWorker.dispatchJob(jobService.getById(job.getId()));

        mockServer.verify();
        IntegrationJob updated = jobService.getById(job.getId());
        assertThat(updated.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(updated.getExternalId()).isEqualTo("77778");
    }

    @Test
    @DisplayName("freeeの管理番号は20文字以内: 請求書番号が長すぎる場合は送信ジョブを作らない")
    void triggerSalesSync_invoiceNoOver20Chars_rejectedBeforeJob() {
        String original = invoiceService.getById(invoice.getId()).getInvoiceNo();
        jdbcTemplate.update("UPDATE t_invoice SET invoice_no = ? WHERE id = ?", "INV-2026-11-000000001", invoice.getId()); // 21文字
        try {
            assertThatThrownBy(() -> salesIntegrationService.triggerSalesSync(invoice.getId(), 1L))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("error.accounting.refNumberTooLong");
            assertThat(jobService.getLatestJob("INVOICE", invoice.getId(), "SALES_INVOICE_SYNC")).isNull();
        } finally {
            jdbcTemplate.update("UPDATE t_invoice SET invoice_no = ? WHERE id = ?", original, invoice.getId());
        }
    }

    @Test
    @DisplayName("NF09: 請求書の法人が未設定なら送信ジョブを作らず、理由を返す")
    void triggerSalesSync_invoiceWithoutLegalEntity_rejectedBeforeJob() {
        Long original = invoiceService.getById(invoice.getId()).getLegalEntityId();
        jdbcTemplate.update("UPDATE t_invoice SET legal_entity_id = NULL WHERE id = ?", invoice.getId());
        try {
            assertThatThrownBy(() -> salesIntegrationService.triggerSalesSync(invoice.getId(), 1L))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage("error.accounting.legalEntityMissing");
            assertThat(jobService.getLatestJob("INVOICE", invoice.getId(), "SALES_INVOICE_SYNC")).isNull();
        } finally {
            // 後片付け（removeById）は法人一致を要求するため元へ戻す
            jdbcTemplate.update("UPDATE t_invoice SET legal_entity_id = ? WHERE id = ?", original, invoice.getId());
        }
    }

    @Test
    @DisplayName("金額不一致ガード: 送信金額とfreee応答金額が乖離している場合はSUCCEEDEDとみなさずFAILED")
    void processSalesInvoiceJob_amountMismatch_failed() {
        IntegrationJob job = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);

        // freee側の応答金額が 1,000,000 円 (送信は1,100,000円)
        String responseJson = "{\"deal\": {\"id\": 77778, \"company_id\": 99001, \"amount\": 1000000, \"status\": \"unsettled\"}}";

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON));

        salesIntegrationService.processSalesInvoiceJob(job.getId());

        IntegrationJob updated = jobService.getById(job.getId());
        assertThat(updated.getStatus()).isEqualTo("FAILED");
        assertThat(updated.getErrorCode()).isEqualTo("AMOUNT_MISMATCH");
        // #1713: 金額不一致でもfreeeに作成された取引IDがジョブに残る
        assertThat(updated.getExternalId()).isEqualTo("77778");

        // #1713: 再試行しても既存取引を見つけて作成しない（取引は1件のまま、POSTは呼ばない）
        mockServer.reset();
        jobService.resetForManualRetry(job.getId());
        mockServer.expect(requestTo(DEALS_LIST_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 77778, \"company_id\": 99001, \"amount\": 1000000, "
                        + "\"ref_number\": \"" + invoice.getInvoiceNo() + "\"}]}", MediaType.APPLICATION_JSON));
        salesIntegrationService.processSalesInvoiceJob(job.getId());
        mockServer.verify();
        IntegrationJob retried = jobService.getById(job.getId());
        assertThat(retried.getStatus()).isEqualTo("FAILED");
        assertThat(retried.getErrorCode()).isEqualTo("EXISTING_DEAL_FOUND");
        assertThat(retried.getExternalId()).isEqualTo("77778");
    }

    @Test
    @DisplayName("請求取消連携: 連携済み取引に対して取消ジョブをキューイング・実行しfreee取引を取り消す")
    void triggerAndProcessSalesCancel_success() {
        // 先に売上連携成功を記録
        IntegrationJob syncJob = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        jobService.claimJob(syncJob.getId());
        jobService.markSucceeded(syncJob.getId(), "77799", "req-sync-99", "売上登録完了");

        // 取消トリガー
        IntegrationJob cancelJob = salesIntegrationService.triggerSalesCancel(invoice.getId(), "顧客都合によるキャンセル", 1L);
        assertThat(cancelJob).isNotNull();
        assertThat(cancelJob.getJobType()).isEqualTo("SALES_INVOICE_CANCEL");

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/77799?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 77799}}", MediaType.APPLICATION_JSON));

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/77799?company_id=99001"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        salesIntegrationService.processSalesCancelJob(cancelJob.getId());

        mockServer.verify();
        IntegrationJob updatedCancel = jobService.getById(cancelJob.getId());
        assertThat(updatedCancel.getStatus()).isEqualTo("SUCCEEDED");
    }

    @Test
    @DisplayName("取消後の再送信: 送信済みの再送信は理由付きで拒否し、freee取引を取消した後は新しい世代で再送信できる")
    void resendAfterCancel_createsNewGenerationJob() {
        IntegrationJob first = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        jobService.claimJob(first.getId());
        jobService.markSucceeded(first.getId(), "77801", "req-sync-01", "売上登録完了");

        // 送信済みのまま再送信 → 以前は既存ジョブが黙って返り「登録しました」と表示されていた
        assertThatThrownBy(() -> salesIntegrationService.triggerSalesSync(invoice.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.alreadySynced");

        IntegrationJob cancel = salesIntegrationService.triggerSalesCancel(invoice.getId(), "REASON_AMOUNT_CORRECTION", 1L);
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/77801?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 77801}}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/77801?company_id=99001"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        salesIntegrationService.processSalesCancelJob(cancel.getId());
        mockServer.verify();
        assertThat(jobService.getById(cancel.getId()).getStatus()).isEqualTo("SUCCEEDED");

        // 取消済みの取引をもう一度取消そうとしても、理由付きで拒否する
        assertThatThrownBy(() -> salesIntegrationService.triggerSalesCancel(invoice.getId(), "REASON_OTHER", 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.alreadyCancelled");

        // 取消後は訂正した請求書を新しい世代のジョブとして再送信できる（以前は旧ジョブが返り送信されなかった）
        IntegrationJob second = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        assertThat(second.getId()).isNotEqualTo(first.getId());
        assertThat(second.getStatus()).isEqualTo("PENDING");
        assertThat(second.getIdempotencyKey()).isEqualTo(first.getIdempotencyKey() + ":g1");
    }

    @Test
    @DisplayName("月次締めガード: 締め済み月の請求書に対する連携トリガーは拒否される")
    void triggerSalesSync_closedMonth_rejected() {
        Invoice closedInvoice = new Invoice();
        closedInvoice.setInvoiceNo("INV-CLOSED-" + UUID.randomUUID().toString().substring(0, 8));
        closedInvoice.setCustomerId(customer.getId());
        closedInvoice.setBillingMonth("2025-01"); // 過去の締め済み月
        closedInvoice.setIssuedDate(LocalDate.of(2025, 1, 15));
        closedInvoice.setSubtotal(new BigDecimal("500000"));
        closedInvoice.setTax(new BigDecimal("50000"));
        closedInvoice.setTotal(new BigDecimal("550000"));
        closedInvoice.setTaxRate(new BigDecimal("0.100"));
        invoiceService.save(closedInvoice);

        // 2025-01 を default tenant の締め済みに設定
        monthlyClosingMapper.ensureRow("default", "2025-01");
        var row = monthlyClosingMapper.selectByTenantAndMonth("default", "2025-01");
        if (row.getConfirmedAt() == null) {
            monthlyClosingMapper.confirmCas("default", "2025-01", 1L,
                    java.time.LocalDateTime.of(2025, 2, 1, 0, 0), row.getVersion());
        }

        assertThatThrownBy(() -> salesIntegrationService.triggerSalesSync(closedInvoice.getId(), 1L))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("適格性ガード: 未送付・下書きステータスの請求書は会計連携が拒否される")
    void triggerSalesSync_draftStatus_rejected() {
        Invoice draftInvoice = new Invoice();
        draftInvoice.setInvoiceNo("INV-DRAFT-" + UUID.randomUUID().toString().substring(0, 8));
        draftInvoice.setCustomerId(customer.getId());
        draftInvoice.setBillingMonth("2026-08");
        draftInvoice.setIssuedDate(LocalDate.of(2026, 8, 1));
        draftInvoice.setSubtotal(new BigDecimal("272727"));
        draftInvoice.setTax(new BigDecimal("27273"));
        draftInvoice.setTotal(new BigDecimal("300000"));
        draftInvoice.setStatus("未送付"); // 送付前
        invoiceService.save(draftInvoice);

        assertThatThrownBy(() -> salesIntegrationService.triggerSalesSync(draftInvoice.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.invoiceNotSendable");
    }

    @Test
    @DisplayName("Snapshot 整合性: Enqueue後に請求書が変更されてもWorkerは保存済みSnapshot (100万円) を送信すること (R1-P1-07)")
    void processSalesInvoiceJob_mutatedPayload_usesSnapshot() {
        Invoice inv = new Invoice();
        inv.setInvoiceNo("INV-MUTATE-" + UUID.randomUUID().toString().substring(0, 8));
        inv.setCustomerId(customer.getId());
        inv.setBillingMonth("2026-08");
        inv.setIssuedDate(LocalDate.of(2026, 8, 1));
        inv.setSubtotal(new BigDecimal("909091"));
        inv.setTax(new BigDecimal("90909"));
        inv.setTotal(new BigDecimal("1000000"));
        inv.setStatus("送付済");
        invoiceService.save(inv);

        // ジョブ登録 (この時点の100万円Snapshotが記録される)
        IntegrationJob job = salesIntegrationService.triggerSalesSync(inv.getId(), 1L);

        // ジョブ登録後に請求書金額を120万円に変更
        inv.setTotal(new BigDecimal("1200000"));
        invoiceService.updateById(inv);

        // freeeモック: Snapshot の 100万円 で送信されること
        String responseJson = "{\"deal\": {\"id\": 778899, \"company_id\": 99001, \"amount\": 1000000, \"status\": \"unsettled\"}}";
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Freee-Request-ID", "req-snap-001");
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON).headers(headers));

        // Worker による処理実行
        salesIntegrationService.processSalesInvoiceJob(job.getId());

        mockServer.verify();
        IntegrationJob succeededJob = jobService.getById(job.getId());
        assertThat(succeededJob.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(succeededJob.getExternalId()).isEqualTo("778899");
    }

    @Test
    @DisplayName("In-Flight 取消時原子補償: RUNNING 中キャンセル時の CANCELLED_EXTERNALLY_CREATED 検知と補償 SALES_INVOICE_CANCEL エンキュー (R1-P1-02)")
    void cancelJob_inFlightAtomicCompensation() {
        // 1. 売上同期ジョブを登録し RUNNING へ
        IntegrationJob job = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        job = jobService.claimJob(job.getId());

        // 2. HTTP 呼出中 (Worker 送信中) にユーザーがジョブをキャンセル
        jobService.cancelJob(job.getId(), "ユーザーによるキャンセル");
        assertThat(jobService.getById(job.getId()).getStatus()).isEqualTo("CANCELLED");

        // 3. 外部で取引が作成された結果が Worker に返却されたシミュレーション
        com.ses.dto.accounting.canonical.CanonicalDealResult externalResult =
                com.ses.dto.accounting.canonical.CanonicalDealResult.builder()
                        .success(true)
                        .externalId("667788")
                        .providerRequestId("req-inflight-001")
                        .build();

        // 4. Worker の結果処理を実行 -> CANCELLED_EXTERNALLY_CREATED を検知し、同一Txで補償ジョブが生成されること
        salesIntegrationService.handleSalesInvoiceResult(job.getId(), job, connection, externalResult);

        // 5. 補償ジョブ (SALES_INVOICE_CANCEL) の存在確認
        IntegrationJob compensationJob = jobService.getLatestJob("INVOICE", invoice.getId(), "SALES_INVOICE_CANCEL");
        assertThat(compensationJob).isNotNull();
        assertThat(compensationJob.getStatus()).isEqualTo("PENDING");
        assertThat(compensationJob.getPayloadSnapshot()).contains("667788");

        // イベントログの確認
        List<IntegrationJobEvent> events = jobService.listEvents(job.getId());
        assertThat(events).anyMatch(e -> "CANCELLED_EXTERNALLY_CREATED".equals(e.getEventType()));
    }

    @Test
    @DisplayName("Snapshot 厳格実行: 取消 Worker が変更可能テーブルを再読込せず snapshot から dealId と理由を取り出して送信すること (R1-P1-07)")
    void cancelJob_executesStrictlyFromSnapshot() throws Exception {
        // 1. SALES_INVOICE_CANCEL ジョブを snapshot 付きで登録 (SHA-256 ハッシュを計算)
        String payloadJson = "{\"invoiceId\":" + invoice.getId() + ",\"externalDealId\":\"998877\",\"reason\":\"snapshotに保存された理由\"}";
        String hash = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(payloadJson.getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        IntegrationJob cancelJob = jobService.createJob(
                connection.getId(), "SALES_INVOICE_CANCEL", "INVOICE", invoice.getId(),
                "CANCEL-INV-SNAPSHOT-001", hash, payloadJson,
                connection.getTenantId(), connection.getLegalEntityId(), 1L);

        // 2. freee への 取消 DELETE をモック (snapshot の dealId 998877 に対して)
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/998877?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 998877}}", MediaType.APPLICATION_JSON));

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/998877?company_id=99001"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        // 3. Worker 実行
        salesIntegrationService.processSalesCancelJob(cancelJob.getId());

        mockServer.verify();
        IntegrationJob updated = jobService.getById(cancelJob.getId());
        assertThat(updated.getStatus()).isEqualTo("SUCCEEDED");
    }

    @Test
    @DisplayName("In-Flight 取消時補償トランザクション原子性: 補償INSERT失敗時にCANCELLED_EXTERNALLY_CREATEDイベントもロールバックされること (R1-P1-02)")
    void inFlightCancel_compensationJobFailure_rollsBackTransaction() {
        // 1. ジョブを RUNNING -> CANCELLED に
        IntegrationJob job = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        job = jobService.claimJob(job.getId());
        jobService.cancelJob(job.getId(), "ユーザーによるキャンセル");

        int initialEventCount = jobService.listEvents(job.getId()).size();

        // 2. 意図的に同等の補償ジョブを先に作成しておき、createJob が DUPLICATE_ACTIVE_JOB 例外をスローするように仕込む
        String dealId = "667799";
        String compIdempotencyKey = "COMPENSATE_CANCEL:" + invoice.getId() + ":" + dealId;
        jobService.createJob(connection.getId(), "SALES_INVOICE_CANCEL", "INVOICE", invoice.getId(), compIdempotencyKey, "hash_dummy");

        com.ses.dto.accounting.canonical.CanonicalDealResult externalResult =
                com.ses.dto.accounting.canonical.CanonicalDealResult.builder()
                        .success(true)
                        .externalId(dealId)
                        .providerRequestId("req-inflight-002")
                        .build();

        // 3. TransactionCoordinator のトランザクション実行 (補償作成で重複例外発生)
        final IntegrationJob targetJob = job;
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> {
            salesIntegrationService.handleSalesInvoiceResult(targetJob.getId(), targetJob, connection, externalResult);
        });

        // 4. トランザクションがロールバックされ、CANCELLED_EXTERNALLY_CREATED イベントが残っていないことを検証
        List<IntegrationJobEvent> events = jobService.listEvents(job.getId());
        assertThat(events.size()).isEqualTo(initialEventCount);
        assertThat(events).noneMatch(e -> "CANCELLED_EXTERNALLY_CREATED".equals(e.getEventType()));
    }

    @Test
    @DisplayName("Snapshot必須・ハッシュ検証: 売上/取消WorkerはNULL snapshot・改変snapshotを外部送信せずfail-closed (R1-P1-07)")
    void workers_snapshotRequiredAndHashVerified() throws Exception {
        // 1. 売上 sync Worker: NULL snapshot -> 送信せず FAILED (LEGACY_SNAPSHOT_MISSING)
        IntegrationJob legacySync = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE",
                invoice.getId(), "SALES-LEGACY-SNAP", "hash-legacy");
        // Worker が内部で claim するため、テスト側で先行 claim しない
        salesIntegrationService.processSalesInvoiceJob(legacySync.getId());
        IntegrationJob legacySyncAfter = jobService.getById(legacySync.getId());
        assertThat(legacySyncAfter.getStatus()).isEqualTo("FAILED");
        assertThat(legacySyncAfter.getErrorCode()).isEqualTo("LEGACY_SNAPSHOT_MISSING");

        // 2. 売上 sync Worker: 改変 snapshot (SHA-256 不一致) -> 送信せず FAILED (PAYLOAD_HASH_MISMATCH)
        IntegrationJob tamperedSync = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE",
                invoice.getId(), "SALES-TAMPER-SNAP", "hash-tampered",
                "{\"invoiceId\":999,\"total\":1}", connection.getTenantId(), connection.getLegalEntityId(), null);
        // Worker が内部で claim するため、テスト側で先行 claim しない
        salesIntegrationService.processSalesInvoiceJob(tamperedSync.getId());
        IntegrationJob tamperedSyncAfter = jobService.getById(tamperedSync.getId());
        assertThat(tamperedSyncAfter.getStatus()).isEqualTo("FAILED");
        assertThat(tamperedSyncAfter.getErrorCode()).isEqualTo("PAYLOAD_HASH_MISMATCH");

        // 3. 取消 Worker: NULL snapshot -> 送信せず FAILED
        IntegrationJob legacyCancel = jobService.createJob(connection.getId(), "SALES_INVOICE_CANCEL", "INVOICE",
                invoice.getId(), "CANCEL-LEGACY-SNAP", "hash-cancel-legacy");
        // Worker が内部で claim するため、テスト側で先行 claim しない
        salesIntegrationService.processSalesCancelJob(legacyCancel.getId());
        IntegrationJob legacyCancelAfter = jobService.getById(legacyCancel.getId());
        assertThat(legacyCancelAfter.getStatus()).isEqualTo("FAILED");
        assertThat(legacyCancelAfter.getErrorCode()).isEqualTo("LEGACY_SNAPSHOT_MISSING");

        // 4. 取消 Worker: 改変 snapshot -> 送信せず FAILED
        IntegrationJob tamperedCancel = jobService.createJob(connection.getId(), "SALES_INVOICE_CANCEL", "INVOICE",
                invoice.getId(), "CANCEL-TAMPER-SNAP", "hash-cancel-tampered",
                "{\"invoiceId\":999,\"externalDealId\":\"998877\"}", connection.getTenantId(), connection.getLegalEntityId(), null);
        // Worker が内部で claim するため、テスト側で先行 claim しない
        salesIntegrationService.processSalesCancelJob(tamperedCancel.getId());
        IntegrationJob tamperedCancelAfter = jobService.getById(tamperedCancel.getId());
        assertThat(tamperedCancelAfter.getStatus()).isEqualTo("FAILED");
        assertThat(tamperedCancelAfter.getErrorCode()).isEqualTo("PAYLOAD_HASH_MISMATCH");

        // 5. 外部 API は一切呼ばれていないこと
        mockServer.verify();
    }

    /** 既存取引の確認: 売上（income）・取引先（CUSTOMER_PARTNERの1001）・発生日の前後1年で絞る。 */
    private static final String DEALS_LIST_URL = "https://api.freee.co.jp/api/1/deals?company_id=99001&type=income&partner_id=1001"
            + "&start_issue_date=" + LocalDate.of(2026, 8, 1).minusDays(366)
            + "&end_issue_date=" + LocalDate.of(2026, 8, 1).plusDays(366)
            + "&limit=100&offset=0";

    private long countSalesSyncJobs() {
        return jobService.count(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<IntegrationJob>()
                .eq(IntegrationJob::getTargetType, "INVOICE")
                .eq(IntegrationJob::getTargetId, invoice.getId())
                .eq(IntegrationJob::getJobType, "SALES_INVOICE_SYNC"));
    }

    @Test
    @DisplayName("世代キー: 通信中取消の補償取消の前は再送信を拒否し、補償取消の後に作った取引は送信済みとして3件目を作らない")
    void resendAfterInFlightCancel_doesNotCountTheCompensatedDealTwice() {
        // 1. 送信中（RUNNING）に取消 → freeeでは取引D1が作成されていた → 補償取消ジョブCが登録される
        IntegrationJob first = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        first = jobService.claimJob(first.getId());
        jobService.cancelJob(first.getId(), "送信中の取消");
        salesIntegrationService.handleSalesInvoiceResult(first.getId(), first, connection,
                com.ses.dto.accounting.canonical.CanonicalDealResult.builder()
                        .success(true).externalId("667701").providerRequestId("req-inflight-g").build());
        IntegrationJob compensation = jobService.getLatestJob("INVOICE", invoice.getId(), "SALES_INVOICE_CANCEL");
        assertThat(compensation.getStatus()).isEqualTo("PENDING");

        // 2. 補償取消の完了前に再送信すると、D1が残ったままD2を作り得るため拒否する
        assertThatThrownBy(() -> salesIntegrationService.triggerSalesSync(invoice.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.cancelJobInProgress");

        // 3. 補償取消がD1を削除
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/667701?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 667701}}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/667701?company_id=99001"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        salesIntegrationService.processSalesCancelJob(compensation.getId());
        assertThat(jobService.getById(compensation.getId()).getStatus()).isEqualTo("SUCCEEDED");
        mockServer.verify();
        mockServer.reset();

        // 4. 再送信は世代1。前の世代は送信後に取消されたため、作成前に既存取引が無いことを確認する
        IntegrationJob second = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        assertThat(second.getIdempotencyKey()).isEqualTo(first.getIdempotencyKey() + ":g1");
        assertThat(second.getPayloadSnapshot()).contains("\"verifyNoExistingDeal\":true");
        mockServer.expect(requestTo(DEALS_LIST_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 667702, \"company_id\": 99001, \"amount\": 1100000, \"status\": \"unsettled\"}}",
                        MediaType.APPLICATION_JSON));
        salesIntegrationService.processSalesInvoiceJob(second.getId());
        mockServer.verify();
        IntegrationJob sent = jobService.getById(second.getId());
        assertThat(sent.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(sent.getExternalId()).isEqualTo("667702");

        // 5. 以前は「取消済み送信ジョブ1 + 成功した取消ジョブ1 = 世代2」と数え、:g2 でD3を作れた（D2とD3が重複）
        assertThatThrownBy(() -> salesIntegrationService.triggerSalesSync(invoice.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.alreadySynced");
        assertThat(countSalesSyncJobs()).isEqualTo(2);
    }

    @Test
    @DisplayName("世代キー: 結果不明の送信（タイムアウト後の再試行待ち）を取消した後の再送信は、freeeに同じ管理番号の取引があれば作成しない")
    void resendAfterCancellingUncertainSend_refusesWhenTheDealExists() {
        IntegrationJob first = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        jobService.claimJob(first.getId());
        jobService.markRetryable(first.getId(), "TIMEOUT", "一時的タイムアウト", 60);
        jobService.cancelJob(first.getId(), "結果不明のまま取消");

        IntegrationJob second = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        assertThat(second.getIdempotencyKey()).isEqualTo(first.getIdempotencyKey() + ":g1");
        assertThat(second.getPayloadSnapshot()).contains("\"verifyNoExistingDeal\":true");

        // タイムアウトした送信でfreeeに取引が作成されていた → 作成しない（POSTは呼ばない）
        mockServer.expect(requestTo(DEALS_LIST_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 667801, \"company_id\": 99001, \"amount\": 1100000, "
                        + "\"ref_number\": \"" + invoice.getInvoiceNo() + "\"}]}", MediaType.APPLICATION_JSON));
        salesIntegrationService.processSalesInvoiceJob(second.getId());
        mockServer.verify();
        IntegrationJob refused = jobService.getById(second.getId());
        assertThat(refused.getStatus()).isEqualTo("FAILED");
        assertThat(refused.getErrorCode()).isEqualTo("EXISTING_DEAL_FOUND");
        // #1713: 既存取引が1件なら、そのIDが失敗ジョブに残り画面から辿れる
        assertThat(refused.getExternalId()).isEqualTo("667801");

        // freeeで不要な取引を削除してから再試行すれば作成できる
        mockServer.reset();
        jobService.resetForManualRetry(second.getId());
        mockServer.expect(requestTo(DEALS_LIST_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 667802, \"company_id\": 99001, \"amount\": 1100000, \"status\": \"unsettled\"}}",
                        MediaType.APPLICATION_JSON));
        salesIntegrationService.processSalesInvoiceJob(second.getId());
        mockServer.verify();
        assertThat(jobService.getById(second.getId()).getStatus()).isEqualTo("SUCCEEDED");
        assertThat(jobService.getById(second.getId()).getExternalId()).isEqualTo("667802");
    }

    @Test
    @DisplayName("世代キー: 送信前（試行0回）に取消した後の再送信は既存取引の確認を求めない")
    void resendAfterCancellingUnsentJob_needsNoExistingDealCheck() {
        IntegrationJob first = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        jobService.cancelJob(first.getId(), "送信前の取消");

        IntegrationJob second = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        assertThat(second.getIdempotencyKey()).isEqualTo(first.getIdempotencyKey() + ":g1");
        assertThat(second.getPayloadSnapshot()).doesNotContain("verifyNoExistingDeal");
    }

    @Test
    @DisplayName("同じジョブの再試行: タイムアウト後の再試行は前回の試行で作成済みの取引を採用し、再POSTしない")
    void retryAfterTimeout_adoptsTheDealCreatedByTheFirstAttempt() {
        IntegrationJob job = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        jobService.claimJob(job.getId()); // 1回目の試行: freeeでは取引が作成されたが、応答がタイムアウトした
        jobService.markRetryable(job.getId(), "TIMEOUT", "一時的タイムアウト", 0);
        jdbcTemplate.update("UPDATE t_integration_job SET next_retry_at = NULL WHERE id = ?", job.getId());

        mockServer.expect(requestTo(DEALS_LIST_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 667901, \"company_id\": 99001, \"amount\": 1100000, "
                        + "\"ref_number\": \"" + invoice.getInvoiceNo() + "\"}]}", MediaType.APPLICATION_JSON));
        salesIntegrationService.processSalesInvoiceJob(job.getId()); // 2回目の試行（以前は確認せずに再POSTしていた）

        mockServer.verify();
        IntegrationJob retried = jobService.getById(job.getId());
        assertThat(retried.getAttemptCount()).isEqualTo(2);
        assertThat(retried.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(retried.getExternalId()).isEqualTo("667901");
        // 新しく作成した取引と区別できるよう、採用したことをイベントに残す
        assertThat(jobService.listEvents(job.getId()))
                .anyMatch(e -> "ADOPTED_EXISTING_DEAL".equals(e.getToStatus()));
    }

    @Test
    @DisplayName("同じジョブの再試行: 前回の試行で取引が作成されていなければ作成する")
    void retryAfterServerError_postsWhenNoDealWasCreated() {
        IntegrationJob job = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        jobService.claimJob(job.getId()); // 1回目の試行: 5xxで作成されなかった
        jobService.markRetryable(job.getId(), "HTTP_503", "一時的な障害", 0);
        jdbcTemplate.update("UPDATE t_integration_job SET next_retry_at = NULL WHERE id = ?", job.getId());

        mockServer.expect(requestTo(DEALS_LIST_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 667902, \"company_id\": 99001, \"amount\": 1100000, \"status\": \"unsettled\"}}",
                        MediaType.APPLICATION_JSON));
        salesIntegrationService.processSalesInvoiceJob(job.getId());

        mockServer.verify();
        assertThat(jobService.getById(job.getId()).getStatus()).isEqualTo("SUCCEEDED");
        assertThat(jobService.getById(job.getId()).getExternalId()).isEqualTo("667902");
    }

    @Test
    @DisplayName("取消後の再送信: 取引先マッピングを訂正して再送信しても、取消前の取引先で作成された取引を見つけて作成しない")
    void resendAfterPartnerMappingChange_findsTheDealUnderThePreviousPartner() {
        IntegrationJob first = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        jobService.claimJob(first.getId());
        jobService.markRetryable(first.getId(), "TIMEOUT", "一時的タイムアウト", 60);
        jobService.cancelJob(first.getId(), "取引先を訂正するため取消");

        // 取引先マッピングを訂正（1001 → 1002）
        ExternalMapping partner = mappingService.getMapping(connection.getId(), "CUSTOMER_PARTNER", "CUST-" + customer.getId());
        partner.setExternalId("1002");
        mappingService.saveOrUpdateMapping(partner);
        ExternalMapping corrected = mappingService.getMapping(connection.getId(), "CUSTOMER_PARTNER", "CUST-" + customer.getId());
        mappingService.verifyMapping(corrected.getId(), "{\"verified\":true}");

        IntegrationJob second = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        assertThat(second.getPayloadSnapshot()).contains("\"partnerExternalId\":\"1002\"")
                .contains("\"priorDealScopes\":[{\"partnerExternalId\":\"1001\"");

        // 今回の取引先（1002）の範囲には無いが、取消前の取引先（1001）の範囲に作成済みの取引がある
        mockServer.expect(requestTo(DEALS_LIST_URL.replace("partner_id=1001", "partner_id=1002")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo(DEALS_LIST_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 668001, \"company_id\": 99001, \"amount\": 1100000, "
                        + "\"ref_number\": \"" + invoice.getInvoiceNo() + "\"}]}", MediaType.APPLICATION_JSON));
        salesIntegrationService.processSalesInvoiceJob(second.getId());

        mockServer.verify(); // POSTは期待していない
        IntegrationJob refused = jobService.getById(second.getId());
        assertThat(refused.getStatus()).isEqualTo("FAILED");
        assertThat(refused.getErrorCode()).isEqualTo("EXISTING_DEAL_FOUND");
    }

    @Test
    @DisplayName("freeeの入力エラー（期首日より前）で失敗した送信は理由を表示し、ジョブを取消すと内容を直して再送信できる（実freeeで見つかった詰まり）")
    void failedByFreeeValidation_canBeCancelledAndSentAgain() {
        IntegrationJob first = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest()
                        .body("{\"status_code\":400,\"errors\":[{\"type\":\"validation\",\"messages\":[\"現在選択している会計年度の期首日以前の取引を登録することができません。\"]}]}")
                        .contentType(MediaType.APPLICATION_JSON));
        salesIntegrationService.processSalesInvoiceJob(first.getId());
        mockServer.verify();
        IntegrationJob failed = jobService.getById(first.getId());
        assertThat(failed.getStatus()).isEqualTo("FAILED");
        assertThat(failed.getErrorCode()).isEqualTo("VALIDATION_ERROR");
        // 以前は「freeeの入力チェックでエラー」だけで、何を直せばよいか分からなかった
        assertThat(failed.getErrorMessageSafe()).isEqualTo("error.accounting.freeeBeforeFiscalYear");

        // FAILEDのままでは再送信できない（再試行は固定スナップショットのため同じ失敗になる）
        assertThatThrownBy(() -> salesIntegrationService.triggerSalesSync(invoice.getId(), 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.previousJobFailed");

        // 失敗したジョブを取消すと新しい世代で再送信でき、作成前にfreeeの既存取引を確認する
        jobService.cancelJob(first.getId(), "発生日を直して再送信");
        IntegrationJob second = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        assertThat(second.getIdempotencyKey()).isEqualTo(first.getIdempotencyKey() + ":g1");
        assertThat(second.getPayloadSnapshot()).contains("\"verifyNoExistingDeal\":true");

        mockServer.reset();
        mockServer.expect(requestTo(DEALS_LIST_URL))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 668101, \"company_id\": 99001, \"amount\": 1100000, \"status\": \"unsettled\"}}",
                        MediaType.APPLICATION_JSON));
        salesIntegrationService.processSalesInvoiceJob(second.getId());
        mockServer.verify();
        assertThat(jobService.getById(second.getId()).getStatus()).isEqualTo("SUCCEEDED");
        assertThat(jobService.getById(second.getId()).getExternalId()).isEqualTo("668101");
    }

    /** 請求書を送信済みにする（freee取引IDを持つ送信成功ジョブ）。 */
    private IntegrationJob markInvoiceSentToFreee(String dealId) {
        IntegrationJob sync = salesIntegrationService.triggerSalesSync(invoice.getId(), 1L);
        jobService.claimJob(sync.getId());
        jobService.markSucceeded(sync.getId(), dealId, "req-sent", "売上登録完了");
        return jobService.getById(sync.getId());
    }

    @Test
    @DisplayName("入金消込のfreee反映: 送信済みの請求書なら、口座明細・取引・入金額の反映ジョブを登録し、Workerがfreeeで消込む")
    void depositReconcile_sentInvoice_isReflectedToFreee() {
        IntegrationJob sync = markInvoiceSentToFreee("668201");
        // Workerは送る直前に入金明細がこの請求書・入金行で消込済みかを確かめるため、消込済みの入金明細を用意する
        jdbcTemplate.update("DELETE FROM t_bank_deposit WHERE freee_deposit_id = '2542349301'");
        jdbcTemplate.update("INSERT INTO t_bank_deposit (freee_deposit_id, deposit_date, amount, payer_name, status, "
                + "matched_invoice_id, matched_payment_id) VALUES ('2542349301', ?, 1100000, 'ﾃｽﾄ', '消込済', ?, 9401)",
                LocalDate.of(2026, 9, 30), invoice.getId());
        Long depositId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_bank_deposit WHERE freee_deposit_id = '2542349301'", Long.class);

        IntegrationJob job = salesIntegrationService.enqueueDepositReconcile(depositId, "2542349301", invoice.getId(), 9401L,
                new BigDecimal("1100000"));
        assertThat(job).isNotNull();
        assertThat(job.getJobType()).isEqualTo("DEPOSIT_RECONCILE_SYNC");
        assertThat(job.getTargetType()).isEqualTo("BANK_DEPOSIT");
        assertThat(job.getLegalEntityId()).isEqualTo(sync.getLegalEntityId());
        // 冪等キーはSESの入金行ごと（入金を削除して消込し直すと別のジョブになる）
        assertThat(job.getIdempotencyKey()).isEqualTo("DEPOSIT_RECONCILE:" + depositId + ":9401:668201");
        assertThat(job.getPayloadSnapshot()).contains("\"walletTxnId\":\"2542349301\"").contains("\"externalDealId\":\"668201\"");
        // 同じ入金の再登録は同じジョブへ統合される（冪等）
        assertThat(salesIntegrationService.enqueueDepositReconcile(depositId, "2542349301", invoice.getId(), 9401L,
                new BigDecimal("1100000")).getId()).isEqualTo(job.getId());

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/wallet_txns/2542349301/reconcile"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.deals[0].deal_id").value(668201))
                .andExpect(jsonPath("$.deals[0].amount").value(1100000))
                .andRespond(withSuccess("{\"wallet_txn_id\": 2542349301, \"deal_ids\": [668201], \"new_deal_id\": null}",
                        MediaType.APPLICATION_JSON));
        accountingIntegrationWorker.dispatchJob(jobService.getById(job.getId()));
        mockServer.verify();
        IntegrationJob done = jobService.getById(job.getId());
        assertThat(done.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(done.getExternalId()).isEqualTo("668201");
    }

    @Test
    @DisplayName("入金消込のfreee反映: 請求書が未送信、または取引が取消済みなら反映ジョブを作らない")
    void depositReconcile_unsentOrCancelledInvoice_isNotReflected() {
        assertThat(salesIntegrationService.enqueueDepositReconcile(9302L, "2542349302", invoice.getId(), 9402L,
                new BigDecimal("1100000"))).isNull();

        markInvoiceSentToFreee("668202");
        IntegrationJob cancel = salesIntegrationService.triggerSalesCancel(invoice.getId(), "REASON_OTHER", 1L);
        jobService.claimJob(cancel.getId());
        // 取消の処理中も反映しない（取引の削除とfreee上で食い違うため）
        assertThat(salesIntegrationService.enqueueDepositReconcile(9305L, "2542349305", invoice.getId(), 9405L,
                new BigDecimal("1100000"))).isNull();
        jobService.markSucceeded(cancel.getId(), "668202", "req-cancel", "取消完了");
        assertThat(salesIntegrationService.enqueueDepositReconcile(9303L, "2542349303", invoice.getId(), 9403L,
                new BigDecimal("1100000"))).isNull();

        // 口座明細IDが無い（freee以外から登録した入金）・金額が0以下も反映しない
        assertThat(salesIntegrationService.enqueueDepositReconcile(9304L, null, invoice.getId(), 9404L,
                new BigDecimal("1100000"))).isNull();
    }

    @Test
    @DisplayName("取消ジョブが失敗したまま取消を依頼し直すと、送信ジョブ向けではなく取消ジョブの再試行を案内する")
    void triggerSalesCancel_failedCancelJob_asksToRetryTheCancelJob() {
        markInvoiceSentToFreee("668203");
        IntegrationJob cancel = salesIntegrationService.triggerSalesCancel(invoice.getId(), "REASON_OTHER", 1L);
        jobService.claimJob(cancel.getId());
        jobService.markFailed(cancel.getId(), "VALIDATION_ERROR", "error.accounting.freeeValidation");

        assertThatThrownBy(() -> salesIntegrationService.triggerSalesCancel(invoice.getId(), "REASON_OTHER", 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.cancelRetryRequired");
    }
}
