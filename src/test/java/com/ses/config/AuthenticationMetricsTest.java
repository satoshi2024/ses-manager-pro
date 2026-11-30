package com.ses.config;

import com.ses.service.security.AccountLockService;
import com.ses.service.security.AuthenticationMetrics;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.impl.AccountLockServiceImpl;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** ENT-AUTH-D E: login と第二要素の metric。tag は種類の code だけで、利用者名・ID を持たない。 */
class AuthenticationMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AuthenticationMetrics metrics = new AuthenticationMetrics(provider(registry));

    @Test
    void loginの失敗は種類ごとに数え利用者名をtagに載せない() throws Exception {
        LoginFailureHandler handler = new LoginFailureHandler(mock(AccountLockService.class));
        ReflectionTestUtils.setField(handler, "authenticationMetrics", metrics);
        for (AuthenticationException failure : List.of(new BadCredentialsException("x"), new LockedException("x"),
                new InternalAuthenticationServiceException("x", new LocalLoginDisabledException()))) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/login");
            request.addParameter("username", "secret-user-name");
            handler.onAuthenticationFailure(request, new MockHttpServletResponse(), failure);
        }
        // local login を許していない利用者への拒否も、パスワードの誤りと同じ種類で数える（利用者名の有無を計数から読ませない）
        // 停止中の拒否も同じ種類で数える（応答で区別しないのに、数で区別させない。ENT-AUTH-E2 P3-19）
        assertThat(count("ses.auth.login.failures", "reason", "bad_credentials")).isEqualTo(3);
        assertThat(registry.find("ses.auth.login.failures").tag("reason", "locked").counter()).isNull();
        assertThat(registry.find("ses.auth.login.failures").tag("reason", "refused").counter()).isNull();
        assertNoPersonalTags();
    }

    /** P3-9: OIDC の login の失敗も数える（本番の login はほぼ全て OIDC）。 */
    @Test
    void OIDCのloginの失敗を数える() throws Exception {
        OidcAuthenticationFailureHandler handler = new OidcAuthenticationFailureHandler();
        ReflectionTestUtils.setField(handler, "authenticationMetrics", metrics);
        handler.onAuthenticationFailure(new MockHttpServletRequest("GET", "/login/oauth2/code/enterprise"),
                new MockHttpServletResponse(), new BadCredentialsException("x"));
        assertThat(count("ses.auth.login.failures", "reason", "oidc")).isEqualTo(1);
        assertNoPersonalTags();
    }

    /** P3-9: 最初の1回から増分が見えるよう、起動の時に全ての種類を 0 で登録する。 */
    @Test
    void 起動の時に全ての種類を0で登録する() {
        assertThat(registry.getMeters()).isEmpty();
        assertThat((Object) metrics).isInstanceOf(org.springframework.beans.factory.SmartInitializingSingleton.class);
        ((org.springframework.beans.factory.SmartInitializingSingleton) (Object) metrics).afterSingletonsInstantiated();
        Set<String> registered = new TreeSet<>();
        for (Meter meter : registry.getMeters()) {
            registered.add(meter.getId().getName() + meter.getId().getTags().stream().map(Tag::getValue).toList());
            assertThat(((io.micrometer.core.instrument.Counter) meter).count()).isZero();
        }
        assertThat(registered).containsExactlyInAnyOrder(
                "ses.auth.login.failures[bad_credentials]", "ses.auth.login.failures[oidc]",
                "ses.auth.login.failures[throttled]",
                "ses.auth.locks[password]", "ses.auth.locks[second_factor]",
                "ses.auth.second.factor.failures[verify]", "ses.auth.second.factor.failures[enable]",
                "ses.auth.second.factor.failures[step_up]", "ses.auth.recovery.code.used[]", "ses.auth.mfa.key.mismatch[]");
        assertNoPersonalTags();
    }

    @Test
    void lockした時だけ数える() {
        SysUserMapper mapper = mock(SysUserMapper.class);
        SysUser user = new SysUser();
        user.setId(987654L);
        user.setUsername("secret-user-name");
        user.setFailedCount(AccountLockService.MAX_FAILED - 2);
        when(mapper.selectByUsernameForUpdate(anyString())).thenReturn(user);
        AccountLockServiceImpl service = new AccountLockServiceImpl(mapper, Clock.systemDefaultZone());
        service.setAuthenticationMetrics(metrics);
        service.onLoginFailure("secret-user-name");
        assertThat(registry.find("ses.auth.locks").counter()).isNull();
        user.setFailedCount(AccountLockService.MAX_FAILED - 1);
        service.onLoginFailure("secret-user-name");
        assertThat(count("ses.auth.locks", "kind", "password")).isEqualTo(1);
        assertNoPersonalTags();
    }

    @Test
    void 第二要素の失敗とlockと回復コードの使用を数える() {
        for (AuthenticationMetrics.SecondFactorOperation operation : AuthenticationMetrics.SecondFactorOperation.values()) {
            metrics.secondFactorFailed(operation);
        }
        metrics.locked(AuthenticationMetrics.LockKind.SECOND_FACTOR);
        metrics.recoveryCodeUsed();
        assertThat(count("ses.auth.second.factor.failures", "operation", "verify")).isEqualTo(1);
        assertThat(count("ses.auth.second.factor.failures", "operation", "enable")).isEqualTo(1);
        assertThat(count("ses.auth.second.factor.failures", "operation", "step_up")).isEqualTo(1);
        assertThat(count("ses.auth.locks", "kind", "second_factor")).isEqualTo(1);
        assertThat(registry.counter("ses.auth.recovery.code.used").count()).isEqualTo(1);
        assertNoPersonalTags();
    }

    @Test
    void registryの無いcontextでは何もしない() {
        AuthenticationMetrics without = new AuthenticationMetrics(provider(null));
        without.loginFailed(AuthenticationMetrics.LoginFailure.BAD_CREDENTIALS);
        without.locked(AuthenticationMetrics.LockKind.PASSWORD);
        without.secondFactorFailed(AuthenticationMetrics.SecondFactorOperation.VERIFY);
        without.recoveryCodeUsed();
        assertThat(registry.getMeters()).isEmpty();
    }

    /** runbook の監視の表に、この class の全ての metric の名前がある。 */
    @Test
    void 全てのmetricの名前が運用の手順書にある() throws Exception {
        String runbook = java.nio.file.Files.readString(
                java.nio.file.Path.of(".kiro/specs/production-launch/deploy-runbook.md"));
        assertThat(runbook).contains("ses.auth.login.failures").contains("ses.auth.locks")
                .contains("ses.auth.second.factor.failures").contains("ses.auth.recovery.code.used");
    }

    private void assertNoPersonalTags() {
        Map<String, Set<String>> allowed = Map.of(
                "ses.auth.login.failures", Set.of("reason"), "ses.auth.locks", Set.of("kind"),
                "ses.auth.second.factor.failures", Set.of("operation"), "ses.auth.recovery.code.used", Set.of(),
                "ses.auth.mfa.key.mismatch", Set.of());
        for (Meter meter : registry.getMeters()) {
            Set<String> keys = new TreeSet<>();
            for (Tag tag : meter.getId().getTags()) {
                keys.add(tag.getKey());
                assertThat(tag.getValue()).matches("[a-z_]+").doesNotContain("secret");
            }
            assertThat(keys).as(meter.getId().getName()).isEqualTo(allowed.get(meter.getId().getName()));
        }
    }

    private double count(String name, String tag, String value) {
        return registry.counter(name, tag, value).count();
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<MeterRegistry> provider(MeterRegistry value) {
        ObjectProvider<MeterRegistry> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
