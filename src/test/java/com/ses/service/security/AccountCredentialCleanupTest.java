package com.ses.service.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** ENT-AUTH-E2 P3-6: 利用者管理の外で停止した利用者の設定コードを終え、信頼した送信元と端末を忘れる。 */
class AccountCredentialCleanupTest {

    @Test
    void 設定コードを終え送信元と端末を忘れる() {
        UserActivationService activations = mock(UserActivationService.class);
        LoginThrottle throttle = mock(LoginThrottle.class);
        new AccountCredentialCleanup(provider(activations), provider(throttle)).onDisabled(5L, "ENGINEER_DELETED");
        verify(activations).revokeAll(null, null, 5L, "ENGINEER_DELETED");
        verify(throttle).forgetTrust(5L);
        assertThatCode(() -> new AccountCredentialCleanup(provider(null), provider(null)).onDisabled(5L, "x"))
                .as("部品の無い context").doesNotThrowAnyException();
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        doAnswer(call -> {
            if (value != null) {
                ((Consumer<T>) call.getArgument(0)).accept(value);
            }
            return null;
        }).when(provider).ifAvailable(any());
        return provider;
    }
}
