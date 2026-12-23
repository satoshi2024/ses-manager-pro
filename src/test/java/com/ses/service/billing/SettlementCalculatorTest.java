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

    // ===== #858 項目2: 中間割・直接指定 =====

    @Test
    void 中間割_超過と控除は単価を中間時間で割った単価を使う() {
        // 単価800,000・幅140〜180h → 中間160h・超過控除とも5,000円/h
        assertThat(SettlementCalculator.calc(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("190"),
                SettlementMethod.MIDPOINT, null, null)).isEqualByComparingTo("850000");
        assertThat(SettlementCalculator.calc(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("130"),
                SettlementMethod.MIDPOINT, null, null)).isEqualByComparingTo("750000");
        // 境界（下限・上限ちょうど）は基本額
        assertThat(SettlementCalculator.calc(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("140"),
                SettlementMethod.MIDPOINT, null, null)).isEqualByComparingTo("800000");
        assertThat(SettlementCalculator.calc(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("180"),
                SettlementMethod.MIDPOINT, null, null)).isEqualByComparingTo("800000");
    }

    @Test
    void 中間割_円未満は上下割と同じく金額切捨て() {
        // 777,777 ÷ 160 = 4,861.10625円/h。超過10.25h → 49,826.33…円 → 合計827,603円
        assertThat(SettlementCalculator.calc(new BigDecimal("777777"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("190.25"),
                SettlementMethod.MIDPOINT, null, null)).isEqualByComparingTo("827603");
        // 控除0.25h → 1,215.27…円 → 776,561.72…円 → 776,561円
        assertThat(SettlementCalculator.calc(new BigDecimal("777777"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("139.75"),
                SettlementMethod.MIDPOINT, null, null)).isEqualByComparingTo("776561");
        // 保存・表示単価は円未満切捨て（上下割と同じ）
        assertThat(SettlementCalculator.overUnitPriceYen(new BigDecimal("777777"),
                new BigDecimal("140"), new BigDecimal("180"),
                SettlementMethod.MIDPOINT, null)).isEqualByComparingTo("4861");
        assertThat(SettlementCalculator.underUnitPriceYen(new BigDecimal("777777"),
                new BigDecimal("140"), new BigDecimal("180"),
                SettlementMethod.MIDPOINT, null)).isEqualByComparingTo("4861");
    }

    @Test
    void 直接指定_超過と控除は指定単価をそのまま使う() {
        // 超過6,000円/h・控除4,000円/h
        assertThat(SettlementCalculator.calc(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("190"),
                SettlementMethod.DIRECT, new BigDecimal("6000"), new BigDecimal("4000")))
                .isEqualByComparingTo("860000");
        assertThat(SettlementCalculator.calc(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("130"),
                SettlementMethod.DIRECT, new BigDecimal("6000"), new BigDecimal("4000")))
                .isEqualByComparingTo("760000");
        // 境界と端数時間
        assertThat(SettlementCalculator.calc(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("180"),
                SettlementMethod.DIRECT, new BigDecimal("6000"), new BigDecimal("4000")))
                .isEqualByComparingTo("800000");
        assertThat(SettlementCalculator.calc(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("180.25"),
                SettlementMethod.DIRECT, new BigDecimal("6000"), new BigDecimal("4000")))
                .isEqualByComparingTo("801500");
        assertThat(SettlementCalculator.calc(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("139.75"),
                SettlementMethod.DIRECT, new BigDecimal("6000"), new BigDecimal("4000")))
                .isEqualByComparingTo("799000");
        // 保存単価は指定値そのまま（見積・契約・請求で一致）
        assertThat(SettlementCalculator.overUnitPriceYen(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"),
                SettlementMethod.DIRECT, new BigDecimal("6000"))).isEqualByComparingTo("6000");
        assertThat(SettlementCalculator.underUnitPriceYen(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"),
                SettlementMethod.DIRECT, new BigDecimal("4000"))).isEqualByComparingTo("4000");
    }

    @Test
    void 直接指定_単価未設定は固定扱いで内訳も出さない() {
        var breakdown = SettlementCalculator.breakdown(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("190"),
                SettlementMethod.DIRECT, null, null);
        assertThat(breakdown.amount()).isEqualByComparingTo("800000");
        assertThat(breakdown.overHours()).isNull();
        assertThat(breakdown.overUnitPrice()).isNull();
    }

    @Test
    void breakdown_3方式とも金額はcalcと1円も違わず単価は方式どおり() {
        String[] prices = {"900000", "777777", "123456"};
        for (SettlementMethod method : SettlementMethod.values()) {
            for (String price : prices) {
                for (int hours = 0; hours <= 260; hours += 7) {
                    BigDecimal actual = new BigDecimal(hours).add(new BigDecimal("0.25"));
                    var breakdown = SettlementCalculator.breakdown(new BigDecimal(price),
                            new BigDecimal("140"), new BigDecimal("180"), actual, method,
                            new BigDecimal("6000"), new BigDecimal("4000"));
                    assertThat(breakdown.amount()).isEqualByComparingTo(
                            SettlementCalculator.calc(new BigDecimal(price),
                                    new BigDecimal("140"), new BigDecimal("180"), actual, method,
                                    new BigDecimal("6000"), new BigDecimal("4000")));
                }
            }
        }
        // 直接指定の内訳単価は指定値そのまま
        var direct = SettlementCalculator.breakdown(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("190"),
                SettlementMethod.DIRECT, new BigDecimal("6000"), new BigDecimal("4000"));
        assertThat(direct.overUnitPrice()).isEqualByComparingTo("6000");
        // 中間割の内訳単価は中間時間で割った値（小数2桁）
        var midpoint = SettlementCalculator.breakdown(new BigDecimal("777777"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("130"),
                SettlementMethod.MIDPOINT, null, null);
        assertThat(midpoint.underUnitPrice()).isEqualByComparingTo("4861.11");
    }

    @Test
    void 上下割の保存単価は従来どおり() {
        assertThat(SettlementCalculator.overUnitPriceYen(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"),
                SettlementMethod.UP_DOWN, null)).isEqualByComparingTo("4444");
        assertThat(SettlementCalculator.underUnitPriceYen(new BigDecimal("800000"),
                new BigDecimal("140"), new BigDecimal("180"),
                SettlementMethod.UP_DOWN, null)).isEqualByComparingTo("5714");
    }

    @Test
    void 原価側の方式_直接指定で原価単価が無ければ上下割へ倒す() {
        assertThat(SettlementCalculator.costMethod(SettlementMethod.DIRECT, null, null))
                .isEqualTo(SettlementMethod.UP_DOWN);
        assertThat(SettlementCalculator.costMethod(SettlementMethod.DIRECT,
                new BigDecimal("5000"), null)).isEqualTo(SettlementMethod.UP_DOWN);
        assertThat(SettlementCalculator.costMethod(SettlementMethod.DIRECT,
                new BigDecimal("5000"), new BigDecimal("3000"))).isEqualTo(SettlementMethod.DIRECT);
        assertThat(SettlementCalculator.costMethod(SettlementMethod.MIDPOINT, null, null))
                .isEqualTo(SettlementMethod.MIDPOINT);
        // #993: 原価単価が両方あれば売側が上下割・中間割でも原価は直接指定。
        assertThat(SettlementCalculator.costMethod(SettlementMethod.UP_DOWN,
                new BigDecimal("3000"), new BigDecimal("3500"))).isEqualTo(SettlementMethod.DIRECT);
        assertThat(SettlementCalculator.costMethod(SettlementMethod.MIDPOINT,
                new BigDecimal("3000"), new BigDecimal("3500"))).isEqualTo(SettlementMethod.DIRECT);
        // 片側だけの旧データは直接指定にせず売側方式で算出する。
        assertThat(SettlementCalculator.costMethod(SettlementMethod.UP_DOWN,
                new BigDecimal("3000"), null)).isEqualTo(SettlementMethod.UP_DOWN);
        // 金額も合意単価どおり（原価450,000・140〜180h・実績190hなら超過10h×3,000）。
        assertThat(SettlementCalculator.calc(new BigDecimal("450000"),
                new BigDecimal("140"), new BigDecimal("180"), new BigDecimal("190"),
                SettlementCalculator.costMethod(SettlementMethod.UP_DOWN,
                        new BigDecimal("3000"), new BigDecimal("3500")),
                new BigDecimal("3000"), new BigDecimal("3500"))).isEqualByComparingTo("480000");
        assertThat(SettlementCalculator.overUnitPriceYen(new BigDecimal("580000"),
                new BigDecimal("140"), new BigDecimal("180"),
                SettlementCalculator.costMethod(SettlementMethod.UP_DOWN,
                        new BigDecimal("3000"), new BigDecimal("3500")),
                new BigDecimal("3000"))).isEqualByComparingTo("3000");
    }

    @Test
    void 精算方式のparse_未設定は上下割で未知値はnull() {
        assertThat(SettlementMethod.parse(null)).isEqualTo(SettlementMethod.UP_DOWN);
        assertThat(SettlementMethod.parse(" 中間割 ")).isEqualTo(SettlementMethod.MIDPOINT);
        assertThat(SettlementMethod.parse("直接指定")).isEqualTo(SettlementMethod.DIRECT);
        assertThat(SettlementMethod.parse("固定")).isNull();
        assertThat(SettlementMethod.parseOrUpDown("固定")).isEqualTo(SettlementMethod.UP_DOWN);
    }
}
