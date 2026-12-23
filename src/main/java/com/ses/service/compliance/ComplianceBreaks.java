package com.ses.service.compliance;

import com.ses.entity.ComplianceBreakDetail;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 休憩（複数可）の純ロジック（#1024）。
 * 保存は append-only の t_compliance_break_detail（勤務開始からの offset 分）で、
 * 同じ保存で書いた行は event_id の接頭辞（保存ごとのID）を共有する。
 * 現在値は最後に書いた一式で、取消だけの一式は「休憩なし」を表す。
 * 複数休憩の行が無い旧契約は profile の1件の開始・終了をそのまま読む。
 */
public final class ComplianceBreaks {

    /** 休憩1件（時計の分整数。0=00:00）。 */
    public record BreakTime(int startMinute, int endMinute) {
        /** 休憩の長さ（分）。終了が開始以前なら翌日にまたがるものとして数える。 */
        public int durationMinutes() {
            int duration = endMinute - startMinute;
            return duration <= 0 ? duration + 1440 : duration;
        }
    }

    private ComplianceBreaks() {
    }

    /**
     * detail行から現在の一式を取り出す。行が無ければ null（旧1件の値へ倒す合図）。
     * 取消（CANCELLED）だけの一式は空リスト（休憩なしを明示した状態）。
     */
    public static List<BreakTime> currentFromDetails(List<ComplianceBreakDetail> rows,
                                                     Integer workStartMinute) {
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        ComplianceBreakDetail latest = rows.stream()
                .max(Comparator.comparing(ComplianceBreakDetail::getId,
                        Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElse(null);
        if (latest == null) {
            return null;
        }
        String setPrefix = setPrefix(latest.getEventId());
        List<ComplianceBreakDetail> current = rows.stream()
                .filter(row -> setPrefix.equals(setPrefix(row.getEventId())))
                .sorted(Comparator.comparing(ComplianceBreakDetail::getBreakNo,
                        Comparator.nullsFirst(Comparator.naturalOrder())))
                .toList();
        List<BreakTime> breaks = new ArrayList<>();
        for (ComplianceBreakDetail row : current) {
            if ("CANCELLED".equals(row.getEventType())) {
                continue;
            }
            breaks.add(new BreakTime(
                    clockMinute(row.getStartOffsetMinute(), workStartMinute),
                    clockMinute(row.getEndOffsetMinute(), workStartMinute)));
        }
        return breaks;
    }

    /** event_id の保存一式の接頭辞（最後の '-' の前）。形が違う旧行は全体を接頭辞にする。 */
    public static String setPrefix(String eventId) {
        if (eventId == null) {
            return "";
        }
        int separator = eventId.lastIndexOf('-');
        return separator > 0 ? eventId.substring(0, separator) : eventId;
    }

    /** 時計の分を勤務開始からの offset 分へ直す（夜勤の翌日休憩も正の offset になる）。 */
    public static int offsetMinute(int clockMinute, Integer workStartMinute) {
        int start = workStartMinute == null ? 0 : workStartMinute;
        int offset = clockMinute - start;
        return offset < 0 ? offset + 1440 : offset;
    }

    /** offset 分を時計の分へ戻す。 */
    public static int clockMinute(Integer offsetMinute, Integer workStartMinute) {
        int start = workStartMinute == null ? 0 : workStartMinute;
        int offset = offsetMinute == null ? 0 : offsetMinute;
        return Math.floorMod(start + offset, 1440);
    }

    /**
     * 帳票へ印字する休憩の値。1件ずつ時刻と長さを出し、最後に合計を出す。
     * 休憩が無ければ「なし」（空欄にしない）。
     */
    public static String format(List<BreakTime> breaks) {
        if (breaks == null || breaks.isEmpty()) {
            return "なし";
        }
        List<String> lines = new ArrayList<>();
        int total = 0;
        for (BreakTime breakTime : breaks) {
            lines.add(clock(breakTime.startMinute()) + "〜" + clock(breakTime.endMinute())
                    + "（" + breakTime.durationMinutes() + "分）");
            total += breakTime.durationMinutes();
        }
        lines.add("合計 " + total + "分");
        return String.join("\n", lines);
    }

    /** 分整数を HH:MM にする。 */
    public static String clock(Integer minute) {
        if (minute == null) {
            return null;
        }
        return String.format("%02d:%02d", minute / 60, minute % 60);
    }

    /** 旧1件の開始・終了から休憩リストを作る（どちらか欠ければ空）。 */
    public static List<BreakTime> fromLegacy(Integer breakStartMinute, Integer breakEndMinute) {
        if (breakStartMinute == null || breakEndMinute == null) {
            return List.of();
        }
        return List.of(new BreakTime(breakStartMinute, breakEndMinute));
    }
}
