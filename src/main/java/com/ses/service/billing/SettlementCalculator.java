package com.ses.service.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class SettlementCalculator {

    private SettlementCalculator() {
        // utility class
    }

    /**
     * 精算計算を行う
     * @param unitPriceYen 単価(円, 売上 or 原価)
     * @param hoursMin 精算下限(h, null=固定)
     * @param hoursMax 精算上限(h, null=固定)
     * @param actualHours 実績時間
     * @return 精算後金額(円, 1円未満切り捨て)
     */
    public static BigDecimal calc(BigDecimal unitPriceYen, BigDecimal hoursMin,
                                  BigDecimal hoursMax, BigDecimal actualHours) {
        if (unitPriceYen == null) {
            return BigDecimal.ZERO;
        }
        
        BigDecimal base = unitPriceYen;
        
        if (hoursMin == null || hoursMax == null || actualHours == null) {
            return base; // 固定
        }

        // 精算上下限に0以下が入っているとゼロ除算になるため固定扱いにする
        if (hoursMin.signum() <= 0 || hoursMax.signum() <= 0) {
            return base;
        }

        if (actualHours.compareTo(hoursMax) > 0) { // 超過
            BigDecimal over = base.divide(hoursMax, 10, RoundingMode.HALF_UP); // 超過単価 = 売上/上限
            return base.add(actualHours.subtract(hoursMax).multiply(over)).setScale(0, RoundingMode.DOWN);
        }
        
        if (actualHours.compareTo(hoursMin) < 0) { // 控除
            BigDecimal under = base.divide(hoursMin, 10, RoundingMode.HALF_UP); // 控除単価 = 売上/下限
            return base.subtract(hoursMin.subtract(actualHours).multiply(under)).setScale(0, RoundingMode.DOWN);
        }

        return base;
    }

    /**
     * 精算の内訳（#824）。金額は {@link #calc} と同じで、超過・控除の時間と単価を併せて返す。
     * 超過単価は単価÷上限、控除単価は単価÷下限（上下割）。単価は表示・保存用に小数2桁へ丸めるため、
     * 「時間×単価」と金額（残差で確定する請求明細）とは1円未満でずれることがある。
     * 精算幅が無い・0以下・実績なしの固定契約では超過・控除とも null。
     */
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

    public record Breakdown(BigDecimal amount, BigDecimal overHours, BigDecimal underHours,
                            BigDecimal overUnitPrice, BigDecimal underUnitPrice) {
    }

    public static Breakdown breakdown(BigDecimal unitPriceYen, BigDecimal hoursMin,
                                      BigDecimal hoursMax, BigDecimal actualHours) {
        BigDecimal amount = calc(unitPriceYen, hoursMin, hoursMax, actualHours);
        if (unitPriceYen == null || hoursMin == null || hoursMax == null || actualHours == null
                || hoursMin.signum() <= 0 || hoursMax.signum() <= 0) {
            return new Breakdown(amount, null, null, null, null);
        }
        if (actualHours.compareTo(hoursMax) > 0) {
            return new Breakdown(amount, actualHours.subtract(hoursMax), null,
                    unitPriceYen.divide(hoursMax, 2, RoundingMode.HALF_UP), null);
        }
        if (actualHours.compareTo(hoursMin) < 0) {
            return new Breakdown(amount, null, hoursMin.subtract(actualHours), null,
                    unitPriceYen.divide(hoursMin, 2, RoundingMode.HALF_UP));
        }
        return new Breakdown(amount, null, null, null, null);
    }
}
