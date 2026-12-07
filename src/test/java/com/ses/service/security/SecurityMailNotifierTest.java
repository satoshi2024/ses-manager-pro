package com.ses.service.security;

import com.ses.config.OidcSecurityProperties;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.MailService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ENT-AUTH-F1 裁定10: 口座の安全の出来事のメール。SMTP を設定した構成だけ、通知と同じ宛先へ4つの言語の本文で送り、secret を入れず、
 * 送れなくても操作の結果を変えない。
 */
class SecurityMailNotifierTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 1, 9, 0);

    private final MailService mail = mock(MailService.class);
    private final SysUserMapper users = mock(SysUserMapper.class);

    @Test
    void SMTPを設定しない構成は送らない() {
        // メールの宛先を持つ利用者でも送らない（宛先の照会の前に、SMTP の設定で止める）
        when(users.selectByIdAndTenant(5L, "default")).thenReturn(user(5L, "ops-a@example.invalid"));
        SecurityMailNotifier notifier = notifier("");
        assertThat(notifier.enabled()).isFalse();
        notifier.deliver(Set.of(5L), "securityNotice.secondFactorStopped.title", "securityNotice.secondFactorStopped.message",
                new Object[0]);
        verify(mail, never()).send(anyString(), anyString(), anyString(), any());
        verify(users, never()).selectByIdAndTenant(any(), any());
    }

    @Test
    void 本文は4つの言語でメールの宛先の無い利用者には送らず送れなくても続ける() {
        when(users.selectByIdAndTenant(5L, "default")).thenReturn(user(5L, " ops-a@example.invalid "));
        when(users.selectByIdAndTenant(6L, "default")).thenReturn(user(6L, null));
        when(users.selectByIdAndTenant(7L, "default")).thenReturn(user(7L, "ops-c@example.invalid"));
        when(mail.send(eq("ops-a@example.invalid"), anyString(), anyString(), isNull())).thenThrow(new IllegalStateException("smtp"));
        SecurityMailNotifier notifier = notifier("smtp.example.invalid");
        assertThat(notifier.enabled()).isTrue();

        assertThatCode(() -> notifier.deliver(List.of(5L, 6L, 7L), "securityNotice.recoveryCodeUsed.title",
                "securityNotice.recoveryCodeUsed.message", new Object[]{3})).doesNotThrowAnyException();

        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(mail).send(eq("ops-c@example.invalid"), subject.capture(), body.capture(), isNull());
        verify(mail, times(2)).send(anyString(), anyString(), anyString(), any());
        ResourceBundleMessageSource bundles = bundles();
        for (java.util.Locale locale : SecurityMailNotifier.LOCALES) {
            assertThat(body.getValue()).contains(bundles.getMessage("securityNotice.recoveryCodeUsed.message", new Object[]{3}, locale))
                    .contains(bundles.getMessage("securityMail.footer", null, locale));
        }
        assertThat(subject.getValue()).startsWith("[SES] ")
                .contains(bundles.getMessage("securityNotice.recoveryCodeUsed.title", null, java.util.Locale.ENGLISH));
        assertThat(body.getValue()).doesNotContain("http").doesNotContain("ops-c");
    }

    /** SecurityNotifier: メールは操作の commit の後に送り、取り消された操作は知らせない。 */
    @Test
    void 通知と同じ宛先へcommitの後にだけ送る() {
        when(users.selectByIdAndTenant(5L, "default")).thenReturn(user(5L, "ops-a@example.invalid"));
        when(users.selectActiveByRoleAndTenant("管理者", "default")).thenReturn(List.of(user(5L, null)));
        SecurityNotifier securityNotifier = new SecurityNotifier(provider(mock(com.ses.service.NotificationService.class)),
                provider(mock(PlatformTransactionManager.class)), users, new OidcSecurityProperties(), bundles(), null);
        securityNotifier.setMailNotifier(notifier("smtp.example.invalid"));

        TransactionSynchronizationManager.initSynchronization();
        try {
            securityNotifier.administratorAccountChanged(5L, AccountSecurityEventType.ROLE_CHANGED, AT);
            verify(mail, never()).send(anyString(), anyString(), anyString(), any());
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        verify(mail).send(eq("ops-a@example.invalid"), anyString(), anyString(), isNull());

        TransactionSynchronizationManager.initSynchronization();
        try {
            securityNotifier.recoveryCodeUsed(5L, 2, 99L);
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        verify(mail, times(1)).send(anyString(), anyString(), anyString(), any());
    }

    private SecurityMailNotifier notifier(String host) {
        OidcSecurityProperties oidc = new OidcSecurityProperties();
        oidc.setTenantId("default");
        return new SecurityMailNotifier(provider(mail), users, bundles(), oidc, host);
    }

    private static ResourceBundleMessageSource bundles() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        return source;
    }

    private static SysUser user(Long id, String email) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setEmail(email);
        user.setTenantId("default");
        return user;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
