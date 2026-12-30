package com.ses.integration;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.accounting.AccountingReconciliationSummaryDto;
import com.ses.dto.accounting.AccountingReconciliationSummaryDto.ReconciliationItemDto;
import com.ses.dto.accounting.IntegrationTokensDto;
import com.ses.entity.*;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.accounting.AccountingReconciliationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 月次照合・月次締めガード結合テスト (T100 / B3 / design §5, §6.1, §6.3)。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
public class AccountingReconciliationTest {

    @Autowired
    private AccountingReconciliationService reconciliationService;

    @Autowired
    private IntegrationConnectionService connectionService;

    @Autowired
    private IntegrationJobService jobService;

    @Autowired
    private InvoiceMapper invoiceMapper;

    @Autowired
    private CustomerMapper customerMapper;

    @Autowired
    private com.ses.mapper.InvoicePaymentMapper invoicePaymentMapper;

    @Autowired
    private com.ses.mapper.BpPaymentMapper bpPaymentMapper;

    @Autowired
    private com.ses.mapper.ExpenseRequestMapper expenseRequestMapper;

    @Autowired
    private com.ses.mapper.WorkRecordMapper workRecordMapper;

    @Autowired
    private com.ses.mapper.EngineerMapper engineerMapper;

    @Autowired
    private EngineerAccountLinkMapper engineerAccountLinkMapper;

    @Autowired
    private RestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private MockRestServiceServer mockServer;
    private IntegrationConnection connection;
    private Customer customer;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        ensureCanonicalOwnerRows();
        jdbcTemplate.update("UPDATE m_customer SET tenant_id = 'default', deleted_flag = 0 WHERE id = 1");
        jdbcTemplate.update("UPDATE m_customer SET tenant_id = 'default', deleted_flag = 0 WHERE id = 3");
        jdbcTemplate.update("UPDATE t_contract SET customer_id = 1, project_id = 1, engineer_id = 1, tenant_id = 'default', deleted_flag = 0 WHERE id = 1");
        mockServer = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        expectNoUnsettledDeals();

        connection = connectionService.getOrCreateConnection("default", null, "freee", "accounting");
        IntegrationTokensDto tokens = IntegrationTokensDto.builder()
                .accessToken("test-token-recon-001")
                .refreshToken("test-refresh-recon-001")
                .tokenType("Bearer")
                .expiresIn(3600L)
                .build();
        connectionService.saveTokens(connection.getId(), tokens, 99001L, "照合テスト事業所", 1L);

        customer = new Customer();
        customer.setCompanyName("照合テスト株式会社-" + UUID.randomUUID().toString().substring(0, 6));
        customer.setTenantId("default");
        customerMapper.insert(customer);
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    private void ensureCanonicalOwnerRows() {
        Integer customerCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM m_customer WHERE id = 1", Integer.class);
        if (customerCount == null || customerCount == 0) {
            jdbcTemplate.update("INSERT INTO m_customer "
                            + "(id, company_name, tenant_id, deleted_flag) "
                            + "VALUES (1, '会計照合テスト顧客', 'default', 0)");
        } else {
            jdbcTemplate.update("UPDATE m_customer SET tenant_id = 'default', deleted_flag = 0 WHERE id = 1");
        }
        Integer userCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE id = 1", Integer.class);
        if (userCount == null || userCount == 0) {
            String username = "recon-owner-" + UUID.randomUUID();
            jdbcTemplate.update("INSERT INTO sys_user "
                            + "(id, username, password, real_name, role, tenant_id, status, deleted_flag) "
                            + "VALUES (1, ?, 'x', '会計照合テスト所有者', '管理者', 'default', 1, 0)",
                    username);
        } else {
            jdbcTemplate.update("UPDATE sys_user SET tenant_id = 'default', deleted_flag = 0, status = 1 WHERE id = 1");
        }
        Integer engineerCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_engineer WHERE id = 1", Integer.class);
        if (engineerCount == null || engineerCount == 0) {
            jdbcTemplate.update("INSERT INTO t_engineer "
                            + "(id, full_name, employment_type, status, tenant_id, created_by, deleted_flag) "
                            + "VALUES (1, '会計照合テスト要員', '正社員', 'Bench', 'default', 1, 0)");
        } else {
            jdbcTemplate.update("UPDATE t_engineer SET tenant_id = 'default', deleted_flag = 0 WHERE id = 1");
        }
        Integer projectCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_project WHERE id = 1", Integer.class);
        if (projectCount == null || projectCount == 0) {
            jdbcTemplate.update("INSERT INTO t_project "
                            + "(id, project_name, customer_id, commercial_flow, status, created_by, deleted_flag) "
                            + "VALUES (1, '基盤システム移行', 1, '元請け', '募集中', 1, 0)");
        } else {
            jdbcTemplate.update("UPDATE t_project SET customer_id = 1, created_by = 1, deleted_flag = 0 WHERE id = 1");
        }
        Integer contractCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_contract WHERE id = 1", Integer.class);
        if (contractCount == null || contractCount == 0) {
            jdbcTemplate.update("INSERT INTO t_contract "
                            + "(id, contract_no, customer_id, project_id, engineer_id, contract_type, status, tenant_id, deleted_flag) "
                            + "VALUES (1, 'CON-RECON-001', 1, 1, 1, '準委任', '稼動中', 'default', 0)");
        } else {
            jdbcTemplate.update("UPDATE t_contract SET customer_id = 1, project_id = 1, engineer_id = 1, tenant_id = 'default', deleted_flag = 0 WHERE id = 1");
        }
    }

    @Test
    @DisplayName("月次照合分類: MATCHED, INTERNAL_ONLY, AMOUNT_MISMATCH, EXTERNAL_ONLY が正しく分類される")
    void reconcileMonth_variousStatuses_correctlyClassified() {
        String testMonth = "2026-09";

        // 1. MATCHED: 成功した売上請求
        Invoice matchedInv = createInvoice(testMonth, "INV-RECON-001", new BigDecimal("1100000"));
        IntegrationJob matchedJob = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", matchedInv.getId(), "SALES:INV:1", "hash1");
        jobService.claimJob(matchedJob.getId());
        jobService.markSucceeded(matchedJob.getId(), "1001", "req-1", "同期成功");

        // 2. INTERNAL_ONLY: 未送信の売上請求
        Invoice internalOnlyInv = createInvoice(testMonth, "INV-RECON-002", new BigDecimal("550000"));

        // 3. AMOUNT_MISMATCH: 金額不一致で失敗した売上請求
        Invoice mismatchInv = createInvoice(testMonth, "INV-RECON-003", new BigDecimal("330000"));
        IntegrationJob mismatchJob = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", mismatchInv.getId(), "SALES:INV:3", "hash3");
        jobService.claimJob(mismatchJob.getId());
        jobService.markFailed(mismatchJob.getId(), "AMOUNT_MISMATCH", "外部取引との金額不一致");

        // 4. EXTERNAL_ONLY: 外部にのみ存在する取引 (freee API から返される)
        String dealsResponseJson = "{\"deals\": [" +
                "{\"id\": 1001, \"issue_date\": \"2026-09-10\", \"amount\": 1100000, \"ref_number\": \"" + matchedInv.getInvoiceNo() + "\", \"status\": \"settled\", \"payments\": [{\"id\": 7700, \"date\": \"2026-09-10\", \"amount\": 1100000}]}," +
                "{\"id\": 99901, \"issue_date\": \"2026-09-15\", \"amount\": 220000, \"ref_number\": \"EXT-ONLY-999\", \"partner_id\": 3001, \"status\": \"settled\", \"payments\": [{\"id\": 7701, \"date\": \"2026-09-15\", \"amount\": 220000}]}" +
                "]}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(dealsResponseJson, MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);

        mockServer.verify();

        assertThat(summary.getMonth()).isEqualTo(testMonth);
        assertThat(summary.getMatchedCount()).isGreaterThanOrEqualTo(1);
        assertThat(summary.getInternalOnlyCount()).isGreaterThanOrEqualTo(1);
        assertThat(summary.getAmountMismatchCount()).isGreaterThanOrEqualTo(1);
        assertThat(summary.getExternalOnlyCount()).isGreaterThanOrEqualTo(1);
        assertThat(summary.isReadyForClosing()).isFalse(); // 未解消差異があるため締め不可

        // 表示名キーは差異を作る側が設定する（#603。日本語文言の一致では決めない）
        ReconciliationItemDto notSent = summary.getItems().stream()
                .filter(i -> "SALES".equals(i.getCategory()) && internalOnlyInv.getId().equals(i.getInternalId()))
                .findFirst().orElseThrow();
        assertThat(notSent.getDiscrepancyReasonKey()).isEqualTo("accounting.reconcileReason.salesNotSent");
        assertThat(notSent.getPartnerNameKey()).as("実名の取引先は翻訳しない").isNull();
        ReconciliationItemDto genericMismatch = summary.getItems().stream()
                .filter(i -> "SALES".equals(i.getCategory()) && mismatchInv.getId().equals(i.getInternalId()))
                .findFirst().orElseThrow();
        assertThat(genericMismatch.getDiscrepancyReasonKey())
                .isEqualTo("accounting.reconcileReason.amountMismatchGeneric");
        ReconciliationItemDto externalOnly = summary.getItems().stream()
                .filter(i -> "99901".equals(i.getExternalDealId()))
                .findFirst().orElseThrow();
        assertThat(externalOnly.getDiscrepancyReasonKey()).isEqualTo("accounting.reconcileReason.externalOnly");
        assertThat(externalOnly.getPartnerNameKey()).isEqualTo("accounting.reconcile.externalPartner");
    }

    @Test
    @DisplayName("除外設定: 差異項目に除外理由を記録するとIGNOREDとなり月次締め可能へ遷移")
    void ignoreDiscrepancy_savesReason_statusBecomesIgnored() {
        String testMonth = "2026-10";

        // 1. 未送信請求を1件作成
        Invoice inv = createInvoice(testMonth, "INV-RECON-IGN-001", new BigDecimal("500000"));

        // freee API からは空リスト
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto beforeSummary = reconciliationService.reconcileMonth(testMonth);
        assertThat(beforeSummary.getInternalOnlyCount()).isEqualTo(1);
        assertThat(beforeSummary.isReadyForClosing()).isFalse();

        // 2. 理由付きで除外登録
        reconciliationService.ignoreDiscrepancy(testMonth, "SALES", null, inv.getId(), "翌月合算請求のため当月は対象外", 1L);

        // 3. 再照合
        AccountingReconciliationSummaryDto afterSummary = reconciliationService.reconcileMonth(testMonth);
        assertThat(afterSummary.getInternalOnlyCount()).isEqualTo(0);
        assertThat(afterSummary.getIgnoredCount()).isEqualTo(1);
        assertThat(afterSummary.isReadyForClosing()).isTrue();

        ReconciliationItemDto item = afterSummary.getItems().stream()
                .filter(i -> inv.getId().equals(i.getInternalId()))
                .findFirst()
                .orElseThrow();
        assertThat(item.getStatus()).isEqualTo("IGNORED");
        assertThat(item.getIgnoreReason()).isEqualTo("翌月合算請求のため当月は対象外");
    }

    @Test
    @DisplayName("月次締めガード: 未解消差異がある場合はassertReconciledForClosingが例外をスロー")
    void assertReconciledForClosing_hasDiscrepancy_throwsException() {
        String testMonth = "2026-11";
        createInvoice(testMonth, "INV-RECON-ERR-001", new BigDecimal("800000"));

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> reconciliationService.assertReconciledForClosing(testMonth))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.accounting.reconciliationNotReadyForClosing");
    }

    @Test
    @DisplayName("外部API障害時のFail-Closed: 外部APIがタイムアウトした場合、readyForClosing=falseとなること (P1-09)")
    void reconcileMonth_externalApiTimeout_failsClosed() {
        String testMonth = "2026-10";
        Invoice inv = createInvoice(testMonth, "INV-TIMEOUT-001", new BigDecimal("1000000"));
        IntegrationJob job = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", inv.getId(), "SALES:TIMEOUT:1", "hashT");
        jobService.claimJob(job.getId());
        jobService.markSucceeded(job.getId(), "EXT-TIMEOUT-001", "req-T", "同期成功");

        // 外部 API が 500 / タイムアウトエラーを返す
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withServerError());

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        assertThat(summary.isExternalFetchFailed()).isTrue();
        assertThat(summary.isReadyForClosing()).isFalse();
    }

    @Test
    @DisplayName("外部のみ取引ガード: 外部にのみ取引が存在しても内部データが自動作成されないこと")
    void externalOnly_doesNotAutoCreateInternalData() {
        String testMonth = "2026-12";
        int initialInvoiceCount = invoiceMapper.selectList(new LambdaQueryWrapper<Invoice>().eq(Invoice::getBillingMonth, testMonth)).size();

        String dealsResponseJson = "{\"deals\": [{\"id\": 88801, \"issue_date\": \"2026-12-10\", \"amount\": 990000, \"ref_number\": \"UNLINKED-DEAL-01\", \"status\": \"settled\", \"payments\": [{\"id\": 7702, \"date\": \"2026-12-10\", \"amount\": 990000}]}]}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(dealsResponseJson, MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        assertThat(summary.getExternalOnlyCount()).isEqualTo(1);

        // 内部の請求書レコードが自動作成されていないことを確認
        int finalInvoiceCount = invoiceMapper.selectList(new LambdaQueryWrapper<Invoice>().eq(Invoice::getBillingMonth, testMonth)).size();
        assertThat(finalInvoiceCount).isEqualTo(initialInvoiceCount);
    }

    @Test
    @DisplayName("外部のみ取引: freeeで直接作られた未入金（未決済）の取引も対象月の発生分は外部のみとして検出する")
    void externalOnly_detectsUnsettledDealCreatedInFreee() {
        String testMonth = "2027-01";
        mockServer = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=unsettled"
                        + "&start_issue_date=2027-01-01&end_issue_date=2027-01-31&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 88901, \"issue_date\": \"2027-01-20\", \"amount\": 440000, "
                        + "\"ref_number\": \"FREEE-DIRECT-01\", \"status\": \"unsettled\", \"payments\": []}]}", MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        assertThat(summary.getExternalOnlyCount()).isEqualTo(1);
        assertThat(summary.isReadyForClosing()).isFalse();
    }

    @Test
    @DisplayName("4母集団突合・手数料込み消込・曖昧決済fail-closed検証 (R1-P1-09 / design §5.1, §6.2)")
    void reconciliation_fourPopulations_paginationFailClosed() {
        String testMonth = "2026-11";

        // 1. 売上請求 (Population 1)
        Invoice salesInv = createInvoice(testMonth, "INV-POP1", new BigDecimal("1100000"));
        IntegrationJob salesJob = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", salesInv.getId(), "SALES:POP1", "hash1");
        jobService.claimJob(salesJob.getId());
        jobService.markSucceeded(salesJob.getId(), "10001", "req-1", "同期成功");

        // 2. BP仕入 (Population 2)
        WorkRecord wr = new WorkRecord();
        wr.setContractId(1L);
        wr.setWorkMonth(testMonth);
        wr.setActualHours(new BigDecimal("160.00"));
        workRecordMapper.insert(wr);

        BpPayment bp = new BpPayment();
        bp.setWorkRecordId(wr.getId());
        bp.setAmount(new BigDecimal("800000"));
        bp.setPayeeCompanyName("テストBP株式会社");
        bp.setStatus("未払");
        bpPaymentMapper.insert(bp);

        IntegrationJob bpJob = jobService.createJob(connection.getId(), "BP_PURCHASE_SYNC", "BP_PAYMENT", bp.getId(), "BP:POP2", "hash2");
        jobService.claimJob(bpJob.getId());
        jobService.markSucceeded(bpJob.getId(), "10002", "req-2", "同期成功");

        // 3. 要員立替経費 (Population 3)
        Engineer eng = new Engineer();
        eng.setTenantId("default");
        eng.setFullName("立替太郎");
        eng.setEmploymentType("正社員");
        engineerMapper.insert(eng);
        engineerAccountLinkMapper.delete(new LambdaQueryWrapper<EngineerAccountLink>()
                .eq(EngineerAccountLink::getEngineerId, eng.getId()));
        EngineerAccountLink ownerLink = new EngineerAccountLink();
        ownerLink.setEngineerId(eng.getId());
        ownerLink.setSysUserId(1L);
        ownerLink.setTenantId("default");
        engineerAccountLinkMapper.insert(ownerLink);

        ExpenseRequest exp = new ExpenseRequest();
        exp.setEngineerId(eng.getId());
        exp.setExpenseNo("EX-POP3");
        exp.setCategory("交通費");
        exp.setAmount(new BigDecimal("20000"));
        exp.setExpenseDate(LocalDate.of(2026, 11, 15));
        exp.setStatus("会計連携済");
        expenseRequestMapper.insert(exp);

        IntegrationJob expJob = jobService.createJob(connection.getId(), "EXPENSE_DEAL_SYNC", "EXPENSE_REQUEST", exp.getId(), "EXP:POP3", "hash3");
        jobService.claimJob(expJob.getId());
        jobService.markSucceeded(expJob.getId(), "10003", "req-3", "同期成功");

        // 4. 請求書入金消込 (Population 4: 10月請求分に対する11月入金 amount 490,000 + fee 10,000 = gross 500,000)
        Invoice payInv = createInvoice("2026-10", "INV-POP4", new BigDecimal("500000"));
        InvoicePayment payment = new InvoicePayment();
        payment.setInvoiceId(payInv.getId());
        payment.setPaidDate(LocalDate.of(2026, 11, 20));
        payment.setAmount(new BigDecimal("490000"));
        payment.setFee(new BigDecimal("10000"));
        payment.setRemarks("11月分入金");
        invoicePaymentMapper.insert(payment);

        // freee API レスポンス (Page 1: 4母集団のDeal/Paymentを返却)
        String dealsResponseJson = "{\"deals\": [" +
                "{\"id\": 10001, \"amount\": 1100000, \"status\": \"settled\", \"payments\": [{\"id\": 5001, \"date\": \"2026-11-01\", \"amount\": 1100000}]}," +
                // BP仕入は税抜800,000円に対する税込880,000円で一致する (#1565)
                "{\"id\": 10002, \"amount\": 880000, \"status\": \"settled\", \"payments\": [{\"id\": 5002, \"date\": \"2026-11-05\", \"amount\": 880000}]}," +
                "{\"id\": 10003, \"amount\": 20000, \"status\": \"settled\", \"payments\": [{\"id\": 5003, \"date\": \"2026-11-15\", \"amount\": 20000}]}," +
                "{\"id\": 10004, \"amount\": 500000, \"status\": \"settled\", \"payments\": [{\"id\": 5004, \"date\": \"2026-11-20\", \"amount\": 500000}]}" +
                "]}";

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(dealsResponseJson, MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        assertThat(summary.getMatchedCount()).isEqualTo(4); // 4母集団すべて完全一致！
        assertThat(summary.getAmountMismatchCount()).isEqualTo(0);
        assertThat(summary.getInternalOnlyCount()).isEqualTo(0);
        assertThat(summary.isReadyForClosing()).isTrue();
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "税率{0} 控除割合{1}")
    @org.junit.jupiter.params.provider.CsvSource({"0, , 1, 500000", "0.08, 1.00, 1, 540000", "0.10, 0.70, 0, 550000"})
    @DisplayName("#1610: 非課税・8%・未登録のBP取引も月次照合は税込で一致する")
    void reconcileMonth_nonStandardTaxPurchase_matched(BigDecimal rate, BigDecimal ratio, Integer registered, int amount) {
        String testMonth = "2027-02";
        WorkRecord wr = new WorkRecord();
        wr.setContractId(1L);
        wr.setWorkMonth(testMonth);
        wr.setActualHours(new BigDecimal("160.00"));
        workRecordMapper.insert(wr);
        BpPayment bp = new BpPayment();
        bp.setWorkRecordId(wr.getId());
        bp.setAmount(new BigDecimal("500000"));
        bp.setTaxRate(rate);
        bp.setDeductibleRatio(ratio);
        bp.setInvoiceRegisteredFlag(registered);
        bp.setPayeeCompanyName("テストBP株式会社");
        bp.setStatus("未払");
        bpPaymentMapper.insert(bp);
        IntegrationJob job = jobService.createJob(connection.getId(), "BP_PURCHASE_SYNC", "BP_PAYMENT",
                bp.getId(), "BP:TAX1610", "hash-1610");
        jobService.claimJob(job.getId());
        jobService.markSucceeded(job.getId(), "20161", "req-1610", "同期成功");
        mockServer = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=unsettled"
                        + "&start_issue_date=2027-02-01&end_issue_date=2027-02-28&limit=100&offset=0"))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 20161, \"amount\": " + amount
                        + ", \"status\": \"unsettled\", \"payments\": []}]}", MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);

        mockServer.verify();
        ReconciliationItemDto item = summary.getItems().stream()
                .filter(i -> "PURCHASE".equals(i.getCategory()) && bp.getId().equals(i.getInternalId()))
                .findFirst().orElseThrow();
        assertThat(item.getStatus()).isEqualTo("MATCHED");
        assertThat(item.getInternalAmount()).isEqualByComparingTo(String.valueOf(amount));
    }

    @Test
    @DisplayName("#1565: 税抜で送った古いBP取引は差額と決済状態が分かる形で不一致になる")
    void reconcileMonth_taxExclusiveLegacyPurchase_showsDifference() {
        String testMonth = "2027-02";
        WorkRecord wr = new WorkRecord();
        wr.setContractId(1L);
        wr.setWorkMonth(testMonth);
        wr.setActualHours(new BigDecimal("160.00"));
        workRecordMapper.insert(wr);

        BpPayment bp = new BpPayment();
        bp.setWorkRecordId(wr.getId());
        bp.setAmount(new BigDecimal("500000"));
        bp.setPayeeCompanyName("テストBP株式会社");
        bp.setStatus("未払");
        bpPaymentMapper.insert(bp);

        IntegrationJob bpJob = jobService.createJob(connection.getId(), "BP_PURCHASE_SYNC", "BP_PAYMENT",
                bp.getId(), "BP:LEGACY1565", "hash-legacy1565");
        jobService.claimJob(bpJob.getId());
        jobService.markSucceeded(bpJob.getId(), "20002", "req-legacy1565", "同期成功");

        // 古い取引は税抜500,000円・未決済。自動では直さず、一覧で差が見えること
        String dealsResponseJson = "{\"deals\": [{\"id\": 20002, \"amount\": 500000, \"status\": \"unsettled\", \"payments\": []}]}";
        mockServer = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=unsettled"
                        + "&start_issue_date=2027-02-01&end_issue_date=2027-02-28&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(dealsResponseJson, MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        ReconciliationItemDto item = summary.getItems().stream()
                .filter(i -> "PURCHASE".equals(i.getCategory()) && bp.getId().equals(i.getInternalId()))
                .findFirst().orElseThrow();
        assertThat(item.getStatus()).isEqualTo("AMOUNT_MISMATCH");
        assertThat(item.getInternalAmount()).isEqualByComparingTo("550000");
        assertThat(item.getExternalAmount()).isEqualByComparingTo("500000");
        assertThat(item.getExternalSettled()).isFalse();
        assertThat(item.getDiscrepancyReasonKey())
                .isEqualTo("accounting.reconcileReason.purchaseTaxExclusiveLegacy");
        assertThat(item.getDiscrepancyReasonArgs()).containsExactly("550000", "500000", "50000");
    }

    @Test
    @DisplayName("101件目: offsetページングで2ページ目に存在する取引も照合される (R1-P1-09)")
    void reconciliation_pagination_secondPageMatched() {
        String testMonth = "2026-09";
        Invoice inv = createInvoice(testMonth, "INV-PAGE2", new BigDecimal("770000"));
        IntegrationJob job = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", inv.getId(), "SALES:PAGE2", "hash2");
        jobService.claimJob(job.getId());
        jobService.markSucceeded(job.getId(), "70001", "req-page2", "同期成功");

        // Page 0: 100件 (全件ダミー, 満ページ)
        StringBuilder page0 = new StringBuilder("{\"deals\": [");
        for (int i = 0; i < 100; i++) {
            if (i > 0) page0.append(",");
            page0.append("{\"id\": ").append(2000 + i).append(", \"amount\": 1000, \"status\": \"settled\"}");
        }
        page0.append("]}");
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(page0.toString(), MediaType.APPLICATION_JSON));

        // Page 1 (offset=100): 対象 deal (70001)
        String page1 = "{\"deals\": [{\"id\": 70001, \"amount\": 770000, \"ref_number\": \"INV-PAGE2-" + "1\", \"status\": \"settled\"}]}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(page1, MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        ReconciliationItemDto matched = summary.getItems().stream()
                .filter(i -> "SALES".equals(i.getCategory()) && inv.getId().equals(i.getInternalId()))
                .findFirst().orElseThrow();
        assertThat(matched.getStatus()).isEqualTo("MATCHED");
        assertThat(matched.getExternalDealId()).isEqualTo("70001");
    }

    @Test
    @DisplayName("重複deal ID検出: ページ跨ぎ重複は外部データ不整合としてfail-closed (R1-P1-09)")
    void reconciliation_duplicateDealId_failClosed() {
        String testMonth = "2026-09";
        createInvoice(testMonth, "INV-DUP", new BigDecimal("500000"));

        String dupJson = "{\"deals\": ["
                + "{\"id\": 55555, \"amount\": 500000, \"status\": \"settled\"},"
                + "{\"id\": 55555, \"amount\": 500000, \"status\": \"settled\"}"
                + "]}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(dupJson, MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        assertThat(summary.isExternalFetchFailed()).isTrue();
        assertThat(summary.isReadyForClosing()).isFalse();
        assertThat(summary.getItems()).anyMatch(i -> "EXTERNAL_FETCH_ERROR".equals(i.getCategory())
                && i.getDiscrepancyReason().contains("DUPLICATE_DEAL_ID")
                && "accounting.reconcileReason.duplicateDeal".equals(i.getDiscrepancyReasonKey())
                && "accounting.reconcile.externalService".equals(i.getPartnerNameKey()));
    }

    @Test
    @DisplayName("50ページ上限到達: 全ページ取得でも上限に到達した場合はfail-closed (R1-P1-09)")
    void reconciliation_pageCap50Pages_failClosed() {
        String testMonth = "2026-09";
        createInvoice(testMonth, "INV-CAP", new BigDecimal("300000"));

        for (int page = 0; page < 50; page++) {
            StringBuilder deals = new StringBuilder("{\"deals\": [");
            for (int i = 0; i < 100; i++) {
                if (i > 0) deals.append(",");
                deals.append("{\"id\": ").append(page * 100 + i).append(", \"amount\": 1000, \"status\": \"settled\"}");
            }
            deals.append("]}");
            String url = "https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=" + (page * 100);
            mockServer.expect(requestTo(url))
                    .andExpect(method(HttpMethod.GET))
                    .andRespond(withSuccess(deals.toString(), MediaType.APPLICATION_JSON));
        }

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        assertThat(summary.isExternalFetchFailed()).isTrue();
        assertThat(summary.isReadyForClosing()).isFalse();
        assertThat(summary.getItems()).anyMatch(i -> "EXTERNAL_FETCH_ERROR".equals(i.getCategory())
                && i.getDiscrepancyReason().contains("PAGE_CAP_REACHED"));
    }

    /** 決済済み一覧（入金照合用）が空、という前提の照合を実行する。 */
    private AccountingReconciliationSummaryDto reconcileWithEmptySettledList(String month) {
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        return reconciliationService.reconcileMonth(month);
    }

    private ReconciliationItemDto salesItem(AccountingReconciliationSummaryDto summary, Invoice inv) {
        return summary.getItems().stream()
                .filter(i -> "SALES".equals(i.getCategory()) && inv.getId().equals(i.getInternalId()))
                .findFirst().orElseThrow();
    }

    @Test
    @DisplayName("送信直後の未決済取引: 決済済み一覧に無くても取引を個別照会し、存在すればMATCHED")
    void reconciliation_unsettledSentDeal_matchedByLookup() {
        String testMonth = "2031-01"; // 他テスト・seedの請求と混ざらない月
        Invoice inv = createInvoice(testMonth, "INV-UNSETTLED-1", new BigDecimal("770000"));
        IntegrationJob job = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", inv.getId(), "SALES:UNSETTLED:1", "hashU1");
        jobService.claimJob(job.getId());
        jobService.markSucceeded(job.getId(), "88001", "req-u1", "同期成功");

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88001?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 88001, \"amount\": 770000, \"status\": \"unsettled\"}}", MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconcileWithEmptySettledList(testMonth);
        mockServer.verify();

        ReconciliationItemDto item = salesItem(summary, inv);
        assertThat(item.getStatus()).isEqualTo("MATCHED");
        assertThat(item.getExternalAmount()).isEqualByComparingTo("770000");
        assertThat(summary.isExternalFetchFailed()).isFalse();
    }

    @Test
    @DisplayName("個別照会で404なら削除済みとしてINTERNAL_ONLY")
    void reconciliation_sentDealNotFound_internalOnly() {
        String testMonth = "2031-02";
        Invoice inv = createInvoice(testMonth, "INV-UNSETTLED-2", new BigDecimal("330000"));
        IntegrationJob job = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", inv.getId(), "SALES:UNSETTLED:2", "hashU2");
        jobService.claimJob(job.getId());
        jobService.markSucceeded(job.getId(), "88002", "req-u2", "同期成功");

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88002?company_id=99001"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withStatus(
                        org.springframework.http.HttpStatus.NOT_FOUND));

        AccountingReconciliationSummaryDto summary = reconcileWithEmptySettledList(testMonth);
        mockServer.verify();

        ReconciliationItemDto item = salesItem(summary, inv);
        assertThat(item.getStatus()).isEqualTo("INTERNAL_ONLY");
        assertThat(item.getDiscrepancyReason()).contains("削除または未存在");
        assertThat(item.getDiscrepancyReasonKey()).isEqualTo("accounting.reconcileReason.dealMissing");
        assertThat(item.getDiscrepancyReasonArgs()).containsExactly("88002");
        assertThat(summary.isExternalFetchFailed()).isFalse();
    }

    @Test
    @DisplayName("個別照会が失敗したら削除と断定せず、照会失敗の差異として締めを止める")
    void reconciliation_sentDealLookupFails_blocksClosing() {
        String testMonth = "2031-03";
        Invoice inv = createInvoice(testMonth, "INV-UNSETTLED-3", new BigDecimal("440000"));
        IntegrationJob job = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", inv.getId(), "SALES:UNSETTLED:3", "hashU3");
        jobService.claimJob(job.getId());
        jobService.markSucceeded(job.getId(), "88003", "req-u3", "同期成功");

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88003?company_id=99001"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withServerError());

        AccountingReconciliationSummaryDto summary = reconcileWithEmptySettledList(testMonth);
        mockServer.verify();

        ReconciliationItemDto item = salesItem(summary, inv);
        assertThat(item.getStatus()).isEqualTo("AMOUNT_MISMATCH");
        assertThat(item.getDiscrepancyReason()).contains("照会に失敗");
        assertThat(item.getDiscrepancyReasonKey()).isEqualTo("accounting.reconcileReason.lookupFailed");
        assertThat(item.getDiscrepancyReasonArgs()).containsExactly("88003");
        assertThat(summary.isExternalFetchFailed()).isTrue();
        assertThat(summary.isReadyForClosing()).isFalse();
    }

    @Test
    @DisplayName("金額不一致の表示名キーと引数: 内部・外部金額を差異を作る側が引数として持たせる (#603)")
    void reconciliation_amountMismatch_carriesReasonKeyAndAmounts() {
        String testMonth = "2031-04";
        Invoice inv = createInvoice(testMonth, "INV-MISMATCH-KEY", new BigDecimal("770000"));
        IntegrationJob job = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", inv.getId(), "SALES:MISMATCH:KEY", "hashMK");
        jobService.claimJob(job.getId());
        jobService.markSucceeded(job.getId(), "88004", "req-mk", "同期成功");

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/88004?company_id=99001"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 88004, \"amount\": 760000, \"status\": \"unsettled\"}}", MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconcileWithEmptySettledList(testMonth);
        mockServer.verify();

        ReconciliationItemDto item = salesItem(summary, inv);
        assertThat(item.getStatus()).isEqualTo("AMOUNT_MISMATCH");
        assertThat(item.getDiscrepancyReasonKey()).isEqualTo("accounting.reconcileReason.amountMismatch");
        assertThat(item.getDiscrepancyReasonArgs()).hasSize(2);
        assertThat(new BigDecimal(item.getDiscrepancyReasonArgs().get(0))).isEqualByComparingTo("770000");
        assertThat(new BigDecimal(item.getDiscrepancyReasonArgs().get(1))).isEqualByComparingTo("760000");
    }

    @Test
    @DisplayName("外部取引削除検知: SUCCEEDEDジョブの外部dealが存在しない場合はINTERNAL_ONLYでfail-closed (R1-P1-09)")
    void reconciliation_succeededJobExternalDealDeleted_internalOnly() {
        String testMonth = "2026-09";
        Invoice inv = createInvoice(testMonth, "INV-DELETED", new BigDecimal("640000"));
        IntegrationJob job = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", inv.getId(), "SALES:DELETED", "hashDel");
        jobService.claimJob(job.getId());
        jobService.markSucceeded(job.getId(), "999-DELETED", "req-del", "同期成功");

        // freee 側で取引が削除済み (該当dealなし)
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        ReconciliationItemDto item = summary.getItems().stream()
                .filter(i -> "SALES".equals(i.getCategory()) && inv.getId().equals(i.getInternalId()))
                .findFirst().orElseThrow();
        assertThat(item.getStatus()).isEqualTo("INTERNAL_ONLY");
        assertThat(item.getExternalAmount()).isEqualByComparingTo("0");
        assertThat(summary.isReadyForClosing()).isFalse();
    }

    @Test
    @DisplayName("入金1:1: 分割入金(内部2件 vs 外部payment単位2件)が {dealId}:{paymentId} で一意に照合される (R1-P1-09)")
    void reconciliation_paymentUnit_splitInto2_matched() {
        String testMonth = "2026-09";
        Invoice invA = createInvoice("2026-10", "INV-PAY-1A", new BigDecimal("300000"));
        Invoice invB = createInvoice("2026-10", "INV-PAY-1B", new BigDecimal("200000"));
        createPayment(invA.getId(), LocalDate.of(2026, 9, 10), new BigDecimal("300000"), BigDecimal.ZERO);
        createPayment(invB.getId(), LocalDate.of(2026, 9, 10), new BigDecimal("200000"), BigDecimal.ZERO);

        String deals = "{\"deals\": ["
                + "{\"id\": 30001, \"amount\": 300000, \"status\": \"settled\", \"payments\": [{\"id\": 7001, \"date\": \"2026-09-10\", \"amount\": 300000}]},"
                + "{\"id\": 30002, \"amount\": 200000, \"status\": \"settled\", \"payments\": [{\"id\": 7002, \"date\": \"2026-09-10\", \"amount\": 200000}]}"
                + "]}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(deals, MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        assertThat(summary.getMatchedCount()).isEqualTo(2);
        assertThat(summary.getExternalOnlyCount()).isEqualTo(0);
        assertThat(summary.getInternalOnlyCount()).isEqualTo(0);
    }

    @Test
    @DisplayName("入金1:1: 同額だが別日付の外部決済は日付一致の1件のみ消費され、他はEXTERNAL_ONLY (R1-P1-09)")
    void reconciliation_paymentUnit_sameAmountDifferentDate_consumedByDate() {
        String testMonth = "2026-09";
        Invoice inv = createInvoice("2026-10", "INV-PAY-2", new BigDecimal("500000"));
        createPayment(inv.getId(), LocalDate.of(2026, 9, 10), new BigDecimal("500000"), BigDecimal.ZERO);

        String deals = "{\"deals\": ["
                + "{\"id\": 31001, \"amount\": 500000, \"status\": \"settled\", \"payments\": [{\"id\": 7101, \"date\": \"2026-09-10\", \"amount\": 500000}]},"
                + "{\"id\": 31002, \"amount\": 500000, \"status\": \"settled\", \"payments\": [{\"id\": 7102, \"date\": \"2026-09-11\", \"amount\": 500000}]}"
                + "]}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(deals, MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        assertThat(summary.getMatchedCount()).isEqualTo(1);
        assertThat(summary.getExternalOnlyCount()).isEqualTo(1); // 別日付の外部決済は未消費
    }

    @Test
    @DisplayName("入金fail-closed: 外部決済の date が欠落している場合は照合対象にせず INTERNAL_ONLY (R1-P1-09)")
    void reconciliation_paymentUnit_missingPaymentDate_internalOnly() {
        String testMonth = "2026-09";
        Invoice inv = createInvoice("2026-10", "INV-PAY-3", new BigDecimal("500000"));
        createPayment(inv.getId(), LocalDate.of(2026, 9, 10), new BigDecimal("500000"), BigDecimal.ZERO);

        // 金額は一致するが payment に date がない (issue_date は deal 側にある)
        String deals = "{\"deals\": ["
                + "{\"id\": 32001, \"amount\": 500000, \"issue_date\": \"2026-09-10\", \"status\": \"settled\", \"payments\": [{\"id\": 7201, \"amount\": 500000}]}"
                + "]}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(deals, MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        assertThat(summary.getMatchedCount()).isEqualTo(0);
        assertThat(summary.getInternalOnlyCount()).isEqualTo(1); // 決済日不明のため照合不能 (fail-closed)
        assertThat(summary.isReadyForClosing()).isFalse();
    }

    @Test
    @DisplayName("入金fail-closed: 同日同額の外部決済が複数ある場合はPAYMENT_AMBIGUOUSで締め不可 (R1-P1-09)")
    void reconciliation_paymentUnit_sameDaySameAmount_ambiguous() {
        String testMonth = "2026-09";
        Invoice inv = createInvoice("2026-10", "INV-PAY-4", new BigDecimal("500000"));
        createPayment(inv.getId(), LocalDate.of(2026, 9, 10), new BigDecimal("500000"), BigDecimal.ZERO);

        String deals = "{\"deals\": ["
                + "{\"id\": 33001, \"amount\": 500000, \"status\": \"settled\", \"payments\": [{\"id\": 7301, \"date\": \"2026-09-10\", \"amount\": 500000}]},"
                + "{\"id\": 33002, \"amount\": 500000, \"status\": \"settled\", \"payments\": [{\"id\": 7302, \"date\": \"2026-09-10\", \"amount\": 500000}]}"
                + "]}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(deals, MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        assertThat(summary.getAmountMismatchCount()).isEqualTo(1); // PAYMENT_AMBIGUOUS -> AMOUNT_MISMATCH
        assertThat(summary.isReadyForClosing()).isFalse();
    }

    @Test
    @DisplayName("入金1:1: 同一外部決済が複数の内部入金へ二重消費されない (R1-P1-09)")
    void reconciliation_paymentUnit_noDoubleConsumption() {
        String testMonth = "2026-09";
        Invoice invA = createInvoice("2026-10", "INV-PAY-5A", new BigDecimal("500000"));
        Invoice invB = createInvoice("2026-10", "INV-PAY-5B", new BigDecimal("500000"));
        createPayment(invA.getId(), LocalDate.of(2026, 9, 10), new BigDecimal("500000"), BigDecimal.ZERO);
        createPayment(invB.getId(), LocalDate.of(2026, 9, 10), new BigDecimal("500000"), BigDecimal.ZERO);

        // 外部決済は1件のみ
        String deals = "{\"deals\": ["
                + "{\"id\": 34001, \"amount\": 500000, \"status\": \"settled\", \"payments\": [{\"id\": 7401, \"date\": \"2026-09-10\", \"amount\": 500000}]}"
                + "]}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(deals, MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth(testMonth);
        mockServer.verify();

        assertThat(summary.getMatchedCount()).isEqualTo(1); // 1件のみ消費
        assertThat(summary.getInternalOnlyCount()).isEqualTo(1); // 2件目は照合不能 (二重消費なし)
    }

    @Test
    @DisplayName("#648 前月分の請求書のfreee取引は当月の照合で外部のみにならない")
    void previousMonthInvoiceDealIsNotExternalOnly() {
        // 請求月2026-11・freee発生日2026-12-09。2026-12の内部母集団には入らないが、
        // 成功した送信ジョブがある取引はSESの記録であり「外部のみ」ではない。
        Invoice invoice = createInvoice("2026-11", "INV-RECON-PREV", new BigDecimal("1100000"));
        IntegrationJob job = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE",
                invoice.getId(), "SALES:PREV:1", "hashPrev");
        jobService.claimJob(job.getId());
        jobService.markSucceeded(job.getId(), "65001", "req-prev", "同期成功");

        String deals = "{\"deals\": ["
                + "{\"id\": 65001, \"issue_date\": \"2026-12-09\", \"amount\": 1100000, \"status\": \"settled\", \"payments\": [{\"id\": 7501, \"date\": \"2026-12-09\", \"amount\": 1100000}]},"
                + "{\"id\": 65002, \"issue_date\": \"2026-12-10\", \"amount\": 220000, \"status\": \"settled\", \"payments\": [{\"id\": 7502, \"date\": \"2026-12-10\", \"amount\": 220000}]}"
                + "]}";
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99001&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(deals, MediaType.APPLICATION_JSON));

        AccountingReconciliationSummaryDto summary = reconciliationService.reconcileMonth("2026-12");
        mockServer.verify();

        assertThat(summary.getItems()).noneMatch(i -> "65001".equals(i.getExternalDealId())
                && "EXTERNAL_ONLY".equals(i.getStatus()));
        // SESが送っていない取引は従来どおり外部のみとして残る
        assertThat(summary.getItems()).anyMatch(i -> "65002".equals(i.getExternalDealId())
                && "EXTERNAL_ONLY".equals(i.getStatus()));
    }

    private Invoice createInvoice(String billingMonth, String invoiceNo, BigDecimal total) {
        Invoice invoice = new Invoice();
        invoice.setBillingMonth(billingMonth);
        invoice.setInvoiceNo(invoiceNo + "-" + UUID.randomUUID().toString().substring(0, 6));
        invoice.setCustomerId(customer.getId());
        invoice.setIssuedDate(LocalDate.of(2026, 9, 30));
        invoice.setDueDate(LocalDate.of(2026, 10, 31));
        invoice.setSubtotal(total.multiply(new BigDecimal("100")).divide(new BigDecimal("110"), 0, java.math.RoundingMode.HALF_UP));
        invoice.setTax(total.subtract(invoice.getSubtotal()));
        invoice.setTotal(total);
        invoice.setTaxRate(new BigDecimal("0.100"));
        invoiceMapper.insert(invoice);
        return invoice;
    }
    private void createPayment(Long invoiceId, LocalDate paidDate, BigDecimal amount, BigDecimal fee) {
        InvoicePayment ip = new InvoicePayment();
        ip.setInvoiceId(invoiceId);
        ip.setPaidDate(paidDate);
        ip.setAmount(amount);
        ip.setFee(fee);
        invoicePaymentMapper.insert(ip);
    }

    /** 月次照合の2回目の取得（対象月に発生した未決済取引）。個別テストで上書きしない限り0件。 */
    private void expectNoUnsettledDeals() {
        mockServer.expect(org.springframework.test.web.client.ExpectedCount.between(0, 10),
                        requestTo(org.hamcrest.Matchers.containsString("status=unsettled")))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
    }
}
