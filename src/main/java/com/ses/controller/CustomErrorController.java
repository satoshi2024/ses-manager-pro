package com.ses.controller;

import com.ses.backup.quiesce.BackupQuiesceRejections;
import com.ses.backup.quiesce.BackupWriteGate;
import com.ses.common.result.ApiResult;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.ResponseEntity;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * 統一エラーコントローラー
 * 404 / 403 / 500 などのエラーディスパッチを一元的に処理する。
 *
 * - API / AJAX リクエスト（/api/** もしくは X-Requested-With ヘッダー付き）には
 *   ApiResult(JSON) を返し、フロント側の既存ハンドリングと整合させる。
 * - ブラウザによる画面遷移には、深色テーマの統一エラーページを描画する。
 *   これにより顧客に生のスタックトレースやWhitelabelページを見せない。
 */
@Controller
public class CustomErrorController implements ErrorController {

    private final ObjectProvider<MessageSource> messageSource;

    /** 単体試験用（静止中の文言は日本語の固定文言になる）。 */
    public CustomErrorController() {
        this(null);
    }

    @Autowired
    public CustomErrorController(ObjectProvider<MessageSource> messageSource) {
        this.messageSource = messageSource;
    }

    @RequestMapping("/error")
    public Object handleError(HttpServletRequest request, Model model) {
        int status = resolveStatus(request);
        String requestUri = attr(request, RequestDispatcher.ERROR_REQUEST_URI);
        // backup の書込み静止で 503 にした画面の要求（RB-QUIESCE §6.10）は、静止中の文言を利用者の locale で出す
        boolean quiesced = status == 503 && Boolean.TRUE.equals(request.getAttribute(BackupWriteGate.REJECTED_ATTRIBUTE));
        MessageSource source = messageSource == null ? null : messageSource.getIfAvailable();
        java.util.Locale locale = LocaleContextHolder.getLocale();
        String message = quiesced
                ? BackupQuiesceRejections.message(BackupQuiesceRejections.PAGE_MESSAGE_KEY,
                        BackupQuiesceRejections.PAGE_MESSAGE_FALLBACK, source, locale)
                : messageFor(status, source, locale);

        // API / AJAX にはJSONを返す
        if (isJsonRequest(request, requestUri)) {
            return ResponseEntity.status(status).body(ApiResult.error(status, quiesced
                    ? BackupQuiesceRejections.writeUnavailableMessage(source, locale)
                    : message));
        }

        model.addAttribute("status", status);
        model.addAttribute("title", quiesced
                ? BackupQuiesceRejections.message(BackupQuiesceRejections.PAGE_TITLE_KEY,
                        BackupQuiesceRejections.PAGE_TITLE_FALLBACK, source, locale)
                : titleFor(status, source, locale));
        model.addAttribute("message", message);
        // error.html の <title>/エラーコード欄のフォールバック表記も表示言語に合わせる（#754）
        model.addAttribute("errorLabel", localized(source, "errorPage.label", "エラー", locale));
        model.addAttribute("htmlLang", locale == null ? "ja" : locale.toLanguageTag());
        model.addAttribute("icon", quiesced ? BackupQuiesceRejections.PAGE_ICON : iconFor(status));
        return "error";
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
