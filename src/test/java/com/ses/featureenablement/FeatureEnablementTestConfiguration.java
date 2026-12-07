package com.ses.featureenablement;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.condition.FeatureConditionCheck;
import com.ses.featureenablement.condition.FeatureConditionEvaluator;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.service.AuditLogService;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 機能の開放の H2 試験の共通の構成（同じ構成の試験 class は1つの context を共有する）。
 *
 * <ul>
 *   <li>時計: 進められる時計（{@link MutableTestClock}。試験の前に {@link MutableTestClock#reset} する）。</li>
 *   <li>条件: 試験が成否を決める固有の評価器（{@link TestConditions}。NF03・NF04・NF10。試験の前に {@link TestConditions#reset} する）。
 *       何も決めなければ条件を足さない。</li>
 *   <li>監査: {@code AuditLogService} の spy（監査の失敗の試験が stub する）。この構成を {@code @Import} する試験 class は
 *       {@link AuditLogSpy} も付ける。</li>
 * </ul>
 */
@TestConfiguration
public class FeatureEnablementTestConfiguration {

    /**
     * この構成を {@code @Import} する試験 class に付け、{@code AuditLogService} を spy にする（監査の失敗で遷移ごと rollback
     * することを確かめる試験が stub する。既定は実物へ委ねる。試験ごとに reset される）。
     *
     * <p>Spring Boot 4 で {@code @SpyBean} が無くなり、後継の {@link MockitoSpyBean} は試験 class とその型の階層だけを見て、
     * {@code @TestConfiguration} の field では効かない。そこで構成の field から、試験 class に付ける合成の注釈へ移した。
     * 全ての試験 class が同じ注釈を持つので、context の共有は前と同じ。</p>
     */
    @Target(ElementType.TYPE)
    @Retention(RetentionPolicy.RUNTIME)
    @Documented
    @MockitoSpyBean(types = AuditLogService.class)
    public @interface AuditLogSpy {
    }

    /** 試験の時計の既定の時刻（2026-11-23T10:00:00+09:00）。 */
    public static final Instant DEFAULT_NOW = Instant.parse("2026-11-23T01:00:00Z");

    @Bean
    @Primary
    public MutableTestClock featureEnablementTestClock() {
        return new MutableTestClock(DEFAULT_NOW, ZoneId.of("Asia/Tokyo"));
    }

    @Bean
    public TestConditions featureEnablementTestConditions() {
        return new TestConditions();
    }

    /** 試験が成否を決める条件（context を共有するため、使う試験は前後に {@link #reset} する）。 */
    public static final class TestConditions implements FeatureConditionEvaluator {

        private final Map<Feature, FeatureConditionCheck> checks = new ConcurrentHashMap<>();

        /** 条件を成り立たなくする。 */
        public void fail(Feature feature, String code) {
            checks.put(feature, FeatureConditionCheck.unsatisfied(code, FeatureConditionCheck.Category.AUTO));
        }

        /** 成り立たなくした条件を元に戻す（条件を足さない）。 */
        public void restore(Feature feature) {
            checks.remove(feature);
        }

        public void reset() {
            checks.clear();
        }

        @Override
        public Set<Feature> features() {
            return EnumSet.of(Feature.NF03, Feature.NF04, Feature.NF10);
        }

        @Override
        public List<FeatureConditionCheck> evaluate(Feature feature, FeatureEvaluationContext context) {
            FeatureConditionCheck check = checks.get(feature);
            return check == null ? List.of() : List.of(check);
        }
    }

    /** 進められる時計（context の全ての bean が同じ時計を見る）。 */
    public static final class MutableTestClock extends Clock {

        private final AtomicReference<Instant> instant;
        private final ZoneId zone;

        public MutableTestClock(Instant instant, ZoneId zone) {
            this(new AtomicReference<>(instant), zone);
        }

        private MutableTestClock(AtomicReference<Instant> instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        public void set(Instant value) {
            instant.set(value);
        }

        public void advance(Duration duration) {
            instant.updateAndGet(current -> current.plus(duration));
        }

        public void reset() {
            instant.set(DEFAULT_NOW);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId other) {
            return new MutableTestClock(instant, other);
        }

        @Override
        public Instant instant() {
            return instant.get();
        }
    }
}
