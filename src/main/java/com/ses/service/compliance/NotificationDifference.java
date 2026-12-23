package com.ses.service.compliance;

import com.ses.entity.ContractComplianceSnapshot;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;

/**
 * 派遣先通知書の「契約と違う就業条件」（#1024）。
 * 最後に交付した個別契約書の snapshot と通知の snapshot を比べて、
 * 違う項目だけを「項目名：個別契約書の値 → 通知の値」で出す。
 * 違いが無ければ「なし」。比べた結果は snapshot へ固定し、
 * t_notification_difference_history は使わない。
 */
public final class NotificationDifference {

    /** 個別契約書の交付記録がまだ無いときの値（比べられないことを隠さない）。 */
    public static final String NO_BASELINE = "個別契約書の交付記録がないため比較できません";

    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("yyyy年M月d日（E）", Locale.JAPANESE);

    /** 比べる項目（就業条件に関わるもの）。項目名は日本語の法令の言い方。 */
    private record Field(String label, Function<ContractComplianceSnapshot, String> value) {
    }

    private static final List<Field> FIELDS = List.of(
            new Field("派遣期間（開始）", s -> date(s.getDispatchFrom())),
            new Field("派遣期間（終了）", s -> date(s.getDispatchTo())),
            new Field("就業場所の名称", ContractComplianceSnapshot::getWorkplaceName),
            new Field("就業場所の所在地", ContractComplianceSnapshot::getWorkplaceAddress),
            new Field("就業場所の電話", ContractComplianceSnapshot::getWorkplacePhone),
            new Field("組織単位", ContractComplianceSnapshot::getOrganizationUnit),
            new Field("業務内容", ContractComplianceSnapshot::getWorkDescription),
            new Field("始業時刻", s -> ComplianceBreaks.clock(s.getWorkStartMinute())),
            new Field("終業時刻", NotificationDifference::workEnd),
            new Field("休憩時間", ContractComplianceSnapshot::getBreakDetailsSnapshot),
            new Field("就業曜日", ContractComplianceSnapshot::getWorkDayCode),
            new Field("休日", ContractComplianceSnapshot::getHolidayCalendarCode),
            new Field("指揮命令者", s -> person(s.getCommandPersonDepartment(),
                    s.getCommandPersonTitle(), s.getCommandPersonName(), s.getCommandPersonPhone())),
            new Field("派遣先責任者", s -> person(s.getClientResponsibleDepartment(),
                    s.getClientResponsibleTitle(), s.getClientResponsibleName(),
                    s.getClientResponsiblePhone())),
            new Field("派遣元責任者", s -> person(s.getDispatchResponsibleDepartment(),
                    s.getDispatchResponsibleTitle(), s.getDispatchResponsibleName(),
                    s.getDispatchResponsiblePhone())),
            new Field("1日の時間外労働の限度", s -> hours(s.getOvertimeDailyLimit())),
            new Field("1か月の時間外労働の限度", s -> hours(s.getOvertimeMonthlyLimit())),
            new Field("1年の時間外労働の限度", s -> hours(s.getOvertimeYearlyLimit())));

    private NotificationDifference() {
    }

    /**
     * 差異の印字値。baseline が無ければ比較できない旨を返す。
     * 違う項目が無ければ「なし」。
     */
    public static String compare(ContractComplianceSnapshot baseline,
                                 ContractComplianceSnapshot current) {
        if (baseline == null) {
            return NO_BASELINE;
        }
        List<String> differences = new ArrayList<>();
        for (Field field : FIELDS) {
            String before = field.value().apply(baseline);
            String after = field.value().apply(current);
            if (!Objects.equals(blankToNull(before), blankToNull(after))) {
                differences.add(field.label() + "：" + display(before) + " → " + display(after));
            }
        }
        return differences.isEmpty() ? "なし" : String.join("\n", differences);
    }

    private static String workEnd(ContractComplianceSnapshot s) {
        String end = ComplianceBreaks.clock(s.getWorkEndMinute());
        if (end == null) {
            return null;
        }
        return Integer.valueOf(1).equals(s.getWorkSpanNextDayFlag())
                ? "翌" + end.replaceFirst("^0", "") : end;
    }

    private static String person(String department, String title, String name, String phone) {
        List<String> parts = new ArrayList<>();
        for (String part : new String[]{department, title, name}) {
            if (part != null && !part.isBlank()) {
                parts.add(part.trim());
            }
        }
        String joined = String.join(" ", parts);
        if (phone != null && !phone.isBlank()) {
            joined = joined.isEmpty() ? "電話：" + phone.trim()
                    : joined + "（電話：" + phone.trim() + "）";
        }
        return joined.isEmpty() ? null : joined;
    }

    private static String date(LocalDate value) {
        return value == null ? null : value.format(DATE);
    }

    private static String hours(Integer value) {
        return value == null ? null : value + "時間";
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String display(String value) {
        return value == null || value.isBlank() ? "（空欄）" : value.trim();
    }
}
