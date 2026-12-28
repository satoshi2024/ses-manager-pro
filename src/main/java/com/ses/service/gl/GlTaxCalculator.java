package com.ses.service.gl;

import com.ses.entity.gl.GlSetting;
import com.ses.entity.gl.GlTaxCode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

/**
 * 会計帳簿の消費税・控除割合・遅入力期限の純粋計算部品。
 *
 * <p>すべての計算を {@link BigDecimal} で行い、{@code double} / {@code float} を使用しない。
 * 端数処理は {@link GlSetting#getTaxRoundingMode()}（{@code DOWN} / {@code HALF_UP} / {@code UP}）に従う。</p>
 *
 * <ul>
 *   <li>税抜金額からの計算: {@code tax = round(base * rate, 0, mode)}</li>
 *   <li>税込金額からの逆算: {@code tax = round(gross * rate / (1 + rate), 0, mode)}、{@code base = gross - tax}</li>
 *   <li>経過措置（控除割合 {@code d < 1}）: {@code deductibleTax = round(tax * d, 0, mode)}、
 *       {@code nonDeductibleTax = tax - deductibleTax}（仮払消費税等は {@code deductibleTax}、
 *       費用本体は {@code base + nonDeductibleTax}）</li>
 * </ul>
 */
public final class GlTaxCalculator {

    private static final BigDecimal ONE = BigDecimal.ONE;

    private GlTaxCalculator() {
    }

    /** 税抜金額・税込金額から分解した計算結果（すべて整数円）。 */
    public record TaxBreakdown(
            BigDecimal baseAmount,
            BigDecimal fullTaxAmount,
            BigDecimal deductibleTaxAmount,
            BigDecimal nonDeductibleTaxAmount,
            BigDecimal grossAmount,
            BigDecimal appliedRate,
            BigDecimal nationalRate,
            BigDecimal localRate,
            BigDecimal deductibleRatio
    ) {
        /** 仕入費用等へ算入する額（税抜＋控除不可消費税相当額）。 */
        public BigDecimal expenseAmount() {
            return baseAmount.add(nonDeductibleTaxAmount);
        }
    }

    /** 端数処理文字列を {@link RoundingMode} に変換する（未指定は {@code DOWN}）。 */
    public static RoundingMode parseRoundingMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return RoundingMode.DOWN;
        }
        return switch (mode) {
            case "DOWN" -> RoundingMode.DOWN;
            case "HALF_UP" -> RoundingMode.HALF_UP;
            case "UP" -> RoundingMode.UP;
            default -> throw new IllegalArgumentException("Unsupported tax rounding mode: " + mode);
        };
    }

    /**
     * 税抜金額から消費税額と控除割合を適用した内訳を計算する。
     *
     * @param exclusiveAmount 税抜金額（整数円、0以上）
     * @param taxCode         取引日に有効な税区分
     * @param roundingMode    端数処理
     */
    public static TaxBreakdown fromExclusive(BigDecimal exclusiveAmount,
                                             GlTaxCode taxCode,
                                             RoundingMode roundingMode) {
        requireNonNegativeYen(exclusiveAmount, "exclusiveAmount");
        if (taxCode == null || isZeroRate(taxCode)) {
            return zeroBreakdown(exclusiveAmount, taxCode);
        }
        RoundingMode mode = roundingMode == null ? RoundingMode.DOWN : roundingMode;
        BigDecimal rate = safe(taxCode.getTaxRate());
        BigDecimal fullTax = exclusiveAmount.multiply(rate).setScale(0, mode);
        BigDecimal gross = exclusiveAmount.add(fullTax);
        return applyDeductible(exclusiveAmount, fullTax, gross, taxCode, mode);
    }

    /**
     * 税込金額から税抜金額・消費税額・控除割合適用額を逆算する。
     *
     * @param inclusiveAmount 税込金額（整数円、0以上）
     * @param taxCode         取引日に有効な税区分
     * @param roundingMode    端数処理
     */
    public static TaxBreakdown fromInclusive(BigDecimal inclusiveAmount,
                                             GlTaxCode taxCode,
                                             RoundingMode roundingMode) {
        requireNonNegativeYen(inclusiveAmount, "inclusiveAmount");
        if (taxCode == null || isZeroRate(taxCode)) {
            return zeroBreakdown(inclusiveAmount, taxCode);
        }
        RoundingMode mode = roundingMode == null ? RoundingMode.DOWN : roundingMode;
        BigDecimal rate = safe(taxCode.getTaxRate());
        BigDecimal divisor = ONE.add(rate);
        // 税込×率÷(1+率) を丸め誤差のないよう直接計算する（先に小数を丸めない）
        BigDecimal fullTax = inclusiveAmount.multiply(rate).divide(divisor, 0, mode);
        BigDecimal base = inclusiveAmount.subtract(fullTax);
        return applyDeductible(base, fullTax, inclusiveAmount, taxCode, mode);
    }

    /**
     * 通常業務処理サイクルの入力期限日を返す。
     * 既定は {@code transactionDate.plusMonths(2)}（上限 2 か月）。
     * 日数が明示指定された場合も {@code transactionDate.plusMonths(2)} を超えない。
     */
    public static LocalDate normalEntryDeadline(GlSetting setting, LocalDate transactionDate) {
        if (transactionDate == null) {
            throw new IllegalArgumentException("transactionDate is required");
        }
        LocalDate maxDeadline = transactionDate.plusMonths(2);
        if (setting == null) {
            return maxDeadline;
        }
        Integer months = setting.getNormalBusinessCycleMonths();
        int effectiveMonths = (months != null && months >= 1 && months <= 2) ? months : 2;
        LocalDate monthDeadline = transactionDate.plusMonths(effectiveMonths);
        Integer days = setting.getNormalBusinessCycleDays();
        if (days != null && days >= 1) {
            LocalDate dayDeadline = transactionDate.plusDays(Math.min(days, 60));
            return dayDeadline.isBefore(monthDeadline) ? dayDeadline : monthDeadline;
        }
        return monthDeadline.isAfter(maxDeadline) ? maxDeadline : monthDeadline;
    }

    /**
     * 取引日と入力日（DB日付）から、通常の業務処理サイクルを超えた遅入力か判定する。
     * 期限日当日は {@code false}、1日でも超えたら {@code true}。
     */
    public static boolean isLateEntry(GlSetting setting, LocalDate transactionDate, LocalDate enteredDate) {
        if (transactionDate == null || enteredDate == null) {
            return false;
        }
        return enteredDate.isAfter(normalEntryDeadline(setting, transactionDate));
    }

    /** 整数円（小数部なし）かつ 0 より大きいか確認する。 */
    public static boolean isPositiveWholeYen(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            return false;
        }
        return amount.stripTrailingZeros().scale() <= 0;
    }

    private static TaxBreakdown applyDeductible(BigDecimal base,
                                                BigDecimal fullTax,
                                                BigDecimal gross,
                                                GlTaxCode taxCode,
                                                RoundingMode mode) {
        BigDecimal ratio = safe(taxCode.getDeductibleRatio());
        BigDecimal deductible;
        if (ratio.compareTo(ONE) >= 0) {
            deductible = fullTax;
        } else if (ratio.signum() <= 0) {
            deductible = BigDecimal.ZERO;
        } else {
            deductible = fullTax.multiply(ratio).setScale(0, mode);
        }
        BigDecimal nonDeductible = fullTax.subtract(deductible);
        return new TaxBreakdown(
                base.setScale(0, RoundingMode.UNNECESSARY),
                fullTax,
                deductible,
                nonDeductible,
                gross.setScale(0, RoundingMode.UNNECESSARY),
                safe(taxCode.getTaxRate()),
                safe(taxCode.getNationalRate()),
                safe(taxCode.getLocalRate()),
                ratio
        );
    }

    private static TaxBreakdown zeroBreakdown(BigDecimal amount, GlTaxCode taxCode) {
        BigDecimal zero = BigDecimal.ZERO;
        BigDecimal whole = amount.setScale(0, RoundingMode.UNNECESSARY);
        return new TaxBreakdown(
                whole,
                zero,
                zero,
                zero,
                whole,
                taxCode == null ? zero : safe(taxCode.getTaxRate()),
                taxCode == null ? zero : safe(taxCode.getNationalRate()),
                taxCode == null ? zero : safe(taxCode.getLocalRate()),
                taxCode == null ? zero : safe(taxCode.getDeductibleRatio())
        );
    }

    private static boolean isZeroRate(GlTaxCode taxCode) {
        return taxCode.getTaxRate() == null || taxCode.getTaxRate().signum() == 0;
    }

    private static void requireNonNegativeYen(BigDecimal amount, String field) {
        if (amount == null || amount.signum() < 0) {
            throw new IllegalArgumentException(field + " must be non-negative");
        }
        if (amount.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException(field + " must be an integer yen amount");
        }
    }

    private static BigDecimal safe(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
