package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.common.util.CsvUtils;
import com.ses.entity.AuditLog;
import com.ses.service.AuditLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpHeaders;

/**
 * 監査ログAPI（管理者のみ。SecurityConfigで /api/audit-logs/** を hasRole("管理者") に制限）。
 */
@RestController
@RequestMapping("/api/audit-logs")
@RequiredArgsConstructor
@org.springframework.security.access.prepost.PreAuthorize("hasRole('管理者')")
public class AuditLogApiController {

    /** CSV出力の1回あたりの取得件数。 */
    static final long EXPORT_PAGE_SIZE = 1000;

    /** 画面とCSVだけで使う主体の区分。ログインしていない人の要求とログインの失敗（#1896）。 */
    static final String ACTOR_UNAUTHENTICATED = "UNAUTHENTICATED";

    private static final java.util.Set<String> HTTP_METHODS =
            java.util.Set.of("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS");

    private final AuditLogService auditLogService;

    @GetMapping
    public ApiResult<Page<AuditLog>> page(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "10") long size,
            @RequestParam(required = false) String username,
            @RequestParam(required = false) String method,
            @RequestParam(required = false) String uri,
            @RequestParam(required = false) String uriKeyword,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate fromDate,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate toDate,
            @RequestParam(required = false) String referenceType,
            @RequestParam(required = false) Long referenceId,
            @RequestParam(required = false) String result) {
        // size<=0 でページング無効化(全件取得)になるのを防ぐ。監査ログは全テーブル中で最も行数が伸びる。
        Page<AuditLog> safe = com.ses.common.util.PageUtils.safePage(current, size);
        Page<AuditLog> resultPage = uri != null && !uri.isBlank()
                ? auditLogService.pageByUri(safe.getCurrent(), safe.getSize(), uri)
                : auditLogService.page(safe.getCurrent(), safe.getSize(),
                        criteria(username, method, uriKeyword, fromDate, toDate, referenceType, referenceId, result));
        if (resultPage != null && resultPage.getRecords() != null) {
            resultPage.getRecords().forEach(this::normalizeAttribution);
        }
        return ApiResult.success(resultPage);
    }

    /**
     * CSV出力。対象の全件を出力する（#259）。
     * OFFSETページングでは出力中の挿入で重複し、深いOFFSETと毎回のCOUNTも重いため、
     * ID降順のキーセット方式で1000件ずつ取得してストリーミングで書き出す。
     * 全件をメモリに保持しない。他のエクスポートと同じ同時実行制限に含める。
     * 管理者のみ（クラスレベルのPreAuthorizeとSecurityConfigの二重制限）。
     */
    @GetMapping(value = "/export.csv", produces = "text/csv;charset=UTF-8")
    public void export(
            @RequestParam(required = false) String username,
            @RequestParam(required = false) String method,
            @RequestParam(required = false) String uriKeyword,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate fromDate,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate toDate,
            @RequestParam(required = false) String referenceType,
            @RequestParam(required = false) Long referenceId,
            @RequestParam(required = false) String result,
            jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
        // 条件の検証（期間の前後・result値）はヘッダを書く前に済ませる（#1174）。
        com.ses.dto.audit.AuditLogSearchCriteria criteria =
                criteria(username, method, uriKeyword, fromDate, toDate, referenceType, referenceId, result);
        // 同時実行上限（429）は、CSVのヘッダを書く前に返す
        com.ses.service.export.ExportConcurrencyLimiter.acquire();
        try {
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=audit-logs.csv");
            response.setContentType("text/csv;charset=UTF-8");
            // 非同期スレッドへ移すとリクエストのトランザクション/セキュリティ文脈から外れるため、
            // 同期のまま1000件ずつ書き出す（全件をメモリに保持しない点は同じ）
            try (java.io.Writer writer = new java.io.BufferedWriter(
                    new java.io.OutputStreamWriter(response.getOutputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
                writer.write(CsvUtils.UTF8_BOM);
                CsvUtils.appendLine(writer, "created_at", "username", "method", "uri", "status",
                        "actor_type", "confirmation_source", "human_user_id", "reference_type", "reference_id",
                        "before_state", "after_state", "correlation_id", "idempotency_key");
                Long lastId = null;
                while (true) {
                    java.util.List<AuditLog> records =
                            auditLogService.exportAfter(lastId, EXPORT_PAGE_SIZE, criteria);
                    if (records == null || records.isEmpty()) {
                        break;
                    }
                    for (AuditLog log : records) {
                        normalizeAttribution(log);
                        CsvUtils.appendLine(writer,
                                String.valueOf(log.getCreatedAt()), log.getUsername(), log.getMethod(), log.getUri(),
                                String.valueOf(log.getStatus()), log.getActorType(), log.getConfirmationSource(),
                                log.getHumanUserId() == null ? "" : String.valueOf(log.getHumanUserId()),
                                log.getReferenceType(), log.getReferenceId() == null ? "" : String.valueOf(log.getReferenceId()),
                                log.getBeforeState(), log.getAfterState(), log.getCorrelationId(), log.getIdempotencyKey());
                    }
                    writer.flush();
                    if (records.size() < EXPORT_PAGE_SIZE) {
                        break;
                    }
                    Long nextLastId = records.get(records.size() - 1).getId();
                    // IDが進まない異常な取得結果で無限ループしない
                    if (nextLastId == null || (lastId != null && nextLastId >= lastId)) {
                        break;
                    }
                    lastId = nextLastId;
                }
            }
        } finally {
            com.ses.service.export.ExportConcurrencyLimiter.release();
        }
    }

    /** 画面の日付（終日含む）を半開区間 [from 00:00, to+1日 00:00) へ変換する（#1174）。 */
    private static com.ses.dto.audit.AuditLogSearchCriteria criteria(
            String username, String method, String uriKeyword,
            java.time.LocalDate fromDate, java.time.LocalDate toDate,
            String referenceType, Long referenceId, String result) {
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw com.ses.common.exception.BusinessException.of(400, "error.auditLog.periodInvalid");
        }
        return new com.ses.dto.audit.AuditLogSearchCriteria(
                username, method, uriKeyword,
                fromDate != null ? fromDate.atStartOfDay() : null,
                toDate != null ? toDate.plusDays(1).atStartOfDay() : null,
                referenceType, referenceId, result);
    }

    /**
     * ログインしていない要求とログインの失敗の行か（#1896）。利用者が決まらないため記録は SYSTEM になるが、定時の処理ではない。
     * 保存した行は変えず、画面とCSVに出す時だけ見分ける。業務の出来事の行（対象の種類を持つ）は含めない。
     */
    private static boolean isUnauthenticatedRequest(AuditLog log) {
        if (!com.ses.common.audit.ActorType.SYSTEM.name().equals(log.getActorType()) || log.getReferenceType() != null) {
            return false;
        }
        if ("AUTH".equals(log.getMethod())) {
            return log.getStatus() != null && log.getStatus() >= 400;
        }
        return HTTP_METHODS.contains(String.valueOf(log.getMethod()))
                && (log.getUsername() == null || log.getUsername().isBlank() || "anonymousUser".equals(log.getUsername()));
    }

    private void normalizeAttribution(AuditLog log) {
        if (log == null) {
            return;
        }
        try {
            com.ses.common.audit.ActorType actor = com.ses.common.audit.ActorType.valueOf(log.getActorType());
            com.ses.common.audit.ConfirmationSource source =
                    com.ses.common.audit.ConfirmationSource.valueOf(log.getConfirmationSource());
            boolean validPair = switch (actor) {
                case HUMAN -> source == com.ses.common.audit.ConfirmationSource.MANUAL_API
                        && log.getHumanUserId() != null && log.getHumanUserId() > 0;
                case SYSTEM -> source == com.ses.common.audit.ConfirmationSource.SCHEDULER_POLL
                        && log.getHumanUserId() == null;
                case PROVIDER -> (source == com.ses.common.audit.ConfirmationSource.PROVIDER_SYNC
                        || source == com.ses.common.audit.ConfirmationSource.PROVIDER_CALLBACK)
                        && log.getHumanUserId() == null;
                case LEGACY_UNRESOLVED -> source == com.ses.common.audit.ConfirmationSource.LEGACY_UNRESOLVED
                        && log.getHumanUserId() == null;
            };
            if (validPair) {
                if (isUnauthenticatedRequest(log)) {
                    log.setActorType(ACTOR_UNAUTHENTICATED);
                    log.setConfirmationSource(com.ses.common.audit.ConfirmationSource.MANUAL_API.name());
                }
                return;
            }
        } catch (RuntimeException ignored) {
            // 旧行/不整合行は推測せず、明示的なLEGACY_UNRESOLVEDとして返す。
        }
        log.setActorType(com.ses.common.audit.ActorType.LEGACY_UNRESOLVED.name());
        log.setConfirmationSource(com.ses.common.audit.ConfirmationSource.LEGACY_UNRESOLVED.name());
        log.setHumanUserId(null);
    }
}
