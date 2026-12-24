package com.ses.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.ReportRun;
import com.ses.entity.ReportTemplateVersion;
import com.ses.entity.SysUser;
import com.ses.mapper.ReportTemplateVersionMapper;
import com.ses.mapper.RoleMenuMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.report.impl.ReportRecipientPreviewServiceImpl;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReportRecipientPreviewServiceImplTest {

    private ReportTemplateVersionMapper versionMapper;
    private SysUserMapper userMapper;
    private OrganizationScopeService scopeService;
    private ReportRecipientPreviewServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        versionMapper = mock(ReportTemplateVersionMapper.class);
        userMapper = mock(SysUserMapper.class);
        scopeService = mock(OrganizationScopeService.class);
        service = new ReportRecipientPreviewServiceImpl(versionMapper, userMapper, scopeService, new ObjectMapper());
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                loginUser(1L, "マネージャー"), "N/A", List.of(new SimpleGrantedAuthority("ROLE_マネージャー"))));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void reportScopeがrecipientScopeに包含される場合だけmanagerへ許可する() {
        ReportTemplateVersion version = publishedVersion();
        SysUser recipient = user(2L, "マネージャー", "default");
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(userMapper.selectList(any())).thenReturn(List.of(recipient));
        when(scopeService.allowedOrganizationIds(any(LocalDate.class)))
                .thenReturn(Set.of(10L), Set.of(10L, 11L));
        when(scopeService.allowedDirectUserIds(any(LocalDate.class)))
                .thenReturn(Set.of(), Set.of());

        recipient.setRealName("配布 先子");
        var result = service.preview(3L, YearMonth.of(2026, 8));

        assertThat(result.getRecipients()).singleElement()
                .extracting(item -> item.getScopeDecision()).isEqualTo("ALLOW");
        // #1220: 配布確認の窓で宛先を氏名で出せるよう表示名を持つ。
        assertThat(result.getRecipients()).singleElement()
                .extracting(item -> item.getRecipientName()).isEqualTo("配布 先子");
    }

    @Test
    void recipientScopeがreportScopeより狭い場合は配布対象にしない() {
        ReportTemplateVersion version = publishedVersion();
        SysUser recipient = user(2L, "マネージャー", "default");
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(userMapper.selectList(any())).thenReturn(List.of(recipient));
        when(scopeService.allowedOrganizationIds(any(LocalDate.class)))
                .thenReturn(Set.of(10L, 11L), Set.of(10L));
        when(scopeService.allowedDirectUserIds(any(LocalDate.class)))
                .thenReturn(Set.of(), Set.of());

        assertThatThrownBy(() -> service.preview(3L, YearMonth.of(2026, 8)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.managementReport.recipientScopeDenied");
    }

    @Test
    void 不正roleのみのrecipient設定は既定の管理者へフォールバックしない() {
        ReportTemplateVersion version = publishedVersion();
        version.setRecipientConfigJson("{\"roles\":[\"営業\"]}");
        when(versionMapper.selectOne(any())).thenReturn(version);

        assertThatThrownBy(() -> service.preview(3L, YearMonth.of(2026, 8)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.managementReport.recipientConfigInvalid");
    }

    @Test
    void 営業とマネージャーの混在設定はマネージャーだけを候補にする() {
        ReportTemplateVersion version = publishedVersion();
        version.setRecipientConfigJson("{\"roles\":[\"営業\",\"マネージャー\"]}");
        SysUser recipient = user(2L, "マネージャー", "default");
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(userMapper.selectList(any())).thenReturn(List.of(recipient));
        when(scopeService.allowedOrganizationIds(any(LocalDate.class))).thenReturn(Set.of(10L), Set.of(10L));
        when(scopeService.allowedDirectUserIds(any(LocalDate.class))).thenReturn(Set.of(), Set.of());

        var result = service.preview(3L, YearMonth.of(2026, 8));

        assertThat(result.getRecipients()).singleElement().extracting(item -> item.getRecipientRole())
                .isEqualTo("マネージャー");
    }

    @Test
    void managementReportメニューを持たない候補者は配布対象にならない() {
        RoleMenuMapper menuMapper = mock(RoleMenuMapper.class);
        when(menuMapper.selectMenuKeysByRole("マネージャー")).thenReturn(List.of("dashboard"));
        service = new ReportRecipientPreviewServiceImpl(versionMapper, userMapper, scopeService,
                new ObjectMapper(), menuMapper);
        ReportTemplateVersion version = publishedVersion();
        SysUser recipient = user(2L, "マネージャー", "default");
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(userMapper.selectList(any())).thenReturn(List.of(recipient));

        assertThatThrownBy(() -> service.preview(3L, YearMonth.of(2026, 8)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.managementReport.recipientScopeDenied");
    }

    @Test
    void 他tenantのuserIdsは候補に解決されない() {
        ReportTemplateVersion version = publishedVersion();
        version.setRecipientConfigJson("{\"roles\":[\"マネージャー\"],\"userIds\":[99]}");
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(userMapper.selectList(argThat(query -> query != null))).thenReturn(List.of());

        assertThatThrownBy(() -> service.preview(3L, YearMonth.of(2026, 8)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.managementReport.recipientScopeDenied");
    }

    @Test
    void 管理者の生成時previewと保存scope経由の配布時previewでhashが一致する() throws Exception {
        // #361: 生成時は現在scope、配布時は保存済みscope JSONからownerを復元する。
        // 構成が変わっていなければpreview hashは一致し、配布できること。
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                loginUser(2L, "管理者"), "N/A", List.of(new SimpleGrantedAuthority("ROLE_管理者"))));
        ReportTemplateVersion version = publishedVersion();
        version.setRecipientConfigJson("{\"userIds\":[2]}");
        SysUser recipient = user(2L, "管理者", "default");
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(userMapper.selectList(any())).thenReturn(List.of(recipient));

        var generated = service.preview(3L, YearMonth.of(2026, 11));
        var forRun = service.previewForRun(savedRun("COMPANY", null, true,
                "[]", "[]", "[]", "[]", "[]"));

        assertThat(forRun.getPreviewHash()).isEqualTo(generated.getPreviewHash());
        assertThat(forRun.getRecipients()).singleElement()
                .extracting(item -> item.getScopeDecision()).isEqualTo("ALLOW");
    }

    @Test
    void マネージャーの生成時previewと保存scope経由の配布時previewでhashが一致する() throws Exception {
        ReportTemplateVersion version = publishedVersion();
        SysUser recipient = user(2L, "マネージャー", "default");
        when(versionMapper.selectOne(any())).thenReturn(version);
        when(userMapper.selectList(any())).thenReturn(List.of(recipient));
        // 生成時: owner {10} → recipient {10,11}。配布時: recipient {10,11} のみ再評価する。
        when(scopeService.allowedOrganizationIds(any(LocalDate.class)))
                .thenReturn(Set.of(10L), Set.of(10L, 11L), Set.of(10L, 11L));
        when(scopeService.allowedDirectUserIds(any(LocalDate.class))).thenReturn(Set.of());
        when(scopeService.allowedEngineerIds(any(LocalDate.class))).thenReturn(Set.of());
        when(scopeService.allowedContractIds(any(LocalDate.class))).thenReturn(Set.of());
        when(scopeService.allowedInvoiceIds(any(LocalDate.class))).thenReturn(Set.of());

        var generated = service.preview(3L, YearMonth.of(2026, 11));
        var forRun = service.previewForRun(savedRun("ORGANIZATION", 1L, false,
                "[10]", "[]", "[]", "[]", "[]"));

        assertThat(forRun.getPreviewHash()).isEqualTo(generated.getPreviewHash());
    }

    private ReportRun savedRun(String ownerType, Long ownerId, boolean companyWide,
                               String organizationIds, String directUserIds, String engineerIds,
                               String contractIds, String invoiceIds) throws Exception {
        String json = "{\"ownerType\":\"" + ownerType + "\",\"ownerId\":" + ownerId
                + ",\"companyWide\":" + companyWide
                + ",\"organizationIds\":" + organizationIds
                + ",\"directUserIds\":" + directUserIds
                + ",\"engineerIds\":" + engineerIds
                + ",\"contractIds\":" + contractIds
                + ",\"invoiceIds\":" + invoiceIds
                + ",\"policyVersion\":\"scope-policy-approved-1\",\"sessionIndependent\":true}";
        ReportRun run = new ReportRun();
        run.setId(9L);
        run.setTenantId("default");
        run.setTemplateVersionId(3L);
        run.setPeriodFrom(LocalDate.of(2026, 11, 1));
        run.setScopeOwnerType(ownerType);
        run.setScopeOwnerId(ownerId);
        run.setScopePolicyVersion("scope-policy-approved-1");
        run.setOrganizationScopeJson(json);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(json.getBytes(StandardCharsets.UTF_8));
        StringBuilder hash = new StringBuilder();
        for (byte b : digest) hash.append(String.format("%02x", b));
        run.setScopeHash(hash.toString());
        return run;
    }

    private ReportTemplateVersion publishedVersion() {
        ReportTemplateVersion version = new ReportTemplateVersion();
        version.setId(3L);
        version.setTenantId("default");
        version.setStatus("PUBLISHED");
        version.setRecipientConfigJson("{\"roles\":[\"マネージャー\"]}");
        return version;
    }

    private SysUser user(Long id, String role, String tenantId) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setStatus(1);
        user.setRole(role);
        user.setTenantId(tenantId);
        return user;
    }

    private LoginUser loginUser(Long id, String role) {
        SysUser user = user(id, role, "default");
        return new LoginUser(user, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }
}
