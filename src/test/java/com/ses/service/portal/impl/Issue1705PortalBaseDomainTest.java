package com.ses.service.portal.impl;

import com.ses.common.exception.BusinessException;
import com.ses.service.MailService;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1705: portal.base-domain が初期値 localhost（V104）のまま本番で招待・
 * パスワード再設定・通知リンクを送らない。公開hostが設定されていれば送る。
 * 開発環境（prod以外）では従来どおり送る。
 */
class Issue1705PortalBaseDomainTest {

    private PortalMailServiceImpl service(String domain, boolean prod, MailService mailService) {
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getString(eq("portal.base-domain"), any())).thenReturn(domain);
        Environment environment = mock(Environment.class);
        when(environment.acceptsProfiles(any(Profiles.class))).thenReturn(prod);
        return new PortalMailServiceImpl(mailService, config, environment);
    }

    @Test
    void 本番で初期値localhostのままなら招待を送らず503で止める() {
        MailService mailService = mock(MailService.class);
        PortalMailServiceImpl service = service("localhost", true, mailService);

        assertThatThrownBy(() -> service.sendInvitation(
                "user@example.co.jp", "token", "自社", "取引先", LocalDateTime.now().plusDays(1)))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    BusinessException be = (BusinessException) e;
                    assertThat(be.getCode()).isEqualTo(503);
                    assertThat(be.getMessageKey()).isEqualTo("error.portal.baseDomainNotConfigured");
                });
        verify(mailService, never()).send(any(), any(), any(), any());
    }

    @Test
    void 本番で初期値のままなら再設定と通知も送らない() {
        MailService mailService = mock(MailService.class);
        PortalMailServiceImpl service = service("localhost:8080", true, mailService);

        assertThatThrownBy(() -> service.sendPasswordReset(
                "user@example.co.jp", "token", "自社", "取引先", LocalDateTime.now().plusHours(1)))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.sendNotification(
                "user@example.co.jp", "件名", "本文", "/portal/home"))
                .isInstanceOf(BusinessException.class);
        verify(mailService, never()).send(any(), any(), any(), any());
    }

    @Test
    void 本番で公開hostが設定されていればそのリンクで送る() {
        MailService mailService = mock(MailService.class);
        PortalMailServiceImpl service = service("portal.example.co.jp", true, mailService);

        service.sendInvitation("user@example.co.jp", "token", "自社", "取引先",
                LocalDateTime.now().plusDays(1));

        verify(mailService).send(eq("user@example.co.jp"), any(),
                contains("http://portal.example.co.jp/portal/accept-invitation?token=token"), any());
    }

    @Test
    void 開発環境では初期値のままでも送る() {
        MailService mailService = mock(MailService.class);
        PortalMailServiceImpl service = service("localhost:8080", false, mailService);

        service.sendInvitation("user@example.co.jp", "token", "自社", "取引先",
                LocalDateTime.now().plusDays(1));

        verify(mailService).send(eq("user@example.co.jp"), any(),
                contains("http://localhost:8080/portal/accept-invitation?token=token"), any());
    }

    @Test
    void ループバック表記は初期値として扱う() {
        assertThat(PortalMailServiceImpl.isLocalHost("localhost")).isTrue();
        assertThat(PortalMailServiceImpl.isLocalHost("LOCALHOST:8080")).isTrue();
        assertThat(PortalMailServiceImpl.isLocalHost("127.0.0.1:8080")).isTrue();
        assertThat(PortalMailServiceImpl.isLocalHost("[::1]:8080")).isTrue();
        assertThat(PortalMailServiceImpl.isLocalHost("")).isTrue();
        assertThat(PortalMailServiceImpl.isLocalHost(null)).isTrue();
        assertThat(PortalMailServiceImpl.isLocalHost("portal.example.co.jp")).isFalse();
        assertThat(PortalMailServiceImpl.isLocalHost("portal.example.co.jp:8443")).isFalse();
    }
}
