package com.ses.config;

import com.ses.common.exception.BusinessException;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.AuthenticationSubjects;
import com.ses.service.security.LoginThrottle;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaService;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.RememberedDevicePolicy;
import com.ses.service.security.SecondFactorAccess;
import com.ses.service.security.SecondFactorAlreadyCompletedException;
import com.ses.service.security.SecondFactorPending;
import com.ses.service.security.StaleLoginCredentialException;
import com.ses.service.security.impl.LoginDeviceCookies;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.DelegatingSecurityContextRepository;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Service;
import org.springframework.web.util.WebUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;

/**
 * 第二要素の確認が済んだ後の処理（ENT-AUTH-D A4・A5）。第一要素だけの login を成立させ、本人の証拠を session に置く。
 *
 * <ol>
 *   <li>第一要素だけの login なら、永続 session の行を「第二要素まで済んだ」にし（失効・期限切れなら成立させない）、同時 session の上限に
 *       数え、失敗回数・lock を消す。</li>
 *   <li>session ID を替える（第二要素の前の ID を知る者に、済んだ後の session を使わせない）。永続 session の行との対応
 *       （{@code SESSION_HASH_ATTRIBUTE}）は ID と独立の handle なので変えない。</li>
 *   <li>証拠を置いてから、第二要素の前の印を消す（この順なら、どの瞬間に読んでも「必須なのに証拠も期限も無い」状態にならない）。
 *       同じ session で後から別の login が行われていれば（印が、始めに読んだものでなければ）、証拠を置かず、後の login の印も消さない。</li>
 * </ol>
 * 途中で失敗したら session ごと破棄する（{@link LoginSuccessHandler} と同じ。確認済みの code は使われたままになり、login からやり直す）。
 * 並んだ別の確認が先に成立した時と、後の login に置き換わった時は、その要求だけを断り、session は壊さない（ENT-AUTH-D2 P3-2・P3-15）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SecondFactorLoginService {

    /** 第二要素の完了の途中で失敗した session を取り消した理由（{@code t_user_session.revoke_reason}）。 */
    static final String SECOND_FACTOR_ABORTED = "SECOND_FACTOR_ABORTED";

    /** 確認の途中で、同じ session の後の login に置き換わった login の行を取り消した理由。 */
    static final String SECOND_FACTOR_SUPERSEDED = "SECOND_FACTOR_SUPERSEDED";

    private static final SecurityContextRepository SECURITY_CONTEXT_REPOSITORY = new DelegatingSecurityContextRepository(
            new RequestAttributeSecurityContextRepository(), new HttpSessionSecurityContextRepository());

    private final PersistentSessionService persistentSessionService;
    private final AccountLockService accountLockService;
    private final SecondFactorAccess secondFactorAccess;
    private final MfaService mfaService;
    private final Clock clock;

    /** loginの成功の監査。未配線の場合もloginの処理は継続する（LoginSuccessHandlerと同じ）。 */
    private com.ses.service.AuditLogService auditLogService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAuditLogService(com.ses.service.AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    /** 成立した login の送信元を覚える節流。未配線の場合（単体の生成）は何もしない。 */
    private LoginThrottle loginThrottle;
    private OidcSecurityProperties oidcSecurityProperties;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLoginThrottle(LoginThrottle loginThrottle) {
        this.loginThrottle = loginThrottle;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setOidcSecurityProperties(OidcSecurityProperties oidcSecurityProperties) {
        this.oidcSecurityProperties = oidcSecurityProperties;
    }

    /** 操作しないで切れるまでの長さ（#1527）。未配線の場合（単体の生成）は、全体の既定のまま。 */
    private com.ses.service.security.SessionIdlePolicy sessionIdlePolicy;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSessionIdlePolicy(com.ses.service.security.SessionIdlePolicy sessionIdlePolicy) {
        this.sessionIdlePolicy = sessionIdlePolicy;
    }

    /** 確認コードの省略を、誰に・どの端末に許すか（#1527）。未配線の場合（単体の生成）は、誰にも許さない。 */
    private RememberedDevicePolicy rememberedDevicePolicy;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRememberedDevicePolicy(RememberedDevicePolicy rememberedDevicePolicy) {
        this.rememberedDevicePolicy = rememberedDevicePolicy;
    }

    /**
     * 覚えた端末の login を、確認コードを省略して成立させる（#1527。パスワードの照合に成功した後だけ呼ぶ）。
     *
     * <p>証拠は {@link MfaEvidenceMethod#REMEMBERED_DEVICE} で、TOTP とは偽らない。1つでも欠けた時・確かめられない時は何もせずに
     * false を返し、呼出元が今までどおり6桁を求める。</p>
     *
     * @return 成立させたか
     * @throws StaleLoginCredentialException パスワードの照合の後に、パスワードが変わっていた場合
     */
    public boolean completeRememberedDevice(HttpServletRequest request, Authentication authentication) {
        LoginUser principal = AuthenticationSubjects.loginUser(authentication);
        MfaSessionEvidence evidence = principal == null ? null : registerRememberedDevice(request, authentication, principal);
        if (evidence == null) {
            return false;
        }
        HttpSession session = request.getSession(true);
        session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE, evidence);
        if (sessionIdlePolicy != null) {
            sessionIdlePolicy.applyTo(session, authentication);
        }
        accountLockService.onLoginSuccess(authentication.getName());
        principal.getSysUser().setFailedCount(0);
        principal.getSysUser().setLockedUntil(null);
        if (loginThrottle != null) {
            rememberQuietly(() -> loginThrottle.rememberSource(evidence.userId(), request));
        }
        if (auditLogService != null) {
            auditLogService.record(authentication.getName(), "AUTH", "/login", 200, "LOGIN_SUCCESS_REMEMBERED_DEVICE", true);
        }
        return true;
    }

    /** 覚えた端末なら永続 session を登録し、置く証拠を返す（省略できない時は null で、何も登録していない）。 */
    private MfaSessionEvidence registerRememberedDevice(HttpServletRequest request, Authentication authentication,
                                                        LoginUser principal) {
        try {
            Long userId = principal.getSysUser().getId();
            LoginDeviceCookies.Device device = rememberedDevicePolicy == null ? null
                    : rememberedDevicePolicy.rememberedDevice(authentication, request);
            if (device == null || !mfaService.isConfigured(userId)) {
                return null;
            }
            MfaSessionEvidence evidence = new MfaSessionEvidence(userId, principal.getTenantId(),
                    MfaEvidenceMethod.REMEMBERED_DEVICE, device.rememberedAt(), restrictedUntil(userId));
            return persistentSessionService.registerRememberedDevice(request, authentication, device.generation())
                    ? evidence : null;
        } catch (StaleLoginCredentialException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("[login] 覚えた端末を確かめられないため、確認コードを求めます", e);
            return null;
        }
    }

    private Instant restrictedUntil(Long userId) {
        LocalDateTime until = mfaService.restrictedUntil(userId);
        return until == null ? null : until.atZone(clock.getZone()).toInstant();
    }

    /**
     * @throws BusinessException 401 第一要素の login が既に使えない（失効・期限切れ・本人でない）場合
     */
    public void complete(HttpServletRequest request, HttpServletResponse response, Authentication authentication,
                         MfaEvidenceMethod method) {
        complete(request, response, authentication, method, false);
    }

    /**
     * @param rememberDevice 本人が、この端末での確認コードの省略を選んだか（#1527）。login の途中で、対象の人が6桁で確かめた時だけ受ける。
     *                       それ以外では無視し、login は普通に終える
     * @throws BusinessException 401 第一要素の login が既に使えない（失効・期限切れ・本人でない）場合
     */
    public void complete(HttpServletRequest request, HttpServletResponse response, Authentication authentication,
                         MfaEvidenceMethod method, boolean rememberDevice) {
        LoginUser principal = AuthenticationSubjects.loginUser(authentication);
        HttpSession session = request.getSession(false);
        if (principal == null || session == null) {
            throw loginExpired(response);
        }
        Attempt attempt;
        try {
            attempt = Attempt.read(session, principal);
        } catch (IllegalStateException invalidated) {
            throw loginExpired(response);
        }
        try {
            completeLogin(request, response, authentication, principal, session, method, attempt, rememberDevice);
        } catch (SecondFactorAlreadyCompletedException e) {
            throw BusinessException.of(409, "error.mfa.alreadyCompleted");
        } catch (SupersededLoginException e) {
            abandon(authentication, attempt);
            throw loginExpired(response);
        } catch (StaleLoginCredentialException e) {
            if (attempt.isSuperseded(session, principal)) {
                abandon(authentication, attempt);
                throw loginExpired(response);
            }
            discard(request, response, authentication, session);
            throw loginExpired(response);
        } catch (RuntimeException | Error e) {
            discard(request, response, authentication, session);
            throw e;
        }
    }

    private void completeLogin(HttpServletRequest request, HttpServletResponse response, Authentication authentication,
                               LoginUser principal, HttpSession session, MfaEvidenceMethod method, Attempt attempt,
                               boolean rememberDevice) {
        Long userId = principal.getSysUser().getId();
        SecondFactorPending pending = attempt.pending();
        MfaSessionEvidence existing = attempt.evidence();
        Instant now = Instant.now(clock);
        if (pending == null && existing == null && secondFactorAccess.requirementFor(authentication).required()
                || pending != null && pending.isExpired(now)) {
            throw new StaleLoginCredentialException();
        }
        // 端末の版は、行を済ませる前に読む。並んだ取り消し（版を進める・行を失効させる）の後に、新しい版の cookie を出さない（#1527）
        Integer rememberedGeneration = pending != null && rememberDevice && method == MfaEvidenceMethod.TOTP
                ? rememberableGeneration(authentication, userId) : null;
        if (pending != null) {
            persistentSessionService.completeSecondFactor(authentication, attempt.sessionHash());
            accountLockService.onLoginSuccess(authentication.getName());
            principal.getSysUser().setFailedCount(0);
            principal.getSysUser().setLockedUntil(null);
        }
        MfaSessionEvidence evidence = nextEvidence(existing, new MfaSessionEvidence(userId, principal.getTenantId(), method, now,
                restrictedUntil(userId)));
        if (attempt.isSuperseded(session, principal)) {
            throw new SupersededLoginException();
        }
        // 成立が確かになってから session ID を替える。断る確認が ID を替えると、応答の届く順によって、成立した側の cookie が無効になる
        // （ENT-AUTH-E N2）。証拠を置く前なので、前の ID の session に証拠が載ることは無い
        request.changeSessionId();
        synchronized (WebUtils.getSessionMutex(session)) {
            // 照合から印の消去までを1つにまとめる（照合の後に置かれた後の login の印を消さない）
            if (attempt.isSuperseded(session, principal)) {
                throw new SupersededLoginException();
            }
            session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE, evidence);
            session.removeAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE);
            if (pending != null) {
                session.removeAttribute(SecondFactorPending.SESSION_ATTRIBUTE);
                if (sessionIdlePolicy != null) {
                    sessionIdlePolicy.applyTo(session, authentication);
                }
            }
        }
        if (pending != null && loginThrottle != null && !AuthenticationSubjects.isFederated(authentication)) {
            // 第一要素の時に払ったままの試行を、払った枠へ戻す
            if (pending.trustedDevice()) {
                loginThrottle.succeedDevice(userId);
            } else {
                loginThrottle.succeed(LoginThrottle.Kind.LOGIN, authentication.getName(), request);
            }
        }
        if (pending != null && loginThrottle != null && oidcSecurityProperties != null
                && !LocalPasswordLoginPolicy.isReservedAccount(oidcSecurityProperties, authentication.getName())) {
            rememberQuietly(() -> loginThrottle.rememberSource(userId, request));
            if (rememberedGeneration == null) {
                rememberQuietly(() -> loginThrottle.trustDevice(userId, request, response));
            } else {
                rememberQuietly(() -> rememberDevice(authentication, userId, rememberedGeneration, now, request, response));
            }
        }
        // 緊急の口座と bootstrap は専用の必須監査（BREAK_GLASS_*・BOOTSTRAP_*）で残すため、一般の主体だけを login の成功として残す
        if (pending != null && auditLogService != null && !ProductionBootstrapMode.isBootstrapSession(session)
                && session.getAttribute(com.ses.service.security.BreakGlassService.INCIDENT_ID_ATTRIBUTE) == null) {
            auditLogService.record(authentication.getName(), "AUTH", "/login", 200, "LOGIN_SUCCESS", true);
        }
    }

    /** 省略を選んでよい人なら今の端末の版（選べない人・回復コードから登録し直した後の制限の間・確かめられない時は null）。 */
    private Integer rememberableGeneration(Authentication authentication, Long userId) {
        try {
            return rememberedDevicePolicy != null && loginThrottle != null && rememberedDevicePolicy.targets(authentication)
                    && mfaService.restrictedUntil(userId) == null ? loginThrottle.deviceGeneration(userId) : null;
        } catch (RuntimeException e) {
            log.warn("[login] 端末を覚えてよいかを確かめられません: exceptionClass={}", e.getClass().getSimpleName());
            return null;
        }
    }

    private void rememberDevice(Authentication authentication, Long userId, int generation, Instant provedAt,
                                HttpServletRequest request, HttpServletResponse response) {
        // 覚えた記録（本人の「最近のログイン」にも出る）を残せない時（書込みの静止中・insert の失敗は例外になる）は、cookie も出さない
        if (auditLogService != null) {
            auditLogService.recordRequired(authentication.getName(), "AUTH", "/api/security/mfa/verify", 200, "MFA_DEVICE_REMEMBERED", true);
        }
        loginThrottle.rememberDevice(userId, generation, provedAt, request, response);
    }

    /** 送信元と端末の記録は優遇だけなので、書けなくても login を取り消さない（停止・解除と並ぶと行の競合で失敗し得る。ENT-AUTH-E4 P3-1）。 */
    private static void rememberQuietly(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(SecondFactorLoginService.class)
                    .warn("[login] 知っている送信元・端末を記録できません: exceptionClass={}", e.getClass().getSimpleName());
        }
    }

    /**
     * 済んだ session の証拠。強さを下げず（回復コードでは置き換えない）、回復コードで入った session はその session の間ずっと「回復コードで
     * 入った」ままで、時刻も login の時のまま延ばさない（登録し直しの15分を、確認のやり直しで延ばさせない。ENT-AUTH-D2 P3-6）。
     */
    private static MfaSessionEvidence nextEvidence(MfaSessionEvidence existing, MfaSessionEvidence proved) {
        return existing != null && (existing.method() == MfaEvidenceMethod.RECOVERY_CODE
                || proved.method() == MfaEvidenceMethod.RECOVERY_CODE) ? existing : proved;
    }

    /** 後の login に置き換わった確認の後始末（login の行だけを取り消す。session は後の login のもの）。 */
    private void abandon(Authentication authentication, Attempt attempt) {
        SecurityContextHolder.clearContext();
        try {
            persistentSessionService.revokeLogin(authentication, attempt.sessionHash(), SECOND_FACTOR_SUPERSEDED);
        } catch (RuntimeException e) {
            log.warn("[login] 置き換わったloginの永続sessionを取り消せません", e);
        }
    }

    /** 確認を始めた時に読んだ、この login のもの（以後 session から読み直さない）。 */
    private record Attempt(String sessionHash, SecondFactorPending pending, MfaSessionEvidence evidence) {

        static Attempt read(HttpSession session, LoginUser principal) {
            Long userId = principal.getSysUser().getId();
            // 行の handle は、印に入っているもの（同じ login のもの）を使う。印の無い session（済んだ session の確認）は session のもの
            SecondFactorPending pending = SecondFactorPending.of(session, userId);
            String hash = pending != null && pending.sessionHash() != null ? pending.sessionHash()
                    : (String) session.getAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE);
            return new Attempt(hash, pending, MfaSessionEvidence.of(session, userId, principal.getTenantId()));
        }

        /** 同じ session で、この確認の後に別の login が行われた（印が、読んだものでない）か。 */
        boolean isSuperseded(HttpSession session, LoginUser principal) {
            try {
                Object mark = session.getAttribute(SecondFactorPending.SESSION_ATTRIBUTE);
                if (pending != null) {
                    return !pending.equals(mark);
                }
                return mark != null || evidence != null && MfaSessionEvidence.of(session, principal.getSysUser().getId(),
                        principal.getTenantId()) == null;
            } catch (IllegalStateException invalidated) {
                return true;
            }
        }
    }

    /** 確認の途中で、同じ session の後の login に置き換わった。 */
    private static final class SupersededLoginException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private void discard(HttpServletRequest request, HttpServletResponse response, Authentication authentication,
                         HttpSession session) {
        SecurityContext empty = SecurityContextHolder.createEmptyContext();
        SecurityContextHolder.clearContext();
        try {
            SECURITY_CONTEXT_REPOSITORY.saveContext(empty, request, response);
        } catch (RuntimeException | Error e) {
            log.warn("[login] 成立させない第二要素の認証を消せません（sessionは破棄します）", e);
        }
        try {
            persistentSessionService.revokeCurrent(request, authentication, SECOND_FACTOR_ABORTED);
        } catch (RuntimeException | Error e) {
            log.warn("[login] 成立させない第二要素の永続sessionを取り消せません（cookieのsessionは破棄します）", e);
        } finally {
            try {
                session.invalidate();
            } catch (RuntimeException alreadyInvalidated) {
                log.debug("[login] sessionは既に破棄されています", alreadyInvalidated);
            }
        }
    }

    /** login からやり直す 401（画面の JS が、確認コードの誤りの 401 と区別して login の画面へ戻す）。 */
    private static BusinessException loginExpired(HttpServletResponse response) {
        response.setHeader(SessionRefusals.ERROR_CODE_HEADER, SessionRefusals.SESSION_EXPIRED);
        return BusinessException.of(401, "error.mfa.loginExpired");
    }
}
