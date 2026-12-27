package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** 派遣の賃金の入力の案内（#1522）。有給休暇の賃金と時間、通勤手当の扱いを4言語で書く。 */
class DispatchWageGuidance1522Test {

    @Test
    void 案内は4言語で有給休暇の賃金と時間と通勤手当に触れる() throws Exception {
        Map<String, String[]> words = Map.of(
                "messages.properties", new String[] {"有給休暇の賃金とその時間の両方", "通勤手当", "社労士", "労働局"},
                "messages_en.properties", new String[] {"both the paid leave wages and the paid leave hours",
                        "commuting allowance", "sharoshi", "Labor Bureau"},
                "messages_zh_CN.properties", new String[] {"带薪休假的工资和对应的时间", "通勤津贴", "劳务士", "劳动局"},
                "messages_ko.properties", new String[] {"유급휴가 임금과 그 시간을 모두", "통근수당", "노무사", "노동국"});
        for (Map.Entry<String, String[]> entry : words.entrySet()) {
            Properties bundle = new Properties();
            try (Reader reader = Files.newBufferedReader(
                    Path.of("src/main/resources", entry.getKey()), StandardCharsets.UTF_8)) {
                bundle.load(reader);
            }
            assertThat(bundle.getProperty("dispatchMargin.wage.hint")).as(entry.getKey())
                    .contains(entry.getValue());
            assertThat(bundle.getProperty("dispatchMargin.wage.hoursHelp")).as(entry.getKey()).isNotBlank();
        }
    }

    @Test
    void 時間の欄に有給休暇の時間を含むことを添える() throws Exception {
        String html = Files.readString(Path.of(
                "src/main/resources/templates/dispatch-management/list.html"), StandardCharsets.UTF_8);
        assertThat(html).contains("#{dispatchMargin.wage.hint}",
                "aria-describedby=\"dm-wage-hours-help\"", "#{dispatchMargin.wage.hoursHelp}");
    }
}
