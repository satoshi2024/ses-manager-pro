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
 *   <li>空行と、最初の行の見出し（日付でない行）は読み飛ばす。2行目以降の読めない行は行番号を返す（黙って捨てない）。</li>
 *   <li>同じ日付が2回あれば後の名称を使う。</li>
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

    /** @param holidays 日付→名称（空の名称は空文字） @param invalidLines 読めなかった行（1始まり） */
    public record Parsed(Map<LocalDate, String> holidays, List<Integer> invalidLines) {
    }

    public static Parsed parse(String csv) {
        Map<LocalDate, String> holidays = new LinkedHashMap<>();
        List<Integer> invalid = new ArrayList<>();
        if (csv == null) {
            return new Parsed(holidays, invalid);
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
                if (!first) {
                    invalid.add(i + 1);
                }
                first = false;
                continue;
            }
            first = false;
            String name = cells.size() > 1 ? cells.get(1).trim() : "";
            holidays.put(date, name.length() <= MAX_NAME_LENGTH ? name : name.substring(0, MAX_NAME_LENGTH));
        }
        return new Parsed(holidays, invalid);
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
