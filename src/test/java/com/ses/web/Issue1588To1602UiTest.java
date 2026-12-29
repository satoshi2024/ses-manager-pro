package com.ses.web;

import com.ses.common.util.TotpUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** #1588〜#1602 の画面側の約束事。 */
class Issue1588To1602UiTest {

    private static final Path TEMPLATES = Path.of("src/main/resources/templates");

    @Test
    void 共通JSの動きをNodeで確認する() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないためskipします");
        }
        Process process = new ProcessBuilder("node", "src/test/resources/js/issue1588-1602-test.js")
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
    }

    /** #1588 A: autocomplete の無いパスワード欄に、ブラウザが保存したログイン情報を入れてしまう。 */
    @Test
    void 全てのパスワード欄にautocompleteがある() throws IOException {
        List<String> missing = new ArrayList<>();
        Pattern input = Pattern.compile("<input\\b[^>]*type=\"password\"[^>]*>", Pattern.DOTALL);
        try (Stream<Path> files = Files.walk(TEMPLATES)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".html")).toList()) {
                Matcher matcher = input.matcher(Files.readString(file));
                while (matcher.find()) {
                    if (!matcher.group().contains("autocomplete=")) {
                        missing.add(file + ": " + matcher.group());
                    }
                }
            }
        }
        assertThat(missing).isEmpty();
        assertThat(read("user/list.html")).contains("if (event.relatedTarget) {", "resetUserForm();");
    }

    /** #1588 D-3: Enter で画面が読み直されない。取り消しにくい操作は Enter では実行しない。 */
    @ParameterizedTest
    @CsvSource({"engineer/list.html,skill-tag-form,#skill-tag-save-btn", "invoice/list.html,generateForm,none",
            "bp-company/detail.html,negotiationRespondForm,#negotiation-respond-save-btn",
            "contract/detail.html,cd-doc-form,none", "contract/detail.html,cd-client-treatment-form,#cd-cti-add-btn",
            "user/list.html,mfa-reset-form,none", "accounting/integration.html,ignoreForm,none"})
    void 送信ボタンの無いフォームはEnterの扱いを決めている(String template, String formId, String action) throws IOException {
        String html = read(template);
        assertThat(html).containsPattern("<form[^>]*id=\"" + formId + "\"[^>]*data-enter-action=\"" + action + "\"");
        if (action.startsWith("#")) {
            assertThat(html).contains("id=\"" + action.substring(1) + "\"");
        }
    }

    @Test
    void 全角の確認コードを半角にそろえる() {
        assertEquals("123456", TotpUtil.normalizeCode("１２３　４５６"));
        assertEquals("123456", TotpUtil.normalizeCode(" 123 456 "));
        assertThat(TotpUtil.normalizeCode(null)).isNull();
    }

    @Test
    void ポータルの認証アプリの設定はフォームの送信で進む() throws IOException {
        assertThat(read("portal/login.html")).contains("<form id=\"mfaSetupForm\"",
                "type=\"submit\" form=\"mfaSetupForm\"");
        assertThat(Files.readString(Path.of("src/main/resources/static/portal/js/portal.js")))
                .contains("$('#mfaSetupForm').on('submit'");
    }

    /** #1591: 盤面全体を1枚の合成層にする mask を戻さない。 */
    @Test
    void 提案カンバンはマスクを使わない() throws IOException {
        assertThat(Files.readString(Path.of("src/main/resources/static/css/kanban.css"))).doesNotContain("mask-image:");
    }

    /** #1589: 新規登録の入口がある6画面は、設定が足りない時に窓を開く前に知らせる。 */
    @ParameterizedTest
    @CsvSource({"crm/leads.html", "crm/opportunities.html", "customer/list.html", "project/list.html",
            "engineer/list.html", "contract/list.html"})
    void 新規登録ボタンは設定漏れの案内の対象になっている(String template) throws IOException {
        assertThat(read(template)).contains("data-legal-entity-required");
        assertThat(read("layout/base.html")).contains("id=\"legalEntityNotice\"");
    }

    /** #1593: 件数が分かる前に 0 件と出さない。 */
    @ParameterizedTest
    @CsvSource({"bp-company/list.html", "asset/list.html", "document/list.html"})
    void 読込中は0件と表示しない(String template) throws IOException {
        assertThat(read(template)).doesNotContain("common.page.totalZero");
    }

    @Test
    void ログイン画面は空欄の案内とパスワードを忘れた時の連絡先を持つ() throws IOException {
        assertThat(read("login.html")).contains("id=\"username-error\"", "id=\"password-error\"",
                "#{login.usernameRequired}", "#{login.passwordRequired}", "#{login.forgotPassword}", "novalidate");
    }

    @Test
    void キーボード操作の決まりを文書に置いている() throws IOException {
        assertThat(Files.readString(Path.of("docs/keyboard-operation.md"))).contains("data-enter-action", "PageDown");
    }

    private static String read(String template) throws IOException {
        return Files.readString(TEMPLATES.resolve(template));
    }

    private static boolean nodeAvailable() {
        try {
            return new ProcessBuilder("node", "--version").start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
