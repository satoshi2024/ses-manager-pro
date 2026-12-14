package com.ses.portal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.portal.PortalCsatCreateRequest;
import com.ses.dto.portal.PortalServiceCommentCreateRequest;
import com.ses.dto.portal.PortalServiceRequestCreateRequest;
import com.ses.dto.servicedesk.ServiceCommentCreateRequest;
import com.ses.dto.servicedesk.ServiceRequestCreateRequest;
import com.ses.dto.servicedesk.ServiceRequestStatusChangeRequest;
import com.ses.entity.DocumentVersion;
import com.ses.entity.Document;
import com.ses.entity.DocumentLink;
import com.ses.entity.Engineer;
import com.ses.entity.PortalOrganization;
import com.ses.entity.ServiceAttachmentLink;
import com.ses.entity.ServiceRequest;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ServiceAttachmentLinkMapper;
import com.ses.service.DocumentService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.servicedesk.ServiceRequestAttachmentService;
import com.ses.service.servicedesk.ServiceRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.util.HashSet;
import java.util.Iterator;
import java.util.UUID;
import java.util.Set;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class PortalCustomerServiceDeskApiTest extends PortalTestSupport {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected ObjectMapper objectMapper;

    @Autowired
    protected CustomerMapper customerMapper;

    @Autowired
    protected EngineerMapper engineerMapper;

    @Autowired
    protected ServiceRequestService serviceRequestService;

    @Autowired
    private DocumentVersionMapper documentVersionMapper;

    @Autowired
    private DocumentMapper documentMapper;

    @Autowired
    private DocumentLinkMapper documentLinkMapper;

    @Autowired
    private ServiceAttachmentLinkMapper attachmentLinkMapper;

    @MockitoBean
    private DocumentService documentService;

    @MockitoBean
    private ServiceRequestAttachmentService attachmentService;

    @Override
    protected JdbcTemplate jdbcTemplate() {
        return jdbcTemplate;
    }

    private String unique() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private UserFixture customerAUser;
    private UserFixture customerBUser;
    private PortalOrganization customerAOrg;
    private PortalOrganization customerBOrg;
    private ServiceRequest customerARequest;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        String uA = unique();
        String uB = unique();
        customerAOrg = createCustomerOrg("A-" + uA);
        customerBOrg = createCustomerOrg("B-" + uB);

        customerAUser = readyUser(customerAOrg, "userA-" + uA + "@customer.com");
        customerBUser = readyUser(customerBOrg, "userB-" + uB + "@customer.com");

        // サービスデスク権限を付与 (service-desk.view, service-desk.create)
        grantServiceDeskPermissions(customerAUser.user().getId());
        grantServiceDeskPermissions(customerBUser.user().getId());

        // 顧客Aの問い合わせ作成
        ServiceRequestCreateRequest req = ServiceRequestCreateRequest.builder()
                .customerId(customerAOrg.getCustomerId())
                .category("CONTRACT")
                .priority("P2")
                .subject("顧客Aの契約に関する問い合わせ")
                .description("更新時期について確認したい")
                .build();
        customerARequest = serviceRequestService.createRequest(req, 100L, false, null);

        // 内部メモと公開返信を追加
        serviceRequestService.addComment(customerARequest.getId(),
                ServiceCommentCreateRequest.builder().commentText("社内機密メモ: 顧客Aは契約延長の可能性高").visibility("INTERNAL").build(),
                100L, "INTERNAL_USER", "営業マネージャー", false);
        serviceRequestService.addComment(customerARequest.getId(),
                ServiceCommentCreateRequest.builder().commentText("お問い合わせありがとうございます。担当よりご連絡します。").visibility("PORTAL_VISIBLE").build(),
                100L, "INTERNAL_USER", "サポート担当", false);
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    private void grantServiceDeskPermissions(Long portalUserId) {
        jdbcTemplate.update("INSERT INTO t_portal_user_permission (user_id, permission_key) VALUES (?, 'service-desk.view')", portalUserId);
        jdbcTemplate.update("INSERT INTO t_portal_user_permission (user_id, permission_key) VALUES (?, 'service-desk.create')", portalUserId);
    }

    @Test
    @DisplayName("サービスデスク権限を持たないポータルユーザーは403拒否されること")
    void testPermissionDenied_withoutServiceDeskPermission() throws Exception {
        String u = unique();
        PortalOrganization org = createCustomerOrg("NoPerm-" + u);
        UserFixture userWithoutPerm = readyUser(org, "noperm-" + u + "@customer.com");

        mockMvc.perform(get("/api/portal/customer/service-desk/requests")
                        .cookie(userWithoutPerm.sessionCookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName("自社ポータルユーザーで自社の問い合わせ一覧が取得できること")
    void testCustomerListRequests() throws Exception {
        mockMvc.perform(get("/api/portal/customer/service-desk/requests")
                        .cookie(customerAUser.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.records").isArray())
                .andExpect(jsonPath("$.data.records.length()").value(1))
                .andExpect(jsonPath("$.data.records[0].subject").value("顧客Aの契約に関する問い合わせ"));
    }

    @Test
    @DisplayName("ポータルの一覧もsizeを一覧の上限へ丸め負のsizeは既定値へ補正すること（P3-N2-3）")
    void testCustomerListRequests_clampsPageSize() throws Exception {
        mockMvc.perform(get("/api/portal/customer/service-desk/requests")
                        .param("size", "5000")
                        .cookie(customerAUser.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(ServiceRequestService.LIST_MAX_PAGE_SIZE))
                .andExpect(jsonPath("$.data.records.length()").value(1));
        mockMvc.perform(get("/api/portal/customer/service-desk/requests")
                        .param("current", "0")
                        .param("size", "-1")
                        .cookie(customerAUser.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.current").value(1))
                .andExpect(jsonPath("$.data.size").value(10));
    }

    @Test
    @DisplayName("自社ポータル詳細で内部メモが除外され公開コメントのみ返却されること (構造的情報漏洩防止)")
    void testCustomerGetRequest_excludesInternalNotes() throws Exception {
        mockMvc.perform(get("/api/portal/customer/service-desk/requests/" + customerARequest.getId())
                        .cookie(customerAUser.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").value(customerARequest.getId()))
                .andExpect(jsonPath("$.data.comments").isArray())
                .andExpect(jsonPath("$.data.comments.length()").value(1))
                .andExpect(jsonPath("$.data.comments[0].commentText").value("お問い合わせありがとうございます。担当よりご連絡します。"));
    }

    @Test
    @DisplayName("ポータル詳細の添付一覧は自tenantのPORTAL_VISIBLEだけを返し社内限定・他tenantを出さないこと（#463）")
    void testCustomerGetRequest_attachmentsOnlyPortalVisibleOwnTenant() throws Exception {
        String u = unique();
        ServiceAttachmentLink visible = ServiceAttachmentLink.builder()
                .tenantId("default").serviceRequestId(customerARequest.getId()).documentId(9101L)
                .visibility("PORTAL_VISIBLE").businessKey("visible-" + u)
                .fileName("qa-test.pdf").fileSize(123L).build();
        attachmentLinkMapper.insert(visible);
        attachmentLinkMapper.insert(ServiceAttachmentLink.builder()
                .tenantId("default").serviceRequestId(customerARequest.getId()).documentId(9102L)
                .visibility("INTERNAL").businessKey("internal-" + u)
                .fileName("internal-secret.pdf").fileSize(1L).build());
        attachmentLinkMapper.insert(ServiceAttachmentLink.builder()
                .tenantId("other-tenant").serviceRequestId(customerARequest.getId()).documentId(9103L)
                .visibility("PORTAL_VISIBLE").businessKey("other-tenant-" + u)
                .fileName("other-tenant.pdf").fileSize(1L).build());

        mockMvc.perform(get("/api/portal/customer/service-desk/requests/" + customerARequest.getId())
                        .cookie(customerAUser.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.attachments.length()").value(1))
                .andExpect(jsonPath("$.data.attachments[0].attachmentId").value(visible.getId()))
                .andExpect(jsonPath("$.data.attachments[0].fileName").value("qa-test.pdf"))
                .andExpect(jsonPath("$.data.attachments[0].fileSize").value(123))
                .andExpect(jsonPath("$.data.attachments[0].documentId").doesNotExist())
                .andExpect(jsonPath("$.data.attachments[0].businessKey").doesNotExist());
    }

    @Test
    @DisplayName("顧客Bのポータルユーザーが顧客Aの問い合わせIDを指定した場合に404拒否されること (IDOR防止)")
    void testOtherCustomerRequest_returns404() throws Exception {
        mockMvc.perform(get("/api/portal/customer/service-desk/requests/" + customerARequest.getId())
                        .cookie(customerBUser.sessionCookie()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    @Test
    @DisplayName("ポータルからの新規起票が自社のcustomerIdで強制保存されること")
    void testCreateRequest_fromPortal() throws Exception {
        CsrfPair csrf = fetchPortalCsrf(mockMvc);

        PortalServiceRequestCreateRequest newReq = PortalServiceRequestCreateRequest.builder()
                .category("BILLING")
                .priority("P1")
                .subject("請求書の宛名変更希望")
                .description("経理部門の宛名に変更してください")
                .build();

        mockMvc.perform(post("/api/portal/customer/service-desk/requests")
                        .cookie(customerAUser.sessionCookie(), csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(newReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.id").isNumber())
                .andExpect(jsonPath("$.data.subject").value("請求書の宛名変更希望"));
    }

    @Test
    @DisplayName("他社に属する契約IDを指定して起票した場合は400エラーで拒否されること")
    void testCreateRequest_otherCompanyContractRejected() throws Exception {
        CsrfPair csrf = fetchPortalCsrf(mockMvc);

        PortalServiceRequestCreateRequest invalidReq = PortalServiceRequestCreateRequest.builder()
                .category("CONTRACT")
                .priority("P2")
                .subject("契約関連")
                .description("詳細")
                .contractId(99999L)
                .build();

        mockMvc.perform(post("/api/portal/customer/service-desk/requests")
                        .cookie(customerAUser.sessionCookie(), csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidReq)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @DisplayName("ポータル添付uploadは公開可能な表示項目だけを返し内部link entityを返さないこと")
    void testAttachmentUpload_returnsSafeProjectionOnly() throws Exception {
        ServiceAttachmentLink internalLink = ServiceAttachmentLink.builder()
                .tenantId("tenant-a")
                .id(7001L)
                .serviceRequestId(customerARequest.getId())
                .commentId(7002L)
                .documentId(7003L)
                .visibility("PORTAL_VISIBLE")
                .businessKey("SERVICE_REQUEST:secret")
                .fileName("portal-report.pdf")
                .fileSize(123L)
                .createdAt(java.time.LocalDateTime.of(2026, 9, 8, 12, 30))
                .build();
        when(attachmentService.uploadPortal(eq(customerARequest.getId()), eq(null), org.mockito.ArgumentMatchers.any(),
                eq(customerAOrg.getCustomerId()), eq(customerAUser.user().getId())))
                .thenReturn(internalLink);
        CsrfPair csrf = fetchPortalCsrf(mockMvc);

        String response = mockMvc.perform(multipart("/api/portal/customer/service-desk/requests/"
                        + customerARequest.getId() + "/attachments")
                        .file(new MockMultipartFile("file", "portal-report.pdf", "application/pdf", "PDF".getBytes()))
                        .cookie(customerAUser.sessionCookie(), csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.attachmentId").value(7001))
                .andExpect(jsonPath("$.data.fileName").value("portal-report.pdf"))
                .andExpect(jsonPath("$.data.fileSize").value(123))
                .andExpect(jsonPath("$.data.createdAt").value("2026-09-08T12:30:00"))
                .andReturn().getResponse().getContentAsString();

        Set<String> fields = new HashSet<>();
        Iterator<String> names = objectMapper.readTree(response).get("data").fieldNames();
        while (names.hasNext()) {
            fields.add(names.next());
        }
        org.junit.jupiter.api.Assertions.assertEquals(Set.of("attachmentId", "fileName", "fileSize", "createdAt"), fields);
    }

    @Test
    @DisplayName("起票の件名255文字超過・空白入力は汎用文言でなく項目別メッセージで400になること（#465）")
    void testCreateRequest_validationMessagesAreFieldSpecific() throws Exception {
        CsrfPair csrf = fetchPortalCsrf(mockMvc);

        PortalServiceRequestCreateRequest tooLong = PortalServiceRequestCreateRequest.builder()
                .category("OTHER").priority("P2")
                .subject("あ".repeat(260)).description("詳細").build();
        mockMvc.perform(post("/api/portal/customer/service-desk/requests")
                        .cookie(customerAUser.sessionCookie(), csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(tooLong)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("件名は255文字以内")));

        PortalServiceRequestCreateRequest blank = PortalServiceRequestCreateRequest.builder()
                .category("OTHER").priority("P2")
                .subject("   ").description("   ").build();
        mockMvc.perform(post("/api/portal/customer/service-desk/requests")
                        .cookie(customerAUser.sessionCookie(), csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(blank)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("件名は必須です")))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("詳細内容は必須です")));
    }

    @Test
    @DisplayName("返信の空白送信は項目別メッセージで400になること（#465）")
    void testReplyComment_blankIsFieldSpecificError() throws Exception {
        CsrfPair csrf = fetchPortalCsrf(mockMvc);
        PortalServiceCommentCreateRequest blank = PortalServiceCommentCreateRequest.builder()
                .commentText("   ").build();
        mockMvc.perform(post("/api/portal/customer/service-desk/requests/" + customerARequest.getId() + "/comments")
                        .cookie(customerAUser.sessionCookie(), csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(blank)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("コメント内容は必須です")));
    }

    @Test
    @DisplayName("ポータルからの返信コメントがPORTAL_VISIBLEとして投稿され詳細に反映されること")
    void testReplyComment_fromPortal() throws Exception {
        CsrfPair csrf = fetchPortalCsrf(mockMvc);

        PortalServiceCommentCreateRequest replyReq = PortalServiceCommentCreateRequest.builder()
                .commentText("追加の資料を送付しました。ご確認ください。")
                .build();

        mockMvc.perform(post("/api/portal/customer/service-desk/requests/" + customerARequest.getId() + "/comments")
                        .cookie(customerAUser.sessionCookie(), csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(replyReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.commentText").value("追加の資料を送付しました。ご確認ください。"));
    }

    @Test
    @DisplayName("解決後のリクエストに対してCSAT評価を投稿でき、2回目の投稿は409拒否されること")
    void testCsat_resolvedRequest() throws Exception {
        CsrfPair csrf = fetchPortalCsrf(mockMvc);

        // 管理者がリクエストを解決済みにする
        Integer currentVersion = jdbcTemplate.queryForObject(
                "SELECT version FROM t_service_request WHERE id = ?", Integer.class, customerARequest.getId());
        serviceRequestService.changeStatus(customerARequest.getId(),
                ServiceRequestStatusChangeRequest.builder().toStatus("IN_PROGRESS").version(currentVersion).build(),
                100L, "INTERNAL_USER", "管理者");
        serviceRequestService.changeStatus(customerARequest.getId(),
                ServiceRequestStatusChangeRequest.builder().toStatus("RESOLVED").reason("対応完了")
                        .version(currentVersion + 1).build(),
                100L, "INTERNAL_USER", "管理者");

        PortalCsatCreateRequest csatReq = PortalCsatCreateRequest.builder()
                .score(5)
                .feedbackComment("非常に迅速で助かりました")
                .build();

        // 1回目のCSAT回答 -> 200 OK
        mockMvc.perform(post("/api/portal/customer/service-desk/requests/" + customerARequest.getId() + "/csat")
                        .cookie(customerAUser.sessionCookie(), csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(csatReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 2回目のCSAT回答 -> 409 Conflict 拒否
        mockMvc.perform(post("/api/portal/customer/service-desk/requests/" + customerARequest.getId() + "/csat")
                        .cookie(customerAUser.sessionCookie(), csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(csatReq)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409));

        // 詳細は回答した評価と自由記述を返す（portalの詳細モーダルが表示する。RB-I18N review P3-7）
        mockMvc.perform(get("/api/portal/customer/service-desk/requests/" + customerARequest.getId())
                        .cookie(customerAUser.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.csatScore").value(5))
                .andExpect(jsonPath("$.data.csatComment").value("非常に迅速で助かりました"))
                .andExpect(jsonPath("$.data.csatAnswerable").value(false));
    }

    @Test
    @DisplayName("自社契約に紐付かない他社要員IDを指定して起票した場合は400エラーで拒否されること")
    void testCreateRequest_otherCompanyEngineerRejected() throws Exception {
        CsrfPair csrf = fetchPortalCsrf(mockMvc);

        // ダミー要員作成（契約なし）
        Engineer otherEng = Engineer.builder()
                .fullName("他社要員")
                .status("稼動中")
                .employmentType("正社員")
                .build();
        engineerMapper.insert(otherEng);

        PortalServiceRequestCreateRequest reqWithOtherEng = PortalServiceRequestCreateRequest.builder()
                .category("TECHNICAL")
                .priority("P2")
                .subject("他社要員の稼働について")
                .description("問い合わせ内容")
                .engineerId(otherEng.getId())
                .build();

        mockMvc.perform(post("/api/portal/customer/service-desk/requests")
                        .cookie(customerAUser.sessionCookie(), csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reqWithOtherEng)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    /**
     * RB-POSTLAUNCH review P2-1: 存在しない要員IDと、他社（顧客B）の契約に就いている要員IDは、同じ HTTP status・code・
     * 文言で拒否する。区別すると社外の利用者が連番のIDで社内の要員IDの存在を確かめられる（契約・案件・担当者と同じ秘匿）。
     */
    @Test
    @DisplayName("存在しない要員IDと他社契約の要員IDは同じstatus・code・文言で拒否され要員の存在を判別できないこと")
    void testCreateRequest_engineerExistenceIsNotDistinguishable() throws Exception {
        jdbcTemplate.update("INSERT INTO t_engineer (full_name, employment_type, status, tenant_id) "
                + "VALUES (?, '正社員', '稼動中', 'default')", "他社契約要員-" + unique());
        long otherCompanyEngineerId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM t_engineer", Long.class);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id, status) VALUES (?, ?, '募集中')",
                "他社案件-" + unique(), customerBOrg.getCustomerId());
        long otherCompanyProjectId = jdbcTemplate.queryForObject("SELECT MAX(id) FROM t_project", Long.class);
        jdbcTemplate.update("INSERT INTO t_contract (contract_no, engineer_id, project_id, customer_id, status,"
                        + " start_date, end_date, selling_price, cost_price, acceptance_required, tenant_id)"
                        + " VALUES (?, ?, ?, ?, '稼動中', '2026-01-01', '2026-12-31', 900000, 600000, 1, 'default')",
                "SD-OTHER-" + unique(), otherCompanyEngineerId, otherCompanyProjectId, customerBOrg.getCustomerId());
        long missingEngineerId = otherCompanyEngineerId + 1_000_000L;

        org.springframework.test.web.servlet.MvcResult missing = createWithEngineer(missingEngineerId);
        org.springframework.test.web.servlet.MvcResult otherCompany = createWithEngineer(otherCompanyEngineerId);

        org.junit.jupiter.api.Assertions.assertEquals(400, missing.getResponse().getStatus());
        org.junit.jupiter.api.Assertions.assertEquals(missing.getResponse().getStatus(),
                otherCompany.getResponse().getStatus());
        com.fasterxml.jackson.databind.JsonNode missingBody = objectMapper.readTree(
                missing.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        com.fasterxml.jackson.databind.JsonNode otherBody = objectMapper.readTree(
                otherCompany.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        org.junit.jupiter.api.Assertions.assertEquals(missingBody.get("code"), otherBody.get("code"));
        org.junit.jupiter.api.Assertions.assertEquals(missingBody.get("message"), otherBody.get("message"));
        org.junit.jupiter.api.Assertions.assertEquals(missingBody, otherBody, "応答の本文全体が同じ");
        org.junit.jupiter.api.Assertions.assertEquals("指定された要員は自社の契約に紐付いていません",
                missingBody.get("message").asText(), "汎用文言ではなく具体的な理由を同じ文言で返す");
    }

    private org.springframework.test.web.servlet.MvcResult createWithEngineer(long engineerId) throws Exception {
        CsrfPair csrf = fetchPortalCsrf(mockMvc);
        PortalServiceRequestCreateRequest request = PortalServiceRequestCreateRequest.builder()
                .category("SYSTEM")
                .priority("P2")
                .subject("要員の稼働について")
                .description("問い合わせ内容")
                .engineerId(engineerId)
                .build();
        return mockMvc.perform(post("/api/portal/customer/service-desk/requests")
                        .cookie(customerAUser.sessionCookie(), csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andReturn();
    }

    @Test
    @DisplayName("ポータル添付はDocumentServiceとCLEAN検証を通過した場合だけダウンロードできること")
    void testAttachmentDownload_requiresCleanDocumentVersion() throws Exception {
        DocumentVersion version = new DocumentVersion();
        Document document = new Document();
        document.setId(9001L);
        document.setTenantId("default");
        document.setDocumentType("SERVICE_REQUEST_ATTACHMENT");
        document.setDirection("INCOMING");
        document.setStatus("DRAFT");
        document.setLegalHoldFlag(0);
        document.setVersion(1L);
        documentMapper.insert(document);
        DocumentLink documentLink = new DocumentLink();
        documentLink.setDocumentId(9001L);
        documentLink.setTargetType("SERVICE_REQUEST");
        documentLink.setTargetId(customerARequest.getId());
        documentLinkMapper.insert(documentLink);

        version.setDocumentId(9001L);
        version.setTenantId("default");
        version.setVersionNo(1);
        version.setStorageKey("service-desk-clean-" + unique());
        version.setScanStatus("CLEAN");
        version.setOriginalName("portal-report.pdf");
        version.setSha256("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        version.setSourceType("MANUAL");
        version.setBusinessKey("portal-service-desk-" + unique());
        version.setVersionDiscriminator("v1");
        version.setCreatedBy(1L);
        documentVersionMapper.insert(version);

        ServiceAttachmentLink link = ServiceAttachmentLink.builder()
                .serviceRequestId(customerARequest.getId())
                .documentId(version.getDocumentId())
                .visibility("PORTAL_VISIBLE")
                .businessKey("portal-service-desk-link:" + version.getDocumentId())
                .fileName("portal-report.pdf")
                .fileSize(3L)
                .build();
        attachmentLinkMapper.insert(link);

        when(documentService.getVersionStorageKey(eq(version.getDocumentId()), eq(null)))
                .thenReturn(version.getStorageKey());
        when(documentService.download(eq(version.getDocumentId()), eq(null)))
                .thenReturn(new ByteArrayInputStream("PDF".getBytes(java.nio.charset.StandardCharsets.UTF_8)));

        mockMvc.perform(get("/api/portal/customer/service-desk/requests/" + customerARequest.getId()
                        + "/attachments/" + link.getId() + "/download")
                        .cookie(customerAUser.sessionCookie()))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().bytes("PDF".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                        .string(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                                org.hamcrest.Matchers.containsString("portal-report.pdf")));

        verify(documentService).getVersionStorageKey(version.getDocumentId(), null);
        verify(documentService).download(version.getDocumentId(), null);

        version.setScanStatus("PENDING");
        documentVersionMapper.updateById(version);
        mockMvc.perform(get("/api/portal/customer/service-desk/requests/" + customerARequest.getId()
                        + "/attachments/" + link.getId() + "/download")
                        .cookie(customerAUser.sessionCookie()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(403));
    }
}
