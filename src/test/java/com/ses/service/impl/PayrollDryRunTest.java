package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.payroll.PayrollDryRunResultDto;
import com.ses.entity.Engineer;
import com.ses.entity.FreeeConnection;
import com.ses.entity.FreeeEmployeeLink;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.FreeeConnectionMapper;
import com.ses.mapper.FreeeEmployeeLinkMapper;
import com.ses.service.FreeeIntegrationService;
import com.ses.test.ProductionHttpMessageConverters;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * #1762: 給与ドライラン（対象者限定の試算確認）。
 *
 * <ul>
 *   <li>指定要員分だけ返り、対象外要員の明細は返らない</li>
 *   <li>外部通信は明細取得GETのみ（送信・確定なし）。DB書込みも無い</li>
 *   <li>空・上限超過の対象指定は400で、外部通信前に拒否される</li>
 * </ul>
 */
@DisplayName("#1762 給与ドライラン")
class PayrollDryRunTest {

    private static final String HR_BASE = "https://api.freee.co.jp/hr";
    private static final String SALARY = HR_BASE + "/api/v1/salaries/employee_payroll_statements";

    private FreeeConnectionMapper connectionMapper;
    private FreeeEmployeeLinkMapper linkMapper;
    private EngineerMapper engineerMapper;
    private MockRestServiceServer server;
    private FreeeIntegrationServiceImpl service;

    @BeforeEach
    void setUp() throws Exception {
        connectionMapper = mock(FreeeConnectionMapper.class);
        linkMapper = mock(FreeeEmployeeLinkMapper.class);
        engineerMapper = mock(EngineerMapper.class);
        RestTemplate restTemplate = ProductionHttpMessageConverters.restTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        ApplicationContext applicationContext = mock(ApplicationContext.class);
        service = new FreeeIntegrationServiceImpl(connectionMapper, linkMapper, engineerMapper,
                restTemplate, applicationContext);
        ReflectionTestUtils.setField(service, "apiBase", "https://api.freee.co.jp");
        ReflectionTestUtils.setField(service, "oauthBase", "https://accounts.secure.freee.co.jp/public_api");
        ReflectionTestUtils.setField(service, "hrApiBase", HR_BASE);
        ReflectionTestUtils.setField(service, "clientId", "fixture-client-id");
        ReflectionTestUtils.setField(service, "clientSecret", "fixture-client-secret");
        ReflectionTestUtils.setField(service, "redirectUri", "http://localhost:8080/integrations/freee/callback");
        ReflectionTestUtils.setField(service, "encryptionKey", "change-me-change-me-change-me-1234");
        ReflectionTestUtils.setField(service, "activeProfile", "test");
        when(applicationContext.getBean(FreeeIntegrationService.class)).thenReturn(service);
        seedConnection();
        seedLinksAndEngineers();
    }

    private String encrypt(String plain) throws Exception {
        Method m = FreeeIntegrationServiceImpl.class.getDeclaredMethod("encrypt", String.class);
        m.setAccessible(true);
        return (String) m.invoke(service, plain);
    }

    private void seedConnection() throws Exception {
        FreeeConnection c = new FreeeConnection();
        c.setId(1L);
        c.setCompanyId(123L);
        c.setAccessTokenEncrypted(encrypt("fixture-access-token"));
        c.setRefreshTokenEncrypted(encrypt("fixture-refresh-token"));
        c.setTokenExpiresAt(LocalDateTime.now().plusHours(1));
        c.setConnectionStatus("CONNECTED");
        when(connectionMapper.selectOne(any())).thenReturn(c);
    }

    /** 501→engineer7、502→engineer8（どちらも現在companyの有効link・正社員）。 */
    private void seedLinksAndEngineers() {
        List<FreeeEmployeeLink> links = new ArrayList<>();
        links.add(link(7L, "501"));
        links.add(link(8L, "502"));
        when(linkMapper.selectList(any())).thenReturn(links);
        when(engineerMapper.selectList(any())).thenReturn(List.of(
                engineer(7L, "テスト要員7"), engineer(8L, "テスト要員8")));
    }

    private FreeeEmployeeLink link(Long engineerId, String employeeId) {
        FreeeEmployeeLink l = new FreeeEmployeeLink();
        l.setEngineerId(engineerId);
        l.setFreeeEmployeeId(employeeId);
        l.setFreeeCompanyId(123L);
        return l;
    }

    private Engineer engineer(long id, String name) {
        Engineer e = new Engineer();
        e.setId(id);
        e.setFullName(name);
        e.setEmploymentType("正社員");
        return e;
    }

    /** 501（総支給250000）と502（総支給300000）の2件。GET 1回だけを期待する。 */
    private void expectTwoSalaries() {
        String body = "{\"employee_payroll_statements\":["
                + "{\"id\":9001,\"company_id\":123,\"employee_id\":501,\"employee_num\":\"E-501\","
                + "\"pay_date\":\"2026-07-25\",\"fixed\":false,\"calc_status\":\"calculated\","
                + "\"gross_payment_amount\":\"250000\",\"total_deduction_amount\":\"50000\","
                + "\"net_payment_amount\":\"200000\",\"total_deduction_employer_share\":\"32000\","
                + "\"payments\":[{\"name\":\"基本給\",\"amount\":\"250000\"}],"
                + "\"deductions\":[{\"name\":\"所得税\",\"amount\":\"50000\"}],"
                + "\"deductions_employer_share\":[]},"
                + "{\"id\":9002,\"company_id\":123,\"employee_id\":502,\"employee_num\":\"E-502\","
                + "\"pay_date\":\"2026-07-25\",\"fixed\":false,\"calc_status\":\"calculated\","
                + "\"gross_payment_amount\":\"300000\",\"total_deduction_amount\":\"60000\","
                + "\"net_payment_amount\":\"240000\",\"total_deduction_employer_share\":\"38000\","
                + "\"payments\":[{\"name\":\"基本給\",\"amount\":\"300000\"}],"
                + "\"deductions\":[{\"name\":\"所得税\",\"amount\":\"60000\"}],"
                + "\"deductions_employer_share\":[]}],\"total_count\":2}";
        server.expect(once(), requestTo(org.hamcrest.Matchers.startsWith(SALARY + "?")))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private void assertNoDbWrites() {
        verify(connectionMapper, never()).insert(any(FreeeConnection.class));
        verify(connectionMapper, never()).updateById(any(FreeeConnection.class));
        verify(connectionMapper, never()).deleteById(any(java.io.Serializable.class));
        verify(linkMapper, never()).insert(any(FreeeEmployeeLink.class));
        verify(linkMapper, never()).updateById(any(FreeeEmployeeLink.class));
        verify(linkMapper, never()).deleteById(any(java.io.Serializable.class));
        verify(engineerMapper, never()).insert(any(Engineer.class));
        verify(engineerMapper, never()).updateById(any(Engineer.class));
        verify(engineerMapper, never()).deleteById(any(java.io.Serializable.class));
    }

    @Test
    @DisplayName("1名指定: その要員分だけ返り、対象外は返らない。GETのみ・DB書込みなし")
    void 一名だけ試算できる() {
        expectTwoSalaries();

        PayrollDryRunResultDto result = service.dryRunStatements(List.of(7L), 2026, 7, "salary");

        assertTrue(result.isDryRun());
        assertEquals(1, result.getRequestedCount());
        assertEquals(1, result.getStatements().size());
        assertEquals(7L, result.getStatements().get(0).getEngineerId());
        assertEquals(new BigDecimal("250000"), result.getStatements().get(0).getGrossAmount());
        assertEquals(new BigDecimal("200000"), result.getStatements().get(0).getNetAmount());
        assertTrue(result.getMissingEngineerIds().isEmpty());
        server.verify();
        assertNoDbWrites();
    }

    @Test
    @DisplayName("複数指定＋重複＋明細なし要員: 重複除去され、missingに残る")
    void 複数名とmissing() {
        expectTwoSalaries();

        PayrollDryRunResultDto result = service.dryRunStatements(
                List.of(7L, 7L, 8L, 99L), 2026, 7, "salary");

        assertEquals(3, result.getRequestedCount());
        assertEquals(2, result.getStatements().size());
        assertEquals(List.of(99L), result.getMissingEngineerIds());
        server.verify();
        assertNoDbWrites();
    }

    @Test
    @DisplayName("対象が空・上限超過・null要素は400で、外部通信しない")
    void 不正な対象指定を拒否する() {
        BusinessException empty = assertThrows(BusinessException.class,
                () -> service.dryRunStatements(List.of(), 2026, 7, "salary"));
        assertEquals(400, empty.getCode());
        assertEquals("error.payroll.dryRun.noTarget", empty.getMessageKey());

        List<Long> tooMany = LongStream.rangeClosed(1, 51).boxed().toList();
        BusinessException over = assertThrows(BusinessException.class,
                () -> service.dryRunStatements(tooMany, 2026, 7, "salary"));
        assertEquals(400, over.getCode());
        assertEquals("error.payroll.dryRun.tooManyTargets", over.getMessageKey());

        List<Long> withNull = new ArrayList<>(List.of(7L));
        withNull.add(null);
        assertThrows(BusinessException.class,
                () -> service.dryRunStatements(withNull, 2026, 7, "salary"));

        server.verify();
        assertNoDbWrites();
    }
}
