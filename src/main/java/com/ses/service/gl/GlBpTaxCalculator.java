package com.ses.service.gl;

import com.ses.entity.BpCompany;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.regex.Pattern;

/**
 * BP支払の適格請求書登録判定・経過措置控除割合・年間上限判定の純粋計算部品（#1571）。
 *
 * <p>根拠（2026-12-28 原文確認済み）:
 * <ul>
 *   <li>国税庁 No.6375 / インボイス制度Q&A 問113・問113-3（令和8年度税制改正）</li>
 *   <li>経過措置控除割合: 80%（〜2026-09-30）→ 70%（2026-10-01〜2028-09-30）→
 *       50%（2028-10-01〜2030-09-30）→ 30%（2030-10-01〜2031-09-30）→ 0%（2031-10-01〜）</li>
 *   <li>年間上限: 2026-10-01 以後に開始する課税期間は税込 1 億円（それ以前は税込 10 億円）</li>
 * </ul></p>
 */
public final class GlBpTaxCalculator {

    private static final Pattern REG_NO_PATTERN = Pattern.compile("^T[0-9]{13}$");
    public static final LocalDate CAP_REFORM_DATE = LocalDate.of(2026, 10, 1);
    public static final BigDecimal CAP_AFTER_REFORM = new BigDecimal("100000000");
    public static final BigDecimal CAP_BEFORE_REFORM = new BigDecimal("1000000000");
    public static final BigDecimal WARNING_RATIO = new BigDecimal("0.80");

    private GlBpTaxCalculator() {
    }

    /** 役務提供終了日時点でBP会社が適格請求書発行事業者として有効に存在するか判定する。 */
    public static boolean isInvoiceRegisteredAsOf(BpCompany company, LocalDate serviceEndDate) {
        if (company == null || serviceEndDate == null) {
            return false;
        }
        String regNo = company.getInvoiceRegistrationNumber();
        if (regNo == null || !REG_NO_PATTERN.matcher(regNo.trim()).matches()) {
            return false;
        }
        if (company.getInvoiceRegDate() != null && serviceEndDate.isBefore(company.getInvoiceRegDate())) {
            return false;
        }
        // 登録取消の効力発生日以降は未登録扱い
        if (company.getInvoiceCancelDate() != null && !serviceEndDate.isBefore(company.getInvoiceCancelDate())) {
            return false;
        }
        return true;
    }

    /**
     * 経過措置の控除計算結果（すべて整数円）。
     *
     * @param expenseAmount    外注費へ計上する金額（税抜＋控除不可税相当額）
     * @param deductibleTax    仮払消費税等へ計上する金額
     * @param nonDeductibleTax 控除不可のため外注費へ算入する税相当額
     * @param grossAmount      買掛金へ計上する税込合計額
     */
    public record BpTaxSplit(
            BigDecimal expenseAmount,
            BigDecimal deductibleTax,
            BigDecimal nonDeductibleTax,
            BigDecimal grossAmount
    ) {
    }

    /**
     * 税抜額と消費税額（届いた請求書額を優先）と控除割合から仕訳金額へ分解する。
     */
    public static BpTaxSplit split(BigDecimal exclusiveAmount,
                                   BigDecimal taxAmount,
                                   BigDecimal deductibleRatio,
                                   boolean exclusiveAndTaxable,
                                   RoundingMode roundingMode) {
        BigDecimal base = safeYen(exclusiveAmount);
        BigDecimal tax = safeYen(taxAmount);
        BigDecimal gross = base.add(tax);
        if (!exclusiveAndTaxable || tax.signum() == 0) {
            return new BpTaxSplit(gross, BigDecimal.ZERO, BigDecimal.ZERO, gross);
        }
        BigDecimal ratio = deductibleRatio == null ? BigDecimal.ONE : deductibleRatio;
        RoundingMode mode = roundingMode == null ? RoundingMode.DOWN : roundingMode;
        BigDecimal deductible;
        if (ratio.compareTo(BigDecimal.ONE) >= 0) {
            deductible = tax;
        } else if (ratio.signum() <= 0) {
            deductible = BigDecimal.ZERO;
        } else {
            deductible = tax.multiply(ratio).setScale(0, mode);
        }
        BigDecimal nonDeductible = tax.subtract(deductible);
        return new BpTaxSplit(base.add(nonDeductible), deductible, nonDeductible, gross);
    }

    /** 課税期間の開始日から、登録なし相手に対する年間税込仕入上限額を返す。 */
    public static BigDecimal annualTransitionalCap(LocalDate periodStart) {
        if (periodStart != null && !periodStart.isBefore(CAP_REFORM_DATE)) {
            return CAP_AFTER_REFORM;
        }
        return CAP_BEFORE_REFORM;
    }

    /** 上限の80%警告しきい値を返す。 */
    public static BigDecimal warningThreshold(LocalDate periodStart) {
        return annualTransitionalCap(periodStart).multiply(WARNING_RATIO).setScale(0, RoundingMode.DOWN);
    }

    /** 役務提供終了日基準で経過措置の表示文言を返す（控除割合100%未満のときのみ）。 */
    public static String transitionalLabel(BigDecimal deductibleRatio) {
        if (deductibleRatio == null || deductibleRatio.compareTo(BigDecimal.ONE) >= 0) {
            return null;
        }
        BigDecimal pct = deductibleRatio.multiply(new BigDecimal("100")).stripTrailingZeros();
        return "経過措置" + pct.toPlainString() + "%控除適用";
    }

    private static BigDecimal safeYen(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v.setScale(0, RoundingMode.UNNECESSARY);
    }
}
