package com.ses.service.gl;

import com.ses.mapper.gl.GlEntryMapper;
import com.ses.service.NotificationService;
import com.ses.service.notification.NotificationFallbackPublisher;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1679 整合点検の不一致は、宛先なし通知として破棄されず管理者へ届くこと。
 */
class GlJournalIntegrityNotificationTest {

    private final GlEntryMapper entryMapper = mock(GlEntryMapper.class);
    private final NotificationService notificationService = mock(NotificationService.class);
    private final NotificationFallbackPublisher fallback = mock(NotificationFallbackPublisher.class);
    private final GlJournalIntegrityService service = new GlJournalIntegrityService(
            entryMapper, notificationService, fallback,
            Clock.fixed(Instant.parse("2026-12-31T00:00:00Z"), ZoneId.of("Asia/Tokyo")));

    private void mismatch() {
        when(entryMapper.findUnbalancedEntries(eq("default"), any()))
                .thenReturn(List.of(Map.of(
                        "entryId", 1L, "entryNumber", 1, "legalEntityId", 9101L,
                        "transactionDate", java.sql.Date.valueOf("2026-12-01"),
                        "headerDebit", 100, "headerCredit", 100,
                        "lineDebit", 101, "lineCredit", 100)));
    }

    @Test
    void 不一致は管理者全員へ個別通知する() {
        mismatch();
        when(fallback.activeAdminIds("default")).thenReturn(List.of(11L, 12L));

        service.checkTenant("default", true);

        ArgumentCaptor<String> dedupe = ArgumentCaptor.forClass(String.class);
        verify(notificationService).publishToUser(eq(11L), eq("GL_INTEGRITY_ERROR"),
                anyString(), anyString(), eq("/general-ledger/entries"), dedupe.capture(),
                eq("general-ledger"));
        verify(notificationService).publishToUser(eq(12L), eq("GL_INTEGRITY_ERROR"),
                anyString(), anyString(), eq("/general-ledger/entries"), anyString(),
                eq("general-ledger"));
        // 同じ日の再実行を抑える dedupe キー（日付入り）
        assertThat(dedupe.getValue()).isEqualTo("gl-integrity-default-2026-12-31");
        // 宛先なし publish（破棄される経路）は使わない
        verify(notificationService, never()).publish(anyString(), anyString(), anyString(),
                anyString(), anyString(), anyString());
    }

    @Test
    void 管理者がいなければSYSTEM通知として残す() {
        mismatch();
        when(fallback.activeAdminIds("default")).thenReturn(List.of());

        service.checkTenant("default", true);

        verify(notificationService).publish(eq("SYSTEM"), anyString(), anyString(),
                eq("/general-ledger/entries"), anyString(), eq("general-ledger"));
    }

    @Test
    void 一人への失敗で残りの管理者への通知を止めない() {
        mismatch();
        when(fallback.activeAdminIds("default")).thenReturn(List.of(11L, 12L));
        doThrow(new RuntimeException("boom")).when(notificationService)
                .publishToUser(eq(11L), anyString(), anyString(), anyString(),
                        anyString(), anyString(), anyString());

        service.checkTenant("default", true);

        verify(notificationService).publishToUser(eq(12L), eq("GL_INTEGRITY_ERROR"),
                anyString(), anyString(), anyString(), anyString(), eq("general-ledger"));
    }

    @Test
    void 一致していれば通知しない() {
        when(entryMapper.findUnbalancedEntries(eq("default"), any())).thenReturn(List.of());

        service.checkTenant("default", true);

        verify(notificationService, never()).publishToUser(any(), anyString(), anyString(),
                anyString(), anyString(), anyString(), anyString());
    }
}
