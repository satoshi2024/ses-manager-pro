package com.ses.controller.api;

import com.ses.entity.Quotation;
import com.ses.service.QuotationPdfService;
import com.ses.service.QuotationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(QuotationApiController.class)
class QuotationApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private QuotationService quotationService;

    @MockitoBean
    private QuotationPdfService quotationPdfService;

    @MockitoBean
    private com.ses.service.security.DataScopeService dataScopeService;

    @MockitoBean
    private com.ses.service.CustomerService customerService;

    @MockitoBean
    private com.ses.service.approval.ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;

    @MockitoBean
    private com.ses.mapper.ApprovalRequestMapper approvalRequestMapper;

    @org.junit.jupiter.api.BeforeEach
    void setTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenant() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    @WithMockUser
    void list_returnsOk() throws Exception {
        when(quotationService.page(any(), any()))
                .thenReturn(new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>());
        mockMvc.perform(get("/api/quotations").param("keyword", "金融"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @WithMockUser
    void changeStatus_delegatesToService() throws Exception {
        when(quotationService.getById(anyLong())).thenReturn(new Quotation());
        mockMvc.perform(put("/api/quotations/1/status")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf())
                        .contentType("application/json")
                        .content("{\"status\":\"提出済\"}"))
                .andExpect(status().isOk());
        verify(approvalTargetAdapterRegistry).request(eq("quotation.submit"), eq("QUOTATION"), eq(1L),
                argThat(command -> "提出済".equals(command.get("status"))
                        && "status".equals(command.get("operation"))));
    }

    @Test
    @WithMockUser
    void delete_delegatesToService() throws Exception {
        when(quotationService.getById(anyLong())).thenReturn(new Quotation());
        when(quotationService.removeById(anyLong())).thenReturn(true);
        mockMvc.perform(delete("/api/quotations/5")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().isOk());
        verify(quotationService).removeById(5L);
    }

    @Test
    @WithMockUser
    void createDraft_delegatesToService() throws Exception {
        when(quotationService.getById(anyLong())).thenReturn(new Quotation());
        when(quotationService.createDraftFromQuotation(anyLong())).thenReturn(new com.ses.entity.Contract());
        mockMvc.perform(post("/api/quotations/3/create-draft")
                        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
                .andExpect(status().isOk());
        verify(approvalTargetAdapterRegistry).request(eq("quotation.accept"), eq("QUOTATION"), eq(3L),
                argThat(command -> Boolean.TRUE.equals(command.get("createDraft"))
                        && "createDraft".equals(command.get("operation"))));
    }

    @Test
    @WithMockUser
    void detail_承認待ちフラグを返す() throws Exception {
        // #325: 画面が編集操作を止められるよう詳細にもapprovalPendingを載せる。
        Quotation q = new Quotation();
        q.setId(9L);
        q.setStatus("下書き");
        when(quotationService.getById(9L)).thenReturn(q);
        when(approvalRequestMapper.countPendingByTarget("default", "QUOTATION", 9L)).thenReturn(1);
        mockMvc.perform(get("/api/quotations/9"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.approvalPending").value(true));
    }
}
