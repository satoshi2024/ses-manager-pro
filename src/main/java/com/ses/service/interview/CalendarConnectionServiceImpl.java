package com.ses.service.interview;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.CalendarSyncJob;
import com.ses.entity.InterviewParticipant;
import com.ses.entity.InterviewSchedule;
import com.ses.entity.SysUser;
import com.ses.entity.UserCalendarConnection;
import com.ses.entity.UserCalendarSubscription;
import com.ses.mapper.CalendarSyncJobMapper;
import com.ses.mapper.InterviewParticipantMapper;
import com.ses.mapper.InterviewScheduleMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserCalendarConnectionMapper;
import com.ses.mapper.UserCalendarSubscriptionMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.integration.CalendarProviderAdapter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 購読URL・利用者ごとの接続・同期job（#1256）。
 * token/購読URLの平文はDB・log・画面・監査へ出さない（hash/暗号文のみ）。
 */
@Slf4j
@Service
public class CalendarConnectionServiceImpl implements CalendarConnectionService {

    private static final int MAX_ATTEMPTS = 8;

    private final UserCalendarSubscriptionMapper subscriptionMapper;
    private final UserCalendarConnectionMapper connectionMapper;
    private final CalendarSyncJobMapper syncJobMapper;
    private final InterviewScheduleMapper scheduleMapper;
    private final InterviewParticipantMapper participantMapper;
    private final SysUserMapper sysUserMapper;
    private final NotificationService notificationService;
    private final IcsGenerator icsGenerator;
    private final List<CalendarProviderAdapter> adapters;
    private final Clock clock;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String encryptionKey;
    private final String baseUrl;

    /** 同期jobを1件ごとのtransactionで処理するため（手動構築の試験では未配線でもよい）。 */
    @Autowired(required = false)
    private ObjectProvider<PlatformTransactionManager> transactionManagerProvider;

    public CalendarConnectionServiceImpl(UserCalendarSubscriptionMapper subscriptionMapper,
                                         UserCalendarConnectionMapper connectionMapper,
                                         CalendarSyncJobMapper syncJobMapper,
                                         InterviewScheduleMapper scheduleMapper,
                                         InterviewParticipantMapper participantMapper,
                                         SysUserMapper sysUserMapper,
                                         NotificationService notificationService,
                                         IcsGenerator icsGenerator,
                                         List<CalendarProviderAdapter> adapters,
                                         Clock clock,
                                         @Value("${app.calendar.token-encryption-key:${freee.token-encryption-key:}}")
                                         String encryptionKey,
                                         @Value("${app.base-url:}") String baseUrl) {
        this.subscriptionMapper = subscriptionMapper;
        this.connectionMapper = connectionMapper;
        this.syncJobMapper = syncJobMapper;
        this.scheduleMapper = scheduleMapper;
        this.participantMapper = participantMapper;
        this.sysUserMapper = sysUserMapper;
        this.notificationService = notificationService;
        this.icsGenerator = icsGenerator;
        this.adapters = adapters;
        this.clock = clock;
        this.encryptionKey = encryptionKey;
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
    }

    // ------------------------------------------------------------ 購読URL

    @Override
    @Transactional(readOnly = true)
    public SubscriptionDto subscription() {
        UserCalendarSubscription sub = ownSubscription();
        return sub == null ? new SubscriptionDto(false, false, false, false) : toDto(sub);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IssuedSubscription issueSubscription(boolean includeCustomerName, boolean includeEngineerName,
                                                boolean includeMeetingUrl) {
        UserCalendarSubscription sub = ownSubscription();
        if (sub == null) {
            sub = new UserCalendarSubscription();
            sub.setTenantId(tenant());
            sub.setUserId(SecurityUtils.currentUserId());
            sub.setVersion(0);
        }
        byte[] raw = new byte[32]; // 256bit
        new SecureRandom().nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        sub.setTokenHash(sha256(token));
        sub.setEnabledFlag(1);
        sub.setIncludeCustomerNameFlag(includeCustomerName ? 1 : 0);
        sub.setIncludeEngineerNameFlag(includeEngineerName ? 1 : 0);
        sub.setIncludeMeetingUrlFlag(includeMeetingUrl ? 1 : 0);
        if (sub.getId() == null) subscriptionMapper.insert(sub);
        else subscriptionMapper.updateById(sub);
        // 平文は発行直後のこの応答だけ。
        return new IssuedSubscription(baseUrl + "/calendar/feed/" + token + ".ics", toDto(sub));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SubscriptionDto updateSubscriptionOptions(boolean includeCustomerName, boolean includeEngineerName,
                                                     boolean includeMeetingUrl) {
        UserCalendarSubscription sub = ownSubscription();
        if (sub == null) throw BusinessException.of(404, "error.calendar.subscriptionNotFound");
        sub.setIncludeCustomerNameFlag(includeCustomerName ? 1 : 0);
        sub.setIncludeEngineerNameFlag(includeEngineerName ? 1 : 0);
        sub.setIncludeMeetingUrlFlag(includeMeetingUrl ? 1 : 0);
        subscriptionMapper.updateById(sub);
        return toDto(sub);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void disableSubscription() {
        UserCalendarSubscription sub = ownSubscription();
        if (sub == null) return;
        sub.setEnabledFlag(0);
        sub.setTokenHash(null);
        subscriptionMapper.update(null, new UpdateWrapper<UserCalendarSubscription>()
                .eq("id", sub.getId()).set("enabled_flag", 0).set("token_hash", null)
                .set("updated_at", LocalDateTime.now(clock)));
    }

    @Override
    @Transactional(readOnly = true)
    public String feed(String token) {
        if (token == null || token.isBlank()) return null;
        UserCalendarSubscription sub = subscriptionMapper.selectOne(
                new LambdaQueryWrapper<UserCalendarSubscription>()
                        .eq(UserCalendarSubscription::getTokenHash, sha256(token))
                        .eq(UserCalendarSubscription::getEnabledFlag, 1));
        if (sub == null) return null;
        SysUser user = sysUserMapper.selectById(sub.getUserId());
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) return null;
        LocalDateTime now = LocalDateTime.now(clock);
        List<InterviewSchedule> schedules = ownSchedules(sub.getTenantId(), sub.getUserId()).stream()
                .filter(s -> Set.of("CONFIRMED", "CANCELLED").contains(s.getStatus()))
                .filter(s -> !s.getStartAt().isBefore(now.minusDays(30))
                        && !s.getStartAt().isAfter(now.plusDays(180)))
                .toList();
        List<IcsGenerator.IcsEvent> events = schedules.stream().map(s -> {
            String summary = "ONE_ON_ONE".equals(s.getKind()) ? "1on1"
                    : ("WORKPLACE_VISIT".equals(s.getKind()) ? "職場見学" : "面談");
            if (Integer.valueOf(1).equals(sub.getIncludeEngineerNameFlag())) {
                String engineerName = participantName(s.getId(), "ENGINEER");
                if (engineerName != null) summary = summary + " " + engineerName;
            }
            if (Integer.valueOf(1).equals(sub.getIncludeCustomerNameFlag())) {
                String contactName = participantName(s.getId(), "CUSTOMER_CONTACT");
                if (contactName != null) summary = summary + " " + contactName;
            }
            String location = s.getLocationText();
            if (Integer.valueOf(1).equals(sub.getIncludeMeetingUrlFlag()) && s.getMeetingUrl() != null) {
                location = (location == null ? "" : location + " ") + s.getMeetingUrl();
            }
            // 他の参加者のメール・社内メモは出さない。
            return new IcsGenerator.IcsEvent(s.getCalendarUid(), s.getCalendarSequence(), "PUBLISH",
                    "CANCELLED".equals(s.getStatus()) ? "CANCELLED" : "CONFIRMED",
                    summary, null, location, s.getStartAt(), s.getEndAt(), null, null, null);
        }).toList();
        return icsGenerator.generate("PUBLISH", events);
    }

    private List<InterviewSchedule> ownSchedules(String tenantId, Long userId) {
        Set<Long> ids = new HashSet<>();
        scheduleMapper.selectList(new LambdaQueryWrapper<InterviewSchedule>()
                        .eq(InterviewSchedule::getTenantId, tenantId)
                        .eq(InterviewSchedule::getOrganizerUserId, userId))
                .forEach(s -> ids.add(s.getId()));
        participantMapper.selectList(new LambdaQueryWrapper<InterviewParticipant>()
                        .eq(InterviewParticipant::getTenantId, tenantId)
                        .eq(InterviewParticipant::getParticipantType, "USER")
                        .eq(InterviewParticipant::getParticipantId, userId))
                .forEach(p -> ids.add(p.getScheduleId()));
        if (ids.isEmpty()) return List.of();
        return scheduleMapper.selectBatchIds(ids).stream()
                .filter(s -> tenantId.equals(s.getTenantId()))
                .sorted((a, b) -> a.getStartAt().compareTo(b.getStartAt()))
                .toList();
    }

    private String participantName(Long scheduleId, String type) {
        InterviewParticipant p = participantMapper.selectOne(new LambdaQueryWrapper<InterviewParticipant>()
                .eq(InterviewParticipant::getScheduleId, scheduleId)
                .eq(InterviewParticipant::getParticipantType, type).last("LIMIT 1"));
        return p == null ? null : p.getDisplayName();
    }

    // ------------------------------------------------------------ 接続

    @Override
    @Transactional(readOnly = true)
    public List<ConnectionDto> connections() {
        return List.of("GOOGLE", "MICROSOFT").stream().map(provider -> {
            UserCalendarConnection conn = ownConnection(provider);
            return new ConnectionDto(provider, providerConfigured(provider),
                    conn == null ? "DISCONNECTED" : conn.getStatus(),
                    conn == null ? null : conn.getLastErrorKind(),
                    conn == null ? null : conn.getExpiresAt(),
                    conn != null && conn.getExternalCalendarId() != null);
        }).toList();
    }

    @Override
    public boolean providerConfigured(String provider) {
        CalendarProviderAdapter adapter = adapter(provider);
        return adapter != null && adapter.configured();
    }

    @Override
    public String authorizationUrl(String provider, String state, String codeChallenge) {
        CalendarProviderAdapter adapter = requireAdapter(provider);
        if (!adapter.configured()) throw BusinessException.of(400, "error.calendar.providerNotConfigured");
        return adapter.authorizationUrl(state, codeChallenge);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public ConnectionDto completeAuthorization(String provider, String code, String codeVerifier) {
        CalendarProviderAdapter adapter = requireAdapter(provider);
        if (!adapter.configured()) throw BusinessException.of(400, "error.calendar.providerNotConfigured");
        CalendarProviderAdapter.TokenSet tokens = adapter.exchangeCode(code, codeVerifier);
        String calendarId = adapter.createCalendar(tokens.accessToken());
        UserCalendarConnection conn = ownConnection(provider);
        if (conn == null) {
            conn = new UserCalendarConnection();
            conn.setTenantId(tenant());
            conn.setUserId(SecurityUtils.currentUserId());
            conn.setProvider(provider);
            conn.setVersion(0);
        }
        conn.setEncryptedTokens(encryptTokens(tokens));
        conn.setGrantedScopes(tokens.scopes());
        conn.setExternalCalendarId(calendarId);
        conn.setStatus("CONNECTED");
        conn.setExpiresAt(tokens.expiresInSeconds() == null ? null
                : LocalDateTime.now(clock).plusSeconds(tokens.expiresInSeconds()));
        conn.setLastErrorKind(null);
        if (conn.getId() == null) connectionMapper.insert(conn);
        else connectionMapper.updateById(conn);
        // 接続時点で今後の確定予定を積む。
        UserCalendarConnection saved = conn;
        ownSchedules(tenant(), SecurityUtils.currentUserId()).stream()
                .filter(s -> "CONFIRMED".equals(s.getStatus()))
                .forEach(s -> upsertJob(s, saved, false));
        return connections().stream().filter(c -> c.provider().equals(provider)).findFirst().orElseThrow();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void disconnect(String provider) {
        UserCalendarConnection conn = ownConnection(provider);
        if (conn == null) return;
        CalendarProviderAdapter adapter = adapter(provider);
        if (adapter != null && conn.getEncryptedTokens() != null) {
            try {
                CalendarProviderAdapter.TokenSet tokens = decryptTokens(conn);
                adapter.revoke(tokens.refreshToken() == null ? tokens.accessToken() : tokens.refreshToken());
            } catch (RuntimeException ignored) {
                // 外部取消に失敗してもtokenは消す。
            }
        }
        connectionMapper.update(null, new UpdateWrapper<UserCalendarConnection>()
                .eq("id", conn.getId()).set("encrypted_tokens", null)
                .set("status", "DISCONNECTED").set("external_calendar_id", null)
                .set("expires_at", null).set("updated_at", LocalDateTime.now(clock)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<AdminConnectionDto> adminOverview() {
        if (!"管理者".equals(SecurityUtils.currentRole())) {
            throw BusinessException.of(403, "error.accessDenied");
        }
        return connectionMapper.selectList(new LambdaQueryWrapper<UserCalendarConnection>()
                        .eq(UserCalendarConnection::getTenantId, tenant()))
                .stream()
                .map(c -> new AdminConnectionDto(c.getUserId(), c.getProvider(), c.getStatus(),
                        c.getLastErrorKind()))
                .toList();
    }

    // ------------------------------------------------------------ 同期job

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void enqueueSync(Long scheduleId, boolean cancelled) {
        InterviewSchedule schedule = scheduleMapper.selectById(scheduleId);
        if (schedule == null) return;
        Set<Long> userIds = new HashSet<>();
        if (schedule.getOrganizerUserId() != null) userIds.add(schedule.getOrganizerUserId());
        participantMapper.selectList(new LambdaQueryWrapper<InterviewParticipant>()
                        .eq(InterviewParticipant::getScheduleId, scheduleId)
                        .eq(InterviewParticipant::getParticipantType, "USER"))
                .forEach(p -> {
                    if (p.getParticipantId() != null) userIds.add(p.getParticipantId());
                });
        if (userIds.isEmpty()) return;
        connectionMapper.selectList(new LambdaQueryWrapper<UserCalendarConnection>()
                        .eq(UserCalendarConnection::getTenantId, schedule.getTenantId())
                        .in(UserCalendarConnection::getUserId, userIds)
                        .eq(UserCalendarConnection::getStatus, "CONNECTED"))
                .forEach(conn -> upsertJob(schedule, conn, cancelled));
    }

    private void upsertJob(InterviewSchedule schedule, UserCalendarConnection conn, boolean cancelled) {
        CalendarSyncJob job = syncJobMapper.selectOne(new LambdaQueryWrapper<CalendarSyncJob>()
                .eq(CalendarSyncJob::getScheduleId, schedule.getId())
                .eq(CalendarSyncJob::getConnectionId, conn.getId()));
        if (job == null) {
            job = new CalendarSyncJob();
            job.setTenantId(schedule.getTenantId());
            job.setScheduleId(schedule.getId());
            job.setConnectionId(conn.getId());
            job.setVersion(0);
            job.setAttemptCount(0);
        }
        // 古いsequenceの仕事は新しい内容で上書きする（1予定×1接続=1行）。
        job.setAction(cancelled ? "CANCEL" : "UPSERT");
        job.setCalendarSequence(schedule.getCalendarSequence());
        job.setStatus("PENDING");
        job.setNextAttemptAt(LocalDateTime.now(clock));
        job.setLastErrorKind(null);
        // 新しい内容の仕事として積み直すため、連続失敗回数は0から数える
        job.setAttemptCount(0);
        if (job.getId() == null) syncJobMapper.insert(job);
        else syncJobMapper.updateById(job);
    }

    /**
     * 最大100件の外部通信を1つのtransactionで行わない。1件ごとにtransactionを分け、
     * 1件の失敗（外部通信・DB）が他のjobの結果を巻き戻さないようにする。
     */
    @Override
    public int processSyncJobs(LocalDateTime nowTokyo) {
        List<CalendarSyncJob> due = syncJobMapper.selectList(new LambdaQueryWrapper<CalendarSyncJob>()
                .eq(CalendarSyncJob::getStatus, "PENDING")
                .le(CalendarSyncJob::getNextAttemptAt, nowTokyo)
                .orderByAsc(CalendarSyncJob::getId).last("LIMIT 100"));
        PlatformTransactionManager transactionManager = transactionManagerProvider == null
                ? null : transactionManagerProvider.getIfAvailable();
        int processed = 0;
        for (CalendarSyncJob job : due) {
            try {
                if (transactionManager == null) {
                    processJob(job, nowTokyo);
                } else {
                    new TransactionTemplate(transactionManager)
                            .executeWithoutResult(status -> processJob(job, nowTokyo));
                }
            } catch (RuntimeException e) {
                // 1件の失敗で残りを止めない。jobはPENDINGのまま次回に再試行される
                log.warn("[カレンダー同期] jobの処理に失敗しました: jobId={} exceptionType={}",
                        job.getId(), e.getClass().getSimpleName());
            }
            processed++;
        }
        return processed;
    }

    private void processJob(CalendarSyncJob job, LocalDateTime now) {
        InterviewSchedule schedule = scheduleMapper.selectById(job.getScheduleId());
        UserCalendarConnection conn = connectionMapper.selectById(job.getConnectionId());
        if (schedule == null || conn == null || !"CONNECTED".equals(conn.getStatus())) {
            markJob(job, "DEAD", "NOT_CONNECTED", null);
            return;
        }
        if (job.getCalendarSequence() != null
                && schedule.getCalendarSequence() > job.getCalendarSequence()) {
            // 古い仕事は捨て、最新sequenceで積み直す。
            job.setCalendarSequence(schedule.getCalendarSequence());
            job.setAction("CANCELLED".equals(schedule.getStatus()) ? "CANCEL" : "UPSERT");
        }
        CalendarProviderAdapter adapter = adapter(conn.getProvider());
        if (adapter == null || !adapter.configured()) {
            markJob(job, "DEAD", "NOT_CONFIGURED", null);
            return;
        }
        try {
            CalendarProviderAdapter.TokenSet tokens = validTokens(adapter, conn);
            String title = "ONE_ON_ONE".equals(schedule.getKind()) ? "1on1"
                    : ("WORKPLACE_VISIT".equals(schedule.getKind()) ? "職場見学" : "面談");
            CalendarProviderAdapter.CalendarEvent event = new CalendarProviderAdapter.CalendarEvent(
                    schedule.getCalendarUid(), schedule.getCalendarSequence(), title, null,
                    schedule.getLocationText(), schedule.getStartAt(), schedule.getEndAt(),
                    "CANCEL".equals(job.getAction()));
            if ("CANCEL".equals(job.getAction())) {
                if (job.getExternalEventId() != null) {
                    adapter.cancelEvent(tokens.accessToken(), conn.getExternalCalendarId(),
                            job.getExternalEventId());
                }
                markJob(job, "SUCCEEDED", null, job.getExternalEventId());
            } else if (job.getExternalEventId() == null) {
                String externalId = adapter.createEvent(tokens.accessToken(),
                        conn.getExternalCalendarId(), event);
                markJob(job, "SUCCEEDED", null, externalId);
            } else {
                adapter.updateEvent(tokens.accessToken(), conn.getExternalCalendarId(),
                        job.getExternalEventId(), event);
                markJob(job, "SUCCEEDED", null, job.getExternalEventId());
            }
        } catch (CalendarProviderAdapter.CalendarProviderException e) {
            if (e.reconnectRequired()) {
                markReconnectRequired(conn, e.kind());
                markJob(job, "DEAD", e.kind(), job.getExternalEventId());
            } else {
                int attempts = (job.getAttemptCount() == null ? 0 : job.getAttemptCount()) + 1;
                job.setAttemptCount(attempts);
                if (attempts >= MAX_ATTEMPTS) {
                    markJob(job, "DEAD", e.kind(), job.getExternalEventId());
                    connectionMapper.update(null, new UpdateWrapper<UserCalendarConnection>()
                            .eq("id", conn.getId()).set("last_error_kind", e.kind())
                            .set("updated_at", LocalDateTime.now(clock)));
                } else {
                    job.setStatus("PENDING");
                    job.setLastErrorKind(e.kind());
                    job.setNextAttemptAt(now.plusMinutes(Math.min(60, 1L << attempts)));
                    syncJobMapper.updateById(job);
                }
            }
        }
    }

    /**
     * jobの終端状態を記録する。attemptCount は「連続失敗回数」であり、成功では0に戻し、
     * ここでは増やさない（増やすのは再試行可能な失敗の経路だけ。成功のたびに増えると、
     * 更新を重ねた予定が1回の失敗で上限に達してしまう）。
     */
    private void markJob(CalendarSyncJob job, String status, String errorKind, String externalEventId) {
        job.setStatus(status);
        job.setLastErrorKind(errorKind);
        if (externalEventId != null) job.setExternalEventId(externalEventId);
        if ("SUCCEEDED".equals(status)) {
            job.setAttemptCount(0);
        }
        syncJobMapper.updateById(job);
    }

    private void markReconnectRequired(UserCalendarConnection conn, String errorKind) {
        boolean already = "RECONNECT_REQUIRED".equals(conn.getStatus());
        connectionMapper.update(null, new UpdateWrapper<UserCalendarConnection>()
                .eq("id", conn.getId()).set("status", "RECONNECT_REQUIRED")
                .set("last_error_kind", errorKind).set("updated_at", LocalDateTime.now(clock)));
        if (!already) {
            AccountingTenantContextHolder.runWithTenant(conn.getTenantId(), () ->
                    notificationService.publishToUser(conn.getUserId(), "CALENDAR_RECONNECT",
                            "notification.title.CALENDAR_RECONNECT",
                            "カレンダー接続の許可が切れました。再接続してください。",
                            NotificationLinks.PROFILE_CALENDAR,
                            "CALENDAR_RECONNECT:" + conn.getId() + ":" + errorKind,
                            "interview"));
        }
    }

    private CalendarProviderAdapter.TokenSet validTokens(CalendarProviderAdapter adapter,
                                                         UserCalendarConnection conn) {
        CalendarProviderAdapter.TokenSet tokens = decryptTokens(conn);
        if (conn.getExpiresAt() != null && conn.getExpiresAt().isBefore(LocalDateTime.now(clock).plusMinutes(1))
                && tokens.refreshToken() != null) {
            CalendarProviderAdapter.TokenSet refreshed = adapter.refresh(tokens.refreshToken());
            conn.setEncryptedTokens(encryptTokens(refreshed));
            conn.setExpiresAt(refreshed.expiresInSeconds() == null ? null
                    : LocalDateTime.now(clock).plusSeconds(refreshed.expiresInSeconds()));
            connectionMapper.updateById(conn);
            return refreshed;
        }
        return tokens;
    }

    @Override
    public FreeBusyResult freeBusy(List<Long> userIds, LocalDateTime from, LocalDateTime to) {
        if (userIds == null || userIds.isEmpty()) return new FreeBusyResult(List.of(), false);
        List<BusyInterval> busy = new ArrayList<>();
        boolean unknown = false;
        List<UserCalendarConnection> connections = connectionMapper.selectList(
                new LambdaQueryWrapper<UserCalendarConnection>()
                        .eq(UserCalendarConnection::getTenantId, tenant())
                        .in(UserCalendarConnection::getUserId, userIds)
                        .eq(UserCalendarConnection::getStatus, "CONNECTED"));
        Set<Long> connectedUsers = connections.stream()
                .map(UserCalendarConnection::getUserId).collect(Collectors.toSet());
        // 接続していない参加者は「確認できない」（空いているとは出さない）。
        if (!connectedUsers.containsAll(userIds)) unknown = true;
        for (UserCalendarConnection conn : connections) {
            CalendarProviderAdapter adapter = adapter(conn.getProvider());
            if (adapter == null || !adapter.configured()) {
                unknown = true;
                continue;
            }
            try {
                CalendarProviderAdapter.TokenSet tokens = validTokens(adapter, conn);
                adapter.freeBusy(tokens.accessToken(), from, to)
                        .forEach(b -> busy.add(new BusyInterval(b.startAt(), b.endAt())));
            } catch (RuntimeException e) {
                unknown = true;
            }
        }
        return new FreeBusyResult(busy, unknown);
    }

    // ------------------------------------------------------------ 内部

    private UserCalendarSubscription ownSubscription() {
        return subscriptionMapper.selectOne(new LambdaQueryWrapper<UserCalendarSubscription>()
                .eq(UserCalendarSubscription::getTenantId, tenant())
                .eq(UserCalendarSubscription::getUserId, SecurityUtils.currentUserId()));
    }

    private UserCalendarConnection ownConnection(String provider) {
        return connectionMapper.selectOne(new LambdaQueryWrapper<UserCalendarConnection>()
                .eq(UserCalendarConnection::getTenantId, tenant())
                .eq(UserCalendarConnection::getUserId, SecurityUtils.currentUserId())
                .eq(UserCalendarConnection::getProvider, provider));
    }

    private SubscriptionDto toDto(UserCalendarSubscription sub) {
        return new SubscriptionDto(Integer.valueOf(1).equals(sub.getEnabledFlag()),
                Integer.valueOf(1).equals(sub.getIncludeCustomerNameFlag()),
                Integer.valueOf(1).equals(sub.getIncludeEngineerNameFlag()),
                Integer.valueOf(1).equals(sub.getIncludeMeetingUrlFlag()));
    }

    private CalendarProviderAdapter adapter(String provider) {
        return adapters.stream().filter(a -> a.provider().equals(provider)).findFirst().orElse(null);
    }

    private CalendarProviderAdapter requireAdapter(String provider) {
        CalendarProviderAdapter adapter = adapter(provider);
        if (adapter == null) throw BusinessException.of(400, "error.calendar.unknownProvider");
        return adapter;
    }

    private String tenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }

    static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String encryptTokens(CalendarProviderAdapter.TokenSet tokens) {
        try {
            String json = objectMapper.writeValueAsString(Map.of(
                    "accessToken", tokens.accessToken() == null ? "" : tokens.accessToken(),
                    "refreshToken", tokens.refreshToken() == null ? "" : tokens.refreshToken()));
            byte[] keyBytes = Arrays.copyOf(requireKey().getBytes(StandardCharsets.UTF_8), 32);
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyBytes, "AES"),
                    new GCMParameterSpec(128, iv));
            byte[] cipherText = cipher.doFinal(json.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + cipherText.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(cipherText, 0, combined, iv.length, cipherText.length);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(combined);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("calendar token encryption failed", e);
        }
    }

    private CalendarProviderAdapter.TokenSet decryptTokens(UserCalendarConnection conn) {
        try {
            byte[] combined = Base64.getUrlDecoder().decode(conn.getEncryptedTokens());
            byte[] iv = Arrays.copyOfRange(combined, 0, 12);
            byte[] cipherText = Arrays.copyOfRange(combined, 12, combined.length);
            byte[] keyBytes = Arrays.copyOf(requireKey().getBytes(StandardCharsets.UTF_8), 32);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes, "AES"),
                    new GCMParameterSpec(128, iv));
            String json = new String(cipher.doFinal(cipherText), StandardCharsets.UTF_8);
            var node = objectMapper.readTree(json);
            String refresh = node.path("refreshToken").asText("");
            return new CalendarProviderAdapter.TokenSet(node.path("accessToken").asText(""),
                    refresh.isBlank() ? null : refresh, null, conn.getGrantedScopes());
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new CalendarProviderAdapter.CalendarProviderException("DECRYPT", true);
        }
    }

    private String requireKey() {
        if (encryptionKey == null || encryptionKey.isBlank()) {
            throw BusinessException.of(400, "error.calendar.encryptionKeyMissing");
        }
        return encryptionKey;
    }
}
