package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #574: 稼働率カレンダーの絞り込み欄の多言語化。 */
class AvailabilityCalendarIssue574I18nUiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 絞り込みラベルとボタンはthText経由で出す() throws Exception {
        String html = read("templates/analytics/availability-calendar.html");
        assertThat(html).contains(
                        "#{availability.calendar.fromMonth}",
                        "#{availability.calendar.toMonth}",
                        "#{availability.calendar.allSkills}",
                        "#{availability.calendar.allSales}",
                        "#{availability.calendar.endingSoon}",
                        "#{common.filter}")
                .doesNotContain("<label class=\"visually-hidden\" for=\"fromMonth\">",
                        "<label class=\"visually-hidden\" for=\"toMonth\">",
                        "<option value=\"\">全てのスキル</option>",
                        "<option value=\"\">全ての営業担当</option>",
                        "id=\"filterEndingSoonBtn\">30日以内空き</button>");

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "availability.calendar.fromMonth=", "availability.calendar.toMonth=",
                    "availability.calendar.allSkills=", "availability.calendar.allSales=",
                    "availability.calendar.endingSoon=");
        }
        assertThat(read("messages_en.properties")).contains(
                "availability.calendar.fromMonth=Start month",
                "availability.calendar.endingSoon=Available within 30 days");
    }
}
