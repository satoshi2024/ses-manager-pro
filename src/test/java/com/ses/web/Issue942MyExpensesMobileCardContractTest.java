package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #942: マイ経費（/my/expenses）のスマホ幅（M1 390 / M2 360）で表が 840px 幅になり、
 * ステータス・操作列（申請する・編集・削除・詳細・再申請・取下げ・領収書）が
 * 画面の右外にあって横スクロールしないと押せなかった問題の守衛。
 *
 * <p>ToDo一覧のカード化（#436）と同じ data-label 方式で、スマホ幅では1件を
 * カード（ラベル＋値の行、操作ボタンは折り返して右寄せ）にする。広い幅では
 * 従来の表のまま、先頭列（経費番号）固定（#931）と横スクロールの手掛かり
 * （#922、共通JSが自動付与）で横スクロール時も行が分かるようにする。
 * ボタンの生成条件・data-action・ハンドラは変えない。実際の表示幅での
 * 見え方はブラウザ検証が必要。</p>
 */
class Issue942MyExpensesMobileCardContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    /** テンプレート内のスマホ幅メディアブロックを取り出す。 */
    private static String mobileBlock(String html) {
        int start = html.indexOf("@media (max-width: 767.98px), screen and (max-width: 1199.98px)");
        assertThat(start).as("スマホ幅のカード化ブロックが存在すること").isGreaterThanOrEqualTo(0);
        int end = html.indexOf("</style>", start);
        return html.substring(start, end);
    }

    @Test
    void スマホ幅ではカード化され操作が画面内に収まる_942() throws IOException {
        String html = read("templates/my-expenses/index.html");
        String mobile = mobileBlock(html);

        // 共通CSSの「7列以上の表は min-width: 840px」を詳細度で打ち消し画面幅に収める
        assertThat(mobile).contains(".table-responsive > table.table.my-expenses-table { min-width: 0; }");
        // 見出し行は隠し、各セルの data-label を見出しの代わりに出す
        assertThat(mobile)
                .contains(".my-expenses-table thead { display: none; }")
                .contains("content: attr(data-label);")
                .contains(".my-expenses-table td:not([colspan])::before");
        // セルはラベル左・値右の行として積む（ps-4/pe-4 の !important にもそろえる）
        assertThat(mobile)
                .contains("display: flex; align-items: center; justify-content: space-between;")
                .contains("padding: 0.35rem 1rem !important;");
        // 空状態の colspan セルはラベルなしで中央寄せのまま
        assertThat(mobile).contains(".my-expenses-table td[colspan] { display: block; text-align: center; }");
        // 領収書・操作ボタンは折り返して右寄せ（長い翻訳でも画面外に出ない）
        assertThat(mobile)
                .contains(".my-expense-receipt, .my-expense-actions {")
                .contains("display: flex; flex-wrap: wrap; justify-content: flex-end;");
        // カード化した幅では先頭列固定（#931）の背景・影を消す
        assertThat(mobile)
                .contains("position: static !important;")
                .contains("background-color: transparent !important;")
                .contains("box-shadow: none !important;");
    }

    @Test
    void 広い幅では従来の表と先頭列固定を保つ_942() throws IOException {
        String html = read("templates/my-expenses/index.html");

        // デスクトップの最小幅・列構成は従来どおり（#581 の契約も維持）
        assertThat(html).contains(".my-expenses-table { min-width: 720px; }");
        assertThat(html).contains("id=\"expense-table-body\"");
        // 横スクロール時は経費番号が左に残る（#931）。手掛かり（#922）は
        // 共通JSが .table-responsive へ自動で付けるため画面側の追加は不要
        assertThat(html).contains("align-middle my-expenses-table table-sticky-first-col");
        assertThat(html).contains("<div class=\"table-responsive\">");
    }

    @Test
    void 行の各セルにラベルが付き操作条件は変わらない_942() throws IOException {
        String js = read("static/js/modules/my-expenses.js");

        // 7列すべてに、見出しと同じ i18n キーの data-label が付く
        assertThat(js.split("data-label=", -1).length - 1).isEqualTo(7);
        assertThat(js)
                .contains("SES.i18n.t('my.expense.no', '経費番号')")
                .contains("SES.i18n.t('my.expense.date', '発生日')")
                .contains("SES.i18n.t('my.expense.category', '科目')")
                .contains("SES.i18n.t('my.expense.amount', '金額(円)')")
                .contains("SES.i18n.t('my.expense.receipt', '領収書')")
                .contains("SES.i18n.t('common.status', '状態')")
                .contains("SES.i18n.t('common.actions', '操作')");
        // ボタン群の折り返し用ラッパー（生成条件・data-action は従来どおり）
        assertThat(js)
                .contains("<div class=\"my-expense-receipt\">${receiptCell}</div>")
                .contains("<div class=\"my-expense-actions\">${actionCellHtml(row)}</div>")
                .contains("data-action=\"submit\"")
                .contains("data-action=\"edit\"")
                .contains("data-action=\"delete\"")
                .contains("data-action=\"detail\"")
                .contains("data-action=\"resubmit\"")
                .contains("data-action=\"withdraw\"")
                .contains("data-action=\"receipt\"");
        // 状態別の出し分け（下書きの申請・差戻しの再申請・申請中の取下げ）も不変
        assertThat(js)
                .contains("if (row.status === '下書き')")
                .contains("row.approvalStatus === 'returned' || row.approvalStatus === 'conflict'")
                .contains("else if (row.status === '申請中' && !row.learningPlanManaged)");
    }
}
