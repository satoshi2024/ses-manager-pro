package com.ses.service.dispatch;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;

/**
 * 事業報告書（様式第11号）と年3報告の期限・丸めの計算（#1028）。
 *
 * <ul>
 *   <li>様式第11号の期限は毎年6月30日。土曜なら7月2日、日曜なら7月1日。</li>
 *   <li>7〜9面は6月1日の状況。6月1日が土曜なら6月3日、日曜なら6月2日。</li>
 *   <li>収支決算書（様式第12号）と関係派遣先派遣割合報告書（様式第12号-2）は
 *       事業年度が終わって3か月以内。</li>
 *   <li>業務別の料金・賃金は合計÷総労働時間×8、四捨五入。全業務の平均は
 *       業務ごとの平均の単純平均（時間の量で重み付けしない）。</li>
 *   <li>キャリアアップ訓練の1人あたり時間は小数点以下切捨て、第2面の訓練は
 *       小数第2位を四捨五入（小数第1位まで）。</li>
 *   <li>関係派遣先の割合は百分率で小数第2位以下切捨て（小数第1位まで）。
 *       法令の上限は80%（派遣法23条の2・施行規則18条の3第4項）。</li>
 * </ul>
 */
public final class DispatchAnnualReportCalculator {

    /** 関係派遣先への派遣割合の上限（%）。 */
    public static final BigDecimal RELATED_RATIO_LIMIT_PERCENT = new BigDecimal("80");

    private DispatchAnnualReportCalculator() {
    }

    /** 事業年度の範囲（始めの月・終わりの月）。fiscalYearは年度の始まる年。 */
    public static YearMonth[] fiscalPeriod(int fiscalYear, int fiscalYearEndMonth) {
        return DispatchMarginCalculator.fiscalPeriod(fiscalYear, fiscalYearEndMonth);
    }

    /** 報告対象期間の始めの日。 */
    public static LocalDate periodStartDate(int fiscalYear, int fiscalYearEndMonth) {
        return fiscalPeriod(fiscalYear, fiscalYearEndMonth)[0].atDay(1);
    }

    /** 報告対象期間の終わりの日（事業年度の末日）。 */
    public static LocalDate periodEndDate(int fiscalYear, int fiscalYearEndMonth) {
        return DispatchMarginCalculator.fiscalPeriodEndDate(fiscalYear, fiscalYearEndMonth);
    }

    /**
     * 様式第11号を提出する年。事業年度が終わった後の最初の6月30日が期限になる年。
     * 末月が1〜5月なら期間の終わりの年、6〜12月なら翌年。
     */
    public static int formYear(int fiscalYear, int fiscalYearEndMonth) {
        LocalDate end = periodEndDate(fiscalYear, fiscalYearEndMonth);
        return fiscalYearEndMonth < 6 ? end.getYear() : end.getYear() + 1;
    }

    /** 様式第11号の提出期限（6月30日。土曜は7月2日、日曜は7月1日）。 */
    public static LocalDate form11Deadline(int formYear) {
        LocalDate june30 = LocalDate.of(formYear, 6, 30);
        if (june30.getDayOfWeek() == DayOfWeek.SATURDAY) {
            return LocalDate.of(formYear, 7, 2);
        }
        if (june30.getDayOfWeek() == DayOfWeek.SUNDAY) {
            return LocalDate.of(formYear, 7, 1);
        }
        return june30;
    }

    /** 7〜9面の状況の日（6月1日。土曜は6月3日、日曜は6月2日）。 */
    public static LocalDate june1AsOf(int formYear) {
        LocalDate june1 = LocalDate.of(formYear, 6, 1);
        if (june1.getDayOfWeek() == DayOfWeek.SATURDAY) {
            return LocalDate.of(formYear, 6, 3);
        }
        if (june1.getDayOfWeek() == DayOfWeek.SUNDAY) {
            return LocalDate.of(formYear, 6, 2);
        }
        return june1;
    }

    /** 収支決算書・関係派遣先派遣割合報告書の期限（事業年度の終わりから3か月後の月末）。 */
    public static LocalDate fiscalDeadline(int fiscalYear, int fiscalYearEndMonth) {
        return YearMonth.from(periodEndDate(fiscalYear, fiscalYearEndMonth))
                .plusMonths(3).atEndOfMonth();
    }

    /** 8時間あたりの平均（合計÷総労働時間×8、四捨五入）。時間が0ならnull。 */
    public static Long average8h(BigDecimal total, BigDecimal hours) {
        if (total == null || hours == null || hours.signum() <= 0) {
            return null;
        }
        return total.multiply(BigDecimal.valueOf(8))
                .divide(hours, 0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    /** 全業務の平均（業務ごとの平均の単純平均、四捨五入）。対象が無ければnull。 */
    public static Long simpleAverage(List<Long> averages) {
        List<Long> values = averages.stream().filter(v -> v != null).toList();
        if (values.isEmpty()) {
            return null;
        }
        BigDecimal sum = values.stream().map(BigDecimal::valueOf)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.divide(BigDecimal.valueOf(values.size()), 0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    /** キャリアアップ訓練の1人あたり時間（小数点以下切捨て）。人数0ならnull。 */
    public static BigDecimal careerTrainingHoursPerPerson(BigDecimal totalHours, int persons) {
        if (totalHours == null || persons <= 0) {
            return null;
        }
        return totalHours.divide(BigDecimal.valueOf(persons), 0, RoundingMode.DOWN);
    }

    /** 第2面の訓練の1人あたり時間（小数第2位を四捨五入し小数第1位まで）。人数0ならnull。 */
    public static BigDecimal face2TrainingHoursPerPerson(BigDecimal totalHours, int persons) {
        if (totalHours == null || persons <= 0) {
            return null;
        }
        return totalHours.divide(BigDecimal.valueOf(persons), 1, RoundingMode.HALF_UP);
    }

    /**
     * 関係派遣先の割合（%）。（関係派遣先の時間−60歳以上の定年退職者分の手入力除外）
     * ÷全部の時間×100、小数第2位以下切捨て。全時間が0ならnull（実績なし）。
     */
    public static BigDecimal relatedRatioPercent(BigDecimal relatedHours,
                                                 BigDecimal excludedRetireeHours,
                                                 BigDecimal totalHours) {
        if (totalHours == null || totalHours.signum() <= 0) {
            return null;
        }
        BigDecimal numerator = nz(relatedHours).subtract(nz(excludedRetireeHours));
        if (numerator.signum() < 0) {
            numerator = BigDecimal.ZERO;
        }
        return numerator.multiply(BigDecimal.valueOf(100))
                .divide(totalHours, 1, RoundingMode.DOWN);
    }

    /** 税抜き金額を税込みへ換算する（円単位、四捨五入）。 */
    public static BigDecimal taxIncluded(BigDecimal amount, BigDecimal taxRatePercent) {
        if (amount == null) {
            return BigDecimal.ZERO;
        }
        return amount.multiply(BigDecimal.ONE.add(nz(taxRatePercent).movePointLeft(2)))
                .setScale(0, RoundingMode.HALF_UP);
    }

    /**
     * 期間（開始日・終了日。終了日も含む）を足して1年以上か（#1521）。
     * 重なる期間・続いている期間は1つにまとめ、空白は足さない。
     * 月数は暦で数える。離れた期間を足すときだけ、月に満たない日数を合わせて30日で1か月とする。
     */
    public static boolean totalsOneYear(List<LocalDate[]> periods) {
        List<LocalDate[]> sorted = periods.stream()
                .filter(p -> p[0] != null && p[1] != null && !p[1].isBefore(p[0]))
                .sorted(Comparator.comparing(p -> p[0]))
                .toList();
        long months = 0;
        long days = 0;
        boolean separated = false;
        LocalDate start = null;
        LocalDate next = null;
        for (LocalDate[] period : sorted) {
            if (next != null && !period[0].isAfter(next)) {
                next = max(next, period[1].plusDays(1));
                continue;
            }
            if (start != null) {
                separated = true;
                long whole = ChronoUnit.MONTHS.between(start, next);
                months += whole;
                days += ChronoUnit.DAYS.between(start.plusMonths(whole), next);
            }
            start = period[0];
            next = period[1].plusDays(1);
        }
        if (start != null) {
            long whole = ChronoUnit.MONTHS.between(start, next);
            months += whole;
            days += ChronoUnit.DAYS.between(start.plusMonths(whole), next);
        }
        return months + (separated ? days / 30 : 0) >= 12;
    }

    private static LocalDate max(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? a : b;
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
