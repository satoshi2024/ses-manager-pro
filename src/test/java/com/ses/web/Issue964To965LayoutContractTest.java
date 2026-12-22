package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #964・#965 と、#947・#948 の残りの画面レイアウトの約束を固定する。 */
class Issue964To965LayoutContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    /** モーダル表示中のトーストは操作ボタンの上へ逃がし、閉じたら元の位置へ戻す（#964）。 */
    @Test
    void toastAvoidsModalButtons() throws IOException {
        String js = read("static/js/common.js");
        assertThat(js)
                .contains("modalButtons: function()")
                .contains("'.modal-footer .btn'")
                .contains("['shown.bs.modal', 'hidden.bs.modal']");
    }

    /** 操作ボタンの多い表は、PC 幅で操作列を右端に残す（#965）。 */
    @Test
    void actionColumnStaysVisibleOnDesktop() throws IOException {
        assertThat(read("static/css/common.css"))
                .contains(".table-sticky-actions > :not(caption) > tr > :last-child:not([colspan]) {");
        for (String template : new String[] {"asset/list.html", "work-calendar/list.html", "contract/detail.html",
                "my-expenses/index.html", "my/certification-learning-skill-gap.html"}) {
            assertThat(read("templates/" + template)).as(template).contains("table-sticky-actions");
        }
    }

    /** 操作列の下に列が隠れている間は、境目に影と矢印を疑似要素で出す（#967）。 */
    @Test
    void pinnedActionColumnShowsHiddenColumnsHint() throws IOException {
        String css = read("static/css/common.css");
        assertThat(css)
                .contains(".can-scroll-right .table-sticky-actions > :not(caption) > tr"
                        + " > :last-child:not([colspan])::before {")
                .contains(".can-scroll-right .table-sticky-actions > thead > tr > :last-child:not([colspan])::before {")
                .doesNotContain("box-shadow: -6px 0 6px -4px");
    }

    /** 経費申請は 1199.98px 以下の画面でカードにし、領収書のアイコンボタンには名前を付ける（#968）。 */
    @Test
    void myExpensesKeepsStatusVisibleOnTablet() throws IOException {
        assertThat(read("templates/my-expenses/index.html"))
                .contains("screen and (max-width: 1199.98px)")
                .contains(".my-expenses-table td:last-child, .my-expenses-table td[colspan] { grid-column: 1 / -1; }");
        assertThat(read("static/js/modules/my-expenses.js"))
                .contains("aria-label=\"${SES.escapeHtml(SES.i18n.t('my.expense.receipt.attach'")
                .contains("aria-label=\"${SES.escapeHtml(SES.i18n.t('my.expense.receipt.download'");
    }

    /** 経費申請の操作は1段、フォロー履歴の日付は途中で折り返さない（#947）。 */
    @Test
    void actionsAndDatesDoNotWrap() throws IOException {
        assertThat(read("static/css/common.css")).containsPattern(
                "\\.my-expenses-table \\.my-expense-actions \\{\\s+white-space: nowrap;");
        assertThat(read("static/js/modules/engineer-detail.js"))
                .contains("<span class=\"text-white small text-nowrap\">${SES.escapeHtml(fu.followupDate");
    }

    /** 稼働カレンダーの横軸は、軸の幅から年月の数を決める（#948）。 */
    @Test
    void availabilityAxisThinsLabelsByWidth() throws IOException {
        assertThat(read("static/js/modules/availability-calendar.js"))
                .contains("afterBuildTicks: function(axis)")
                .contains("axis.width / 72");
    }

    private static String read(String path) throws IOException {
        return Files.readString(RESOURCES.resolve(path), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
