package com.ses.service.gl;

import com.ses.entity.gl.GlDepreciationRate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Period;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

/**
 * 固定資産の償却費・扱い候補・前払費用スケジュールの純粋計算部品（DB 非依存・{@link BigDecimal} 専用）。
 *
 * <p>根拠法令（2026-12-29 原文確認済）:</p>
 * <ul>
 *   <li>No.5403 / 法人税法施行令133条: 10万円未満は少額減価償却資産（即時費用化可）</li>
 *   <li>法人税法施行令133条の2: 20万円未満の一括償却資産 = 取得価額 × 当該事業年度の月数 ÷ 36（端数1月未満切上げ。期中供用月割なし）</li>
 *   <li>No.5408（令和8年度改正）: 2026-04-01〜2029-03-31 取得分は40万円未満（前は30万円未満）、1期上限300万円（1年未満期は 300万円 ÷ 12 × 月数）</li>
 *   <li>No.5410 / 耐用年数省令5条2項・4項・通達5-1-1: 1年未満期の償却率・改定償却率は × 月数 ÷ 12 を小数点以下3位未満切上げ</li>
 *   <li>法人税法施行令59条: 期中供用資産は 償却限度額 × 供用月数 ÷ 事業年度月数（1月未満切上げ）</li>
 *   <li>法人税法施行令61条1項2号: 有形通常資産は備忘価額1円を残す。無形固定資産・一括償却・繰延資産・特例は0円まで償却</li>
 *   <li>ASBJ 実務対応報告19号 / 法人税法施行令64条: 創立費・開業費は税務任意償却、会計は5年以内定額法が原則</li>
 * </ul>
 *
 * <p>端数処理: 償却費・一括償却額・少額特例上限は {@link RoundingMode#DOWN}（円未満切捨て）、
 * 1年未満期の償却率・改定償却率は {@link RoundingMode#CEILING}（小数点以下3位未満切上げ）。</p>
 */
public final class GlDepreciationCalculator {

    public static final BigDecimal LIMIT_100K = new BigDecimal("100000");
    public static final BigDecimal LIMIT_200K = new BigDecimal("200000");
    public static final BigDecimal LIMIT_300K = new BigDecimal("300000");
    public static final BigDecimal LIMIT_400K = new BigDecimal("400000");
    public static final BigDecimal SME_ANNUAL_CAP = new BigDecimal("3000000");
    public static final LocalDate SME_400K_START = LocalDate.of(2026, 4, 1);
    public static final LocalDate SME_400K_END = LocalDate.of(2029, 3, 31);

    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);
    private static final BigDecimal THIRTY_SIX = BigDecimal.valueOf(36);

    private GlDepreciationCalculator() {
    }

    public record TreatmentOption(
            String treatmentCode,
            String label,
            boolean eligible,
            String note,
            BigDecimal recommendedResidualValue,
            String recommendedMethod
    ) {
    }

    public record TreatmentEvaluation(
            BigDecimal acquisitionCost,
            LocalDate acquisitionDate,
            int periodMonths,
            BigDecimal smeThreshold,
            BigDecimal smePeriodCap,
            BigDecimal smeUsedInPeriod,
            BigDecimal smeRemainingCap,
            boolean smeWithinTerm,
            boolean smeFitsRemainingCap,
            List<TreatmentOption> options
    ) {
    }

    public record CalculationInput(
            String assetKind,
            String treatment,
            String method,
            BigDecimal acquisitionCost,
            BigDecimal openingBookValue,
            BigDecimal priorRevisedAcquisitionCost,
            boolean priorRevisedRateApplied,
            int priorLumpSumMonths,
            Integer usefulLifeYears,
            Integer deferredAmortYears,
            BigDecimal residualValue,
            LocalDate inServiceDate,
            LocalDate periodStart,
            LocalDate periodEnd,
            LocalDate disposalDate,
            BigDecimal customDeferredAmount
    ) {
    }

    public record CalculationResult(
            int periodMonths,
            int usedMonths,
            BigDecimal openingBookValue,
            BigDecimal depreciationLimit,
            BigDecimal depreciationAmount,
            BigDecimal closingBookValue,
            BigDecimal revisedAcquisitionCost,
            boolean revisedRateApplied,
            BigDecimal appliedRate,
            BigDecimal annualGuaranteeAmount,
            BigDecimal adjustedBeforeAmount
    ) {
    }

    public record DeferralMonthItem(
            String workMonth,
            BigDecimal amount,
            BigDecimal remainingAfter
    ) {
    }

    /**
     * 暦に従って月数を計算し、1月に満たない端数を1月へ切上げる（法人税法施行令59条2項・耐用年数省令5条5項・No.5408）。
     */
    public static int countCalendarMonths(LocalDate startInclusive, LocalDate endInclusive) {
        if (startInclusive == null || endInclusive == null || endInclusive.isBefore(startInclusive)) {
            return 0;
        }
        Period p = Period.between(startInclusive, endInclusive.plusDays(1));
        int months = p.getYears() * 12 + p.getMonths();
        if (p.getDays() > 0) {
            months += 1;
        }
        return months;
    }

    /** 少額減価償却資産の特例（No.5408）の1期あたり上限額（1年未満期は月数按分、円未満切捨て）。 */
    public static BigDecimal computeSmePeriodCap(int periodMonths) {
        int m = Math.min(Math.max(periodMonths, 1), 12);
        if (m == 12) {
            return SME_ANNUAL_CAP;
        }
        return SME_ANNUAL_CAP.multiply(BigDecimal.valueOf(m))
                .divide(TWELVE, 0, RoundingMode.DOWN);
    }

    /** 取得日時点の少額特例上限単価（2026-03-31以前=30万円未満、2026-04-01〜2029-03-31=40万円未満）。 */
    public static BigDecimal resolveSmeThreshold(LocalDate acquisitionDate) {
        if (acquisitionDate == null) {
            return LIMIT_400K;
        }
        return acquisitionDate.isBefore(SME_400K_START) ? LIMIT_300K : LIMIT_400K;
    }

    /** 取得価額・取得日・資産区分から利用可能な償却扱いの候補を返す（選択は人が行う）。 */
    public static TreatmentEvaluation evaluateTreatments(BigDecimal acquisitionCost,
                                                         LocalDate acquisitionDate,
                                                         String assetKind,
                                                         int periodMonths,
                                                         BigDecimal smeUsedInPeriod) {
        BigDecimal cost = nz(acquisitionCost);
        BigDecimal used = nz(smeUsedInPeriod);
        BigDecimal cap = computeSmePeriodCap(periodMonths);
        BigDecimal remaining = cap.subtract(used).max(BigDecimal.ZERO);
        BigDecimal threshold = resolveSmeThreshold(acquisitionDate);
        boolean withinTerm = acquisitionDate != null && !acquisitionDate.isAfter(SME_400K_END);
        boolean fitsRemaining = cost.compareTo(remaining) <= 0;

        List<TreatmentOption> options = new ArrayList<>();
        if ("DEFERRED".equals(assetKind)) {
            options.add(new TreatmentOption(
                    "DEFERRED_ARBITRARY",
                    "繰延資産（任意償却・初期値5年均等）",
                    true,
                    "税務上は任意償却。会計上は5年以内の定額法が原則（ASBJ実務対応報告19号）",
                    BigDecimal.ZERO,
                    "ARBITRARY"
            ));
            options.add(new TreatmentOption(
                    "EXPENSE",
                    "支出時に全額費用処理",
                    true,
                    "創立費・開業費は支出時に全額費用処理することも認められます",
                    BigDecimal.ZERO,
                    "IMMEDIATE"
            ));
            return new TreatmentEvaluation(cost, acquisitionDate, periodMonths, threshold, cap, used, remaining,
                    withinTerm, false, options);
        }

        boolean isIntangible = "INTANGIBLE".equals(assetKind);
        String normalMethod = isIntangible ? "STRAIGHT_LINE" : "DECLINING_BALANCE_200";
        BigDecimal normalResidual = isIntangible ? BigDecimal.ZERO : BigDecimal.ONE;

        if (cost.compareTo(LIMIT_100K) < 0) {
            options.add(new TreatmentOption(
                    "EXPENSE",
                    "少額減価償却資産（全額費用化・10万円未満）",
                    true,
                    "供用事業年度で全額損金算入可（No.5403 / 施行令133条）",
                    BigDecimal.ZERO,
                    "IMMEDIATE"
            ));
        }
        if (cost.compareTo(LIMIT_200K) < 0) {
            options.add(new TreatmentOption(
                    "LUMP_SUM_3Y",
                    "一括償却資産（3年均等・20万円未満）",
                    true,
                    "供用月割なし。事業年度月数÷36で償却（施行令133条の2）",
                    BigDecimal.ZERO,
                    "LUMP_SUM_3Y"
            ));
        }
        if (cost.compareTo(threshold) < 0) {
            boolean eligible = withinTerm && fitsRemaining;
            String note;
            if (!withinTerm) {
                note = "特例適用期限（2029-03-31）超過のため対象外（No.5408）";
            } else if (!fitsRemaining) {
                note = "当期の特例上限残り（" + remaining.toPlainString() + "円）を超過しています（No.5408）";
            } else {
                note = (acquisitionDate != null && !acquisitionDate.isBefore(SME_400K_START)
                        ? "40万円未満（2026-04-01以後取得・令和8年度改正）"
                        : "30万円未満（2026-03-31以前取得）")
                        + "。当期上限 " + cap.toPlainString() + "円 / 残り " + remaining.toPlainString() + "円";
            }
            options.add(new TreatmentOption(
                    "SME_IMMEDIATE",
                    "中小企業者等の少額特例（全額損金算入）",
                    eligible,
                    note,
                    BigDecimal.ZERO,
                    "IMMEDIATE"
            ));
        }
        options.add(new TreatmentOption(
                "NORMAL",
                "通常償却（" + (isIntangible ? "定額法・備忘0円" : "法定: 200%定率法・備忘1円") + "）",
                true,
                isIntangible
                        ? "無形固定資産（ソフトウェア等）は定額法・備忘価額0円（施行令48条の2・61条）"
                        : "器具備品の法定償却方法は200%定率法。定額法を選ぶ場合は申告期限までに届出（No.5409）",
                normalResidual,
                normalMethod
        ));

        return new TreatmentEvaluation(cost, acquisitionDate, periodMonths, threshold, cap, used, remaining,
                withinTerm, fitsRemaining, options);
    }

    /** 1年未満事業年度の償却率・改定償却率を調整する（小数点以下3位未満切上げ、耐用年数通達5-1-1）。 */
    public static BigDecimal adjustRateForShortPeriod(BigDecimal annualRate, int periodMonths) {
        if (annualRate == null) {
            return null;
        }
        if (periodMonths >= 12) {
            return annualRate.setScale(3, RoundingMode.CEILING);
        }
        return annualRate.multiply(BigDecimal.valueOf(periodMonths))
                .divide(TWELVE, 3, RoundingMode.CEILING);
    }

    /** 事業年度（または除売却時点まで）の減価償却費を計算する。 */
    public static CalculationResult calculatePeriodDepreciation(CalculationInput in, GlDepreciationRate rate) {
        int periodMonths = countCalendarMonths(in.periodStart(), in.periodEnd());
        if (periodMonths <= 0) {
            throw new IllegalArgumentException("Invalid period dates");
        }
        LocalDate effectiveEnd = (in.disposalDate() != null && in.disposalDate().isBefore(in.periodEnd()))
                ? in.disposalDate() : in.periodEnd();
        int usedMonths;
        if (in.inServiceDate().isAfter(effectiveEnd)) {
            usedMonths = 0;
        } else {
            LocalDate effectiveStart = in.inServiceDate().isAfter(in.periodStart())
                    ? in.inServiceDate() : in.periodStart();
            usedMonths = Math.min(periodMonths, countCalendarMonths(effectiveStart, effectiveEnd));
        }

        BigDecimal opening = nz(in.openingBookValue());
        BigDecimal residual = defaultResidualValue(in.assetKind(), in.treatment(), in.residualValue());
        BigDecimal maxDepreciable = opening.subtract(residual).max(BigDecimal.ZERO);

        if (usedMonths == 0 || maxDepreciable.signum() == 0) {
            return new CalculationResult(periodMonths, usedMonths, opening, BigDecimal.ZERO,
                    BigDecimal.ZERO, opening, in.priorRevisedAcquisitionCost(),
                    in.priorRevisedRateApplied(), null, null, null);
        }

        return switch (in.treatment()) {
            case "EXPENSE", "SME_IMMEDIATE" -> new CalculationResult(
                    periodMonths, usedMonths, opening, maxDepreciable, maxDepreciable,
                    opening.subtract(maxDepreciable), null, false, BigDecimal.ONE, null, maxDepreciable);
            case "LUMP_SUM_3Y" -> calcLumpSum(in, periodMonths, usedMonths, opening, maxDepreciable);
            case "DEFERRED_ARBITRARY" -> calcDeferred(in, periodMonths, usedMonths, opening, maxDepreciable);
            case "NORMAL" -> {
                if (rate == null) {
                    throw new IllegalArgumentException("Depreciation rate row is required for NORMAL treatment");
                }
                if ("STRAIGHT_LINE".equals(in.method())) {
                    yield calcStraightLine(in, rate, periodMonths, usedMonths, opening, maxDepreciable);
                }
                yield calcDecliningBalance200(in, rate, periodMonths, usedMonths, opening, maxDepreciable);
            }
            default -> throw new IllegalArgumentException("Unsupported treatment: " + in.treatment());
        };
    }

    private static CalculationResult calcLumpSum(CalculationInput in, int periodMonths, int usedMonths,
                                                 BigDecimal opening, BigDecimal maxDepreciable) {
        // 法人税法施行令133条の2: 期中供用月割はせず、事業年度の月数÷36（1月未満切上げ）
        BigDecimal limit;
        if (in.priorLumpSumMonths() + periodMonths >= 36) {
            limit = opening;
        } else {
            limit = in.acquisitionCost().multiply(BigDecimal.valueOf(periodMonths))
                    .divide(THIRTY_SIX, 0, RoundingMode.DOWN);
        }
        BigDecimal amount = limit.min(maxDepreciable);
        return new CalculationResult(periodMonths, usedMonths, opening, limit, amount,
                opening.subtract(amount), null, false, null, null, limit);
    }

    private static CalculationResult calcDeferred(CalculationInput in, int periodMonths, int usedMonths,
                                                  BigDecimal opening, BigDecimal maxDepreciable) {
        int amortYears = (in.deferredAmortYears() != null && in.deferredAmortYears() > 0)
                ? in.deferredAmortYears() : 5;
        BigDecimal totalMonths = BigDecimal.valueOf(amortYears * 12L);
        BigDecimal suggested = in.acquisitionCost().multiply(BigDecimal.valueOf(periodMonths))
                .divide(totalMonths, 0, RoundingMode.DOWN)
                .min(maxDepreciable);
        BigDecimal amount;
        if (in.customDeferredAmount() != null) {
            if (in.customDeferredAmount().signum() < 0 || in.customDeferredAmount().compareTo(maxDepreciable) > 0) {
                throw new IllegalArgumentException("Deferred amortization amount must be between 0 and opening book value");
            }
            amount = in.customDeferredAmount().setScale(0, RoundingMode.DOWN);
        } else {
            amount = suggested;
        }
        return new CalculationResult(periodMonths, usedMonths, opening, maxDepreciable, amount,
                opening.subtract(amount), null, false, null, null, suggested);
    }

    private static CalculationResult calcStraightLine(CalculationInput in, GlDepreciationRate rate,
                                                      int periodMonths, int usedMonths,
                                                      BigDecimal opening, BigDecimal maxDepreciable) {
        BigDecimal effRate = adjustRateForShortPeriod(rate.getSlRate(), periodMonths);
        BigDecimal fullLimit = in.acquisitionCost().multiply(effRate).setScale(0, RoundingMode.DOWN);
        BigDecimal limit = (usedMonths < periodMonths)
                ? fullLimit.multiply(BigDecimal.valueOf(usedMonths))
                .divide(BigDecimal.valueOf(periodMonths), 0, RoundingMode.DOWN)
                : fullLimit;
        BigDecimal amount = limit.min(maxDepreciable);
        return new CalculationResult(periodMonths, usedMonths, opening, limit, amount,
                opening.subtract(amount), null, false, effRate, null, fullLimit);
    }

    private static CalculationResult calcDecliningBalance200(CalculationInput in, GlDepreciationRate rate,
                                                             int periodMonths, int usedMonths,
                                                             BigDecimal opening, BigDecimal maxDepreciable) {
        boolean switched = in.priorRevisedRateApplied();
        BigDecimal revisedAcq = in.priorRevisedAcquisitionCost();
        BigDecimal guarantee = null;
        BigDecimal annualUnadjusted = opening.multiply(rate.getDb200Rate()).setScale(0, RoundingMode.DOWN);

        if (!switched && rate.getDb200GuaranteeRate() != null && rate.getDb200RevisedRate() != null) {
            guarantee = in.acquisitionCost().multiply(rate.getDb200GuaranteeRate()).setScale(0, RoundingMode.DOWN);
            if (annualUnadjusted.compareTo(guarantee) < 0) {
                switched = true;
                revisedAcq = opening;
            }
        }

        BigDecimal baseRate = switched && rate.getDb200RevisedRate() != null
                ? rate.getDb200RevisedRate() : rate.getDb200Rate();
        BigDecimal baseAmount = switched && revisedAcq != null ? revisedAcq : opening;
        BigDecimal effRate = adjustRateForShortPeriod(baseRate, periodMonths);
        BigDecimal fullLimit = baseAmount.multiply(effRate).setScale(0, RoundingMode.DOWN);
        BigDecimal limit = (usedMonths < periodMonths)
                ? fullLimit.multiply(BigDecimal.valueOf(usedMonths))
                .divide(BigDecimal.valueOf(periodMonths), 0, RoundingMode.DOWN)
                : fullLimit;
        BigDecimal amount = limit.min(maxDepreciable);
        return new CalculationResult(periodMonths, usedMonths, opening, limit, amount,
                opening.subtract(amount), switched ? revisedAcq : null, switched, effRate, guarantee, annualUnadjusted);
    }

    /** 前払費用の月次均等振替スケジュールを作成（最終月で端数を吸収し残高0にする）。 */
    public static List<DeferralMonthItem> buildMonthlyDeferralPlan(BigDecimal totalAmount,
                                                                   YearMonth startMonth,
                                                                   YearMonth endMonth) {
        if (totalAmount == null || totalAmount.signum() <= 0) {
            throw new IllegalArgumentException("totalAmount must be positive");
        }
        if (startMonth == null || endMonth == null || endMonth.isBefore(startMonth)) {
            throw new IllegalArgumentException("Invalid deferral month range");
        }
        List<YearMonth> months = new ArrayList<>();
        YearMonth cur = startMonth;
        while (!cur.isAfter(endMonth)) {
            months.add(cur);
            cur = cur.plusMonths(1);
        }
        int count = months.size();
        BigDecimal total = totalAmount.setScale(0, RoundingMode.UNNECESSARY);
        BigDecimal base = total.divide(BigDecimal.valueOf(count), 0, RoundingMode.DOWN);
        BigDecimal remaining = total;

        List<DeferralMonthItem> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            BigDecimal amt = (i == count - 1) ? remaining : base;
            remaining = remaining.subtract(amt);
            items.add(new DeferralMonthItem(months.get(i).toString(), amt, remaining));
        }
        return items;
    }

    public static BigDecimal defaultResidualValue(String assetKind, String treatment, BigDecimal configured) {
        if (!"NORMAL".equals(treatment)) {
            return BigDecimal.ZERO;
        }
        if ("INTANGIBLE".equals(assetKind) || "DEFERRED".equals(assetKind)) {
            return BigDecimal.ZERO;
        }
        return configured != null && configured.signum() >= 0 ? configured : BigDecimal.ONE;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
