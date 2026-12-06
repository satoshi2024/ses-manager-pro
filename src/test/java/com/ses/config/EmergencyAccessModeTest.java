package com.ses.config;

import com.ses.entity.BreakGlassIncident;
import com.ses.entity.SysUser;
import com.ses.mapper.BreakGlassIncidentMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserMfaMapper;
import com.ses.service.AuditLogService;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecurityNotifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ENT-AUTH-F1 裁定6・F1b P2-1・P2-2・P3-2・P3-3: 配備の設定による緊急の入口。 */
class EmergencyAccessModeTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final String KEY = EmergencyAccessMode.INCIDENT_KEY_PREFIX + "SEC-2026-12";

    private final MockEnvironment environment = new MockEnvironment();
    private final Clock clock = Clock.fixed(NOW, ZoneId.of("Asia/Tokyo"));
    private final SysUserMapper users = mock(SysUserMapper.class);
    private final BreakGlassIncidentMapper incidents = mock(BreakGlassIncidentMapper.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final SecurityNotifier notifier = mock(SecurityNotifier.class);
    private final ProductionBootstrapMode bootstrap = mock(ProductionBootstrapMode.class);
    private final UserMfaMapper mfa = mock(UserMfaMapper.class);
    private final PersistentSessionService sessions = mock(PersistentSessionService.class);
    private final OidcSecurityProperties oidc = new OidcSecurityProperties();
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);

    @BeforeEach
    void setUp() {
        environment.setActiveProfiles("prod");
        oidc.setBreakGlassUsernames(Set.of("emergency-01"));
        oidc.setTenantId("default");
        SysUser account = new SysUser();
        account.setId(9L);
        account.setUsername("emergency-01");
        account.setRole("管理者");
        account.setStatus(1);
        account.setTenantId("default");
        when(users.selectByUsername("emergency-01")).thenReturn(account);
        when(incidents.insert(any(BreakGlassIncident.class))).thenReturn(1);
        when(incidents.selectActiveEmergency("default")).thenReturn(List.of());
        when(mfa.countEnrolled("default", 9L)).thenReturn(1);
        when(transactions.getTransaction(any())).thenAnswer(call -> new org.springframework.transaction.support.SimpleTransactionStatus());
    }

    @Test
    void 設定が無く開いたままの入口も無ければ何もしない() {
        EmergencyAccessMode mode = mode();
        assertThatCode(mode::validateAtStartup).doesNotThrowAnyException();
        mode.openWhenReady();
        verify(incidents, never()).insert(any(BreakGlassIncident.class));
        verify(audit, never()).recordRequired(any(), anyString(), anyString(), anyInt(), anyString(), anyBoolean());
        verify(sessions, never()).revokeAllForUser(anyLong(), anyString());
    }

    @Test
    void 片方だけと形の誤りと期限切れと4時間より先と日本時間でない期限とbootstrapと同時は起動を拒む() {
        expectRefused(null, "SEC-1", "そろえて");
        expectRefused("2026-12-01T10:00:00+09:00", null, "そろえて");
        expectRefused("2026-12-01T10:00:00+09:00", "ab", "3〜54");
        expectRefused("2026-12-01T10:00:00+09:00", "SEC 1", "3〜54");
        expectRefused("2026-12-01T08:59:00+09:00", "SEC-1", "既に過ぎて");
        expectRefused("2026-12-01T13:00:01+09:00", "SEC-1", "4時間以内");
        expectRefused("2026-12-01T02:00:00Z", "SEC-1", "+09:00");
        expectRefused("2026-12-01 10:00", "SEC-1", "日本時間の日時");
        when(bootstrap.isRequested()).thenReturn(true);
        expectRefused("2026-12-01T10:00:00+09:00", "SEC-1", "bootstrap");
    }

    /** P2-1: incident の key は 64 文字の列。接頭辞の 10 文字を除いた 54 文字まで受け、55 文字は起動を拒む（DB で初めて失敗しない）。 */
    @Test
    void ticketは54文字まで受け55文字は起動を拒む() {
        String longest = "T".repeat(EmergencyAccessMode.MAX_TICKET_LENGTH);
        configure("2026-12-01T12:30:00+09:00", longest);
        EmergencyAccessMode mode = mode();
        mode.validateAtStartup();
        mode.openWhenReady();
        ArgumentCaptor<BreakGlassIncident> created = ArgumentCaptor.forClass(BreakGlassIncident.class);
        verify(incidents).insert(created.capture());
        assertThat(created.getValue().getIncidentKey()).hasSize(64);
        expectRefused("2026-12-01T12:30:00+09:00", longest + "T", "3〜54");
    }

    @Test
    void prod以外では値を見ず入口も閉じない() {
        environment.setActiveProfiles("test");
        configure("2026-12-01T08:00:00+09:00", "x");
        EmergencyAccessMode mode = mode();
        assertThatCode(mode::validateAtStartup).doesNotThrowAnyException();
        mode.openWhenReady();
        verify(incidents, never()).insert(any(BreakGlassIncident.class));
        verify(incidents, never()).selectActiveEmergency(anyString());
    }

    @Test
    void 必須の監査を書いてから緊急の口座の最小の範囲のincidentを期限まで作り全管理者へ知らせる() {
        configure("2026-12-01T12:30:00+09:00", "SEC-2026-12");
        EmergencyAccessMode mode = mode();
        mode.validateAtStartup();
        mode.openWhenReady();
        InOrder order = inOrder(audit, incidents, notifier);
        order.verify(audit).recordRequired(isNull(), eq("SECURITY"), contains("ticket=SEC-2026-12"),
                eq(200), eq(EmergencyAccessMode.AUDIT_CODE), eq(true));
        ArgumentCaptor<BreakGlassIncident> created = ArgumentCaptor.forClass(BreakGlassIncident.class);
        order.verify(incidents).insert(created.capture());
        order.verify(notifier).emergencyAccessOpened("SEC-2026-12", LocalDateTime.of(2026, 12, 1, 12, 30));
        BreakGlassIncident incident = created.getValue();
        assertThat(incident.getIncidentKey()).isEqualTo(KEY);
        assertThat(incident.getStatus()).isEqualTo("ACTIVE");
        assertThat(incident.getRequestedBy()).isEqualTo(9L);
        assertThat(incident.getApprovedBy1()).isNull();
        assertThat(incident.getEnabledUntil()).isEqualTo(LocalDateTime.of(2026, 12, 1, 12, 30));
        assertThat(Set.of(incident.getAllowedActions().split(","))).isEqualTo(EmergencyAccessMode.ALLOWED_ACTIONS)
                .noneMatch(action -> action.startsWith("privacy.") || action.startsWith("feature-enablement.")
                        || action.equals("user.delete") || action.startsWith("system-config."));
    }

    /** P3-2: 緊急の口座が認証アプリを登録していなければ、開かず（監査も incident も作らず）起動を拒む。直し方を文に出す。 */
    @Test
    void 緊急の口座が認証アプリを登録していなければ開かずに起動を拒む() {
        configure("2026-12-01T12:30:00+09:00", "SEC-2026-12");
        when(mfa.countEnrolled("default", 9L)).thenReturn(0);
        EmergencyAccessMode mode = mode();
        mode.validateAtStartup();
        assertThatThrownBy(mode::openWhenReady).hasMessageContaining("認証アプリを登録していない")
                .hasMessageContaining("EMERGENCY_ACCESS_EXPIRES_AT と EMERGENCY_ACCESS_TICKET を外して起動");
        verify(audit, never()).recordRequired(any(), anyString(), anyString(), anyInt(), anyString(), anyBoolean());
        verify(incidents, never()).insert(any(BreakGlassIncident.class));
    }

    /** F1c P3-b: 緊急の口座の tenant が設定の tenant と違えば開かない（閉じる時は設定の tenant で探すため）。 */
    @Test
    void 緊急の口座のtenantが設定のtenantと違えば開かずに起動を拒む() {
        configure("2026-12-01T12:30:00+09:00", "SEC-2026-12");
        oidc.setTenantId("tenant-b");
        when(incidents.selectActiveEmergency("tenant-b")).thenReturn(List.of());
        EmergencyAccessMode mode = mode();
        mode.validateAtStartup();
        assertThatThrownBy(mode::openWhenReady).hasMessageContaining("tenant");
        verify(audit, never()).recordRequired(any(), anyString(), anyString(), anyInt(), anyString(), anyBoolean());
        verify(incidents, never()).insert(any(BreakGlassIncident.class));
    }

    @Test
    void 同じticketは1回だけで再起動しても作り直さず延ばさず閉じていれば起動を拒む() {
        configure("2026-12-01T12:30:00+09:00", "SEC-2026-12");
        BreakGlassIncident existing = incident(5L, KEY, "ACTIVE", LocalDateTime.of(2026, 12, 1, 10, 0));
        when(incidents.selectByKey("default", KEY)).thenReturn(existing);
        when(incidents.selectActiveEmergency("default")).thenReturn(List.of(existing));
        EmergencyAccessMode mode = mode();
        mode.validateAtStartup();
        mode.openWhenReady();
        verify(incidents, never()).insert(any(BreakGlassIncident.class));
        verify(incidents, never()).closeEmergency(anyString(), anyLong(), any());
        verify(audit, never()).recordRequired(any(), anyString(), anyString(), anyInt(), anyString(), anyBoolean());
        assertThat(existing.getEnabledUntil()).isEqualTo(LocalDateTime.of(2026, 12, 1, 10, 0));

        existing.setStatus("CLOSED");
        when(incidents.selectActiveEmergency("default")).thenReturn(List.of());
        assertThatThrownBy(mode::openWhenReady).hasMessageContaining("既に閉じています");
    }

    /**
     * P2-2: 設定を外して再起動すると、開いたままの緊急の入口を期限の前に閉じる（必須の監査 → 閉じる → 緊急の口座の永続 session を失効 →
     * 知らせる）。設定の ticket を替えた時は、前の ticket の入口だけを閉じる。並んだ起動の片方が先に閉じていれば何もしない。
     */
    @Test
    void 設定を外して再起動すると開いたままの入口を閉じ緊急の口座のsessionを失効させ知らせる() {
        BreakGlassIncident open = incident(5L, KEY, "ACTIVE", LocalDateTime.of(2026, 12, 1, 12, 0));
        when(incidents.selectActiveEmergency("default")).thenReturn(List.of(open));
        when(incidents.closeEmergency(eq("default"), eq(5L), any())).thenReturn(1);
        EmergencyAccessMode mode = mode();
        mode.validateAtStartup();
        mode.openWhenReady();
        InOrder order = inOrder(audit, incidents, sessions, notifier);
        order.verify(audit).recordRequired(isNull(), eq("SECURITY"), contains("ticket=SEC-2026-12&closed=restart"), eq(200),
                eq(EmergencyAccessMode.CLOSE_AUDIT_CODE), eq(true));
        order.verify(incidents).closeEmergency("default", 5L, LocalDateTime.of(2026, 12, 1, 9, 0));
        order.verify(sessions).revokeAllForUser(9L, EmergencyAccessMode.REVOKE_REASON);
        order.verify(notifier).emergencyAccessClosed("SEC-2026-12");
        verify(incidents, never()).insert(any(BreakGlassIncident.class));

        // 新しい ticket で開く時は、前の ticket の入口だけを閉じる
        org.mockito.Mockito.clearInvocations(audit, incidents, sessions, notifier);
        BreakGlassIncident previous = incident(6L, EmergencyAccessMode.INCIDENT_KEY_PREFIX + "OLD-1", "ACTIVE",
                LocalDateTime.of(2026, 12, 1, 11, 0));
        when(incidents.selectActiveEmergency("default")).thenReturn(List.of(previous));
        when(incidents.closeEmergency(eq("default"), eq(6L), any())).thenReturn(1);
        configure("2026-12-01T12:30:00+09:00", "SEC-2026-12");
        EmergencyAccessMode reopened = mode();
        reopened.validateAtStartup();
        reopened.openWhenReady();
        verify(incidents).closeEmergency(eq("default"), eq(6L), any());
        verify(notifier).emergencyAccessClosed("OLD-1");
        verify(incidents).insert(any(BreakGlassIncident.class));

        // 並んだ起動の片方が先に閉じた: 失効も通知もしない（transaction を戻す）
        org.mockito.Mockito.clearInvocations(audit, incidents, sessions, notifier);
        MockEnvironment withoutSettings = new MockEnvironment();
        withoutSettings.setActiveProfiles("prod");
        when(incidents.selectActiveEmergency("default")).thenReturn(List.of(open));
        when(incidents.closeEmergency(eq("default"), eq(5L), any())).thenReturn(0);
        EmergencyAccessMode raced = mode(withoutSettings);
        raced.validateAtStartup();
        raced.openWhenReady();
        verify(sessions, never()).revokeAllForUser(anyLong(), anyString());
        verify(notifier, never()).emergencyAccessClosed(anyString());
    }

    @Test
    void 閉じる時の必須の監査を書けなければ起動しない() {
        when(incidents.selectActiveEmergency("default")).thenReturn(List.of(incident(5L, KEY, "ACTIVE",
                LocalDateTime.of(2026, 12, 1, 12, 0))));
        doThrow(new IllegalStateException("audit")).when(audit).recordRequired(any(), anyString(), anyString(), anyInt(),
                anyString(), anyBoolean());
        EmergencyAccessMode mode = mode();
        mode.validateAtStartup();
        assertThatThrownBy(mode::openWhenReady).hasMessageContaining("閉じられない");
        verify(incidents, never()).closeEmergency(anyString(), anyLong(), any());
    }

    @Test
    void 同時の起動は一意のkeyで1つになり監査を書けなければ起動しない() {
        configure("2026-12-01T12:30:00+09:00", "SEC-2026-12");
        BreakGlassIncident other = incident(7L, KEY, "ACTIVE", LocalDateTime.of(2026, 12, 1, 12, 30));
        when(incidents.insert(any(BreakGlassIncident.class))).thenThrow(new DuplicateKeyException("uk_break_glass_incident_key"));
        when(incidents.selectByKey("default", KEY)).thenReturn(null, other);
        EmergencyAccessMode mode = mode();
        mode.validateAtStartup();
        assertThatCode(mode::openWhenReady).doesNotThrowAnyException();

        when(incidents.selectByKey("default", KEY)).thenReturn(null);
        doThrow(new IllegalStateException("audit")).when(audit).recordRequired(any(), anyString(), anyString(), anyInt(),
                anyString(), anyBoolean());
        assertThatThrownBy(mode::openWhenReady).hasMessageContaining("必須の監査");
    }

    private static BreakGlassIncident incident(Long id, String key, String status, LocalDateTime until) {
        BreakGlassIncident incident = new BreakGlassIncident();
        incident.setId(id);
        incident.setTenantId("default");
        incident.setIncidentKey(key);
        incident.setStatus(status);
        incident.setRequestedBy(9L);
        incident.setEnabledUntil(until);
        return incident;
    }

    private void expectRefused(String expiresAt, String ticket, String message) {
        MockEnvironment fresh = new MockEnvironment();
        fresh.setActiveProfiles("prod");
        if (expiresAt != null) {
            fresh.setProperty(EmergencyAccessMode.EXPIRES_AT_PROPERTY, expiresAt);
        }
        if (ticket != null) {
            fresh.setProperty(EmergencyAccessMode.TICKET_PROPERTY, ticket);
        }
        assertThatThrownBy(() -> mode(fresh).validateAtStartup()).as("%s %s", expiresAt, ticket)
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(message);
    }

    private void configure(String expiresAt, String ticket) {
        environment.setProperty(EmergencyAccessMode.EXPIRES_AT_PROPERTY, expiresAt);
        environment.setProperty(EmergencyAccessMode.TICKET_PROPERTY, ticket);
    }

    private EmergencyAccessMode mode() {
        return mode(environment);
    }

    private EmergencyAccessMode mode(MockEnvironment env) {
        return new EmergencyAccessMode(env, clock, provider(oidc), provider(users), provider(incidents), provider(audit),
                provider(notifier), provider(transactions), provider(bootstrap), provider(mfa),
                provider(sessions));
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        when(provider.getObject()).thenReturn(value);
        return provider;
    }
}
