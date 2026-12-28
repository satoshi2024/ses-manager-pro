package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * API 4xx でエラートーストが2つ出ないことの回帰テスト（#177）。
 * 方針: 画面側（error/.fail）が直前に通知済みなら共通ハンドラは重ねず、
 * 画面が通知しなければ共通ハンドラがサーバー文言を出す（0回にしない）。
 * 同一文言の重複は表示中（3秒）は1つに抑える。SweetAlert 形式で画面側が
 * 通知していた画面は、共通ハンドラへ寄せて二重表示をなくす。
 */
class ApiErrorToastDedupeUiTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    @Test
    @DisplayName("共通ハンドラは画面通知済みなら重ねず、同一文言は表示中1つに抑える")
    void commonHandler_doesNotDuplicateScreenToast() throws Exception {
        String common = read("static/js/common.js");
        assertThat(common).contains("_lastErrorAt")
                // 抑止期間はそのトーストの delay（既定3秒、延長指定時はその長さ）
                .contains("message === this._lastErrorMessage")
                .contains("now - this._lastErrorAt < this._lastErrorDelay")
                .contains("Date.now() - (SES.toast._lastErrorAt || 0) < 500");
        // #383: 画面が dialog の中に理由を示す要求は、共通ハンドラのトーストを重ねない
        assertThat(common).contains("this.sesErrorHandledByScreen === true");
    }

    @Test
    @DisplayName("SweetAlert形式で画面側通知していた画面は共通ハンドラに寄せている")
    void swalScreens_relyOnCommonHandler() throws Exception {
        String staffing = read("static/js/modules/staffing.js");
        assertThat(staffing).doesNotContain("const msg = (xhr.responseJSON");
        String sales = read("static/js/sales-performance.js");
        assertThat(sales).doesNotContain("Swal.fire('Error', 'データの取得に失敗しました', 'error')");
    }

    /**
     * #1559: 応答を見ずに「通信エラー」を出す画面側トーストは、共通ハンドラの
     * サーバー文言と並んで二重表示になる。jQuery 経由の失敗では、応答自体が
     * 無いとき（status なし）だけ画面側で出し、HTTP応答がある失敗は共通
     * ハンドラに任せる。サーバー文言を優先する書き方（{@code message ||}・
     * 三項演算子）は同一文言の重複抑止が効くため対象外。
     * fetch／クリップボード経由は共通ハンドラを通らないので、件数を台帳で固定する。
     */
    @Test
    @DisplayName("通信エラーの無条件トーストは応答が無いときだけ出す（#1559）")
    void unconditionalNetworkToast_onlyWhenNoResponse() throws Exception {
        Map<String, Integer> fetchOrClipboardOnly = Map.of(
                "common.js", 2,
                "ai-matching.js", 1,
                "availability-calendar.js", 1,
                "contract-price-revision.js", 2,
                "lifecycle-dual.js", 1,
                "sales-order.js", 1,
                "work-record.js", 1);
        Pattern networkToast = Pattern.compile("(?i)toast\\.error\\(.*network");
        List<String> violations = new ArrayList<>();
        try (var stream = Files.walk(RESOURCES.resolve("static/js"))) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".js")).sorted().toList()) {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                int allowed = fetchOrClipboardOnly.getOrDefault(file.getFileName().toString(), 0);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (!networkToast.matcher(line).find()
                            || line.contains("||") || line.contains("responseJSON")) {
                        continue;
                    }
                    String context = String.join("\n", lines.subList(Math.max(0, i - 3), i + 1));
                    boolean guarded = context.contains("!err || !err.status")
                            || context.contains("!xhr || !xhr.status")
                            || context.contains("status === 0");
                    if (!guarded && allowed-- <= 0) {
                        violations.add(file.getFileName() + ":" + (i + 1) + " " + line.strip());
                    }
                }
            }
        }
        assertThat(violations).isEmpty();
    }

    /**
     * #1559レビュー中1: 画面側が自分の {@code complete:} を渡すと jQuery は
     * 共通の ajaxSetup complete（サーバー文言・401案内）を置き換えて呼ばない。
     * 「応答が無いときだけ画面側で出す」書き方と組み合わさると、HTTP応答がある
     * 失敗で何も表示されなくなる。後処理は返り値の {@code .always(...)} へ移す。
     */
    @Test
    @DisplayName("応答なし限定トーストの近くに自分のcompleteを持たない（#1559レビュー中1）")
    void guardedNetworkToast_hasNoOwnComplete() throws Exception {
        List<String> violations = new ArrayList<>();
        try (var stream = Files.walk(RESOURCES.resolve("static/js"))) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".js")).sorted().toList()) {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (!line.contains("!err || !err.status") && !line.contains("!xhr || !xhr.status")) {
                        continue;
                    }
                    String following = String.join("\n",
                            lines.subList(i, Math.min(lines.size(), i + 13)));
                    if (Pattern.compile("(?m)^\\s*complete\\s*:").matcher(following).find()) {
                        violations.add(file.getFileName() + ":" + (i + 1));
                    }
                }
            }
        }
        assertThat(violations).isEmpty();
    }

    private static String read(String relative) throws Exception {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }
}
