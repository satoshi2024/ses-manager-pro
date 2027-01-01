package com.ses.service.interview;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.CalendarSyncJob;
import com.ses.entity.Customer;
import com.ses.entity.CustomerContact;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.InterviewParticipant;
import com.ses.entity.Project;
import com.ses.entity.Proposal;
import com.ses.entity.InterviewSchedule;
import com.ses.entity.SysUser;
import com.ses.entity.UserCalendarConnection;
import com.ses.entity.UserCalendarSubscription;
import com.ses.mapper.CalendarSyncJobMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.InterviewParticipantMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProposalMapper;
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

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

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
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * 購読URL・利用者ごとの接続・同期job（#1256）。
 * token/購読URLの平文はDB・log・画面・監査へ出さない（hash/暗号文のみ）。
 */
@Slf4j
@Service
public class CalendarConnectionServiceImpl implements CalendarConnectionService {

    private static final int MAX_ATTEMPTS = 8;

    /** 空き時間の並行確認の上限（#1410）。共通のForkJoinPoolは使わない。 */
    private static final int FREE_BUSY_MAX_THREADS = 16;
    private static final int FREE_BUSY_QUEUE_CAPACITY = 64;

    /**
     * 空き時間確認の全体期限（接続ごとの待ちを積み重ねない。#1410）。
     * 試験で短くできるようpackage-privateの可変fieldにする。
     */
    long freeBusyDeadlineMillis = 10_000L;

    /**
     * 空き時間確認専用のbounded executor（#1410）。
     * request起点でのみ動き周期実行は持たない。停止時は{@link #shutdownFreeBusyExecutor()}で割込む。
     * 台帳登録は SchedulingDisabledDrainTest の THREAD_API_INVENTORY（ThreadPoolExecutor・Thread生成）。
     */
    private final ExecutorService freeBusyExecutor = newFreeBusyExecutor();

    private static ExecutorService newFreeBusyExecutor() {
        AtomicInteger sequence = new AtomicInteger();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                FREE_BUSY_MAX_THREADS, FREE_BUSY_MAX_THREADS, 60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(FREE_BUSY_QUEUE_CAPACITY),
                runnable -> {
                    Thread thread = new Thread(runnable,
                            "calendar-free-busy-" + sequence.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
        // 使われていない間はthreadを残さない。
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    @PreDestroy
    void shutdownFreeBusyExecutor() {
        freeBusyExecutor.shutdownNow();
    }

    private final UserCalendarSubscriptionMapper subscriptionMapper;
    private final UserCalendarConnectionMapper connectionMapper;
    private final CalendarSyncJobMapper syncJobMapper;
    private final InterviewScheduleMapper scheduleMapper;
    private final InterviewParticipantMapper participantMapper;
    private final SysUserMapper sysUserMapper;
    private final EngineerAccountLinkMapper accountLinkMapper;
    private final CustomerContactMapper customerContactMapper;
    private final CustomerMapper customerMapper;
    private final ProposalMapper proposalMapper;
    private final ProjectMapper projectMapper;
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

    /**
     * #1481: prodでカレンダー連携が有効なのに暗号鍵が空・短い・開発用既定値のまま
     * 起動して接続できてしまうのを防ぐための判定材料。手動構築の試験では
     * 既定値（prodでない・連携無効）のままとなり、従来の挙動を保つ。
     */
    @Value("${spring.profiles.active:}")
    private String activeProfile = "";

    @Value("${app.calendar.google.enabled:false}")
    private boolean googleEnabled;

    @Value("${app.calendar.microsoft.enabled:false}")
    private boolean microsoftEnabled;

    /** 有効profileの判定用（{@code @ActiveProfiles("prod")} でも効くようEnvironmentも見る）。 */
    @Autowired(required = false)
    private org.springframework.core.env.Environment environment;

    /**
     * #1481: prodでGoogle/Microsoftのどちらかが有効なら、token暗号鍵
     * （{@code CALENDAR_TOKEN_ENCRYPTION_KEY}、未設定時は
     * {@code FREEE_TOKEN_ENCRYPTION_KEY}）が空・32文字未満・開発用既定値の
     * 場合に起動を止める。連携が無効な間は鍵無しでも起動できる（従来どおり）。
     */
    @PostConstruct
    void validateEncryptionKeyForProd() {
        if (!isProdProfile() || !(googleEnabled || microsoftEnabled)) {
            return;
        }
        if (encryptionKey == null || encryptionKey.isBlank()) {
            throw new IllegalStateException(
                    "カレンダー連携を有効にする場合（CALENDAR_GOOGLE_ENABLED / CALENDAR_MICROSOFT_ENABLED）は "
                            + "CALENDAR_TOKEN_ENCRYPTION_KEY（未設定時は FREEE_TOKEN_ENCRYPTION_KEY）を"
                            + "32文字以上の乱数で設定してください");
        }
        if (isWeakEncryptionKey(encryptionKey)) {
            throw new IllegalStateException(
                    "CALENDAR_TOKEN_ENCRYPTION_KEY（未設定時は FREEE_TOKEN_ENCRYPTION_KEY）は"
                            + "32文字以上の非開発用値へ変更してください");
        }
    }

    private boolean isProdProfile() {
        if (activeProfile != null && activeProfile.contains("prod")) {
            return true;
        }
        return environment != null
                && environment.acceptsProfiles(org.springframework.core.env.Profiles.of("prod"));
    }

    /** 短い鍵（0埋めで黙って受理していた）と公開されている開発用既定値を弱い鍵とする。 */
    static boolean isWeakEncryptionKey(String key) {
        if (key == null || key.length() < 32) {
            return true;
        }
        String trimmed = key.trim();
        return trimmed.startsWith("change-me") || trimmed.startsWith("dev-only")
                || trimmed.equals("ses-manager-pro-default-32byte-key!!");
    }

    public CalendarConnectionServiceImpl(UserCalendarSubscriptionMapper subscriptionMapper,
                                         UserCalendarConnectionMapper connectionMapper,
                                         CalendarSyncJobMapper syncJobMapper,
                                         InterviewScheduleMapper scheduleMapper,
                                         InterviewParticipantMapper participantMapper,
                                         SysUserMapper sysUserMapper,
                                         EngineerAccountLinkMapper accountLinkMapper,
                                         CustomerContactMapper customerContactMapper,
                                         CustomerMapper customerMapper,
                                         ProposalMapper proposalMapper,
                                         ProjectMapper projectMapper,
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
        this.accountLinkMapper = accountLinkMapper;
        this.customerContactMapper = customerContactMapper;
        this.customerMapper = customerMapper;
        this.proposalMapper = proposalMapper;
        this.projectMapper = projectMapper;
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
        if (sub.getId() == null) {
            try {
                subscriptionMapper.insert(sub);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                // 同時発行で一意制約に当たっても500にせず409で返す（#1498）。
                throw BusinessException.withCause(409, "error.calendar.subscriptionConflict", e);
            }
        } else {
            subscriptionMapper.updateById(sub);
        }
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
                // 顧客名は取引先（会社）の名前。顧客担当者の個人名は出さない（#1399）。
                String customerName = customerCompanyName(s);
                if (customerName != null) summary = summary + " " + customerName;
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
        // 要員本人はENGINEER参加者として入る。ログインとの紐付けから引く（#1398）。
        Long engineerId = linkedEngineerId(tenantId, userId);
        if (engineerId != null) {
            participantMapper.selectList(new LambdaQueryWrapper<InterviewParticipant>()
                            .eq(InterviewParticipant::getTenantId, tenantId)
                            .eq(InterviewParticipant::getParticipantType, "ENGINEER")
                            .eq(InterviewParticipant::getParticipantId, engineerId))
                    .forEach(p -> ids.add(p.getScheduleId()));
        }
        if (ids.isEmpty()) return List.of();
        return scheduleMapper.selectBatchIds(ids).stream()
                .filter(s -> tenantId.equals(s.getTenantId()))
                .sorted((a, b) -> a.getStartAt().compareTo(b.getStartAt()))
                .toList();
    }

    /** ログイン利用者に紐づく要員番号（無ければnull）。 */
    private Long linkedEngineerId(String tenantId, Long userId) {
        if (accountLinkMapper == null || userId == null) return null;
        EngineerAccountLink link = accountLinkMapper.selectOne(
                new LambdaQueryWrapper<EngineerAccountLink>()
                        .eq(EngineerAccountLink::getTenantId, tenantId)
                        .eq(EngineerAccountLink::getSysUserId, userId)
                        .last("LIMIT 1"));
        return link == null ? null : link.getEngineerId();
    }

    /**
     * 顧客名（取引先の会社名。#1399）。顧客担当者参加者の所属先を優先し、
     * 担当者が参加者でなければ提案→案件→取引先から引く。個人名は返さない。
     */
    private String customerCompanyName(InterviewSchedule schedule) {
        Set<String> names = new java.util.LinkedHashSet<>();
        if (customerContactMapper != null && customerMapper != null) {
            participantMapper.selectList(new LambdaQueryWrapper<InterviewParticipant>()
                            .eq(InterviewParticipant::getScheduleId, schedule.getId())
                            .eq(InterviewParticipant::getParticipantType, "CUSTOMER_CONTACT"))
                    .forEach(participant -> {
                        if (participant.getParticipantId() == null) return;
                        CustomerContact contact =
                                customerContactMapper.selectById(participant.getParticipantId());
                        if (contact == null || contact.getCustomerId() == null) return;
                        Customer customer = customerMapper.selectById(contact.getCustomerId());
                        if (customer != null && customer.getCompanyName() != null
                                && !customer.getCompanyName().isBlank()) {
                            names.add(customer.getCompanyName());
                        }
                    });
        }
        if (names.isEmpty() && "PROPOSAL".equals(schedule.getSubjectType())
                && proposalMapper != null && projectMapper != null && customerMapper != null) {
            Proposal proposal = proposalMapper.selectById(schedule.getSubjectId());
            Project project = proposal == null || proposal.getProjectId() == null ? null
                    : projectMapper.selectById(proposal.getProjectId());
            Customer customer = project == null || project.getCustomerId() == null ? null
                    : customerMapper.selectById(project.getCustomerId());
            if (customer != null && customer.getCompanyName() != null
                    && !customer.getCompanyName().isBlank()) {
                names.add(customer.getCompanyName());
            }
        }
        return names.isEmpty() ? null : String.join("、", names);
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
                    // 未接続では直近の失敗を出さない（#1422）。
                    conn == null || "DISCONNECTED".equals(conn.getStatus())
                            ? null : conn.getLastErrorKind(),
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

    // 外部通信（code交換・カレンダー作成）をDBトランザクションの外で行う（#1485）。
    @Override
    public ConnectionDto completeAuthorization(String provider, String code, String codeVerifier) {
        CalendarProviderAdapter adapter = requireAdapter(provider);
        if (!adapter.configured()) throw BusinessException.of(400, "error.calendar.providerNotConfigured");
        CalendarProviderAdapter.TokenSet tokens = adapter.exchangeCode(code, codeVerifier);
        String calendarId = adapter.createCalendar(tokens.accessToken());
        String encryptedTokens = encryptTokens(tokens);
        return callInTx(() -> {
            UserCalendarConnection conn = ownConnection(provider);
            if (conn == null) {
                conn = new UserCalendarConnection();
                conn.setTenantId(tenant());
                conn.setUserId(SecurityUtils.currentUserId());
                conn.setProvider(provider);
                conn.setVersion(0);
            }
            conn.setEncryptedTokens(encryptedTokens);
            conn.setGrantedScopes(tokens.scopes());
            conn.setExternalCalendarId(calendarId);
            conn.setStatus("CONNECTED");
            conn.setExpiresAt(tokens.expiresInSeconds() == null ? null
                    : LocalDateTime.now(clock).plusSeconds(tokens.expiresInSeconds()));
            conn.setLastErrorKind(null);
            boolean reconnecting = conn.getId() != null;
            if (conn.getId() == null) connectionMapper.insert(conn);
            else connectionMapper.updateById(conn);
            if (reconnecting) {
                // つなぎ直すと外部カレンダーが新しくなる。前のカレンダーの予定番号を
                // 残すと「変更」として送られ、新しいカレンダーに入らない（#1420）。
                // 全jobの外部予定番号を消して「作成」からやり直す。
                // last_error_kindも全体設定not_nullでは消えないため明示的にnullを書く（#1422）。
                syncJobMapper.update(null, new UpdateWrapper<CalendarSyncJob>()
                        .eq("connection_id", conn.getId())
                        .set("external_event_id", null)
                        .set("updated_at", LocalDateTime.now(clock)));
                connectionMapper.update(null, new UpdateWrapper<UserCalendarConnection>()
                        .eq("id", conn.getId()).set("last_error_kind", null)
                        .set("updated_at", LocalDateTime.now(clock)));
            }
            // 接続時点で今後の確定予定を積む。
            UserCalendarConnection saved = conn;
            ownSchedules(tenant(), SecurityUtils.currentUserId()).stream()
                    .filter(s -> "CONFIRMED".equals(s.getStatus()))
                    .forEach(s -> upsertJob(s, saved, false));
            return connections().stream().filter(c -> c.provider().equals(provider)).findFirst().orElseThrow();
        });
    }

    // 外部取消通信（revoke）をDBトランザクションの外で行う（#1485）。
    @Override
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
        runInTx(() -> {
            connectionMapper.update(null, new UpdateWrapper<UserCalendarConnection>()
                    .eq("id", conn.getId()).set("encrypted_tokens", null)
                    .set("status", "DISCONNECTED").set("external_calendar_id", null)
                    .set("last_error_kind", null)
                    .set("expires_at", null).set("updated_at", LocalDateTime.now(clock)));
            // 次につないだとき前のカレンダーの予定番号で「変更」を送らない（#1420）。
            syncJobMapper.update(null, new UpdateWrapper<CalendarSyncJob>()
                    .eq("connection_id", conn.getId())
                    .set("external_event_id", null)
                    .set("updated_at", LocalDateTime.now(clock)));
        });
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
                        "DISCONNECTED".equals(c.getStatus()) ? null : c.getLastErrorKind()))
                .toList();
    }

    // ------------------------------------------------------------ 同期job

    @Override
    public boolean hasPendingSync(Long scheduleId) {
        return syncJobMapper.selectCount(new LambdaQueryWrapper<CalendarSyncJob>()
                .eq(CalendarSyncJob::getScheduleId, scheduleId)
                .eq(CalendarSyncJob::getStatus, "PENDING")) > 0;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void enqueueSync(Long scheduleId, boolean cancelled) {
        InterviewSchedule schedule = scheduleMapper.selectById(scheduleId);
        if (schedule == null) return;
        Set<Long> userIds = recipientUserIds(schedule);
        List<UserCalendarConnection> currentConnections = userIds.isEmpty() ? List.of()
                : connectionMapper.selectList(new LambdaQueryWrapper<UserCalendarConnection>()
                        .eq(UserCalendarConnection::getTenantId, schedule.getTenantId())
                        .in(UserCalendarConnection::getUserId, userIds)
                        .eq(UserCalendarConnection::getStatus, "CONNECTED"));
        currentConnections.forEach(conn -> upsertJob(schedule, conn, cancelled));
        // 参加者・担当者から外れた相手にも取消を積む（#1425）。保存後の参加者だけを
        // 見ると、前に送った相手（t_calendar_sync_job に行がある接続）が抜け、
        // 外部のカレンダーに予定が残り続ける。その後の変更・取消も伝わらないため、
        // 既存jobの接続のうち現在の宛先でないものは全て取消として積み直す。
        Set<Long> currentConnectionIds = currentConnections.stream()
                .map(UserCalendarConnection::getId).collect(Collectors.toSet());
        syncJobMapper.selectList(new LambdaQueryWrapper<CalendarSyncJob>()
                        .eq(CalendarSyncJob::getTenantId, schedule.getTenantId())
                        .eq(CalendarSyncJob::getScheduleId, scheduleId))
                .stream()
                .filter(job -> !currentConnectionIds.contains(job.getConnectionId()))
                // 取消が済んだ行は積み直さない（外部の予定は既に無い）。
                .filter(job -> !("CANCEL".equals(job.getAction())
                        && "SUCCEEDED".equals(job.getStatus())))
                .forEach(job -> {
                    UserCalendarConnection conn =
                            connectionMapper.selectById(job.getConnectionId());
                    if (conn != null && "CONNECTED".equals(conn.getStatus())
                            && schedule.getTenantId() != null
                            && schedule.getTenantId().equals(conn.getTenantId())) {
                        upsertJob(schedule, conn, true);
                    }
                });
    }

    /** 外部カレンダーへ送る相手（担当者・USER参加者・要員本人）。 */
    private Set<Long> recipientUserIds(InterviewSchedule schedule) {
        Set<Long> userIds = new HashSet<>();
        if (schedule.getOrganizerUserId() != null) userIds.add(schedule.getOrganizerUserId());
        participantMapper.selectList(new LambdaQueryWrapper<InterviewParticipant>()
                        .eq(InterviewParticipant::getScheduleId, schedule.getId())
                        .eq(InterviewParticipant::getParticipantType, "USER"))
                .forEach(p -> {
                    if (p.getParticipantId() != null) userIds.add(p.getParticipantId());
                });
        // 要員本人（ENGINEER参加者）の接続にも積む（#1398）。
        Set<Long> engineerIds = participantMapper.selectList(
                        new LambdaQueryWrapper<InterviewParticipant>()
                                .eq(InterviewParticipant::getScheduleId, schedule.getId())
                                .eq(InterviewParticipant::getParticipantType, "ENGINEER"))
                .stream().map(InterviewParticipant::getParticipantId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        if (!engineerIds.isEmpty() && accountLinkMapper != null) {
            accountLinkMapper.selectList(new LambdaQueryWrapper<EngineerAccountLink>()
                            .eq(EngineerAccountLink::getTenantId, schedule.getTenantId())
                            .in(EngineerAccountLink::getEngineerId, engineerIds))
                    .forEach(link -> {
                        if (link.getSysUserId() != null) userIds.add(link.getSysUserId());
                    });
        }
        return userIds;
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
        if (job.getId() == null) {
            syncJobMapper.insert(job);
        } else {
            syncJobMapper.updateById(job);
            // not_null設定ではnullが書かれず前の失敗が残るため明示的に消す（#1422）。
            syncJobMapper.update(null, new UpdateWrapper<CalendarSyncJob>()
                    .eq("id", job.getId()).set("last_error_kind", null)
                    .set("updated_at", LocalDateTime.now(clock)));
        }
    }

    /**
     * 同期jobのDB読取・結果書込だけを短いtransactionで行い、外部HTTP通信（token更新・
     * 予定作成/更新/取消）はDBトランザクションの外で実行する（#1485）。
     * 1件の失敗（外部通信・DB）が他のjobを巻き戻したり止めたりしない。
     */
    @Override
    public int processSyncJobs(LocalDateTime nowTokyo) {
        List<CalendarSyncJob> due = syncJobMapper.selectList(new LambdaQueryWrapper<CalendarSyncJob>()
                .eq(CalendarSyncJob::getStatus, "PENDING")
                .le(CalendarSyncJob::getNextAttemptAt, nowTokyo)
                .orderByAsc(CalendarSyncJob::getId).last("LIMIT 100"));
        int processed = 0;
        for (CalendarSyncJob job : due) {
            try {
                processJob(job, nowTokyo);
            } catch (RuntimeException e) {
                // 1件の失敗で残りを止めない。jobはPENDINGのまま次回に再試行される
                log.warn("[カレンダー同期] jobの処理に失敗しました: jobId={} exceptionType={}",
                        job.getId(), e.getClass().getSimpleName());
            }
            processed++;
        }
        return processed;
    }

    private void runInTx(Runnable action) {
        PlatformTransactionManager transactionManager = transactionManagerProvider == null
                ? null : transactionManagerProvider.getIfAvailable();
        if (transactionManager == null) {
            action.run();
        } else {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> action.run());
        }
    }

    private <T> T callInTx(java.util.function.Supplier<T> action) {
        PlatformTransactionManager transactionManager = transactionManagerProvider == null
                ? null : transactionManagerProvider.getIfAvailable();
        if (transactionManager == null) {
            return action.get();
        }
        return new TransactionTemplate(transactionManager).execute(status -> action.get());
    }

    private void processJob(CalendarSyncJob job, LocalDateTime now) {
        // 読んだ時の状態を控える。外部通信中に面談が更新された場合、古い結果で上書きしない
        // （PR #1486 第3回レビュー 低1）。
        Integer readSequence = job.getCalendarSequence();
        String readAction = job.getAction();
        String readExternalEventId = job.getExternalEventId();
        // Phase 1: 読取と宛先判定（外部通信なし）
        InterviewSchedule schedule = scheduleMapper.selectById(job.getScheduleId());
        UserCalendarConnection conn = connectionMapper.selectById(job.getConnectionId());
        if (schedule == null || conn == null || !"CONNECTED".equals(conn.getStatus())) {
            runInTx(() -> markJob(job, "DEAD", "NOT_CONNECTED", null,
                    readSequence, readAction, readExternalEventId));
            return;
        }
        // 参加者・担当者から外れた相手の仕事は、取消としてだけ処理する（#1425）。
        // 古いsequenceの積み直しで取消が作成・変更へ戻ると、外した人の外部の
        // カレンダーに予定が復活してしまう。
        boolean recipient = conn.getUserId() != null
                && recipientUserIds(schedule).contains(conn.getUserId());
        if (job.getCalendarSequence() != null
                && schedule.getCalendarSequence() > job.getCalendarSequence()) {
            // 古い仕事は捨て、最新sequenceで積み直す。
            job.setCalendarSequence(schedule.getCalendarSequence());
            job.setAction("CANCELLED".equals(schedule.getStatus()) || !recipient
                    ? "CANCEL" : "UPSERT");
        } else if (!recipient && !"CANCEL".equals(job.getAction())) {
            job.setAction("CANCEL");
        }
        CalendarProviderAdapter adapter = adapter(conn.getProvider());
        if (adapter == null || !adapter.configured()) {
            runInTx(() -> markJob(job, "DEAD", "NOT_CONFIGURED", null,
                    readSequence, readAction, readExternalEventId));
            return;
        }
        // Phase 2: 外部カレンダーHTTP通信（DBトランザクション外で実行し接続を占有しない。#1485）
        String externalId;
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
                    try {
                        adapter.cancelEvent(tokens.accessToken(), conn.getExternalCalendarId(),
                                job.getExternalEventId());
                    } catch (CalendarProviderAdapter.CalendarProviderException e) {
                        // 外部に既に無い予定の取消は済んだものとして扱う。
                        // Googleは削除済みの予定に410を返すことがある（#1420）。
                        if (!isAlreadyGone(e)) throw e;
                    }
                }
                externalId = job.getExternalEventId();
            } else if (job.getExternalEventId() == null) {
                externalId = adapter.createEvent(tokens.accessToken(),
                        conn.getExternalCalendarId(), event);
            } else {
                try {
                    adapter.updateEvent(tokens.accessToken(), conn.getExternalCalendarId(),
                            job.getExternalEventId(), event);
                    externalId = job.getExternalEventId();
                } catch (CalendarProviderAdapter.CalendarProviderException e) {
                    // つなぎ直し等で外部予定が無い（404／削除済みの410）なら作成し直す（#1420）。
                    // 8回失敗して止まる形にしない。
                    if (!isAlreadyGone(e)) throw e;
                    externalId = adapter.createEvent(tokens.accessToken(),
                            conn.getExternalCalendarId(), event);
                }
            }
        } catch (CalendarProviderAdapter.CalendarProviderException e) {
            // Phase 3 (失敗): 短いtransactionで結果と再試行時刻を記録
            runInTx(() -> {
                if (e.reconnectRequired()) {
                    markReconnectRequired(conn, e.kind());
                    markJob(job, "DEAD", e.kind(), readExternalEventId,
                            readSequence, readAction, readExternalEventId);
                } else {
                    int attempts = (job.getAttemptCount() == null ? 0 : job.getAttemptCount()) + 1;
                    if (attempts >= MAX_ATTEMPTS) {
                        job.setAttemptCount(attempts);
                        if (markJob(job, "DEAD", e.kind(), readExternalEventId,
                                readSequence, readAction, readExternalEventId)) {
                            connectionMapper.update(null, new UpdateWrapper<UserCalendarConnection>()
                                    .eq("id", conn.getId()).set("last_error_kind", e.kind())
                                    .set("updated_at", LocalDateTime.now(clock)));
                        }
                    } else {
                        LocalDateTime nextAttemptAt = now.plusMinutes(Math.min(60, 1L << attempts));
                        UpdateWrapper<CalendarSyncJob> retryUpdate =
                                pendingJobCondition(job.getId(), readSequence, readAction)
                                        .set("status", "PENDING")
                                        .set("last_error_kind", e.kind())
                                        .set("attempt_count", attempts)
                                        .set("next_attempt_at", nextAttemptAt)
                                        .set("updated_at", LocalDateTime.now(clock));
                        if (syncJobMapper.update(null, retryUpdate) > 0) {
                            job.setAttemptCount(attempts);
                            job.setStatus("PENDING");
                            job.setLastErrorKind(e.kind());
                            job.setNextAttemptAt(nextAttemptAt);
                        } else {
                            log.info("[カレンダー同期] 通信中に予定が更新されたため、再試行時刻を書き戻しません: jobId={}",
                                    job.getId());
                        }
                    }
                }
            });
            return;
        }
        // Phase 3 (成功): 短いtransactionで完了状態を記録
        String resolvedExternalId = externalId;
        runInTx(() -> markJob(job, "SUCCEEDED", null, resolvedExternalId,
                readSequence, readAction, readExternalEventId));
    }

    private static UpdateWrapper<CalendarSyncJob> pendingJobCondition(
            Long jobId, Integer readSequence, String readAction) {
        UpdateWrapper<CalendarSyncJob> wrapper = new UpdateWrapper<CalendarSyncJob>()
                .eq("id", jobId)
                .eq("status", "PENDING");
        if (readSequence == null) {
            wrapper.isNull("calendar_sequence");
        } else {
            wrapper.eq("calendar_sequence", readSequence);
        }
        if (readAction == null) {
            wrapper.isNull("action");
        } else {
            wrapper.eq("action", readAction);
        }
        return wrapper;
    }

    /**
     * jobの終端状態を記録する。attemptCount は「連続失敗回数」であり、成功では0に戻し、
     * ここでは増やさない（増やすのは再試行可能な失敗の経路だけ。成功のたびに増えると、
     * 更新を重ねた予定が1回の失敗で上限に達してしまう）。
     *
     * <p>通信中に面談が更新された場合は書き戻さず、PENDING のまま次の実行へ任せる
     * （PR #1486 第3回レビュー 低1）。新規作成した外部予定IDだけは、まだ未記録の行に
     * 限って保存し、次回の再送で二重作成しないようにする。</p>
     */
    private boolean markJob(CalendarSyncJob job, String status, String errorKind, String externalEventId,
                            Integer readSequence, String readAction, String readExternalEventId) {
        int attemptCount = "SUCCEEDED".equals(status) ? 0
                : (job.getAttemptCount() == null ? 0 : job.getAttemptCount());
        // 全体設定not_nullではnullが書かれない。成功した行に前の失敗を残さないよう
        // 列を名指しして書く（#1422）。
        UpdateWrapper<CalendarSyncJob> update = pendingJobCondition(job.getId(), readSequence, readAction)
                .set("status", status)
                .set("last_error_kind", errorKind)
                .set("external_event_id", externalEventId)
                .set("attempt_count", attemptCount)
                .set("next_attempt_at", job.getNextAttemptAt())
                .set("action", job.getAction())
                .set("calendar_sequence", job.getCalendarSequence())
                .set("updated_at", LocalDateTime.now(clock));
        int updated = syncJobMapper.update(null, update);
        if (updated == 0) {
            if (externalEventId != null && readExternalEventId == null) {
                syncJobMapper.update(null, new UpdateWrapper<CalendarSyncJob>()
                        .eq("id", job.getId())
                        .isNull("external_event_id")
                        .set("external_event_id", externalEventId)
                        .set("updated_at", LocalDateTime.now(clock)));
            }
            log.info("[カレンダー同期] 通信中に予定が更新されたため、結果を書き戻さず次回に再送します: jobId={}",
                    job.getId());
            return false;
        }
        job.setStatus(status);
        job.setLastErrorKind(errorKind);
        job.setExternalEventId(externalEventId);
        job.setAttemptCount(attemptCount);
        if ("SUCCEEDED".equals(status) && job.getConnectionId() != null) {
            // 反映が成功したら接続側の「直近の失敗」も消す（#1422）。
            connectionMapper.update(null, new UpdateWrapper<UserCalendarConnection>()
                    .eq("id", job.getConnectionId()).set("last_error_kind", null)
                    .set("updated_at", LocalDateTime.now(clock)));
        }
        return true;
    }

    private void markReconnectRequired(UserCalendarConnection conn, String errorKind) {
        boolean already = "RECONNECT_REQUIRED".equals(conn.getStatus());
        connectionMapper.update(null, new UpdateWrapper<UserCalendarConnection>()
                .eq("id", conn.getId()).eq("status", conn.getStatus())
                .set("status", "RECONNECT_REQUIRED")
                .set("last_error_kind", errorKind).set("updated_at", LocalDateTime.now(clock)));
        if (!already) {
            // 重複防止の鍵に接続の世代（外部カレンダー・更新時刻）を含める。
            // つなぎ直した後に再び切れたら、改めて1回知らせる（#1421）。
            String episode = conn.getExternalCalendarId() + ":" + conn.getUpdatedAt();
            AccountingTenantContextHolder.runWithTenant(conn.getTenantId(), () ->
                    notificationService.publishToUser(conn.getUserId(), "CALENDAR_RECONNECT",
                            "notification.title.CALENDAR_RECONNECT",
                            com.ses.service.notification.NotificationMessageText.keyForm(
                                    "notification.msg.CALENDAR_RECONNECT"),
                            NotificationLinks.PROFILE_CALENDAR,
                            "CALENDAR_RECONNECT:" + conn.getId() + ":" + errorKind + ":" + episode,
                            "interview"));
        }
    }

    /** 外部に予定がもう無い（404、またはGoogleが削除済みに返す410。#1420）。 */
    private static boolean isAlreadyGone(CalendarProviderAdapter.CalendarProviderException e) {
        return "HTTP_404".equals(e.kind()) || "HTTP_410".equals(e.kind());
    }

    private CalendarProviderAdapter.TokenSet validTokens(CalendarProviderAdapter adapter,
                                                         UserCalendarConnection conn) {
        CalendarProviderAdapter.TokenSet tokens = decryptTokens(conn);
        if (conn.getExpiresAt() != null && conn.getExpiresAt().isBefore(LocalDateTime.now(clock).plusMinutes(1))
                && tokens.refreshToken() != null) {
            // 読んだ時の状態を控える。更新の間に解除・つなぎ直しが入ったら、
            // 古い行の内容で上書きしない（#1410）。
            String readEncryptedTokens = conn.getEncryptedTokens();
            String readStatus = conn.getStatus();
            LocalDateTime readExpiresAt = conn.getExpiresAt();
            CalendarProviderAdapter.TokenSet refreshed = adapter.refresh(tokens.refreshToken());
            String newEncryptedTokens = encryptTokens(refreshed);
            LocalDateTime newExpiresAt = refreshed.expiresInSeconds() == null ? null
                    : LocalDateTime.now(clock).plusSeconds(refreshed.expiresInSeconds());
            // tokenと期限の列だけを、読んだ時の状態を条件にして書く。
            // 条件に合わなければ（解除・つなぎ直し済み）書かずに済ませる。
            // 手元の新しいtoken自体は今回の外部呼出しに使ってよい。
            UpdateWrapper<UserCalendarConnection> update =
                    new UpdateWrapper<UserCalendarConnection>()
                            .eq("id", conn.getId())
                            .eq("status", readStatus)
                            .eq("encrypted_tokens", readEncryptedTokens)
                            .set("encrypted_tokens", newEncryptedTokens)
                            .set("expires_at", newExpiresAt)
                            .set("updated_at", LocalDateTime.now(clock));
            if (readExpiresAt == null) {
                update.isNull("expires_at");
            } else {
                update.eq("expires_at", readExpiresAt);
            }
            connectionMapper.update(null, update);
            conn.setEncryptedTokens(newEncryptedTokens);
            conn.setExpiresAt(newExpiresAt);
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
        // 接続ごとに専用executorで並行して聞く。遅い外部カレンダーが人数分積み重ならない（#1410）。
        // 全体で1つの期限にし、過ぎた処理は取り消す（裏で動き続けて古い状態を書かない）。
        long deadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(freeBusyDeadlineMillis);
        List<Future<List<BusyInterval>>> futures = new ArrayList<>();
        for (UserCalendarConnection conn : connections) {
            try {
                futures.add(freeBusyExecutor.submit(() -> {
                    CalendarProviderAdapter adapter = adapter(conn.getProvider());
                    if (adapter == null || !adapter.configured()) {
                        throw new IllegalStateException("not configured");
                    }
                    CalendarProviderAdapter.TokenSet tokens = validTokens(adapter, conn);
                    return adapter.freeBusy(tokens.accessToken(), from, to).stream()
                            .map(b -> new BusyInterval(b.startAt(), b.endAt())).toList();
                }));
            } catch (RejectedExecutionException e) {
                // 上限を超えた分は「確認できない」へ倒す（空いているとは出さない）。
                unknown = true;
            }
        }
        for (int i = 0; i < futures.size(); i++) {
            Future<List<BusyInterval>> future = futures.get(i);
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0) {
                future.cancel(true);
                unknown = true;
                continue;
            }
            try {
                busy.addAll(future.get(remainingNanos, TimeUnit.NANOSECONDS));
            } catch (TimeoutException e) {
                future.cancel(true);
                unknown = true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                // 残りも取り消して裏に残さない。
                for (int j = i; j < futures.size(); j++) {
                    futures.get(j).cancel(true);
                }
                unknown = true;
                break;
            } catch (ExecutionException e) {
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
        // #1481: 起動時検査（validateEncryptionKeyForProd）の二重の防壁として、
        // prodでは接続時にも弱い鍵での暗号化・復号を拒否する。
        if (isProdProfile() && isWeakEncryptionKey(encryptionKey)) {
            throw BusinessException.of(400, "error.calendar.encryptionKeyWeak");
        }
        return encryptionKey;
    }
}
