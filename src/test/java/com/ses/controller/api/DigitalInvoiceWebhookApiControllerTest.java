package com.ses.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.DigitalInvoice;
import com.ses.entity.DigitalInvoiceEvent;
import com.ses.service.DigitalInvoiceEventService;
import com.ses.service.DigitalInvoiceService;
import com.ses.service.invoice.provider.DigitalInvoiceProvider;
import com.ses.test.DisableDefaultTenantTestContext;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@DisableDefaultTenantTestContext
class DigitalInvoiceWebhookApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DigitalInvoiceService digitalInvoiceService;
    
    @Autowired
    private DigitalInvoiceEventService digitalInvoiceEventService;

    @MockitoBean
    private DigitalInvoiceProvider provider;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.ses.service.DocumentService documentService;

    @BeforeEach
    void setUpTenantScope() {
        TenantTestSecurity.bindAs("default", "管理者");
        TenantTestSecurity.ensureLegalEntity(jdbcTemplate, 1L);
        TenantTestSecurity.clear();
    }

    @AfterEach
    void clearTenantScope() {
        TenantTestSecurity.clear();
    }

    @Test
    void 有効な署名のWebhookを受け付ける() throws Exception {
        DigitalInvoice di = new DigitalInvoice();
        di.setInvoiceId(100L);
        di.setDirection("SEND");
        di.setProfile("Standard");
        di.setSpecificationVersion("1.1.3");
        di.setMessageId("MSG-1");
        di.setProviderMessageId("provider-msg-1");
        di.setStatus("SENT");
        scope(di);
        saveWithTenantContext(di);

        String json = "{\"messageId\":\"provider-msg-1\", \"status\":\"DELIVERED\", \"eventId\":\"evt-1\"}";

        when(provider.verifyWebhookSignature(any(), any())).thenReturn(true);

        mockMvc.perform(post("/api/webhooks/digital-invoice/fastaccounting")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Signature", "valid-sig")
                .content(json))
                .andExpect(status().isOk());

        DigitalInvoice updated = digitalInvoiceService.getById(di.getId());
        assertEquals("DELIVERED", updated.getStatus());

        List<DigitalInvoiceEvent> events = digitalInvoiceEventService.lambdaQuery()
                .eq(DigitalInvoiceEvent::getDigitalInvoiceId, di.getId())
                .list();
        assertEquals(1, events.size());
        assertEquals(true, events.get(0).getSignatureValid());
    }

    @Test
    void 無効な署名のWebhookは状態を変更しない() throws Exception {
        DigitalInvoice di = new DigitalInvoice();
        di.setInvoiceId(101L);
        di.setDirection("SEND");
        di.setProfile("Standard");
        di.setSpecificationVersion("1.1.3");
        di.setMessageId("MSG-2");
        di.setProviderMessageId("provider-msg-2");
        di.setStatus("SENT");
        scope(di);
        saveWithTenantContext(di);

        String json = "{\"messageId\":\"provider-msg-2\", \"status\":\"DELIVERED\", \"eventId\":\"evt-2\"}";

        when(provider.verifyWebhookSignature(any(), any())).thenReturn(false);

        mockMvc.perform(post("/api/webhooks/digital-invoice/fastaccounting")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Signature", "invalid-sig")
                .content(json))
                .andExpect(status().isUnauthorized())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string("署名が不正です。"));

        DigitalInvoice updated = digitalInvoiceService.getById(di.getId());
        assertEquals("SENT", updated.getStatus()); // ステータスは変わらない

        List<DigitalInvoiceEvent> events = digitalInvoiceEventService.lambdaQuery()
                .eq(DigitalInvoiceEvent::getDigitalInvoiceId, di.getId())
                .list();
        assertEquals(0, events.size(), "不正イベントは記録されない");
    }

    @Test
    void マジック署名文字列を受け付けない() throws Exception {
        DigitalInvoice di = new DigitalInvoice();
        di.setInvoiceId(102L);
        di.setDirection("SEND");
        di.setProfile("Standard");
        di.setSpecificationVersion("1.1.3");
        di.setMessageId("MSG-3");
        di.setProviderMessageId("provider-msg-3");
        di.setStatus("SENT");
        scope(di);
        saveWithTenantContext(di);

        String json = "{\"messageId\":\"provider-msg-3\", \"status\":\"DELIVERED\", \"eventId\":\"evt-3\"}";

        // マジック文字列 valid-sig を provider が拒否した場合、状態は変わらない（S16-P1-01）
        when(provider.verifyWebhookSignature(any(), org.mockito.ArgumentMatchers.eq("valid-sig"))).thenReturn(false);

        mockMvc.perform(post("/api/webhooks/digital-invoice/fastaccounting")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Signature", "valid-sig")
                .content(json))
                .andExpect(status().isUnauthorized());

        assertEquals("SENT", digitalInvoiceService.getById(di.getId()).getStatus());
        assertEquals(0, digitalInvoiceEventService.lambdaQuery()
                .eq(DigitalInvoiceEvent::getDigitalInvoiceId, di.getId())
                .count());
    }

    @Test
    void 受信電子請求書Webhookを登録する() throws Exception {
        when(provider.verifyWebhookSignature(any(), any())).thenReturn(true);
        com.ses.entity.Document archived = new com.ses.entity.Document();
        archived.setId(9001L);
        when(documentService.registerReceived(any(), any())).thenReturn(archived);

        registerInboundParticipants("receiver-123", "1234567890123");

        String xmlContent = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Invoice>"
                + "<ID>INV-999</ID>"
                + "<IssueDate>2026-08-01</IssueDate>"
                + party("AccountingSupplierParty", "1234567890123")
                + party("AccountingCustomerParty", "receiver-123")
                + "<LegalMonetaryTotal><TaxInclusiveAmount>1100</TaxInclusiveAmount></LegalMonetaryTotal>"
                + "</Invoice>";
        String payload = "{\"status\": \"RECEIVED\", \"messageId\": \"msg-in-1\", \"eventId\": \"ev-in-1\", \"eventAt\": \"2026-08-20T12:00:00Z\", \"xmlContent\": \""+ xmlContent.replace("\"", "\\\"") +"\"}";

        mockMvc.perform(post("/api/webhooks/digital-invoice/fastaccounting")
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload)
                .header("X-Signature", "valid-signature"))
                .andExpect(status().isOk());

        DigitalInvoice di = digitalInvoiceService.lambdaQuery()
                .eq(DigitalInvoice::getProviderMessageId, "msg-in-1")
                .one();

        org.junit.jupiter.api.Assertions.assertNotNull(di);
        assertEquals("RECEIVE", di.getDirection());
        assertEquals("PENDING_REVIEW", di.getStatus());
        assertEquals("INV-999", di.getMessageId());
    }

    @Test
    void 受信電子請求書の重複メッセージを冪等に処理する() throws Exception {
        when(provider.verifyWebhookSignature(any(), any())).thenReturn(true);
        com.ses.entity.Document archived = new com.ses.entity.Document();
        archived.setId(9002L);
        when(documentService.registerReceived(any(), any())).thenReturn(archived);
        registerInboundParticipants("receiver-dup", "supplier-dup");

        String xmlContent = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Invoice>"
                + "<ID>INV-888</ID>"
                + "<IssueDate>2026-08-01</IssueDate>"
                + party("AccountingSupplierParty", "supplier-dup")
                + party("AccountingCustomerParty", "receiver-dup")
                + "<LegalMonetaryTotal><TaxInclusiveAmount>500</TaxInclusiveAmount></LegalMonetaryTotal>"
                + "</Invoice>";
        String payload = "{\"status\": \"RECEIVED\", \"messageId\": \"msg-dup\", \"eventId\": \"ev-dup\", \"eventAt\": \"2026-08-20T12:00:00Z\", \"xmlContent\": \""+ xmlContent.replace("\"", "\\\"") +"\"}";

        mockMvc.perform(post("/api/webhooks/digital-invoice/fastaccounting")
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload)
                .header("X-Signature", "valid-signature"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/webhooks/digital-invoice/fastaccounting")
                .contentType(MediaType.APPLICATION_JSON)
                .content(payload)
                .header("X-Signature", "valid-signature"))
                .andExpect(status().isOk());

        long count = digitalInvoiceService.lambdaQuery()
                .eq(DigitalInvoice::getProviderMessageId, "msg-dup")
                .count();

        assertEquals(1, count, "Should not create duplicate DigitalInvoice on duplicate webhook");
    }

    private void registerInboundParticipants(String receiverId, String supplierId) {
        TenantTestSecurity.bindAs("default", "管理者");
        try {
            com.ses.service.PeppolParticipantService service =
                    org.springframework.web.context.support.WebApplicationContextUtils
                            .getRequiredWebApplicationContext(mockMvc.getDispatcherServlet().getServletContext())
                            .getBean(com.ses.service.PeppolParticipantService.class);
            service.save(participant("ORGANIZATION", 1L, receiverId));
            service.save(participant("BP_COMPANY", 2L, supplierId));
        } finally {
            TenantTestSecurity.clear();
        }
    }

    private com.ses.entity.PeppolParticipant participant(String ownerType, Long ownerId, String participantId) {
        com.ses.entity.PeppolParticipant participant = new com.ses.entity.PeppolParticipant();
        participant.setOwnerType(ownerType);
        participant.setOwnerId(ownerId);
        participant.setSchemeId("0188");
        participant.setParticipantId(participantId);
        participant.setProvider("FAST_ACCOUNTING");
        participant.setStatus("VERIFIED");
        participant.setVerifiedAt(java.time.LocalDateTime.now());
        return participant;
    }

    private String party(String partyName, String participantId) {
        return "<" + partyName + "><Party><EndpointID schemeID=\"0188\">"
                + participantId + "</EndpointID></Party></" + partyName + ">";
    }

    private void scope(DigitalInvoice invoice) {
        invoice.setTenantId("default");
        invoice.setLegalEntityId(1L);
        invoice.setActorType("PROVIDER");
        invoice.setConfirmationSource("PROVIDER_CALLBACK");
        invoice.setHumanUserId(null);
    }

    private void saveWithTenantContext(DigitalInvoice invoice) {
        TenantTestSecurity.bindAs("default", "管理者");
        try {
            digitalInvoiceService.save(invoice);
        } finally {
            TenantTestSecurity.clear();
        }
    }
}
