package com.ses.service.pwa;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.config.LoginUser;
import com.ses.config.OidcLoginUser;
import com.ses.config.ProductionBootstrapMode;
import com.ses.dto.pwa.PwaRestoreConfirmRequest;
import com.ses.dto.pwa.PwaRestorePermitResponse;
import com.ses.dto.pwa.PwaRestoreProofResponse;
import com.ses.dto.pwa.PwaRestoreReauthenticateRequest;
import com.ses.service.pwa.PwaRestoreIdentityService.CurrentIdentity;
import com.ses.service.security.BreakGlassService;
import com.ses.service.security.LoginThrottle;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.FactorGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.util.WebUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** document単位の短命proofをsession内だけで発行・消費するNF04専用認可境界。 */
@Service
@RequiredArgsConstructor
public class PwaRestoreAuthorizationService {
    public static final String SESSION_STATE_ATTRIBUTE = PwaRestoreAuthorizationService.class.getName() + ".STATE";
    private static final String SECURITY_CONTEXT_ATTRIBUTE = "SPRING_SECURITY_CONTEXT";
    private static final Pattern NONCE = Pattern.compile("^[A-Za-z0-9_-]{22,128}$");
    private static final Pattern PROOF = Pattern.compile("^[A-Za-z0-9_-]{43}$");
    private static final Duration PROOF_TTL = Duration.ofSeconds(120);
    private static final Duration PERMIT_TTL = Duration.ofMinutes(15);
    private static final int MAX_PROOFS = 4;
    private static final int MAX_PERMITS = 4;
    private static final int MAX_CONFIRM_CLAIMS = 4;
    private static final int MAX_TRACKED_NONCES = MAX_PROOFS + MAX_PERMITS + MAX_CONFIRM_CLAIMS;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final PwaRestoreIdentityService identityService;
    private final PwaUserContextService userContextService;
    private final PwaRestoreFailureRecorder failureRecorder;
    private final PwaRestoreSessionRegistry sessionRegistry;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    /** 照合の前の節流。未配線（単体の生成）なら使わない。 */
    private LoginThrottle loginThrottle;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLoginThrottle(LoginThrottle loginThrottle) {
        this.loginThrottle = loginThrottle;
    }

    /**
     * このsessionがローカルパスワードの再確認で下書きを復元できるか（NF04 P1-N4-1 方案A）。
     *
     * <p>判定はserver側のsessionに保存された {@link Authentication} の型だけで行い、client申告
     * （header・body・localStorage等）は使わない。{@link Authentication} を作るのはserver側のlogin処理だけである。</p>
     * <ul>
     *   <li>form login（{@code SecurityConfig} の formLogin → {@code CustomUserDetailsService}）:
     *       {@link UsernamePasswordAuthenticationToken} + {@link LoginUser}。ローカルパスワードで認証済みなので復元できる。</li>
     *   <li>OIDC login（{@code SecurityConfig} の oauth2Login → {@code OidcLoginUserService}）:
     *       {@code OAuth2AuthenticationToken} + {@link OidcLoginUser}。ローカルパスワードを使っていないため復元できない。</li>
     *   <li>上記以外の型（未認証・匿名・将来の別方式）: 復元できない側に倒す（fail-closed）。</li>
     * </ul>
     */
    public static boolean supportsPasswordReauthentication(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication instanceof UsernamePasswordAuthenticationToken)) return false;
        Object principal = authentication.getPrincipal();
        return principal instanceof LoginUser && !(principal instanceof OidcLoginUser);
    }

    /**
     * {@link #supportsPasswordReauthentication(Authentication)} に加え、break-glass・本番初回bootstrapのsessionを除く
     * （W3-09 P3-1、多層防御）。どちらもローカルパスワードのform loginだが、事故対応・初期構築用の共用・期限付き資格情報であり、
     * 要員本人の本人確認には使わない（いずれも {@code /api/my/**} は {@code hasRole('要員')} で既に届かない）。
     * 印はserverが立てるsession属性（{@link BreakGlassService#INCIDENT_ID_ATTRIBUTE}、
     * {@link ProductionBootstrapMode#SESSION_ATTRIBUTE}）だけを見る。sessionが無い・破棄済みの場合も復元できない側に倒す
     * （fail-closed。W3-09 R2-P3-1）。
     */
    public static boolean supportsPasswordReauthentication(Authentication authentication, HttpSession session) {
        return supportsPasswordReauthentication(authentication, session, false);
    }

    /**
     * {@link #supportsPasswordReauthentication(Authentication, HttpSession)} に加え、認証の強さ（ENT-AUTH-F1 裁定7。
     * {@code AuthenticationAssuranceResolver} の判定）を見る。回復コードで入った session は復元に使えない（認証アプリを失った人が
     * 登録し直すための session で、本人の下書きを開く確認にしない）。{@code requireTotp}（prod の LOCAL の方式）なら、認証アプリ（TOTP）で
     * 確かめた session だけ。
     */
    public static boolean supportsPasswordReauthentication(Authentication authentication, HttpSession session,
                                                           boolean requireTotp) {
        if (!supportsPasswordReauthentication(authentication) || session == null) return false;
        try {
            if (session.getAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE) != null
                    || ProductionBootstrapMode.isBootstrapSession(session)) return false;
        } catch (IllegalStateException invalidated) {
            return false;
        }
        com.ses.service.security.AuthenticationAssurance.Level level =
                ASSURANCE.resolve(authentication, session).level();
        return switch (level) {
            case LOCAL_RECOVERY_CODE -> false;
            // 覚えた端末の要員も、復元の時にパスワードを確かめ直せば戻せる（#1527）
            case LOCAL_TOTP, LOCAL_REMEMBERED_DEVICE -> true;
            case NONE, IDP_MFA -> !requireTotp;
        };
    }

    /** 認証の強さの唯一の判定（状態を持たない）。 */
    private static final com.ses.service.security.AuthenticationAssuranceResolver ASSURANCE =
            new com.ses.service.security.impl.SessionAuthenticationAssuranceResolver();

    /** prod の LOCAL の方式なら TOTP の session を求める（未配線なら求めない）。 */
    private com.ses.service.security.PrivilegedSessionPolicy sessionPolicy;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPrivilegedSessionPolicy(com.ses.service.security.PrivilegedSessionPolicy sessionPolicy) {
        this.sessionPolicy = sessionPolicy;
    }

    /** この session で復元できるか（画面の表示と復元の API が同じ判定を使う）。 */
    public boolean restoreAvailable(Authentication authentication, HttpSession session) {
        return supportsPasswordReauthentication(authentication, session,
                sessionPolicy != null && sessionPolicy.localProduction());
    }

    public PwaRestoreProofResponse reauthenticate(PwaRestoreReauthenticateRequest request,
                                                   HttpSession session, Authentication authentication) {
        // OIDC等のsessionは、パスワード照合・失敗回数加算（AccountLock）・DB読取より前に専用codeで拒否する。
        rejectUnlessPasswordReauthentication(authentication, session);
        if (request == null || request.getPassword() == null || request.getPassword().isEmpty()
                || request.getPassword().length() > 1024) reject();
        validateBoundary(request.getDocumentNonce(), request.getUserScope(), session, authentication);
        Object sessionMutex = sessionMutexOrReject(session);
        String tenantId = SecurityUtils.currentTenantId();
        Long userId = SecurityUtils.currentUserId();
        CurrentIdentity identity = loadIdentity(userId, tenantId);
        if (!isEligible(identity, userId, tenantId) || !isCurrentAuthentication(authentication, identity)) {
            reject();
        }
        if (identity.locked()) reject();
        // 照合の前に1回分を払う（知っている送信元からの誤りは口座の停止に数えないため、節流が無いと推測し放題になる。ENT-AUTH-E2 P2-2）
        HttpServletRequest current = loginThrottle == null ? null : LoginThrottle.currentRequest();
        String account = "user:" + userId;
        if (current != null && !loginThrottle.tryAcquire(LoginThrottle.Kind.REAUTH, account, current)) {
            reject();
        }
        boolean passwordMatches;
        try {
            passwordMatches = passwordEncoder.matches(request.getPassword(), identity.passwordHash());
        } catch (RuntimeException e) {
            throw BusinessException.of(503, "error.pwa.restore.unavailable");
        }
        if (!passwordMatches) {
            try {
                failureRecorder.record(userId, tenantId);
            } catch (RuntimeException e) {
                throw BusinessException.of(503, "error.pwa.restore.unavailable");
            }
            reject();
        }
        if (current != null) {
            loginThrottle.succeed(LoginThrottle.Kind.REAUTH, account, current);
        }
        userContextService.assertRestoreScope(request.getUserScope(), tenantId, userId,
                identity.engineerId(), identity.linkId(), identity.linkedAt());

        String nonceHash = digest(request.getDocumentNonce());
        String scopeHash = digest(request.getUserScope());
        String rawProof = randomProof();
        String proofHash = digest(rawProof);
        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plus(PROOF_TTL);
        String sessionId = sessionIdOrReject(session);
        AuthSnapshot authSnapshot = snapshot(authentication);
        ProofEntry entry = new ProofEntry(proofHash, nonceHash, scopeHash, sessionId, userId, tenantId,
                identity.engineerId(), identity.linkId(), identity.linkedAt(), identity.role(),
                digest(identity.passwordHash()), issuedAt, expiresAt, authentication, authSnapshot);
        // current identity readerのREQUIRES_NEW transactionがcommitしてからsessionへproofを登録する。
        CurrentIdentity reloaded = loadIdentity(userId, tenantId);
        if (!sameIdentity(identity, reloaded) || !isCurrentAuthentication(authentication, reloaded)
                || !sessionStillAuthenticated(session, sessionId, authentication)
                || sessionRegistry.isDestroyed(sessionId)) reject();
        synchronized (sessionMutex) {
            if (sessionRegistry.isDestroyed(sessionId)
                    || !sessionStillAuthenticated(session, sessionId, authentication)) reject();
            try {
                SessionState state = state(session, true);
                purge(state, clock.instant());
                state.proofs.values().removeIf(old -> old.nonceHash.equals(nonceHash));
                state.permits.values().removeIf(old -> old.nonceHash.equals(nonceHash));
                pruneNonceGenerations(state);
                if (state.proofs.size() >= MAX_PROOFS) reject();
                if (state.permits.size() >= MAX_PERMITS) reject();
                if (!state.nonceGenerations.containsKey(nonceHash)
                        && state.nonceGenerations.size() >= MAX_TRACKED_NONCES) reject();
                long generation = nextGeneration(state);
                state.generationCounter = generation;
                state.nonceGenerations.put(nonceHash, generation);
                entry.generation = generation;
                state.proofs.put(proofHash, entry);
                session.setAttribute(SESSION_STATE_ATTRIBUTE, state);
            } catch (IllegalStateException e) {
                reject();
            }
        }
        return new PwaRestoreProofResponse(rawProof, expiresAt);
    }

    public PwaRestorePermitResponse confirm(PwaRestoreConfirmRequest request,
                                            HttpSession session, Authentication authentication) {
        // proofはローカルパスワードsessionでしか発行しないが、confirmも同じ判定で先に拒否する。
        rejectUnlessPasswordReauthentication(authentication, session);
        if (request == null) reject();
        validateBoundary(request.getDocumentNonce(), request.getUserScope(), session, authentication);
        Object sessionMutex = sessionMutexOrReject(session);
        if (request.getProof() == null || !PROOF.matcher(request.getProof()).matches()) reject();
        String sessionId = sessionIdOrReject(session);
        String proofHash = digest(request.getProof());
        String nonceHash = digest(request.getDocumentNonce());
        String scopeHash = digest(request.getUserScope());
        ProofEntry entry;
        long claimedGeneration;
        synchronized (sessionMutex) {
            if (sessionRegistry.isDestroyed(sessionId) || !sessionStillAuthenticated(session, sessionId, authentication)) {
                reject();
            }
            try {
                SessionState state = state(session, false);
                if (state == null) reject();
                purge(state, clock.instant());
                entry = state.proofs.remove(proofHash);
                session.setAttribute(SESSION_STATE_ATTRIBUTE, state);
                if (entry == null || !entry.expiresAt.isAfter(clock.instant())
                        || !entry.sessionId.equals(sessionId) || entry.authentication != authentication
                        || !entry.authSnapshot.equals(snapshot(authentication))
                        || !constantTimeEquals(entry.nonceHash, nonceHash)
                        || !constantTimeEquals(entry.scopeHash, scopeHash)) reject();
                claimedGeneration = state.nonceGenerations.getOrDefault(nonceHash, 0L);
                if (entry.generation != claimedGeneration) reject();
                if (state.claims.size() >= MAX_CONFIRM_CLAIMS || !state.claims.add(nonceHash)) reject();
            } catch (IllegalStateException invalidated) {
                reject();
                throw invalidated;
            }
        }

        try {
            CurrentIdentity current = loadIdentity(entry.userId, entry.tenantId);
            if (!sameBinding(entry, current)
                    || !constantTimeEquals(entry.passwordFingerprint, digest(current.passwordHash()))
                    || !isCurrentAuthentication(authentication, current)) reject();
            userContextService.assertRestoreScope(request.getUserScope(), entry.tenantId, entry.userId,
                    entry.engineerId, entry.linkId, entry.linkedAt);

            Instant now = clock.instant();
            int maxInactive = maxInactiveIntervalOrReject(session, sessionId, authentication);
            Instant sessionExpiry = maxInactive <= 0 ? now.plus(PERMIT_TTL) : now.plusSeconds(maxInactive);
            Instant permitExpiresAt = now.plus(PERMIT_TTL);
            if (sessionExpiry.isBefore(permitExpiresAt)) permitExpiresAt = sessionExpiry;
            if (!permitExpiresAt.isAfter(now)) reject();
            synchronized (sessionMutex) {
                Instant finalNow = clock.instant();
                try {
                    SessionState state = state(session, false);
                    if (state == null || !entry.expiresAt.isAfter(finalNow)
                            || state.nonceGenerations.getOrDefault(nonceHash, 0L) != claimedGeneration
                            || sessionRegistry.isDestroyed(sessionId)
                            || !sessionStillAuthenticated(session, sessionId, authentication)
                            || entry.authentication != authentication
                            || !entry.authSnapshot.equals(snapshot(authentication))
                            || !isCurrentAuthentication(authentication, current)) reject();
                    if (!permitExpiresAt.isAfter(finalNow)) reject();
                    state.permits.values().removeIf(old -> old.nonceHash.equals(nonceHash));
                    if (state.permits.size() >= MAX_PERMITS) reject();
                    state.permits.put(nonceHash, new PermitEntry(nonceHash, scopeHash, entry.userId,
                            entry.tenantId, entry.engineerId, entry.linkId, permitExpiresAt));
                    session.setAttribute(SESSION_STATE_ATTRIBUTE, state);
                } catch (IllegalStateException invalidated) {
                    reject();
                    throw invalidated;
                }
            }
            return new PwaRestorePermitResponse(request.getDocumentNonce(), request.getUserScope(), now, permitExpiresAt);
        } finally {
            synchronized (sessionMutex) {
                try {
                    SessionState state = state(session, false);
                    if (state != null) {
                        state.claims.remove(nonceHash);
                        purge(state, clock.instant());
                        session.setAttribute(SESSION_STATE_ATTRIBUTE, state);
                    }
                } catch (IllegalStateException ignored) {
                    // invalidate済sessionは状態ごと破棄される。
                }
            }
        }
    }

    private void rejectUnlessPasswordReauthentication(Authentication authentication, HttpSession session) {
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) reject();
        if (!restoreAvailable(authentication, session)) throw new PwaRestoreReauthUnsupportedException();
    }

    private static void validateBoundary(String documentNonce, String userScope, HttpSession session,
                                         Authentication authentication) {
        if (session == null || authentication == null || !authentication.isAuthenticated()
                || userScope == null || userScope.length() > 4096 || documentNonce == null
                || !NONCE.matcher(documentNonce).matches()) reject();
        try {
            byte[] nonce = Base64.getUrlDecoder().decode(documentNonce);
            if (nonce.length < 16 || !Base64.getUrlEncoder().withoutPadding().encodeToString(nonce)
                    .equals(documentNonce)) reject();
        } catch (IllegalArgumentException e) {
            reject();
        }
    }

    private static Object sessionMutexOrReject(HttpSession session) {
        try {
            return WebUtils.getSessionMutex(session);
        } catch (IllegalStateException invalidated) {
            reject();
            return session;
        }
    }

    private static String sessionIdOrReject(HttpSession session) {
        try {
            return session.getId();
        } catch (IllegalStateException invalidated) {
            reject();
            return "";
        }
    }

    private int maxInactiveIntervalOrReject(HttpSession session, String sessionId,
                                            Authentication authentication) {
        if (sessionRegistry.isDestroyed(sessionId) || !sessionStillAuthenticated(session, sessionId, authentication)) {
            reject();
        }
        try {
            return session.getMaxInactiveInterval();
        } catch (IllegalStateException invalidated) {
            reject();
            return 0;
        }
    }

    private static boolean isEligible(CurrentIdentity identity, Long userId, String tenantId) {
        return identity != null && userId.equals(identity.userId()) && tenantId.equals(identity.tenantId())
                && "要員".equals(identity.role()) && identity.engineerId() != null
                && identity.linkId() != null && identity.linkedAt() != null;
    }

    private static boolean sameIdentity(CurrentIdentity first, CurrentIdentity second) {
        return first != null && sameBinding(first.userId(), first.tenantId(), first.role(), first.engineerId(),
                first.linkId(), first.linkedAt(), second)
                && constantTimeEquals(digest(first.passwordHash()), digest(second.passwordHash()));
    }

    private static boolean sameBinding(ProofEntry entry, CurrentIdentity current) {
        return current != null && sameBinding(entry.userId, entry.tenantId, entry.role, entry.engineerId,
                entry.linkId, entry.linkedAt, current);
    }

    private static boolean sameBinding(Long userId, String tenantId, String role, Long engineerId,
                                       Long linkId, Instant linkedAt, CurrentIdentity current) {
        return current != null && userId.equals(current.userId()) && tenantId.equals(current.tenantId())
                && role.equals(current.role()) && engineerId.equals(current.engineerId())
                && linkId.equals(current.linkId()) && linkedAt.equals(current.linkedAt());
    }

    /**
     * 権限は「要員」の役割だけであること。Spring Security 7 は password で認証した時に、認証の方法を表す
     * {@link FactorGrantedAuthority}（{@code FACTOR_PASSWORD}）を権限に足す。これは役割ではないため比べる対象から外す
     * （外さないと、画面の login で入った要員は全て拒否される）。
     */
    private static boolean isCurrentAuthentication(Authentication authentication, CurrentIdentity identity) {
        if (identity == null || SecurityContextHolder.getContext().getAuthentication() != authentication
                || !authentication.isAuthenticated() || !identity.username().equals(authentication.getName())) return false;
        Set<String> authorities = new TreeSet<>();
        authentication.getAuthorities().forEach(authority -> {
            if (!(authority instanceof FactorGrantedAuthority)) authorities.add(authority.getAuthority());
        });
        return authorities.equals(Set.of("ROLE_要員"));
    }

    private static boolean sessionStillAuthenticated(HttpSession session, String expectedId,
                                                     Authentication authentication) {
        try {
            if (!expectedId.equals(session.getId())) return false;
            Object context = session.getAttribute(SECURITY_CONTEXT_ATTRIBUTE);
            return context instanceof SecurityContext securityContext
                    && securityContext.getAuthentication() == authentication;
        } catch (IllegalStateException e) {
            return false;
        }
    }

    private static AuthSnapshot snapshot(Authentication authentication) {
        Set<String> authorities = new TreeSet<>();
        authentication.getAuthorities().forEach(authority -> authorities.add(authority.getAuthority()));
        return new AuthSnapshot(authentication.getClass().getName(), authentication.getName(),
                List.copyOf(authorities));
    }

    private static SessionState state(HttpSession session, boolean create) {
        Object value = session.getAttribute(SESSION_STATE_ATTRIBUTE);
        if (value instanceof SessionState state) {
            state.initializeCollections();
            return state;
        }
        if (value != null || !create) return null;
        return new SessionState();
    }

    private static void purge(SessionState state, Instant now) {
        state.proofs.values().removeIf(entry -> !entry.expiresAt.isAfter(now));
        state.permits.values().removeIf(entry -> !entry.expiresAt.isAfter(now));
        pruneNonceGenerations(state);
    }

    private static void pruneNonceGenerations(SessionState state) {
        state.nonceGenerations.keySet().removeIf(nonce ->
                !state.claims.contains(nonce)
                        && state.proofs.values().stream().noneMatch(proof -> proof.nonceHash.equals(nonce))
                        && state.permits.values().stream().noneMatch(permit -> permit.nonceHash.equals(nonce)));
    }

    private static long nextGeneration(SessionState state) {
        long lastGeneration = Math.max(state.generationCounter,
                state.nonceGenerations.values().stream().mapToLong(Long::longValue).max().orElse(0L));
        try {
            return Math.incrementExact(lastGeneration);
        } catch (ArithmeticException exhausted) {
            reject();
            return 0L;
        }
    }

    private static String randomProof() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("PWA復元proofの摘要生成に失敗しました", e);
        }
    }

    private static boolean constantTimeEquals(String left, String right) {
        return left != null && right != null && MessageDigest.isEqual(left.getBytes(StandardCharsets.US_ASCII),
                right.getBytes(StandardCharsets.US_ASCII));
    }

    private static void reject() {
        throw BusinessException.of(403, "error.pwa.restore.rejected");
    }

    private CurrentIdentity loadIdentity(Long userId, String tenantId) {
        try {
            return identityService.load(userId, tenantId);
        } catch (RuntimeException e) {
            throw BusinessException.of(503, "error.pwa.restore.unavailable");
        }
    }

    private static final class SessionState implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        private Map<String, ProofEntry> proofs = new HashMap<>();
        private Map<String, PermitEntry> permits = new HashMap<>();
        private Map<String, Long> nonceGenerations = new HashMap<>();
        private Set<String> claims = new java.util.HashSet<>();
        private long generationCounter;

        private void initializeCollections() {
            if (proofs == null) proofs = new HashMap<>();
            if (permits == null) permits = new HashMap<>();
            if (nonceGenerations == null) nonceGenerations = new HashMap<>();
            if (claims == null) claims = new java.util.HashSet<>();
        }
    }

    private static final class ProofEntry implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
        private final String proofHash, nonceHash, scopeHash, sessionId, tenantId, role, passwordFingerprint;
        private final Long userId, engineerId, linkId;
        private final Instant linkedAt, issuedAt, expiresAt;
        private final transient Authentication authentication;
        private final AuthSnapshot authSnapshot;
        private long generation;
        private ProofEntry(String proofHash, String nonceHash, String scopeHash, String sessionId,
                           Long userId, String tenantId, Long engineerId, Long linkId, Instant linkedAt,
                           String role, String passwordFingerprint, Instant issuedAt, Instant expiresAt,
                           Authentication authentication, AuthSnapshot authSnapshot) {
            this.proofHash = proofHash; this.nonceHash = nonceHash; this.scopeHash = scopeHash;
            this.sessionId = sessionId; this.userId = userId; this.tenantId = tenantId;
            this.engineerId = engineerId; this.linkId = linkId; this.linkedAt = linkedAt; this.role = role;
            this.passwordFingerprint = passwordFingerprint; this.issuedAt = issuedAt; this.expiresAt = expiresAt;
            this.authentication = authentication; this.authSnapshot = authSnapshot;
        }
    }

    private record AuthSnapshot(String type, String name, List<String> authorities) implements java.io.Serializable { }
    private record PermitEntry(String nonceHash, String scopeHash, Long userId, String tenantId,
                               Long engineerId, Long linkId, Instant expiresAt) implements java.io.Serializable { }
}
