package com.ses.config;

import com.ses.controller.page.LoginPageController;
import com.ses.entity.Menu;
import com.ses.service.MenuCacheService;
import com.ses.service.impl.BatchOperationServiceImpl;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.BreakGlassService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #1208（開発用 BATCH_TOKEN_SECRET で本番起動）・#1209（緊急口座の着地・メニュー・帯）の回帰テスト。 */
class Issue1208BatchSecretAnd1209EmergencyLandingTest {

    private BatchOperationServiceImpl batchService(String[] profiles, String secret) {
        Environment environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(profiles);
        BatchOperationServiceImpl service = new BatchOperationServiceImpl(
                mock(com.ses.service.EngineerService.class),
                mock(com.ses.service.ProjectService.class),
                mock(com.ses.service.security.DataScopeService.class),
                environment);
        ReflectionTestUtils.setField(service, "tokenSecret", secret);
        return service;
    }

    @Test
    void 本番では開発用の既定値と空の秘密鍵で起動できない() {
        // 開発用の既定値は接頭辞で判定する（値そのものは書かない）
        assertThrows(IllegalStateException.class, () ->
                ReflectionTestUtils.invokeMethod(
                        batchService(new String[]{"prod"}, "dev-only-example"), "validateTokenSecretOnStartup"));
        assertThrows(IllegalStateException.class, () ->
                ReflectionTestUtils.invokeMethod(
                        batchService(new String[]{"prod"}, ""), "validateTokenSecretOnStartup"));
        // 本番用の値・開発 profile の開発用値は通る
        ReflectionTestUtils.invokeMethod(
                batchService(new String[]{"prod"}, "a-real-random-secret-value"), "validateTokenSecretOnStartup");
        ReflectionTestUtils.invokeMethod(
                batchService(new String[]{"dev"}, "dev-only-example"), "validateTokenSecretOnStartup");
    }

    @Test
    void 緊急口座の着地はユーザー管理へ案内する() {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setBreakGlassUsernames(Set.of("BG-01"));
        @SuppressWarnings("unchecked")
        ObjectProvider<BreakGlassService> provider = mock(ObjectProvider.class);
        BreakGlassService breakGlass = mock(BreakGlassService.class);
        when(provider.getIfAvailable()).thenReturn(breakGlass);
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                "BG-01", null, List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        MockHttpServletRequest request = new MockHttpServletRequest();
        when(breakGlass.allowsInBoundSession(any(), eq(auth), eq("user.view"))).thenReturn(true);

        LoginPageController controller = new LoginPageController(
                mock(MenuCacheService.class), properties, provider);
        assertEquals("redirect:/user/list", controller.index(auth, request));

        when(breakGlass.allowsInBoundSession(any(), eq(auth), eq("user.view"))).thenReturn(false);
        assertEquals("redirect:/security/settings", controller.index(auth, request));
    }

    @Test
    void 緊急口座のメニューは許された画面だけになり帯に期限とticketが出る() {
        @SuppressWarnings("unchecked")
        ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        MenuCacheService menuCache = mock(MenuCacheService.class);
        when(menuProvider.getIfAvailable()).thenReturn(menuCache);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(authorizationService.isAllowed(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(true);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorizationService);
        when(menuCache.getAllMenus()).thenReturn(List.of(
                menu("dashboard", "/api/dashboard"), menu("user", "/api/users")));

        GlobalControllerAdvice advice = new GlobalControllerAdvice(menuProvider, authorizationProvider,
                com.ses.test.MenuAccessFixtures.provider(menuProvider, authorizationProvider));
        @SuppressWarnings("unchecked")
        ObjectProvider<BreakGlassService> breakGlassProvider = mock(ObjectProvider.class);
        BreakGlassService breakGlass = mock(BreakGlassService.class);
        when(breakGlassProvider.getIfAvailable()).thenReturn(breakGlass);
        ReflectionTestUtils.setField(advice, "breakGlassServiceProvider", breakGlassProvider);

        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                "BG-01", null, List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.getSession(true).setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 5L);
        request.getSession().setAttribute(BreakGlassService.EXPIRES_AT_ATTRIBUTE,
                LocalDateTime.of(2026, 12, 24, 12, 0));
        request.getSession().setAttribute(BreakGlassService.TICKET_ATTRIBUTE, "CHG-123");
        when(breakGlass.allowsInBoundSession(any(), eq(auth), eq("user.view"))).thenReturn(true);
        when(breakGlass.allowsInBoundSession(any(), eq(auth), eq("dashboard.view"))).thenReturn(false);

        assertEquals(List.of("user"), advice.allowedMenus(auth, request));
        GlobalControllerAdvice.EmergencyAccessBanner banner = advice.emergencyAccess(request);
        assertEquals("2026-12-24 12:00", banner.expiresAt());
        assertEquals("CHG-123", banner.ticket());

        // 通常の session では帯は出ない
        assertNull(advice.emergencyAccess(new MockHttpServletRequest()));
    }

    private Menu menu(String key, String apiPrefix) {
        Menu menu = new Menu();
        menu.setMenuKey(key);
        menu.setApiPrefix(apiPrefix);
        menu.setPathPrefix("/" + key);
        return menu;
    }
}
