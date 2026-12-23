package com.ses.service.dispatch;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 事業報告書の期限・丸め（#1028）。
 * 様式第11号は6月30日（土曜7月2日・日曜7月1日）、7〜9面は6月1日
 * （土曜6月3日・日曜6月2日）、全業務平均は単純平均、訓練の丸めは面で違う、
 * 関係派遣先の割合は百分率で小数第2位以下切捨て。
 */
class DispatchAnnualReportCalculatorTest {

    @Test
    void 様式第11号の期限は6月30日で土日は繰り下がる() {
        // 2027-06-30は水曜
        assertThat(DispatchAnnualReportCalculator.form11Deadline(2027))
                .isEqualTo(LocalDate.of(2027, 6, 30));
        // 2029-06-30は土曜 → 7月2日
        assertThat(DispatchAnnualReportCalculator.form11Deadline(2029))
                .isEqualTo(LocalDate.of(2029, 7, 2));
        // 2030-06-30は日曜 → 7月1日
        assertThat(DispatchAnnualReportCalculator.form11Deadline(2030))
                .isEqualTo(LocalDate.of(2030, 7, 1));
    }

    @Test
    void 六月一日の状況の日は土日で繰り下がる() {
        // 2027-06-01は火曜
        assertThat(DispatchAnnualReportCalculator.june1AsOf(2027))
                .isEqualTo(LocalDate.of(2027, 6, 1));
        // 2030-06-01は土曜 → 6月3日
        assertThat(DispatchAnnualReportCalculator.june1AsOf(2030))
                .isEqualTo(LocalDate.of(2030, 6, 3));
        // 2025-06-01は日曜 → 6月2日
        assertThat(DispatchAnnualReportCalculator.june1AsOf(2025))
                .isEqualTo(LocalDate.of(2025, 6, 2));
    }

    @Test
    void 収支決算書と関係派遣先の期限は事業年度終了から3か月() {
        // 30日・28日で終わる月も、3か月後の月末になる
        assertThat(DispatchAnnualReportCalculator.fiscalDeadline(2026, 9).getDayOfMonth()).isEqualTo(31);
        assertThat(DispatchAnnualReportCalculator.fiscalDeadline(2026, 9).getMonthValue()).isEqualTo(12);
        assertThat(DispatchAnnualReportCalculator.fiscalDeadline(2026, 2).getDayOfMonth()).isEqualTo(31);
        assertThat(DispatchAnnualReportCalculator.fiscalDeadline(2026, 2).getMonthValue()).isEqualTo(5);
        assertThat(DispatchAnnualReportCalculator.fiscalDeadline(2026, 3))
                .isEqualTo(LocalDate.of(2027, 6, 30));
        assertThat(DispatchAnnualReportCalculator.fiscalDeadline(2026, 12))
                .isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(DispatchAnnualReportCalculator.formYear(2026, 3)).isEqualTo(2027);
        assertThat(DispatchAnnualReportCalculator.formYear(2026, 12)).isEqualTo(2027);
        // 末月6月は年度が2027-06-30に終わるため、提出は翌年の6月30日
        assertThat(DispatchAnnualReportCalculator.formYear(2026, 6)).isEqualTo(2028);
    }

    @Test
    void 全業務平均は業務ごとの平均の単純平均() {
        // 業務A 32,000円・B 40,000円なら時間の量に関係なく36,000円
        assertThat(DispatchAnnualReportCalculator.simpleAverage(List.of(32000L, 40000L)))
                .isEqualTo(36000L);
        assertThat(DispatchAnnualReportCalculator.average8h(
                new BigDecimal("640000"), new BigDecimal("160"))).isEqualTo(32000L);
        assertThat(DispatchAnnualReportCalculator.average8h(
                BigDecimal.ZERO, BigDecimal.ZERO)).isNull();
    }

    @Test
    void 訓練の丸めは面で違う() {
        // キャリアアップは小数点以下切捨て: 25時間÷2人=12.5→12
        assertThat(DispatchAnnualReportCalculator.careerTrainingHoursPerPerson(
                new BigDecimal("25"), 2)).isEqualByComparingTo("12");
        // 第2面は小数第2位を四捨五入: 10時間÷3人=3.333→3.3、10÷6=1.666→1.7
        assertThat(DispatchAnnualReportCalculator.face2TrainingHoursPerPerson(
                new BigDecimal("10"), 3)).isEqualByComparingTo("3.3");
        assertThat(DispatchAnnualReportCalculator.face2TrainingHoursPerPerson(
                new BigDecimal("10"), 6)).isEqualByComparingTo("1.7");
    }

    @Test
    void 関係派遣先の割合は百分率で小数第2位以下切捨て() {
        // (800-100)÷1000=70.0%
        assertThat(DispatchAnnualReportCalculator.relatedRatioPercent(
                new BigDecimal("800"), new BigDecimal("100"), new BigDecimal("1000")))
                .isEqualByComparingTo("70.0");
        // 2÷3=66.666…%→66.6%（四捨五入しない）
        assertThat(DispatchAnnualReportCalculator.relatedRatioPercent(
                new BigDecimal("2"), BigDecimal.ZERO, new BigDecimal("3")))
                .isEqualByComparingTo("66.6");
        assertThat(DispatchAnnualReportCalculator.relatedRatioPercent(
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO)).isNull();
    }
}
