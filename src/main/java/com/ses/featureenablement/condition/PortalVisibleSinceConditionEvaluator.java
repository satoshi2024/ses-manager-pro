package com.ses.featureenablement.condition;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.service.FeatureEnablementSettingRules;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * NF02 顧客ポータルの問い合わせ（{@link Feature#NF02_CUSTOMER_PORTAL}）の継続の条件: 今の公開範囲の設定
 * （{@value FeatureEnablementCatalog#SETTING_NF02_VISIBLE_SINCE}）が、未設定か、解釈できる日時であること（feature-enablement-console
 * design §5.6・§8.4、FE-RQ-010）。
 *
 * <p>値は画面の変更が形を検査して書くため（{@link FeatureEnablementSettingRules#normalize}）、解釈できない値は DB を直接変えた時だけ生じる。
 * 読む側（{@code PortalServiceRequestVisibilityPolicy}）は解釈できない値を portal 起票だけとして扱う（広く見せない）が、意図と違う値で
 * 開いたままにしないよう、顧客ポータルを閉じる。公開範囲を変える操作は管理者1名で行う（requirements §2 の D-14。以前の「決定の署名の
 * 範囲の内」の検査は D-12 で無くした）。code は固定の文字列で、日時の値を含めない。</p>
 */
@Component
public class PortalVisibleSinceConditionEvaluator implements FeatureConditionEvaluator {

    public static final String CODE_READABLE = "setting.visibleSince.readable";
    public static final String CODE_UNREADABLE = "setting.visibleSince.unreadable";

    @Override
    public Set<Feature> features() {
        return Set.of(Feature.NF02_CUSTOMER_PORTAL);
    }

    @Override
    public List<FeatureConditionCheck> evaluate(Feature feature, FeatureEvaluationContext context) {
        String setting = context.snapshot().setting(FeatureEnablementCatalog.SETTING_NF02_VISIBLE_SINCE).orElse(null);
        return List.of(FeatureEnablementSettingRules.readable(setting)
                ? FeatureConditionCheck.satisfied(CODE_READABLE, FeatureConditionCheck.Category.SETTING, null)
                : FeatureConditionCheck.unsatisfied(CODE_UNREADABLE, FeatureConditionCheck.Category.SETTING, false));
    }
}
