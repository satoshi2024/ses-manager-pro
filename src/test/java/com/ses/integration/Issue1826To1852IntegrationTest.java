package com.ses.integration;

import com.ses.BaseIntegrationTest;
import com.ses.common.exception.BusinessException;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.config.LoginUser;
import com.ses.entity.SysUser;
import com.ses.mapper.ResumeIngestionMapper;
import com.ses.service.ExternalAccountService;
import com.ses.service.SystemConfigService;
import com.ses.service.impl.MonthlyClosingApprovalAdapter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.context.jdbc.SqlConfig;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** #1834・#1835・#1844・#1848: 実機テストの不具合の、DBと認可を通す部分。 */
@Sql(scripts = "/sql/schema-document-archive-h2.sql")
@Sql(scripts = "/sql/document-type-reseed-h2.sql",
        config = @SqlConfig(transactionMode = SqlConfig.TransactionMode.ISOLATED))
class Issue1826To1852IntegrationTest extends BaseIntegrationTest {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ResumeIngestionMapper resumeIngestionMapper;
    @Autowired private ExternalAccountService externalAccountService;
    @Autowired private SystemConfigService systemConfigService;
    @Autowired private com.ses.mapper.SysUserMapper sysUserMapper;
    @Autowired private com.ses.mapper.UserOrganizationMapper userOrganizationMapper;
    @Autowired private com.ses.mapper.OrganizationUnitMapper organizationUnitMapper;
    @Autowired private MonthlyClosingApprovalAdapter monthlyClosingApprovalAdapter;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        login("管理者");
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    void 同じ内容の取込は同じ法人の有効なものだけ数える() {
        resume(918001L, 1L, 0, "a");
        resume(918002L, 1L, 0, "a");
        resume(918003L, 1L, 0, "b");
        resume(918004L, 2L, 0, "a");
        resume(918005L, 1L, 1, "a");

        assertThat(resumeIngestionMapper.countSameFile(918002L, "default", 1L)).isEqualTo(1);
        assertThat(resumeIngestionMapper.countSameFile(918003L, "default", 1L)).isZero();
        assertThat(resumeIngestionMapper.countSameFile(918002L, "other", 1L)).isZero();
    }

    private void resume(long id, long legalEntityId, int deleted, String hashChar) {
        jdbc.update("INSERT INTO t_resume_ingestion (id, tenant_id, legal_entity_id, original_file_name, status, "
                + "deleted_flag) VALUES (?, 'default', ?, 'a.pdf', '要確認', ?)", id, legalEntityId, deleted);
        jdbc.update("INSERT INTO t_document_version (tenant_id, document_id, version_no, storage_key, original_name, "
                + "sha256, source_type, business_key, version_discriminator) "
                + "VALUES ('default', ?, 1, ?, 'a.pdf', ?, 'RESUME', ?, 'v1')",
                id, "k" + id, hashChar.repeat(64), "RESUME_INGESTION:" + id);
    }

    @Test
    void 外部アカウントは識別子と割当先の氏名で探せる() {
        Long systemId = jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) + 1 FROM m_external_account_system", Long.class);
        jdbc.update("INSERT INTO t_engineer (id, tenant_id, legal_entity_id, full_name, employment_type, deleted_flag) "
                + "VALUES (918101, 'default', 1, '検索 花子', '正社員', 0)");
        account(systemId, "issue1835-alpha@example.com", 918101L);
        account(systemId, "issue1835_beta@example.com", 918102L);

        joinLegalEntity();

        assertThat(identifiers("1835-alpha", systemId)).containsExactly("issue1835-alpha@example.com");
        assertThat(identifiers("検索 花子", systemId)).containsExactly("issue1835-alpha@example.com");
        // 「_」は1文字の代わりではなく、その文字として探す
        assertThat(identifiers("issue1835_", systemId)).containsExactly("issue1835_beta@example.com");
        assertThat(identifiers(null, systemId)).hasSize(2);
        assertThat(identifiers("該当なし", systemId)).isEmpty();
    }

    private void joinLegalEntity() {
        SysUser user = SysUser.builder().tenantId("default").username("issue1835-" + System.nanoTime())
                .password("x").role("HR").status(1).build();
        sysUserMapper.insert(user);
        userOrganizationMapper.insert(com.ses.entity.UserOrganization.builder().tenantId("default").userId(user.getId())
                .organizationId(ensureLegalEntityFixture(organizationUnitMapper)).primaryFlag(1)
                .validFrom(java.time.LocalDate.of(2020, 1, 1)).build());
        authenticate(user);
    }

    private Long ensureLegalEntityFixture(com.ses.mapper.OrganizationUnitMapper mapper) {
        List<com.ses.entity.OrganizationUnit> existing = mapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.OrganizationUnit>()
                .eq(com.ses.entity.OrganizationUnit::getLegalEntityId, 1L));
        if (existing.isEmpty()) {
            com.ses.entity.OrganizationUnit fixture = com.ses.entity.OrganizationUnit.builder()
                    .tenantId(1L).legalEntityId(1L)
                    .code("EXT_SCOPE_TEST").name("外部アカウント境界テスト法人")
                    .type("COMPANY").validFrom(java.time.LocalDate.of(2020, 1, 1))
                    .status("ACTIVE").version(0).build();
            mapper.insert(fixture);
            return fixture.getId();
        }
        return existing.get(0).getId();
    }

    private void account(long systemId, String identifier, long engineerId) {
        jdbc.update("INSERT INTO t_external_account_reference (tenant_id, legal_entity_id, system_id, account_identifier, "
                + "assignee_type, assignee_id, status) VALUES ('default', 1, ?, ?, 'ENGINEER', ?, 'ACTIVE')",
                systemId, identifier, engineerId);
    }

    private List<String> identifiers(String keyword, Long systemId) {
        return externalAccountService.searchAccountsByKeyword(keyword, 1, 20, systemId, null, null, null, null)
                .getRecords().stream().map(com.ses.entity.ExternalAccountReference::getAccountIdentifier).toList();
    }

    @Test
    void 設定の入力規則は数値と選択だけ返す() {
        assertThat(systemConfigService.inputRule("no.such.key")).isNull();
        Map<String, Object> choice = systemConfigService.inputRule("attendance.sync.provider");
        assertThat(choice).as("選択肢のある設定").containsKey("allowed");
    }

    @Test
    void 締めの申請は適用できる役割だけが出せる() {
        login("HR");
        assertThatThrownBy(() -> monthlyClosingApprovalAdapter.validateBeforeRequest(null))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(403);
                    assertThat(e.getMessageKey()).isEqualTo("error.closing.roleDenied");
                });
    }

    private static void login(String role) {
        SysUser user = SysUser.builder().tenantId("default").username("issue1826").password("x").role(role).status(1).build();
        user.setId(918900L);
        authenticate(user);
    }

    private static void authenticate(SysUser user) {
        LoginUser principal = new LoginUser(user, List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole())));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }
}
