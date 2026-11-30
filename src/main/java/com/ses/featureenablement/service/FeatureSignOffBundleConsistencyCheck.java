package com.ses.featureenablement.service;

import com.ses.entity.FeatureSignOff;

import java.util.Map;

/**
 * 組の種類ごとの整合の検査の拡張点（feature-enablement-console design §2.6.1。組の確認の時に呼ぶ）。
 *
 * <p>今、組を要する開放単位は無く、実装も無い（NF07 の決定の束縛は ENT-FE-C3 で廃止した。土台は C4 で消す）。実装を足す時は、合わなければ
 * {@code BusinessException}（400 {@code error.featureEnablement.bundleInconsistent}）を投げ、組の確認の transaction は何も変えずに
 * 終わる。</p>
 */
public interface FeatureSignOffBundleConsistencyCheck {

    /** 対象の組の種類。 */
    String bundleKind();

    /**
     * 組の全ての member（種別 → 署名の行。引き継ぐ確認済みの署名を含む）の整合を確かめる。
     *
     * @param tenantId 設定の tenant
     * @param members  種別 → 署名の行
     */
    void verify(String tenantId, Map<String, FeatureSignOff> members);
}
