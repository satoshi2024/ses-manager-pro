package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Invoice;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.InvoiceService;
import com.ses.service.approval.ApprovalOrganizationResolver;
import com.ses.service.invoice.InvoiceDeliveryDispatcher;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1126 顧客への送付は承認完了（applyApproved）後にだけ行う。 */
class InvoiceApprovalAdapterIssue1126Test {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private ApprovalRequest request(Long targetId, Map<String, Object> payload) throws Exception {
        ApprovalRequest request = new ApprovalRequest();
        request.setTargetId(targetId);
        request.setPayloadJson(objectMapper.writeValueAsString(payload));
        return request;
    }

    @Test
    void 送付承認の適用では状態遷移の後にだけ顧客へ送付する() throws Exception {
        InvoiceMapper mapper = mock(InvoiceMapper.class);
        InvoiceService service = mock(InvoiceService.class);
        InvoiceDeliveryDispatcher dispatcher = mock(InvoiceDeliveryDispatcher.class);
        InvoiceApprovalAdapter adapter = new InvoiceApprovalAdapter(mapper, service, objectMapper,
                mock(ApprovalOrganizationResolver.class));
        ReflectionTestUtils.setField(adapter, "deliveryDispatcher", dispatcher);
        Invoice invoice = new Invoice();
        invoice.setId(13L);
        invoice.setCustomerId(29L);
        when(mapper.selectById(13L)).thenReturn(invoice);

        adapter.applyApproved(request(13L,
                Map.of("operation", "send", "status", "送付済", "paidDate", "")));

        InOrder order = inOrder(service, dispatcher);
        order.verify(service).changeStatus(13L, "送付済", null);
        order.verify(dispatcher).dispatch(13L, 29L);
    }

    @Test
    void 取消承認では顧客へ送付しない() throws Exception {
        InvoiceService service = mock(InvoiceService.class);
        InvoiceDeliveryDispatcher dispatcher = mock(InvoiceDeliveryDispatcher.class);
        InvoiceApprovalAdapter adapter = new InvoiceApprovalAdapter(mock(InvoiceMapper.class),
                service, objectMapper, mock(ApprovalOrganizationResolver.class));
        ReflectionTestUtils.setField(adapter, "deliveryDispatcher", dispatcher);

        adapter.applyApproved(request(14L,
                Map.of("operation", "void", "status", "", "paidDate", "")));

        verify(service).voidInvoice(14L);
        verify(dispatcher, never()).dispatch(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void 申請snapshot作成時も他法人の請求書を拒否する() {
        // #1537 review 高3-3: 承認申請の応答に他法人の金額・番号が載るのを防ぐ。
        InvoiceMapper mapper = mock(InvoiceMapper.class);
        InvoiceService service = mock(InvoiceService.class);
        Invoice invoice = new Invoice();
        invoice.setId(15L);
        invoice.setLegalEntityId(2L);
        when(mapper.selectById(15L)).thenReturn(invoice);
        org.mockito.Mockito.doThrow(com.ses.common.exception.BusinessException.of(403, "LEGAL_ENTITY_MISMATCH"))
                .when(service).assertAccessibleLegalEntity(15L);
        InvoiceApprovalAdapter adapter = new InvoiceApprovalAdapter(mapper, service, objectMapper,
                mock(ApprovalOrganizationResolver.class));

        com.ses.common.exception.BusinessException ex = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> adapter.snapshot(15L, Map.of("operation", "send", "status", "送付済")));
        org.junit.jupiter.api.Assertions.assertEquals(403, ex.getCode());
    }

    @Test
    void 適用できない請求書は申請の時点で断る() {
        // #1847: 送付済の取消などを受け付けると、承認の段階で必ず失敗する申請が残る。
        InvoiceMapper mapper = mock(InvoiceMapper.class);
        InvoiceService service = mock(InvoiceService.class);
        Invoice invoice = new Invoice();
        invoice.setId(16L);
        when(mapper.selectById(16L)).thenReturn(invoice);
        org.mockito.Mockito.doThrow(com.ses.common.exception.BusinessException.of(409, "error.invoice.voidNotAllowed"))
                .when(service).validateApprovalRequest(16L, "void", null);
        InvoiceApprovalAdapter adapter = new InvoiceApprovalAdapter(mapper, service, objectMapper,
                mock(ApprovalOrganizationResolver.class));

        com.ses.common.exception.BusinessException ex = org.junit.jupiter.api.Assertions.assertThrows(
                com.ses.common.exception.BusinessException.class,
                () -> adapter.snapshot(16L, Map.of("operation", "void")));
        org.junit.jupiter.api.Assertions.assertEquals("error.invoice.voidNotAllowed", ex.getMessageKey());
    }
}
