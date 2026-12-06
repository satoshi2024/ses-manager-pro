package com.ses.service.security;

import com.ses.config.LoginMode;
import com.ses.config.LoginModePolicy;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.ProductionBootstrapMode;
import com.ses.entity.SysUser;
import com.ses.service.security.impl.DefaultMfaRequirementPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;

import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ENT-AUTH-E4 review P3-3・E3 review: 利用者の作成の画面の案内（{@link LocalAccountPolicy#newUserPassword}）と server の判定
 * （{@link LocalAccountPolicy#isManaged}。作成の時の {@code SysUserServiceImpl#createUser} が使う）は、本物の第二要素の判定
 * （{@link DefaultMfaRequirementPolicy}。LOCAL の方式は、まだ保存していない利用者（id 0）を含む全ての local の主体が
 * {@code LOCAL_USER}）から同じ答えを出す。
 */
class LocalAccountPolicyLoginModeTest {

    private final MockEnvironment environment = new MockEnvironment();
    private final OidcSecurityProperties oidc = new OidcSecurityProperties();
    private final MfaService mfaService = mock(MfaService.class);

    @Test
    void LOCALの方式は未保存の利用者も設定コードで管理し画面の案内も設定コードになる() {
        environment.setActiveProfiles("prod");
        environment.setProperty(LoginMode.PROPERTY, "LOCAL");
        oidc.setLocalLoginEnabled(true);
        oidc.setTenantId("default");
        oidc.setBreakGlassUsernames(Set.of("emergency-01"));
        LocalAccountPolicy policy = policy();

        SysUser unsaved = new SysUser();
        unsaved.setUsername("new-engineer");
        unsaved.setRole("要員");
        assertThat(policy.isManaged(unsaved)).as("id の無い利用者").isTrue();
        SysUser admin = new SysUser();
        admin.setUsername("ops-c");
        admin.setRole("管理者");
        assertThat(policy.isManaged(admin)).as("日常の管理者も設定コード").isTrue();
        assertThat(policy.newUserPassword()).isEqualTo(LocalAccountPolicy.NewUserPassword.ACTIVATION);

        SysUser emergency = new SysUser();
        emergency.setUsername("emergency-01");
        emergency.setRole("管理者");
        assertThat(policy.isManaged(emergency)).as("緊急の口座は管理者がパスワードを決める").isFalse();
        SysUser bootstrap = new SysUser();
        bootstrap.setUsername(ProductionBootstrapMode.BOOTSTRAP_USERNAME);
        bootstrap.setRole("管理者");
        assertThat(policy.isManaged(bootstrap)).isFalse();
    }

    @Test
    void 方式を設定しない構成は今までどおりパスワードの入力になる() {
        oidc.setLocalLoginEnabled(true);
        assertThat(policy().newUserPassword()).isEqualTo(LocalAccountPolicy.NewUserPassword.REQUIRED);
        oidc.setLocalLoginEnabled(false);
        assertThat(policy().newUserPassword()).isEqualTo(LocalAccountPolicy.NewUserPassword.OPTIONAL);
    }

    private LocalAccountPolicy policy() {
        when(mfaService.isRequired(any())).thenReturn(false);
        LoginModePolicy loginMode = new LoginModePolicy(environment, Map::of, Properties::new);
        DefaultMfaRequirementPolicy requirement = new DefaultMfaRequirementPolicy(provider(mfaService), provider(null),
                provider(loginMode));
        SecondFactorAccess access = new SecondFactorAccess(requirement, mfaService, null, loginMode.isProduction());
        return new LocalAccountPolicy(access, oidc);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
