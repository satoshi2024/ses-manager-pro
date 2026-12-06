package com.ses.featureenablement.condition;

/**
 * 条件の案内（{@link FeatureConditionGuide}）が指してよい画面（ENT-FE-C1b）。案内の文は画面の名前を直接書かず、{@code {1}} に
 * {@code featureEnablement.screen.<key>} を入れる。ここに無い画面は案内できない（{@code FeatureConditionGuideTest} が、実在する template の
 * path・URL・tab の id の許可表と突き合わせる）。
 *
 * <p>新しい画面で直せるようになった条件がある時は、ここに足し、{@link FeatureConditionGuide} のその区分に付け、4言語の
 * {@code conditionAction} の文を {@code {1}} を使う文に直す。</p>
 */
public enum FeatureConditionScreen {

    /** 画面「機能の開放」の「機能」。 */
    UNITS("units"),
    /** 画面「機能の開放」の「設定」。 */
    SETTINGS("settings"),
    /** 画面「機能の開放」の「署名・受理」（署名を要する機能が残る間だけ）。 */
    SIGN_OFFS("signOffs"),
    /** 画面「休日の設定」（会社全体の年度の休日）。 */
    WORK_CALENDAR("workCalendar"),
    /** 画面「組織管理」（組織の法人の番号。全ての組織へ同じ番号を割り当てる操作がある）。 */
    ORGANIZATION("organization"),
    /** 画面「ユーザー管理」の「権限グループの割当て」（利用者へのグループの割当てだけ。グループの権限の行は変えられない）。 */
    PERMISSION_GROUPS("permissionGroups");

    private final String key;

    FeatureConditionScreen(String key) {
        this.key = key;
    }

    /** 文言の key の末尾。 */
    public String key() {
        return key;
    }
}
