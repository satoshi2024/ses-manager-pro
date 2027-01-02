package com.ses.service.invoice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.invoice.InvoiceBulkSendDtos.PreviewRow;
import com.ses.dto.invoice.InvoiceBulkSendDtos.ResultRow;
import com.ses.dto.invoice.InvoiceBulkSendDtos.Target;
import com.ses.entity.SysUser;
import com.ses.config.LoginUser;
import com.ses.service.InvoicePdfService;
import com.ses.service.MailService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.security.DataScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * 請求書の一括送付（#1867）。実際の承認エンジンと専用の H2 で確かめる。メールは差し替えた {@link MailService} だけで、
 * 実際には送らない。1枚ごとに別の transaction でcommitするため、クラスには {@code @Transactional} を付けない。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:issue1867-test;DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class InvoiceBulkSendIntegrationTest {

    private static final String RECIPIENT = "billing@example.invalid";

    @Autowired private InvoiceBulkSendService service;
    @Autowired private ApprovalEngineService approvalEngine;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @MockitoBean private MailService mailService;
    @MockitoBean private InvoicePdfService invoicePdfService;
    @MockitoSpyBean private DataScopeService dataScopeService;

    private long applicant;
    private long approver;
    private long mailCustomer;
    private long noAddressCustomer;
    private long manualCustomer;

    @BeforeEach
    void setUp() {
        cleanUp();
        applicant = user("issue1867-applicant");
        approver = user("issue1867-approver");
        login(applicant);
        long organization = insert("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 'ISSUE-1867', '試験本部', '事業部', '2020-01-01', '有効')");
        insert("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from) VALUES ("
                + applicant + ", " + organization + ", 1, '2020-01-01')");
        long route = insert("INSERT INTO m_approval_route (tenant_id, request_type, valid_from) "
                + "VALUES ('default', 'invoice.send', '2020-01-01')");
        insert("INSERT INTO m_approval_route_step (route_id, step_no, parallel_group, approver_type, approver_value) "
                + "VALUES (" + route + ", 1, 1, 'ROLE', '管理者')");
        mailCustomer = customer("メール顧客", "EMAIL", "'" + RECIPIENT + "'");
        noAddressCustomer = customer("宛先なし顧客", "EMAIL", "NULL");
        manualCustomer = customer("手渡し顧客", "PDF", "NULL");
        when(invoicePdfService.generate(any())).thenReturn(new byte[] {1});
    }

    @AfterEach
    void tearDown() {
        cleanUp();
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 確認の画面は宛先と金額を出し送れない請求書に理由を付ける() {
        long ok = invoice(mailCustomer, "未送付");
        long noAddress = invoice(noAddressCustomer, "未送付");
        long manual = invoice(manualCustomer, "未送付");
        long sent = invoice(mailCustomer, "送付済");

        List<PreviewRow> rows = service.preview(List.of(ok, noAddress, manual, sent, 999_999L, ok));

        assertThat(rows).extracting(PreviewRow::getInvoiceId).containsExactly(ok, noAddress, manual, sent, 999_999L);
        assertThat(rows).extracting(PreviewRow::isSendable).containsExactly(true, false, true, false, false);
        assertThat(rows.get(0).getRecipient()).isEqualTo(RECIPIENT);
        assertThat(rows.get(0).getCustomerName()).isEqualTo("メール顧客");
        assertThat(rows.get(0).getTotal()).isEqualByComparingTo("110000");
        assertThat(rows.get(1).getReason()).contains("メールアドレスが未登録");
        assertThat(rows.get(2).isEmail()).isFalse();
        assertThat(rows.get(3).getReason()).isEqualTo("すでに送付済みです");
        assertThat(rows.get(4).getInvoiceNo()).isNull();
        assertThat(requests()).isZero();
    }

    @Test
    void 一枚が申請できなくてもほかは申請しメールは承認の後に一度だけ送る() {
        long first = invoice(mailCustomer, "未送付");
        long noAddress = invoice(noAddressCustomer, "未送付");
        long second = invoice(mailCustomer, "未送付");
        long manual = invoice(manualCustomer, "未送付");
        List<Target> targets = targets(first, noAddress, second, manual);

        List<ResultRow> rows = service.send(targets);

        assertThat(rows).extracting(ResultRow::getStatus)
                .containsExactly("REQUESTED", "FAILED", "REQUESTED", "REQUESTED");
        assertThat(rows.get(1).getReason()).contains("メールアドレスが未登録");
        assertThat(requests()).isEqualTo(3);
        verifyMails(0);

        // もう一度押しても、申請は増えない。
        assertThat(service.send(targets)).extracting(ResultRow::getStatus)
                .containsExactly("SKIPPED", "FAILED", "SKIPPED", "SKIPPED");
        assertThat(requests()).isEqualTo(3);

        approve(first);
        approve(manual);
        assertThat(status(first)).isEqualTo("送付済");
        assertThat(status(manual)).isEqualTo("送付済");
        assertThat(status(second)).isEqualTo("未送付");
        verifyMails(1);
        verify(mailService, times(1)).sendWithAttachment(eq(RECIPIENT), anyString(), anyString(), eq(first), any(), anyString());

        // 送付済みの請求書をやり直しても、2通目は送らない。
        login(applicant);
        ResultRow again = service.send(targets(first)).get(0);
        assertThat(again.getStatus()).isEqualTo("SKIPPED");
        assertThat(again.getReason()).isEqualTo("すでに送付済みです");
        verifyMails(1);
    }

    @Test
    void 確認の後に直された請求書は申請しない() {
        long changed = invoice(mailCustomer, "未送付");
        List<Target> targets = targets(changed);
        jdbc.update("UPDATE t_invoice SET total = 220000, version = version + 1 WHERE id = ?", changed);

        ResultRow row = service.send(targets).get(0);

        assertThat(row.getStatus()).isEqualTo("FAILED");
        assertThat(row.getReason()).startsWith("確認した後に請求書の内容が変わりました");
        assertThat(requests()).isZero();
    }

    @Test
    void 担当外の請求書は無い請求書と同じ答えにして申請しない() {
        long mine = invoice(mailCustomer, "未送付");
        long others = invoice(manualCustomer, "未送付");
        doReturn(true).when(dataScopeService).isSalesDataScoped();
        doReturn(java.util.Set.of(mailCustomer)).when(dataScopeService).allowedCustomerIds();
        doThrow(BusinessException.of(404, "error.scope.notFound")).when(dataScopeService).assertAllowedCustomer(manualCustomer);
        org.mockito.Mockito.doNothing().when(dataScopeService).assertAllowedCustomer(mailCustomer);

        PreviewRow hidden = service.preview(List.of(others)).get(0);
        List<ResultRow> rows = service.send(targets(others, mine));

        assertThat(hidden.getInvoiceNo()).isNull();
        assertThat(hidden.getTotal()).isNull();
        assertThat(hidden.getReason()).isEqualTo("請求書が見つかりません");
        assertThat(rows).extracting(ResultRow::getStatus).containsExactly("FAILED", "REQUESTED");
        assertThat(rows.get(0).getInvoiceNo()).isNull();
        assertThat(rows.get(0).getReason()).isEqualTo("請求書が見つかりません");
        assertThat(requests()).isEqualTo(1);
    }

    @Test
    void 三十枚を同時に二回申請しても申請は一枚に一つだけ() throws Exception {
        long[] ids = IntStream.range(0, 30).mapToLong(i -> invoice(mailCustomer, "未送付")).toArray();
        List<Target> targets = targets(ids);
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<List<ResultRow>>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(pool.submit(() -> {
                    login(applicant);
                    try {
                        start.await();
                        return service.send(targets);
                    } finally {
                        SecurityContextHolder.clearContext();
                        AccountingTenantContextHolder.clear();
                    }
                }));
            }
            List<ResultRow> rows = new ArrayList<>();
            for (Future<List<ResultRow>> future : futures) {
                rows.addAll(future.get());
            }
            assertThat(rows).filteredOn(row -> "REQUESTED".equals(row.getStatus())).hasSize(30);
            assertThat(rows).filteredOn(row -> "SKIPPED".equals(row.getStatus())).hasSize(30);
        } finally {
            pool.shutdownNow();
        }
        assertThat(requests()).isEqualTo(30);
        verifyMails(0);
    }

    @Test
    void APIは件数と空を確かめ請求の画面を使えない人を断る() throws Exception {
        long id = invoice(mailCustomer, "未送付");
        String one = "{\"invoices\":[{\"invoiceId\":" + id + ",\"version\":0}]}";

        assertThat(perform(send(one), "HR").getStatus()).isEqualTo(403);
        assertThat(perform(send("{\"invoices\":[]}"), "管理者").getStatus()).isEqualTo(400);
        assertThat(perform(send("{\"invoices\":[null]}"), "管理者").getStatus()).isEqualTo(400);
        assertThat(perform(send("{\"invoices\":[{\"invoiceId\":" + id + "}]}"), "管理者").getStatus()).isEqualTo(400);
        String many = "{\"invoices\":[" + String.join(",", LongStream.rangeClosed(1, 101)
                .mapToObj(i -> "{\"invoiceId\":" + i + ",\"version\":0}").toList()) + "]}";
        assertThat(perform(send(many), "管理者").getStatus()).isEqualTo(400);
        assertThat(requests()).isZero();

        JsonNode preview = body(perform(get("/api/invoices/bulk-send/preview?invoiceIds=" + id), "管理者"));
        assertThat(preview.at("/data/0/sendable").asBoolean()).isTrue();
        JsonNode sent = body(perform(send(one), "管理者"));
        assertThat(sent.at("/data/0/status").asText()).isEqualTo("REQUESTED");
        assertThat(requests()).isEqualTo(1);
    }

    private MockHttpServletRequestBuilder send(String json) {
        return put("/api/invoices/bulk-send").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request, String role) throws Exception {
        SecurityContextHolder.clearContext();
        return mockMvc.perform(request.with(authentication(token(applicant, role)))).andReturn().getResponse();
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private void verifyMails(int count) {
        verify(mailService, count == 0 ? never() : times(count))
                .sendWithAttachment(anyString(), anyString(), anyString(), any(), any(), anyString());
    }

    private void approve(long invoiceId) {
        login(approver);
        Long request = jdbc.queryForObject("SELECT id FROM t_approval_request WHERE target_type = 'INVOICE' AND target_id = ?",
                Long.class, invoiceId);
        assertThat(approvalEngine.approve(request, approver, "確認")).isEqualTo("approved");
    }

    private List<Target> targets(long... ids) {
        return LongStream.of(ids).mapToObj(id -> {
            Target target = new Target();
            target.setInvoiceId(id);
            target.setVersion(0);
            return target;
        }).toList();
    }

    private long requests() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_approval_request WHERE request_type = 'invoice.send'", Long.class);
    }

    private String status(long invoiceId) {
        return jdbc.queryForObject("SELECT status FROM t_invoice WHERE id = ?", String.class, invoiceId);
    }

    private long user(String name) {
        return insert("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status) VALUES ('default', '"
                + name + "', 'x', '試験', '管理者', 1)");
    }

    private long customer(String name, String preference, String email) {
        return insert("INSERT INTO m_customer (tenant_id, legal_entity_id, company_name, delivery_preference, contact_email) "
                + "VALUES ('default', 1, '" + name + "', '" + preference + "', " + email + ")");
    }

    private long invoice(long customerId, String status) {
        return insert("INSERT INTO t_invoice (invoice_no, customer_id, billing_month, subtotal, tax, total, status, "
                + "issued_date, due_date, created_by, legal_entity_id) VALUES ('ISSUE1867-" + System.nanoTime() + "', " + customerId
                + ", '2036-10', 100000, 10000, 110000, '" + status + "', '2036-10-31', '2036-11-30', " + applicant + ", 1)");
    }

    private long insert(String sql) {
        var keys = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(connection -> connection.prepareStatement(sql, new String[] {"id"}), keys);
        return keys.getKey().longValue();
    }

    private static UsernamePasswordAuthenticationToken token(long userId, String role) {
        SysUser user = new SysUser();
        user.setId(userId);
        user.setUsername("issue1867-" + userId);
        user.setRole(role);
        user.setStatus(1);
        user.setTenantId("default");
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
        return new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities, "default"), null, authorities);
    }

    private static void login(long userId) {
        AccountingTenantContextHolder.setTenantId("default");
        SecurityContextHolder.getContext().setAuthentication(token(userId, "管理者"));
    }

    private void cleanUp() {
        for (String sql : List.of(
                "DELETE FROM t_approval_action", "DELETE FROM t_approval_participant", "DELETE FROM t_approval_request",
                "DELETE FROM m_approval_route_step", "DELETE FROM m_approval_route",
                "DELETE FROM t_invoice WHERE invoice_no LIKE 'ISSUE1867-%'",
                "DELETE FROM m_customer WHERE company_name IN ('メール顧客', '宛先なし顧客', '手渡し顧客')",
                "DELETE FROM t_user_organization WHERE organization_id IN (SELECT id FROM m_organization_unit WHERE code = 'ISSUE-1867')",
                "DELETE FROM m_organization_unit WHERE code = 'ISSUE-1867'",
                "DELETE FROM sys_user WHERE username LIKE 'issue1867-%'")) {
            jdbc.update(sql);
        }
    }
}
