package com.ses.testsupport;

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
import java.util.concurrent.atomic.AtomicReference;

/**
 * prod の profile の結合試験の共通の構成（同じ構成の試験 class は1つの context を共有する）。
 *
 * <ul>
 *   <li>時計: 進められる時計（{@link MutableTestClock}。試験の前に {@link MutableTestClock#reset} する）。</li>
 *   <li>監査: {@code AuditLogService} の spy。この構成を {@code @Import} する試験 class は {@link AuditLogSpy} も付ける。</li>
 * </ul>
 *
 * <p>画面「機能の開放」の撤去の時に、その試験の構成から時計と監査の spy だけを移した。</p>
 */
@TestConfiguration
public class ProductionTestClockConfiguration {

    /**
     * この構成を {@code @Import} する試験 class に付け、{@code AuditLogService} を spy にする（既定は実物へ委ねる）。
     *
     * <p>Spring Boot 4 の {@link MockitoSpyBean} は試験 class とその型の階層だけを見て、{@code @TestConfiguration} の field では
     * 効かないため、試験 class に付ける合成の注釈にする。</p>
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
    public MutableTestClock productionTestClock() {
        return new MutableTestClock(DEFAULT_NOW, ZoneId.of("Asia/Tokyo"));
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
