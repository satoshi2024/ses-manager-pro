package com.ses.service.dispatch;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;

/**
 * マージン率等の計算（#1027、派遣法23条5項・施行規則18条の2）。
 * 平均額は「合計 ÷ 労働時間の合計 × 8」（1人1日8時間換算）で小数点以下を
 * 四捨五入し、マージン率は四捨五入した後の2つの平均額から計算して
 * 小数第1位まで（第2位を四捨五入）とする。公開した数字だけで検算できる。
 * 労働時間の合計が0のときは0で割らず「実績なし」とする。
 */
public final class DispatchMarginCalculator {

    private static final BigDecimal EIGHT = new BigDecimal("8");
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private DispatchMarginCalculator() {
    }

    /** 計算結果。実績なしのとき平均額・マージン率はnull。 */
    public record Result(boolean noResult, Long feeAverage, Long wageAverage, BigDecimal marginRate) {
    }

    /**
     * 料金・賃金の平均額とマージン率を計算する。
     * 賃金の平均額は賃金の対象労働時間で割る（賃金月次に入れた時間）。
     * 料金側の労働時間が0なら実績なし。賃金側の時間が0で料金側がある場合は
     * 賃金の平均額を出せないため、呼び出し側で確定を止める前提で
     * ここでも実績なし扱いにはせず賃金平均・率をnullにする。
     */
    public static Result calculate(BigDecimal feeTotal, BigDecimal feeHours,
                                   BigDecimal wageTotal, BigDecimal wageHours) {
        if (feeHours == null || feeHours.signum() == 0) {
            return new Result(true, null, null, null);
        }
        long feeAverage = averagePerDay(feeTotal, feeHours);
        if (wageHours == null || wageHours.signum() == 0) {
            return new Result(false, feeAverage, null, null);
        }
        long wageAverage = averagePerDay(wageTotal, wageHours);
        return new Result(false, feeAverage, wageAverage, marginRate(feeAverage, wageAverage));
    }

    /** 合計 ÷ 労働時間 × 8 を円単位で四捨五入する（0.5円は切り上げ）。 */
    public static long averagePerDay(BigDecimal total, BigDecimal hours) {
        return total.multiply(EIGHT)
                .divide(hours, 0, RoundingMode.HALF_UP)
                .longValueExact();
    }

    /** （料金の平均 − 賃金の平均）÷ 料金の平均 × 100。小数第1位まで（0.05は切り上げ）。 */
    public static BigDecimal marginRate(long feeAverage, long wageAverage) {
        if (feeAverage == 0) {
            return null;
        }
        return BigDecimal.valueOf(feeAverage - wageAverage)
                .multiply(HUNDRED)
                .divide(BigDecimal.valueOf(feeAverage), 1, RoundingMode.HALF_UP);
    }

    /**
     * 事業年度の月範囲。{@code fiscalYear} は年度の始まる年で、
     * 末月が12月のときだけその年の1〜12月になる。
     * 例: 末月3月・2026年度 → 2026-04〜2027-03。
     */
    public static YearMonth[] fiscalPeriod(int fiscalYear, int fiscalYearEndMonth) {
        YearMonth end = fiscalYearEndMonth == 12
                ? YearMonth.of(fiscalYear, 12)
                : YearMonth.of(fiscalYear + 1, fiscalYearEndMonth);
        return new YearMonth[]{end.minusMonths(11), end};
    }

    /** 事業年度の終わりの日（末月の末日）。 */
    public static LocalDate fiscalPeriodEndDate(int fiscalYear, int fiscalYearEndMonth) {
        return fiscalPeriod(fiscalYear, fiscalYearEndMonth)[1].atEndOfMonth();
    }

    /** 6月1日の数を使うときの基準日（事業年度の終わり以後の最初の6月1日）。 */
    public static LocalDate juneFirstAsOf(int fiscalYear, int fiscalYearEndMonth) {
        LocalDate end = fiscalPeriodEndDate(fiscalYear, fiscalYearEndMonth);
        LocalDate juneFirst = LocalDate.of(end.getYear(), 6, 1);
        return juneFirst.isBefore(end) ? juneFirst.plusYears(1) : juneFirst;
    }
}
