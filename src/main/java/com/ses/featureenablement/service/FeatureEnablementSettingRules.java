package com.ses.featureenablement.service;

import com.ses.common.exception.BusinessException;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.TreeSet;

/**
 * 画面で変える設定の規則（値の形・同じ値の判定・広げる変更の判定・対象の開放単位。ENT-FE-C1。requirements §2 の D-14）。
 *
 * <p>今は NF02 の公開範囲（{@value FeatureEnablementCatalog#SETTING_NF02_VISIBLE_SINCE}）だけ。値は offset 付き ISO-8601
 * （{@code PortalServiceRequestVisibilityPolicy} の解釈と同じ）か未設定（{@code null}。portal 起票の問い合わせだけを見せる、最も狭い範囲）。
 * V204 の {@code ck_fe_setting_key} は NF06・NF07 の設定の key も許すが、変更の規則が無い key はここで 400 にする。</p>
 */
public final class FeatureEnablementSettingRules {

    /** 画面で変えられる設定。 */
    public static final Set<String> CHANGEABLE_KEYS = Set.of(FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE);
    /** 公開範囲の値の長さの上限。 */
    static final int VISIBLE_SINCE_MAX = 100;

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

    /** 設定が効く開放単位。 */
    static Feature unitOf(String key) {
        for (Feature feature : Feature.values()) {
            if (FeatureEnablementCatalog.settingsOf(feature).contains(key)) {
                return feature;
            }
        }
        throw BusinessException.of(400, "error.featureEnablement.settingUnknown");
    }

    /**
     * 値を正規化する（空・null は未設定＝{@code null}。前後の空白を除く）。offset 付き ISO-8601 でなければ 400（値そのものは返さない）。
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

    /** 値の形が正しいか（未設定・空は正しい）。 */
    public static boolean readable(String value) {
        return value == null || value.isBlank() || parse(value.trim()) != null;
    }

    /**
     * 変更の向き。公開範囲は、未設定が最も狭く、日時は早いほど広い。読めない値（DB を直接変えた等）からの変更は広げる変更として扱う。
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

    private static OffsetDateTime parse(String value) {
        try {
            return OffsetDateTime.parse(value);
        } catch (DateTimeParseException | NullPointerException invalid) {
            return null;
        }
    }
}
