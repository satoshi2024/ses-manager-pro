package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #932: 契約更新カレンダーで1日の予定が多いと週の行全体が2倍の高さになり、
 * M1 では帯がマスをはみ出して切れる問題の守衛。
 *
 * <p>1日に出す帯へ上限（月3件・週4件）を設け、残りは「+N件」ボタンから
 * その日の全件モーダルで開く。マスの高さは固定し、週行の高さをそろえる。
 * ここではJSの畳み方・モーダル・CSSの実値・4言語の文言キーを固定する。
 * 実際の表示高さはブラウザ検証が必要。</p>
 */
class Issue932RenewalCalendarFoldContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 一日上限を超えた帯はプラスN件に畳まれる_932() throws IOException {
        String js = read("static/js/modules/contract-renewal-calendar.js");

        assertThat(js).contains("const DAY_PILL_LIMIT = { Month: 3, Week: 4 };");
        // 上限+1件までは「+1件」と同じ高さで全件出せるため畳まない
        assertThat(js).contains("if (items.length <= limit + 1) {");
        assertThat(js).contains("items.slice(0, limit).forEach(function(item) {");
        assertThat(js).contains("const remaining = items.length - limit;");
        assertThat(js).contains("SES.i18n.t('contract.renewalCalendar.more', remaining)");
        assertThat(js).contains("class=\"renewal-more-btn\" data-date=\"${dateStr}\"");
        assertThat(js).contains("SES.i18n.t('contract.renewalCalendar.more.aria', dateStr, remaining)");
    }

    @Test
    void プラスN件からその日の全件モーダルが開き詳細へ進める_932() throws IOException {
        String js = read("static/js/modules/contract-renewal-calendar.js");
        String html = read("templates/contract/renewal-calendar.html");

        assertThat(js).contains("function openDayList(dateStr) {");
        assertThat(js).contains("$('#renewalDayListBody').html(items.map(buildPillHtml).join(''));");
        assertThat(js).contains("SES.i18n.t('contract.renewalCalendar.dayList.title', dateLabel, items.length)");
        // 全件モーダルの帯を押したら閉じて詳細モーダルへ
        assertThat(js).contains("$(dayModalEl).one('hidden.bs.modal'");
        assertThat(js).contains("openDetail(contractId);");
        // グリッド側のクリック束縛はカレンダー内に限定し、モーダル内と二重にしない
        assertThat(js).contains("$('#renewal-calendar-target .renewal-pill').on('click'");
        assertThat(js).contains("$('#renewal-calendar-target .renewal-more-btn').on('click'");

        assertThat(html).contains("id=\"renewalDayModal\"");
        assertThat(html).contains("id=\"renewalDayListTitle\"");
        assertThat(html).contains("id=\"renewalDayListBody\"");
        assertThat(html).contains("modal-dialog-scrollable");
    }

    @Test
    void マスの高さは固定で週行がそろい帯が切れない_932() throws IOException {
        String html = read("templates/contract/renewal-calendar.html");

        // 月: 日付＋帯4段（上限3件＋「+N件」、または上限+1件の全件）
        assertThat(html).contains("height: 172px;");
        assertThat(html).contains("overflow: hidden;");
        // 週: 日付＋帯5段（上限4件＋「+N件」、または上限+1件の全件）
        assertThat(html).contains(".renewal-calendar-grid.week-mode .renewal-day-cell {");
        assertThat(html).contains("height: 212px;");
        // 従来の可変高さ（min/max＋セル内スクロール）は残っていない
        assertThat(html).doesNotContain("max-height: 220px;");
        assertThat(html).doesNotContain("min-height:220px;max-height:400px;");

        // 「+N件」ボタンも押せる高さ32px以上（#912）
        int more = html.indexOf(".renewal-more-btn {");
        assertThat(more).isGreaterThanOrEqualTo(0);
        assertThat(html.substring(more, html.indexOf('}', more)))
                .contains("min-height: 32px;");
    }

    @Test
    void 文言キーは4言語すべてにある_932() throws IOException {
        List<String> bundles = List.of(
                "messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties");
        for (String bundle : bundles) {
            String text = read(bundle);
            assertThat(text).as(bundle)
                    .contains("contract.renewalCalendar.more=+{0}")
                    .contains("contract.renewalCalendar.more.aria=")
                    .contains("contract.renewalCalendar.dayList.title=");
            // プレースホルダー数が言語間でそろう（more.aria / dayList.title は {0}{1}）
            for (String key : List.of("contract.renewalCalendar.more.aria=",
                    "contract.renewalCalendar.dayList.title=")) {
                String line = text.lines()
                        .filter(l -> l.startsWith(key)).findFirst().orElse("");
                assertThat(line).as(bundle + " " + key).contains("{0}").contains("{1}");
            }
        }
    }
}
