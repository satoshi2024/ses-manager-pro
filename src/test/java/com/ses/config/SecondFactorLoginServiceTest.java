package com.ses.config;

import com.ses.common.exception.BusinessException;
import com.ses.entity.SysUser;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaService;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecondFactorAccess;
import com.ses.service.security.SecondFactorAlreadyCompletedException;
import com.ses.service.security.SecondFactorPending;
import com.ses.service.security.StaleLoginCredentialException;
import com.ses.service.security.impl.DefaultMfaRequirementPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ENT-AUTH-D A4・A5: 両要素が済んだ時に login を成立させ、途中で失敗したら session ごと使えなくする。 */
class SecondFactorLoginServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-29T01:00:00Z");

    private final PersistentSessionService persistentSessionService = mock(PersistentSessionService.class);
    private final AccountLockService accountLockService = mock(AccountLockService.class);
    private final MfaService mfaService = mock(MfaService.class);
    private final SecondFactorLoginService service = new SecondFactorLoginService(persistentSessionService,
            accountLockService, new SecondFactorAccess(new DefaultMfaRequirementPolicy(mfaService, null), mfaService, null, false), mfaService,
            Clock.fixed(NOW, ZoneOffset.UTC));
    private final SecurityContextRepository contextRepository = new DelegatingSecurityContextRepository(
            new RequestAttributeSecurityContextRepository(), new HttpSessionSecurityContextRepository());

    private SysUser user;
    private Authentication authentication;
    private MockHttpServletRequest request;
    private MockHttpSession session;

    @BeforeEach
    void setUp() {
        user = new SysUser();
        user.setId(5L);
        user.setUsername("bg-operator");
        user.setTenantId("default");
        user.setFailedCount(3);
        user.setLockedUntil(LocalDateTime.of(2026, 11, 29, 2, 0));
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        authentication = UsernamePasswordAuthenticationToken.authenticated(new LoginUser(user, authorities, "default"), null,
                authorities);
        when(mfaService.isRequired(any())).thenReturn(true);
        newSession();
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 第一要素だけのloginを成立させ失敗回数を消し証拠を置いてから前の印を消す() {
        pending(NOW.plusSeconds(600));
        String before = session.getId();

        service.complete(request, new MockHttpServletResponse(), authentication, MfaEvidenceMethod.TOTP);

        InOrder order = inOrder(persistentSessionService, accountLockService);
        order.verify(persistentSessionService).completeSecondFactor(authentication, "hash-at-first-factor");
        order.verify(accountLockService).onLoginSuccess("bg-operator");
        assertThat(user.getFailedCount()).isZero();
        assertThat(user.getLockedUntil()).isNull();
        assertThat(session.getId()).isNotEqualTo(before);
        assertThat(session.getAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE))
                .isEqualTo(new MfaSessionEvidence(5L, "default", MfaEvidenceMethod.TOTP, NOW));
        assertThat(session.getAttribute(SecondFactorPending.SESSION_ATTRIBUTE)).isNull();
        assertThat(session.getAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE)).isNull();
        assertThat(session.getAttribute("SES_SESSION_HASH")).as("行との対応の handle は session ID を替えても変えない")
                .isEqualTo("hash-at-first-factor");
    }

    @Test
    void 成立させている間は証拠がまだ無く失敗回数も消していない() {
        pending(NOW.plusSeconds(600));
        doAnswer(call -> {
            assertThat(session.getAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE)).isNull();
            assertThat(session.getAttribute(SecondFactorPending.SESSION_ATTRIBUTE)).isNotNull();
            verify(accountLockService, never()).onLoginSuccess(anyString());
            return null;
        }).when(persistentSessionService).completeSecondFactor(any(), any());
        service.complete(request, new MockHttpServletResponse(), authentication, MfaEvidenceMethod.TOTP);
        verify(persistentSessionService).completeSecondFactor(any(), any());
    }

    @Test
    void 既に済んだsessionでの確認は証拠の時刻だけを新しくし回復コードの印は消さない() {
        session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(5L, "default", MfaEvidenceMethod.TOTP, NOW.minusSeconds(3600)));
        service.complete(request, new MockHttpServletResponse(), authentication, MfaEvidenceMethod.TOTP);
        verify(persistentSessionService, never()).completeSecondFactor(any(), any());
        verify(accountLockService, never()).onLoginSuccess(anyString());
        assertThat(evidence().verifiedAt()).isEqualTo(NOW);

        session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(5L, "default", MfaEvidenceMethod.RECOVERY_CODE, NOW.minusSeconds(3600)));
        service.complete(request, new MockHttpServletResponse(), authentication, MfaEvidenceMethod.TOTP);
        assertThat(evidence().method()).isEqualTo(MfaEvidenceMethod.RECOVERY_CODE);
        assertThat(evidence().verifiedAt()).as("回復コードで入った時刻は延ばさない").isEqualTo(NOW.minusSeconds(3600));

        // 認証アプリで済んだ session を、回復コードで弱くしない（時刻も新しくしない）
        MfaSessionEvidence strong = new MfaSessionEvidence(5L, "default", MfaEvidenceMethod.TOTP, NOW.minusSeconds(3600));
        session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE, strong);
        service.complete(request, new MockHttpServletResponse(), authentication, MfaEvidenceMethod.RECOVERY_CODE);
        assertThat(evidence()).isEqualTo(strong);
    }

    /** P3-15: 並んだ別の確認が先に済ませた login の後の確認は、409 で断り、session も認証も壊さない。 */
    @Test
    void 先に済んだ確認と並んだ後の確認はsessionを壊さずに断る() {
        pending(NOW.plusSeconds(600));
        doThrow(new SecondFactorAlreadyCompletedException()).when(persistentSessionService).completeSecondFactor(any(), any());
        String id = session.getId();
        assertThatThrownBy(() -> service.complete(request, new MockHttpServletResponse(), authentication,
                MfaEvidenceMethod.TOTP)).isInstanceOf(BusinessException.class).hasMessage("error.mfa.alreadyCompleted")
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(409));
        assertThat(session.isInvalid()).isFalse();
        assertThat(session.getId()).as("成立しない確認は session ID を替えない（先に成立した応答の cookie を無効にしない）").isEqualTo(id);
        verify(persistentSessionService, never()).revokeCurrent(any(), any(), any());
        verify(accountLockService, never()).onLoginSuccess(anyString());
        assertThat(evidence()).isNull();
    }

    /** P3-2: 確認の途中で同じ session の後の login に置き換わったら、証拠を置かず、後の login の印も session も壊さない。 */
    @Test
    void 後のloginに置き換わった確認は証拠を置かず後のloginの印を消さない() {
        for (Long laterUser : List.of(6L, 5L)) {
            reset(persistentSessionService);
            newSession();
            pending(NOW.plusSeconds(600));
            SecondFactorPending later = new SecondFactorPending(laterUser, NOW.plusSeconds(600));
            String id = session.getId();
            doAnswer(call -> {
                session.setAttribute(SecondFactorPending.SESSION_ATTRIBUTE, later);
                session.setAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE, "hash-of-the-later-login");
                return null;
            }).when(persistentSessionService).completeSecondFactor(any(), any());

            assertThatThrownBy(() -> service.complete(request, new MockHttpServletResponse(), authentication,
                    MfaEvidenceMethod.TOTP)).isInstanceOf(BusinessException.class).hasMessage("error.mfa.loginExpired");

            assertThat(session.isInvalid()).as("後の login の session").isFalse();
            assertThat(session.getId()).isEqualTo(id);
            assertThat(session.getAttribute(SecondFactorPending.SESSION_ATTRIBUTE)).isEqualTo(later);
            assertThat(session.getAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE)).isEqualTo(Boolean.TRUE);
            assertThat(evidence()).isNull();
            verify(persistentSessionService).revokeLogin(authentication, "hash-at-first-factor", "SECOND_FACTOR_SUPERSEDED");
            verify(persistentSessionService, never()).revokeCurrent(any(), any(), any());
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        }
    }

    @Test
    void 証拠のあるsessionの確認の途中で後のloginに置き換わったら証拠を置かない() {
        session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(5L, "default", MfaEvidenceMethod.TOTP, NOW.minusSeconds(3600)));
        MockHttpServletRequest replacedWhileChangingId = new MockHttpServletRequest("POST", "/api/security/step-up") {
            @Override
            public String changeSessionId() {
                session.removeAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE);
                return super.changeSessionId();
            }
        };
        replacedWhileChangingId.setSession(session);
        assertThatThrownBy(() -> service.complete(replacedWhileChangingId, new MockHttpServletResponse(), authentication,
                MfaEvidenceMethod.TOTP)).isInstanceOf(BusinessException.class).hasMessage("error.mfa.loginExpired");
        assertThat(evidence()).isNull();
        assertThat(session.isInvalid()).isFalse();
    }

    @Test
    void 途中のどの失敗でもsessionと認証を残さず元の例外を投げる() {
        Map<String, Runnable> failures = new LinkedHashMap<>();
        IllegalStateException database = new IllegalStateException("DB の切替え中");
        failures.put("completeSecondFactor", () -> doThrow(database).when(persistentSessionService)
                .completeSecondFactor(any(), any()));
        failures.put("onLoginSuccess", () -> doThrow(database).when(accountLockService).onLoginSuccess(anyString()));
        for (Map.Entry<String, Runnable> entry : failures.entrySet()) {
            for (Throwable revoke : new Throwable[]{null, new IllegalStateException("revoke"), new NoClassDefFoundError("revoke")}) {
                reset(persistentSessionService, accountLockService);
                newSession();
                pending(NOW.plusSeconds(600));
                entry.getValue().run();
                if (revoke != null) {
                    doThrow(revoke).when(persistentSessionService).revokeCurrent(any(), any(), any());
                }
                Throwable thrown = catchThrowable(() -> service.complete(request, new MockHttpServletResponse(),
                        authentication, MfaEvidenceMethod.TOTP));
                assertThat(thrown).as("%s/%s", entry.getKey(), revoke).isSameAs(database);
                assertNothingRemains();
                verify(persistentSessionService).revokeCurrent(eq(request), eq(authentication), eq("SECOND_FACTOR_ABORTED"));
            }
        }
    }

    @Test
    void 失効した行_期限切れ_期限の無い必須の主体_本人でない印はsessionを破棄して401にする() {
        pending(NOW.plusSeconds(600));
        doThrow(new StaleLoginCredentialException()).when(persistentSessionService).completeSecondFactor(any(), any());
        assertLoginExpired();

        reset(persistentSessionService);
        newSession();
        pending(NOW);
        assertLoginExpired();

        newSession();
        assertLoginExpired();

        newSession();
        SecondFactorPending others = new SecondFactorPending(6L, NOW.plusSeconds(600));
        session.setAttribute(SecondFactorPending.SESSION_ATTRIBUTE, others);
        assertThatThrownBy(() -> service.complete(request, new MockHttpServletResponse(), authentication,
                MfaEvidenceMethod.TOTP)).isInstanceOf(BusinessException.class).hasMessage("error.mfa.loginExpired");
        assertThat(evidence()).isNull();
        // 別の主体の login の印がある session は、その主体のもの。壊さず、印も消さない
        assertThat(session.getAttribute(SecondFactorPending.SESSION_ATTRIBUTE)).isEqualTo(others);
        verify(persistentSessionService, never()).completeSecondFactor(any(), any());

        // 対照: 必須でない主体（bootstrap の間に事前に登録する管理者）は、第一要素の印が無くても証拠を置ける
        newSession();
        when(mfaService.isRequired(any())).thenReturn(false);
        service.complete(request, new MockHttpServletResponse(), authentication, MfaEvidenceMethod.TOTP);
        assertThat(evidence().userId()).isEqualTo(5L);
        assertThat(session.isInvalid()).isFalse();
    }

    /** #1527: 6桁で login を終えた、対象の人が選んだ時だけ、完了の前に読んだ版と確かめた日時で端末を覚える。 */
    @Test
    void 端末を覚えるのは対象の人が6桁でloginを終えた時だけで完了の前の版を使う() {
        var throttle = mock(com.ses.service.security.LoginThrottle.class);
        var policy = mock(com.ses.service.security.RememberedDevicePolicy.class);
        var audit = mock(com.ses.service.AuditLogService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "loginThrottle", throttle);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "auditLogService", audit);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "oidcSecurityProperties", new OidcSecurityProperties());
        service.setRememberedDevicePolicy(policy);
        when(policy.targets(any())).thenReturn(true);
        when(throttle.deviceGeneration(5L)).thenReturn(3);
        MockHttpServletResponse response = new MockHttpServletResponse();

        pending(NOW.plusSeconds(600));
        service.complete(request, response, authentication, MfaEvidenceMethod.TOTP, true);
        InOrder order = inOrder(throttle, persistentSessionService, audit);
        order.verify(throttle).deviceGeneration(5L);
        order.verify(persistentSessionService).completeSecondFactor(any(), any());
        order.verify(audit).recordRequired("bg-operator", "AUTH", "/api/security/mfa/verify", 200, "MFA_DEVICE_REMEMBERED", true);
        order.verify(throttle).rememberDevice(5L, 3, NOW, request, response);
        verify(throttle, never()).trustDevice(any(), any(), any());

        // 選んでいない・回復コード・対象でない人・制限の間・版が分からない・確かめられない: 今までの cookie だけを出し、login は終える
        Map<String, Runnable> refused = new LinkedHashMap<>();
        refused.put("選んでいない", () -> { });
        refused.put("回復コード", () -> { });
        refused.put("対象でない人", () -> when(policy.targets(any())).thenReturn(false));
        refused.put("登録し直した後の制限の間", () -> when(mfaService.restrictedUntil(5L)).thenReturn(LocalDateTime.of(2026, 11, 30, 1, 0)));
        refused.put("版が分からない", () -> when(throttle.deviceGeneration(5L)).thenReturn(null));
        refused.put("確かめられない", () -> when(throttle.deviceGeneration(5L)).thenThrow(new IllegalStateException("DB")));
        for (Map.Entry<String, Runnable> entry : refused.entrySet()) {
            reset(throttle, policy, audit);
            when(mfaService.restrictedUntil(5L)).thenReturn(null);
            when(policy.targets(any())).thenReturn(true);
            when(throttle.deviceGeneration(5L)).thenReturn(3);
            entry.getValue().run();
            newSession();
            pending(NOW.plusSeconds(600));
            service.complete(request, response, authentication, entry.getKey().equals("回復コード") ? MfaEvidenceMethod.RECOVERY_CODE
                    : MfaEvidenceMethod.TOTP, !entry.getKey().equals("選んでいない"));
            assertThat(evidence()).as(entry.getKey()).isNotNull();
            verify(throttle, never()).rememberDevice(any(), org.mockito.ArgumentMatchers.anyInt(), any(), any(), any());
            verify(throttle).trustDevice(5L, request, response);
        }

        // 記録を残せない時は、cookie も出さない（login は終える）
        reset(throttle, audit);
        when(throttle.deviceGeneration(5L)).thenReturn(3);
        when(policy.targets(any())).thenReturn(true);
        when(mfaService.restrictedUntil(5L)).thenReturn(null);
        doThrow(new IllegalStateException("audit")).when(audit).recordRequired(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(),
                eq("MFA_DEVICE_REMEMBERED"), org.mockito.ArgumentMatchers.anyBoolean());
        newSession();
        pending(NOW.plusSeconds(600));
        service.complete(request, response, authentication, MfaEvidenceMethod.TOTP, true);
        assertThat(evidence()).isNotNull();
        verify(throttle, never()).rememberDevice(any(), org.mockito.ArgumentMatchers.anyInt(), any(), any(), any());
    }

    /** #1527: 実物の監査で、insert の失敗と backup の書込み静止のどちらでも、記録の無い端末を覚えない（login は終える）。 */
    @Test
    void 監査を書けない時は端末を覚えずloginだけを終える() {
        var policy = mock(com.ses.service.security.RememberedDevicePolicy.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "oidcSecurityProperties", new OidcSecurityProperties());
        service.setRememberedDevicePolicy(policy);
        when(policy.targets(any())).thenReturn(true);
        for (boolean quiesced : new boolean[] {false, true}) {
            var throttle = mock(com.ses.service.security.LoginThrottle.class);
            var mapper = mock(com.ses.mapper.AuditLogMapper.class);
            var gate = mock(com.ses.backup.quiesce.BackupWriteGate.class);
            var audit = new com.ses.service.impl.AuditLogServiceImpl(mapper);
            audit.setBackupWriteGate(gate);
            if (quiesced) {
                when(gate.writesBlockedForCurrentThread()).thenReturn(true);
            } else {
                when(mapper.insert(any(com.ses.entity.AuditLog.class))).thenThrow(new IllegalStateException("DB"));
            }
            org.springframework.test.util.ReflectionTestUtils.setField(service, "loginThrottle", throttle);
            org.springframework.test.util.ReflectionTestUtils.setField(service, "auditLogService", audit);
            when(throttle.deviceGeneration(5L)).thenReturn(3);
            newSession();
            pending(NOW.plusSeconds(600));

            service.complete(request, new MockHttpServletResponse(), authentication, MfaEvidenceMethod.TOTP, true);

            assertThat(evidence()).as("静止中=%s", quiesced).isNotNull();
            verify(throttle).deviceGeneration(5L);
            verify(throttle, never()).rememberDevice(any(), org.mockito.ArgumentMatchers.anyInt(), any(), any(), any());
        }
    }

    /** #1527: 覚えた端末の login は TOTP と偽らず、1つでも欠けた時は何も置かずに false を返す。 */
    @Test
    void 覚えた端末のloginは専用の証拠を置き欠けた時は何もしない() {
        var policy = mock(com.ses.service.security.RememberedDevicePolicy.class);
        var device = new com.ses.service.security.impl.LoginDeviceCookies.Device(5L, "id", 3, NOW.minusSeconds(3600));
        assertThat(service.completeRememberedDevice(request, authentication)).as("未配線").isFalse();
        service.setRememberedDevicePolicy(policy);
        assertThat(service.completeRememberedDevice(request, authentication)).as("覚えた端末でない").isFalse();
        when(policy.rememberedDevice(authentication, request)).thenReturn(device);
        assertThat(service.completeRememberedDevice(request, authentication)).as("登録していない人").isFalse();
        verify(persistentSessionService, never()).registerRememberedDevice(any(), any(), org.mockito.ArgumentMatchers.anyInt());
        when(mfaService.isConfigured(5L)).thenReturn(true);
        assertThat(service.completeRememberedDevice(request, authentication)).as("lock の後に取り消されていた").isFalse();
        when(persistentSessionService.registerRememberedDevice(request, authentication, 3)).thenThrow(new IllegalStateException("DB"));
        assertThat(service.completeRememberedDevice(request, authentication)).as("確かめられない").isFalse();
        reset(persistentSessionService);
        when(persistentSessionService.registerRememberedDevice(request, authentication, 3)).thenThrow(new StaleLoginCredentialException());
        assertThatThrownBy(() -> service.completeRememberedDevice(request, authentication))
                .as("パスワードが変わった login は成立させない").isInstanceOf(StaleLoginCredentialException.class);
        assertThat(evidence()).isNull();
        verify(accountLockService, never()).onLoginSuccess(anyString());

        reset(persistentSessionService);
        when(persistentSessionService.registerRememberedDevice(request, authentication, 3)).thenReturn(true);
        assertThat(service.completeRememberedDevice(request, authentication)).isTrue();
        assertThat(evidence()).isEqualTo(new MfaSessionEvidence(5L, "default", MfaEvidenceMethod.REMEMBERED_DEVICE,
                NOW.minusSeconds(3600)));
        verify(accountLockService).onLoginSuccess("bg-operator");
        assertThat(user.getFailedCount()).isZero();
    }

    @Test
    void sessionの無い要求と利用者の分からない主体は成立させない() {
        MockHttpServletRequest withoutSession = new MockHttpServletRequest();
        assertThatThrownBy(() -> service.complete(withoutSession, new MockHttpServletResponse(), authentication,
                MfaEvidenceMethod.TOTP)).isInstanceOf(BusinessException.class).hasMessage("error.mfa.loginExpired");
        assertThat(withoutSession.getSession(false)).isNull();
        Authentication unknown = UsernamePasswordAuthenticationToken.authenticated("someone", null, List.of());
        assertThatThrownBy(() -> service.complete(request, new MockHttpServletResponse(), unknown, MfaEvidenceMethod.TOTP))
                .isInstanceOf(BusinessException.class);
        assertThat(session.getAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE)).isNull();
    }

    private void assertLoginExpired() {
        assertThatThrownBy(() -> service.complete(request, new MockHttpServletResponse(), authentication,
                MfaEvidenceMethod.TOTP)).isInstanceOf(BusinessException.class).hasMessage("error.mfa.loginExpired")
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(401));
        assertNothingRemains();
        verify(accountLockService, never()).onLoginSuccess(anyString());
    }

    private void assertNothingRemains() {
        assertThat(session.isInvalid()).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(contextRepository.loadDeferredContext(request).get().getAuthentication()).isNull();
    }

    private MfaSessionEvidence evidence() {
        return (MfaSessionEvidence) session.getAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE);
    }

    private void newSession() {
        session = new MockHttpSession();
        session.setAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE, "hash-at-first-factor");
        request = new MockHttpServletRequest("POST", "/api/security/mfa/verify");
        request.setSession(session);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, new MockHttpServletResponse());
    }

    private void pending(Instant deadline) {
        session.setAttribute(SecondFactorPending.SESSION_ATTRIBUTE, new SecondFactorPending(5L, deadline));
        session.setAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE, Boolean.TRUE);
    }
}
