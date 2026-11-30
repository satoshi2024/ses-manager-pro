package com.ses.featureenablement.evaluation;

import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.catalog.Subgate;
import com.ses.featureenablement.catalog.UnitDefinition;
import com.ses.featureenablement.service.FeatureEnablementNotifier;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * 副入口の成否の監視（feature-enablement-console design §7.4・§8.5 の 9。FE-C04・ENT-FE-C3）。
 *
 * <p>副入口（NF07 保持・保全の hold 開始・REL・REG）は DB の状態も署名も持たない。定期の評価のたびに、親の開放単位が開いていることと
 * 各機能の固有の条件（{@link Condition}。hold 開始は設定と Journal の appender、REL・REG は trust の構造・anchor・verifier・失効状態）を
 * 確かめ、成否が前回から変わったら履歴 {@code SUBGATE_CLOSED}・{@code SUBGATE_OPENED} と通知を出す（最初の観測は記録だけ）。条件が戻れば
 * 自動で開く（D-4 の例外。理由: trust の鮮度・Journal の接続は一時の要因）。要求ごとの gate は今のまま各機能が 404・409・503 を返す
 * （本 class は入口を開閉しない）。固有の条件の無い副入口は開かない（条件の部品の欠落を開として扱わない）。</p>
 *
 * <p>監視の限界（review rb-fe-c P3-11。gate には影響しない）: 成否は memory に持つため、再起動の後の最初の観測は記録だけで通知しない。
 * 親の開放単位は DB の状態（{@code openLike}）で判定し、総スイッチ・一時の閉鎖の実効値は見ない（入口の gate は実効値で 404 にする）。</p>
 */
@Slf4j
@Component
public class SubgateMonitor {

    /** 副入口の固有の条件（各機能が bean として足す。例外は不成立として扱う）。 */
    public interface Condition {

        /** 対象の副入口（目録の {@link Subgate#code()}）。 */
        String subgateCode();

        /** 条件が成り立つか。 */
        boolean satisfied();

        /** 固定の条件を作る。 */
        static Condition of(String subgateCode, BooleanSupplier satisfied) {
            Objects.requireNonNull(subgateCode, "subgateCode");
            Objects.requireNonNull(satisfied, "satisfied");
            return new Condition() {
                @Override
                public String subgateCode() {
                    return subgateCode;
                }

                @Override
                public boolean satisfied() {
                    return satisfied.getAsBoolean();
                }
            };
        }
    }

    private final FeatureEnablementCatalog catalog;
    private final ObjectProvider<Condition> conditions;
    private final Map<String, Boolean> states = new ConcurrentHashMap<>();

    public SubgateMonitor(FeatureEnablementCatalog catalog, ObjectProvider<Condition> conditions) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.conditions = conditions;
    }

    /**
     * 副入口の成否を評価し、前回から変わった副入口を記録・通知する。
     *
     * @return 副入口 → 開いているか（目録の順）
     */
    public Map<String, Boolean> track(FeatureEnablementSnapshot snapshot, LocalDate today,
                                      FeatureEnablementEvaluationWriter writer, FeatureEnablementNotifier notifier) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (UnitDefinition unit : catalog.units()) {
            for (Subgate subgate : unit.subgates()) {
                boolean open = open(snapshot, subgate);
                result.put(subgate.code(), open);
                Boolean previous = states.put(subgate.code(), open);
                if (previous == null || previous == open) {
                    continue;
                }
                log.warn("[機能の開放] 副入口の成否が変わりました: errorCode=FEATURE_SUBGATE_{} subgate={} unit={}",
                        open ? "OPENED" : "CLOSED", subgate.code(), subgate.unit().name());
                if (writer != null) {
                    try {
                        writer.recordSubgateChange(subgate.code(), open);
                    } catch (RuntimeException e) {
                        log.warn("[機能の開放] 副入口の変化の履歴に失敗しました（次の変化で記録）: subgate={} exceptionClass={}",
                                subgate.code(), e.getClass().getSimpleName());
                    }
                }
                if (notifier != null) {
                    try {
                        notifier.notifyAdministrators(open ? "subgateOpened" : "subgateClosed",
                                new Object[]{FeatureEnablementNotifier.subgate(subgate.code()), subgate.unit()},
                                "FEATURE_ENABLEMENT:SUBGATE:" + subgate.code() + ":" + open + ":" + today, List.of());
                    } catch (RuntimeException e) {
                        // 1件の通知の失敗で残りの副入口の評価を止めない（review rb-fe-c P3-11）
                        log.warn("[機能の開放] 副入口の変化の通知に失敗しました: subgate={} exceptionClass={}", subgate.code(),
                                e.getClass().getSimpleName());
                    }
                }
            }
        }
        return result;
    }

    /** 副入口が開いているか（親の開放単位・固有の条件）。 */
    public boolean open(FeatureEnablementSnapshot snapshot, Subgate subgate) {
        return snapshot.unit(subgate.unit()).state().openLike() && ready(subgate);
    }

    /** 副入口の技術の条件が揃っているか（親の開放単位の状態は見ない。条件の部品が無い・例外なら揃っていない）。 */
    public boolean ready(Subgate subgate) {
        List<Condition> own = conditionsFor(subgate.code());
        if (own.isEmpty()) {
            return false;
        }
        for (Condition condition : own) {
            try {
                if (!condition.satisfied()) {
                    return false;
                }
            } catch (RuntimeException e) {
                return false;
            }
        }
        return true;
    }

    private List<Condition> conditionsFor(String code) {
        Stream<Condition> all = conditions == null ? Stream.empty() : conditions.orderedStream();
        return all.filter(condition -> code.equals(condition.subgateCode())).toList();
    }
}
