package com.ses.integration;

import com.ses.BaseIntegrationTest;
import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.OvertimeAgreement;
import com.ses.entity.SysUser;
import com.ses.mapper.OvertimeAgreementMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.SysUserService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.changerequest.impl.EngineerChangeRequestServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** #1871〜#1874: 実機テストの不具合の、DBと認可を通す部分。 */
@Sql("/sql/engineer-schema-h2.sql")
class Issue1871To1874IntegrationTest extends BaseIntegrationTest {

    private static final long USER_ID = 1871L;

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private OvertimeAgreementMapper overtimeAgreementMapper;
    @Autowired private SysUserService sysUserService;
    @MockitoSpyBean private SysUserMapper sysUserMapper;
    @MockitoBean private EngineerAccountLinkService linkService;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    /** #1871: 他人の勤怠・契約の番号と、無い番号とで、応答が同じ。 */
    @Test
    void 他人の勤怠と無い勤怠は同じ応答になる() throws Exception {
        Long mine = engineer();
        when(linkService.findEngineerIdByUserId(any())).thenReturn(mine);
        Long othersContract = contract(engineer());
        Long othersRecord = workRecord(othersContract);
        Long ownRecord = workRecord(contract(mine));

        assertSame("/api/my/timesheet/%d/submit", othersRecord, true);
        assertSame("/api/my/timesheet/%d/report.pdf", othersRecord, false);
        assertSame("/api/my/timesheet/submit-by-month?contractId=%d&workMonth=2026-10", othersContract, true);
        // 本人の分は、所有の確認を通って業務の判定（未提出）まで進む
        assertThat(perform(get("/api/my/timesheet/" + ownRecord + "/report.pdf")).getStatus()).isEqualTo(400);
    }

    private void assertSame(String url, Long othersId, boolean write) throws Exception {
        MockHttpServletResponse others = perform(request(url, othersId, write));
        MockHttpServletResponse missing = perform(request(url, 99999999L, write));
        assertThat(others.getStatus()).as(url).isEqualTo(404);
        assertThat(missing.getStatus()).as(url).isEqualTo(404);
        assertThat(others.getContentAsString(StandardCharsets.UTF_8)).as(url)
                .isEqualTo(missing.getContentAsString(StandardCharsets.UTF_8));
    }

    private static MockHttpServletRequestBuilder request(String url, Long id, boolean write) {
        String target = String.format(url, id);
        return write ? post(target).with(csrf()) : get(target);
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request) throws Exception {
        SecurityContextHolder.clearContext();
        return mockMvc.perform(request.with(authentication(user("要員")))).andReturn().getResponse();
    }

    /** #1872: 削除した36協定と同じ法人・起算月で登録し直せ、有効な協定どうしは重ならない。 */
    @Test
    void 削除した36協定と同じ起算月で登録し直せる() {
        OvertimeAgreement first = agreement();
        overtimeAgreementMapper.insert(first);
        assertThatThrownBy(() -> overtimeAgreementMapper.insert(agreement())).isInstanceOf(DuplicateKeyException.class);

        overtimeAgreementMapper.deleteById(first.getId());
        OvertimeAgreement second = agreement();
        overtimeAgreementMapper.insert(second);
        // 登録し直した協定も、もう一度削除して登録できる
        overtimeAgreementMapper.deleteById(second.getId());
        overtimeAgreementMapper.insert(agreement());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_overtime_agreement WHERE legal_entity_id = 987001",
                Integer.class)).isEqualTo(3);
    }

    /** #1872と同じ原因: 誤って登録した所属期間・外注先への所属・組織も、削除すれば同じ内容で登録し直せる。 */
    @Test
    void 所属と外注先と組織も削除すれば同じ開始日で登録し直せる() {
        for (String insert : List.of(
                "INSERT INTO t_user_organization (user_id, organization_id, valid_from, valid_to) "
                        + "VALUES (987001, 987001, DATE '2036-01-01', DATE '2036-12-31')",
                "INSERT INTO t_engineer_bp_affiliation (engineer_id, bp_company_id, valid_from, valid_to) "
                        + "VALUES (987001, 987001, DATE '2036-01-01', DATE '2036-12-31')",
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from) "
                        + "VALUES (987001, 'ISSUE1872', '確認組織', '部', DATE '2036-01-01')")) {
            Long first = insert(insert);
            String table = insert.split(" ")[2];
            assertThatThrownBy(() -> insert(insert)).as(table).isInstanceOf(DuplicateKeyException.class);
            jdbc.update("UPDATE " + table + " SET deleted_flag = 1 WHERE id = ?", first);
            Long second = insert(insert);
            jdbc.update("UPDATE " + table + " SET deleted_flag = 1 WHERE id = ?", second);
            assertThat(insert(insert)).as(table).isNotNull();
        }
    }

    private static OvertimeAgreement agreement() {
        OvertimeAgreement agreement = new OvertimeAgreement();
        agreement.setLegalEntityId(987001L);
        agreement.setValidFrom(LocalDate.of(2036, 1, 1));
        agreement.setValidTo(LocalDate.of(2036, 12, 31));
        agreement.setSpecialClause(0);
        agreement.setVersion(0);
        return agreement;
    }

    /** #1873: 閲覧記録を書くダウンロードは、MySQLが書込みを断る readOnly にしない（H2では再現しないため設定で確かめる）。 */
    @Test
    void 変更申請の添付のダウンロードはreadOnlyにしない() {
        assertThat(Arrays.stream(EngineerChangeRequestServiceImpl.class.getDeclaredMethods())
                .filter(method -> method.getName().startsWith("downloadAttachment") && !method.isSynthetic()))
                .hasSize(2)
                .allSatisfy(method -> assertThat(method.getAnnotation(Transactional.class).readOnly()).isFalse());
    }

    /** #1874: 同時の登録で先の確認をすり抜けても、500ではなく「使用済み」で断る。 */
    @Test
    void 同時に同じログインIDを登録した方は使用済みで断る() {
        SysUser admin = user("issue1874-admin-" + System.nanoTime(), "管理者");
        sysUserMapper.insert(admin);
        SysUser existing = user("issue1874-" + System.nanoTime(), "営業");
        sysUserMapper.insert(existing);
        // 先の登録がまだ見えていない時点の確認を再現する
        doReturn(0L).when(sysUserMapper).countUsernameIncludingDeleted(eq(existing.getUsername()), any());
        Authentication operator = new UsernamePasswordAuthenticationToken(new LoginUser(admin, List.of()), null,
                List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        SecurityContextHolder.getContext().setAuthentication(operator);
        SysUser duplicate = user(existing.getUsername(), "営業");
        duplicate.setPassword("Passw0rd!2026x");

        assertThatThrownBy(() -> sysUserService.createUser(duplicate, operator))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("error.user.loginIdDuplicate"));
    }

    private static SysUser user(String username, String role) {
        return SysUser.builder().tenantId("default").username(username).password("x").realName("確認").role(role)
                .status(1).build();
    }

    private static Authentication user(String role) {
        SysUser user = user("issue1871", role);
        user.setId(USER_ID);
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
        return new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities, "default"), null, authorities);
    }

    private Long engineer() {
        return insert("INSERT INTO t_engineer (tenant_id, full_name, status, legal_entity_id) "
                + "VALUES ('default', '確認要員', '稼動中', 1)");
    }

    private Long contract(Long engineerId) {
        Long customerId = insert("INSERT INTO m_customer (tenant_id, company_name) VALUES ('default', '確認顧客')");
        Long projectId = insert("INSERT INTO t_project (project_name, customer_id, legal_entity_id) "
                + "VALUES ('確認案件', " + customerId + ", 1)");
        return insert("INSERT INTO t_contract (contract_no, customer_id, engineer_id, project_id, status, tenant_id, "
                + "start_date) VALUES ('C-" + System.nanoTime() + "', " + customerId + ", " + engineerId + ", " + projectId
                + ", '稼動中', 'default', DATE '2026-04-01')");
    }

    private Long workRecord(Long contractId) {
        return insert("INSERT INTO t_work_record (contract_id, work_month, actual_hours) VALUES ("
                + contractId + ", '2026-10', 160)");
    }

    private Long insert(String sql) {
        var keys = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(connection -> connection.prepareStatement(sql, new String[] {"id"}), keys);
        return keys.getKey().longValue();
    }
}
