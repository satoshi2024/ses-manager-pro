package com.ses.service.security;

import com.ses.config.OidcSecurityProperties;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 口座の安全の通知（ENT-AUTH-D2 P3-13）: 通知の失敗は、宛先の照会の失敗も含めて、操作の結果を変えない。 */
class SecurityNotifierTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 30, 9, 0);

    private final NotificationService notifications = mock(NotificationService.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private SecurityNotifier notifier;

    @BeforeEach
    void setUp() {
        notifier = new SecurityNotifier(provider(notifications), provider(transactionManager), sysUserMapper,
                new OidcSecurityProperties(), new StaticMessageSource());
    }

    @Test
    void 解除の通知は本人と他の有効な管理者へ送る() {
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default")).thenReturn(List.of(user(1L), user(5L)));
        notifier.authenticatorResetByAdministrator(5L, AT);
        verifySent(5L);
        verifySent(1L);
    }

    @Test
    void 管理者の照会が失敗しても操作を失敗させず本人への通知は送る() {
        when(sysUserMapper.selectActiveByRoleAndTenant(any(), any())).thenThrow(new IllegalStateException("DB"));
        assertThatCode(() -> notifier.authenticatorResetByAdministrator(5L, AT)).doesNotThrowAnyException();
        verifySent(5L);
        verify(notifications, never()).publishToUser(eq(1L), any(), any(), any(), any(), any(), any());
    }

    @Test
    void transactionの中では宛先の照会もcommitの後に行う() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            notifier.authenticatorResetByAdministrator(5L, AT);
            verify(sysUserMapper, never()).selectActiveByRoleAndTenant(any(), any());
            when(sysUserMapper.selectActiveByRoleAndTenant(any(), any())).thenThrow(new IllegalStateException("DB"));
            assertThatCode(() -> TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit)).doesNotThrowAnyException();
            verify(sysUserMapper).selectActiveByRoleAndTenant("管理者", "default");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        verifySent(5L);
    }

    private void verifySent(Long userId) {
        verify(notifications).publishToUser(eq(userId), eq("ACCOUNT_SECURITY"), any(), any(), any(), any(), any());
    }

    private static SysUser user(Long id) {
        SysUser user = new SysUser();
        user.setId(id);
        return user;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
