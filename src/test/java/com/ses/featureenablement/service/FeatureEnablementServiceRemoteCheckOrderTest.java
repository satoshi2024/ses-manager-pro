package com.ses.featureenablement.service;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementTestSnapshots;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureConditionRegistry;
import com.ses.featureenablement.condition.FeatureEvaluation;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.condition.FeatureOpenFingerprint;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.evaluation.FeatureEnablementEvaluationResults;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.featureenablement.state.FeatureEnablementSnapshotLoader;
import com.ses.featureenablement.state.FeatureEnablementStateSource;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.FeatureEnablementStateMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * review rb-fe-c P2-6・P3-N4（design §4.2 の {@code remoteChecksAllowed}）・ENT-FE-C1: 開く操作は、世代の行の lock
 * （{@code write.begin}）の前に開放単位の外部への検査を新しくし（{@code registry.refreshRemote}）、lock の後に読み直した状態を、外部へ出ない
 * 評価（{@code remoteChecksAllowed=false}）と開く遷移の目的（{@code Purpose.OPEN}）で評価する。順序そのものを固定する。「内容の確認」も
 * 同じ目的と評価の仕方で、外部への検査は間隔を空ける。
 */
class FeatureEnablementServiceRemoteCheckOrderTest {

    private static final Instant NOW = Instant.parse("2026-11-23T01:00:00Z");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 23);
    private static final LocalDateTime NOW_LOCAL = LocalDateTime.of(2026, 11, 23, 10, 0);

    private final FeatureEnablementWriteSupport write = mock(FeatureEnablementWriteSupport.class);
    private final FeatureEnablementActorPolicy actorPolicy = mock(FeatureEnablementActorPolicy.class);
    private final FeatureConditionRegistry registry = mock(FeatureConditionRegistry.class);
    private final FeatureEnablementWriteSupport.WriteContext context = mock(FeatureEnablementWriteSupport.WriteContext.class);
    private final FeatureEnablementActor admin = new FeatureEnablementActor(1L, "admin");
    private final FeatureEnablementCatalog catalog = FeatureEnablementCatalog.standard();
    private final FeatureEnablementSnapshot snapshot = FeatureEnablementTestSnapshots.builder(NOW).build();
    /** 条件を満たさない評価で止める（順序だけを見る）。 */
    private final FeatureEvaluation unsatisfied = new FeatureEvaluation(Feature.NF04, FeatureEvaluationContext.Purpose.OPEN,
            List.of(FeatureConditionCheck.unsatisfied("fixture.unsatisfied", FeatureConditionCheck.Category.AUTO, false)),
            NOW);
    private FeatureEnablementServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new FeatureEnablementServiceImpl(write, actorPolicy, registry, catalog,
                mock(FeatureEnablementStateMapper.class), new FeatureEnablementProperties());
        when(actorPolicy.requireActiveAdministrator(any())).thenReturn(admin);
        when(write.begin(any())).thenReturn(context);
        when(write.clock()).thenReturn(Clock.fixed(NOW, ZoneOffset.UTC));
        when(context.reread()).thenReturn(snapshot);
        when(context.snapshot()).thenReturn(snapshot);
        when(context.tenantId()).thenReturn("default");
        when(context.today()).thenReturn(TODAY);
        when(context.now()).thenReturn(NOW_LOCAL);
        when(registry.evaluate(any(), any())).thenReturn(unsatisfied);
    }

    @Test
    void 開く操作はlockの前に外部への検査を新しくしlockの中は読み直した状態を外部へ出ない評価にする() {
        FeatureEnablementOpenResult result = service.open(Feature.NF04, new FeatureEnablementOpenCommand(-1,
                FeatureOpenFingerprint.of(catalog, Feature.NF04, snapshot, unsatisfied), "順序の試験", true), admin);

        assertThat(result.outcome()).isEqualTo(FeatureEnablementOpenResult.Outcome.CONDITIONS_UNSATISFIED);
        InOrder order = inOrder(registry, write, context);
        order.verify(registry).refreshRemote(Feature.NF04);
        order.verify(write).begin(any());
        order.verify(write).lockStates(eq(context), any());
        order.verify(context).reread();
        order.verify(registry).evaluate(eq(Feature.NF04), argThat(evaluation -> !evaluation.remoteChecksAllowed()
                && evaluation.purpose() == FeatureEvaluationContext.Purpose.OPEN && evaluation.snapshot() == snapshot));
        order.verify(write).finish(context);
        verify(write, never()).event(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 版か指紋が違えば条件を見せずに内容の変化として返し行を書かない() {
        String fingerprint = FeatureOpenFingerprint.of(catalog, Feature.NF04, snapshot, unsatisfied);
        for (FeatureEnablementOpenCommand stale : List.of(
                new FeatureEnablementOpenCommand(0, fingerprint, "版が違う", true),
                new FeatureEnablementOpenCommand(-1, "0".repeat(64), "指紋が違う", true))) {
            FeatureEnablementOpenResult result = service.open(Feature.NF04, stale, admin);
            assertThat(result.outcome()).as(stale.reason()).isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
            assertThat(result.failing()).isEmpty();
        }
        verify(write, never()).event(any(), any(), any(), any(), any(), any(), any(), any(), any());
        verify(write, times(2)).finish(context);
    }

    @Test
    void 内容の確認は外部への検査を間隔を空けて新しくし開く遷移の目的で外部へ出ない評価にする() {
        AtomicReference<Instant> now = new AtomicReference<>(NOW);
        Clock moving = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return Clock.fixed(now.get(), zone);
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        FeatureEnablementSnapshotLoader loader = mock(FeatureEnablementSnapshotLoader.class);
        when(loader.load("default")).thenReturn(snapshot);
        FeatureEnablementStateSource source = mock(FeatureEnablementStateSource.class);
        when(source.database()).thenReturn(true);
        FeatureEnablementOpenPreviewService previews = new FeatureEnablementOpenPreviewService(actorPolicy, registry, catalog,
                loader, source, new FeatureEnablementEvaluationResults(), FeatureEnablementTenant.fixed("default"),
                new FeatureEnablementProperties(), moving);

        FeatureEnablementOpenPreviewService.Preview preview = previews.preview(Feature.NF04, admin);
        assertThat(preview.version()).as("行の無い開放単位").isEqualTo(-1);
        assertThat(preview.allowed()).isFalse();
        assertThat(preview.operationFingerprint()).isEqualTo(
                FeatureOpenFingerprint.of(catalog, Feature.NF04, snapshot, unsatisfied));
        previews.preview(Feature.NF04, admin);
        verify(registry, times(1)).refreshRemote(Feature.NF04);
        now.set(NOW.plus(FeatureEnablementOpenPreviewService.REMOTE_REFRESH_INTERVAL));
        previews.preview(Feature.NF04, admin);
        verify(registry, times(2)).refreshRemote(Feature.NF04);
        now.set(NOW.minus(Duration.ofHours(1)));
        previews.preview(Feature.NF04, admin);
        verify(registry, times(3)).refreshRemote(Feature.NF04);

        InOrder order = inOrder(registry, loader);
        order.verify(registry).refreshRemote(Feature.NF04);
        order.verify(loader).load("default");
        order.verify(registry).evaluate(eq(Feature.NF04), argThat(evaluation -> !evaluation.remoteChecksAllowed()
                && evaluation.purpose() == FeatureEvaluationContext.Purpose.OPEN));
    }
}
