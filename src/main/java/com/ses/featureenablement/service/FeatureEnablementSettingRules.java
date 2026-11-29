package com.ses.featureenablement.service;

import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.importcenter.metadata.ImportAdmissionPolicy;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.TreeSet;

/**
 * 画面で変える設定の規則（値の形・同じ値の判定・広げる変更の判定・対象の開放単位。ENT-FE-C1・C2。requirements §2 の D-14）。
 *
 * <ul>
 *   <li>NF02 の公開範囲（{@value FeatureEnablementCatalog#SETTING_NF02_VISIBLE_SINCE}）: offset 付き ISO-8601
 *       （{@code PortalServiceRequestVisibilityPolicy} の解釈と同じ）か未設定（{@code null}。portal 起票の問い合わせだけを見せる、最も狭い
 *       範囲）。年は {@value #YEAR_MIN}〜{@value #YEAR_MAX}（DB が扱えない年を portal の照会へ渡さない）。</li>
 *   <li>NF06 の取り込みを許す元のシステム（{@value FeatureEnablementCatalog#SETTING_NF06_SOURCE_CODES}）: source code の名単
 *       （1〜50件。カンマか改行で区切る。小文字にそろえ、重複を除いて昇順のカンマ区切りで持つ）か未設定。NF06 が開いている間は空に
 *       できない（{@link #requiredWhileOpen}）。</li>
 * </ul>
 * V204 の {@code ck_fe_setting_key} は NF07 の設定の key も許すが、変更の規則が無い key はここで 400 にする。
 */
public final class FeatureEnablementSettingRules {

    /** 画面で変えられる設定。 */
    public static final Set<String> CHANGEABLE_KEYS = Set.of(FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE,
            FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES);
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
        CODE_LIST
    }

    /** 変更の向き。 */
    public enum Direction {
        /** 見せる範囲・許す範囲を広げる（画面でより目立つ警告を出す）。 */
        WIDEN,
        /** 狭める。 */
        NARROW,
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
        return FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES.equals(key) ? Kind.CODE_LIST : Kind.DATETIME;
    }

    /** 開いている間は未設定にできない設定か（NF06 の名単。空にすると条件が外れて機能が閉じ、取込が全て拒否されるため）。 */
    static boolean requiredWhileOpen(String key) {
        return FeatureEnablementCatalog.SETTING_NF06_SOURCE_CODES.equals(key);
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
        return kind(key) == Kind.CODE_LIST ? normalizeCodes(checked) : normalize(checked);
    }

    /** 設定の種類に合わせた変更の向き。 */
    public static Direction direction(String key, String before, String after) {
        return kind(key) == Kind.CODE_LIST ? codesDirection(before, after) : direction(before, after);
    }

    /** 名単の正規化（空は未設定。形式外・件数の超過は 400）。 */
    private static String normalizeCodes(String value) {
        TreeSet<String> codes = new TreeSet<>();
        for (String raw : value == null ? new String[0] : value.split("[,\\r\\n]", -1)) {
            if (raw.isBlank()) {
                continue;
            }
            String code = ImportAdmissionPolicy.normalizeSourceCode(raw);
            if (code == null) {
                throw BusinessException.of(400, "error.featureEnablement.settingCodeInvalid");
            }
            codes.add(code);
        }
        if (codes.size() > ImportAdmissionPolicy.MAX_SOURCE_CODES) {
            throw BusinessException.of(400, "error.featureEnablement.settingTooManyCodes",
                    ImportAdmissionPolicy.MAX_SOURCE_CODES);
        }
        return codes.isEmpty() ? null : String.join(",", codes);
    }

    /** 名単の要素（正規化できない要素は、DB を直接変えた値としてそのまま残す）。 */
    static Set<String> codes(String value) {
        Set<String> codes = new TreeSet<>();
        for (String raw : ImportAdmissionPolicy.split(value)) {
            if (!raw.isBlank()) {
                String code = ImportAdmissionPolicy.normalizeSourceCode(raw);
                codes.add(code == null ? raw : code);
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
