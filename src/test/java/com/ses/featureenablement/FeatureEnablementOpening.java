package com.ses.featureenablement;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.service.FeatureEnablementActor;
import com.ses.featureenablement.service.FeatureEnablementOpenCommand;
import com.ses.featureenablement.service.FeatureEnablementOpenPreviewService;
import com.ses.featureenablement.service.FeatureEnablementOpenResult;
import com.ses.featureenablement.service.FeatureEnablementService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 試験で開く操作（画面と同じ順序: 内容の確認 → 理由と確認の印を付けて実行。ENT-FE-C1）。
 */
public final class FeatureEnablementOpening {

    public static final String REASON = "試験のため";

    private FeatureEnablementOpening() {
    }

    /** 内容の確認の応答から、実行の入力を作る。 */
    public static FeatureEnablementOpenCommand command(FeatureEnablementOpenPreviewService.Preview preview) {
        return new FeatureEnablementOpenCommand(preview.version(), preview.operationFingerprint(), REASON, true,
                preview.configurationRequired());
    }

    /** 内容を確かめて開く（結果を返す。条件が成り立たなければ CONDITIONS_UNSATISFIED）。 */
    public static FeatureEnablementOpenResult attempt(FeatureEnablementOpenPreviewService previews,
                                                      FeatureEnablementService service, Feature feature,
                                                      FeatureEnablementActor actor) {
        return service.open(feature, command(previews.preview(feature, actor)), actor);
    }

    /** 内容を確かめて開き、開けたことを確かめる。 */
    public static FeatureEnablementOpenResult open(FeatureEnablementOpenPreviewService previews,
                                                   FeatureEnablementService service, Feature feature,
                                                   FeatureEnablementActor actor) {
        FeatureEnablementOpenResult result = attempt(previews, service, feature, actor);
        assertThat(result.opened()).as("%s: %s", feature.name(), result.failing()).isTrue();
        return result;
    }
}
