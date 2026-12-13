package com.ses.service.servicedesk;

import com.ses.common.util.SecurityUtils;
import com.ses.entity.SysUser;
import com.ses.mapper.RoleMenuMapper;
import com.ses.service.security.CustomerScopeResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #333: 担当割当・候補・SLA通知で共通の適格性判定（顧客scope + service-desk menu）。 */
class ServiceDeskAssigneeEligibilityTest {

    private final RoleMenuMapper roleMenuMapper = mock(RoleMenuMapper.class);
    private final CustomerScopeResolver scopeResolver = mock(CustomerScopeResolver.class);
    private ServiceDeskAssigneeEligibility eligibility;

    @BeforeEach
    void setUp() {
        eligibility = new ServiceDeskAssigneeEligibility(roleMenuMapper, scopeResolver,
                Clock.fixed(Instant.parse("2026-10-01T00:00:00Z"), ZoneOffset.UTC));
        when(roleMenuMapper.selectMenuKeysByRole(any())).thenReturn(List.of("service-desk"));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void menuが無い営業は顧客文脈でも候補文脈でも不適格() {
        SysUser sales = user(11L, "営業");
        when(roleMenuMapper.selectMenuKeysByRole("営業")).thenReturn(List.of("customer"));
        when(scopeResolver.resolve(any(LocalDate.class))).thenReturn(null);

        assertThat(eligibility.isMenuEligible(sales, "default")).isFalse();
        assertThat(eligibility.isEligible(sales, 501L, "default")).isFalse();
    }

    @Test
    void 顧客scope外の営業とマネージャーは割当できずscope内と無制限は割当できる() {
        SysUser sales = user(12L, "営業");
        SysUser manager = user(13L, "マネージャー");
        // 候補本人視点で評価されること（実行主体ではなく候補のprincipalが渡る）。
        when(scopeResolver.resolve(any(LocalDate.class))).thenAnswer(invocation ->
                SecurityUtils.currentUserId().equals(sales.getId()) ? Set.of(502L) : Set.of(501L));

        assertThat(eligibility.isEligible(sales, 501L, "default")).isFalse();
        assertThat(eligibility.isEligible(manager, 501L, "default")).isTrue();

        when(scopeResolver.resolve(any(LocalDate.class))).thenReturn(null); // scope無制限
        assertThat(eligibility.isEligible(sales, 501L, "default")).isTrue();
    }

    @Test
    void 管理者はmenuとscopeをbypassし対象外ロールと無効と他tenantは不適格() {
        SysUser admin = user(14L, "管理者");
        when(roleMenuMapper.selectMenuKeysByRole(any())).thenReturn(List.of());
        when(scopeResolver.resolve(any(LocalDate.class))).thenReturn(Set.of());

        assertThat(eligibility.isMenuEligible(admin, "default")).isTrue();
        assertThat(eligibility.isEligible(admin, 501L, "default")).isTrue();

        assertThat(eligibility.isEligible(user(15L, "HR"), 501L, "default")).isFalse();
        SysUser inactive = user(16L, "営業");
        inactive.setStatus(0);
        assertThat(eligibility.isEligible(inactive, 501L, "default")).isFalse();
        assertThat(eligibility.isEligible(user(17L, "営業"), 501L, "other-tenant")).isFalse();
        // 顧客が特定できない場合は最終判定として使えない（通知受信者の従来判定と同じ）。
        assertThat(eligibility.isEligible(admin, null, "default")).isFalse();
    }

    @Test
    void scope解決器が無い場合はfailClosedで候補文脈のmenu判定だけ通る() {
        ServiceDeskAssigneeEligibility noResolver =
                new ServiceDeskAssigneeEligibility(roleMenuMapper, (CustomerScopeResolver) null, Clock.systemUTC());
        SysUser sales = user(18L, "営業");

        assertThat(noResolver.isMenuEligible(sales, "default")).isTrue();
        assertThat(noResolver.isEligible(sales, 501L, "default")).isFalse();
    }

    @Test
    void scope解決例外でも実行主体のsecurityContextを元へ戻す() {
        SysUser sales = user(19L, "営業");
        var actor = new UsernamePasswordAuthenticationToken(
                "actor", "n/a", List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        SecurityContextHolder.getContext().setAuthentication(actor);
        when(scopeResolver.resolve(any(LocalDate.class)))
                .thenThrow(new IllegalStateException("scope unavailable"));

        assertThat(eligibility.isEligible(sales, 501L, "default")).isFalse();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isSameAs(actor);
    }

    private SysUser user(Long id, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setTenantId("default");
        user.setUsername("user-" + id);
        user.setRealName("担当" + id);
        user.setRole(role);
        user.setStatus(1);
        user.setDeletedFlag(0);
        return user;
    }
}
