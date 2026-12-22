package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #936: 承認ルート登録の欄が一覧の下（画面の外）に開き、押しても何も
 * 起きないように見える問題の守衛。
 *
 * <ul>
 *   <li>離れた位置に開く欄（承認ルート登録・責任者等ツール・AI設定）は
 *       {@code data-collapse-scroll} で開いたらスクロールして見せる</li>
 *   <li>欄の中に閉じる／キャンセルがあり、登録フォームは O2
 *       （キャンセルが左・主ボタンが右）</li>
 *   <li>横扫ガード: 全テンプレートの collapse 欄は、隣接して開くもの
 *       （左ナビ・直下の詳細欄）を除き、スクロール＋欄内の閉じる導線を持つ</li>
 * </ul>
 */
class Issue936ApprovalRouteFormContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 承認ルート登録欄は開いたらスクロールしキャンセルで閉じられる() throws IOException {
        String html = read("templates/approval/routes.html");
        assertThat(html)
                .contains("id=\"approvalRouteCreateCollapse\" data-collapse-scroll tabindex=\"-1\"")
                .contains("aria-controls=\"approvalRouteCreateCollapse\"");
        String panel = html.substring(html.indexOf("id=\"approvalRouteCreateCollapse\""),
                html.indexOf("id=\"approvalDelegationsBody\""));
        // O2: キャンセル（欄を閉じる）が左、主ボタン（新規はルート登録、対象ルート選択時は新バージョン登録）が右
        int cancel = panel.indexOf("#{common.cancel}");
        int submit = panel.indexOf("#{approval.routes.create}");
        assertThat(cancel).isGreaterThanOrEqualTo(0);
        assertThat(submit).isGreaterThan(cancel);
        assertThat(panel).contains("justify-content-end")
                .contains("data-bs-target=\"#approvalRouteCreateCollapse\"");
        // キャンセルは送信しない（type=button）
        assertThat(panel).contains("type=\"button\" class=\"btn btn-outline-secondary\" "
                + "data-bs-toggle=\"collapse\" data-bs-target=\"#approvalRouteCreateCollapse\"");
    }

    @Test
    void ツール欄とAI設定欄もスクロールと閉じる導線を持つ() throws IOException {
        String routes = read("templates/approval/routes.html");
        assertThat(routes)
                .contains("id=\"approvalRouteToolsCollapse\" data-collapse-scroll tabindex=\"-1\"")
                .contains("data-bs-target=\"#approvalRouteToolsCollapse\" "
                        + "aria-expanded=\"false\" aria-controls=\"approvalRouteToolsCollapse\" "
                        + "th:text=\"#{common.close}\"");
        String ai = read("templates/ai/matching.html");
        assertThat(ai)
                .contains("id=\"settingsPanel\" data-collapse-scroll tabindex=\"-1\"")
                .contains("data-bs-target=\"#settingsPanel\" "
                        + "aria-expanded=\"false\" aria-controls=\"settingsPanel\" "
                        + "th:text=\"#{common.close}\"");
    }

    @Test
    void 共通処理が開いた欄へスクロールし閉じたらボタンへ戻す() throws IOException {
        String js = read("static/js/common.js");
        assertThat(js)
                .contains("collapsePanel:")
                .contains("SES.collapsePanel.init();")
                .contains("shown.bs.collapse")
                .contains("[data-collapse-scroll]")
                .contains("scrollIntoView")
                .contains("prefers-reduced-motion")
                .contains("hidden.bs.collapse")
                // 閉じたパネル内にフォーカスが残っていても開くボタンへ戻し、
                // id の特殊文字でセレクタが壊れないよう escape する
                .contains("!panel.contains(active)")
                .contains("CSS.escape(panel.id)");
        String css = read("static/css/common.css");
        assertThat(css).contains("[data-collapse-scroll]")
                .contains("scroll-margin-top");
    }

    /**
     * 横扫ガード: 開くボタンから離れた位置（1,000 文字以上先）に開く collapse 欄は、
     * スクロール指定と欄内の閉じるトグルを必ず持つ。左ナビのセクションと
     * 直下に開く詳細欄（ステップ JSON・手数料設定）は隣接するため対象外。
     */
    @Test
    void 離れて開く折りたたみ欄はすべてスクロールと閉じる導線を持つ() throws IOException {
        Pattern toggle = Pattern.compile(
                "data-bs-toggle=\"collapse\"[^>]*data-bs-target=\"#([^\"]+)\""
                        + "|data-bs-target=\"#([^\"]+)\"[^>]*data-bs-toggle=\"collapse\""
                        + "|data-bs-toggle=\"collapse\" href=\"#([^\"]+)\"");
        List<String> violations = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(RESOURCES.resolve("templates"))) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".html")).toList()) {
                String html = Files.readString(file, StandardCharsets.UTF_8);
                Matcher matcher = toggle.matcher(html);
                while (matcher.find()) {
                    String id = matcher.group(1) != null ? matcher.group(1)
                            : matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
                    int panelIndex = html.indexOf("id=\"" + id + "\"");
                    if (panelIndex < 0) {
                        continue;
                    }
                    // 欄の中の閉じるトグル自身は「開くボタン」として数えない
                    boolean toggleInsidePanel = matcher.start() > panelIndex;
                    int distance = panelIndex - matcher.start();
                    if (toggleInsidePanel || distance < 1000) {
                        continue;
                    }
                    String panelTag = html.substring(panelIndex,
                            Math.min(html.length(), panelIndex + 200));
                    boolean scrolls = panelTag.contains("data-collapse-scroll");
                    boolean hasCloseInside = html.indexOf(
                            "data-bs-target=\"#" + id + "\"", panelIndex) >= 0;
                    if (!scrolls || !hasCloseInside) {
                        violations.add(file.getFileName() + " #" + id
                                + " scroll=" + scrolls + " closeInside=" + hasCloseInside);
                    }
                }
            }
        }
        assertThat(violations).as("離れて開くのにスクロール／閉じる導線が無い欄").isEmpty();
    }
}
