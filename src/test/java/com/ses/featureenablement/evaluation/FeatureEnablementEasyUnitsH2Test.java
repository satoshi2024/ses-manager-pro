package com.ses.featureenablement.evaluation;

import com.ses.featureenablement.service.FeatureEnablementOpenPreviewService;
import com.ses.featureenablement.FeatureEnablementOpening;
import com.ses.config.feature.Feature;
import com.ses.config.feature.FeatureSwitchProperties;
import com.ses.config.feature.FeatureSwitches;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.service.FeatureEnablementActor;
import com.ses.featureenablement.service.FeatureEnablementService;
import com.ses.featureenablement.state.DatabaseFeatureEnablementStateSource;
import com.ses.featureenablement.state.FeatureEnablementOverlay;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FE-A11（feature-enablement-console design §3.1・§8.1、FE-RQ-001・006）: 段階 A で最初に DB の開放状態へ移した容易な7件を、
 * 本番の目録（{@link FeatureEnablementCatalog#standard()}）と DB の源で開閉し、filter（遮断する入口）・menu・scheduler の入口判定・
 * 子の gate（親が閉なら子も閉）・画面の表示制御の識別子が、同じ開閉を設定値で与えた property の源と同じ応答になることを確かめる。
 * 段階 E の後は残りの開放単位（NF01 二者確認・NF05・NF06・NF07）も DB の源では DB の開放状態だけで決まる。開閉の DB の行は試験の
 * transaction の中で入れ、rollback で消す。
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@Transactional
class FeatureEnablementEasyUnitsH2Test {

    private static final LocalDate SIGNED = LocalDate.of(2026, 11, 1);
    private static final LocalDate EXPIRES = LocalDate.of(2027, 10, 1);
    private static final Set<Feature> EASY_UNITS = Collections.unmodifiableSet(EnumSet.of(
            Feature.NF01, Feature.NF02, Feature.NF02_CUSTOMER_PORTAL, Feature.NF03, Feature.NF03_CERTIFICATION_PII,
            Feature.NF04, Feature.NF10));

    @Autowired
    private FeatureEnablementService service;
    @Autowired
    private FeatureEnablementOpenPreviewService previews;
    @Autowired
    private FeatureEnablementSnapshotHolder holder;
    @Autowired
    private FeatureEnablementOverlay overlay;
    @Autowired
    private FeatureEnablementProperties properties;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private FeatureEnablementTestConfiguration.MutableTestClock clock;

    private FeatureEnablementH2Fixture fixture;
    private FeatureEnablementActor requester;
    private FeatureSwitches database;

    @BeforeEach
    void setUp() {
        clock.reset();
        fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
        requester = fixture.admin();
        // NF04 だけが、署名の基盤の試験用の目録で署名を要する（本番の目録の容易な7件はどれも署名を要しない。ENT-FE-C1）
        fixture.confirmedSignOffs(Feature.NF04, SIGNED, EXPIRES);
        database = new FeatureSwitches(new DatabaseFeatureEnablementStateSource(holder, overlay, properties, clock));
    }

    @AfterTransaction
    void restoreSharedState() {
        for (Feature feature : Feature.values()) {
            overlay.open(feature, FeatureEnablementOverlay.AUTO_CLOSE_PENDING);
        }
        holder.reload();
    }

    @Test
    void 何も開いていなければ全13件が閉じpropertyの源の全閉と同じ応答になる() {
        holder.reload();

        assertSameAsProperty(EnumSet.noneOf(Feature.class));
        for (Feature feature : Feature.values()) {
            assertThat(database.isEnabled(feature)).as(feature.name()).isFalse();
        }
    }

    @Test
    void 親が閉なら開いた子も閉で親を開くと子も開きpropertyの源と同じ応答になる() {
        open(Feature.NF01);
        open(Feature.NF03);
        open(Feature.NF04);
        open(Feature.NF10);
        fixture.openDirectly(Feature.NF02_CUSTOMER_PORTAL, requester);
        holder.reload();

        assertSameAsProperty(EnumSet.of(Feature.NF01, Feature.NF03, Feature.NF04, Feature.NF10,
                Feature.NF02_CUSTOMER_PORTAL));
        assertThat(database.isEnabled(Feature.NF02_CUSTOMER_PORTAL)).as("親 NF02 が閉なら子も閉").isFalse();
        assertThat(database.isEnabled(Feature.NF03_CERTIFICATION_PII)).isFalse();

        fixture.openDirectly(Feature.NF02, requester);
        fixture.openDirectly(Feature.NF03_CERTIFICATION_PII, requester);
        holder.reload();

        assertSameAsProperty(EnumSet.copyOf(EASY_UNITS));
        for (Feature feature : EASY_UNITS) {
            assertThat(database.isEnabled(feature)).as(feature.name()).isTrue();
        }
    }

    @Test
    void 親を閉じると子も自動閉鎖しpropertyの源で両方を閉じた時と同じ応答になる() {
        fixture.openDirectly(Feature.NF02, requester);
        fixture.openDirectly(Feature.NF02_CUSTOMER_PORTAL, requester);
        fixture.openDirectly(Feature.NF03, requester);
        fixture.openDirectly(Feature.NF03_CERTIFICATION_PII, requester);
        holder.reload();
        assertThat(database.isEnabled(Feature.NF02_CUSTOMER_PORTAL)).isTrue();

        service.close(Feature.NF02, fixture.stateVersion(Feature.NF02), "MANUAL_VERIFICATION", null, requester);
        service.close(Feature.NF03, fixture.stateVersion(Feature.NF03), "MANUAL_VERIFICATION", null, requester);
        FeatureEnablementH2Fixture.runAfterCommit();
        holder.reload();

        assertThat(fixture.state(Feature.NF02_CUSTOMER_PORTAL)).isEqualTo("AUTO_CLOSED");
        assertThat(fixture.closedReason(Feature.NF02_CUSTOMER_PORTAL)).isEqualTo("PARENT_CLOSED");
        assertThat(fixture.state(Feature.NF03_CERTIFICATION_PII)).isEqualTo("AUTO_CLOSED");
        assertSameAsProperty(EnumSet.noneOf(Feature.class));
    }

    /**
     * DB の源の応答が、{@code opened} だけを開いた設定値の property の源と同じであることを、実効値・遮断する入口・menu・scheduler の
     * 入口判定・表示制御の識別子で比べる。
     */
    private void assertSameAsProperty(Set<Feature> opened) {
        FeatureSwitchProperties expectedProperties = new FeatureSwitchProperties();
        for (Feature feature : Feature.values()) {
            expectedProperties.toggle(feature).setEnabled(opened.contains(feature));
        }
        FeatureSwitches expected = new FeatureSwitches(expectedProperties);
        List<String> menuKeys = new ArrayList<>();
        for (Feature feature : Feature.values()) {
            assertThat(database.isEnabled(feature)).as("実効値 %s", feature.name()).isEqualTo(expected.isEnabled(feature));
            assertThat(FeatureSwitches.allows(database, feature)).as("scheduler の入口 %s", feature.name())
                    .isEqualTo(FeatureSwitches.allows(expected, feature));
            List<String> paths = new ArrayList<>(feature.pagePrefixes());
            paths.addAll(feature.apiPrefixes());
            paths.addAll(feature.exactPaths());
            for (String path : paths) {
                for (String candidate : List.of(path, path + "/x")) {
                    assertThat(database.blockingFeature(candidate)).as("filter %s", candidate)
                            .isEqualTo(expected.blockingFeature(candidate));
                }
            }
            menuKeys.addAll(feature.menuKeys());
        }
        menuKeys.add("dashboard");
        assertThat(database.visibleMenuKeys(menuKeys)).as("menu").isEqualTo(expected.visibleMenuKeys(menuKeys));
        assertThat(database.disabledKeys()).as("画面の表示制御").isEqualTo(expected.disabledKeys());
    }

    private void open(Feature feature) {
        FeatureEnablementOpening.open(previews, service, feature, requester);
        FeatureEnablementH2Fixture.runAfterCommit();
        holder.reload();
    }
}
