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

    /** #1536 P0-2: bootstrap セッションは user だけを残し、検索・健康・カレンダー・新規作成を隠す（パスワード変更は残す）。 */
    @Test
    void bootstrapセッションはuserだけを残し範囲外の導線判定をfalseにする() {
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(authorizationService.isAllowed(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        UsernamePasswordAuthenticationToken admin = new UsernamePasswordAuthenticationToken(
                "admin", null, List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        List<Menu> menus = List.of(menu("dashboard", "/api/dashboard"),
                menu("engineer", "/api/engineers"), menu("user", "/api/users"));
        MenuCacheService menuCache = mock(MenuCacheService.class);
        when(menuCache.getAllMenus()).thenReturn(menus);
        when(menuCache.getMenuKeysByRole("管理者")).thenReturn(List.of("dashboard", "engineer", "user"));
        ObjectProvider<MenuCacheService> menuProvider = com.ses.test.MenuAccessFixtures.providerOf(menuCache);
        ObjectProvider<AuthorizationService> authorizationProvider =
                com.ses.test.MenuAccessFixtures.providerOf(authorizationService);
        GlobalControllerAdvice advice = new GlobalControllerAdvice(menuProvider, authorizationProvider,
                com.ses.test.MenuAccessFixtures.provider(menuProvider, authorizationProvider, (a, p) -> true));

        org.springframework.mock.web.MockHttpServletRequest request =
                new org.springframework.mock.web.MockHttpServletRequest();
        request.getSession(true).setAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE);

        List<String> bootstrapMenus = advice.allowedMenus(admin, request);
        assertEquals(List.of("user"), bootstrapMenus);
        assertEquals(java.util.Set.of(), advice.quickAddMenus(admin, request, bootstrapMenus));
        assertEquals(false, advice.globalSearchAvailable(admin, request));
        assertEquals(false, advice.profileHealthAvailable(admin, request));
        assertEquals(false, advice.profileCalendarAvailable(request));
        assertEquals(true, advice.passwordChangeAvailable(admin, request));
    }

    /** #1536 P0-2 / P1-1: break-glass の導線とパスワード変更は許可範囲に従い、判定部品不在時は fail-closed。 */
    @Test
    void breakGlassセッションは許可範囲と初回パスワード変更要求に従う() {
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        when(authorizationService.isAllowed(org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString())).thenReturn(true);
        com.ses.service.security.BreakGlassService breakGlass =
                mock(com.ses.service.security.BreakGlassService.class);
        UsernamePasswordAuthenticationToken bg = new UsernamePasswordAuthenticationToken(
                "BG-01", null, List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        List<Menu> menus = List.of(menu("engineer", "/api/engineers"), menu("project", "/api/projects"));
        MenuCacheService menuCache = mock(MenuCacheService.class);
        when(menuCache.getAllMenus()).thenReturn(menus);
        when(menuCache.getMenuKeysByRole("管理者")).thenReturn(List.of("engineer", "project"));
        ObjectProvider<MenuCacheService> menuProvider = com.ses.test.MenuAccessFixtures.providerOf(menuCache);
        ObjectProvider<AuthorizationService> authorizationProvider =
                com.ses.test.MenuAccessFixtures.providerOf(authorizationService);
        GlobalControllerAdvice advice = new GlobalControllerAdvice(menuProvider, authorizationProvider,
                com.ses.test.MenuAccessFixtures.provider(menuProvider, authorizationProvider, (a, p) -> true));

        org.springframework.mock.web.MockHttpServletRequest request =
                new org.springframework.mock.web.MockHttpServletRequest();
        request.getSession(true).setAttribute(
                com.ses.service.security.BreakGlassService.INCIDENT_ID_ATTRIBUTE, 10L);

        // BreakGlassService 不在時は fail-closed
        assertEquals(false, advice.globalSearchAvailable(bg, request));
        assertEquals(false, advice.profileHealthAvailable(bg, request));
        assertEquals(false, advice.profileCalendarAvailable(request));
        assertEquals(false, advice.passwordChangeAvailable(bg, request));
        assertEquals(java.util.Set.of(), advice.quickAddMenus(bg, request, List.of("engineer")));

        org.springframework.test.util.ReflectionTestUtils.setField(
                advice, "breakGlassServiceProvider", com.ses.test.MenuAccessFixtures.providerOf(breakGlass));
        when(breakGlass.allowsInBoundSession(request, bg, "engineer.view")).thenReturn(true);
        when(breakGlass.allowsInBoundSession(request, bg, "engineer.create")).thenReturn(true);
        when(breakGlass.allowsInBoundSession(request, bg, "project.view")).thenReturn(true);
        when(breakGlass.allowsInBoundSession(request, bg, "project.create")).thenReturn(false);
        when(breakGlass.allowsInBoundSession(request, bg, "search.view")).thenReturn(true);
        when(breakGlass.allowsInBoundSession(request, bg, "profile.view")).thenReturn(false);
        when(breakGlass.allowsInBoundSession(request, bg, "profile.update")).thenReturn(false);

        List<String> bgMenus = advice.allowedMenus(bg, request);
        assertEquals(List.of("engineer", "project"), bgMenus);
        assertEquals(java.util.Set.of("engineer"), advice.quickAddMenus(bg, request, bgMenus));
        assertEquals(true, advice.globalSearchAvailable(bg, request));
        assertEquals(false, advice.profileHealthAvailable(bg, request));
        assertEquals(false, advice.profileCalendarAvailable(request));
        assertEquals(false, advice.passwordChangeAvailable(bg, request));

        // 初回パスワード変更が必要な間は profile.update 無しでも変更導線を残す
        request.getSession(false).setAttribute(
                PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE, Boolean.TRUE);
        assertEquals(true, advice.passwordChangeAvailable(bg, request));

        // 判定例外時は fail-closed
        when(breakGlass.allowsInBoundSession(request, bg, "search.view")).thenThrow(new RuntimeException("db error"));
        assertEquals(false, advice.globalSearchAvailable(bg, request));
    }

    /** #1536 P1-1: 新規作成は .create 権限とメニューの積集合になり、例外時は最初の 1 件で打ち切り空集合を返す。 */
    @Test
    void quickAddMenusはcreate権限と例外時にfailClosedで絞り込む() {
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        UsernamePasswordAuthenticationToken sales = new UsernamePasswordAuthenticationToken(
                "sales", null, List.of(new SimpleGrantedAuthority("ROLE_営業")));
        when(authorizationService.isAllowed(sales, "engineer.create")).thenReturn(true);
        when(authorizationService.isAllowed(sales, "project.create")).thenReturn(false);
        ObjectProvider<AuthorizationService> authorizationProvider =
                com.ses.test.MenuAccessFixtures.providerOf(authorizationService);
        GlobalControllerAdvice advice = new GlobalControllerAdvice(null, authorizationProvider, null);
        org.springframework.mock.web.MockHttpServletRequest request =
                new org.springframework.mock.web.MockHttpServletRequest();

        assertEquals(java.util.Set.of("engineer"),
                advice.quickAddMenus(sales, request, List.of("engineer", "project")));

        // 途中の例外では残りの判定を重ねず即座に空集合を返す（DB 障害時の接続待ち多重化を防止）
        when(authorizationService.isAllowed(sales, "engineer.create")).thenReturn(true);
        when(authorizationService.isAllowed(sales, "project.create")).thenThrow(new RuntimeException("db down"));
        assertEquals(java.util.Set.of(),
                advice.quickAddMenus(sales, request, List.of("engineer", "project", "customer")));
        org.mockito.Mockito.verify(authorizationService, org.mockito.Mockito.never())
                .isAllowed(sales, "customer.create");

        // AuthorizationService が取れない場合は出さない
        GlobalControllerAdvice noAuthAdvice = new GlobalControllerAdvice(null, null, null);
        assertEquals(java.util.Set.of(),
                noAuthAdvice.quickAddMenus(sales, request, List.of("engineer", "project")));
    }

    /** #1656: 会計閲覧専用（view のみ）では書き込みボタンを出さず、create/update/delete のどれかで出す。 */
    @Test
    void glCanWriteは閲覧専用でfalseになり会計画面以外では判定しない() {
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        UsernamePasswordAuthenticationToken viewer = new UsernamePasswordAuthenticationToken(
                "viewer", null, List.of(new SimpleGrantedAuthority("ROLE_マネージャー")));
        when(authorizationService.isAllowed(viewer, "general-ledger.view")).thenReturn(true);
        ObjectProvider<AuthorizationService> authorizationProvider =
                com.ses.test.MenuAccessFixtures.providerOf(authorizationService);
        GlobalControllerAdvice advice = new GlobalControllerAdvice(null, authorizationProvider, null);
        org.springframework.mock.web.MockHttpServletRequest glRequest =
                new org.springframework.mock.web.MockHttpServletRequest("GET", "/general-ledger/settings");

        assertEquals(false, advice.glCanWrite(viewer, glRequest));

        // context path・%エンコード付きでも会計画面として判定する（生のURIで判定すると素通りする）
        org.springframework.mock.web.MockHttpServletRequest prefixedRequest =
                new org.springframework.mock.web.MockHttpServletRequest(
                        "GET", "/ses/general%2Dledger/settings");
        prefixedRequest.setContextPath("/ses");
        assertEquals(false, advice.glCanWrite(viewer, prefixedRequest));

        when(authorizationService.isAllowed(viewer, "general-ledger.update")).thenReturn(true);
        assertEquals(true, advice.glCanWrite(viewer, glRequest));

        // 会計の画面以外では権限判定をせず true（書き込みボタン自体が無い）
        org.springframework.mock.web.MockHttpServletRequest other =
                new org.springframework.mock.web.MockHttpServletRequest("GET", "/dashboard");
        assertEquals(true, advice.glCanWrite(viewer, other));

        // AuthorizationService が取れない会計画面では出さない（fail-closed）
        GlobalControllerAdvice noAuthAdvice = new GlobalControllerAdvice(null, null, null);
        assertEquals(false, noAuthAdvice.glCanWrite(viewer, glRequest));
    }

    /** #1782: 契約画面では、権限のある書き込み操作だけを返す。 */
    @Test
    void contractWriteActionsは許可された操作だけを返す() {
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        UsernamePasswordAuthenticationToken viewer = new UsernamePasswordAuthenticationToken(
                "viewer", null, List.of(new SimpleGrantedAuthority("ROLE_HR")));
        GlobalControllerAdvice advice = new GlobalControllerAdvice(null,
                com.ses.test.MenuAccessFixtures.providerOf(authorizationService), null);
        org.springframework.mock.web.MockHttpServletRequest list =
                new org.springframework.mock.web.MockHttpServletRequest("GET", "/contract/list");

        assertEquals(List.of(), advice.contractWriteActions(viewer, list));
        when(authorizationService.isAllowed(viewer, "contract.create")).thenReturn(true);
        when(authorizationService.isAllowed(viewer, "contract.update")).thenReturn(true);
        assertEquals(List.of("create", "update"), advice.contractWriteActions(viewer, list));
        assertEquals(List.of(), advice.contractWriteActions(viewer,
                new org.springframework.mock.web.MockHttpServletRequest("GET", "/contract-document")));
        assertEquals(List.of(), new GlobalControllerAdvice(null, null, null).contractWriteActions(viewer, list));
    }

    /** #1770・#1776: 画面ごとに使えない書き込みの action を返し、判定できない時は全て使えない扱いにする。 */
    @Test
    void deniedActionsは画面で使えない操作だけを返す() {
        AuthorizationService authorizationService = mock(AuthorizationService.class);
        UsernamePasswordAuthenticationToken viewer = new UsernamePasswordAuthenticationToken(
                "viewer", null, List.of(new SimpleGrantedAuthority("ROLE_営業")));
        GlobalControllerAdvice advice = new GlobalControllerAdvice(null,
                com.ses.test.MenuAccessFixtures.providerOf(authorizationService), null);
        when(authorizationService.isAllowed(viewer, "proposal.create")).thenReturn(true);
        assertEquals(List.of("engineer.delete"), advice.deniedActions(viewer,
                new org.springframework.mock.web.MockHttpServletRequest("GET", "/engineer/list")));
        assertEquals(List.of(), advice.deniedActions(viewer,
                new org.springframework.mock.web.MockHttpServletRequest("GET", "/engineer-change-requests")));
        assertEquals(List.of(), advice.deniedActions(viewer,
                new org.springframework.mock.web.MockHttpServletRequest("GET", "/dashboard")));
        assertEquals(List.of("email.create", "email.update", "email.delete"),
                new GlobalControllerAdvice(null, null, null).deniedActions(viewer,
                        new org.springframework.mock.web.MockHttpServletRequest("GET", "/email/template/list")));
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
