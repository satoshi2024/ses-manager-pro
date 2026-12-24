package com.ses.service.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.AdministratorConditionCheck;
import com.ses.config.AdministratorConditionCheck.Condition;
import com.ses.config.AdministratorStartupConditions;
import com.ses.config.OidcSecurityProperties;
import com.ses.dto.security.MfaResetImpactResponse;
import com.ses.entity.AuditLog;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AuditLogService;
import com.ses.service.NotificationService;
import com.ses.service.notification.NotificationMessageText;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** ENT-AUTH-D D4: 管理者による認証アプリの登録の解除。理由の必須監査・本人と全管理者への通知・起動時検査への影響の表示。 */
class AdministratorMfaResetServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-29T01:00:00Z");

    private final MfaService mfaService = mock(MfaService.class);
    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final NotificationService notificationService = mock(NotificationService.class);
    private final AdministratorStartupConditions conditions = mock(AdministratorStartupConditions.class);
    private final UserActivationService activations = mock(UserActivationService.class);
    private final LoginThrottle loginThrottle = mock(LoginThrottle.class);
    private final OidcSecurityProperties oidcProperties = new OidcSecurityProperties();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private AdministratorMfaResetService service;
    private ResourceBundleMessageSource messages;

    @BeforeEach
    void setUp() {
        oidcProperties.setTenantId("default");
        oidcProperties.setBreakGlassUsernames(Set.of("bg-1", "bg-2"));
        messages = new ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        SecurityNotifier notifier = new SecurityNotifier(provider(notificationService),
                provider((PlatformTransactionManager) null), sysUserMapper, oidcProperties, messages, null);
        service = new AdministratorMfaResetService(mfaService, sysUserMapper, oidcProperties, auditLogService, notifier,
                streamProvider(conditions), new ObjectMapper(), activations, loginThrottle, clock);
        SysUser target = user(5L, "bg-1", "管理者");
        when(sysUserMapper.selectByIdAndTenant(5L, "default")).thenReturn(target);
        when(sysUserMapper.selectById(any())).thenAnswer(call -> user(call.getArgument(0), "someone", "管理者"));
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default"))
                .thenReturn(List.of(user(1L, "admin-a", "管理者"), target, user(2L, "admin-b", "管理者")));
        when(mfaService.isConfigured(5L)).thenReturn(true);
    }

    @Test
    void 解除は理由を必須監査に残し本人と他の管理者全員へ通知する() {
        service.reset(1L, "admin-a", 5L, "  スマートフォンの紛失 \"確認済み\" ");

        InOrder order = inOrder(mfaService, auditLogService, notificationService);
        order.verify(mfaService).reset(5L, "MFA_RESET_BY_ADMIN");
        ArgumentCaptor<AuditLog> audit = ArgumentCaptor.forClass(AuditLog.class);
        order.verify(auditLogService).recordDomainEventRequired(audit.capture());
        AuditLog entry = audit.getValue();
        assertThat(entry.getMethod()).isEqualTo("SECURITY").hasSizeLessThanOrEqualTo(10);
        assertThat(entry.getApplicationCode()).isEqualTo("MFA_RESET_BY_ADMIN");
        assertThat(entry.getReferenceId()).isEqualTo(5L);
        assertThat(entry.getHumanUserId()).isEqualTo(1L);
        assertThat(entry.getUsername()).isEqualTo("admin-a");
        assertThat(entry.getCreatedAt()).isEqualTo(LocalDateTime.now(clock));
        assertThat(entry.getAfterState()).isEqualTo(
                "{\"targetUserId\":5,\"administrator\":true,\"reason\":\"スマートフォンの紛失 \\\"確認済み\\\"\"}");

        ArgumentCaptor<Long> recipients = ArgumentCaptor.forClass(Long.class);
        ArgumentCaptor<String> titles = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(notificationService, org.mockito.Mockito.times(3)).publishToUserAndGetOutboxIdWithoutDispatch(recipients.capture(),
                eq("ACCOUNT_SECURITY"), titles.capture(), bodies.capture(), any(), keys.capture(), any());
        assertThat(recipients.getAllValues()).containsExactly(5L, 1L, 2L);
        // #1230: 保存はkey形式で、表示時に閲覧者の言語で解決する
        assertThat(titles.getAllValues()).containsExactly(
                NotificationMessageText.keyForm("securityNotice.authenticatorReset.title"),
                NotificationMessageText.keyForm("securityNotice.authenticatorResetAdmin.title"),
                NotificationMessageText.keyForm("securityNotice.authenticatorResetAdmin.title"));
        assertThat(bodies.getAllValues()).containsExactly(
                NotificationMessageText.keyForm("securityNotice.authenticatorReset.message"),
                NotificationMessageText.keyForm("securityNotice.authenticatorResetAdmin.message", "bg-1"),
                NotificationMessageText.keyForm("securityNotice.authenticatorResetAdmin.message", "bg-1"));
        assertThat(titles.getAllValues().stream().map(this::displayed).toList())
                .containsExactly("認証アプリの登録が解除されました",
                        "利用者の認証アプリの登録が解除されました", "利用者の認証アプリの登録が解除されました");
        // #537: 管理者宛は内部IDでなくログインID（氏名があれば併記）で対象を示す
        assertThat(displayed(bodies.getAllValues().get(1))).contains("bg-1")
                .doesNotContain("ID 5").doesNotContain("番号");
        assertThat(new TreeSet<>(keys.getAllValues())).as("宛先ごとに別の重複を除く key").hasSize(3);
        // 解除理由は保存値にも表示文言にも出さない
        assertThat(String.join("", titles.getAllValues()) + String.join("", bodies.getAllValues())
                + titles.getAllValues().stream().map(this::displayed).reduce("", String::concat)
                + bodies.getAllValues().stream().map(this::displayed).reduce("", String::concat))
                .doesNotContain("紛失");
    }

    /** ENT-AUTH-E2 P2-6・P3-17: 解除は、発行済みの設定コードを全て終え、それまでの送信元と端末を忘れる。 */
    @Test
    void 解除は発行済みの設定コードを終え送信元と端末を忘れる() {
        service.reset(1L, "admin-a", 5L, "紛失");
        InOrder order = inOrder(mfaService, activations, loginThrottle);
        order.verify(mfaService).reset(5L, "MFA_RESET_BY_ADMIN");
        order.verify(activations).revokeAll(1L, "admin-a", 5L, "MFA_RESET_BY_ADMIN");
        order.verify(loginThrottle).forgetTrust(5L);
    }

    @Test
    void 監査を書けなければ通知もせず例外にし理由が無ければ何もしない() {
        for (String blank : new String[]{null, "", "  "}) {
            assertThatThrownBy(() -> service.reset(1L, "admin-a", 5L, blank)).isInstanceOf(BusinessException.class);
        }
        verifyNoInteractions(mfaService, auditLogService);

        doThrow(new IllegalStateException("audit unavailable")).when(auditLogService).recordDomainEventRequired(any());
        assertThatThrownBy(() -> service.reset(1L, "admin-a", 5L, "紛失")).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(notificationService);
    }

    @Test
    void 設定のtenantに居ない利用者は解除できない() {
        assertThatThrownBy(() -> service.reset(1L, "admin-a", 99L, "紛失")).isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(404));
        assertThatThrownBy(() -> service.impact(99L)).isInstanceOf(BusinessException.class);
        verify(mfaService, never()).reset(any(), anyString());
    }

    @Test
    void 通知の失敗は解除の結果を変えない() {
        doThrow(new IllegalStateException("notification")).when(notificationService)
                .publishToUserAndGetOutboxIdWithoutDispatch(any(), any(), any(), any(), any(), any(), any());
        String before = AccountingTenantContextHolder.getExplicitTenantId();
        service.reset(1L, "admin-a", 5L, "紛失");
        verify(auditLogService).recordDomainEventRequired(any());
        assertThat(AccountingTenantContextHolder.getExplicitTenantId()).as("文脈を元へ戻す").isEqualTo(before);
    }

    /** D3・B7: 解除で起動の条件を割る時は、確かめた「解除した後の数」が一致した時だけ通す。最後の1つと確かめられない時は通さない。 */
    @Test
    void 起動の条件を割る解除は確かめた数が一致した時だけ通し最後の1つは通さない() {
        when(conditions.checkAdministratorConditions()).thenReturn(List.of(
                AdministratorConditionCheck.evaluated(Condition.BREAK_GLASS_ADMINISTRATORS, 2, 2, true)));
        for (Integer wrong : new Integer[]{null, 0, 2}) {
            assertThatThrownBy(() -> service.reset(1L, "admin-a", 5L, "紛失", wrong)).hasMessage("error.mfaReset.confirmationRequired");
        }
        verify(mfaService, never()).reset(any(), anyString());
        service.reset(1L, "admin-a", 5L, "紛失", 1);
        verify(mfaService).reset(5L, "MFA_RESET_BY_ADMIN");

        when(conditions.checkAdministratorConditions()).thenReturn(List.of(
                AdministratorConditionCheck.evaluated(Condition.BREAK_GLASS_ADMINISTRATORS, 1, 2, true)));
        assertThatThrownBy(() -> service.reset(1L, "admin-a", 5L, "紛失", 0)).hasMessage("error.mfaReset.lastBreakGlass");
        when(conditions.checkAdministratorConditions()).thenThrow(new IllegalStateException("DB"));
        assertThatThrownBy(() -> service.reset(1L, "admin-a", 5L, "紛失", 1)).hasMessage("error.mfaReset.unverifiable");
        verify(mfaService, org.mockito.Mockito.times(1)).reset(any(), anyString());
    }

    @Test
    void 影響は緊急の口座の登録済みの数の前後を示す() {
        when(conditions.checkAdministratorConditions()).thenReturn(List.of(
                AdministratorConditionCheck.evaluated(Condition.DAILY_ADMINISTRATORS, 3, 3, true),
                AdministratorConditionCheck.evaluated(Condition.BREAK_GLASS_ADMINISTRATORS, 2, 2, true)));
        assertThat(service.impact(5L)).isEqualTo(
                new MfaResetImpactResponse(5L, true, true, true, true, 2, 1, 2, true, false));
        // 登録の無い口座・緊急の口座でない利用者の解除は、数を変えない
        when(mfaService.isConfigured(5L)).thenReturn(false);
        assertThat(service.impact(5L).after()).isEqualTo(2);
        assertThat(service.impact(5L).blocksStartup()).isFalse();
        when(sysUserMapper.selectByIdAndTenant(6L, "default")).thenReturn(user(6L, "sales", "営業"));
        when(mfaService.isConfigured(6L)).thenReturn(true);
        assertThat(service.impact(6L)).isEqualTo(
                new MfaResetImpactResponse(6L, true, false, false, true, 2, 2, 2, false, false));
        verify(mfaService, never()).reset(any(), any());
    }

    @Test
    void 影響を判定しない構成と確かめられない構成を区別する() {
        when(conditions.checkAdministratorConditions()).thenReturn(List.of(
                AdministratorConditionCheck.notEvaluated(Condition.BREAK_GLASS_ADMINISTRATORS, 2)));
        assertThat(service.impact(5L).evaluated()).isFalse();
        assertThat(service.impact(5L).unverifiable()).isFalse();
        when(conditions.checkAdministratorConditions()).thenReturn(List.of(
                AdministratorConditionCheck.unverifiable(Condition.BREAK_GLASS_ADMINISTRATORS, 2)));
        assertThat(service.impact(5L).unverifiable()).isTrue();
        when(conditions.checkAdministratorConditions()).thenThrow(new IllegalStateException("db"));
        assertThat(service.impact(5L).unverifiable()).isTrue();
    }

    /** 保存値（key形式）を日本語画面の表示文言へ解決する。解決できなければ保存値のまま返り、断言で落ちる。 */
    private String displayed(String stored) {
        return NotificationMessageText.resolve(stored, messages, Locale.JAPANESE, stored);
    }

    private static SysUser user(Long id, String username, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setRole(role);
        user.setStatus(1);
        user.setTenantId("default");
        return user;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> streamProvider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.orderedStream()).thenAnswer(call -> Stream.of(value));
        return provider;
    }
}
