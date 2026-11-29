package com.ses.service.security.impl;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.ClientIpResolver;
import com.ses.common.util.SecurityHashUtil;
import com.ses.config.MfaSecurityProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PersistentSessionProperties;
import com.ses.entity.MfaAttemptGuard;
import com.ses.mapper.MfaAttemptGuardMapper;
import com.ses.service.security.LoginThrottle;
import com.ses.service.security.MfaAttemptLimit;
import com.ses.service.security.MfaAttemptService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * {@link MfaAttemptService} の実装。本人全体の行（1人に1つ）を主キーで lock し、同じ本人の判定・計数・消去を直列にする。session・送信元
 * ごとの行は、失敗した時だけ作る。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MfaAttemptServiceImpl implements MfaAttemptService {

    private final MfaAttemptGuardMapper mapper;
    private final MfaSecurityProperties properties;
    private final PersistentSessionProperties sessionProperties;
    private final OidcSecurityProperties oidcProperties;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;

    /**
     * 送信元scopeのIP解決（FWD-SANITIZE PRE-P2-1）。X-Forwarded-Forの最左はclientが書けるため直接読まない。
     * 既存constructorを保つためsetter注入にし、未注入時は信頼プロキシ無し（清浄化filterのattribute、無ければTCP peer）。
     */
    private ClientIpResolver clientIpResolver = new ClientIpResolver("");

    @Autowired(required = false)
    public void setClientIpResolver(ClientIpResolver clientIpResolver) {
        if (clientIpResolver != null) {
            this.clientIpResolver = clientIpResolver;
        }
    }

    /** 送信元の節流と、知っている送信元の判定。未配線（単体の生成）なら使わない。 */
    private LoginThrottle loginThrottle;

    @Autowired(required = false)
    public void setLoginThrottle(LoginThrottle loginThrottle) {
        this.loginThrottle = loginThrottle;
    }

    @Override
    public MfaAttemptLimit reserve(Long userId, HttpServletRequest request) {
        if (loginThrottle != null && !loginThrottle.tryAcquire(LoginThrottle.Kind.SECOND_FACTOR, null, request)) {
            throw BusinessException.of(429, "error.mfa.rateLimited");
        }
        MfaAttemptGuard row = ensurePrimaryRow(userId, request);
        // 止まっていることが既に分かる要求は、行の lock を待たずに断る（並行の要求が1行の待ちで接続を埋めない。ENT-AUTH-E N5）
        rejectIfLocked(row, LocalDateTime.now(clock));
        Long userRow = row.getId();
        return ownTransaction().execute(status -> {
            LocalDateTime now = LocalDateTime.now(clock);
            // 本人全体の行を先に lock する。同じ本人の試行は、ここから commit まで1つずつになる
            MfaAttemptGuard user = lockUserRow(userRow);
            rejectIfLocked(user, now);
            for (Scope scope : secondaryScopes(userId, request)) {
                rejectIfLocked(select(userId, scope), now);
            }
            return countPrimary(user, now);
        });
    }

    @Override
    public void recordFailure(Long userId, HttpServletRequest request) {
        Long userRow = ensurePrimaryRow(userId, request).getId();
        ownTransaction().executeWithoutResult(status -> {
            lockUserRow(userRow);
            LocalDateTime now = LocalDateTime.now(clock);
            for (Scope scope : secondaryScopes(userId, request)) {
                MfaAttemptGuard guard = select(userId, scope);
                if (guard == null) {
                    // 本人全体の行を lock しているので、同じ scope の行は並行して作られない
                    guard = newGuard(userId, scope);
                    mapper.insert(guard);
                }
                count(guard, now);
            }
        });
    }

    @Override
    public void recordSuccess(Long userId, HttpServletRequest request) {
        if (loginThrottle != null) {
            loginThrottle.succeed(LoginThrottle.Kind.SECOND_FACTOR, null, request);
        }
        MfaAttemptGuard primary = select(userId, primaryScope(userId, request));
        if (primary == null) {
            return;
        }
        ownTransaction().executeWithoutResult(status -> {
            MfaAttemptGuard locked = lockUserRow(primary.getId());
            int longFailed = Math.max(0, number(locked.getLongFailedCount()) - 1);
            mapper.store(locked.getId(), 0, null, null, longFailed == 0 ? null : locked.getLongWindowStartedAt(), longFailed);
            for (Scope scope : secondaryScopes(userId, request)) {
                MfaAttemptGuard guard = select(userId, scope);
                if (guard != null) {
                    mapper.store(guard.getId(), 0, null, null, null, 0);
                }
            }
        });
    }

    @Override
    public void release(Long userId) {
        mapper.release(tenantId(), userId);
    }

    @Override
    public LocalDateTime lockedUntil(Long userId) {
        return mapper.selectLockedUntil(tenantId(), userId, LocalDateTime.now(clock));
    }

    /** 本人の主の行を1回数える（短い窓と長い窓）。 @return この回で上限に達した時の期限（達していなければ null） */
    private MfaAttemptLimit countPrimary(MfaAttemptGuard guard, LocalDateTime now) {
        LocalDateTime shortLock = shortWindowLock(guard, now);
        boolean newLongWindow = guard.getLongWindowStartedAt() == null
                || !guard.getLongWindowStartedAt().plus(MfaSecurityProperties.LONG_WINDOW).isAfter(now);
        int longFailed = newLongWindow ? 1 : number(guard.getLongFailedCount()) + 1;
        boolean stopped = longFailed >= properties.getLongWindowMaxAttempts();
        LocalDateTime until = stopped ? now.plus(MfaSecurityProperties.LONG_WINDOW) : shortLock;
        mapper.store(guard.getId(), shortFailed(guard, now), shortWindowStart(guard, now),
                until != null ? until : guard.getLockedUntil(), newLongWindow ? now : guard.getLongWindowStartedAt(), longFailed);
        return until == null ? null : new MfaAttemptLimit(until, stopped);
    }

    private int shortFailed(MfaAttemptGuard guard, LocalDateTime now) {
        return newShortWindow(guard, now) ? 1 : Math.max(0, number(guard.getFailedCount())) + 1;
    }

    private LocalDateTime shortWindowStart(MfaAttemptGuard guard, LocalDateTime now) {
        return newShortWindow(guard, now) ? now : guard.getWindowStartedAt();
    }

    private LocalDateTime shortWindowLock(MfaAttemptGuard guard, LocalDateTime now) {
        return shortFailed(guard, now) >= properties.getMaxAttempts() ? now.plusSeconds(properties.getLockSeconds()) : null;
    }

    private boolean newShortWindow(MfaAttemptGuard guard, LocalDateTime now) {
        return guard.getWindowStartedAt() == null
                || !guard.getWindowStartedAt().plusSeconds(properties.getAttemptWindowSeconds()).isAfter(now);
    }

    private static int number(Integer value) {
        return value == null ? 0 : value;
    }

    /** session・送信元の行を1回数える（短い窓だけ）。 */
    private void count(MfaAttemptGuard guard, LocalDateTime now) {
        LocalDateTime lock = shortWindowLock(guard, now);
        mapper.store(guard.getId(), shortFailed(guard, now), shortWindowStart(guard, now),
                lock != null ? lock : guard.getLockedUntil(), guard.getLongWindowStartedAt(), number(guard.getLongFailedCount()));
    }

    private static void rejectIfLocked(MfaAttemptGuard guard, LocalDateTime now) {
        if (guard != null && guard.getLockedUntil() != null && guard.getLockedUntil().isAfter(now)) {
            throw BusinessException.of(429, "error.mfa.rateLimited");
        }
    }

    /** 本人の主の行。無ければ先に commit して作る（lock の対象を必ず「既にある行」にする）。 */
    private MfaAttemptGuard ensurePrimaryRow(Long userId, HttpServletRequest request) {
        Scope primary = primaryScope(userId, request);
        MfaAttemptGuard existing = select(userId, primary);
        if (existing == null) {
            try {
                ownTransaction().executeWithoutResult(status -> mapper.insert(newGuard(userId, primary)));
            } catch (DuplicateKeyException e) {
                log.debug("本人の最初の試行が並び、先の要求が行を作りました");
            }
            existing = select(userId, primary);
        }
        if (existing == null) {
            throw new IllegalStateException("第二要素の試行の行を用意できません");
        }
        return existing;
    }

    private MfaAttemptGuard lockUserRow(Long id) {
        MfaAttemptGuard locked = mapper.selectByIdForUpdate(id);
        if (locked == null) {
            throw new IllegalStateException("第二要素の試行の行を lock できません");
        }
        return locked;
    }

    private MfaAttemptGuard newGuard(Long userId, Scope scope) {
        MfaAttemptGuard guard = new MfaAttemptGuard();
        guard.setTenantId(tenantId());
        guard.setUserId(userId);
        guard.setSessionKeyHash(scope.sessionKeyHash());
        guard.setSourceHash(scope.sourceHash());
        guard.setFailedCount(0);
        guard.setLongFailedCount(0);
        return guard;
    }

    private MfaAttemptGuard select(Long userId, Scope scope) {
        return mapper.selectByScope(tenantId(), userId, scope.sessionKeyHash(), scope.sourceHash());
    }

    /** 呼出元の transaction と独立に commit する（取消しで払った分が戻らない）。 */
    private TransactionTemplate ownTransaction() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    /** 知っている送信元ではその送信元、それ以外では送信元を問わない1つの行。 */
    private Scope primaryScope(Long userId, HttpServletRequest request) {
        return new Scope(scopedHash("ANY_SESSION"), loginThrottle != null && loginThrottle.isKnownSource(userId, request)
                ? sourceHash(request) : scopedHash("ANY_SOURCE"));
    }

    /** この要求の session と、（主の行でなければ）この要求の送信元。 */
    private List<Scope> secondaryScopes(Long userId, HttpServletRequest request) {
        Scope session = new Scope(sessionHash(request), scopedHash("ANY_SOURCE"));
        Scope source = new Scope(scopedHash("ANY_SESSION"), sourceHash(request));
        return source.equals(primaryScope(userId, request)) ? List.of(session) : List.of(session, source);
    }

    private String sessionHash(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return scopedHash(session == null ? "NO_SESSION" : session.getId());
    }

    private String sourceHash(HttpServletRequest request) {
        String source = clientIpResolver.resolve(request);
        return scopedHash(StringUtils.hasText(source) && !"unknown".equals(source) ? source : "UNKNOWN_SOURCE");
    }

    private String scopedHash(String value) {
        return SecurityHashUtil.sha256(sessionProperties.getHashKey() + ":mfa-attempt:" + value);
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }

    private record Scope(String sessionKeyHash, String sourceHash) {
    }
}
