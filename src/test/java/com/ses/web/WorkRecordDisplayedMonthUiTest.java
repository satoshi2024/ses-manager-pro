package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #619（対象月を変えただけの状態で別の月へ保存しない）・#620（保存後のversionを読む）・
 * #635（BP支払の列見出しは支払日）の回帰テスト。
 */
class WorkRecordDisplayedMonthUiTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    @Test
    @DisplayName("保存と月次確定は表示中の月に対して行う")
    void saveAndConfirm_useDisplayedMonth() throws Exception {
        String js = Files.readString(
                RESOURCES.resolve("static/js/modules/work-record.js"), StandardCharsets.UTF_8);

        // 行ごとに描画時の月を保持し、保存はその月を使う
        assertThat(js).contains("data-work-month=")
                .contains("workRecordDisplayedMonth = month;")
                .contains("const month = $(element).attr('data-work-month') || workRecordDisplayedMonth;");
        // 月次確定も対象月欄の現在値ではなく表示中の月。取得中・取得失敗で
        // 表示中の月が無い時は対象月欄へ落とさず、見えていない月を確定させない。
        assertThat(js).contains("const month = workRecordDisplayedMonth;")
                .contains("workRecordDisplayedMonth = null;");
        String confirm = js.substring(js.indexOf("function confirmMonth"),
                js.indexOf("const dailyCache"));
        assertThat(confirm).doesNotContain("workRecordDisplayedMonth || $('#workMonth').val()");
        // 保存経路が対象月欄を直接読む旧実装に戻っていない
        String saveHours = js.substring(js.indexOf("function saveHours"), js.indexOf("function confirmMonth"));
        assertThat(saveHours).doesNotContain("$('#workMonth').val()");
    }

    @Test
    @DisplayName("versionはjQueryのキャッシュではなく属性から読む")
    void version_readFromAttribute() throws Exception {
        String js = Files.readString(
                RESOURCES.resolve("static/js/modules/work-record.js"), StandardCharsets.UTF_8);
        assertThat(js).contains("const versionAttr = $(element).attr('data-version');")
                .doesNotContain("$(element).data('version')");
    }

    @Test
    @DisplayName("BP支払タブの日付列は支払日で、請求書タブの入金日と別のキー")
    void bpPaymentColumn_isPaymentDate() throws Exception {
        String html = Files.readString(
                RESOURCES.resolve("templates/invoice/list.html"), StandardCharsets.UTF_8);
        assertThat(html).contains("#{invoice.table.bpPaymentDate}")
                .contains("#{invoice.table.paymentDate}");
        for (String name : new String[]{
                "messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            String props = Files.readString(RESOURCES.resolve(name), StandardCharsets.UTF_8);
            assertThat(props).as(name).contains("invoice.table.bpPaymentDate=")
                    .contains("error.workRecord.futureMonth=")
                    .contains("error.acceptance.futureMonth=")
                    .contains("error.invoice.futureMonth=")
                    .contains("error.invoice.paymentDateFuture=")
                    .contains("error.bpPayment.paidDateFuture=")
                    .contains("error.invoice.acceptancePending=");
        }
        String ja = Files.readString(RESOURCES.resolve("messages.properties"), StandardCharsets.UTF_8);
        assertThat(ja).contains("invoice.table.bpPaymentDate=支払日");
    }
}
