package com.ses.privacy.production.retention.hold;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * hold 開始の設定の前提と、解除の判定規則（production-bridge-phased-plan.md §3.4.4 の1・§5.2）。状態を持たず、呼出しごとに評価する。
 *
 * <ul>
 *   <li>{@code privacy.hold.allowed-target-types}: 1件以上で、全て {@code SUBJECT} / {@code DATA_ELEMENT} のどれか。</li>
 *   <li>{@code privacy.clock.max-skew}: 正の値で上限以下。</li>
 * </ul>
 * どれかが欠ければ {@code DECISION_UNKNOWN}（409）。署名の登録は前提にしない（ENT-FE-C3。hold を始めるには、保持・保全が開いていること・
 * {@code privacy.hold.manage} の権限・Journal の appender とこの設定が要る）。理由は固定 code だけを返す。
 */
public class PrivacyHoldDecisions {

    static final String REASON_TARGET_TYPES = "allowedTargetTypes";
    static final String REASON_MAX_SKEW = "clock.maxSkew";

    private final PrivacyHoldProperties holdProperties;
    private final PrivacyClockProperties clockProperties;
    private final boolean starterSeparationEnforced;
    /** 二人の確認を求めるか（{@code privacy.two-person-rule.enabled}。既定 false は1名で解除できる）。 */
    private final BooleanSupplier twoPersonRuleEnabled;

    /** 開始者との分離を固定する生成（既定は厳しい側。緩める設定を使う dev・test は false を明示する）。 */
    public PrivacyHoldDecisions(PrivacyHoldProperties holdProperties, PrivacyClockProperties clockProperties) {
        this(holdProperties, clockProperties, true);
    }

    /**
     * @param starterSeparationEnforced 開始者との分離を、解除の承認者規則の設定に依らず常に求めるか（prod は true。
     *                                  二人の確認を求める間は配備の設定で緩められない。ENT-FE-C3b の P2-5）
     */
    public PrivacyHoldDecisions(PrivacyHoldProperties holdProperties, PrivacyClockProperties clockProperties,
                                boolean starterSeparationEnforced) {
        this(holdProperties, clockProperties, starterSeparationEnforced, () -> true);
    }

    /**
     * @param twoPersonRuleEnabled 二人の確認を求めるか（{@code privacy.two-person-rule.enabled}。false なら
     *                             要求者・発行者・承認者が同じ主体でもよく、開始者との分離も求めない。
     *                             2026-12-17 の利用者決定。判定できなければ厳しい側＝求める）
     */
    public PrivacyHoldDecisions(PrivacyHoldProperties holdProperties, PrivacyClockProperties clockProperties,
                                boolean starterSeparationEnforced, BooleanSupplier twoPersonRuleEnabled) {
        this.holdProperties = holdProperties;
        this.clockProperties = clockProperties;
        this.starterSeparationEnforced = starterSeparationEnforced;
        this.twoPersonRuleEnabled = twoPersonRuleEnabled == null ? () -> true : twoPersonRuleEnabled;
    }

    private boolean twoPersonRuleEnabled() {
        try {
            return twoPersonRuleEnabled.getAsBoolean();
        } catch (RuntimeException e) {
            return true;
        }
    }

    /** 現在の前提の評価。 */
    public Readiness evaluate() {
        List<String> reasons = new ArrayList<>();
        Set<PrivacyHoldTargetType> allowed = allowedTargetTypes();
        if (allowed.isEmpty()) {
            reasons.add(REASON_TARGET_TYPES);
        }
        Duration maxSkew = maxSkew();
        if (maxSkew == null) {
            reasons.add(REASON_MAX_SKEW);
        }
        return new Readiness(reasons.isEmpty(), List.copyOf(reasons), allowed, maxSkew);
    }

    /**
     * 解除 proof の判定規則（解除の承認者規則と時計の許容ずれ）。呼出しごとに設定から作る。設定が無い・解釈できない場合は最も厳しい側
     * （開始者と分離、開始者が不明なら拒否、許容ずれ 0）。二人の確認を求める間、prod では開始者との分離を常に求め、
     * 緩める設定を使わない。二人の確認を求めない設定（既定）では開始者との分離も求めない。
     */
    public com.ses.privacy.foundation.HoldReleaseRules releaseRules() {
        PrivacyHoldProperties.Release release = holdProperties == null ? null : holdProperties.getRelease();
        boolean twoPerson = twoPersonRuleEnabled();
        boolean separation = twoPerson
                && (starterSeparationEnforced || release == null || release.starterSeparationRequired());
        boolean rejectUnknown = release == null || release.rejectUnknownStarter();
        return new com.ses.privacy.foundation.HoldReleaseRules(separation, rejectUnknown, maxSkew(), twoPerson);
    }

    /** 開始者との分離を緩める設定が有り、使わずに固定しているか（prod の起動の警告。二人の確認を求める間だけ）。 */
    boolean starterSeparationSettingIgnored() {
        PrivacyHoldProperties.Release release = holdProperties == null ? null : holdProperties.getRelease();
        return twoPersonRuleEnabled() && starterSeparationEnforced && release != null
                && !release.starterSeparationRequired();
    }

    /** 開始者が不明の hold の解除を認める設定か（起動の警告と、保持・保全を開く確認画面に出す）。 */
    public boolean unknownStarterAccepted() {
        return !releaseRules().rejectUnknownStarter();
    }

    /** 設定の許可種別。1件でも解釈できない値があれば空（全体を不正として扱う）。 */
    Set<PrivacyHoldTargetType> allowedTargetTypes() {
        if (holdProperties == null || holdProperties.getAllowedTargetTypes() == null
                || holdProperties.getAllowedTargetTypes().isEmpty()) {
            return Set.of();
        }
        Set<PrivacyHoldTargetType> types = EnumSet.noneOf(PrivacyHoldTargetType.class);
        for (String value : holdProperties.getAllowedTargetTypes()) {
            var parsed = PrivacyHoldTargetType.parse(value == null ? null : value.trim());
            if (parsed.isEmpty()) {
                return Set.of();
            }
            types.add(parsed.get());
        }
        return Collections.unmodifiableSet(types);
    }

    /** 時計の許容ずれ（有効な設定値だけ。無ければ null）。 */
    Duration maxSkew() {
        return clockProperties != null && clockProperties.isMaxSkewValid() ? clockProperties.getMaxSkew() : null;
    }

    /**
     * 前提の評価結果。
     *
     * @param ready              全て揃っているか
     * @param missing            欠けている前提の固定 code（{@code allowedTargetTypes} / {@code clock.maxSkew}）
     * @param allowedTargetTypes 許可された対象種別
     * @param maxSkew            時計の許容ずれ（無効なら null）
     */
    public record Readiness(boolean ready, List<String> missing, Set<PrivacyHoldTargetType> allowedTargetTypes,
                            Duration maxSkew) {
        public Readiness {
            missing = List.copyOf(missing);
            allowedTargetTypes = allowedTargetTypes == null ? Set.of() : Set.copyOf(allowedTargetTypes);
        }
    }
}
