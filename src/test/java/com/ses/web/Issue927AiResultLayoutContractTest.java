package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.io.StringReader;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #927: AIマッチング結果表の見出し行、AIアシスタントモーダルの入力欄案内文・
 * テンプレートセレクト幅、結果表示時のスクロール位置。
 */
class Issue927AiResultLayoutContractTest {

    @Test
    void マッチング結果表に見出し行があり名前列は1行幅を確保する() throws IOException {
        String js = read("src/main/resources/static/js/modules/ai.js");
        assertThat(js).contains("<thead><tr>",
                "'ai.matching.col.project'", "'ai.matching.col.engineer'",
                "'ai.matching.col.score'", "'ai.matching.col.reason'",
                "min-width: 12rem", "class=\"text-nowrap\"",
                "SES.escapeHtml(SES.i18n.t(nameHeaderKey))");
        // 見出しは方向で切り替える（要員→案件なら案件、案件→要員なら要員）
        assertThat(js).contains("engineerId ? 'ai.matching.col.project' : 'ai.matching.col.engineer'");
    }

    @Test
    void 見出しキーと短い案内文が4言語にある() throws IOException {
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties props = new Properties();
            props.load(new StringReader(read("src/main/resources/" + bundle)));
            for (String key : new String[]{"ai.matching.col.engineer", "ai.matching.col.project",
                    "ai.matching.col.score", "ai.matching.col.reason"}) {
                assertThat(props.getProperty(key)).as(bundle + " " + key).isNotBlank();
            }
            String placeholder = props.getProperty("ai.assistant.placeholder.input");
            assertThat(placeholder).as(bundle + " placeholder").isNotBlank()
                    .doesNotContain("...", "・", "要员");
            assertThat(placeholder.length()).as(bundle + " placeholder length").isLessThanOrEqualTo(34);
        }
        Properties zh = new Properties();
        zh.load(new StringReader(read("src/main/resources/messages_zh_CN.properties")));
        assertThat(zh.getProperty("ai.matching.col.engineer")).isEqualTo("人员");
    }

    @Test
    void アシスタントモーダルの入力欄は2行でセレクトはボタンと近い幅に収まる() throws IOException {
        String html = read("src/main/resources/templates/engineer/detail.html");
        assertThat(html).contains("id=\"chat-input\" rows=\"2\"");
        int select = html.indexOf("id=\"chat-template-select\"");
        String selectTag = html.substring(html.lastIndexOf("<select", select), select);
        assertThat(selectTag).doesNotContain("flex-grow-1");
        assertThat(html).contains("flex: 0 1 20rem");
        int button = html.indexOf("id=\"chat-generate-template-btn\"");
        String buttonTag = html.substring(html.lastIndexOf("<button", button), button);
        assertThat(buttonTag).doesNotContain("ms-auto");
    }

    @Test
    void マッチング結果は先頭が見える位置へスクロールする() throws IOException {
        String js = read("src/main/resources/static/js/modules/ai-matching.js");
        assertThat(js).contains("function scrollToMessageHead(id)",
                "replaceAiLoadingWithMessage(loadingId, html, true)",
                "block.getBoundingClientRect().top - area.getBoundingClientRect().top");
    }

    @Test
    void 結果0件の文言は探した側に合わせて切り替わる() throws IOException {
        // #1685: 案件だけ選んで要員を探したときに「マッチする案件が…」と逆向きに出さない
        String js = read("src/main/resources/static/js/modules/ai.js");
        assertThat(js).contains(
                "engineerId ? 'ai.msg.matchEmptyProject' : 'ai.msg.matchEmptyEngineer'");
        // 要員詳細モーダルは要員→案件だけなので案件向き文言を使う
        String modalJs = read("src/main/resources/static/js/modules/ai-matching.js");
        assertThat(modalJs).contains("'ai.msg.matchEmptyProject'")
                .doesNotContain("'ai.msg.matchEmptyEngineer'");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties props = new Properties();
            props.load(new StringReader(read("src/main/resources/" + bundle)));
            assertThat(props.getProperty("ai.msg.matchEmptyProject"))
                    .as(bundle + " matchEmptyProject").isNotBlank();
            assertThat(props.getProperty("ai.msg.matchEmptyEngineer"))
                    .as(bundle + " matchEmptyEngineer").isNotBlank()
                    .isNotEqualTo(props.getProperty("ai.msg.matchEmptyProject"));
            assertThat(props.getProperty("ai.msg.matchEmpty"))
                    .as(bundle + " 旧keyは残さない").isNull();
        }
    }

    private String read(String path) throws IOException {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }
}
