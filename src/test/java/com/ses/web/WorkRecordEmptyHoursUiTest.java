package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 実績(H)が空の行で備考だけ入力した場合に、無通知で入力が消えないことの回帰テスト（#176）。
 * 実績時間はサーバー側で必須のため保存はせず、変更がある場合だけ警告トーストを出す。
 */
class WorkRecordEmptyHoursUiTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    @Test
    @DisplayName("実績が空で変更がある場合は警告し、未変更の空行では通知しない")
    void emptyHoursWithChange_warnsInsteadOfSilentIgnore() throws Exception {
        String js = Files.readString(
                RESOURCES.resolve("static/js/modules/work-record.js"), StandardCharsets.UTF_8);

        // 変更検知の基準として描画時の値を保持し、保存成功後に更新する
        assertThat(js).contains("data-original-value");
        // 空欄を黙って無視する旧実装に戻っていない
        assertThat(js).doesNotContain("if (!actualHoursStr) return; // ignore empty");
        // 備考だけの入力・実績の消去を検知して警告する
        assertThat(js).contains("originalHours.trim() !== '' || (remarks || '') !== originalRemarks")
                .contains("Toast.warning(SES.i18n.t('workRecord.msg.actualHoursRequiredForSave'))");
    }

    @Test
    @DisplayName("警告文言が4言語すべてに存在する")
    void warningMessage_existsInAllLocales() throws Exception {
        for (String name : new String[]{
                "messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            String props = Files.readString(RESOURCES.resolve(name), StandardCharsets.UTF_8);
            assertThat(props).as(name).contains("workRecord.msg.actualHoursRequiredForSave=");
        }
    }
}
