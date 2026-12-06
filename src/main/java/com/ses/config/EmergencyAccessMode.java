package com.ses.config;

import com.ses.common.constant.StatusConstants;
import com.ses.entity.BreakGlassIncident;
import com.ses.entity.SysUser;
import com.ses.mapper.BreakGlassIncidentMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AuditLogService;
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
 *   <li>2つがそろった時だけ開く。片方だけ・期限切れ・4時間より先・日本時間でない・ticket の形の誤りは、起動を拒む（prod だけ。他の profile は
 *       値を見ない）。bootstrap と同時には開かない。</li>
 *   <li>起動の最後（全ての起動時検査の後）に、必須の監査 {@value #AUDIT_CODE} を書いてから、緊急の口座の ACTIVE の incident（incident の key は
 *       {@value #INCIDENT_KEY_PREFIX} と ticket）を作る。同じ ticket は1回だけ: 再起動しても作り直さず、期限も延ばさない。同じ ticket の
 *       incident が既に閉じていれば起動を拒む（ticket を替えて開き直す）。複数の task が同時に起動しても、incident の一意の key で1つになる。</li>
 *   <li>範囲は固定の最小: 利用者・権限 group・外部 ID・認証アプリの解除・ログインの停止の解除（{@link #ALLOWED_ACTIONS}）。業務の data・
 *       個人情報・機能の開放は含まない。期限で自動に閉じる（incident の {@code enabled_until}）。</li>
 *   <li>開いたことを有効な管理者全員へ通知する。</li>
 * </ul>
 */
@Component
public class EmergencyAccessMode {

    private static final Logger log = LoggerFactory.getLogger(EmergencyAccessMode.class);

    public static final String EXPIRES_AT_PROPERTY = "app.security.emergency-access.expires-at";
    public static final String TICKET_PROPERTY = "app.security.emergency-access.ticket";
    public static final String AUDIT_CODE = "EMERGENCY_ACCESS_OPENED";
    public static final String INCIDENT_KEY_PREFIX = "EMERGENCY:";
    /** 期限として許す最大の長さ。 */
    static final Duration MAX_WINDOW = Duration.ofHours(4);
    /** ticket の形（英数字と {@code - _ . : # /} の3〜64文字）。 */
    static final Pattern TICKET_PATTERN = Pattern.compile("[A-Za-z0-9._:#/-]{3,64}");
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
    private volatile Instant expiresAt;
    private volatile String ticket;

    @Autowired
    public EmergencyAccessMode(Environment environment, Clock clock, ObjectProvider<OidcSecurityProperties> oidcProperties,
                               ObjectProvider<SysUserMapper> sysUserMapper, ObjectProvider<BreakGlassIncidentMapper> incidentMapper,
                               ObjectProvider<AuditLogService> auditLogService, ObjectProvider<SecurityNotifier> securityNotifier,
                               ObjectProvider<PlatformTransactionManager> transactionManager,
                               ObjectProvider<ProductionBootstrapMode> bootstrapMode) {
        this.environment = environment;
        this.clock = clock;
        this.oidcProperties = oidcProperties;
        this.sysUserMapper = sysUserMapper;
        this.incidentMapper = incidentMapper;
        this.auditLogService = auditLogService;
        this.securityNotifier = securityNotifier;
        this.transactionManager = transactionManager;
        this.bootstrapMode = bootstrapMode;
    }

    /** 期限と ticket の形の検査（読むだけ。prod だけ）。 */
    @PostConstruct
    void validateAtStartup() {
        String rawExpiresAt = environment.getProperty(EXPIRES_AT_PROPERTY);
        String rawTicket = environment.getProperty(TICKET_PROPERTY);
        boolean hasExpiresAt = StringUtils.hasText(rawExpiresAt);
        boolean hasTicket = StringUtils.hasText(rawTicket);
        if (!environment.acceptsProfiles(Profiles.of("prod"))) {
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
            throw refuse("EMERGENCY_ACCESS_TICKET は英数字と - _ . : # / の3〜64文字にしてください");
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
        this.expiresAt = deadline;
    }

    /**
     * 起動の最後に、必須の監査を書いて incident を作る（同じ ticket は1回だけ）。全ての起動時検査（{@code ApplicationRunner} の
     * {@code ProductionSecurityConfigurationValidator} 等）が通った後の {@link ApplicationReadyEvent} で行う: 起動を拒む構成で緊急の口座を
     * 開かない。ここで失敗すれば起動も失敗する。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void openWhenReady() {
        if (ticket == null) {
            return;
        }
        SysUser account = emergencyAccount();
        String key = INCIDENT_KEY_PREFIX + ticket;
        BreakGlassIncidentMapper incidents = incidentMapper.getObject();
        String tenantId = account.getTenantId().trim();
        BreakGlassIncident existing = incidents.selectByKey(tenantId, key);
        if (existing != null) {
            continueExisting(existing);
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime until = LocalDateTime.ofInstant(expiresAt, clock.getZone());
        try {
            new TransactionTemplate(transactionManager.getObject()).executeWithoutResult(status -> {
                auditLogService.getObject().recordRequired(null, "SECURITY", "/internal/emergency-access?ticket=" + ticket
                        + "&expires-at=" + expiresAt + "&user=" + account.getId(), 200, AUDIT_CODE, true);
                BreakGlassIncident incident = new BreakGlassIncident();
                incident.setTenantId(tenantId);
                incident.setIncidentKey(key);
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
            BreakGlassIncident created = incidents.selectByKey(tenantId, key);
            if (created == null) {
                throw refuse("緊急の入口の incident を確かめられません");
            }
            continueExisting(created);
            return;
        } catch (RuntimeException e) {
            throw new IllegalStateException("[緊急の入口] 必須の監査か incident を書けないため起動しません", e);
        }
        log.warn("[緊急の入口] 緊急の口座を期限 {} まで開きました（ticket {}）。作業が終わったら設定を外して再起動してください", expiresAt, ticket);
        SecurityNotifier notifier = securityNotifier.getIfAvailable();
        if (notifier != null) {
            try {
                notifier.emergencyAccessOpened(ticket, until);
            } catch (RuntimeException e) {
                log.warn("[緊急の入口] 管理者へ通知できません: exceptionClass={}", e.getClass().getSimpleName());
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
        return user;
    }

    /** 開いているか（期限の内）。 */
    public boolean isOpen() {
        Instant deadline = expiresAt;
        return deadline != null && Instant.now(clock).isBefore(deadline);
    }

    private static IllegalStateException refuse(String message) {
        return new IllegalStateException("[緊急の入口] " + message);
    }
}
