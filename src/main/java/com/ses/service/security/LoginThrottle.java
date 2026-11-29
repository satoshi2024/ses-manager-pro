package com.ses.service.security;

import com.ses.common.util.ClientIpResolver;
import com.ses.common.util.SecurityHashUtil;
import com.ses.config.LoginThrottleProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PersistentSessionProperties;
import com.ses.mapper.LoginKnownSourceMapper;
import com.ses.mapper.LoginThrottleMapper;
import com.ses.mapper.LoginThrottleMapper.Row;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.text.Normalizer;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ログイン等の節流（ENT-AUTH-E C1）。送信元と、送信元×口座の2つで、照合の前に1回分を払い、成功で戻す。
 *
 * <ul>
 *   <li>上限に達したら照合の前に断る。口座があるかどうかに依らず、入力された名前で数える（応答にも計数にも、口座の有無の差を出さない）。</li>
 *   <li>送信元は {@link ClientIpResolver}（信頼する proxy が追記した1 hop だけ）。{@code TRUSTED_PROXIES} が無い・誤っている時は全員が
 *       proxy の1つの送信元になる。その時も緩まず、送信元だけの上限に達した間は全員を断る（安全側）。</li>
 *   <li>metrics の Basic は、この process の memory だけで数える。DB が止まっている・接続が尽きている・backup の静止中（書けない）でも、
 *       監視が metrics を採れるようにする（instance ごとに数える）。</li>
 *   <li>行は鍵付きの hash だけを持つ。行を既にあるものとして主キーで lock する（無い行の {@code FOR UPDATE} は別の送信元と deadlock する）。</li>
 * </ul>
 */
@Slf4j
@Component
@EnableConfigurationProperties(LoginThrottleProperties.class)
public class LoginThrottle {

    /** 節流の種類。 */
    public enum Kind { LOGIN, ACTIVATION, REAUTH, SECOND_FACTOR, METRICS }

    private static final String ANY = "*";
    private static final int MAX_METRICS_SOURCES = 10_000;

    /** metrics の Basic の送信元ごとの回数（古いものから捨てる）。 */
    private final Map<String, Row> metricsSources = new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Row> eldest) {
            return size() > MAX_METRICS_SOURCES;
        }
    };

    private final LoginThrottleMapper mapper;
    private final LoginKnownSourceMapper knownSourceMapper;
    private final LoginThrottleProperties properties;
    private final PersistentSessionProperties sessionProperties;
    private final OidcSecurityProperties oidcProperties;
    private final ClientIpResolver clientIpResolver;
    private final PlatformTransactionManager transactionManager;
    private final Clock clock;

    public LoginThrottle(LoginThrottleMapper mapper, LoginKnownSourceMapper knownSourceMapper,
                         LoginThrottleProperties properties, PersistentSessionProperties sessionProperties,
                         OidcSecurityProperties oidcProperties, ClientIpResolver clientIpResolver,
                         PlatformTransactionManager transactionManager, Clock clock) {
        this.mapper = mapper;
        this.knownSourceMapper = knownSourceMapper;
        this.properties = properties;
        this.sessionProperties = sessionProperties;
        this.oidcProperties = oidcProperties;
        this.clientIpResolver = clientIpResolver;
        this.transactionManager = transactionManager;
        this.clock = clock;
    }

    /**
     * 1回の試行を払う。
     *
     * @param account 口座（入力された利用者名・利用者の ID 等。口座の分からない試行は null）
     * @return 照合へ進んでよければ true。上限に達していれば false（払わない）
     */
    public boolean tryAcquire(Kind kind, String account, HttpServletRequest request) {
        LocalDateTime now = LocalDateTime.now(clock);
        if (kind == Kind.METRICS) {
            synchronized (metricsSources) {
                Row row = metricsSources.get(metricsSource(request));
                if (row != null && blocked(row, now)) {
                    return false;
                }
                metricsSources.put(metricsSource(request), counted(row, now, properties.getPerSourceRestricted()));
                return true;
            }
        }
        List<Scope> scopes = scopes(kind, account, request);
        for (Scope scope : scopes) {
            Row row = ensure(scope, now);
            // 止まっていることが既に分かる要求は、行の lock を待たずに断る
            if (blocked(row, now)) {
                return false;
            }
            scope.id = row.id();
        }
        return Boolean.TRUE.equals(ownTransaction().execute(status -> {
            LocalDateTime lockedNow = LocalDateTime.now(clock);
            List<Row> rows = new ArrayList<>();
            for (Scope scope : scopes) {
                Row row = mapper.selectForUpdate(scope.id);
                if (row == null || blocked(row, lockedNow)) {
                    return false;
                }
                rows.add(row);
            }
            for (int i = 0; i < rows.size(); i++) {
                Row counted = counted(rows.get(i), lockedNow, scopes.get(i).limit);
                mapper.store(counted.id(), counted.windowStartedAt(), counted.attemptCount(), counted.blockedUntil(), lockedNow);
            }
            return true;
        }));
    }

    /** 払った試行が成功した。口座の分は消し、送信元の分は1つ戻す。 */
    public void succeed(Kind kind, String account, HttpServletRequest request) {
        if (kind == Kind.METRICS) {
            synchronized (metricsSources) {
                metricsSources.computeIfPresent(metricsSource(request), (source, row) -> refunded(row, false,
                        properties.getPerSourceRestricted()));
            }
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        for (Scope scope : scopes(kind, account, request)) {
            Row found = mapper.select(tenantId(), kind.name(), scope.accountHash, scope.sourceHash);
            if (found == null) {
                continue;
            }
            ownTransaction().executeWithoutResult(status -> {
                Row row = mapper.selectForUpdate(found.id());
                if (row == null) {
                    return;
                }
                Row refunded = refunded(row, !scope.sourceOnly, scope.limit);
                mapper.store(refunded.id(), refunded.windowStartedAt(), refunded.attemptCount(), refunded.blockedUntil(), now);
            });
        }
    }

    /** 口座の分の回数と期限を、全ての送信元・種類で消す（管理者の解除）。 */
    public void releaseAccount(String... accounts) {
        for (String account : accounts) {
            if (StringUtils.hasText(account)) {
                mapper.releaseAccount(tenantId(), hash("account", normalize(account)));
            }
        }
    }

    /** 本人がこの要求の送信元から、以前にログインに成功しているか。送信元が分からない要求は「知らない」。 */
    public boolean isKnownSource(Long userId, HttpServletRequest request) {
        String source = source(request);
        return userId != null && source != null && knownSourceMapper.count(tenantId(), userId, hash("source", source),
                LocalDateTime.now(clock).minusDays(properties.getKnownSourceDays())) > 0;
    }

    /** {@link #isKnownSource(Long, HttpServletRequest)}（今の要求。要求の外なら false）。 */
    public boolean isKnownSource(Long userId) {
        HttpServletRequest request = currentRequest();
        return request != null && isKnownSource(userId, request);
    }

    /** 本人がこの要求の送信元からログインに成功した。 */
    public void rememberSource(Long userId, HttpServletRequest request) {
        String source = source(request);
        if (userId == null || source == null) {
            return;
        }
        String hash = hash("source", source);
        LocalDateTime now = LocalDateTime.now(clock);
        ownTransaction().executeWithoutResult(status -> {
            if (knownSourceMapper.touch(tenantId(), userId, hash, now) == 0) {
                try {
                    knownSourceMapper.insert(tenantId(), userId, hash, now);
                } catch (DuplicateKeyException alreadyInserted) {
                    log.debug("送信元は並んだログインが記録済みです");
                }
            }
        });
    }

    /** 資格情報を設定し直した。それまでの送信元を「知らない」に戻す。 */
    public void forgetSources(Long userId) {
        knownSourceMapper.forget(tenantId(), userId, LocalDateTime.of(1970, 1, 2, 0, 0));
    }

    /** 今の要求（要求の外なら null）。 */
    public static HttpServletRequest currentRequest() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        return attributes instanceof ServletRequestAttributes servlet ? servlet.getRequest() : null;
    }

    private Row ensure(Scope scope, LocalDateTime now) {
        Row row = mapper.select(tenantId(), scope.kind.name(), scope.accountHash, scope.sourceHash);
        if (row != null) {
            return row;
        }
        try {
            ownTransaction().executeWithoutResult(status -> mapper.insert(tenantId(), scope.kind.name(), scope.accountHash,
                    scope.sourceHash, now));
        } catch (DuplicateKeyException alreadyInserted) {
            log.debug("節流の行は並んだ要求が作成済みです");
        }
        row = mapper.select(tenantId(), scope.kind.name(), scope.accountHash, scope.sourceHash);
        if (row == null) {
            throw new IllegalStateException("節流の行を用意できません");
        }
        return row;
    }

    private static boolean blocked(Row row, LocalDateTime now) {
        return row.blockedUntil() != null && row.blockedUntil().isAfter(now);
    }

    /** 1回を数えた後の行。 */
    private Row counted(Row row, LocalDateTime now, int limit) {
        boolean newWindow = row == null || row.windowStartedAt() == null
                || !row.windowStartedAt().plusSeconds(properties.getWindowSeconds()).isAfter(now);
        int count = newWindow ? 1 : row.attemptCount() + 1;
        return new Row(row == null ? null : row.id(), newWindow ? now : row.windowStartedAt(), count,
                count >= limit ? now.plusSeconds(properties.getBlockSeconds()) : null);
    }

    /** 成功で戻した後の行（口座の行は全て消し、送信元の行は1つ戻す）。 */
    private static Row refunded(Row row, boolean all, int limit) {
        int count = all ? 0 : Math.max(0, row.attemptCount() - 1);
        return new Row(row.id(), count == 0 ? null : row.windowStartedAt(), count, count >= limit ? row.blockedUntil() : null);
    }

    private String metricsSource(HttpServletRequest request) {
        String source = source(request);
        return source == null ? "" : source;
    }

    /** lock の順を揃えるため、常に「送信元だけの行 → 口座の行」の順。 */
    private List<Scope> scopes(Kind kind, String account, HttpServletRequest request) {
        String source = source(request);
        String sourceHash = hash("source", source == null ? "UNKNOWN" : source);
        boolean restricted = kind == Kind.ACTIVATION;
        List<Scope> scopes = new ArrayList<>();
        scopes.add(new Scope(kind, hash("account", ANY), sourceHash,
                restricted ? properties.getPerSourceRestricted() : properties.getPerSource(), true));
        if (StringUtils.hasText(account)) {
            scopes.add(new Scope(kind, hash("account", normalize(account)), sourceHash, properties.getAccountPerSource(), false));
        }
        return scopes;
    }

    private String source(HttpServletRequest request) {
        String source = request == null ? null : clientIpResolver.resolve(request);
        return StringUtils.hasText(source) && !"unknown".equals(source) ? source : null;
    }

    private static String normalize(String account) {
        return Normalizer.normalize(account, Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
    }

    private String hash(String label, String value) {
        return SecurityHashUtil.sha256(sessionProperties.getHashKey() + ":login-throttle:" + label + ":" + value);
    }

    private TransactionTemplate ownTransaction() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }

    private static final class Scope {
        private final Kind kind;
        private final String accountHash;
        private final String sourceHash;
        private final int limit;
        private final boolean sourceOnly;
        private Long id;

        private Scope(Kind kind, String accountHash, String sourceHash, int limit, boolean sourceOnly) {
            this.kind = kind;
            this.accountHash = accountHash;
            this.sourceHash = sourceHash;
            this.limit = limit;
            this.sourceOnly = sourceOnly;
        }
    }
}
