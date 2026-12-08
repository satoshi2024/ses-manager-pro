package com.ses.migrator;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DB を過去の時点に戻した後、古い instance にだけある（戻す時点より後に作られ、戻した DB では失われた）登録の一覧。外へ出た ID と番号を持つ表
 * だけを見る（保全の対象・外部システムへの公開の ID・契約書の保存先・請求書の番号）。出すのは ID・請求書の番号・状態・作成の時刻だけで、氏名などの
 * 個人情報は読まない。どちらの DB も読むだけ。
 */
final class LostRecords {

    /** 見る表（表の名前は固定。SQL に書く）。 */
    record Source(String table, String title, String use) {
    }

    static final String INVOICES = "t_invoice";

    static final List<Source> SOURCES = List.of(
            new Source("t_engineer", "要員", "保全の対象・外部システムへの公開の ID"),
            new Source("t_candidate", "候補者", "保全の対象"),
            new Source("sys_user", "login の account", "保全の対象"),
            new Source("t_bp_availability", "BP 要員の空き情報", "保全の対象"),
            new Source("m_customer", "顧客", "外部システムへの公開の ID"),
            new Source("t_project", "案件", "外部システムへの公開の ID"),
            new Source("t_contract", "契約", "外部システムへの公開の ID・契約書の PDF の保存先（contracts/<契約の ID>/）"),
            new Source(INVOICES, "請求書", "外部システムへの公開の ID・請求書の番号"));

    /**
     * 戻した DB の最大の ID より、この数だけ前の ID から比べる（戻す時点の直前に始まり、後に確定した登録は、戻した DB で ID が飛んで見えるため）。
     */
    static final int WINDOW = 1_000;
    /** 1つの表で、古い instance から読む行の上限（越える時は、戻す時点か比べる instance が違う）。 */
    static final int MAX_ROWS = 100_000;
    /** 1つの証拠の行に書く長さ（証拠の行は 1,200 文字で切られる）。 */
    static final int MAX_LINE = 1_000;
    /** 1つの表で証拠に書く ID の範囲の数の上限。 */
    static final int MAX_ITEMS = 5_000;

    private static final Pattern INVOICE_NO = Pattern.compile("(INV-([0-9]{4})([0-9]{2})-)([0-9]{1,9})");

    private LostRecords() {
    }

    /** 古い instance にだけある1行。 */
    record Row(long id, String createdAt, String invoiceNo, String status, boolean deleted) {
    }

    /**
     * 1つの表の結果。
     *
     * @param rows    古い instance にだけある行（ID の順）
     * @param missing どちらかの DB に表が無い
     * @param tooMany 古い instance から読む行が上限を越えた
     */
    record Found(Source source, List<Row> rows, boolean missing, boolean tooMany) {
    }

    /** 1つの表を比べる（読むだけ）。 */
    static Found compare(Source source, Connection restored, Connection old) throws SQLException {
        if (!exists(restored, source.table()) || !exists(old, source.table())) {
            return new Found(source, List.of(), true, false);
        }
        String oldMax = MigratorConnections.scalar(old, "SELECT MAX(id) FROM " + source.table());
        if (oldMax == null) {
            return new Found(source, List.of(), false, false);
        }
        long last = Long.parseLong(oldMax);
        String restoredMax = MigratorConnections.scalar(restored, "SELECT MAX(id) FROM " + source.table() + " WHERE id <= " + last);
        long from = Math.max(0, (restoredMax == null ? 0 : Long.parseLong(restoredMax)) - WINDOW);
        boolean invoices = INVOICES.equals(source.table());
        List<List<String>> oldRows = MigratorConnections.rows(old, "SELECT id, created_at" + (invoices ? ", invoice_no, status, deleted_flag" : "")
                + " FROM " + source.table() + " WHERE id > " + from + " AND id <= " + last + " ORDER BY id LIMIT " + (MAX_ROWS + 1));
        if (oldRows.size() > MAX_ROWS) {
            return new Found(source, List.of(), false, true);
        }
        Set<Long> present = new HashSet<>();
        for (List<String> row : MigratorConnections.rows(restored, "SELECT id FROM " + source.table() + " WHERE id > " + from + " AND id <= " + last)) {
            present.add(Long.parseLong(row.get(0)));
        }
        List<Row> lost = new ArrayList<>();
        for (List<String> row : oldRows) {
            long id = Long.parseLong(row.get(0));
            if (!present.contains(id)) {
                lost.add(invoices ? new Row(id, row.get(1), row.get(2), row.get(3), "1".equals(row.get(4)) || "true".equalsIgnoreCase(row.get(4)))
                        : new Row(id, row.get(1), null, null, false));
            }
        }
        return new Found(source, lost, false, false);
    }

    /** 最後の操作の記録の時刻（app の操作の記録の表の、最後の行。無ければ {@code null}）。どちらの instance に繋がったかの目安。 */
    static String lastOperationAt(Connection connection) throws SQLException {
        if (!exists(connection, "t_audit_log")) {
            return null;
        }
        return MigratorConnections.scalar(connection, "SELECT created_at FROM t_audit_log ORDER BY id DESC LIMIT 1");
    }

    /** 戻した DB の、その月の最後の請求書の番号（取り消した物を含む。app は次にこの続きを振る）。 */
    static String lastInvoiceNo(Connection restored, String prefix) throws SQLException {
        if (!INVOICE_NO.matcher(prefix + "0").matches()) {
            throw new IllegalArgumentException("請求書の番号の形が想定と違います");
        }
        return MigratorConnections.scalar(restored, "SELECT MAX(invoice_no) FROM " + INVOICES + " WHERE invoice_no LIKE '" + prefix + "%'");
    }

    /** 続く ID を範囲にまとめる（例 {@code 5012〜5100}）。 */
    static List<String> ranges(List<Long> ids) {
        List<String> ranges = new ArrayList<>();
        int index = 0;
        while (index < ids.size()) {
            long start = ids.get(index);
            long end = start;
            while (index + 1 < ids.size() && ids.get(index + 1) == end + 1) {
                end = ids.get(++index);
            }
            ranges.add(start == end ? Long.toString(start) : start + "〜" + end);
            index++;
        }
        return ranges;
    }

    /**
     * 請求書の番号を、番号の月と状態ごとにまとめる（key は {@code 2026-12（送付済）} の形。取り消した物は {@code （取消）} を足す）。続く番号は範囲に
     * まとめる（例 {@code INV-202612-0042〜0045}）。形の違う番号は {@code （形の違う番号）} にまとめる。
     */
    static Map<String, List<String>> invoiceNumbers(List<Row> rows) {
        Map<String, List<Row>> groups = new TreeMap<>();
        List<String> irregular = new ArrayList<>();
        for (Row row : rows) {
            Matcher number = row.invoiceNo() == null ? null : INVOICE_NO.matcher(row.invoiceNo());
            if (number == null || !number.matches()) {
                irregular.add(row.invoiceNo() == null ? "（番号なし）" : row.invoiceNo());
                continue;
            }
            String key = number.group(2) + "-" + number.group(3) + "（" + (row.status() == null ? "状態なし" : row.status())
                    + (row.deleted() ? "・取消" : "") + "）";
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        groups.forEach((key, members) -> {
            List<String> items = new ArrayList<>();
            members.sort((left, right) -> left.invoiceNo().compareTo(right.invoiceNo()));
            int index = 0;
            while (index < members.size()) {
                Matcher first = INVOICE_NO.matcher(members.get(index).invoiceNo());
                first.matches();
                long start = Long.parseLong(first.group(4));
                long end = start;
                String last = first.group(4);
                while (index + 1 < members.size()) {
                    Matcher next = INVOICE_NO.matcher(members.get(index + 1).invoiceNo());
                    if (!next.matches() || !next.group(1).equals(first.group(1)) || Long.parseLong(next.group(4)) != end + 1) {
                        break;
                    }
                    end++;
                    last = next.group(4);
                    index++;
                }
                items.add(start == end ? members.get(index).invoiceNo() : first.group(0) + "〜" + last);
                index++;
            }
            result.put(key, items);
        });
        if (!irregular.isEmpty()) {
            result.put("（形の違う番号）", irregular);
        }
        return result;
    }

    /** 番号の月ごとの、番号の頭（例 {@code INV-202612-}）。 */
    static Set<String> invoicePrefixes(List<Row> rows) {
        Set<String> prefixes = new java.util.TreeSet<>();
        for (Row row : rows) {
            Matcher number = row.invoiceNo() == null ? null : INVOICE_NO.matcher(row.invoiceNo());
            if (number != null && number.matches()) {
                prefixes.add(number.group(1));
            }
        }
        return prefixes;
    }

    /** 項目を、1行が {@value #MAX_LINE} 文字を越えないように「、」で繋いだ行に分ける。 */
    static List<String> lines(List<String> items) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String item : items) {
            if (line.length() > 0 && line.length() + 1 + item.length() > MAX_LINE) {
                lines.add(line.toString());
                line.setLength(0);
            }
            if (line.length() > 0) {
                line.append('、');
            }
            line.append(item);
        }
        if (line.length() > 0) {
            lines.add(line.toString());
        }
        return lines;
    }

    /** 表があるか（無い表の SQL の状態は {@code 42S02}。他の失敗は、そのまま失敗にする）。 */
    private static boolean exists(Connection connection, String table) throws SQLException {
        try {
            MigratorConnections.rows(connection, "SELECT 1 FROM " + table + " WHERE 1 = 0");
            return true;
        } catch (SQLException failure) {
            if ("42S02".equals(failure.getSQLState())) {
                return false;
            }
            throw failure;
        }
    }
}
