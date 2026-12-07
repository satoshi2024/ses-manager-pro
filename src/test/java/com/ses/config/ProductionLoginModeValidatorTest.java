package com.ses.config;

import com.ses.entity.SysUser;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserMfaMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ENT-AUTH-F1 裁定1・3・4: ログインの方式（{@code LOGIN_MODE}）の起動時検査と、日常の管理者2名・緊急の口座1つ（admin と別）の数え方、
 * 初回の bootstrap の完了の後の人数の不足の扱い（起動を続けて知らせる。日常の管理者が0名なら止める）。
 */
class ProductionLoginModeValidatorTest {

    private final Map<String, String> env = new HashMap<>();
    private final Properties systemProperties = new Properties();
    private final MockEnvironment environment = new MockEnvironment();
    private final SysUserMapper users = mock(SysUserMapper.class);
    private final UserMfaMapper mfa = mock(UserMfaMapper.class);
    private final ProductionBootstrapCompletionLatch latch = mock(ProductionBootstrapCompletionLatch.class);
    private final AdministratorReadinessMonitor monitor = mock(AdministratorReadinessMonitor.class);
    private OidcSecurityProperties oidc;

    @BeforeEach
    void setUp() {
        environment.setActiveProfiles("prod");
        environment.setProperty(LoginMode.PROPERTY, "LOCAL");
        env.put("LOGIN_MODE", "LOCAL");
        env.put("OIDC_TENANT_ID", "default");
        oidc = new OidcSecurityProperties();
        oidc.setEnabled(false);
        oidc.setLocalLoginEnabled(true);
        oidc.setBreakGlassLoginEnabled(true);
        oidc.setTenantId("default");
        oidc.setBreakGlassUsernames(Set.of("emergency-01"));
        when(users.selectByUsername("emergency-01")).thenReturn(user(9L, "emergency-01"));
        when(mfa.countEnrolled("default", 9L)).thenReturn(1);
        when(users.selectLocalDailyAdministratorUsernames("default", "管理者"))
                .thenReturn(List.of("ops-a", "ops-b", "emergency-01", "admin"));
        when(mfa.selectEnrolledActiveUsernamesByRole("default", "管理者")).thenReturn(List.of("ops-a", "emergency-01"));
        when(latch.findCompletedAt()).thenReturn(Optional.empty());
    }

    @Test
    void LOCALの方式はOIDCの設定なしで日常の管理者2名と緊急の口座1つなら起動し未登録の人数を知らせる() {
        assertThatCode(validator()::validate).doesNotThrowAnyException();
        verify(latch).markCompletedIfAbsent();
        verify(monitor).reportStartup(anyList(), eq(List.of()), eq(1));
    }

    @Test
    void 方式は正確なOIDCかLOCALだけを受け未設定と表記の違いでは起動しない() {
        for (String raw : new String[]{null, "", "local", " LOCAL", "LOCAL ", "BOTH"}) {
            if (raw == null) {
                environment.getPropertySources().remove("mockProperties");
                environment.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("empty", Map.of()));
            } else {
                environment.setProperty(LoginMode.PROPERTY, raw);
            }
            assertThatThrownBy(validator()::validate).as("%s", raw).hasMessageContaining("LOGIN_MODE");
        }
    }

    @Test
    void 方式から導く値を配備の設定で与えると一致していても起動しない() {
        for (String name : List.of("OIDC_ENABLED", "LOCAL_LOGIN_ENABLED", "APP_SECURITY_OIDC_ENABLED",
                "APP_SECURITY_LOGIN_MODES_LOCAL_LOCAL")) {
            env.put(name, "true");
            assertThatThrownBy(validator()::validate).as(name).hasMessageContaining(name)
                    .hasMessageContaining("ログインの方式");
            env.remove(name);
        }
        systemProperties.setProperty("app.security.oidc.local-login-enabled", "true");
        assertThatThrownBy(validator()::validate).hasMessageContaining("app.security.oidc.local-login-enabled");
        systemProperties.clear();
        env.put("SPRING_APPLICATION_JSON", "{\"app\":{\"security\":{\"oidc\":{\"enabled\":false}}}}");
        assertThatThrownBy(validator()::validate).hasMessageContaining("app.security.oidc.enabled");
    }

    /** F1b P3-5: 方式は環境変数 LOGIN_MODE の綴りだけで受ける（配備の照合が見る名前と揃える）。別名・JSON・system property は拒む。 */
    @Test
    void 方式の別名とJSONとsystem_propertyでの指定は起動しない() {
        for (String alias : List.of("APP_SECURITY_LOGINMODE", "APP_SECURITY_LOGIN_MODE", "login_mode")) {
            env.put(alias, "LOCAL");
            assertThatThrownBy(validator()::validate).as(alias).hasMessageContaining("環境変数 LOGIN_MODE だけで")
                    .hasMessageContaining(alias);
            env.remove(alias);
        }
        env.put("SPRING_APPLICATION_JSON", "{\"app\":{\"security\":{\"login-mode\":\"LOCAL\"}}}");
        assertThatThrownBy(validator()::validate).hasMessageContaining("app.security.login-mode");
        env.put("SPRING_APPLICATION_JSON", "{\"LOGIN_MODE\":\"LOCAL\"}");
        assertThatThrownBy(validator()::validate).hasMessageContaining("環境変数 LOGIN_MODE だけで");
        env.remove("SPRING_APPLICATION_JSON");
        systemProperties.setProperty("LOGIN_MODE", "LOCAL");
        assertThatThrownBy(validator()::validate).hasMessageContaining("環境変数 LOGIN_MODE だけで");
        systemProperties.clear();
        assertThatCode(validator()::validate).as("LOGIN_MODE の環境変数だけなら通る").doesNotThrowAnyException();
    }

    @Test
    void LOCALの方式でOIDCの設定が残っていれば起動しない() {
        env.put("OIDC_ISSUER_URI", "https://idp.example");
        assertThatThrownBy(validator()::validate).hasMessageContaining("OIDC_ISSUER_URI");
        env.remove("OIDC_ISSUER_URI");
        oidc.setClientSecret("secret");
        assertThatThrownBy(validator()::validate).hasMessageContaining("client credential");
    }

    @Test
    void 方式と実効値が食い違えば起動しない() {
        oidc.setLocalLoginEnabled(false);
        assertThatThrownBy(validator()::validate).hasMessageContaining("食い違って");
        oidc.setLocalLoginEnabled(true);
        oidc.setEnabled(true);
        assertThatThrownBy(validator()::validate).hasMessageContaining("食い違って");
    }

    @Test
    void 緊急の口座はadminと別のちょうど1つ() {
        oidc.setBreakGlassUsernames(Set.of("admin"));
        assertThatThrownBy(validator()::validate).hasMessageContaining("初期管理者adminと別の口座");
        oidc.setBreakGlassUsernames(new java.util.LinkedHashSet<>(List.of("emergency-01", "emergency-02")));
        assertThatThrownBy(validator()::validate).hasMessageContaining("ちょうど1件");
    }

    @Test
    void 初回は人数の不足で起動せず完了の後は日常の管理者が1名以上なら起動を続けて知らせる() {
        when(users.selectLocalDailyAdministratorUsernames("default", "管理者")).thenReturn(List.of("ops-a", "emergency-01", "admin"));
        when(mfa.countEnrolled("default", 9L)).thenReturn(0);
        assertThatThrownBy(validator()::validate).hasMessageContaining("現在1名").hasMessageContaining("MFA enrollment完了済み");
        verify(latch, never()).markCompletedIfAbsent();

        when(latch.findCompletedAt()).thenReturn(Optional.of("2026-12-01T00:00:00Z"));
        assertThatCode(validator()::validate).doesNotThrowAnyException();
        org.mockito.ArgumentCaptor<List<String>> shortages = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(monitor).reportStartup(anyList(), shortages.capture(), org.mockito.ArgumentMatchers.anyInt());
        assertThat(shortages.getValue()).hasSize(2);

        when(users.selectLocalDailyAdministratorUsernames("default", "管理者")).thenReturn(List.of("emergency-01", "admin"));
        assertThatThrownBy(validator()::validate).as("日常の管理者が0名なら止める").hasMessageContaining("現在0名");
    }

    @Test
    void OIDCの方式は従来どおりOIDCの設定を求める() {
        environment.setProperty(LoginMode.PROPERTY, "OIDC");
        env.put("LOGIN_MODE", "OIDC");
        assertThatThrownBy(validator()::validate).hasMessageContaining("食い違って").hasMessageContaining("client credential")
                .hasMessageContaining("OIDCを有効化してください");
    }

    private ProductionSecurityConfigurationValidator validator() {
        MfaSecurityProperties mfaProperties = new MfaSecurityProperties();
        mfaProperties.setEncryptionKey("01234567890123456789012345678901");
        PersistentSessionProperties session = new PersistentSessionProperties();
        session.setAllowUntrackedSessions(false);
        session.setHashKey("abcdefghijklmnopqrstuvwxyz123456");
        PermissionGroupMapper groups = mock(PermissionGroupMapper.class);
        when(groups.selectCount(any())).thenReturn(1L);
        when(groups.selectWildcardGroupKeysMissingPrivacyDeny(anyString())).thenReturn(List.of());
        ProductionSecurityConfigurationValidator validator = new ProductionSecurityConfigurationValidator(oidc, mfaProperties, session,
                users, mfa, groups, new AiConfig(), new com.ses.common.security.OutboundUrlGuard());
        validator.setLoginModePolicy(new LoginModePolicy(environment, () -> env, () -> systemProperties));
        validator.setBootstrapCompletionLatch(latch);
        validator.setReadinessMonitor(monitor);
        org.mockito.Mockito.clearInvocations(monitor, latch);
        return validator;
    }

    private static SysUser user(Long id, String username) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setRole("管理者");
        user.setStatus(1);
        return user;
    }
}
