package com.ses.featureenablement;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.BundleKind;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.catalog.SignOffKind;
import com.ses.featureenablement.catalog.SignOffKindClass;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 機能の開放の H2 試験の共通の構成（同じ構成の試験 class は1つの context を共有する）。
 *
 * <ul>
 *   <li>目録: 本番の目録に、署名の基盤の試験用の種別（NF04 が要する5種。本番の目録の NF04 は署名を要しない。ENT-FE-C1）と、組の流れの
 *       試験用の組の種類 {@link #TEST_BUNDLE}（member {@code NF04_BUNDLE_A}・{@code NF04_BUNDLE_B}、NF04 が要する）を足した写し。署名の
 *       基盤を消す時に一緒に消す。</li>
 *   <li>時計: 進められる時計（{@link MutableTestClock}。試験の前に {@link MutableTestClock#reset} する）。</li>
 *   <li>監査: {@code AuditLogService} の spy（監査の失敗の試験が stub する）。</li>
 * </ul>
 */
@TestConfiguration
public class FeatureEnablementTestConfiguration {

    /** 監査の失敗で遷移ごと rollback することを確かめる試験が stub する（既定は実物へ委ねる。試験ごとに reset される）。 */
    @org.springframework.boot.test.mock.mockito.SpyBean
    private com.ses.service.AuditLogService auditLogService;

    /** 試験用の組の種類（FE-A12）。 */
    public static final String TEST_BUNDLE = "TEST_BUNDLE";
    public static final String TEST_BUNDLE_A = "NF04_BUNDLE_A";
    public static final String TEST_BUNDLE_B = "NF04_BUNDLE_B";
    /** 試験の時計の既定の時刻（2026-11-23T10:00:00+09:00）。 */
    public static final Instant DEFAULT_NOW = Instant.parse("2026-11-23T01:00:00Z");

    @Bean
    @Primary
    public FeatureEnablementCatalog featureEnablementTestCatalog() {
        return testCatalog();
    }

    @Bean
    @Primary
    public MutableTestClock featureEnablementTestClock() {
        return new MutableTestClock(DEFAULT_NOW, ZoneId.of("Asia/Tokyo"));
    }

    /** 試験の目録（Spring 管理外の試験でも使う）。 */
    public static FeatureEnablementCatalog testCatalog() {
        return testCatalog(false);
    }

    /** 試験の目録（{@code bundleCheckRequired} は試験用の組の種類が整合の検査を要するか。review rb-fe-a1 P3-3）。 */
    public static FeatureEnablementCatalog testCatalog(boolean bundleCheckRequired) {
        BundleKind bundle = new BundleKind(TEST_BUNDLE, List.of(TEST_BUNDLE_A, TEST_BUNDLE_B), List.of(), false,
                bundleCheckRequired);
        return FeatureEnablementCatalog.standard()
                .withBundle(bundle, List.of(decision("NF04_BUSINESS_OWNER", "BUSINESS_OWNER"), evidence("NF04_SRE", "SRE"),
                        evidence("NF04_PRIVACY", "PRIVACY"), decision("NF04_SECURITY", "SECURITY", "BUSINESS_OWNER"),
                        evidence("NF04_DEVICE_ACCEPTANCE", "ACCEPTANCE_OWNER"),
                        new SignOffKind(TEST_BUNDLE_A, SignOffKindClass.DECISION, List.of("BUSINESS_OWNER"),
                                SignOffKind.ReferenceRule.GENERIC, List.of(), TEST_BUNDLE, false),
                        new SignOffKind(TEST_BUNDLE_B, SignOffKindClass.EVIDENCE, List.of("SRE"),
                                SignOffKind.ReferenceRule.GENERIC, List.of(), TEST_BUNDLE, false)), Feature.NF04)
                // 参照と構造化された値の規則の試験用（どの開放単位も要しない種別）
                .withBundle(bundle, List.of(new SignOffKind("NF01_DUAL_PRIVACY", SignOffKindClass.DECISION,
                                List.of("PRIVACY_OWNER"), SignOffKind.ReferenceRule.NF01_DUAL_PRIVACY, List.of(), null, false),
                        new SignOffKind("NF02_PORTAL_VISIBLE_SINCE_DECISION", SignOffKindClass.DECISION,
                                List.of("CS_OWNER"), SignOffKind.ReferenceRule.GENERIC, List.of("visibleSince"), null,
                                false)), null);
    }

    /** 開放単位が決定の類の種別を1つ要する目録（署名の期間・欠落の判定の試験用）。 */
    public static FeatureEnablementCatalog catalogRequiring(Feature feature, String... kinds) {
        List<SignOffKind> definitions = new java.util.ArrayList<>();
        for (String kind : kinds) {
            definitions.add(decision(kind, "BUSINESS_OWNER"));
        }
        return FeatureEnablementCatalog.standard().withBundle(new BundleKind(TEST_BUNDLE, List.of(), List.of(), false, false),
                definitions, feature);
    }

    private static SignOffKind decision(String code, String... roles) {
        return new SignOffKind(code, SignOffKindClass.DECISION, List.of(roles), SignOffKind.ReferenceRule.GENERIC, List.of(),
                null, false);
    }

    private static SignOffKind evidence(String code, String... roles) {
        return new SignOffKind(code, SignOffKindClass.EVIDENCE, List.of(roles), SignOffKind.ReferenceRule.GENERIC, List.of(),
                null, false);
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
