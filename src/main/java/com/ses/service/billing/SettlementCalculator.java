package com.ses.service.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class SettlementCalculator {

    private SettlementCalculator() {
        // utility class
    }

    /**
     * 精算計算を行う（上下割。従来経路）。
     * @param unitPriceYen 単価(円, 売上 or 原価)
     * @param hoursMin 精算下限(h, null=固定)
     * @param hoursMax 精算上限(h, null=固定)
     * @param actualHours 実績時間
     * @return 精算後金額(円, 1円未満切り捨て)
     */
    public static BigDecimal calc(BigDecimal unitPriceYen, BigDecimal hoursMin,
                                  BigDecimal hoursMax, BigDecimal actualHours) {
        return calc(unitPriceYen, hoursMin, hoursMax, actualHours,
                SettlementMethod.UP_DOWN, null, null);
    }

    /**
     * 精算計算を行う（#858 項目2。上下割・中間割・直接指定）。
     *
     * <p>中間割の超過・控除単価は単価÷((上限＋下限)÷2)、直接指定は
     * {@code directOverUnitPrice}／{@code directUnderUnitPrice}（円/h）をそのまま使う。
     * 円未満の扱いは上下割と同じで、単価は精密計算（小数10桁）のうえ
     * 精算金額を1円未満切捨てにする。直接指定で単価が未設定・0以下の場合は
     * 保存経路の検証で止める前提の防御として固定扱い（基本額）にする。
     * 精算幅が無い・0以下・実績なしも従来どおり固定。
     */
    public static BigDecimal calc(BigDecimal unitPriceYen, BigDecimal hoursMin,
                                  BigDecimal hoursMax, BigDecimal actualHours,
                                  SettlementMethod method,
                                  BigDecimal directOverUnitPrice, BigDecimal directUnderUnitPrice) {
        if (unitPriceYen == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal base = unitPriceYen;
        if (!hasRange(hoursMin, hoursMax) || actualHours == null) {
            return base; // 固定
        }
        if (actualHours.compareTo(hoursMax) > 0) { // 超過
            BigDecimal over = preciseOverUnitPrice(unitPriceYen, hoursMin, hoursMax,
                    method, directOverUnitPrice);
            if (over == null) {
                return base;
            }
            return base.add(actualHours.subtract(hoursMax).multiply(over))
                    .setScale(0, RoundingMode.DOWN);
        }
        if (actualHours.compareTo(hoursMin) < 0) { // 控除
            BigDecimal under = preciseUnderUnitPrice(unitPriceYen, hoursMin, hoursMax,
                    method, directUnderUnitPrice);
            if (under == null) {
                return base;
            }
            return base.subtract(hoursMin.subtract(actualHours).multiply(under))
                    .setScale(0, RoundingMode.DOWN);
        }
        return base;
    }

    /** 精算幅として使えるか（両方あり・正値）。0以下はゼロ除算回避のため固定扱い。 */
    private static boolean hasRange(BigDecimal hoursMin, BigDecimal hoursMax) {
        return hoursMin != null && hoursMax != null
                && hoursMin.signum() > 0 && hoursMax.signum() > 0;
    }

    /** 中間割の分母 ((上限＋下限)÷2)。 */
    private static BigDecimal midpoint(BigDecimal hoursMin, BigDecimal hoursMax) {
        return hoursMin.add(hoursMax).divide(BigDecimal.valueOf(2));
    }

    /** 超過単価（精密値）。直接指定で未設定・0以下なら null（固定扱いの合図）。 */
    private static BigDecimal preciseOverUnitPrice(BigDecimal unitPriceYen, BigDecimal hoursMin,
                                                   BigDecimal hoursMax, SettlementMethod method,
                                                   BigDecimal directOverUnitPrice) {
        return switch (method == null ? SettlementMethod.UP_DOWN : method) {
            case UP_DOWN -> unitPriceYen.divide(hoursMax, 10, RoundingMode.HALF_UP);
            case MIDPOINT -> hasRange(hoursMin, hoursMax)
                    ? unitPriceYen.divide(midpoint(hoursMin, hoursMax), 10, RoundingMode.HALF_UP)
                    : null;
            case DIRECT -> directOverUnitPrice != null && directOverUnitPrice.signum() > 0
                    ? directOverUnitPrice : null;
        };
    }

    /** 控除単価（精密値）。直接指定で未設定・0以下なら null（固定扱いの合図）。 */
    private static BigDecimal preciseUnderUnitPrice(BigDecimal unitPriceYen, BigDecimal hoursMin,
                                                    BigDecimal hoursMax, SettlementMethod method,
                                                    BigDecimal directUnderUnitPrice) {
        return switch (method == null ? SettlementMethod.UP_DOWN : method) {
            case UP_DOWN -> unitPriceYen.divide(hoursMin, 10, RoundingMode.HALF_UP);
            case MIDPOINT -> hasRange(hoursMin, hoursMax)
                    ? unitPriceYen.divide(midpoint(hoursMin, hoursMax), 10, RoundingMode.HALF_UP)
                    : null;
            case DIRECT -> directUnderUnitPrice != null && directUnderUnitPrice.signum() > 0
                    ? directUnderUnitPrice : null;
        };
    }

    /**
     * 精算の内訳（#824）。金額は {@link #calc} と同じで、超過・控除の時間と単価を併せて返す。
     * 超過単価は単価÷上限、控除単価は単価÷下限（上下割）。単価は表示・保存用に小数2桁へ丸めるため、
     * 「時間×単価」と金額（残差で確定する請求明細）とは1円未満でずれることがある。
     * 精算幅が無い・0以下・実績なしの固定契約では超過・控除とも null。
     */
    public record Breakdown(BigDecimal amount, BigDecimal overHours, BigDecimal underHours,
                            BigDecimal overUnitPrice, BigDecimal underUnitPrice) {
    }

    public static Breakdown breakdown(BigDecimal unitPriceYen, BigDecimal hoursMin,
                                      BigDecimal hoursMax, BigDecimal actualHours) {
        return breakdown(unitPriceYen, hoursMin, hoursMax, actualHours,
                SettlementMethod.UP_DOWN, null, null);
    }

    /**
     * 精算の内訳（#858 項目2。3方式対応）。単価は方式どおりに算出し、
     * 上下割・中間割は小数2桁へ丸め、直接指定は指定値をそのまま返す
     * （見積・契約の保存単価と請求明細の単価を一致させる）。
     */
    public static Breakdown breakdown(BigDecimal unitPriceYen, BigDecimal hoursMin,
                                      BigDecimal hoursMax, BigDecimal actualHours,
                                      SettlementMethod method,
                                      BigDecimal directOverUnitPrice, BigDecimal directUnderUnitPrice) {
        BigDecimal amount = calc(unitPriceYen, hoursMin, hoursMax, actualHours,
                method, directOverUnitPrice, directUnderUnitPrice);
        if (unitPriceYen == null || !hasRange(hoursMin, hoursMax) || actualHours == null) {
            return new Breakdown(amount, null, null, null, null);
        }
        if (actualHours.compareTo(hoursMax) > 0) {
            BigDecimal over = preciseOverUnitPrice(unitPriceYen, hoursMin, hoursMax,
                    method, directOverUnitPrice);
            if (over == null) {
                return new Breakdown(amount, null, null, null, null);
            }
            return new Breakdown(amount, actualHours.subtract(hoursMax), null,
                    displayUnitPrice(over, method), null);
        }
        if (actualHours.compareTo(hoursMin) < 0) {
            BigDecimal under = preciseUnderUnitPrice(unitPriceYen, hoursMin, hoursMax,
                    method, directUnderUnitPrice);
            if (under == null) {
                return new Breakdown(amount, null, null, null, null);
            }
            return new Breakdown(amount, null, hoursMin.subtract(actualHours), null,
                    displayUnitPrice(under, method));
        }
        return new Breakdown(amount, null, null, null, null);
    }

    /** 内訳単価の表示粒度。直接指定は指定値そのまま、算出方式は小数2桁（従来どおり）。 */
    private static BigDecimal displayUnitPrice(BigDecimal precise, SettlementMethod method) {
        return method == SettlementMethod.DIRECT
                ? precise : precise.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 合計実績時間を精算単位（分）へ四捨五入する（#828）。
     * 単位が null・0以下、または実績が null のときはそのまま返す（丸めなし）。
     * 作業報告書の超過・不足と請求明細の超過・控除を一致させるため、
     * 実績保存時の精算計算と報告書表示の両方がこの丸め後時間を使う。
     */
    public static BigDecimal roundToUnit(BigDecimal actualHours, Integer unitMinutes) {
        if (actualHours == null || unitMinutes == null || unitMinutes <= 0) {
            return actualHours;
        }
        BigDecimal unitHours = BigDecimal.valueOf(unitMinutes)
                .divide(BigDecimal.valueOf(60), 10, RoundingMode.HALF_UP);
        return actualHours.divide(unitHours, 0, RoundingMode.HALF_UP)
                .multiply(unitHours).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 超過単価（円/h・上下割・円未満切捨て）。見積書・注文請書の表示と保存に使う（#825/#826）。
     * 精算上限が無い・0以下の固定では null。請求明細の保存単価（小数2桁）とは表示粒度だけが違い、
     * 計算式（単価÷上限）は同じ。
     */
    public static BigDecimal overUnitPriceYen(BigDecimal unitPriceYen, BigDecimal hoursMax) {
        if (unitPriceYen == null || hoursMax == null || hoursMax.signum() <= 0) {
            return null;
        }
        return unitPriceYen.divide(hoursMax, 0, RoundingMode.DOWN);
    }

    /** 控除単価（円/h・上下割・円未満切捨て）。精算下限が無い・0以下では null。 */
    public static BigDecimal underUnitPriceYen(BigDecimal unitPriceYen, BigDecimal hoursMin) {
        if (unitPriceYen == null || hoursMin == null || hoursMin.signum() <= 0) {
            return null;
        }
        return unitPriceYen.divide(hoursMin, 0, RoundingMode.DOWN);
    }

    /**
     * 超過単価（円/h・円未満切捨て。#858 項目2の3方式版）。
     * 中間割は単価÷((上限＋下限)÷2)、直接指定は指定値をそのまま返す。
     * 精算幅が無い固定では null（直接指定でも精算幅が無ければ超過は発生しない）。
     */
    public static BigDecimal overUnitPriceYen(BigDecimal unitPriceYen, BigDecimal hoursMin,
                                              BigDecimal hoursMax, SettlementMethod method,
                                              BigDecimal directOverUnitPrice) {
        if (unitPriceYen == null || hoursMax == null || hoursMax.signum() <= 0) {
            return null;
        }
        if (method == SettlementMethod.MIDPOINT && !hasRange(hoursMin, hoursMax)) {
            return null; // 中間割は上限・下限の両方が要る
        }
        BigDecimal precise = preciseOverUnitPrice(unitPriceYen, hoursMin, hoursMax,
                method, directOverUnitPrice);
        return precise == null ? null : precise.setScale(0, RoundingMode.DOWN);
    }

    /** 控除単価（円/h・円未満切捨て。#858 項目2の3方式版）。 */
    public static BigDecimal underUnitPriceYen(BigDecimal unitPriceYen, BigDecimal hoursMin,
                                               BigDecimal hoursMax, SettlementMethod method,
                                               BigDecimal directUnderUnitPrice) {
        if (unitPriceYen == null || hoursMin == null || hoursMin.signum() <= 0) {
            return null;
        }
        if (method == SettlementMethod.MIDPOINT && !hasRange(hoursMin, hoursMax)) {
            return null; // 中間割は上限・下限の両方が要る
        }
        BigDecimal precise = preciseUnderUnitPrice(unitPriceYen, hoursMin, hoursMax,
                method, directUnderUnitPrice);
        return precise == null ? null : precise.setScale(0, RoundingMode.DOWN);
    }

    /**
     * 原価側に適用する方式（#858、#993）。原価側の直接指定単価が両方そろっていれば、
     * 売単価側の方式（上下割・中間割・直接指定）によらず原価は直接指定で算出する。
     * 原価側単価が未設定（片側だけの旧データ含む）のときは売単価側の方式で算出し、
     * 売単価側が直接指定のときだけ上下割へ倒す（見積由来の契約は売単価側だけ
     * 直接指定を持つため）。
     */
    public static SettlementMethod costMethod(SettlementMethod method,
                                              BigDecimal costOverUnitPrice,
                                              BigDecimal costUnderUnitPrice) {
        if (isValidDirectUnitPrice(costOverUnitPrice)
                && isValidDirectUnitPrice(costUnderUnitPrice)) {
            return SettlementMethod.DIRECT;
        }
        if (method == SettlementMethod.DIRECT) {
            return SettlementMethod.UP_DOWN;
        }
        return method == null ? SettlementMethod.UP_DOWN : method;
    }

    /** 直接指定単価として使えるか（必須・正値。保存経路の検証用）。 */
    public static boolean isValidDirectUnitPrice(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    /** 消費税額（税抜合計へ税率を掛け1回だけ端数処理。請求書と同じ規則）。 */
    public static BigDecimal taxAmount(BigDecimal taxableTotal, BigDecimal taxRate, RoundingMode mode) {
        if (taxableTotal == null || taxRate == null) {
            return BigDecimal.ZERO;
        }
        return taxableTotal.multiply(taxRate).setScale(0, mode != null ? mode : RoundingMode.DOWN);
    }

    /** billing.tax-rounding-mode（DOWN既定／HALF_UP／UP）。不正値は切捨てへ倒す。 */
    public static RoundingMode taxRoundingMode(String value) {
        if (value == null) {
            return RoundingMode.DOWN;
        }
        return switch (value.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "HALF_UP" -> RoundingMode.HALF_UP;
            case "UP" -> RoundingMode.UP;
            default -> RoundingMode.DOWN;
        };
    }
}
