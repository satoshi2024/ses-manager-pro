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

    /** #1508: 発行後にメニューを外された画面へのリンクは出さない。通知そのものは残す。 */
    @Test
    void 閲覧者が開けない画面へのリンクだけを消す() {
        var menus = mock(com.ses.service.security.MenuAccessService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(notificationService, "menuAccessService", menus);
        when(menus.canCurrentUserOpenPath(any())).thenAnswer(call -> "/my/timesheet".equals(call.getArgument(0)));
        List<NotificationDto> stored = java.util.stream.Stream.of("/quotation?openId=1", "/my/timesheet", "https://example.com/")
                .map(url -> {
                    NotificationDto dto = new NotificationDto();
                    dto.setTitle("題名");
                    dto.setLinkUrl(url);
                    return dto;
                }).toList();
        when(notificationMapper.selectPageForUserByTenant("default", 1L, null, null, 10, 0)).thenReturn(stored);

        List<NotificationDto> result = notificationService.getRecentNotifications(1L);

        assertEquals(java.util.Arrays.asList(null, "/my/timesheet", "https://example.com/"),
                result.stream().map(NotificationDto::getLinkUrl).toList());
    }

    /** #1517: 文書詳細リンク（/document/detail/{id}）は文書自体の閲覧可否も確認し、同一IDの判定は繰り返さない。 */
    @Test
    @SuppressWarnings("unchecked")
    void 文書詳細リンクは閲覧できない文書では消し同一文書IDの判定は1回にする() {
        var menus = mock(com.ses.service.security.MenuAccessService.class);
        var documentService = mock(com.ses.service.DocumentService.class);
        var documentMapper = mock(com.ses.mapper.DocumentMapper.class);
        var docServiceProvider = mock(org.springframework.beans.factory.ObjectProvider.class);
        var docMapperProvider = mock(org.springframework.beans.factory.ObjectProvider.class);
        when(docServiceProvider.getIfAvailable()).thenReturn(documentService);
        when(docMapperProvider.getIfAvailable()).thenReturn(documentMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(notificationService, "menuAccessService", menus);
        org.springframework.test.util.ReflectionTestUtils.setField(notificationService, "documentServiceProvider", docServiceProvider);
        org.springframework.test.util.ReflectionTestUtils.setField(notificationService, "documentMapperProvider", docMapperProvider);
        when(menus.canCurrentUserOpenPath(any())).thenReturn(true);

        com.ses.entity.Document allowedDoc = new com.ses.entity.Document();
        allowedDoc.setId(10L);
        com.ses.entity.Document forbiddenDoc = new com.ses.entity.Document();
        forbiddenDoc.setId(20L);
        when(documentMapper.selectOne(any())).thenReturn(allowedDoc, forbiddenDoc, null);
        doNothing().when(documentService).assertDocumentAccessAllowed(allowedDoc);
        doThrow(com.ses.common.exception.BusinessException.of(403, "error.forbidden"))
                .when(documentService).assertDocumentAccessAllowed(forbiddenDoc);

        List<NotificationDto> stored = java.util.stream.Stream.of(
                        "/document/detail/10", "/document/detail/20", "/document/detail/20", "/document/detail/30")
                .map(url -> {
                    NotificationDto dto = new NotificationDto();
                    dto.setTitle("題名");
                    dto.setLinkUrl(url);
                    return dto;
                }).toList();
        when(notificationMapper.selectPageForUserByTenant("default", 1L, null, null, 10, 0)).thenReturn(stored);

        List<NotificationDto> result = notificationService.getRecentNotifications(1L);

        assertEquals(java.util.Arrays.asList("/document/detail/10", null, null, null),
                result.stream().map(NotificationDto::getLinkUrl).toList());
        verify(documentMapper, times(3)).selectOne(any());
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

    /** #537/#680: 差戻し等の承認通知も申請種別を表示名で出し、管理レポート通知に内部用語を出さない。 */
    @Test
    void 承認の各通知と管理レポート通知は表示名で出る() {
        org.springframework.context.support.ResourceBundleMessageSource messages =
                new org.springframework.context.support.ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        messages.setUseCodeAsDefaultMessage(true);
        org.springframework.test.util.ReflectionTestUtils.setField(notificationService, "messageSource", messages);
        java.util.Locale previous = org.springframework.context.i18n.LocaleContextHolder.getLocale();
        try {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.JAPANESE);
            assertEquals("承認申請 AR-1（経費申請）が差し戻されました（ステップ 1）",
                    recentMessage("[\"notification.msg.APPROVAL_RETURNED.withType\",\"AR-1\",\"1\",\"expense.request\"]"));
            assertEquals("承認申請 AR-1（請求書の取消）が承認されました（ステップ 2）",
                    recentMessage("[\"notification.msg.APPROVAL_APPROVED.withType\",\"AR-1\",\"2\",\"invoice.void\"]"));
            assertEquals("承認申請 AR-1（月次締めの確定）が却下されました（ステップ 1）",
                    recentMessage("[\"notification.msg.APPROVAL_REJECTED.withType\",\"AR-1\",\"1\",\"closing.confirm\"]"));
            assertTrue(recentMessage(
                    "[\"notification.msg.APPROVAL_CONFLICT.withType\",\"AR-1\",\"1\",\"contract.status\"]")
                    .contains("契約のステータス変更"));
            assertTrue(recentMessage(
                    "[\"notification.msg.APPROVAL_STEP_APPROVED.withType\",\"AR-1\",\"1\",\"leave.request\"]")
                    .contains("休暇申請"));
            assertEquals("承認申請 AR-1（見積の提出）のステップ 1がSLA超過しました（期限 2026-12-16T09:00）",
                    recentMessage("[\"notification.msg.APPROVAL_SLA_ESCALATED.withType\",\"AR-1\",\"1\","
                            + "\"2026-12-16T09:00\",\"quotation.submit\"]"));
            // 種別を持たない保存済みの旧通知もそのまま読める
            assertEquals("承認申請 AR-0 が差し戻されました（step 1）",
                    recentMessage("[\"notification.msg.APPROVAL_RETURNED\",\"AR-0\",\"1\"]"));
            // #680: 新しいkey形式も、保存済みの旧文言も、内部用語なしで出る
            assertEquals("月次管理レポートを確認できます（ダウンロード時に再認証が必要です）。",
                    recentMessage("[\"notification.msg.MANAGEMENT_REPORT\"]"));
            assertEquals("月次管理レポートを確認できます（ダウンロード時に再認証が必要です）。",
                    recentMessage("snapshotを確認できます（ダウンロード時に再認証が必要です）。"));
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
            String english = recentMessage(
                    "[\"notification.msg.APPROVAL_RETURNED.withType\",\"AR-1\",\"1\",\"expense.request\"]");
            assertTrue(english.contains("Expense request"), english);
            assertFalse(english.contains("expense.request"), english);
            assertFalse(recentMessage("snapshotを確認できます（ダウンロード時に再認証が必要です）。")
                    .contains("snapshot"));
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
        // #1244: 即時配達はrequest threadで同期実行せず、別threadへ渡す。
        verify(notificationOutboxService).dispatchOneAsync(1L);
        verify(notificationOutboxService, never()).dispatchOne(any());
        verify(webhookNotifier, never()).notify(any(Notification.class));
    }

    @Test
    void 宛先未指定の業務通知は全体配信せず作成しない() {
        // #797: SYSTEM以外の宛先未指定は破棄される（warnログで可視化する）。
        // 呼出側が宛先を解決するのが正で、ここで全体配信へ広げない。
        notificationService.publish("CONTRACT_RENEWAL_DRAFT", "Title", "Msg", "Url", "Key");
        notificationService.publishToUser(null, "CONTRACT_END", "Title", "Msg", "Url", "Key2");
        notificationService.publishToOrganization(null, "INVOICE_OVERDUE", "Title", "Msg",
                "Url", "Key3");

        verify(notificationMapper, never()).insert(any(Notification.class));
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

    /** #734 review: 列幅を超えるtitle/messageは保存直前に切り詰め、呼出元をrollbackさせない。 */
    @Test
    void 列幅を超える通知は代理対を割らずに切り詰めて保存する() {
        String title = "あ".repeat(250);
        // 境界（500字目）に代理対が来る本文。文字数で500字以内、末尾は省略記号。
        String message = "a".repeat(498) + "😀" + "b".repeat(100);

        notificationService.publish("SYSTEM", title, message, "Url", "Key-long");

        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationMapper).insert(captor.capture());
        Notification saved = captor.getValue();
        assertEquals(200, saved.getTitle().codePointCount(0, saved.getTitle().length()));
        assertTrue(saved.getTitle().endsWith("…"));
        assertEquals(500, saved.getMessage().codePointCount(0, saved.getMessage().length()));
        assertTrue(saved.getMessage().endsWith("😀…"), saved.getMessage());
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

    /** #1008: dedupe_keyはNOT NULL・既定値なし。未指定でも保存できる一意キーを生成する。 */
    @Test
    void dedupeキー未指定でも一意キーを生成して保存する() {
        notificationService.publish("SYSTEM", "Title", "Msg", "Url", null);
        notificationService.publish("SYSTEM", "Title", "Msg", "Url", "  ");

        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationMapper, times(2)).insert(captor.capture());
        java.util.List<Notification> saved = captor.getAllValues();
        assertTrue(saved.get(0).getDedupeKey().startsWith("AUTO:"));
        assertTrue(saved.get(1).getDedupeKey().startsWith("AUTO:"));
        assertNotEquals(saved.get(0).getDedupeKey(), saved.get(1).getDedupeKey());
    }

    /** #1008: 列幅200を超えるdedupeキーは宛先suffixを保って切り詰め、insert失敗にしない。 */
    @Test
    void 長いdedupeキーは宛先suffixを保って200字に切り詰める() {
        com.ses.entity.SysUser recipient = new com.ses.entity.SysUser();
        recipient.setId(7L);
        recipient.setTenantId("default");
        when(sysUserMapper.selectByIdAndTenant(7L, "default")).thenReturn(recipient);

        notificationService.publishToUser(7L, "TYPE", "Title", "Msg", "Url", "K".repeat(250));

        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        verify(notificationMapper).insert(captor.capture());
        assertEquals(200, captor.getValue().getDedupeKey().length());
        assertTrue(captor.getValue().getDedupeKey().endsWith("#u7"));
    }
}
