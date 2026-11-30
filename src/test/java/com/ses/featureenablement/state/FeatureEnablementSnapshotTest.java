package com.ses.featureenablement.state;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementTestSnapshots;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FE-A04（design §3.2）: snapshot の既定（行の無い開放単位は CLOSED）、最後に読めた時刻の更新、設定の未設定、空の snapshot（全て閉）。
 */
class FeatureEnablementSnapshotTest {

    private static final Instant NOW = Instant.parse("2026-11-23T01:00:00Z");

    @Test
    void 行の無い開放単位はCLOSED() {
        FeatureEnablementSnapshot snapshot = FeatureEnablementTestSnapshots.builder(NOW).build();

        FeatureEnablementSnapshot.UnitView unit = snapshot.unit(Feature.NF04);
        assertThat(unit.state()).isEqualTo(EnablementState.CLOSED);
        assertThat(unit.restartPending()).isFalse();
        assertThat(snapshot.setting(FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE)).isEmpty();
    }

    @Test
    void 最後に読めた時刻だけを更新した写しと空のsnapshot() {
        FeatureEnablementSnapshot snapshot = FeatureEnablementTestSnapshots.builder(NOW).generation(5).open(Feature.NF04)
                .build();
        FeatureEnablementSnapshot touched = snapshot.verifiedAt(NOW.plusSeconds(30));

        assertThat(touched.generation()).isEqualTo(5);
        assertThat(touched.loadedAt()).isEqualTo(NOW);
        assertThat(touched.verifiedAt()).isEqualTo(NOW.plusSeconds(30));
        assertThat(touched.unit(Feature.NF04).state()).isEqualTo(EnablementState.OPEN);

        FeatureEnablementSnapshot empty = FeatureEnablementSnapshot.empty(NOW, true);
        assertThat(empty.units()).isEmpty();
        assertThat(empty.verifiedAt()).isEqualTo(Instant.EPOCH);
        assertThat(empty.generation()).isNegative();
    }
}
