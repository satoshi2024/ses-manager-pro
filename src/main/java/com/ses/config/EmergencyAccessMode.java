package com.ses.config;

import com.ses.common.constant.StatusConstants;
import com.ses.entity.BreakGlassIncident;
import com.ses.entity.SysUser;
import com.ses.mapper.BreakGlassIncidentMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserMfaMapper;
import com.ses.service.AuditLogService;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecurityNotifier;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 配備の設定による緊急の入口（ENT-AUTH-F1 裁定6）。日常の管理者が誰もログインできない時（IdP の障害・全員の認証アプリの紛失）に、企業の IT が
 * 配備の設定 {@code EMERGENCY_ACCESS_EXPIRES_AT}（起動から4時間以内の日本時間の日時）と {@code EMERGENCY_ACCESS_TICKET}（変更の ticket の番号）を
 * 与えて再起動すると、緊急の口座だけが、期限まで、決まった最小の範囲で使えるようになる。
 *
 * <ul>
 *   <li>2つがそろった時だけ開く。片方だけ・期限切れ・4時間より先・日本時間でない・ticket の形の誤り（3〜54文字。incident の key の列の長さ
 *       64 から接頭辞の分を引いた長さ）は、起動を拒む（prod だけ。他の profile は値を見ない）。bootstrap と同時には開かない。</li>
 *   <li>起動の最後（全ての起動時検査の後）に、緊急の口座が認証アプリを登録済みであることを確かめ（未登録なら開かずに起動を拒む）、必須の監査
 *       {@value #AUDIT_CODE} を書いてから、緊急の口座の ACTIVE の incident（incident の key は {@value #INCIDENT_KEY_PREFIX} と ticket）を
 *       作る。同じ ticket は1回だけ: 再起動しても作り直さず、期限も延ばさない。同じ ticket の incident が既に閉じていれば起動を拒む（ticket を
 *       替えて開き直す）。複数の task が同時に起動しても、incident の一意の key で1つになる。</li>
 *   <li><b>設定を外して再起動すると閉じる</b>（ENT-AUTH-F1b P2-2）: prod で、設定の ticket 以外の ACTIVE の緊急の incident（設定が無ければ
 *       全て）を、必須の監査 {@value #CLOSE_AUDIT_CODE} を書いてから閉じ、緊急の口座の session（永続 session を含む）を失効させ、有効な
 *       管理者全員へ通知する。期限まで待たない。</li>
 *   <li>範囲は固定の最小: 利用者・権限 group・外部 ID・認証アプリの解除・ログインの停止の解除（{@link #ALLOWED_ACTIONS}）。業務の data・
 *       個人情報・機能の開放は含まない。期限で自動に閉じる（incident の {@code enabled_until}）。開いているかは DB の incident だけで決める
 *       （この部品は状態を持たない）。</li>
 *   <li>開いたこと・閉じたことを有効な管理者全員へ通知する。</li>
 * </ul>
 */
@Component
public class EmergencyAccessMode {

    private static final Logger log = LoggerFactory.getLogger(EmergencyAccessMode.class);

    public static final String EXPIRES_AT_PROPERTY = "app.security.emergency-access.expires-at";
    public static final String TICKET_PROPERTY = "app.security.emergency-access.ticket";
    public static final String AUDIT_CODE = "EMERGENCY_ACCESS_OPENED";
    public static final String CLOSE_AUDIT_CODE = "EMERGENCY_ACCESS_CLOSED";
    /** 緊急の入口を閉じた時の永続 session の失効の理由。 */
    public static final String REVOKE_REASON = "EMERGENCY_ACCESS_CLOSED";
    public static final String INCIDENT_KEY_PREFIX = "EMERGENCY:";
    /** ticket の最大の長さ（{@code t_break_glass_incident.incident_key} の 64 文字から接頭辞の 10 文字を引く）。 */
    public static final int MAX_TICKET_LENGTH = 54;
    /** 期限として許す最大の長さ。 */
    static final Duration MAX_WINDOW = Duration.ofHours(4);
    /** ticket の形（英数字と {@code - _ . : # /} の3〜54文字）。 */
    static final Pattern TICKET_PATTERN = Pattern.compile("[A-Za-z0-9._:#/-]{3," + MAX_TICKET_LENGTH + "}");
    private static final ZoneOffset JST = ZoneOffset.ofHours(9);

    /** 緊急の入口で使える操作（固定。利用者・権限 group・外部 ID・認証アプリの解除・停止の解除）。 */
    public static final Set<String> ALLOWED_ACTIONS = Set.of("user.view", "user.create", "user.update", "permission.view",
            "permission.manage", "identity-provider.view", "identity-provider.create", "identity-provider.update", "mfa.reset");

    private final Environment environment;
    private final Clock clock;
    private final ObjectProvider<OidcSecurityProperties> oidcProperties;
    private final ObjectProvider<SysUserMapper> sysUserMapper;
    private final ObjectProvider<BreakGlassIncidentMapper> incidentMapper;
    private final ObjectProvider<AuditLogService> auditLogService;
    private final ObjectProvider<SecurityNotifier> securityNotifier;
    private final ObjectProvider<PlatformTransactionManager> transactionManager;
    private final ObjectProvider<ProductionBootstrapMode> bootstrapMode;
    private final ObjectProvider<UserMfaMapper> userMfaMapper;
    private final ObjectProvider<PersistentSessionService> persistentSessionService;
    /** 作る incident の期限（validateAtStartup で読んだ設定。開いているかの判定には使わない）。 */
    private volatile Instant configuredDeadline;
    private volatile String ticket;

    @Autowired
    public EmergencyAccessMode(Environment environment, Clock clock, ObjectProvider<OidcSecurityProperties> oidcProperties,
                               ObjectProvider<SysUserMapper> sysUserMapper, ObjectProvider<BreakGlassIncidentMapper> incidentMapper,
                               ObjectProvider<AuditLogService> auditLogService, ObjectProvider<SecurityNotifier> securityNotifier,
                               ObjectProvider<PlatformTransactionManager> transactionManager,
                               ObjectProvider<ProductionBootstrapMode> bootstrapMode, ObjectProvider<UserMfaMapper> userMfaMapper,
                               ObjectProvider<PersistentSessionService> persistentSessionService) {
        this.environment = environment;
        this.clock = clock;
        this.oidcProperties = oidcProperties;
        this.sysUserMapper = sysUserMapper;
        this.incidentMapper = incidentMapper;
        this.auditLogService = auditLogService;
        this.securityNotifier = securityNotifier;
        this.transactionManager = transactionManager;
        this.bootstrapMode = bootstrapMode;
        this.userMfaMapper = userMfaMapper;
        this.persistentSessionService = persistentSessionService;
    }

    /** 期限と ticket の形の検査（読むだけ。prod だけ）。 */
    @PostConstruct
    void validateAtStartup() {
        String rawExpiresAt = environment.getProperty(EXPIRES_AT_PROPERTY);
        String rawTicket = environment.getProperty(TICKET_PROPERTY);
        boolean hasExpiresAt = StringUtils.hasText(rawExpiresAt);
        boolean hasTicket = StringUtils.hasText(rawTicket);
        if (!production()) {
            if (hasExpiresAt || hasTicket) {
                log.warn("[緊急の入口] EMERGENCY_ACCESS_* は prod の profile 以外では使いません");
            }
            return;
        }
        if (!hasExpiresAt && !hasTicket) {
            return;
        }
        if (hasExpiresAt != hasTicket) {
            throw refuse("EMERGENCY_ACCESS_EXPIRES_AT と EMERGENCY_ACCESS_TICKET は2つそろえて設定してください");
        }
        String trimmedTicket = rawTicket.trim();
        if (!TICKET_PATTERN.matcher(trimmedTicket).matches()) {
            throw refuse("EMERGENCY_ACCESS_TICKET は英数字と - _ . : # / の3〜" + MAX_TICKET_LENGTH + "文字にしてください");
        }
        OffsetDateTime parsed;
        try {
            parsed = OffsetDateTime.parse(rawExpiresAt.trim());
        } catch (DateTimeParseException e) {
            throw refuse("EMERGENCY_ACCESS_EXPIRES_AT は日本時間の日時（例: 2026-12-01T18:00:00+09:00）で指定してください");
        }
        if (!JST.equals(parsed.getOffset())) {
            throw refuse("EMERGENCY_ACCESS_EXPIRES_AT は日本時間（+09:00）で指定してください");
        }
        Instant deadline = parsed.toInstant();
        Instant now = Instant.now(clock);
        if (!deadline.isAfter(now)) {
            throw refuse("EMERGENCY_ACCESS_EXPIRES_AT は既に過ぎています。設定を外して再起動してください");
        }
        if (Duration.between(now, deadline).compareTo(MAX_WINDOW) > 0) {
            throw refuse("EMERGENCY_ACCESS_EXPIRES_AT は起動から4時間以内にしてください");
        }
        ProductionBootstrapMode bootstrap = bootstrapMode.getIfAvailable();
        if (bootstrap != null && bootstrap.isRequested()) {
            throw refuse("緊急の入口と bootstrap は同時に開けません");
        }
        this.ticket = trimmedTicket;
        this.configuredDeadline = deadline;
    }

    /**
     * 起動の最後に、設定の ticket 以外の緊急の incident を閉じ、設定があれば必須の監査を書いて incident を作る（同じ ticket は1回だけ）。
     * 全ての起動時検査（{@code ApplicationRunner} の {@code ProductionSecurityConfigurationValidator} 等）が通った後の
     * {@link ApplicationReadyEvent} で行う: 起動を拒む構成で緊急の口座を開かない。ここで失敗すれば起動も失敗する。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void openWhenReady() {
        if (!production()) {
            return;
        }
        String current = ticket == null ? null : INCIDENT_KEY_PREFIX + ticket;
        closeLeftovers(current);
        if (current == null) {
            return;
        }
        SysUser account = emergencyAccount();
        String tenantId = account.getTenantId().trim();
        BreakGlassIncidentMapper incidents = incidentMapper.getObject();
        BreakGlassIncident existing = incidents.selectByKey(tenantId, current);
        if (existing != null) {
            continueExisting(existing);
            return;
        }
        requireEnrolled(account, tenantId);
        LocalDateTime now = LocalDateTime.now(clock);
        Instant deadline = configuredDeadline;
        LocalDateTime until = LocalDateTime.ofInstant(deadline, clock.getZone());
        try {
            new TransactionTemplate(transactionManager.getObject()).executeWithoutResult(status -> {
                auditLogService.getObject().recordRequired(null, "SECURITY", "/internal/emergency-access?ticket=" + ticket
                        + "&expires-at=" + deadline + "&user=" + account.getId(), 200, AUDIT_CODE, true);
                BreakGlassIncident incident = new BreakGlassIncident();
                incident.setTenantId(tenantId);
                incident.setIncidentKey(current);
                incident.setStatus("ACTIVE");
                incident.setReason("配備の設定による緊急の入口");
                incident.setIdpOutageConfirmed(1);
                incident.setCorrelationId(ticket);
                incident.setAllowedActions(String.join(",", new java.util.TreeSet<>(ALLOWED_ACTIONS)));
                incident.setRequestedBy(account.getId());
                incident.setEnabledFrom(now);
                incident.setEnabledUntil(until);
                if (incidents.insert(incident) != 1) {
                    throw new IllegalStateException("緊急の入口の incident を作れません");
                }
            });
        } catch (DuplicateKeyException concurrent) {
            // 同時に起動した別の task が先に作った
            BreakGlassIncident created = incidents.selectByKey(tenantId, current);
            if (created == null) {
                throw refuse("緊急の入口の incident を確かめられません");
            }
            continueExisting(created);
            return;
        } catch (RuntimeException e) {
            throw new IllegalStateException("[緊急の入口] 必須の監査か incident を書けないため起動しません", e);
        }
        log.warn("[緊急の入口] 緊急の口座を期限 {} まで開きました（ticket {}）。作業が終わったら設定を外して再起動してください", deadline, ticket);
        notifyQuietly(notifier -> notifier.emergencyAccessOpened(ticket, until));
    }

    /**
     * 設定の ticket 以外の ACTIVE の緊急の incident を閉じる（設定を外して再起動した時。ENT-AUTH-F1b P2-2）。incident ごとに、必須の監査と
     * 状態の変更を1つの transaction で書き、緊急の口座の永続 session を失効させてから、管理者へ知らせる。書けなければ起動しない（閉じたかどうか
     * 分からないまま緊急の口座を開いておかない）。
     */
    private void closeLeftovers(String keep) {
        String tenantId = configuredTenant();
        BreakGlassIncidentMapper incidents = incidentMapper.getObject();
        List<BreakGlassIncident> open;
        try {
            open = incidents.selectActiveEmergency(tenantId);
        } catch (RuntimeException e) {
            throw new IllegalStateException("[緊急の入口] 開いたままの緊急の入口を確かめられないため起動しません", e);
        }
        for (BreakGlassIncident incident : open) {
            if (keep != null && keep.equals(incident.getIncidentKey())) {
                continue;
            }
            LocalDateTime now = LocalDateTime.now(clock);
            String closedTicket = incident.getIncidentKey().substring(INCIDENT_KEY_PREFIX.length());
            boolean[] closed = {false};
            try {
                new TransactionTemplate(transactionManager.getObject()).executeWithoutResult(status -> {
                    auditLogService.getObject().recordRequired(null, "SECURITY", "/internal/emergency-access?ticket=" + closedTicket
                            + "&closed=restart&user=" + incident.getRequestedBy(), 200, CLOSE_AUDIT_CODE, true);
                    closed[0] = incidents.closeEmergency(tenantId, incident.getId(), now) == 1;
                    if (closed[0]) {
                        PersistentSessionService sessions = persistentSessionService.getIfAvailable();
                        if (sessions != null && incident.getRequestedBy() != null) {
                            sessions.revokeAllForUser(incident.getRequestedBy(), REVOKE_REASON);
                        }
                    } else {
                        // 並んで起動した別の task が先に閉じた（監査も戻す）
                        status.setRollbackOnly();
                    }
                });
            } catch (RuntimeException e) {
                throw new IllegalStateException("[緊急の入口] 開いたままの緊急の入口を閉じられないため起動しません", e);
            }
            if (closed[0]) {
                log.warn("[緊急の入口] 設定が外れたため、ticket {} の緊急の入口を閉じました（期限 {} を待たずに）", closedTicket, incident.getEnabledUntil());
                notifyQuietly(notifier -> notifier.emergencyAccessClosed(closedTicket));
            }
        }
    }

    /** 同じ ticket の incident が既にある（再起動・同時の起動）。延ばさずに続け、閉じていれば起動を拒む。 */
    private void continueExisting(BreakGlassIncident existing) {
        LocalDateTime now = LocalDateTime.now(clock);
        if (!"ACTIVE".equals(existing.getStatus()) || existing.getEnabledUntil() == null || !existing.getEnabledUntil().isAfter(now)) {
            throw refuse("この EMERGENCY_ACCESS_TICKET の緊急の入口は既に閉じています（同じ ticket は1回だけ）。設定を外すか ticket を替えてください");
        }
        log.warn("[緊急の入口] ticket {} の緊急の入口は開いたままです（期限 {}。再起動では延ばしません）", ticket, existing.getEnabledUntil());
    }

    /** 緊急の口座が認証アプリを登録していなければ開かない（パスワードだけで入って登録できてしまうため。ENT-AUTH-F1b P3-2）。 */
    private void requireEnrolled(SysUser account, String tenantId) {
        int enrolled;
        try {
            enrolled = userMfaMapper.getObject().countEnrolled(tenantId, account.getId());
        } catch (RuntimeException e) {
            throw new IllegalStateException("[緊急の入口] 緊急の口座の認証アプリの登録を確かめられないため起動しません", e);
        }
        if (enrolled < 1) {
            throw refuse("緊急の口座（BREAK_GLASS_USERNAMES）が認証アプリを登録していないため、緊急の入口を開けません。"
                    + "EMERGENCY_ACCESS_EXPIRES_AT と EMERGENCY_ACCESS_TICKET を外して起動し、日常の管理者が緊急の口座の認証アプリを登録させてから"
                    + "開き直してください（日常の管理者が誰もログインできない時は、承認を得て bootstrap を再開してください）");
        }
    }

    private SysUser emergencyAccount() {
        OidcSecurityProperties properties = oidcProperties.getObject();
        List<String> names = properties.getBreakGlassUsernames() == null ? List.of()
                : properties.getBreakGlassUsernames().stream().filter(StringUtils::hasText).map(String::trim).toList();
        if (names.size() != 1) {
            throw refuse("緊急の入口には、緊急の口座（BREAK_GLASS_USERNAMES）がちょうど1つ要ります");
        }
        SysUser user = sysUserMapper.getObject().selectByUsername(names.get(0));
        if (user == null || !names.get(0).equals(user.getUsername()) || !StatusConstants.ROLE_ADMIN.equals(user.getRole())
                || !Integer.valueOf(1).equals(user.getStatus()) || !StringUtils.hasText(user.getTenantId())) {
            throw refuse("緊急の口座が有効な管理者として見つかりません");
        }
        // 開く incident と、設定を外した時に閉じる incident を同じ tenant で扱う（閉じる側は設定の tenant で探す。F1c P3-b）
        if (!configuredTenant().equals(user.getTenantId().trim())) {
            throw refuse("緊急の口座（BREAK_GLASS_USERNAMES）の tenant が設定の tenant（OIDC_TENANT_ID）と違います");
        }
        return user;
    }

    private String configuredTenant() {
        OidcSecurityProperties properties = oidcProperties.getIfAvailable();
        return properties != null && StringUtils.hasText(properties.getTenantId()) ? properties.getTenantId().trim() : "default";
    }

    private void notifyQuietly(java.util.function.Consumer<SecurityNotifier> send) {
        SecurityNotifier notifier = securityNotifier.getIfAvailable();
        if (notifier == null) {
            return;
        }
        try {
            send.accept(notifier);
        } catch (RuntimeException e) {
            log.warn("[緊急の入口] 管理者へ通知できません: exceptionClass={}", e.getClass().getSimpleName());
        }
    }

    private boolean production() {
        return environment.acceptsProfiles(Profiles.of("prod"));
    }

    private static IllegalStateException refuse(String message) {
        return new IllegalStateException("[緊急の入口] " + message);
    }
}
