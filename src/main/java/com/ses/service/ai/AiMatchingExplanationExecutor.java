package com.ses.service.ai;

import com.ses.common.audit.ActorAttribution;
import com.ses.common.audit.ExecutionActorContext;
import com.ses.config.AiConfig;
import com.ses.service.accounting.AccountingTenantContextHolder;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * マッチングAI説明の全体締切りと説明cache（#724 AI-06）。
 *
 * <p>候補ごとにAIを順に呼ぶ従来方式は、providerの読取timeout（60秒）×件数が最悪の待ち時間になる。
 * 本部品は説明全体に締切り（既定15秒）を設け、締切りを過ぎた候補は待たずに
 * {@link Optional#empty()} を返す。呼出側はその候補へ規則の理由を表示し、
 * 「AI の説明なし」と分かる印を付けること（AI-04と整合させるための契約）。</p>
 *
 * <p>provider呼出しは別threadで実行して締切りで待ちを打ち切る。tenant・法人scope・
 * 認証・監査主体はthread束縛のため、呼出し時点の文脈を捕捉してworkerへ引き継ぎ、
 * 終了時に必ず消す。時間切れで打ち切った呼出し自体はprovider側で完了し得る
 * （課金・監査は通常どおり残る）が、成功した説明はcacheへ入るため次回表示で再利用できる。</p>
 *
 * <p>cacheのkeyは tenant・法人・要員・案件・BP要員と入力fieldのhashで作る。
 * tenant・法人の境界をまたいで説明を共有しない。保持はプロセス内のみで、
 * TTL（既定1時間）を過ぎた説明は使わない。</p>
 */
@Slf4j
@Component
public class AiMatchingExplanationExecutor {

    /** 説明が無い候補へ付ける印。規則の理由と組み合わせて表示する（AI-04）。 */
    public static final String NO_AI_EXPLANATION_MARKER = "AI の説明なし";

    private final AiConfig aiConfig;
    private final ExecutorService executor;
    private final ConcurrentHashMap<String, CacheEntry> cache = new ConcurrentHashMap<>();
    /** 送信中の説明（#817）。同じ候補の再実行が重なっても二重送信しない。 */
    private final ConcurrentHashMap<String, Future<String>> inFlight = new ConcurrentHashMap<>();
    /** 締切り・失敗で説明が付かなかった候補の再送抑止期限（#817）。 */
    private final ConcurrentHashMap<String, Long> retrySuppressedUntil = new ConcurrentHashMap<>();

    private record CacheEntry(String text, long expiresAtNanos) {
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AiMatchingExplanationExecutor(AiConfig aiConfig) {
        this(aiConfig, newExecutor());
    }

    AiMatchingExplanationExecutor(AiConfig aiConfig, ExecutorService executor) {
        this.aiConfig = aiConfig;
        this.executor = executor;
    }

    private static ExecutorService newExecutor() {
        AtomicInteger sequence = new AtomicInteger();
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "ai-matching-explanation-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        // 時間切れで打ち切った呼出しが読取timeoutまでthreadを占有し得るため、
        // 固定poolで後続の説明を飢餓させない。際限なく増やさず上限で拒否し、拒否時は規則の理由へ倒す。
        return new ThreadPoolExecutor(0, 32, 60, TimeUnit.SECONDS,
                new SynchronousQueue<>(), factory, new ThreadPoolExecutor.AbortPolicy());
    }

    /** AI説明を付ける上位件数（設定値。0以下はAI説明なし）。 */
    public int maxExplanations() {
        AiConfig.MatchingExplanation config = aiConfig.getMatchingExplanation();
        return config == null ? 5 : Math.max(0, config.getMaxExplanations());
    }

    /** 説明全体の締切りを開始する。候補ループの前に1回だけ作る。 */
    public Deadline newDeadline() {
        AiConfig.MatchingExplanation config = aiConfig.getMatchingExplanation();
        long deadlineMs = config == null ? 15_000 : config.getDeadlineMs();
        return new Deadline(deadlineMs);
    }

    /** 全体締切り。単調時計で測り、時計変更の影響を受けない。 */
    public static final class Deadline {
        private final long deadlineNanos;
        private final boolean unlimited;

        private Deadline(long deadlineMs) {
            this.unlimited = deadlineMs <= 0;
            this.deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, deadlineMs));
        }

        public boolean expired() {
            return !unlimited && System.nanoTime() >= deadlineNanos;
        }

        long remainingNanos() {
            return unlimited ? Long.MAX_VALUE : deadlineNanos - System.nanoTime();
        }
    }

    /**
     * cache key。tenant・法人・要員×案件（BP要員含む）と入力field全体のhashで作り、
     * 入力が変われば別keyになる。field値そのものはkeyにもlogにも残さない。
     */
    public static String cacheKey(String tenantId, Long legalEntityId, Long engineerId, Long projectId,
                                  Long bpAvailabilityId, Map<String, Object> fields) {
        StringBuilder canonical = new StringBuilder();
        canonical.append("tenant=").append(tenantId == null ? "-" : tenantId)
                .append(";le=").append(legalEntityId == null ? "-" : legalEntityId)
                .append(";engineer=").append(engineerId == null ? "-" : engineerId)
                .append(";project=").append(projectId == null ? "-" : projectId)
                .append(";bp=").append(bpAvailabilityId == null ? "-" : bpAvailabilityId);
        if (fields != null) {
            for (Map.Entry<String, Object> entry : new TreeMap<>(fields).entrySet()) {
                canonical.append('\n').append(entry.getKey()).append('=')
                        .append(entry.getValue() == null ? "" : entry.getValue().toString());
            }
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("AI説明cache keyのhashに失敗しました", ex);
        }
    }

    /**
     * 締切り内にAI説明（provider応答本文）を得る。cacheがあればAIを呼ばない。
     *
     * @return 説明本文。締切り超過・executor飽和・割込み時はempty（呼出側は規則の理由を表示する）
     * @throws RuntimeException AI呼出し自体の失敗（上限429等は呼出側で後続候補の扱いを決める）
     */
    public Optional<String> explain(String cacheKey, Deadline deadline, Supplier<String> aiCall) {
        return await(submit(cacheKey, deadline, aiCall), deadline);
    }

    /**
     * AI説明の送信を開始する（#816）。上位候補分を先に全件submitして並行に送り、
     * {@link #await} で締切り内に回収する。逐次送信では1件3〜15秒×5件が
     * 全体締切り15秒に入らず、後半は毎回「説明なし」になっていた。
     * cache命中・再送抑止中・締切り経過済みは送信せず即時結果のhandleを返す。
     * 同じcacheKeyが送信中ならその呼出しを共有し、二重送信しない（#817）。
     */
    public ExplanationHandle submit(String cacheKey, Deadline deadline, Supplier<String> aiCall) {
        Optional<String> cached = cached(cacheKey);
        if (cached.isPresent()) {
            return ExplanationHandle.completed(cached.get());
        }
        if (deadline != null && deadline.expired()) {
            return new ExplanationHandle(cacheKey, null, "");
        }
        if (cacheKey != null) {
            Future<String> existing = inFlight.get(cacheKey);
            if (existing != null && !existing.isDone()) {
                return new ExplanationHandle(cacheKey, existing, null);
            }
            if (isRetrySuppressed(cacheKey)) {
                return new ExplanationHandle(cacheKey, null, "");
            }
        }
        ContextSnapshot context = ContextSnapshot.capture();
        // #817 登録前に完了して完了済みFutureが残らないよう、FutureTaskを先に作って
        // inFlightへ登録してから実行する。共有先があれば自前は実行しない。
        java.util.concurrent.atomic.AtomicReference<FutureTask<String>> taskRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        FutureTask<String> task = new FutureTask<>(() -> context.call(() -> {
            try {
                String text = aiCall.get();
                if (text != null && !text.isBlank()) {
                    putCache(cacheKey, text);
                    if (cacheKey != null) {
                        retrySuppressedUntil.remove(cacheKey);
                    }
                } else {
                    suppressRetry(cacheKey);
                }
                return text;
            } catch (RuntimeException ex) {
                // 失敗した候補も開き直しのたびに送り直さない（#817）。
                // ただし利用上限429は上限が解ければ次回試せるよう抑止しない。
                if (!(ex instanceof com.ses.common.exception.BusinessException business
                        && business.getCode() == 429)) {
                    suppressRetry(cacheKey);
                }
                throw ex;
            } finally {
                if (cacheKey != null) {
                    // 自分のtaskだけを消す（後から登録された別のFutureを消さない）。
                    inFlight.remove(cacheKey, taskRef.get());
                }
            }
        }));
        taskRef.set(task);
        if (cacheKey != null) {
            while (true) {
                Future<String> existing = inFlight.putIfAbsent(cacheKey, task);
                if (existing == null) {
                    break;
                }
                if (!existing.isDone()) {
                    return new ExplanationHandle(cacheKey, existing, null);
                }
                // 完了済みの残骸は取り除いて登録し直す。
                if (inFlight.remove(cacheKey, existing)) {
                    continue;
                }
            }
        }
        try {
            executor.execute(task);
        } catch (RejectedExecutionException ex) {
            if (cacheKey != null) {
                inFlight.remove(cacheKey, task);
            }
            log.warn("AI説明executorが飽和しているため規則の理由で返します");
            return new ExplanationHandle(cacheKey, null, "");
        }
        return new ExplanationHandle(cacheKey, task, null);
    }

    /** submitした説明を全体締切りまで待つ。締切り超過分は割り込まず完了させcacheへ入れる。 */
    public Optional<String> await(ExplanationHandle handle, Deadline deadline) {
        if (handle == null) {
            return Optional.empty();
        }
        if (handle.completedText != null && !handle.completedText.isBlank()) {
            return Optional.of(handle.completedText);
        }
        if (handle.future == null) {
            // 再送抑止・締切り経過で送信しなかった候補。遅れてcacheへ入っていれば使う。
            return cached(handle.cacheKey);
        }
        try {
            long remaining = deadline == null ? Long.MAX_VALUE : deadline.remainingNanos();
            String text = remaining == Long.MAX_VALUE
                    ? handle.future.get()
                    : handle.future.get(Math.max(0, remaining), TimeUnit.NANOSECONDS);
            return text == null || text.isBlank() ? Optional.empty() : Optional.of(text);
        } catch (TimeoutException ex) {
            // 待ちだけを打ち切る。呼出しは割り込まず完了させ、成功すればcacheへ入る
            // （割込みだとHTTP送信や結果監査の書込み中に割り込む恐れがある）。
            // cancel(false)もしない: 同じ候補を共有する別リクエストの結果まで
            // CANCELLEDにしてしまうため（#817レビュー指摘）。
            suppressRetry(handle.cacheKey);
            log.warn("AI説明が全体締切りを過ぎたため規則の理由で返します");
            return Optional.empty();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (CancellationException ex) {
            return Optional.empty();
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("AI説明の取得に失敗しました", cause);
        }
    }

    /** submit済み説明のhandle。即時結果（cache命中等）と送信中を同じ形で扱う。 */
    public static final class ExplanationHandle {
        private final String cacheKey;
        private final Future<String> future;
        private final String completedText;

        private ExplanationHandle(String cacheKey, Future<String> future, String completedText) {
            this.cacheKey = cacheKey;
            this.future = future;
            this.completedText = completedText;
        }

        private static ExplanationHandle completed(String text) {
            return new ExplanationHandle(null, null, text);
        }

        private static ExplanationHandle empty() {
            return new ExplanationHandle(null, null, "");
        }
    }

    private boolean isRetrySuppressed(String cacheKey) {
        if (retrySuppressionNanos() <= 0) {
            return false;
        }
        Long until = retrySuppressedUntil.get(cacheKey);
        if (until == null) {
            return false;
        }
        if (System.nanoTime() >= until) {
            retrySuppressedUntil.remove(cacheKey, until);
            return false;
        }
        return true;
    }

    private void suppressRetry(String cacheKey) {
        long nanos = retrySuppressionNanos();
        if (cacheKey == null || nanos <= 0 || cacheTtlNanos() <= 0) {
            return;
        }
        long now = System.nanoTime();
        retrySuppressedUntil.put(cacheKey, now + nanos);
        // cacheと同じ上限で抑止表も際限なく増やさない（#817レビュー指摘）。
        // まず期限切れを掃除し、それでも溢れる場合は期限の近い順に落とす。
        int maxEntries = maxCacheEntries();
        if (retrySuppressedUntil.size() > maxEntries) {
            retrySuppressedUntil.entrySet().removeIf(entry -> now >= entry.getValue());
            while (retrySuppressedUntil.size() > maxEntries) {
                retrySuppressedUntil.entrySet().stream()
                        .min(Map.Entry.comparingByValue())
                        .ifPresent(oldest -> retrySuppressedUntil.remove(oldest.getKey(), oldest.getValue()));
            }
        }
    }

    private long retrySuppressionNanos() {
        AiConfig.MatchingExplanation config = aiConfig.getMatchingExplanation();
        long seconds = config == null ? 600 : config.getRetrySuppressionSeconds();
        return seconds <= 0 ? 0 : TimeUnit.SECONDS.toNanos(seconds);
    }

    private Optional<String> cached(String cacheKey) {
        if (cacheKey == null || cacheTtlNanos() <= 0) {
            return Optional.empty();
        }
        CacheEntry entry = cache.get(cacheKey);
        if (entry == null) {
            return Optional.empty();
        }
        if (System.nanoTime() >= entry.expiresAtNanos()) {
            cache.remove(cacheKey, entry);
            return Optional.empty();
        }
        return Optional.of(entry.text());
    }

    private void putCache(String cacheKey, String text) {
        long ttlNanos = cacheTtlNanos();
        if (cacheKey == null || ttlNanos <= 0) {
            return;
        }
        cache.put(cacheKey, new CacheEntry(text, System.nanoTime() + ttlNanos));
        int maxEntries = maxCacheEntries();
        if (cache.size() > maxEntries) {
            long now = System.nanoTime();
            cache.entrySet().removeIf(entry -> now >= entry.getValue().expiresAtNanos());
            // 期限切れを消しても溢れる場合は期限の近い順に落とす（保持件数の上限を守る）。
            while (cache.size() > maxEntries) {
                cache.entrySet().stream()
                        .min(Map.Entry.comparingByValue(
                                java.util.Comparator.comparingLong(CacheEntry::expiresAtNanos)))
                        .ifPresent(oldest -> cache.remove(oldest.getKey(), oldest.getValue()));
            }
        }
    }

    private long cacheTtlNanos() {
        AiConfig.MatchingExplanation config = aiConfig.getMatchingExplanation();
        long ttlSeconds = config == null ? 3600 : config.getCacheTtlSeconds();
        return ttlSeconds <= 0 ? 0 : TimeUnit.SECONDS.toNanos(ttlSeconds);
    }

    private int maxCacheEntries() {
        AiConfig.MatchingExplanation config = aiConfig.getMatchingExplanation();
        int max = config == null ? 1000 : config.getCacheMaxEntries();
        return Math.max(1, max);
    }

    /**
     * AI説明が無い候補の規則理由（AI-04の規則理由が入るまでの最小形）。
     * 規則採点の内訳（必須スキル充足度・単価・稼働日）だけから作り、自由文は含めない。
     * C組の規則共通部品が入ったら、その理由生成へ差し替えること。
     */
    public static String ruleFallbackReason(Map<String, Object> fields) {
        StringBuilder reason = new StringBuilder(NO_AI_EXPLANATION_MARKER).append("（規則判定）");
        Object coverage = fields == null ? null : fields.get("ruleScore.mustCoverage");
        Object priceScore = fields == null ? null : fields.get("ruleScore.priceScore");
        Object dateScore = fields == null ? null : fields.get("ruleScore.dateScore");
        if (coverage instanceof Number number) {
            reason.append(": 必須スキル充足度").append(Math.round(number.doubleValue() * 100)).append('%');
        }
        if (priceScore instanceof Number number) {
            reason.append("、単価スコア").append(number.intValue()).append("/20");
        }
        if (dateScore instanceof Number number) {
            reason.append("、稼働日スコア").append(number.intValue()).append("/10");
        }
        return reason.toString();
    }

    /** AI説明が無い候補のアピールポイント（スキル名だけ。自由文の備考は出さない）。 */
    public static String ruleFallbackSellingPoints(Map<String, Object> fields) {
        if (fields != null) {
            for (String key : new String[] {"engineerSkill.skillName", "bp.skillNames"}) {
                Object value = fields.get(key);
                if (value instanceof String text && !text.isBlank()) {
                    return text;
                }
            }
        }
        return NO_AI_EXPLANATION_MARKER;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /** thread束縛文脈の捕捉と復元。worker終了時に必ず消し、pool再利用で漏らさない。 */
    private record ContextSnapshot(String tenantId, ZoneId zoneId, SecurityContext securityContext,
                                   ActorAttribution actor, Map<String, String> mdc) {

        static ContextSnapshot capture() {
            return new ContextSnapshot(
                    AccountingTenantContextHolder.getExplicitTenantId(),
                    AccountingTenantContextHolder.getZoneId(),
                    SecurityContextHolder.getContext(),
                    ExecutionActorContext.current(),
                    MDC.getCopyOfContextMap());
        }

        String call(Supplier<String> action) {
            try {
                AccountingTenantContextHolder.setTenantId(tenantId);
                AccountingTenantContextHolder.setZoneId(zoneId);
                if (securityContext != null) {
                    SecurityContextHolder.setContext(securityContext);
                }
                if (actor != null) {
                    ExecutionActorContext.set(actor);
                }
                if (mdc != null) {
                    MDC.setContextMap(mdc);
                }
                return action.get();
            } finally {
                AccountingTenantContextHolder.clear();
                SecurityContextHolder.clearContext();
                ExecutionActorContext.restore(null);
                MDC.clear();
            }
        }
    }
}
