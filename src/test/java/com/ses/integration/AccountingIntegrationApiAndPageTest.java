package com.ses.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.config.LoginUser;
import com.ses.dto.accounting.IntegrationTokensDto;
import com.ses.entity.*;
import com.ses.service.CustomerService;
import com.ses.service.InvoiceService;
import com.ses.service.integration.ExternalMappingService;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@com.ses.test.EnableDefaultTenantTestContext
class AccountingIntegrationApiAndPageTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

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
    private org.springframework.web.client.RestTemplate restTemplate;

    @Autowired
    private com.ses.mapper.OrganizationUnitMapper organizationUnitMapper;

    @Autowired
    private com.ses.mapper.CostCenterMapper costCenterMapper;

    @Autowired
    private com.ses.mapper.SysUserMapper sysUserMapper;

    @Autowired
    private com.ses.mapper.UserOrganizationMapper userOrganizationMapper;

    @Autowired
    private com.ses.mapper.EngineerMapper engineerMapper;

    @Autowired
    private com.ses.mapper.ProjectMapper projectMapper;

    @Autowired
    private com.ses.mapper.ContractMapper contractMapper;

    @Autowired
    private com.ses.mapper.WorkRecordMapper workRecordMapper;

    @Autowired
    private com.ses.mapper.InvoiceItemMapper invoiceItemMapper;

    @Autowired
    private com.ses.mapper.BpPaymentMapper bpPaymentMapper;

    @Autowired
    private com.ses.mapper.ExpenseRequestMapper expenseRequestMapper;

    @Autowired
    private com.ses.mapper.BankDepositMapper bankDepositMapper;

    @Autowired
    private com.ses.mapper.EngineerAccountLinkMapper engineerAccountLinkMapper;

    @Autowired
    private org.apache.ibatis.session.SqlSessionFactory sqlSessionFactory;

    private IntegrationConnection connection;

    @BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        normalizeMockPrincipal();
        connection = connectionService.getOrCreateConnection("default", 1L, "freee", "accounting");
        IntegrationTokensDto tokens = IntegrationTokensDto.builder()
                .accessToken("test-secret-access-token-999")
                .refreshToken("test-secret-refresh-token-888")
                .tokenType("Bearer")
                .expiresIn(3600L)
                .build();
        connectionService.saveTokens(connection.getId(), tokens, 10001L, "テスト株式会社", 1L);
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    /** 内部HTTP契約に合わせ、@WithMockUserを明示的なtenant付きLoginUserへ変換する。 */
    private void normalizeMockPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getPrincipal() instanceof LoginUser) {
            return;
        }
        String role = authentication.getAuthorities().stream()
                .map(a -> a.getAuthority().startsWith("ROLE_")
                        ? a.getAuthority().substring("ROLE_".length()) : a.getAuthority())
                .findFirst().orElse("管理者");
        SysUser user = new SysUser();
        user.setUsername(authentication.getName());
        user.setPassword("test");
        user.setRole(role);
        user.setStatus(1);
        user.setTenantId("default");
        LoginUser principal = new LoginUser(user, authentication.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    @Test
    @DisplayName("権限制御: 管理者・マネージャーは画面およびAPIにアクセス可能 (200)")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void adminCanAccessPageAndApi() throws Exception {
        mockMvc.perform(get("/accounting/integration"))
                .andExpect(status().isOk())
                .andExpect(view().name("accounting/integration"));

        mockMvc.perform(get("/api/accounting/connections"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data", hasSize(greaterThanOrEqualTo(1))));
    }

    @Test
    @DisplayName("権限制御: 営業・HR・要員ロールは403 Forbiddenで遮断される")
    @WithMockUser(username = "sales_user", roles = {"営業"})
    void salesUserForbidden() throws Exception {
        mockMvc.perform(get("/accounting/integration"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/accounting/connections"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("秘密情報保護: APIレスポンスにencryptedTokensやトークン文字列が含まれない (design §6.2)")
    @WithMockUser(username = "manager_user", roles = {"マネージャー"})
    void secretTokensNotExposedInApiResponse() throws Exception {
        String responseContent = mockMvc.perform(get("/api/accounting/connections"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString();

        assertThat(responseContent).doesNotContain("test-secret-access-token-999");
        assertThat(responseContent).doesNotContain("test-secret-refresh-token-888");
        assertThat(responseContent).doesNotContain("encryptedTokens\":{");
    }

    @Test
    @DisplayName("送信前プレビュー: マッピング未登録・未検証時にreadyToSend=falseと警告が返る (A1/design §6.1)")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void previewValidation_unverifiedMappingBlocksReady() throws Exception {
        // 請求書テストデータ作成
        Customer customer = new Customer();
        customer.setCompanyName("APIテスト顧客");
        customerService.save(customer);

        Invoice invoice = new Invoice();
        invoice.setInvoiceNo("INV-TEST-001");
        invoice.setCustomerId(customer.getId());
        invoice.setBillingMonth("2026-08");
        invoice.setIssuedDate(LocalDate.now());
        invoice.setDueDate(LocalDate.now().plusMonths(1));
        invoice.setSubtotal(new BigDecimal("1000000"));
        invoice.setTax(new BigDecimal("100000"));
        invoice.setTotal(new BigDecimal("1100000"));
        invoice.setTaxRate(new BigDecimal("0.100"));
        invoiceService.save(invoice);

        // プレビュー実行
        mockMvc.perform(get("/api/accounting/preview/sales-invoice/" + invoice.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.payload.invoiceNo").value("INV-TEST-001"))
                .andExpect(jsonPath("$.data.payload.total").value(1100000))
                .andExpect(jsonPath("$.data.mappingChecks.length()").value(3))
                .andExpect(jsonPath("$.data.sendable").value(false));
    }

    @Test
    @DisplayName("マッピング登録と検証実行: verify APIでverifiedAtが更新される")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void mappingCrudAndVerify() throws Exception {
        ExternalMapping mapping = new ExternalMapping();
        mapping.setConnectionId(connection.getId());
        mapping.setObjectType("CUSTOMER_PARTNER");
        mapping.setInternalCode("CUST-TEST-VERIFY");
        mapping.setExternalId("998877");
        mapping.setExternalCode("テスト取引先");

        // 登録
        mockMvc.perform(post("/api/accounting/mappings")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(mapping)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        ExternalMapping saved = mappingService.getMapping(connection.getId(), "CUSTOMER_PARTNER", "CUST-TEST-VERIFY");
        assertThat(saved).isNotNull();
        assertThat(saved.getVerifiedAt()).isNull();

        org.springframework.test.web.client.MockRestServiceServer mockServer =
                org.springframework.test.web.client.MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        mockServer.expect(org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo("https://api.freee.co.jp/api/1/partners/998877?company_id=10001"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.method(HttpMethod.GET))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess("{\"partner\": {\"id\": 998877, \"name\": \"テスト取引先\"}}", MediaType.APPLICATION_JSON));

        // 検証実行 (verifyAndSnapshotMapping)
        mockMvc.perform(post("/api/accounting/mappings/" + saved.getId() + "/verify")
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        ExternalMapping verified = mappingService.getById(saved.getId());
        assertThat(verified.getVerifiedAt()).isNotNull();
    }

    @Test
    @DisplayName("マッピング保存: externalCode/internalId の未送信は保持し、明示空だけクリアする (#604)")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void mappingSave_partialUpdateKeepsOmittedOptionalFields() throws Exception {
        ExternalMapping mapping = new ExternalMapping();
        mapping.setConnectionId(connection.getId());
        mapping.setObjectType("ACCOUNT_SALES");
        mapping.setInternalCode("SALES_PARTIAL_604");
        mapping.setInternalId(4242L);
        mapping.setExternalId("1001");
        mapping.setExternalCode("売上高");
        mappingService.saveOrUpdateMapping(mapping);

        // 未送信: externalCode / internalId を含めない部分更新では既存値を保持する
        java.util.Map<String, Object> omitted = new java.util.HashMap<>();
        omitted.put("connectionId", connection.getId());
        omitted.put("objectType", "ACCOUNT_SALES");
        omitted.put("internalCode", "SALES_PARTIAL_604");
        omitted.put("externalId", "1002");
        mockMvc.perform(post("/api/accounting/mappings")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(omitted)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        ExternalMapping kept = mappingService.getMapping(connection.getId(), "ACCOUNT_SALES", "SALES_PARTIAL_604");
        assertThat(kept.getExternalId()).isEqualTo("1002");
        assertThat(kept.getExternalCode()).isEqualTo("売上高");
        assertThat(kept.getInternalId()).isEqualTo(4242L);

        // 明示クリア: externalCode を空文字で送ると NULL になり、未送信の internalId は保持される
        java.util.Map<String, Object> cleared = new java.util.HashMap<>(omitted);
        cleared.put("externalCode", "");
        mockMvc.perform(post("/api/accounting/mappings")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cleared)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        ExternalMapping afterClear = mappingService.getMapping(connection.getId(), "ACCOUNT_SALES", "SALES_PARTIAL_604");
        assertThat(afterClear.getExternalCode()).isNull();
        assertThat(afterClear.getInternalId()).isEqualTo(4242L);

        // 値更新: 送った値で上書きされる（画面は常に externalCode を送る）
        java.util.Map<String, Object> updated = new java.util.HashMap<>(omitted);
        updated.put("externalCode", "売上高（改）");
        updated.put("internalId", 7777L);
        mockMvc.perform(post("/api/accounting/mappings")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updated)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        ExternalMapping afterUpdate = mappingService.getMapping(connection.getId(), "ACCOUNT_SALES", "SALES_PARTIAL_604");
        assertThat(afterUpdate.getExternalCode()).isEqualTo("売上高（改）");
        assertThat(afterUpdate.getInternalId()).isEqualTo(7777L);
    }

    @Test
    @DisplayName("照合失敗: 以前の検証済みを未検証へ戻し、種別入りの理由を400で返す")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void mappingVerifyFailure_clearsVerifiedAndExplainsReason() throws Exception {
        ExternalMapping mapping = new ExternalMapping();
        mapping.setConnectionId(connection.getId());
        mapping.setObjectType("CUSTOMER_PARTNER");
        mapping.setInternalCode("CUST-TEST-REJECT");
        mapping.setExternalId("112233");
        mappingService.saveOrUpdateMapping(mapping);
        ExternalMapping saved = mappingService.getMapping(connection.getId(), "CUSTOMER_PARTNER", "CUST-TEST-REJECT");
        mappingService.verifyMapping(saved.getId(), "{\"verified\":true}");
        assertThat(mappingService.getById(saved.getId()).getVerifiedAt()).isNotNull();

        org.springframework.test.web.client.MockRestServiceServer mockServer =
                org.springframework.test.web.client.MockRestServiceServer.bindTo(restTemplate).build();
        mockServer.expect(org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo(
                        "https://api.freee.co.jp/api/1/partners/112233?company_id=10001"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withStatus(
                        org.springframework.http.HttpStatus.NOT_FOUND));

        mockMvc.perform(post("/api/accounting/mappings/" + saved.getId() + "/verify").with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                // 汎用文言（入力内容を確認してください）へ潰さず、照合失敗と種別を伝える
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("CUSTOMER_PARTNER")));
        mockServer.verify();

        assertThat(mappingService.getById(saved.getId()).getVerifiedAt()).isNull();
    }

    @Test
    @DisplayName("マッピング保存: 本文の検証済み日時は受け付けず、外部IDが変わったら未検証へ戻す")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void mappingSave_neverTrustsClientVerification_andResetsOnExternalIdChange() throws Exception {
        java.util.Map<String, Object> body = new java.util.HashMap<>();
        body.put("connectionId", connection.getId());
        body.put("objectType", "ACCOUNT_SALES");
        body.put("internalCode", "SALES_DEFAULT");
        body.put("externalId", "4001");
        body.put("verifiedAt", "2026-08-08T10:00:00"); // 照合を経ずに検証済みにしようとする
        mockMvc.perform(post("/api/accounting/mappings").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());
        ExternalMapping saved = mappingService.getMapping(connection.getId(), "ACCOUNT_SALES", "SALES_DEFAULT");
        assertThat(saved.getVerifiedAt()).isNull();

        mappingService.verifyMapping(saved.getId(), "{\"verified\":true}");

        // 表示名だけの変更では検証状態を維持する
        body.remove("verifiedAt");
        body.put("externalCode", "売上高");
        mockMvc.perform(post("/api/accounting/mappings").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());
        assertThat(mappingService.getById(saved.getId()).getVerifiedAt()).isNotNull();

        // 外部IDの変更は未照合のIDなので未検証へ戻す
        body.put("externalId", "4002");
        mockMvc.perform(post("/api/accounting/mappings").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());
        ExternalMapping changed = mappingService.getById(saved.getId());
        assertThat(changed.getExternalId()).isEqualTo("4002");
        assertThat(changed.getVerifiedAt()).isNull();

        // 未知の種別（旧seedの CUSTOMER など）は保存させない
        body.put("objectType", "CUSTOMER");
        mockMvc.perform(post("/api/accounting/mappings").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not("入力内容を確認してください。")));
    }

    @Test
    @DisplayName("送信プレビュー: 必要マッピングの状態を返し、未登録があれば送信不可")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void previewReportsMappingReadiness() throws Exception {
        // 売上送信が使う全社共通接続（legal_entity_id NULL）を接続済みにする
        IntegrationConnection companyWide = connectionService.getOrCreateConnection("default", null, "freee", "accounting");
        connectionService.saveTokens(companyWide.getId(), IntegrationTokensDto.builder()
                .accessToken("test-secret-access-token-777").refreshToken("test-secret-refresh-token-666")
                .tokenType("Bearer").expiresIn(3600L).build(), 10001L, "テスト株式会社", 1L);

        // 請求書を1件用意（顧客マッピング・税区分マッピングは未登録のまま）
        Customer customer = new Customer();
        customer.setCompanyName("プレビュー顧客");
        customerService.save(customer);
        Invoice invoice = new Invoice();
        invoice.setInvoiceNo("INV-PREVIEW-001");
        invoice.setCustomerId(customer.getId());
        invoice.setBillingMonth("2026-08");
        invoice.setIssuedDate(LocalDate.now());
        invoice.setDueDate(LocalDate.now().plusMonths(1));
        invoice.setSubtotal(new BigDecimal("100000"));
        invoice.setTax(new BigDecimal("10000"));
        invoice.setTotal(new BigDecimal("110000"));
        invoice.setTaxRate(new BigDecimal("0.100"));
        invoiceService.save(invoice);

        ExternalMapping account = new ExternalMapping();
        account.setConnectionId(companyWide.getId());
        account.setObjectType("ACCOUNT_SALES");
        account.setInternalCode("SALES_DEFAULT");
        account.setExternalId("4001");
        mappingService.saveOrUpdateMapping(account);
        mappingService.verifyMapping(mappingService.getMapping(companyWide.getId(), "ACCOUNT_SALES", "SALES_DEFAULT").getId(), "{}");

        mockMvc.perform(get("/api/accounting/preview/sales-invoice/" + invoice.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("SALES"))
                .andExpect(jsonPath("$.data.payload.customerCode").value("CUST-" + customer.getId()))
                .andExpect(jsonPath("$.data.payload.details[0].accountItemCode").value("4001"))
                .andExpect(jsonPath("$.data.mappingChecks[0].objectType").value("CUSTOMER_PARTNER"))
                .andExpect(jsonPath("$.data.mappingChecks[0].status").value("MISSING"))
                .andExpect(jsonPath("$.data.mappingChecks[1].status").value("OK"))
                .andExpect(jsonPath("$.data.mappingChecks[2].status").value("MISSING"))
                .andExpect(jsonPath("$.data.connectionReady").value(true))
                // 法人は請求書（顧客）から決まる。全社共通接続なのでOK
                .andExpect(jsonPath("$.data.legalEntityId").value(invoiceService.getById(invoice.getId()).getLegalEntityId()))
                .andExpect(jsonPath("$.data.legalEntityStatus").value("OK"))
                .andExpect(jsonPath("$.data.sendable").value(false));
    }

    @Test
    @DisplayName("#647 未送付の請求書はマッピングが揃っていてもプレビューで理由付き送信不可")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void previewUnsentInvoiceIsBlockedWithReason() throws Exception {
        IntegrationConnection companyWide = connectionService.getOrCreateConnection("default", null, "freee", "accounting");
        connectionService.saveTokens(companyWide.getId(), IntegrationTokensDto.builder()
                .accessToken("test-preview-unsent-access").refreshToken("test-preview-unsent-refresh")
                .tokenType("Bearer").expiresIn(3600L).build(), 10001L, "テスト株式会社", 1L);
        Customer customer = new Customer();
        customer.setCompanyName("未送付プレビュー顧客");
        customerService.save(customer);
        Invoice invoice = new Invoice();
        invoice.setInvoiceNo("INV-PREVIEW-UNSENT");
        invoice.setCustomerId(customer.getId());
        invoice.setBillingMonth("2026-08");
        invoice.setIssuedDate(LocalDate.now());
        invoice.setDueDate(LocalDate.now().plusMonths(1));
        invoice.setSubtotal(new BigDecimal("100000"));
        invoice.setTax(new BigDecimal("10000"));
        invoice.setTotal(new BigDecimal("110000"));
        invoice.setTaxRate(new BigDecimal("0.100"));
        invoice.setStatus("未送付");
        invoiceService.save(invoice);
        for (String[] mapping : new String[][]{
                {"CUSTOMER_PARTNER", "CUST-" + customer.getId(), "3001"},
                {"ACCOUNT_SALES", "SALES_DEFAULT", "4001"},
                {"TAX_SALES_10", "TAX_10", "129"}}) {
            ExternalMapping m = new ExternalMapping();
            m.setConnectionId(companyWide.getId());
            m.setObjectType(mapping[0]);
            m.setInternalCode(mapping[1]);
            m.setExternalId(mapping[2]);
            mappingService.saveOrUpdateMapping(m);
            mappingService.verifyMapping(mappingService.getMapping(companyWide.getId(), mapping[0], mapping[1]).getId(), "{}");
        }

        mockMvc.perform(get("/api/accounting/preview/sales-invoice/" + invoice.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.connectionReady").value(true))
                .andExpect(jsonPath("$.data.mappingChecks[0].status").value("OK"))
                .andExpect(jsonPath("$.data.mappingChecks[1].status").value("OK"))
                .andExpect(jsonPath("$.data.mappingChecks[2].status").value("OK"))
                .andExpect(jsonPath("$.data.blockerMessageKeys[0]").value("error.accounting.invoiceNotSendable"))
                .andExpect(jsonPath("$.data.sendable").value(false));
    }

    @Test
    @DisplayName("freee取引の取消は最新の成功した送信ジョブからだけ受け付ける（取消→再送信後に古い行で新しい取引を消さない）")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void cancelDeal_onlyFromLatestSucceededSendJob() throws Exception {
        long invoiceId = 777_001L;
        IntegrationJob older = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", invoiceId, "idemp-cancel-old", "h-old");
        jobService.claimJob(older.getId());
        jobService.markSucceeded(older.getId(), "50001", "req-old", "売上登録完了");
        IntegrationJob newer = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", invoiceId, "idemp-cancel-new", "h-new");
        jobService.claimJob(newer.getId());
        jobService.markSucceeded(newer.getId(), "50002", "req-new", "売上登録完了");

        mockMvc.perform(post("/api/accounting/jobs/" + older.getId() + "/cancel-deal").with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not("他の操作と競合しました。再読み込みして再試行してください。")));

        IntegrationJob pending = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", 777_002L, "idemp-cancel-pending", "h-p");
        mockMvc.perform(post("/api/accounting/jobs/" + pending.getId() + "/cancel-deal").with(csrf()))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("ジョブ手動リトライとキャンセル")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void jobRetryAndCancel() throws Exception {
        IntegrationJob job = jobService.createJob(
                connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", 888L, "idemp-test-888", "hash888");

        jobService.claimJob(job.getId());
        jobService.markRetryable(job.getId(), "TIMEOUT", "一時的タイムアウト", 300);

        // 手動リトライ (RETRYABLE -> PENDING)
        mockMvc.perform(post("/api/accounting/jobs/" + job.getId() + "/retry")
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        IntegrationJob reset = jobService.getById(job.getId());
        assertThat(reset.getStatus()).isEqualTo("PENDING");

        // キャンセル (PENDING -> CANCELLED)
        mockMvc.perform(post("/api/accounting/jobs/" + job.getId() + "/cancel?reason=テストキャンセル")
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        IntegrationJob cancelled = jobService.getById(job.getId());
        assertThat(cancelled.getStatus()).isEqualTo("CANCELLED");

        // 他テナントのジョブに対する retry/cancel は SQL 境界で 404 (R1-P1-06)
        IntegrationJob otherTenantJob = jobService.createJob(
                connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", 8889L, "idemp-other-tenant-8889", "hash8889",
                null, "other-tenant", null, null);
        jobService.claimJob(otherTenantJob.getId());
        jobService.markRetryable(otherTenantJob.getId(), "TIMEOUT", "一時的タイムアウト", 300);
        mockMvc.perform(post("/api/accounting/jobs/" + otherTenantJob.getId() + "/retry").with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
        mockMvc.perform(post("/api/accounting/jobs/" + otherTenantJob.getId() + "/cancel?reason=REASON_CLIENT_CANCEL").with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    @Test
    @DisplayName("マネージャースコープ空組織境界: 組織未所属マネージャーは0件返却・詳細404 (R1-P1-06 / design §5.2)")
    @WithMockUser(username = "isolated_manager", roles = {"マネージャー"})
    void managerScope_emptyOrgs_returnsZeroRows() throws Exception {
        com.ses.test.TenantTestSecurity.bindAs(
                990001L, "isolated_manager", "default", "マネージャー");
        // 接続一覧: 空リストが返る
        mockMvc.perform(get("/api/accounting/connections"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data", hasSize(0)));

        // ジョブ一覧: 0件返る
        mockMvc.perform(get("/api/accounting/jobs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records", hasSize(0)))
                .andExpect(jsonPath("$.data.total").value(0));

        // マッピング一覧: 0件返る
        mockMvc.perform(get("/api/accounting/mappings?connectionId=" + connection.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data", hasSize(0)));

        // 存在しない、または権限外のジョブ詳細: 404
        mockMvc.perform(get("/api/accounting/jobs/999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    @Test
    @DisplayName("多言語i18nと安定エラーコード検証 (R4-T07 / design §6.3)")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void i18n_fourLanguages_stableReasonCodes() throws Exception {
        String[] languages = {"ja", "en", "zh-CN", "ko"};
        String[] expectedLabels = {"マッピング設定", "Mapping Settings", "映射配置", "매핑 설정"};
        String[] expectedCustomerCodeAttrs = {"顧客コード", "Customer Code", "\u5ba2\u6237\u4ee3\u7801", "고객 코드"};

        for (int i = 0; i < languages.length; i++) {
            // CookieLocaleResolver 経由で locale を切り替え、サーバー解決済みの可視文言がローカライズされること (R1-P1-11)
            String content = mockMvc.perform(get("/accounting/integration")
                            .cookie(new jakarta.servlet.http.Cookie("SES_LOCALE", languages[i])))
                    .andExpect(status().isOk())
                    .andExpect(view().name("accounting/integration"))
                    .andReturn().getResponse().getContentAsString();
            assertThat(content).contains(expectedLabels[i]);
            // i18n 単一翻訳源データコンテナ: 動的表示用キーが data 属性として各言語へ解決されていること
            assertThat(content).contains("id=\"i18n-data\"");
            assertThat(content).contains("data-customer-code=\"" + expectedCustomerCodeAttrs[i] + "\"");
        }

        // ジョブキャンセル時の定型 reasonCode (design §8.3)
        IntegrationJob job = jobService.createJob(
                connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", 777L, "idemp-i18n-777", "hash777");
        mockMvc.perform(post("/api/accounting/jobs/" + job.getId() + "/cancel?reason=REASON_AMOUNT_CORRECTION")
                        .with(csrf())
                        .header("Accept-Language", "en"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        IntegrationJob cancelled = jobService.getById(job.getId());
        assertThat(cancelled.getStatus()).isEqualTo("CANCELLED");
        String eventDetail = jobService.listEvents(job.getId()).stream()
                .map(e -> e.getSafeDetail() != null ? e.getSafeDetail() : "")
                .reduce("", (a, b) -> a + b);
        assertThat(eventDetail).contains("REASON_AMOUNT_CORRECTION");

        // 日本語・未知の取消理由は REASON_OTHER へ正規化され、表示言語に依存しないコードで保存されること
        IntegrationJob job2 = jobService.createJob(
                connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", 778L, "idemp-i18n-778", "hash778");
        mockMvc.perform(post("/api/accounting/jobs/" + job2.getId() + "/cancel?reason=手動キャンセル")
                        .with(csrf())
                        .header("Accept-Language", "ko"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        String eventDetail2 = jobService.listEvents(job2.getId()).stream()
                .map(e -> e.getSafeDetail() != null ? e.getSafeDetail() : "")
                .reduce("", (a, b) -> a + b);
        assertThat(eventDetail2).contains("REASON_OTHER");
        assertThat(eventDetail2).doesNotContain("手動キャンセル");

        // 未知の REASON_* (allow-list 外・PII含む) は REASON_OTHER へ正規化され、未定義値が監査イベントへ保存されないこと (R1-P1-11)
        IntegrationJob job3 = jobService.createJob(
                connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", 779L, "idemp-i18n-779", "hash779");
        mockMvc.perform(post("/api/accounting/jobs/" + job3.getId() + "/cancel?reason=REASON_customer@example.com")
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        String eventDetail3 = jobService.listEvents(job3.getId()).stream()
                .map(e -> e.getSafeDetail() != null ? e.getSafeDetail() : "")
                .reduce("", (a, b) -> a + b);
        assertThat(eventDetail3).contains("REASON_OTHER");
        assertThat(eventDetail3).doesNotContain("REASON_customer@example.com");
        assertThat(eventDetail3).doesNotContain("@example.com");

        // 定義済み5コードはそのまま保存されること (REASON_DUPLICATE)
        IntegrationJob job4 = jobService.createJob(
                connection.getId(), "SALES_INVOICE_SYNC", "INVOICE", 780L, "idemp-i18n-780", "hash780");
        mockMvc.perform(post("/api/accounting/jobs/" + job4.getId() + "/cancel?reason=REASON_DUPLICATE")
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        String eventDetail4 = jobService.listEvents(job4.getId()).stream()
                .map(e -> e.getSafeDetail() != null ? e.getSafeDetail() : "")
                .reduce("", (a, b) -> a + b);
        assertThat(eventDetail4).contains("REASON_DUPLICATE");
    }

    @Test
    @DisplayName("マネージャースコープ非空集合: 他組織・他テナントのジョブ/接続/マッピング/プレビュー/照合がSQL境界で遮断される (R1-P1-06)")
    void managerScope_nonEmptyAllowed_otherOrgAndCrossTenantHidden() throws Exception {
        // --- 組織・マネージャー seeding ---
        Long orgXId = insertOrg("SCOPE-ORG-X", "スコープ組織X", 1L);
        Long orgYId = insertOrg("SCOPE-ORG-Y", "スコープ組織Y", 2L);
        Long managerUserId = insertManagerUser(orgXId);

        // --- 業務母集団 seeding（#638）---
        // 会計側の組織（原価センタ・担当営業の所属・ジョブのorganization_id）はどちらも組織Xにし、
        // 要員の所属だけを X / Y で分ける。原価センタや担当営業で例外を作ると Y が見えてしまう。
        Long ccXId = insertCostCenter("SCOPE-CC-X", "スコープCCX", orgXId);
        // 組織Y（法人2）を作った後の管理者は法人が一意に定まらず顧客作成が fail-closed になるため、
        // 元のテストと同じく法人1に一意に束縛されたマネージャーとして業務データを seeding する。
        SecurityContextHolder.getContext().setAuthentication(loginAuthentication(managerUserId, "マネージャー"));
        Customer cust = new Customer();
        cust.setCompanyName("スコープ顧客");
        cust.setTenantId("default");
        cust.setLegalEntityId(1L);
        customerService.save(cust);
        Long salesUserId = insertSalesUser(orgXId);
        ScopeBusiness businessX = insertScopeBusiness(cust, orgXId, ccXId, salesUserId, "X", "100000");
        ScopeBusiness businessY = insertScopeBusiness(cust, orgYId, ccXId, salesUserId, "Y", "200000");
        Invoice invoiceX = businessX.invoice();
        Invoice invoiceY = businessY.invoice();

        // --- ジョブ seeding (業務母集団の内 / 外 / 他組織 / 他テナント / 帰属不明) ---
        IntegrationJob jobA = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE",
                invoiceX.getId(), "SCOPE-JOB-A", "hash-a", "{\"a\":1}", "default", null, orgXId);
        IntegrationJob jobBpX = jobService.createJob(connection.getId(), "BP_PURCHASE_SYNC", "BP_PAYMENT",
                businessX.bpPayment().getId(), "SCOPE-JOB-BP-X", "hash-bp-x", "{\"bp\":1}", "default", null, orgXId);
        IntegrationJob jobExpenseX = jobService.createJob(connection.getId(), "EXPENSE_DEAL_SYNC", "EXPENSE_REQUEST",
                businessX.expense().getId(), "SCOPE-JOB-EX-X", "hash-ex-x", "{\"ex\":1}", "default", null, orgXId);
        // 担当営業が自組織のため organization_id は組織Xだが、要員は他部門（payloadSnapshot の漏れ）
        IntegrationJob jobLeak = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE",
                invoiceY.getId(), "SCOPE-JOB-LEAK", "hash-leak", "{\"secret\":1}", "default", null, orgXId);
        IntegrationJob jobBpY = jobService.createJob(connection.getId(), "BP_PURCHASE_SYNC", "BP_PAYMENT",
                businessY.bpPayment().getId(), "SCOPE-JOB-BP-Y", "hash-bp-y", "{\"bp\":2}", "default", null, orgXId);
        IntegrationJob jobExpenseY = jobService.createJob(connection.getId(), "EXPENSE_DEAL_SYNC", "EXPENSE_REQUEST",
                businessY.expense().getId(), "SCOPE-JOB-EX-Y", "hash-ex-y", "{\"ex\":2}", "default", null, orgXId);
        IntegrationJob jobUnknown = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE",
                999999L, "SCOPE-JOB-UNKNOWN", "hash-unknown", "{\"u\":1}", "default", null, orgXId);
        IntegrationJob jobB = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE",
                invoiceY.getId(), "SCOPE-JOB-B", "hash-b", "{\"b\":1}", "default", null, orgYId);
        IntegrationJob jobC = jobService.createJob(connection.getId(), "SALES_INVOICE_SYNC", "INVOICE",
                invoiceX.getId(), "SCOPE-JOB-C", "hash-c", "{\"c\":1}", "other-tenant", null, orgXId);

        // マネージャー (username = ローカルID) として認証
        SecurityContextHolder.getContext().setAuthentication(loginAuthentication(managerUserId, "マネージャー"));

        // --- ジョブ一覧: 業務母集団の対象だけ（組織IDだけでは Y・帰属不明が残る） ---
        mockMvc.perform(get("/api/accounting/jobs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.records[?(@.id == " + jobA.getId() + ")]").exists())
                .andExpect(jsonPath("$.data.records[?(@.id == " + jobBpX.getId() + ")]").exists())
                .andExpect(jsonPath("$.data.records[?(@.id == " + jobExpenseX.getId() + ")]").exists())
                .andExpect(jsonPath("$.data.records[?(@.id == " + jobLeak.getId() + ")]").doesNotExist());

        // --- ジョブ詳細: 範囲内OK / 範囲外・帰属不明・他組織・他テナント404 ---
        mockMvc.perform(get("/api/accounting/jobs/" + jobA.getId()))
                .andExpect(jsonPath("$.code").value(200));
        for (IntegrationJob hidden : java.util.List.of(jobLeak, jobBpY, jobExpenseY, jobUnknown, jobB, jobC)) {
            mockMvc.perform(get("/api/accounting/jobs/" + hidden.getId()))
                    .andExpect(jsonPath("$.code").value(404));
        }

        // --- 接続一覧: 許可法人 (1L) と NULL のみ可視、法人2L は不可視 ---
        IntegrationConnection otherLegalConn = connectionService.getOrCreateConnection("default", 2L, "freee", "accounting");
        mockMvc.perform(get("/api/accounting/connections"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[?(@.id == " + connection.getId() + ")]").exists())
                .andExpect(jsonPath("$.data[?(@.id == " + otherLegalConn.getId() + ")]").doesNotExist());

        // --- マッピング: 許可接続のマッピングのみ ---
        ExternalMapping otherMapping = new ExternalMapping();
        otherMapping.setConnectionId(otherLegalConn.getId());
        otherMapping.setObjectType("CUSTOMER_PARTNER");
        otherMapping.setInternalCode("SCOPE-MAP-OTHER");
        otherMapping.setExternalId("9901");
        mappingService.saveOrUpdateMapping(otherMapping);
        mockMvc.perform(get("/api/accounting/mappings?connectionId=" + otherLegalConn.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data", hasSize(0)));
        mockMvc.perform(get("/api/accounting/mappings?connectionId=" + connection.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // --- プレビュー: 業務母集団の内は200 / 原価センタが自組織でも外は404（#638） ---
        SecurityContextHolder.getContext().setAuthentication(loginAuthentication(managerUserId, "マネージャー"));
        mockMvc.perform(get("/api/accounting/preview/sales-invoice/" + invoiceX.getId()))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.payload.invoiceNo").value("INV-SCOPE-X"));
        mockMvc.perform(get("/api/accounting/preview/sales-invoice/" + invoiceY.getId()))
                .andExpect(jsonPath("$.code").value(404));
        mockMvc.perform(get("/api/accounting/preview/bp-purchase/" + businessX.bpPayment().getId()))
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(get("/api/accounting/preview/bp-purchase/" + businessY.bpPayment().getId()))
                .andExpect(jsonPath("$.code").value(404));

        // --- 照合: 組織Xの請求のみ内部母集団へ含まれ、組織Yは除外される ---
        // 照合は全社共通接続 (legal_entity_id NULL) を使用するためトークンを設定
        IntegrationConnection commonConn = connectionService.getOrCreateConnection("default", null, "freee", "accounting");
        IntegrationTokensDto commonTokens = IntegrationTokensDto.builder()
                .accessToken("scope-common-token")
                .refreshToken("scope-common-refresh")
                .tokenType("Bearer")
                .expiresIn(3600L)
                .build();
        connectionService.saveTokens(commonConn.getId(), commonTokens, 10001L, "スコープ共通事業所", 1L);

        org.springframework.test.web.client.MockRestServiceServer reconMock =
                org.springframework.test.web.client.MockRestServiceServer.bindTo(restTemplate).ignoreExpectOrder(true).build();
        // 月次照合はdealsを2回取得する（決済済み・対象月に発生した未決済）
        reconMock.expect(org.springframework.test.web.client.ExpectedCount.manyTimes(),
                        org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo(
                        org.hamcrest.Matchers.containsString("/api/1/deals")))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.method(HttpMethod.GET))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess("{\"deals\": []}", MediaType.APPLICATION_JSON));
        mockMvc.perform(get("/api/accounting/reconciliation?month=2026-08"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.items[?(@.category == 'SALES' && @.internalId == " + invoiceX.getId() + ")]").exists())
                .andExpect(jsonPath("$.data.items[?(@.category == 'SALES' && @.internalId == " + invoiceY.getId() + ")]").doesNotExist())
                .andExpect(jsonPath("$.data.items[?(@.category == 'PURCHASE' && @.internalId == " + businessX.bpPayment().getId() + ")]").exists())
                .andExpect(jsonPath("$.data.items[?(@.category == 'PURCHASE' && @.internalId == " + businessY.bpPayment().getId() + ")]").doesNotExist())
                // scope限定の照合は全社の締め可否を断言しない（#638）
                .andExpect(jsonPath("$.data.scopeLimited").value(true))
                .andExpect(jsonPath("$.data.readyForClosing").value(false));
        reconMock.verify();

        // --- 管理者は業務母集団の外のジョブも従来どおり見る ---
        // MockMvc は先行リクエストの認証を保持するため、管理者認証はリクエストへ明示する。
        mockMvc.perform(get("/api/accounting/jobs").param("size", "100")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                                .authentication(loginAuthentication("admin_user", "管理者"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[?(@.id == " + jobLeak.getId() + ")]").exists());
        SecurityContextHolder.clearContext();
    }

    /**
     * ジョブscopeの帰属判定はSQLのEXISTSで行い、全期間の業務IDをINへ展開しない。
     * 隠れるジョブを可視ジョブより後に作るので、取得後の絞り込みでは1ページ目が空になり、
     * 件数・並び・ページ境界がSQL側で決まっていることも同時に分かる。
     */
    @Test
    @DisplayName("マネージャージョブscope: EXISTS帰属判定で入金・直属・混在明細・帰属不明を分け、件数とページが一致する (#638)")
    void managerScope_jobsExists_depositDirectMixedAndPaging() throws Exception {
        Long orgXId = insertOrg("EXISTS-ORG-X", "EXISTS組織X", 1L);
        Long orgYId = insertOrg("EXISTS-ORG-Y", "EXISTS組織Y", 2L);
        Long managerUserId = insertManagerUser(orgXId);
        Long ccXId = insertCostCenter("EXISTS-CC-X", "EXISTSCCX", orgXId);
        SecurityContextHolder.getContext().setAuthentication(loginAuthentication(managerUserId, "マネージャー"));
        Customer cust = new Customer();
        cust.setCompanyName("EXISTS顧客");
        cust.setTenantId("default");
        cust.setLegalEntityId(1L);
        customerService.save(cust);
        Long salesUserId = insertSalesUser(orgXId);
        // 原価センタ・担当営業は全て自組織X。要員の所属だけが X / Y / 直属(Y) で違う。
        ScopeBusiness businessX = insertScopeBusiness(cust, orgXId, ccXId, salesUserId, "EX", "100000");
        ScopeBusiness businessY = insertScopeBusiness(cust, orgYId, ccXId, salesUserId, "EY", "200000");
        ScopeBusiness businessD = insertScopeBusiness(cust, orgYId, ccXId, salesUserId, "ED", "300000");

        // Dの要員だけマネージャーの直属（組織全体へは広げない）。直属が居る状態で
        // アカウント連携の無いYが NULL 判定で母集団へ入らないこともここで見る。
        com.ses.entity.SysUser directUser = new com.ses.entity.SysUser();
        directUser.setUsername("exists-direct-" + System.nanoTime());
        directUser.setPassword("pass");
        directUser.setRealName("直属要員");
        directUser.setRole("要員");
        directUser.setStatus(1);
        directUser.setTenantId("default");
        sysUserMapper.insert(directUser);
        userOrganizationMapper.insert(com.ses.entity.UserOrganization.builder()
                .tenantId("default")
                .userId(directUser.getId()).organizationId(orgYId).primaryFlag(1)
                .managerUserId(managerUserId)
                .validFrom(java.time.LocalDate.of(2026, 1, 1)).build());
        com.ses.entity.EngineerAccountLink link = new com.ses.entity.EngineerAccountLink();
        link.setTenantId("default");
        link.setEngineerId(businessD.expense().getEngineerId());
        link.setSysUserId(directUser.getId());
        link.setLinkedBy(managerUserId);
        link.setLinkedAt(java.time.LocalDateTime.now());
        engineerAccountLinkMapper.insert(link);

        java.util.function.Function<Long, BankDeposit> deposit = matchedInvoiceId -> {
            BankDeposit d = new BankDeposit();
            d.setFreeeDepositId("exists-" + System.nanoTime());
            d.setDepositDate(java.time.LocalDate.of(2026, 9, 30));
            d.setAmount(new BigDecimal("110000"));
            d.setPayerName("EXISTS顧客");
            d.setStatus(matchedInvoiceId == null ? "未消込" : "消込済");
            d.setMatchedInvoiceId(matchedInvoiceId);
            bankDepositMapper.insert(d);
            return d;
        };
        String key = "EXISTS-JOB-" + System.nanoTime() + "-";
        java.util.concurrent.atomic.AtomicInteger seq = new java.util.concurrent.atomic.AtomicInteger();
        // (jobType, targetType, targetId, tenant, organizationId)
        record JobSpec(String jobType, String targetType, Long targetId, String tenantId, Long organizationId) {
        }
        java.util.function.Function<JobSpec, IntegrationJob> createJob = spec -> jobService.createJob(
                connection.getId(), spec.jobType(), spec.targetType(), spec.targetId(),
                key + seq.incrementAndGet(), "hash-" + seq.get(), "{\"seq\":" + seq.get() + "}",
                spec.tenantId(), null, spec.organizationId());

        // --- 可視（先に作る）: 自組織の請求書・BP支払・経費・消込済み入金と、直属要員の3種 ---
        java.util.List<IntegrationJob> visible = new java.util.ArrayList<>(java.util.List.of(
                createJob.apply(new JobSpec("SALES_INVOICE_SYNC", "INVOICE", businessX.invoice().getId(), "default", orgXId)),
                createJob.apply(new JobSpec("BP_PURCHASE_SYNC", "BP_PAYMENT", businessX.bpPayment().getId(), "default", orgXId)),
                createJob.apply(new JobSpec("EXPENSE_DEAL_SYNC", "EXPENSE_REQUEST", businessX.expense().getId(), "default", orgXId)),
                createJob.apply(new JobSpec("DEPOSIT_RECONCILE_SYNC", "BANK_DEPOSIT",
                        deposit.apply(businessX.invoice().getId()).getId(), "default", orgXId)),
                createJob.apply(new JobSpec("SALES_INVOICE_SYNC", "INVOICE", businessD.invoice().getId(), "default", orgXId)),
                createJob.apply(new JobSpec("BP_PURCHASE_SYNC", "BP_PAYMENT", businessD.bpPayment().getId(), "default", orgXId)),
                createJob.apply(new JobSpec("EXPENSE_DEAL_SYNC", "EXPENSE_REQUEST", businessD.expense().getId(), "default", orgXId))));
        IntegrationJob failed = jobService.getById(visible.get(1).getId());
        failed.setStatus("FAILED");
        jobService.updateById(failed);

        // --- 隠れる（後に作る）---
        // 自組織と他部門の明細が混ざった請求書、明細の無い請求書
        java.util.function.Function<String, Invoice> bareInvoice = suffix -> {
            Invoice invoice = new Invoice();
            invoice.setLegalEntityId(1L);
            invoice.setInvoiceNo("INV-EXISTS-" + suffix);
            invoice.setCustomerId(cust.getId());
            invoice.setBillingMonth("2026-09");
            invoice.setIssuedDate(java.time.LocalDate.of(2026, 9, 15));
            invoice.setDueDate(java.time.LocalDate.of(2026, 10, 15));
            invoice.setSubtotal(new BigDecimal("100000"));
            invoice.setTax(new BigDecimal("10000"));
            invoice.setTotal(new BigDecimal("110000"));
            invoice.setTaxRate(new BigDecimal("0.100"));
            invoice.setCostCenterId(ccXId);
            invoiceService.save(invoice);
            return invoice;
        };
        Invoice mixed = bareInvoice.apply("MIXED");
        for (ScopeBusiness business : java.util.List.of(businessX, businessY)) {
            WorkRecord source = workRecordMapper.selectById(business.bpPayment().getWorkRecordId());
            WorkRecord record = new WorkRecord();
            record.setContractId(source.getContractId());
            record.setWorkMonth("2026-09");
            record.setActualHours(new BigDecimal("160.00"));
            record.setStatus("確定");
            workRecordMapper.insert(record);
            InvoiceItem item = new InvoiceItem();
            item.setInvoiceId(mixed.getId());
            item.setWorkRecordId(record.getId());
            item.setAmount(new BigDecimal("100000"));
            invoiceItemMapper.insert(item);
        }
        ExpenseRequest deletedExpense = new ExpenseRequest();
        deletedExpense.setEngineerId(businessX.expense().getEngineerId());
        deletedExpense.setExpenseNo("EX-EXISTS-DELETED");
        deletedExpense.setCategory("交通費");
        deletedExpense.setExpenseDate(java.time.LocalDate.of(2026, 7, 10));
        deletedExpense.setAmount(new BigDecimal("15000"));
        deletedExpense.setStatus("承認済");
        expenseRequestMapper.insert(deletedExpense);
        expenseRequestMapper.deleteById(deletedExpense.getId());

        java.util.List<IntegrationJob> hidden = new java.util.ArrayList<>(java.util.List.of(
                // 担当営業・原価センタ・ジョブ組織は自組織でも、要員が他部門なら出さない
                createJob.apply(new JobSpec("SALES_INVOICE_SYNC", "INVOICE", businessY.invoice().getId(), "default", orgXId)),
                createJob.apply(new JobSpec("BP_PURCHASE_SYNC", "BP_PAYMENT", businessY.bpPayment().getId(), "default", orgXId)),
                createJob.apply(new JobSpec("EXPENSE_DEAL_SYNC", "EXPENSE_REQUEST", businessY.expense().getId(), "default", orgXId)),
                createJob.apply(new JobSpec("DEPOSIT_RECONCILE_SYNC", "BANK_DEPOSIT",
                        deposit.apply(businessY.invoice().getId()).getId(), "default", orgXId)),
                // 帰属不明: 未消込入金・混在明細・明細なし・存在しない対象・未知の対象種別・削除済み対象
                createJob.apply(new JobSpec("DEPOSIT_RECONCILE_SYNC", "BANK_DEPOSIT",
                        deposit.apply(null).getId(), "default", orgXId)),
                createJob.apply(new JobSpec("SALES_INVOICE_SYNC", "INVOICE", mixed.getId(), "default", orgXId)),
                createJob.apply(new JobSpec("SALES_INVOICE_SYNC", "INVOICE", bareInvoice.apply("EMPTY").getId(), "default", orgXId)),
                createJob.apply(new JobSpec("SALES_INVOICE_SYNC", "INVOICE", 999999L, "default", orgXId)),
                createJob.apply(new JobSpec("PAYMENT_SYNC", "PAYMENT", businessX.invoice().getId(), "default", orgXId)),
                createJob.apply(new JobSpec("EXPENSE_DEAL_SYNC", "EXPENSE_REQUEST", deletedExpense.getId(), "default", orgXId)),
                // 対象は範囲内でもジョブの組織・tenantが違えば出さない
                createJob.apply(new JobSpec("SALES_INVOICE_SYNC", "INVOICE", businessX.invoice().getId(), "default", orgYId)),
                createJob.apply(new JobSpec("SALES_INVOICE_SYNC", "INVOICE", businessX.invoice().getId(), "default", null)),
                createJob.apply(new JobSpec("SALES_INVOICE_SYNC", "INVOICE", businessX.invoice().getId(), "other-tenant", orgXId))));
        IntegrationJob deletedJob = createJob.apply(
                new JobSpec("SALES_INVOICE_SYNC", "INVOICE", businessX.invoice().getId(), "default", orgXId));
        jobService.removeById(deletedJob.getId());
        hidden.add(deletedJob);

        SecurityContextHolder.getContext().setAuthentication(loginAuthentication(managerUserId, "マネージャー"));

        // --- 件数・並び（id降順）・ページ境界 ---
        java.util.List<Long> expected = visible.stream().map(IntegrationJob::getId)
                .sorted(java.util.Comparator.reverseOrder()).toList();
        assertThat(jobIds(get("/api/accounting/jobs").param("size", "100"), expected.size()))
                .containsExactlyElementsOf(expected);
        assertThat(jobIds(get("/api/accounting/jobs").param("size", "3").param("current", "1"), expected.size()))
                .containsExactlyElementsOf(expected.subList(0, 3));
        assertThat(jobIds(get("/api/accounting/jobs").param("size", "3").param("current", "2"), expected.size()))
                .containsExactlyElementsOf(expected.subList(3, 6));
        assertThat(jobIds(get("/api/accounting/jobs").param("size", "3").param("current", "3"), expected.size()))
                .containsExactlyElementsOf(expected.subList(6, 7));

        // --- 絞り込みも同じ境界の中で効く ---
        assertThat(jobIds(get("/api/accounting/jobs").param("targetType", "BANK_DEPOSIT"), 1))
                .containsExactly(visible.get(3).getId());
        assertThat(jobIds(get("/api/accounting/jobs").param("jobType", "EXPENSE_DEAL_SYNC"), 2))
                .containsExactly(visible.get(6).getId(), visible.get(2).getId());
        assertThat(jobIds(get("/api/accounting/jobs").param("status", "FAILED"), 1))
                .containsExactly(visible.get(1).getId());
        assertThat(jobIds(get("/api/accounting/jobs").param("status", "  "), expected.size()))
                .containsExactlyElementsOf(expected);

        // --- 詳細: 一覧とまったく同じ境界 ---
        for (IntegrationJob job : visible) {
            mockMvc.perform(get("/api/accounting/jobs/" + job.getId()))
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.job.id").value(job.getId()));
        }
        for (IntegrationJob job : hidden) {
            mockMvc.perform(get("/api/accounting/jobs/" + job.getId()))
                    .andExpect(jsonPath("$.code").value(404));
        }
        // 直属が居ても他部門の請求書プレビュー（ID集合版の正本）も開かない
        mockMvc.perform(get("/api/accounting/preview/sales-invoice/" + businessY.invoice().getId()))
                .andExpect(jsonPath("$.code").value(404));
        SecurityContextHolder.clearContext();
    }

    /** ジョブ一覧の total を確かめて、描画順のジョブIDを返す。 */
    private java.util.List<Long> jobIds(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            int expectedTotal) throws Exception {
        String body = mockMvc.perform(request)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.total").value(expectedTotal))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        java.util.List<Long> ids = new java.util.ArrayList<>();
        objectMapper.readTree(body).get("data").get("records")
                .forEach(record -> ids.add(record.get("id").asLong()));
        return ids;
    }

    @Test
    @DisplayName("ジョブscopeのSQLはEXISTSで、パラメータは許可組織・直属だけで業務ID集合を持たない")
    void managerScope_jobsSql_hasNoBusinessIdLists() {
        for (String statement : java.util.List.of("selectScopedPage", "selectScopedById")) {
            java.util.Map<String, Object> params = new java.util.HashMap<>();
            params.put("id", 1L);
            params.put("tenantId", "default");
            params.put("status", null);
            params.put("jobType", null);
            params.put("targetType", null);
            params.put("organizationIds", java.util.List.of(11L, 12L));
            params.put("directUserIds", java.util.List.of(13L));
            params.put("asOf", java.time.LocalDate.of(2026, 12, 15));
            org.apache.ibatis.mapping.BoundSql boundSql = sqlSessionFactory.getConfiguration()
                    .getMappedStatement(com.ses.mapper.IntegrationJobMapper.class.getName() + "." + statement)
                    .getBoundSql(params);
            String sql = boundSql.getSql().replaceAll("\\s+", " ");
            assertThat(sql).as(statement).contains("EXISTS")
                    .doesNotContain("target_id IN")
                    .doesNotContain("target_id in");
            // 業務の全期間件数で伸びる入力が無いこと。foreachで展開されるのは組織と直属だけ。
            assertThat(boundSql.getParameterMappings().stream()
                    .map(org.apache.ibatis.mapping.ParameterMapping::getProperty).toList())
                    .as(statement)
                    .noneMatch(property -> property.contains("invoiceIds") || property.contains("contractIds")
                            || property.contains("engineerIds") || property.contains("workRecordIds")
                            || property.contains("targetIds") || property.contains("bpPaymentIds")
                            || property.contains("expenseIds") || property.contains("depositIds"));
            // 組織2件・直属1件で固定の規模に収まる（業務データの件数には依存しない）
            assertThat(boundSql.getParameterMappings()).as(statement + ": " + sql).hasSizeLessThan(80);
        }
    }

    @Test
    @DisplayName("connection cross-tenant: マネージャー一覧/health で他テナント接続がSQL境界により不可視 (R1-P1-06)")
    void connection_crossTenant_hidden_forManager() throws Exception {
        Long orgXId = insertOrg("SCOPE-CONN-ORG", "スコープ接続組織", 1L);
        Long managerUserId = insertManagerUser(orgXId);
        SecurityContextHolder.getContext().setAuthentication(loginAuthentication(managerUserId, "マネージャー"));

        IntegrationConnection otherTenantNull = connectionService.getOrCreateConnection("other-tenant", null, "freee", "accounting");
        IntegrationConnection otherTenantSameLegal = connectionService.getOrCreateConnection("other-tenant", 1L, "freee", "accounting");

        mockMvc.perform(get("/api/accounting/connections"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[?(@.id == " + otherTenantNull.getId() + ")]").doesNotExist())
                .andExpect(jsonPath("$.data[?(@.id == " + otherTenantSameLegal.getId() + ")]").doesNotExist())
                .andExpect(jsonPath("$.data[?(@.id == " + connection.getId() + ")]").exists());

        mockMvc.perform(get("/api/accounting/connections/" + otherTenantNull.getId() + "/health"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
        mockMvc.perform(get("/api/accounting/connections/" + otherTenantSameLegal.getId() + "/health"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));

        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("connection cross-tenant: 管理者のstatus更新も他テナント接続は404 (R1-P1-06)")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void connection_crossTenant_statusUpdate_admin404() throws Exception {
        // 他テナント接続を CONNECTED にしてから、管理者(default tenant)が状態変更を試みる
        IntegrationConnection otherTenant = connectionService.getOrCreateConnection("other-tenant", null, "freee", "accounting");
        connectionService.saveTokens(otherTenant.getId(), IntegrationTokensDto.builder()
                .accessToken("x-other-tenant").refreshToken("x-other-refresh").tokenType("Bearer").expiresIn(3600L).build(),
                90001L, "他テナント事業所", 1L);
        assertThat(connectionService.getById(otherTenant.getId()).getStatus()).isEqualTo("CONNECTED");

        mockMvc.perform(post("/api/accounting/connections/" + otherTenant.getId() + "/status?status=DISCONNECTED")
                        .with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));

        // 状態が変わっていないこと (DISCONNECTED へ遷移していない)
        assertThat(connectionService.getById(otherTenant.getId()).getStatus()).isEqualTo("CONNECTED");

        ExternalMapping otherMapping = new ExternalMapping();
        otherMapping.setConnectionId(otherTenant.getId());
        otherMapping.setObjectType("CUSTOMER_PARTNER");
        otherMapping.setInternalCode("ADMIN-CROSS-TENANT-MAPPING");
        otherMapping.setExternalId("90001");
        mappingService.saveOrUpdateMapping(otherMapping);

        // 管理者でも他tenant mappingのlist/save/verifyは全てSQL境界で不可視/404。
        mockMvc.perform(get("/api/accounting/mappings?connectionId=" + otherTenant.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data", hasSize(0)));
        ExternalMapping crossTenantSave = new ExternalMapping();
        crossTenantSave.setConnectionId(otherTenant.getId());
        crossTenantSave.setObjectType("CUSTOMER_PARTNER");
        crossTenantSave.setInternalCode("ADMIN-CROSS-TENANT-SAVE");
        crossTenantSave.setExternalId("90002");
        mockMvc.perform(post("/api/accounting/mappings").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(crossTenantSave)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
        mockMvc.perform(post("/api/accounting/mappings/" + otherMapping.getId() + "/verify").with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    /** 組織scope検証用の業務データ一式（要員→契約→実績→請求明細／BP支払／経費）。 */
    private record ScopeBusiness(Invoice invoice, BpPayment bpPayment, ExpenseRequest expense) {
    }

    private ScopeBusiness insertScopeBusiness(Customer cust, Long engineerOrgId, Long costCenterId,
                                              Long salesUserId, String suffix, String subtotal) {
        Engineer engineer = new Engineer();
        engineer.setTenantId("default");
        engineer.setLegalEntityId(1L);
        engineer.setFullName("スコープ要員" + suffix);
        engineer.setEmploymentType("正社員");
        engineer.setStatus("稼動中");
        engineer.setOrganizationId(engineerOrgId);
        engineerMapper.insert(engineer);

        Project project = new Project();
        project.setLegalEntityId(1L);
        project.setProjectName("スコープ案件" + suffix);
        project.setCustomerId(cust.getId());
        project.setStatus("募集中");
        projectMapper.insert(project);

        Contract contract = new Contract();
        contract.setTenantId("default");
        contract.setLegalEntityId(1L);
        contract.setContractNo("CON-SCOPE-" + suffix + "-" + System.nanoTime());
        contract.setEngineerId(engineer.getId());
        contract.setProjectId(project.getId());
        contract.setCustomerId(cust.getId());
        contract.setSalesUserId(salesUserId);
        contract.setStartDate(java.time.LocalDate.of(2026, 4, 1));
        contract.setSellingPrice(new BigDecimal(subtotal));
        contract.setCostPrice(new BigDecimal("80000"));
        contract.setStatus("稼動中");
        contractMapper.insert(contract);

        WorkRecord workRecord = new WorkRecord();
        workRecord.setContractId(contract.getId());
        workRecord.setWorkMonth("2026-08");
        workRecord.setActualHours(new BigDecimal("160.00"));
        workRecord.setStatus("確定");
        workRecordMapper.insert(workRecord);

        Invoice invoice = new Invoice();
        invoice.setLegalEntityId(1L);
        invoice.setInvoiceNo("INV-SCOPE-" + suffix);
        invoice.setCustomerId(cust.getId());
        invoice.setBillingMonth("2026-08");
        invoice.setIssuedDate(java.time.LocalDate.of(2026, 8, 15));
        invoice.setDueDate(java.time.LocalDate.of(2026, 9, 15));
        invoice.setSubtotal(new BigDecimal(subtotal));
        invoice.setTax(new BigDecimal(subtotal).multiply(new BigDecimal("0.100")));
        invoice.setTotal(invoice.getSubtotal().add(invoice.getTax()));
        invoice.setTaxRate(new BigDecimal("0.100"));
        invoice.setCostCenterId(costCenterId);
        invoiceService.save(invoice);

        InvoiceItem item = new InvoiceItem();
        item.setInvoiceId(invoice.getId());
        item.setWorkRecordId(workRecord.getId());
        item.setAmount(new BigDecimal(subtotal));
        invoiceItemMapper.insert(item);

        BpPayment bpPayment = new BpPayment();
        bpPayment.setWorkRecordId(workRecord.getId());
        bpPayment.setAmount(new BigDecimal("80000"));
        bpPayment.setStatus("承認済");
        bpPayment.setPayeeCompanyName("スコープBP" + suffix);
        bpPayment.setCostCenterId(costCenterId);
        bpPaymentMapper.insert(bpPayment);

        ExpenseRequest expense = new ExpenseRequest();
        expense.setEngineerId(engineer.getId());
        expense.setExpenseNo("EX-SCOPE-" + suffix);
        expense.setCategory("交通費");
        expense.setExpenseDate(java.time.LocalDate.of(2026, 7, 10));
        expense.setAmount(new BigDecimal("15000"));
        expense.setStatus("承認済");
        expenseRequestMapper.insert(expense);
        return new ScopeBusiness(invoice, bpPayment, expense);
    }

    private Long insertSalesUser(Long orgId) {
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setUsername("scope-sales-" + System.nanoTime());
        user.setPassword("pass");
        user.setRealName("スコープ営業");
        user.setRole("営業");
        user.setStatus(1);
        user.setTenantId("default");
        sysUserMapper.insert(user);
        userOrganizationMapper.insert(com.ses.entity.UserOrganization.builder()
                .tenantId("default")
                .userId(user.getId()).organizationId(orgId).primaryFlag(1)
                .validFrom(java.time.LocalDate.of(2026, 1, 1)).build());
        return user.getId();
    }

    private Long insertOrg(String code, String name, Long legalEntityId) {
        com.ses.entity.OrganizationUnit org = new com.ses.entity.OrganizationUnit();
        org.setTenantId(1L); org.setLegalEntityId(legalEntityId); org.setCode(code); org.setName(name);
        org.setType("部門"); org.setValidFrom(java.time.LocalDate.of(2026, 1, 1)); org.setStatus("有効"); org.setVersion(0);
        organizationUnitMapper.insert(org);
        return org.getId();
    }

    private Long insertCostCenter(String code, String name, Long organizationId) {
        com.ses.entity.CostCenter cc = new com.ses.entity.CostCenter();
        cc.setCode(code); cc.setName(name); cc.setOrganizationId(organizationId);
        cc.setValidFrom(java.time.LocalDate.of(2026, 1, 1)); cc.setStatus("有効"); cc.setVersion(0);
        costCenterMapper.insert(cc);
        return cc.getId();
    }

    private Long insertManagerUser(Long orgId) {
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setUsername("scope-manager-" + System.nanoTime());
        user.setPassword("pass");
        user.setRealName("スコープマネージャー");
        user.setRole("マネージャー");
        user.setStatus(1);
        user.setTenantId("default");
        sysUserMapper.insert(user);
        userOrganizationMapper.insert(com.ses.entity.UserOrganization.builder()
                .userId(user.getId()).organizationId(orgId).primaryFlag(1)
                .validFrom(java.time.LocalDate.of(2026, 1, 1)).build());
        return user.getId();
    }

    private Authentication loginAuthentication(Long userId, String role) {
        SysUser user = sysUserMapper.selectById(userId);
        user.setRole(role);
        user.setTenantId("default");
        LoginUser principal = new LoginUser(user,
                java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role)));
        return new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
    }

    private Authentication loginAuthentication(String username, String role) {
        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPassword("test");
        user.setRole(role);
        user.setStatus(1);
        user.setTenantId("default");
        LoginUser principal = new LoginUser(user,
                java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role)));
        return new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
    }

    @Autowired
    private com.ses.mapper.ContractMapper contractMapperForCandidates;

    @Autowired
    private com.ses.mapper.WorkRecordMapper workRecordMapperForCandidates;

    @Autowired
    private com.ses.mapper.BpPaymentMapper bpPaymentMapperForCandidates;

    /** 顧客→契約→工数実績→BP支払を指定tenantで作る（BP支払はtenant列を持たず、この連鎖でtenantが決まる）。 */
    private com.ses.entity.BpPayment insertBpPaymentOwnedBy(String tenantId, String label) {
        Customer customer = new Customer();
        customer.setCompanyName("送信候補テスト顧客-" + label);
        customer.setTenantId(tenantId);
        customerService.save(customer);

        com.ses.entity.Contract contract = new com.ses.entity.Contract();
        contract.setContractNo("CON-CAND-" + label + "-" + java.util.UUID.randomUUID().toString().substring(0, 8));
        contract.setEngineerId(1L);
        contract.setProjectId(1L);
        contract.setCustomerId(customer.getId());
        contract.setTenantId(tenantId);
        contract.setLegalEntityId(1L);
        contract.setContractType("準委任");
        contract.setStatus("稼動中");
        contract.setStartDate(LocalDate.of(2026, 1, 1));
        contract.setEndDate(LocalDate.of(2026, 12, 31));
        contract.setSellingPrice(new BigDecimal("900000"));
        contract.setCostPrice(new BigDecimal("800000"));
        contractMapperForCandidates.insert(contract);

        com.ses.entity.WorkRecord workRecord = new com.ses.entity.WorkRecord();
        workRecord.setContractId(contract.getId());
        workRecord.setWorkMonth("2026-08");
        workRecord.setActualHours(new BigDecimal("160.00"));
        workRecordMapperForCandidates.insert(workRecord);

        com.ses.entity.BpPayment payment = new com.ses.entity.BpPayment();
        payment.setWorkRecordId(workRecord.getId());
        payment.setPayeeCompanyName("送信候補テストBP-" + label);
        payment.setAmount(new BigDecimal("800000"));
        payment.setStatus("未払");
        bpPaymentMapperForCandidates.insert(payment);
        return payment;
    }

    @Test
    @DisplayName("BP仕入の送信候補・プレビュー・送信は現在tenantのBP支払だけを対象にする（他tenantの支払先・金額を返さない）")
    @WithMockUser(username = "admin_user", roles = {"管理者"})
    void bpPurchaseSendCandidates_areTenantScoped() throws Exception {
        com.ses.entity.BpPayment own = insertBpPaymentOwnedBy("default", "OWN");
        com.ses.entity.BpPayment other = insertBpPaymentOwnedBy("other-tenant", "OTHER");

        String body = mockMvc.perform(get("/api/accounting/send-candidates").param("kind", "purchase"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        com.fasterxml.jackson.databind.JsonNode candidates = objectMapper.readTree(body).get("data");
        java.util.List<Long> ids = new java.util.ArrayList<>();
        candidates.forEach(c -> ids.add(c.get("id").asLong()));
        assertThat(ids).contains(own.getId()).doesNotContain(other.getId());
        assertThat(body).doesNotContain("送信候補テストBP-OTHER");
        // 候補の金額は税抜800,000円ではなく、プレビュー・送信と同じ税込880,000円（#1565）
        candidates.forEach(c -> {
            if (c.get("id").asLong() == own.getId()) {
                assertThat(c.get("amount").decimalValue()).isEqualByComparingTo("880000");
            }
        });

        // 他tenantのBP支払はプレビューも送信も見つからない扱い（存在を推測させない）
        mockMvc.perform(get("/api/accounting/preview/bp-purchase/" + other.getId()))
                .andExpect(jsonPath("$.code").value(404));
        mockMvc.perform(post("/api/accounting/sync/bp-purchase/" + other.getId()).with(csrf()))
                .andExpect(jsonPath("$.code").value(404));
        assertThat(jobService.getLatestJob("BP_PAYMENT", other.getId(), "BP_PURCHASE_SYNC")).isNull();
    }
}
