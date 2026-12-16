package com.ses.featureenablement.evaluation;

import com.ses.featureenablement.state.FeatureEnablementSnapshot;

import java.time.LocalDate;

/**
 * 日の始まりの処理の拡張点（feature-enablement-console design §7.5）。
 *
 * <p>例外は日の始まりの他の処理を止めない（呼ぶ側が log に出して続ける）。本人請求（DSAR）の期限の通知をここへ足す予定だったが、
 * DSAR は V222 で撤去した。</p>
 */
public interface FeatureEnablementDayStartHook {

    /**
     * 日の始まりの評価の後に呼ぶ。
     *
     * @param snapshot 評価の後の snapshot
     * @param today    JST の業務日
     */
    void onBusinessDayStart(FeatureEnablementSnapshot snapshot, LocalDate today);
}
