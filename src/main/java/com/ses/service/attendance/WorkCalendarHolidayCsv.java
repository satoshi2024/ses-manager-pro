package com.ses.service.attendance;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 祝日の一覧（CSV。日付,名称）の読取り。製品は祝日の一覧を持たないため、企業が用意した一覧（内閣府の CSV など）を貼り付ける。
 *
 * <ul>
 *   <li>日付は {@code 2027-01-01}・{@code 2027/1/1}・{@code 2027年1月1日}。区切りはコンマかタブ。名称は省いてよい。</li>
 *   <li>空行と、最初の行の見出し（数字で始まらない行）は読み飛ばす。読めない行は行番号を返す（黙って捨てない）。
 *       数字で始まる行が日付として読めなければ、見出しとはみなさず誤りとして返す。</li>
 *   <li>同じ日付が2回あれば、重なった行の行番号を返す（黙って後の名称で上書きしない。#1073）。</li>
 * </ul>
 */
public final class WorkCalendarHolidayCsv {

    /** 貼り付けられる文字数の上限（内閣府の CSV は約 2 万字）。 */
    public static final int MAX_LENGTH = 200_000;
    private static final int MAX_NAME_LENGTH = 100;
    private static final Pattern DATE = Pattern.compile(
            "^(\\d{4})\\s*(?:[-/.]|年)\\s*(\\d{1,2})\\s*(?:[-/.]|月)\\s*(\\d{1,2})\\s*日?$");

    private WorkCalendarHolidayCsv() {
    }

    /**
     * @param holidays 日付→名称（空の名称は空文字）
     * @param invalidLines 読めなかった行（1始まり）
     * @param duplicateLines 同じ日付が再び現れた行（1始まり。#1073）
     */
    public record Parsed(Map<LocalDate, String> holidays, List<Integer> invalidLines,
                         List<Integer> duplicateLines) {
        /** 重なりの検査が要らない呼出し向け。 */
        public Parsed(Map<LocalDate, String> holidays, List<Integer> invalidLines) {
            this(holidays, invalidLines, List.of());
        }
    }

    public static Parsed parse(String csv) {
        Map<LocalDate, String> holidays = new LinkedHashMap<>();
        List<Integer> invalid = new ArrayList<>();
        List<Integer> duplicates = new ArrayList<>();
        if (csv == null) {
            return new Parsed(holidays, invalid, duplicates);
        }
        String text = csv.startsWith("\uFEFF") ? csv.substring(1) : csv;
        String[] lines = text.split("\\r\\n|\\r|\\n", -1);
        boolean first = true;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            List<String> cells = cells(line);
            LocalDate date = date(cells.get(0));
            if (date == null) {
                // 見出しは数字で始まらない行だけ。数字で始まる読めない行は日付の誤りとして知らせる。
                if (!first || Character.isDigit(line.charAt(0))) {
                    invalid.add(i + 1);
                }
                first = false;
                continue;
            }
            first = false;
            if (holidays.containsKey(date)) {
                duplicates.add(i + 1);
                continue;
            }
            String name = cells.size() > 1 ? cells.get(1).trim() : "";
            holidays.put(date, name.length() <= MAX_NAME_LENGTH ? name : name.substring(0, MAX_NAME_LENGTH));
        }
        return new Parsed(holidays, invalid, duplicates);
    }

    /** 引用符（{@code "}）で囲んだ値に対応した分割。 */
    private static List<String> cells(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (!quoted && (c == ',' || c == '\t')) {
                cells.add(cell.toString());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        cells.add(cell.toString());
        return cells;
    }

    private static LocalDate date(String value) {
        Matcher matcher = DATE.matcher(value.trim());
        if (!matcher.matches()) {
            return null;
        }
        try {
            return LocalDate.of(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
                    Integer.parseInt(matcher.group(3)));
        } catch (DateTimeException e) {
            return null;
        }
    }
}
