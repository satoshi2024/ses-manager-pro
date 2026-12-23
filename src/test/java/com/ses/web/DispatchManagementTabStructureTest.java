package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 派遣管理のタブ（#1020・#1022・#1026）。paneが入れ子になると、親のpaneが非表示の間は中身も出ない。
 * 各paneが #dispatchMgmtTabContent の直下にあり、一覧が自分のpaneの中にあることを確かめる。
 */
class DispatchManagementTabStructureTest {

    private static final Pattern TAG = Pattern.compile(
            "<(/?)(div|table|thead|tbody|tr|ul|li|form)\\b([^>]*)>");
    private static final Pattern ID = Pattern.compile("\\sid=\"([^\"]+)\"");

    @Test
    void タブのpaneは直下に並び一覧は自分のpaneの中にある() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/templates/dispatch-management/list.html"))
                .replaceAll("(?s)<!--.*?-->", "");
        Map<String, List<String>> ancestors = new HashMap<>();
        Deque<String[]> stack = new ArrayDeque<>();
        int tabButtonsInOneItem = 0;
        Matcher tag = TAG.matcher(html);
        while (tag.find()) {
            String name = tag.group(2);
            if (!tag.group(1).isEmpty()) {
                assertThat(stack).as("閉じタグ %s の対応", name).isNotEmpty();
                assertThat(stack.pop()[0]).as("位置 %d の閉じタグ", tag.start()).isEqualTo(name);
                continue;
            }
            Matcher id = ID.matcher(tag.group(3));
            String idValue = id.find() ? id.group(1) : "";
            List<String> path = new ArrayList<>();
            stack.forEach(open -> path.add(open[1]));
            if (!idValue.isEmpty()) {
                ancestors.put(idValue, path);
            }
            stack.push(new String[]{name, idValue});
        }
        assertThat(stack).as("閉じていないタグ").isEmpty();

        for (String pane : List.of("dispatch-office-pane", "dispatch-records-pane", "labor-agreement-pane")) {
            assertThat(ancestors.get(pane).get(0)).as(pane).isEqualTo("dispatchMgmtTabContent");
        }
        assertThat(ancestors.get("dr-table-body")).contains("dispatch-records-pane");
        assertThat(ancestors.get("dr-pagination")).contains("dispatch-records-pane");
        assertThat(ancestors.get("labor-agreement-table-body")).contains("labor-agreement-pane");
        for (String item : html.split("<li class=\"nav-item\"")) {
            tabButtonsInOneItem = Math.max(tabButtonsInOneItem, item.split("data-bs-toggle=\"tab\"", -1).length - 1);
        }
        assertThat(tabButtonsInOneItem).isEqualTo(1);
    }

    @Test
    void 記録の画面は冪等キーを画面を開くときに作りeventIdをonclickへ入れない() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/dispatch-records.js"));
        assertThat(js).contains("currentEventId = newEventId()", "{ eventId: currentEventId }",
                "$('#dr-save-btn').prop('disabled', true)", "data-event-id=");
        assertThat(js).doesNotContain("eventId: newEventId()", "onclick=", "toISOString().slice(0, 10)");
        assertThat(Files.readString(Path.of("src/main/resources/templates/dispatch-records/modal.html")))
                .contains("id=\"dr-save-btn\"");
    }

    @Test
    void 協定の期限の注意表示はAPIの項目名を読む() throws Exception {
        assertThat(Files.readString(Path.of("src/main/resources/static/js/modules/dispatch-management.js")))
                .contains("agreement.daysToExpiry").doesNotContain("daysUntilValidTo");
    }
}
