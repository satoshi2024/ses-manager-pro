package com.ses.service.compliance;

/**
 * 待遇の決め方（#1026、派遣法30条の3・30条の4）の選択肢。
 * 会社がどちらの方式か決まっていなくても、どちらも選べる形にする
 * （総括 #1019 の要判断1の初期値）。
 *
 * <p>既存の自由入力文字は消さずに残す。選択肢に無い値は
 * 「要確認」として原文を表示し、次回保存で選び直しを求める
 * （保険3種の選択式化 #1021 と同じ扱い）。</p>
 */
public final class TreatmentScheme {

    /** 労使協定方式（30条の4）。 */
    public static final String LABOR_AGREEMENT = "LABOR_AGREEMENT";

    /** 派遣先均等・均衡方式（30条の3）。 */
    public static final String CLIENT_EQUAL_BALANCED = "CLIENT_EQUAL_BALANCED";

    private TreatmentScheme() {
    }

    public static boolean isKnown(String value) {
        return LABOR_AGREEMENT.equals(value) || CLIENT_EQUAL_BALANCED.equals(value);
    }

    /** 帳票・画面へ出す日本語の方式名。旧い自由入力は原文のまま返す。 */
    public static String japaneseLabel(String value) {
        if (value == null) {
            return null;
        }
        return switch (value) {
            case LABOR_AGREEMENT -> "労使協定方式";
            case CLIENT_EQUAL_BALANCED -> "派遣先均等・均衡方式";
            default -> value;
        };
    }
}
