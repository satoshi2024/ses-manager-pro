package com.ses.config;

import com.ses.controller.api.CalendarOAuthController;
import com.ses.controller.api.FreeeOAuthController;
import com.ses.controller.api.MyPayrollApiController;
import com.ses.service.pwa.PwaRestoreAuthorizationService;
import com.ses.service.report.ReportReauthenticationGrant;
import com.ses.service.security.BreakGlassService;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecondFactorPending;
import jakarta.servlet.http.HttpSession;
import org.springframework.web.util.WebUtils;

import java.util.List;
import java.util.Map;

/**
 * HTTP session の属性のうち、認証の主体に属するものの唯一の一覧（ENT-AUTH-D A5）。
 *
 * <p>session fixation の対策（{@code ChangeSessionIdAuthenticationStrategy}）は session ID だけを替えて属性を残すため、同じ browser で
 * 別の主体が login すると、前の主体の印（bootstrap・第二要素の証拠・給与の再認証・外部連携の認可の途中の state 等）がそのまま引き継がれる。
 * login のたびに {@link #CLEARED_AT_LOGIN} を消し、必要なものだけを立て直す（review P3-a）。</p>
 *
 * <p>新しい session の属性は、このどちらかの一覧に足す（{@code AuthenticationSessionAttributesTest} が main の
 * {@code setAttribute} を走査する）。</p>
 */
public final class AuthenticationSessionAttributes {

    /** login のたびに消す属性。 */
    public static final List<String> CLEARED_AT_LOGIN = List.of(
            // 第二要素の証拠と、第二要素の前の期限・印。証拠を最初に消す（印だけが消えて証拠が残る瞬間を作らない）
            MfaSessionEvidence.SESSION_ATTRIBUTE,
            SecondFactorPending.SESSION_ATTRIBUTE,
            MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE,
            // 再認証の許可（給与の本人照会・レポートの配信・PWA の下書きの復元）
            MyPayrollApiController.SESSION_REAUTH_AT,
            ReportReauthenticationGrant.SESSION_ATTRIBUTE,
            PwaRestoreAuthorizationService.SESSION_STATE_ATTRIBUTE,
            // freee の OAuth の認可の途中の state（前の管理者が始めた認可を、次の人の session で完了させない）
            FreeeOAuthController.SESSION_STATE,
            FreeeOAuthController.SESSION_STATE_ISSUED,
            FreeeOAuthController.SESSION_TARGET,
            FreeeOAuthController.SESSION_CONNECTION_ID,
            // カレンダー連携の OAuth の認可の途中の state・PKCE verifier（freee と同じ扱い）
            CalendarOAuthController.SESSION_STATE,
            CalendarOAuthController.SESSION_ISSUED,
            CalendarOAuthController.SESSION_PROVIDER,
            CalendarOAuthController.SESSION_VERIFIER,
            // break-glass の incident の束縛と期限（break-glass の login では bindSession で立て直す）
            BreakGlassService.INCIDENT_ID_ATTRIBUTE,
            BreakGlassService.EXPIRES_AT_ATTRIBUTE,
            BreakGlassService.TICKET_ATTRIBUTE,
            PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE,
            ProductionBootstrapMode.SESSION_ATTRIBUTE,
            ProductionBootstrapMode.SESSION_USER_ATTRIBUTE,
            PersistentSessionService.QUIESCE_LAST_USE_ATTRIBUTE);

    /** login で消さない属性と、その理由。 */
    public static final Map<String, String> KEPT_AT_LOGIN = Map.of(
            PersistentSessionService.TRACKED_ATTRIBUTE,
            "login の完了の処理が登録の時に上書きする。登録が失敗した時に、前の session の行を取り消すために残す",
            PersistentSessionService.SESSION_HASH_ATTRIBUTE,
            "同上（行との対応の handle。TOTP の検証の後に session ID を替えても変えない）");

    private AuthenticationSessionAttributes() {
    }

    /**
     * 前の認証主体から引き継いだ属性を消す（session が無ければ何もしない）。前の主体の第二要素の確認の末尾（{@code SecondFactorLoginService}
     * が同じ mutex の中で「自分の印か」の照合から証拠の設置・印の消去までを行う）と混ざらないよう、1つにまとめて消す。
     */
    static void clear(HttpSession session) {
        if (session == null) {
            return;
        }
        synchronized (WebUtils.getSessionMutex(session)) {
            for (String attribute : CLEARED_AT_LOGIN) {
                session.removeAttribute(attribute);
            }
        }
    }
}
