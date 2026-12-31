package com.ses.controller;

import com.ses.backup.quiesce.BackupQuiesceRejections;
import com.ses.backup.quiesce.BackupWriteGate;
import com.ses.common.result.ApiResult;
import com.ses.config.GlobalControllerAdvice;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.ResponseEntity;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * 統一エラーコントローラー
 * 404 / 403 / 500 などのエラーディスパッチを一元的に処理する。
 *
 * - API / AJAX リクエスト（/api/** もしくは X-Requested-With ヘッダー付き）には
 *   ApiResult(JSON) を返し、フロント側の既存ハンドリングと整合させる。
 * - ブラウザによる画面遷移には、統一エラーページを描画する（#935）。
 *   ログイン中の社内利用者には普段のレイアウト（ヘッダー・左ナビ付きの
 *   {@code templates/error-layout.html}）で出し、未ログイン・ポータル・
 *   制限セッション・レイアウト情報が取れないときだけ、サイドバー・DB・
 *   認証が壊れていても出せる単独カード（{@code templates/error.html}）にする。
 *   CsrfFilter より前のフィルタ段（機能スイッチOFFの404等）で止まった要求は
 *   {@code _csrf} 属性が無く、ヘッダーのログアウト欄が描画できないため、
 *   その場合も単独カードへ落としてエラー画面自体は必ず出し切る。
 *   これにより顧客に生のスタックトレースやWhitelabelページを見せない。
 */
@Controller
public class CustomErrorController implements ErrorController {

    /** 社内画面のレイアウトを出してよいロール（ポータル等の外部主体へ左ナビを漏らさない）。 */
    private static final java.util.Set<String> INTERNAL_ROLES =
            java.util.Set.of("ROLE_管理者", "ROLE_営業", "ROLE_HR", "ROLE_マネージャー", "ROLE_要員");

    private final ObjectProvider<MessageSource> messageSource;
    private final ObjectProvider<GlobalControllerAdvice> globalControllerAdvice;

    /** 単体試験用（静止中の文言は日本語の固定文言になる）。 */
    public CustomErrorController() {
        this(null, null);
    }

    public CustomErrorController(ObjectProvider<MessageSource> messageSource) {
        this(messageSource, null);
    }

    @Autowired
    public CustomErrorController(ObjectProvider<MessageSource> messageSource,
                                 ObjectProvider<GlobalControllerAdvice> globalControllerAdvice) {
        this.messageSource = messageSource;
        this.globalControllerAdvice = globalControllerAdvice;
    }

    @RequestMapping("/error")
    public Object handleError(HttpServletRequest request, Model model) {
        int status = resolveStatus(request);
        String requestUri = attr(request, RequestDispatcher.ERROR_REQUEST_URI);
        // backup の書込み静止で 503 にした画面の要求（RB-QUIESCE §6.10）は、静止中の文言を利用者の locale で出す
        boolean quiesced = status == 503 && Boolean.TRUE.equals(request.getAttribute(BackupWriteGate.REJECTED_ATTRIBUTE));
        // 自己フェンス（FENCED。DB 障害等）はバックアップ中ではなく障害として伝える（#1211）
        boolean selfFenced = quiesced
                && Boolean.TRUE.equals(request.getAttribute(BackupWriteGate.REJECTED_FENCED_ATTRIBUTE));
        MessageSource source = messageSource == null ? null : messageSource.getIfAvailable();
        java.util.Locale locale = LocaleContextHolder.getLocale();
        String message = selfFenced
                ? BackupQuiesceRejections.message(BackupQuiesceRejections.FENCED_PAGE_MESSAGE_KEY,
                        BackupQuiesceRejections.FENCED_PAGE_MESSAGE_FALLBACK, source, locale)
                : quiesced
                ? BackupQuiesceRejections.message(BackupQuiesceRejections.PAGE_MESSAGE_KEY,
                        BackupQuiesceRejections.PAGE_MESSAGE_FALLBACK, source, locale)
                : messageFor(status, source, locale);

        // API / AJAX にはJSONを返す
        if (isJsonRequest(request, requestUri)) {
            return ResponseEntity.status(status).body(ApiResult.error(status, quiesced
                    ? BackupQuiesceRejections.writeUnavailableMessage(selfFenced, source, locale)
                    : message));
        }

        model.addAttribute("status", status);
        model.addAttribute("title", selfFenced
                ? BackupQuiesceRejections.message(BackupQuiesceRejections.FENCED_PAGE_TITLE_KEY,
                        BackupQuiesceRejections.FENCED_PAGE_TITLE_FALLBACK, source, locale)
                : quiesced
                ? BackupQuiesceRejections.message(BackupQuiesceRejections.PAGE_TITLE_KEY,
                        BackupQuiesceRejections.PAGE_TITLE_FALLBACK, source, locale)
                : titleFor(status, source, locale));
        model.addAttribute("message", message);
        // error.html の <title>/エラーコード欄のフォールバック表記も表示言語に合わせる（#754）
        model.addAttribute("errorLabel", localized(source, "errorPage.label", "エラー", locale));
        model.addAttribute("htmlLang", locale == null ? "ja" : locale.toLanguageTag());
        model.addAttribute("icon", selfFenced ? BackupQuiesceRejections.FENCED_PAGE_ICON
                : quiesced ? BackupQuiesceRejections.PAGE_ICON : iconFor(status));
        // #935: 単独カードでも導線を出し分ける（ポータルはポータル内へ、制限
        // セッションは範囲外になり得るダッシュボード導線を出さない）
        boolean portalError = requestUri != null
                && (requestUri.equals("/portal") || requestUri.startsWith("/portal/"));
        model.addAttribute("portalError", portalError);
        model.addAttribute("restrictedSessionError", isRestrictedSession(request));
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        model.addAttribute("errorAuthenticated", authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken));
        return populateLayoutIfPossible(request, requestUri, portalError, model) ? "error-layout" : "error";
    }

    /**
     * ログイン中の社内利用者に普段のレイアウトで出すための情報を model へ入れる（#935）。
     * GlobalControllerAdvice は page パッケージ限定のため、エラー画面ではここで同じ値を供給する。
     * 認証が無い・社内ロールでない・ポータル・制限セッション（break-glass／bootstrap）の
     * とき、CsrfFilter より前のフィルタ段で止まって {@code _csrf} 属性が無いときや、
     * メニュー等が取れない（空・例外）ときは単独カードへ落とす。権限の無い
     * メニューは allowedMenus の判定（通常画面と同じ）で隠れるため、403 の画面名や
     * 権限の詳細をここで新たに漏らすことはない。
     *
     * @return レイアウトで描画してよいとき true
     */
    private boolean populateLayoutIfPossible(HttpServletRequest request, String requestUri,
                                             boolean portalError, Model model) {
        if (portalError || isRestrictedSession(request)) {
            return false;
        }
        // CsrfFilter より前のフィルタ段（機能スイッチOFFの404・403等）で止まった
        // 要求は _csrf 属性が無く、レイアウトのヘッダー（ログアウト欄）が描画途中で
        // 落ちて応答が途中で切れる。レイアウト描画の前提が揃わないときは単独カードへ
        // 落とし、エラー画面自体は必ず出し切る（安全網）。
        if (request.getAttribute("_csrf") == null) {
            return false;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken
                || authentication.getAuthorities().stream()
                        .noneMatch(authority -> INTERNAL_ROLES.contains(authority.getAuthority()))) {
            return false;
        }
        GlobalControllerAdvice advice =
                globalControllerAdvice == null ? null : globalControllerAdvice.getIfAvailable();
        if (advice == null) {
            return false;
        }
        try {
            // 先に全部取ってから model へ入れる（途中で失敗したら単独カードのままにする）
            java.util.List<String> allowedMenus = advice.allowedMenus(authentication, request);
            if (allowedMenus == null || allowedMenus.isEmpty()) {
                return false;
            }
            java.util.Set<String> disabledFeatures = advice.disabledFeatures();
            boolean privacyHoldMenuAllowed = advice.privacyHoldMenuAllowed(authentication);
            Object administratorReadiness = advice.administratorReadiness(authentication);
            boolean securitySettingsAvailable = advice.securitySettingsAvailable(authentication, request);
            boolean globalSearchAvailable = advice.globalSearchAvailable(authentication, request);
            boolean profileHealthAvailable = advice.profileHealthAvailable(authentication, request);
            boolean profileCalendarAvailable = advice.profileCalendarAvailable(request);
            boolean passwordChangeAvailable = advice.passwordChangeAvailable(authentication, request);
            java.util.Set<String> quickAddMenus = advice.quickAddMenus(authentication, request, allowedMenus);
            String currentRoleName = advice.currentRoleName(authentication);
            String originalUri = requestUri == null || requestUri.isBlank() ? "/" : requestUri;
            model.addAttribute("allowedMenus", allowedMenus);
            // 左ナビの会計帳簿の節はこの値で出す（#1683: 供給が無いと、会計閲覧だけの利用者は
            // 403画面で左メニューが空になり、開ける会計画面への入口が無くなる）。
            model.addAttribute("generalLedgerEnabled", advice.generalLedgerEnabled());
            model.addAttribute("disabledFeatures", disabledFeatures);
            model.addAttribute("privacyHoldMenuAllowed", privacyHoldMenuAllowed);
            model.addAttribute("administratorReadiness", administratorReadiness);
            model.addAttribute("emergencyAccess", advice.emergencyAccess(request));
            model.addAttribute("securitySettingsAvailable", securitySettingsAvailable);
            model.addAttribute("globalSearchAvailable", globalSearchAvailable);
            model.addAttribute("profileHealthAvailable", profileHealthAvailable);
            model.addAttribute("profileCalendarAvailable", profileCalendarAvailable);
            model.addAttribute("passwordChangeAvailable", passwordChangeAvailable);
            model.addAttribute("quickAddMenus", quickAddMenus);
            model.addAttribute("currentRoleName", currentRoleName);
            model.addAttribute("currentRoleCode", advice.currentRoleCode(authentication));
            model.addAttribute("currentDisplayName", advice.currentDisplayName(authentication));
            model.addAttribute("currentUri", originalUri);
            model.addAttribute("currentNavKey", advice.currentNavKeyForUri(originalUri));
            // 言語切替は /error ではなく元の画面へ戻す（403・404 は切替先で再び出る）。
            // 元のクエリは lang 以外を保持する（通常画面の langSwitchBase と同じ組み立て）。
            // エラーディスパッチでは getQueryString() が元の値を返さないことがあるため、
            // まず ERROR_QUERY_STRING 属性を見る。
            String originalQuery = attr(request, RequestDispatcher.ERROR_QUERY_STRING);
            if (originalQuery == null) {
                originalQuery = request.getQueryString();
            }
            model.addAttribute("langSwitchBase",
                    GlobalControllerAdvice.langSwitchBaseFor(originalUri, originalQuery));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** break-glass・本番初回 bootstrap の制限セッションか（通常の左ナビを出さない）。 */
    private boolean isRestrictedSession(HttpServletRequest request) {
        jakarta.servlet.http.HttpSession session = request.getSession(false);
        return session != null
                && (session.getAttribute(com.ses.service.security.BreakGlassService.INCIDENT_ID_ATTRIBUTE) != null
                        || session.getAttribute(com.ses.config.ProductionBootstrapMode.SESSION_ATTRIBUTE) != null);
    }

    private int resolveStatus(HttpServletRequest request) {
        Object code = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        if (code != null) {
            try {
                return Integer.parseInt(code.toString());
            } catch (NumberFormatException ignored) {
                // フォールバック
            }
        }
        return 500;
    }

    private boolean isJsonRequest(HttpServletRequest request, String requestUri) {
        if (requestUri != null && requestUri.startsWith("/api/")) {
            return true;
        }
        if ("XMLHttpRequest".equals(request.getHeader("X-Requested-With"))) {
            return true;
        }
        String accept = request.getHeader("Accept");
        return accept != null && accept.contains("application/json");
    }

    private String attr(HttpServletRequest request, String name) {
        Object value = request.getAttribute(name);
        return value != null ? value.toString() : null;
    }

    /**
     * 統一エラー画面の見出し（#754）。表示言語は利用者の locale に合わせ、
     * MessageSource が無い単体構成・キー未解決時は従来の日本語文言へ落とす。
     */
    private String titleFor(int status, MessageSource source, java.util.Locale locale) {
        String fallback = switch (status) {
            case 400 -> "リクエストに誤りがあります";
            case 403 -> "アクセス権限がありません";
            case 404 -> "ページが見つかりません";
            default -> status >= 500 ? "サーバーエラーが発生しました" : "エラーが発生しました";
        };
        return localized(source, "errorPage.title." + statusSuffix(status), fallback, locale);
    }

    private String messageFor(int status, MessageSource source, java.util.Locale locale) {
        String fallback = switch (status) {
            case 400 -> "リクエストの内容に誤りがあります。入力内容をご確認ください。";
            case 403 -> "このページを表示する権限がありません。管理者にお問い合わせください。";
            case 404 -> "お探しのページは存在しないか、移動された可能性があります。";
            default -> status >= 500
                    ? "システムでエラーが発生しました。しばらく時間をおいて再度お試しください。"
                    : "予期しないエラーが発生しました。";
        };
        return localized(source, "errorPage.message." + statusSuffix(status), fallback, locale);
    }

    private String statusSuffix(int status) {
        return switch (status) {
            case 400, 403, 404 -> String.valueOf(status);
            default -> status >= 500 ? "500" : "other";
        };
    }

    private String localized(MessageSource source, String key, String fallback, java.util.Locale locale) {
        if (source == null) {
            return fallback;
        }
        try {
            String resolved = source.getMessage(key, null, fallback, locale);
            // use-code-as-default-message 有効時にキー文字列そのものが返ったら日本語へ落とす
            return resolved == null || resolved.equals(key) ? fallback : resolved;
        } catch (RuntimeException unresolved) {
            return fallback;
        }
    }

    private String iconFor(int status) {
        return switch (status) {
            case 403 -> "bi-shield-lock";
            case 404 -> "bi-compass";
            default -> status >= 500 ? "bi-exclamation-octagon" : "bi-exclamation-triangle";
        };
    }
}
