package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #755 / #757 / #763 の画面契約。
 * 実ブラウザでの 390px / 1440px の実測は別途行うため、ここでは
 * 横はみ出し・見切れ・操作欠落を防ぐマークアップ/CSS/JS の土台を固定する。
 */
class Issue755To763UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    @Test
    void 資産アカウント画面は390pxでヘッダーとタブと絞込バーがページを押し広げない() throws Exception {
        String html = read("templates/asset/accounts.html");

        // #755: common.css のモバイル用ヘッダー折返しは mb-4 のクラス組み合わせが前提。
        // mb-3 のままだと当たらず、上部ボタンが縦長に潰れる。
        assertThat(html).contains("d-flex justify-content-between align-items-center mb-4");
        assertThat(html).doesNotContain("d-flex justify-content-between align-items-center mb-3");
        // ヘッダーボタン群は折返し可能で、各ボタンは1文字幅に潰れない
        assertThat(html).contains("d-flex flex-wrap gap-2");
        assertThat(html).contains("btn btn-outline-light btn-sm text-nowrap");
        assertThat(html).contains("btn btn-outline-info btn-sm text-nowrap");
        assertThat(html).contains("btn btn-primary btn-sm text-nowrap");
        // タブ列はページ幅を押し広げず、タブ列の中で横スクロールする
        assertThat(html).contains("nav nav-tabs flex-nowrap overflow-auto");
        // 絞込バーは折返し可能で、固定幅セレクトは容器幅を超えない
        assertThat(html).contains("id=\"filterSystemSelect\" style=\"width: 200px; max-width: 100%; min-width: 0;\"");
        assertThat(html).contains("id=\"filterStatusSelect\" style=\"width: 150px; max-width: 100%; min-width: 0;\"");
        // テーブル自体は従来どおり内部スクロールに収める
        assertThat(html).contains("table-responsive");
    }

    @Test
    void ダッシュボードのロールオフ表は英語でもカード内に収まる() throws Exception {
        String html = read("templates/dashboard/index.html");
        String css = read("static/css/common.css");
        String js = read("static/js/modules/dashboard.js");

        // #757: 列幅を固定して表をカード幅に収め、見出し行の nowrap を外す。
        // #810: 操作列は「Renewal Calendar」が1行に収まる34%へ再配分した
        assertThat(html).contains("rolloff-table");
        assertThat(html).contains("<col style=\"width: 25%\">", "<col style=\"width: 14%\">",
                "<col style=\"width: 34%\">");
        int table = html.indexOf("rolloff-table");
        int tbody = html.indexOf("id=\"rolloff-table-body\"");
        assertThat(table).isGreaterThanOrEqualTo(0);
        assertThat(tbody).isGreaterThan(table);
        assertThat(html.substring(table, tbody)).doesNotContain("text-nowrap");

        assertThat(css).containsPattern("(?s)\\.rolloff-table\\s*\\{[^}]*table-layout:\\s*fixed");
        assertThat(css).containsPattern("(?s)\\.rolloff-table th,\\s*\\.rolloff-table td\\s*\\{[^}]*overflow-wrap:\\s*anywhere");
        // #810: ボタンは1行のままにし、狭いカード幅では表の最小幅＋内部スクロールで収める
        // （#757 の折り返し方式は単語途中改行の縦長カプセルになったため廃止）
        assertThat(css).containsPattern(
                "(?s)\\.table-responsive \\.rolloff-table \\.btn\\s*\\{[^}]*white-space:\\s*nowrap");
        assertThat(css).containsPattern(
                "(?s)@media \\(max-width: 1399\\.98px\\) \\{\\s*\\.rolloff-table \\{\\s*min-width: 560px;");

        // 「Renewal Calendar」ボタンは途中改行させず、長い名前はセル内で折る
        assertThat(js).contains("btn btn-sm btn-outline-info text-nowrap rounded-pill");
        assertThat(js).doesNotContain("btn btn-sm btn-outline-info text-wrap rounded-pill");
    }

    @Test
    void 勤怠管理は承認済にも差戻しボタンを出す() throws Exception {
        String js = read("static/js/modules/attendance-management.js");

        // #763: 再オープン承認後は「承認済」になるため、差戻しが提出済だけだと
        // 要員が再編集できる状態へ画面から戻せない。API は承認済からの差戻しを受ける。
        assertThat(js).contains("canApprove && row.status === '承認済'");
        assertThat(js).contains("/reject?month=");
        // 承認は提出済のみ、締めは承認済のみ（従来どおり）
        assertThat(js).contains("canApprove && row.status === '提出済'");
        assertThat(js).contains("canClose && row.status === '承認済'");
    }
}
