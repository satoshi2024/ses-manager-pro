package com.ses.featureenablement.service;

import com.ses.config.feature.Feature;

/**
 * 機能の開放の操作（開く・閉じる・自動閉鎖。feature-enablement-console requirements §2 の D-11）。開くのも閉じるのも管理者1名で行う。
 * 全ての書込みは世代の行を最初に lock し、同じ transaction の中で読み直した状態で条件を評価する（READ COMMITTED）。
 */
public interface FeatureEnablementService {

    /**
     * 開く（管理者1名）。版と操作の指紋が画面の「内容の確認」の時と同じで、条件が全て成り立つ時だけ開く。違えば
     * {@code CONTENT_CHANGED}、成り立たなければ {@code CONDITIONS_UNSATISFIED} を返す。
     */
    FeatureEnablementOpenResult open(Feature feature, FeatureEnablementOpenCommand command, FeatureEnablementActor actor);

    /**
     * 閉じる（管理者1名。理由の code が必須。子を AUTO_CLOSED(PARENT_CLOSED) にし、全ての管理者へ通知）。
     *
     * @param expectedVersion 画面が見せた開放状態の版
     * @param reason          理由の区分の code（{@code MANUAL_*}）
     * @param note            自由記述の理由（任意。500文字以内。履歴と監査に残す。個人名・連絡先を書かない）
     */
    void close(Feature feature, int expectedVersion, String reason, String note, FeatureEnablementActor actor);

    /**
     * system が自動閉鎖する（起動時・定期の評価。開いていなければ何もしない）。
     *
     * @param startup 起動時の評価か（監査の経路の区別）
     * @return 閉じたか（既に閉じていれば false）
     */
    boolean autoClose(Feature feature, String reasonCode, boolean startup);
}
