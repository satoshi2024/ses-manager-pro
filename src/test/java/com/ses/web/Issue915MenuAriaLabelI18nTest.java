package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #915: 英語・韓国語・中国語でも日本語固定だった3か所
 * （ハンバーガーの aria-label「メニューを開く」・左ナビの閉じるボタンの
 * aria-label「メニューを閉じる」・「下書きを復元」リンク）の守衛。
 *
 * <p>3か所ともメッセージキー化し、4バンドルに実訳を入れる。
 * 既存の {@code pwa.offline.confirmRestore}（下書きを復元する）は
 * オフライン画面の確定ボタン用で文言が異なるため再利用せず、
 * {@code pwa.restore.link} を新設した。
 */
@DisplayName("#915 メニューaria-labelと下書き復元リンクのi18n")
class Issue915MenuAriaLabelI18nTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    /** 平仮名・片仮名・中黒。zh_CN / ko の値に残っていれば日本語の写し。 */
    private static final Pattern KANA_OR_MIDDLE_DOT =
            Pattern.compile("[\\u3040-\\u30ff\\u31f0-\\u31ff\\uff65-\\uff9f]");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    private static Properties bundle(String fileName) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(RESOURCES.resolve(fileName), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    @Test
    @DisplayName("3か所ともメッセージキーを使っている")
    void templatesUseMessageKeys() throws IOException {
        assertThat(read("templates/layout/header.html"))
                .contains("id=\"sidebar-toggle-btn\"",
                        "th:attr=\"aria-label=#{header.menu.open}\"");
        assertThat(read("templates/layout/sidebar.html"))
                .contains("id=\"sidebar-close-btn\"",
                        "th:attr=\"aria-label=#{header.menu.close}\"");
        assertThat(read("templates/layout/base.html"))
                .contains("id=\"pwa-restore-link\"", "th:text=\"#{pwa.restore.link}\"");
    }

    @Test
    @DisplayName("4バンドルに実訳が入っている（日本語のコピーでない）")
    void allBundlesAreTranslated() throws IOException {
        Map<String, Map<String, String>> expected = Map.of(
                "messages.properties", Map.of(
                        "header.menu.open", "メニューを開く",
                        "header.menu.close", "メニューを閉じる",
                        "pwa.restore.link", "下書きを復元"),
                "messages_en.properties", Map.of(
                        "header.menu.open", "Open menu",
                        "header.menu.close", "Close menu",
                        "pwa.restore.link", "Restore draft"),
                "messages_zh_CN.properties", Map.of(
                        "header.menu.open", "打开菜单",
                        "header.menu.close", "关闭菜单",
                        "pwa.restore.link", "恢复草稿"),
                "messages_ko.properties", Map.of(
                        "header.menu.open", "메뉴 열기",
                        "header.menu.close", "메뉴 닫기",
                        "pwa.restore.link", "임시 저장 내용 복원"));

        for (Map.Entry<String, Map<String, String>> bundleEntry : expected.entrySet()) {
            Properties properties = bundle(bundleEntry.getKey());
            for (Map.Entry<String, String> keyEntry : bundleEntry.getValue().entrySet()) {
                assertThat(properties.getProperty(keyEntry.getKey()))
                        .as("%s %s", bundleEntry.getKey(), keyEntry.getKey())
                        .isEqualTo(keyEntry.getValue());
            }
        }
    }

    @Test
    @DisplayName("zh_CN・ko の値に仮名・中黒・要员が残っていない")
    void zhAndKoHaveNoJapaneseResidue() throws IOException {
        for (String fileName : new String[]{"messages_zh_CN.properties", "messages_ko.properties"}) {
            Properties properties = bundle(fileName);
            for (String key : new String[]{"header.menu.open", "header.menu.close", "pwa.restore.link"}) {
                String value = properties.getProperty(key);
                assertThat(value).as("%s %s", fileName, key).isNotBlank();
                assertThat(KANA_OR_MIDDLE_DOT.matcher(value).find())
                        .as("%s %s に仮名・中黒が残っていない: %s", fileName, key, value)
                        .isFalse();
                assertThat(value).doesNotContain("要员");
            }
        }
    }
}
