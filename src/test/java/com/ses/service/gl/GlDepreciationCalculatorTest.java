package com.ses.service.gl;

import com.ses.entity.gl.GlDepreciationRate;
import com.ses.service.gl.GlDepreciationCalculator.CalculationInput;
import com.ses.service.gl.GlDepreciationCalculator.CalculationResult;
import com.ses.service.gl.GlDepreciationCalculator.DeferralMonthItem;
import com.ses.service.gl.GlDepreciationCalculator.TreatmentEvaluation;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 減価償却・扱い判定・前払費用の純粋計算部品および償却率表（別表第八・別表第十 全99行）の検証。
 */
class GlDepreciationCalculatorTest {

    private static Map<Integer, GlDepreciationRate> loadRatesFromV292() throws Exception {
        String sql = Files.readString(
                Path.of("src/main/resources/db/migration/V292__gl_fixed_assets_and_deferrals.sql"),
                StandardCharsets.UTF_8);
        Pattern p = Pattern.compile(
                "\\(\\s*(\\d+)\\s*,\\s*([0-9.]+)\\s*,\\s*([0-9.]+)\\s*,\\s*(NULL|[0-9.]+)\\s*,\\s*(NULL|[0-9.]+)\\s*\\)");
        Matcher m = p.matcher(sql);
        Map<Integer, GlDepreciationRate> map = new HashMap<>();
        while (m.find()) {
            int life = Integer.parseInt(m.group(1));
            GlDepreciationRate r = new GlDepreciationRate();
            r.setUsefulLife(life);
            r.setSlRate(new BigDecimal(m.group(2)));
            r.setDb200Rate(new BigDecimal(m.group(3)));
            r.setDb200RevisedRate("NULL".equals(m.group(4)) ? null : new BigDecimal(m.group(4)));
            r.setDb200GuaranteeRate("NULL".equals(m.group(5)) ? null : new BigDecimal(m.group(5)));
            map.put(life, r);
        }
        return map;
    }

    @Test
    void 償却率表V292は2年から100年の全99行を持ちeGov原文主要値と一致する() throws Exception {
        Map<Integer, GlDepreciationRate> rates = loadRatesFromV292();
        assertThat(rates).hasSize(99);
        for (int y = 2; y <= 100; y++) {
            assertThat(rates).containsKey(y);
            GlDepreciationRate r = rates.get(y);
            assertThat(r.getSlRate()).isPositive();
            assertThat(r.getDb200Rate()).isPositive();
            if (y == 2) {
                assertThat(r.getDb200RevisedRate()).isNull();
                assertThat(r.getDb200GuaranteeRate()).isNull();
            } else {
                assertThat(r.getDb200RevisedRate()).isPositive();
                assertThat(r.getDb200GuaranteeRate()).isPositive();
            }
        }
        // e-Gov 耐用年数省令（340M50000040015）別表第八・別表第十 主要行の原文値照合
        assertRate(rates.get(2), "0.500", "1.000", null, null);
        assertRate(rates.get(3), "0.334", "0.667", "1.000", "0.11089");
        assertRate(rates.get(4), "0.250", "0.500", "1.000", "0.12499");
        assertRate(rates.get(5), "0.200", "0.400", "0.500", "0.10800");
        assertRate(rates.get(6), "0.167", "0.333", "0.334", "0.09911");
        assertRate(rates.get(7), "0.143", "0.286", "0.334", "0.08680");
        assertRate(rates.get(8), "0.125", "0.250", "0.334", "0.07909");
        assertRate(rates.get(9), "0.112", "0.222", "0.250", "0.07126");
        assertRate(rates.get(10), "0.100", "0.200", "0.250", "0.06552");
        assertRate(rates.get(11), "0.091", "0.182", "0.200", "0.05992");
        assertRate(rates.get(12), "0.084", "0.167", "0.200", "0.05566");
        assertRate(rates.get(13), "0.077", "0.154", "0.167", "0.05180");
        assertRate(rates.get(14), "0.072", "0.143", "0.167", "0.04854");
        assertRate(rates.get(15), "0.067", "0.133", "0.143", "0.04565");
        assertRate(rates.get(16), "0.063", "0.125", "0.143", "0.04294");
        assertRate(rates.get(17), "0.059", "0.118", "0.125", "0.04038");
        assertRate(rates.get(18), "0.056", "0.111", "0.112", "0.03884");
        assertRate(rates.get(19), "0.053", "0.105", "0.112", "0.03693");
        assertRate(rates.get(20), "0.050", "0.100", "0.112", "0.03486");
        assertRate(rates.get(30), "0.034", "0.067", "0.072", "0.02366");
        assertRate(rates.get(40), "0.025", "0.050", "0.053", "0.01791");
        assertRate(rates.get(50), "0.020", "0.040", "0.042", "0.01440");
        assertRate(rates.get(73), "0.014", "0.027", "0.027", "0.01063");
        assertRate(rates.get(82), "0.013", "0.024", "0.024", "0.00929");
        assertRate(rates.get(86), "0.012", "0.023", "0.023", "0.00885");
        assertRate(rates.get(89), "0.012", "0.022", "0.022", "0.00863");
        assertRate(rates.get(100), "0.010", "0.020", "0.020", "0.00742");
    }

    @Test
    void 耐用年数2年から20年の定額法と200パーセント定率法で備忘1円と0円に着地する() throws Exception {
        Map<Integer, GlDepreciationRate> rates = loadRatesFromV292();
        BigDecimal cost = new BigDecimal("1000000");

        for (int life = 2; life <= 20; life++) {
            GlDepreciationRate rate = rates.get(life);
            // 有形・200%定率法 -> 耐用年数終了時は備忘価額1円以上、切捨て端数がある年数も翌期(+1年)で1円に着地
            BigDecimal book = cost;
            BigDecimal revisedAcq = null;
            boolean switched = false;
            for (int y = 0; y < life + 1; y++) {
                LocalDate ps = LocalDate.of(2026 + y, 1, 1);
                LocalDate pe = LocalDate.of(2026 + y, 12, 31);
                CalculationResult res = GlDepreciationCalculator.calculatePeriodDepreciation(
                        new CalculationInput("TANGIBLE", "NORMAL", "DECLINING_BALANCE_200",
                                cost, book, revisedAcq, switched, 0, life, null, BigDecimal.ONE,
                                LocalDate.of(2026, 1, 1), ps, pe, null, null),
                        rate);
                book = res.closingBookValue();
                revisedAcq = res.revisedAcquisitionCost();
                switched = res.revisedRateApplied();
                assertThat(book).isGreaterThanOrEqualTo(BigDecimal.ONE);
                if (y == life - 1) {
                    // 各年円未満切捨ての累積端数（最大でも残存年数円程度）は許容し、備忘価額を割らないこと
                    assertThat(book).as("200%%定率法 %d年 期末簿価", life)
                            .isBetween(BigDecimal.ONE, BigDecimal.valueOf(life));
                }
            }
            assertThat(book).as("200%%定率法 %d年(+1年) 最終簿価", life).isEqualByComparingTo("1");

            // 有形・定額法 -> 耐用年数終了時は備忘価額1円以上、切捨て端数がある年数も翌期(+1年)で1円に着地
            book = cost;
            for (int y = 0; y < life + 1; y++) {
                LocalDate ps = LocalDate.of(2026 + y, 1, 1);
                LocalDate pe = LocalDate.of(2026 + y, 12, 31);
                CalculationResult res = GlDepreciationCalculator.calculatePeriodDepreciation(
                        new CalculationInput("TANGIBLE", "NORMAL", "STRAIGHT_LINE",
                                cost, book, null, false, 0, life, null, BigDecimal.ONE,
                                LocalDate.of(2026, 1, 1), ps, pe, null, null),
                        rate);
                book = res.closingBookValue();
                assertThat(book).isGreaterThanOrEqualTo(BigDecimal.ONE);
            }
            assertThat(book).as("有形定額法 %d年(+1年) 最終簿価", life).isEqualByComparingTo("1");

            // 無形・定額法 -> 備忘価額0円（切捨て端数がある年数も翌期(+1年)で0円に着地）
            book = cost;
            for (int y = 0; y < life + 1; y++) {
                LocalDate ps = LocalDate.of(2026 + y, 1, 1);
                LocalDate pe = LocalDate.of(2026 + y, 12, 31);
                CalculationResult res = GlDepreciationCalculator.calculatePeriodDepreciation(
                        new CalculationInput("INTANGIBLE", "NORMAL", "STRAIGHT_LINE",
                                cost, book, null, false, 0, life, null, BigDecimal.ZERO,
                                LocalDate.of(2026, 1, 1), ps, pe, null, null),
                        rate);
                book = res.closingBookValue();
                assertThat(book).isGreaterThanOrEqualTo(BigDecimal.ZERO);
            }
            assertThat(book).as("無形定額法 %d年(+1年) 最終簿価", life).isEqualByComparingTo("0");
        }
    }

    @Test
    void 国税庁No5410の200パーセント定率法100万円10年例と改定償却率切替が一致する() throws Exception {
        GlDepreciationRate rate10 = loadRatesFromV292().get(10);
        BigDecimal cost = new BigDecimal("1000000");
        BigDecimal[] expectedDepr = {
                bd("200000"), bd("160000"), bd("128000"), bd("102400"), bd("81920"),
                bd("65536"), bd("65536"), bd("65536"), bd("65536"), bd("65535")
        };
        BigDecimal book = cost;
        BigDecimal revisedAcq = null;
        boolean switched = false;
        for (int y = 0; y < 10; y++) {
            CalculationResult res = GlDepreciationCalculator.calculatePeriodDepreciation(
                    new CalculationInput("TANGIBLE", "NORMAL", "DECLINING_BALANCE_200",
                            cost, book, revisedAcq, switched, 0, 10, null, BigDecimal.ONE,
                            LocalDate.of(2026, 1, 1),
                            LocalDate.of(2026 + y, 1, 1), LocalDate.of(2026 + y, 12, 31),
                            null, null),
                    rate10);
            assertThat(res.depreciationAmount()).as("年%d償却額", y + 1).isEqualByComparingTo(expectedDepr[y]);
            assertThat(res.revisedRateApplied()).as("年%d改定率適用", y + 1).isEqualTo(y >= 6);
            book = res.closingBookValue();
            revisedAcq = res.revisedAcquisitionCost();
            switched = res.revisedRateApplied();
        }
        assertThat(book).isEqualByComparingTo("1");
    }

    @Test
    void 取得価額境界値と令和8年度40万円特例の日付境界および6か月上限が正しい() {
        // 2026-04-01（40万円未満）境界
        assertThat(eligibleCodes("99999", LocalDate.of(2026, 4, 1), 12, "0"))
                .containsExactlyInAnyOrder("EXPENSE", "LUMP_SUM_3Y", "SME_IMMEDIATE", "NORMAL");
        assertThat(eligibleCodes("100000", LocalDate.of(2026, 4, 1), 12, "0"))
                .containsExactlyInAnyOrder("LUMP_SUM_3Y", "SME_IMMEDIATE", "NORMAL");
        assertThat(eligibleCodes("199999", LocalDate.of(2026, 4, 1), 12, "0"))
                .containsExactlyInAnyOrder("LUMP_SUM_3Y", "SME_IMMEDIATE", "NORMAL");
        assertThat(eligibleCodes("200000", LocalDate.of(2026, 4, 1), 12, "0"))
                .containsExactlyInAnyOrder("SME_IMMEDIATE", "NORMAL");
        assertThat(eligibleCodes("299999", LocalDate.of(2026, 4, 1), 12, "0"))
                .containsExactlyInAnyOrder("SME_IMMEDIATE", "NORMAL");
        assertThat(eligibleCodes("300000", LocalDate.of(2026, 4, 1), 12, "0"))
                .containsExactlyInAnyOrder("SME_IMMEDIATE", "NORMAL");
        assertThat(eligibleCodes("399999", LocalDate.of(2026, 4, 1), 12, "0"))
                .containsExactlyInAnyOrder("SME_IMMEDIATE", "NORMAL");
        assertThat(eligibleCodes("400000", LocalDate.of(2026, 4, 1), 12, "0"))
                .containsExactlyInAnyOrder("NORMAL");

        // 2026-03-31（改正前・30万円未満）
        assertThat(eligibleCodes("299999", LocalDate.of(2026, 3, 31), 12, "0"))
                .containsExactlyInAnyOrder("SME_IMMEDIATE", "NORMAL");
        assertThat(eligibleCodes("300000", LocalDate.of(2026, 3, 31), 12, "0"))
                .containsExactlyInAnyOrder("NORMAL");

        // 2029-03-31（期限内） vs 2029-04-01（期限外）
        assertThat(eligibleCodes("350000", LocalDate.of(2029, 3, 31), 12, "0"))
                .contains("SME_IMMEDIATE");
        assertThat(eligibleCodes("350000", LocalDate.of(2029, 4, 1), 12, "0"))
                .doesNotContain("SME_IMMEDIATE");

        // 6か月事業年度の特例上限 = 3,000,000 × 6 / 12 = 1,500,000円
        TreatmentEvaluation shortEval = GlDepreciationCalculator.evaluateTreatments(
                bd("300000"), LocalDate.of(2026, 5, 1), "TANGIBLE", 6, bd("1200000"));
        assertThat(shortEval.smePeriodCap()).isEqualByComparingTo("1500000");
        assertThat(shortEval.smeRemainingCap()).isEqualByComparingTo("300000");
        assertThat(shortEval.smeFitsRemainingCap()).isTrue();

        TreatmentEvaluation overCap = GlDepreciationCalculator.evaluateTreatments(
                bd("300001"), LocalDate.of(2026, 5, 1), "TANGIBLE", 6, bd("1200000"));
        assertThat(overCap.smeFitsRemainingCap()).isFalse();
        assertThat(overCap.options().stream()
                .filter(o -> "SME_IMMEDIATE".equals(o.treatmentCode()))
                .findFirst().orElseThrow().eligible()).isFalse();
    }

    @Test
    void 短い事業年度率調整と閏年と期中供用と一括償却と繰延と前払費用が正しい() throws Exception {
        // 通達 5-1-1: 1年未満期の償却率は小数点以下3位未満切上げ
        assertThat(GlDepreciationCalculator.adjustRateForShortPeriod(bd("0.250"), 7))
                .isEqualByComparingTo("0.146"); // 0.250 * 7 / 12 = 0.145833... -> 0.146
        assertThat(GlDepreciationCalculator.adjustRateForShortPeriod(bd("0.500"), 6))
                .isEqualByComparingTo("0.250");

        // 閏年 2024-02-01 〜 2024-02-29 はちょうど1か月
        assertThat(GlDepreciationCalculator.countCalendarMonths(
                LocalDate.of(2024, 2, 1), LocalDate.of(2024, 2, 29))).isEqualTo(1);
        assertThat(GlDepreciationCalculator.countCalendarMonths(
                LocalDate.of(2026, 7, 15), LocalDate.of(2026, 9, 30))).isEqualTo(3);

        // 期中供用（12か月期で10/15〜12/31 -> 3か月）
        GlDepreciationRate rate4 = loadRatesFromV292().get(4);
        CalculationResult mid = GlDepreciationCalculator.calculatePeriodDepreciation(
                new CalculationInput("TANGIBLE", "NORMAL", "DECLINING_BALANCE_200",
                        bd("400000"), bd("400000"), null, false, 0, 4, null, BigDecimal.ONE,
                        LocalDate.of(2026, 10, 15),
                        LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                        null, null),
                rate4);
        assertThat(mid.periodMonths()).isEqualTo(12);
        assertThat(mid.usedMonths()).isEqualTo(3);
        assertThat(mid.depreciationAmount()).isEqualByComparingTo("50000"); // 400,000 * 0.500 * 3 / 12

        // 一括償却（施行令133条の2）: 6か月期は供用月割なし・6/36で計算
        CalculationResult lump1 = GlDepreciationCalculator.calculatePeriodDepreciation(
                new CalculationInput("TANGIBLE", "LUMP_SUM_3Y", "LUMP_SUM_3Y",
                        bd("180000"), bd("180000"), null, false, 0, null, null, BigDecimal.ZERO,
                        LocalDate.of(2026, 12, 1),
                        LocalDate.of(2026, 7, 1), LocalDate.of(2026, 12, 31),
                        null, null),
                null);
        assertThat(lump1.depreciationAmount()).isEqualByComparingTo("30000"); // 180,000 * 6 / 36

        // 累積36か月到達時は残高全額を償却して0円
        CalculationResult lumpFinal = GlDepreciationCalculator.calculatePeriodDepreciation(
                new CalculationInput("TANGIBLE", "LUMP_SUM_3Y", "LUMP_SUM_3Y",
                        bd("180000"), bd("30000"), null, false, 30, null, null, BigDecimal.ZERO,
                        LocalDate.of(2026, 12, 1),
                        LocalDate.of(2029, 7, 1), LocalDate.of(2029, 12, 31),
                        null, null),
                null);
        assertThat(lumpFinal.depreciationAmount()).isEqualByComparingTo("30000");
        assertThat(lumpFinal.closingBookValue()).isEqualByComparingTo("0");

        // 繰延資産（既定5年均等 & 任意金額指定）
        CalculationResult defDefault = GlDepreciationCalculator.calculatePeriodDepreciation(
                new CalculationInput("DEFERRED", "DEFERRED_ARBITRARY", "ARBITRARY",
                        bd("250000"), bd("250000"), null, false, 0, null, 5, BigDecimal.ZERO,
                        LocalDate.of(2026, 1, 1),
                        LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                        null, null),
                null);
        assertThat(defDefault.depreciationAmount()).isEqualByComparingTo("50000");
        CalculationResult defCustom = GlDepreciationCalculator.calculatePeriodDepreciation(
                new CalculationInput("DEFERRED", "DEFERRED_ARBITRARY", "ARBITRARY",
                        bd("250000"), bd("250000"), null, false, 0, null, 5, BigDecimal.ZERO,
                        LocalDate.of(2026, 1, 1),
                        LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                        null, bd("120000")),
                null);
        assertThat(defCustom.depreciationAmount()).isEqualByComparingTo("120000");
        assertThatThrownBy(() -> GlDepreciationCalculator.calculatePeriodDepreciation(
                new CalculationInput("DEFERRED", "DEFERRED_ARBITRARY", "ARBITRARY",
                        bd("250000"), bd("250000"), null, false, 0, null, 5, BigDecimal.ZERO,
                        LocalDate.of(2026, 1, 1),
                        LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                        null, bd("250001")),
                null)).isInstanceOf(IllegalArgumentException.class);

        // 前払費用 100,000円 / 3か月 -> 33,333 / 33,333 / 33,334 で残高0
        List<DeferralMonthItem> plan = GlDepreciationCalculator.buildMonthlyDeferralPlan(
                bd("100000"), YearMonth.of(2026, 4), YearMonth.of(2026, 6));
        assertThat(plan).hasSize(3);
        assertThat(plan.get(0).amount()).isEqualByComparingTo("33333");
        assertThat(plan.get(1).amount()).isEqualByComparingTo("33333");
        assertThat(plan.get(2).amount()).isEqualByComparingTo("33334");
        assertThat(plan.get(2).remainingAfter()).isEqualByComparingTo("0");
    }

    private static Set<String> eligibleCodes(String cost, LocalDate acqDate, int periodMonths, String used) {
        return GlDepreciationCalculator.evaluateTreatments(bd(cost), acqDate, "TANGIBLE", periodMonths, bd(used))
                .options().stream()
                .filter(GlDepreciationCalculator.TreatmentOption::eligible)
                .map(GlDepreciationCalculator.TreatmentOption::treatmentCode)
                .collect(Collectors.toSet());
    }

    private static void assertRate(GlDepreciationRate r, String sl, String db, String rev, String guar) {
        assertThat(r.getSlRate()).isEqualByComparingTo(sl);
        assertThat(r.getDb200Rate()).isEqualByComparingTo(db);
        if (rev == null) {
            assertThat(r.getDb200RevisedRate()).isNull();
        } else {
            assertThat(r.getDb200RevisedRate()).isEqualByComparingTo(rev);
        }
        if (guar == null) {
            assertThat(r.getDb200GuaranteeRate()).isNull();
        } else {
            assertThat(r.getDb200GuaranteeRate()).isEqualByComparingTo(guar);
        }
    }

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }
}
