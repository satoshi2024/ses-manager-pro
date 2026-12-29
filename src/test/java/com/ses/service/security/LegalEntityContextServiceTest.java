package com.ses.service.security;

import com.ses.test.DisableDefaultTenantTestContext;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.SysUser;
import com.ses.mapper.AttendanceScopeMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTimezoneResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 認証requestのtenantを正本とし、未束縛tenantやdefault/1L推測を拒否する。 */
@DisableDefaultTenantTestContext
class LegalEntityContextServiceTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-08-31T15:00:00Z"), ZoneId.of("UTC"));

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 認証tenantを明示的にresolveし法人を一意に解決する() {
        AttendanceScopeMapper mapper = mock(AttendanceScopeMapper.class);
        AccountingTimezoneResolver timezoneResolver = mock(AccountingTimezoneResolver.class);
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setTenantId("tenant-a");
        when(timezoneResolver.resolve("tenant-a")).thenReturn(ZoneId.of("America/New_York"));
        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of(42L));
        authenticate("tenant-a", "管理者", 1L);

        LegalEntityContextService service = new LegalEntityContextService(clock, mapper, timezoneResolver, properties);

        assertEquals(42L, service.requireCurrentLegalEntityId());
        verify(timezoneResolver).resolve("tenant-a");
    }

    @Test
    void tenant未束縛のprincipalはAccountingTenantContextHolderやdefaultへfallbackしない() {
        authenticate(null, "管理者", 1L);
        AccountingTenantContextHolder.setTenantId("holder-tenant");
        LegalEntityContextService service = new LegalEntityContextService(clock,
                mock(AttendanceScopeMapper.class), mock(AccountingTimezoneResolver.class), new OidcSecurityProperties());

        BusinessException ex = assertThrows(BusinessException.class, service::requireTenantId);
        assertEquals(403, ex.getCode());
        assertEquals("TENANT_CONTEXT_REQUIRED", ex.getMessage());
    }

    @Test
    void SecurityTenant空でHolderに値があってもfailClosed() {
        authenticate(null, "管理者", 1L);
        AccountingTenantContextHolder.setTenantId("default");
        LegalEntityContextService service = new LegalEntityContextService(clock,
                mock(AttendanceScopeMapper.class), mock(AccountingTimezoneResolver.class), new OidcSecurityProperties());

        assertThrows(BusinessException.class, service::requireTenantId);
    }

    @Test
    void 認証tenantとdeploymentBindingが違えば拒否する() {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setTenantId("tenant-a");
        authenticate("tenant-b", "管理者", 1L);
        LegalEntityContextService service = new LegalEntityContextService(clock,
                mock(AttendanceScopeMapper.class), mock(AccountingTimezoneResolver.class), properties);

        assertThrows(BusinessException.class, service::requireTenantId);
    }

    @Test
    void mapperNullはfailClosedで1Lを返さない() {
        authenticate("tenant-a", "管理者", 1L);
        LegalEntityContextService service = new LegalEntityContextService(clock, null,
                mock(AccountingTimezoneResolver.class), new OidcSecurityProperties());

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.requireCurrentLegalEntityId(clock.instant(), ZoneId.of("Asia/Tokyo")));
        assertEquals(503, ex.getCode());
        assertEquals("LEGAL_ENTITY_CONTEXT_REQUIRED", ex.getMessage());
    }

    @Test
    void roleNullはfailClosedで1Lを返さない() {
        authenticate("tenant-a", null, 1L);
        AttendanceScopeMapper mapper = mock(AttendanceScopeMapper.class);
        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of(1L));
        LegalEntityContextService service = new LegalEntityContextService(clock, mapper,
                mock(AccountingTimezoneResolver.class), new OidcSecurityProperties());

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.requireCurrentLegalEntityId(clock.instant(), ZoneId.of("Asia/Tokyo")));
        assertEquals(403, ex.getCode());
        assertEquals("LEGAL_ENTITY_CONTEXT_REQUIRED", ex.getMessage());
    }

    @Test
    void 空法人リストはfailClosedで1Lを返さない() {
        authenticate("tenant-a", "管理者", 1L);
        AttendanceScopeMapper mapper = mock(AttendanceScopeMapper.class);
        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of());
        LegalEntityContextService service = new LegalEntityContextService(clock, mapper,
                mock(AccountingTimezoneResolver.class), new OidcSecurityProperties());

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.requireCurrentLegalEntityId(clock.instant(), ZoneId.of("Asia/Tokyo")));
        assertEquals(403, ex.getCode());
        assertEquals("error.legalEntity.notAssigned", ex.getMessage()); // #1062: 直し方を示す文言キー
    }

    @Test
    void defaultTenantかつ空組織はfailClosedで1Lを返さない() {
        authenticate("default", "管理者", 1L);
        AttendanceScopeMapper mapper = mock(AttendanceScopeMapper.class);
        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of());
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setTenantId("default");
        LegalEntityContextService service = new LegalEntityContextService(clock, mapper,
                mock(AccountingTimezoneResolver.class), properties);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.requireCurrentLegalEntityId(clock.instant(), ZoneId.of("Asia/Tokyo")));
        assertEquals(403, ex.getCode());
        assertEquals("error.legalEntity.notAssigned", ex.getMessage()); // #1062
    }

    @Test
    void 非securityBoundPrincipalはHolder補完せず拒否する() {
        User plain = new User("svc", "x", List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(plain, null, plain.getAuthorities()));
        AccountingTenantContextHolder.setTenantId("holder-only");
        LegalEntityContextService service = new LegalEntityContextService(clock,
                mock(AttendanceScopeMapper.class), mock(AccountingTimezoneResolver.class), new OidcSecurityProperties());

        assertThrows(BusinessException.class, service::requireTenantId);
    }

    @Test
    void requireTenantContextは明示もsecurityも無いとdefaultへ落とさない() {
        AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
        BusinessException ex = assertThrows(BusinessException.class,
                AccountingTenantContextHolder::requireTenantContext);
        assertEquals(403, ex.getCode());
        assertEquals("TENANT_CONTEXT_REQUIRED", ex.getMessage());
    }

    @Test
    void PortalLoginUserはtenantを解決し唯一法人のみ受け入れる() {
        AttendanceScopeMapper mapper = mock(AttendanceScopeMapper.class);
        AccountingTimezoneResolver timezoneResolver = mock(AccountingTimezoneResolver.class);
        when(timezoneResolver.resolve("default")).thenReturn(ZoneId.of("Asia/Tokyo"));
        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of(55L));
        com.ses.portal.PortalLoginUser portal = com.ses.portal.PortalLoginUser.builder()
                .portalUserId(1L).tenantId("default").email("bp@ex.com")
                .userStatus("ACTIVE").orgStatus("ACTIVE").orgType("BP").build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(portal, null, portal.getAuthorities()));

        LegalEntityContextService service = new LegalEntityContextService(
                clock, mapper, timezoneResolver, new OidcSecurityProperties());

        assertEquals(55L, service.requireCurrentLegalEntityId());
    }

    @Test
    void PortalLoginUserで多法人はfailClosed() {
        AttendanceScopeMapper mapper = mock(AttendanceScopeMapper.class);
        AccountingTimezoneResolver timezoneResolver = mock(AccountingTimezoneResolver.class);
        when(timezoneResolver.resolve("default")).thenReturn(ZoneId.of("Asia/Tokyo"));
        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of(1L, 2L));
        com.ses.portal.PortalLoginUser portal = com.ses.portal.PortalLoginUser.builder()
                .portalUserId(1L).tenantId("default").email("bp@ex.com")
                .userStatus("ACTIVE").orgStatus("ACTIVE").orgType("BP").build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(portal, null, portal.getAuthorities()));

        LegalEntityContextService service = new LegalEntityContextService(
                clock, mapper, timezoneResolver, new OidcSecurityProperties());

        BusinessException ex = assertThrows(BusinessException.class, service::requireCurrentLegalEntityId);
        assertEquals(403, ex.getCode());
        assertEquals("LEGAL_ENTITY_CONTEXT_REQUIRED", ex.getMessage());
    }

    @Test
    void PortalLoginUserで空法人はfailClosedし1Lを返さない() {
        AttendanceScopeMapper mapper = mock(AttendanceScopeMapper.class);
        AccountingTimezoneResolver timezoneResolver = mock(AccountingTimezoneResolver.class);
        when(timezoneResolver.resolve("default")).thenReturn(ZoneId.of("Asia/Tokyo"));
        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of());
        com.ses.portal.PortalLoginUser portal = com.ses.portal.PortalLoginUser.builder()
                .portalUserId(1L).tenantId("default").email("bp@ex.com")
                .userStatus("ACTIVE").orgStatus("ACTIVE").orgType("BP").build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(portal, null, portal.getAuthorities()));

        LegalEntityContextService service = new LegalEntityContextService(
                clock, mapper, timezoneResolver, new OidcSecurityProperties());

        BusinessException ex = assertThrows(BusinessException.class, service::requireCurrentLegalEntityId);
        assertEquals(403, ex.getCode());
    }

    // #1007: 夜間定時処理はログイン中の利用者が居らず明示tenantだけで動く。
    // assertCurrentはその文脈では法人値の欠落だけを止め、TENANT_CONTEXT_REQUIREDで全件落とさない。
    @Test
    void 定時処理文脈ではassertCurrentが法人付き行を通す() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.setTenantId("tenant-a");
        LegalEntityContextService service = new LegalEntityContextService(clock,
                mock(AttendanceScopeMapper.class), mock(AccountingTimezoneResolver.class),
                new OidcSecurityProperties());

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> service.assertCurrent(42L));
    }

    @Test
    void 定時処理文脈でも法人値が無ければfailClosed() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.setTenantId("tenant-a");
        LegalEntityContextService service = new LegalEntityContextService(clock,
                mock(AttendanceScopeMapper.class), mock(AccountingTimezoneResolver.class),
                new OidcSecurityProperties());

        BusinessException ex = assertThrows(BusinessException.class, () -> service.assertCurrent(null));
        assertEquals("LEGAL_ENTITY_MISMATCH", ex.getMessage());
    }

    @Test
    void 認証も明示tenantも無ければassertCurrentは従来どおり拒否する() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
        LegalEntityContextService service = new LegalEntityContextService(clock,
                mock(AttendanceScopeMapper.class), mock(AccountingTimezoneResolver.class),
                new OidcSecurityProperties());

        BusinessException ex = assertThrows(BusinessException.class, () -> service.assertCurrent(42L));
        assertEquals("TENANT_CONTEXT_REQUIRED", ex.getMessage());
    }

    @Test
    void 非securityBoundPrincipalが居れば明示tenantがあってもassertCurrentは補完しない() {
        User plain = new User("svc", "x", List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(plain, null, plain.getAuthorities()));
        AccountingTenantContextHolder.setTenantId("tenant-a");
        LegalEntityContextService service = new LegalEntityContextService(clock,
                mock(AttendanceScopeMapper.class), mock(AccountingTimezoneResolver.class),
                new OidcSecurityProperties());

        BusinessException ex = assertThrows(BusinessException.class, () -> service.assertCurrent(42L));
        assertEquals("TENANT_CONTEXT_REQUIRED", ex.getMessage());
    }

    @Test
    void 定時処理文脈でもdeploymentBindingと違うtenantは拒否する() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.setTenantId("tenant-b");
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setTenantId("tenant-a");
        LegalEntityContextService service = new LegalEntityContextService(clock,
                mock(AttendanceScopeMapper.class), mock(AccountingTimezoneResolver.class), properties);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.assertCurrent(42L));
        assertEquals("TENANT_CONTEXT_MISMATCH", ex.getMessage());
    }

    @Test
    void 認証利用者の法人と違う行は従来どおりassertCurrentで拒否する() {
        AttendanceScopeMapper mapper = mock(AttendanceScopeMapper.class);
        AccountingTimezoneResolver timezoneResolver = mock(AccountingTimezoneResolver.class);
        when(timezoneResolver.resolve("tenant-a")).thenReturn(ZoneId.of("Asia/Tokyo"));
        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of(42L));
        authenticate("tenant-a", "管理者", 1L);
        AccountingTenantContextHolder.setTenantId("tenant-a");
        LegalEntityContextService service = new LegalEntityContextService(clock, mapper,
                timezoneResolver, new OidcSecurityProperties());

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> service.assertCurrent(42L));
        BusinessException ex = assertThrows(BusinessException.class, () -> service.assertCurrent(43L));
        assertEquals("LEGAL_ENTITY_MISMATCH", ex.getMessage());
    }

    @Test
    void 読取法人は定時文脈でnull認証利用者は一意法人曖昧なら拒否する() {
        // #1537: 一覧・集計の法人絞り。定時レポートはtenant全体（null）、
        // ログイン利用者は詳細と同じ一意法人、2法人で曖昧な管理者は403。
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.setTenantId("tenant-a");
        LegalEntityContextService batch = new LegalEntityContextService(clock,
                mock(AttendanceScopeMapper.class), mock(AccountingTimezoneResolver.class),
                new OidcSecurityProperties());
        org.junit.jupiter.api.Assertions.assertNull(batch.resolveLegalEntityIdForRead());

        AttendanceScopeMapper mapper = mock(AttendanceScopeMapper.class);
        AccountingTimezoneResolver timezoneResolver = mock(AccountingTimezoneResolver.class);
        when(timezoneResolver.resolve("tenant-a")).thenReturn(ZoneId.of("Asia/Tokyo"));
        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of(42L));
        authenticate("tenant-a", "管理者", 1L);
        LegalEntityContextService service = new LegalEntityContextService(clock, mapper,
                timezoneResolver, new OidcSecurityProperties());
        assertEquals(42L, service.resolveLegalEntityIdForRead());

        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of(42L, 43L));
        BusinessException ex = assertThrows(BusinessException.class,
                service::resolveLegalEntityIdForRead);
        assertEquals("LEGAL_ENTITY_CONTEXT_REQUIRED", ex.getMessage());
    }

    @Test
    void 単一法人判定は1種類のときだけtrueを返す() {
        AttendanceScopeMapper mapper = mock(AttendanceScopeMapper.class);
        LegalEntityContextService service = new LegalEntityContextService(clock, mapper,
                mock(AccountingTimezoneResolver.class), new OidcSecurityProperties());

        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of(42L, 42L));
        org.junit.jupiter.api.Assertions.assertTrue(service.isSingleLegalEntityTenant());

        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of());
        org.junit.jupiter.api.Assertions.assertFalse(service.isSingleLegalEntityTenant());

        when(mapper.selectAllLegalEntityIds()).thenReturn(List.of(42L, 43L));
        org.junit.jupiter.api.Assertions.assertFalse(service.isSingleLegalEntityTenant());
    }

    /** #1589: 組織に法人があっても本人の所属が無い時は、原因の違う文言キーで伝える。 */
    @Test
    void 所属の無い利用者は法人未割当と区別して拒否する() {
        authenticate("tenant-a", "営業", 7L);
        AttendanceScopeMapper mapper = mock(AttendanceScopeMapper.class);
        when(mapper.selectLegalEntityIdsByUser(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.any())).thenReturn(List.of());
        AccountingTimezoneResolver timezoneResolver = mock(AccountingTimezoneResolver.class);
        when(timezoneResolver.resolve("tenant-a")).thenReturn(ZoneId.of("Asia/Tokyo"));
        LegalEntityContextService service = new LegalEntityContextService(clock, mapper,
                timezoneResolver, new OidcSecurityProperties());

        when(mapper.isUserWithoutOrganization(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.any())).thenReturn(true);
        BusinessException ex = assertThrows(BusinessException.class, service::requireCurrentLegalEntityId);
        assertEquals(403, ex.getCode());
        assertEquals("error.legalEntity.userNotAffiliated", ex.getMessageKey());
        assertEquals("error.legalEntity.userNotAffiliated", service.missingSetupNoticeKey());

        // 所属はあるが、その組織に法人が無い時は従来どおり。
        when(mapper.isUserWithoutOrganization(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.any())).thenReturn(false);
        assertEquals("error.legalEntity.notAssigned", service.missingSetupNoticeKey());

        when(mapper.selectLegalEntityIdsByUser(org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.any())).thenReturn(List.of(1L));
        org.junit.jupiter.api.Assertions.assertNull(service.missingSetupNoticeKey());
    }

    private void authenticate(String tenantId, String role, Long userId) {
        SysUser user = new SysUser();
        user.setId(userId);
        user.setUsername("admin");
        user.setRole(role);
        LoginUser principal = tenantId == null
                ? new LoginUser(user, List.of())
                : new LoginUser(user, List.of(), tenantId);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }
}
