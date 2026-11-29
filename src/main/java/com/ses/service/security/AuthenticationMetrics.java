package com.ses.service.security;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * login と第二要素の metric（ENT-AUTH-D E）。tag に利用者名・ID・送信元を載せない（種類の code だけ）。
 *
 * <ul>
 *   <li>{@code ses.auth.login.failures{reason}}: login の失敗（{@code bad_credentials}・{@code locked}・{@code refused}）</li>
 *   <li>{@code ses.auth.locks{kind}}: lock した回数（{@code password}・{@code second_factor}）</li>
 *   <li>{@code ses.auth.second.factor.failures{operation}}: 第二要素の確認の失敗（{@code verify}・{@code enable}・{@code step_up}）</li>
 *   <li>{@code ses.auth.recovery.code.used}: 回復コードの使用</li>
 * </ul>
 */
@Component
public class AuthenticationMetrics {

    /** login の失敗の種類。 */
    public enum LoginFailure { BAD_CREDENTIALS, LOCKED, REFUSED }

    /** lock の種類。 */
    public enum LockKind { PASSWORD, SECOND_FACTOR }

    /** 第二要素の確認の種類。 */
    public enum SecondFactorOperation { VERIFY, ENABLE, STEP_UP }

    private final ObjectProvider<MeterRegistry> registryProvider;

    public AuthenticationMetrics(ObjectProvider<MeterRegistry> registryProvider) {
        this.registryProvider = registryProvider;
    }

    public void loginFailed(LoginFailure reason) {
        increment("ses.auth.login.failures", "reason", tag(reason));
    }

    public void locked(LockKind kind) {
        increment("ses.auth.locks", "kind", tag(kind));
    }

    public void secondFactorFailed(SecondFactorOperation operation) {
        increment("ses.auth.second.factor.failures", "operation", tag(operation));
    }

    public void recoveryCodeUsed() {
        MeterRegistry registry = registryProvider == null ? null : registryProvider.getIfAvailable();
        if (registry != null) {
            Counter.builder("ses.auth.recovery.code.used").register(registry).increment();
        }
    }

    private void increment(String name, String tagName, String tagValue) {
        MeterRegistry registry = registryProvider == null ? null : registryProvider.getIfAvailable();
        if (registry != null) {
            Counter.builder(name).tag(tagName, tagValue).register(registry).increment();
        }
    }

    private static String tag(Enum<?> value) {
        return value.name().toLowerCase(java.util.Locale.ROOT);
    }
}
