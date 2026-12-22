package com.ses.service.billing;

/**
 * 精算方式（#858 項目2）。
 *
 * <ul>
 *   <li>{@link #UP_DOWN} 上下割: 超過単価＝単価÷精算上限、控除単価＝単価÷精算下限（従来方式）。</li>
 *   <li>{@link #MIDPOINT} 中間割: 超過・控除単価とも単価÷((上限＋下限)÷2)。</li>
 *   <li>{@link #DIRECT} 直接指定: 超過単価・控除単価を手入力で指定する（両方必須・正値）。</li>
 * </ul>
 *
 * 保存値は日本語ラベルそのもの（見積・注文の settlement_method 列の既存形式に合わせる）。
 * 円未満の扱いは方式によらず上下割と同じ（単価表示は円未満切捨て、精算金額は
 * 精密計算のうえ1円未満切捨て。{@link SettlementCalculator} 参照）。
 */
public enum SettlementMethod {

    UP_DOWN("上下割"),
    MIDPOINT("中間割"),
    DIRECT("直接指定");

    private final String value;

    SettlementMethod(String value) {
        this.value = value;
    }

    /** DB・APIに保存する値（日本語ラベル）。 */
    public String value() {
        return value;
    }

    /**
     * 保存値から方式を解決する。未設定（null・空）は従来互換で上下割。
     * 未知の値は null を返し、呼出元が400にする（保存経路）か上下割へ倒す（読取経路）かを決める。
     */
    public static SettlementMethod parse(String value) {
        if (value == null || value.isBlank()) {
            return UP_DOWN;
        }
        String trimmed = value.trim();
        for (SettlementMethod method : values()) {
            if (method.value.equals(trimmed)) {
                return method;
            }
        }
        return null;
    }

    /** 帳票表示用ラベル（見積書・注文請書の精算条件。保存値は日本語のまま）。 */
    public String label(java.util.Locale locale) {
        String lang = locale == null ? "ja" : locale.getLanguage();
        return switch (this) {
            case UP_DOWN -> switch (lang) {
                case "en" -> "up-down split";
                case "ko" -> "상하할";
                case "zh" -> "上下割";
                default -> "上下割";
            };
            case MIDPOINT -> switch (lang) {
                case "en" -> "midpoint split";
                case "ko" -> "중간할";
                case "zh" -> "中间割";
                default -> "中間割";
            };
            case DIRECT -> switch (lang) {
                case "en" -> "specified rates";
                case "ko" -> "직접 지정";
                case "zh" -> "直接指定";
                default -> "直接指定";
            };
        };
    }

    /** 読取経路用。未知値も上下割へ倒して従来計算を続ける（旧データ・手作業投入の防御）。 */
    public static SettlementMethod parseOrUpDown(String value) {
        SettlementMethod method = parse(value);
        return method != null ? method : UP_DOWN;
    }
}
