package com.ses.service.impl;

import com.ses.common.constant.NotificationLinks;
import com.ses.dto.notification.NotificationDto;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.NotificationReadMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.notification.WebhookNotifier;
import com.ses.service.security.SecondFactorAccess;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Clock;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1006: 「自分の安全の設定」（/security/settings）を開けない閲覧者には、その遷移先を返さない。
 * 判定は画面（{@code SecuritySettingsPageController}）と同じ {@link SecondFactorAccess#mayUseTotp}。
 */
class NotificationSecuritySettingsLinkTest {

    private static final long USER_ID = 5L;

    private final NotificationMapper notificationMapper = mock(NotificationMapper.class);
    private final SecondFactorAccess secondFactorAccess = mock(SecondFactorAccess.class);
    private NotificationServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new NotificationServiceImpl(notificationMapper, mock(NotificationReadMapper.class),
                mock(WebhookNotifier.class), new StaticMessageSource(), mock(UserOrganizationMapper.class),
                mock(SysUserMapper.class), Clock.systemDefaultZone());
        ReflectionTestUtils.setField(service, "secondFactorAccess", secondFactorAccess);
        AccountingTenantContextHolder.setTenantId("default");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "it.admin2", "n/a", AuthorityUtils.createAuthorityList("ROLE_管理者")));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        when(notificationMapper.selectPageForUserByTenant(any(), eq(USER_ID), any(), any(), anyInt(), anyInt()))
                .thenAnswer(invocation -> List.of(
                        notification(NotificationLinks.SECURITY_SETTINGS), notification(NotificationLinks.USER_LIST)));
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void 開けない本人には遷移先を返さず利用者管理への補完もしない() {
        when(secondFactorAccess.mayUseTotp(any(), any())).thenReturn(false);

        assertThat(recentLinks()).containsExactly(null, NotificationLinks.USER_LIST);
        assertThat(pageLinks()).containsExactly(null, NotificationLinks.USER_LIST);
    }

    @Test
    void 開ける本人には自分の安全の設定への遷移先を返す() {
        when(secondFactorAccess.mayUseTotp(any(), any())).thenReturn(true);

        assertThat(recentLinks()).containsExactly(NotificationLinks.SECURITY_SETTINGS, NotificationLinks.USER_LIST);
        assertThat(pageLinks()).containsExactly(NotificationLinks.SECURITY_SETTINGS, NotificationLinks.USER_LIST);
    }

    @Test
    void 判定できない時は遷移先を返さない() {
        ReflectionTestUtils.setField(service, "secondFactorAccess", null);

        assertThat(recentLinks()).containsExactly(null, NotificationLinks.USER_LIST);
    }

    private List<String> recentLinks() {
        return service.getRecentNotifications(USER_ID).stream().map(NotificationDto::getLinkUrl).toList();
    }

    private List<String> pageLinks() {
        return service.pageForUser(USER_ID, 1, 10, null, null).getRecords().stream()
                .map(NotificationDto::getLinkUrl).toList();
    }

    private static NotificationDto notification(String linkUrl) {
        return NotificationDto.builder().type("ACCOUNT_SECURITY").message("m").linkUrl(linkUrl).build();
    }
}
