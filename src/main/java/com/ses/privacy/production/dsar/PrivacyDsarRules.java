package com.ses.privacy.production.dsar;

import com.ses.featureenablement.service.FeatureEnablementText;
import org.springframework.boot.convert.DurationStyle;

import java.text.Normalizer;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 本人請求（DSAR）の設定の値の規則（ENT-FE-C3）。画面で変える設定（{@code nf07.dsar.*}）の検査・開く時の条件・業務の読取りが同じ規則を
 * 使う（写しを作らない）。法的な値のため既定値を持たない。
 *
 * <ul>
 *   <li>請求への回答の日数: 受付日（日本時間）から期限日までの暦日数。1〜{@value #MAX_DUE_DAYS}。</li>
 *   <li>開示する資料を保存する期間: 1時間〜366日。単位の無い数値は日数（{@code 12h}・{@code PT12H} も受け付ける）。</li>
 *   <li>本人確認の手順書の名称と版: {@value #IDENTITY_RULE_MIN}〜{@value #IDENTITY_RULE_MAX} 文字の1行の文。入力した文のまま、本人確認の
 *       記録（{@code t_privacy_request.identity_rule_ref}）・範囲 snapshot・開示する資料に入れるため、NFC にそろえ、前後の空白を除くほかは値を
 *       変えない（合わない値は受け付けない）。「未定」「TBD」のような仮の値も受け付けない。</li>
 * </ul>
 */
public final class PrivacyDsarRules {

    /** 回答の日数の上限。 */
    public static final int MAX_DUE_DAYS = 366;
    /** 開示する資料を保存する期間の下限（1時間）。 */
    public static final Duration MIN_PACKAGE_MAX_AGE = Duration.ofHours(1);
    /** 開示する資料を保存する期間の上限（366日）。 */
    public static final Duration MAX_PACKAGE_MAX_AGE = Duration.ofDays(366);
    /** 手順書の名称の長さ（文字数）。列 {@code identity_rule_ref} は VARCHAR(128)。 */
    public static final int IDENTITY_RULE_MIN = 4;
    public static final int IDENTITY_RULE_MAX = 64;

    /** 仮の値の断片（NFKC・大文字で比べる。英字は決定の ID の仮の値と同じ一覧）。 */
    private static final List<String> PLACEHOLDER_FRAGMENTS = List.of(
            "TBD", "TODO", "PENDING", "CHANGEME", "CHANGE-ME", "PLACEHOLDER", "UNSIGNED",
            "DUMMY", "SAMPLE", "EXAMPLE", "XXXX", "DRAFT", "UNKNOWN", "未定", "未作成", "未設定", "ダミー", "サンプル");
    private static final Set<String> PLACEHOLDER_VALUES = Set.of("NONE", "NULL", "N-A");

    private PrivacyDsarRules() {
    }

    /** 回答の日数として使えるか。 */
    public static boolean isValidDueDays(Integer dueDays) {
        return dueDays != null && dueDays >= 1 && dueDays <= MAX_DUE_DAYS;
    }

    /**
     * 開示する資料を保存する期間として使えるか。下限は単位の付け忘れ等で数分で消える値を、上限は1年強を超える値を拒むため。
     */
    public static boolean isValidPackageMaxAge(Duration maxAge) {
        return maxAge != null && maxAge.compareTo(MIN_PACKAGE_MAX_AGE) >= 0 && maxAge.compareTo(MAX_PACKAGE_MAX_AGE) <= 0;
    }

    /** 回答の日数の原文（整数）。解釈できない・範囲外なら null。 */
    public static Integer parseDueDays(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            Integer days = Integer.valueOf(raw.trim());
            return isValidDueDays(days) ? days : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 開示する資料を保存する期間の原文。単位の無い数値は日数。解釈できない・範囲外なら null。 */
    public static Duration parsePackageMaxAge(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            Duration maxAge = DurationStyle.detectAndParse(raw.trim(), ChronoUnit.DAYS);
            return isValidPackageMaxAge(maxAge) ? maxAge : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 保存期間の決まった書き方（日数、割り切れなければ時間数＋{@code h}、それ以外は ISO-8601）。{@link #parsePackageMaxAge} で同じ値に戻る。 */
    public static String formatPackageMaxAge(Duration maxAge) {
        if (maxAge.equals(Duration.ofDays(maxAge.toDays()))) {
            return Long.toString(maxAge.toDays());
        }
        return maxAge.equals(Duration.ofHours(maxAge.toHours())) ? maxAge.toHours() + "h" : maxAge.toString();
    }

    /** 本人確認の手順書の名称と版（NFC にそろえ、前後の空白だけを除く）。使えなければ null。 */
    public static String identityRule(String raw) {
        if (raw == null) {
            return null;
        }
        // 見た目が同じ名称（合成済みの濁点と分解した濁点）を別の手順書と扱わない。違うと、進行中の請求が全て 409 で止まる
        String value = Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
        int length = value.codePointCount(0, value.length());
        if (length < IDENTITY_RULE_MIN || length > IDENTITY_RULE_MAX
                || !value.codePoints().allMatch(PrivacyDsarRules::allowedInIdentityRule)
                || value.codePoints().noneMatch(Character::isLetterOrDigit)) {
            return null;
        }
        String compared = Normalizer.normalize(value, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT);
        boolean placeholder = PLACEHOLDER_VALUES.contains(compared)
                || PLACEHOLDER_FRAGMENTS.stream().anyMatch(compared::contains);
        return placeholder ? null : value;
    }

    /**
     * 1行の目に見える文字だけ（改行・制御文字・書式の文字・対にならない代用対・私用領域・未割当てと、分類は文字だが見た目に何も出ない文字を
     * 使えない。見えない文字の集合は理由の検査と同じ {@link FeatureEnablementText#isInvisible}）。
     */
    private static boolean allowedInIdentityRule(int codePoint) {
        if (FeatureEnablementText.isInvisible(codePoint)) {
            return false;
        }
        return switch (Character.getType(codePoint)) {
            case Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
                 Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED -> false;
            default -> true;
        };
    }
}
