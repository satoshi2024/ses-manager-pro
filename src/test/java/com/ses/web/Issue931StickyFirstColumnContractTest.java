package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #931: 横に長い表で先頭列（要員名・名称など行の見出し）が固定されず、
 * M1 で右へ動かすと行がだれの分か分からなくなる問題の守衛。
 *
 * <p>共通CSSクラス {@code .table-sticky-first-col} を対象表に付ける形で直す。
 * ここではCSSの実値（sticky・不透明背景・z-index・印刷時解除）と
 * 対象画面のマークアップを固定する。実際のスクロール表示はブラウザ検証が必要。</p>
 */
class Issue931StickyFirstColumnContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    /** 指定セレクタの宣言ブロック（最初の出現）を取り出す。 */
    private static String block(String css, String selector) {
        int start = css.indexOf(selector + " {");
        assertThat(start).as("セレクタが存在すること: %s", selector).isGreaterThanOrEqualTo(0);
        int end = css.indexOf('}', start);
        return css.substring(start, end);
    }

    @Test
    void 先頭列は左端に固定され不透明背景と影を持つ_931() throws IOException {
        String css = read("static/css/common.css");

        String cell = block(css,
                ".table-sticky-first-col > :not(caption) > tr > :first-child:not([colspan])");
        assertThat(cell)
                .contains("position: sticky;")
                .contains("left: 0;")
                // 両テーマ追随の不透明背景（下を流れるセルが透けない）
                .contains("background-color: var(--bg-card);")
                .contains("box-shadow: 6px 0 6px -4px")
                // 横スクロールの手掛かり（#922、z-index: 3）より下
                .contains("z-index: 1;");

        // 見出しの左上角は本文セルより上・手掛かりより下、背景は見出し色
        String corner = block(css,
                ".table-sticky-first-col > thead > tr > :first-child:not([colspan])");
        assertThat(corner)
                .contains("z-index: 2;")
                .contains("background-color: var(--bg-tertiary);");

        // 縞・ホバー行でも先頭列だけ色がずれない
        assertThat(css).contains(
                ".table-sticky-first-col.table-striped > tbody > tr:nth-of-type(odd)"
                        + " > :first-child:not([colspan]),");
        assertThat(css).contains(
                ".table-sticky-first-col.table-hover > tbody > tr:hover"
                        + " > :first-child:not([colspan]) {");

        // #909 の見出し nowrap・#922 の手掛かりは従来どおり残る
        assertThat(block(css, ".table-responsive thead th")).contains("white-space: nowrap;");
        assertThat(block(css, ".table-scroll-wrap::before,\n.table-scroll-wrap::after"))
                .contains("z-index: 3;");
    }

    @Test
    void 印刷時は先頭列固定を解除する_931() throws IOException {
        String css = read("static/css/common.css");
        int print = css.indexOf("@media print {");
        assertThat(print).isGreaterThanOrEqualTo(0);
        String printCss = css.substring(print);
        assertThat(printCss).contains(
                ".table-sticky-first-col > :not(caption) > tr > :first-child:not([colspan]) {");
        assertThat(printCss).contains("position: static !important;");
        assertThat(printCss).contains("box-shadow: none !important;");
        // ダークテーマの固定列背景が残ると黒文字が沈むため白地・黒字へ戻す
        assertThat(printCss).contains("background-color: #fff !important;");
        assertThat(printCss).contains("color: #000000 !important;");
    }

    @Test
    void 状態行の強調は先頭列も追随しライトでも境目の影が残る_931() throws IOException {
        String css = read("static/css/common.css");

        // table-warning / table-active 等の状態行は先頭列だけ強調が消えない
        assertThat(css).contains(
                ".table.table-sticky-first-col > tbody > tr.table-warning"
                        + " > :first-child:not([colspan]),",
                ".table.table-sticky-first-col > tbody > tr.table-active"
                        + " > :first-child:not([colspan]) {",
                "background-color: var(--bs-table-bg-state,"
                        + " var(--bs-table-bg-type, var(--bs-table-bg)));",
                "color: var(--bs-table-color-state,"
                        + " var(--bs-table-color-type, var(--bs-table-color)));");
        // 状態色は縞・ホバー規則より後ろ（ホバーで状態色が消えない）
        assertThat(css.indexOf("tr.table-warning > :first-child"))
                .isGreaterThan(css.indexOf("table-hover > tbody > tr:hover"));

        // ライトテーマの見出し box-shadow: none が固定列の影を消さない
        assertThat(css).contains(
                "[data-bs-theme=\"light\"] .table-sticky-first-col"
                        + " > :not(caption) > tr > :first-child:not([colspan]) {",
                "box-shadow: 6px 0 6px -4px color-mix(in srgb,"
                        + " var(--text-primary) 35%, transparent) !important;");
        // その影も印刷では出さない
        String printCss = css.substring(css.indexOf("@media print {"));
        assertThat(printCss).contains(
                "[data-bs-theme=\"light\"] .table-sticky-first-col"
                        + " > :not(caption) > tr > :first-child:not([colspan]) {");
    }

    @Test
    void 指摘の4画面と同型の横長一覧表に固定クラスが付く_931() throws IOException {
        // 指摘画面: 勤怠・実績／休日の設定／雇用勤怠管理（本体＋差異）／営業成績
        assertThat(read("templates/work-record/list.html"))
                .contains("work-record-grid table-sticky-first-col");
        assertThat(read("templates/work-calendar/list.html"))
                .contains("table table-dark table-hover align-middle mb-0 table-sticky-first-col");
        String attendance = read("templates/attendance/management.html");
        assertThat(attendance)
                .contains("table-sticky-first-col\" id=\"attendanceManagementTable\"")
                .contains("table-sticky-first-col\" id=\"attendanceDiscrepancyTable\"");
        assertThat(read("templates/sales-performance/list.html"))
                .contains("table table-dark table-hover mb-0 align-middle table-sticky-first-col");

        // 同型の横長一覧表への横扫（先頭列が行見出しの本体表のみ。
        // チェックボックス先頭・モーダル内の小表・colspan 空状態行は対象外）
        assertThat(read("templates/engineer/list.html")).contains("table-sticky-first-col");
        assertThat(read("templates/customer/list.html")).contains("table-sticky-first-col");
        assertThat(read("templates/contract/list.html")).contains("table-sticky-first-col");
    }
}
