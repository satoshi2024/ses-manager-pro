package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Customer;
import com.ses.entity.Invoice;
import com.ses.service.CustomerService;
import com.ses.service.InvoiceService;
import com.ses.service.invoice.InvoiceDeliveryDispatcher;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 請求書送付（メール・PDF）の API。電子インボイス（Peppol）を外したあとも、
 * 送付モーダルと送付処理が同じ URL で動き、別 tenant の請求書を拒むことを確かめる。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class InvoiceDeliveryApiControllerTest {

    private static final String SECRET = "db password=secret";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private InvoiceService invoiceService;

    @Autowired
    private CustomerService customerService;

    @MockitoSpyBean
    private InvoiceDeliveryDispatcher deliveryDispatcher;

    @MockitoSpyBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @BeforeEach
    void tenant付き認証主体を設定する() {
        TenantTestSecurity.bind("default");
        TenantTestSecurity.ensureLegalEntity(jdbcTemplate, 1L);
    }

    @AfterEach
    void tenant付き認証主体を破棄する() {
        TenantTestSecurity.clear();
    }

    @Test
    @WithMockUser(roles = "管理者")
    void メール送付のプレビューを返す() throws Exception {
        Invoice inv = invoice(customer("Mail Co", "EMAIL"), "INV-MAIL-01");

        mockMvc.perform(get("/api/digital-invoices/preview/" + inv.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canSend", is(true)))
                .andExpect(jsonPath("$.data.deliveryPreference", is("EMAIL")));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void PDF送付のプレビューを返す() throws Exception {
        Invoice inv = invoice(customer("Pdf Co", "PDF"), "INV-PDF-01");

        mockMvc.perform(get("/api/digital-invoices/preview/" + inv.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canSend", is(true)))
                .andExpect(jsonPath("$.data.deliveryPreference", is("PDF")));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 管理者でも別tenant法人の請求書のpreviewとdispatchを拒否する() throws Exception {
        Customer foreignCustomer = customer("Foreign Tenant Co", "PDF");
        Invoice foreignInvoice = invoice(foreignCustomer, "INV-FOREIGN-TENANT");
        jdbcTemplate.update("UPDATE m_customer SET tenant_id='foreign-tenant', legal_entity_id=2 WHERE id=?",
                foreignCustomer.getId());
        jdbcTemplate.update("UPDATE t_invoice SET legal_entity_id=2 WHERE id=?", foreignInvoice.getId());

        mockMvc.perform(get("/api/digital-invoices/preview/" + foreignInvoice.getId()))
                .andExpect(status().isNotFound());
        // #668: 未翻訳キーを直返しせず、BusinessException経由で404＋翻訳済み文言
        mockMvc.perform(post("/api/digital-invoices/dispatch/" + foreignInvoice.getId()).with(csrf()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message", not(containsString("error.invoice"))));
        verify(deliveryDispatcher, never()).dispatch(anyLong(), anyLong());
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 送信ディスパッチのシステム例外原文を返さない() throws Exception {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(InvoiceDeliveryApiController.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender = new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            Invoice inv = invoice(customer("Dispatch Leak Co", "EMAIL"), "INV-DISPATCH-LEAK");
            doThrow(new RuntimeException(SECRET))
                    .when(deliveryDispatcher).dispatch(anyLong(), anyLong());

            mockMvc.perform(post("/api/digital-invoices/dispatch/" + inv.getId()).with(csrf()))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.message", not(containsString("error.invoice"))))
                    .andExpect(jsonPath("$.message", not(containsString("secret"))));

            for (ch.qos.logback.classic.spi.ILoggingEvent event : appender.list) {
                org.assertj.core.api.Assertions.assertThat(event.getFormattedMessage()).doesNotContain("secret");
                if (event.getThrowableProxy() != null && event.getThrowableProxy().getMessage() != null) {
                    org.assertj.core.api.Assertions.assertThat(event.getThrowableProxy().getMessage()).doesNotContain("secret");
                }
            }
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 送信ディスパッチの業務例外は500へ包まず409のまま返す() throws Exception {
        Invoice inv = invoice(customer("Dispatch Conflict Co", "EMAIL"), "INV-DISPATCH-409");
        doThrow(new BusinessException(409, "この請求書はすでに送付されています。"))
                .when(deliveryDispatcher).dispatch(anyLong(), anyLong());

        mockMvc.perform(post("/api/digital-invoices/dispatch/" + inv.getId()).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is(409)))
                .andExpect(jsonPath("$.message", not(containsString("error.invoice"))));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 承認前_未送付_のdispatchは409でメールを送らない() throws Exception {
        // #1126: 送付は承認完了後にサーバー側で行う。直接APIでも承認前は送れない。
        Invoice inv = invoice(customer("Pre Approval Co", "EMAIL"), "INV-PRE-APPROVAL");

        mockMvc.perform(post("/api/digital-invoices/dispatch/" + inv.getId()).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code", is(409)));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void メール以外の顧客への再送は成功と返さず409にする() throws Exception {
        Invoice inv = invoice(customer("Changed To Pdf Co", "PDF"), "INV-RESEND-PDF");
        jdbcTemplate.update("UPDATE t_invoice SET status='送付済' WHERE id=?", inv.getId());

        mockMvc.perform(post("/api/digital-invoices/dispatch/" + inv.getId()).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("送付方法")));
        verify(deliveryDispatcher, never()).dispatch(anyLong(), anyLong());
    }

    @Test
    @WithMockUser(roles = "マネージャー")
    void 組織範囲外の請求書はpreviewもdispatchも404でメールを送らない() throws Exception {
        // #1541: 詳細404の請求書を送付APIから顧客へ送れてはならない。
        Invoice inv = invoice(customer("Other Dept Co", "EMAIL"), "INV-OTHER-DEPT");
        jdbcTemplate.update("UPDATE t_invoice SET status='送付済' WHERE id=?", inv.getId());
        doReturn(false).when(organizationScopeService).hasFullAccess();
        // 顧客は範囲内・請求書だけ範囲外にし、顧客側の404ではなく請求書の判定で断ることを確かめる。
        doReturn(java.util.Set.of(inv.getCustomerId())).when(organizationScopeService).allowedCustomerIds(any());
        doReturn(java.util.Set.of()).when(organizationScopeService).allowedInvoiceIds(any());

        mockMvc.perform(get("/api/digital-invoices/preview/" + inv.getId()))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/digital-invoices/dispatch/" + inv.getId()).with(csrf()))
                .andExpect(status().isNotFound());
        verify(deliveryDispatcher, never()).dispatch(anyLong(), anyLong());
    }

    @Test
    @WithMockUser(roles = "マネージャー")
    void 請求月時点で範囲内なら今日の顧客範囲に無くても送付できる() throws Exception {
        Invoice inv = invoice(customer("Moved Dept Co", "EMAIL"), "INV-MOVED-DEPT");
        jdbcTemplate.update("UPDATE t_invoice SET status='送付済' WHERE id=?", inv.getId());
        doReturn(false).when(organizationScopeService).hasFullAccess();
        doReturn(java.util.Set.of()).when(organizationScopeService).allowedCustomerIds(any());
        doReturn(java.util.Set.of()).when(organizationScopeService).allowedInvoiceIds(any());
        doReturn(java.util.Set.of(inv.getId())).when(organizationScopeService)
                .allowedInvoiceIds(LocalDate.of(2026, 8, 1));
        org.mockito.Mockito.doNothing().when(deliveryDispatcher).dispatch(anyLong(), anyLong());

        mockMvc.perform(get("/api/digital-invoices/preview/" + inv.getId()))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/digital-invoices/dispatch/" + inv.getId()).with(csrf()))
                .andExpect(status().isOk());
        verify(deliveryDispatcher).dispatch(inv.getId(), inv.getCustomerId());
    }

    private Customer customer(String name, String preference) {
        Customer c = new Customer();
        c.setCompanyName(name);
        c.setDeliveryPreference(preference);
        customerService.save(c);
        return c;
    }

    private Invoice invoice(Customer c, String invoiceNo) {
        Invoice inv = new Invoice();
        inv.setInvoiceNo(invoiceNo);
        inv.setCustomerId(c.getId());
        inv.setBillingMonth("2026-08");
        inv.setSubtotal(new BigDecimal("1000"));
        inv.setTax(new BigDecimal("100"));
        inv.setTotal(new BigDecimal("1100"));
        inv.setStatus("未送付");
        inv.setIssuedDate(LocalDate.now());
        invoiceService.save(inv);
        return inv;
    }
}
