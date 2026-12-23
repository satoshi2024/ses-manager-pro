package com.ses.service.dispatch;

/**
 * 雇用安定措置2号（新たな派遣先の提供）の結果（#1112・#1113）。
 *
 * <p>事業報告書第2面（8）「うち、新たな派遣先で就業した人数」は、自由文に
 * 「就業」が含まれるかでは判定しない（「就業に至らなかった」を数えてしまう）。
 * 画面・APIでは「就業した／就業しなかった」の選択値だけを受け付ける。
 * 値は派遣先管理台帳へそのまま「結果：…」と印字されるため、英語コードではなく
 * 日本語の確定値で保存する。</p>
 *
 * <p>既存データの互換: 結果欄が画面に無かった時期にAPIで入った完全一致の
 * 「就業」（就業した）と「就業に至らなかった」（就業しなかった）だけは
 * 意味が一意なので集計・不足判定で受け入れる。それ以外の自由文は推測せず、
 * 数えずに不足一覧へ出して訂正を促す。保存時は旧値を確定値へ寄せる。</p>
 */
public final class EmploymentStabilityOutcome {

    /** 新たな派遣先で就業した。 */
    public static final String STARTED = "就業した";
    /** 新たな派遣先で就業しなかった。 */
    public static final String NOT_STARTED = "就業しなかった";

    private static final String LEGACY_STARTED = "就業";
    private static final String LEGACY_NOT_STARTED = "就業に至らなかった";

    private EmploymentStabilityOutcome() {
    }

    /** 保存用に旧・完全一致値を確定値へ寄せる。nullと確定値はそのまま。 */
    public static String normalizeForSave(String outcome) {
        if (outcome == null) {
            return null;
        }
        String value = outcome.trim();
        if (LEGACY_STARTED.equals(value)) {
            return STARTED;
        }
        if (LEGACY_NOT_STARTED.equals(value)) {
            return NOT_STARTED;
        }
        return value;
    }

    /** 新規保存で受け付ける確定値か（正規化後）。 */
    public static boolean isCanonical(String outcome) {
        return STARTED.equals(outcome) || NOT_STARTED.equals(outcome);
    }

    /** 集計で就業した人数に入れるか。部分一致は使わない。 */
    public static boolean isStarted(String outcome) {
        if (outcome == null) {
            return false;
        }
        String value = outcome.trim();
        return STARTED.equals(value) || LEGACY_STARTED.equals(value);
    }

    /**
     * 結果が判定できる形か。未入力・自由文は false（不足一覧へ出す）。
     * 旧・完全一致値は意味が一意なので true。
     */
    public static boolean isDecidable(String outcome) {
        if (outcome == null) {
            return false;
        }
        String value = outcome.trim();
        return isCanonical(value)
                || LEGACY_STARTED.equals(value)
                || LEGACY_NOT_STARTED.equals(value);
    }
}
