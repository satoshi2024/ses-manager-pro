package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #902・#905・#906・#907・#909・#910: 820〜1366px 帯とスマホ幅で起きる
 * ボタン・見出し・表見出しの折り返し／はみ出しの守衛。
 *
 * <p>従来のレスポンシブ規則は max-width: 768px の中にしか無く、サイドバー（260px）を
 * 引いた実効幅が狭くなる 1024〜1366px 帯では、見出し行・絞り込み欄・表のボタンや
 * 見出しが文字単位で潰れていた。共通CSS（common.css）が全幅で
 * 「ボタン・表見出しは1行／見出し・長いセルが折り返す／収まらない表は枠内で
 * 横スクロール」の順に譲らせることを、CSSの実値と対象画面のマークアップで検証する。
 * 実際の折り返し結果はブラウザ検証が必要なため、ここでは土台の契約だけを固定する。</p>
 */
class Issue902To910LayoutContractTest {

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
    void 見出し行のボタンは折り返さず見出し側が縮む_902() throws IOException {
        String css = commonCss();
        String headingRow = ".content-area .d-flex.justify-content-between.align-items-center:is(.mb-2, .mb-3, .mb-4)";
        String headingRow34 = ".content-area .d-flex.justify-content-between.align-items-center:is(.mb-3, .mb-4)";

        // 行自体が折り返せること（768px以下だけでなく全幅）
        assertThat(block(css, headingRow)).contains("flex-wrap: wrap;");
        // 見出し側は下限幅を持って縮み、長い氏名・会社名は見出しの中で折り返す
        assertThat(block(css, headingRow34 + " > :first-child"))
                .contains("flex: 1 1 16rem;")
                .contains("min-width: 0;");
        assertThat(css).containsPattern(
                "(?s)" + java.util.regex.Pattern.quote(headingRow34 + " h4,")
                        + ".*?" + java.util.regex.Pattern.quote(headingRow34 + " p")
                        + " \\{[^}]*overflow-wrap: anywhere;");
        // ボタン群は回り込んでも右端に揃い、ボタン文字は1行のまま縮まない
        assertThat(block(css, headingRow + " > :last-child:not(:first-child)"))
                .contains("margin-left: auto;")
                .contains("max-width: 100%;");
        assertThat(block(css, headingRow + " .btn:not(.text-break):not(.text-wrap)"))
                .contains("white-space: nowrap;")
                .contains("flex-shrink: 0;");
        // 長いラベルを折り返す意図のボタン（テンプレート名等）は nowrap の対象外
        assertThat(css).doesNotContain(headingRow + " .btn {");

        // 要員詳細・案件詳細・顧客詳細が同じ見出し行の作りであること（同型横扫の前提）
        for (String detail : new String[]{
                "templates/engineer/detail.html",
                "templates/project/detail.html",
                "templates/customer/detail.html"}) {
            assertThat(read(detail)).as(detail)
                    .contains("d-flex justify-content-between align-items-center mb-4");
        }
    }

    @Test
    void 契約一覧の絞り込みは狭い幅で2段組みになり日付入力がはみ出さない_905() throws IOException {
        String css = commonCss();
        // date 入力は列の中で縮める（固有の最小幅で列外へ出て検索ボタンに重ならない）
        assertThat(block(css, ".mobile-date-range > :is(input[type=\"date\"], input[data-ses-picker-type=\"date\"])"))
                .contains("flex: 1 1 0;")
                // #917: 値が最後まで読める幅を下限にする（列より広くはならない）
                .contains("min-width: min(140px, 100%);");
        assertThat(block(css, ".mobile-date-range"))
                .contains("flex-wrap: wrap;")
                .contains("min-width: 0;");

        String html = read("templates/contract/list.html");
        int formStart = html.indexOf("id=\"searchForm\"");
        int formEnd = html.indexOf("</form>", formStart);
        String form = html.substring(formStart, formEnd);
        // xl（1366px帯）では従来の1段配分、md〜lg（820〜1024px帯）では
        // 4項目＋日付範囲・検索の2段組みにして日付入力の幅を確保する
        assertThat(form).contains("col-md-3 col-xl-2");
        assertThat(form).contains("col-md-6 col-xl-3");
        assertThat(form).contains("col-md-2 col-xl-1");
        assertThat(form).doesNotContain("class=\"col-md-2\"")
                .doesNotContain("class=\"col-md-3\"")
                .doesNotContain("class=\"col-md-1\"");
        // 日付範囲と検索ボタンは別列のまま（重なりは列のはみ出しが原因だった）
        assertThat(form).contains("mobile-date-range")
                .contains("name=\"endDateFrom\"")
                .contains("name=\"endDateTo\"");
    }

    @Test
    void 絞り込みボタン列は中身の幅になり文字が折り返さない_906() throws IOException {
        String css = commonCss();
        assertThat(block(css, ".content-area .row > .col-md-2 > .btn:not(.text-break):not(.text-wrap)"))
                .contains("white-space: nowrap;")
                .contains("flex-shrink: 0;");
        // md以上で列幅を中身に合わせ、w-100 の固定幅を外す（2ボタン列も自然幅になる）
        int mediaStart = css.indexOf("@media (min-width: 768px)");
        assertThat(mediaStart).isGreaterThanOrEqualTo(0);
        String mdCss = css.substring(mediaStart, css.indexOf('}', css.indexOf(".btn.w-100", mediaStart)));
        assertThat(mdCss).contains(".content-area .row > .col-md-2:has(> .btn)")
                .contains("flex: 0 0 auto;")
                .contains("width: auto;")
                .contains(".content-area .row > .col-md-2 > .btn.w-100")
                .contains("width: auto !important;");

        // 対象15画面すべてが「col-md-2 直下にボタン」の作りで、共通規則の対象になること
        String[] screens = {
                "engineer/list", "candidate/list", "customer/list", "project/list",
                "bp-company/list", "bp-availability/list", "bp-availability-ingestion/list",
                "project-ingestion/list", "resume-ingestion/list",
                "certification-learning-skill-gap/list", "lifecycle/list", "expenses/index",
                "todo/list", "user/list", "my-expenses/index"};
        for (String screen : screens) {
            assertThat(read("templates/" + screen + ".html")).as(screen)
                    .containsPattern("<div class=\"[^\"]*col-md-2[^\"]*\">\\s*<button");
        }
        // BP会社は1列にリセット＋検索の2ボタン（列が2ボタン分に広がる前提）
        assertThat(read("templates/bp-company/list.html"))
                .contains("col-md-2 d-flex align-items-end")
                .contains("btn btn-secondary btn-sm w-100 me-2")
                .contains("btn btn-primary btn-sm w-100");
    }

    @Test
    void 表とカード見出しのボタンは全幅で1行を保つ_907() throws IOException {
        String css = commonCss();
        // 表内ボタンは768px以下だけでなく全幅で nowrap（収まらなければ枠内スクロール）
        assertThat(block(css, ".table-responsive .btn:not(.text-break):not(.text-wrap)"))
                .contains("white-space: nowrap;")
                .contains("flex-shrink: 0;");
        // 操作列（最終列・直下にボタン）は中身の幅まで縮める
        assertThat(block(css, ".table-responsive td:last-child:has(> .btn)"))
                .contains("width: 1%;")
                .contains("white-space: nowrap;");
        // カード見出しは折り返し、見出し文字が縮んでボタンは1行
        assertThat(block(css, ".content-area .card-header.d-flex.justify-content-between"))
                .contains("flex-wrap: wrap;");
        assertThat(block(css, ".content-area .card-header .btn:not(.text-break):not(.text-wrap)"))
                .contains("white-space: nowrap;")
                .contains("flex-shrink: 0;");

        // 対象ボタンの実在（表の操作列・カード見出し・col-md-2 の実行ボタン）
        // #930 でラベルは i18n キー化されたため、キーとボタン自体の実在で固定する
        assertThat(read("static/js/modules/asset-inventory.js"))
                .contains("btn btn-outline-primary btn-sm btn-open-detail")
                .contains("SES.i18n.t('asset.inventory.openWorkspace')");
        assertThat(read("static/js/modules/approval-routes.js")).contains("btn btn-outline-danger btn-sm");
        assertThat(read("static/js/modules/management-reports.js")).contains("managementReport.scheduleEnable");
        assertThat(read("static/js/modules/dashboard.js")).contains("btn-ai-match");
        assertThat(read("static/js/modules/lifecycle.js")).contains("common.detail");
        // AIマッチング実行・定期実行を作成は col-md-2 ボタン列（#906 の共通規則が効く）
        assertThat(read("templates/ai/matching.html"))
                .containsPattern("<div class=\"col-md-2\">\\s*<button class=\"btn btn-primary w-100\"");
        assertThat(read("templates/management-reports/index.html"))
                .contains("col-12 col-md-2 d-grid")
                .contains("id=\"report-schedule-create\"");
        // テンプレート名ボタン（#908）は text-truncate で 1 行省略（title に全文）
        assertThat(read("static/js/modules/management-reports.js"))
                .contains("btn btn-outline-light btn-sm flex-grow-1 text-start d-flex align-items-center gap-1")
                .contains("<span class=\"text-truncate\" style=\"min-width: 0;\">");
    }

    @Test
    void 表見出しは1行で長いセル側が折り返す_909() throws IOException {
        String css = commonCss();
        assertThat(block(css, ".table-responsive thead th")).contains("white-space: nowrap;");
        assertThat(block(css, ".table-responsive td.engineer-name-cell")).contains("max-width: 16rem;");
        assertThat(block(css, ".table-responsive td.candidate-name-cell")).contains("max-width: 14rem;");
        assertThat(block(css, ".table-responsive td.audit-uri-cell")).contains("max-width: 20rem;");
        assertThat(block(css, ".table-responsive td.account-identifier-cell")).contains("max-width: 12rem;");
        assertThat(css).containsPattern(
                "(?s)\\.table-responsive td\\.account-identifier-cell \\{[^}]*overflow-wrap: anywhere;");

        // 対象4画面の表が .table-responsive 内にあり、長いセルに最大幅クラスが付くこと
        assertThat(read("templates/engineer/list.html")).contains("table-responsive");
        assertThat(read("templates/candidate/list.html")).contains("table-responsive");
        assertThat(read("templates/audit-log/list.html")).contains("table-responsive");
        assertThat(read("templates/my/assets.html")).contains("table-responsive");
        assertThat(read("static/js/modules/engineer.js")).contains("ps-4 engineer-name-cell");
        assertThat(read("static/js/modules/candidate.js")).contains("ps-4 candidate-name-cell");
        assertThat(read("static/js/modules/audit-log.js")).contains("audit-uri-cell");
        assertThat(read("static/js/modules/my-assets.js")).contains("account-identifier-cell");
    }

    @Test
    void スマホ幅でもmb3とmb2の見出し行ボタンが折り返さない_910() throws IOException {
        String css = commonCss();
        // 資産台帳・資産棚卸し（mb-3）とポータル管理の案内行（mb-2）も
        // 見出し行の共通規則（行の折り返し＋ボタン1行）の対象であること
        assertThat(css).contains(
                ".content-area .d-flex.justify-content-between.align-items-center:is(.mb-2, .mb-3, .mb-4) {");
        assertThat(block(css,
                ".content-area .d-flex.justify-content-between.align-items-center:is(.mb-2, .mb-3, .mb-4)"
                        + " .btn:not(.text-break):not(.text-wrap)"))
                .contains("white-space: nowrap;")
                .contains("flex-shrink: 0;");
        // mb-3 は見出し側に下限幅があり、スマホ幅ではボタン群が見出しの下へ回る
        assertThat(block(css,
                ".content-area .d-flex.justify-content-between.align-items-center:is(.mb-3, .mb-4)"
                        + " > :first-child"))
                .contains("flex: 1 1 16rem;");
        // mb-2 はラベルと値の対を壊さないよう下限幅なしで縮小だけ許す
        assertThat(block(css,
                ".content-area .d-flex.justify-content-between.align-items-center.mb-2 > :first-child"))
                .contains("min-width: 0;")
                .doesNotContain("flex:");

        assertThat(read("templates/asset/list.html"))
                .contains("d-flex justify-content-between align-items-center mb-3")
                .contains("id=\"btnExportCsv\"")
                .contains("id=\"btnOpenCreateModal\"");
        assertThat(read("templates/asset/inventory.html"))
                .contains("d-flex justify-content-between align-items-center mb-3")
                .contains("id=\"btnOpenStartModal\"");
        assertThat(read("templates/portal-admin/list.html"))
                .contains("d-flex justify-content-between align-items-center mb-2")
                .contains("id=\"orgCreateButton\"");
    }
}
