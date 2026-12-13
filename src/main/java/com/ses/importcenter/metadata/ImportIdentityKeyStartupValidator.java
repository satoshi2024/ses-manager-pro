package com.ses.importcenter.metadata;

import com.ses.config.feature.Feature;
import com.ses.config.feature.FeatureSwitches;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 本番起動時のNF-06取込の識別用の鍵（{@code import-center.identity-crypto.*}）の確認（#381）。起動は止めない
 * （行参照鍵 {@link ImportRowReferenceKeyStartupValidator} と同じ扱い）。
 *
 * <p>同じ判定（{@link ImportIdentityKeyProvider#configurationProblems()}）を profile に依らない評価器
 * {@code ImportCenterEnablementConditions} が使い、鍵が使えなければ NF-06 を開けない・開いていれば起動時・
 * 定期の評価で自動閉鎖する。鍵は起動時に読むため、差替えは配備の設定の変更と再起動で行う
 * （deploy-runbook §1.0）。messageには不足の固定コードだけを出し、鍵・版の値は出さない。</p>
 */
@Component
@Profile("prod")
public class ImportIdentityKeyStartupValidator {
    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(ImportIdentityKeyStartupValidator.class);

    private final ImportIdentityKeyProvider identityKeys;
    private final ObjectProvider<FeatureSwitches> featureSwitches;

    public ImportIdentityKeyStartupValidator(ImportIdentityKeyProvider identityKeys,
                                             ObjectProvider<FeatureSwitches> featureSwitches) {
        this.identityKeys = identityKeys;
        this.featureSwitches = featureSwitches;
    }

    @PostConstruct
    void validate() {
        FeatureSwitches switches = featureSwitches == null ? null : featureSwitches.getIfAvailable();
        boolean enabled = switches != null && switches.isEnabled(Feature.NF06);
        List<String> problems = identityKeys.configurationProblems();
        if (problems == null || problems.isEmpty()) {
            log.info("[取込] NF-06取込の識別用の鍵を確認しました: nf06Enabled={}", enabled);
            return;
        }
        if (!enabled) {
            log.warn("[取込] NF-06取込の識別用の鍵（import-center.identity-crypto.*）が使えません"
                    + "（NF-06は閉じているため取込元の登録はできません。deploy-runbook §1.0）: problems={}",
                    String.join(",", problems));
            return;
        }
        log.warn("[取込] NF-06取込の識別用の鍵（import-center.identity-crypto.*）が使えないため、"
                + "起動時の評価でNF-06を閉じます（起動は止めません。deploy-runbook §1.0）: problems={}",
                String.join(",", problems));
    }
}
