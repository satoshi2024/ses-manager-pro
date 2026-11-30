package com.ses.featureenablement.catalog;

import com.ses.config.feature.Feature;

import java.util.Objects;

/**
 * 副入口（開放単位の下で、別の条件で要求ごとに開閉する入口。requirements §3・§6.11。NF07 保持・保全の hold 開始・REL・REG）。
 * DB の開放状態と署名を持たず、入口の技術の条件（Journal・trust・verifier・設定）が戻れば自動で開く（D-4 の例外。J-03。利用者が確認した
 * 例外: REL・REG・HOLD_START）。条件は各機能が {@code SubgateMonitor.Condition} と入口の gate で同じものを判定する。
 *
 * @param code 副入口の code
 * @param unit 属する開放単位
 */
public record Subgate(String code, Feature unit) {

    public Subgate {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(unit, "unit");
    }
}
