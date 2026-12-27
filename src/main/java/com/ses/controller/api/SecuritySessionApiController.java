package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.qr.QrCode;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.config.MfaEnforcementFilter;
import com.ses.config.SecondFactorLoginService;
import com.ses.dto.security.MfaCodeRequest;
import com.ses.dto.security.MfaEnrollmentResponse;
import com.ses.dto.security.MfaResetImpactResponse;
import com.ses.dto.security.MfaResetRequest;
import com.ses.dto.security.MfaSetupResponse;
import com.ses.dto.security.MfaStatusResponse;
import com.ses.dto.security.MfaVerifyRequest;
import com.ses.dto.security.SessionSummary;
import com.ses.service.AuditLogService;
import com.ses.service.security.AccountSecurityEventType;
import com.ses.service.security.AdministratorMfaResetService;
import com.ses.service.security.AdministratorOperationService;
import com.ses.service.security.AuthenticationAssuranceResolver;
import com.ses.service.security.AuthenticationMetrics;
import com.ses.service.security.AuthenticationMetrics.SecondFactorOperation;
import com.ses.service.security.AuthenticationSubjects;
import com.ses.service.security.MfaAttemptLimit;
import com.ses.service.security.MfaAttemptService;
import com.ses.service.security.MfaChangeContext;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaOverview;
import com.ses.service.security.MfaRequirementPolicy;
import com.ses.service.security.MfaService;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.MfaVerification;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecondFactorAccess;
import com.ses.service.security.SecurityNotifier;
import com.ses.service.security.StepUpService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Supplier;

/** MFA登録/検証と本人の永続session管理API。全更新系はCSRF・監査対象。secret・回復コードを返す応答は保存させない。 */
@RestController
@RequestMapping("/api/security")
@RequiredArgsConstructor
public class SecuritySessionApiController {

    private final MfaService mfaService;
    private final PersistentSessionService persistentSessionService;
    private final MfaAttemptService mfaAttemptService;
    private final AuditLogService auditLogService;
    private final SecondFactorAccess secondFactorAccess;
    private final AuthenticationAssuranceResolver assuranceResolver;
    private final SecondFactorLoginService secondFactorLoginService;
    private final StepUpService stepUpService;
    private final AdministratorMfaResetService administratorMfaResetService;
    private final AdministratorOperationService administratorOperations;
    private final SecurityNotifier securityNotifier;
    private final AuthenticationMetrics metrics;

    @GetMapping("/mfa/status")
    public ApiResult<MfaStatusResponse> mfaStatus(Authentication authentication, HttpServletRequest request) {
        Long userId = currentUserId();
        HttpSession session = request.getSession(false);
        boolean pending = session != null && Boolean.TRUE.equals(
                session.getAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE));
        MfaSessionEvidence evidence = assuranceResolver.localEvidence(authentication, session);
        if (evidence == null) {
            return ApiResult.success(MfaStatusResponse.beforeSecondFactor(mfaService.isConfigured(userId), pending));
        }
        MfaOverview overview = mfaService.overview(userId);
        return ApiResult.success(new MfaStatusResponse(secondFactorAccess.mayUseTotp(authentication, request),
                overview.configured(), pending, true, evidence.method().name(), overview.enabledAt(),
                overview.remainingRecoveryCodes(), overview.reenrollRecommended(), overview.restrictedUntil()));
    }

    /** 登録（し直し）を始める。secret と QR はこの応答だけに載せる（URL・log・title に出さない）。 */
    @PostMapping("/mfa/setup")
    public ResponseEntity<ApiResult<MfaEnrollmentResponse>> setup(Authentication authentication,
                                                                  HttpServletRequest httpRequest) {
        requireEnrollmentAccess(authentication, httpRequest);
        MfaSetupResponse setup = mfaService.setup(currentUserId());
        return noStore(setup == null ? null : new MfaEnrollmentResponse(false, setup.secret(),
                QrCode.encodeUtf8(setup.otpauthUri()).toSvg(), List.of()));
    }

    @PostMapping("/mfa/enable")
    public ResponseEntity<ApiResult<MfaEnrollmentResponse>> enable(@Valid @RequestBody MfaCodeRequest request,
                                                                   Authentication authentication,
                                                                   HttpServletRequest httpRequest,
                                                                   HttpServletResponse httpResponse) {
        requireEnrollmentAccess(authentication, httpRequest);
        Long userId = currentUserId();
        MfaAttemptLimit limit = mfaAttemptService.reserve(userId, httpRequest);
        MfaSetupResponse response;
        try {
            response = mfaService.enable(userId, request.code(),
                    change(authentication, httpRequest, auditCode(authentication, httpRequest, "MFA_ENABLED")));
        } catch (BusinessException e) {
            // 設定の期限切れ・未開始はコードの誤りではないので履歴に残さない（試行回数の数え方は今まで通り）
            recordFailure(userId, httpRequest, SecondFactorOperation.ENABLE, limit, authentication,
                    () -> "error.mfa.invalidCode".equals(e.getMessageKey())
                            ? auditCode(authentication, httpRequest, "MFA_CONFIRMATION_CODE_FAILED") : null,
                    "/api/security/mfa/enable");
            throw e;
        }
        mfaAttemptService.recordSuccess(userId, httpRequest);
        secondFactorLoginService.complete(httpRequest, httpResponse, authentication, MfaEvidenceMethod.TOTP);
        return noStore(response == null ? null : new MfaEnrollmentResponse(response.enabled(), null, null,
                response.recoveryCodes()));
    }

    @PostMapping("/mfa/verify")
    public ApiResult<Boolean> verify(@Valid @RequestBody MfaVerifyRequest request,
                                     Authentication authentication,
                                     HttpServletRequest httpRequest,
                                     HttpServletResponse httpResponse) {
        requireMfaUser(authentication, httpRequest);
        Long userId = currentUserId();
        MfaAttemptLimit limit = mfaAttemptService.reserve(userId, httpRequest);
        // 済んだ session は認証アプリの6桁だけを受ける（回復コードで session の強さを替えさせない。ENT-AUTH-D2 P3-6）
        boolean completed = assuranceResolver.localEvidence(authentication, httpRequest.getSession(false)) != null;
        MfaVerification verification = !completed ? mfaService.authenticate(userId, request.code())
                : mfaService.verifyTotp(userId, request.code()) ? MfaVerification.TOTP : MfaVerification.REJECTED;
        if (!verification.accepted()) {
            // 済んだ session は6桁しか照合していないので、回復コードの形の誤入力も確認コードの誤りとして残す。
            // 形で分けるのは、回復コードも照合する未完了の session だけ。
            recordFailure(userId, httpRequest, SecondFactorOperation.VERIFY, limit, authentication,
                    () -> auditCode(authentication, httpRequest,
                            completed || isConfirmationCodeForm(request.code())
                                    ? "MFA_CONFIRMATION_CODE_FAILED" : "MFA_RECOVERY_CODE_FAILED"),
                    "/api/security/mfa/verify");
            throw BusinessException.of(401, "error.mfa.invalidCode");
        }
        if (verification == MfaVerification.RECOVERY_CODE) {
            metrics.recoveryCodeUsed();
        }
        auditLogService.recordRequired(authentication.getName(), "AUTH", "/api/security/mfa/verify", 200,
                auditCode(authentication, httpRequest, "MFA_VERIFIED"), true);
        mfaAttemptService.recordSuccess(userId, httpRequest);
        secondFactorLoginService.complete(httpRequest, httpResponse, authentication, verification.method(),
                Boolean.TRUE.equals(request.rememberDevice()));
        return ApiResult.success(true);
    }

    /**
     * 権限の高い操作の直前の確認（step-up）。第二要素まで済んだ local の session で、認証アプリの6桁だけを受け付ける（回復コードで入った
     * session は、その session では使えない）。覚えた端末で省略した session は、ここで初めて6桁を確かめた session になる（#1527。端末の
     * 30日の起点は動かさない）。
     */
    @PostMapping("/step-up")
    public ApiResult<Boolean> stepUp(@Valid @RequestBody MfaCodeRequest request, Authentication authentication,
                                     HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        requireMfaUser(authentication, httpRequest);
        MfaSessionEvidence evidence = assuranceResolver.localEvidence(authentication, httpRequest.getSession(false));
        if (evidence == null) {
            throw BusinessException.of(403, "error.mfa.reauthenticationRequired");
        }
        if (evidence.method() == MfaEvidenceMethod.RECOVERY_CODE) {
            throw BusinessException.of(403, "error.stepUp.recoverySession");
        }
        stepUpService.requireUnrestricted(authentication);
        Long userId = currentUserId();
        MfaAttemptLimit limit = mfaAttemptService.reserve(userId, httpRequest);
        if (!mfaService.verifyTotp(userId, request.code())) {
            recordFailure(userId, httpRequest, SecondFactorOperation.STEP_UP, limit, authentication,
                    () -> auditCode(authentication, httpRequest, "MFA_CONFIRMATION_CODE_FAILED"),
                    "/api/security/step-up");
            throw BusinessException.of(401, "error.mfa.invalidCode");
        }
        auditLogService.recordRequired(authentication.getName(), "AUTH", "/api/security/step-up", 200,
                "MFA_STEP_UP_VERIFIED", true);
        mfaAttemptService.recordSuccess(userId, httpRequest);
        secondFactorLoginService.complete(httpRequest, httpResponse, authentication, MfaEvidenceMethod.TOTP);
        return ApiResult.success(true);
    }

    /** 回復コードの作り直し（前の code は使えなくなる）。新しい code はこの応答だけに載せる。 */
    @PostMapping("/mfa/recovery-codes")
    public ResponseEntity<ApiResult<MfaEnrollmentResponse>> reissueRecoveryCodes(Authentication authentication,
                                                                                HttpServletRequest httpRequest) {
        requireMfaUser(authentication, httpRequest);
        if (AuthenticationSubjects.isFederated(authentication)) {
            MfaSessionEvidence evidence = assuranceResolver.localEvidence(authentication, httpRequest.getSession(false));
            if (evidence == null || evidence.method() != MfaEvidenceMethod.TOTP) {
                throw BusinessException.of(403, "error.mfa.reauthenticationRequired");
            }
            stepUpService.requireUnrestricted(authentication);
        } else {
            stepUpService.requireRecentTotp(authentication, httpRequest);
        }
        List<String> codes = mfaService.reissueRecoveryCodes(currentUserId(),
                change(authentication, httpRequest, "MFA_RECOVERY_CODES_REISSUED"));
        return noStore(new MfaEnrollmentResponse(true, null, null, codes));
    }

    /** 管理者が他人の認証アプリの登録を解除した時の影響（画面の確認に使う）。 */
    @GetMapping("/mfa/{userId}/reset-impact")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<MfaResetImpactResponse> resetImpact(@PathVariable Long userId) {
        return ApiResult.success(administratorMfaResetService.impact(userId));
    }

    /** 管理者がMFAをresetした場合は対象ユーザーの全sessionも同時失効する。理由は必須監査に残し、本人と全管理者へ通知する。 */
    @PostMapping("/mfa/{userId}/reset")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Boolean> reset(@PathVariable Long userId, @Valid @RequestBody MfaResetRequest resetRequest,
                                    Authentication authentication, HttpServletRequest request) {
        Long currentUserId = currentUserId();
        if (currentUserId.equals(userId)) {
            requireOwnReset(authentication, request);
        }
        administratorOperations.run(AccountSecurityEventType.MFA_RESET, userId, administratorOperations.isAdministrator(userId),
                resetRequest.reason(), authentication, request, () -> {
                    administratorMfaResetService.reset(currentUserId, authentication.getName(), userId, resetRequest.reason(),
                            resetRequest.confirmedRemaining());
                    return true;
                });
        return ApiResult.success(true);
    }

    @GetMapping("/sessions")
    public ApiResult<List<SessionSummary>> sessions(Authentication authentication, HttpServletRequest request) {
        return ApiResult.success(persistentSessionService.list(authentication, request));
    }

    @DeleteMapping("/sessions/{sessionId}")
    public ApiResult<Boolean> revoke(@PathVariable Long sessionId, Authentication authentication,
                                     HttpServletRequest request) {
        if (loginThrottle != null) {
            // 失効させた端末だけを選べないため、全ての端末の cookie を効かなくする。失効と別の commit なので、先に行う
            loginThrottle.forgetDevices(currentUserId());
        }
        persistentSessionService.revoke(sessionId, currentUserId(), currentHash(request), "USER_REVOKED");
        forgetDevicesIssuedMeanwhile();
        return ApiResult.success(true);
    }

    @PostMapping("/sessions/revoke-others")
    public ApiResult<Boolean> revokeOthers(Authentication authentication, HttpServletRequest request) {
        // 端末の版を進めてから失効させる（逆の順だと、間に覚えた端末で入った session が残る。#1527）
        forgetTrust(currentUserId());
        persistentSessionService.revokeOthers(currentUserId(), currentHash(request), "USER_REVOKED_OTHERS");
        forgetDevicesIssuedMeanwhile();
        return ApiResult.success(true);
    }

    @PostMapping("/sessions/revoke-all")
    public ApiResult<Boolean> revokeAll(Authentication authentication, HttpServletRequest request) {
        forgetTrust(currentUserId());
        persistentSessionService.revokeAllForUser(currentUserId(), "USER_REVOKED_ALL");
        forgetDevicesIssuedMeanwhile();
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        SecurityContextHolder.clearContext();
        return ApiResult.success(true);
    }

    /**
     * TOTPを使える主体か。必須の主体（緊急の口座・bootstrap）と、本番初回bootstrap中にOIDC等でログインした有効な管理者
     * （break-glass管理者として指定する前に登録を済ませ、起動時検査を満たすため）。
     */
    private void requireMfaUser(Authentication authentication, HttpServletRequest request) {
        if (!secondFactorAccess.mayUseTotp(authentication, request)) {
            throw BusinessException.of(403, "error.mfa.notRequired");
        }
    }

    /**
     * 自分の登録の解除は、認証アプリで確かめたsessionだけ。回復コードで入ったsessionや、回復コードから登録し直して24時間に満たない登録で
     * 解除できると、「解除 → 登録し直し」で、回復コードからの登録し直しの制限を外せる（登録し直しなら解除は要らない）。
     */
    private void requireOwnReset(Authentication authentication, HttpServletRequest request) {
        MfaSessionEvidence evidence = assuranceResolver.localEvidence(authentication, request.getSession(false));
        if (evidence == null) {
            throw BusinessException.of(403, "error.mfa.reauthenticationRequired");
        }
        if (evidence.method() == MfaEvidenceMethod.RECOVERY_CODE) {
            throw BusinessException.of(403, "error.stepUp.recoverySession");
        }
        if (evidence.method() != MfaEvidenceMethod.TOTP) {
            // 覚えた端末で省略した session は、先に6桁を求める（#1527）
            stepUpService.requireRecentTotp(authentication, request);
        }
        stepUpService.requireUnrestricted(authentication);
    }

    /** 登録済みの人が登録し直す時は、本人の確認（localは15分以内のstep-up、OIDCはこのsessionでの確認）を求める。 */
    private void requireEnrollmentAccess(Authentication authentication, HttpServletRequest request) {
        requireMfaUser(authentication, request);
        if (!mfaService.isConfigured(currentUserId())) {
            // 設定コードで管理する利用者は、パスワードだけで認証アプリを登録できない（初期パスワードを知る者の先取りを止める。B5）
            if (secondFactorAccess.requirementFor(authentication) == MfaRequirementPolicy.Requirement.LOCAL_USER) {
                throw BusinessException.of(403, "error.activation.required");
            }
            return;
        }
        if (AuthenticationSubjects.isFederated(authentication)) {
            MfaSessionEvidence evidence = assuranceResolver.localEvidence(authentication, request.getSession(false));
            if (evidence == null) {
                throw BusinessException.of(403, "error.mfa.reauthenticationRequired");
            }
            // 回復コードから登録し直した認証アプリで確かめ直すだけで、24時間の制限を外せないようにする（ENT-AUTH-E N4）
            if (evidence.method() == MfaEvidenceMethod.TOTP) {
                stepUpService.requireUnrestricted(authentication);
            }
            return;
        }
        stepUpService.requireForAuthenticatorChange(authentication, request);
    }

    private MfaChangeContext change(Authentication authentication, HttpServletRequest request, String auditCode) {
        MfaSessionEvidence evidence = assuranceResolver.localEvidence(authentication, request.getSession(false));
        return new MfaChangeContext(authentication.getName(), auditCode, evidence == null ? null : evidence.method(),
                currentHash(request));
    }

    /** 緊急の口座・bootstrap（の間の OIDC の管理者の登録を含む）・一般の local の利用者を区別した監査の code。 */
    private String auditCode(Authentication authentication, HttpServletRequest request, String code) {
        if (mfaService.isRequired(authentication)) {
            return "BREAK_GLASS_" + code;
        }
        boolean bootstrap = AuthenticationSubjects.isFederated(authentication)
                || assuranceResolver.resolve(authentication, request.getSession(false)).bootstrap();
        return bootstrap ? "BOOTSTRAP_" + code : code;
    }

    /** 他の端末をログアウトする本人の操作では、それまでに信頼した送信元と端末も忘れる（ENT-AUTH-E2 P1-2 の失効の手段）。 */
    private void forgetTrust(Long userId) {
        if (loginThrottle != null) {
            loginThrottle.forgetTrust(userId);
        }
    }

    /**
     * 版を進めてから失効させるまでの間に終わった login が出した cookie も効かなくする（その session は失効済み。#1527）。この後に終わる
     * login は、行が失効しているため成立しない。
     */
    private void forgetDevicesIssuedMeanwhile() {
        if (loginThrottle != null) {
            loginThrottle.forgetDevices(currentUserId());
        }
    }

    /** 未配線（単体の生成）なら何もしない。 */
    private com.ses.service.security.LoginThrottle loginThrottle;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setLoginThrottle(com.ses.service.security.LoginThrottle loginThrottle) {
        this.loginThrottle = loginThrottle;
    }

    /**
     * @param limit     先払いで上限に達した時の、本人の確認を止める期限（達していなければnull）
     * @param auditCode 本人の「最近のログイン」に誤りの行を残す監査の code の供給元（残さない時はnullを返す。#888）。
     *                  評価はこの中の best-effort 区間で行う。呼び出し側で先に評価すると、判定部品の例外で
     *                  試行の記録ごと落ちて、401のはずが500になる。
     */
    private void recordFailure(Long userId, HttpServletRequest request, SecondFactorOperation operation,
                               MfaAttemptLimit limit, Authentication authentication, Supplier<String> auditCode,
                               String uri) {
        metrics.secondFactorFailed(operation);
        mfaAttemptService.recordFailure(userId, request);
        try {
            String code = auditCode.get();
            if (code != null) {
                // 応答文言は変えず、本人だけが見られる履歴に誤りを残す。書けなくても失敗の応答は変えない（LOGIN_FAILURE と同じ best-effort）
                auditLogService.record(authentication.getName(), "AUTH", uri, 401, code, false);
            }
        } catch (RuntimeException ignored) {
            // 監査 code の判定・記録の失敗で、失敗応答（401）と後続の上限通知を変えない
        }
        if (limit == null) {
            return;
        }
        metrics.locked(AuthenticationMetrics.LockKind.SECOND_FACTOR);
        if (limit.stopped()) {
            // 長い窓の上限。本人と全ての管理者に知らせ、管理者が解除できるようにする（ENT-AUTH-E B16）
            securityNotifier.secondFactorStopped(userId, limit.until());
        } else {
            // パスワードを知る他人が本人の確認を止め続けられるため、本人に知らせる（B4）
            securityNotifier.secondFactorLocked(userId, limit.until());
        }
    }

    /** 認証アプリの6桁の形か（空白を除く）。回復コードの形と分けて、履歴の行を分けるためだけに使う。 */
    private static boolean isConfirmationCodeForm(String code) {
        String stripped = code == null ? "" : code.replaceAll("[\\s\\u3000]", "");
        return stripped.length() == 6 && stripped.chars().allMatch(Character::isDigit);
    }

    private Long currentUserId() {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            throw new BusinessException("認証ユーザーを解決できません");
        }
        return userId;
    }

    private static <T> ResponseEntity<ApiResult<T>> noStore(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.success(data));
    }

    private String currentHash(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session == null ? null : (String) session.getAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE);
    }
}
