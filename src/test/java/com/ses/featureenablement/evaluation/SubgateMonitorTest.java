package com.ses.featureenablement.evaluation;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementTestSnapshots;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.catalog.Subgate;
import com.ses.featureenablement.service.FeatureEnablementNotifier;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FE-C04・ENT-FE-C3（feature-enablement-console design §7.4・§8.5 の 9。review P3-16・P3-17）: 副入口は DB の状態も署名も持たず、親の
 * 開放単位と技術の条件（Journal・trust の構造等）だけで成否を決め、変化したら履歴と通知を出し、条件が戻れば自動で開く。条件の不足は
 * 副入口だけを閉じ、保持・保全の開放単位は開いたままにする。
 */
class SubgateMonitorTest {

    private static final Instant NOW = Instant.parse("2026-11-23T01:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 23);

    private final FeatureEnablementCatalog catalog = FeatureEnablementCatalog.standard();

    @Test
    void 署名が1件も無くても技術の条件だけで開き不足した副入口だけが閉じ戻れば自動で開き変化ごとに履歴と通知を出す() {
        AtomicBoolean journal = new AtomicBoolean(true);
        AtomicBoolean trust = new AtomicBoolean(true);
        SubgateMonitor monitor = new SubgateMonitor(catalog, conditions(
                SubgateMonitor.Condition.of("HOLD_START", journal::get), SubgateMonitor.Condition.of("REL", trust::get),
                SubgateMonitor.Condition.of("REG", trust::get)));
        FeatureEnablementEvaluationWriter writer = mock(FeatureEnablementEvaluationWriter.class);
        FeatureEnablementNotifier notifier = mock(FeatureEnablementNotifier.class);
        FeatureEnablementSnapshot open = open();

        assertThat(open.signOffs()).isEmpty();
        assertThat(monitor.track(open, TODAY, writer, notifier)).containsEntry("HOLD_START", true).containsEntry("REL", true)
                .containsEntry("REG", true);
        verify(writer, never()).recordSubgateChange(anyString(), org.mockito.ArgumentMatchers.anyBoolean());

        // trust の不足は解除と規則の登録だけを閉じる
        trust.set(false);
        assertThat(monitor.track(open, TODAY, writer, notifier)).containsEntry("HOLD_START", true)
                .containsEntry("REL", false).containsEntry("REG", false);
        assertThat(open.unit(Feature.NF07_RETENTION).state().openLike()).as("保持・保全は開いたまま").isTrue();
        verify(writer).recordSubgateChange("REL", false);
        verify(writer).recordSubgateChange("REG", false);
        verify(notifier, times(2)).notifyAdministrators(eq("subgateClosed"), any(), anyString(), any());

        // Journal の不足は開始だけを閉じ、trust が戻れば解除と規則の登録は自動で開く（D-4 の例外）
        journal.set(false);
        trust.set(true);
        assertThat(monitor.track(open, TODAY, writer, notifier)).containsEntry("HOLD_START", false)
                .containsEntry("REL", true).containsEntry("REG", true);
        verify(writer).recordSubgateChange("HOLD_START", false);
        verify(writer).recordSubgateChange("REL", true);
    }

    @Test
    void 親の開放単位が閉じていれば副入口は開かず条件の例外と条件の部品の欠落は閉として扱う() {
        SubgateMonitor monitor = new SubgateMonitor(catalog, conditions(SubgateMonitor.Condition.of("REL", () -> true),
                SubgateMonitor.Condition.of("HOLD_START", () -> {
                    throw new IllegalStateException("broken");
                })));
        FeatureEnablementSnapshot closedUnit = FeatureEnablementTestSnapshots.builder(NOW).build();
        assertThat(monitor.track(closedUnit, TODAY, null, null)).containsEntry("REL", false);

        Map<String, Boolean> states = monitor.track(open(), TODAY, null, null);
        assertThat(states).containsEntry("REL", true);
        assertThat(states).as("固有の条件の例外は閉").containsEntry("HOLD_START", false);
        assertThat(states).as("条件の部品が無い副入口は閉").containsEntry("REG", false);

        // 確認画面は、開く前（親が閉じている間）に技術の条件だけを出す
        Subgate release = subgate("REL");
        assertThat(monitor.ready(release)).isTrue();
        assertThat(monitor.open(closedUnit, release)).isFalse();
        assertThat(monitor.ready(subgate("HOLD_START"))).isFalse();
        assertThat(monitor.ready(subgate("REG"))).isFalse();
    }

    private Subgate subgate(String code) {
        return catalog.unit(Feature.NF07_RETENTION).subgates().stream().filter(gate -> gate.code().equals(code))
                .findFirst().orElseThrow();
    }

    /** 保持・保全が開いている snapshot（署名は1件も無い）。 */
    private static FeatureEnablementSnapshot open() {
        return FeatureEnablementTestSnapshots.builder(NOW).open(Feature.NF07_RETENTION).build();
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<SubgateMonitor.Condition> conditions(SubgateMonitor.Condition... conditions) {
        ObjectProvider<SubgateMonitor.Condition> provider = mock(ObjectProvider.class);
        when(provider.orderedStream()).thenAnswer(invocation -> Stream.of(conditions));
        return provider;
    }
}
