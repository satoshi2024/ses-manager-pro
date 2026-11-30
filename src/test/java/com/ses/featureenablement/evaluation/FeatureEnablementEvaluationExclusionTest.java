package com.ses.featureenablement.evaluation;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureConditionRegistry;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.service.FeatureEnablementNotifier;
import com.ses.featureenablement.service.FeatureEnablementService;
import com.ses.featureenablement.service.FeatureSignOffExtensionService;
import com.ses.featureenablement.state.FeatureEnablementOverlay;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ENT-UI-E（ENT-UI-D review の P3-5）: 定期の評価と、管理者の変更の後の評価は、同じ process では重ならない。重なると、古い snapshot を見ている
 * 方が副入口の成否を上書きし、変わっていないのに「開いた・閉じた」の履歴と通知が出る。
 */
class FeatureEnablementEvaluationExclusionTest {

    private final FeatureEnablementSnapshotHolder holder = mock(FeatureEnablementSnapshotHolder.class);
    private final SubgateMonitor subgates = mock(SubgateMonitor.class);
    private final AtomicInteger running = new AtomicInteger();
    private final AtomicInteger overlapped = new AtomicInteger();

    @Test
    @SuppressWarnings("unchecked")
    void 評価は同じprocessで重ならず前の評価の失敗の後も続けられる() throws Exception {
        FeatureEnablementProperties properties = new FeatureEnablementProperties();
        properties.setSource(FeatureEnablementProperties.Source.DATABASE);
        FeatureEnablementSnapshot empty = FeatureEnablementSnapshot.empty(Clock.systemUTC().instant(), true);
        when(holder.get()).thenReturn(empty);
        // 評価の始まり（読直し）から終わり（副入口の監視）までに、別の評価が始まらないこと
        when(holder.reload()).thenAnswer(invocation -> {
            overlapped.accumulateAndGet(running.incrementAndGet(), Math::max);
            TimeUnit.MILLISECONDS.sleep(150);
            return true;
        });
        doAnswer(invocation -> {
            running.decrementAndGet();
            return Map.of();
        }).when(subgates).track(any(), any(), any(), any());
        ObjectProvider<SystemConfigService> config = mock(ObjectProvider.class);
        ObjectProvider<FeatureEnablementDayStartHook> hooks = mock(ObjectProvider.class);
        when(hooks.orderedStream()).thenAnswer(invocation -> Stream.empty());
        FeatureEnablementEvaluationService evaluation = new FeatureEnablementEvaluationService(properties, holder,
                mock(FeatureConditionRegistry.class), FeatureEnablementCatalog.standard(), new FeatureEnablementOverlay(),
                mock(FeatureEnablementService.class), mock(FeatureSignOffExtensionService.class),
                mock(FeatureEnablementEvaluationWriter.class), mock(FeatureEnablementNotifier.class), config, hooks,
                FeatureEnablementTenant.fixed("default"), Clock.systemUTC());
        evaluation.setSubgateMonitor(subgates);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Map<Feature, String>>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> evaluation.evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false)));
            }
            for (Future<Map<Feature, String>> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
            assertThat(overlapped.get()).as("同時に動いた評価").isEqualTo(1);

            // 例外で終わっても、別の thread の次の評価を止めない
            doThrow(new IllegalStateException("x")).doReturn(true).when(holder).reload();
            assertThatThrownBy(() -> evaluation.evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false))
                    .isInstanceOf(IllegalStateException.class);
            pool.submit(() -> evaluation.evaluateOpenUnits(FeatureEvaluationContext.Purpose.PERIODIC, false))
                    .get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }
}
