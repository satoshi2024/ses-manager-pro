package com.ses.report;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.ReportRun;
import com.ses.entity.ReportTemplateVersion;
import com.ses.entity.SysUser;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ReportRunMapper;
import com.ses.mapper.ReportSectionAttemptMapper;
import com.ses.mapper.ReportSectionSnapshotMapper;
import com.ses.mapper.ReportTemplateVersionMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.DashboardService;
import com.ses.service.InvoiceService;
import com.ses.service.ManagementAccountingService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.SystemConfigService;
import com.ses.service.UtilizationCalcService;
import com.ses.service.UtilizationForecastService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTimezoneResolver;
import com.ses.service.billing.CashFlowForecastService;
import com.ses.service.report.ReportRecipientPreviewService;
import com.ses.service.report.impl.ReportRecipientPreviewServiceImpl;
import com.ses.service.report.impl.ReportSnapshotServiceImpl;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #749（IT26-R-02/R-04/R-10）仕様確認の回帰テスト。
 *
 * <p>全社（COMPANY）scopeの管理レポートは管理者recipientだけを許可し、組織scopeの
 * マネージャーは受信者確認でDENY（RECIPIENT_SCOPE_MISMATCH）になる。同じ理由で
 * マネージャーは全社runを一覧・閲覧できない。これは不具合ではなく承認済み仕様
 * （.kiro/specs/scheduled-management-reporting/design.md §3.2「全社reportは管理者
 * recipientだけを許可する」）であり、マネージャーへ配る場合はマネージャー自身の
 * 組織scopeのscheduleを作る。同一schedule・対象月の定期実行が1つの論理runへ
 * 収束する点（R-09）は既存のReportSnapshotServiceImplTest／
 * ReportScheduleDispatchPolicyMySqlTestが固定しているため、ここでは重複させない。
 */
class ReportScopePolicyIssue749Test {

    private ReportTemplateVersionMapper versionMapper;
    private SysUserMapper userMapper;
    private OrganizationScopeService scopeService;
    private ReportRecipientPreviewServiceImpl previewService;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        versionMapper = mock(ReportTemplateVersionMapper.class);
        userMapper = mock(SysUserMapper.class);
        scopeService = mock(OrganizationScopeService.class);
        previewService = new ReportRecipientPreviewServiceImpl(
                versionMapper, userMapper, scopeService, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 全社レポートの受信者確認では管理者だけ許可されマネージャーはscope不一致で拒否される() {
        authenticate(2L, "管理者");
        ReportTemplateVersion version = new ReportTemplateVersion();
        version.setId(3L);
        version.setTenantId("default");
        version.setStatus("PUBLISHED");
        version.setRecipientConfigJson("{\"userIds\":[2,7]}");
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(userMapper.selectList(any())).thenReturn(List.of(
                user(2L, "管理者"), user(7L, "マネージャー")));
        // マネージャー候補の現在scope（組織10のみ）を解決する際に使われる。
        when(scopeService.allowedOrganizationIds(any(LocalDate.class))).thenReturn(Set.of(10L));
        when(scopeService.allowedDirectUserIds(any(LocalDate.class))).thenReturn(Set.of());
        when(scopeService.allowedEngineerIds(any(LocalDate.class))).thenReturn(Set.of());
        when(scopeService.allowedContractIds(any(LocalDate.class))).thenReturn(Set.of());
        when(scopeService.allowedInvoiceIds(any(LocalDate.class))).thenReturn(Set.of());

        var result = previewService.preview(3L, YearMonth.of(2026, 11));

        assertThat(result.getRecipients()).hasSize(2);
        assertThat(result.getRecipients()).filteredOn(r -> r.getRecipientUserId() == 2L)
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.getScopeDecision()).isEqualTo("ALLOW");
                    assertThat(r.getReasonCode()).isEqualTo("SCOPE_MATCH");
                });
        assertThat(result.getRecipients()).filteredOn(r -> r.getRecipientUserId() == 7L)
                .singleElement()
                .satisfies(r -> {
                    assertThat(r.getScopeDecision()).isEqualTo("DENY");
                    assertThat(r.getReasonCode()).isEqualTo("RECIPIENT_SCOPE_MISMATCH");
                });
    }

    @Test
    void マネージャーは全社runを閲覧できず管理者は閲覧できる() {
        ReportSnapshotServiceImpl snapshotService = snapshotService(mock(ReportRunMapper.class));
        ReportRun companyRun = new ReportRun();
        companyRun.setId(1L);
        companyRun.setTenantId("default");
        companyRun.setScopeOwnerType("COMPANY");
        companyRun.setScopeOwnerId(null);
        companyRun.setPrincipalType("HUMAN_PRINCIPAL");

        authenticate(7L, "マネージャー");
        assertThatThrownBy(() -> snapshotService.assertAccessible(companyRun))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(403))
                .hasMessage("error.managementReport.scopeDenied");

        authenticate(2L, "管理者");
        assertThatCode(() -> snapshotService.assertAccessible(companyRun))
                .doesNotThrowAnyException();
    }

    @Test
    void マネージャーのrun一覧は自分の組織scopeのrunだけに絞られる() {
        ReportRunMapper runMapper = mock(ReportRunMapper.class);
        when(runMapper.selectList(any())).thenReturn(List.of());
        ReportSnapshotServiceImpl snapshotService = snapshotService(runMapper);

        authenticate(7L, "マネージャー");
        assertThat(snapshotService.listRecentRuns(20)).isEmpty();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<QueryWrapper<ReportRun>> captor = ArgumentCaptor.forClass(QueryWrapper.class);
        verify(runMapper).selectList(captor.capture());
        QueryWrapper<ReportRun> query = captor.getValue();
        assertThat(query.getSqlSegment()).contains("scope_owner_id").contains("scope_owner_type");
        assertThat(query.getParamNameValuePairs().values()).contains(7L, "ORGANIZATION");
    }

    private ReportSnapshotServiceImpl snapshotService(ReportRunMapper runMapper) {
        return new ReportSnapshotServiceImpl(
                mock(ReportTemplateVersionMapper.class),
                runMapper,
                mock(ReportSectionAttemptMapper.class),
                mock(ReportSectionSnapshotMapper.class),
                mock(SysUserMapper.class),
                scopeService,
                mock(MonthlyClosingService.class),
                mock(DashboardService.class),
                mock(UtilizationCalcService.class),
                mock(UtilizationForecastService.class),
                mock(EngineerMapper.class),
                mock(ContractMapper.class),
                mock(SystemConfigService.class),
                mock(CashFlowForecastService.class),
                mock(ManagementAccountingService.class),
                mock(InvoiceService.class),
                new ObjectMapper(),
                mock(ReportRecipientPreviewService.class),
                mock(AccountingTimezoneResolver.class));
    }

    private void authenticate(Long id, String role) {
        SysUser user = user(id, role);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new LoginUser(user, List.of(new SimpleGrantedAuthority("ROLE_" + role))),
                "N/A", List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    private SysUser user(Long id, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setStatus(1);
        user.setRole(role);
        user.setTenantId("default");
        return user;
    }
}
