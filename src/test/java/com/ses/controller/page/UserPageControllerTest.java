package com.ses.controller.page;

import com.ses.config.LoginMode;
import com.ses.config.LoginModePolicy;
import com.ses.config.OidcSecurityProperties;
import com.ses.service.security.LocalAccountPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.ui.ExtendedModelMap;

import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-AUTH-F2: 利用者管理の画面の「シングルサインオン」の tab は、ログインの画面が SSO の入口を出す条件（OIDC が有効で、方式が LOCAL で
 * ない）でだけ出す。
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

        assertThat(controller(null, null).list(model)).isEqualTo("user/list");
        assertThat(model.getAttribute("newUserPassword")).isEqualTo("REQUIRED");
    }

    private static boolean singleSignOn(OidcSecurityProperties properties, LoginModePolicy policy) {
        ExtendedModelMap model = new ExtendedModelMap();
        controller(properties, policy).list(model);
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
                beans.getBeanProvider(OidcSecurityProperties.class), beans.getBeanProvider(LoginModePolicy.class));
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
