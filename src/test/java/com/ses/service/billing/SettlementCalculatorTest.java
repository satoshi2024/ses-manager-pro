package com.ses.service.billing;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class SettlementCalculatorTest {

    @Test
    void testFixed() {
        BigDecimal unitPrice = new BigDecimal("500000");
        BigDecimal amount = SettlementCalculator.calc(unitPrice, null, null, new BigDecimal("160"));
        assertThat(amount).isEqualByComparingTo("500000");
    }

    @Test
    void testWithinRange() {
        BigDecimal unitPrice = new BigDecimal("800000");
        BigDecimal hoursMin = new BigDecimal("140");
        BigDecimal hoursMax = new BigDecimal("180");
        BigDecimal actualHours = new BigDecimal("150");
        BigDecimal amount = SettlementCalculator.calc(unitPrice, hoursMin, hoursMax, actualHours);
        assertThat(amount).isEqualByComparingTo("800000");
    }

    @Test
    void testExactBounds() {
        BigDecimal unitPrice = new BigDecimal("600000");
        BigDecimal hoursMin = new BigDecimal("140");
        BigDecimal hoursMax = new BigDecimal("180");
        
        // Lower bound
        BigDecimal amountMin = SettlementCalculator.calc(unitPrice, hoursMin, hoursMax, new BigDecimal("140"));
        assertThat(amountMin).isEqualByComparingTo("600000");
        
        // Upper bound
        BigDecimal amountMax = SettlementCalculator.calc(unitPrice, hoursMin, hoursMax, new BigDecimal("180"));
        assertThat(amountMax).isEqualByComparingTo("600000");
    }

    @Test
    void testOver() {
        BigDecimal unitPrice = new BigDecimal("600000");
        BigDecimal hoursMin = new BigDecimal("140");
        BigDecimal hoursMax = new BigDecimal("180");
        BigDecimal actualHours = new BigDecimal("185"); // +5h
        // 600,000 / 180 = 3333.3333333333
        // 5 * 3333.3333333333 = 16666.6666666665
        // 600000 + 16666 = 616666
        BigDecimal amount = SettlementCalculator.calc(unitPrice, hoursMin, hoursMax, actualHours);
        assertThat(amount).isEqualByComparingTo("616666");
    }

    @Test
    void testUnder() {
        BigDecimal unitPrice = new BigDecimal("600000");
        BigDecimal hoursMin = new BigDecimal("140");
        BigDecimal hoursMax = new BigDecimal("180");
        BigDecimal actualHours = new BigDecimal("130"); // -10h
        // 600,000 / 140 = 4285.7142857143
        // 10 * 4285.7142857143 = 42857.142857143
        // 600000 - 42857.142857143 = 557142.857142857 => 557142
        BigDecimal amount = SettlementCalculator.calc(unitPrice, hoursMin, hoursMax, actualHours);
        assertThat(amount).isEqualByComparingTo("557142");
    }

    @Test
    void 上限が0の場合はゼロ除算せず固定扱いになる() {
        BigDecimal amount = SettlementCalculator.calc(
                new BigDecimal("500000"), new BigDecimal("0"), new BigDecimal("0"), new BigDecimal("200"));
        assertThat(amount).isEqualByComparingTo("500000");
    }

    @Test
    void 下限が0で実績が下回る場合も固定扱いになる() {
        BigDecimal amount = SettlementCalculator.calc(
                new BigDecimal("500000"), new BigDecimal("0"), new BigDecimal("180"), new BigDecimal("100"));
        assertThat(amount).isEqualByComparingTo("500000");
    }

    @Test
    void breakdown_超過の時間と単価を返し金額はcalcと一致する() {
        var breakdown = SettlementCalculator.breakdown(
                new BigDecimal("900000"), new BigDecimal("140"),
                new BigDecimal("180"), new BigDecimal("190"));
        assertThat(breakdown.amount()).isEqualByComparingTo("950000");
        assertThat(breakdown.overHours()).isEqualByComparingTo("10");
        assertThat(breakdown.overUnitPrice()).isEqualByComparingTo("5000");
        assertThat(breakdown.underHours()).isNull();
        assertThat(breakdown.underUnitPrice()).isNull();
    }

    @Test
    void breakdown_控除の時間と単価を返し金額はcalcと一致する() {
        var breakdown = SettlementCalculator.breakdown(
                new BigDecimal("900000"), new BigDecimal("140"),
                new BigDecimal("180"), new BigDecimal("130"));
        assertThat(breakdown.amount()).isEqualByComparingTo("835714");
        assertThat(breakdown.underHours()).isEqualByComparingTo("10");
        assertThat(breakdown.underUnitPrice()).isEqualByComparingTo("6428.57");
        assertThat(breakdown.overHours()).isNull();
    }

    @Test
    void breakdown_精算幅内と固定は内訳なし() {
        var within = SettlementCalculator.breakdown(
                new BigDecimal("900000"), new BigDecimal("140"),
                new BigDecimal("180"), new BigDecimal("160"));
        assertThat(within.amount()).isEqualByComparingTo("900000");
        assertThat(within.overHours()).isNull();
        assertThat(within.underHours()).isNull();

        var fixed = SettlementCalculator.breakdown(
                new BigDecimal("900000"), null, null, new BigDecimal("200"));
        assertThat(fixed.amount()).isEqualByComparingTo("900000");
        assertThat(fixed.overHours()).isNull();
        assertThat(fixed.overUnitPrice()).isNull();
    }

    @Test
    void breakdown_金額はあらゆる実績でcalcと1円も違わない() {
        String[] prices = {"900000", "600000", "777777", "123456"};
        for (String price : prices) {
            for (int hours = 0; hours <= 260; hours += 7) {
                BigDecimal actual = new BigDecimal(hours).add(new BigDecimal("0.25"));
                assertThat(SettlementCalculator.breakdown(new BigDecimal(price),
                        new BigDecimal("140"), new BigDecimal("180"), actual).amount())
                        .isEqualByComparingTo(SettlementCalculator.calc(new BigDecimal(price),
                                new BigDecimal("140"), new BigDecimal("180"), actual));
            }
        }
    }

    @Test
    void testRoundToUnit() {
        // 15分単位: 139.90h -> 140.00h、190.10h -> 190.00h（四捨五入）
        assertThat(SettlementCalculator.roundToUnit(new BigDecimal("139.90"), 15))
                .isEqualByComparingTo("140.00");
        assertThat(SettlementCalculator.roundToUnit(new BigDecimal("190.10"), 15))
                .isEqualByComparingTo("190.00");
        assertThat(SettlementCalculator.roundToUnit(new BigDecimal("190.13"), 15))
                .isEqualByComparingTo("190.25");
        // 単位なし・不正単位・実績なしは丸めない
        assertThat(SettlementCalculator.roundToUnit(new BigDecimal("139.90"), null))
                .isEqualByComparingTo("139.90");
        assertThat(SettlementCalculator.roundToUnit(new BigDecimal("139.90"), 0))
                .isEqualByComparingTo("139.90");
        assertThat(SettlementCalculator.roundToUnit(null, 15)).isNull();
    }
}
