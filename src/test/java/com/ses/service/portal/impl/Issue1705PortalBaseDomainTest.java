package com.ses.service.portal.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.PortalInvitation;
import com.ses.entity.PortalOrganization;
import com.ses.entity.PortalPasswordReset;
import com.ses.entity.PortalUser;
import com.ses.mapper.PortalAccessLogMapper;
import com.ses.mapper.PortalInvitationMapper;
import com.ses.mapper.PortalOrganizationMapper;
import com.ses.mapper.PortalPasswordResetMapper;
import com.ses.mapper.PortalSessionMapper;
import com.ses.mapper.PortalUserMapper;
import com.ses.mapper.PortalUserPermissionMapper;
import com.ses.service.MailService;
import com.ses.service.SystemConfigService;
import com.ses.service.portal.PortalPasswordResetService;
import com.ses.service.portal.PortalSessionService;
import com.ses.service.portal.PortalTermsService;
import com.ses.service.security.DataScopeService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1705: portal.base-domain が初期値 localhost（V104）のまま本番で招待・
 * パスワード再設定・通知リンクを送らない。公開hostが設定されていれば送る。
 * 開発環境（prod以外）では従来どおり送る。招待作成・再送と管理者の再設定送信は
 * 招待・tokenを作り替える前に503で止め、通知は業務を止めずに送らない。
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

    private PortalOrganization activeOrg() {
        PortalOrganization org = new PortalOrganization();
        org.setId(42L);
        org.setStatus("ACTIVE");
        return org;
    }

    private PortalAdminServiceImpl adminService(PortalMailServiceImpl mail,
                                                PortalOrganizationMapper orgMapper,
                                                PortalInvitationMapper invitationMapper) {
        Clock clock = Clock.fixed(Instant.parse("2026-12-31T00:00:00Z"), ZoneId.of("Asia/Tokyo"));
        return new PortalAdminServiceImpl(
                orgMapper, mock(PortalUserMapper.class), invitationMapper,
                mock(PortalUserPermissionMapper.class), mock(PortalAccessLogMapper.class),
                mock(PortalSessionMapper.class), mock(PortalSessionService.class),
                mail, mock(PortalTermsService.class), mock(PortalPasswordResetService.class),
                mock(SystemConfigService.class), mock(DataScopeService.class),
                mock(com.ses.mapper.CustomerMapper.class), mock(com.ses.mapper.BpCompanyMapper.class),
                clock, mock(PortalAccessLogTargetResolver.class), mock(PortalMfaAttemptGuard.class));
    }

    private void assertBaseDomainNotConfigured(Throwable e) {
        BusinessException be = (BusinessException) e;
        assertThat(be.getCode()).isEqualTo(503);
        assertThat(be.getMessageKey()).isEqualTo("error.portal.baseDomainNotConfigured");
    }

    @Test
    void 本番で公開host未設定なら招待作成は503で招待を作らない() {
        MailService mailService = mock(MailService.class);
        PortalOrganizationMapper orgMapper = mock(PortalOrganizationMapper.class);
        PortalInvitationMapper invitationMapper = mock(PortalInvitationMapper.class);
        when(orgMapper.selectById(42L)).thenReturn(activeOrg());
        when(invitationMapper.countActiveInvitation(eq(42L), anyString(), any())).thenReturn(0L);
        PortalAdminServiceImpl admin = adminService(
                service("localhost", true, mailService), orgMapper, invitationMapper);

        assertThatThrownBy(() -> admin.createInvitation(
                42L, "user@example.co.jp", "MEMBER", mock(HttpServletRequest.class)))
                .isInstanceOf(BusinessException.class)
                .satisfies(this::assertBaseDomainNotConfigured);
        verify(invitationMapper, never()).insert(any(PortalInvitation.class));
        verify(mailService, never()).send(any(), any(), any(), any());
    }

    @Test
    void 本番で公開host未設定なら招待再送は503でtokenを変えない() {
        MailService mailService = mock(MailService.class);
        PortalOrganizationMapper orgMapper = mock(PortalOrganizationMapper.class);
        PortalInvitationMapper invitationMapper = mock(PortalInvitationMapper.class);
        PortalInvitation invitation = new PortalInvitation();
        invitation.setId(7L);
        invitation.setPortalOrgId(42L);
        invitation.setEmail("user@example.co.jp");
        invitation.setRole("MEMBER");
        invitation.setTokenHash("old-token-hash");
        when(invitationMapper.selectById(7L)).thenReturn(invitation);
        when(orgMapper.selectById(42L)).thenReturn(activeOrg());
        PortalAdminServiceImpl admin = adminService(
                service("localhost", true, mailService), orgMapper, invitationMapper);

        assertThatThrownBy(() -> admin.resendInvitation(7L))
                .isInstanceOf(BusinessException.class)
                .satisfies(this::assertBaseDomainNotConfigured);
        verify(invitationMapper, never()).rotateTokenIfUnused(eq(7L), anyString(), any());
        assertThat(invitation.getTokenHash()).isEqualTo("old-token-hash");
        verify(mailService, never()).send(any(), any(), any(), any());
    }

    @Test
    void 本番で公開host未設定なら再設定発行は503で旧tokenを失効させない() {
        MailService mailService = mock(MailService.class);
        PortalPasswordResetMapper resetMapper = mock(PortalPasswordResetMapper.class);
        PortalOrganizationMapper orgMapper = mock(PortalOrganizationMapper.class);
        when(orgMapper.selectById(42L)).thenReturn(activeOrg());
        PortalUser user = new PortalUser();
        user.setId(100L);
        user.setPortalOrgId(42L);
        user.setEmail("user@example.co.jp");
        user.setStatus("ACTIVE");
        Clock clock = Clock.fixed(Instant.parse("2026-12-31T00:00:00Z"), ZoneId.of("Asia/Tokyo"));
        PortalPasswordResetServiceImpl resetService = new PortalPasswordResetServiceImpl(
                resetMapper, orgMapper, mock(com.ses.mapper.CustomerMapper.class),
                mock(com.ses.mapper.BpCompanyMapper.class),
                service("localhost", true, mailService), mock(SystemConfigService.class), clock);

        // 管理者送信ではこの503がそのまま画面へ返る。利用者本人の申請では
        // PortalAuthServiceImpl.requestPasswordReset が列挙防止のため握る（従来どおり）。
        assertThatThrownBy(() -> resetService.issueAndSend(user, "ADMIN"))
                .isInstanceOf(BusinessException.class)
                .satisfies(this::assertBaseDomainNotConfigured);
        verify(resetMapper, never()).expireActiveByUser(any(), any());
        verify(resetMapper, never()).insert(any(PortalPasswordReset.class));
        verify(mailService, never()).send(any(), any(), any(), any());
    }

    @Test
    void 本番で公開host未設定でも通知は業務を止めずに送らない() {
        MailService mailService = mock(MailService.class);
        PortalOrganizationMapper orgMapper = mock(PortalOrganizationMapper.class);
        PortalUserMapper userMapper = mock(PortalUserMapper.class);
        MessageSource messages = mock(MessageSource.class);
        when(orgMapper.selectByCustomerId(1L)).thenReturn(activeOrg());
        PortalUser user = new PortalUser();
        user.setPortalOrgId(42L);
        user.setEmail("user@example.co.jp");
        user.setStatus("ACTIVE");
        user.setNotifyEmail(1);
        when(userMapper.selectList(any())).thenReturn(List.of(user));
        when(messages.getMessage(anyString(), any(), any())).thenReturn("件名・本文");
        PortalNotificationServiceImpl notification = new PortalNotificationServiceImpl(
                orgMapper, userMapper, service("localhost", true, mailService), messages);

        assertThatCode(() -> notification.notifyCustomerOrganization(
                1L, "TYPE_A", "k.subject", "k.body", new Object[]{}, "/portal/home"))
                .doesNotThrowAnyException();
        verify(mailService, never()).send(any(), any(), any(), any());
    }
}
