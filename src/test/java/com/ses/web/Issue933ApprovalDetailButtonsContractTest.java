package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #933: 承認申請詳細の操作ボタン配置の守衛。
 *
 * <ul>
 *   <li>理由のコメント欄がボタンの上にある（書いてから押す流れ。PC・スマホ共通）</li>
 *   <li>承認は塗りつぶし（btn-success）で主操作と分かり、並びは規約 O1
 *       （補助が左・主操作が一番右）どおり却下・差戻し・取下げ → 再申請 → 承認</li>
 *   <li>スマホ幅では縦並び・高さ44px以上・全幅で、承認が先頭、却下は末尾＋上余白で離れる</li>
 *   <li>承認／却下／差戻し処理と差戻し理由の必須コメント検証は従来どおり</li>
 * </ul>
 *
 * <p>実際の描画寸法はブラウザ検証が必要なため、ここではテンプレート／JS／CSS 上の
 * 順序・クラス・寸法指定という土台の契約だけを固定する。</p>
 */
class Issue933ApprovalDetailButtonsContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    private static void assertBefore(String content, String a, String b) {
        int ia = content.indexOf(a);
        int ib = content.indexOf(b);
        assertThat(ia).as("存在すること: %s", a).isGreaterThanOrEqualTo(0);
        assertThat(ib).as("存在すること: %s", b).isGreaterThanOrEqualTo(0);
        assertThat(ia).as("%s が %s より前にあること", a, b).isLessThan(ib);
    }

    @Test
    void コメント欄がボタンの上にある_933() throws IOException {
        String html = read("templates/approval/detail.html");
        assertBefore(html, "id=\"approvalComment\"", "id=\"approvalActions\"");
        assertThat(html).contains("class=\"approval-actions d-flex flex-wrap gap-3 mt-3\"");
    }

    @Test
    void 承認は塗りつぶしで補助が左で主操作が右_933() throws IOException {
        String js = read("static/js/modules/approval.js");
        String render = js.substring(js.indexOf("function renderApprovalActions"),
                js.indexOf("function approvalActionButton"));
        // 却下・差戻し・取下げ（補助）→ 再申請 → 承認（主操作・一番右）
        assertBefore(render, "approvalActionButton('reject', 'btn-outline-danger'",
                "approvalActionButton('return', 'btn-outline-warning'");
        assertBefore(render, "approvalActionButton('return', 'btn-outline-warning'",
                "approvalActionButton('withdraw', 'btn-outline-secondary'");
        assertBefore(render, "approvalActionButton('withdraw', 'btn-outline-secondary'",
                "approvalActionButton('resubmit', 'btn-primary'");
        assertBefore(render, "approvalActionButton('resubmit', 'btn-primary'",
                "approvalActionButton('approve', 'btn-success'");
        assertThat(js).doesNotContain("btn-outline-success");
        // 高さ35pxだった btn-sm を外す（スマホでは CSS で44px以上にする）
        String button = js.substring(js.indexOf("function approvalActionButton"),
                js.indexOf("async function submitApprovalAction"));
        assertThat(button).contains("class=\"btn ' + style + ' text-nowrap\"")
                .doesNotContain("btn-sm");
    }

    @Test
    void スマホでは縦並び44pxで却下を承認から離す_933() throws IOException {
        String css = read("static/css/common.css");
        String block = css.substring(css.indexOf("承認申請詳細の操作ボタン（#933）"),
                css.indexOf("ヘッダー右上: アイコン間"));
        // PC幅: 主操作を margin-left:auto で一番右へ離す（O1）
        assertThat(block).contains("@media (min-width: 769px)",
                ".approval-actions [data-action=\"approve\"]",
                "margin-left: auto;");
        // スマホ幅: 縦並び・全幅・高さ44px以上、承認が先頭、却下は末尾＋上余白
        assertThat(block).contains("@media (max-width: 768px)",
                "flex-direction: column;",
                ".approval-actions .btn",
                "width: 100%;",
                "min-height: 44px;",
                ".approval-actions [data-action=\"approve\"]",
                "order: -2;",
                ".approval-actions [data-action=\"reject\"]",
                "order: 2;",
                "margin-top: 1rem;");
    }

    @Test
    void 処理と必須コメント検証は従来どおり_933() throws IOException {
        String js = read("static/js/modules/approval.js");
        assertThat(js).contains(
                "if (action === 'return' && !($('#approvalComment').val() || '').trim())",
                "error.approval.returnCommentRequired",
                "$('#approvalComment').focus();",
                "submitApprovalAction($(this).data('action'), data)",
                "SES.api.post('/api/approval/requests/' + encodeURIComponent(data.id) + '/' + action, body)");
    }
}
