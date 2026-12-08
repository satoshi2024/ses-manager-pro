package com.ses.migrator;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 表ごとの ID の続き（AUTO_INCREMENT）。DB を過去の時点に戻すと、続きも戻した時点の値に戻り、その後に作られて失われた行の ID が、別の行に
 * もう一度振られる（保全の対象・外部システムへの公開の ID・契約書の保存先が、その ID を使う）。ここでは、戻した DB の続きを、戻す前の値より
 * 先へ進める先を決める（決め方は {@link #plan}）。
 */
final class IdCounters {

    /** 表と、その AUTO_INCREMENT の列（system の表・view を除く。名前の順）。 */
    static final String COUNTERS_SQL = "SELECT t.TABLE_NAME, c.COLUMN_NAME, c.DATA_TYPE, c.COLUMN_TYPE, t.AUTO_INCREMENT "
            + "FROM information_schema.TABLES t JOIN information_schema.COLUMNS c "
            + "ON c.TABLE_SCHEMA = t.TABLE_SCHEMA AND c.TABLE_NAME = t.TABLE_NAME "
            + "WHERE t.TABLE_SCHEMA = DATABASE() AND t.TABLE_TYPE = 'BASE TABLE' AND c.EXTRA LIKE '%auto_increment%' "
            + "ORDER BY t.TABLE_NAME";

    /** 表・列の名前として受け付ける形（引用符で囲んで SQL に書くため、それ以外は読まずに拒む）。 */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_$]{1,64}");

    private IdCounters() {
    }

    /**
     * 1つの表の続き。
     *
     * @param next 次に振られる ID（{@code information_schema} の {@code AUTO_INCREMENT}。読めなければ {@code null}）
     * @param max  今ある最大の ID（行が無ければ {@code null}）
     */
    record Counter(String table, String column, String dataType, boolean unsigned, Long next, Long max) {
    }

    /**
     * 1つの表の進め方。
     *
     * @param restored 戻した DB の続き
     * @param old      比べた古い instance の続き（比べない・その表が無い時は {@code null}）
     * @param target   進める先（{@code fits} が {@code false} の時は意味を持たない）
     * @param fits     進める先が、列の型の上限に収まる
     */
    record Step(Counter restored, Counter old, long target, boolean fits) {

        /** 今の続き（読めなければ 0）。 */
        long before() {
            return restored.next() == null ? 0 : restored.next();
        }

        /** 変える必要があるか（今の続きが、既に進める先以上なら変えない。何度実行しても同じ結果にする）。 */
        boolean change() {
            return fits && before() < target;
        }
    }

    /** {@code information_schema} の値を、cache ではなく今の値で読む（AUTO_INCREMENT は既定で最大 1 日古い値が返る）。 */
    static void fresh(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET SESSION information_schema_stats_expiry = 0");
        }
    }

    /** 接続した schema の全ての表の続きと、最大の ID を読む（読むだけ）。 */
    static List<Counter> read(Connection connection) throws SQLException {
        fresh(connection);
        List<Counter> counters = new ArrayList<>();
        for (List<String> row : MigratorConnections.rows(connection, COUNTERS_SQL)) {
            String table = row.get(0);
            String column = row.get(1);
            String max = MigratorConnections.scalar(connection, "SELECT MAX(" + quote(column) + ") FROM " + quote(table));
            counters.add(new Counter(table, column, row.get(2).toLowerCase(Locale.ROOT), row.get(3).toLowerCase(Locale.ROOT).contains("unsigned"),
                    number(row.get(4)), number(max)));
        }
        return counters;
    }

    /** 表・列の名前を SQL に書く形にする（決めた形の外の名前は書かない）。 */
    static String quote(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("表か列の名前の形が想定と違います");
        }
        return "`" + name + "`";
    }

    /** 続きを進める文。 */
    static String alter(Step step) {
        return "ALTER TABLE " + quote(step.restored().table()) + " AUTO_INCREMENT = " + step.target();
    }

    /** 列の型の上限（整数でない型は -1。進められないものとして拒む）。unsigned の bigint は long の上限に丸める。 */
    static long typeMax(String dataType, boolean unsigned) {
        return switch (dataType == null ? "" : dataType.toLowerCase(Locale.ROOT)) {
            case "tinyint" -> unsigned ? 255L : 127L;
            case "smallint" -> unsigned ? 65_535L : 32_767L;
            case "mediumint" -> unsigned ? 16_777_215L : 8_388_607L;
            case "int", "integer" -> unsigned ? 4_294_967_295L : 2_147_483_647L;
            case "bigint" -> Long.MAX_VALUE;
            default -> -1L;
        };
    }

    /**
     * 進める先を決める。進める先は「戻した DB の最大の ID ＋1」と、比べた古い instance の「続き」「最大の ID ＋1」のうち最も大きい値に、余裕の値を
     * 足した物。戻した DB の今の続きは使わない（使うと、実行の度に余裕の分だけ進み、同じ命令を繰り返した時に同じ結果にならない）。今の続きが既に
     * 進める先以上の表は変えない。
     *
     * @param old 比べた古い instance の続き（表の名前で引く。比べない時は空）
     */
    static List<Step> plan(List<Counter> restored, Map<String, Counter> old, long margin) {
        List<Step> steps = new ArrayList<>();
        for (Counter counter : restored) {
            Counter before = old.get(counter.table());
            long base = plusOne(counter.max());
            if (before != null) {
                base = Math.max(base, before.next() == null ? 0 : before.next());
                base = Math.max(base, plusOne(before.max()));
            }
            long target;
            boolean fits;
            try {
                target = Math.addExact(base, margin);
                fits = target <= typeMax(counter.dataType(), counter.unsigned());
            } catch (ArithmeticException overflow) {
                target = Long.MAX_VALUE;
                fits = false;
            }
            steps.add(new Step(counter, before, target, fits));
        }
        return steps;
    }

    private static long plusOne(Long max) {
        if (max == null) {
            return 1;
        }
        return max == Long.MAX_VALUE ? Long.MAX_VALUE : Math.max(1, max + 1);
    }

    private static Long number(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.strip());
        } catch (NumberFormatException tooLarge) {
            // unsigned の bigint の上限に近い値。進められない物として扱う
            return Long.MAX_VALUE;
        }
    }
}
