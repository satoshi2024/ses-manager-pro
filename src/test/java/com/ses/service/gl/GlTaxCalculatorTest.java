package com.ses.service.gl;

import com.ses.entity.gl.GlSetting;
import com.ses.entity.gl.GlTaxCode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GlTaxCalculatorTest {

    @Test
    void 税抜計算と経過措置の控除割合が正しく計算される() {
        GlTaxCode code70 = taxCode("0.1000", "0.0780", "0.0220", "0.7000");
        GlTaxCalculator.TaxBreakdown b = GlTaxCalculator.fromExclusive(
                new BigDecimal("100000"), code70, RoundingMode.DOWN);
        assertThat(b.baseAmount()).isEqualByComparingTo("100000");
        assertThat(b.fullTaxAmount()).isEqualByComparingTo("10000");
        assertThat(b.deductibleTaxAmount()).isEqualByComparingTo("7000");
        assertThat(b.nonDeductibleTaxAmount()).isEqualByComparingTo("3000");
        assertThat(b.expenseAmount()).isEqualByComparingTo("103000");
        assertThat(b.grossAmount()).isEqualByComparingTo("110000");
    }

    @Test
    void 税込逆算と端数処理モードが適用される() {
        GlTaxCode food1 = taxCode("0.0100", "0.0078", "0.0022", "1.0000");
        GlTaxCalculator.TaxBreakdown down = GlTaxCalculator.fromInclusive(
                new BigDecimal("1050"), food1, RoundingMode.DOWN);
        // 1050 * 0.01 / 1.01 = 10.396... -> DOWN=10, UP=11
        assertThat(down.fullTaxAmount()).isEqualByComparingTo("10");
        assertThat(down.baseAmount()).isEqualByComparingTo("1040");

        GlTaxCalculator.TaxBreakdown up = GlTaxCalculator.fromInclusive(
                new BigDecimal("1050"), food1, RoundingMode.UP);
        assertThat(up.fullTaxAmount()).isEqualByComparingTo("11");
        assertThat(up.baseAmount()).isEqualByComparingTo("1039");

        GlTaxCode std10 = taxCode("0.1000", "0.0780", "0.0220", "1.0000");
        GlTaxCalculator.TaxBreakdown halfUp = GlTaxCalculator.fromExclusive(
                new BigDecimal("555"), std10, RoundingMode.HALF_UP);
        // 555 * 0.1 = 55.5 -> HALF_UP=56
        assertThat(halfUp.fullTaxAmount()).isEqualByComparingTo("56");
    }

    @Test
    void 端数のある円金額は拒否される() {
        GlTaxCode std10 = taxCode("0.1000", "0.0780", "0.0220", "1.0000");
        assertThatThrownBy(() -> GlTaxCalculator.fromExclusive(
                new BigDecimal("100.5"), std10, RoundingMode.DOWN))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 遅入力判定はちょうど2か月では付かず1日超えると付く() {
        GlSetting setting = new GlSetting();
        setting.setNormalBusinessCycleMonths(2);

        // 通常月
        assertThat(GlTaxCalculator.isLateEntry(setting, LocalDate.of(2026, 4, 15), LocalDate.of(2026, 6, 15))).isFalse();
        assertThat(GlTaxCalculator.isLateEntry(setting, LocalDate.of(2026, 4, 15), LocalDate.of(2026, 6, 16))).isTrue();

        // 月末
        assertThat(GlTaxCalculator.isLateEntry(setting, LocalDate.of(2026, 1, 31), LocalDate.of(2026, 3, 31))).isFalse();
        assertThat(GlTaxCalculator.isLateEntry(setting, LocalDate.of(2026, 1, 31), LocalDate.of(2026, 4, 1))).isTrue();

        // うるう年
        assertThat(GlTaxCalculator.isLateEntry(setting, LocalDate.of(2024, 2, 29), LocalDate.of(2024, 4, 29))).isFalse();
        assertThat(GlTaxCalculator.isLateEntry(setting, LocalDate.of(2024, 2, 29), LocalDate.of(2024, 4, 30))).isTrue();
    }

    private static GlTaxCode taxCode(String rate, String nat, String loc, String deductible) {
        GlTaxCode tc = new GlTaxCode();
        tc.setTaxRate(new BigDecimal(rate));
        tc.setNationalRate(new BigDecimal(nat));
        tc.setLocalRate(new BigDecimal(loc));
        tc.setDeductibleRatio(new BigDecimal(deductible));
        return tc;
    }
}
