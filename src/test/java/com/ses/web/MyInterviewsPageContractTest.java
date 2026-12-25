package com.ses.web;

import com.ses.common.constant.NotificationLinks;
import com.ses.service.security.ActionPermissionResolver;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 本人の面談予定画面（/my/interviews。PR #1283 review 中1）の契約。
 * 要員あて面談通知の遷移先が実在し、要員が本人分（メモなし）だけを開けること。
 */
class MyInterviewsPageContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of(relative));
    }

    @Test
    void 通知リンクと画面とAPIが同じ本人経路を指す() throws Exception {
        assertThat(NotificationLinks.MY_INTERVIEWS).isEqualTo("/my/interviews");

        String controller = read("src/main/java/com/ses/controller/page/MyInterviewPageController.java");
        assertThat(controller).contains("@RequestMapping(\"/my/interviews\")")
                .contains("@PreAuthorize(\"hasRole('要員')\")")
                .contains("return \"my/interviews\";");

        String template = read("src/main/resources/templates/my/interviews.html");
        assertThat(template).contains("#{my.interviews.title}")
                .contains("/js/modules/my-interviews.js")
                .doesNotContain("internalMemo", "resultMemo");

        String js = read("src/main/resources/static/js/modules/my-interviews.js");
        assertThat(js).contains("url: '/api/my/interviews'")
                .contains("interview.kind.", "interview.status.", "interview.locationType.")
                .doesNotContain("internalMemo", "resultMemo", "participants");

        String sidebar = read("src/main/resources/templates/layout/sidebar.html");
        assertThat(sidebar).contains("@{/my/interviews}").contains("#{menu.myInterviews}");

        String advice = read("src/main/java/com/ses/config/GlobalControllerAdvice.java");
        assertThat(advice).contains("new NavRoute(\"/my/interviews\", \"/my/interviews\")");
    }

    @Test
    void 画面もAPIも管理側の面談権限ではなく本人向けactionで開く() {
        // 要員は interview.* を持たないため、どちらも my.view でなければ通知から開けない。
        assertThat(ActionPermissionResolver.resolve("GET", "/my/interviews")).isEqualTo("my.view");
        assertThat(ActionPermissionResolver.resolve("GET", "/api/my/interviews")).isEqualTo("my.view");
        // 管理側の面談画面は従来どおり interview.view のまま（緩めていない）。
        assertThat(ActionPermissionResolver.resolve("GET", "/interview/list")).isEqualTo("interview.view");
    }

    @Test
    void 文言キーが4言語にある() throws Exception {
        List<String> keys = List.of("menu.myInterviews", "my.interviews.title", "my.interviews.subtitle",
                "my.interviews.empty", "my.interviews.loadFailed", "my.interviews.colDateTime");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String text = read("src/main/resources/" + bundle);
            for (String key : keys) {
                assertThat(text).as(bundle + " " + key).contains("\n" + key + "=");
            }
        }
    }
}
