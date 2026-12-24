package com.ses.service.notification;

import com.ses.entity.Notification;
import com.ses.entity.NotificationOutbox;
import com.ses.mapper.NotificationOutboxMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** outbox enqueueの冪等性とschedulerからworkerを分離して呼ぶ契約を検証する。 */
@ExtendWith(MockitoExtension.class)
class NotificationOutboxServiceTest {

    @Mock
    private NotificationOutboxMapper outboxMapper;

    @Mock
    private NotificationOutboxDispatcher dispatcher;

    private NotificationOutboxService service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        service = new NotificationOutboxService(outboxMapper, dispatcher);
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void enqueue_通知内容とdedupeを保存してIDを返す() {
        doAnswer(invocation -> {
            NotificationOutbox row = invocation.getArgument(0);
            row.setId(31L);
            return 1;
        }).when(outboxMapper).insert(any(NotificationOutbox.class));

        Long id = service.enqueue(notification());

        assertEquals(31L, id);
        ArgumentCaptor<NotificationOutbox> captor = ArgumentCaptor.forClass(NotificationOutbox.class);
        verify(outboxMapper).insert(captor.capture());
        assertEquals("approval-requested:9:round:2:step:1#u11", captor.getValue().getDedupeKey());
        assertEquals("PENDING", captor.getValue().getStatus());
        assertEquals(0, captor.getValue().getAttemptCount());
        assertEquals(11L, captor.getValue().getRecipientUserId());
    }

    @Test
    void enqueue_同一dedupeの重複は既存行へ収束する() {
        doThrow(new DuplicateKeyException("duplicate"))
                .when(outboxMapper).insert(any(NotificationOutbox.class));

        assertNull(service.enqueue(notification()));
    }

    @Test
    void enqueue_通知またはdedupeが無い場合は保存しない() {
        assertNull(service.enqueue(null));
        Notification notification = notification();
        notification.setDedupeKey(null);
        assertNull(service.enqueue(notification));
    }

    @Test
    void dispatchOneは独立workerへ委譲する() {
        when(dispatcher.dispatchOne(31L)).thenReturn(true);

        assertEquals(true, service.dispatchOne(31L));

        verify(dispatcher).dispatchOne(31L);
    }

    /** #1244: 即時配達は呼び出し元threadで実行せず、executorへ渡してtenantを引き継ぐ。 */
    @Test
    void dispatchOneAsyncは別threadへ渡しtenantを引き継ぐ() {
        java.util.List<Runnable> submitted = new java.util.ArrayList<>();
        NotificationOutboxService asyncService =
                new NotificationOutboxService(outboxMapper, dispatcher, submitted::add);

        asyncService.dispatchOneAsync(31L);

        // 投入しただけでは配達しない（request threadは接続をすぐ返せる）。
        assertEquals(1, submitted.size());
        org.mockito.Mockito.verifyNoInteractions(dispatcher);

        // worker thread相当: tenant文脈が無い状態で実行しても、投入時のtenantで配達する。
        AccountingTenantContextHolder.clear();
        java.util.concurrent.atomic.AtomicReference<String> tenantInWorker =
                new java.util.concurrent.atomic.AtomicReference<>();
        when(dispatcher.dispatchOne(31L)).thenAnswer(invocation -> {
            tenantInWorker.set(AccountingTenantContextHolder.requireTenantContext());
            return true;
        });
        submitted.get(0).run();

        assertEquals("default", tenantInWorker.get());
        verify(dispatcher).dispatchOne(31L);
    }

    /** #1244: queue満杯でも呼び出し元で実行せず、定時配達に任せて例外も出さない。 */
    @Test
    void dispatchOneAsyncは投入失敗時に呼び出し元で実行しない() {
        NotificationOutboxService rejectingService = new NotificationOutboxService(outboxMapper, dispatcher,
                task -> {
                    throw new java.util.concurrent.RejectedExecutionException("queue full");
                });

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> rejectingService.dispatchOneAsync(31L));
        org.mockito.Mockito.verifyNoInteractions(dispatcher);
    }

    /** #1244: executorが無い構成でも同期配達へ戻らず、定時配達に任せる。 */
    @Test
    void dispatchOneAsyncはexecutor無しでは同期配達しない() {
        service.dispatchOneAsync(31L);

        org.mockito.Mockito.verifyNoInteractions(dispatcher);
    }

    @Test
    void dispatchDueは上限を正規化し各行をworkerへ渡す() {
        NotificationOutbox first = NotificationOutbox.builder().id(31L).build();
        NotificationOutbox second = NotificationOutbox.builder().id(32L).build();
        when(outboxMapper.selectDue("default", 100)).thenReturn(List.of(first, second));
        when(dispatcher.dispatchOne(31L)).thenReturn(true);
        when(dispatcher.dispatchOne(32L)).thenReturn(false);

        assertEquals(1, service.dispatchDue(999));

        verify(dispatcher).recoverStaleRows();
        verify(outboxMapper).selectDue("default", 100);
        verify(dispatcher).dispatchOne(31L);
        verify(dispatcher).dispatchOne(32L);
    }

    @Test
    void enqueue_他tenantの通知はfailClosedする() {
        Notification notification = notification();
        notification.setTenantId("tenant-b");

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> service.enqueue(notification));
    }

    @Test
    void enqueue_tenant未設定の通知はfailClosedする() {
        Notification notification = notification();
        notification.setTenantId(null);

        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> service.enqueue(notification));
    }

    @Test
    void dispatchDueはtenant無しではfailClosedする() {
        AccountingTenantContextHolder.clear();

        org.junit.jupiter.api.Assertions.assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.dispatchDue(10));
    }

    private Notification notification() {
        Notification notification = new Notification();
        notification.setId(9L);
        notification.setTenantId("default");
        notification.setType("APPROVAL_REQUESTED");
        notification.setTitle("承認申請");
        notification.setMessage("本文");
        notification.setLinkUrl("/approval/inbox");
        notification.setMenuKey("approval");
        notification.setRecipientUserId(11L);
        notification.setOrganizationId(13L);
        notification.setDedupeKey("approval-requested:9:round:2:step:1#u11");
        notification.setCreatedAt(LocalDateTime.now());
        return notification;
    }
}
