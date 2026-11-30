package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.qr.QrCode;
import com.ses.common.result.ApiResult;
import com.ses.dto.security.ActivationRequest;
import com.ses.dto.security.MfaEnrollmentResponse;
import com.ses.service.security.LocalAccountPolicy;
import com.ses.service.security.LoginThrottle;
import com.ses.service.security.MfaSetupMaterial;
import com.ses.service.security.UserActivationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.function.Supplier;

/**
 * 設定コードでの本人の設定（未認証。ENT-AUTH-E A3）。session の主体を使わず、コードだけで本人を決める。コード・secret・パスワードは要求の
 * body だけで受け、応答は保存させない。全ての入口は照合の前に送信元の節流を払い、存在しないコードの時だけ数える。
 */
@RestController
@RequestMapping("/api/auth/activation")
@RequiredArgsConstructor
public class ActivationApiController {

    private final UserActivationService activationService;
    private final LoginThrottle loginThrottle;
    private final LocalAccountPolicy localAccountPolicy;

    @PostMapping("/inspect")
    public ResponseEntity<ApiResult<UserActivationService.State>> inspect(@Valid @RequestBody ActivationRequest body,
                                                                          HttpServletRequest request) {
        return throttled(request, () -> activationService.inspect(body.code()));
    }

    @PostMapping("/authenticator")
    public ResponseEntity<ApiResult<MfaEnrollmentResponse>> authenticator(@Valid @RequestBody ActivationRequest body,
                                                                          HttpServletRequest request) {
        return throttled(request, () -> {
            MfaSetupMaterial material = activationService.prepareAuthenticator(body.code());
            return new MfaEnrollmentResponse(false, material.secret(), QrCode.encodeUtf8(material.otpauthUri()).toSvg(), List.of());
        });
    }

    @PostMapping("/complete")
    public ResponseEntity<ApiResult<MfaEnrollmentResponse>> complete(@Valid @RequestBody ActivationRequest body,
                                                                     HttpServletRequest request) {
        return throttled(request, () -> new MfaEnrollmentResponse(true, null, null, activationService.complete(body.code(),
                body.currentPassword(), body.newPassword(), body.confirmationCode(), request)));
    }

    private <T> ResponseEntity<ApiResult<T>> throttled(HttpServletRequest request, Supplier<T> action) {
        if (!localAccountPolicy.isActivationOpen()) {
            // 閉じている構成では、DB に何も書かない
            throw BusinessException.of(404, "error.notFound");
        }
        if (!loginThrottle.tryAcquire(LoginThrottle.Kind.ACTIVATION, null, request)) {
            throw BusinessException.of(429, "error.activation.rateLimited");
        }
        T result;
        try {
            result = action.get();
        } catch (BusinessException e) {
            // 数えるのは、存在しない（終わった）コードだけ。password の規則・確認コードの誤りは、コードを持つ本人の入力の誤りで、数えると
            // 同じ NAT の全員の設定を止められる（推測は 160 bit のコードと、本人の確認の上限が防ぐ。ENT-AUTH-E2 P2-7）
            if (!UserActivationService.INVALID_CODE.equals(e.getMessageKey())) {
                loginThrottle.succeed(LoginThrottle.Kind.ACTIVATION, null, request);
            }
            throw e;
        }
        loginThrottle.succeed(LoginThrottle.Kind.ACTIVATION, null, request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.success(result));
    }
}
