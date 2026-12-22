package com.ses.service;

import com.ses.common.exception.BusinessException;
import com.ses.entity.ExternalAccountReference;
import com.ses.entity.LifecycleCase;
import com.ses.mapper.ExternalAccountReferenceMapper;
import com.ses.mapper.LifecycleCaseMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.provider.ExternalAccountProviderClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static com.ses.service.ExternalAccountRevocationStates.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** U10 / §5.13: transaction内の登録とcommit後送信、法人所有権、generation、履歴を検証する。 */
@ExtendWith(MockitoExtension.class)
class ExternalAccountRevocationOutboxTest {
    @Mock ExternalAccountReferenceMapper references;
    @Mock LifecycleCaseMapper cases;
    @Mock AssetEventService events;
    @Mock SysUserMapper users;
    @Mock NotificationService notifications;
    @Mock ObjectProvider<ExternalAccountRevocationDispatcher> provider;
    @Mock ExternalAccountRevocationDispatcher dispatcher;
    @Mock ExternalAccountProviderClient providerClient;
    ExternalAccountRevocationOutbox outbox;
    final Clock clock = Clock.fixed(Instant.parse("2026-11-14T01:00:00.875Z"), ZoneId.of("Asia/Tokyo"));

    @BeforeEach void setUp() {
        AccountingTenantContextHolder.setTenantId("tenant-a");
        outbox = new ExternalAccountRevocationOutbox(references, cases, events, users, notifications, provider, providerClient, clock);
    }
    @AfterEach void clear() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization();
        AccountingTenantContextHolder.clear();
    }

    @Test void 全法人の行を各法人で登録しcommit後だけdispatcherを呼ぶ() {
        ExternalAccountReference a = row(11L, 1L), b = row(12L, 2L), registered = row(13L, 1L);
        registered.setIdempotencyKey("existing-request");
        when(references.selectUnrevokedForEngineer("tenant-a", 7L)).thenReturn(List.of(a, b, registered));
        when(references.selectByIdForUpdate(11L, "tenant-a", 1L)).thenReturn(a);
        when(references.selectByIdForUpdate(12L, "tenant-a", 2L)).thenReturn(b);
        when(references.selectByIdForUpdate(13L, "tenant-a", 1L)).thenReturn(registered);
        when(references.enqueueRevoke(any(), any(), any(), any(), isNull(), any(), any(), any(), any(), any())).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();
        outbox.enqueueForResignation(resignation(), 9L);
        verifyNoInteractions(dispatcher, provider);
        verify(references).enqueueRevoke(eq(11L), eq("tenant-a"), eq(1L), eq(0), isNull(),
                eq("lifecycle-resign:100:11:g1"), eq(9L), any(), eq(REQUESTED), any());
        verify(references).enqueueRevoke(eq(12L), eq("tenant-a"), eq(2L), eq(0), isNull(),
                eq("lifecycle-resign:100:12:g1"), eq(9L), any(), eq(REQUESTED), any());
        when(provider.getObject()).thenReturn(dispatcher);
        doAnswer(invocation -> {
            assertThat(AccountingTenantContextHolder.requireTenantContext()).isEqualTo("tenant-a");
            return 0;
        }).when(dispatcher).dispatchRegistered(List.of(11L, 12L));
        AccountingTenantContextHolder.setTenantId("tenant-b");
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(dispatcher).dispatchRegistered(List.of(11L, 12L));
        assertThat(AccountingTenantContextHolder.requireTenantContext()).isEqualTo("tenant-b");
        verify(events, times(2)).recordExternalAccountConfirmation(any(), eq("EXTERNAL_ACCOUNT_REVOKE_OUTBOX"),
                any(), eq(REQUESTED), any(), any(), any());
    }


    @Test void providerがnoneでは手動確認待ちとして登録し送信しない() {
        ExternalAccountReference row = row(11L, 1L);
        when(providerClient.manualConfirmationOnly()).thenReturn(true);
        when(references.selectUnrevokedForEngineer("tenant-a", 7L)).thenReturn(List.of(row));
        when(references.selectByIdForUpdate(11L, "tenant-a", 1L)).thenReturn(row);
        when(references.enqueueRevoke(any(), any(), any(), any(), isNull(), any(), any(), any(), any(), any())).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();
        outbox.enqueueForResignation(resignation(), 9L);
        verify(references).enqueueRevoke(eq(11L), eq("tenant-a"), eq(1L), eq(0), isNull(),
                eq("lifecycle-resign:100:11:g1"), eq(9L), any(), eq(MANUAL), isNull());
        verify(events).recordExternalAccountConfirmation(eq(11L), any(), any(), eq(MANUAL), any(), any(), any());
        assertThat(row.getExternalSyncStatus()).isEqualTo(MANUAL);
        assertThat(row.getNextRetryAt()).isNull();
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verifyNoInteractions(dispatcher, provider);
    }

    @Test void rollback時はdispatcherを呼ばない() {
        when(references.selectUnrevokedForEngineer("tenant-a", 7L)).thenReturn(List.of());
        TransactionSynchronizationManager.initSynchronization();
        outbox.enqueueForResignation(resignation(), 9L);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        verifyNoInteractions(dispatcher, provider);
    }

    @Test void 法人不明のアカウントでは登録を拒否する() {
        when(references.selectUnrevokedForEngineer("tenant-a", 7L)).thenReturn(List.of(row(11L, null)));
        assertThatThrownBy(() -> outbox.enqueueForResignation(resignation(), 9L)).isInstanceOf(BusinessException.class);
        verify(references, never()).enqueueRevoke(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test void 別経路で登録済みの要求は上書きしない() {
        ExternalAccountReference row = row(11L, 1L);
        row.setIdempotencyKey("existing-request");
        when(references.selectUnrevokedForEngineer("tenant-a", 7L)).thenReturn(List.of(row));
        when(references.selectByIdForUpdate(11L, "tenant-a", 1L)).thenReturn(row);
        outbox.enqueueForResignation(resignation(), 9L);
        verify(references, never()).enqueueRevoke(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test void 再入社があれば事後登録を自動失効しない() {
        ExternalAccountReference row = row(11L, 1L);
        when(cases.selectLatestCompletedResignationWithoutReentry("tenant-a", 7L)).thenReturn(null);
        outbox.enqueueLateRegistration(row, 9L);
        verifyNoInteractions(references, events, notifications);
    }

    @Test void 退社後の事後登録は同じ案件で登録する() {
        ExternalAccountReference row = row(11L, 1L);
        when(cases.selectLatestCompletedResignationWithoutReentry("tenant-a", 7L)).thenReturn(resignation());
        when(references.enqueueRevoke(any(), any(), any(), any(), isNull(), any(), any(), any(), any(), any())).thenReturn(1);
        outbox.enqueueLateRegistration(row, 9L);
        verify(references).enqueueRevoke(eq(11L), eq("tenant-a"), eq(1L), eq(0), isNull(),
                eq("lifecycle-resign:100:11:g1"), eq(9L), any(), eq(REQUESTED), any());
    }

    @Test void 結果不明からの再要求は旧keyを残してgenerationを増やす() {
        ExternalAccountReference row = row(11L, 1L);
        row.setStatus("UNKNOWN"); row.setIdempotencyKey("lifecycle-resign:100:11:g1"); row.setExternalSyncStatus(UNKNOWN);
        when(references.selectByIdForUpdate(11L, "tenant-a", 1L)).thenReturn(row);
        when(references.enqueueRevoke(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        outbox.reRequestUnknown(11L, "tenant-a", 1L, 9L);
        verify(references).enqueueRevoke(eq(11L), eq("tenant-a"), eq(1L), eq(0),
                eq("lifecycle-resign:100:11:g1"), eq("lifecycle-resign:100:11:g2"), eq(9L), any(), eq(REQUESTED), any());
        verify(events).recordExternalAccountConfirmation(eq(11L), any(), eq(UNKNOWN), eq(REQUESTED), any(), any(), any());
    }

    @Test void 非冪等providerのlease切れは再送可能状態へ戻さない() {
        ExternalAccountReference row = row(11L, 1L);
        row.setIdempotencyKey("lifecycle-resign:100:11:g1"); row.setExternalSyncStatus(SENDING);
        row.setNextRetryAt(LocalDateTime.now(clock).minusSeconds(1));
        when(references.transitionOutbox(any(), any(), any(), any(), any(), any(), any(), any(), anyInt(), any(), any())).thenReturn(1);
        outbox.recoverExpiredLease(row, false);
        verify(references).transitionOutbox(eq(11L), eq("tenant-a"), eq(1L), eq(0), any(), eq(SENDING),
                eq(UNKNOWN), eq("UNKNOWN"), eq(0), any(), eq("PROVIDER_REVOKE_OUTCOME_UNKNOWN"));
    }

    @Test void 登録CAS失敗なら履歴やcommit後送信を追加しない() {
        ExternalAccountReference row = row(11L, 1L);
        when(references.selectUnrevokedForEngineer("tenant-a", 7L)).thenReturn(List.of(row));
        when(references.selectByIdForUpdate(11L, "tenant-a", 1L)).thenReturn(row);
        assertThatThrownBy(() -> outbox.enqueueForResignation(resignation(), 9L)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(events, provider);
    }

    @Test void 人間の要求はHUMANで記録しkey列にも原文を残さない() {
        ExternalAccountReference row = row(11L, 1L);
        when(references.selectByIdForUpdate(11L, "tenant-a", 1L)).thenReturn(row);
        when(references.enqueueRevoke(any(), any(), any(), any(), isNull(), any(), any(), any(), any(), any())).thenReturn(1);
        outbox.request(11L, "tenant-a", 1L, "private-idempotency-text", 9L);
        var actor = org.mockito.ArgumentCaptor.forClass(com.ses.common.audit.ActorAttribution.class);
        verify(events).recordExternalAccountConfirmation(eq(11L), any(), any(), eq(REQUESTED), actor.capture(), any(), any());
        assertThat(actor.getValue().actorType()).isEqualTo(com.ses.common.audit.ActorType.HUMAN);
        assertThat(actor.getValue().humanUserId()).isEqualTo(9L);
        assertThat(actor.getValue().idempotencyKey()).matches("[0-9a-f]{64}").doesNotContain("private");
    }

    @Test void 失敗通知のJSONには共通マスクだけを含み毎回の再試行では通知しない() {
        ExternalAccountReference row = row(11L, 1L);
        row.setAccountIdentifier("private-person@example.invalid");
        row.setExternalSyncStatus(SENDING); row.setIdempotencyKey("lifecycle-resign:100:11:g1");
        when(references.transitionOutbox(any(), any(), any(), any(), any(), any(), any(), any(), anyInt(), any(), any())).thenReturn(1);
        when(references.selectByIdAndScope(11L, "tenant-a", 1L)).thenReturn(row);
        com.ses.entity.SysUser admin = new com.ses.entity.SysUser(); admin.setId(90L);
        when(users.selectActiveByRoleAndTenant("管理者", "tenant-a")).thenReturn(List.of(admin));
        outbox.finish(row, false);
        var message = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(notifications).publishToUser(eq(90L), eq("EXTERNAL_ACCOUNT_REVOKE_ALERT"), any(), message.capture(),
                eq("/asset/accounts?accountId=" + row.getId()), any(), eq("asset-management"));
        assertThat(message.getValue()).startsWith("[\"notification.msg.REVOCATION_SEND_FAILED\"")
                .contains("pr***@example.invalid").doesNotContain("private-person");
        clearInvocations(notifications);
        row.setRetryCount(1);
        outbox.finish(row, false);
        verifyNoInteractions(notifications);
    }

    private ExternalAccountReference row(Long id, Long legal) {
        ExternalAccountReference row = ExternalAccountReference.builder().tenantId("tenant-a").legalEntityId(legal)
                .assigneeType("ENGINEER").assigneeId(7L).status("ACTIVE").version(0).externalSyncStatus("NONE").build();
        row.setId(id); return row;
    }
    private LifecycleCase resignation() {
        LifecycleCase result = LifecycleCase.builder().tenantId("tenant-a").engineerId(7L).lifecycleType("RESIGNATION").build();
        result.setId(100L); return result;
    }
}
