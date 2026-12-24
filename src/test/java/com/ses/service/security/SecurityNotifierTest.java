package com.ses.service.security;

import com.ses.config.OidcSecurityProperties;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 口座の安全の通知（ENT-AUTH-D2 P3-13）: 通知の失敗は、宛先の照会の失敗も含めて、操作の結果を変えない。 */
class SecurityNotifierTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 11, 30, 9, 0);

    private final NotificationService notifications = mock(NotificationService.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private SecurityNotifier notifier;

    @BeforeEach
    void setUp() {
        notifier = new SecurityNotifier(provider(notifications), provider(transactionManager), sysUserMapper,
                new OidcSecurityProperties(), new StaticMessageSource(), null);
    }

    @Test
    void 解除の通知は本人と他の有効な管理者へ送る() {
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default")).thenReturn(List.of(user(1L), user(5L)));
        notifier.authenticatorResetByAdministrator(5L, AT);
        verifySent(5L);
        verifySent(1L);
    }

    @Test
    void 管理者の照会が失敗しても操作を失敗させず本人への通知は送る() {
        when(sysUserMapper.selectActiveByRoleAndTenant(any(), any())).thenThrow(new IllegalStateException("DB"));
        assertThatCode(() -> notifier.authenticatorResetByAdministrator(5L, AT)).doesNotThrowAnyException();
        verifySent(5L);
        verify(notifications, never()).publishToUserAndGetOutboxIdWithoutDispatch(eq(1L), any(), any(), any(), any(), any(), any());
    }

    @Test
    void transactionの中では宛先の照会もcommitの後に行う() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            notifier.authenticatorResetByAdministrator(5L, AT);
            verify(sysUserMapper, never()).selectActiveByRoleAndTenant(any(), any());
            when(sysUserMapper.selectActiveByRoleAndTenant(any(), any())).thenThrow(new IllegalStateException("DB"));
            assertThatCode(() -> TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit)).doesNotThrowAnyException();
            verify(sysUserMapper).selectActiveByRoleAndTenant("管理者", "default");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        verifySent(5L);
    }

    /** B18: 要求の thread では送らず、executor に渡す。渡せなくても・満杯で戻されても、要求の thread で送らず、操作を失敗させない。 */
    @Test
    void 送るのは要求と別のthreadで渡せなくても操作を失敗させない() {
        List<Runnable> queued = new ArrayList<>();
        dispatchingTo(queued::add).recoveryCodesReissued(5L, AT);
        verify(notifications, never()).publishToUserAndGetOutboxIdWithoutDispatch(any(), any(), any(), any(), any(), any(), any());
        queued.forEach(Runnable::run);
        verifySent(5L);
        assertThatCode(() -> dispatchingTo(task -> {
            throw new TaskRejectedException("停止");
        }).recoveryCodesReissued(6L, AT)).doesNotThrowAnyException();
        dispatchingTo(Runnable::run).recoveryCodesReissued(7L, AT);
        verify(notifications, never()).publishToUserAndGetOutboxIdWithoutDispatch(eq(6L), any(), any(), any(), any(), any(), any());
        verify(notifications, never()).publishToUserAndGetOutboxIdWithoutDispatch(eq(7L), any(), any(), any(), any(), any(), any());
    }

    /** B13: 本人宛は menu に結ばない（menu の無い role にも届く）。 */
    @Test
    void 本人宛の通知はmenuに結ばない() {
        notifier.recoveryCodesReissued(5L, AT);
        verify(notifications).publishToUserAndGetOutboxIdWithoutDispatch(eq(5L), eq("ACCOUNT_SECURITY"), any(), any(), any(), any(), isNull());
    }

    /**
     * ENT-AUTH-E2 P3-7: 対象が管理者の操作の通知は、操作と同じ transaction（savepoint）で書く。非同期の処理が混んでいても失われず、書けなくても
     * 操作を失敗させない。
     */
    @Test
    void 管理者の口座の変更の通知は操作と同じtransactionで書き失われない() {
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default")).thenReturn(List.of(user(1L), user(5L)));
        when(notifications.publishToUserAndGetOutboxIdWithoutDispatch(eq(1L), any(), any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("DB"));
        assertThatCode(() -> dispatchingTo(task -> {
            throw new TaskRejectedException("満杯");
        }).administratorAccountChanged(5L, AccountSecurityEventType.ROLE_CHANGED, AT)).doesNotThrowAnyException();
        verify(notifications).publishToUserAndGetOutboxIdWithoutDispatch(eq(5L), eq("ACCOUNT_SECURITY"), any(), any(), any(), any(), isNull());
        verify(notifications).publishToUserAndGetOutboxIdWithoutDispatch(eq(1L), eq("ACCOUNT_SECURITY"), any(), any(), any(), any(), isNull());
        verify(notifications, never()).publishToUser(any(), any(), any(), any(), any(), any(), any());
    }

    /**
     * ENT-AUTH-E3 P2-B: savepoint の中の行の競合と transaction の例外は握らない。MySQL の deadlock は transaction 全体を戻すため、握ると、外側の
     * 操作が「成功した」と答えたまま何も残らない。409（再試行できる）になる例外で操作全体を失敗させる。
     */
    @Test
    void 行の競合とtransactionの例外は操作全体を失敗させる() {
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default")).thenReturn(List.of(user(1L)));
        for (RuntimeException broken : List.of(new org.springframework.dao.DeadlockLoserDataAccessException("1213", null),
                new org.springframework.dao.CannotAcquireLockException("1205"),
                new org.springframework.transaction.TransactionSystemException("1305: savepoint が無い"))) {
            org.mockito.Mockito.reset(notifications);
            when(notifications.publishToUserAndGetOutboxIdWithoutDispatch(any(), any(), any(), any(), any(), any(), any()))
                    .thenThrow(broken);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> dispatchingTo(Runnable::run)
                            .administratorAccountChanged(5L, AccountSecurityEventType.ROLE_CHANGED, AT))
                    .as(broken.getClass().getSimpleName())
                    .isInstanceOf(org.springframework.dao.PessimisticLockingFailureException.class);
        }
    }

    /** #537: 管理者宛の対象は画面に出ない内部IDではなくログインIDと氏名で出し、確認できなければIDも出さない。 */
    @Test
    void 管理者宛の対象はログインIDと氏名で出す() {
        SysUser target = user(910524L);
        target.setUsername("qa-admin3");
        target.setRealName("QA一般管理者3");
        when(sysUserMapper.selectByIdAndTenant(910524L, "default")).thenReturn(target);
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default"))
                .thenReturn(List.of(user(1L), user(910524L)));

        localized().administratorAccountChanged(910524L, AccountSecurityEventType.ROLE_CHANGED, AT);

        org.mockito.ArgumentCaptor<String> body = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(notifications).publishToUserAndGetOutboxIdWithoutDispatch(eq(1L), eq("ACCOUNT_SECURITY"),
                any(), body.capture(), any(), any(), isNull());
        // #1230: 保存値はkey形式。対象はログインIDと氏名の引数で入り、内部IDは入らない。
        org.assertj.core.api.Assertions.assertThat(body.getValue())
                .contains("securityNotice.accountChangedAdmin.message", "qa-admin3（QA一般管理者3）")
                .doesNotContain("910524", "番号");
    }

    @Test
    void 対象を確認できない時は内部IDを出さず監査へ案内する() {
        when(sysUserMapper.selectByIdAndTenant(910524L, "default")).thenReturn(null);
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default")).thenReturn(List.of(user(1L)));

        localized().authenticatorResetByAdministrator(910524L, AT);
        localized().secondFactorStopped(910524L, AT.plusDays(1));

        org.mockito.ArgumentCaptor<String> bodies = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(notifications, org.mockito.Mockito.times(2)).publishToUserAndGetOutboxIdWithoutDispatch(
                eq(1L), eq("ACCOUNT_SECURITY"), any(), bodies.capture(), any(), any(), isNull());
        org.assertj.core.api.Assertions.assertThat(bodies.getAllValues()).allSatisfy(body ->
                org.assertj.core.api.Assertions.assertThat(body)
                        .contains("UnknownUser")
                        .doesNotContain("910524", "番号", "ID "));
    }

    /** #1006: 通知には遷移先を付ける。安全な遷移先が無い出来事だけ link なしにする。 */
    @Test
    void 通知に遷移先を付ける() {
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "default")).thenReturn(List.of(user(1L), user(5L)));
        notifier.administratorAccountChanged(5L, AccountSecurityEventType.ROLE_CHANGED, AT);
        verify(notifications).publishToUserAndGetOutboxIdWithoutDispatch(eq(5L), eq("ACCOUNT_SECURITY"),
                any(), any(), eq("/security/settings"), any(), isNull());
        verify(notifications).publishToUserAndGetOutboxIdWithoutDispatch(eq(1L), eq("ACCOUNT_SECURITY"),
                any(), any(), eq("/user/list"), any(), isNull());

        notifier.recoveryCodesReissued(6L, AT);
        verify(notifications).publishToUserAndGetOutboxIdWithoutDispatch(eq(6L), eq("ACCOUNT_SECURITY"),
                any(), any(), eq("/security/settings"), any(), isNull());

        notifier.activationCompleted(5L, AT);
        verify(notifications).publishToUserAndGetOutboxIdWithoutDispatch(eq(5L), eq("ACCOUNT_SECURITY"),
                any(), any(), isNull(), any(), isNull());
    }

    private SecurityNotifier localized() {
        org.springframework.context.support.ResourceBundleMessageSource messages =
                new org.springframework.context.support.ResourceBundleMessageSource();
        messages.setBasename("messages");
        messages.setDefaultEncoding("UTF-8");
        messages.setFallbackToSystemLocale(false);
        messages.setUseCodeAsDefaultMessage(true);
        return new SecurityNotifier(provider(notifications), provider(transactionManager), sysUserMapper,
                new OidcSecurityProperties(), messages, null);
    }

    private SecurityNotifier dispatchingTo(TaskExecutor executor) {
        return new SecurityNotifier(provider(notifications), provider(transactionManager), sysUserMapper,
                new OidcSecurityProperties(), new StaticMessageSource(), provider(executor));
    }

    private void verifySent(Long userId) {
        verify(notifications).publishToUserAndGetOutboxIdWithoutDispatch(eq(userId), eq("ACCOUNT_SECURITY"), any(), any(), any(), any(), any());
    }

    private static SysUser user(Long id) {
        SysUser user = new SysUser();
        user.setId(id);
        return user;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
