package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.config.MfaEnforcementFilter;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.BreakGlassIncident;
import com.ses.entity.SysUser;
import com.ses.mapper.BreakGlassIncidentMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.impl.RepairAuthorityResolverImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * DOC-FINAL delta review P3-c: 修理権限の break-glass 判定は principal（DB の表記）を
 * {@link OidcSecurityProperties#isBreakGlassUsername} で比べる。名前の近い別口座（無点の ı）を break-glass の
 * {@code admin} と同一視しないことを、他の条件を全て満たした状態で固定する（独自の比較へ書き換えた場合の回帰を検出する）。
 */
class RepairAuthorityResolverImplTest {

    private static final String TENANT = "default";
    private final BreakGlassService breakGlassService = mock(BreakGlassService.class);
    private final BreakGlassIncidentMapper incidentMapper = mock(BreakGlassIncidentMapper.class);
    private final MfaService mfaService = mock(MfaService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-16T03:00:00Z"), ZoneOffset.UTC);
    private RepairAuthorityResolverImpl resolver;
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setTenantId(TENANT);
        properties.setBreakGlassUsernames(Set.of("admin", "bg-second"));
        resolver = new RepairAuthorityResolverImpl(breakGlassService, incidentMapper, properties, clock, mfaService);
        AccountingTenantContextHolder.setTenantId(TENANT);

        request = new MockHttpServletRequest("POST", "/api/ownership-repairs");
        request.getSession(true).setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE, evidence(1L, TENANT, MfaEvidenceMethod.TOTP));
        request.getSession().setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        when(breakGlassService.validateBoundSession(any(), any())).thenReturn(BreakGlassService.BreakGlassDecision.ALLOW);
        when(incidentMapper.selectByIdAndTenant(TENANT, 10L)).thenReturn(activeIncident());
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 設定どおりのbreak_glass口座は他の条件を満たせば修理権限を得る() {
        authenticate(user(1L, "admin"));

        RepairAuthorityResolver.RepairAuthority authority = resolver.requireAuthority();

        assertThat(authority.actorId()).isEqualTo(1L);
        assertThat(authority.incidentId()).isEqualTo(10L);
        assertThat(authority.approverId()).isEqualTo(12L);
    }

    @Test
    void 無点のıを含む別口座は他の条件を満たしても修理権限を得ない() {
        authenticate(user(9L, "admın"));

        assertThatThrownBy(resolver::requireAuthority)
                .isInstanceOf(BusinessException.class);
        verifyNoInteractions(breakGlassService, incidentMapper);
    }

    /**
     * 第二要素の証拠は、本人（user id・tenant）の TOTP のものだけを数える（互換の印だけ・別人の証拠・別 tenant の証拠・回復コードの証拠は
     * 不可）。
     */
    @Test
    void 本人のTOTPの証拠が無ければ修理権限を得ない() {
        authenticate(user(1L, "admin"));
        Object[] states = {null, Boolean.TRUE, evidence(2L, TENANT, MfaEvidenceMethod.TOTP),
                evidence(1L, "other-tenant", MfaEvidenceMethod.TOTP), evidence(1L, TENANT, MfaEvidenceMethod.RECOVERY_CODE)};
        request.getSession().setAttribute(MfaEnforcementFilter.MFA_VERIFIED_ATTRIBUTE, Boolean.TRUE);
        request.getSession().setAttribute(MfaEnforcementFilter.MFA_VERIFIED_USER_ATTRIBUTE, 1L);
        for (Object state : states) {
            request.getSession().setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE, state);
            assertThatThrownBy(resolver::requireAuthority).as("%s", state).isInstanceOf(BusinessException.class);
        }
        verifyNoInteractions(breakGlassService, incidentMapper);

        // 対照: 本人の TOTP の証拠に戻せば得られる
        request.getSession().setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE, evidence(1L, TENANT, MfaEvidenceMethod.TOTP));
        assertThat(resolver.requireAuthority().actorId()).isEqualTo(1L);
    }

    /** ENT-AUTH-D2 B3: 回復コードから登録し直して24時間に満たない認証アプリの証拠では、修理権限を得ない。 */
    @Test
    void 回復コードから登録し直した認証アプリは24時間修理権限を得ない() {
        authenticate(user(1L, "admin"));
        when(mfaService.restrictedUntil(1L)).thenReturn(java.time.LocalDateTime.of(2026, 11, 17, 3, 0));
        assertThatThrownBy(resolver::requireAuthority).isInstanceOf(BusinessException.class);
        verifyNoInteractions(breakGlassService, incidentMapper);
        // 登録の状態を確かめられない時も得ない
        when(mfaService.restrictedUntil(1L)).thenThrow(new IllegalStateException("DB"));
        assertThatThrownBy(resolver::requireAuthority).isInstanceOf(IllegalStateException.class);

        // 対照: 制限が無ければ得られる
        org.mockito.Mockito.doReturn(null).when(mfaService).restrictedUntil(1L);
        assertThat(resolver.requireAuthority().actorId()).isEqualTo(1L);
    }

    private MfaSessionEvidence evidence(Long userId, String tenantId, MfaEvidenceMethod method) {
        return new MfaSessionEvidence(userId, tenantId, method, clock.instant());
    }

    private static void authenticate(SysUser user) {
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        LoginUser principal = new LoginUser(user, authorities, TENANT);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, authorities));
    }

    private static SysUser user(Long id, String username) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setRole("管理者");
        user.setStatus(1);
        user.setDeletedFlag(0);
        user.setTenantId(TENANT);
        return user;
    }

    private BreakGlassIncident activeIncident() {
        BreakGlassIncident incident = new BreakGlassIncident();
        incident.setId(10L);
        incident.setTenantId(TENANT);
        incident.setStatus("ACTIVE");
        incident.setApprovedBy1(11L);
        incident.setApprovedBy2(12L);
        incident.setEnabledFrom(LocalDateTime.now(clock).minusMinutes(5));
        incident.setEnabledUntil(LocalDateTime.now(clock).plusMinutes(30));
        incident.setAllowedActions("dashboard.view,ownership-repair.manage");
        return incident;
    }
}
