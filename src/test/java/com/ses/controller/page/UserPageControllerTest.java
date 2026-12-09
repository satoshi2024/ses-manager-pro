package com.ses.controller.page;

import com.ses.config.LoginMode;
import com.ses.config.LoginModePolicy;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.ProductionBootstrapMode;
import com.ses.service.security.ActionPermissionResolver;
import com.ses.service.security.BreakGlassService;
import com.ses.service.security.LocalAccountPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.ui.ExtendedModelMap;

import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ENT-AUTH-F2: 利用者管理の画面の「シングルサインオン」の tab は、ログインの画面が SSO の入口を出す条件（OIDC が有効で、方式が LOCAL で
 * ない）でだけ出す。ENT-BREAKGLASS-UI B3: 「認証アプリの登録を解除」の導線は API の許可の範囲と揃える。
 */
class UserPageControllerTest {

    @Test
    void OIDCが無効か方式がLOCALならtabを出さない() {
        assertThat(singleSignOn(null, null)).isFalse();
        assertThat(singleSignOn(oidc(false), null)).isFalse();
        assertThat(singleSignOn(oidc(false), policy("OIDC"))).isFalse();
        assertThat(singleSignOn(oidc(true), policy("LOCAL"))).isFalse();
    }

    @Test
    void OIDCが有効で方式がLOCALでなければtabを出す() {
        assertThat(singleSignOn(oidc(true), null)).isTrue();
        assertThat(singleSignOn(oidc(true), policy(null))).as("dev・test は方式を設定しなくてよい").isTrue();
        assertThat(singleSignOn(oidc(true), policy("OIDC"))).isTrue();
    }

    @Test
    void 作成のmodalの案内は従来どおり既定でパスワードを求める() {
        ExtendedModelMap model = new ExtendedModelMap();

        assertThat(controller(null, null).list(model, new MockHttpServletRequest(), null)).isEqualTo("user/list");
        assertThat(model.getAttribute("newUserPassword")).isEqualTo("REQUIRED");
        assertThat(model.getAttribute("breakGlassAccountResetAvailable")).as("設定コードの入口の部品が無ければ出さない").isEqualTo(false);
    }

    @Test
    void 解除の導線の判定に使うactionは画面が呼ぶ2つのAPIのaction() {
        assertThat(ActionPermissionResolver.resolve("GET", "/api/security/mfa/12/reset-impact")).isEqualTo("mfa.reset");
        assertThat(ActionPermissionResolver.resolve("POST", "/api/security/mfa/12/reset")).isEqualTo("mfa.reset");
        assertThat(ActionPermissionResolver.resolve("DELETE", "/api/users/12")).isEqualTo("user.delete");
    }

    @Test
    void 削除の導線は緊急の手続が削除を許さない緊急の口座のsessionに出さず日常の管理者には今までどおり出す() {
        BreakGlassService service = mock(BreakGlassService.class);
        when(service.allowsInBoundSession(any(), any(), anyString())).thenReturn(true);
        when(service.allowsInBoundSession(any(), any(), eq("user.delete"))).thenReturn(false);
        assertThat(model(service, breakGlassSession(), EMERGENCY).getAttribute("userDeleteAvailable"))
                .as("配備の設定の緊急の入口は削除を許さない（API が拒む）").isEqualTo(false);
        assertThat(model(service, breakGlassSession(), EMERGENCY).getAttribute("mfaResetAvailable"))
                .as("解除は許す").isEqualTo(true);

        BreakGlassService daily = mock(BreakGlassService.class);
        when(daily.allowsInBoundSession(any(), any(), anyString())).thenReturn(true);
        assertThat(model(daily, new MockHttpSession(), "ops-a").getAttribute("userDeleteAvailable")).isEqualTo(true);
        assertThat(model(null, new MockHttpSession(), "ops-a").getAttribute("userDeleteAvailable")).isEqualTo(true);
    }

    @Test
    void 解除の導線は緊急の手続がmfa_resetを許す緊急の口座のsessionに出し許さなければ出さない() {
        BreakGlassService allowing = mock(BreakGlassService.class);
        when(allowing.allowsInBoundSession(any(), any(), eq("mfa.reset"))).thenReturn(true);
        assertThat(mfaResetAvailable(allowing, breakGlassSession(), EMERGENCY)).as("配備の設定の緊急の入口は解除を許す").isTrue();

        BreakGlassService refusing = mock(BreakGlassService.class);
        when(refusing.allowsInBoundSession(any(), any(), eq("mfa.reset"))).thenReturn(false);
        assertThat(mfaResetAvailable(refusing, breakGlassSession(), EMERGENCY)).as("業務の画面だけを許す手続").isFalse();
    }

    @Test
    void 解除の導線はbootstrapのsessionに出さず緊急の手続の判定も呼ばない() {
        BreakGlassService service = mock(BreakGlassService.class);
        when(service.allowsInBoundSession(any(), any(), anyString())).thenReturn(true);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE);

        assertThat(mfaResetAvailable(service, session, "admin")).isFalse();
        verify(service, never()).allowsInBoundSession(any(), any(), eq("mfa.reset"));
    }

    @Test
    void 解除の導線は日常の管理者に出し部品の無いsliceでは緊急の口座のsessionに出さない() {
        BreakGlassService service = mock(BreakGlassService.class);
        when(service.allowsInBoundSession(any(), any(), eq("mfa.reset"))).thenReturn(true);
        assertThat(mfaResetAvailable(service, new MockHttpSession(), "ops-a")).isTrue();

        assertThat(mfaResetAvailable(null, new MockHttpSession(), "ops-a")).isTrue();
        assertThat(mfaResetAvailable(null, breakGlassSession(), EMERGENCY)).as("前と同じく隠す（広げない）").isFalse();
    }

    private static final String EMERGENCY = "emergency-admin";

    private static MockHttpSession breakGlassSession() {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 7L);
        return session;
    }

    private static boolean mfaResetAvailable(BreakGlassService service, MockHttpSession session, String username) {
        return (Boolean) model(service, session, username).getAttribute("mfaResetAvailable");
    }

    private static ExtendedModelMap model(BreakGlassService service, MockHttpSession session, String username) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (service != null) {
            beans.addBean("breakGlassService", service);
        }
        UserPageController controller = new UserPageController(beans.getBeanProvider(LocalAccountPolicy.class),
                beans.getBeanProvider(OidcSecurityProperties.class), beans.getBeanProvider(LoginModePolicy.class),
                beans.getBeanProvider(BreakGlassService.class));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(session);
        Authentication authentication = new UsernamePasswordAuthenticationToken(username, null, java.util.List.of());
        ExtendedModelMap model = new ExtendedModelMap();
        controller.list(model, request, authentication);
        return model;
    }

    private static boolean singleSignOn(OidcSecurityProperties properties, LoginModePolicy policy) {
        ExtendedModelMap model = new ExtendedModelMap();
        controller(properties, policy).list(model, new MockHttpServletRequest(), null);
        return (Boolean) model.getAttribute("singleSignOnEnabled");
    }

    private static UserPageController controller(OidcSecurityProperties properties, LoginModePolicy policy) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (properties != null) {
            beans.addBean("oidcSecurityProperties", properties);
        }
        if (policy != null) {
            beans.addBean("loginModePolicy", policy);
        }
        return new UserPageController(beans.getBeanProvider(LocalAccountPolicy.class),
                beans.getBeanProvider(OidcSecurityProperties.class), beans.getBeanProvider(LoginModePolicy.class),
                beans.getBeanProvider(BreakGlassService.class));
    }

    private static OidcSecurityProperties oidc(boolean enabled) {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setEnabled(enabled);
        return properties;
    }

    private static LoginModePolicy policy(String mode) {
        MockEnvironment environment = new MockEnvironment();
        if (mode != null) {
            environment.setProperty(LoginMode.PROPERTY, mode);
        }
        return new LoginModePolicy(environment, Map::of, Properties::new);
    }
}
