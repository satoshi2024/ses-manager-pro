package com.ses.config;

import com.ses.entity.Menu;
import com.ses.service.MenuCacheService;
import com.ses.service.security.AuthorizationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GlobalControllerAdvicePermissionTest {

    @Test
    void sidebarはroleMenuとgroupActionの積集合だけを表示する() {
        @SuppressWarnings("unchecked")
        ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        MenuCacheService menuCache = mock(MenuCacheService.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(menuProvider.getIfAvailable()).thenReturn(menuCache);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorizationService);
        when(menuCache.getMenuKeysByRole("営業")).thenReturn(List.of("invoice", "organization"));
        when(menuCache.getAllMenus()).thenReturn(List.of(
                menu("invoice", "/api/invoices"), menu("organization", "/api/organizations")));
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                "sales", null, List.of(new SimpleGrantedAuthority("ROLE_営業")));
        when(authorizationService.isAllowed(authentication, "invoice.view")).thenReturn(true);
        when(authorizationService.isAllowed(authentication, "organization.view")).thenReturn(false);

        GlobalControllerAdvice advice = new GlobalControllerAdvice(menuProvider, authorizationProvider,
                com.ses.test.MenuAccessFixtures.provider(menuProvider, authorizationProvider));

        assertEquals(List.of("invoice"), advice.allowedMenus(authentication, new org.springframework.mock.web.MockHttpServletRequest()));
    }

    /** #724 AI-08（D-1=A）: 経営Copilotは凍結中。付与が残っていても全ロールでメニューを出さない。 */
    @Test
    void managementCopilotメニューは管理者にも一般ロールにも出さない() {
        @SuppressWarnings("unchecked")
        ObjectProvider<MenuCacheService> menuProvider = mock(ObjectProvider.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<AuthorizationService> authorizationProvider = mock(ObjectProvider.class);
        MenuCacheService menuCache = mock(MenuCacheService.class);
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(menuProvider.getIfAvailable()).thenReturn(menuCache);
        when(authorizationProvider.getIfAvailable()).thenReturn(authorizationService);
        when(menuCache.getMenuKeysByRole("営業")).thenReturn(List.of("management-copilot", "invoice"));
        when(menuCache.getAllMenus()).thenReturn(List.of(
                menu("management-copilot", "/api/copilot"), menu("invoice", "/api/invoices"),
                menu("dashboard", "/api/dashboard")));
        UsernamePasswordAuthenticationToken sales = new UsernamePasswordAuthenticationToken(
                "sales", null, List.of(new SimpleGrantedAuthority("ROLE_営業")));
        when(authorizationService.isAllowed(sales, "copilot.view")).thenReturn(true);
        when(authorizationService.isAllowed(sales, "invoice.view")).thenReturn(true);
        UsernamePasswordAuthenticationToken admin = new UsernamePasswordAuthenticationToken(
                "admin", null, List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        when(authorizationService.isAllowed(org.mockito.ArgumentMatchers.eq(admin),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(true);

        GlobalControllerAdvice advice = new GlobalControllerAdvice(menuProvider, authorizationProvider,
                com.ses.test.MenuAccessFixtures.provider(menuProvider, authorizationProvider));

        assertEquals(List.of("invoice", "dashboard"), advice.allowedMenus(admin, new org.springframework.mock.web.MockHttpServletRequest()));
        assertEquals(List.of("invoice"), advice.allowedMenus(sales, new org.springframework.mock.web.MockHttpServletRequest()));
    }

    /** #1509: ToDo の入口は task.view。api_prefix（/api/notifications）の notifications.view だけでは出さない。 */
    @Test
    void ToDoは画面の入口と同じtask_viewで出し分ける() {
        Menu todo = menu("todo", "/api/notifications");
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        UsernamePasswordAuthenticationToken sales = new UsernamePasswordAuthenticationToken(
                "sales", null, List.of(new SimpleGrantedAuthority("ROLE_営業")));
        when(authorizationService.isAllowed(sales, "notifications.view")).thenReturn(true);
        assertEquals(List.of(), allowedMenus(sales, "営業", List.of(todo), authorizationService, (a, path) -> true));

        when(authorizationService.isAllowed(sales, "task.view")).thenReturn(true);
        assertEquals(List.of("todo"),
                allowedMenus(sales, "営業", List.of(todo), authorizationService, (a, path) -> true));
    }

    /** #1509: ロールの制限で開けない画面は、メニューとactionが許可されていても出さない。 */
    @Test
    void SecurityConfigが許さない画面のメニューは出さない() {
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(authorizationService.isAllowed(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        UsernamePasswordAuthenticationToken sales = new UsernamePasswordAuthenticationToken(
                "sales", null, List.of(new SimpleGrantedAuthority("ROLE_営業")));
        List<Menu> menus = List.of(menu("invoice", "/api/invoices"), menu("work-calendar", "/api/work-calendars"));
        assertEquals(List.of("invoice"), allowedMenus(sales, "営業", menus, authorizationService,
                (a, path) -> !"/work-calendar".equals(path)));
    }

    private List<String> allowedMenus(UsernamePasswordAuthenticationToken authentication, String role, List<Menu> menus,
                                      AuthorizationService authorizationService,
                                      java.util.function.BiPredicate<org.springframework.security.core.Authentication,
                                              String> roleRule) {
        MenuCacheService menuCache = mock(MenuCacheService.class);
        when(menuCache.getAllMenus()).thenReturn(menus);
        when(menuCache.getMenuKeysByRole(role)).thenReturn(menus.stream().map(Menu::getMenuKey).toList());
        ObjectProvider<MenuCacheService> menuProvider = com.ses.test.MenuAccessFixtures.providerOf(menuCache);
        ObjectProvider<AuthorizationService> authorizationProvider =
                com.ses.test.MenuAccessFixtures.providerOf(authorizationService);
        return new GlobalControllerAdvice(menuProvider, authorizationProvider,
                com.ses.test.MenuAccessFixtures.provider(menuProvider, authorizationProvider, roleRule))
                .allowedMenus(authentication, new org.springframework.mock.web.MockHttpServletRequest());
    }

    private Menu menu(String key, String apiPrefix) {
        Menu menu = new Menu();
        menu.setMenuKey(key);
        menu.setApiPrefix(apiPrefix);
        menu.setPathPrefix("/" + key);
        return menu;
    }
}
