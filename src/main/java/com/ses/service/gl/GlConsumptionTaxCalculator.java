package com.ses.service.gl;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * 一般課税の消費税集計・全額控除判定・納付税額見積もりの純粋計算部品（{@link BigDecimal} 専用）。
 *
 * <p>根拠法令（2026-12-29 原文確認済）:</p>
 * <ul>
 *   <li>国税庁 No.6401: 課税売上高5億円以下（1年未満期は 課税売上高 ÷ 月数 × 12 の年換算）
 *       かつ課税売上割合95%以上で全額控除。預金利息等の非課税売上は分母に含める。</li>
 *   <li>国税庁 No.6351: 課税標準額1,000円未満切捨て、差引税額（国税）および地方消費税額（国税 × 22/78）は100円未満切捨て。</li>
 *   <li>国税庁 No.6375: 税抜経理方式では仮受消費税等 − 仮払消費税等の精算差額を雑収入／雑損失で処理。</li>
 * </ul>
 */
public final class GlConsumptionTaxCalculator {

    public static final BigDecimal SALES_THRESHOLD_500M = new BigDecimal("500000000");
    private static final BigDecimal THOUSAND = BigDecimal.valueOf(1000);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);
    private static final BigDecimal NINETY_FIVE = BigDecimal.valueOf(95);
    private static final BigDecimal TWENTY_TWO = BigDecimal.valueOf(22);
    private static final BigDecimal SEVENTY_EIGHT = BigDecimal.valueOf(78);

    private GlConsumptionTaxCalculator() {
    }

    /** 税率・区分別の集計行（すべて円整数）。 */
    public record TaxLineAggregate(
            String taxCategory,
            String taxCode,
            String taxCodeName,
            BigDecimal taxRate,
            BigDecimal nationalRate,
            BigDecimal localRate,
            BigDecimal deductibleRatio,
            boolean bookOnlyException,
            BigDecimal baseAmount,
            BigDecimal taxAmount,
            long lineCount
    ) {
    }

    /** 全額控除判定・納付見込み結果。 */
    public record TaxEstimate(
            int periodMonths,
            BigDecimal taxableSalesExcl,
            BigDecimal salesRefundExcl,
            BigDecimal exemptExportSales,
            BigDecimal nonTaxableSales,
            BigDecimal netTaxableSales,
            BigDecimal totalSalesForRatio,
            BigDecimal annualizedTaxableSales,
            BigDecimal taxableSalesRatioPercent,
            boolean within500Million,
            boolean atLeast95Percent,
            boolean fullDeductionEligible,
            String ineligibleReason,
            BigDecimal taxableBaseFloored1000,
            BigDecimal outputNationalTax,
            BigDecimal refundNationalTax,
            BigDecimal inputNationalTax,
            BigDecimal estimatedNationalTax,
            BigDecimal estimatedLocalTax,
            BigDecimal estimatedTotalTax,
            BigDecimal grossOutputTaxSum,
            BigDecimal grossInputTaxSum
    ) {
    }

    /**
     * 一般課税の全額控除判定と納付（還付）税額見込みを算出する。
     *
     * <p>5億円超または課税売上割合95%未満の場合、見込み税額は {@code null} を返し、
     * 個別対応方式／一括比例配分方式が必要である旨の理由を設定する。</p>
     */
    public static TaxEstimate estimate(List<TaxLineAggregate> rows, int periodMonths) {
        int months = Math.max(1, periodMonths);
        BigDecimal taxableSales = BigDecimal.ZERO;
        BigDecimal salesRefund = BigDecimal.ZERO;
        BigDecimal exemptExport = BigDecimal.ZERO;
        BigDecimal nonTaxableSales = BigDecimal.ZERO;
        BigDecimal grossOutputTax = BigDecimal.ZERO;
        BigDecimal grossRefundTax = BigDecimal.ZERO;
        BigDecimal grossInputTax = BigDecimal.ZERO;

        BigDecimal outputNationalTotal = BigDecimal.ZERO;
        BigDecimal refundNationalTotal = BigDecimal.ZERO;
        BigDecimal inputNationalTotal = BigDecimal.ZERO;
        BigDecimal baseFlooredTotal = BigDecimal.ZERO;

        // 税率別課税標準（1,000円未満切捨てを税率ごとに適用）
        java.util.Map<BigDecimal, BigDecimal> salesBaseByRate = new java.util.TreeMap<>();
        java.util.Map<BigDecimal, BigDecimal> natRateByRate = new java.util.TreeMap<>();

        for (TaxLineAggregate r : rows) {
            BigDecimal base = nz(r.baseAmount());
            BigDecimal tax = nz(r.taxAmount());
            BigDecimal rate = nz(r.taxRate());
            BigDecimal natRate = nz(r.nationalRate());
            switch (r.taxCategory()) {
                case "TAXABLE_SALES" -> {
                    taxableSales = taxableSales.add(base);
                    grossOutputTax = grossOutputTax.add(tax);
                    if (rate.signum() > 0) {
                        salesBaseByRate.merge(rate, base, BigDecimal::add);
                        natRateByRate.putIfAbsent(rate, natRate);
                    }
                }
                case "SALES_REFUND" -> {
                    salesRefund = salesRefund.add(base);
                    grossRefundTax = grossRefundTax.add(tax);
                    if (rate.signum() > 0) {
                        refundNationalTotal = refundNationalTotal.add(splitNationalTax(tax, rate, natRate));
                    }
                }
                case "EXEMPT_EXPORT" -> exemptExport = exemptExport.add(base);
                case "NON_TAXABLE" -> nonTaxableSales = nonTaxableSales.add(base);
                case "TAXABLE_PURCHASE" -> {
                    grossInputTax = grossInputTax.add(tax);
                    if (rate.signum() > 0) {
                        inputNationalTotal = inputNationalTotal.add(splitNationalTax(tax, rate, natRate));
                    }
                }
                case "PURCHASE_REFUND" -> {
                    grossInputTax = grossInputTax.subtract(tax);
                    if (rate.signum() > 0) {
                        inputNationalTotal = inputNationalTotal.subtract(splitNationalTax(tax, rate, natRate));
                    }
                }
                default -> {
                    // OUT_OF_SCOPE 等は課税売上割合・税額集計に含めない
                }
            }
        }

        for (var e : salesBaseByRate.entrySet()) {
            BigDecimal rate = e.getKey();
            BigDecimal natRate = natRateByRate.getOrDefault(rate, BigDecimal.ZERO);
            BigDecimal floored = floorToUnit(e.getValue(), THOUSAND);
            baseFlooredTotal = baseFlooredTotal.add(floored);
            outputNationalTotal = outputNationalTotal.add(floored.multiply(natRate).setScale(0, RoundingMode.DOWN));
        }

        BigDecimal netTaxableSales = taxableSales.subtract(salesRefund).add(exemptExport);
        BigDecimal totalSales = netTaxableSales.add(nonTaxableSales);
        BigDecimal annualized = months < 12
                ? netTaxableSales.multiply(TWELVE).divide(BigDecimal.valueOf(months), 0, RoundingMode.DOWN)
                : netTaxableSales;

        // 浮動小数を使わず厳密な整数比較で境界判定
        boolean within500m = netTaxableSales.multiply(TWELVE)
                .compareTo(SALES_THRESHOLD_500M.multiply(BigDecimal.valueOf(Math.min(months, 12)))) <= 0;
        if (months > 12) {
            within500m = netTaxableSales.compareTo(SALES_THRESHOLD_500M) <= 0;
        }
        boolean atLeast95 = totalSales.signum() <= 0
                || netTaxableSales.multiply(HUNDRED).compareTo(totalSales.multiply(NINETY_FIVE)) >= 0;
        BigDecimal ratioPct = totalSales.signum() <= 0
                ? new BigDecimal("100.00")
                : netTaxableSales.multiply(HUNDRED).divide(totalSales, 2, RoundingMode.DOWN);

        boolean eligible = within500m && atLeast95;
        String reason = null;
        if (!within500m && !atLeast95) {
            reason = "課税売上高が年換算5億円を超え、かつ課税売上割合が95%未満です。個別対応方式か一括比例配分方式での計算が必要です（No.6401）。";
        } else if (!within500m) {
            reason = "課税売上高が年換算5億円を超えています。個別対応方式か一括比例配分方式での計算が必要です（No.6401）。";
        } else if (!atLeast95) {
            reason = "課税売上割合が95%未満です（預金利息等の非課税売上を含めて判定）。個別対応方式か一括比例配分方式での計算が必要です（No.6401）。";
        }

        BigDecimal netOutputTax = grossOutputTax.subtract(grossRefundTax);
        if (!eligible) {
            return new TaxEstimate(months, taxableSales, salesRefund, exemptExport, nonTaxableSales,
                    netTaxableSales, totalSales, annualized, ratioPct,
                    within500m, atLeast95, false, reason,
                    baseFlooredTotal, outputNationalTotal, refundNationalTotal, inputNationalTotal,
                    null, null, null, netOutputTax, grossInputTax);
        }

        BigDecimal rawNational = outputNationalTotal.subtract(refundNationalTotal).subtract(inputNationalTotal);
        BigDecimal estNational;
        BigDecimal estLocal;
        if (rawNational.signum() >= 0) {
            // 納付: 国税・地方税とも100円未満切捨て（No.6351）
            estNational = floorToUnit(rawNational, HUNDRED);
            estLocal = floorToUnit(estNational.multiply(TWENTY_TWO).divide(SEVENTY_EIGHT, 0, RoundingMode.DOWN), HUNDRED);
        } else {
            // 還付: 1円単位（マイナス表示）
            estNational = rawNational;
            estLocal = rawNational.multiply(TWENTY_TWO).divide(SEVENTY_EIGHT, 0, RoundingMode.DOWN);
        }
        return new TaxEstimate(months, taxableSales, salesRefund, exemptExport, nonTaxableSales,
                netTaxableSales, totalSales, annualized, ratioPct,
                within500m, atLeast95, true, null,
                baseFlooredTotal, outputNationalTotal, refundNationalTotal, inputNationalTotal,
                estNational, estLocal, estNational.add(estLocal), netOutputTax, grossInputTax);
    }

    /** 合計税額から国税分を案分（端数切捨て）。 */
    private static BigDecimal splitNationalTax(BigDecimal totalTax, BigDecimal totalRate, BigDecimal natRate) {
        if (totalTax.signum() == 0 || totalRate.signum() == 0) {
            return BigDecimal.ZERO;
        }
        return totalTax.multiply(natRate).divide(totalRate, 0, RoundingMode.DOWN);
    }

    public static BigDecimal floorToUnit(BigDecimal value, BigDecimal unit) {
        if (value == null || value.signum() == 0) {
            return BigDecimal.ZERO;
        }
        return value.divide(unit, 0, RoundingMode.DOWN).multiply(unit);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
