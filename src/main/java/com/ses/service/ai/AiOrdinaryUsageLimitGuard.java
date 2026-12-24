package com.ses.service.ai;

import com.ses.common.exception.BusinessException;
import com.ses.config.AiConfig;
import com.ses.entity.AuditLog;
import com.ses.mapper.AuditLogMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通常用途（#657）の外部送信の利用上限（#724 AI-06）。
 *
 * <p>経営Copilotの費用ledgerは円建てだが、通常用途には承認済みの単価が無いため、
 * tenantの日・月上限は<b>token建て</b>で数える。計数は新規テーブルを作らず、
 * 既存の外部送信監査（t_audit_log の ATTEMPT / RESULT 行）を集計する。
 * RESULT行の {@code totTok}（provider応答のusage）が実績であり、usageが取れなかった行は
 * prompt byte数＋その用途の出力上限で保守的に見積もる（計測できない送信で上限を回避させない）。
 * 送信中（監査のRESULTがまだ無い）分はプロセス内の予約で数え、結果監査の記録後に解放する。
 * 予約は送信の attemptId を持ち、ATTEMPT／RESULT行（{@code idempotency_key}=attemptId）が
 * 記録済みの分は予約側では数えない（#869。同じ送信を監査行と予約で二重に数えると、
 * 同時送信時に上限の手前でも拒否されてしまう）。</p>
 *
 * <p>上限に達した場合は送信前に {@link AiUsageLimitExceededException}（429）を投げる。
 * 呼出側（gateway）は外部へ送らず、拒否理由を監査へ残すこと。
 * 集計クエリ自体が失敗した場合は上限を確認できないため送信しない（fail-closed）。</p>
 *
 * <p>制約: 予約は単一プロセス内であり、複数instanceでは集計の読み取りと送信の間に
 * 他instanceの送信が割り込む余地がある（監査集計が正本のため、超過は次の送信から止まる）。
 * 厳密な原子的上限が必要になったら永続ledger（V194方式）へ移す。
 * 集計クエリは返す行を当該tenantのRESULT行と当該利用者の当日ATTEMPT行だけにSQLで絞る。
 * ただし読み取り自体は {@code synchronized} の中で行うため、全tenantの送信はこのクエリ1回分ずつ
 * 待ち合う（行数は絞られるが直列化は残る）。索引は {@code created_at} 単独のため、MySQLでは
 * 対象期間の監査行を走査したうえで絞る。将来 {@code (application_code, created_at)} の索引や
 * ロック外での読み取りを検討する。
 * tenant照合は監査uriへの記録と同じ正規化（{@link AiExternalSendAuditor#part}）で行う。
 * 正規化で潰れるtenant同士（除去文字だけが違う・64文字目以降だけが違う）は監査上
 * 区別できないため合算される。これは上限を緩める方向ではなく、厳しくなる方向の誤差である。</p>
 */
@Slf4j
@Component
public class AiOrdinaryUsageLimitGuard {

    public static final String REASON_TENANT_DAILY = "AI_USAGE_LIMIT_TENANT_DAILY";
    public static final String REASON_TENANT_MONTHLY = "AI_USAGE_LIMIT_TENANT_MONTHLY";
    public static final String REASON_USER_DAILY = "AI_USAGE_LIMIT_USER_DAILY";

    private static final Pattern TENANT_IN_URI = Pattern.compile("[?&]tenant=([^&]*)");
    private static final Pattern PURPOSE_IN_STATE = Pattern.compile("(?:^|;)purpose=([^;]*)");
    private static final Pattern OUTCOME_IN_STATE = Pattern.compile("(?:^|;)outcome=([^;]*)");
    private static final Pattern TOTAL_TOKENS_IN_STATE = Pattern.compile("(?:^|;)totTok=([0-9]+)");
    private static final Pattern BYTES_IN_STATE = Pattern.compile("(?:^|;)bytes=([0-9]+)");

    private final AiConfig aiConfig;
    private final AuditLogMapper auditLogMapper;
    private final Clock clock;
    private final List<Reservation> reservations = new ArrayList<>();

    public AiOrdinaryUsageLimitGuard(AiConfig aiConfig, AuditLogMapper auditLogMapper, Clock clock) {
        this.aiConfig = aiConfig;
        this.auditLogMapper = auditLogMapper;
        this.clock = clock == null ? Clock.system(AiExternalSendApproval.BUSINESS_ZONE) : clock;
    }

    /**
     * 上限超過。呼出側は監査へ {@link #reasonCode()} を残し、利用者へは429＋
     * {@code error.ai.usageLimitExceeded} の文言で返すこと。
     */
    public static final class AiUsageLimitExceededException extends RuntimeException {
        private final String reasonCode;

        public AiUsageLimitExceededException(String reasonCode) {
            super(reasonCode);
            this.reasonCode = reasonCode;
        }

        public String reasonCode() {
            return reasonCode;
        }
    }

    /**
     * 送信前に上限を確認し、見積り分を予約する。
     *
     * @param tenantId        送信tenant（生の値。監査uriの正規化に合わせて照合する）
     * @param userId          利用者ID（不明ならnull。その場合はusernameで数える）
     * @param username        利用者名（userId不明時の集計キー）
     * @param useCase         用途（出力上限の見積りに使う）
     * @param promptBytes     promptのUTF-8 byte数（入力tokenの上限見積りとして使う）
     * @param maxOutputTokens この送信の出力token上限（0以下は共通上限で見積もる）
     * @return 結果監査の記録後に {@link Reservation#close()} する予約
     */
    public synchronized Reservation checkAndReserve(String tenantId, Long userId, String username,
                                                    String useCase, int promptBytes, int maxOutputTokens) {
        return checkAndReserve(tenantId, userId, username, useCase, promptBytes, maxOutputTokens, null);
    }

    /**
     * {@link #checkAndReserve(String, Long, String, String, int, int)} に、この送信の
     * attemptId（監査ATTEMPT／RESULT行の {@code idempotency_key}）を束縛する版（#869）。
     * 呼出側は予約の前にattemptIdを決め、送信前・結果監査にも同じ値を使うこと。
     * attemptIdがnullの予約は監査行と突き合わせられないため従来どおり予約として数える。
     */
    public synchronized Reservation checkAndReserve(String tenantId, Long userId, String username,
                                                    String useCase, int promptBytes, int maxOutputTokens,
                                                    String attemptId) {
        AiConfig.UsageLimit limit = aiConfig.getUsageLimit();
        long dailyLimit = limit == null ? 0 : limit.getTenantDailyTokens();
        long monthlyLimit = limit == null ? 0 : limit.getTenantMonthlyTokens();
        int userDailyLimit = limit == null ? 0 : limit.getUserDailyRequests();
        LocalDate today = AiExternalSendApproval.businessDate(clock);
        long estimate = estimateTokens(promptBytes, maxOutputTokens, useCase);
        // 監査uriには正規化後のtenantが入るため、照合・予約とも正規化値でそろえる。
        String normalizedTenant = normalizedTenant(tenantId);
        Reservation reservation = new Reservation(this, normalizedTenant, userId, username, today, estimate,
                attemptId);
        if (dailyLimit <= 0 && monthlyLimit <= 0 && userDailyLimit <= 0) {
            return reservation;
        }
        boolean tenantLimit = dailyLimit > 0 || monthlyLimit > 0;
        // 月次上限が無ければRESULT行は当日分だけで足りる。利用者上限が無ければATTEMPT行は読まない。
        // #1189 利用者上限だけの場合も、未送信（NOT_STARTED）のRESULT行でATTEMPTを除外するため
        // RESULT行を読む。
        LocalDate resultSince = monthlyLimit > 0 ? YearMonth.from(today).atDay(1) : today;
        List<AuditLog> rows;
        try {
            rows = auditLogMapper.selectOrdinaryAiExternalSendForLimits(
                    tenantLimit || userDailyLimit > 0 ? resultSince.atStartOfDay() : null,
                    tenantLimit || userDailyLimit > 0
                            ? "&tenant=" + AiExternalSendAuditor.part(tenantId) + "&" : null,
                    userDailyLimit > 0 ? today.atStartOfDay() : null,
                    userId,
                    username == null || username.isBlank() ? null : username);
        } catch (RuntimeException ex) {
            // 上限を確認できないまま送らない。送信前監査も同じDBへ書くため、ここで止めるのが一貫する。
            log.warn("AI利用上限の集計に失敗したため送信しません: errorType={}", ex.getClass().getSimpleName());
            throw BusinessException.of(503, "AI_EXTERNAL_SEND_AUDIT_UNAVAILABLE");
        }
        long dayTokens = 0;
        long monthTokens = 0;
        long userRequestsToday = 0;
        // #869 監査行が記録済みの送信は、その行で数える。同じattemptIdの予約は
        // 対応する次元では数え直さない（ATTEMPT記録後〜RESULT記録前は利用者回数だけ、
        // RESULT記録後〜予約解放前はtenant tokenだけが監査行側に移っている）。
        java.util.Set<String> attemptRecorded = new java.util.HashSet<>();
        java.util.Set<String> resultRecorded = new java.util.HashSet<>();
        // #1189 設定検査で止まった未送信（NOT_STARTED）は上限を消費しない。
        // RESULT行のtoken見積りにも、対応するATTEMPT行の利用者回数にも数えない。
        java.util.Set<String> notStartedAttemptIds = new java.util.HashSet<>();
        for (AuditLog row : rows == null ? List.<AuditLog>of() : rows) {
            if (AiExternalSendAuditor.APPLICATION_RESULT.equals(row.getApplicationCode())
                    && "NOT_STARTED".equals(groupIn(OUTCOME_IN_STATE, row.getAfterState()))
                    && row.getIdempotencyKey() != null) {
                notStartedAttemptIds.add(row.getIdempotencyKey());
            }
        }
        for (AuditLog row : rows == null ? List.<AuditLog>of() : rows) {
            if (row.getCreatedAt() == null) {
                continue;
            }
            LocalDate rowDate = row.getCreatedAt().toLocalDate();
            if (AiExternalSendAuditor.APPLICATION_RESULT.equals(row.getApplicationCode())
                    && Objects.equals(normalizedTenant, tenantOf(row.getUri()))) {
                if (!"NOT_STARTED".equals(groupIn(OUTCOME_IN_STATE, row.getAfterState()))) {
                    long tokens = resultTokens(row);
                    monthTokens += tokens;
                    if (rowDate.equals(today)) {
                        dayTokens += tokens;
                    }
                }
                if (row.getIdempotencyKey() != null) {
                    resultRecorded.add(row.getIdempotencyKey());
                }
            }
            if (AiExternalSendAuditor.APPLICATION_ATTEMPT.equals(row.getApplicationCode())
                    && rowDate.equals(today) && sameUser(row, userId, username)) {
                if (!notStartedAttemptIds.contains(row.getIdempotencyKey())) {
                    userRequestsToday++;
                }
                // 未送信でも記録済みとして扱い、解放前の予約で数え直さない。
                if (row.getIdempotencyKey() != null) {
                    attemptRecorded.add(row.getIdempotencyKey());
                }
            }
        }
        for (Reservation inFlight : reservations) {
            if (Objects.equals(normalizedTenant, inFlight.tenantId)
                    && !resultRecorded.contains(inFlight.attemptId)) {
                monthTokens += inFlight.estimatedTokens;
                if (inFlight.day.equals(today)) {
                    dayTokens += inFlight.estimatedTokens;
                }
            }
            if (inFlight.day.equals(today) && inFlight.sameUser(userId, username)
                    && !attemptRecorded.contains(inFlight.attemptId)) {
                userRequestsToday++;
            }
        }
        if (dailyLimit > 0 && dayTokens + estimate > dailyLimit) {
            throw new AiUsageLimitExceededException(REASON_TENANT_DAILY);
        }
        if (monthlyLimit > 0 && monthTokens + estimate > monthlyLimit) {
            throw new AiUsageLimitExceededException(REASON_TENANT_MONTHLY);
        }
        if (userDailyLimit > 0 && userRequestsToday + 1 > userDailyLimit) {
            throw new AiUsageLimitExceededException(REASON_USER_DAILY);
        }
        reservations.add(reservation);
        return reservation;
    }

    private synchronized void release(Reservation reservation) {
        reservations.remove(reservation);
    }

    /** 入力はprompt byte数（日本語UTF-8ではtoken数より大きい保守的見積り）、出力は用途上限。 */
    private long estimateTokens(int promptBytes, int maxOutputTokens, String useCase) {
        int output = maxOutputTokens > 0 ? maxOutputTokens : aiConfig.maxOutputTokensFor(useCase);
        return Math.max(0, promptBytes) + Math.max(0, output);
    }

    /** RESULT行の実績token。usageが無い行はprompt byte数＋用途の出力上限で見積もる。 */
    private long resultTokens(AuditLog row) {
        Long total = numberIn(TOTAL_TOKENS_IN_STATE, row.getAfterState());
        if (total != null) {
            return total;
        }
        long bytes = numberIn(BYTES_IN_STATE, row.getAfterState()) == null
                ? 0 : numberIn(BYTES_IN_STATE, row.getAfterState());
        String purpose = groupIn(PURPOSE_IN_STATE, row.getBeforeState());
        return bytes + Math.max(0, aiConfig.maxOutputTokensFor(purpose));
    }

    private static boolean sameUser(AuditLog row, Long userId, String username) {
        if (userId != null && row.getHumanUserId() != null) {
            return userId.equals(row.getHumanUserId());
        }
        return username != null && !username.isBlank() && username.equals(row.getUsername());
    }

    /** 監査uriに記録される形のtenant。記録なし（{@code -}）はnullとして扱う。 */
    static String normalizedTenant(String tenantId) {
        String normalized = AiExternalSendAuditor.part(tenantId);
        return "-".equals(normalized) ? null : normalized;
    }

    static String tenantOf(String uri) {
        String tenant = groupIn(TENANT_IN_URI, uri);
        return tenant == null || tenant.isBlank() || "-".equals(tenant) ? null : tenant;
    }

    private static String groupIn(Pattern pattern, String text) {
        if (text == null) {
            return null;
        }
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static Long numberIn(Pattern pattern, String text) {
        String value = groupIn(pattern, text);
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** 送信中の見積り予約。結果監査を記録した後に一度だけ閉じる。 */
    public static final class Reservation implements AutoCloseable {
        private final AiOrdinaryUsageLimitGuard guard;
        private final String tenantId;
        private final Long userId;
        private final String username;
        private final LocalDate day;
        private final long estimatedTokens;
        /** 監査ATTEMPT／RESULT行の idempotency_key と同じ送信識別子（#869）。不明ならnull。 */
        private final String attemptId;
        private final AtomicBoolean open = new AtomicBoolean(true);

        private Reservation(AiOrdinaryUsageLimitGuard guard, String tenantId, Long userId, String username,
                            LocalDate day, long estimatedTokens, String attemptId) {
            this.guard = guard;
            this.tenantId = tenantId;
            this.userId = userId;
            this.username = username;
            this.day = day;
            this.estimatedTokens = estimatedTokens;
            this.attemptId = attemptId;
        }

        private boolean sameUser(Long otherUserId, String otherUsername) {
            if (userId != null && otherUserId != null) {
                return userId.equals(otherUserId);
            }
            return username != null && !username.isBlank() && username.equals(otherUsername);
        }

        @Override
        public void close() {
            if (open.compareAndSet(true, false)) {
                guard.release(this);
            }
        }
    }
}
