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
 * だけを見る（保全の対象・外部システムへの公開の ID・契約書の保存先・請求書・契約・見積・受注・お問い合わせの番号）。出すのは ID・番号・状態・
 * 作成の時刻だけで、氏名などの個人情報は読まない。どちらの DB も読むだけ。
 */
final class LostRecords {

    /**
     * その月の最後の番号の次を振る番号（形は {@code <頭>-<年><月>-<4 桁>}。月は番号の中の年月で、app の採番と同じ。ID の続きとは別に続くので、
     * ID の続きを進めても巻き戻ったまま）。
     *
     * @param column  番号の列
     * @param head    番号の頭（{@code INV}・{@code C} など）
     * @param title   一覧の行の名前（{@code 請求書の番号} など）
     * @param status  状態の列（無ければ {@code null}）
     * @param deleted 論理削除の行に付ける語（論理削除の列が無ければ {@code null}）
     * @param counter 次の番号を、月ごとの採番の表（{@code t_service_request_sequence}）の最後の番号から振る
     * @param fourDigits 最後の番号に、頭の後が 4 桁の数字の番号だけを数える（契約の番号。画面と API から手で入れられるので、app の採番は形の違う
     *                   番号を数えない。{@code ContractMapper.selectMaxContractNoIncludingDeleted} と同じ範囲）
     */
    record Numbering(String column, String head, String title, String status, String deleted, boolean counter, boolean fourDigits) {

        Pattern pattern() {
            return Pattern.compile("(" + head + "-([0-9]{4})([0-9]{2})-)([0-9]{1,9})");
        }
    }

    /** 見る表（表の名前は固定。SQL に書く）。番号を持たない表は {@code numbering} が {@code null}。 */
    record Source(String table, String title, String use, Numbering numbering) {

        Source(String table, String title, String use) {
            this(table, title, use, null);
        }
    }

    static final String INVOICES = "t_invoice";
    /** お問い合わせの番号の、月ごとの採番の表（tenant と月ごとの最後の番号）。 */
    static final String REQUEST_COUNTER = "t_service_request_sequence";

    static final Numbering INVOICE_NO = new Numbering("invoice_no", "INV", "請求書の番号", "status", "取消", false, false);
    static final Numbering CONTRACT_NO = new Numbering("contract_no", "C", "契約の番号", "status", "削除", false, true);
    static final Numbering QUOTATION_NO = new Numbering("quotation_no", "Q", "見積の番号", "status", "削除", false, false);
    static final Numbering ORDER_NO = new Numbering("order_no", "O", "受注の番号", "status", "削除", false, false);
    static final Numbering REQUEST_NO = new Numbering("request_no", "REQ", "お問い合わせの番号", null, null, true, false);

    static final List<Source> SOURCES = List.of(
            new Source("t_engineer", "要員", "保全の対象・外部システムへの公開の ID"),
            new Source("t_candidate", "候補者", "保全の対象"),
            new Source("sys_user", "login の account", "保全の対象"),
            new Source("t_bp_availability", "BP 要員の空き情報", "保全の対象"),
            new Source("m_customer", "顧客", "外部システムへの公開の ID"),
            new Source("t_project", "案件", "外部システムへの公開の ID"),
            new Source("t_contract", "契約", "外部システムへの公開の ID・契約書の PDF の保存先（contracts/<契約の ID>/）・契約の番号", CONTRACT_NO),
            new Source(INVOICES, "請求書", "外部システムへの公開の ID・請求書の番号", INVOICE_NO),
            new Source("t_quotation", "見積", "見積の番号", QUOTATION_NO),
            new Source("t_sales_order", "受注", "受注の番号", ORDER_NO),
            new Source("t_service_request", "お問い合わせ", "お問い合わせの番号（顧客の portal に出る）", REQUEST_NO));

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

    private LostRecords() {
    }

    /** 古い instance にだけある1行（番号・状態・論理削除は、番号を持つ表だけ）。 */
    record Row(long id, String createdAt, String number, String status, boolean deleted) {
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
        Numbering numbering = source.numbering();
        List<List<String>> oldRows = MigratorConnections.rows(old, "SELECT id, created_at" + (numbering == null ? ""
                : ", " + numbering.column() + ", " + (numbering.status() == null ? "NULL" : numbering.status()) + ", "
                + (numbering.deleted() == null ? "0" : "deleted_flag"))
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
                lost.add(numbering != null ? new Row(id, row.get(1), row.get(2), row.get(3), "1".equals(row.get(4)) || "true".equalsIgnoreCase(row.get(4)))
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

    /**
     * 戻した DB の、その月の最後の番号（論理削除した物を含む。app は次にこの続きを振る）。無ければ {@code null}。お問い合わせの番号は、app と同じく
     * 月ごとの採番の表の最後の番号から作る（DB 全体の最大。tenant が 1 つの時だけ正しいので、呼ぶ側が {@link #tenants} で確かめる）。契約の番号は、
     * app と同じく頭の後が 4 桁の数字の番号だけを数える（{@link Numbering#fourDigits}。手で入れた形の違う番号を最後の番号として出さない）。
     */
    static String lastNumber(Connection restored, Source source, String prefix) throws SQLException {
        Numbering numbering = source.numbering();
        Matcher form = numbering.pattern().matcher(prefix + "0");
        if (!form.matches()) {
            throw new IllegalArgumentException(numbering.title() + "の形が想定と違います");
        }
        if (numbering.counter()) {
            String last = MigratorConnections.scalar(restored, "SELECT MAX(last_number) FROM " + REQUEST_COUNTER + " WHERE request_month = '"
                    + form.group(2) + form.group(3) + "'");
            return last == null || Long.parseLong(last) < 1 ? null : prefix + String.format("%04d", Long.parseLong(last));
        }
        String column = numbering.column();
        return MigratorConnections.scalar(restored, "SELECT MAX(" + column + ") FROM " + source.table() + " WHERE " + column + " LIKE '" + prefix + "%'"
                + (numbering.fourDigits() ? " AND CHAR_LENGTH(" + column + ") = " + (prefix.length() + 4) + " AND " + column + " REGEXP '[0-9]{4}$'" : ""));
    }

    /** 表にある tenant の数（お問い合わせの番号は tenant ごとに振られるので、2 つ以上なら DB 全体では数えられない）。 */
    static long tenants(Connection connection, String table) throws SQLException {
        String count = MigratorConnections.scalar(connection, "SELECT COUNT(DISTINCT tenant_id) FROM " + table);
        return count == null ? 0 : Long.parseLong(count);
    }

    /** 番号の頭の月（例 {@code INV-202612-} は {@code 2026-12}）。 */
    static String month(Numbering numbering, String prefix) {
        Matcher form = numbering.pattern().matcher(prefix + "0");
        if (!form.matches()) {
            throw new IllegalArgumentException(numbering.title() + "の形が想定と違います");
        }
        return form.group(2) + "-" + form.group(3);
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
     * 番号を、番号の月と状態ごとにまとめる（key は {@code 2026-12（送付済）} の形。論理削除した物は {@code ・取消} などの語を足す。状態の列が無い
     * 表は月だけ）。続く番号は範囲にまとめる（例 {@code INV-202612-0042〜0045}）。形の違う番号は {@code （形の違う番号）} にまとめる。
     */
    static Map<String, List<String>> numbers(Numbering numbering, List<Row> rows) {
        Pattern pattern = numbering.pattern();
        Map<String, List<Row>> groups = new TreeMap<>();
        List<String> irregular = new ArrayList<>();
        for (Row row : rows) {
            Matcher number = row.number() == null ? null : pattern.matcher(row.number());
            if (number == null || !number.matches()) {
                irregular.add(row.number() == null ? "（番号なし）" : row.number());
                continue;
            }
            String state = numbering.status() == null ? "" : row.status() == null ? "状態なし" : row.status();
            if (row.deleted() && numbering.deleted() != null) {
                state = state.isEmpty() ? numbering.deleted() : state + "・" + numbering.deleted();
            }
            String key = number.group(2) + "-" + number.group(3) + (state.isEmpty() ? "" : "（" + state + "）");
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        groups.forEach((key, members) -> {
            List<String> items = new ArrayList<>();
            members.sort((left, right) -> left.number().compareTo(right.number()));
            int index = 0;
            while (index < members.size()) {
                Matcher first = pattern.matcher(members.get(index).number());
                first.matches();
                long start = Long.parseLong(first.group(4));
                long end = start;
                String last = first.group(4);
                while (index + 1 < members.size()) {
                    Matcher next = pattern.matcher(members.get(index + 1).number());
                    if (!next.matches() || !next.group(1).equals(first.group(1)) || Long.parseLong(next.group(4)) != end + 1) {
                        break;
                    }
                    end++;
                    last = next.group(4);
                    index++;
                }
                items.add(start == end ? members.get(index).number() : first.group(0) + "〜" + last);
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
    static Set<String> prefixes(Numbering numbering, List<Row> rows) {
        Pattern pattern = numbering.pattern();
        Set<String> prefixes = new java.util.TreeSet<>();
        for (Row row : rows) {
            Matcher number = row.number() == null ? null : pattern.matcher(row.number());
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
