package com.ses.service.invoice;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Customer;
import com.ses.entity.CustomerContact;
import com.ses.mapper.CustomerContactMapper;
import com.ses.dto.InvoiceDetailDto;
import com.ses.entity.Invoice;
import com.ses.service.CustomerService;
import com.ses.service.InvoicePdfService;
import com.ses.service.InvoiceService;
import com.ses.service.MailService;
import com.ses.service.security.LegalEntityContextService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #668 EMAIL送付の宛先はCRM主担当を正とし、旧列NULLでも送れる・宛先なしは400。 */
class InvoiceDeliveryDispatcherIssue668Test {

    private final CustomerService customerService = mock(CustomerService.class);
    private final InvoiceService invoiceService = mock(InvoiceService.class);
    private final InvoicePdfService invoicePdfService = mock(InvoicePdfService.class);
    private final MailService mailService = mock(MailService.class);
    private final CustomerContactMapper contactMapper = mock(CustomerContactMapper.class);
    private InvoiceDeliveryDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        dispatcher = new InvoiceDeliveryDispatcher(customerService, invoiceService,
                mock(LegalEntityContextService.class), mailService, invoicePdfService);
        // #1126: dispatch は承認完了後（送付済）の請求書だけ。#1125: PDF添付が必須。
        Invoice invoice = new Invoice();
        invoice.setId(480L);
        invoice.setCustomerId(29L);
        invoice.setStatus("送付済");
        invoice.setInvoiceNo("INV-202610-0004");
        when(invoiceService.getById(480L)).thenReturn(invoice);
        InvoiceDetailDto detail = new InvoiceDetailDto();
        detail.setId(480L);
        detail.setInvoiceNo("INV-202610-0004");
        detail.setTotal(new java.math.BigDecimal("110000"));
        detail.setEffectiveTotal(new java.math.BigDecimal("110000"));
        detail.setDueDate(java.time.LocalDate.of(2026, 11, 30));
        when(invoiceService.detail(480L)).thenReturn(detail);
        when(invoicePdfService.generate(detail)).thenReturn(new byte[]{1, 2, 3});
        ReflectionTestUtils.setField(dispatcher, "customerContactMapper", contactMapper);
        Customer customer = new Customer();
        customer.setId(29L);
        customer.setDeliveryPreference("EMAIL");
        customer.setContactEmail(null); // 新規書込みでは旧列はNULL（画面は主担当を重ねて表示）
        when(customerService.getById(29L)).thenReturn(customer);
    }

    @AfterEach
    void clear() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void 旧列がNULLでも主担当メールへ送付する() {
        CustomerContact other = new CustomerContact();
        other.setPrimaryFlag(0);
        other.setEmail("other@example.co.jp");
        CustomerContact primary = new CustomerContact();
        primary.setPrimaryFlag(1);
        primary.setEmail("primary@example.co.jp");
        when(contactMapper.selectActiveForCustomersForTenant(any(), eq("default"), any()))
                .thenReturn(List.of(primary, other));

        dispatcher.dispatch(480L, 29L);

        verify(mailService).sendWithAttachment(eq("primary@example.co.jp"), any(), any(), eq(480L), any(),
                eq(com.ses.entity.MailDelivery.PURPOSE_INVOICE_DELIVERY));
    }

    @Test
    void 主担当も旧列も無ければ400でメールを作らない() {
        when(contactMapper.selectActiveForCustomersForTenant(any(), eq("default"), any()))
                .thenReturn(List.of());

        BusinessException e = assertThrows(BusinessException.class,
                () -> dispatcher.dispatch(480L, 29L));
        assertEquals(400, e.getCode());
        assertEquals("error.invoice.recipientEmailRequired", e.getMessageKey());
        verify(mailService, never()).sendWithAttachment(any(), any(), any(), any(), any(), any());
    }
}
