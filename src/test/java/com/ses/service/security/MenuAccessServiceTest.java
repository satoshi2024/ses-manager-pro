package com.ses.service.security;

import com.ses.entity.Menu;
import com.ses.service.MenuCacheService;
import com.ses.test.MenuAccessFixtures;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.function.BiPredicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1509: 「この画面を開けるか」の共通部品。 */
class MenuAccessServiceTest {

    private static final BiPredicate<Authentication, String> ANY_ROLE = (authentication, path) -> true;

    private final MenuCacheService menuCache = mock(MenuCacheService.class);
    private final AuthorizationService authorization = mock(AuthorizationService.class);
    private final Authentication sales = user("営業");

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void メニューとactionとロールの制限を全て満たす時だけ開ける() {
        menus(menu("quotation", "/quotation", "/api/quotations"));
        when(menuCache.getMenuKeysByRole("営業")).thenReturn(List.of("quotation"));
        when(authorization.isAllowed(sales, "quotation.view")).thenReturn(true);
        assertThat(service(ANY_ROLE).canOpenPath(sales, "/quotation?quotationId=3#top")).isTrue();
        assertThat(service((a, path) -> false).canOpenPath(sales, "/quotation")).isFalse();

        when(authorization.isAllowed(sales, "quotation.view")).thenReturn(false);
        assertThat(service(ANY_ROLE).canOpenPath(sales, "/quotation")).isFalse();

        when(authorization.isAllowed(sales, "quotation.view")).thenReturn(true);
        when(menuCache.getMenuKeysByRole("営業")).thenReturn(List.of());
        assertThat(service(ANY_ROLE).canOpenPath(sales, "/quotation")).isFalse();
    }

    @Test
    void pathのメニューは最長一致で決める() {
        menus(menu("contract", "/contract", "/api/contracts"),
                menu("contract-document", "/contract-document", "/api/contract-documents"));
        assertThat(MenuAccessService.matchMenu(menuCache.getAllMenus(), "/contract-document/3"))
                .map(Menu::getMenuKey).contains("contract-document");
        assertThat(MenuAccessService.matchMenu(menuCache.getAllMenus(), "/contract/detail/3"))
                .map(Menu::getMenuKey).contains("contract");
        assertThat(MenuAccessService.matchMenu(menuCache.getAllMenus(), "/profile/calendar")).isEmpty();
    }

    @Test
    void メニューの無い共通の画面は一律に閉じずロールの制限だけで決める() {
        menus(menu("invoice", "/invoice", "/api/invoices"));
        assertThat(service(ANY_ROLE).canOpenPath(sales, "/")).isTrue();
        assertThat(service(ANY_ROLE).canOpenPath(sales, "/profile/calendar")).isTrue();
        assertThat(service((a, path) -> false).canOpenPath(sales, "/profile/calendar")).isFalse();
    }

    @Test
    void 管理者はメニューの検査を免除されるがロールの制限は受ける() {
        menus(menu("my-timesheet", "/my", "/api/my"), menu("invoice", "/invoice", "/api/invoices"));
        Authentication admin = user("管理者");
        when(authorization.isAllowed(any(), anyString())).thenReturn(true);
        assertThat(service(ANY_ROLE).canOpenPath(admin, "/invoice")).isTrue();
        assertThat(service((a, path) -> !path.startsWith("/my")).canOpenPath(admin, "/my/timesheet")).isFalse();
    }

    @Test
    void 判定できない時と外部のURLは開けないとする() {
        when(menuCache.getAllMenus()).thenThrow(new IllegalStateException("db"));
        assertThat(service(ANY_ROLE).canOpenPath(sales, "/invoice")).isFalse();
        assertThat(service(ANY_ROLE).canOpenPath(null, "/invoice")).isFalse();
        assertThat(service(ANY_ROLE).canOpenPath(sales, null)).isFalse();
        assertThat(service(ANY_ROLE).canOpenPath(sales, "//evil.example/invoice")).isFalse();
        assertThat(service(ANY_ROLE).canOpenPath(sales, "https://evil.example/invoice")).isFalse();
        assertThat(new MenuAccessService(MenuAccessFixtures.providerOf(null), MenuAccessFixtures.providerOf(null),
                MenuAccessFixtures.providerOf(null)).canOpenPath(sales, "/invoice")).isFalse();
    }

    @Test
    void 同じリクエストの中では同じ判定を繰り返さない() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        menus(menu("invoice", "/invoice", "/api/invoices"));
        when(menuCache.getMenuKeysByRole("営業")).thenReturn(List.of("invoice"));
        when(authorization.isAllowed(sales, "invoice.view")).thenReturn(true);
        MenuAccessService service = service(ANY_ROLE);
        assertThat(service.canOpenPath(sales, "/invoice")).isTrue();
        assertThat(service.canOpenPath(sales, "/invoice?id=2")).isTrue();
        verify(authorization, times(1)).isAllowed(sales, "invoice.view");
    }

    @Test
    void 別の詳細URLでも同じactionの権限判定は1回だけ行う() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        menus(menu("approval", "/approval", "/api/approvals"));
        when(menuCache.getMenuKeysByRole("営業")).thenReturn(List.of("approval"));
        when(authorization.isAllowed(sales, "approval.view")).thenReturn(true);
        MenuAccessService service = service(ANY_ROLE);
        assertThat(service.canOpenPath(sales, "/approval/requests/1")).isTrue();
        assertThat(service.canOpenPath(sales, "/approval/requests/2")).isTrue();
        assertThat(service.canOpenPath(sales, "/approval/requests/3")).isTrue();
        verify(authorization, times(1)).isAllowed(sales, "approval.view");
    }

    @Test
    void 設定画面の開けないメニューはロールの制限で決まりcompliance_gateは例外にする() {
        menus(menu("invoice", "/invoice", "/api/invoices"),
                menu("work-calendar", "/work-calendar", "/api/work-calendars"),
                menu("compliance-gate", "/compliance-gate", "/api/compliance-gate"));
        assertThat(service((a, path) -> "/invoice".equals(path)).unopenableMenuKeys("営業"))
                .containsExactly("work-calendar");
    }

    private MenuAccessService service(BiPredicate<Authentication, String> roleRule) {
        return MenuAccessFixtures.service(MenuAccessFixtures.providerOf(menuCache),
                MenuAccessFixtures.providerOf(authorization), roleRule);
    }

    private void menus(Menu... menus) {
        when(menuCache.getAllMenus()).thenReturn(List.of(menus));
    }

    private static Authentication user(String role) {
        return UsernamePasswordAuthenticationToken.authenticated("7", null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    private static Menu menu(String key, String pathPrefix, String apiPrefix) {
        Menu menu = new Menu();
        menu.setMenuKey(key);
        menu.setPathPrefix(pathPrefix);
        menu.setApiPrefix(apiPrefix);
        return menu;
    }
}
