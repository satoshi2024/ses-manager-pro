package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #572: 資格・学習・スキルギャップのモバイル幅（390px）表示崩れ。 */
class CertGapIssue572MobileUiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void モバイルでCSVラベルを消さず任意列を隠して横溢れを収める() throws Exception {
        String html = read("templates/certification-learning-skill-gap/list.html");
        String js = read("static/js/modules/certification-learning-skill-gap.js");

        // CSV出力ボタンのラベル非表示ルールが無いこと
        assertThat(html).doesNotContain(".cert-gap-actions .btn-label");
        assertThat(html).contains(".cert-gap-actions .btn { width: auto !important;",
                ".cert-gap-table .optional-column { display: none; }");
        // #801: 全セルへの white-space: normal / word-break: break-word 強制は
        // 英語見出しの単語途中改行を起こすため廃止し、要約列だけ折り返す
        assertThat(html).doesNotContain("word-break: break-word")
                .contains(".cert-gap-table .cert-gap-summary { min-width: 160px; white-space: normal;");
        // ヘッダー2列（ライフサイクル・学習計画）と本文セル2列に optional-column が付くこと（列数一致）
        // #941 で学習計画列に右寄せクラスが追加され、class="optional-column" ちょうどの
        // 出現は各1件（split 件数3→2）になったが、列自体は2列のままであることを
        // 前方一致の件数でも固定する
        assertThat(html.split("class=\"optional-column\"", -1)).hasSize(2);
        assertThat(js.split("class=\"optional-column\"", -1)).hasSize(2);
        assertThat(html.split("class=\"optional-column", -1)).hasSize(3);
        assertThat(js.split("class=\"optional-column", -1)).hasSize(3);
        assertThat(html).contains("class=\"optional-column text-end tabular-nums\"");
        assertThat(js).contains("class=\"optional-column text-end tabular-nums\"");
    }
}
