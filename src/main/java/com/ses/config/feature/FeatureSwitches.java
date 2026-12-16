package com.ses.config.feature;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 機能スイッチの判定窓口。filter・ControllerAdvice・schedulerは必ずここを経由して判定する。
 *
 * <p>機能スイッチは権限ではなく公開可否であり、管理者ロールでも迂回できない。
 */
@Slf4j
@Component
public class FeatureSwitches {

    /** 機能スイッチの設定値（{@code app.features.*} と {@code privacy.retention.enabled}。全ての profile で同じ源）。 */
    private final FeatureSwitchProperties properties;

    /** 実行時条件（{@link FeatureRuntimeCondition}）。Spring管理外で {@code new} した場合は無し。 */
    private List<FeatureRuntimeCondition> runtimeConditions = List.of();

    @org.springframework.beans.factory.annotation.Autowired
    public FeatureSwitches(FeatureSwitchProperties properties) {
        this.properties = properties;
    }

    /** 実行時条件を受け取る（今は実装が無い。拡張点として残す）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRuntimeConditions(List<FeatureRuntimeCondition> runtimeConditions) {
        this.runtimeConditions = runtimeConditions == null ? List.of() : List.copyOf(runtimeConditions);
    }

    @PostConstruct
    void logStates() {
        log.info("[機能スイッチ] 起動時の状態: {}", describe());
        for (Feature feature : Feature.values()) {
            if (!isConfiguredOn(feature)) {
                continue;
            }
            // 子だけONにして親を忘れる設定誤りは、起動を止めずにOFFとして扱い、理由をログへ残す。
            if (!feature.parent().map(this::isEnabled).orElse(true)) {
                log.warn("[機能スイッチ] {} は設定上ONですが、親機能 {} がOFFのため無効です",
                        feature.name(), feature.root().name());
            } else if (!runtimeConditionsSatisfied(feature)) {
                log.warn("[機能スイッチ] {} は設定上ONですが、実行時条件（起動の時の判定等）を満たさないため無効です",
                        feature.name());
            }
        }
    }

    /**
     * 機能の実効値。子スイッチは自身の設定値と親の実効値の論理積（親がOFFなら子は常にOFF）。
     * 対象機能の実行時条件（{@link FeatureRuntimeCondition}）を1つでも満たさなければOFF。
     */
    public boolean isEnabled(Feature feature) {
        if (!isConfiguredOn(feature)) {
            return false;
        }
        if (!feature.parent().map(this::isEnabled).orElse(true)) {
            return false;
        }
        return runtimeConditionsSatisfied(feature);
    }

    /** 対象機能の実行時条件を全て満たすか。評価の例外はOFF（fail-closed）。 */
    private boolean runtimeConditionsSatisfied(Feature feature) {
        for (FeatureRuntimeCondition condition : runtimeConditions) {
            if (condition == null || condition.feature() != feature) {
                continue;
            }
            try {
                if (!condition.satisfied()) {
                    return false;
                }
            } catch (RuntimeException e) {
                log.warn("[機能スイッチ] {} の実行時条件を評価できないためOFFとして扱います", feature.name(), e);
                return false;
            }
        }
        return true;
    }

    /**
     * 親子の論理積を取る前の設定値。設定キーの欠落（Toggleがnull）はOFF扱い（真偽値として解釈できない値はbind時に失敗し起動しない）。
     */
    private boolean isConfiguredOn(Feature feature) {
        if (feature == null || properties == null) {
            return false;
        }
        FeatureSwitchProperties.Toggle toggle = properties.toggle(feature);
        return toggle != null && toggle.isEnabled();
    }

    /**
     * scheduler等の入口判定用。
     *
     * <p>{@code switches} がnullになるのは、Spring管理外で {@code new} した単体テスト対象だけである
     * （アプリ本体では必須Beanとして常に注入され、欠けていれば起動に失敗する）。その場合だけは
     * 既存テストの呼出し経路を変えないため従来どおり処理を続ける（本番では到達しないfail-open）。
     */
    public static boolean allows(FeatureSwitches switches, Feature feature) {
        return switches == null || switches.isEnabled(feature);
    }

    /** pathがOFFの機能の入口なら、その機能を返す。 */
    public Optional<Feature> blockingFeature(String path) {
        return Feature.forPath(path).filter(feature -> !isEnabled(feature));
    }

    /**
     * 実効値がOFFの機能の識別子（例: {@code nf01}、{@code nf03-certification-pii}）。テンプレートの表示制御に使う。
     * 親がOFFなら子の識別子も含まれるため、子の導線は子の識別子だけで判定すればよい。
     */
    public Set<String> disabledKeys() {
        Set<String> keys = Arrays.stream(Feature.values())
                .filter(feature -> !isEnabled(feature))
                .map(Feature::key)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return Collections.unmodifiableSet(keys);
    }

    /** OFFの機能のメニューを除いたメニューキー一覧。元のリストは変更しない。 */
    public List<String> visibleMenuKeys(List<String> menuKeys) {
        if (menuKeys == null || menuKeys.isEmpty()) {
            return menuKeys;
        }
        Set<String> hidden = Arrays.stream(Feature.values())
                .filter(feature -> !isEnabled(feature))
                .flatMap(feature -> feature.menuKeys().stream())
                .collect(Collectors.toSet());
        if (hidden.isEmpty()) {
            return menuKeys;
        }
        return menuKeys.stream().filter(key -> !hidden.contains(key)).toList();
    }

    /** ログ出力用の実効値の一覧（例: {@code NF01=OFF, NF01_DUAL_CONFIRMATION=OFF, NF03=ON}）。 */
    public String describe() {
        return Arrays.stream(Feature.values())
                .map(feature -> feature.name() + "=" + (isEnabled(feature) ? "ON" : "OFF"))
                .collect(Collectors.joining(", "));
    }
}
