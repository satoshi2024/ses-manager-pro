package com.ses.config;

import com.ses.service.MenuCacheService;
import com.ses.service.security.AuthorizationService;
import com.ses.entity.Menu;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MenuPermissionFilterTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void menuCache障害時は未知ApiもfailClosedにする() throws Exception {
        @SuppressWarnings("unchecked")
        ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.service.AuditLogService> auditProvider = mock(ObjectProvider.class);
        com.ses.service.AuditLogService auditLogService = mock(com.ses.service.AuditLogService.class);
        when(auditProvider.getIfAvailable()).thenReturn(auditLogService);
        MenuCacheService menuCache = mock(MenuCacheService.class);
        when(menuProvider.getIfAvailable()).thenReturn(menuCache);
        when(menuCache.getAllMenus()).thenThrow(new IllegalStateException("db unavailable"));
        MenuPermissionFilter filter = new MenuPermissionFilter(menuProvider, authorizationProvider, auditProvider);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("7", null, java.util.List.of()));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/unknown-sensitive");
        MockHttpServletResponse response = new MockHttpServletResponse();
        jakarta.servlet.FilterChain chain = mock(jakarta.servlet.FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(403, response.getStatus());
        verify(chain, never()).doFilter(any(), any());
        verify(auditLogService).record(any(), org.mockito.ArgumentMatchers.eq("GET"),
                org.mockito.ArgumentMatchers.eq("/api/unknown-sensitive"),
                org.mockito.ArgumentMatchers.eq(403),
                org.mockito.ArgumentMatchers.eq("PERMISSION_DENIED"),
                org.mockito.ArgumentMatchers.eq(false));
    }

    /** #1244: 接続pool枯渇で権限判定SQLが失敗した時は403にせず503で返し、通しもしない。 */
    @Test
    void action権限判定の基盤障害は403でなく503になる() throws Exception {
        @SuppressWarnings("unchecked") ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<com.ses.service.AuditLogService> auditProvider = mock(ObjectProvider.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorizationService);
        when(authorizationService.isAllowed(any(), any())).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("pool exhausted",
                        new java.sql.SQLTransientConnectionException("connection wait timeout")));
        MenuPermissionFilter filter = new MenuPermissionFilter(menuProvider, authorizationProvider, auditProvider);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "7", null, java.util.List.of(new SimpleGrantedAuthority("ROLE_営業"))));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/work-records/10/approve");
        MockHttpServletResponse response = new MockHttpServletResponse();
        jakarta.servlet.FilterChain chain = mock(jakarta.servlet.FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(503, response.getStatus());
        org.junit.jupiter.api.Assertions.assertTrue(response.getContentAsString().contains("\"code\":503"));
        verify(chain, never()).doFilter(any(), any());
    }

    /** #1244: menu判定の基盤障害（causeに接続timeout）も503で、権限なしと誤表示しない。 */
    @Test
    void menu判定の基盤障害は403でなく503になる() throws Exception {
        @SuppressWarnings("unchecked") ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<com.ses.service.AuditLogService> auditProvider = mock(ObjectProvider.class);
        MenuCacheService menuCache = mock(MenuCacheService.class);
        when(menuProvider.getIfAvailable()).thenReturn(menuCache);
        when(menuCache.getAllMenus()).thenThrow(new IllegalStateException("wrapped",
                new java.sql.SQLTransientConnectionException("connection wait timeout")));
        MenuPermissionFilter filter = new MenuPermissionFilter(menuProvider, authorizationProvider, auditProvider);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "7", null, java.util.List.of(new SimpleGrantedAuthority("ROLE_営業"))));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/invoices");
        MockHttpServletResponse response = new MockHttpServletResponse();
        jakarta.servlet.FilterChain chain = mock(jakarta.servlet.FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(503, response.getStatus());
        verify(chain, never()).doFilter(any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/future-sensitive/export",
            "/api/future-sensitive/download",
            "/api/future-sensitive/report.pdf",
            "/api/security/future/export"
    })
    void 未知ApiはexportDownload風suffixでもfailClosedにする(String uri) throws Exception {
        @SuppressWarnings("unchecked") ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<com.ses.service.AuditLogService> auditProvider = mock(ObjectProvider.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorizationService);
        when(authorizationService.isAllowed(any(), any())).thenReturn(true);
        MenuPermissionFilter filter = new MenuPermissionFilter(menuProvider, authorizationProvider, auditProvider);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "7", null, java.util.List.of(new SimpleGrantedAuthority("ROLE_営業"))));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        jakarta.servlet.FilterChain chain = mock(jakarta.servlet.FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(403, response.getStatus());
        verify(authorizationService, never()).isAllowed(any(), any());
        verify(chain, never()).doFilter(any(), any());
    }

    @ParameterizedTest
    @CsvSource({
            "POST,/api/work-records/10/approve,work-record.approve",
            "PUT,/api/organizations/12,organization.update",
            "GET,/api/invoices,invoice.view",
            "PUT,/api/profile/password,profile.update"
    })
    void restrictiveGroupで未許可の直接consumerを拒否する(String method, String uri, String action)
            throws Exception {
        @SuppressWarnings("unchecked")
        ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.service.AuditLogService> auditProvider = mock(ObjectProvider.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorizationService);
        when(authorizationService.isAllowed(any(), org.mockito.ArgumentMatchers.eq(action))).thenReturn(false);
        MenuPermissionFilter filter = new MenuPermissionFilter(menuProvider, authorizationProvider, auditProvider);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("7", null, java.util.List.of()));
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        jakarta.servlet.FilterChain chain = mock(jakarta.servlet.FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(403, response.getStatus());
        verify(authorizationService).isAllowed(any(), org.mockito.ArgumentMatchers.eq(action));
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void restrictiveGroupはApiと同じactionがないpage直達も拒否する() throws Exception {
        @SuppressWarnings("unchecked") ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<com.ses.service.AuditLogService> auditProvider = mock(ObjectProvider.class);
        com.ses.service.AuditLogService auditLogService = mock(com.ses.service.AuditLogService.class);
        when(auditProvider.getIfAvailable()).thenReturn(auditLogService);
        MenuCacheService menuCache = mock(MenuCacheService.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        Menu menu = new Menu();
        menu.setMenuKey("management-accounting");
        menu.setPathPrefix("/management-accounting");
        menu.setApiPrefix("/api/management-accounting");
        when(menuProvider.getIfAvailable()).thenReturn(menuCache);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorizationService);
        when(menuCache.getAllMenus()).thenReturn(java.util.List.of(menu));
        when(menuCache.getMenuKeysByRole("営業")).thenReturn(java.util.List.of("management-accounting"));
        when(authorizationService.isAllowed(any(), org.mockito.ArgumentMatchers.eq("management-accounting.view")))
                .thenReturn(false);
        MenuPermissionFilter filter = new MenuPermissionFilter(menuProvider, authorizationProvider, auditProvider);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "7", null, java.util.List.of(new SimpleGrantedAuthority("ROLE_営業"))));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/management-accounting/budget");
        MockHttpServletResponse response = new MockHttpServletResponse();
        jakarta.servlet.FilterChain chain = mock(jakarta.servlet.FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(403, response.getStatus());
        verify(authorizationService).isAllowed(any(), org.mockito.ArgumentMatchers.eq("management-accounting.view"));
        verify(chain, never()).doFilter(any(), any());
    }

    /**
     * R08 Round 2 CRM-R2-P1-01 の回帰。
     *
     * <p>V73が `/crm/leads` を m_menu へ登録したため matchedMenu は必ずヒットする。
     * `crm` が {@code ActionPermissionResolver.RESOURCE_NAMES} に無いと
     * page経路の再解決が null になり、<b>管理者bypassより前</b>の deny() で403になっていた。
     */
    @Test
    void CRMのpage直達は管理者でも403にならない() throws Exception {
        @SuppressWarnings("unchecked") ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<com.ses.service.AuditLogService> auditProvider = mock(ObjectProvider.class);
        MenuCacheService menuCache = mock(MenuCacheService.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(menuProvider.getIfAvailable()).thenReturn(menuCache);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorizationService);
        when(menuCache.getAllMenus()).thenReturn(java.util.List.of(crmLeadMenu()));
        when(menuCache.getMenuKeysByRole("管理者")).thenReturn(java.util.List.of("crm-lead"));
        when(authorizationService.isAllowed(any(), any())).thenReturn(true);
        MenuPermissionFilter filter = new MenuPermissionFilter(menuProvider, authorizationProvider, auditProvider);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "1", null, java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者"))));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/crm/leads");
        MockHttpServletResponse response = new MockHttpServletResponse();
        jakarta.servlet.FilterChain chain = mock(jakarta.servlet.FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        verify(authorizationService).isAllowed(any(), org.mockito.ArgumentMatchers.eq("crm.view"));
        verify(chain).doFilter(any(), any());
    }

    @Test
    void CRMのApiは営業のcrm_viewとして解決されmenu許可があれば通る() throws Exception {
        @SuppressWarnings("unchecked") ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<com.ses.service.AuditLogService> auditProvider = mock(ObjectProvider.class);
        MenuCacheService menuCache = mock(MenuCacheService.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(menuProvider.getIfAvailable()).thenReturn(menuCache);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorizationService);
        when(menuCache.getAllMenus()).thenReturn(java.util.List.of(crmLeadMenu()));
        when(menuCache.getMenuKeysByRole("営業")).thenReturn(java.util.List.of("crm-lead"));
        when(authorizationService.isAllowed(any(), org.mockito.ArgumentMatchers.eq("crm.view"))).thenReturn(true);
        MenuPermissionFilter filter = new MenuPermissionFilter(menuProvider, authorizationProvider, auditProvider);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "7", null, java.util.List.of(new SimpleGrantedAuthority("ROLE_営業"))));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/crm/leads");
        MockHttpServletResponse response = new MockHttpServletResponse();
        jakarta.servlet.FilterChain chain = mock(jakarta.servlet.FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        verify(chain).doFilter(any(), any());
    }

    /** design §6.2: HRはCRM不可視。menu未付与で403になること。 */
    @Test
    void CRMはmenu未付与のHRから到達できない() throws Exception {
        @SuppressWarnings("unchecked") ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<com.ses.service.AuditLogService> auditProvider = mock(ObjectProvider.class);
        com.ses.service.AuditLogService auditLogService = mock(com.ses.service.AuditLogService.class);
        when(auditProvider.getIfAvailable()).thenReturn(auditLogService);
        MenuCacheService menuCache = mock(MenuCacheService.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(menuProvider.getIfAvailable()).thenReturn(menuCache);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorizationService);
        when(menuCache.getAllMenus()).thenReturn(java.util.List.of(crmLeadMenu()));
        when(menuCache.getMenuKeysByRole("HR")).thenReturn(java.util.List.of("engineer"));
        // action層(V74)でもHRへ crm.* を付与していない
        when(authorizationService.isAllowed(any(), org.mockito.ArgumentMatchers.eq("crm.view"))).thenReturn(false);
        MenuPermissionFilter filter = new MenuPermissionFilter(menuProvider, authorizationProvider, auditProvider);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "8", null, java.util.List.of(new SimpleGrantedAuthority("ROLE_HR"))));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/crm/leads");
        MockHttpServletResponse response = new MockHttpServletResponse();
        jakarta.servlet.FilterChain chain = mock(jakarta.servlet.FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(403, response.getStatus());
        // #1075: 内部用語（action）を出さない
        org.junit.jupiter.api.Assertions.assertTrue(
                response.getContentAsString().contains("アクセス権限がありません"),
                response.getContentAsString());
        org.junit.jupiter.api.Assertions.assertFalse(response.getContentAsString().contains("action"));
        verify(chain, never()).doFilter(any(), any());
    }

    private static Menu crmLeadMenu() {
        Menu menu = new Menu();
        menu.setMenuKey("crm-lead");
        menu.setPathPrefix("/crm/leads");
        menu.setApiPrefix("/api/crm/leads");
        return menu;
    }

    @Test
    void portal実行層が未導入の間は管理者も直接到達できない() throws Exception {
        @SuppressWarnings("unchecked") ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<com.ses.service.AuditLogService> auditProvider = mock(ObjectProvider.class);
        com.ses.service.AuditLogService auditLogService = mock(com.ses.service.AuditLogService.class);
        when(auditProvider.getIfAvailable()).thenReturn(auditLogService);
        MenuPermissionFilter filter = new MenuPermissionFilter(menuProvider, authorizationProvider, auditProvider);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "1", null, java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者"))));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/portal/future");
        request.getSession(true).setAttribute(com.ses.service.security.BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);
        MockHttpServletResponse response = new MockHttpServletResponse();
        jakarta.servlet.FilterChain chain = mock(jakarta.servlet.FilterChain.class);

        filter.doFilter(request, response, chain);

        assertEquals(403, response.getStatus());
        verify(auditLogService).recordRequired(any(), org.mockito.ArgumentMatchers.eq("GET"),
                org.mockito.ArgumentMatchers.eq("/api/portal/future"), org.mockito.ArgumentMatchers.eq(403),
                org.mockito.ArgumentMatchers.eq("BREAK_GLASS_PERMISSION_DENIED"),
                org.mockito.ArgumentMatchers.eq(false));
        verify(chain, never()).doFilter(any(), any());
    }

    /** NF07 W-5: privacy の権限が無い管理者（緊急の口座・group 未割当など）は、管理者bypassより前の action 判定で403 JSONになる。 */
    @ParameterizedTest
    @CsvSource({
            "GET,/api/privacy/policies,privacy.policy.view",
            "GET,/api/privacy/catalog,privacy.catalog.view",
            "GET,/api/privacy/unknown-sub,privacy.view",
            "POST,/api/privacy/holds/7/release,privacy.hold.release"
    })
    void privacyの権限が無い管理者はprivacyのAPIで403_JSONになる(String method, String uri, String action)
            throws Exception {
        @SuppressWarnings("unchecked") ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<com.ses.service.AuditLogService> auditProvider = mock(ObjectProvider.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorizationService);
        when(authorizationService.isAllowed(any(), org.mockito.ArgumentMatchers.eq(action))).thenReturn(false);
        MenuPermissionFilter filter = new MenuPermissionFilter(menuProvider, authorizationProvider, auditProvider);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "1", null, java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者"))));
        MockHttpServletResponse response = new MockHttpServletResponse();
        jakarta.servlet.FilterChain chain = mock(jakarta.servlet.FilterChain.class);

        filter.doFilter(new MockHttpServletRequest(method, uri), response, chain);

        assertEquals(403, response.getStatus());
        assertEquals("application/json;charset=UTF-8", response.getContentType());
        verify(authorizationService).isAllowed(any(), org.mockito.ArgumentMatchers.eq(action));
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void privacyのAPIへの6method以外の要求はaction判定前に403になる() throws Exception {
        @SuppressWarnings("unchecked") ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked") ObjectProvider<com.ses.service.AuditLogService> auditProvider = mock(ObjectProvider.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorizationService);
        MenuPermissionFilter filter = new MenuPermissionFilter(menuProvider, authorizationProvider, auditProvider);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "1", null, java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者"))));
        MockHttpServletResponse response = new MockHttpServletResponse();
        jakarta.servlet.FilterChain chain = mock(jakarta.servlet.FilterChain.class);

        filter.doFilter(new MockHttpServletRequest("OPTIONS", "/api/privacy/holds"), response, chain);

        assertEquals(403, response.getStatus());
        verify(authorizationService, never()).isAllowed(any(), any());
        verify(chain, never()).doFilter(any(), any());
    }
}
