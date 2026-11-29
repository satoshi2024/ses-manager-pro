package com.ses.config;

import com.ses.common.exception.BusinessException;
import com.ses.entity.SysUser;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaService;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.PersistentSessionService;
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
            accountLockService, new DefaultMfaRequirementPolicy(mfaService, null), Clock.fixed(NOW, ZoneOffset.UTC));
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
        order.verify(persistentSessionService).completeSecondFactor(request, authentication);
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
        session.setAttribute(SecondFactorPending.SESSION_ATTRIBUTE, new SecondFactorPending(6L, NOW.plusSeconds(600)));
        assertLoginExpired();
        verify(persistentSessionService, never()).completeSecondFactor(any(), any());

        // 対照: 必須でない主体（bootstrap の間に事前に登録する管理者）は、第一要素の印が無くても証拠を置ける
        newSession();
        when(mfaService.isRequired(any())).thenReturn(false);
        service.complete(request, new MockHttpServletResponse(), authentication, MfaEvidenceMethod.TOTP);
        assertThat(evidence().userId()).isEqualTo(5L);
        assertThat(session.isInvalid()).isFalse();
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
