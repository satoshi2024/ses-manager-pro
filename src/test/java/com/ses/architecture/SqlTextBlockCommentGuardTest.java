package com.ses.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * SQL text block の中に Java の {@code //} コメントを書かないことの守衛。
 *
 * <p>text block の中身はそのまま SQL として DB へ送られる。H2 は {@code //} をコメントとして
 * 読むため fast test は通ってしまうが、MySQL は {@code //} コメントを解釈せず構文エラーになる。
 * 実際に {@code ImportIdentityCandidateService.insert} の説明コメントが text block 内に入り、
 * MySQL 分片だけが失敗した（PR #322 review）。実 MySQL テストでしか捕まらないため、
 * 原文走査で fast suite でも落とす。
 *
 * <p>対象は SQL らしい text block（INSERT INTO / SELECT / UPDATE / DELETE FROM 等を含むもの）
 * の中で行頭が {@code //} の行だけ。JS 等のテンプレート内の {@code //} コメントは対象外。
 */
class SqlTextBlockCommentGuardTest {

    private static final Path MAIN_SOURCES = Path.of("src/main/java");

    private static final Pattern SQL_KEYWORD = Pattern.compile(
            "\\b(INSERT\\s+INTO|SELECT|UPDATE|DELETE\\s+FROM|REPLACE\\s+INTO|MERGE\\s+INTO)\\b");

    @Test
    void mainのSQLtextBlockにJavaコメント行が入っていない() throws IOException {
        List<String> violations = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(MAIN_SOURCES)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String source = Files.readString(path, StandardCharsets.UTF_8);
                for (String violation : findViolations(source)) {
                    violations.add(path + ":" + violation);
                }
            }
        }
        assertThat(violations)
                .as("SQL text block 内の // 行は MySQL で構文エラーになる。コメントは text block の外へ移すこと")
                .isEmpty();
    }

    @Test
    void SQLtextBlock内のコメント行を拾い通常コメントとJSテンプレートは拾わない() {
        String sqlWithComment = "class A { String s = \"\"\"\n"
                + "        INSERT INTO t (a) VALUES (?)\n"
                + "        // 説明コメント\n"
                + "        \"\"\"; }\n";
        assertThat(findViolations(sqlWithComment)).hasSize(1);

        String clean = "class A {\n"
                + "    // 通常のコメント\n"
                + "    String s = \"\"\"\n"
                + "            SELECT a FROM t WHERE b = 'https://example.invalid'\n"
                + "            \"\"\";\n"
                + "    String js = \"\"\"\n"
                + "            // JS のコメント\n"
                + "            console.log(1);\n"
                + "            \"\"\";\n"
                + "}\n";
        assertThat(findViolations(clean)).isEmpty();
    }

    /** SQL text block 内で行頭が {@code //} の行を「行番号: 内容」で返す。 */
    static List<String> findViolations(String source) {
        List<String> violations = new ArrayList<>();
        for (TextBlock block : textBlocks(source)) {
            if (!SQL_KEYWORD.matcher(block.content().toUpperCase(Locale.ROOT)).find()) {
                continue;
            }
            String[] lines = block.content().split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].stripLeading().startsWith("//")) {
                    violations.add((block.startLine() + i) + ": " + lines[i].strip());
                }
            }
        }
        return violations;
    }

    private record TextBlock(int startLine, String content) {
    }

    /**
     * 原文を走査して text block の中身を取り出す。文字列・文字リテラル・通常コメントの中の
     * {@code """} は text block の開始として扱わない。
     */
    private static List<TextBlock> textBlocks(String source) {
        List<TextBlock> blocks = new ArrayList<>();
        int i = 0;
        int line = 1;
        while (i < source.length()) {
            if (source.startsWith("//", i)) {
                int end = source.indexOf('\n', i);
                i = end < 0 ? source.length() : end;
            } else if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                int stop = end < 0 ? source.length() : end + 2;
                line += countNewlines(source, i, stop);
                i = stop;
            } else if (source.startsWith("\"\"\"", i)) {
                int startLine = line;
                int contentStart = i + 3;
                int j = contentStart;
                while (j < source.length() && !source.startsWith("\"\"\"", j)) {
                    j += source.charAt(j) == '\\' ? 2 : 1;
                }
                int contentEnd = Math.min(j, source.length());
                blocks.add(new TextBlock(startLine, source.substring(contentStart, contentEnd)));
                int stop = Math.min(j + 3, source.length());
                line += countNewlines(source, i, stop);
                i = stop;
            } else if (source.charAt(i) == '"' || source.charAt(i) == '\'') {
                char quote = source.charAt(i);
                i++;
                while (i < source.length() && source.charAt(i) != quote && source.charAt(i) != '\n') {
                    i += source.charAt(i) == '\\' ? 2 : 1;
                }
                i = Math.min(i + 1, source.length());
            } else {
                if (source.charAt(i) == '\n') {
                    line++;
                }
                i++;
            }
        }
        return blocks;
    }

    private static int countNewlines(String source, int from, int to) {
        int count = 0;
        for (int i = from; i < to && i < source.length(); i++) {
            if (source.charAt(i) == '\n') {
                count++;
            }
        }
        return count;
    }
}
