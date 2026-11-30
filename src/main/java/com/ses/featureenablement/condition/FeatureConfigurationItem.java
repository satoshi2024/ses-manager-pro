package com.ses.featureenablement.condition;

import java.util.List;
import java.util.Objects;

/**
 * 開く前の確認画面に出す、配備の設定の1項目（ENT-FE-C2）。管理者だけの API で返す。秘密値（鍵・password）を入れない。
 *
 * @param key    項目の key（文言 {@code featureEnablement.configItem.<key>}）
 * @param values 値（一覧は要素ごと。無ければ空）
 */
public record FeatureConfigurationItem(String key, List<String> values) {

    public FeatureConfigurationItem {
        Objects.requireNonNull(key, "key");
        values = values == null ? List.of() : List.copyOf(values);
    }
}
