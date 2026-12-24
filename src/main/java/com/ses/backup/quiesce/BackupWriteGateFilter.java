package com.ses.backup.quiesce;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.result.ApiResult;
import com.ses.common.util.RequestPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.MessageSource;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.LocaleResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * backup の書込み静止の HTTP の入口（design.md §6.4・§6.10）。
 *
 * <p>順は {@link #ORDER}（{@code FeatureSwitchFilter} の +30 の後、Spring Security の -100 より前）。OFF の機能は静止中も 404 の
 * まま返し、login の POST は {@code LoginFailureHandler} が失敗の回数を数える前に止まる。servlet の filter なので社内・portal の
 * 全ての security chain の前に効く。
 *
 * <ul>
 *   <li>{@code WRITE}: I-4 の順で HTTP の permit を取って通し、要求の終わりに返す。取れなければ 503。</li>
 *   <li>{@code READ}・{@code ALWAYS}: permit を取らずに通す（業務の接続は読取り専用。§6.5）。</li>
 *   <li>{@code LOGOUT}: 取れれば permit を持って従来どおり。取れなければ permit なしで通し、logout の handler が失効と監査を
 *       解除の後へ回す（U-8。§6.13）。</li>
 * </ul>
 * chain 全体を包み、静止による拒否（{@link BackupWriteQuiescedException}、gate が書込みを許さない間の読取り専用の拒否（server の
 * 1792 か Connector/J の client 側の S1009））を、応答が
 * 確定していなければ 503 に変える（最後の防線の変換）。
 *
 * <p>gate・metric・文言の部品は {@code ObjectProvider} で使う時に引く。{@code @WebMvcTest} 等で gate が無ければ、また
 * INERT（test profile の既定）なら何もしない。
 */
@Component
@Order(BackupWriteGateFilter.ORDER)
public class BackupWriteGateFilter extends OncePerRequestFilter {

    /** {@code FeatureSwitchFilter.ORDER}（+30）の後、Spring Security（-100）より前。 */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 35;

    private static final Logger log = LoggerFactory.getLogger(BackupWriteGateFilter.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int OWNER_MAX_LENGTH = 160;

    private final ObjectProvider<BackupWriteGate> gateProvider;
    private final ObjectProvider<BackupQuiesceMetrics> metricsProvider;
    private final ObjectProvider<MessageSource> messageSourceProvider;
    private final ObjectProvider<LocaleResolver> localeResolverProvider;
    private final ObjectProvider<ObjectMapper> objectMapperProvider;
    private final ObjectProvider<BackupQuiesceRejectionRecorder> rejectionRecorderProvider;

    public BackupWriteGateFilter(ObjectProvider<BackupWriteGate> gateProvider,
                                 ObjectProvider<BackupQuiesceMetrics> metricsProvider,
                                 ObjectProvider<MessageSource> messageSourceProvider,
                                 ObjectProvider<LocaleResolver> localeResolverProvider,
                                 ObjectProvider<ObjectMapper> objectMapperProvider,
                                 ObjectProvider<BackupQuiesceRejectionRecorder> rejectionRecorderProvider) {
        this.gateProvider = gateProvider;
        this.metricsProvider = metricsProvider;
        this.messageSourceProvider = messageSourceProvider;
        this.localeResolverProvider = localeResolverProvider;
        this.objectMapperProvider = objectMapperProvider;
        this.rejectionRecorderProvider = rejectionRecorderProvider;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        BackupWriteGate gate = gateProvider.getIfAvailable();
        if (gate == null || gate.mode() == BackupWriteGate.Mode.INERT) {
            filterChain.doFilter(request, response);
            return;
        }
        BackupQuiesceRequestClassifier.Classification classification = BackupQuiesceRequestClassifier.classify(request);
        BackupQuiesceRequestClassifier.Kind kind = classification.kind();
        BackupWritePermit permit = null;
        switch (kind) {
            case WRITE -> {
                permit = gate.tryAcquire(BackupWritePermit.Kind.HTTP, owner(request));
                if (permit == null) {
                    reject(request, response, gate, classification);
                    return;
                }
            }
            case LOGOUT -> permit = gate.tryAcquire(BackupWritePermit.Kind.HTTP, owner(request));
            default -> {
                // READ・ALWAYS は permit を取らない
            }
        }
        try {
            filterChain.doFilter(request, response);
        } catch (IOException | ServletException | RuntimeException failure) {
            if (response.isCommitted() || !BackupQuiesceRejections.isQuiesceRejection(failure, gate)) {
                throw failure;
            }
            convertToRejection(request, response, gate, classification, failure);
        } finally {
            if (permit != null) {
                permit.close();
            }
        }
    }

    /** 静止中の書込みの要求を 503 にする（認証より前）。 */
    private void reject(HttpServletRequest request, HttpServletResponse response, BackupWriteGate gate,
                        BackupQuiesceRequestClassifier.Classification classification) throws IOException {
        BackupQuiesceMetrics metrics = metricsProvider.getIfAvailable();
        int retryAfter = BackupQuiesceRejections.retryAfterSeconds(gate);
        String path = RequestPaths.pathWithinApplication(request);
        boolean json = BackupQuiesceRejections.isJsonRequest(request, path);
        if (metrics != null) {
            metrics.rejected(switch (classification) {
                case DOWNLOAD -> "download";
                case PRIVILEGED_SESSION -> "session";
                default -> json ? "api" : "page";
            });
        }
        if (log.isDebugEnabled()) {
            log.debug("backup の静止中のため更新の要求を 503 にしました（{} {}、分類={}）", request.getMethod(),
                    RequestPaths.forAudit(path), classification);
        }
        writeRejection(request, response, gate, json, retryAfter);
    }

    /** chain の中で静止による拒否（最後の防線の読取り専用の拒否等）が起きた: 応答が確定していなければ 503 にする。 */
    private void convertToRejection(HttpServletRequest request, HttpServletResponse response, BackupWriteGate gate,
                                    BackupQuiesceRequestClassifier.Classification classification, Throwable failure)
            throws IOException {
        String path = RequestPaths.pathWithinApplication(request);
        boolean json = BackupQuiesceRejections.isJsonRequest(request, path);
        // 数え方と読取り専用の拒否の WARN の間引きは API の handler と共有する（2b review P2-1）
        BackupQuiesceRejectionRecorder recorder = rejectionRecorderProvider.getIfAvailable();
        if (recorder != null) {
            recorder.record(failure, false, json,
                    request.getMethod() + " " + RequestPaths.forAudit(path) + "、分類=" + classification, "filter");
        }
        response.resetBuffer();
        int retryAfter = BackupQuiesceRejections.retryAfterSeconds(gate);
        writeRejection(request, response, gate, json, retryAfter);
    }

    private void writeRejection(HttpServletRequest request, HttpServletResponse response, BackupWriteGate gate,
                                boolean json, int retryAfter) throws IOException {
        response.setHeader(BackupQuiesceRejections.RETRY_AFTER_HEADER, Integer.toString(retryAfter));
        response.setHeader(BackupQuiesceRejections.ERROR_CODE_HEADER, BackupQuiesceRejections.ERROR_CODE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        // security chain より前の応答にも全応答共通の Referrer-Policy を付ける（#1187 追加指摘。値は /activate と同じ）
        response.setHeader("Referrer-Policy", "no-referrer");
        if (json) {
            String message = BackupQuiesceRejections.writeUnavailableMessage(gate,
                    messageSourceProvider.getIfAvailable(), resolveLocale(request));
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType("application/json");
            response.getWriter().write(JSON.writeValueAsString(
                    ApiResult.error(HttpServletResponse.SC_SERVICE_UNAVAILABLE, message)));
            return;
        }
        request.setAttribute(BackupWriteGate.REJECTED_ATTRIBUTE, Boolean.TRUE);
        if (BackupQuiesceRejections.isSelfFenced(gate)) {
            // 自己フェンス（DB 障害等）はバックアップ中の文言にしない（#1211）
            request.setAttribute(BackupWriteGate.REJECTED_FENCED_ATTRIBUTE, Boolean.TRUE);
        }
        response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
    }

    private Locale resolveLocale(HttpServletRequest request) {
        LocaleResolver resolver = localeResolverProvider.getIfUnique();
        if (resolver != null) {
            try {
                Locale resolved = resolver.resolveLocale(request);
                if (resolved != null) {
                    return resolved;
                }
            } catch (RuntimeException ignored) {
                // locale の解決の失敗で 503 の応答自体を失敗させない。既定（日本語）へ倒す
            }
        }
        return Locale.JAPANESE;
    }

    /** permit の持ち主（method と path。個人データを含めない）。 */
    private static String owner(HttpServletRequest request) {
        String owner = request.getMethod() + " " + RequestPaths.forAudit(RequestPaths.pathWithinApplication(request));
        return owner.length() > OWNER_MAX_LENGTH ? owner.substring(0, OWNER_MAX_LENGTH) : owner;
    }
}
