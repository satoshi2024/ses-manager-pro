package com.ses.controller.api.portal;

import com.ses.common.result.ApiResult;
import com.ses.dto.portal.PortalAcceptInvitationRequest;
import com.ses.dto.portal.PortalConsentRequest;
import com.ses.dto.portal.PortalLoginRequest;
import com.ses.dto.portal.PortalLoginResponse;
import com.ses.dto.portal.PortalMeDto;
import com.ses.dto.portal.PortalMfaCompleteDto;
import com.ses.portal.PortalLoginUser;
import com.ses.service.portal.PortalAuthService;
import com.ses.service.portal.PortalAuthorizationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PutMapping;
import java.util.Map;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * portal認証API（/api/portal/auth/**）。portal専用chainで処理され、内部LoginUserとは独立（G3）。
 */
@RestController
@RequestMapping("/api/portal/auth")
@RequiredArgsConstructor
public class PortalAuthApiController {

    private final PortalAuthService authService;
    private final PortalAuthorizationService authorizationService;

    @PostMapping("/login")
    public ApiResult<PortalLoginResponse> login(@Valid @RequestBody PortalLoginRequest request,
                                                HttpServletRequest httpRequest,
                                                HttpServletResponse httpResponse) {
        return ApiResult.success(authService.login(request, httpRequest, httpResponse));
    }

    /** MFA有効化（loginでMFA_SETUPを受けた後の続き）。成功時にsession cookieを発行する。 */
    @PostMapping("/mfa/complete")
    public ApiResult<PortalMfaCompleteDto> completeMfa(@RequestBody Map<String, String> body,
                                                       HttpServletRequest httpRequest,
                                                       HttpServletResponse httpResponse) {
        return ApiResult.success(authService.completeMfa(body.get("email"), body.get("code"),
                body.get("password"), httpRequest, httpResponse));
    }

    @PostMapping("/accept-invitation")
    public ApiResult<Void> acceptInvitation(@Valid @RequestBody PortalAcceptInvitationRequest request,
                                            HttpServletRequest httpRequest) {
        authService.acceptInvitation(request, httpRequest);
        return ApiResult.success(null);
    }

    /**
     * パスワード再設定リンクの申請（#1202）。
     * 登録の有無によらず同じ応答を返す（列挙防止）。
     */
    @PostMapping("/password-reset/request")
    public ApiResult<Void> requestPasswordReset(
            @Valid @RequestBody com.ses.dto.portal.PortalPasswordResetRequest request,
            HttpServletRequest httpRequest) {
        authService.requestPasswordReset(request.getEmail(), httpRequest);
        return ApiResult.success(null);
    }

    /** パスワード再設定の確定（#1202。tokenはbodyで送り、URL・ログへ残さない）。 */
    @PostMapping("/password-reset/confirm")
    public ApiResult<Void> resetPassword(
            @Valid @RequestBody com.ses.dto.portal.PortalPasswordResetConfirmRequest request) {
        authService.resetPassword(request);
        return ApiResult.success(null);
    }

    /** ログイン中のパスワード変更（#1202。変更後は全session失効のため再ログインが必要）。 */
    @PutMapping("/password")
    public ApiResult<Void> changePassword(
            @Valid @RequestBody com.ses.dto.portal.PortalChangePasswordRequest request) {
        authService.changePassword(authorizationService.requireUser().getPortalUserId(),
                request.getCurrentPassword(), request.getNewPassword());
        return ApiResult.success(null);
    }

    @PostMapping("/consent")
    public ApiResult<Void> consent(@Valid @RequestBody PortalConsentRequest request,
                                   HttpServletRequest httpRequest) {
        authService.consentTerms(authorizationService.requireUser().getPortalUserId(),
                request.getTermsVersion(), httpRequest);
        return ApiResult.success(null);
    }

    @GetMapping("/me")
    public ApiResult<PortalMeDto> me() {
        PortalLoginUser user = authorizationService.requireUser();
        return ApiResult.success(PortalMeDto.builder()
                .email(user.getEmail())
                .displayName(user.getDisplayName())
                .orgType(user.getOrgType())
                .orgAdmin(user.isOrgAdmin())
                .termsPending(user.isTermsPending())
                .notifyEmail(user.getNotifyEmail() == null ? null : user.getNotifyEmail() != 0)
                .permissions(user.getPermissions())
                .build());
    }

    /** 通知設定の更新（R4.1: email通知設定）。 */
    @PutMapping("/preferences")
    public ApiResult<Void> updatePreferences(@RequestBody Map<String, Object> body) {
        boolean notifyEmail = !Boolean.FALSE.equals(body.get("notifyEmail"));
        authService.updatePreferences(authorizationService.requireUser().getPortalUserId(), notifyEmail);
        return ApiResult.success(null);
    }

    @PostMapping("/logout")
    public ApiResult<Void> logout(HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        authService.logout(httpRequest, httpResponse);
        return ApiResult.success(null);
    }
}
