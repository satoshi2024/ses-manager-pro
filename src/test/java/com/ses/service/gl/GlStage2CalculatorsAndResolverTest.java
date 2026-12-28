package com.ses.service.gl;

import com.ses.entity.BpCompany;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** #1570 / #1571 / #1572 の日付判定・経過措置計算・帳簿のみ特例の境界単体テスト。 */
class GlStage2CalculatorsAndResolverTest {

    @Test
    void 売上計上日_契約期間と対象月の重なり部分の最終日を返す() {
        // 通常の6月分（7/5に請求書発行しても 6/30）
        assertThat(GlRevenueDateResolver.overlapEndDate("2026-06",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31)))
                .isEqualTo(LocalDate.of(2026, 6, 30));

        // 途中終了（6/15終了）
        assertThat(GlRevenueDateResolver.overlapEndDate("2026-06",
                LocalDate.of(2026, 4, 1), LocalDate.of(2026, 6, 15)))
                .isEqualTo(LocalDate.of(2026, 6, 15));

        // 契約期間が重ならない場合は null（推測しない）
        assertThat(GlRevenueDateResolver.overlapEndDate("2026-06",
                LocalDate.of(2026, 7, 1), LocalDate.of(2026, 12, 31)))
                .isNull();

        // 終了日なし（無期限）は月末
        assertThat(GlRevenueDateResolver.overlapEndDate("2026-02",
                LocalDate.of(2025, 1, 1), null))
                .isEqualTo(LocalDate.of(2026, 2, 28));
    }

    @Test
    void bp登録有無_登録年月日と取消年月日で判定する() {
        BpCompany bp = new BpCompany();
        bp.setInvoiceRegistrationNumber("T1234567890123");
        bp.setInvoiceRegDate(LocalDate.of(2026, 10, 1));
        bp.setInvoiceCancelDate(LocalDate.of(2027, 4, 1));

        assertThat(GlBpTaxCalculator.isInvoiceRegisteredAsOf(bp, LocalDate.of(2026, 9, 30))).isFalse();
        assertThat(GlBpTaxCalculator.isInvoiceRegisteredAsOf(bp, LocalDate.of(2026, 10, 1))).isTrue();
        assertThat(GlBpTaxCalculator.isInvoiceRegisteredAsOf(bp, LocalDate.of(2027, 3, 31))).isTrue();
        assertThat(GlBpTaxCalculator.isInvoiceRegisteredAsOf(bp, LocalDate.of(2027, 4, 1))).isFalse();
    }

    @Test
    void bp経過措置_控除できない分は費用本体に含め仮払消費税に入れない() {
        // 税抜500,000円 / 消費税50,000円 / 控除割合70% → 控除35,000 / 費用本体515,000 / 買掛550,000
        GlBpTaxCalculator.BpTaxSplit split70 = GlBpTaxCalculator.split(
                new BigDecimal("500000"), new BigDecimal("50000"),
                new BigDecimal("0.7000"), true, RoundingMode.DOWN);
        assertThat(split70.expenseAmount()).isEqualByComparingTo("515000");
        assertThat(split70.deductibleTax()).isEqualByComparingTo("35000");
        assertThat(split70.nonDeductibleTax()).isEqualByComparingTo("15000");
        assertThat(split70.grossAmount()).isEqualByComparingTo("550000");

        // 50%
        GlBpTaxCalculator.BpTaxSplit split50 = GlBpTaxCalculator.split(
                new BigDecimal("500000"), new BigDecimal("50000"),
                new BigDecimal("0.5000"), true, RoundingMode.DOWN);
        assertThat(split50.expenseAmount()).isEqualByComparingTo("525000");
        assertThat(split50.deductibleTax()).isEqualByComparingTo("25000");

        // 免税/税込経理: 全額費用本体、仮払0
        GlBpTaxCalculator.BpTaxSplit inclusive = GlBpTaxCalculator.split(
                new BigDecimal("500000"), new BigDecimal("50000"),
                new BigDecimal("0.7000"), false, RoundingMode.DOWN);
        assertThat(inclusive.expenseAmount()).isEqualByComparingTo("550000");
        assertThat(inclusive.deductibleTax()).isEqualByComparingTo("0");
    }

    @Test
    void bp年間上限_2026年10月以降開始期間は1億円で80パーセントが警告ライン() {
        assertThat(GlBpTaxCalculator.annualTransitionalCap(LocalDate.of(2026, 9, 30)))
                .isEqualByComparingTo("1000000000");
        assertThat(GlBpTaxCalculator.annualTransitionalCap(LocalDate.of(2026, 10, 1)))
                .isEqualByComparingTo("100000000");
        assertThat(GlBpTaxCalculator.warningThreshold(LocalDate.of(2026, 10, 1)))
                .isEqualByComparingTo("80000000");
    }

    @Test
    void 経費特例_少額特例と公共交通機関特例の境界を判定する() {
        // 少額特例: 9,999円（適用可） vs 10,000円（適用外）
        assertThat(GlExpenseTaxResolver.resolve("PUR_10_INV", "NONE", 0,
                new BigDecimal("9999"), LocalDate.of(2026, 10, 15), true).effectiveTaxCode())
                .isEqualTo("PUR_10_INV");
        assertThat(GlExpenseTaxResolver.resolve("PUR_10_INV", "NONE", 0,
                new BigDecimal("10000"), LocalDate.of(2026, 10, 15), true).effectiveTaxCode())
                .isEqualTo("PUR_10_NO_INV");

        // 少額特例期限: 2029-09-30 vs 2029-10-01
        assertThat(GlExpenseTaxResolver.resolve("PUR_10_INV", "NONE", 0,
                new BigDecimal("5000"), LocalDate.of(2029, 9, 30), true).effectiveTaxCode())
                .isEqualTo("PUR_10_INV");
        assertThat(GlExpenseTaxResolver.resolve("PUR_10_INV", "NONE", 0,
                new BigDecimal("5000"), LocalDate.of(2029, 10, 1), true).effectiveTaxCode())
                .isEqualTo("PUR_10_NO_INV");

        // 少額特例設定OFF
        assertThat(GlExpenseTaxResolver.resolve("PUR_10_INV", "NONE", 0,
                new BigDecimal("5000"), LocalDate.of(2026, 10, 15), false).effectiveTaxCode())
                .isEqualTo("PUR_10_NO_INV");

        // 公共交通機関特例: 29,999円（適用可） vs 30,000円（適用外）
        assertThat(GlExpenseTaxResolver.resolve("PUR_10_INV", "PUBLIC_TRANSIT", 0,
                new BigDecimal("29999"), LocalDate.of(2026, 10, 15), false).effectiveTaxCode())
                .isEqualTo("PUR_10_INV");
        assertThat(GlExpenseTaxResolver.resolve("PUR_10_INV", "PUBLIC_TRANSIT", 0,
                new BigDecimal("30000"), LocalDate.of(2026, 10, 15), false).effectiveTaxCode())
                .isEqualTo("PUR_10_NO_INV");

        // 恒久特例（出張旅費・通勤手当）
        assertThat(GlExpenseTaxResolver.resolve("PUR_10_INV", "BUSINESS_TRIP", 0,
                new BigDecimal("50000"), LocalDate.of(2032, 4, 1), false).fullyDeductibleByException())
                .isTrue();
        assertThat(GlExpenseTaxResolver.resolve("PUR_10_INV", "COMMUTE", 0,
                new BigDecimal("40000"), LocalDate.of(2032, 4, 1), false).fullyDeductibleByException())
                .isTrue();

        // 飲食料品 2027-04-01 以降（登録あり / 登録なし）
        assertThat(GlExpenseTaxResolver.resolve("PUR_FOOD_INV", "NONE", 1,
                new BigDecimal("1000"), LocalDate.of(2027, 4, 1), false).effectiveTaxCode())
                .isEqualTo("PUR_FOOD_INV");
        assertThat(GlExpenseTaxResolver.resolve("PUR_FOOD_INV", "NONE", 0,
                new BigDecimal("10000"), LocalDate.of(2027, 4, 1), true).effectiveTaxCode())
                .isEqualTo("PUR_FOOD_NO_INV");

        // 低2: 未定義の軽減8%（登録なし）は10%へ推測変換せず例外で停止させる
        assertThatThrownBy(() -> GlExpenseTaxResolver.resolve("PUR_8_REDUCED", "NONE", 0,
                new BigDecimal("15000"), LocalDate.of(2026, 10, 15), false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GlExpenseTaxResolver.resolve("PUR_NEWSPAPER_8", "NONE", 0,
                new BigDecimal("15000"), LocalDate.of(2026, 10, 15), false))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
