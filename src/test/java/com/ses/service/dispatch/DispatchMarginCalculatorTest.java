package com.ses.service.dispatch;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * マージン率等の計算（#1027）の受入れ基準。
 * 手計算例・四捨五入の境目・時間重み付け・実績なし・年度範囲を確かめる。
 */
class DispatchMarginCalculatorTest {

    @Test
    void 手計算例と一致する() {
        // 料金7,200,000円・賃金4,680,000円・労働1,600時間
        DispatchMarginCalculator.Result result = DispatchMarginCalculator.calculate(
                new BigDecimal("7200000"), new BigDecimal("1600"),
                new BigDecimal("4680000"), new BigDecimal("1600"));
        assertThat(result.noResult()).isFalse();
        assertThat(result.feeAverage()).isEqualTo(36000L);
        assertThat(result.wageAverage()).isEqualTo(23400L);
        assertThat(result.marginRate()).isEqualByComparingTo("35.0");
    }

    @Test
    void 平均額の0点5円は切り上げる() {
        // 1001円 ÷ 16時間 × 8 = 500.5円 → 501円
        assertThat(DispatchMarginCalculator.averagePerDay(
                new BigDecimal("1001"), new BigDecimal("16"))).isEqualTo(501L);
        // 999円 ÷ 16時間 × 8 = 499.5円 → 500円
        assertThat(DispatchMarginCalculator.averagePerDay(
                new BigDecimal("999"), new BigDecimal("16"))).isEqualTo(500L);
        // 998円 ÷ 16時間 × 8 = 499円ちょうど
        assertThat(DispatchMarginCalculator.averagePerDay(
                new BigDecimal("998"), new BigDecimal("16"))).isEqualTo(499L);
    }

    @Test
    void マージン率の0点05は切り上げる() {
        // (20000-12990)÷20000×100 = 35.05 → 35.1
        assertThat(DispatchMarginCalculator.marginRate(20000, 12990))
                .isEqualByComparingTo("35.1");
        // (20000-13010)÷20000×100 = 34.95 → 35.0
        assertThat(DispatchMarginCalculator.marginRate(20000, 13010))
                .isEqualByComparingTo("35.0");
        // (20000-13011)÷20000×100 = 34.945 → 34.9
        assertThat(DispatchMarginCalculator.marginRate(20000, 13011))
                .isEqualByComparingTo("34.9");
    }

    @Test
    void 丸めた平均額から率を計算する() {
        // 料金平均 1000.4→1000、賃金平均 649.6→650。丸める前なら35.08→35.1、
        // 丸めた後なら (1000-650)÷1000×100=35.0。公開数字で検算できる後者が正。
        DispatchMarginCalculator.Result result = DispatchMarginCalculator.calculate(
                new BigDecimal("10004"), new BigDecimal("80"),
                new BigDecimal("6496"), new BigDecimal("80"));
        assertThat(result.feeAverage()).isEqualTo(1000L);
        assertThat(result.wageAverage()).isEqualTo(650L);
        assertThat(result.marginRate()).isEqualByComparingTo("35.0");
    }

    @Test
    void 八時間でない人が混ざっても時間で重み付けする() {
        // 160時間で800,000円の人と80時間で200,000円の人。
        // 合計1,000,000円÷240時間×8=33,333.33→33,333円（単純平均の37,500円ではない）
        DispatchMarginCalculator.Result result = DispatchMarginCalculator.calculate(
                new BigDecimal("1000000"), new BigDecimal("240"),
                new BigDecimal("600000"), new BigDecimal("240"));
        assertThat(result.feeAverage()).isEqualTo(33333L);
        assertThat(result.wageAverage()).isEqualTo(20000L);
    }

    @Test
    void 労働時間ゼロは実績なしで割らない() {
        DispatchMarginCalculator.Result result = DispatchMarginCalculator.calculate(
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        assertThat(result.noResult()).isTrue();
        assertThat(result.feeAverage()).isNull();
        assertThat(result.wageAverage()).isNull();
        assertThat(result.marginRate()).isNull();
    }

    @Test
    void 事業年度の始めと終わりの月が正しい() {
        // 末月3月・2026年度 → 2026-04〜2027-03
        YearMonth[] period = DispatchMarginCalculator.fiscalPeriod(2026, 3);
        assertThat(period[0]).isEqualTo(YearMonth.of(2026, 4));
        assertThat(period[1]).isEqualTo(YearMonth.of(2027, 3));
        // 末月12月・2026年度 → 2026-01〜2026-12
        period = DispatchMarginCalculator.fiscalPeriod(2026, 12);
        assertThat(period[0]).isEqualTo(YearMonth.of(2026, 1));
        assertThat(period[1]).isEqualTo(YearMonth.of(2026, 12));
        // 末月6月・2026年度 → 2026-07〜2027-06
        period = DispatchMarginCalculator.fiscalPeriod(2026, 6);
        assertThat(period[0]).isEqualTo(YearMonth.of(2026, 7));
        assertThat(period[1]).isEqualTo(YearMonth.of(2027, 6));
    }

    @Test
    void 六月一日の基準日は年度終了以後の最初の六月一日() {
        assertThat(DispatchMarginCalculator.juneFirstAsOf(2026, 3))
                .isEqualTo(LocalDate.of(2027, 6, 1));
        assertThat(DispatchMarginCalculator.juneFirstAsOf(2026, 12))
                .isEqualTo(LocalDate.of(2027, 6, 1));
        assertThat(DispatchMarginCalculator.juneFirstAsOf(2026, 5))
                .isEqualTo(LocalDate.of(2027, 6, 1));
    }
}
