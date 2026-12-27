package com.ses.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.Proposal;
import com.ses.service.CustomerService;
import com.ses.service.EngineerService;
import com.ses.service.MailService;
import com.ses.service.ProjectService;
import com.ses.service.ProposalService;
import com.ses.service.OpportunityService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.junit.jupiter.api.BeforeEach;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 提案APIのテスト（P8 Task9）: かんばん一覧・登録。
 */
@WebMvcTest(ProposalApiController.class)
class ProposalApiControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private ProposalService proposalService;
    @MockitoBean
    private OpportunityService opportunityService;
    @MockitoBean
    private EngineerService engineerService;
    @MockitoBean
    private ProjectService projectService;
    @MockitoBean
    private CustomerService customerService;
    @MockitoBean
    private MailService mailService;
    @MockitoBean
    private com.ses.service.security.DataScopeService dataScopeService;
    @MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;
    @MockitoBean
    private com.ses.service.security.CrmScopeService crmScopeService;
    @MockitoBean
    private com.ses.service.skillsheet.SkillSheetGenerator skillSheetGenerator;
    @MockitoBean
    private com.ses.service.FileStorageService fileStorageService;

    @MockitoBean
    private com.ses.service.security.ProjectAccessService projectAccessService;

    @BeforeEach
    void allowFullOrganizationScope() {
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
    }

    @Test
    @WithMockUser
    void kanban_一覧は200() throws Exception {
        when(proposalService.getKanbanList()).thenReturn(List.of());
        mockMvc.perform(get("/api/proposals/kanban"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @WithMockUser
    void save_登録は200() throws Exception {
        when(proposalService.save(any())).thenReturn(true);
        Proposal p = new Proposal();
        p.setEngineerId(1L);
        p.setProjectId(2L);
        mockMvc.perform(post("/api/proposals").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(p)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    // #527: 提案単価11桁は DB の DECIMAL(10,0) を超えるため、500でなく項目別メッセージ付き400で保存しない
    @Test
    @WithMockUser
    void save_提案単価11桁は500でなく400() throws Exception {
        java.util.Map<String, Object> body = java.util.Map.of("engineerId", 1, "projectId", 2,
                "proposedUnitPrice", 99999999999L);
        mockMvc.perform(post("/api/proposals").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("提案単価は10桁以内の整数で入力してください")));
        org.mockito.Mockito.verify(proposalService, org.mockito.Mockito.never()).save(any());
    }

    // #528: 汎用の「入力内容に誤りがあります」ではなく、誤りの項目が分かるメッセージを返す
    @Test
    @WithMockUser
    void save_提案単価が負数は項目別メッセージ付き400() throws Exception {
        java.util.Map<String, Object> body = java.util.Map.of("engineerId", 1, "projectId", 2,
                "proposedUnitPrice", -100);
        mockMvc.perform(post("/api/proposals").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("提案単価は0以上で入力してください")));
        org.mockito.Mockito.verify(proposalService, org.mockito.Mockito.never()).save(any());
    }

    @Test
    @WithMockUser
    void save_要員と案件が未指定は項目別メッセージ付き400() throws Exception {
        mockMvc.perform(post("/api/proposals").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("要員は必須です")))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("案件は必須です")));
    }

    @Test
    void 提案保存の失敗時はサーバーのメッセージを表示する() throws Exception {
        String js = java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/resources/static/js/modules/proposal-kanban.js"),
                java.nio.charset.StandardCharsets.UTF_8);
        int start = js.indexOf("function doSaveProposal(");
        String body = js.substring(start, js.indexOf("\n}\n", start));
        org.assertj.core.api.Assertions.assertThat(body).contains("xhr.responseJSON.message");
    }

    @Test
    @WithMockUser
    void kanban_重複チェックは200() throws Exception {
        when(proposalService.findActiveDuplicates(1L, 2L, null)).thenReturn(List.of());
        mockMvc.perform(get("/api/proposals/duplicate-check")
                        .param("engineerId", "1")
                        .param("customerId", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isArray());
    }

    @Test
    @WithMockUser
    void exportSkillSheet_権限なしの場合は404() throws Exception {
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.allowedProposalIds()).thenReturn(java.util.Set.of(2L)); // ID 1 is not allowed
        
        ProposalApiController.SkillSheetExportRequest req = new ProposalApiController.SkillSheetExportRequest();
        req.setFormat("PDF");
        
        mockMvc.perform(post("/api/proposals/1/skill-sheet/export").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                // GlobalExceptionHandler は BusinessException のコードを HTTP ステータスへ写像する
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }
}
