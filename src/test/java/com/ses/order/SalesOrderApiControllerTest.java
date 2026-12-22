package com.ses.order;

import com.ses.common.result.ApiResult;
import com.ses.dto.order.SalesOrderSaveRequest;
import com.ses.entity.SalesOrder;
import com.ses.service.SalesOrderService;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * T056対象限定テスト: 注文API（一覧/作成/原本/PDF/download/承認）（L2）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@WithMockUser(username = "admin", roles = "管理者")
@Transactional
class SalesOrderApiControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean SalesOrderService salesOrderService;
    @MockitoBean ApprovalTargetAdapterRegistry approvalRegistry;

    @Test
    void create_returnsPoWarningWhenDuplicate() throws Exception {
        SalesOrder order = new SalesOrder();
        order.setId(10L);
        order.setOrderNo("O-202608-0001");
        order.setCustomerId(1L);
        order.setCustomerPoNo("PO-1");
        when(salesOrderService.createFromRequest(any())).thenReturn(order);
        when(salesOrderService.isCustomerPoDuplicate(eq(1L), any(), any())).thenReturn(true);

        SalesOrderSaveRequest req = new SalesOrderSaveRequest();
        req.setCustomerId(1L);
        req.setOrderDate(LocalDate.of(2026, 8, 5));
        SalesOrderSaveRequest.Line line = new SalesOrderSaveRequest.Line();
        line.setEngineerId(2L);
        line.setUnitPrice(java.math.BigDecimal.valueOf(600000));
        req.setLines(List.of(line));

        mockMvc.perform(post("/api/sales-orders")
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"customerId\":1,\"orderDate\":\"2026-08-05\",\"lines\":[{\"engineerId\":2,\"unitPrice\":600000}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.poWarning").value(true));
    }

    @Test
    void create_明細単価の桁あふれは500ではなく400で項目別メッセージを返す() throws Exception {
        // #241: DECIMAL(12,0)を超える単価はDB桁あふれ（500）前にバリデーションで弾く。
        mockMvc.perform(post("/api/sales-orders")
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"customerId\":1,\"orderDate\":\"2026-08-05\","
                                + "\"lines\":[{\"engineerId\":2,\"unitPrice\":99999999999999}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("12")));
        verify(salesOrderService, never()).createFromRequest(any());
    }

    @Test
    void create_精算下限上限の負数は400で項目別メッセージを返す() throws Exception {
        // #242: 精算時間の負数は保存せず、見積と同様に「0以上」で拒否する。
        mockMvc.perform(post("/api/sales-orders")
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"customerId\":1,\"orderDate\":\"2026-08-05\","
                                + "\"lines\":[{\"engineerId\":2,\"unitPrice\":600000,"
                                + "\"settlementMin\":-10,\"settlementMax\":-5}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("0")));
        verify(salesOrderService, never()).createFromRequest(any());
    }

    @Test
    void uploadSourceDocument_rejectsDuplicateHash() throws Exception {
        doThrow(new com.ses.common.exception.BusinessException(409, "error.order.duplicateSourceDocument"))
                .when(salesOrderService).uploadSourceDocument(eq(1L), any());

        MockMultipartFile file = new MockMultipartFile("file", "order.pdf", "application/pdf", new byte[]{1, 2, 3});
        mockMvc.perform(multipart("/api/sales-orders/1/source-document").file(file).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409));
    }

    @Test
    void downloadDocument_isScopedToOrder() throws Exception {
        when(salesOrderService.downloadDocument(eq(1L), eq(99L)))
                .thenReturn(new java.io.ByteArrayInputStream("pdf".getBytes()));

        mockMvc.perform(get("/api/sales-orders/1/documents/99/download"))
                .andExpect(status().isOk());
    }

    @Test
    void acknowledgementPdf_postが発行し_getはarchive写しをdownloadする() throws Exception {
        when(salesOrderService.generateAcknowledgementPdf(eq(1L), any())).thenReturn("generated".getBytes());
        mockMvc.perform(post("/api/sales-orders/1/acknowledgement-pdf").with(csrf()))
                .andExpect(status().isOk());
        verify(salesOrderService).generateAcknowledgementPdf(eq(1L), any());

        when(salesOrderService.downloadAcknowledgementPdf(eq(1L), any()))
                .thenReturn(new java.io.ByteArrayInputStream("archived".getBytes()));
        mockMvc.perform(get("/api/sales-orders/1/acknowledgement-pdf/download"))
                .andExpect(status().isOk());
        verify(salesOrderService).downloadAcknowledgementPdf(eq(1L), any());
    }

    @Test
    void acknowledgementPdf_get発行旧routeは存在しない() throws Exception {
        mockMvc.perform(get("/api/sales-orders/1/acknowledgement-pdf"))
                .andExpect(status().isMethodNotAllowed());
        verify(salesOrderService, never()).generateAcknowledgementPdf(eq(1L), any());
    }

    @Test
    void detail_returnsJson() throws Exception {
        when(salesOrderService.detail(1L)).thenReturn(new com.ses.dto.order.SalesOrderDetailDto());
        mockMvc.perform(get("/api/sales-orders/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void contractDrafts_画面と同じrouteで契約化する() throws Exception {
        when(salesOrderService.createContractDrafts(1L)).thenReturn(List.of());

        mockMvc.perform(post("/api/sales-orders/1/contract-drafts").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        verify(salesOrderService).createContractDrafts(1L);
    }
}
