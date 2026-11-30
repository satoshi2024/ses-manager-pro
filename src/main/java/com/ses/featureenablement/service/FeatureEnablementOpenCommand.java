package com.ses.featureenablement.service;

/**
 * 開く操作の入力（ENT-FE-C1）。誤操作の防止: 画面の「内容の確認」で受け取った版と操作の指紋、必須の理由、必須の確認の印。
 *
 * @param expectedVersion      画面が見せた開放状態の版（行が無ければ {@code -1}）
 * @param operationFingerprint 画面が見せた内容の指紋（{@code FeatureOpenFingerprint}）
 * @param reason               開く理由（必須。500 文字以内。個人名・連絡先を書かない）
 * @param acknowledged         内容を確かめた印（必須。true だけ）
 * @param configurationAcknowledged 「この内容で開く」の印（配備の設定の内容を確認画面に出す開放単位＝NF05 だけ必須）
 */
public record FeatureEnablementOpenCommand(int expectedVersion, String operationFingerprint, String reason,
                                           boolean acknowledged, boolean configurationAcknowledged) {

    /** 配備の設定の内容を出さない開放単位の入力。 */
    public FeatureEnablementOpenCommand(int expectedVersion, String operationFingerprint, String reason,
                                        boolean acknowledged) {
        this(expectedVersion, operationFingerprint, reason, acknowledged, false);
    }
}
