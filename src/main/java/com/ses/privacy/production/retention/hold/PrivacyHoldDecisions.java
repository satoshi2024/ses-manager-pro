package com.ses.privacy.production.retention.hold;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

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

    public PrivacyHoldDecisions(PrivacyHoldProperties holdProperties, PrivacyClockProperties clockProperties) {
        this.holdProperties = holdProperties;
        this.clockProperties = clockProperties;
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
     * （開始者と分離、開始者が不明なら拒否、許容ずれ 0）。
     */
    public com.ses.privacy.foundation.HoldReleaseRules releaseRules() {
        PrivacyHoldProperties.Release release = holdProperties == null ? null : holdProperties.getRelease();
        boolean separation = release == null || release.starterSeparationRequired();
        boolean rejectUnknown = release == null || release.rejectUnknownStarter();
        return new com.ses.privacy.foundation.HoldReleaseRules(separation, rejectUnknown, maxSkew());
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
