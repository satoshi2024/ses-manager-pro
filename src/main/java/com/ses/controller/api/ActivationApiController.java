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
 * 設定コードでの本人の設定（未認証。ENT-AUTH-E A3）。シングルサインオンの方式では、緊急の口座の登録し直しのコードだけを受け付ける
 * （ENT-BREAKGLASS-UI）。session の主体を使わず、コードだけで本人を決める。コード・secret・パスワードは要求の
 * body だけで受け、応答は保存させない。節流は「存在しないコード」だけを数え、上限に達した送信元でも正しいコードは通す（同じ NAT の1人が、
 * 全員の設定を止められないように。推測は 160 bit のコードと、本人の確認の上限が防ぐ）。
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
        return throttled(body, request, () -> activationService.inspect(body.code()));
    }

    @PostMapping("/authenticator")
    public ResponseEntity<ApiResult<MfaEnrollmentResponse>> authenticator(@Valid @RequestBody ActivationRequest body,
                                                                          HttpServletRequest request) {
        return throttled(body, request, () -> {
            MfaSetupMaterial material = activationService.prepareAuthenticator(body.code());
            return new MfaEnrollmentResponse(false, material.secret(), QrCode.encodeUtf8(material.otpauthUri()).toSvg(), List.of());
        });
    }

    @PostMapping("/complete")
    public ResponseEntity<ApiResult<MfaEnrollmentResponse>> complete(@Valid @RequestBody ActivationRequest body,
                                                                     HttpServletRequest request) {
        return throttled(body, request, () -> new MfaEnrollmentResponse(true, null, null, activationService.complete(body.code(),
                body.currentPassword(), body.newPassword(), body.confirmationCode(), request)));
    }

    private <T> ResponseEntity<ApiResult<T>> throttled(ActivationRequest body, HttpServletRequest request, Supplier<T> action) {
        if (!localAccountPolicy.isActivationEntranceOpen()) {
            // 閉じている構成では、DB に何も書かない
            throw BusinessException.of(404, "error.notFound");
        }
        // シングルサインオンの方式で受け付けるのは、緊急の口座の登録し直しのコードだけ。他の目的のコードは、照会（exists）の中で
        // 存在しないコードと同じに扱われ、同じ応答（404 と同じ文言）と同じ節流の数え方になる（LocalAccountPolicy#acceptsActivationPurpose）
        if (!activationService.exists(body.code())) {
            throw refused(request);
        }
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.success(action.get()));
        } catch (BusinessException e) {
            // 照会の後に終わったコード・停止中の利用者のコードも、存在しないコードと同じに数える。password の規則・確認コードの誤りは、
            // コードを持つ本人の入力の誤りなので数えない（ENT-AUTH-E2 P2-7）
            if (UserActivationService.INVALID_CODE.equals(e.getMessageKey())) {
                throw refused(request);
            }
            throw e;
        }
    }

    /** 存在しないコードを1回数える。上限に達していれば 429。 */
    private BusinessException refused(HttpServletRequest request) {
        return loginThrottle.tryAcquire(LoginThrottle.Kind.ACTIVATION, null, request)
                ? BusinessException.of(404, UserActivationService.INVALID_CODE)
                : BusinessException.of(429, "error.activation.rateLimited");
    }
}
