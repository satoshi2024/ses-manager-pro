package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import com.ses.entity.ContractDocument;
import com.ses.mapper.ContractTemplateMapper;
import com.ses.service.ContractDocumentService;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * ContractDocumentApiController のAPI契約・認可test（HFP-02-01〜07）。
 * 認可境界はfull context（method security有効）で検証する。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Sql("/sql/engineer-schema-h2.sql")
@Transactional
class ContractDocumentApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @MockitoBean
    private ContractDocumentService service;
    @MockitoBean
    private ContractTemplateMapper templates;
    @MockitoBean
    private DataScopeService dataScopeService;
    @MockitoBean
    private OrganizationScopeService organizationScopeService;
    @MockitoBean
    private com.ses.service.cloudsign.CloudSignSyncService cloudSignSyncService;
    @MockitoBean
    private com.ses.service.cloudsign.CloudSignArtifactService cloudSignArtifactService;
    @MockitoBean
    private com.ses.mapper.ContractMapper contractMapper;
    @MockitoBean
    private com.ses.mapper.CustomerMapper customerMapper;

    @BeforeEach
    void allowFullScope() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        com.ses.entity.Contract mockContract = new com.ses.entity.Contract();
        mockContract.setId(100L);
        mockContract.setTenantId("default");
        mockContract.setContractNo("CTR-100");
        when(contractMapper.selectByIdForTenant(eq(100L), any())).thenReturn(mockContract);

        when(dataScopeService.isScoped()).thenReturn(false);
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(service.getById(10L)).thenReturn(document());
        // 共有H2は先行@Sqlクラスがm_menuを再作成しcontract-document seedを失う場合があるため、
        // MenuPermissionFilter用のmenu/role_menuを明示的に復元する（実本番はV20 seedが存在）
        jdbcTemplate.update("DELETE FROM t_role_menu WHERE menu_id IN "
                + "(SELECT id FROM m_menu WHERE menu_key='contract-document')");
        jdbcTemplate.update("DELETE FROM m_menu WHERE menu_key='contract-document'");
        jdbcTemplate.update("INSERT INTO m_menu(menu_key, menu_name, path_prefix, api_prefix, sort_order) "
                + "VALUES('contract-document','契約書・電子署名','/contract','/api/contract-documents',67)");
        for (String role : new String[]{"管理者", "営業", "HR", "マネージャー"}) {
            jdbcTemplate.update("INSERT INTO t_role_menu(role, menu_id) "
                    + "SELECT ?, id FROM m_menu WHERE menu_key='contract-document'", role);
        }
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    private ContractDocument document() {
        ContractDocument d = new ContractDocument();
        d.setId(10L);
        d.setContractId(100L);
        d.setTemplateId(1L);
        d.setRenderedHtml("<p>契約本文</p>");
        d.setPdfPath("/uploads/contracts/100/document-1.pdf");
        d.setSignedPdfPath("/uploads/contracts/100/signed-10.pdf");
        d.setCertificatePath("/uploads/contracts/100/certificate-10.dat");
        d.setStatus("下書き");
        d.setRecipientName("マスク宛先");
        d.setRecipientEmail("recipient-masked@example.invalid");
        return d;
    }

    @Test
    @WithMockUser(roles = {"管理者"})
    void listはentityを直接返しrenderedHtmlとstoragePathを露出する() throws Exception {
        LambdaQueryChainWrapper<ContractDocument> wrapper = mock(LambdaQueryChainWrapper.class);
        when(service.lambdaQuery()).thenReturn(wrapper);
        when(wrapper.eq(any(), any())).thenReturn(wrapper);
        when(wrapper.list()).thenReturn(List.of(document()));

        mockMvc.perform(get("/api/contract-documents/contract/100"))
                .andExpect(status().isOk())
                // red: 現行はentityを返すためrenderedHtml/pdfPath等がJSONに露出する
                .andExpect(jsonPath("$.data[0].renderedHtml").doesNotExist())
                .andExpect(jsonPath("$.data[0].pdfPath").doesNotExist())
                .andExpect(jsonPath("$.data[0].signedPdfPath").doesNotExist())
                .andExpect(jsonPath("$.data[0].certificatePath").doesNotExist())
                // red: listはno-storeであるべきだが現行はcache headerを付けない
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    @WithMockUser(roles = {"管理者"})
    void downloadにnoStoreとContentDispositionのattachmentがない() throws Exception {
        when(service.download(10L)).thenReturn("%PDF-1.4 dummy".getBytes());

        mockMvc.perform(get("/api/contract-documents/10/artifacts/source"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.startsWith("attachment; filename=")));
    }

    @Test
    @WithMockUser(roles = {"HR"})
    void HRはmanualSyncを実行できてしまう() throws Exception {
        // HFP-02-05でHRを拒否済み: 参照のみ（HFP-02-AC-08-01）
        mockMvc.perform(post("/api/contract-documents/10/sync").with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = {"HR"})
    void HRは送信queueを受け付けられない() throws Exception {
        mockMvc.perform(post("/api/contract-documents/10/send")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"contractNo\":\"C-1\",\"templateVersion\":1,\"recipientName\":\"x\","
                                + "\"recipientEmail\":\"x@example.invalid\",\"title\":\"t\",\"languageCode\":\"ja\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = {"要員"})
    void 要員は契約書APIへアクセスできない() throws Exception {
        mockMvc.perform(get("/api/contract-documents/contract/100"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/contract-documents/10/sync").with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = {"営業"})
    void 営業は送信queueとsyncを実行できる() throws Exception {
        com.ses.entity.ContractDocument queued = new com.ses.entity.ContractDocument();
        queued.setId(10L);
        queued.setOperationId("op-1");
        queued.setDispatchState("QUEUED");
        when(service.queueSend(eq(10L), any())).thenReturn(queued);

        mockMvc.perform(post("/api/contract-documents/10/send")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"contractNo\":\"C-1\",\"templateVersion\":1,\"recipientName\":\"x\","
                                + "\"recipientEmail\":\"x@example.invalid\",\"title\":\"t\",\"languageCode\":\"ja\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dispatchState").value("QUEUED"));

        mockMvc.perform(post("/api/contract-documents/10/sync").with(csrf()))
                .andExpect(status().isOk());
        verify(cloudSignSyncService).syncDocument(10L);
    }

    @Test
    @WithMockUser(roles = {"マネージャー"})
    void マネージャーも送信queueとsyncを実行できる() throws Exception {
        // REV-012: マネージャーroleの明示test
        com.ses.entity.ContractDocument queued = new com.ses.entity.ContractDocument();
        queued.setId(10L);
        queued.setOperationId("op-mgr");
        queued.setDispatchState("QUEUED");
        when(service.queueSend(eq(10L), any())).thenReturn(queued);

        mockMvc.perform(post("/api/contract-documents/10/send")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"contractNo\":\"C-1\",\"templateVersion\":1,\"recipientName\":\"x\","
                                + "\"recipientEmail\":\"x@example.invalid\",\"title\":\"t\",\"languageCode\":\"ja\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dispatchState").value("QUEUED"));

        mockMvc.perform(post("/api/contract-documents/10/sync").with(csrf()))
                .andExpect(status().isOk());
        verify(cloudSignSyncService).syncDocument(10L);
    }

    @Test
    @WithMockUser(roles = {"管理者"})
    void scope外の契約は404で存在を漏らさない() throws Exception {
        when(dataScopeService.isScoped()).thenReturn(true);
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(dataScopeService.allowedContractIds()).thenReturn(java.util.Set.of(999L));

        mockMvc.perform(get("/api/contract-documents/contract/100"))
                .andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser(roles = {"管理者"})
    void sendはqueue受付であり送信完了と偽装しない() throws Exception {
        com.ses.entity.ContractDocument queued = new com.ses.entity.ContractDocument();
        queued.setId(10L);
        queued.setOperationId("op-2");
        queued.setDispatchState("QUEUED");
        when(service.queueSend(eq(10L), any())).thenReturn(queued);

        mockMvc.perform(post("/api/contract-documents/10/send")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"contractNo\":\"C-1\",\"templateVersion\":1,\"recipientName\":\"x\","
                                + "\"recipientEmail\":\"x@example.invalid\",\"title\":\"t\",\"languageCode\":\"ja\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dispatchState").value("QUEUED"))
                .andExpect(jsonPath("$.data.operationId").value("op-2"));
        // queue受付であり、provider送信（artifact回収等の同期処理）は行われない
        verify(cloudSignSyncService, never()).syncDocument(any());
        verifyNoInteractions(cloudSignArtifactService);
    }

    @Test
    @WithMockUser(roles = {"管理者"})
    void createはJSON_bodyで宛先を受け取りqueryにemailを含まない() throws Exception {
        ContractDocument created = document();
        created.setId(11L);
        when(service.create(eq(100L), eq(1L), eq("マスク宛先"), eq("recipient-masked@example.invalid")))
                .thenReturn(created);

        mockMvc.perform(post("/api/contract-documents")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"contractId\":100,\"templateId\":1,\"recipientName\":\"マスク宛先\","
                                + "\"recipientEmail\":\"recipient-masked@example.invalid\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(result -> {
                    String uri = result.getRequest().getRequestURI();
                    String query = result.getRequest().getQueryString();
                    org.junit.jupiter.api.Assertions.assertFalse(uri != null && uri.contains("@"));
                    org.junit.jupiter.api.Assertions.assertTrue(query == null || !query.contains("@"));
                    org.junit.jupiter.api.Assertions.assertTrue(query == null || !query.contains("recipient"));
                });

        verify(service).create(100L, 1L, "マスク宛先", "recipient-masked@example.invalid");
    }

    @Test
    @WithMockUser(roles = {"営業"})
    void 営業もJSON_bodyで契約書を作成できる() throws Exception {
        when(service.create(eq(100L), eq(1L), any(), any())).thenReturn(document());

        mockMvc.perform(post("/api/contract-documents")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"contractId\":100,\"templateId\":1,\"recipientName\":\"マスク宛先\","
                                + "\"recipientEmail\":\"recipient-masked@example.invalid\"}"))
                .andExpect(status().isOk());
    }

    // ===== #418: テンプレート作成の禁止HTML・上限超過・空白のみは500でなく400 =====
    @Test
    @WithMockUser(roles = {"管理者"})
    void テンプレートのscript入りHTMLは400になる() throws Exception {
        mockMvc.perform(post("/api/contract-documents/templates")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"t\",\"contractType\":\"準委任\",\"htmlContent\":\"<script>alert(1)</script>\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        verify(templates, never()).insert(any(com.ses.entity.ContractTemplate.class));
    }

    @Test
    @WithMockUser(roles = {"管理者"})
    void テンプレート名201文字とタイプ31文字と空白のみは400になる() throws Exception {
        String longName = "A".repeat(201);
        mockMvc.perform(post("/api/contract-documents/templates")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + longName + "\",\"contractType\":\"準委任\",\"htmlContent\":\"<p>x</p>\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/contract-documents/templates")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"t\",\"contractType\":\"" + "B".repeat(31) + "\",\"htmlContent\":\"<p>x</p>\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/contract-documents/templates")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"   \",\"contractType\":\"   \",\"htmlContent\":\"   \"}"))
                .andExpect(status().isBadRequest());
        verify(templates, never()).insert(any(com.ses.entity.ContractTemplate.class));
    }

    @Test
    @WithMockUser(roles = {"管理者"})
    void テンプレート正常作成では内部状態をリクエストから受け付けない() throws Exception {
        mockMvc.perform(post("/api/contract-documents/templates")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":999,\"name\":\"t\",\"contractType\":\"準委任\",\"htmlContent\":\"<p>x</p>\",\"version\":99,\"activeFlag\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.activeFlag").value(1));
    }

    // ===== ひな形の有効化/無効化: 一覧は既定で有効のみ、切替は管理者のみ =====
    private com.ses.entity.ContractTemplate templateRow(long id, int activeFlag) {
        com.ses.entity.ContractTemplate t = new com.ses.entity.ContractTemplate();
        t.setId(id);
        t.setName("テンプレート" + id);
        t.setContractType("準委任");
        t.setVersion(1);
        t.setActiveFlag(activeFlag);
        return t;
    }

    @Test
    @WithMockUser(roles = {"営業"})
    void テンプレート一覧は無効分を返さず営業はincludeInactiveでも見られない() throws Exception {
        when(templates.selectList(null)).thenReturn(List.of(templateRow(1L, 1), templateRow(2L, 0)));

        mockMvc.perform(get("/api/contract-documents/templates"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(1));
        mockMvc.perform(get("/api/contract-documents/templates").param("includeInactive", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(1));
    }

    @Test
    @WithMockUser(roles = {"管理者"})
    void 管理者はincludeInactiveで無効分も一覧できる() throws Exception {
        when(templates.selectList(null)).thenReturn(List.of(templateRow(1L, 1), templateRow(2L, 0)));

        mockMvc.perform(get("/api/contract-documents/templates").param("includeInactive", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));
        // 管理者でも既定は有効のみ（選択肢用）
        mockMvc.perform(get("/api/contract-documents/templates"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    @WithMockUser(roles = {"営業"})
    void 営業はテンプレートを無効化も有効化もできない() throws Exception {
        mockMvc.perform(post("/api/contract-documents/templates/2/deactivate").with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/contract-documents/templates/2/activate").with(csrf()))
                .andExpect(status().isForbidden());
        verify(templates, never()).updateById(any(com.ses.entity.ContractTemplate.class));
    }

    @Test
    @WithMockUser(roles = {"管理者"})
    void 管理者はテンプレートを無効化と有効化できる() throws Exception {
        when(templates.selectById(2L)).thenReturn(templateRow(2L, 1));

        mockMvc.perform(post("/api/contract-documents/templates/2/deactivate").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeFlag").value(0));

        org.mockito.ArgumentCaptor<com.ses.entity.ContractTemplate> captor =
                org.mockito.ArgumentCaptor.forClass(com.ses.entity.ContractTemplate.class);
        verify(templates).updateById(captor.capture());
        org.junit.jupiter.api.Assertions.assertEquals(2L, captor.getValue().getId());
        org.junit.jupiter.api.Assertions.assertEquals(0, captor.getValue().getActiveFlag());
        // 本文・version等は更新対象に含めない
        org.junit.jupiter.api.Assertions.assertNull(captor.getValue().getHtmlContent());
        org.junit.jupiter.api.Assertions.assertNull(captor.getValue().getVersion());

        when(templates.selectById(2L)).thenReturn(templateRow(2L, 0));
        mockMvc.perform(post("/api/contract-documents/templates/2/activate").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeFlag").value(1));
    }

    @Test
    @WithMockUser(roles = {"管理者"})
    void 存在しないテンプレートの無効化は404になる() throws Exception {
        when(templates.selectById(999L)).thenReturn(null);

        mockMvc.perform(post("/api/contract-documents/templates/999/deactivate").with(csrf()))
                .andExpect(status().isNotFound());
        verify(templates, never()).updateById(any(com.ses.entity.ContractTemplate.class));
    }
}
