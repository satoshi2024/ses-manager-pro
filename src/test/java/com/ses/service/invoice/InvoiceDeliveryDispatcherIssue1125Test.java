package com.ses.service.invoice;

import com.ses.common.exception.BusinessException;
import com.ses.dto.InvoiceDetailDto;
import com.ses.dto.mail.MailAttachment;
import com.ses.entity.Customer;
import com.ses.entity.Invoice;
import com.ses.service.CustomerService;
import com.ses.service.InvoicePdfService;
import com.ses.service.InvoiceService;
import com.ses.service.MailService;
import com.ses.service.security.LegalEntityContextService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1125 請求書メールにPDFが添付され番号・金額・期限が本文に入ること、
 * #1126 承認前（未送付）はサーバー側でも送付できないこと。
 */
class InvoiceDeliveryDispatcherIssue1125Test {

    private final CustomerService customerService = mock(CustomerService.class);
    private final InvoiceService invoiceService = mock(InvoiceService.class);
    private final InvoicePdfService invoicePdfService = mock(InvoicePdfService.class);
    private final MailService mailService = mock(MailService.class);
    private InvoiceDeliveryDispatcher dispatcher;
    private Invoice invoice;
    private InvoiceDetailDto detail;

    @BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        dispatcher = new InvoiceDeliveryDispatcher(customerService, invoiceService,
                mock(LegalEntityContextService.class), mailService, invoicePdfService);
        Customer customer = new Customer();
        customer.setId(29L);
        customer.setDeliveryPreference("EMAIL");
        customer.setContactEmail("billing@example.co.jp");
        when(customerService.getById(29L)).thenReturn(customer);

        invoice = new Invoice();
        invoice.setId(480L);
        invoice.setCustomerId(29L);
        invoice.setStatus("送付済");
        invoice.setInvoiceNo("INV-202610-0004");
        when(invoiceService.getById(480L)).thenReturn(invoice);

        detail = new InvoiceDetailDto();
        detail.setId(480L);
        detail.setInvoiceNo("INV-202610-0004");
        detail.setTotal(new BigDecimal("3067166"));
        detail.setEffectiveTotal(new BigDecimal("3067166"));
        detail.setDueDate(LocalDate.of(2026, 11, 30));
        when(invoiceService.detail(480L)).thenReturn(detail);
        when(invoicePdfService.generate(detail)).thenReturn(new byte[]{37, 80, 68, 70});
    }

    @AfterEach
    void clear() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void 承認後のEMAIL送付はPDF添付と番号金額期限入りの本文で送る() {
        dispatcher.dispatch(480L, 29L);

        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<MailAttachment> attachment = ArgumentCaptor.forClass(MailAttachment.class);
        verify(mailService).sendWithAttachment(eq("billing@example.co.jp"),
                subject.capture(), body.capture(), eq(480L), attachment.capture(),
                eq(com.ses.entity.MailDelivery.PURPOSE_INVOICE_DELIVERY));
        assertTrue(subject.getValue().contains("INV-202610-0004"), subject.getValue());
        assertTrue(body.getValue().contains("INV-202610-0004"), body.getValue());
        assertTrue(body.getValue().contains("¥3,067,166"), body.getValue());
        assertTrue(body.getValue().contains("2026-11-30"), body.getValue());
        assertEquals("INV-202610-0004.pdf", attachment.getValue().fileName());
        assertEquals("application/pdf", attachment.getValue().contentType());
        assertEquals(4, attachment.getValue().content().length);
    }

    @Test
    void 承認前_未送付_のdispatchは409でメールを作らない() {
        invoice.setStatus("未送付");

        BusinessException e = assertThrows(BusinessException.class,
                () -> dispatcher.dispatch(480L, 29L));
        assertEquals(409, e.getCode());
        assertEquals("error.invoice.dispatchBeforeApproval", e.getMessageKey());
        verify(mailService, never()).sendWithAttachment(any(), any(), any(), any(), any(), any());
        verify(mailService, never()).send(any(), any(), any(), any());
    }

    /** #1879: 手渡し・郵送はPDFを作らないため、送付した時に控えを残す。控えの失敗で送付は止めない。 */
    @Test
    void 手動の送付はメールを送らず送付した内容の控えを残す() {
        customerService.getById(29L).setDeliveryPreference("PDF");
        dispatcher.dispatch(480L, 29L);
        verify(invoicePdfService).archiveSent(detail);
        verify(mailService, never()).sendWithAttachment(any(), any(), any(), any(), any(), any());

        org.mockito.Mockito.doThrow(new IllegalStateException("font")).when(invoicePdfService).archiveSent(detail);
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> dispatcher.dispatch(480L, 29L));
    }

    @Test
    void PDF生成が空ならメールを作らず失敗する() {
        when(invoicePdfService.generate(detail)).thenReturn(new byte[0]);

        BusinessException e = assertThrows(BusinessException.class,
                () -> dispatcher.dispatch(480L, 29L));
        assertEquals("error.invoice.pdfGenerateFailed", e.getMessageKey());
        verify(mailService, never()).sendWithAttachment(any(), any(), any(), any(), any(), any());
    }

    @Test
    void PDF生成が例外ならメールを作らず失敗する() {
        when(invoicePdfService.generate(detail))
                .thenThrow(BusinessException.of("error.invoice.pdfGenerateFailed"));

        assertThrows(BusinessException.class, () -> dispatcher.dispatch(480L, 29L));
        verify(mailService, never()).sendWithAttachment(any(), any(), any(), any(), any(), any());
    }
}
