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
}
