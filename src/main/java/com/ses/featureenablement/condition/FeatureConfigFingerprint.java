package com.ses.featureenablement.condition;

import java.util.Objects;

/**
 * 開放単位の配備の設定の指紋（ENT-FE-C2。NF05 だけ）。開く操作が開放状態の行（{@code config_fingerprint_format}・
 * {@code config_fingerprint}）に残し、以後の評価が今の設定から計算し直した値と照合する。値は SHA-256 で、設定の値は分からない。
 *
 * @param format 正規形の版（64 文字以内）
 * @param value  正規形の SHA-256（小文字 hex 64 桁）
 */
public record FeatureConfigFingerprint(String format, String value) {

    public FeatureConfigFingerprint {
        Objects.requireNonNull(format, "format");
        Objects.requireNonNull(value, "value");
    }
}
