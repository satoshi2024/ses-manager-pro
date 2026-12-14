package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** 要員配置シナリオ比較画面のUI契約（#440〜#441）。 */
class StaffingScenarioUiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources", relative), StandardCharsets.UTF_8);
    }

    @Test
    void 仮配置エラーはモーダル内に出て保存削除後に比較表が更新される() throws Exception {
        String js = read("static/js/modules/staffing-scenario.js");
        String html = read("templates/analytics/staffing-scenario-compare.html");
        assertThat(html).contains("id=\"scenario-alloc-error\"", "id=\"scenario-alloc-modal-title\"");
        assertThat(js).contains("showAllocError", "staffing.scenario.allocEdit",
                "refreshCompareIfSelected();");
        // 保存成功・削除成功の両方で比較表を再計算する
        assertThat(js.split("refreshCompareIfSelected\\(\\);", -1)).hasSize(3);
        // 入力検証エラーがモーダル背後の#scenario-errorへ出ない
        assertThat(js).doesNotContain("showError(t('staffing.scenario.allocRequired'");
    }

    @Test
    void 他ユーザー所有の共有シナリオでは仮配置の追加編集破棄を出さない() throws Exception {
        String js = read("static/js/modules/staffing-scenario.js");
        // #518: シナリオ本体と同じeditableで仮配置追加ボタンと行の編集・破棄を切り替える
        assertThat(js).contains("$('#scenario-alloc-add').toggleClass('d-none', !editable);");
        assertThat(js).contains("(editable ? (");
    }
}
