package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #788・#799〜#810 のレスポンシブ崩れの画面固有部分の守衛。
 * 共通CSS（列数連動min-width・バッジnowrap）は
 * {@link Issue811ResponsiveTableCssContractTest} が検証し、ここでは
 * 共通修正だけでは足りない画面の最小追加（列最小幅・nowrap・flex制御）を検証する。
 */
class Issue788To810ResponsiveContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    /** style="min-width: Npx" の数値を取り出す。 */
    private static int minWidthPx(String html, String context) {
        Matcher matcher = Pattern.compile(Pattern.quote(context) + "[^>]*min-width: (\\d+)px").matcher(html);
        assertThat(matcher.find()).as(context).isTrue();
        return Integer.parseInt(matcher.group(1));
    }

    @Test
    void コンプライアンス該当リスク列は警告文が読める最小幅を持つ() throws IOException {
        // #788: 5列ティア（640px）に加え、該当リスク列自体に280px以上を確保する
        String html = read("templates/compliance/list.html");
        assertThat(minWidthPx(html, "<th style=")).isGreaterThanOrEqualTo(280);
        String js = read("static/js/modules/compliance.js");
        // 警告文バッジとステータスバッジは狭ければ縦に折り返せる
        assertThat(js).contains("d-flex flex-wrap align-items-center gap-1 mb-1");
        assertThat(js).contains("<td class=\"text-nowrap\">${contractCell}</td>");
    }

    @Test
    void 版を作成ボタンは長いテンプレート名でも圧縮されない() throws IOException {
        // #799: 左ボタンは min-width:0 で縮み、右ボタンは flex-shrink:0 + nowrap
        // #908: 長いテンプレート名は折り返さず text-truncate で1行省略し、全文は title に出す
        String js = read("static/js/modules/management-reports.js");
        assertThat(js).contains("d-flex align-items-start gap-2 mb-2")
                .contains("btn btn-outline-light btn-sm flex-grow-1 text-start d-flex align-items-center gap-1\" style=\"min-width: 0;\"")
                .contains("title=\"${SES.escapeHtml(fullLabel)}\"")
                .contains("<span class=\"text-truncate\" style=\"min-width: 0;\">${SES.escapeHtml(t.templateName)}</span>")
                .contains("btn btn-outline-info btn-sm flex-shrink-0 text-nowrap");
    }

    @Test
    void プライバシー保全一覧の対象と理由コード列に下限がある() throws IOException {
        // #800: 9列ティア（1080px）に加えた列下限
        String html = read("templates/privacy/holds.html");
        assertThat(minWidthPx(html, "<th style=")).isGreaterThanOrEqualTo(150);
        assertThat(html).contains("min-width: 180px").contains("min-width: 150px");
        assertThat(read("static/js/modules/privacy-holds.js"))
                .contains("'<td class=\"text-nowrap\">' + esc(t('privacyHold.target.'");
    }

    @Test
    void 資格ギャップ画面は途中改行を強制せず下部表とフィルタ幅を確保する() throws IOException {
        // #801
        String html = read("templates/certification-learning-skill-gap/list.html");
        assertThat(html).doesNotContain("word-break: break-word")
                .contains(".cert-gap-catalog-table { min-width: 680px; }")
                .contains(".cert-gap-catalog-table .btn { white-space: nowrap; }")
                .contains("col-12 col-sm-6 col-md-4 col-xl-3");
        // 下部2表とも catalog クラスを持つ（列数は従来どおり5列・6列）
        assertThat(html.split("cert-gap-catalog-table", -1)).hasSizeGreaterThanOrEqualTo(3);
        String js = read("static/js/modules/certification-learning-skill-gap.js");
        // #941: 金額列は見出し含め右寄せ＋等幅数字（途中改行しない点は従来どおり）
        assertThat(js).contains("<td class=\"text-nowrap\">' + esc(expiryLabel(item))")
                .contains("<td class=\"text-end tabular-nums text-nowrap\">' + esc(item.costJpy == null");
    }

    @Test
    void バッジ列は途中改行しない() throws IOException {
        // #802・#803・#804（バッジ自体の nowrap は共通CSS）
        assertThat(read("static/js/modules/user.js"))
                .contains("<td class=\"text-nowrap\"><span class=\"status-badge status-primary\">")
                .contains("<td class=\"text-nowrap\">${SES.escapeHtml(user.realName");
        assertThat(read("static/js/modules/bp-company.js"))
                .contains("<td class=\"text-nowrap\"><span class=\"status-badge status-secondary\">")
                .contains("<td class=\"text-nowrap\">${complianceLabel}</td>")
                .contains("<td class=\"text-nowrap\">${statusBadge}</td>");
        assertThat(read("static/js/modules/email-template.js"))
                .contains("<td class=\"py-3 text-nowrap\"><span class=\"status-badge ${typeBadge}\">");
    }

    @Test
    void 外部アカウント参照一覧のシステム列はPC幅でも潰れない() throws IOException {
        // #805: スマホは11列ティア（1320px）、PCは列最小幅で確保
        String js = read("static/js/modules/asset-accounts.js");
        assertThat(minWidthPx(js, "<td style=")).isGreaterThanOrEqualTo(140);
        assertThat(js).contains("min-width: 150px").contains("<td class=\"text-nowrap\">${statusBadge}</td>");
    }

    @Test
    void 候補日は日付単位で折り返す() throws IOException {
        // #806・#808: 日付ごとに nowrap span で包む
        for (String file : new String[]{
                "static/js/modules/one-on-one-management.js",
                "static/js/modules/my-one-on-ones.js"}) {
            String js = read(file);
            assertThat(js).as(file)
                    .contains("candidateDates || []).map(d => `<span class=\"text-nowrap\">")
                    .contains("min-width: 120px");
        }
        // #808: 相手・確定日程・状態も途中改行しない
        assertThat(read("static/js/modules/my-one-on-ones.js"))
                .contains("<td class=\"text-nowrap\">${SES.escapeHtml(r.counterpartName")
                .contains("<td class=\"text-nowrap\">${SES.escapeHtml(r.scheduledAt")
                .contains("<td class=\"text-nowrap\">${SES.escapeHtml(oneOnOneStatusLabel(r.status))}</td>");
    }

    @Test
    void 休暇申請一覧は日付と状態を途中改行せず理由列に最小幅を持つ() throws IOException {
        // #807: 8列ティア（840px）に加えた列制御。却下理由コメントは折り返せるまま
        String js = read("static/js/modules/leave-my.js");
        assertThat(js).contains("<td class=\"text-nowrap\">${esc(row.startDate)}</td>")
                .contains("<td style=\"min-width: 10rem;\">${esc(row.reason")
                .contains("<span class=\"text-nowrap\">${esc(status)}</span>")
                .contains("status-badge status-danger text-nowrap")
                .contains("${approvalCommentHtml(row)}");
    }

    @Test
    void エラー画面のボタンは単語途中で改行されない() throws IOException {
        // #809
        String html = read("templates/error.html");
        assertThat(html).contains("d-flex flex-wrap justify-content-center gap-2")
                .contains("@media (max-width: 576px)")
                .contains(".error-card { padding: 2rem 1.25rem; }");
        // #935: ポータル／社内×ログイン中／未ログインの導線すべて nowrap
        // （ポータル2＋社内ダッシュボード2＋戻る1＋ログイン2＝7ボタン）
        assertThat(html.split("text-nowrap", -1)).hasSize(8);
    }
}
