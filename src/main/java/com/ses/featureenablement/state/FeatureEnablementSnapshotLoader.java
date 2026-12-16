package com.ses.featureenablement.state;

import com.ses.config.feature.Feature;
import com.ses.entity.FeatureEnablementSetting;
import com.ses.entity.FeatureEnablementState;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.mapper.FeatureEnablementGenerationMapper;
import com.ses.mapper.FeatureEnablementSettingMapper;
import com.ses.mapper.FeatureEnablementStateMapper;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

/**
 * DB から snapshot を作る（design §3.2）。照会は世代・開放状態・設定の3回。
 *
 * <p>開く・閉じる・設定の変更等の書込みの transaction も、世代の行を lock した後にこの loader で同じ transaction の中から読み直し、
 * 条件の評価と指紋はその読直しで行う（memory の snapshot を使わない。READ COMMITTED で最新の commit を見る。review P2-3）。
 * 世代の行が無い（最初の書込みの前）は世代 0 として読めたことにする。DB の時刻の列は JVM の既定の時刻帯で書くため（{@code rowTimestamp}）、
 * 同じ時刻帯で {@link Instant} に直す。</p>
 */
@Component
public class FeatureEnablementSnapshotLoader {

    private final FeatureEnablementGenerationMapper generationMapper;
    private final FeatureEnablementStateMapper stateMapper;
    private final FeatureEnablementSettingMapper settingMapper;
    private final FeatureEnablementProperties properties;
    private final Clock clock;

    public FeatureEnablementSnapshotLoader(FeatureEnablementGenerationMapper generationMapper,
                                           FeatureEnablementStateMapper stateMapper,
                                           FeatureEnablementSettingMapper settingMapper,
                                           FeatureEnablementProperties properties,
                                           Clock clock) {
        this.generationMapper = generationMapper;
        this.stateMapper = stateMapper;
        this.settingMapper = settingMapper;
        this.properties = properties;
        this.clock = clock;
    }

    /** 世代だけを読む（poll。行が無ければ 0）。 */
    public long readGeneration(String tenantId) {
        Long generation = generationMapper.selectGeneration(tenantId);
        return generation == null ? 0L : generation;
    }

    /** snapshot を読む（照会の失敗は例外のまま返す。呼出し側が fail-closed にする）。 */
    public FeatureEnablementSnapshot load(String tenantId) {
        Instant now = clock.instant();
        long generation = readGeneration(tenantId);

        Map<String, String> settings = new HashMap<>();
        for (FeatureEnablementSetting setting : settingMapper.selectByTenant(tenantId)) {
            if (setting.getSettingValue() != null && !setting.getSettingValue().isBlank()) {
                settings.put(setting.getSettingKey(), setting.getSettingValue());
            }
        }

        Map<Feature, FeatureEnablementSnapshot.UnitView> units = new EnumMap<>(Feature.class);
        for (FeatureEnablementState row : stateMapper.selectByTenant(tenantId)) {
            Feature feature = featureOrNull(row.getFeatureKey());
            if (feature == null) {
                // 撤去した機能（NF05・NF06）の行は表に残すが、snapshot には載せない（読めない行で全体を閉じない）
                continue;
            }
            units.put(feature, new FeatureEnablementSnapshot.UnitView(EnablementState.of(row.getState()),
                    row.getVersion() == null ? 0 : row.getVersion(),
                    toInstant(row.getUnverifiableSince()), row.getClosedReason(), row.getConfigFingerprintFormat(),
                    row.getConfigFingerprint()));
        }
        return new FeatureEnablementSnapshot(generation, now, now, properties == null || properties.isAllowed(), units,
                settings);
    }

    private static Feature featureOrNull(String key) {
        try {
            return key == null ? null : Feature.valueOf(key.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.atZone(ZoneId.systemDefault()).toInstant();
    }
}
