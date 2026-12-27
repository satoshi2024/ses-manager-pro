package com.ses.service.compliance;

/**
 * 期間制限の対象外の理由（#1025 HK-06）。
 * 無期雇用・60歳以上は雇用条件・生年月日から自動で決め、画面で手入力させない。
 * それ以外は選択したうえで根拠の入力を必須にする。
 * 旧・自由入力の値はここに無いものとして扱い、対象外とは判定しない（選び直しが要る）。
 */
public enum LimitationExemptionType {

    /** 無期雇用（#1021 の雇用条件から自動）。 */
    INDEFINITE_EMPLOYMENT("無期雇用", true),
    /** 60歳以上（生年月日と判定の基準日から自動。#1518）。 */
    AGE_60_OR_OVER("60歳以上", true),
    /** 期限の決まったプロジェクト。 */
    FIXED_TERM_PROJECT("期限の決まったプロジェクト", false),
    /** 日数の少ない業務。 */
    LOW_FREQUENCY_WORK("日数の少ない業務", false),
    /** 育児・介護休業の代替。 */
    CHILDCARE_CARE_LEAVE_SUBSTITUTE("育児・介護休業の代替", false);

    private final String labelJa;
    private final boolean automatic;

    LimitationExemptionType(String labelJa, boolean automatic) {
        this.labelJa = labelJa;
        this.automatic = automatic;
    }

    public String labelJa() {
        return labelJa;
    }

    /** 雇用条件・生年月日から自動で決まる理由か。 */
    public boolean automatic() {
        return automatic;
    }

    /** 保存値から解決する。未知の値（旧・自由入力）は null。 */
    public static LimitationExemptionType fromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        for (LimitationExemptionType type : values()) {
            if (type.name().equals(code.trim())) {
                return type;
            }
        }
        return null;
    }

    /** 帳票・画面に出す理由。未知の旧値は原文のまま返す（値を消さない）。 */
    public static String labelJaOf(String code) {
        LimitationExemptionType type = fromCode(code);
        return type != null ? type.labelJa : code;
    }
}
