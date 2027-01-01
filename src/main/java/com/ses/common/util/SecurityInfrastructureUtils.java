package com.ses.common.util;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 静的リソースやエラーディスパッチなどの基盤判定ユーティリティ。
 * セキュリティフィルター・監査・MFA・BreakGlass処理で判定ロジックを一元管理する。
 * <p>どちらもMFA強制・初回パスワード変更・bootstrap・break-glassのallow-listに使うため、
 * {@code getRequestURI()} ではなくアプリ内path（{@link RequestPaths}）で判定する。{@code X-Forwarded-Prefix: /css}
 * のような前置で {@code /css/api/...} と誤一致させないためである（FWD-SANITIZE PRE-P1-1）。
 */
public final class SecurityInfrastructureUtils {

    private SecurityInfrastructureUtils() {
    }

    /**
     * GET/HEADの静的アセット（/css/ /js/ /lib/ /img/ /favicon.ico）か判定する。
     */
    public static boolean isStaticResource(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        String method = request.getMethod();
        if (!("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method))) {
            return false;
        }
        String uri = RequestPaths.pathWithinApplication(request);
        return uri != null && (uri.startsWith("/css/") || uri.startsWith("/js/")
                || uri.startsWith("/lib/") || uri.startsWith("/img/")
                || uri.equals("/favicon.ico"));
    }

    /** PWA shell の登録・更新で browser が背後から取る公開ファイル（Service Worker の script と、その SHELL_ASSETS の画面以外）。 */
    private static final java.util.Set<String> PWA_SHELL_FILES =
            java.util.Set.of("/service-worker.js", "/manifest.webmanifest", "/offline.html", "/favicon.svg");

    /**
     * 画面を開く操作とは別に、browser や Service Worker が並行して取るファイルか（利用者の状態を返さない）。
     * ここへの応答で cookie を書くと、同時に開いている画面が持つ値を後から上書きする。
     */
    public static boolean isBackgroundAsset(HttpServletRequest request) {
        return isStaticResource(request) || request != null
                && ("GET".equalsIgnoreCase(request.getMethod()) || "HEAD".equalsIgnoreCase(request.getMethod()))
                && PWA_SHELL_FILES.contains(RequestPaths.pathWithinApplication(request));
    }

    /**
     * ERRORディスパッチ（/error）か判定する。
     */
    public static boolean isErrorDispatch(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        return request.getDispatcherType() == DispatcherType.ERROR
                && "/error".equals(RequestPaths.pathWithinApplication(request));
    }
}
