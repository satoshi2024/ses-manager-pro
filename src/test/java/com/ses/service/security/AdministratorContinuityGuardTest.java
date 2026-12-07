package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.config.AdministratorConditionCheck;
import com.ses.config.AdministratorConditionCheck.Condition;
import com.ses.config.AdministratorStartupConditions;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AuditLogService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * RB-ADMIN-GUARD: 管理者の継続性guardの判定（本番だけ・前は満たし後は満たさない変更だけを拒否・起動時検査が判定しない条件は
 * 判定しない・lockの順と範囲・入れ子・rollback後の監査）を単体で固定する。条件の値そのものは起動時検査が作る
 * （{@code ProductionSecurityConfigurationValidatorTest}・{@code PrivacyProductionConfigurationValidatorTest}）。
 */
class AdministratorContinuityGuardTest {

    private final Environment environment = mock(Environment.class);
    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private final AdministratorStartupConditions security = mock(AdministratorStartupConditions.class);
    private final AdministratorStartupConditions privacy = mock(AdministratorStartupConditions.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);

    private AdministratorContinuityGuard guard;

    @BeforeEach
    void setUp() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        // 加防護のwriterが始めるtransactionと同じ READ_COMMITTED（新しいtransactionの宣言の値が入る）。
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(
                TransactionDefinition.ISOLATION_READ_COMMITTED);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("ops-operator", "n/a", List.of()));
        when(environment.acceptsProfiles(any(Profiles.class))).thenReturn(true);
        when(sysUserMapper.selectAdministratorContinuityLockTargets(eq("管理者"), any()))
                .thenReturn(List.of(user(10L, "default")));
        when(privacy.checkAdministratorConditions()).thenReturn(List.of(privacy(2)));
        guard = guard(List.of(security, privacy));
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
            TransactionSynchronizationManager.clearSynchronization();
            synchronizations.forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_UNKNOWN));
        }
        new ArrayList<>(TransactionSynchronizationManager.getResourceMap().keySet())
                .forEach(TransactionSynchronizationManager::unbindResourceIfPossible);
        TransactionSynchronizationManager.setActualTransactionActive(false);
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(null);
        SecurityContextHolder.clearContext();
    }

    @Test
    void prod以外ではlockも照会もせず判定しない() {
        when(environment.acceptsProfiles(any(Profiles.class))).thenReturn(false);

        AdministratorContinuityGuard.Snapshot locked = guard.lockAndCapture("USER_STATUS", List.of(10L));
        AdministratorContinuityGuard.Snapshot captured = guard.captureLocked("ENGINEER_DELETE", administrator(10L));
        guard.verify(locked);
        guard.verify(captured);

        assertSame(AdministratorContinuityGuard.Snapshot.inactive(), locked);
        assertSame(AdministratorContinuityGuard.Snapshot.inactive(), captured);
        verifyNoInteractions(sysUserMapper, security, privacy, auditLogService, transactionManager);
        // prodの判定は起動時検査と同じ prod profile（acceptsProfiles）で行う。
        ArgumentCaptor<Profiles> profiles = ArgumentCaptor.forClass(Profiles.class);
        verify(environment, times(2)).acceptsProfiles(profiles.capture());
        assertTrue(profiles.getValue().matches("prod"::equals));
        assertFalse(profiles.getValue().matches("test"::equals));
    }

    @Test
    void 前は満たし後は満たさない条件があれば400で拒否し条件と変更後の人数と必要な人数を返す() {
        when(security.checkAdministratorConditions())
                .thenReturn(List.of(oidc(3), breakGlass(2)), List.of(oidc(2), breakGlass(2)));

        AdministratorContinuityGuard.Snapshot snapshot = guard.lockAndCapture("USER_STATUS", List.of(10L));
        BusinessException rejected = assertThrows(BusinessException.class, () -> guard.verify(snapshot));

        assertEquals(400, rejected.getCode());
        assertEquals("error.user.adminContinuity.dailyAdministrators", rejected.getMessageKey());
        assertArrayEquals(new Object[] {2, 3}, rejected.getArgs());
    }

    @Test
    void break_glassとprivacy_adminも前は満たし後は満たさなければそれぞれの文言で拒否する() {
        when(security.checkAdministratorConditions())
                .thenReturn(List.of(oidc(5), breakGlass(2)), List.of(oidc(5), breakGlass(1)),
                        List.of(oidc(5), breakGlass(2)), List.of(oidc(5), breakGlass(2)));
        when(privacy.checkAdministratorConditions())
                .thenReturn(List.of(privacy(2)), List.of(privacy(2)), List.of(privacy(2)), List.of(privacy(1)));

        AdministratorContinuityGuard.Snapshot first = guard.lockAndCapture("USER_UPDATE", List.of(10L));
        BusinessException breakGlass = assertThrows(BusinessException.class, () -> guard.verify(first));
        // 同じtransactionで続く別の操作は、前の操作の後の状態から判定し直す（verifyで印を外す）。
        AdministratorContinuityGuard.Snapshot second = guard.lockAndCapture("PERMISSION_GROUP_REPLACE", List.of(10L));
        BusinessException privacyAdmins = assertThrows(BusinessException.class, () -> guard.verify(second));

        assertEquals("error.user.adminContinuity.breakGlassAdministrators", breakGlass.getMessageKey());
        assertArrayEquals(new Object[] {1, 2}, breakGlass.getArgs());
        assertEquals("error.user.adminContinuity.privacyAdministrators", privacyAdmins.getMessageKey());
        assertArrayEquals(new Object[] {1, 2}, privacyAdmins.getArgs());
    }

    @Test
    void 前から満たさない条件と起動時検査が判定しない条件では拒否しない() {
        // OIDC管理者は前から不足（bootstrapで揃えている途中）、break-glassは起動時検査が判定しない（bootstrap中）。
        when(security.checkAdministratorConditions())
                .thenReturn(List.of(oidc(2), notEvaluated(Condition.BREAK_GLASS_ADMINISTRATORS, 2)),
                        List.of(oidc(1), notEvaluated(Condition.BREAK_GLASS_ADMINISTRATORS, 2)));
        when(privacy.checkAdministratorConditions()).thenReturn(List.of(privacy(1)), List.of(privacy(0)));

        AdministratorContinuityGuard.Snapshot snapshot = guard.lockAndCapture("USER_STATUS", List.of(10L));
        guard.verify(snapshot);

        assertTrue(snapshot.owner());
        verifyNoInteractions(auditLogService);
        assertEquals(1, TransactionSynchronizationManager.getSynchronizations().size(), "拒否の監査を登録しない");
    }

    @Test
    void 全管理者と対象をtenantとidの昇順で1行ずつlockしてから変更前を判定しlock後に増えた管理者があれば409() {
        when(security.checkAdministratorConditions()).thenReturn(List.of(oidc(3), breakGlass(2)));
        List<SysUser> discovered = List.of(user(30L, "tenant-b"), user(20L, "default"), user(10L, "default"));
        when(sysUserMapper.selectAdministratorContinuityLockTargets("管理者", List.of(10L)))
                .thenReturn(discovered, discovered);

        guard.lockAndCapture("USER_STATUS", List.of(10L));

        InOrder order = inOrder(sysUserMapper, security);
        order.verify(sysUserMapper).selectAdministratorContinuityLockTargets("管理者", List.of(10L));
        order.verify(sysUserMapper).selectByIdForUpdateIncludingDeleted(10L);
        order.verify(sysUserMapper).selectByIdForUpdateIncludingDeleted(20L);
        order.verify(sysUserMapper).selectByIdForUpdateIncludingDeleted(30L);
        order.verify(sysUserMapper).selectAdministratorContinuityLockTargets("管理者", List.of(10L));
        order.verify(security).checkAdministratorConditions();

        // lockの間に管理者（id=5）が増えた: lockを途中で足さず409にし、判定しない。
        AdministratorContinuityGuard other = guard(List.of(security, privacy));
        TransactionSynchronizationManager.unbindResourceIfPossible(resourceKeyOf(guard));
        when(sysUserMapper.selectAdministratorContinuityLockTargets("管理者", List.of(11L)))
                .thenReturn(List.of(user(11L, "default")), List.of(user(5L, "default"), user(11L, "default")));
        BusinessException conflict = assertThrows(BusinessException.class,
                () -> other.lockAndCapture("USER_STATUS", List.of(11L)));
        assertEquals(409, conflict.getCode());
        assertEquals("error.common.optimisticLock", conflict.getMessageKey());
        verify(sysUserMapper, never()).selectByIdForUpdateIncludingDeleted(5L);
        verify(security, times(1)).checkAdministratorConditions();
    }

    @Test
    void 同じtransactionの入れ子は外側の判定に任せlockも判定もしない() {
        when(security.checkAdministratorConditions())
                .thenReturn(List.of(oidc(4), breakGlass(2)), List.of(oidc(3), breakGlass(2)));

        AdministratorContinuityGuard.Snapshot outer = guard.lockAndCapture("USER_UPDATE", List.of(10L));
        AdministratorContinuityGuard.Snapshot nested = guard.lockAndCapture("PERMISSION_GROUP_REPLACE", List.of(10L));
        AdministratorContinuityGuard.Snapshot nestedLocked = guard.captureLocked("ENGINEER_DELETE", administrator(10L));
        guard.verify(nested);
        guard.verify(nestedLocked);

        assertTrue(outer.owner());
        assertFalse(nested.owner());
        assertFalse(nestedLocked.owner());
        verify(sysUserMapper, times(2)).selectAdministratorContinuityLockTargets(eq("管理者"), any());
        verify(sysUserMapper, times(1)).selectByIdForUpdateIncludingDeleted(anyLong());
        verify(security, times(1)).checkAdministratorConditions();

        guard.verify(outer);
        verify(security, times(2)).checkAdministratorConditions();
    }

    @Test
    void 対象の行を呼出側がlock済みの経路は追加のlockを取らずに判定する() {
        when(security.checkAdministratorConditions())
                .thenReturn(List.of(oidc(3), breakGlass(2)), List.of(oidc(2), breakGlass(2)));

        AdministratorContinuityGuard.Snapshot snapshot = guard.captureLocked("RESIGNATION_COMPLETE", administrator(30L));
        BusinessException rejected = assertThrows(BusinessException.class, () -> guard.verify(snapshot));

        assertEquals("error.user.adminContinuity.dailyAdministrators", rejected.getMessageKey());
        assertEquals(List.of(30L), snapshot.targetUserIds());
        verify(sysUserMapper, never()).selectAdministratorContinuityLockTargets(any(), any());
        verify(sysUserMapper, never()).selectByIdForUpdateIncludingDeleted(anyLong());
    }

    @Test
    void 拒否はrollback後に独立transactionで監査を残しcommitされた場合は残さない() {
        when(security.checkAdministratorConditions())
                .thenReturn(List.of(oidc(3), breakGlass(2)), List.of(oidc(2), breakGlass(2)));
        AdministratorContinuityGuard.Snapshot snapshot = guard.lockAndCapture("USER_STATUS", List.of(10L));
        assertThrows(BusinessException.class, () -> guard.verify(snapshot));
        List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();

        synchronizations.forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        verifyNoInteractions(auditLogService, transactionManager);

        synchronizations.forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        ArgumentCaptor<TransactionDefinition> definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactionManager).getTransaction(definition.capture());
        assertEquals(TransactionDefinition.PROPAGATION_REQUIRES_NEW, definition.getValue().getPropagationBehavior());
        ArgumentCaptor<String> uri = ArgumentCaptor.forClass(String.class);
        verify(auditLogService).record(eq("ops-operator"), eq("SECURITY"), uri.capture(), eq(400),
                eq(AdministratorContinuityGuard.AUDIT_APPLICATION_CODE), eq(false));
        assertEquals("/internal/admin-continuity/deny?operation=USER_STATUS&targets=10"
                + "&violations=DAILY_ADMINISTRATORS(before=3,after=2,required=3)", uri.getValue());
    }

    @Test
    void 起動時検査の判定が揃わなければ確認できないとして409で拒否する() {
        when(security.checkAdministratorConditions()).thenReturn(List.of(oidc(3), breakGlass(2)));
        AdministratorContinuityGuard securityOnly = guard(List.of(security));

        BusinessException error = assertThrows(BusinessException.class,
                () -> securityOnly.lockAndCapture("USER_STATUS", List.of(10L)));
        assertUnverifiable(error);
        assertDeniedAudit("unverifiable=SOURCES_MISSING", 409);
    }

    // ---------------------------------------------------------------- commit の後の通知（ENT-UI-D。FE review の P3-12）

    /** 管理者を含む変更を拒否しなかった時は、commit の後に1回だけ通知する（commit の前には通知しない。世代の行の lock の順を変えない）。 */
    @Test
    void 管理者を含む変更はcommitの後に一回だけ通知する() {
        AdministratorChangeListener listener = listener(guard);
        when(security.checkAdministratorConditions()).thenReturn(List.of(oidc(3), breakGlass(2)));

        guard.verify(guard.lockAndCapture("PERMISSION_GROUP_REPLACE", List.of(10L)));
        verifyNoInteractions(listener);

        List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
        synchronizations.forEach(TransactionSynchronization::afterCommit);
        verify(listener, times(1)).onAdministratorChangeCommitted();
        synchronizations.forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        verify(listener, times(1)).onAdministratorChangeCommitted();
    }

    /** 前から条件を満たさず、拒否しなかった変更も通知する（guard を経ない減員の後に、開いたままの機能を閉じる機会になる）。 */
    @Test
    void 前から満たさない条件でも変更が通れば通知し呼出側がlock済みの経路も通知する() {
        AdministratorChangeListener listener = listener(guard);
        when(security.checkAdministratorConditions()).thenReturn(List.of(oidc(3), breakGlass(2)));
        when(privacy.checkAdministratorConditions()).thenReturn(List.of(privacy(1)));

        guard.verify(guard.captureLocked("RESIGNATION_COMPLETE", administrator(30L)));
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        verify(listener).onAdministratorChangeCommitted();
    }

    /** rollback（拒否を含む）・管理者を含まない変更・本番でない時は通知しない。 */
    @Test
    void 拒否とrollbackと管理者を含まない変更と本番以外では通知しない() {
        AdministratorChangeListener listener = listener(guard);
        when(security.checkAdministratorConditions())
                .thenReturn(List.of(oidc(3), breakGlass(2)), List.of(oidc(2), breakGlass(2)));
        AdministratorContinuityGuard.Snapshot rejected = guard.lockAndCapture("USER_STATUS", List.of(10L));
        assertThrows(BusinessException.class, () -> guard.verify(rejected));

        when(sysUserMapper.selectAdministratorContinuityLockTargets("管理者", List.of(40L)))
                .thenReturn(List.of(user(10L, "default"), user(40L, "default")));
        when(sysUserMapper.selectByIdForUpdateIncludingDeleted(10L)).thenReturn(administrator(10L));
        when(sysUserMapper.selectByIdForUpdateIncludingDeleted(40L)).thenReturn(user(40L, "default", "営業"));
        guard.verify(guard.lockAndCapture("USER_STATUS", List.of(40L)));
        guard.verify(guard.captureLocked("ENGINEER_DELETE", user(41L, "default", "要員")));
        guard.verify(guard.lockAndCapture("USER_CREATE", List.of()));
        when(environment.acceptsProfiles(any(Profiles.class))).thenReturn(false);
        guard.verify(guard.lockAndCapture("USER_STATUS", List.of(10L)));

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verifyNoInteractions(listener);
    }

    /** 変更は既に commit されているため、通知先の例外は変更した人の結果に影響しない（残りの通知先は呼ぶ）。 */
    @Test
    void 通知先の例外は変更の結果に影響しない() {
        AdministratorChangeListener failing = mock(AdministratorChangeListener.class);
        AdministratorChangeListener next = mock(AdministratorChangeListener.class);
        org.mockito.Mockito.doThrow(new IllegalStateException("x")).when(failing).onAdministratorChangeCommitted();
        guard.setAdministratorChangeListeners(listeners(failing, next));
        when(security.checkAdministratorConditions()).thenReturn(List.of(oidc(3), breakGlass(2)));

        guard.verify(guard.lockAndCapture("USER_STATUS", List.of(10L)));
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        verify(failing).onAdministratorChangeCommitted();
        verify(next).onAdministratorChangeCommitted();
    }

    private static AdministratorChangeListener listener(AdministratorContinuityGuard guard) {
        AdministratorChangeListener listener = mock(AdministratorChangeListener.class);
        guard.setAdministratorChangeListeners(listeners(listener));
        return listener;
    }

    private static ObjectProvider<AdministratorChangeListener> listeners(AdministratorChangeListener... values) {
        org.springframework.beans.factory.support.StaticListableBeanFactory beans =
                new org.springframework.beans.factory.support.StaticListableBeanFactory();
        for (AdministratorChangeListener value : values) {
            beans.addBean("listener" + beans.getBeanDefinitionCount(), value);
        }
        return beans.getBeanProvider(AdministratorChangeListener.class);
    }

    // ---------------------------------------------------------------- 管理者を含まない変更は判定しない（ENT-FE-C3b の P2-1）

    /**
     * 3つの条件はどれも管理者だけを数えるため、管理者でない利用者の停止では判定せず、判定の源（NF07 の世代の行の lock を含む）も呼ばない。
     * 退社の完了・要員の削除が世代の行を待つと、所属の行を先に持つ完了と、世代の行を持って所属の行を待つ上長の停止が循環待ちになる。
     */
    @Test
    void lock済みの利用者が管理者でなければ判定せず判定の源も呼ばない() {
        for (String role : List.of("要員", "営業", "HR", "マネージャー")) {
            AdministratorContinuityGuard.Snapshot snapshot = guard.captureLocked("RESIGNATION_COMPLETE",
                    user(30L, "default", role));
            assertSame(AdministratorContinuityGuard.Snapshot.inactive(), snapshot, role);
            guard.verify(snapshot);
        }
        assertSame(AdministratorContinuityGuard.Snapshot.inactive(), guard.captureLocked("ENGINEER_DELETE",
                user(31L, "default", null)), "role の無い行も管理者ではない");
        verifyNoInteractions(security, privacy, sysUserMapper);
    }

    @Test
    void lock済みの利用者が管理者なら従来どおり判定する() {
        when(security.checkAdministratorConditions()).thenReturn(List.of(oidc(3), breakGlass(2)));
        assertTrue(guard.captureLocked("RESIGNATION_COMPLETE", administrator(30L)).owner());
        verify(privacy).checkAdministratorConditions();
    }

    /** 1行ずつ・権限の group・role の変更の経路も、対象に管理者がいる時だけ判定する（対象の行の lock は従来どおり先に取る）。 */
    @Test
    void lockAndCaptureは対象に管理者がいなければ対象の行のlockだけを取り判定の源を呼ばない() {
        when(sysUserMapper.selectAdministratorContinuityLockTargets("管理者", List.of(40L)))
                .thenReturn(List.of(user(10L, "default"), user(40L, "default")));
        when(sysUserMapper.selectByIdForUpdateIncludingDeleted(10L)).thenReturn(administrator(10L));
        when(sysUserMapper.selectByIdForUpdateIncludingDeleted(40L)).thenReturn(user(40L, "default", "営業"));

        AdministratorContinuityGuard.Snapshot snapshot = guard.lockAndCapture("USER_STATUS", List.of(40L));
        AdministratorContinuityGuard.Snapshot nested = guard.lockAndCapture("PERMISSION_GROUP_REPLACE", List.of(40L));
        guard.verify(nested);
        guard.verify(snapshot);

        InOrder order = inOrder(sysUserMapper);
        order.verify(sysUserMapper).selectByIdForUpdateIncludingDeleted(10L);
        order.verify(sysUserMapper).selectByIdForUpdateIncludingDeleted(40L);
        verifyNoInteractions(security, privacy);
        assertFalse(nested.owner(), "入れ子は外側に任せる");
        assertFalse(TransactionSynchronizationManager.hasResource(resourceKeyOf(guard)),
                "続く別の操作（管理者の変更）を入れ子と取り違えない");
        // 同じ transaction で続く管理者の変更は、従来どおり判定する
        when(security.checkAdministratorConditions()).thenReturn(List.of(oidc(3), breakGlass(2)));
        when(sysUserMapper.selectAdministratorContinuityLockTargets("管理者", List.of(10L)))
                .thenReturn(List.of(user(10L, "default")));
        assertTrue(guard.lockAndCapture("USER_STATUS", List.of(10L)).owner());
        verify(security).checkAdministratorConditions();
    }

    @Test
    void lockAndCaptureは利用者の作成でも判定の源を呼ばず行を読めない対象は判定する側に倒す() {
        when(sysUserMapper.selectAdministratorContinuityLockTargets("管理者", List.of()))
                .thenReturn(List.of(user(10L, "default")));
        AdministratorContinuityGuard.Snapshot created = guard.lockAndCapture("USER_CREATE", List.of());
        guard.verify(created);
        verifyNoInteractions(security, privacy);

        when(security.checkAdministratorConditions()).thenReturn(List.of(oidc(3), breakGlass(2)));
        when(sysUserMapper.selectAdministratorContinuityLockTargets("管理者", List.of(50L)))
                .thenReturn(List.of(user(10L, "default")));
        guard.lockAndCapture("USER_STATUS", List.of(50L));
        verify(security).checkAdministratorConditions();
    }

    /** 対象が複数（一括の変更）でも、1名でも管理者がいれば判定する。 */
    @Test
    void lockAndCaptureは複数の対象に1名でも管理者がいれば判定する() {
        when(security.checkAdministratorConditions()).thenReturn(List.of(oidc(3), breakGlass(2)));
        when(sysUserMapper.selectAdministratorContinuityLockTargets("管理者", List.of(40L, 41L)))
                .thenReturn(List.of(user(40L, "default"), user(41L, "default")));
        when(sysUserMapper.selectByIdForUpdateIncludingDeleted(40L)).thenReturn(user(40L, "default", "営業"));
        when(sysUserMapper.selectByIdForUpdateIncludingDeleted(41L)).thenReturn(administrator(41L));
        guard.lockAndCapture("USER_STATUS", List.of(41L, 40L));
        verify(security).checkAdministratorConditions();
    }

    // ---------------------------------------------------------------- 確認できなければ拒否（review P3-2・P3-4）

    @Test
    void READ_COMMITTEDでないtransactionではlockも照会もせず確認できないとして409で拒否する() {
        // 外側の REPEATABLE READ（既定の分離レベル。宣言の値は null）へ参加した呼出し。
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(null);
        BusinessException defaultIsolation = assertThrows(BusinessException.class,
                () -> guard.lockAndCapture("USER_STATUS", List.of(10L)));
        TransactionSynchronizationManager.setCurrentTransactionIsolationLevel(
                TransactionDefinition.ISOLATION_REPEATABLE_READ);
        BusinessException repeatableRead = assertThrows(BusinessException.class,
                () -> guard.captureLocked("RESIGNATION_COMPLETE", administrator(30L)));

        assertUnverifiable(defaultIsolation);
        assertUnverifiable(repeatableRead);
        verifyNoInteractions(sysUserMapper, security, privacy);
        assertDeniedAudit("unverifiable=ISOLATION_DEFAULT", 409);
    }

    @Test
    void 変更前の照会に失敗した条件があれば確認できないとして409で拒否する() {
        // privacy の照会の失敗は起動時検査が握って unverifiable で返す（validate の扱いは変えない）。
        when(security.checkAdministratorConditions()).thenReturn(List.of(oidc(3), breakGlass(2)));
        when(privacy.checkAdministratorConditions())
                .thenReturn(List.of(AdministratorConditionCheck.unverifiable(Condition.PRIVACY_ADMINISTRATORS, 2)));

        BusinessException error = assertThrows(BusinessException.class,
                () -> guard.lockAndCapture("USER_STATUS", List.of(10L)));

        assertUnverifiable(error);
        assertDeniedAudit("unverifiable=PRIVACY_ADMINISTRATORS", 409);
        // 変更前を確認できないまま判定を開かない（同じtransactionの後続の操作も入れ子扱いにならない）。
        when(privacy.checkAdministratorConditions()).thenReturn(List.of(privacy(2)));
        assertTrue(guard.lockAndCapture("USER_STATUS", List.of(10L)).owner());
    }

    @Test
    void 変更後の照会が失敗したら確認できないとして409で拒否する() {
        when(security.checkAdministratorConditions())
                .thenReturn(List.of(oidc(4), breakGlass(2)))
                .thenThrow(new IllegalStateException("db unavailable"));

        AdministratorContinuityGuard.Snapshot snapshot = guard.lockAndCapture("USER_STATUS", List.of(10L));
        BusinessException error = assertThrows(BusinessException.class, () -> guard.verify(snapshot));

        assertUnverifiable(error);
        assertDeniedAudit("unverifiable=QUERY_FAILED", 409);
    }

    private static void assertUnverifiable(BusinessException error) {
        assertEquals(409, error.getCode());
        assertEquals("error.user.adminContinuity.unverifiable", error.getMessageKey());
    }

    /** 登録された完了時の処理を rollback として流し、拒否の監査（独立transaction）の uri と status を確かめる。 */
    private void assertDeniedAudit(String detail, int status) {
        List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
        synchronizations.forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        ArgumentCaptor<String> uri = ArgumentCaptor.forClass(String.class);
        verify(auditLogService, org.mockito.Mockito.atLeastOnce()).record(eq("ops-operator"), eq("SECURITY"),
                uri.capture(), eq(status), eq(AdministratorContinuityGuard.AUDIT_APPLICATION_CODE), eq(false));
        assertTrue(uri.getAllValues().stream().anyMatch(value -> value.endsWith("&" + detail)),
                uri.getAllValues()::toString);
    }

    @Test
    void transactionの外では呼べない() {
        TransactionSynchronizationManager.setActualTransactionActive(false);

        assertThrows(IllegalStateException.class, () -> guard.lockAndCapture("USER_STATUS", List.of(10L)));
        assertThrows(IllegalStateException.class, () -> guard.captureLocked("ENGINEER_DELETE", administrator(10L)));
        verifyNoInteractions(sysUserMapper, security);
    }

    private AdministratorContinuityGuard guard(List<AdministratorStartupConditions> sources) {
        return new AdministratorContinuityGuard(environment, sysUserMapper, provider(sources),
                provider(List.of(auditLogService)), provider(List.of(transactionManager)));
    }

    /** guardが同じtransactionの判定に付ける印（別のguardの判定を同じthreadで始めるために外す）。 */
    private static Object resourceKeyOf(AdministratorContinuityGuard guard) {
        return org.springframework.test.util.ReflectionTestUtils.getField(AdministratorContinuityGuard.class,
                "TRANSACTION_RESOURCE_KEY");
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(List<T> beans) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.orderedStream()).thenAnswer(invocation -> beans.stream());
        when(provider.getIfAvailable()).thenReturn(beans.isEmpty() ? null : beans.get(0));
        return provider;
    }

    private static SysUser administrator(long id) {
        return user(id, "default", "管理者");
    }

    private static SysUser user(long id, String tenantId, String role) {
        SysUser user = user(id, tenantId);
        user.setRole(role);
        return user;
    }

    private static SysUser user(long id, String tenantId) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setTenantId(tenantId);
        return user;
    }

    private static AdministratorConditionCheck oidc(int count) {
        return AdministratorConditionCheck.evaluated(Condition.DAILY_ADMINISTRATORS, count, 3, count >= 3);
    }

    private static AdministratorConditionCheck breakGlass(int count) {
        return AdministratorConditionCheck.evaluated(Condition.BREAK_GLASS_ADMINISTRATORS, count, 2, count == 2);
    }

    private static AdministratorConditionCheck privacy(int count) {
        return AdministratorConditionCheck.evaluated(Condition.PRIVACY_ADMINISTRATORS, count, 2, count >= 2);
    }

    private static AdministratorConditionCheck notEvaluated(Condition condition, int required) {
        return AdministratorConditionCheck.notEvaluated(condition, required);
    }
}
