package com.ses.common.exception;

import com.ses.backup.quiesce.BackupQuiesceRejectionRecorder;
import com.ses.backup.quiesce.BackupQuiesceRejections;
import com.ses.backup.quiesce.BackupWriteGate;
import com.ses.backup.quiesce.BackupWriteQuiescedException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.CorrelationContext;
import com.ses.common.util.LogRedaction;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.beans.factory.annotation.Autowired;


/**
 * グローバル例外ハンドラー
 * REST API（com.ses.controller.api 配下）の例外を ApiResult(JSON) に統一変換する。
 *
 * 対象を api パッケージに限定しているのは、画面（Thymeleaf）コントローラーの例外まで
 * JSON化するとブラウザに生のJSONが表示されてしまうため。画面側の例外は本ハンドラーで
 * 捕捉せず、エラーディスパッチ経由で CustomErrorController がエラーページを描画する。
 */
@Slf4j
@RestControllerAdvice(basePackages = "com.ses.controller.api")
public class GlobalExceptionHandler {

    @Autowired
    private MessageSource messageSource;

    /** backup の書込み静止の gate（RB-QUIESCE §6.4）。無い context では静止による 503 の変換をしない。 */
    private BackupWriteGate backupWriteGate;

    @Autowired(required = false)
    public void setBackupWriteGate(BackupWriteGate backupWriteGate) {
        this.backupWriteGate = backupWriteGate;
    }

    /** 静止による拒否の数え方と読取り専用の拒否の WARN の間引き（filter と共有。無い context では数えずに WARN を出す）。 */
    private BackupQuiesceRejectionRecorder rejectionRecorder;

    @Autowired(required = false)
    public void setBackupQuiesceRejectionRecorder(BackupQuiesceRejectionRecorder rejectionRecorder) {
        this.rejectionRecorder = rejectionRecorder;
    }

    /** 今の要求の method と path（log 用。個人データを含めない形）。要求の外なら {@code -}。 */
    private static String currentRoute() {
        if (org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes attributes) {
            jakarta.servlet.http.HttpServletRequest request = attributes.getRequest();
            return request.getMethod() + " "
                    + com.ses.common.util.RequestPaths.forAudit(com.ses.common.util.RequestPaths.pathWithinApplication(request));
        }
        return "-";
    }

    /**
     * backup の書込み静止の間に permit なしで書こうとした（必須の監査・uploads の変更等）。再試行できる 503 で返す
     * （design.md §6.10。{@code Retry-After}・{@code X-SES-Error-Code: BACKUP_QUIESCED}）。
     */
    @ExceptionHandler(BackupWriteQuiescedException.class)
    public ResponseEntity<ApiResult<Void>> handleBackupWriteQuiesced(BackupWriteQuiescedException e) {
        return quiescedResponse(e);
    }

    /**
     * 静止による拒否（{@link BackupWriteQuiescedException}、gate が書込みを許さない間の読取り専用の拒否（server の 1792 か
     * Connector/J の client 側の S1009））を 503 の応答にする。
     * 静止による拒否でなければ null。業務例外・行 lock の競合・予期しない例外の handler の前で呼ぶ（最後の防線の変換）。
     */
    private ResponseEntity<ApiResult<Void>> quiescedResponseIfApplicable(Throwable e) {
        return BackupQuiesceRejections.isQuiesceRejection(e, backupWriteGate) ? quiescedResponse(e) : null;
    }

    private ResponseEntity<ApiResult<Void>> quiescedResponse(Throwable e) {
        CorrelationContext.put(CorrelationContext.ERROR_CODE, BackupQuiesceRejections.ERROR_CODE);
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "SYSTEM");
        // controller の中の拒否は filter まで届かないため、ここで filter と同じ部品で数えて読取り専用の拒否の WARN を間引く
        // （rejected_requests{readonly_sql|uploads|api}。2b review P2-1。§13.1〜§13.3）
        BackupQuiesceRejectionRecorder recorder = rejectionRecorder;
        if (recorder != null) {
            recorder.record(e, false, true, currentRoute() + " " + contextFields(), "api-handler");
        } else if (BackupQuiesceRejections.findQuiescedException(e) == null) {
            log.warn("errorCode=BACKUP_QUIESCE_READONLY_REJECTED backup の静止中に読取り専用の接続へ書こうとした要求を 503 に"
                    + "しました: exceptionClass={} {}", LogRedaction.exceptionType(e), contextFields());
        } else if (log.isDebugEnabled()) {
            log.debug("backup の静止中のため書込みを 503 にしました: exceptionClass={} {}", LogRedaction.exceptionType(e),
                    contextFields());
        }
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(BackupQuiesceRejections.RETRY_AFTER_HEADER,
                        Integer.toString(BackupQuiesceRejections.retryAfterSeconds(backupWriteGate)))
                .header(BackupQuiesceRejections.ERROR_CODE_HEADER, BackupQuiesceRejections.ERROR_CODE)
                .body(ApiResult.<Void>error(503,
                        BackupQuiesceRejections.writeUnavailableMessage(backupWriteGate, messageSource, LocaleContextHolder.getLocale())));
    }

    /**
     * 業務例外のハンドリング
     *
     * @param e 業務例外
     * @return エラーレスポンス
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResult<Void>> handleBusinessException(BusinessException e) {
        ResponseEntity<ApiResult<Void>> quiesced = quiescedResponseIfApplicable(e);
        if (quiesced != null) {
            return quiesced;
        }
        int code = SafeErrorPolicy.safeHttpCode(e == null ? 500 : e.getCode());
        String message = SafeErrorPolicy.resolveBusinessMessage(e, messageSource, LocaleContextHolder.getLocale());
        // 相関IDのない単体呼出しでは、前回処理のMDC値を引き継がない。
        boolean requestContext = CorrelationContext.get(CorrelationContext.CORRELATION_ID) != null;
        String existingErrorCode = requestContext
                ? CorrelationContext.get(CorrelationContext.ERROR_CODE) : null;
        String errorCode = existingErrorCode == null
                ? "BUSINESS_EXCEPTION"
                : SafeErrorPolicy.safeErrorCode(existingErrorCode);
        String existingCategory = requestContext
                ? CorrelationContext.get(CorrelationContext.ERROR_CATEGORY) : null;
        String category = code >= 500 || "SYSTEM".equals(existingCategory) ? "SYSTEM" : "BUSINESS";
        CorrelationContext.put(CorrelationContext.ERROR_CODE, errorCode);
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, category);
        log.warn("業務例外: httpCode={} category={} errorCode={} exceptionClass={} {}",
                code, category, errorCode, LogRedaction.exceptionType(e), contextFields());
        ResponseEntity.BodyBuilder response = ResponseEntity.status(toHttpStatus(code));
        if (e != null && com.ses.service.security.LegalEntityContextService.NOT_ASSIGNED_KEY.equals(e.getMessageKey())) {
            // 一覧の画面が「読み込めませんでした」だけでなく、足りない設定を示せるようにする。
            response.header("X-SES-Error-Code", com.ses.service.security.LegalEntityContextService.NOT_ASSIGNED_CODE);
        } else if (e != null && com.ses.service.security.LegalEntityContextService.NOT_AFFILIATED_KEY.equals(e.getMessageKey())) {
            response.header("X-SES-Error-Code", com.ses.service.security.LegalEntityContextService.NOT_AFFILIATED_CODE);
        }
        return response.body(ApiResult.<Void>error(code, message));
    }

    /**
     * 権限の高い操作の直前の確認（step-up）が要る（ENT-AUTH-D C）。403 と業務の code（{@code data} と {@code X-SES-Error-Code}）で返し、
     * 画面は認証アプリの6桁を確かめる共通の modal を開いて、同じ操作をやり直す。
     */
    @ExceptionHandler(com.ses.service.security.StepUpRequiredException.class)
    public ResponseEntity<ApiResult<String>> handleStepUpRequired(com.ses.service.security.StepUpRequiredException e) {
        CorrelationContext.put(CorrelationContext.ERROR_CODE, com.ses.service.security.StepUpRequiredException.CODE);
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "BUSINESS");
        log.info("操作の直前の確認が必要です: httpCode=403 {}", contextFields());
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .header("X-SES-Error-Code", com.ses.service.security.StepUpRequiredException.CODE)
                .body(new ApiResult<>(403, messageSource.getMessage(
                        com.ses.service.security.StepUpRequiredException.MESSAGE_KEY, null,
                        LocaleContextHolder.getLocale()), com.ses.service.security.StepUpRequiredException.CODE));
    }

    /** 対象が管理者の操作に理由が要る（ENT-AUTH-E D1）。画面は理由を入力させて、同じ操作をやり直す。 */
    @ExceptionHandler(com.ses.service.security.OperationReasonRequiredException.class)
    public ResponseEntity<ApiResult<String>> handleOperationReasonRequired(
            com.ses.service.security.OperationReasonRequiredException e) {
        CorrelationContext.put(CorrelationContext.ERROR_CODE, com.ses.service.security.OperationReasonRequiredException.CODE);
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "BUSINESS");
        log.info("操作の理由が必要です: httpCode=400 {}", contextFields());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .header("X-SES-Error-Code", com.ses.service.security.OperationReasonRequiredException.CODE)
                .body(new ApiResult<>(400, messageSource.getMessage(
                        com.ses.service.security.OperationReasonRequiredException.MESSAGE_KEY, null,
                        LocaleContextHolder.getLocale()), com.ses.service.security.OperationReasonRequiredException.CODE));
    }

    /** PWAの競合はclient/server差分をdataへ返し、クライアントがlast-write-winsを選べないようにする。 */
    @ExceptionHandler(PwaConflictException.class)
    public ResponseEntity<ApiResult<Object>> handlePwaConflict(PwaConflictException e) {
        CorrelationContext.put(CorrelationContext.ERROR_CODE, "OPTIMISTIC_LOCK_CONFLICT");
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "BUSINESS");
        log.warn("PWA command競合: category=BUSINESS exceptionClass={} {}",
                LogRedaction.exceptionType(e), contextFields());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiResult<>(409, SafeErrorPolicy.statusMessage(409, messageSource, LocaleContextHolder.getLocale()),
                        e.getData()));
    }

    /** 組織・原価部門の法人の番号の確認。確認に要る値（今の番号）を data へ返し、画面が影響を示して送り直せるようにする。 */
    @ExceptionHandler(LegalEntityConfirmationRequiredException.class)
    public ResponseEntity<ApiResult<com.ses.dto.organization.LegalEntityConfirmation>> handleLegalEntityConfirmation(
            LegalEntityConfirmationRequiredException e) {
        String message = SafeErrorPolicy.resolveBusinessMessage(
                BusinessException.of(409, "error.organization.legalEntity.confirmRequired"), messageSource,
                LocaleContextHolder.getLocale());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiResult<>(409, message, e.getConfirmation()));
    }

    /**
     * 行lockの競合（MySQL 1213 deadlock・1205 lock待ちtimeout。Springでは {@link PessimisticLockingFailureException} の
     * 派生 {@code DeadlockLoserDataAccessException}・{@code CannotAcquireLockException}）。
     *
     * <p>transactionはDBまたは宣言的transactionでrollbackされ、業務上の決定でもないため、500ではなく再読み込みして再試行できる
     * 409として返す（NF01細粒度epoch計画 §9 RR-9、W3-16b）。lock順の不備を監視で見つけられるよう、errorCodeは
     * {@code LOCK_CONFLICT}・分類はSYSTEMとし、例外の型だけをWARNで記録する（SQLや鍵値は出さない）。</p>
     */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    public ResponseEntity<ApiResult<Void>> handleLockConflict(PessimisticLockingFailureException e) {
        ResponseEntity<ApiResult<Void>> quiesced = quiescedResponseIfApplicable(e);
        if (quiesced != null) {
            return quiesced;
        }
        CorrelationContext.put(CorrelationContext.ERROR_CODE, "LOCK_CONFLICT");
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "SYSTEM");
        log.warn("行lockの競合により処理を中断しました（再試行可能）: category=SYSTEM exceptionClass={} {}",
                LogRedaction.exceptionType(e), contextFields());
        String message = SafeErrorPolicy.resolveBusinessMessage(
                BusinessException.of(409, "error.common.optimisticLock"), messageSource, LocaleContextHolder.getLocale());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiResult.<Void>error(409, message));
    }

    /**
     * バリデーション例外のハンドリング
     * リクエストボディのバリデーションエラーを処理する
     *
     * @param e バリデーション例外
     * @return エラーレスポンス（入力エラーの詳細を含む）
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResult<Void>> handleValidationException(MethodArgumentNotValidException e) {
        BindingResult bindingResult = e.getBindingResult();
        CorrelationContext.put(CorrelationContext.ERROR_CODE, "VALIDATION_FAILED");
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "BUSINESS");
        log.warn("入力バリデーションエラー: fieldCount={} {}",
                bindingResult == null ? 0 : bindingResult.getErrorCount(), contextFields());
        String invalidInput = SafeErrorPolicy.localizedMessage("error.request.invalidInput", "入力内容に誤りがあります。",
                messageSource, LocaleContextHolder.getLocale());
        // 項目別メッセージは、定義済みの固定文言か、同梱bundleに存在する許可済みmessage key
        // （DTOの @NotNull(message = "error.xxx") 形式）だけを解決して通す。それ以外の原文
        // （内部値・入力値を含み得るもの）は捨て、汎用文言に倒す（#185）。
        java.util.Locale locale = LocaleContextHolder.getLocale();
        // Bean Validation の違反集合は順序が保証されないため、FieldError はフィールド名順に
        // 並べてから連結し、同じ入力では毎回同じ並びにする（#247）。
        java.util.List<String> fieldMessages = bindingResult == null ? java.util.List.of()
                : bindingResult.getAllErrors().stream()
                .sorted(java.util.Comparator
                        .comparing((org.springframework.validation.ObjectError error) ->
                                error instanceof org.springframework.validation.FieldError fieldError
                                        ? fieldError.getField() : "")
                        .thenComparing(error -> error.getDefaultMessage() == null
                                ? "" : error.getDefaultMessage()))
                .map(org.springframework.validation.ObjectError::getDefaultMessage)
                .map(defaultMessage -> resolveValidationMessage(defaultMessage, invalidInput, locale))
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        String message = fieldMessages.isEmpty() ? invalidInput : String.join(" / ", fieldMessages);
        return ResponseEntity.badRequest().body(ApiResult.<Void>error(400, message));
    }

    /**
     * バリデーションの項目別メッセージを安全に解決する。許可済み固定文言はそのまま、
     * {@code {error.xxx}} / {@code error.xxx} 形式の許可済みkeyはbundleから利用者のlocaleで解決する。
     * どちらでもない原文は返さず {@code null}（呼び出し側で汎用文言に倒す）。
     */
    private String resolveValidationMessage(String defaultMessage, String invalidInput, java.util.Locale locale) {
        if (defaultMessage == null || defaultMessage.isBlank()) {
            return null;
        }
        if (SafeErrorPolicy.isAllowedFixedMessage(defaultMessage)) {
            return defaultMessage;
        }
        String key = defaultMessage.startsWith("{") && defaultMessage.endsWith("}")
                ? defaultMessage.substring(1, defaultMessage.length() - 1) : defaultMessage;
        if (!SafeErrorPolicy.isAllowedMessageKey(key)) {
            return null;
        }
        String resolved = SafeErrorPolicy.localizedMessage(key, invalidInput, messageSource, locale);
        return invalidInput.equals(resolved) ? null : resolved;
    }

    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ResponseEntity<ApiResult<Void>> handleAccessDeniedException(org.springframework.security.access.AccessDeniedException e) {
        String message = SafeErrorPolicy.resolveMessageKey("error.accessDenied", messageSource, LocaleContextHolder.getLocale());
        CorrelationContext.put(CorrelationContext.ERROR_CODE, "ACCESS_DENIED");
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "BUSINESS");
        log.warn("アクセス拒否エラー: category=BUSINESS exceptionClass={} {}",
                LogRedaction.exceptionType(e), contextFields());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResult.<Void>error(403, message));
    }

    /**
     * ファイルの添付が無い・multipart形式が壊れている場合（#1191）。
     * クライアント側の入力不足なので、汎用 Exception ハンドラ（500）へ落とさず400で返す。
     * 上限超過（{@link org.springframework.web.multipart.MaxUploadSizeExceededException}）は
     * MultipartException の派生だが、413として区別する（下の専用ハンドラが優先される）。
     */
    @ExceptionHandler({org.springframework.web.multipart.MultipartException.class,
            org.springframework.web.multipart.support.MissingServletRequestPartException.class})
    public ResponseEntity<ApiResult<Void>> handleMultipartException(Exception e) {
        CorrelationContext.put(CorrelationContext.ERROR_CODE, "INVALID_MULTIPART_REQUEST");
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "BUSINESS");
        log.warn("添付ファイルの指定が不正です: category=BUSINESS exceptionClass={} {}",
                LogRedaction.exceptionType(e), contextFields());
        return ResponseEntity.badRequest().body(ApiResult.<Void>error(400, SafeErrorPolicy.localizedMessage(
                "error.request.multipartInvalid", "添付ファイルを指定してください", messageSource, LocaleContextHolder.getLocale())));
    }

    /**
     * CSV取込の入口（#1664）。上限（max-file-size=10MB）超過時に、汎用の413文言ではなく
     * 「10MBまで・期間や対象を分けて取り込む」案内を返す対象。画面側でも送る前に同じ案内を出すが、
     * 画面を経由しない送信や上限変更時にも理由が分かるようサーバー側でも案内する。
     * 個別上限が10MBより小さい取込（賃金CSV 2MB・祝日CSV 1MB）は各画面・各サービスの案内が正のため含めない。
     */
    private static final java.util.Set<String> CSV_IMPORT_PATHS = java.util.Set.of(
            "/api/general-ledger/bank-statements/preview",
            "/api/general-ledger/bank-statements/import",
            "/api/engineers/import-csv",
            "/api/general-ledger/comparison/import-trial-csv",
            "/api/general-ledger/comparison/import-journal-csv",
            "/api/management-accounting/budgets/csv",
            "/api/health-checks/import-csv",
            "/api/health-checks/import-csv/preview");

    private static boolean isCsvImportPath(String path) {
        return path != null && (CSV_IMPORT_PATHS.contains(path)
                || path.matches("/api/stress-checks/[^/]+/import-csv(/preview)?"));
    }

    private static String currentPath() {
        if (org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes attributes) {
            return com.ses.common.util.RequestPaths.pathWithinApplication(attributes.getRequest());
        }
        return null;
    }

    /** 添付ファイルのサイズ上限超過（#1191）。400ではなく413で返し、監視でも区別できるようにする。 */
    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResult<Void>> handleMaxUploadSizeExceeded(
            org.springframework.web.multipart.MaxUploadSizeExceededException e) {
        CorrelationContext.put(CorrelationContext.ERROR_CODE, "UPLOAD_TOO_LARGE");
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "BUSINESS");
        log.warn("添付ファイルが上限を超えています: category=BUSINESS exceptionClass={} {}",
                LogRedaction.exceptionType(e), contextFields());
        // CSV取込では上限と分け方まで案内する（#1664）。それ以外は従来の汎用413文言。
        String message = isCsvImportPath(currentPath())
                ? SafeErrorPolicy.localizedMessage("error.import.csvTooLarge",
                        "CSVファイルが大きすぎます（10MBまで）。期間や対象を分けて、10MB以内のCSVで取り込んでください。",
                        messageSource, LocaleContextHolder.getLocale())
                : SafeErrorPolicy.statusMessage(413, messageSource, LocaleContextHolder.getLocale());
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(ApiResult.<Void>error(413, message));
    }

    /**
     * 必須headerが無い場合（#1191。PWAの冪等キー等）。
     * クライアント側の入力不足なので500ではなく400で返す。
     */
    @ExceptionHandler(org.springframework.web.bind.MissingRequestHeaderException.class)
    public ResponseEntity<ApiResult<Void>> handleMissingRequestHeader(
            org.springframework.web.bind.MissingRequestHeaderException e) {
        CorrelationContext.put(CorrelationContext.ERROR_CODE, "MISSING_REQUEST_HEADER");
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "BUSINESS");
        log.warn("必須headerがありません: category=BUSINESS exceptionClass={} {}",
                LogRedaction.exceptionType(e), contextFields());
        return ResponseEntity.badRequest().body(ApiResult.<Void>error(400, SafeErrorPolicy.localizedMessage(
                "error.request.headerRequired", "必須のヘッダーが不足しています", messageSource, LocaleContextHolder.getLocale())));
    }

    /**
     * 応答の途中で利用者側の接続が切れた（画面の移動・再読み込み・通信断）。サーバーの異常ではなく、
     * 返す相手もいないため、ERRORにせず本文も書かない（#1846）。
     */
    @ExceptionHandler(org.springframework.web.context.request.async.AsyncRequestNotUsableException.class)
    public void handleClientDisconnected(
            org.springframework.web.context.request.async.AsyncRequestNotUsableException e) {
        log.debug("クライアント切断: exceptionClass={} {}", LogRedaction.exceptionType(e), contextFields());
    }

    /**
     * 予期しない例外のハンドリング
     * 全てのキャッチされていない例外を処理する
     *
     * @param e 例外
     * @return エラーレスポンス
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResult<Void>> handleException(Exception e) {
        // ZIP・Excel などの出力は切断の例外を別の例外で包むため、原因まで見て #1846 と同じ扱いにする（#1889）。
        if (com.ses.common.util.ClientDisconnects.isClientDisconnect(e)) {
            log.debug("クライアント切断: exceptionClass={} {}", LogRedaction.exceptionType(e), contextFields());
            return null;
        }
        ResponseEntity<ApiResult<Void>> quiesced = quiescedResponseIfApplicable(e);
        if (quiesced != null) {
            return quiesced;
        }
        CorrelationContext.put(CorrelationContext.ERROR_CODE, "SYSTEM_UNEXPECTED");
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "SYSTEM");
        log.error("システムエラー: category=SYSTEM exceptionClass={} detail={} {}",
                LogRedaction.exceptionType(e), LogRedaction.safeThrowableSummary(e), contextFields());
        return ResponseEntity.internalServerError().body(ApiResult.<Void>error(500,
                SafeErrorPolicy.statusMessage(500, messageSource, LocaleContextHolder.getLocale())));
    }

    /**
     * api controller の {@code @RequestBody} 等が受け付けない Content-Type。クライアント側の誤りなので
     * 汎用 Exception ハンドラ（500・SYSTEM）へ落とさず415で返す（RB-NF02 review P3-2）。文言は業務例外の415
     * （P3-N2-1）と同じstatus別の文言（利用者のlocale。RB-I18N）にし、受け付ける形式は Accept header で示す。
     */
    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResult<Void>> handleUnsupportedMediaType(
            org.springframework.web.HttpMediaTypeNotSupportedException e) {
        CorrelationContext.put(CorrelationContext.ERROR_CODE, "UNSUPPORTED_MEDIA_TYPE");
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "BUSINESS");
        log.warn("受け付けないContent-Type: category=BUSINESS exceptionClass={} {}",
                LogRedaction.exceptionType(e), contextFields());
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        if (e.getSupportedMediaTypes() != null && !e.getSupportedMediaTypes().isEmpty()) {
            response.header(org.springframework.http.HttpHeaders.ACCEPT,
                    org.springframework.http.MediaType.toString(e.getSupportedMediaTypes()));
        }
        return response.body(ApiResult.<Void>error(415,
                SafeErrorPolicy.statusMessage(415, messageSource, LocaleContextHolder.getLocale())));
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class, java.time.format.DateTimeParseException.class})
    public ResponseEntity<ApiResult<Void>> handleRequestParameterException(Exception e) {
        CorrelationContext.put(CorrelationContext.ERROR_CODE, "INVALID_REQUEST_PARAMETER");
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "BUSINESS");
        log.warn("リクエストパラメータ不正: category=BUSINESS exceptionClass={} {}",
                LogRedaction.exceptionType(e), contextFields());
        return ResponseEntity.badRequest().body(ApiResult.<Void>error(400, SafeErrorPolicy.localizedMessage(
                "error.request.invalidParameter", "リクエストパラメータが不正です", messageSource, LocaleContextHolder.getLocale())));
    }

    /**
     * リクエストボディが壊れている・型が合わない・そもそも無い場合。
     * これはクライアント側の誤りなので 400 を返す。
     * ハンドラが無いと汎用 Exception ハンドラに落ちて 500「システムエラー」となり、
     * 利用者には原因不明のエラーが出るうえ、監視上も本物の障害と区別できなくなる。
     */
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResult<Void>> handleUnreadableBody(
            org.springframework.http.converter.HttpMessageNotReadableException e) {
        CorrelationContext.put(CorrelationContext.ERROR_CODE, "INVALID_REQUEST_BODY");
        CorrelationContext.put(CorrelationContext.ERROR_CATEGORY, "BUSINESS");
        log.warn("リクエストボディを解釈できませんでした: category=BUSINESS exceptionClass={} {}",
                LogRedaction.exceptionType(e), contextFields());
        return ResponseEntity.badRequest().body(ApiResult.<Void>error(400, SafeErrorPolicy.localizedMessage(
                "error.request.invalidBody", "リクエスト内容が不正です", messageSource, LocaleContextHolder.getLocale())));
    }

    private String contextFields() {
        return "correlationId=" + safeContext(CorrelationContext.CORRELATION_ID)
                + " invoiceId=" + safeContext(CorrelationContext.INVOICE_ID)
                + " digitalInvoiceId=" + safeContext(CorrelationContext.DIGITAL_INVOICE_ID)
                + " jobId=" + safeContext(CorrelationContext.JOB_ID)
                + " providerOperationId=" + safeContext(CorrelationContext.PROVIDER_OPERATION_ID)
                + " errorCode=" + safeContext(CorrelationContext.ERROR_CODE)
                + " errorCategory=" + safeContext(CorrelationContext.ERROR_CATEGORY);
    }

    private String safeContext(String key) {
        String value = CorrelationContext.get(key);
        return value == null ? "-" : value;
    }

    private HttpStatus toHttpStatus(int code) {
        return switch (code) {
            case 400 -> HttpStatus.BAD_REQUEST;
            // 401はSpring Securityのセッション期限切れと衝突しやすい。
            // freee tokenError等の業務コードは呼び出し側で400へ寄せる（HFP-01-BUG-04）。
            case 401 -> HttpStatus.UNAUTHORIZED;
            case 403 -> HttpStatus.FORBIDDEN;
            case 404 -> HttpStatus.NOT_FOUND;
            case 409 -> HttpStatus.CONFLICT;
            // 廃棄済み文書のファイルなど、もう存在しないもの（#1003）。
            case 410 -> HttpStatus.GONE;
            // SafeErrorPolicy.safeHttpCodeが許可する413（上限超過）をstatus行でも413として返す。
            case 413 -> HttpStatus.PAYLOAD_TOO_LARGE;
            // 同じく許可済みの415（添付できないファイル形式。NF-02 P3-N2-1）。
            case 415 -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
            case 429 -> HttpStatus.TOO_MANY_REQUESTS;
            case 502 -> HttpStatus.BAD_GATEWAY;
            case 503 -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
    }
}
