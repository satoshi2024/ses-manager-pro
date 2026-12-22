package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #939: D3（1024px）・T1（820px）で一覧の長い顧客名・案件名列が
 * 1文字ずつ折り返し、行の高さが300〜500pxになる問題の守衛。
 *
 * <p>根本原因は、列数に応じた表の最小幅（#811）が max-width: 768px の
 * 中だけにあり、スマホ幅（M1・M2）は枠内横スクロールで守られていた一方、
 * 820〜1024px 帯では自動レイアウトの表が枠幅に圧縮され、折り返せる
 * 日本語の名前列（min-content が1文字分）だけが押しつぶされていたこと。
 * 共通CSSで最小幅ティアを xl 未満まで広げ、名前列には下限・上限を持つ
 * 共通クラス {@code .name-cell} を付けて全幅で守る。実際の列幅・行高は
 * ブラウザ検証が必要。</p>
 */
class Issue939NameColumnLayoutContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    private static String commonCss() throws IOException {
        return read("static/css/common.css");
    }

    /** 指定セレクタの宣言ブロック（最初の出現）を取り出す。 */
    private static String block(String css, String selector) {
        int start = css.indexOf(selector + " {");
        assertThat(start).as("セレクタが存在すること: %s", selector).isGreaterThanOrEqualTo(0);
        int end = css.indexOf('}', start);
        return css.substring(start, end);
    }

    @Test
    void 列数ティアの表最小幅はD3とT1を含む帯で効きスマホ幅も従来どおり() throws IOException {
        String css = commonCss();

        // ティアとセルの下限は max-width: 1199.98px の中にある
        // （820px・1024px を含み、768px以下も従来どおり含む）
        int mediaStart = css.indexOf("@media (max-width: 1199.98px)");
        int mediaEnd = css.indexOf("@media (max-width: 768px)");
        assertThat(mediaStart).isGreaterThanOrEqualTo(0);
        assertThat(mediaEnd).isGreaterThan(mediaStart);
        String band = css.substring(mediaStart, mediaEnd);
        assertThat(band)
                .contains(".table-responsive > table:has(> thead > tr > th:nth-child(5)) {\n        min-width: 640px;")
                .contains(".table-responsive > table:has(> thead > tr > th:nth-child(7)) {\n        min-width: 840px;")
                .contains(".table-responsive > table:has(> thead > tr > th:nth-child(9)) {\n        min-width: 1080px;")
                .contains(".table-responsive > table:has(> thead > tr > th:nth-child(11)) {\n        min-width: 1320px;")
                .contains(".table-responsive td {\n        min-width: 4rem;");

        // 768px の中にはティアの複製を残さない（二重管理で値がずれるため）
        String mobile = css.substring(mediaEnd, css.indexOf("@media (max-width: 576px)", mediaEnd));
        assertThat(mobile).doesNotContain("th:nth-child(5)) {\n        min-width: 640px;");

        // 収まらない分は枠内横スクロールで吸収し、ページ全体は広げない前提
        // （.table-responsive の包含ブロック化 #913 と手掛かり #922 は維持）
        assertThat(block(css, ".table-responsive")).contains("position: relative;");
        assertThat(css).contains(".table-scroll-wrap.can-scroll-left::before");

        // 印刷では表最小幅を外して用紙からはみ出させない
        int printStart = css.indexOf("@media print");
        assertThat(css.substring(printStart))
                .contains(".table-responsive > table {\n        min-width: 0 !important;");
    }

    @Test
    void 名前列は下限と上限を持ち1文字幅に潰れない() throws IOException {
        String css = commonCss();

        // 共通の名前列クラス: 下限10em（issue の期待 8〜10em）・上限20rem・
        // 区切りのない長い名前でも折り返す
        assertThat(block(css, ".table-responsive td.name-cell"))
                .contains("min-width: 10em;")
                .contains("max-width: 20rem;");
        assertThat(css).containsPattern(
                "(?s)\\.table-responsive td\\.name-cell,[^}]*overflow-wrap: anywhere;");

        // 既存の要員名・候補者名セル（#909 の上限のみ）にも同じ下限を付ける
        assertThat(block(css, ".table-responsive td.engineer-name-cell"))
                .contains("min-width: 10em;")
                .contains("max-width: 16rem;");
        assertThat(block(css, ".table-responsive td.candidate-name-cell"))
                .contains("min-width: 10em;")
                .contains("max-width: 14rem;");

        // 見出し・バッジ・操作ボタンの nowrap（#909・#907）は維持する。
        // 名前列の下限を割る分は表が横スクロールして吸収する
        assertThat(block(css, ".table-responsive thead th")).contains("white-space: nowrap;");
        assertThat(block(css, ".table-responsive td:last-child:has(> .btn)"))
                .contains("width: 1%;")
                .contains("white-space: nowrap;");
    }

    @Test
    void 対象8画面の名前列に共通クラスが付く() throws IOException {
        // 案件一覧: 案件名・顧客
        assertThat(read("static/js/modules/project.js"))
                .contains("<td class=\"ps-4 py-3 name-cell\">")
                .contains("<td class=\"name-cell\">${SES.escapeHtml(proj.customerName || '')}</td>");
        // 見積: 顧客・件名
        assertThat(read("static/js/modules/quotation.js"))
                .contains("<td class=\"name-cell\">${SES.escapeHtml(q.customerName || q.customerId || '')}</td>")
                .contains("<td class=\"name-cell\">${SES.escapeHtml(q.title)}</td>");
        // 注文: 顧客（明細の要員・案件も同型）
        assertThat(read("static/js/modules/sales-order.js"))
                .contains("<td class=\"name-cell\">${SES.escapeHtml(r.customerName || '')}</td>")
                .contains("<td class=\"name-cell\">${SES.escapeHtml(l.engineerName || '')}</td>"
                        + "<td class=\"name-cell\">${SES.escapeHtml(l.projectName || '')}</td>");
        // 請求: 顧客名（BP支払の要員名・案件名、滞留の顧客名も同型）
        assertThat(read("static/js/modules/invoice.js"))
                .contains("<td class=\"name-cell\">${SES.escapeHtml(inv.customerName || '-')}</td>")
                .contains("<td class=\"name-cell\">${SES.escapeHtml(bp.engineerName)}<br>")
                .contains("<td class=\"name-cell\">${SES.escapeHtml(bp.projectName)}</td>")
                .contains("`<td class=\"name-cell\">${SES.escapeHtml(r.customerName || '')}</td>`");
        // ライフサイクル: 対象要員（全案件・自担当タスクの両タブ）とタスク名
        assertThat(read("static/js/modules/lifecycle.js"))
                .contains("<td class=\"text-theme name-cell\">${SES.escapeHtml(c.engineerName || '-')}</td>")
                .contains("<td class=\"text-theme name-cell\">${SES.escapeHtml(tk.engineerName || '-')}</td>")
                .contains("<td class=\"text-theme fw-bold name-cell\">${SES.escapeHtml(tk.taskName)}</td>");
        // 契約一覧: 稼働要員・顧客／案件（先頭列固定 #931 の表であることも維持）
        assertThat(read("static/js/modules/contract.js"))
                .contains("<td class=\"py-3 name-cell\">\n                    <div class=\"fw-bold text-white\">${SES.escapeHtml(engineerName)}</div>")
                .contains("<td class=\"py-3 name-cell\">\n                    <div class=\"text-white\">${SES.escapeHtml(customerName)}</div>");
        assertThat(read("templates/contract/list.html")).contains("table-sticky-first-col");
        // 管理会計: 組織（予実・内訳の両表）と内訳の顧客・案件
        assertThat(read("static/js/modules/management-accounting.js"))
                .contains("'<tr><td class=\"name-cell\">' + escapeHtml(row.organizationName)")
                .contains("'</td><td class=\"name-cell\">' + nameOrId(row.customerName, row.customerId)")
                .contains("'</td><td class=\"name-cell\">' + nameOrId(row.projectName, row.projectId)");
        // コンプライアンス: 要員・案件。要員名の text-nowrap は列を535pxまで
        // 広げて案件・該当リスク列を潰し行を高くしていたため外れていること
        String compliance = read("static/js/modules/compliance.js");
        assertThat(compliance)
                .contains("<td class=\"name-cell\">${SES.escapeHtml(r.engineerName || '')}</td>")
                .contains("<td class=\"name-cell\">${SES.escapeHtml(r.projectName || '')}</td>")
                .doesNotContain("<td class=\"text-nowrap\">${SES.escapeHtml(r.engineerName");

        // 同型横扫: 顧客一覧の会社名・BP会社一覧の正式名称
        assertThat(read("static/js/modules/customer.js"))
                .contains("<td class=\"ps-4 py-3 name-cell\">");
        assertThat(read("static/js/modules/bp-company.js"))
                .contains("<td class=\"name-cell\">\n                    <!-- O3: 詳細 → 編集（#920） -->");

        // 対象画面の表が .table-responsive 内にあり、共通規則の対象であること
        for (String list : new String[]{
                "templates/project/list.html",
                "templates/quotation/list.html",
                "templates/sales-order/list.html",
                "templates/invoice/list.html",
                "templates/lifecycle/list.html",
                "templates/contract/list.html",
                "templates/management-accounting/index.html",
                "templates/compliance/list.html"}) {
            assertThat(read(list)).as(list).contains("table-responsive");
        }
    }
}
