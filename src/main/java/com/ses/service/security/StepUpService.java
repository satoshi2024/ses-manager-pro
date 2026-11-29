package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * 権限の高い操作の直前に、15分以内の認証アプリ（TOTP）の確認を求める共通の部品（ENT-AUTH-D C）。
 *
 * <ul>
 *   <li>local の session: 15分以内の TOTP の証拠が要る。古ければ {@link StepUpRequiredException}（画面の modal で確かめてやり直す）。</li>
 *   <li>回復コードで入った session: TOTP の証拠を持たないため使えない（認証アプリの登録し直しだけは、回復コードで入ってから15分以内なら
 *       できる。認証アプリを失った人が登録し直すための経路）。</li>
 *   <li><b>OIDC の session は対象外</b>: local の TOTP を持たず、IdP の login の時点の保証（{@code isMfaAssured}）で判定する
 *       （保証の無い OIDC の session は使えない）。</li>
 * </ul>
 * 今は、TOTP を持つ session の「認証アプリの登録し直し」と「回復コードの作り直し」だけが使う。
 */
@Service
@RequiredArgsConstructor
public class StepUpService {

    /** 確認の有効な長さ。 */
    public static final Duration WINDOW = Duration.ofMinutes(15);

    private final AuthenticationAssuranceResolver assuranceResolver;
    private final Clock clock;

    /** 15分以内の TOTP の確認を求める。 */
    public void requireRecentTotp(Authentication authentication, HttpServletRequest request) {
        AuthenticationAssurance assurance = assuranceResolver.resolve(authentication, request.getSession(false));
        switch (assurance.level()) {
            case IDP_MFA -> {
                // OIDC の session は IdP の login の時点の保証で通す（対象外。class の説明）
            }
            case LOCAL_TOTP -> {
                if (!assurance.totpProvedWithin(WINDOW, Instant.now(clock))) {
                    throw new StepUpRequiredException();
                }
            }
            case LOCAL_RECOVERY_CODE -> throw BusinessException.of(403, "error.stepUp.recoverySession");
            case NONE -> throw BusinessException.of(403, "error.mfa.reauthenticationRequired");
        }
    }

    /** 認証アプリの登録し直しの前の確認。15分以内なら、回復コードで入った session でもできる。 */
    public void requireForAuthenticatorChange(Authentication authentication, HttpServletRequest request) {
        AuthenticationAssurance assurance = assuranceResolver.resolve(authentication, request.getSession(false));
        if (assurance.level() == AuthenticationAssurance.Level.LOCAL_RECOVERY_CODE
                && assurance.provedWithin(WINDOW, Instant.now(clock))) {
            return;
        }
        requireRecentTotp(authentication, request);
    }
}
