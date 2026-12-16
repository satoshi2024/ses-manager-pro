package com.ses.featureenablement.service;

import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.privacy.production.dsar.PrivacyDsarRules;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * 画面で変える設定の規則（値の形・同じ値の判定・広げる変更の判定・対象の開放単位。ENT-FE-C1・C2。requirements §2 の D-14）。
 *
 * <ul>
 *   <li>NF02 の公開範囲（{@value FeatureEnablementCatalog#SETTING_NF02_VISIBLE_SINCE}）: offset 付き ISO-8601
 *       （{@code PortalServiceRequestVisibilityPolicy} の解釈と同じ）か未設定（{@code null}。portal 起票の問い合わせだけを見せる、最も狭い
 *       範囲）。年は {@value #YEAR_MIN}〜{@value #YEAR_MAX}（DB が扱えない年を portal の照会へ渡さない）。</li>
 *   <li>NF07 の本人請求（{@value FeatureEnablementCatalog#SETTING_NF07_DUE_DAYS}・
 *       {@value FeatureEnablementCatalog#SETTING_NF07_PACKAGE_MAX_AGE}・
 *       {@value FeatureEnablementCatalog#SETTING_NF07_IDENTITY_RULE}）: 値の規則は業務と同じ {@link PrivacyDsarRules}。既定の値は無く、
 *       本人請求が開いている間は未設定にできない。日数と期間は長くする変更を、手順書の名称は違う名称への変更を「広げる変更」として、より
 *       目立つ警告を出す（手順書を変えると、進行中の請求が進められなくなる）。初めての設定と未設定に戻す変更は、長くする・短くするのどちらでも
 *       ないため、別の警告を出す。</li>
 * </ul>
 */
public final class FeatureEnablementSettingRules {

    /** 画面で変えられる設定。 */
    public static final Set<String> CHANGEABLE_KEYS = Set.of(FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE,
            FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS,
            FeatureEnablementCatalog.SETTING_NF07_PACKAGE_MAX_AGE, FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE);
    /** code の名単の件数の上限（旧 NF06 の取込元の名単の規則。今は名単の設定が無い）。 */
    static final int MAX_CODES = 50;
    private static final java.util.regex.Pattern CODE = java.util.regex.Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,63}");
    /** 公開範囲の値の長さの上限。 */
    static final int VISIBLE_SINCE_MAX = 100;
    /** 公開範囲の値の年の範囲（offset を含む値の年）。 */
    static final int YEAR_MIN = 2000;
    static final int YEAR_MAX = 2100;

    /** 値の種類（画面の入力と表示の形）。 */
    public enum Kind {
        /** 日時（offset 付き ISO-8601）。 */
        DATETIME,
        /** code の名単（カンマ区切り）。 */
        CODE_LIST,
        /** 日数（整数）。 */
        DAYS,
        /** 期間（日数、または時間数＋{@code h}）。 */
        DURATION,
        /** 1行の文。 */
        TEXT
    }

    /** 変更の向き。 */
    public enum Direction {
        /** 見せる範囲・許す範囲を広げる（画面でより目立つ警告を出す）。 */
        WIDEN,
        /** 狭める。 */
        NARROW,
        /** 未設定（または読めない値）から値を入れる（長くも短くもない。内容を確かめる警告を出す）。 */
        SET,
        /** 値を未設定に戻す（その機能を開けなくなる警告を出す）。 */
        CLEAR,
        /** 同じ値。 */
        SAME
    }

    private FeatureEnablementSettingRules() {
    }

    /** 画面で変えられる設定（key の昇順）。 */
    public static Set<String> keys() {
        return new TreeSet<>(CHANGEABLE_KEYS);
    }

    /** 変えられる設定か（違えば 400）。 */
    static void requireChangeable(String key) {
        if (key == null || !CHANGEABLE_KEYS.contains(key)) {
            throw BusinessException.of(400, "error.featureEnablement.settingUnknown");
        }
    }

    /** 値の種類。 */
    public static Kind kind(String key) {
        return switch (key) {
            case FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS -> Kind.DAYS;
            case FeatureEnablementCatalog.SETTING_NF07_PACKAGE_MAX_AGE -> Kind.DURATION;
            case FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE -> Kind.TEXT;
            default -> Kind.DATETIME;
        };
    }

    /** 開いている間は未設定にできない設定か（空にすると条件が外れて機能が閉じる。NF07 の本人請求の設定）。 */
    static boolean requiredWhileOpen(String key) {
        return !FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE.equals(key);
    }

    /** 設定が効く開放単位。 */
    static Feature unitOf(String key) {
        for (Feature feature : Feature.values()) {
            if (FeatureEnablementCatalog.settingsOf(feature).contains(key)) {
                return feature;
            }
        }
        throw BusinessException.of(400, "error.featureEnablement.settingUnknown");
    }

    /** 設定の種類に合わせて値を正規化する（形・使えない文字は 400。値そのものは返さない）。 */
    public static String normalize(String key, String value) {
        String checked = FeatureEnablementText.checked(value);
        return switch (kind(key)) {
            case CODE_LIST -> normalizeCodes(checked);
            case DAYS -> normalizeDays(checked);
            case DURATION -> normalizeDuration(checked);
            case TEXT -> normalizeIdentityRule(checked);
            case DATETIME -> normalize(checked);
        };
    }

    /** 設定の種類に合わせた変更の向き。 */
    public static Direction direction(String key, String before, String after) {
        return switch (kind(key)) {
            case CODE_LIST -> codesDirection(before, after);
            case DAYS -> longerIsWider(PrivacyDsarRules.parseDueDays(before), PrivacyDsarRules.parseDueDays(after), before, after);
            case DURATION -> longerIsWider(PrivacyDsarRules.parsePackageMaxAge(before),
                    PrivacyDsarRules.parsePackageMaxAge(after), before, after);
            case TEXT -> textDirection(before, after);
            case DATETIME -> direction(before, after);
        };
    }

    /** 本人請求への回答の日数（空は未設定）。 */
    private static String normalizeDays(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Integer days = PrivacyDsarRules.parseDueDays(value.strip());
        if (days == null) {
            throw BusinessException.of(400, "error.featureEnablement.settingDaysInvalid", PrivacyDsarRules.MAX_DUE_DAYS);
        }
        return days.toString();
    }

    /**
     * 本人に開示する資料を保存する期間（空は未設定。日数か時間数の決まった書き方にそろえる）。1時間単位でない期間は、画面の編集の欄に出せず、
     * 未設定に戻す操作と取り違えるため受け付けない（既に DB にある値は読める）。
     */
    private static String normalizeDuration(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Duration maxAge = PrivacyDsarRules.parsePackageMaxAge(value.strip());
        if (maxAge == null || !maxAge.equals(Duration.ofHours(maxAge.toHours()))) {
            throw BusinessException.of(400, "error.featureEnablement.settingDurationInvalid",
                    PrivacyDsarRules.MAX_PACKAGE_MAX_AGE.toDays());
        }
        return PrivacyDsarRules.formatPackageMaxAge(maxAge);
    }

    /** 本人確認の手順書の名称と版（空は未設定。前後の空白だけを除き、合わない値は直さずに拒む）。 */
    private static String normalizeIdentityRule(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String rule = PrivacyDsarRules.identityRule(value);
        if (rule == null) {
            throw BusinessException.of(400, "error.featureEnablement.settingTextInvalid",
                    PrivacyDsarRules.IDENTITY_RULE_MIN, PrivacyDsarRules.IDENTITY_RULE_MAX);
        }
        return rule;
    }

    /**
     * 長いほど広い値の変更の向き。未設定・読めない値からの変更は {@link Direction#SET}、未設定に戻す変更は {@link Direction#CLEAR}（「今までより
     * 遅く・長く」と書かない。どちらも目立つ警告を出す）。
     */
    private static <T extends Comparable<T>> Direction longerIsWider(T from, T to, String before, String after) {
        if (Objects.equals(blankToNull(before), blankToNull(after))) {
            return Direction.SAME;
        }
        if (to == null) {
            return Direction.CLEAR;
        }
        if (from == null) {
            return Direction.SET;
        }
        int compared = from.compareTo(to);
        return compared == 0 ? Direction.SAME : compared < 0 ? Direction.WIDEN : Direction.NARROW;
    }

    /** 文の変更の向き（違う文への変更は広げる変更、初めての設定・未設定に戻す変更は別。どれも目立つ警告を出す）。 */
    private static Direction textDirection(String before, String after) {
        String from = blankToNull(before);
        String to = blankToNull(after);
        if (Objects.equals(from, to)) {
            return Direction.SAME;
        }
        return to == null ? Direction.CLEAR : from == null ? Direction.SET : Direction.WIDEN;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** 名単の正規化（空は未設定。形式外・件数の超過は 400）。 */
    private static String normalizeCodes(String value) {
        TreeSet<String> codes = new TreeSet<>();
        for (String raw : value == null ? new String[0] : value.split("[,\\r\\n]", -1)) {
            if (raw.isBlank()) {
                continue;
            }
            String code = normalizeSourceCode(raw);
            if (code == null) {
                throw BusinessException.of(400, "error.featureEnablement.settingCodeInvalid");
            }
            codes.add(code);
        }
        if (codes.size() > MAX_CODES) {
            throw BusinessException.of(400, "error.featureEnablement.settingTooManyCodes",
                    MAX_CODES);
        }
        return codes.isEmpty() ? null : String.join(",", codes);
    }

    /** 名単の要素（正規化できない要素は、DB を直接変えた値としてそのまま残す）。 */
    static Set<String> codes(String value) {
        Set<String> codes = new TreeSet<>();
        for (String raw : splitCodes(value)) {
            if (!raw.isBlank()) {
                String code = normalizeSourceCode(raw);
                codes.add(code == null ? raw : code);
            }
        }
        return codes;
    }

    private static String normalizeSourceCode(String raw) {
        String value = raw == null ? "" : raw.trim();
        return CODE.matcher(value).matches() ? value.toLowerCase(java.util.Locale.ROOT) : null;
    }

    private static java.util.List<String> splitCodes(String value) {
        java.util.List<String> codes = new java.util.ArrayList<>();
        if (value != null) {
            for (String code : value.split(",", -1)) {
                codes.add(code.trim());
            }
        }
        return codes;
    }

    /** 名単の変更の向き。1件でも許すものが増えれば広げる変更（減るものがあっても）。 */
    private static Direction codesDirection(String before, String after) {
        Set<String> from = codes(before);
        Set<String> to = codes(after);
        if (from.equals(to)) {
            return Direction.SAME;
        }
        return from.containsAll(to) ? Direction.NARROW : Direction.WIDEN;
    }

    /**
     * 公開範囲の値を正規化する（空・null は未設定＝{@code null}。前後の空白を除く）。offset 付き ISO-8601 でなければ 400（値そのものは返さない）。
     */
    public static String normalize(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() > VISIBLE_SINCE_MAX || parse(trimmed) == null) {
            throw BusinessException.of(400, "error.featureEnablement.settingValueInvalid");
        }
        return trimmed;
    }

    /** 公開範囲の値の形が正しいか（未設定・空は正しい）。 */
    public static boolean readable(String value) {
        return value == null || value.isBlank() || parse(value.trim()) != null;
    }

    /**
     * 公開範囲の変更の向き。未設定が最も狭く、日時は早いほど広い。読めない値（DB を直接変えた等）からの変更は広げる変更として扱う。
     */
    public static Direction direction(String before, String after) {
        String a = before == null || before.isBlank() ? null : before.trim();
        String b = after == null || after.isBlank() ? null : after.trim();
        if (a == null || b == null) {
            return a == null && b == null ? Direction.SAME : a == null ? Direction.WIDEN : Direction.NARROW;
        }
        OffsetDateTime from = parse(a);
        OffsetDateTime to = parse(b);
        if (from == null || to == null) {
            return Direction.WIDEN;
        }
        if (from.isEqual(to)) {
            return Direction.SAME;
        }
        return to.toInstant().isAfter(from.toInstant()) ? Direction.NARROW : Direction.WIDEN;
    }

    /** 公開範囲の値の日時（読めない・年の範囲外は null）。 */
    public static OffsetDateTime parse(String value) {
        try {
            OffsetDateTime parsed = OffsetDateTime.parse(value);
            return parsed.getYear() < YEAR_MIN || parsed.getYear() > YEAR_MAX ? null : parsed;
        } catch (DateTimeParseException | NullPointerException invalid) {
            return null;
        }
    }
}
