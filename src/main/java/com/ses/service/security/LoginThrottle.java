package com.ses.service.security;

import com.ses.common.util.ClientIpResolver;
import com.ses.common.util.SecurityHashUtil;
import com.ses.config.LocalPasswordLoginPolicy;
import com.ses.config.LoginThrottleProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PersistentSessionProperties;
import com.ses.mapper.LoginKnownSourceMapper;
import com.ses.entity.SysUser;
import com.ses.mapper.LoginThrottleMapper;
import com.ses.mapper.LoginThrottleMapper.Row;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AuditLogService;
import com.ses.service.security.impl.LoginDeviceCookies;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.text.Normalizer;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * ログイン等の節流（ENT-AUTH-E C1）。送信元と、送信元×口座の2つで、照合の前に1回分を払い、成功で戻す。
 *
 * <ul>
 *   <li>上限に達したら照合の前に断る。口座があるかどうかに依らず、入力された名前で数える（応答にも計数にも、口座の有無の差を出さない）。</li>
 *   <li>両方の要素を済ませた browser（{@link LoginDeviceCookies}）の login は、その browser だけの枠で数える。同じ送信元（社内の NAT）の他人が
 *       起こした停止に巻き込まれない。緊急の口座と初期管理者は、送信元の合計を見ない（ENT-AUTH-E2 P1-2）。</li>
 *   <li>再認証・第二要素のように口座が分かっている試行は、送信元の合計を見ない（1人が全員を止められないように。再認証は送信元×口座、第二要素は
 *       {@code MfaAttemptService} の本人の行）。</li>
 *   <li>送信元は {@link ClientIpResolver}（信頼する proxy が追記した1 hop だけ）。{@code TRUSTED_PROXIES} が無い・誤っている時は全員が
 *       proxy の1つの送信元になる。その時も緩まず、送信元だけの上限に達した間は全員を断る（安全側）。IPv6 は /64 を1つの送信元とする。</li>
 *   <li>metrics の Basic は、この process の memory だけで数える。DB が止まっている・接続が尽きている・backup の静止中（書けない）でも、
 *       監視が metrics を採れるようにする（instance ごとに数える）。</li>
 *   <li>停止は、実際に断った最初の1回だけを監査に残す（上限の回が成功した時は残さない）。送信元の合計の停止は、管理者が解除できる
 *       （{@link #releaseSources}）。</li>
 *   <li>行は鍵付きの hash だけを持つ。行を既にあるものとして主キーで lock する（無い行の {@code FOR UPDATE} は別の送信元と deadlock する）。</li>
 * </ul>
 */
@Slf4j
@Component
@EnableConfigurationProperties(LoginThrottleProperties.class)
public class LoginThrottle {

    /** 節流の種類。 */
    public enum Kind { LOGIN, ACTIVATION, REAUTH, METRICS }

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

    /** 両方の要素を済ませた browser の cookie。未配線（単体の生成）なら使わない。 */
    private LoginDeviceCookies deviceCookies;
    /** 停止の監査。未配線なら log だけ。 */
    private AuditLogService auditLogService;
    /** 緊急の口座かを確かめる。未配線（単体の生成）なら、送信元の優遇を使わない。 */
    private SysUserMapper sysUserMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSysUserMapper(SysUserMapper sysUserMapper) {
        this.sysUserMapper = sysUserMapper;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDeviceCookies(LoginDeviceCookies deviceCookies) {
        this.deviceCookies = deviceCookies;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAuditLogService(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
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
            scope.id = row.id();
            if (blocked(row, now)) {
                recordRefused(scope, row, account, request);
                return false;
            }
        }
        Refusal refused = ownTransaction().execute(status -> {
            LocalDateTime lockedNow = LocalDateTime.now(clock);
            List<Row> rows = new ArrayList<>();
            for (Scope scope : scopes) {
                Row row = mapper.selectForUpdate(scope.id);
                if (row == null || blocked(row, lockedNow)) {
                    return new Refusal(scope, row);
                }
                rows.add(row);
            }
            for (int i = 0; i < rows.size(); i++) {
                Row counted = counted(rows.get(i), lockedNow, scopes.get(i).limit);
                mapper.store(counted.id(), counted.windowStartedAt(), counted.attemptCount(), counted.blockedUntil(), lockedNow);
            }
            return null;
        });
        if (refused != null) {
            recordRefused(refused.scope(), refused.row(), account, request);
        }
        return refused == null;
    }

    /**
     * 停止の間に断った最初の1回だけを残す（誰の名前への・どこからの試行か。断るごとには残さない。上限の回が成功して停止が無くなった時は、
     * 何も断っていないので残さない。ENT-AUTH-E2 P3-16・E3 P3-7）。監査の送信元は、節流の行と照らせる hash の先頭だけにし、address は app の
     * log にだけ出す。
     */
    private void recordRefused(Scope scope, Row row, String account, HttpServletRequest request) {
        // 印を付けた後の拒否では、行を lock しない（停止の間の洪水が1行の待ちで接続を埋めない。ENT-AUTH-E4 P2-1）
        if (row == null || row.attemptCount() != scope.limit
                || !Integer.valueOf(1).equals(ownTransaction().execute(status -> mapper.markRefused(scope.id, scope.limit)))) {
            return;
        }
        String kind = scope.sourceOnly ? "SOURCE" : "ACCOUNT";
        log.warn("[節流] 試行が上限に達したため止めました: kind={} scope={} source={}", scope.kind, kind, source(request));
        if (auditLogService != null) {
            auditLogService.record(account == null ? null : account.trim().length() > 50 ? account.trim().substring(0, 50) : account.trim(),
                    "AUTH", "/internal/login-throttle?kind=" + scope.kind + "&scope=" + kind + "&source="
                            + scope.sourceHash.substring(0, 16), 429, "LOGIN_THROTTLED", false);
        }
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

    /** 送信元の合計（login と設定コードの入口）の回数と期限を、全ての送信元で消す（管理者の解除。口座の分は消さない）。 */
    public int releaseSources() {
        return mapper.releaseAccount(tenantId(), sourceTotal());
    }

    /** 口座の分の回数と期限を、全ての送信元・端末・種類で消す（管理者の解除）。 */
    public void releaseAccount(Long userId, String username) {
        for (String account : List.of(username, "user:" + userId, device(userId))) {
            mapper.releaseAccount(tenantId(), hash("account", normalize(account)));
        }
    }

    /** 端末の枠で払った login の、第二要素が済んだ。 */
    public void succeedDevice(Long userId) {
        mapper.releaseAccount(tenantId(), hash("account", normalize(device(userId))));
    }

    /** この要求の browser が、この利用者として両方の要素を済ませているか（login の試行を払った後だけ）。 */
    public static boolean isTrustedDevice(Long userId, HttpServletRequest request) {
        return LoginDeviceCookies.isTrusted(userId, request);
    }

    /** 両方の要素を済ませた browser へ cookie を出す。 */
    public void trustDevice(Long userId, HttpServletRequest request, HttpServletResponse response) {
        if (deviceCookies != null) {
            deviceCookies.issue(userId, request, response);
        }
    }

    /** 今の端末の cookie の版（分からなければ null）。省略を選んだ人の、第二要素の完了の前に読む。 */
    public Integer deviceGeneration(Long userId) {
        return deviceCookies == null ? null : deviceCookies.currentGeneration(userId);
    }

    /** 本人が確認コードの省略を選んだ browser へ cookie を出す（{@code generation} は {@link #deviceGeneration} で先に読んだ版）。 */
    public void rememberDevice(Long userId, int generation, java.time.Instant provedAt, HttpServletRequest request,
                               HttpServletResponse response) {
        if (deviceCookies != null) {
            deviceCookies.issueRemembered(userId, generation, provedAt, request, response);
        }
    }

    /**
     * 本人がこの要求の送信元から、以前にログインに成功しているか（両方の要素を済ませた browser の login も同じ）。送信元が分からない要求は
     * 「知らない」。緊急の口座と初期管理者は、どの送信元からの誤りも数える（以前は一般の利用者として login していても。E3 P3-6）。
     */
    public boolean isKnownSource(Long userId, HttpServletRequest request) {
        return (isTrustedDevice(userId, request) || isRememberedSource(userId, request)) && !isReserved(userId);
    }

    private boolean isRememberedSource(Long userId, HttpServletRequest request) {
        String source = source(request);
        return userId != null && source != null && knownSourceMapper.count(tenantId(), userId, hash("source", source),
                LocalDateTime.now(clock).minusDays(properties.getKnownSourceDays())) > 0;
    }

    /** 緊急の口座か初期管理者か（確かめられない時は、そうであるとして扱う）。 */
    private boolean isReserved(Long userId) {
        SysUser user = sysUserMapper == null ? null : sysUserMapper.selectById(userId);
        return user == null || LocalPasswordLoginPolicy.isReservedAccount(oidcProperties, user.getUsername());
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

    /** 端末の cookie を全て効かなくする（session の失効・回復コードの作り直し）。 */
    public void forgetDevices(Long userId) {
        if (deviceCookies != null) {
            deviceCookies.revokeAll(userId);
        }
    }

    /** 資格情報を設定し直した・停止した。それまでの送信元を「知らない」に戻し、端末の cookie を全て効かなくする。 */
    public void forgetTrust(Long userId) {
        knownSourceMapper.forget(tenantId(), userId, LocalDateTime.of(1970, 1, 2, 0, 0));
        forgetDevices(userId);
    }

    /** 2つの名前が同じ口座を指すか（DB の照合順序は、アクセントや見えない文字の違いを区別しない）。 */
    public static boolean sameAccountName(String input, String stored) {
        return input != null && stored != null && normalize(input).equals(normalize(stored));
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
        // 停止の間の回数は上限ちょうどにする（断った印を付けた行と区別する。LoginThrottleMapper#markRefused）
        return new Row(row == null ? null : row.id(), newWindow ? now : row.windowStartedAt(), Math.min(count, limit),
                count >= limit ? now.plusSeconds(properties.getBlockSeconds()) : null);
    }

    /** 成功で戻した後の行（口座の行は全て消し、送信元の行は1つ戻す）。 */
    private static Row refunded(Row row, boolean all, int limit) {
        int count = all ? 0 : Math.max(0, Math.min(row.attemptCount(), limit) - 1);
        return new Row(row.id(), count == 0 ? null : row.windowStartedAt(), count, count >= limit ? row.blockedUntil() : null);
    }

    private String metricsSource(HttpServletRequest request) {
        String source = source(request);
        return source == null ? "" : source;
    }

    /** lock の順を揃えるため、常に「送信元だけの行 → 口座の行」の順。 */
    private List<Scope> scopes(Kind kind, String account, HttpServletRequest request) {
        LoginDeviceCookies.Device trusted = kind == Kind.LOGIN && deviceCookies != null
                ? deviceCookies.trusted(account, request) : null;
        if (trusted != null) {
            return List.of(new Scope(kind, hash("account", normalize(device(trusted.userId()))), hash("device", trusted.id()),
                    properties.getAccountPerSource(), false));
        }
        String source = source(request);
        String sourceHash = hash("source", source == null ? "UNKNOWN" : source);
        List<Scope> scopes = new ArrayList<>();
        if (kind == Kind.ACTIVATION) {
            scopes.add(new Scope(kind, sourceTotal(), sourceHash, properties.getPerSourceRestricted(), true));
        } else if (kind == Kind.LOGIN && !LocalPasswordLoginPolicy.isReservedAccount(oidcProperties, account)) {
            scopes.add(new Scope(kind, sourceTotal(), sourceHash, properties.getPerSource(), true));
        }
        if (StringUtils.hasText(account)) {
            scopes.add(new Scope(kind, hash("account", normalize(account)), sourceHash, properties.getAccountPerSource(), false));
        }
        return scopes;
    }

    private String source(HttpServletRequest request) {
        String source = request == null ? null : clientIpResolver.resolve(request);
        return StringUtils.hasText(source) && !"unknown".equals(source) ? network(source) : null;
    }

    /**
     * 送信元の単位。IPv6 は /64（1人が持つ範囲）、IPv4 を写した address は IPv4、それ以外はそのまま。送信元で数える所は全てこの単位にする
     * （数え方が違うと、知っている送信元の /64 の中で address を変えるだけで上限を外せる。E3 P2-A）。
     */
    public static String network(String source) {
        if (source.indexOf(':') < 0 || !source.matches("[0-9A-Fa-f:.]+")) {
            return source;
        }
        try {
            // 数字だけの address なので名前解決はしない。IPv4 を写した address は IPv4 になる
            InetAddress address = InetAddress.getByName(source);
            byte[] bytes = address.getAddress();
            return bytes.length == 4 ? address.getHostAddress()
                    : HexFormat.of().formatHex(bytes, 0, 8) + "::/64";
        } catch (UnknownHostException malformed) {
            return source;
        }
    }

    private static String device(Long userId) {
        return "user-device:" + userId;
    }

    private static String normalize(String account) {
        return Normalizer.normalize(account, Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
    }

    /** 送信元の合計の行の口座の欄。口座の行（利用者名の hash）と衝突しない、別の label にする（ENT-AUTH-E4 P2-2）。 */
    private String sourceTotal() {
        return hash("source-total", "");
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

    /** 断った所と、その時に読んだ行。 */
    private record Refusal(Scope scope, Row row) {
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
