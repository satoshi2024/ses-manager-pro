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
import com.ses.service.document.LinkedDocumentAccess;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.LegalEntityContextService;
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

    @MockitoSpyBean
    private AuthorizationService authorizationService;

    @MockitoSpyBean
    private LegalEntityContextService legalEntityContextService;

    private Long customerId;
    private Long contractId;

    @BeforeEach
    void setUp() {
        // 本番の既定の付与と同じ。H2の種データには文書台帳・見積などのメニューが無い。
        menu("document-archive", "/document", "/api/documents", "管理者", "営業", "HR", "マネージャー");
        menu("quotation", "/quotation", "/api/quotations", "管理者", "営業", "マネージャー");
        menu("invoice", "/invoice", "/api/invoices", "管理者", "営業", "マネージャー");
        menu("work-record", "/work-record", "/api/work-records", "管理者", "営業", "HR", "マネージャー");
        menuCacheService.invalidate();
        customerId = customer("default");
        doReturn(1L).when(legalEntityContextService).requireCurrentLegalEntityId();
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

    @ParameterizedTest
    @CsvSource({
            "INVOICE_OUT, INVOICE, 管理者, true", "INVOICE_OUT, INVOICE, 営業, true",
            "INVOICE_OUT, INVOICE, HR, false", "INVOICE_OUT, INVOICE, マネージャー, true",
            "WORK_REPORT, WORK_RECORD, 管理者, true", "WORK_REPORT, WORK_RECORD, 営業, true",
            "WORK_REPORT, WORK_RECORD, HR, true", "WORK_REPORT, WORK_RECORD, マネージャー, true",
            "BP_ORDER, BP_ORDER, 管理者, true", "BP_ORDER, BP_ORDER, 営業, true", "BP_ORDER_ACK, BP_ORDER, マネージャー, true",
            "BP_SUBMISSION, BP_PAYMENT, 管理者, true", "BP_SUBMISSION, BP_PAYMENT, 営業, true",
            "BP_SUBMISSION, BP_PAYMENT, HR, false", "BP_SUBMISSION, BP_PAYMENT, マネージャー, true"
    })
    void 業務の文書は元の画面を開ける人にだけ見える(String documentType, String targetType, String role, boolean visible)
            throws Exception {
        assertVisibility(document(documentType, targetType, target(targetType)), role, visible);
    }

    @ParameterizedTest
    @CsvSource({"INVOICE_OUT, INVOICE", "WORK_REPORT, WORK_RECORD", "BP_ORDER, BP_ORDER", "BP_ORDER_ACK, BP_ORDER",
            "BP_SUBMISSION, BP_PAYMENT"})
    void マネージャーは対象が範囲内の業務文書だけを開ける(String documentType, String targetType) throws Exception {
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedContractIds(any())).thenReturn(Set.of());
        when(organizationScopeService.allowedInvoiceIds(any())).thenReturn(Set.of());
        Long target = target(targetType);
        Long document = document(documentType, targetType, target);
        assertVisibility(document, "マネージャー", false);

        when(organizationScopeService.allowedContractIds(any())).thenReturn(Set.of(contractId));
        when(organizationScopeService.allowedInvoiceIds(any())).thenReturn(Set.of(target));
        assertVisibility(document, "マネージャー", true);
        Long outside = document(documentType, targetType, target(targetType));
        assertVisibility(outside, "マネージャー", false);
    }

    @Test
    void 原価を見られない人にはBP注文書を見せない() throws Exception {
        doReturn(false).when(authorizationService).isAllowed(any(), eq("contract.cost.view"));
        assertVisibility(document("BP_ORDER", "BP_ORDER", target("BP_ORDER")), "営業", false);
    }

    @ParameterizedTest
    @CsvSource({"ISSUER_IMAGE, ISSUER_PROFILE", "CERTIFICATION_EVIDENCE, CERTIFICATION_RECORD", "MANAGEMENT_REPORT,", "GL_PERIOD_ARCHIVE,"})
    void 専用の画面で開く文書は管理者以外の一覧に出さない(String documentType, String targetType) throws Exception {
        Long id = document(documentType, targetType, targetType == null ? null : 1L);
        for (String role : List.of("営業", "HR", "マネージャー")) {
            assertVisibility(id, role, false);
        }
    }

    /** 再発防止: 文書を登録するときの紐付け先には、見せる規則か「一覧から隠す」のどちらかが必ずある。 */
    @Test
    void 登録で使う紐付け先は全て閲覧の規則を持つ() throws Exception {
        String rules = java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/java/com/ses/service/impl/DocumentServiceImpl.java"));
        // 専用種別ACL（労働条件通知書・領収書）が、紐付け先を見る前に文書種別で判定する。
        Set<String> decidedByDocumentType = Set.of("CANDIDATE", "EXPENSE_REQUEST");
        java.util.regex.Pattern registration = java.util.regex.Pattern.compile(
                "(?:\\.targetType\\(|LINK_TARGET\\w* = |ocument\\w*\\.link\\()([^;]*?)(?:;|\\n\\s+\\.)");
        Set<String> used = new java.util.TreeSet<>();
        try (var files = java.nio.file.Files.walk(java.nio.file.Path.of("src/main/java"))) {
            for (var file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String source = java.nio.file.Files.readString(file);
                if (!source.contains("DocumentRegisterRequest") && !source.contains("ocumentLinkCommandService")) {
                    continue;
                }
                var match = registration.matcher(source);
                while (match.find()) {
                    var literal = java.util.regex.Pattern.compile("\"([A-Z_]{3,})\"").matcher(match.group(1));
                    while (literal.find()) {
                        used.add(literal.group(1));
                    }
                }
            }
        }
        assertThat(used).contains("QUOTATION", "INVOICE", "WORK_RECORD", "BP_ORDER", "BP_PAYMENT", "CONTRACT", "ENGINEER");
        assertThat(used).allSatisfy(type -> assertThat(LinkedDocumentAccess.covers(type)
                || rules.contains("\"" + type + "\".equals(type)") || decidedByDocumentType.contains(type))
                .as(type + " の閲覧の規則").isTrue());
    }

    @Test
    void 要員は文書台帳を開けない() throws Exception {
        Long id = document("QUOTATION", "QUOTATION", quotation(customerId, null));
        for (String url : List.of("/api/documents", "/api/documents/" + id, "/api/documents/" + id + "/versions/1/download")) {
            assertThat(perform(get(url), "要員").getStatus()).as(url).isEqualTo(403);
        }
    }

    /** 一覧・詳細・ダウンロード・一括ZIPの可否が一致し、管理者以外は操作できない。 */
    @ParameterizedTest
    @CsvSource({"管理者, true", "営業, true", "HR, false", "マネージャー, true"})
    void BP向けがある契約の契約書は原価を見られる人にだけ見える(String role, boolean visible) throws Exception {
        target("BP_ORDER");
        Long id = document("CONTRACT", "CONTRACT", contractId);
        contractDocument(contractId, "CUSTOMER");
        assertContractVisibility(id, role, true);

        contractDocument(contractId, "BP");

        assertContractVisibility(id, role, visible);
    }

    @ParameterizedTest
    @CsvSource({"管理者, 200", "営業, 200", "HR, 403", "マネージャー, 200"})
    void 契約書のPDFもBP向けは原価を見られる人だけが開ける(String role, int expected) throws Exception {
        menu("contract-document", "/contract", "/api/contract-documents", "管理者", "営業", "HR", "マネージャー");
        menuCacheService.invalidate();
        contractWithEngineer();
        Long customerDocument = contractDocument(contractId, "CUSTOMER");
        Long bpDocument = contractDocument(contractId, "BP");

        // PDFの実体は無いので、許可された人は権限のエラー以外になる。
        assertThat(perform(get("/api/contract-documents/" + customerDocument + "/artifacts/source"), role).getStatus())
                .isNotEqualTo(403);
        for (String kind : List.of("source", "signed")) {
            var response = perform(get("/api/contract-documents/" + bpDocument + "/artifacts/" + kind), role);
            assertThat(response.getStatus() == 403).as(kind + response.getContentAsString(StandardCharsets.UTF_8))
                    .isEqualTo(expected == 403);
        }
    }

    /** #1869: 勤怠配下のBP支払は、勤怠だけを開けるHRへ原価（支払額）を出さない。 */
    @ParameterizedTest
    @CsvSource({"管理者, 200", "営業, 200", "HR, 403", "マネージャー, 200"})
    void BP支払の階層は請求と原価を見られる人だけが開ける(String role, int expected) throws Exception {
        contractWithEngineer();
        Long workRecordId = workRecord();
        String url = "/api/work-records/" + workRecordId + "/bp-payments";

        var opened = perform(get(url), role);
        assertThat(opened.getStatus()).as(opened.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(expected);
        int posted = perform(post(url).with(csrf()).contentType("application/json")
                .content("{\"amount\":1000}"), role).getStatus();
        // 許可された人は、BP会社が無いことの入力エラーまで進む。
        assertThat(posted).isEqualTo(expected == 403 ? 403 : 400);
    }

    private void assertContractVisibility(Long documentId, String role, boolean visible) throws Exception {
        List<Long> listed = new ArrayList<>();
        json("/api/documents?pageSize=1000", role).get("data").get("records")
                .forEach(row -> listed.add(row.get("id").asLong()));
        assertThat(listed.contains(documentId)).as(role + "の一覧").isEqualTo(visible);
        String detail = "/api/documents/" + documentId;
        assertThat(perform(get(detail), role).getStatus()).as(role + "の詳細").isEqualTo(visible ? 200 : 403);
        assertThat(perform(get(detail + "/versions/1/download"), role).getStatus())
                .as(role + "のダウンロード").isEqualTo(visible ? 200 : 403);
        assertThat(manifest(role).contains("files/" + documentId + "_v1_")).as(role + "の一括ZIP").isEqualTo(visible);
        SecurityContextHolder.getContext().setAuthentication(user(role));
        AccountingTenantContextHolder.setTenantId("default");
        assertThat(documentService.findAccessibleDocumentIds(List.of(documentId)).contains(documentId))
                .as(role + "の一括判定").isEqualTo(visible);
    }

    /** 契約の範囲の判定は、同じtenantの要員・案件・顧客が揃った契約だけを認める。 */
    private void contractWithEngineer() {
        Long engineerId = insert("INSERT INTO t_engineer (tenant_id, full_name, status, legal_entity_id) "
                + "VALUES ('default', '確認要員', '稼動中', 1)");
        Long projectId = insert("INSERT INTO t_project (project_name, customer_id, legal_entity_id) "
                + "VALUES ('確認案件', " + customerId + ", 1)");
        contractId = insert("INSERT INTO t_contract (contract_no, customer_id, engineer_id, project_id, status, tenant_id, "
                + "start_date) VALUES ('C-" + System.nanoTime() + "', " + customerId + ", " + engineerId + ", " + projectId
                + ", '稼動中', 'default', DATE '2026-04-01')");
    }

    private Long contractDocument(Long contractId, String audience) {
        Long templateId = insert("INSERT INTO m_contract_template (name, contract_type, html_content, version, active_flag, "
                + "audience) VALUES ('確認', '準委任', '<p>x</p>', 1, 1, '" + audience + "')");
        return insert("INSERT INTO t_contract_document (contract_id, template_id, template_version, rendered_html, status, "
                + "recipient_name, recipient_email) VALUES (" + contractId + ", " + templateId
                + ", 1, '<p>x</p>', '下書き', '確認', 'a@example.invalid')");
    }

    private void assertVisibility(Long documentId, String role, boolean visible) throws Exception {
        // 番号の前方一致（1 と 13 など）で別の文書を拾わないよう、区切りまで含めて探す。
        String zipEntry = "files/" + documentId + "_v1_";
        List<Long> listed = new ArrayList<>();
        JsonNode page = json("/api/documents?pageSize=1000", role).get("data");
        page.get("records").forEach(row -> listed.add(row.get("id").asLong()));
        assertThat(listed.contains(documentId)).as(role + "の一覧").isEqualTo(visible);
        assertThat(page.get("total").asLong()).as(role + "の件数").isEqualTo(listed.size());

        String detail = "/api/documents/" + documentId;
        assertThat(perform(get(detail), role).getStatus()).as(role + "の詳細").isEqualTo(visible ? 200 : 403);
        assertThat(perform(get(detail + "/versions/1/download"), role).getStatus())
                .as(role + "のダウンロード").isEqualTo(visible ? 200 : 403);
        assertThat(manifest(role).contains(zipEntry)).as(role + "の一括ZIP").isEqualTo(visible);

        // 通知ベルの一括判定（#1525 review 低1）が、詳細を開く判定と同じ結果になる。
        SecurityContextHolder.getContext().setAuthentication(user(role));
        AccountingTenantContextHolder.setTenantId("default");
        try {
            assertThat(documentService.findAccessibleDocumentIds(List.of(documentId)).contains(documentId))
                    .as(role + "の一括判定").isEqualTo(visible);
        } finally {
            SecurityContextHolder.clearContext();
        }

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
                    // 種別のmasterがH2に無いものがあるため、見積書として登録してから種別を差し替える
                    .documentType("QUOTATION").title("確認文書").sourceType("GENERATED")
                    .businessKey("ISSUE1507:" + documentType + ":" + targetId).versionDiscriminator("v1")
                    .direction("OUTGOING").originalName("a.pdf").contentType("application/pdf")
                    .transactionDate(java.time.LocalDate.of(2026, 10, 1)).createdBy(USER_ID)
                    .targetType(targetType).targetId(targetId).build(),
                    new ByteArrayInputStream("PDF".getBytes(StandardCharsets.UTF_8))).getId();
            jdbcTemplate.update("UPDATE t_document SET title = ?, document_type = ?, legal_entity_id = '1', "
                    + "status = 'CONFIRMED' WHERE id = ?", "確認文書" + id, documentType, id);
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

    /** 呼ぶたびに別の契約（{@link #contractId}）と、その契約の業務データを作る。 */
    private Long target(String targetType) {
        contractId = insert("INSERT INTO t_contract (contract_no, customer_id, status, tenant_id, start_date) "
                + "VALUES ('C-" + System.nanoTime() + "', " + customerId + ", '稼動中', 'default', DATE '2026-04-01')");
        return switch (targetType) {
            case "INVOICE" -> insert("INSERT INTO t_invoice (invoice_no, customer_id, billing_month, subtotal, tax, total, "
                    + "legal_entity_id) VALUES ('I-" + System.nanoTime() + "', " + customerId + ", '2026-10', 1, 0, 1, 1)");
            case "WORK_RECORD" -> workRecord();
            case "BP_PAYMENT" -> insert("INSERT INTO t_bp_payment (work_record_id, amount) VALUES (" + workRecord() + ", 1)");
            case "BP_ORDER" -> insert("INSERT INTO t_bp_order (contract_id, bp_company_id, order_no, version_no, order_date, "
                    + "content_snapshot_json) VALUES (" + contractId + ", 1, 'PO-" + System.nanoTime()
                    + "', 1, DATE '2026-10-01', '{}')");
            default -> throw new IllegalArgumentException(targetType);
        };
    }

    private Long workRecord() {
        return insert("INSERT INTO t_work_record (contract_id, work_month, actual_hours) VALUES ("
                + contractId + ", '2026-10', 160)");
    }

    private Long insert(String sql) {
        var keys = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbcTemplate.update(connection -> connection.prepareStatement(sql, new String[] {"id"}), keys);
        return keys.getKey().longValue();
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
