package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 画面の読みやすさの守衛（RB-POSTLAUNCH B-5・D-1）。CSS の値から WCAG のコントラスト比を計算する。
 *
 * <ul>
 *   <li>B-5: 顧客/BPポータルの header のログアウトボタンは Bootstrap の btn-outline-secondary（#6c757d）のままだと
 *       header の背景 #1a3a5c に対して約2.4:1だった。文字は4.5:1以上、枠は3:1以上（非テキストの基準）にする。</li>
 *   <li>D-1: 右上の toast は背景の不透明度10%（bg-opacity-10）で描かれ、header の「新規作成」ボタン等が透けて文言が
 *       読めなかった。toast の面は不透明なテーマ色にし、重なり順は header より上のままにする。</li>
 * </ul>
 */
class UiReadabilityCssTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final List<String> PORTAL_TEMPLATES = List.of(
            "templates/portal/index.html", "templates/portal/customer/index.html", "templates/portal/bp/index.html");

    @Test
    void ポータルheaderのログアウトボタンはWCAG_AAのコントラストを持つ() throws IOException {
        String css = read("static/portal/css/portal.css");
        String header = rule(css, ".portal-header");
        String background = value(header, "background");
        String logout = rule(css, ".portal-header .portal-header-logout");

        assertThat(contrast(value(logout, "--bs-btn-color"), background)).as("文字").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast(value(logout, "--bs-btn-border-color"), background)).as("枠").isGreaterThanOrEqualTo(3.0);
        assertThat(contrast(value(logout, "--bs-btn-hover-color"), value(logout, "--bs-btn-hover-bg")))
                .as("hover").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast(value(logout, "--bs-btn-active-color"), value(logout, "--bs-btn-active-bg")))
                .as("active").isGreaterThanOrEqualTo(4.5);
        // 以前の配色（btn-outline-secondary の #6c757d）は基準に届かない（計算の確認）
        assertThat(contrast("#6c757d", background)).isLessThan(4.5);

        for (String template : PORTAL_TEMPLATES) {
            Matcher button = Pattern.compile("<button[^>]*id=\"logoutButton\"[^>]*>").matcher(read(template));
            assertThat(button.find()).as(template).isTrue();
            assertThat(button.group()).as(template).contains("portal-header-logout");
        }
    }

    @Test
    void ポータルはスマホ幅でheaderとタブが見切れない() throws IOException {
        // #730: 英語表示・390pxで Sign out が右端へはみ出し、タブ名が途中切れしていた。
        String css = read("static/portal/css/portal.css");
        assertThat(rule(css, ".portal-header")).contains("flex-wrap: wrap");
        assertThat(rule(css, ".portal-header-user")).contains("min-width: 0");
        assertThat(rule(css, ".portal-header .portal-header-logout"))
                .contains("flex-shrink: 0").contains("white-space: nowrap");
        assertThat(rule(css, ".portal-tabs")).contains("overflow-x: auto");
        assertThat(rule(css, ".portal-tab"))
                .contains("flex: 1 0 auto").contains("white-space: nowrap");
    }

    @Test
    void toastは不透明な面でheaderより前面に出る() throws IOException {
        String css = read("static/css/common.css");
        String toast = rule(css, "#toast-container .toast");
        assertThat(toast).contains("background-color: var(--bg-card) !important");
        // テーマの --bg-card は不透明な色（rgba等の透過色にすると header が透ける）
        Matcher card = Pattern.compile("--bg-card:\\s*([^;]+);").matcher(css);
        int themes = 0;
        while (card.find()) {
            themes++;
            assertThat(card.group(1).trim()).matches("#[0-9a-fA-F]{6}");
        }
        assertThat(themes).as("dark・light の2テーマ").isGreaterThanOrEqualTo(2);
        for (String type : List.of("success", "danger", "warning", "info")) {
            assertThat(css).contains("#toast-container .toast.border-" + type + " { background-image:");
        }

        Matcher container = Pattern.compile("id=\"toast-container\"[^>]*z-index:\\s*(\\d+)")
                .matcher(read("templates/layout/base.html"));
        assertThat(container.find()).isTrue();
        int headerZ = Integer.parseInt(value(rule(css, ".top-header"), "z-index"));
        assertThat(Integer.parseInt(container.group(1))).as("toast は header より前面").isGreaterThan(headerZ);
    }

    @Test
    void 浅色モードの閉じるボタンと暗色セカンダリ面とAAコントラストが保証される() throws IOException {
        String css = read("static/css/common.css");

        // 浅色モードで btn-close-white を白化フィルタ解除し、再反転（brightness(200%)）しないこと
        assertThat(css).contains("[data-bs-theme=\"light\"] .modal-header .btn-close-white");
        assertThat(css).contains("filter: none !important;");
        assertThat(css).doesNotContain("brightness(200%)");

        // 浅色 btn-outline-light・暗色 bg-secondary 補正ルールが存在すること
        assertThat(css).contains("[data-bs-theme=\"light\"] .content-area .btn-outline-light");
        assertThat(css).contains("[data-bs-theme=\"dark\"] .modal-content.bg-secondary");

        // 浅色モードの主要アクセント・ステータス色が白地および薄色背景上で WCAG AA (>= 4.5:1) を満たすこと
        assertThat(contrast("#0369a1", "#ffffff")).as("浅色 info 対白").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#b45309", "#ffffff")).as("浅色 warning 対白").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#047857", "#ffffff")).as("浅色 success 対白").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#dc2626", "#ffffff")).as("浅色 danger 対白").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#2563eb", "#ffffff")).as("浅色 primary 対白").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#475569", "#ffffff")).as("浅色 secondary 対白").isGreaterThanOrEqualTo(4.5);

        assertThat(contrast("#0369a1", "#f0f9ff")).as("浅色 status-info ピル").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#b45309", "#fffbeb")).as("浅色 status-warning ピル").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#047857", "#ecfdf5")).as("浅色 status-success ピル").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#b91c1c", "#fef2f2")).as("浅色 status-danger ピル").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#1d4ed8", "#eff6ff")).as("浅色 status-primary ピル").isGreaterThanOrEqualTo(4.5);

        // 統一アウトラインボタン・暗色テーブルヘッダ・ページネーション詳細度制御の回帰防止
        assertThat(css).contains("[data-bs-theme=\"light\"] .content-area .btn-outline-primary");
        assertThat(css).contains("[data-bs-theme=\"dark\"] thead.table-light");
        assertThat(css).contains(".btn-info");
        assertThat(css).contains(".content-area .btn-outline-secondary.active");
        assertThat(css).contains(":where(:not(.badge):not(.btn)");
        assertThat(contrast("#ffffff", "#2563eb")).as("アクティブ切替ボタン・ページネーション").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#ffffff", "#0369a1")).as("暗色/浅色共通 btn-info").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#c81e1e", "#ffffff")).as("浅色 error 赤").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#526071", "#f8fafc")).as("浅色 text-muted").isGreaterThanOrEqualTo(4.5);

        // 第3輪 UI 巡検で確定した全テーマ AA コントラスト契約
        assertThat(css).contains(".bg-accent-red { background-color: #dc2626 !important; color: #ffffff !important; }");
        assertThat(css).contains(".badge.bg-purple { background-color: #6d28d9 !important; color: #ffffff !important; }");
        assertThat(css).contains("[data-bs-theme=\"dark\"] .content-area .text-success");
        assertThat(css).contains("[data-bs-theme=\"light\"] .content-area .text-primary");
        assertThat(css).contains("[data-bs-theme=\"dark\"] .content-area .btn-outline-secondary.active");

        assertThat(contrast("#ffffff", "#dc2626")).as("通知バッジ bg-accent-red").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#ffffff", "#6d28d9")).as("AI バッジ bg-purple").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#047857", "#f1f5f9")).as("浅色 KPI text-success 対 bg-tertiary").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#34d399", "#1c2331")).as("暗色 KPI text-success 対 bg-tertiary").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#1d4ed8", "#f1f5f9")).as("浅色 検索条件設定 text-primary").isGreaterThanOrEqualTo(4.5);

        String securityCss = read("static/css/account-security.css");
        assertThat(securityCss).contains("body.account-security .btn-outline-primary")
                .contains("body.account-security .btn-outline-danger");
        assertThat(contrast("#60a5fa", "#161c27")).as("暗色 安全設定 btn-outline-primary").isGreaterThanOrEqualTo(4.5);
        assertThat(contrast("#f87171", "#161c27")).as("暗色 安全設定 btn-outline-danger").isGreaterThanOrEqualTo(4.5);
    }

    private static String rule(String css, String selector) {
        Matcher matcher = Pattern.compile("(?m)^" + Pattern.quote(selector) + "\\s*\\{([^}]*)}").matcher(css);
        assertThat(matcher.find()).as(selector).isTrue();
        return matcher.group(1);
    }

    private static String value(String block, String property) {
        Matcher matcher = Pattern.compile("(?m)^\\s*" + Pattern.quote(property) + "\\s*:\\s*([^;]+);").matcher(block);
        assertThat(matcher.find()).as(property).isTrue();
        return matcher.group(1).trim();
    }

    /** WCAG 2.x のコントラスト比（#rrggbb 同士）。 */
    private static double contrast(String first, String second) {
        double a = luminance(first);
        double b = luminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    private static double luminance(String hex) {
        assertThat(hex).matches("#[0-9a-fA-F]{6}");
        double[] channels = new double[3];
        for (int i = 0; i < 3; i++) {
            double value = Integer.parseInt(hex.substring(1 + i * 2, 3 + i * 2), 16) / 255.0;
            channels[i] = value <= 0.03928 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2];
    }

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }
}
