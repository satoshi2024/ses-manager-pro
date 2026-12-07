package com.ses.service.security;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * login と第二要素の metric（ENT-AUTH-D E）。tag に利用者名・ID・送信元を載せない（種類の code だけ）。最初の1回から増分が見えるよう、
 * 起動の時に全ての種類を 0 で登録する（ENT-AUTH-D2 P3-9）。
 *
 * <ul>
 *   <li>{@code ses.auth.login.failures{reason}}: login の失敗（{@code bad_credentials}・{@code oidc}・{@code throttled}）。local login を
 *       許していない利用者への拒否は {@code bad_credentials} に含める（分けると、増分から利用者名の有無が分かる）</li>
 *   <li>{@code ses.auth.locks{kind}}: lock した回数（{@code password}・{@code second_factor}）</li>
 *   <li>{@code ses.auth.second.factor.failures{operation}}: 第二要素の確認の失敗（{@code verify}・{@code enable}・{@code step_up}）</li>
 *   <li>{@code ses.auth.recovery.code.used}: 回復コードの使用</li>
 *   <li>{@code ses.auth.mfa.key.mismatch}: 起動の時に、登録した時の鍵で復号できない登録が1件だけの鍵の版があった（起動は止めない）</li>
 * </ul>
 */
@Component
public class AuthenticationMetrics implements SmartInitializingSingleton {

    /** login の失敗の種類。停止中の拒否も {@code BAD_CREDENTIALS} に含める（応答と同じく、停止中かどうかを数で区別させない）。 */
    public enum LoginFailure { BAD_CREDENTIALS, OIDC, THROTTLED }

    /** lock の種類。 */
    public enum LockKind { PASSWORD, SECOND_FACTOR }

    /** 第二要素の確認の種類。 */
    public enum SecondFactorOperation { VERIFY, ENABLE, STEP_UP }

    private static final String LOGIN_FAILURES = "ses.auth.login.failures";
    private static final String LOCKS = "ses.auth.locks";
    private static final String SECOND_FACTOR_FAILURES = "ses.auth.second.factor.failures";

    private final ObjectProvider<MeterRegistry> registryProvider;

    public AuthenticationMetrics(ObjectProvider<MeterRegistry> registryProvider) {
        this.registryProvider = registryProvider;
    }

    @Override
    public void afterSingletonsInstantiated() {
        MeterRegistry registry = registry();
        if (registry == null) {
            return;
        }
        for (LoginFailure reason : LoginFailure.values()) {
            counter(registry, LOGIN_FAILURES, "reason", reason);
        }
        for (LockKind kind : LockKind.values()) {
            counter(registry, LOCKS, "kind", kind);
        }
        for (SecondFactorOperation operation : SecondFactorOperation.values()) {
            counter(registry, SECOND_FACTOR_FAILURES, "operation", operation);
        }
        recoveryCodeUsed(registry);
        mfaKeyMismatch(registry);
    }

    public void mfaKeyMismatch() {
        MeterRegistry registry = registry();
        if (registry != null) {
            mfaKeyMismatch(registry).increment();
        }
    }

    public void loginFailed(LoginFailure reason) {
        increment(LOGIN_FAILURES, "reason", reason);
    }

    public void locked(LockKind kind) {
        increment(LOCKS, "kind", kind);
    }

    public void secondFactorFailed(SecondFactorOperation operation) {
        increment(SECOND_FACTOR_FAILURES, "operation", operation);
    }

    public void recoveryCodeUsed() {
        MeterRegistry registry = registry();
        if (registry != null) {
            recoveryCodeUsed(registry).increment();
        }
    }

    private void increment(String name, String tagName, Enum<?> value) {
        MeterRegistry registry = registry();
        if (registry != null) {
            counter(registry, name, tagName, value).increment();
        }
    }

    private MeterRegistry registry() {
        return registryProvider == null ? null : registryProvider.getIfAvailable();
    }

    private static Counter counter(MeterRegistry registry, String name, String tagName, Enum<?> value) {
        return Counter.builder(name).tag(tagName, value.name().toLowerCase(java.util.Locale.ROOT)).register(registry);
    }

    private static Counter mfaKeyMismatch(MeterRegistry registry) {
        return Counter.builder("ses.auth.mfa.key.mismatch").register(registry);
    }

    private static Counter recoveryCodeUsed(MeterRegistry registry) {
        return Counter.builder("ses.auth.recovery.code.used").register(registry);
    }
}
