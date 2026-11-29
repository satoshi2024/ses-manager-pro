package com.ses.featureenablement.condition;

import java.util.List;
import java.util.Objects;

/**
 * 開く前の確認画面に出す、条件ではない今の状態の1件（ENT-FE-C3。例: 個人情報の管理者の人数、登録済みの保存期間の規則の件数）。操作の指紋に
 * 含めない（開く判断の材料で、開けるかどうかは条件が決める）。氏名・秘密値を入れない。
 *
 * @param key  文言の key の末尾（{@code featureEnablement.information.<key>}）
 * @param args 文言の引数
 */
public record FeatureOpeningInformation(String key, List<String> args) {

    public FeatureOpeningInformation {
        Objects.requireNonNull(key, "key");
        args = args == null ? List.of() : List.copyOf(args);
    }
}
