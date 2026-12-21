package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #882: 未定義CSS変数参照の守衛。
 *
 * <p>同期キューパネル（.pwa-queue-panel）が未定義の {@code --card-bg} /
 * {@code --surface-bg} を参照し、背景が透明になって下層ボタンと重なっていた。
 * 自前CSS・テンプレート内style・自前JSの {@code var(--xxx)} 参照（fallback無し）が、
 * 自前CSS／テンプレート／JSの {@code setProperty}／同梱Bootstrapのいずれかで
 * 定義されていることを突合する。
 *
 * <p>fallback付き参照（例: {@code var(--ai-settings-h, 0px)}。JSが
 * {@code setProperty} で設定する）は未定義でも描画が壊れないため対象外。
 * スコープ付き定義（特定セレクタ内でのみ有効）も「定義あり」として数えるため、
 * スコープ外参照までは検出できない（その場合は目視・実機確認の範囲）。
 */
class Issue882UndefinedCssVariableGuardTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    /** var(--name) のうちfallback（カンマ）を持たない参照。 */
    private static final Pattern VAR_REFERENCE =
            Pattern.compile("var\\(\\s*(--[A-Za-z0-9_-]+)\\s*\\)");
    /** --name: 形式の定義（CSS宣言・インラインstyle共通）。 */
    private static final Pattern DEFINITION =
            Pattern.compile("(?<![A-Za-z0-9_-])(--[A-Za-z0-9_-]+)\\s*:");
    /** JSの setProperty('--name', ...) による定義。 */
    private static final Pattern JS_DEFINITION =
            Pattern.compile("setProperty\\(\\s*['\"](--[A-Za-z0-9_-]+)['\"]");
    private static final Pattern BLOCK_COMMENT = Pattern.compile("/\\*.*?\\*/", Pattern.DOTALL);
    private static final Pattern HTML_COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);

    private static String read(Path path) throws IOException {
        String text = Files.readString(path, StandardCharsets.UTF_8);
        text = BLOCK_COMMENT.matcher(text).replaceAll("");
        return HTML_COMMENT.matcher(text).replaceAll("");
    }

    /** 同梱ライブラリ（static/lib）を除く自前ファイル一覧。 */
    private static List<Path> ownFiles(String... extensions) throws IOException {
        List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(RESOURCES)) {
            walk.filter(Files::isRegularFile)
                    .filter(path -> !path.toString().contains("/static/lib/"))
                    .filter(path -> {
                        for (String extension : extensions) {
                            if (path.toString().endsWith(extension)) {
                                return true;
                            }
                        }
                        return false;
                    })
                    .sorted()
                    .forEach(files::add);
        }
        return files;
    }

    @Test
    void fallback無しの未定義CSS変数参照が無いこと() throws IOException {
        Set<String> defined = new LinkedHashSet<>();
        // 同梱Bootstrapが定義する --bs-* トークン。
        String bootstrap = Files.readString(
                RESOURCES.resolve("static/lib/bootstrap/bootstrap.min.css"), StandardCharsets.UTF_8);
        Matcher bootstrapMatcher = DEFINITION.matcher(bootstrap);
        while (bootstrapMatcher.find()) {
            defined.add(bootstrapMatcher.group(1));
        }

        List<Path> sources = ownFiles(".css", ".html", ".js");
        for (Path source : sources) {
            String text = read(source);
            Matcher definitionMatcher = DEFINITION.matcher(text);
            while (definitionMatcher.find()) {
                defined.add(definitionMatcher.group(1));
            }
            Matcher jsMatcher = JS_DEFINITION.matcher(text);
            while (jsMatcher.find()) {
                defined.add(jsMatcher.group(1));
            }
        }

        List<String> undefined = new ArrayList<>();
        for (Path source : sources) {
            Matcher referenceMatcher = VAR_REFERENCE.matcher(read(source));
            while (referenceMatcher.find()) {
                String name = referenceMatcher.group(1);
                if (!defined.contains(name)) {
                    undefined.add(source + ": var(" + name + ")");
                }
            }
        }
        assertThat(undefined).as("fallback無しの未定義CSS変数参照").isEmpty();
    }

    @Test
    void 同期キューパネルは両テーマで不透明な定義済み変数を使うこと() throws IOException {
        String css = read(RESOURCES.resolve("static/css/common.css"));
        // #882: 未定義変数への参照を残さない。
        assertThat(css).doesNotContain("var(--card-bg)").doesNotContain("var(--surface-bg)");
        // パネル本体はカード面、内部preは補助面。どちらも定義済みテーマ変数。
        assertThat(css).containsPattern(
                "\\.pwa-queue-panel \\{[^}]*background: var\\(--bg-card\\);");
        assertThat(css).containsPattern(
                "\\.pwa-queue-panel pre \\{[^}]*background: var\\(--bg-tertiary\\);");
        // --bg-card / --bg-tertiary はダーク（:root）とライトの両方で
        // 不透明な6桁HEXとして定義されていること（透明化しない）。
        for (String name : new String[]{"--bg-card", "--bg-tertiary"}) {
            Matcher matcher = Pattern.compile(Pattern.quote(name) + ": (#[0-9a-fA-F]{6});")
                    .matcher(css);
            int count = 0;
            while (matcher.find()) {
                count++;
            }
            assertThat(count).as(name + " の不透明HEX定義（両テーマ）").isGreaterThanOrEqualTo(2);
        }
    }
}
