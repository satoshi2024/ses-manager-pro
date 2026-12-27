package com.ses.service.security.impl;

import com.ses.config.LoginUser;
import com.ses.config.OidcLoginUser;
import com.ses.config.ProductionBootstrapMode;
import com.ses.service.security.AuthenticationAssurance;
import com.ses.service.security.AuthenticationAssurance.Level;
import com.ses.service.security.AuthenticationAssuranceResolver;
import com.ses.service.security.AuthenticationSubjects;
import com.ses.service.security.BreakGlassService;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaSessionEvidence;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.time.Instant;

/** {@link AuthenticationAssuranceResolver} の実装。状態も依存も持たない（filter は bean の無い slice でも同じ判定を使う）。 */
@Component
public class SessionAuthenticationAssuranceResolver implements AuthenticationAssuranceResolver {

    @Override
    public AuthenticationAssurance resolve(Authentication authentication, HttpSession session) {
        try {
            return resolveLive(authentication, session);
        } catch (IllegalStateException invalidated) {
            // 判定の途中で session が破棄された（logout・失効と並んだ要求）
            return none(false, false);
        }
    }

    @Override
    public MfaSessionEvidence localEvidence(Authentication authentication, HttpSession session) {
        LoginUser principal = AuthenticationSubjects.loginUser(authentication);
        if (principal == null || session == null) {
            return null;
        }
        try {
            return MfaSessionEvidence.of(session, principal.getSysUser().getId(), principal.getTenantId());
        } catch (IllegalStateException invalidated) {
            return null;
        }
    }

    private static AuthenticationAssurance resolveLive(Authentication authentication, HttpSession session) {
        LoginUser principal = AuthenticationSubjects.loginUser(authentication);
        if (principal == null || session == null) {
            return none(false, false);
        }
        boolean breakGlass = session.getAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE) != null;
        boolean bootstrap = ProductionBootstrapMode.isBootstrapSession(session);
        if (AuthenticationSubjects.isFederated(authentication)) {
            // session の印に依らず、IdP の保証だけで決める（local の TOTP の証拠は代用しない）
            return principal instanceof OidcLoginUser oidc && oidc.isMfaAssured()
                    ? new AuthenticationAssurance(Level.IDP_MFA, issuedAt(oidc), breakGlass, bootstrap)
                    : none(breakGlass, bootstrap);
        }
        MfaSessionEvidence evidence = MfaSessionEvidence.of(session, principal.getSysUser().getId(), principal.getTenantId());
        if (evidence == null) {
            return none(breakGlass, bootstrap);
        }
        return new AuthenticationAssurance(level(evidence.method()), evidence.verifiedAt(), breakGlass, bootstrap,
                evidence.restrictedUntil());
    }

    /** 方法を足した時は、ここで強さを決める（決めないと compile できない）。 */
    private static Level level(MfaEvidenceMethod method) {
        return switch (method) {
            case TOTP -> Level.LOCAL_TOTP;
            case RECOVERY_CODE -> Level.LOCAL_RECOVERY_CODE;
            case REMEMBERED_DEVICE -> Level.LOCAL_REMEMBERED_DEVICE;
        };
    }

    private static AuthenticationAssurance none(boolean breakGlass, boolean bootstrap) {
        return new AuthenticationAssurance(Level.NONE, null, breakGlass, bootstrap);
    }

    private static Instant issuedAt(OidcLoginUser principal) {
        return principal.getIdToken() == null ? null : principal.getIdToken().getIssuedAt();
    }
}
