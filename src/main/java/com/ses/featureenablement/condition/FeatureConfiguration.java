package com.ses.featureenablement.condition;

import java.util.List;
import java.util.Objects;

/**
 * 開放単位の配備の設定（ENT-FE-C2b。NF05 だけ）。確認画面に出す内容と、開放状態の行に残す指紋を、同じ1回の読取りから作った組として
 * 持つ（別々に読むと、間に file が替わった時に、見せた内容と残す指紋が食い違う）。内容が空のものは作れない（管理者が空の内容を確かめて
 * 開くことを防ぐ）。
 *
 * @param fingerprint 指紋（開く操作が開放状態の行に残す）
 * @param items       確認画面に出す内容（秘密値を入れない）
 */
public record FeatureConfiguration(FeatureConfigFingerprint fingerprint, List<FeatureConfigurationItem> items) {

    public FeatureConfiguration {
        Objects.requireNonNull(fingerprint, "fingerprint");
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        if (items.isEmpty() || items.stream().allMatch(item -> item.values().isEmpty())) {
            throw new IllegalArgumentException("確かめる内容がありません");
        }
    }
}
