package com.ses.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.servicedesk.ServiceCommentCreateRequest;
import com.ses.dto.servicedesk.ServiceRequestCreateRequest;
import com.ses.dto.servicedesk.ServiceRequestStatusChangeRequest;
import com.ses.dto.servicedesk.ServiceRequestUpdateRequest;
import com.ses.entity.Customer;
import com.ses.entity.ServiceRequest;
import com.ses.entity.SysUser;
import com.ses.config.LoginUser;
import com.ses.mapper.CustomerMapper;
import com.ses.service.servicedesk.ServiceRequestService;
import com.ses.mapper.ServiceRequestMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.security.oidc.tenant-id=")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
public class ServiceRequestApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private CustomerMapper customerMapper;

    @Autowired
    private ServiceRequestService serviceRequestService;

    @Autowired
    private ServiceRequestMapper serviceRequestMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SysUserMapper sysUserMapper;

    private Customer testCustomer;
    private ServiceRequest testRequest;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("tenant-a");
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("admin");
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("tenant-a");
        LoginUser principal = new LoginUser(user,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
        testCustomer = new Customer();
        testCustomer.setCompanyName("株式会社APIテスト顧客");
        testCustomer.setTenantId("tenant-a");
        customerMapper.insert(testCustomer);

        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("CONTRACT")
                .priority("P1")
                .subject("APIテスト件名")
                .description("APIテスト本文")
                .build();
        testRequest = serviceRequestService.createRequest(req, 100L, false, null);
        org.junit.jupiter.api.Assertions.assertEquals("tenant-a",
                jdbcTemplate.queryForObject("SELECT tenant_id FROM t_service_request WHERE id = ?",
                        String.class, testRequest.getId()));
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    @DisplayName("GET /api/service-desk/requests/owner-options - 設定可能な担当者だけを返すこと (#333)")
    void ownerOptionsReturnsOnlyAssignableUsersInTenant() throws Exception {
        insertUser("owner_sales_333", "営業担当333", "営業", 1, "tenant-a");
        insertUser("owner_mgr_333", "管理担当333", "マネージャー", 1, "tenant-a");
        insertUser("owner_hr_333", "人事333", "HR", 1, "tenant-a");
        insertUser("owner_inactive_333", "無効営業333", "営業", 0, "tenant-a");
        insertUser("owner_foreign_333", "他tenant営業333", "営業", 1, "tenant-b");

        String body = mockMvc.perform(get("/api/service-desk/requests/owner-options")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        org.junit.jupiter.api.Assertions.assertTrue(body.contains("営業担当333"), body);
        org.junit.jupiter.api.Assertions.assertTrue(body.contains("管理担当333"), body);
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("人事333"), body);
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("無効営業333"), body);
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("他tenant営業333"), body);
        // username（ログインID）は候補APIで開示しない（#333 L1）。
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("username"), body);
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("owner_sales_333"), body);
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("owner_mgr_333"), body);
    }

    @Test
    @DisplayName("GET /api/service-desk/requests/owner-options?customerId - menu適格性で絞り他顧客文脈は404 (#333)")
    void ownerOptionsWithCustomerContextFiltersByMenuEligibility() throws Exception {
        insertUser("owner_sales_ctx_333", "文脈営業333", "営業", 1, "tenant-a");
        // 組織未割当のマネージャーは顧客scope外のため顧客文脈の候補に出ない。
        insertUser("owner_mgr_ctx_333", "文脈管理333", "マネージャー", 1, "tenant-a");
        insertUser("owner_admin_ctx_333", "文脈管理者333", "管理者", 1, "tenant-a");
        // service-desk menuを営業から外す（テストtransaction内でrollbackされる）。
        jdbcTemplate.update("DELETE FROM t_role_menu WHERE role = '営業' "
                + "AND menu_id = (SELECT id FROM m_menu WHERE menu_key = 'service-desk')");

        String body = mockMvc.perform(get("/api/service-desk/requests/owner-options")
                        .param("customerId", String.valueOf(testCustomer.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("文脈営業333"), body);
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("文脈管理333"), body);
        org.junit.jupiter.api.Assertions.assertTrue(body.contains("文脈管理者333"), body);
        org.junit.jupiter.api.Assertions.assertFalse(body.contains("owner_sales_ctx_333"), body);

        // 存在しない・閲覧できない顧客文脈では候補を返さない。
        mockMvc.perform(get("/api/service-desk/requests/owner-options")
                        .param("customerId", "999999999"))
                .andExpect(status().isNotFound());
    }

    private void insertUser(String username, String realName, String role, int status, String tenantId) {
        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPassword("pass123");
        user.setRealName(realName);
        user.setRole(role);
        user.setStatus(status);
        user.setTenantId(tenantId);
        sysUserMapper.insert(user);
    }

    @Test
    @DisplayName("GET /api/service-desk/requests - 一覧取得が成功すること")
    void testListRequests() throws Exception {
        mockMvc.perform(get("/api/service-desk/requests")
                        .param("current", "1")
                        .param("size", "10")
                        .param("keyword", "APIテスト")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records").isArray())
                .andExpect(jsonPath("$.data.total").value(1));
    }

    /** P3-N2-3: 一覧はPageUtils.safePageで正規化し、一覧専用の上限（100件）へ丸める。 */
    @Test
    @DisplayName("GET /api/service-desk/requests - sizeは一覧の上限へ丸め0以下と負のcurrentは既定値へ補正すること")
    void listClampsPageSizeAndNormalizesNonPositiveValues() throws Exception {
        mockMvc.perform(get("/api/service-desk/requests")
                        .param("current", "1")
                        .param("size", "5000")
                        .param("keyword", "APIテスト"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(ServiceRequestService.LIST_MAX_PAGE_SIZE))
                .andExpect(jsonPath("$.data.total").value(1));
        // 負のsizeは全件取得にならず既定の10件、0以下のcurrentは1ページ目になる
        mockMvc.perform(get("/api/service-desk/requests")
                        .param("current", "-3")
                        .param("size", "-1")
                        .param("keyword", "APIテスト"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.current").value(1))
                .andExpect(jsonPath("$.data.size").value(10))
                .andExpect(jsonPath("$.data.records.length()").value(1));
    }

    /**
     * P3-N2-1・W2 NF06 hardening P3-4: 添付できないファイル形式は500（システムエラー）ではなく415と専用文言、
     * 空ファイルは「上限超過」の413ではなく400と空であることを示す文言で返す。
     */
    @Test
    @DisplayName("POST /api/service-desk/requests/{id}/attachments - 形式不可は415、空ファイルは400で専用文言を返すこと")
    void attachmentRejectionsKeepClientErrorStatusAndMessage() throws Exception {
        MockMultipartFile executable = new MockMultipartFile("file", "payload.exe", "application/x-msdownload",
                "MZ".getBytes());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .multipart("/api/service-desk/requests/" + testRequest.getId() + "/attachments")
                        .file(executable)
                        .with(csrf()))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value(415))
                .andExpect(jsonPath("$.message").value("添付できないファイル形式です"));

        MockMultipartFile empty = new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0]);
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .multipart("/api/service-desk/requests/" + testRequest.getId() + "/attachments")
                        .file(empty)
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("ファイルが空です"));
    }

    /** RB-NF02 review P3-2: {@code @RequestBody} が受け付けないContent-Typeは500ではなく415で返す。 */
    @Test
    @DisplayName("POST /api/service-desk/requests - 受け付けないContent-Typeは500ではなく415を返すこと")
    void unsupportedContentTypeIsRejectedWith415() throws Exception {
        mockMvc.perform(post("/api/service-desk/requests")
                        .with(csrf())
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("subject=plain"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value(415))
                .andExpect(jsonPath("$.message").value("入力内容を確認してください。"));
    }

    @Test
    @DisplayName("GET /api/service-desk/requests/{id} - 詳細取得が成功すること")
    void testGetRequest() throws Exception {
        mockMvc.perform(get("/api/service-desk/requests/" + testRequest.getId())
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(testRequest.getId()))
                .andExpect(jsonPath("$.data.subject").value("APIテスト件名"))
                .andExpect(jsonPath("$.data.currentSlaClock").exists());
    }

    @Test
    @DisplayName("POST /api/service-desk/requests - 新規起票が成功すること")
    void testCreateRequest() throws Exception {
        ServiceRequestCreateRequest newReq = ServiceRequestCreateRequest.builder()
                .customerId(testCustomer.getId())
                .category("SYSTEM")
                .priority("P0")
                .subject("新規障害起票")
                .description("サーバー高負荷アラート")
                .build();

        mockMvc.perform(post("/api/service-desk/requests")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(newReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").isNumber())
                .andExpect(jsonPath("$.data.requestNo").isString());
    }

    @Test
    @DisplayName("PUT /api/service-desk/requests/{id} - 属性更新が成功すること")
    void testUpdateRequest() throws Exception {
        ServiceRequestUpdateRequest updateReq = ServiceRequestUpdateRequest.builder()
                .subject("更新された件名")
                .description("更新された本文")
                .priority("P2")
                .category("BILLING")
                .version(testRequest.getVersion())
                .build();

        mockMvc.perform(put("/api/service-desk/requests/" + testRequest.getId())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(get("/api/service-desk/requests/" + testRequest.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.subject").value("更新された件名"))
                .andExpect(jsonPath("$.data.priority").value("P2"));
    }

    @Test
    @DisplayName("属性更新はversionなしを拒否すること")
    void testUpdateRequest_requiresVersion() throws Exception {
        ServiceRequestUpdateRequest updateReq = ServiceRequestUpdateRequest.builder()
                .subject("version無し更新")
                .description("拒否されるべき")
                .priority("P2")
                .category("BILLING")
                .build();

        mockMvc.perform(put("/api/service-desk/requests/" + testRequest.getId())
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateReq)))
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("POST /api/service-desk/requests/{id}/status - ステータス変更が成功すること")
    void testChangeStatus() throws Exception {
        ServiceRequestStatusChangeRequest statusReq = ServiceRequestStatusChangeRequest.builder()
                .toStatus("IN_PROGRESS")
                .reason("調査着手")
                .version(testRequest.getVersion())
                .build();

        mockMvc.perform(post("/api/service-desk/requests/" + testRequest.getId() + "/status")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(statusReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(get("/api/service-desk/requests/" + testRequest.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.data.firstResponseAt").exists());
    }

    @Test
    @DisplayName("HTTP状態変更はversionなしを拒否すること")
    void testChangeStatus_requiresVersion() throws Exception {
        ServiceRequestStatusChangeRequest statusReq = ServiceRequestStatusChangeRequest.builder()
                .toStatus("IN_PROGRESS")
                .reason("調査着手")
                .build();

        mockMvc.perform(post("/api/service-desk/requests/" + testRequest.getId() + "/status")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(statusReq)))
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("POST /api/service-desk/requests/{id}/comments - コメント投稿が成功すること")
    void testAddComment() throws Exception {
        ServiceCommentCreateRequest commentReq = ServiceCommentCreateRequest.builder()
                .commentText("調査結果を共有します。")
                .visibility("PORTAL_VISIBLE")
                .build();

        mockMvc.perform(post("/api/service-desk/requests/" + testRequest.getId() + "/comments")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(commentReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.commentText").value("調査結果を共有します。"));
    }

    @Test
    @DisplayName("GET /api/service-desk/requests/policies - SLAポリシー一覧取得が成功すること")
    void testGetPolicies() throws Exception {
        mockMvc.perform(get("/api/service-desk/requests/policies")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    @DisplayName("GET /api/service-desk/requests/export - CSVエクスポートが成功すること")
    void testExportCsv() throws Exception {
        mockMvc.perform(get("/api/service-desk/requests/export"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv; charset=UTF-8"));
    }

    @Test
    @DisplayName("認証主体tenantをサービスデスクの読み書きへ固定しrequest入力を無視すること")
    void authenticatedTenantBindsServiceDeskHttpScope() throws Exception {
        AccountingTenantContextHolder.clear();
        mockMvc.perform(get("/api/service-desk/requests")
                        .with(authentication("tenant-a"))
                        .param("tenantId", "tenant-b")
                        .header("X-Tenant-Id", "tenant-b"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].subject").value("APIテスト件名"));
        org.junit.jupiter.api.Assertions.assertEquals("tenant-a",
                serviceRequestMapper.selectById(testRequest.getId()).getTenantId());
        org.junit.jupiter.api.Assertions.assertNull(AccountingTenantContextHolder.getExplicitTenantId());
    }

    @Test
    @DisplayName("別tenantはサービスデスク詳細更新添付exportへ到達してもtenant-a資料を扱えないこと")
    void otherTenantCannotReadWriteUploadOrExportServiceDeskData() throws Exception {
        AccountingTenantContextHolder.clear();
        mockMvc.perform(get("/api/service-desk/requests/" + testRequest.getId())
                        .with(authentication("tenant-b")))
                .andExpect(status().isNotFound());

        ServiceRequestUpdateRequest update = ServiceRequestUpdateRequest.builder()
                .subject("越境更新")
                .description("拒否される更新")
                .priority("P2")
                .category("SYSTEM")
                .version(testRequest.getVersion())
                .build();
        mockMvc.perform(put("/api/service-desk/requests/" + testRequest.getId())
                        .with(authentication("tenant-b"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(update)))
                .andExpect(status().isNotFound());

        MockMultipartFile file = new MockMultipartFile("file", "越境.pdf", "application/pdf", "PDF".getBytes());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .multipart("/api/service-desk/requests/" + testRequest.getId() + "/attachments")
                        .file(file)
                        .with(authentication("tenant-b"))
                        .with(csrf()))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/service-desk/requests/export").with(authentication("tenant-b")))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(
                                testRequest.getRequestNo()))));
        org.junit.jupiter.api.Assertions.assertNull(AccountingTenantContextHolder.getExplicitTenantId());
    }

    private RequestPostProcessor authentication(String tenantId) {
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setId(1L);
        user.setUsername("admin");
        user.setPassword("admin123");
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId(tenantId);
        com.ses.config.LoginUser principal = new com.ses.config.LoginUser(user,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                .authentication(new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }
}
