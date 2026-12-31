package com.ses.controller.page;

import com.ses.config.OidcSecurityProperties;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.entity.Menu;
import com.ses.service.MenuCacheService;
import com.ses.service.security.AuthorizationService;
import com.ses.test.MenuAccessFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1683: 閲覧専用グループだけの利用者のログイン後の着地先。
 * ロールのメニュー付与だけで決めると、action の無い dashboard へ誘導して 403 になる。
 */
class Issue1683ViewerOnlyLandingTest {

    private final MenuCacheService menuCache = mock(MenuCacheService.class);
    private final AuthorizationService authorization = mock(AuthorizationService.class);

    @Test
    void 会計閲覧だけのマネージャーはdashboardではなく会計画面へ着地する() {
        menus(menu("dashboard", "/dashboard", "/api/dashboard"),
                menu("general-ledger", "/general-ledger", "/api/general-ledger"));
        when(menuCache.getMenuKeysByRole("マネージャー")).thenReturn(List.of("dashboard", "general-ledger"));
        Authentication manager = user("マネージャー");
        when(authorization.isAllowed(manager, "dashboard.view")).thenReturn(false);
        when(authorization.isAllowed(manager, "general-ledger.view")).thenReturn(true);
        // 書込みは閲覧専用のまま（着地先の修正で開かない）。
        when(authorization.isAllowed(manager, "general-ledger.create")).thenReturn(false);

        assertThat(controller(true).index(manager, new MockHttpServletRequest()))
                .isEqualTo("redirect:/general-ledger/entries");
        assertThat(authorization.isAllowed(manager, "general-ledger.create")).isFalse();
    }

    @Test
    void dashboardを開けるマネージャーは従来どおりdashboardへ着地する() {
        menus(menu("dashboard", "/dashboard", "/api/dashboard"),
                menu("general-ledger", "/general-ledger", "/api/general-ledger"));
        when(menuCache.getMenuKeysByRole("マネージャー")).thenReturn(List.of("dashboard", "general-ledger"));
        Authentication manager = user("マネージャー");
        when(authorization.isAllowed(any(), anyString())).thenReturn(true);

        assertThat(controller(true).index(manager, new MockHttpServletRequest()))
                .isEqualTo("redirect:/dashboard");
    }

    @Test
    void 会計スイッチOFFでは会計画面を着地先に選ばない() {
        menus(menu("dashboard", "/dashboard", "/api/dashboard"),
                menu("general-ledger", "/general-ledger", "/api/general-ledger"));
        when(menuCache.getMenuKeysByRole("マネージャー")).thenReturn(List.of("dashboard", "general-ledger"));
        Authentication manager = user("マネージャー");
        when(authorization.isAllowed(manager, "dashboard.view")).thenReturn(false);
        when(authorization.isAllowed(manager, "general-ledger.view")).thenReturn(true);

        assertThatThrownBy(() -> controller(false).index(manager, new MockHttpServletRequest()))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void 健康情報の担当だけのHRはdashboardではなく健康管理へ着地する() {
        menus(menu("dashboard", "/dashboard", "/api/dashboard"),
                menu("health-worker", "/health", "/api/health-workers"));
        when(menuCache.getMenuKeysByRole("HR")).thenReturn(List.of("dashboard", "health-worker"));
        Authentication hr = user("HR");
        when(authorization.isAllowed(hr, "dashboard.view")).thenReturn(false);
        when(authorization.isAllowed(hr, "health-worker.view")).thenReturn(true);

        assertThat(controller(true).index(hr, new MockHttpServletRequest()))
                .isEqualTo("redirect:/health");
    }

    private LoginPageController controller(boolean generalLedgerEnabled) {
        @SuppressWarnings("unchecked")
        ObjectProvider<com.ses.service.security.BreakGlassService> breakGlass = mock(ObjectProvider.class);
        LoginPageController controller = new LoginPageController(
                menuCache, new OidcSecurityProperties(), breakGlass);
        ReflectionTestUtils.setField(controller, "menuAccessServiceProvider",
                MenuAccessFixtures.provider(MenuAccessFixtures.providerOf(menuCache),
                        MenuAccessFixtures.providerOf(authorization)));
        GeneralLedgerProperties props = new GeneralLedgerProperties();
        props.setEnabled(generalLedgerEnabled);
        ReflectionTestUtils.setField(controller, "generalLedgerPropertiesProvider",
                MenuAccessFixtures.providerOf(props));
        return controller;
    }

    private void menus(Menu... menus) {
        when(menuCache.getAllMenus()).thenReturn(List.of(menus));
    }

    private static Menu menu(String key, String pathPrefix, String apiPrefix) {
        Menu menu = new Menu();
        menu.setMenuKey(key);
        menu.setPathPrefix(pathPrefix);
        menu.setApiPrefix(apiPrefix);
        return menu;
    }

    private static Authentication user(String role) {
        return UsernamePasswordAuthenticationToken.authenticated("viewer", null,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }
}
