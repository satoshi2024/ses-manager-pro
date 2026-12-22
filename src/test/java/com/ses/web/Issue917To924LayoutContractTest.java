package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #917・#918・#922・#924: D3（1024px）・T1（820px）・M1（390px）で起きる
 * 入力欄の値切れ／長文による表の横伸び／横スクロールの手掛かり不足／
 * 絞り込みカードの占有の守衛。
 *
 * <p>共通CSS（common.css）と共通JS（common.js・portal.js）が全画面に効く
 * 形で直すため、ここではCSSの実値・JSの組み立て・対象画面のマークアップで
 * 土台の契約を固定する。実際の表示幅・スクロール位置はブラウザ検証が必要。</p>
 */
class Issue917To924LayoutContractTest {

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
    void 月日付時刻入力は値が収まる最小幅を持ち列ごと折り返す_917() throws IOException {
        String css = commonCss();

        // 入力欄自体の最小幅（英語表示の月名＋年＋アイコンで切れない目安）
        assertThat(css).contains("input[type=\"month\"],\ninput[data-ses-picker-type=\"month\"] {\n    min-width: 150px;");
        assertThat(css).contains("input[type=\"date\"],\ninput[data-ses-picker-type=\"date\"] {\n    min-width: 140px;");
        assertThat(css).contains("input[type=\"time\"],\ninput[data-ses-picker-type=\"time\"] {\n    min-width: 101px;");
        assertThat(css).contains("input[type=\"datetime-local\"],\ninput[data-ses-picker-type=\"datetime-local\"] {\n    min-width: 190px;");

        // 列側にも「入力幅＋ガター」の最小幅を持たせ、割合より狭い幅では
        // 列ごと次の行へ回り込む（入力欄だけが列からはみ出して重ならない）。
        // 100% で頭打ちにしてスマホ幅で画面外へ出さない。
        assertThat(block(css, ".row > [class*=\"col-\"]:has(> input[type=\"month\"], > input[data-ses-picker-type=\"month\"])"))
                .contains("--ses-date-input-min: 150px;");
        assertThat(block(css, ".row > [class*=\"col-\"]:has(> input[type=\"date\"], > input[data-ses-picker-type=\"date\"])"))
                .contains("--ses-date-input-min: 140px;");
        assertThat(block(css, ".row > [class*=\"col-\"]:has(> input[type=\"time\"], > input[data-ses-picker-type=\"time\"])"))
                .contains("--ses-date-input-min: 101px;");
        assertThat(css).contains(
                ".row > [class*=\"col-\"]:has(> input[type=\"month\"], > input[type=\"date\"], "
                        + "> input[type=\"time\"], > input[type=\"datetime-local\"], "
                        + "> input[data-ses-picker-type=\"month\"], > input[data-ses-picker-type=\"date\"], "
                        + "> input[data-ses-picker-type=\"time\"], > input[data-ses-picker-type=\"datetime-local\"]) {\n"
                        + "    min-width: min(calc(var(--ses-date-input-min) + var(--bs-gutter-x, 1.5rem)), 100%);");

        // input-group の2入力（ライフサイクルの基準日範囲）は列側で2入力分を確保する
        assertThat(block(css,
                ".row > [class*=\"col-\"]:has(> .input-group > :is(input[type=\"date\"], input[data-ses-picker-type=\"date\"]) ~ :is(input[type=\"date\"], input[data-ses-picker-type=\"date\"]))"))
                .contains("min-width: min(calc(140px * 2 + 2.5rem + var(--bs-gutter-x, 1.5rem)), 100%);");

        // flex ツールバー直置きの入力は折り返して回り込める
        assertThat(css).contains(
                ".content-area .d-flex:has(> input[type=\"month\"], > input[type=\"date\"], "
                        + "> input[type=\"time\"], > input[type=\"datetime-local\"], "
                        + "> input[data-ses-picker-type=\"month\"], > input[data-ses-picker-type=\"date\"], "
                        + "> input[data-ses-picker-type=\"time\"], > input[data-ses-picker-type=\"datetime-local\"]) {\n"
                        + "    flex-wrap: wrap;");

        // 日付範囲（#905）の「列の中で縮める」規則は詳細度で勝ち、従来どおり効く
        assertThat(block(css, ".mobile-date-range > :is(input[type=\"date\"], input[data-ses-picker-type=\"date\"])"))
                .contains("min-width: min(140px, 100%);");

        // ポータルは common.css を読まないため、最小幅の複製が同期されている
        String portalCss = read("static/portal/css/portal.css");
        assertThat(portalCss).contains("input[type=\"month\"],\ninput[data-ses-picker-type=\"month\"] {\n    min-width: 150px;");
        assertThat(portalCss).contains("input[type=\"date\"],\ninput[data-ses-picker-type=\"date\"] {\n    min-width: 140px;");
        assertThat(portalCss).contains("input[type=\"time\"],\ninput[data-ses-picker-type=\"time\"] {\n    min-width: 101px;");

        // 指摘画面の入力欄が列の直下（共通規則の対象）にあること
        assertThat(read("templates/acceptance/list.html"))
                .contains("<div class=\"col-md-2\">")
                .contains("type=\"month\" id=\"acceptanceWorkMonth\"");
        assertThat(read("templates/invoice/list.html"))
                .contains("type=\"month\" id=\"billingMonth\"")
                .contains("type=\"month\" id=\"bpWorkMonth\"");
        assertThat(read("templates/management-accounting/index.html"))
                .contains("id=\"accountingMonth\" type=\"month\"");
        assertThat(read("templates/lifecycle/list.html"))
                .contains("id=\"filterFromDate\"")
                .contains("id=\"filterToDate\"");
        assertThat(read("templates/certification-learning-skill-gap/list.html"))
                .contains("id=\"cert-gap-asof\"")
                .contains("type=\"date\"");
        assertThat(read("templates/contract/detail.html"))
                .contains("type=\"time\" id=\"cpp-workStartTime\"")
                .contains("type=\"time\" id=\"cpp-breakEndTime\"");
        // 同型横扫: 受注日・稼働カレンダー・営業成績の絞り込み入力も列直下
        assertThat(read("templates/sales-order/list.html"))
                .contains("type=\"date\" id=\"salesOrderDateFrom\"");
        assertThat(read("templates/analytics/availability-calendar.html"))
                .contains("type=\"month\" class=\"form-control bg-dark text-white border-secondary\" id=\"fromMonth\"");
        assertThat(read("templates/sales-performance/list.html"))
                .contains("type=\"month\" id=\"monthFilter\"");
    }

    @Test
    void ToDoの長文説明で表が横に伸びない_918() throws IOException {
        String css = commonCss();

        // 件名・説明の列は最大幅＋どこでも折り返し。折り返しだけだと
        // 数万字の説明で今度は行が数百行に伸びるため、2行で省略する
        assertThat(block(css, ".table-responsive td.task-title-cell"))
                .contains("max-width: 28rem;")
                .contains("overflow-wrap: anywhere;");
        assertThat(css).contains(".task-title-text,\n.task-description-text {");
        assertThat(block(css, ".task-description-text"))
                .contains("-webkit-line-clamp: 2;")
                .contains("overflow-wrap: anywhere;");

        // 同型の通知本文も列最大幅＋3行省略で塞ぐ
        assertThat(block(css, ".table-responsive td.notification-message-cell"))
                .contains("max-width: 32rem;")
                .contains("overflow-wrap: anywhere;");
        assertThat(block(css, ".notification-message-text"))
                .contains("-webkit-line-clamp: 3;")
                .contains("overflow-wrap: anywhere;");

        // JS生成HTMLは省略用クラスを付け、全文は title 属性に残す。
        // エスケープ（SES.escapeHtml）は従来どおり全箇所で維持する
        String js = read("static/js/modules/todo.js");
        assertThat(js).contains("class=\"fw-bold text-light task-title-text\" "
                + "title=\"${SES.escapeHtml(t.title || '')}\">${SES.escapeHtml(t.title)}");
        assertThat(js).contains("class=\"small text-muted task-description-text\" "
                + "title=\"${SES.escapeHtml(t.description)}\">${SES.escapeHtml(t.description)}");
        assertThat(js).contains("<td class=\"notification-message-cell\">")
                .contains("class=\"notification-message-text\" "
                        + "title=\"${SES.escapeHtml(item.message || '')}\"");

        // スマホのカード表示でも件名・説明は全幅に積み、横へ伸びない
        assertThat(read("templates/todo/list.html"))
                .contains(".task-table td.task-title-cell { display: block; text-align: left; }");
    }

    @Test
    void 横スクロールできる表とタブにだけ影と矢印の手掛かりが出る_922() throws IOException {
        String css = commonCss();
        String js = read("static/js/common.js");

        // 共通JSが全 .table-responsive（とスマホで横スクロールする nav-tabs）を
        // ラッパーで包み、スクロール可能な方向にだけクラスを付ける。
        // 収まっている表・スクロールし切った方向では手掛かりを出さない
        assertThat(js).contains("tableScrollHint: {")
                .contains("wrap.className = 'table-scroll-wrap';")
                .contains("wrap.classList.toggle('can-scroll-right', "
                        + "maxScroll > 1 && el.scrollLeft < maxScroll - 1);")
                .contains("wrap.classList.toggle('can-scroll-left', el.scrollLeft > 1);")
                .contains("selector: '.table-responsive, .content-area .nav-tabs, .crm-kanban, .gantt-container'")
                .contains("root.querySelectorAll(this.selector)")
                // 枠で包む前の横位置を保つ（ガントの初期位置）
                .contains("if (scrollLeft) el.scrollLeft = scrollLeft;")
                .contains("SES.tableScrollHint.init();");
        // 非同期描画・モーダル内生成の表にも付くよう幅変化とDOM追加を監視する
        assertThat(js).contains("new ResizeObserver(update)")
                .contains("new MutationObserver(function(mutations)");
        // 枠の中で表だけ差し替わったら新しい表を観測し直し、
        // スクロール処理は rAF で1フレームに1回へまとめる
        assertThat(js).contains("host._sesScrollHintObserve()")
                .contains("el._sesScrollHintObserve = function()")
                .contains("observer.disconnect();")
                .contains("const table = el.querySelector('table');")
                .contains("rafPending");

        // 影・矢印は疑似要素でクリック透過、ドロップダウンより下。
        // 色は文字色ベースでダークテーマにも追随し、印刷では出さない
        assertThat(block(css, ".table-scroll-wrap::before,\n.table-scroll-wrap::after")
                        .replace(".table-scroll-wrap::before,\n", ""))
                .contains("pointer-events: none;")
                .contains("opacity: 0;")
                .contains("z-index: 3;");
        assertThat(css).contains("color-mix(in srgb, var(--text-primary) 22%, transparent)")
                .contains(".table-scroll-wrap.can-scroll-left::before,\n"
                        + ".table-scroll-wrap.can-scroll-right::after {\n    opacity: 1;");
        int printStart = css.indexOf("@media print");
        assertThat(css.substring(printStart))
                .contains(".table-scroll-wrap::before,\n    .table-scroll-wrap::after {\n"
                        + "        display: none !important;");

        // 指摘画面が共通の .table-responsive 構造であること（個別修正でなく共通で効く前提）
        for (String list : new String[]{
                "templates/candidate/list.html",
                "templates/project/list.html",
                "templates/contract/list.html",
                "templates/quotation/list.html",
                "templates/sales-order/list.html",
                "templates/user/list.html",
                "templates/invoice/list.html",
                "templates/lifecycle/list.html",
                "templates/expenses/index.html"}) {
            assertThat(read(list)).as(list).contains("table-responsive");
        }

        // 顧客ポータル（と同型のBPポータル）のタブ列にも同じ手掛かりを付ける
        String portalJs = read("static/portal/js/portal.js");
        assertThat(portalJs).contains("function initPortalTabScrollHint()")
                .contains("wrap.className = 'portal-tabs-wrap';")
                .contains("wrap.classList.toggle('can-scroll-right', "
                        + "maxScroll > 1 && tabs.scrollLeft < maxScroll - 1);");
        // 顧客・BP両ページの初期化から呼ばれる
        assertThat(portalJs.split("initPortalTabScrollHint\\(\\);", -1)).hasSize(3);
        String portalCss = read("static/portal/css/portal.css");
        assertThat(portalCss).contains(".portal-tabs-wrap.can-scroll-left::before,\n"
                + ".portal-tabs-wrap.can-scroll-right::after {\n    opacity: 1;");
        assertThat(read("templates/portal/customer/index.html"))
                .contains("<nav class=\"portal-tabs\"");
        assertThat(read("templates/portal/bp/index.html"))
                .contains("<nav class=\"portal-tabs\"");
    }

    @Test
    void 絞り込みは畳むと見出し1行だけ開くと欄2列で一覧が画面内に出る_924() throws IOException {
        String css = commonCss();
        String js = read("static/js/common.js");

        // JSが「検索条件＋保存ビュー」の前置き行と、フォームだけの本体を分類する。
        // データ同居画面（本体にフォーム以外の要素がある）は form-only にならない
        assertThat(js).contains("el.classList.add('filter-aux');")
                .contains("body.classList.add('filter-card-body-form-only');")
                .contains("if (formIndex === siblings.length - 1)");
        // フォームが本体の直接子でない画面（請求・支払のタブ内）でも
        // 前置きと祖先の余白を畳み、空の帯を残さない
        assertThat(js).contains("body.classList.add('filter-card-body-nested-form');")
                .contains("parent.classList.add('filter-form-ancestor');");
        assertThat(block(css,
                ".filter-card[data-filter-collapsed=\"true\"] > .filter-card-body-nested-form"))
                .contains("padding-top: 0.25rem;");
        assertThat(block(css,
                ".filter-card[data-filter-collapsed=\"true\"] .filter-form-ancestor"))
                .contains("margin-bottom: 0 !important;");

        // 畳んだ状態: フォームと前置き行を隠し、フォームだけの本体は余白ごと消す。
        // 見出し1行＋件数バッジ（トグル）だけが残る
        assertThat(block(css, ".filter-card[data-filter-collapsed=\"true\"] .filter-aux"))
                .contains("display: none;");
        assertThat(block(css,
                ".filter-card[data-filter-collapsed=\"true\"] > .filter-card-body-form-only"))
                .contains("display: none;");
        // データ同居画面の本体は隠さない（#404 の従来規則も維持）
        assertThat(block(css, ".filter-card[data-filter-collapsed=\"true\"] #searchForm"))
                .contains("display: none;");
        assertThat(css).doesNotContain(
                ".filter-card[data-filter-collapsed=\"true\"] > .card-body {");

        // 開いた状態: 重複する小見出しを消し、欄を2列化して一覧の先頭を画面内へ。
        // 日付範囲・全幅列・col-auto は従来の幅のまま
        assertThat(block(css, ".filter-card .card-subtitle"))
                .contains("display: none;");
        assertThat(css).contains(
                ".filter-card :is(#searchForm, #searchForm .row) > [class*=\"col-\"] {\n"
                        + "        flex: 0 0 auto;\n        width: 50%;");
        assertThat(css).contains(":has(.mobile-date-range)")
                .contains(":has(> .input-group > :is(input[type=\"date\"], input[data-ses-picker-type=\"date\"]) ~ :is(input[type=\"date\"], input[data-ses-picker-type=\"date\"]))");
        assertThat(block(css, ".filter-card :is(#searchForm, #searchForm .row) > .col-auto"))
                .contains("width: auto;");

        // 上記はスマホ幅（max-width: 768px）の中だけにあり、広い画面は従来どおり
        int mobileStart = css.indexOf("@media (max-width: 768px)");
        assertThat(mobileStart).isGreaterThanOrEqualTo(0);
        assertThat(css.indexOf(".filter-card-body-form-only")).isGreaterThan(mobileStart);
        assertThat(css.indexOf("width: 50%;", mobileStart)).isGreaterThan(mobileStart);

        // 指摘画面の構造: 要員一覧は前置き行（検索条件＋保存ビュー）＋フォーム、
        // マイ経費はフォームだけ、月次締めはデータ同居（form-only にならない前提）
        String engineer = read("templates/engineer/list.html");
        assertThat(engineer.indexOf("id=\"saved-view-container\""))
                .isLessThan(engineer.indexOf("id=\"searchForm\""));
        assertThat(engineer).contains("class=\"card-subtitle text-muted small\"");
        assertThat(read("templates/my-expenses/index.html"))
                .contains("<form id=\"searchForm\" class=\"row g-3 align-items-end\">");
        String closing = read("templates/monthly-closing/list.html");
        assertThat(closing.indexOf("id=\"searchForm\""))
                .isLessThan(closing.indexOf("id=\"closingCards\""));
    }
}
