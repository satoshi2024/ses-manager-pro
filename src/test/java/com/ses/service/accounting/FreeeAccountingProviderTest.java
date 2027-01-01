package com.ses.service.accounting;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.accounting.IntegrationTokensDto;
import com.ses.dto.accounting.canonical.*;
import com.ses.entity.IntegrationConnection;
import com.ses.service.accounting.provider.CsvAccountingExportProvider;
import com.ses.service.accounting.provider.FreeeAccountingProvider;
import com.ses.service.integration.IntegrationConnectionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@SpringBootTest
@ActiveProfiles("test")
class FreeeAccountingProviderTest {

    @Autowired
    private RestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private IntegrationConnectionService connectionService;

    @Autowired
    private FreeeAccountingProvider freeeProvider;

    @Autowired
    private CsvAccountingExportProvider csvProvider;

    @Autowired
    private Environment environment;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private MockRestServiceServer mockServer;
    private IntegrationConnection testConnection;

    @AfterEach
    void cleanupFixture() {
        jdbcTemplate.update("DELETE FROM t_integration_job_event WHERE job_id IN "
                + "(SELECT id FROM t_integration_job WHERE connection_id IN "
                + "(SELECT id FROM m_integration_connection WHERE tenant_id = 'test-tenant' "
                + "AND provider = 'freee' AND product = 'accounting'))");
        jdbcTemplate.update("DELETE FROM t_integration_job WHERE connection_id IN "
                + "(SELECT id FROM m_integration_connection WHERE tenant_id = 'test-tenant' "
                + "AND provider = 'freee' AND product = 'accounting')");
        jdbcTemplate.update("DELETE FROM m_external_mapping WHERE connection_id IN "
                + "(SELECT id FROM m_integration_connection WHERE tenant_id = 'test-tenant' "
                + "AND provider = 'freee' AND product = 'accounting')");
        jdbcTemplate.update("DELETE FROM m_integration_connection WHERE tenant_id = 'test-tenant' "
                + "AND provider = 'freee' AND product = 'accounting'");
    }

    @BeforeEach
    void setUp() {
        mockServer = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        // 月次照合の2回目（対象月に発生した未決済取引）。個別テストで上書きしない限り0件
        mockServer.expect(ExpectedCount.between(0, 10), requestTo(org.hamcrest.Matchers.containsString("status=unsettled")))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));

        testConnection = connectionService.getOrCreateConnection("test-tenant", 1L, "freee", "accounting");
        IntegrationTokensDto tokens = IntegrationTokensDto.builder()
                .accessToken("secret-token-abcdef123456")
                .refreshToken("secret-refresh-987654321")
                .tokenType("Bearer")
                .expiresIn(3600L)
                .build();
        connectionService.saveTokens(testConnection.getId(), tokens, 99999L, "テスト事業所", 1L);
        testConnection = connectionService.getById(testConnection.getId());
    }

    @Test
    @DisplayName("S15-P0-02: client-id/secret は freee.client-id 系に束縛され dummy 既定ではない")
    void clientCredentials_bindToYamlKeys_notDummyOauthDefaults() {
        String boundId = (String) ReflectionTestUtils.getField(freeeProvider, "clientId");
        String boundSecret = (String) ReflectionTestUtils.getField(freeeProvider, "clientSecret");
        assertThat(boundId).isNotEqualTo("dummy-client-id");
        assertThat(boundSecret).isNotEqualTo("dummy-client-secret");
        assertThat(boundId).isEqualTo(environment.getProperty("freee.client-id", ""));
        assertThat(boundSecret).isEqualTo(environment.getProperty("freee.client-secret", ""));
        assertThat(environment.getProperty("freee.oauth.client-id")).isNull();
    }

    @Test
    @DisplayName("200 OK: 売上取引送信成功と金額照合")
    void upsertSalesInvoice_success200() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(101L)
                .invoiceNo("INV-202608-001")
                .customerCode("CUST-001")
                .customerName("テスト顧客株式会社")
                .issueDate(LocalDate.of(2026, 8, 1))
                .dueDate(LocalDate.of(2026, 8, 31))
                .subtotal(new BigDecimal("1000000"))
                .tax(new BigDecimal("100000"))
                .total(new BigDecimal("1100000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("1100000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        String responseJson = "{\"deal\": {\"id\": 55555, \"company_id\": 99999, \"amount\": 1100000, \"status\": \"unsettled\"}}";

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Freee-Request-ID", "req-freee-uuid-001");

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer secret-token-abcdef123456"))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON).headers(headers));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getExternalId()).isEqualTo("55555");
        assertThat(result.getProviderRequestId()).isEqualTo("req-freee-uuid-001");
        assertThat(result.getResponseTotal()).isEqualByComparingTo("1100000");
    }

    @Test
    @DisplayName("2xx正常応答: deal IDの欠落・null・非正値・小数・不正文字列・範囲外はfail-closed")
    void upsertSalesInvoice_invalidDealIdInNormalResponse_failClosed() {
        List<String> responses = List.of(
                "{}",
                "{\"deal\":{\"amount\":500000}}",
                "{\"deal\":{\"id\":null,\"amount\":500000}}",
                "{\"deal\":{\"id\":0,\"amount\":500000}}",
                "{\"deal\":{\"id\":-1,\"amount\":500000}}",
                "{\"deal\":{\"id\":1.5,\"amount\":500000}}",
                "{\"deal\":{\"id\":\"not-a-number\",\"amount\":500000}}",
                "{\"deal\":{\"id\":9223372036854775808,\"amount\":500000}}"
        );

        for (int index = 0; index < responses.size(); index++) {
            mockServer.expect(ExpectedCount.once(), requestTo("https://api.freee.co.jp/api/1/deals"))
                    .andExpect(method(HttpMethod.POST))
                    .andRespond(withSuccess(responses.get(index), MediaType.APPLICATION_JSON));
        }

        for (int index = 0; index < responses.size(); index++) {
            CanonicalDealResult result = freeeProvider.upsertSalesInvoice(
                    testConnection, timeoutInvoice("INV-INVALID-DEAL-ID-" + index, 1000L + index));

            assertThat(result.isSuccess()).as("response index=%s", index).isFalse();
            assertThat(result.getExternalId()).as("response index=%s", index).isNull();
            assertThat(result.getErrorCode()).as("response index=%s", index).isEqualTo("INVALID_DEAL_ID");
        }

        mockServer.verify();
    }

    @Test
    @DisplayName("200 OK 金額不一致: 送信金額とfreee登録金額が不一致の場合はSUCCEEDEDにしない (design §4)")
    void upsertSalesInvoice_amountMismatch() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(102L)
                .invoiceNo("INV-202608-002")
                .customerCode("CUST-002")
                .total(new BigDecimal("1100000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("1100000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        // freee側の金額が 1,000,000 円で返ってきた場合（10万円の乖離）
        String responseJson = "{\"deal\": {\"id\": 55556, \"company_id\": 99999, \"amount\": 1000000, \"status\": \"unsettled\"}}";

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("AMOUNT_MISMATCH");
        assertThat(result.isRetryable()).isFalse();
        assertThat(result.getErrorMessageSafe()).isEqualTo("error.accounting.freeeAmountMismatch");
    }

    @Test
    @DisplayName("400 / 422 Validation Error: リトライ不可として分類されること (design §6.3)")
    void validationError_notRetryable() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(103L)
                .invoiceNo("INV-202608-003")
                .total(new BigDecimal("500000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("500000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        String errorJson = "{\"errors\": [{\"type\": \"validation\", \"messages\": [\"勘定科目IDが存在しません\"]}]}";
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Freee-Request-ID", "req-err-422");

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY)
                        .body(errorJson)
                        .contentType(MediaType.APPLICATION_JSON)
                        .headers(headers));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("VALIDATION_ERROR");
        assertThat(result.isRetryable()).isFalse();
        assertThat(result.getProviderRequestId()).isEqualTo("req-err-422");
    }

    @Test
    @DisplayName("401 Unauthorized: リフレッシュ失敗時に UNAUTHORIZED / retryable=false として分類されること")
    void unauthorized401_retryable() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(104L)
                .invoiceNo("INV-202608-004")
                .total(new BigDecimal("300000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("300000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                        .body("{\"message\": \"OAuth token is expired\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        mockServer.expect(requestTo("https://accounts.secure.freee.co.jp/public_api/token"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                        .body("{\"error\": \"invalid_grant\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("UNAUTHORIZED");
        assertThat(result.isRetryable()).isFalse();
    }

    @Test
    @DisplayName("#1711: 初めての403は利用制限の可能性として待ち、待った後も403なら権限・プラン誤りで失敗すること")
    void planLimitation403_notRetryable() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(105L)
                .invoiceNo("INV-202608-005")
                .total(new BigDecimal("200000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("200000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN)
                        .body("{\"message\": \"Deal API requires Professional plan\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        // 初めての403: 利用制限の可能性として約10分待って自動再試行する。接続の送信も止まる
        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("RATE_LIMIT_SUSPECTED");
        assertThat(result.isRetryable()).isTrue();
        assertThat(result.getRetryAfterSeconds()).isEqualTo(600);
        assertThat(result.getErrorMessageSafe()).isEqualTo("error.accounting.freeeRateLimitSuspected");
        assertThat(connectionService.sendSuspendedUntil(testConnection.getId())).isNotNull();

        // 約10分待った後の試行でも403: 権限・プラン誤りとして失敗し、案内を出す
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)),
                testConnection.getId());
        mockServer.verify();
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN)
                        .body("{\"message\": \"Deal API requires Professional plan\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        CanonicalDealResult confirmed = freeeProvider.upsertSalesInvoice(testConnection, invoice);
        assertThat(confirmed.isSuccess()).isFalse();
        assertThat(confirmed.getErrorCode()).isEqualTo("PLAN_LIMITATION");
        assertThat(confirmed.isRetryable()).isFalse();
        assertThat(confirmed.getErrorMessageSafe()).isEqualTo("error.accounting.freeeForbidden");
    }

    @Test
    @DisplayName("429 Too Many Requests: Retry-After秒数を取得しリトライ可能として分類されること")
    void rateLimited429_retryableWithBackoff() {
        CanonicalPurchaseDeal purchase = CanonicalPurchaseDeal.builder()
                .bpPaymentId(201L)
                .amount(new BigDecimal("800000"))
                .taxCode("136")
                .build();

        HttpHeaders headers = new HttpHeaders();
        headers.set("Retry-After", "45");
        headers.set("X-Freee-Request-ID", "req-rate-limit-429");

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                        .headers(headers)
                        .body("{\"message\": \"Too Many Requests\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertPurchaseDeal(testConnection, purchase);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("RATE_LIMITED");
        assertThat(result.isRetryable()).isTrue();
        assertThat(result.getRetryAfterSeconds()).isEqualTo(45);
        assertThat(result.getProviderRequestId()).isEqualTo("req-rate-limit-429");
        // #1716: この接続の送信がRetry-Afterの間止まる
        assertThat(connectionService.sendSuspendedUntil(testConnection.getId()))
                .isAfter(java.time.LocalDateTime.now().plusSeconds(30));
    }

    @Test
    @DisplayName("取引先は照合済みマッピングのfreee取引先IDを partner_id で送り、内部コードを partner_code で送らない")
    void upsertSalesInvoice_sendsMappedPartnerId_notInternalCode() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(102L)
                .invoiceNo("INV-202608-002")
                .customerCode("CUST-2018")
                .partnerExternalId("778899")
                .issueDate(LocalDate.of(2026, 8, 1))
                .total(new BigDecimal("1100000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("1100000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.partner_id").value(778899))
                .andExpect(jsonPath("$.partner_code").doesNotExist())
                .andExpect(jsonPath("$.details[0].account_item_id").value(4001))
                .andExpect(jsonPath("$.details[0].tax_code").value(129))
                .andRespond(withSuccess("{\"deal\": {\"id\": 55556, \"company_id\": 99999, \"amount\": 1100000}}",
                        MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
    }

    @Test
    @DisplayName("int範囲を超えるfreee勘定科目ID・取引先IDも欠落させずに送る")
    void upsertSalesInvoice_keepsIdsBeyondIntRange() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(104L)
                .invoiceNo("INV-202608-004")
                .customerCode("CUST-2020")
                .partnerExternalId("3000000002")
                .issueDate(LocalDate.of(2026, 8, 1))
                .total(new BigDecimal("110000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("110000"))
                        .accountItemCode("3000000001").taxCode("129").build()))
                .build();

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(jsonPath("$.partner_id").value(3000000002L))
                .andExpect(jsonPath("$.details[0].account_item_id").value(3000000001L))
                .andRespond(withSuccess("{\"deal\": {\"id\": 55558, \"company_id\": 99999, \"amount\": 110000}}",
                        MediaType.APPLICATION_JSON));

        assertThat(freeeProvider.upsertSalesInvoice(testConnection, invoice).isSuccess()).isTrue();
        mockServer.verify();
    }

    @Test
    @DisplayName("BP仕入もBP_PARTNERマッピングのfreee取引先IDを partner_id で送る")
    void upsertPurchaseDeal_sendsMappedPartnerId() {
        CanonicalPurchaseDeal purchase = CanonicalPurchaseDeal.builder()
                .bpPaymentId(203L)
                .bpCompanyCode("BP-7")
                .partnerExternalId("665544")
                .issueDate(LocalDate.of(2026, 8, 31))
                .amount(new BigDecimal("330000"))
                .taxCode("136")
                .build();

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(jsonPath("$.partner_id").value(665544))
                .andExpect(jsonPath("$.partner_code").doesNotExist())
                .andRespond(withSuccess("{\"deal\": {\"id\": 66001, \"company_id\": 99999, \"amount\": 330000}}",
                        MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertPurchaseDeal(testConnection, purchase);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
    }

    @Test
    @DisplayName("要員経費は取引先を送らない（要員コードを取引先コードとして送るとfreeeが400を返す）")
    void upsertExpenseDeal_sendsNoPartner() {
        CanonicalExpenseDeal expense = CanonicalExpenseDeal.builder()
                .expenseId(302L)
                .expenseNo("EX-302")
                .engineerCode("ENG-15")
                .expenseDate(LocalDate.of(2026, 8, 10))
                .amount(new BigDecimal("15000"))
                .taxCode("136")
                .build();

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(jsonPath("$.partner_id").doesNotExist())
                .andExpect(jsonPath("$.partner_code").doesNotExist())
                .andExpect(jsonPath("$.ref_number").value("EX-302"))
                .andRespond(withSuccess("{\"deal\": {\"id\": 77001, \"company_id\": 99999, \"amount\": 15000}}",
                        MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertExpenseDeal(testConnection, expense);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
    }

    @Test
    @DisplayName("partnerExternalId導入前に登録されたjob（旧snapshot）は従来どおり取引先コードで送る")
    void upsertSalesInvoice_legacySnapshot_keepsPartnerCode() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(103L)
                .invoiceNo("INV-202608-003")
                .customerCode("CUST-2019")
                .issueDate(LocalDate.of(2026, 8, 1))
                .total(new BigDecimal("550000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("550000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(jsonPath("$.partner_code").value("CUST-2019"))
                .andExpect(jsonPath("$.partner_id").doesNotExist())
                .andRespond(withSuccess("{\"deal\": {\"id\": 55557, \"company_id\": 99999, \"amount\": 550000}}",
                        MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
    }

    @Test
    @DisplayName("FR-09: 入金は売上取引ではなく口座の入金明細(wallet_txns)から取得し、摘要を振込名義にする")
    void fetchBankDeposits_readsBankIncomeWalletTxns() {
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/wallet_txns?company_id=99999"
                        + "&walletable_type=bank_account&entry_side=income"
                        + "&start_date=2026-11-01&end_date=2026-11-30&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer secret-token-abcdef123456"))
                .andRespond(withSuccess("{\"wallet_txns\":["
                        + "{\"id\":501,\"date\":\"2026-11-10\",\"amount\":1100000,\"entry_side\":\"income\",\"description\":\"ﾌﾘｺﾐ ﾃｽﾄｼｮｳｼﾞ\"},"
                        + "{\"id\":502,\"date\":\"2026-11-12\",\"amount\":330000,\"entry_side\":\"income\"},"
                        + "{\"date\":\"2026-11-13\",\"amount\":1}"
                        + "]}", MediaType.APPLICATION_JSON));

        List<com.ses.dto.reconciliation.BankDepositDto> deposits = freeeProvider.fetchBankDeposits(
                testConnection, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30));

        mockServer.verify();
        assertThat(deposits).hasSize(2); // idの無い明細は消込対象にしない
        assertThat(deposits.get(0).getFreeeDepositId()).isEqualTo("501");
        assertThat(deposits.get(0).getDepositDate()).isEqualTo(LocalDate.of(2026, 11, 10));
        assertThat(deposits.get(0).getAmount()).isEqualByComparingTo("1100000");
        assertThat(deposits.get(0).getPayerName()).isEqualTo("ﾌﾘｺﾐ ﾃｽﾄｼｮｳｼﾞ");
        assertThat(deposits.get(1).getPayerName()).isEmpty();
    }

    @Test
    @DisplayName("FR-09: 取得失敗は部分結果で消込を進めず、502で止める")
    void fetchBankDeposits_failureStopsWithoutPartialResult() {
        mockServer.expect(requestTo(org.hamcrest.Matchers.startsWith("https://api.freee.co.jp/api/1/wallet_txns?")))
                .andRespond(withServerError());

        com.ses.common.exception.BusinessException ex = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> freeeProvider.fetchBankDeposits(testConnection, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)));
        assertThat(ex.getCode()).isEqualTo(502);
        assertThat(ex.getMessage()).isEqualTo("error.reconciliation.fetchFailed");
    }

    @Test
    @DisplayName("500 Server Error: リトライ可能として分類されること")
    void serverError500_retryable() {
        CanonicalExpenseDeal expense = CanonicalExpenseDeal.builder()
                .expenseRequestId(301L)
                .expenseNo("EX-301")
                .amount(new BigDecimal("15000"))
                .taxCode("136")
                .build();

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andRespond(withServerError()
                        .body("{\"message\": \"Internal Server Error\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertExpenseDeal(testConnection, expense);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("SERVER_ERROR");
        assertThat(result.isRetryable()).isTrue();
    }

    @Test
    @DisplayName("秘密情報の非ログ出力検証 (Secret Log Capture Test)")
    void secretLogCapture_tokenNeverLogged() {
        Logger logger = (Logger) LoggerFactory.getLogger(FreeeAccountingProvider.class);
        ListAppender<ILoggingEvent> listAppender = new ListAppender<>();
        listAppender.start();
        logger.addAppender(listAppender);

        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(999L)
                .invoiceNo("INV-SECRET-TEST")
                .customerCode("CUST-999")
                .total(new BigDecimal("50000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("50000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andRespond(withSuccess("{\"deal\": {\"id\": 99999, \"amount\": 50000}}", MediaType.APPLICATION_JSON));

        freeeProvider.upsertSalesInvoice(testConnection, invoice);

        // ログイベントを検査
        for (ILoggingEvent event : listAppender.list) {
            String msg = event.getFormattedMessage();
            assertThat(msg).doesNotContain("secret-token-abcdef123456");
            assertThat(msg).doesNotContain("secret-refresh-987654321");
            assertThat(msg).doesNotContain("Bearer");
        }

        logger.detachAppender(listAppender);
    }

    @Test
    @DisplayName("CSVフォールバック: 同一Canonical DTOから正常に出力され、数式注入対策・正常負数が正しく処理されること")
    void csvExport_identicalDtoAndFormulaInjection() {
        CanonicalSalesInvoice inv1 = CanonicalSalesInvoice.builder()
                .invoiceId(501L)
                .invoiceNo("INV-202608-501")
                .customerCode("CUST-001")
                .customerName("通常企業")
                .issueDate(LocalDate.of(2026, 8, 1))
                .dueDate(LocalDate.of(2026, 8, 31))
                .total(new BigDecimal("1500000"))
                .remarks("通常請求")
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("1500000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        // 正常な負数 (値引き・マイナス調整)
        CanonicalSalesInvoice inv2 = CanonicalSalesInvoice.builder()
                .invoiceId(502L)
                .invoiceNo("INV-202608-502")
                .customerCode("CUST-002")
                .customerName("値引き顧客")
                .issueDate(LocalDate.of(2026, 8, 1))
                .dueDate(LocalDate.of(2026, 8, 31))
                .total(new BigDecimal("-50000"))
                .remarks("相殺調整")
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("-50000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        // 数式インジェクション攻撃 (先頭 =, +, -, @)
        CanonicalSalesInvoice inv3 = CanonicalSalesInvoice.builder()
                .invoiceId(503L)
                .invoiceNo("=CMD|' /C calc'!A0")
                .customerCode("@CUST-EVIL")
                .customerName("+悪意のある社名")
                .issueDate(LocalDate.of(2026, 8, 1))
                .dueDate(LocalDate.of(2026, 8, 31))
                .total(new BigDecimal("100000"))
                .remarks("-DANGEROUS")
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("100000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        String csv = csvProvider.exportSalesInvoicesCsv(List.of(inv1, inv2, inv3));
        assertThat(csv).contains("INV-202608-501,2026-08-01,2026-08-31,CUST-001,通常企業,売上高,課税売上10%,1500000,通常請求");
        // 正常負数は文字列化やエスケープされずそのまま数値として出力
        assertThat(csv).contains("-50000");
        // 攻撃文字列はタブエスケープされていること
        assertThat(csv).contains("\t=CMD|' /C calc'!A0");
        assertThat(csv).contains("\t@CUST-EVIL");
        assertThat(csv).contains("\t+悪意のある社名");
        assertThat(csv).contains("\t-DANGEROUS");
    }

    @Test
    @DisplayName("401 Unauthorized: トークン強制リフレッシュ後に1回だけ自動リプレイされ成功すること")
    void unauthorized401_refreshAndReplaySuccess() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(777L)
                .invoiceNo("INV-401-TEST")
                .total(new BigDecimal("200000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("200000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        // 1回目のリクエストは 401 を返す
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("{\"message\": \"Invalid token\"}").contentType(MediaType.APPLICATION_JSON));

        // トークンリフレッシュリクエスト
        mockServer.expect(requestTo("https://accounts.secure.freee.co.jp/public_api/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\": \"new-access-token-999\", \"refresh_token\": \"new-refresh-999\", \"expires_in\": 3600}", MediaType.APPLICATION_JSON));

        // 2回目のリプレイリクエストは新トークンで 200 OK
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer new-access-token-999"))
                .andRespond(withSuccess("{\"deal\": {\"id\": 88888, \"amount\": 200000}}", MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getExternalId()).isEqualTo("88888");
    }

    @Test
    @DisplayName("PII / 機密情報サニタイズ: 400/422 エラー本文のメール、Bearerトークン、電話番号が除外されること")
    void sanitizeErrorResponse_redactsSensitiveData() {
        String rawBody = "{\"errors\": [{\"messages\": [\"Bearer secret_token_xyz123 は無効です。担当者 user@example.com (03-1234-5678) へご連絡ください\"]}]}";
        String sanitized = freeeProvider.sanitizeErrorResponse(rawBody);

        assertThat(sanitized).doesNotContain("secret_token_xyz123");
        assertThat(sanitized).doesNotContain("user@example.com");
        assertThat(sanitized).doesNotContain("03-1234-5678");
        assertThat(sanitized).contains("[REDACTED]");
    }

    @Test
    @DisplayName("verifyMaster: 外部マスタの存在確認 (200 OK -> true, 404 -> false)")
    void verifyMaster_masterExistenceCheck() {
        // 存在する取引先 (200 OK)
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/partners/101?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"partner\": {\"id\": 101, \"name\": \"取引先A\"}}", MediaType.APPLICATION_JSON));

        // 存在しない取引先 (404 Not Found)
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/partners/999?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        boolean exists = freeeProvider.verifyMaster(testConnection, "CUSTOMER_PARTNER", "101", "CUST-001");
        assertThat(exists).isTrue();

        boolean notExists = freeeProvider.verifyMaster(testConnection, "CUSTOMER_PARTNER", "999", "CUST-999");
        assertThat(notExists).isFalse();

        mockServer.verify();
    }

    @Test
    @DisplayName("listMasters: 勘定科目・取引先・税区分を名前付きで一覧する (#1177)")
    void listMasters_returnsNamedOptions() {
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/account_items?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"account_items\": [{\"id\": 201, \"name\": \"売上高\", \"name_ja\": \"別名\"},"
                        + " {\"id\": 202, \"name\": \"外注費\"}]}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/partners?company_id=99999&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"partners\": [{\"id\": 101, \"name\": \"取引先A\", \"code\": \"A001\"}]}",
                        MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/taxes/companies/99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"taxes\": ["
                                + "{\"code\": 129, \"name\": \"sales_with_tax_10\", \"name_ja\": \"課対売上10%\"},"
                                + "{\"code\": 2, \"name\": \"not_applicable\"}]}",
                        MediaType.APPLICATION_JSON));

        assertThat(freeeProvider.listMasters(testConnection, "ACCOUNT_SALES"))
                .extracting(AccountingProvider.ExternalMasterOption::externalId,
                        AccountingProvider.ExternalMasterOption::name)
                .containsExactly(org.assertj.core.api.Assertions.tuple("201", "売上高"),
                        org.assertj.core.api.Assertions.tuple("202", "外注費"));
        assertThat(freeeProvider.listMasters(testConnection, "CUSTOMER_PARTNER"))
                .singleElement()
                .satisfies(o -> {
                    assertThat(o.externalId()).isEqualTo("101");
                    assertThat(o.name()).isEqualTo("取引先A");
                });
        // #1605: 税区分は日本語名称 name_ja を優先し、無い場合のみ name へ倒す
        assertThat(freeeProvider.listMasters(testConnection, "TAX_SALES_10"))
                .extracting(AccountingProvider.ExternalMasterOption::externalId,
                        AccountingProvider.ExternalMasterOption::name)
                .containsExactly(org.assertj.core.api.Assertions.tuple("129", "課対売上10%"),
                        org.assertj.core.api.Assertions.tuple("2", "not_applicable"));
        // 未知種別は通信せず空（画面は手入力へ倒す）
        assertThat(freeeProvider.listMasters(testConnection, "CUSTOMER")).isEmpty();
        mockServer.verify();
    }

    @Test
    @DisplayName("タイムアウト未知結果照合: ページネーションにより次ページで作成済み取引を検知すること (R4-T02)")
    void unknownOutcome_verifyDealCreatedByRefNumber_pagination() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(888L)
                .invoiceNo("INV-PAGINATION-TEST")
                .total(new BigDecimal("500000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("500000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        // 1. POST /api/1/deals が SocketTimeoutException (タイムアウト) で失敗
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(request -> {
                    throw new org.springframework.web.client.ResourceAccessException("Read timed out", new java.net.SocketTimeoutException("Read timed out"));
                });

        // 2. verifyDealCreatedByRefNumber: Page 0 (offset=0, limit=100) -> 該当なし (100件のダミー)
        StringBuilder page0Deals = new StringBuilder("{\"deals\": [");
        for (int i = 0; i < 100; i++) {
            if (i > 0) page0Deals.append(",");
            page0Deals.append("{\"id\": ").append(1000 + i).append(", \"ref_number\": \"OTHER-").append(i)
                    .append("\", \"amount\": 10000, \"company_id\": 99999}");
        }
        page0Deals.append("]}");

        mockServer.expect(requestTo(timeoutScan(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(page0Deals.toString(), MediaType.APPLICATION_JSON));

        // 3. verifyDealCreatedByRefNumber: Page 1 (offset=100, limit=100) -> 対象 refNumber 発見！
        String page1Deals = "{\"deals\": [{\"id\": 998877, \"ref_number\": \"INV-PAGINATION-TEST\", \"amount\": 500000, \"company_id\": 99999}]}";
        mockServer.expect(requestTo(timeoutScan(100)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(page1Deals, MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getExternalId()).isEqualTo("998877");
        assertThat(result.getErrorMessageSafe()).contains("タイムアウト後に外部照合により取引作成を確認");
    }

    @Test
    @DisplayName("タイムアウト未知結果照合: 取引ID欠落行は金額・法人一致でも成功扱いにしない")
    void unknownOutcome_missingDealId_failClosed() {
        CanonicalSalesInvoice invoice = timeoutInvoice("INV-MISSING-DEAL-ID", 899L);
        expectDealCreateTimeout();
        mockServer.expect(requestTo(timeoutScan(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        "{\"deals\": [{\"ref_number\": \"INV-MISSING-DEAL-ID\", "
                                + "\"amount\": 500000, \"company_id\": 99999}]}",
                        MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isTrue();
    }

    @Test
    @DisplayName("タイムアウト未知結果照合: 小数の取引IDは金額・法人一致でも成功扱いにしない")
    void unknownOutcome_fractionalDealId_failClosed() {
        CanonicalSalesInvoice invoice = timeoutInvoice("INV-FRACTIONAL-DEAL-ID", 900L);
        expectDealCreateTimeout();
        mockServer.expect(requestTo(timeoutScan(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        "{\"deals\": [{\"id\": 1.5, \"ref_number\": \"INV-FRACTIONAL-DEAL-ID\", "
                                + "\"amount\": 500000, \"company_id\": 99999}]}",
                        MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isTrue();
    }

    @Test
    @DisplayName("タイムアウト未知結果照合: 50ページfull・完全一致なしはpage-cap fail-closed")
    void unknownOutcome_pageCap50Full_noExactMatch_failClosed() {
        CanonicalSalesInvoice invoice = timeoutInvoice("INV-PAGECAP-NONE", 894L);
        expectDealCreateTimeout();
        expectFullDealPages("INV-PAGECAP-NONE", 0);

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isTrue();
    }

    @Test
    @DisplayName("タイムアウト未知結果照合: 50ページfull・完全一致1件でもpage-cap未確定")
    void unknownOutcome_pageCap50Full_oneExactMatch_failClosed() {
        CanonicalSalesInvoice invoice = timeoutInvoice("INV-PAGECAP-ONE", 895L);
        expectDealCreateTimeout();
        expectFullDealPages("INV-PAGECAP-ONE", 1);

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isTrue();
    }

    @Test
    @DisplayName("タイムアウト未知結果照合: 50ページfull・完全一致複数件はpage-cap fail-closed")
    void unknownOutcome_pageCap50Full_multipleExactMatches_failClosed() {
        CanonicalSalesInvoice invoice = timeoutInvoice("INV-PAGECAP-MULTI", 896L);
        expectDealCreateTimeout();
        expectFullDealPages("INV-PAGECAP-MULTI", 2);

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isTrue();
    }

    @Test
    @DisplayName("タイムアウト未知結果照合: 50ページ目short・完全一致1件は照合成功")
    void unknownOutcome_page50Short_oneExactMatch_succeeds() {
        CanonicalSalesInvoice invoice = timeoutInvoice("INV-PAGECAP-SHORT", 897L);
        expectDealCreateTimeout();
        expectFullDealPagesExceptLast("INV-PAGECAP-SHORT");
        mockServer.expect(requestTo(timeoutScan(4900)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 799999, \"ref_number\": \"INV-PAGECAP-SHORT\", \"amount\": 500000, \"company_id\": 99999}]}",
                        MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getExternalId()).isEqualTo("799999");
    }

    @Test
    @DisplayName("タイムアウト未知結果照合: 走査途中のAPI障害はretryable fail-closed")
    void unknownOutcome_midPaginationApiFailure_failClosed() {
        CanonicalSalesInvoice invoice = timeoutInvoice("INV-PAGECAP-ERROR", 898L);
        expectDealCreateTimeout();
        mockServer.expect(requestTo(timeoutScan(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(fullDealPage("INV-PAGECAP-ERROR", 0, 0), MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo(timeoutScan(100)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(request -> {
                    throw new org.springframework.web.client.ResourceAccessException(
                            "Read timed out", new java.net.SocketTimeoutException("Read timed out"));
                });

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isTrue();
    }

    /**
     * タイムアウト後照合の走査URL。取引先も発生日も無い売上は、送信時の発生日（当日）と収支区分で絞る
     * （作成時の事前確認と同じ範囲）。当日は実行時刻で変わるため日付は形式で照合し、開始日と終了日が同じことだけを検査する
     * （0時をまたいで実行しても失敗しない）。
     */
    private static org.hamcrest.Matcher<String> timeoutScan(int offset) {
        return org.hamcrest.Matchers.matchesPattern(
                java.util.regex.Pattern.quote("https://api.freee.co.jp/api/1/deals?company_id=99999&type=income&start_issue_date=")
                        + "(\\d{4}-\\d{2}-\\d{2})&end_issue_date=\\1"
                        + java.util.regex.Pattern.quote("&limit=100&offset=" + offset));
    }

    private CanonicalSalesInvoice timeoutInvoice(String invoiceNo, long invoiceId) {
        return CanonicalSalesInvoice.builder()
                .invoiceId(invoiceId)
                .invoiceNo(invoiceNo)
                .total(new BigDecimal("500000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("500000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();
    }

    private void expectDealCreateTimeout() {
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(request -> {
                    throw new org.springframework.web.client.ResourceAccessException(
                            "Read timed out", new java.net.SocketTimeoutException("Read timed out"));
                });
    }

    private void expectFullDealPages(String refNumber, int exactMatchCount) {
        for (int page = 0; page < 50; page++) {
            String body = fullDealPage(refNumber, page, exactMatchCount);
            mockServer.expect(ExpectedCount.once(), requestTo(
                            timeoutScan(page * 100)))
                    .andExpect(method(HttpMethod.GET))
                    .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        }
    }

    private void expectFullDealPagesExceptLast(String refNumber) {
        for (int page = 0; page < 49; page++) {
            mockServer.expect(ExpectedCount.once(), requestTo(
                            timeoutScan(page * 100)))
                    .andExpect(method(HttpMethod.GET))
                    .andRespond(withSuccess(fullDealPage(refNumber, page, 0), MediaType.APPLICATION_JSON));
        }
    }

    private String fullDealPage(String refNumber, int page, int exactMatchCount) {
        StringBuilder deals = new StringBuilder("{\"deals\": [");
        int matchStart = 1000 + (page * 100);
        for (int i = 0; i < 100; i++) {
            if (i > 0) {
                deals.append(',');
            }
            boolean exact = page == 49 && i >= 100 - exactMatchCount;
            deals.append("{\"id\": ").append(matchStart + i)
                    .append(", \"ref_number\": \"")
                    .append(exact ? refNumber : "OTHER-").append(exact ? "" : page + "-" + i)
                    .append("\", \"amount\": 500000, \"company_id\": 99999}");
        }
        return deals.append("]}").toString();
    }

    @Test
    @DisplayName("入金母集団: 複数月前dealでも当月payment dateを取得し、issue dateで除外しない")
    void fetchPayments_paymentDateBased_includesMultiMonthOldDeals() {
        String deals = "{\"deals\": ["
                + "{\"id\": 81001, \"issue_date\": \"2026-07-31\", \"amount\": 100000, \"status\": \"settled\", "
                + "\"payments\": [{\"id\": 91001, \"date\": \"2026-08-01\", \"amount\": 100000}]} ,"
                + "{\"id\": 81002, \"issue_date\": \"2026-06-15\", \"amount\": 200000, \"status\": \"settled\", "
                + "\"payments\": [{\"id\": 91002, \"date\": \"2026-08-15\", \"amount\": 200000}]} ,"
                + "{\"id\": 81003, \"issue_date\": \"2026-05-01\", \"amount\": 300000, \"status\": \"settled\", "
                + "\"payments\": [{\"id\": 91003, \"date\": \"2026-08-31\", \"amount\": 300000}]} ,"
                + "{\"id\": 81004, \"issue_date\": \"2026-05-01\", \"amount\": 400000, \"status\": \"settled\", "
                + "\"payments\": [{\"id\": 91004, \"date\": \"2026-07-31\", \"amount\": 400000}]}"
                + "]}";

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99999&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(deals, MediaType.APPLICATION_JSON));

        com.ses.dto.accounting.PaymentFetchResult result = freeeProvider.fetchPayments(
                testConnection, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31));

        mockServer.verify();
        assertThat(result.isFetchFailed()).isFalse();
        assertThat(result.getDeals()).isEmpty();
        assertThat(result.getPayments()).extracting(CanonicalPaymentSync::getPaymentId)
                .containsExactlyInAnyOrder("91001", "91002", "91003");
        assertThat(result.getPayments()).extracting(CanonicalPaymentSync::getPaymentDate)
                .containsExactlyInAnyOrder(LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 15), LocalDate.of(2026, 8, 31));
    }

    @Test
    @DisplayName("入金母集団: 50ページ上限到達はpaymentを返しつつpage-cap fail-closed情報を返す")
    void fetchPayments_pageCap50Pages_setsFailClosedSignal() {
        for (int page = 0; page < 50; page++) {
            StringBuilder deals = new StringBuilder("{\"deals\": [");
            for (int i = 0; i < 100; i++) {
                if (i > 0) {
                    deals.append(',');
                }
                int id = 82000 + (page * 100) + i;
                deals.append("{\"id\": ").append(id)
                        .append(", \"issue_date\": \"2026-05-01\", \"amount\": 1000, \"status\": \"settled\"");
                if (page == 49 && i == 99) {
                    deals.append(", \"payments\": [{\"id\": 92099, \"date\": \"2026-08-31\", \"amount\": 1000}]");
                }
                deals.append('}');
            }
            deals.append("]}");
            mockServer.expect(ExpectedCount.once(), requestTo(
                            "https://api.freee.co.jp/api/1/deals?company_id=99999&status=settled&limit=100&offset=" + (page * 100)))
                    .andExpect(method(HttpMethod.GET))
                    .andRespond(withSuccess(deals.toString(), MediaType.APPLICATION_JSON));
        }

        com.ses.dto.accounting.PaymentFetchResult result = freeeProvider.fetchPayments(
                testConnection, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31));

        mockServer.verify();
        assertThat(result.isFetchFailed()).isFalse();
        assertThat(result.isPageCapReached()).isTrue();
        assertThat(result.getPayments()).extracting(CanonicalPaymentSync::getPaymentId).containsExactly("92099");
    }

    @Test
    @DisplayName("全10種別マッピング照合・数値 Tax Code・未知種別 Fail-Closed 検証 (R4-T03)")
    void verifyMaster_all10Types_contractFixtures_andFailClosed() throws Exception {
        String partnerJson = org.springframework.util.StreamUtils.copyToString(
                getClass().getResourceAsStream("/fixtures/accounting/freee/partners_200.json"), java.nio.charset.StandardCharsets.UTF_8);
        String accountItemsJson = org.springframework.util.StreamUtils.copyToString(
                getClass().getResourceAsStream("/fixtures/accounting/freee/account_items_200.json"), java.nio.charset.StandardCharsets.UTF_8);
        String taxesJson = org.springframework.util.StreamUtils.copyToString(
                getClass().getResourceAsStream("/fixtures/accounting/freee/taxes_companies_200.json"), java.nio.charset.StandardCharsets.UTF_8);
        String sectionsJson = org.springframework.util.StreamUtils.copyToString(
                getClass().getResourceAsStream("/fixtures/accounting/freee/sections_200.json"), java.nio.charset.StandardCharsets.UTF_8);

        // 1. CUSTOMER_PARTNER (101) -> true
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/partners/101?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(partnerJson, MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.verifyMaster(testConnection, "CUSTOMER_PARTNER", "101", "CUST-001")).isTrue();
        mockServer.verify();

        // 2. BP_PARTNER (101) -> true
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/partners/101?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(partnerJson, MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.verifyMaster(testConnection, "BP_PARTNER", "101", "BP-001")).isTrue();
        mockServer.verify();

        // 3. ACCOUNT_SALES (201) -> true
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/account_items?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(accountItemsJson, MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.verifyMaster(testConnection, "ACCOUNT_SALES", "201", "URIA")).isTrue();
        mockServer.verify();

        // 4. ACCOUNT_PURCHASE (202) -> true
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/account_items?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(accountItemsJson, MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.verifyMaster(testConnection, "ACCOUNT_PURCHASE", "202", "GAICHU")).isTrue();
        mockServer.verify();

        // 5. ACCOUNT_EXPENSE (203) -> true
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/account_items?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(accountItemsJson, MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.verifyMaster(testConnection, "ACCOUNT_EXPENSE", "203", "RYOHI")).isTrue();
        mockServer.verify();

        // 6. TAX_SALES_10 (129: 課対売上10%の数値 tax_code、#1565実測) -> true
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/taxes/companies/99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(taxesJson, MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.verifyMaster(testConnection, "TAX_SALES_10", "129", "TAX_10")).isTrue();
        mockServer.verify();

        // 7. TAX_PURCHASE_10 (136: 課対仕入10%の数値 tax_code、#1565実測) -> true
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/taxes/companies/99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(taxesJson, MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.verifyMaster(testConnection, "TAX_PURCHASE_10", "136", "TAX_PURCHASE_10")).isTrue();
        mockServer.verify();

        // 7b. 経過措置の種別は、割合・税率が合う仕入の区分だけ通す（#1610、freee公開の税区分コード）
        String transitional = """
                {"taxes":[
                {"code":136,"name":"purchase_with_tax_10","name_ja":"課対仕入10%"},
                {"code":189,"name":"purchase_with_tax_10_exempt_80","name_ja":"課対仕入（控80） 10%"},
                {"code":232,"name":"purchase_with_tax_8_exempt_70","name_ja":"課対仕入（控70） 8%"},
                {"code":234,"name":"purchase_with_tax_10_exempt_70","name_ja":"課対仕入（控70） 10%"},
                {"code":246,"name":"return_of_purchase_with_tax_10_exempt_70","name_ja":"課対仕返（控70） 10%"}]}""";
        for (String[] c : new String[][]{{"234", "true"}, {"136", "false"}, {"189", "false"}, {"232", "false"}, {"246", "false"}}) {
            mockServer.reset();
            mockServer.expect(requestTo("https://api.freee.co.jp/api/1/taxes/companies/99999"))
                    .andRespond(withSuccess(transitional, MediaType.APPLICATION_JSON));
            assertThat(freeeProvider.verifyMaster(testConnection, "TAX_PURCHASE_10_T70", c[0], "TAX_PURCHASE_10_T70"))
                    .as(c[0]).isEqualTo(Boolean.parseBoolean(c[1]));
        }

        // 8. TAX_EXPENSE_10 (136: 課対仕入10%の数値 tax_code、#1565実測) -> true
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/taxes/companies/99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(taxesJson, MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.verifyMaster(testConnection, "TAX_EXPENSE_10", "136", "TAX_EXPENSE_10")).isTrue();
        mockServer.verify();

        // 9. SECTION (301) -> true
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/sections?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(sectionsJson, MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.verifyMaster(testConnection, "SECTION", "301", "SEC-01")).isTrue();
        mockServer.verify();

        // 10. COST_CENTER (302: G4 SECTIONへ写像) -> true
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/sections?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(sectionsJson, MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.verifyMaster(testConnection, "COST_CENTER", "302", "CC-02")).isTrue();
        mockServer.verify();

        // 11. 未知種別 -> Fail-Closed (false, HTTP 呼ばず即時拒否)
        assertThat(freeeProvider.verifyMaster(testConnection, "UNKNOWN_CUSTOM_TYPE", "999", "CODE")).isFalse();

        // 12. 一覧 200 だが ID 不存在 -> false
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/sections?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(sectionsJson, MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.verifyMaster(testConnection, "SECTION", "999999", "NOT_EXIST")).isFalse();
        mockServer.verify();
    }

    @Test
    @DisplayName("タイムアウト未知結果照合: ref_number一致でも金額・company_id不一致時はfail-closed (R1-P1-03)")
    void unknownOutcome_strictMatch_failClosedOnAmountOrCompanyMismatch() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(889L)
                .invoiceNo("INV-STRICT-TEST")
                .total(new BigDecimal("500000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("500000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        // 1. POST がタイムアウト
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(request -> {
                    throw new org.springframework.web.client.ResourceAccessException("Read timed out", new java.net.SocketTimeoutException("Read timed out"));
                });

        // 2. 照合ページ0: ref_number は一致するが amount が不一致
        String page0Deals = "{\"deals\": [{\"id\": 555111, \"ref_number\": \"INV-STRICT-TEST\", \"amount\": 499999, \"company_id\": 99999}]}";
        mockServer.expect(requestTo(timeoutScan(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(page0Deals, MediaType.APPLICATION_JSON));

        CanonicalDealResult amountMismatch = freeeProvider.upsertSalesInvoice(testConnection, invoice);
        assertThat(amountMismatch.isSuccess()).isFalse();
        assertThat(amountMismatch.isRetryable()).isTrue();

        // 3. company_id 不一致 (別事業所の取引) も fail-closed
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(request -> {
                    throw new org.springframework.web.client.ResourceAccessException("Read timed out", new java.net.SocketTimeoutException("Read timed out"));
                });
        String page0OtherCompany = "{\"deals\": [{\"id\": 555222, \"ref_number\": \"INV-STRICT-TEST\", \"amount\": 500000, \"company_id\": 88888}]}";
        mockServer.expect(requestTo(timeoutScan(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(page0OtherCompany, MediaType.APPLICATION_JSON));

        CanonicalDealResult companyMismatch = freeeProvider.upsertSalesInvoice(testConnection, invoice);
        assertThat(companyMismatch.isSuccess()).isFalse();
        assertThat(companyMismatch.isRetryable()).isTrue();
    }

    @Test
    @DisplayName("タイムアウト未知結果照合: 同一ページ内でref_number不一致行より後方の完全一致を特定する (R1-P1-03)")
    void unknownOutcome_samePage_mismatchThenExactMatch_succeeds() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(891L)
                .invoiceNo("INV-SAMEPAGE-CONFLICT")
                .total(new BigDecimal("500000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("500000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(request -> {
                    throw new org.springframework.web.client.ResourceAccessException("Read timed out", new java.net.SocketTimeoutException("Read timed out"));
                });
        // 同一ページ: 先に金額不一致行、後方に完全一致行
        String page0 = "{\"deals\": ["
                + "{\"id\": 61001, \"ref_number\": \"INV-SAMEPAGE-CONFLICT\", \"amount\": 499999, \"company_id\": 99999},"
                + "{\"id\": 61002, \"ref_number\": \"INV-SAMEPAGE-CONFLICT\", \"amount\": 500000, \"company_id\": 99999}"
                + "]}";
        mockServer.expect(requestTo(timeoutScan(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(page0, MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);
        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getExternalId()).isEqualTo("61002");
    }

    @Test
    @DisplayName("タイムアウト未知結果照合: ページ跨ぎで先行ページの不一致を継続走査し後続の完全一致を特定する (R1-P1-03)")
    void unknownOutcome_pageCross_mismatchThenExactMatch_succeeds() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(892L)
                .invoiceNo("INV-PAGECROSS-CONFLICT")
                .total(new BigDecimal("500000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("500000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(request -> {
                    throw new org.springframework.web.client.ResourceAccessException("Read timed out", new java.net.SocketTimeoutException("Read timed out"));
                });
        // Page 0: 満ページ (100件)。99件は他ref + 1件は当該refの金額不一致
        StringBuilder page0 = new StringBuilder("{\"deals\": [");
        for (int i = 0; i < 99; i++) {
            if (i > 0) page0.append(",");
            page0.append("{\"id\": ").append(2000 + i).append(", \"ref_number\": \"OTHER-").append(i).append("\", \"amount\": 10000, \"company_id\": 99999}");
        }
        page0.append(",{\"id\": 62001, \"ref_number\": \"INV-PAGECROSS-CONFLICT\", \"amount\": 499999, \"company_id\": 99999}");
        page0.append("]}");
        mockServer.expect(requestTo(timeoutScan(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(page0.toString(), MediaType.APPLICATION_JSON));
        // Page 1: 完全一致
        String page1 = "{\"deals\": [{\"id\": 62002, \"ref_number\": \"INV-PAGECROSS-CONFLICT\", \"amount\": 500000, \"company_id\": 99999}]}";
        mockServer.expect(requestTo(timeoutScan(100)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(page1, MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);
        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getExternalId()).isEqualTo("62002");
    }

    @Test
    @DisplayName("タイムアウト未知結果照合: 完全一致が複数存在する場合は曖昧としてfail-closed (R1-P1-03)")
    void unknownOutcome_multipleExactMatches_failClosed() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(893L)
                .invoiceNo("INV-MULTI-EXACT")
                .total(new BigDecimal("500000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("500000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(request -> {
                    throw new org.springframework.web.client.ResourceAccessException("Read timed out", new java.net.SocketTimeoutException("Read timed out"));
                });
        // 同一refで完全一致2件 (二重登録の疑い) -> 曖昧
        String page0 = "{\"deals\": ["
                + "{\"id\": 63001, \"ref_number\": \"INV-MULTI-EXACT\", \"amount\": 500000, \"company_id\": 99999},"
                + "{\"id\": 63002, \"ref_number\": \"INV-MULTI-EXACT\", \"amount\": 500000, \"company_id\": 99999}"
                + "]}";
        mockServer.expect(requestTo(timeoutScan(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(page0, MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);
        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isTrue();
    }

    @Test
    @DisplayName("マルチノード3段階リース＆外部HTTPトランザクション外実行検証 (R1-P1-03 / design §1.3)")
    void forceRefreshToken_multiNode_3StepLease_httpOutsideTx() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-refresh-test", null, "freee", "accounting");
        IntegrationTokensDto initialTokens = IntegrationTokensDto.builder()
                .accessToken("access-v1")
                .refreshToken("refresh-v1")
                .tokenType("Bearer")
                .expiresIn(3600L)
                .build();
        connectionService.saveTokens(conn.getId(), initialTokens, 88888L, "テスト事業所", 1L);

        java.util.concurrent.atomic.AtomicInteger oauthCallCount = new java.util.concurrent.atomic.AtomicInteger(0);

        // Node A: 保存直後の token_version を観測値としてリフレッシュ実行
        // （#1710: 接続し直しの保存で token_version が進む）
        int observedVersion = connectionService.getById(conn.getId()).getTokenVersion();
        IntegrationTokensDto tokensA = connectionService.forceRefreshToken(conn.getId(), observedVersion, current -> {
            oauthCallCount.incrementAndGet();
            return IntegrationTokensDto.builder()
                    .accessToken("access-v2")
                    .refreshToken("refresh-v2")
                    .tokenType("Bearer")
                    .expiresIn(3600L)
                    .build();
        });

        assertThat(tokensA.getAccessToken()).isEqualTo("access-v2");
        assertThat(oauthCallCount.get()).isEqualTo(1);

        // Node B: 同時401発生時の観測値を渡して forceRefreshToken を呼ぶ
        // DB側は既に token_version が進んでいるため、OAuthリフレッシュ関数は実行されず、DBの最新トークンが返る
        IntegrationTokensDto tokensB = connectionService.forceRefreshToken(conn.getId(), observedVersion, current -> {
            oauthCallCount.incrementAndGet();
            return IntegrationTokensDto.builder()
                    .accessToken("access-v3-unexpected")
                    .refreshToken("refresh-v3-unexpected")
                    .tokenType("Bearer")
                    .expiresIn(3600L)
                    .build();
        });

        assertThat(tokensB.getAccessToken()).isEqualTo("access-v2");
        assertThat(oauthCallCount.get()).isEqualTo(1); // OAuth API呼出は1回のみ！
    }

    @Test
    @DisplayName("401復旧時のobserved versionはDB snapshotから取得され、stale connection objectを誤用しない (R1-P1-03)")
    void unauthorized401_usesSnapshotVersion_notStaleObjectVersion() {
        IntegrationConnection conn = connectionService.getOrCreateConnection("tenant-stale-test", null, "freee", "accounting");
        connectionService.saveTokens(conn.getId(), IntegrationTokensDto.builder()
                .accessToken("access-s1")
                .refreshToken("refresh-s1")
                .tokenType("Bearer")
                .expiresIn(3600L)
                .build(), 77777L, "テスト事業所", 1L);

        // 他ノード相当: DBを token_version=2 まで進める
        connectionService.forceRefreshToken(conn.getId(), current -> IntegrationTokensDto.builder()
                .accessToken("access-s2")
                .refreshToken("refresh-s2")
                .tokenType("Bearer")
                .expiresIn(3600L)
                .build());

        // stale connection object: メモリ上は古い tokenVersion=1 のまま
        IntegrationConnection stale = connectionService.getById(conn.getId());
        stale.setTokenVersion(1);
        stale.setEncryptedTokens(null); // ヘッダー取得はDB snapshot経由であるべき

        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(790L)
                .invoiceNo("INV-STALE-TEST")
                .total(new BigDecimal("100000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("100000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        // DB上の現行トークン(access-s2)に対して 401 -> observed version(2)でリフレッシュされ、リプレイ成功
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer access-s2"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("{\"message\": \"Invalid token\"}").contentType(MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://accounts.secure.freee.co.jp/public_api/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\": \"access-s3\", \"refresh_token\": \"refresh-s3\", \"expires_in\": 3600}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer access-s3"))
                .andRespond(withSuccess("{\"deal\": {\"id\": 666001, \"amount\": 100000}}", MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(stale, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getExternalId()).isEqualTo("666001");
    }

    @Test
    @DisplayName("エラーハンドリングと定型エラーコード写像・PII遮断検証 (R1-P1-10 / design §6.3)")
    void errorHandling_sanitizedCodesAndNoPii() {
        Logger logger = (Logger) LoggerFactory.getLogger(FreeeAccountingProvider.class);
        ListAppender<ILoggingEvent> listAppender = new ListAppender<>();
        listAppender.start();
        logger.addAppender(listAppender);

        try {
            CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                    .invoiceId(999L)
                    .invoiceNo("INV-ERR-TEST")
                    .total(new BigDecimal("1000000"))
                    .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("1000000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

            // 500 エラーに合成機密情報（トークンやメールアドレス）が含まれるレスポンスをモック
            String rawErrorJson = "{\"errors\": [{\"type\": \"system\", \"messages\": [\"Internal DB Crash with token: Bearer secret-token-abcdef123456 and email: admin@confidential.co.jp\"]}]}";
            mockServer.reset();
            mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                    .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                            .body(rawErrorJson)
                            .contentType(MediaType.APPLICATION_JSON));

            CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

            // 1. 結果のエラーコードは定型化されていること
            assertThat(result.isSuccess()).isFalse();
            assertThat(result.getErrorCode()).isEqualTo("SERVER_ERROR");
            assertThat(result.getErrorMessageSafe()).doesNotContain("secret-token-abcdef123456");
            assertThat(result.getErrorMessageSafe()).doesNotContain("admin@confidential.co.jp");

            // 2. ログ出力にも機密情報・生メッセージが含まれないこと
            for (ILoggingEvent event : listAppender.list) {
                String formattedMessage = event.getFormattedMessage();
                assertThat(formattedMessage).doesNotContain("secret-token-abcdef123456");
                assertThat(formattedMessage).doesNotContain("admin@confidential.co.jp");
            }
        } finally {
            logger.detachAppender(listAppender);
        }
    }

    @Test
    @DisplayName("S15-P1-02: token応答にrefresh_tokenが無い場合は旧tokenへフォールバックせずREAUTH")
    void refreshTokenMissing_failClosedReauth() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(777L)
                .invoiceNo("INV-NO-REFRESH")
                .total(new BigDecimal("100000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("100000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();

        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                        .body("{\"message\": \"Invalid token\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        // access_tokenのみ・refresh_token欠落（旧token再利用禁止）
        mockServer.expect(requestTo("https://accounts.secure.freee.co.jp/public_api/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(
                        "{\"access_token\": \"access-new-only\", \"expires_in\": 3600}",
                        MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("UNAUTHORIZED");

        IntegrationConnection after = connectionService.getById(testConnection.getId());
        assertThat(after.getStatus()).isEqualTo("REAUTH_REQUIRED");

        var snapshot = connectionService.getTokenSnapshot(testConnection.getId());
        assertThat(snapshot.getRefreshToken()).isEqualTo("secret-refresh-987654321");
        assertThat(snapshot.getAccessToken()).isEqualTo("secret-token-abcdef123456");
    }

    @Test
    void fetchPayments_includesUnsettledDealsIssuedInTheMonth() {
        mockServer = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99999&status=settled&limit=100&offset=0"))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99999&status=unsettled"
                        + "&start_issue_date=2026-08-01&end_issue_date=2026-08-31&limit=100&offset=0"))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 82001, \"issue_date\": \"2026-08-20\", \"amount\": 50000, "
                        + "\"status\": \"unsettled\", \"payments\": [{\"id\": 92001, \"date\": \"2026-08-25\", \"amount\": 20000}]}]}",
                        MediaType.APPLICATION_JSON));

        com.ses.dto.accounting.PaymentFetchResult result = freeeProvider.fetchPayments(
                testConnection, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31));

        mockServer.verify();
        assertThat(result.isFetchFailed()).isFalse();
        assertThat(result.getDeals()).extracting(CanonicalPaymentSync::getDealId).containsExactly("82001");
        assertThat(result.getDeals().get(0).isSettled()).isFalse();
        // 未決済取引の一部入金も入金母集団に入る
        assertThat(result.getPayments()).extracting(CanonicalPaymentSync::getPaymentId).containsExactly("92001");
    }

    @Test
    @DisplayName("月次照合: 2回の取得の間に未決済へ戻った取引（両方に現れる）は重複IDにせず、決済済み側を1件だけ採用する")
    void fetchPayments_dealInBothPasses_isNotDuplicate() {
        mockServer = MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99999&status=settled&limit=100&offset=0"))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 83001, \"issue_date\": \"2026-08-10\", \"amount\": 70000, "
                        + "\"status\": \"settled\", \"payments\": [{\"id\": 93001, \"date\": \"2026-08-20\", \"amount\": 70000}]}]}",
                        MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99999&status=unsettled"
                        + "&start_issue_date=2026-08-01&end_issue_date=2026-08-31&limit=100&offset=0"))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 83001, \"issue_date\": \"2026-08-10\", \"amount\": 70000, "
                        + "\"status\": \"unsettled\", \"payments\": [{\"id\": 93001, \"date\": \"2026-08-20\", \"amount\": 70000}]}]}",
                        MediaType.APPLICATION_JSON));

        com.ses.dto.accounting.PaymentFetchResult result = freeeProvider.fetchPayments(
                testConnection, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31));

        mockServer.verify();
        assertThat(result.isFetchFailed()).isFalse();
        assertThat(result.isDuplicateDealId()).isFalse();
        assertThat(result.isDuplicatePaymentId()).isFalse();
        assertThat(result.getDeals()).extracting(CanonicalPaymentSync::getDealId).containsExactly("83001");
        assertThat(result.getDeals().get(0).isSettled()).isTrue();
        assertThat(result.getPayments()).extracting(CanonicalPaymentSync::getPaymentId).containsExactly("93001");
    }

    // ===== 取引作成前の既存取引確認（DealCreateGuard: 再試行・取消後の再送信） =====

    private static final LocalDate GUARD_ISSUE_DATE = LocalDate.of(2026, 8, 1);

    /** 取引先ありの売上: 収支区分・取引先・発生日の前後1年で絞って走査する。 */
    private static String partnerScanUrl(int offset) {
        return "https://api.freee.co.jp/api/1/deals?company_id=99999&type=income&partner_id=3001"
                + "&start_issue_date=" + GUARD_ISSUE_DATE.minusDays(366)
                + "&end_issue_date=" + GUARD_ISSUE_DATE.plusDays(366)
                + "&limit=100&offset=" + offset;
    }

    private CanonicalSalesInvoice guardedInvoice(String invoiceNo) {
        return CanonicalSalesInvoice.builder()
                .invoiceId(990L)
                .invoiceNo(invoiceNo)
                .partnerExternalId("3001")
                .issueDate(GUARD_ISSUE_DATE)
                .dueDate(GUARD_ISSUE_DATE.plusDays(30))
                .subtotal(new BigDecimal("1000000"))
                .tax(new BigDecimal("100000"))
                .total(new BigDecimal("1100000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("1100000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();
    }

    @Test
    @DisplayName("再試行: 前回の試行で作成済みの取引（管理番号・金額・事業所が一致する1件）は採用し、再POSTしない")
    void retry_adoptsTheDealCreatedByThePreviousAttempt() {
        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 56001, \"ref_number\": \"INV-GUARD-ADOPT\", "
                        + "\"amount\": 1100000, \"company_id\": 99999}]}", MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-GUARD-ADOPT"),
                AccountingProvider.DealCreateGuard.ADOPT_OWN_OR_REFUSE);

        mockServer.verify(); // POSTは期待していない（呼ばれればAssertionErrorで失敗する）
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getExternalId()).isEqualTo("56001");
    }

    @Test
    @DisplayName("再試行: 同じ管理番号でも金額が違う取引は採用せず、作成もしない")
    void retry_refusesWhenTheSameReferenceHasAnotherAmount() {
        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 56002, \"ref_number\": \"INV-GUARD-OTHER\", "
                        + "\"amount\": 900000, \"company_id\": 99999}]}", MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-GUARD-OTHER"),
                AccountingProvider.DealCreateGuard.ADOPT_OWN_OR_REFUSE);

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("EXISTING_DEAL_FOUND");
    }

    @Test
    @DisplayName("再試行: 同じ管理番号の取引が無ければ作成する")
    void retry_postsWhenNoDealExists() {
        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 56003, \"company_id\": 99999, \"amount\": 1100000}}",
                        MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-GUARD-NEW"),
                AccountingProvider.DealCreateGuard.ADOPT_OWN_OR_REFUSE);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getExternalId()).isEqualTo("56003");
    }

    @Test
    @DisplayName("取消後の再送信: 走査が50ページ上限に達したら作成せず、再試行しない失敗にする（待っても確定しない）")
    void refuse_pageCapReached_failsWithoutRetry() {
        for (int page = 0; page < 50; page++) {
            mockServer.expect(ExpectedCount.once(), requestTo(partnerScanUrl(page * 100)))
                    .andExpect(method(HttpMethod.GET))
                    .andRespond(withSuccess(fullDealPage("INV-GUARD-CAP", page, 0), MediaType.APPLICATION_JSON));
        }

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-GUARD-CAP"),
                AccountingProvider.DealCreateGuard.REFUSE_IF_EXISTS);

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("EXISTING_DEAL_CHECK_LIMIT");
        assertThat(result.getErrorMessageSafe()).isEqualTo("error.accounting.existingDealCheckLimit");
    }

    @Test
    @DisplayName("取消後の再送信: 応答にdeals配列が無い（形式の異常）は「無い」と扱わず、作成せずに再試行待ちにする")
    void refuse_malformedResponse_isUnconfirmed() {
        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"message\": \"maintenance\"}", MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-GUARD-BROKEN"),
                AccountingProvider.DealCreateGuard.REFUSE_IF_EXISTS);

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isTrue();
        assertThat(result.getErrorCode()).isEqualTo("EXISTING_DEAL_CHECK_FAILED");
    }

    @Test
    @DisplayName("取引先の無い要員経費の確認は、収支区分と同じ発生日で絞る")
    void guard_expenseWithoutPartner_scansTheSameIssueDate() {
        CanonicalExpenseDeal expense = CanonicalExpenseDeal.builder()
                .expenseId(303L)
                .expenseNo("EX-303")
                .expenseDate(LocalDate.of(2026, 8, 21))
                .amount(new BigDecimal("15000"))
                .taxCode("136")
                .build();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99999&type=expense"
                        + "&start_issue_date=2026-08-21&end_issue_date=2026-08-21&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 77003, \"ref_number\": \"EX-303\", "
                        + "\"amount\": 15000, \"company_id\": 99999}]}", MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertExpenseDeal(testConnection, expense,
                AccountingProvider.DealCreateGuard.ADOPT_OWN_OR_REFUSE);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getExternalId()).isEqualTo("77003");
    }

    @Test
    @DisplayName("送信ジョブの状態から確認方法を決める: 初回は確認なし・再試行は採用または拒否・前世代の取消後は常に拒否")
    void dealCreateGuard_isDecidedFromTheJob() {
        assertThat(AccountingProvider.DealCreateGuard.of(null, 1)).isEqualTo(AccountingProvider.DealCreateGuard.NONE);
        assertThat(AccountingProvider.DealCreateGuard.of(null, 2)).isEqualTo(AccountingProvider.DealCreateGuard.ADOPT_OWN_OR_REFUSE);
        assertThat(AccountingProvider.DealCreateGuard.of(Boolean.TRUE, 1)).isEqualTo(AccountingProvider.DealCreateGuard.REFUSE_IF_EXISTS);
        // 前の世代の取引は補償取消が後から削除し得るため、再試行でも採用しない
        assertThat(AccountingProvider.DealCreateGuard.of(Boolean.TRUE, 3)).isEqualTo(AccountingProvider.DealCreateGuard.REFUSE_IF_EXISTS);
    }

    @Test
    @DisplayName("取消後の再送信: 取消された世代の取引先（マッピング訂正前）の範囲も走査し、そこに同じ管理番号の取引があれば作成しない")
    void refuse_scansThePriorGenerationsPartnerToo() {
        CanonicalSalesInvoice invoice = guardedInvoice("INV-GUARD-PRIOR");
        invoice.setVerifyNoExistingDeal(Boolean.TRUE);
        invoice.setPriorDealScopes(List.of(new PriorDealScope("3002", LocalDate.of(2026, 7, 1))));

        // 今回の取引先（3001）の範囲には無い
        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        // 取消された世代の取引先（3002）・発生日の範囲に、取消前に作成された取引がある
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99999&type=income&partner_id=3002"
                        + "&start_issue_date=" + LocalDate.of(2026, 7, 1).minusDays(366)
                        + "&end_issue_date=" + LocalDate.of(2026, 7, 1).plusDays(366) + "&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 56101, \"ref_number\": \"INV-GUARD-PRIOR\", "
                        + "\"amount\": 1100000, \"company_id\": 99999}]}", MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice,
                AccountingProvider.DealCreateGuard.REFUSE_IF_EXISTS);

        mockServer.verify(); // POSTは期待していない
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("EXISTING_DEAL_FOUND");
    }

    @Test
    @DisplayName("取消後の再送信: 取消された世代の範囲が分からない（スナップショット不明）ときは収支区分だけで走査する")
    void refuse_unknownPriorScope_scansByTypeOnly() {
        CanonicalSalesInvoice invoice = guardedInvoice("INV-GUARD-UNKNOWN");
        invoice.setVerifyNoExistingDeal(Boolean.TRUE);
        invoice.setPriorDealScopes(List.of(new PriorDealScope(null, null)));

        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99999&type=income&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 56102, \"company_id\": 99999, \"amount\": 1100000}}",
                        MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice,
                AccountingProvider.DealCreateGuard.REFUSE_IF_EXISTS);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.isAdoptedExisting()).isFalse();
    }

    @Test
    @DisplayName("採用した取引は新規作成と区別できる（adoptedExisting）")
    void adoptedDeal_isMarkedAsAdopted() {
        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 56103, \"ref_number\": \"INV-GUARD-MARK\", "
                        + "\"amount\": 1100000, \"company_id\": 99999}]}", MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-GUARD-MARK"),
                AccountingProvider.DealCreateGuard.ADOPT_OWN_OR_REFUSE);

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.isAdoptedExisting()).isTrue();
    }

    @Test
    @DisplayName("取消後の再送信: 取消された世代の取引先がfreeeで削除されていて取引先の指定が400で拒否されたら、取引先で絞らずに同じ発生日で確認する")
    void refuse_deletedPriorPartner_rescansWithoutPartner() {
        CanonicalSalesInvoice invoice = guardedInvoice("INV-GUARD-DELETED");
        invoice.setVerifyNoExistingDeal(Boolean.TRUE);
        invoice.setPriorDealScopes(List.of(new PriorDealScope("3003", LocalDate.of(2026, 7, 15))));

        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        // freeeは存在しない取引先IDの指定を400で拒否する（実freeeで確認済み）
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99999&type=income&partner_id=3003"
                        + "&start_issue_date=" + LocalDate.of(2026, 7, 15).minusDays(366)
                        + "&end_issue_date=" + LocalDate.of(2026, 7, 15).plusDays(366) + "&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest()
                        .body("{\"errors\":[{\"messages\":[\"存在しない取引先が指定されています。\"]}]}")
                        .contentType(MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99999&type=income"
                        + "&start_issue_date=2026-07-15&end_issue_date=2026-07-15&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": [{\"id\": 56201, \"ref_number\": \"INV-GUARD-DELETED\", "
                        + "\"amount\": 1100000, \"company_id\": 99999}]}", MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice,
                AccountingProvider.DealCreateGuard.REFUSE_IF_EXISTS);

        mockServer.verify(); // POSTは期待していない
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("EXISTING_DEAL_FOUND");
    }

    /** 別ノードがトークン更新のリースを保有中にする（401後の強制更新は待機の後 TokenRefreshInProgressException になる）。 */
    private void holdRefreshLeaseByAnotherNode() {
        IntegrationConnection conn = connectionService.getById(testConnection.getId());
        conn.setRefreshLeaseToken("other-node-lease");
        conn.setRefreshLeaseExpiresAt(java.time.LocalDateTime.now().plusSeconds(45));
        connectionService.updateById(conn);
    }

    @Test
    @DisplayName("既存取引の確認中に他ノードがトークン更新中なら、認証失敗（401）にせずWorkerの短い再試行へ返す")
    void scan_tokenRefreshInProgress_isReturnedToTheWorker() {
        holdRefreshLeaseByAnotherNode();
        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withUnauthorizedRequest());

        assertThatThrownBy(() -> freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-GUARD-LEASE"),
                AccountingProvider.DealCreateGuard.REFUSE_IF_EXISTS))
                .isInstanceOf(com.ses.common.exception.TokenRefreshInProgressException.class);
        mockServer.verify(); // POSTは期待していない
    }

    @Test
    @DisplayName("取引作成のPOSTで401の後に他ノードがトークン更新中なら、認証失敗にせずWorkerの短い再試行へ返す")
    void post_tokenRefreshInProgress_isReturnedToTheWorker() {
        holdRefreshLeaseByAnotherNode();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withUnauthorizedRequest());

        assertThatThrownBy(() -> freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-POST-LEASE")))
                .isInstanceOf(com.ses.common.exception.TokenRefreshInProgressException.class);
        mockServer.verify();
    }

    @Test
    @DisplayName("取消など結果へ変換する経路でも、他ノードのトークン更新待ちは5秒後の再試行にする（認証失敗・不明エラーで止めない）")
    void cancel_tokenRefreshInProgress_isRetryable() {
        holdRefreshLeaseByAnotherNode();
        mockServer.expect(ExpectedCount.manyTimes(), requestTo(org.hamcrest.Matchers.startsWith(
                        "https://api.freee.co.jp/api/1/deals/77801?company_id=99999")))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withUnauthorizedRequest());

        CanonicalDealResult result = freeeProvider.cancelSalesInvoice(testConnection, "77801", "REASON_OTHER");

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isTrue();
        assertThat(result.getErrorCode()).isEqualTo("TOKEN_REFRESH_IN_PROGRESS");
        assertThat(result.getRetryAfterSeconds()).isEqualTo(5);
    }

    @Test
    @DisplayName("走査の途中（2ページ目以降）で拒否されても、それまでに見つけた同じ管理番号の取引で作成を拒否する（取引先なしの再走査で捨てない）")
    void scan_laterPageRejected_keepsTheMatchesFoundSoFar() {
        StringBuilder page0 = new StringBuilder("{\"deals\": [");
        for (int i = 0; i < 100; i++) {
            if (i > 0) {
                page0.append(',');
            }
            page0.append("{\"id\": ").append(57000 + i).append(", \"ref_number\": \"")
                    .append(i == 42 ? "INV-GUARD-MIDFAIL" : "OTHER-" + i)
                    .append("\", \"amount\": 1100000, \"company_id\": 99999}");
        }
        page0.append("]}");
        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(page0.toString(), MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo(partnerScanUrl(100)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest());

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-GUARD-MIDFAIL"),
                AccountingProvider.DealCreateGuard.REFUSE_IF_EXISTS);

        mockServer.verify(); // 取引先なしの再走査もPOSTもしない
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("EXISTING_DEAL_FOUND");
    }

    /** 1ページ目（100件満杯）に、前回の試行で作成した取引（管理番号・金額・事業所が一致）を1件だけ含む。 */
    private static String fullPageWithOwnDeal(String refNumber) {
        StringBuilder page = new StringBuilder("{\"deals\": [");
        for (int i = 0; i < 100; i++) {
            if (i > 0) {
                page.append(',');
            }
            page.append("{\"id\": ").append(58000 + i).append(", \"ref_number\": \"")
                    .append(i == 17 ? refNumber : "OTHER-" + i)
                    .append("\", \"amount\": 1100000, \"company_id\": 99999}");
        }
        return page.append("]}").toString();
    }

    @Test
    @DisplayName("F4: 同じジョブの再試行で、自分の作成した取引だけを見つけた後に走査が一時障害で途切れたら、拒否で終わらせず再試行待ちにする")
    void retry_ownDealFoundButLaterPageFailed_isRetriedInsteadOfRefused() {
        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(fullPageWithOwnDeal("INV-GUARD-OWNMID"), MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo(partnerScanUrl(100)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withServerError());

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-GUARD-OWNMID"),
                AccountingProvider.DealCreateGuard.ADOPT_OWN_OR_REFUSE);

        mockServer.verify(); // POSTもしない（他に同じ管理番号の取引があるかを確認できていない）
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isTrue();
        assertThat(result.getErrorCode()).isEqualTo("EXISTING_DEAL_CHECK_FAILED");
    }

    @Test
    @DisplayName("F4: 同じジョブの再試行でも、自分の取引と別の同じ管理番号の取引が見つかれば、走査が途切れていても拒否する")
    void retry_otherDealFoundBeforeLaterPageFailed_isStillRefused() {
        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(fullPageWithOwnDeal("INV-GUARD-OTHERMID").replace(
                        "\"id\": 58017, \"ref_number\": \"INV-GUARD-OTHERMID\", \"amount\": 1100000",
                        "\"id\": 58017, \"ref_number\": \"INV-GUARD-OTHERMID\", \"amount\": 900000"),
                        MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo(partnerScanUrl(100)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withServerError());

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-GUARD-OTHERMID"),
                AccountingProvider.DealCreateGuard.ADOPT_OWN_OR_REFUSE);

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("EXISTING_DEAL_FOUND");
    }

    @Test
    @DisplayName("freeeの入力エラーは既知の理由（存在しない取引先・期首日より前）だけ専用の案内にし、それ以外は従来の案内のまま（応答本文は渡さない）")
    void validationError_knownReasonsAreClassified() {
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withBadRequest()
                        .body("{\"status_code\":400,\"errors\":[{\"type\":\"validation\",\"messages\":[\"存在しない取引先が指定されています。\"]}]}")
                        .contentType(MediaType.APPLICATION_JSON));
        CanonicalDealResult partner = freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-VALID-PARTNER"));
        mockServer.verify();
        assertThat(partner.getErrorCode()).isEqualTo("VALIDATION_ERROR");
        assertThat(partner.getErrorMessageSafe()).isEqualTo("error.accounting.freeePartnerNotFound");
        assertThat(partner.isRetryable()).isFalse();

        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withBadRequest()
                        .body("{\"status_code\":400,\"errors\":[{\"type\":\"validation\",\"messages\":[\"顧客名に使用できない文字が含まれています: secret-value\"]}]}")
                        .contentType(MediaType.APPLICATION_JSON));
        CanonicalDealResult other = freeeProvider.upsertSalesInvoice(testConnection, guardedInvoice("INV-VALID-OTHER"));
        mockServer.verify();
        assertThat(other.getErrorMessageSafe()).isEqualTo("error.accounting.freeeValidation");
        assertThat(String.valueOf(other.getErrorMessageSafe())).doesNotContain("secret-value");
    }

    @Test
    @DisplayName("入金消込の反映: freeeの口座明細で請求書の取引を、SESで登録した入金額で消込む")
    void reconcileDeposit_reconcilesTheDealWithTheDepositAmount() {
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/wallet_txns/2542340001/reconcile"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.company_id").value(99999))
                .andExpect(jsonPath("$.deals[0].deal_id").value(3908700001L))
                .andExpect(jsonPath("$.deals[0].amount").value(889900))
                .andExpect(jsonPath("$.adjustment_deal").doesNotExist())
                .andRespond(withSuccess("{\"wallet_txn_id\": 2542340001, \"deal_ids\": [3908700001], \"new_deal_id\": null}",
                        MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.reconcileDeposit(testConnection, "2542340001", "3908700001",
                new BigDecimal("889900"));

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getExternalId()).isEqualTo("3908700001");
    }

    @Test
    @DisplayName("#1709: 手数料を引かれた入金は、取引の決済金額を入金額＋手数料とし、差額取引に負の手数料を入れて合計を明細金額に一致させる")
    void reconcileDeposit_withFee_sendsAdjustmentDealWithNegativeFee() {
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/wallet_txns/2542340010/reconcile"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.company_id").value(99999))
                .andExpect(jsonPath("$.deals[0].deal_id").value(3908700010L))
                .andExpect(jsonPath("$.deals[0].amount").value(550000))
                .andExpect(jsonPath("$.adjustment_deal.deal_lines[0].account_item_id").value(2002))
                .andExpect(jsonPath("$.adjustment_deal.deal_lines[0].tax_code").value(129))
                .andExpect(jsonPath("$.adjustment_deal.deal_lines[0].amount").value(-440))
                .andRespond(withSuccess("{\"wallet_txn_id\": 2542340010, \"deal_ids\": [3908700010], \"new_deal_id\": 3908700011}",
                        MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.reconcileDeposit(testConnection, "2542340010", "3908700010",
                new BigDecimal("549560"), new BigDecimal("440"), "2002", "129");

        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        assertThat(result.getAdjustmentDealId()).isEqualTo("3908700011");
    }

    @Test
    @DisplayName("#1709: 手数料があるのに科目・税区分が無い内容はfreeeへ送らない")
    void reconcileDeposit_withFeeButNoMapping_isNotSent() {
        assertThat(freeeProvider.reconcileDeposit(testConnection, "2542340011", "3908700012",
                new BigDecimal("549560"), new BigDecimal("440"), null, null).getErrorCode())
                .isEqualTo("INVALID_SNAPSHOT");
        assertThat(freeeProvider.reconcileDeposit(testConnection, "2542340011", "3908700012",
                new BigDecimal("549560"), new BigDecimal("-440"), "2002", "129").getErrorCode())
                .isEqualTo("INVALID_SNAPSHOT");
        mockServer.verify(); // 何も送っていない
    }

    @Test
    @DisplayName("入金消込の反映: freee側で既に別の明細・取引と消込済み（409）なら再試行しない失敗にする")
    void reconcileDeposit_alreadyReconciledInFreee_isNotRetried() {
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/wallet_txns/2542340002/reconcile"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(org.springframework.http.HttpStatus.CONFLICT)
                        .body("{\"status_code\":409,\"errors\":[{\"type\":\"conflict\",\"messages\":[\"既に消込済みです\"]}]}")
                        .contentType(MediaType.APPLICATION_JSON));

        CanonicalDealResult result = freeeProvider.reconcileDeposit(testConnection, "2542340002", "3908700002",
                new BigDecimal("100000"));

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("DEPOSIT_ALREADY_RECONCILED");
        assertThat(result.getErrorMessageSafe()).isEqualTo("error.accounting.freeeDepositAlreadyReconciled");
    }

    @Test
    @DisplayName("入金消込の反映: freeeの一時障害（5xx）は再試行する（同じ内容の再実行はfreeeで冪等）")
    void reconcileDeposit_serverError_isRetried() {
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/wallet_txns/2542340003/reconcile"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withServerError());

        CanonicalDealResult result = freeeProvider.reconcileDeposit(testConnection, "2542340003", "3908700003",
                new BigDecimal("100000"));

        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.isRetryable()).isTrue();
    }

    @Test
    @DisplayName("入金消込の反映: 口座明細ID・取引IDが数値でない、または金額が円単位でない内容はfreeeへ送らない")
    void reconcileDeposit_invalidInput_isNotSent() {
        assertThat(freeeProvider.reconcileDeposit(testConnection, "abc", "3908700004", new BigDecimal("100")).getErrorCode())
                .isEqualTo("INVALID_SNAPSHOT");
        assertThat(freeeProvider.reconcileDeposit(testConnection, "2542340004", "3908700004", new BigDecimal("100.5")).getErrorCode())
                .isEqualTo("INVALID_SNAPSHOT");
        mockServer.verify(); // 何も送っていない
    }

    @Test
    @DisplayName("#1711: 入金消込の403は初めてなら利用制限の可能性として待ち、待った後も403なら必要な権限を案内して失敗すること")
    void reconcileDeposit_forbidden_namesTheMissingPermission() {
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/wallet_txns/2542340005/reconcile"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN));

        CanonicalDealResult result = freeeProvider.reconcileDeposit(testConnection, "2542340005", "3908700005",
                new BigDecimal("100000"));
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("RATE_LIMIT_SUSPECTED");
        assertThat(result.isRetryable()).isTrue();

        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)),
                testConnection.getId());
        mockServer.verify();
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/wallet_txns/2542340005/reconcile"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN));
        CanonicalDealResult confirmed = freeeProvider.reconcileDeposit(testConnection, "2542340005", "3908700005",
                new BigDecimal("100000"));
        mockServer.verify();
        assertThat(confirmed.isSuccess()).isFalse();
        assertThat(confirmed.isRetryable()).isFalse();
        assertThat(confirmed.getErrorMessageSafe()).isEqualTo("error.accounting.freeeWalletTxnWriteForbidden");
    }

    @Test
    @DisplayName("#1183: FREEE_ENABLED=falseでは有効なtokenが残っていても送信・取得・接続テストでfreeeへ通信しない")
    void freeeDisabled_neverCommunicates() {
        Object previous = ReflectionTestUtils.getField(freeeProvider, "freeeEnabled");
        try {
            ReflectionTestUtils.setField(freeeProvider, "freeeEnabled", false);
            CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                    .invoiceId(1183L).invoiceNo("INV-1183").customerCode("CUST-1183")
                    .total(new BigDecimal("1100000")).details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("1100000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();
            assertThatThrownBy(() -> freeeProvider.upsertSalesInvoice(testConnection, invoice))
                    .isInstanceOf(com.ses.common.exception.BusinessException.class)
                    .hasMessage("error.accounting.freeeDisabled");
            assertThatThrownBy(() -> freeeProvider.fetchBankDeposits(testConnection,
                    LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31)))
                    .isInstanceOf(com.ses.common.exception.BusinessException.class)
                    .hasMessage("error.accounting.freeeDisabled");
            assertThatThrownBy(() -> freeeProvider.fetchPayments(testConnection,
                    LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31)))
                    .isInstanceOf(com.ses.common.exception.BusinessException.class)
                    .hasMessage("error.accounting.freeeDisabled");
            // booleanを返す経路も通信せずfalse（接続テスト・照会・マスタ確認）
            assertThat(freeeProvider.validateConnection(testConnection)).isFalse();
            assertThat(freeeProvider.verifyMaster(testConnection, "ACCOUNT_SALES", "1", null)).isFalse();
            mockServer.verify(); // freeeへのリクエストは1件も無い
        } finally {
            ReflectionTestUtils.setField(freeeProvider, "freeeEnabled", previous);
        }
    }

    @Test
    @DisplayName("#1565: BP仕入は税込金額と税額(vat)で送信される（税抜500,000円・10%→550,000円）")
    void upsertPurchaseDeal_sendsTaxInclusiveAmountAndVat() {
        CanonicalPurchaseDeal purchase = CanonicalPurchaseDeal.builder()
                .bpPaymentId(1565L)
                .bpCompanyCode("BP-1")
                .partnerExternalId("3001")
                .issueDate(LocalDate.of(2026, 8, 31))
                .amount(new BigDecimal("550000"))
                .taxExclusiveAmount(new BigDecimal("500000"))
                .taxAmount(new BigDecimal("50000"))
                .vat(new BigDecimal("50000"))
                .accountItemCode("4001")
                .taxCode("136")
                .build();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.details[0].amount").value(550000))
                .andExpect(jsonPath("$.details[0].vat").value(50000))
                .andExpect(jsonPath("$.details[0].tax_code").value(136))
                .andRespond(withSuccess("{\"deal\": {\"id\": 156501, \"amount\": 550000, \"status\": \"unsettled\"}}",
                        MediaType.APPLICATION_JSON));
        CanonicalDealResult result = freeeProvider.upsertPurchaseDeal(testConnection, purchase);
        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
    }

    @Test
    @DisplayName("#1565: vatが無い標準DTOではvatを送らない（経過措置・非課税で税額を誤らせない）")
    void upsertPurchaseDeal_withoutVat_omitsVat() {
        CanonicalPurchaseDeal purchase = CanonicalPurchaseDeal.builder()
                .bpPaymentId(1566L)
                .bpCompanyCode("BP-1")
                .partnerExternalId("3001")
                .issueDate(LocalDate.of(2026, 8, 31))
                .amount(new BigDecimal("550000"))
                .taxExclusiveAmount(new BigDecimal("500000"))
                .taxAmount(new BigDecimal("50000"))
                .accountItemCode("4001")
                .taxCode("234")
                .build();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.details[0].amount").value(550000))
                .andExpect(jsonPath("$.details[0].vat").doesNotExist())
                .andExpect(jsonPath("$.details[0].tax_code").value(234))
                .andRespond(withSuccess("{\"deal\": {\"id\": 156601, \"amount\": 550000, \"status\": \"unsettled\"}}",
                        MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.upsertPurchaseDeal(testConnection, purchase).isSuccess()).isTrue();
        mockServer.verify();
    }

    @Test
    @DisplayName("#1565: 税区分マッピングが無い場合は既定の税区分で送らず失敗にする")
    void upsert_withoutTaxCode_failsWithoutSending() {
        CanonicalPurchaseDeal purchase = CanonicalPurchaseDeal.builder()
                .bpPaymentId(1567L).amount(new BigDecimal("550000")).build();
        CanonicalDealResult purchaseResult = freeeProvider.upsertPurchaseDeal(testConnection, purchase);
        assertThat(purchaseResult.isSuccess()).isFalse();
        assertThat(purchaseResult.getErrorCode()).isEqualTo("TAX_CODE_MISSING");
        assertThat(purchaseResult.isRetryable()).isFalse();

        CanonicalExpenseDeal expense = CanonicalExpenseDeal.builder()
                .expenseNo("EX-1567").amount(new BigDecimal("11000")).build();
        assertThat(freeeProvider.upsertExpenseDeal(testConnection, expense).getErrorCode())
                .isEqualTo("TAX_CODE_MISSING");

        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceNo("INV-1567").total(new BigDecimal("1100000")).build();
        assertThat(freeeProvider.upsertSalesInvoice(testConnection, invoice).getErrorCode())
                .isEqualTo("TAX_CODE_MISSING");
        mockServer.verify();
    }

    @Test
    @DisplayName("#1565: 一部だけの決済は決済済みにせず、分割決済は合計と最後の決済日で判定する")
    void fetchDealPayment_partialAndSplitPayments() {
        // 税込550,000円の取引へ500,000円だけ決済（freeeはunsettled）
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/7001?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 7001, \"amount\": 550000, \"status\": \"unsettled\","
                                + " \"payments\": [{\"id\": 1, \"date\": \"2026-09-30\", \"amount\": 500000}]}}",
                        MediaType.APPLICATION_JSON));
        CanonicalPaymentSync partial = freeeProvider.fetchDealPayment(testConnection, "7001");
        assertThat(partial.isSettled()).isFalse();
        assertThat(partial.getAmount()).isEqualByComparingTo("500000");

        // 分割払い 300,000 + 250,000 = 税込全額
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals/7002?company_id=99999"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deal\": {\"id\": 7002, \"amount\": 550000, \"status\": \"settled\","
                                + " \"payments\": [{\"id\": 2, \"date\": \"2026-09-15\", \"amount\": 300000},"
                                + " {\"id\": 3, \"date\": \"2026-09-30\", \"amount\": 250000}]}}",
                        MediaType.APPLICATION_JSON));
        CanonicalPaymentSync split = freeeProvider.fetchDealPayment(testConnection, "7002");
        assertThat(split.isSettled()).isTrue();
        assertThat(split.getAmount()).isEqualByComparingTo("550000");
        assertThat(split.getPaymentDate()).isEqualTo(LocalDate.of(2026, 9, 30));
        mockServer.verify();
    }

    @Test
    @DisplayName("#1716: 再試行前の確認が429になったらRetry-Afterの時間だけ待ち、作成しないこと")
    void guardScan429_waitsRetryAfter() {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Retry-After", "120");
        mockServer.expect(requestTo(partnerScanUrl(0)))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).headers(headers));

        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection,
                guardedInvoice("INV-GUARD-429"),
                AccountingProvider.DealCreateGuard.ADOPT_OWN_OR_REFUSE);

        mockServer.verify(); // POSTは呼ばれない
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("RATE_LIMITED");
        assertThat(result.isRetryable()).isTrue();
        assertThat(result.getRetryAfterSeconds()).isEqualTo(120);
        assertThat(connectionService.sendSuspendedUntil(testConnection.getId()))
                .isAfter(java.time.LocalDateTime.now().plusSeconds(100));
    }

    @Test
    @DisplayName("#1711/#1716: 取引作成が403の後で成功しても取引は1件だけ作られること")
    void dealCreation403ThenSuccess_createsOnce() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(1716L).invoiceNo("INV-1716-403").total(new BigDecimal("200000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("200000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));
        CanonicalDealResult first = freeeProvider.upsertSalesInvoice(testConnection, invoice);
        assertThat(first.getErrorCode()).isEqualTo("RATE_LIMIT_SUSPECTED");

        mockServer.verify();
        mockServer.reset();
        // 制限が解けた後の再試行で成功する（403の試行では取引は作られていない）
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = NULL, "
                + "send_suspension_kind = NULL WHERE id = ?", testConnection.getId());
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 57116, \"company_id\": 99999, \"amount\": 200000}}",
                        MediaType.APPLICATION_JSON));
        CanonicalDealResult second = freeeProvider.upsertSalesInvoice(testConnection, invoice);
        mockServer.verify();
        assertThat(second.isSuccess()).isTrue();
        assertThat(second.getExternalId()).isEqualTo("57116");
    }

    @Test
    @DisplayName("#1716: 入金取得が429の後は接続を止め、解けた後の取得で続きを取り込むこと")
    void fetchBankDeposits429_suspendsThenResumes() {
        String url = "https://api.freee.co.jp/api/1/wallet_txns?company_id=99999"
                + "&walletable_type=bank_account&entry_side=income"
                + "&start_date=2026-08-01&end_date=2026-08-31&limit=100&offset=0";
        HttpHeaders headers = new HttpHeaders();
        headers.set("Retry-After", "120");
        mockServer.expect(requestTo(url)).andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).headers(headers));
        assertThatThrownBy(() -> freeeProvider.fetchBankDeposits(testConnection,
                LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31)))
                .isInstanceOf(com.ses.common.exception.BusinessException.class)
                .hasMessage("error.accounting.freeeRateLimited");

        // 抑制中はfreeeへ送らない
        assertThatThrownBy(() -> freeeProvider.fetchBankDeposits(testConnection,
                LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31)))
                .isInstanceOf(com.ses.common.exception.BusinessException.class)
                .hasMessage("error.accounting.freeeRateLimited");
        mockServer.verify();
        mockServer.reset();

        // 抑制が解けた後は取得できる（入金はfreee_deposit_idで一意に取り込まれる）
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = NULL, "
                + "send_suspension_kind = NULL WHERE id = ?", testConnection.getId());
        mockServer.expect(requestTo(url)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"wallet_txns\": [{\"id\": 88116, \"date\": \"2026-08-10\", "
                        + "\"amount\": 110000, \"description\": \"テスト入金\"}]}",
                        MediaType.APPLICATION_JSON));
        var deposits = freeeProvider.fetchBankDeposits(testConnection,
                LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31));
        mockServer.verify();
        assertThat(deposits).hasSize(1);
        assertThat(deposits.get(0).getFreeeDepositId()).isEqualTo("88116");
    }

    @Test
    @DisplayName("#1711: 取得403の後に取得が成功したら印を消し、次の送信403は不確定として待つこと")
    void fetchForbiddenThenFetchSuccessThenSendForbidden_waitsAsSuspected() {
        String depositsUrl = "https://api.freee.co.jp/api/1/wallet_txns?company_id=99999"
                + "&walletable_type=bank_account&entry_side=income"
                + "&start_date=2026-08-01&end_date=2026-08-31&limit=100&offset=0";
        mockServer.expect(requestTo(depositsUrl)).andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> freeeProvider.fetchBankDeposits(testConnection,
                LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31)))
                .isInstanceOf(com.ses.common.exception.BusinessException.class)
                .hasMessage("error.accounting.freeeRateLimitSuspected");
        assertThat(connectionService.getById(testConnection.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_SUSPECT");

        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)),
                testConnection.getId());
        mockServer.verify();
        mockServer.reset();
        mockServer.expect(requestTo(depositsUrl)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"wallet_txns\": []}", MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.fetchBankDeposits(testConnection,
                LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31))).isEmpty();
        mockServer.verify();
        IntegrationConnection cleared = connectionService.getById(testConnection.getId());
        assertThat(cleared.getSendSuspensionKind()).isNull();
        assertThat(cleared.getSendSuspendedUntil()).isNull();

        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/wallet_txns/2542341711/reconcile"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));
        CanonicalDealResult result = freeeProvider.reconcileDeposit(testConnection, "2542341711", "3908701711",
                new BigDecimal("100000"));
        mockServer.verify();
        assertThat(result.isSuccess()).isFalse();
        assertThat(result.getErrorCode()).isEqualTo("RATE_LIMIT_SUSPECTED");
        assertThat(result.isRetryable()).isTrue();
        assertThat(connectionService.getById(testConnection.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_SUSPECT_WRITE");
    }

    @Test
    @DisplayName("#1711: 送信403の後に待機明けのGETが成功しても印は消えず、次の送信403で権限誤りと確定すること")
    void sendForbiddenThenFetchSuccessThenSendForbidden_confirmsPermission() {
        // 1回目: 作成前の既存取引確認（GET）は成功し、送信（POST）が403
        mockServer.expect(requestTo(partnerScanUrl(0))).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));
        CanonicalDealResult first = freeeProvider.upsertSalesInvoice(testConnection,
                guardedInvoice("INV-WRITE-403"), AccountingProvider.DealCreateGuard.ADOPT_OWN_OR_REFUSE);
        mockServer.verify();
        assertThat(first.getErrorCode()).isEqualTo("RATE_LIMIT_SUSPECTED");
        assertThat(first.isRetryable()).isTrue();
        assertThat(connectionService.getById(testConnection.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_SUSPECT_WRITE");

        // 待機明け: 読み取り（入金取得）が成功しても書き込みの印は消えない
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)),
                testConnection.getId());
        mockServer.reset();
        String depositsUrl = "https://api.freee.co.jp/api/1/wallet_txns?company_id=99999"
                + "&walletable_type=bank_account&entry_side=income"
                + "&start_date=2026-08-01&end_date=2026-08-31&limit=100&offset=0";
        mockServer.expect(requestTo(depositsUrl)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"wallet_txns\": []}", MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.fetchBankDeposits(testConnection,
                LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31))).isEmpty();
        mockServer.verify();
        assertThat(connectionService.getById(testConnection.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_SUSPECT_WRITE");

        // 2回目: 作成前のGETが成功しても印は残り、送信403で権限誤りと確定する
        mockServer.reset();
        mockServer.expect(requestTo(partnerScanUrl(0))).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));
        CanonicalDealResult second = freeeProvider.upsertSalesInvoice(testConnection,
                guardedInvoice("INV-WRITE-403"), AccountingProvider.DealCreateGuard.ADOPT_OWN_OR_REFUSE);
        mockServer.verify();
        assertThat(second.isSuccess()).isFalse();
        assertThat(second.getErrorCode()).isEqualTo("PLAN_LIMITATION");
        assertThat(second.isRetryable()).isFalse();
        assertThat(connectionService.getById(testConnection.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED_WRITE");
    }

    @Test
    @DisplayName("#1711: 書き込みの成功で書き込みの403の印を消すこと")
    void writeSuccess_clearsWriteForbiddenSuspect() {
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspension_kind = 'FORBIDDEN_SUSPECT_WRITE', "
                        + "send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)),
                testConnection.getId());
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(1711L).invoiceNo("INV-WRITE-CLEAR").total(new BigDecimal("200000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("200000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 57111, \"company_id\": 99999, \"amount\": 200000}}",
                        MediaType.APPLICATION_JSON));
        CanonicalDealResult result = freeeProvider.upsertSalesInvoice(testConnection, invoice);
        mockServer.verify();
        assertThat(result.isSuccess()).isTrue();
        IntegrationConnection cleared = connectionService.getById(testConnection.getId());
        assertThat(cleared.getSendSuspensionKind()).isNull();
        assertThat(cleared.getSendSuspendedUntil()).isNull();
    }

    @Test
    @DisplayName("#1711: fetchPaymentsの成功でも403の印を消すこと")
    void fetchPaymentsSuccess_clearsForbiddenSuspect() {
        jdbcTemplate.update("UPDATE m_integration_connection SET send_suspension_kind = 'FORBIDDEN_SUSPECT', "
                        + "send_suspended_until = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(1)),
                testConnection.getId());
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals?company_id=99999&status=settled&limit=100&offset=0"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        com.ses.dto.accounting.PaymentFetchResult result = freeeProvider.fetchPayments(
                testConnection, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31));
        mockServer.verify();
        assertThat(result.isFetchFailed()).isFalse();
        assertThat(connectionService.getById(testConnection.getId()).getSendSuspensionKind()).isNull();
    }


    @Test
    @DisplayName("#1711: 権限不足と分かる書き込み403は書き込み確定になり、GET成功では消えず書き込み成功で消えること")
    void writePermissionForbidden_confirmedWrite_clearedOnlyByWriteSuccess() {
        CanonicalSalesInvoice invoice = CanonicalSalesInvoice.builder()
                .invoiceId(1712L).invoiceNo("INV-WRITE-CONFIRMED").total(new BigDecimal("200000"))
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description("SES請求").amount(new BigDecimal("200000"))
                        .accountItemCode("4001").taxCode("129").build()))
                .build();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.FORBIDDEN)
                        .body("{\"code\": \"user_do_not_have_permission\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        CanonicalDealResult denied = freeeProvider.upsertSalesInvoice(testConnection, invoice);
        mockServer.verify();
        assertThat(denied.isSuccess()).isFalse();
        assertThat(denied.getErrorCode()).isEqualTo("PLAN_LIMITATION");
        assertThat(connectionService.getById(testConnection.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED_WRITE");

        // GETが成功しても書き込みの確定は消えない
        mockServer.reset();
        String depositsUrl = "https://api.freee.co.jp/api/1/wallet_txns?company_id=99999"
                + "&walletable_type=bank_account&entry_side=income"
                + "&start_date=2026-08-01&end_date=2026-08-31&limit=100&offset=0";
        mockServer.expect(requestTo(depositsUrl)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"wallet_txns\": []}", MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.fetchBankDeposits(testConnection,
                LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31))).isEmpty();
        mockServer.verify();
        assertThat(connectionService.getById(testConnection.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED_WRITE");

        // 書き込みが成功したら消える
        mockServer.reset();
        mockServer.expect(requestTo("https://api.freee.co.jp/api/1/deals"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"deal\": {\"id\": 57112, \"company_id\": 99999, \"amount\": 200000}}",
                        MediaType.APPLICATION_JSON));
        CanonicalDealResult created = freeeProvider.upsertSalesInvoice(testConnection, invoice);
        mockServer.verify();
        assertThat(created.isSuccess()).isTrue();
        assertThat(connectionService.getById(testConnection.getId()).getSendSuspensionKind()).isNull();
    }

    @Test
    @DisplayName("#1711: 権限不足と分かる読み取り403は読み取り確定になり、GET成功で消えること")
    void readPermissionForbidden_confirmedRead_clearedByGetSuccess() {
        String depositsUrl = "https://api.freee.co.jp/api/1/wallet_txns?company_id=99999"
                + "&walletable_type=bank_account&entry_side=income"
                + "&start_date=2026-08-01&end_date=2026-08-31&limit=100&offset=0";
        mockServer.expect(requestTo(depositsUrl)).andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.FORBIDDEN)
                        .body("{\"code\": \"user_do_not_have_permission\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> freeeProvider.fetchBankDeposits(testConnection,
                LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31)))
                .isInstanceOf(com.ses.common.exception.BusinessException.class)
                .hasMessage("error.accounting.freeeForbidden");
        mockServer.verify();
        assertThat(connectionService.getById(testConnection.getId()).getSendSuspensionKind())
                .isEqualTo("FORBIDDEN_CONFIRMED");

        mockServer.reset();
        mockServer.expect(requestTo(depositsUrl)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"wallet_txns\": []}", MediaType.APPLICATION_JSON));
        assertThat(freeeProvider.fetchBankDeposits(testConnection,
                LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31))).isEmpty();
        mockServer.verify();
        IntegrationConnection cleared = connectionService.getById(testConnection.getId());
        assertThat(cleared.getSendSuspensionKind()).isNull();
        assertThat(cleared.getSendSuspendedUntil()).isNull();
    }

}
