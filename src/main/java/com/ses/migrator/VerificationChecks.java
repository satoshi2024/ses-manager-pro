package com.ses.migrator;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 事後の確認の一覧（{@value #RESOURCE} 等）の読取りと判定。一覧の書き方は resource の冒頭にある。形の誤りは実行の失敗にする
 * （読めない項目を黙って飛ばさない）。
 */
final class VerificationChecks {

    static final String RESOURCE = "migrator/verify-checks.sql";

    private static final String COLUMN_SEPARATOR = " | ";
    private static final String REGEX = "~";
    static final String NULL = "NULL";

    /** 1つの確認。 */
    record Item(String title, boolean freshOnly, List<String> expected, boolean recordOnly, boolean distinct, boolean masked,
                String fix, String sql) {

        Item {
            expected = List.copyOf(expected);
        }

        /** {@code --mode} の対象か。 */
        boolean appliesTo(MigrationMode mode) {
            return !freshOnly || mode == MigrationMode.FRESH;
        }

        /** 実測が期待と同じか（行の順も比べる。列は正規表現・NULL・置換えを許す）。 */
        boolean matches(List<List<String>> actual, Map<String, String> values) {
            List<List<String>> rows = distinct ? new ArrayList<>(new LinkedHashSet<>(actual)) : actual;
            if (rows.size() != expected.size()) {
                return false;
            }
            for (int index = 0; index < rows.size(); index++) {
                if (!rowMatches(expected.get(index), rows.get(index), values)) {
                    return false;
                }
            }
            return true;
        }

        /** 証拠に出す実測。 */
        String observed(List<List<String>> actual) {
            if (masked) {
                return actual.size() + " 行（値は出力しない）";
            }
            if (actual.isEmpty()) {
                return "（0 行）";
            }
            List<String> rows = new ArrayList<>();
            for (List<String> row : actual) {
                rows.add(String.join(COLUMN_SEPARATOR, row.stream().map(value -> value == null ? NULL : value).toList()));
            }
            return String.join(" / ", rows);
        }
    }

    private VerificationChecks() {
    }

    /** 一覧を読む（業務の DB は {@link #RESOURCE}）。 */
    static List<Item> load(String resource) {
        InputStream in = VerificationChecks.class.getClassLoader().getResourceAsStream(resource);
        if (in == null) {
            throw new IllegalStateException("事後の確認の一覧が製品の JAR にありません");
        }
        try (in) {
            return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException unreadable) {
            throw new IllegalStateException("事後の確認の一覧を読めません");
        }
    }

    static List<Item> parse(String text) {
        List<Item> items = new ArrayList<>();
        Builder current = null;
        for (String raw : text.split("\\R")) {
            String line = raw.stripTrailing();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("--")) {
                if (!line.startsWith("-- @")) {
                    continue;
                }
                String directive = line.substring("-- @".length());
                int space = directive.indexOf(' ');
                String name = space < 0 ? directive : directive.substring(0, space);
                String value = space < 0 ? "" : directive.substring(space + 1).strip();
                if (name.equals("title")) {
                    require(current == null, "前の項目の SQL の文が終わっていません: " + value);
                    current = new Builder(value);
                } else {
                    require(current != null && current.sql.isEmpty(), "項目の外の指定です: " + line);
                    current.directive(name, value);
                }
                continue;
            }
            require(current != null, "項目の外の SQL です");
            current.sql.append(current.sql.isEmpty() ? "" : "\n").append(line);
            if (line.endsWith(";")) {
                items.add(current.build());
                current = null;
            }
        }
        require(current == null, "最後の項目の SQL の文が終わっていません");
        require(!items.isEmpty(), "項目がありません");
        return List.copyOf(items);
    }

    /** 一覧を実行し、結果を証拠へ書く。1つの項目が読めなくても（表が無い等）、残りの確認を止めない。 */
    static void run(Connection connection, List<Item> items, MigrationMode mode, Map<String, String> values,
                    MigratorEvidence evidence, String group) {
        for (Item item : items) {
            if (!item.appliesTo(mode)) {
                continue;
            }
            List<List<String>> actual;
            try {
                actual = MigratorConnections.rows(connection, item.sql());
            } catch (SQLException missing) {
                evidence.check(group, item.title(), false, "読めない（" + SafeFailure.describe(missing) + "）");
                continue;
            }
            if (item.recordOnly()) {
                evidence.observe(group, item.title(), item.observed(actual));
            } else {
                evidence.check(group, item.title(), item.matches(actual, values), item.observed(actual), item.fix());
            }
        }
    }

    private static boolean rowMatches(String expected, List<String> actual, Map<String, String> values) {
        List<String> columns = List.of(expected.split(Pattern.quote(COLUMN_SEPARATOR), -1));
        if (columns.size() != actual.size()) {
            return false;
        }
        for (int index = 0; index < columns.size(); index++) {
            String want = columns.get(index);
            for (Map.Entry<String, String> value : values.entrySet()) {
                want = want.replace("{" + value.getKey() + "}", value.getValue());
            }
            String got = actual.get(index);
            boolean same = want.equals(NULL) ? got == null
                    : want.startsWith(REGEX) ? got != null && Pattern.matches(want.substring(REGEX.length()), got)
                    : want.equals(got);
            if (!same) {
                return false;
            }
        }
        return true;
    }

    private static void require(boolean condition, String problem) {
        if (!condition) {
            throw new IllegalStateException("事後の確認の一覧の形が違います: " + problem);
        }
    }

    private static final class Builder {

        private final String title;
        private final List<String> expected = new ArrayList<>();
        private final StringBuilder sql = new StringBuilder();
        private String scope;
        private String fix;
        private boolean recordOnly;
        private boolean distinct;
        private boolean masked;

        private Builder(String title) {
            require(!title.isEmpty(), "@title が空です");
            this.title = title;
        }

        private void directive(String name, String value) {
            switch (name) {
                case "scope" -> {
                    require(scope == null && (value.equals("fresh") || value.equals("always")), "@scope: " + title);
                    scope = value;
                }
                case "expect" -> {
                    require(!value.isEmpty(), "@expect: " + title);
                    expected.add(value);
                }
                case "record" -> recordOnly = true;
                case "distinct" -> distinct = true;
                case "mask" -> masked = true;
                case "fix" -> {
                    require(fix == null && !value.isEmpty(), "@fix: " + title);
                    fix = value;
                }
                default -> require(false, "知らない指定 @" + name + ": " + title);
            }
        }

        private Item build() {
            require(scope != null, "@scope が無い: " + title);
            require(recordOnly == expected.isEmpty(), "@expect と @record はどちらか一方だけ: " + title);
            String statement = sql.substring(0, sql.length() - 1);
            require(statement.strip().startsWith("SELECT ") && !statement.contains(";"), "SELECT の文1つだけ: " + title);
            return new Item(title, scope.equals("fresh"), expected, recordOnly, distinct, masked, fix, statement);
        }
    }
}
