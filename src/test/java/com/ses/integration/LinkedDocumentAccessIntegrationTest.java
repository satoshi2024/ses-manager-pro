package com.ses.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.BaseIntegrationTest;
import com.ses.config.LoginUser;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.entity.Customer;
import com.ses.entity.Quotation;
import com.ses.entity.SysUser;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.service.DocumentService;
import com.ses.service.MenuCacheService;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * #1507: 見積書などの文書は、文書台帳の一覧・詳細・ダウンロード・一括ZIPの可否が全て一致し、元の業務の画面と
 * 同じ人にだけ見えること、開いた種別の法的ホールドと廃棄申請は管理者だけであることを、実際の権限で確かめる。
 */
@Sql("/sql/engineer-schema-h2.sql")
class LinkedDocumentAccessIntegrationTest extends BaseIntegrationTest {

    private static final long USER_ID = 1507L;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private DocumentService documentService;
    @Autowired
    private CustomerMapper customerMapper;
    @Autowired
    private QuotationMapper quotationMapper;
    @MockitoBean
    private OrganizationScopeService organizationScopeService;
    @MockitoSpyBean
    private SystemConfigService systemConfigService;

    @Autowired
    private MenuCacheService menuCacheService;

    private Long customerId;

    @BeforeEach
    void setUp() {
        // 本番の既定の付与と同じ。H2の種データには文書台帳・見積などのメニューが無い。
        menu("document-archive", "/document", "/api/documents", "管理者", "営業", "HR", "マネージャー");
        menu("quotation", "/quotation", "/api/quotations", "管理者", "営業", "マネージャー");
        menuCacheService.invalidate();
        customerId = customer("default");
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(organizationScopeService.allowedCustomerIds(any())).thenReturn(Set.of());
        when(organizationScopeService.allowedEngineerIds(any())).thenReturn(Set.of());
    }

    @AfterEach
    void clear() {
        menuCacheService.invalidate();
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @ParameterizedTest
    @CsvSource({"管理者, true", "営業, true", "HR, false", "マネージャー, true"})
    void 見積書は見積の画面を開ける人にだけ見える(String role, boolean visible) throws Exception {
        assertVisibility(document("QUOTATION", "QUOTATION", quotation(customerId, null)), role, visible);
    }

    @Test
    void マネージャーは顧客か要員が範囲内の見積書だけを開ける() throws Exception {
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        Long outside = document("QUOTATION", "QUOTATION", quotation(customer("default"), 902L));
        Long byCustomer = document("QUOTATION", "QUOTATION", quotation(customerId, null));
        Long byEngineer = document("QUOTATION", "QUOTATION", quotation(customer("default"), 901L));
        assertVisibility(byCustomer, "マネージャー", false);

        when(organizationScopeService.allowedCustomerIds(any())).thenReturn(Set.of(customerId));
        when(organizationScopeService.allowedEngineerIds(any())).thenReturn(Set.of(901L));
        assertVisibility(byCustomer, "マネージャー", true);
        assertVisibility(byEngineer, "マネージャー", true);
        assertVisibility(outside, "マネージャー", false);
    }

    @Test
    void 担当データだけの営業は担当外の見積書を開けない() throws Exception {
        doReturn("true").when(systemConfigService).getString(eq("scope.sales-own-data-only"), any());
        assertVisibility(document("QUOTATION", "QUOTATION", quotation(customerId, null)), "営業", false);
    }

    @Test
    void 削除した見積と別tenantの見積の文書は一覧にも詳細にも出ない() throws Exception {
        Long deleted = quotation(customerId, null);
        Long deletedDocument = document("QUOTATION", "QUOTATION", deleted);
        quotationMapper.deleteById(deleted);
        assertVisibility(deletedDocument, "営業", false);
        assertVisibility(document("QUOTATION", "QUOTATION", quotation(customer("tenant-b"), null)), "営業", false);
    }

    @Test
    void 要員は文書台帳を開けない() throws Exception {
        Long id = document("QUOTATION", "QUOTATION", quotation(customerId, null));
        for (String url : List.of("/api/documents", "/api/documents/" + id, "/api/documents/" + id + "/versions/1/download")) {
            assertThat(perform(get(url), "要員").getStatus()).as(url).isEqualTo(403);
        }
    }

    /** 一覧・詳細・ダウンロード・一括ZIPの可否が一致し、管理者以外は操作できない。 */
    private void assertVisibility(Long documentId, String role, boolean visible) throws Exception {
        String title = "確認文書" + documentId;
        List<Long> listed = new ArrayList<>();
        JsonNode page = json("/api/documents?pageSize=1000", role).get("data");
        page.get("records").forEach(row -> listed.add(row.get("id").asLong()));
        assertThat(listed.contains(documentId)).as(role + "の一覧").isEqualTo(visible);
        assertThat(page.get("total").asLong()).as(role + "の件数").isEqualTo(listed.size());

        String detail = "/api/documents/" + documentId;
        assertThat(perform(get(detail), role).getStatus()).as(role + "の詳細").isEqualTo(visible ? 200 : 403);
        assertThat(perform(get(detail + "/versions/1/download"), role).getStatus())
                .as(role + "のダウンロード").isEqualTo(visible ? 200 : 403);
        assertThat(manifest(role).contains(title)).as(role + "の一括ZIP").isEqualTo(visible);

        boolean admin = "管理者".equals(role);
        if (visible) {
            assertThat(json(detail, role).at("/data/operable").asBoolean()).isEqualTo(admin);
        }
        if (!admin) {
            for (String operation : List.of("/legal-hold?hold=true", "/legal-hold?hold=false", "/disposal?reason=x")) {
                assertThat(perform(post(detail + operation).with(csrf()), role).getStatus())
                        .as(role + operation).isEqualTo(403);
            }
        }
    }

    private String manifest(String role) throws Exception {
        byte[] zip = perform(get("/api/documents/export/zip"), role).getContentAsByteArray();
        StringBuilder text = new StringBuilder();
        try (var in = new java.util.zip.ZipInputStream(new ByteArrayInputStream(zip))) {
            for (var entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                text.append(entry.getName()).append('\n')
                        .append(new String(in.readAllBytes(), StandardCharsets.UTF_8)).append('\n');
            }
        }
        return text.toString();
    }

    private JsonNode json(String url, String role) throws Exception {
        return objectMapper.readTree(perform(get(url), role).getContentAsString(StandardCharsets.UTF_8));
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request, String role) throws Exception {
        SecurityContextHolder.clearContext();
        return mockMvc.perform(request.with(authentication(user(role)))).andReturn().getResponse();
    }

    private Long document(String documentType, String targetType, Long targetId) {
        AccountingTenantContextHolder.setTenantId("default");
        SecurityContextHolder.getContext().setAuthentication(user("管理者"));
        try {
            Long id = documentService.registerGenerated(DocumentRegisterRequest.builder()
                    .documentType(documentType).title("確認文書").sourceType("GENERATED")
                    .businessKey("ISSUE1507:" + documentType + ":" + targetId).versionDiscriminator("v1")
                    .direction("OUTGOING").originalName("a.pdf").contentType("application/pdf")
                    .transactionDate(java.time.LocalDate.of(2026, 10, 1)).createdBy(USER_ID)
                    .targetType(targetType).targetId(targetId).build(),
                    new ByteArrayInputStream("PDF".getBytes(StandardCharsets.UTF_8))).getId();
            jdbcTemplate.update("UPDATE t_document SET title = ?, status = 'CONFIRMED' WHERE id = ?", "確認文書" + id, id);
            return id;
        } finally {
            SecurityContextHolder.clearContext();
            AccountingTenantContextHolder.clear();
        }
    }

    private void menu(String key, String path, String api, String... roles) {
        jdbcTemplate.update("DELETE FROM t_role_menu WHERE menu_id IN (SELECT id FROM m_menu WHERE menu_key = ?)", key);
        jdbcTemplate.update("DELETE FROM m_menu WHERE menu_key = ?", key);
        jdbcTemplate.update("INSERT INTO m_menu (menu_key, menu_name, path_prefix, api_prefix, sort_order) "
                + "VALUES (?, ?, ?, ?, 90)", key, key, path, api);
        for (String role : roles) {
            jdbcTemplate.update("INSERT INTO t_role_menu (role, menu_id) SELECT ?, id FROM m_menu WHERE menu_key = ?",
                    role, key);
        }
    }

    private Long customer(String tenantId) {
        Customer customer = new Customer();
        customer.setTenantId(tenantId);
        customer.setCompanyName("確認顧客");
        customerMapper.insert(customer);
        return customer.getId();
    }

    private Long quotation(Long customerId, Long engineerId) {
        Quotation quotation = new Quotation();
        quotation.setQuotationNo("Q-" + System.nanoTime());
        quotation.setCustomerId(customerId);
        quotation.setEngineerId(engineerId);
        quotation.setTitle("確認見積");
        quotation.setUnitPrice(java.math.BigDecimal.valueOf(600000));
        quotation.setStatus("下書き");
        quotationMapper.insert(quotation);
        return quotation.getId();
    }

    private static Authentication user(String role) {
        SysUser user = new SysUser();
        user.setId(USER_ID);
        user.setUsername("issue1507");
        user.setRole(role);
        user.setStatus(1);
        user.setTenantId("default");
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
        return new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities, "default"), null, authorities);
    }
}
