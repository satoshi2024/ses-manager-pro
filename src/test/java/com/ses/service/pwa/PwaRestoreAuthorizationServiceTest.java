package com.ses.service.pwa;

import com.ses.common.exception.BusinessException;
import com.ses.dto.pwa.PwaRestoreConfirmRequest;
import com.ses.dto.pwa.PwaRestoreReauthenticateRequest;
import com.ses.config.LoginUser;
import com.ses.config.OidcLoginUser;
import com.ses.entity.SysUser;
import com.ses.service.pwa.PwaRestoreIdentityService.CurrentIdentity;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.NoOpPasswordEncoder;
import com.ses.config.PwaRestoreSessionListener;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.util.WebUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PwaRestoreAuthorizationServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-02T01:00:00Z");
    private final MutableClock clock = new MutableClock(NOW);
    private final PwaRestoreIdentityService identityService = mock(PwaRestoreIdentityService.class);
    private final PwaUserContextService userContextService = mock(PwaUserContextService.class);
    private final PwaRestoreFailureRecorder failureRecorder = mock(PwaRestoreFailureRecorder.class);
    private final PwaRestoreSessionRegistry registry = new PwaRestoreSessionRegistry(clock);
    private final PwaRestoreAuthorizationService service = new PwaRestoreAuthorizationService(
            identityService, userContextService, failureRecorder, registry,
            NoOpPasswordEncoder.getInstance(), clock);
    private MockHttpSession session;
    private UsernamePasswordAuthenticationToken authentication;
    private CurrentIdentity identity;

    @BeforeEach
    void setUp() {
        session = new MockHttpSession();
        session.setMaxInactiveInterval(300);
        SysUser user = new SysUser();
        user.setId(7L); user.setUsername("user-a"); user.setTenantId("tenant-a");
        user.setRole("要員"); user.setStatus(1); user.setPassword(null);
        authentication = UsernamePasswordAuthenticationToken.authenticated(
                new LoginUser(user, List.of(new SimpleGrantedAuthority("ROLE_要員")), "tenant-a"), "",
                List.of(new SimpleGrantedAuthority("ROLE_要員")));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        session.setAttribute("SPRING_SECURITY_CONTEXT", context);
        identity = new CurrentIdentity(7L, "user-a", "tenant-a", "要員", "pw", null,
                44L, 9L, Instant.parse("2026-09-01T00:00:00Z"), false);
        when(identityService.load(7L, "tenant-a")).thenReturn(identity);
    }

    @AfterEach
    void clearContext() { SecurityContextHolder.clearContext(); }

    /** ENT-AUTH-E2 P2-2: 照合の前に節流を払う。知っている送信元からの誤りは口座の停止に数えないため、無いと推測し放題になる。 */
    @Test
    void 再認証は照合の前に節流を払い上限なら照合も計数もしない() {
        com.ses.service.security.LoginThrottle throttle = mock(com.ses.service.security.LoginThrottle.class);
        service.setLoginThrottle(throttle);
        PwaRestoreReauthenticateRequest wrong = reauth(nonce(1), "scope-v2");
        wrong.setPassword("wrong");
        org.springframework.mock.web.MockHttpServletRequest http = new org.springframework.mock.web.MockHttpServletRequest();
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(http));
        try {
            assertThatThrownBy(() -> service.reauthenticate(wrong, session, authentication))
                    .hasMessage("error.pwa.restore.rejected");
            verify(failureRecorder, never()).record(any(), any());
            when(throttle.tryAcquire(com.ses.service.security.LoginThrottle.Kind.REAUTH, "user:7", http)).thenReturn(true);
            assertThatThrownBy(() -> service.reauthenticate(wrong, session, authentication))
                    .hasMessage("error.pwa.restore.rejected");
            verify(failureRecorder).record(7L, "tenant-a");
            verify(throttle, never()).succeed(any(), any(), any());
            assertThat(service.reauthenticate(reauth(nonce(1), "scope-v2"), session, authentication).proof()).isNotBlank();
            verify(throttle).succeed(com.ses.service.security.LoginThrottle.Kind.REAUTH, "user:7", http);
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    /**
     * ENT-BOOT42: Spring Security 7 の画面の login（DaoAuthenticationProvider）は権限に FACTOR_PASSWORD を足す。役割ではないため
     * 要員の再認証を拒否しない。役割が要員だけでない時は従来どおり拒否する。
     */
    @Test
    void 認証の方法の権限FACTOR_PASSWORDは役割に数えず要員以外の役割は拒否する() {
        UsernamePasswordAuthenticationToken withFactor = UsernamePasswordAuthenticationToken.authenticated(
                authentication.getPrincipal(), "", List.of(new SimpleGrantedAuthority("ROLE_要員"),
                        org.springframework.security.core.authority.FactorGrantedAuthority.fromAuthority("FACTOR_PASSWORD")));
        SecurityContextHolder.getContext().setAuthentication(withFactor);
        assertThat(service.reauthenticate(reauth(nonce(1), "scope-v2"), session, withFactor).proof()).isNotBlank();

        UsernamePasswordAuthenticationToken extraRole = UsernamePasswordAuthenticationToken.authenticated(
                authentication.getPrincipal(), "", List.of(new SimpleGrantedAuthority("ROLE_要員"),
                        new SimpleGrantedAuthority("ROLE_管理者"),
                        org.springframework.security.core.authority.FactorGrantedAuthority.fromAuthority("FACTOR_PASSWORD")));
        SecurityContextHolder.getContext().setAuthentication(extraRole);
        assertThatThrownBy(() -> service.reauthenticate(reauth(nonce(2), "scope-v2"), session, extraRole))
                .hasMessage("error.pwa.restore.rejected");
    }

    @Test
    void proofはdigestだけをsessionへ保存しconfirmで単回消費される() {
        PwaRestoreReauthenticateRequest reauth = reauth(nonce(1), "scope-v2");
        var response = service.reauthenticate(reauth, session, authentication);
        assertThat(response.proof()).hasSize(43);
        assertThat(response.toString()).doesNotContain(response.proof());
        assertThat(reauth.toString()).doesNotContain("pw");
        Object state = session.getAttribute(PwaRestoreAuthorizationService.SESSION_STATE_ATTRIBUTE);
        Object proofs = ReflectionTestUtils.getField(state, "proofs");
        assertThat(proofs.toString()).doesNotContain(response.proof(), "scope-v2");

        PwaRestoreConfirmRequest confirm = confirm(response.proof(), reauth.getDocumentNonce(), "scope-v2");
        var permit = service.confirm(confirm, session, authentication);
        assertThat(permit.userScope()).isEqualTo("scope-v2");
        assertThat(permit.toString()).doesNotContain(permit.userScope(), permit.documentNonce());
        assertThat(permit.serverTime()).isEqualTo(NOW);
        assertThat(permit.permitExpiresAt()).isEqualTo(NOW.plusSeconds(300));
        assertThatThrownBy(() -> service.confirm(confirm, session, authentication))
                .hasMessage("error.pwa.restore.rejected");
    }

    /**
     * ENT-AUTH-D A5: 第二要素の検証の後に session ID を替えると、前の ID で発行した復元の proof は使えず（取り直せる）、破棄の記録は
     * 替えた後の ID で残る。
     */
    @Test
    void session_IDを替えた後は前のproofを拒否し取り直せて破棄は替えた後のIDで記録する() {
        PwaRestoreReauthenticateRequest reauth = reauth(nonce(1), "scope-v2");
        var before = service.reauthenticate(reauth, session, authentication);
        String previousId = session.getId();
        session.changeSessionId();

        assertThatThrownBy(() -> service.confirm(confirm(before.proof(), reauth.getDocumentNonce(), "scope-v2"), session,
                authentication)).hasMessage("error.pwa.restore.rejected");
        PwaRestoreReauthenticateRequest again = reauth(nonce(2), "scope-v2");
        var after = service.reauthenticate(again, session, authentication);
        assertThat(service.confirm(confirm(after.proof(), again.getDocumentNonce(), "scope-v2"), session, authentication)
                .userScope()).isEqualTo("scope-v2");

        String currentId = session.getId();
        new PwaRestoreSessionListener(registry).sessionDestroyed(new HttpSessionEvent(session));
        assertThat(registry.isDestroyed(currentId)).isTrue();
        assertThat(registry.isDestroyed(previousId)).as("前の ID の session は存在しない").isFalse();
        assertThatThrownBy(() -> service.reauthenticate(reauth(nonce(3), "scope-v2"), session, authentication))
                .hasMessage("error.pwa.restore.rejected");
    }

    @Test
    void 正しいpasswordでも失効scope拒否し失敗加算はwrongPasswordだけ() {
        when(userContextService.assertRestoreScope("legacy-scope", "tenant-a", 7L, 9L, 44L,
                identity.linkedAt())).thenThrow(new com.ses.common.exception.BusinessException(403,
                "error.pwa.restore.rejected"));
        assertThatThrownBy(() -> service.reauthenticate(reauth(nonce(2), "legacy-scope"), session, authentication))
                .hasMessage("error.pwa.restore.rejected");
        verify(failureRecorder, never()).record(any(), any());
    }

    @Test
    void wrongPasswordは独立failureRecorderへcurrentDB主体だけを渡す() {
        PwaRestoreReauthenticateRequest bad = reauth(nonce(3), "scope-v2");
        bad.setPassword("incorrect");
        assertThatThrownBy(() -> service.reauthenticate(bad, session, authentication))
                .hasMessage("error.pwa.restore.rejected");
        verify(failureRecorder).record(7L, "tenant-a");
    }

    @Test
    void nonce再発行は旧proofを失効させ未消費proofは4件まで() {
        String sameNonce = nonce(4);
        var first = service.reauthenticate(reauth(sameNonce, "scope-v2"), session, authentication);
        var replacement = service.reauthenticate(reauth(sameNonce, "scope-v2"), session, authentication);
        assertThatThrownBy(() -> service.confirm(confirm(first.proof(), sameNonce, "scope-v2"), session, authentication))
                .hasMessage("error.pwa.restore.rejected");
        service.reauthenticate(reauth(nonce(5), "scope-v2"), session, authentication);
        service.reauthenticate(reauth(nonce(6), "scope-v2"), session, authentication);
        service.reauthenticate(reauth(nonce(7), "scope-v2"), session, authentication);
        assertThatThrownBy(() -> service.reauthenticate(reauth(nonce(8), "scope-v2"), session, authentication))
                .hasMessage("error.pwa.restore.rejected");
        assertThat(replacement.expiresAt()).isEqualTo(NOW.plusSeconds(120));
    }

    @Test
    void password変更link差替lock発生とsession破棄後のconsumeを拒否する() {
        var proof = service.reauthenticate(reauth(nonce(9), "scope-v2"), session, authentication);
        when(identityService.load(7L, "tenant-a")).thenReturn(new CurrentIdentity(7L, "user-a", "tenant-a",
                "要員", "changed", null, 44L, 9L, identity.linkedAt(), false));
        assertThatThrownBy(() -> service.confirm(confirm(proof.proof(), nonce(9), "scope-v2"), session, authentication))
                .hasMessage("error.pwa.restore.rejected");

        when(identityService.load(7L, "tenant-a")).thenReturn(identity);
        var relinkProof = service.reauthenticate(reauth(nonce(10), "scope-v2"), session, authentication);
        when(identityService.load(7L, "tenant-a")).thenReturn(new CurrentIdentity(7L, "user-a", "tenant-a",
                "要員", "pw", null, 45L, 9L, identity.linkedAt().plusSeconds(1), false));
        assertThatThrownBy(() -> service.confirm(confirm(relinkProof.proof(), nonce(10), "scope-v2"), session, authentication))
                .hasMessage("error.pwa.restore.rejected");

        when(identityService.load(7L, "tenant-a")).thenReturn(identity);
        var second = service.reauthenticate(reauth(nonce(12), "scope-v2"), session, authentication);
        registry.destroyed(session.getId());
        assertThatThrownBy(() -> service.confirm(confirm(second.proof(), nonce(12), "scope-v2"), session, authentication))
                .hasMessage("error.pwa.restore.rejected");
    }

    @Test
    void 同じproofの並行consumeは片方だけ成功する() throws Exception {
        var proof = service.reauthenticate(reauth(nonce(11), "scope-v2"), session, authentication);
        var request = confirm(proof.proof(), nonce(11), "scope-v2");
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(() -> consumeAfter(start, request));
            var b = pool.submit(() -> consumeAfter(start, request));
            start.countDown();
            int successes = (a.get(3, TimeUnit.SECONDS) ? 1 : 0) + (b.get(3, TimeUnit.SECONDS) ? 1 : 0);
            assertThat(successes).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void proofは120秒ちょうどで失効する() {
        var proof = service.reauthenticate(reauth(nonce(13), "scope-v2"), session, authentication);
        clock.set(NOW.plusSeconds(120));
        assertThatThrownBy(() -> service.confirm(confirm(proof.proof(), nonce(13), "scope-v2"),
                session, authentication)).hasMessage("error.pwa.restore.rejected");
    }

    @Test
    void DB再読込中に同nonceで再認証されたconfirmはgeneration不一致で拒否する() throws Exception {
        String documentNonce = nonce(20);
        var proof = service.reauthenticate(reauth(documentNonce, "scope-v2"), session, authentication);
        var enteredDbRead = new CountDownLatch(1);
        var releaseDbRead = new CountDownLatch(1);
        var shouldBlock = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (shouldBlock.compareAndSet(true, false)) {
                enteredDbRead.countDown();
                if (!releaseDbRead.await(3, TimeUnit.SECONDS)) throw new IllegalStateException("同期バリアがタイムアウトしました");
            }
            return identity;
        }).when(identityService).load(7L, "tenant-a");

        var pool = Executors.newSingleThreadExecutor();
        try {
            var oldConfirm = pool.submit(() -> {
                SecurityContextHolder.setContext(contextFor(authentication));
                try {
                    return service.confirm(confirm(proof.proof(), documentNonce, "scope-v2"), session, authentication);
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            assertThat(enteredDbRead.await(2, TimeUnit.SECONDS)).isTrue();
            var replacement = service.reauthenticate(reauth(documentNonce, "scope-v2"), session, authentication);
            releaseDbRead.countDown();
            assertRejectedFuture(oldConfirm);
            assertThat(service.confirm(confirm(replacement.proof(), documentNonce, "scope-v2"), session, authentication)
                    .userScope()).isEqualTo("scope-v2");
        } finally {
            releaseDbRead.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void DB再読込中にproof期限へ達したconfirmは最終検査で拒否する() throws Exception {
        String documentNonce = nonce(21);
        var proof = service.reauthenticate(reauth(documentNonce, "scope-v2"), session, authentication);
        var enteredDbRead = new CountDownLatch(1);
        var releaseDbRead = new CountDownLatch(1);
        var shouldBlock = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (shouldBlock.compareAndSet(true, false)) {
                enteredDbRead.countDown();
                if (!releaseDbRead.await(3, TimeUnit.SECONDS)) throw new IllegalStateException("同期バリアがタイムアウトしました");
            }
            return identity;
        }).when(identityService).load(7L, "tenant-a");

        var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = pool.submit(() -> {
                SecurityContextHolder.setContext(contextFor(authentication));
                try {
                    return service.confirm(confirm(proof.proof(), documentNonce, "scope-v2"), session, authentication);
                } finally {
                    SecurityContextHolder.clearContext();
                }
            });
            assertThat(enteredDbRead.await(2, TimeUnit.SECONDS)).isTrue();
            clock.set(NOW.plusSeconds(120));
            releaseDbRead.countDown();
            assertRejectedFuture(pending);
            assertThat((Map<?, ?>) ReflectionTestUtils.getField(session.getAttribute(
                    PwaRestoreAuthorizationService.SESSION_STATE_ATTRIBUTE), "permits")).isEmpty();
        } finally {
            releaseDbRead.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void activePermit数を制限し期限切れnonce状態を多回復元後に回収する() {
        for (int i = 30; i < 34; i++) {
            String value = nonce(i);
            var proof = service.reauthenticate(reauth(value, "scope-v2"), session, authentication);
            service.confirm(confirm(proof.proof(), value, "scope-v2"), session, authentication);
        }
        assertThatThrownBy(() -> service.reauthenticate(reauth(nonce(34), "scope-v2"), session, authentication))
                .isInstanceOfSatisfying(BusinessException.class, error -> {
                    assertThat(error.getCode()).isEqualTo(403);
                    assertThat(error.getMessage()).isEqualTo("error.pwa.restore.rejected");
                });

        for (int i = 35; i < 55; i++) {
            clock.set(clock.instant().plusSeconds(901));
            String value = nonce(i);
            var proof = service.reauthenticate(reauth(value, "scope-v2"), session, authentication);
            service.confirm(confirm(proof.proof(), value, "scope-v2"), session, authentication);
            Object state = session.getAttribute(PwaRestoreAuthorizationService.SESSION_STATE_ATTRIBUTE);
            assertThat(((Map<?, ?>) ReflectionTestUtils.getField(state, "permits"))).hasSize(1);
            assertThat(((Map<?, ?>) ReflectionTestUtils.getField(state, "nonceGenerations"))).hasSize(1);
            assertThat(((java.util.Set<?>) ReflectionTestUtils.getField(state, "claims"))).isEmpty();
        }
    }

    @Test
    void nonceScope認証主体またはconsume時lockが変わるとproofを拒否する() {
        var wrongNonce = service.reauthenticate(reauth(nonce(15), "scope-v2"), session, authentication);
        assertThatThrownBy(() -> service.confirm(confirm(wrongNonce.proof(), nonce(16), "scope-v2"),
                session, authentication)).hasMessage("error.pwa.restore.rejected");

        var wrongScope = service.reauthenticate(reauth(nonce(17), "scope-v2"), session, authentication);
        assertThatThrownBy(() -> service.confirm(confirm(wrongScope.proof(), nonce(17), "scope-other"),
                session, authentication)).hasMessage("error.pwa.restore.rejected");

        var changedAuthProof = service.reauthenticate(reauth(nonce(18), "scope-v2"), session, authentication);
        var replacementAuth = UsernamePasswordAuthenticationToken.authenticated(
                new LoginUser(userForAuthentication(), List.of(new SimpleGrantedAuthority("ROLE_要員")), "tenant-a"), "",
                List.of(new SimpleGrantedAuthority("ROLE_要員")));
        SecurityContext changedContext = SecurityContextHolder.createEmptyContext();
        changedContext.setAuthentication(replacementAuth);
        SecurityContextHolder.setContext(changedContext);
        assertThatThrownBy(() -> service.confirm(confirm(changedAuthProof.proof(), nonce(18), "scope-v2"),
                session, replacementAuth)).hasMessage("error.pwa.restore.rejected");

        SecurityContextHolder.setContext(contextFor(authentication));
        var lockProof = service.reauthenticate(reauth(nonce(19), "scope-v2"), session, authentication);
        when(identityService.load(7L, "tenant-a")).thenReturn(new CurrentIdentity(7L, "user-a", "tenant-a",
                "要員", "pw", java.time.LocalDateTime.ofInstant(NOW.plusSeconds(1800), ZoneOffset.UTC),
                44L, 9L, identity.linkedAt(), true));
        // 再認証の後に他人の誤りで起きた停止は、確認済みの本人の復元を止めない（ENT-AUTH-E B1）
        service.confirm(confirm(lockProof.proof(), nonce(19), "scope-v2"), session, authentication);
    }

    @Test
    void logoutListenerはconfirmと共通mutexを待ってsession世代を失効させる() throws Exception {
        var proof = service.reauthenticate(reauth(nonce(14), "scope-v2"), session, authentication);
        var acquired = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var listenerStarted = new CountDownLatch(1);
        var listenerThread = new AtomicReference<Thread>();
        var pool = Executors.newFixedThreadPool(2);
        try {
            var holder = pool.submit(() -> {
                synchronized (WebUtils.getSessionMutex(session)) {
                    acquired.countDown();
                    release.await();
                }
                return null;
            });
            assertThat(acquired.await(2, TimeUnit.SECONDS)).isTrue();
            var logout = pool.submit(() -> {
                listenerThread.set(Thread.currentThread());
                listenerStarted.countDown();
                new PwaRestoreSessionListener(registry).sessionDestroyed(new HttpSessionEvent(session));
            });
            assertThat(listenerStarted.await(2, TimeUnit.SECONDS)).isTrue();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (listenerThread.get().getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                Thread.yield();
            }
            assertThat(listenerThread.get().getState()).isEqualTo(Thread.State.BLOCKED);
            assertThat(registry.isDestroyed(session.getId())).isFalse();
            release.countDown();
            holder.get(2, TimeUnit.SECONDS);
            logout.get(2, TimeUnit.SECONDS);
            assertThat(registry.isDestroyed(session.getId())).isTrue();
            assertThatThrownBy(() -> service.confirm(confirm(proof.proof(), nonce(14), "scope-v2"),
                    session, authentication)).hasMessage("error.pwa.restore.rejected");
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    private static void assertRejectedFuture(java.util.concurrent.Future<?> future) throws Exception {
        assertThatThrownBy(() -> future.get(3, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .satisfies(thrown -> {
                    Throwable cause = thrown.getCause();
                    assertThat(cause).isInstanceOfSatisfying(BusinessException.class, error -> {
                        assertThat(error.getCode()).isEqualTo(403);
                        assertThat(error.getMessage()).isEqualTo("error.pwa.restore.rejected");
                    });
                });
    }

    private boolean consumeAfter(CountDownLatch start, PwaRestoreConfirmRequest request) throws Exception {
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        start.await();
        try {
            synchronized (WebUtils.getSessionMutex(session)) {
                service.confirm(request, session, authentication);
            }
            return true;
        } catch (RuntimeException rejected) {
            return false;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void oidcSessionの再認証はパスワード照合前に専用keyで拒否し失敗回数を加算しない() {
        OAuth2AuthenticationToken oidc = oidcAuthentication();
        SecurityContext oidcContext = SecurityContextHolder.createEmptyContext();
        oidcContext.setAuthentication(oidc);
        SecurityContextHolder.setContext(oidcContext);
        session.setAttribute("SPRING_SECURITY_CONTEXT", oidcContext);

        // 要員がIdPのパスワード等を入力し続けても、lock閾値（5回）を超えて失敗として数えない。
        for (int attempt = 0; attempt < 6; attempt++) {
            PwaRestoreReauthenticateRequest wrong = reauth(nonce(40 + attempt), "scope-v2");
            wrong.setPassword("idp-password-" + attempt);
            assertThatThrownBy(() -> service.reauthenticate(wrong, session, oidc))
                    .isInstanceOf(PwaRestoreReauthUnsupportedException.class)
                    .hasMessage("error.pwa.restore.reauthUnsupported");
        }
        // ローカルDBのパスワードと一致する値でも、OIDC sessionではproofを発行しない。
        assertThatThrownBy(() -> service.reauthenticate(reauth(nonce(46), "scope-v2"), session, oidc))
                .isInstanceOf(PwaRestoreReauthUnsupportedException.class)
                .hasMessage("error.pwa.restore.reauthUnsupported");

        verify(failureRecorder, never()).record(any(), any());
        verify(identityService, never()).load(any(), any());
        verify(userContextService, never()).assertRestoreScope(any(), any(), any(), any(), any(), any());
        assertThat(session.getAttribute(PwaRestoreAuthorizationService.SESSION_STATE_ATTRIBUTE)).isNull();
    }

    @Test
    void oidcSessionのconfirmはproofを消費する前に専用keyで拒否する() {
        var proof = service.reauthenticate(reauth(nonce(47), "scope-v2"), session, authentication);
        OAuth2AuthenticationToken oidc = oidcAuthentication();
        SecurityContext oidcContext = SecurityContextHolder.createEmptyContext();
        oidcContext.setAuthentication(oidc);
        SecurityContextHolder.setContext(oidcContext);

        assertThatThrownBy(() -> service.confirm(confirm(proof.proof(), nonce(47), "scope-v2"), session, oidc))
                .isInstanceOf(PwaRestoreReauthUnsupportedException.class)
                .hasMessage("error.pwa.restore.reauthUnsupported");
        verify(failureRecorder, never()).record(any(), any());

        // 拒否はproof検証より前なので、元のローカルパスワードsessionのproofは消費されていない。
        SecurityContextHolder.setContext(contextFor(authentication));
        var permit = service.confirm(confirm(proof.proof(), nonce(47), "scope-v2"), session, authentication);
        assertThat(permit.userScope()).isEqualTo("scope-v2");
    }

    @Test
    void 復元可否はserver側Authenticationの型だけで判定しfailClosedにする() {
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(authentication)).isTrue();
        OAuth2AuthenticationToken oidc = oidcAuthentication();
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(oidc)).isFalse();
        // OIDCのprincipalを入れたform系tokenも、ローカルパスワードで認証したsessionとはみなさない。
        OidcLoginUser oidcPrincipal = (OidcLoginUser) oidc.getPrincipal();
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(
                UsernamePasswordAuthenticationToken.authenticated(oidcPrincipal, "", oidcPrincipal.getAuthorities())))
                .isFalse();
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(
                UsernamePasswordAuthenticationToken.authenticated("user-a", "",
                        List.of(new SimpleGrantedAuthority("ROLE_要員"))))).isFalse();
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(
                UsernamePasswordAuthenticationToken.unauthenticated(
                        new LoginUser(userForAuthentication(), List.of(new SimpleGrantedAuthority("ROLE_要員")),
                                "tenant-a"), "pw"))).isFalse();
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(
                new AnonymousAuthenticationToken("pwa-test", "anonymousUser",
                        List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))))).isFalse();
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(null)).isFalse();
    }

    @Test
    void breakGlassとbootstrapのsessionはローカルパスワードでも復元対象にせず失敗回数を加算しない() {
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(authentication, session)).isTrue();

        MockHttpSession breakGlass = new MockHttpSession();
        breakGlass.setAttribute("SPRING_SECURITY_CONTEXT", contextFor(authentication));
        breakGlass.setAttribute(com.ses.service.security.BreakGlassService.INCIDENT_ID_ATTRIBUTE, 99L);
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(authentication, breakGlass)).isFalse();
        PwaRestoreReauthenticateRequest wrong = reauth(nonce(48), "scope-v2");
        wrong.setPassword("incorrect");
        assertThatThrownBy(() -> service.reauthenticate(wrong, breakGlass, authentication))
                .isInstanceOf(PwaRestoreReauthUnsupportedException.class)
                .hasMessage("error.pwa.restore.reauthUnsupported");

        MockHttpSession bootstrap = new MockHttpSession();
        bootstrap.setAttribute("SPRING_SECURITY_CONTEXT", contextFor(authentication));
        bootstrap.setAttribute(com.ses.config.ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE);
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(authentication, bootstrap)).isFalse();
        assertThatThrownBy(() -> service.confirm(confirm("p".repeat(43), nonce(49), "scope-v2"), bootstrap, authentication))
                .isInstanceOf(PwaRestoreReauthUnsupportedException.class);

        MockHttpSession invalidated = new MockHttpSession();
        invalidated.invalidate();
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(authentication, invalidated)).isFalse();
        // sessionを確かめられない場合もfail-closed（R2-P3-1）。
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(authentication, null)).isFalse();
        verify(failureRecorder, never()).record(any(), any());
        verify(identityService, never()).load(any(), any());
    }

    /**
     * ENT-AUTH-F1 裁定7: 回復コードで入った session は復元に使えない。prod の LOCAL の方式（{@code requireTotp}）は、認証アプリ（TOTP）で
     * 確かめた session だけ。方式の判定を配線した service も同じ判定で拒む。
     */
    @Test
    void 回復コードのsessionは復元できずLOCALの方式は認証アプリで確かめたsessionだけ() {
        MockHttpSession recovery = new MockHttpSession();
        recovery.setAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE,
                new com.ses.service.security.MfaSessionEvidence(7L, "tenant-a",
                        com.ses.service.security.MfaEvidenceMethod.RECOVERY_CODE, NOW));
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(authentication, recovery)).isFalse();
        MockHttpSession totp = new MockHttpSession();
        totp.setAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE,
                new com.ses.service.security.MfaSessionEvidence(7L, "tenant-a",
                        com.ses.service.security.MfaEvidenceMethod.TOTP, NOW));
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(authentication, totp, true)).isTrue();
        MockHttpSession remembered = new MockHttpSession();
        remembered.setAttribute(com.ses.service.security.MfaSessionEvidence.SESSION_ATTRIBUTE,
                new com.ses.service.security.MfaSessionEvidence(7L, "tenant-a",
                        com.ses.service.security.MfaEvidenceMethod.REMEMBERED_DEVICE, NOW));
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(authentication, remembered, true))
                .as("覚えた端末の要員（#1527）").isTrue();
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(authentication, session, true))
                .as("第二要素の証拠の無い session").isFalse();
        assertThat(PwaRestoreAuthorizationService.supportsPasswordReauthentication(authentication, session, false)).isTrue();

        com.ses.service.security.PrivilegedSessionPolicy local = mock(com.ses.service.security.PrivilegedSessionPolicy.class);
        when(local.localProduction()).thenReturn(true);
        service.setPrivilegedSessionPolicy(local);
        assertThat(service.restoreAvailable(authentication, totp)).isTrue();
        assertThat(service.restoreAvailable(authentication, session)).isFalse();
        PwaRestoreReauthenticateRequest request = reauth(nonce(50), "scope-v2");
        assertThatThrownBy(() -> service.reauthenticate(request, session, authentication))
                .isInstanceOf(PwaRestoreReauthUnsupportedException.class);
        verify(identityService, never()).load(any(), any());
    }

    private static OAuth2AuthenticationToken oidcAuthentication() {
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_要員"));
        OidcIdToken idToken = OidcIdToken.withTokenValue("pwa-restore-test-id-token")
                .subject("idp-subject-7").issuer("https://idp.invalid/tenant-a")
                .issuedAt(NOW).expiresAt(NOW.plusSeconds(300)).build();
        OidcLoginUser principal = new OidcLoginUser(userForAuthentication(),
                new DefaultOidcUser(authorities, idToken), authorities);
        return new OAuth2AuthenticationToken(principal, authorities, "enterprise");
    }

    private static PwaRestoreReauthenticateRequest reauth(String nonce, String scope) {
        var request = new PwaRestoreReauthenticateRequest();
        request.setPassword("pw"); request.setDocumentNonce(nonce); request.setUserScope(scope);
        return request;
    }

    private static PwaRestoreConfirmRequest confirm(String proof, String nonce, String scope) {
        var request = new PwaRestoreConfirmRequest();
        request.setProof(proof); request.setDocumentNonce(nonce); request.setUserScope(scope);
        return request;
    }

    private static SecurityContext contextFor(UsernamePasswordAuthenticationToken auth) {
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        return context;
    }

    private static SysUser userForAuthentication() {
        SysUser user = new SysUser();
        user.setId(7L); user.setUsername("user-a"); user.setTenantId("tenant-a"); user.setRole("要員");
        user.setStatus(1);
        return user;
    }

    private static String nonce(int seed) {
        byte[] bytes = new byte[16]; bytes[0] = (byte) seed;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static final class MutableClock extends Clock {
        private volatile Instant instant;
        private MutableClock(Instant instant) { this.instant = instant; }
        void set(Instant value) { instant = value; }
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }
}
