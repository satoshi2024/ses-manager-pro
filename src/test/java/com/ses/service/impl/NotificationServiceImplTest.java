package com.ses.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.dto.notification.NotificationDto;
import com.ses.entity.Notification;
import com.ses.entity.NotificationRead;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.NotificationReadMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.notification.NotificationOutboxService;
import com.ses.service.notification.WebhookNotifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationServiceImplTest {

    @Mock
    private NotificationMapper notificationMapper;

    @Mock
    private NotificationReadMapper notificationReadMapper;

    @Mock
    private UserOrganizationMapper userOrganizationMapper;

    @Mock
    private SysUserMapper sysUserMapper;

    @Mock
    private WebhookNotifier webhookNotifier;

    @Mock
    private NotificationOutboxService notificationOutboxService;

    @InjectMocks
    private NotificationServiceImpl notificationService;

    @org.junit.jupiter.api.BeforeEach
    void injectOptionalOutboxDependency() {
        AccountingTenantContextHolder.setTenantId("default");
        org.springframework.test.util.ReflectionTestUtils.setField(
                notificationService, "notificationOutboxService", notificationOutboxService);
        // R1-P2-03: 注入Clock（単体テストはシステム時計で動作させる）
        org.springframework.test.util.ReflectionTestUtils.setField(
                notificationService, "clock", java.time.Clock.systemDefaultZone());
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 明示tenantでは通知一覧と件数を同じtenant条件で検索する() {
        AccountingTenantContextHolder.setTenantId("tenant-a");
        when(notificationMapper.selectPageForUserByTenant("tenant-a", 1L, null, false, 10, 0))
                .thenReturn(Collections.emptyList());
        when(notificationMapper.countPageForUserByTenant("tenant-a", 1L, null, false)).thenReturn(0L);

        Page<NotificationDto> result = notificationService.pageForUser(1L, 1, 10, null, false);

        assertEquals(0, result.getTotal());
        verify(notificationMapper).selectPageForUserByTenant("tenant-a", 1L, null, false, 10, 0);
        verify(notificationMapper).countPageForUserByTenant("tenant-a", 1L, null, false);
    }

    @Test
    void testGetRecentNotifications() {
        NotificationDto dto = new NotificationDto();
        dto.setId(1L);
        when(notificationMapper.selectPageForUserByTenant("default", 1L, null, null, 10, 0))
                .thenReturn(Collections.singletonList(dto));

        List<NotificationDto> result = notificationService.getRecentNotifications(1L);
        assertEquals(1, result.size());
    }

    /** #537: 承認申請の通知は申請種別コードを閲覧者の言語の表示名で出す（保存済みの通知も表示時に置き換える）。 */
    @Test
    void 承認申請の通知は申請種別コードを表示名で出す() {
        org.springframework.context.support.ResourceBundleMessageSource messages =
                new org.springframework.context.support.ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        org.springframework.test.util.ReflectionTestUtils.setField(notificationService, "messageSource", messages);
        java.util.Locale previous = org.springframework.context.i18n.LocaleContextHolder.getLocale();
        try {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.JAPANESE);
            assertEquals("承認申請 AR-911414（経費申請）が届きました",
                    recentMessage("[\"notification.msg.APPROVAL_REQUESTED\",\"AR-911414\",\"expense.request\"]"));
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
            assertFalse(recentMessage("[\"notification.msg.APPROVAL_REQUESTED\",\"AR-1\",\"attendance.reopen\"]")
                    .contains("attendance.reopen"));
            // 未定義の種別は設定の確認に必要なためコードのまま出す
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.JAPANESE);
            assertEquals("承認申請 AR-2（unknown.type）が届きました",
                    recentMessage("[\"notification.msg.APPROVAL_REQUESTED\",\"AR-2\",\"unknown.type\"]"));
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(previous);
        }
    }

    private String recentMessage(String storedMessage) {
        NotificationDto dto = new NotificationDto();
        dto.setId(1L);
        dto.setMessage(storedMessage);
        when(notificationMapper.selectPageForUserByTenant("default", 1L, null, null, 10, 0))
                .thenReturn(Collections.singletonList(dto));
        return notificationService.getRecentNotifications(1L).get(0).getMessage();
    }

    /** #318: created_atが表示用dateへ整形され、ベル・通知履歴の両経路で日時が出る。 */
    @Test
    void 通知の作成日時が表示用dateへ整形される() {
        NotificationDto recent = new NotificationDto();
        recent.setId(1L);
        recent.setCreatedAt(java.time.LocalDateTime.of(2026, 12, 13, 1, 23, 45));
        when(notificationMapper.selectPageForUserByTenant("default", 1L, null, null, 10, 0))
                .thenReturn(Collections.singletonList(recent));
        assertEquals("2026/12/13 01:23",
                notificationService.getRecentNotifications(1L).get(0).getDate());

        NotificationDto paged = new NotificationDto();
        paged.setId(2L);
        paged.setCreatedAt(java.time.LocalDateTime.of(2026, 1, 2, 3, 4));
        when(notificationMapper.selectPageForUserByTenant("default", 1L, null, false, 10, 0))
                .thenReturn(Collections.singletonList(paged));
        when(notificationMapper.countPageForUserByTenant("default", 1L, null, false)).thenReturn(1L);
        assertEquals("2026/01/02 03:04",
                notificationService.pageForUser(1L, 1, 10, null, false).getRecords().get(0).getDate());

        // created_atが無い行は空のまま（捏造しない）
        NotificationDto noDate = new NotificationDto();
        when(notificationMapper.selectPageForUserByTenant("default", 1L, null, null, 10, 0))
                .thenReturn(Collections.singletonList(noDate));
        assertEquals(null, notificationService.getRecentNotifications(1L).get(0).getDate());
    }

    @Test
    void testPageForUser() {
        NotificationDto dto = new NotificationDto();
        when(notificationMapper.selectPageForUserByTenant("default", 1L, null, false, 10, 0))
                .thenReturn(Collections.singletonList(dto));
        when(notificationMapper.countPageForUserByTenant("default", 1L, null, false)).thenReturn(1L);

        Page<NotificationDto> result = notificationService.pageForUser(1L, 1, 10, null, false);
        assertEquals(1, result.getRecords().size());
        assertEquals(1L, result.getTotal());
    }

    @Test
    void testUnreadCount() {
        when(notificationMapper.countUnreadByTenant("default", 1L)).thenReturn(5L);
        long count = notificationService.unreadCount(1L);
        assertEquals(5L, count);
    }

    @Test
    void testMarkRead_Success() {
        when(notificationMapper.countVisibleByTenant("default", 10L, 1L)).thenReturn(1L);
        notificationService.markRead(10L, 1L);
        verify(notificationReadMapper, times(1)).insert(any(NotificationRead.class));
    }

    @Test
    void testMarkRead_Duplicate() {
        when(notificationMapper.countVisibleByTenant("default", 10L, 1L)).thenReturn(1L);
        doThrow(new DuplicateKeyException("Duplicate")).when(notificationReadMapper).insert(any(NotificationRead.class));
        assertDoesNotThrow(() -> notificationService.markRead(10L, 1L));
    }

    @Test
    void testPublish_Success() {
        when(notificationOutboxService.enqueue(any(Notification.class))).thenReturn(1L);

        notificationService.publish("SYSTEM", "Title", "Msg", "Url", "Key");

        ArgumentCaptor<Notification> notificationCaptor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationMapper, times(1)).insert(notificationCaptor.capture());
        assertEquals("default", notificationCaptor.getValue().getTenantId());
        verify(notificationOutboxService).enqueue(any(Notification.class));
        verify(notificationOutboxService).dispatchOne(1L);
        verify(webhookNotifier, never()).notify(any(Notification.class));
    }

    @Test
    void testPublishToUser_setsRecipientOrganization() {
        com.ses.entity.SysUser recipient = new com.ses.entity.SysUser();
        recipient.setId(7L);
        recipient.setTenantId("default");
        when(sysUserMapper.selectByIdAndTenant(7L, "default")).thenReturn(recipient);
        when(userOrganizationMapper.selectPrimaryOrganizationIdByTenant(
                "default", 7L, java.time.LocalDate.now())).thenReturn(22L);

        notificationService.publishToUser(7L, "TYPE", "Title", "Msg", "Url", "Key");

        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationMapper).insert(captor.capture());
        assertEquals("default", captor.getValue().getTenantId());
        assertEquals(22L, captor.getValue().getOrganizationId());
        assertEquals(7L, captor.getValue().getRecipientUserId());
    }

    @Test
    void testPublish_Duplicate() {
        doThrow(new DuplicateKeyException("Duplicate")).when(notificationMapper).insert(any(Notification.class));
        assertDoesNotThrow(() -> notificationService.publish("SYSTEM", "Title", "Msg", "Url", "Key"));
        verify(webhookNotifier, never()).notify(any(Notification.class));
    }

    @Test
    void testMarkAllRead() {
        // 1回のINSERT..SELECTで完結するため、件数取得や1件ずつのinsertは発生しない
        notificationService.markAllRead(1L);
        verify(notificationMapper, times(1)).markAllReadForUserByTenant("default", 1L);
        verify(notificationReadMapper, never()).insert(any(NotificationRead.class));
    }
}
