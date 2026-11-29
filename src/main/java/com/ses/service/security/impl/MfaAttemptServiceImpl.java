package com.ses.service.security.impl;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.ClientIpResolver;
import com.ses.common.util.SecurityHashUtil;
import com.ses.config.MfaSecurityProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PersistentSessionProperties;
import com.ses.entity.MfaAttemptGuard;
import com.ses.mapper.MfaAttemptGuardMapper;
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

    @Override
    public LocalDateTime reserve(Long userId, HttpServletRequest request) {
        MfaAttemptGuard row = ensureUserRow(userId);
        // 止まっていることが既に分かる要求は、行の lock を待たずに断る（並行の要求が1行の待ちで接続を埋めない。ENT-AUTH-E N5）
        rejectIfLocked(row, LocalDateTime.now(clock));
        Long userRow = row.getId();
        return ownTransaction().execute(status -> {
            LocalDateTime now = LocalDateTime.now(clock);
            // 本人全体の行を先に lock する。同じ本人の試行は、ここから commit まで1つずつになる
            MfaAttemptGuard user = lockUserRow(userRow);
            rejectIfLocked(user, now);
            for (Scope scope : requestScopes(request)) {
                rejectIfLocked(select(userId, scope), now);
            }
            return count(user, now);
        });
    }

    @Override
    public void recordFailure(Long userId, HttpServletRequest request) {
        Long userRow = ensureUserRow(userId).getId();
        ownTransaction().executeWithoutResult(status -> {
            lockUserRow(userRow);
            LocalDateTime now = LocalDateTime.now(clock);
            for (Scope scope : requestScopes(request)) {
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
        MfaAttemptGuard userRow = select(userId, userScope());
        if (userRow == null) {
            return;
        }
        ownTransaction().executeWithoutResult(status -> {
            lockUserRow(userRow.getId());
            mapper.store(userRow.getId(), 0, null, null);
            for (Scope scope : requestScopes(request)) {
                MfaAttemptGuard guard = select(userId, scope);
                if (guard != null) {
                    mapper.store(guard.getId(), 0, null, null);
                }
            }
        });
    }

    /** 1回数える。 @return この回で上限に達した時の、止める期限（達していなければ null） */
    private LocalDateTime count(MfaAttemptGuard guard, LocalDateTime now) {
        boolean newWindow = guard.getWindowStartedAt() == null
                || !guard.getWindowStartedAt().plusSeconds(properties.getAttemptWindowSeconds()).isAfter(now);
        int failed = newWindow ? 1 : Math.max(0, guard.getFailedCount() == null ? 0 : guard.getFailedCount()) + 1;
        boolean reached = failed >= properties.getMaxAttempts();
        LocalDateTime lockedUntil = reached ? now.plusSeconds(properties.getLockSeconds()) : guard.getLockedUntil();
        mapper.store(guard.getId(), failed, newWindow ? now : guard.getWindowStartedAt(), lockedUntil);
        return reached ? lockedUntil : null;
    }

    private static void rejectIfLocked(MfaAttemptGuard guard, LocalDateTime now) {
        if (guard != null && guard.getLockedUntil() != null && guard.getLockedUntil().isAfter(now)) {
            throw BusinessException.of(429, "error.mfa.rateLimited");
        }
    }

    /** 本人全体の行（1人に1つ）。無ければ先に commit して作る（lock の対象を必ず「既にある行」にする）。 */
    private MfaAttemptGuard ensureUserRow(Long userId) {
        MfaAttemptGuard existing = select(userId, userScope());
        if (existing == null) {
            try {
                ownTransaction().executeWithoutResult(status -> mapper.insert(newGuard(userId, userScope())));
            } catch (DuplicateKeyException e) {
                log.debug("本人の最初の試行が並び、先の要求が行を作りました");
            }
            existing = select(userId, userScope());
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

    /** session・送信元を問わない、本人全体。 */
    private Scope userScope() {
        return new Scope(scopedHash("ANY_SESSION"), scopedHash("ANY_SOURCE"));
    }

    /** この要求の session と、この要求の送信元。 */
    private List<Scope> requestScopes(HttpServletRequest request) {
        return List.of(new Scope(sessionHash(request), scopedHash("ANY_SOURCE")),
                new Scope(scopedHash("ANY_SESSION"), sourceHash(request)));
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
