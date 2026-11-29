package com.ses.importcenter.metadata;

import com.ses.config.feature.Feature;
import com.ses.config.feature.FeatureSwitches;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;


/**
 * 本番起動時のNF-06の取込元の許可の名単の確認（Q-5）。起動は止めない（feature-enablement-console design §8.3、requirements §7 の
 * 「機能を閉じる」。FE-B02・ENT-FE-C2）。
 *
 * <p>同じ判定（{@link ImportAdmissionPolicy#evaluate}）を profile に依らない評価器 {@code ImportCenterEnablementConditions} が使い、名単が
 * 有効でなければ NF-06 を開けない・開いていれば起動時・定期の評価で自動閉鎖する。本classは起動の log に評価の結果を出すだけで、名単の
 * 値を出さない。名単は源（{@link ImportAdmissionSettingSource}。prod は画面で管理者が変える設定）から読む。</p>
 */
@Component
@Profile("prod")
public class ImportAdmissionStartupValidator {
    /** 起動時に NF-06 が開いているのに名単が有効でない（起動時の評価で閉じる）ことを示す固定コード（監視のlog検索用）。 */
    public static final String LOG_CODE_STOPPED = "NF06_IMPORT_ADMISSION_STOPPED_AT_STARTUP";
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ImportAdmissionStartupValidator.class);

    private final ImportAdmissionSettingSource source;
    private final ObjectProvider<FeatureSwitches> featureSwitches;

    @Autowired
    public ImportAdmissionStartupValidator(ImportAdmissionSettingSource source,
                                           ObjectProvider<FeatureSwitches> featureSwitches) {
        this.source = java.util.Objects.requireNonNull(source, "source");
        this.featureSwitches = featureSwitches;
    }

    @PostConstruct
    void validate() {
        FeatureSwitches switches = featureSwitches == null ? null : featureSwitches.getIfAvailable();
        boolean enabled = switches != null && switches.isEnabled(Feature.NF06);
        ImportAdmissionPolicy.Evaluation evaluation = source.current();
        if (evaluation.complete()) {
            log.info("[取込] NF-06の取込元の許可の名単を確認しました: nf06Enabled={} sources={} sourceCodeCount={}",
                    enabled, evaluation.snapshot().fingerprintPrefix(), evaluation.snapshot().sourceCodes().size());
            return;
        }
        if (!enabled) {
            if (!evaluation.violations().contains(ImportAdmissionPolicy.VIOLATION_MISSING)) {
                log.warn("[取込] NF-06の取込元の許可の名単が正しくありません（NF-06は閉じているため取込は拒否のまま）: violations={}",
                        String.join(",", evaluation.violations()));
            }
            return;
        }
        log.warn("{}: NF-06の取込元の許可の名単が有効でないため、取込の受付を拒否し、起動時の評価でNF-06を閉じます"
                + "（起動は止めません。画面「機能の開放」の設定で名単を直した後に開き直してください）: violations={}",
                LOG_CODE_STOPPED, String.join(",", evaluation.violations()));
    }
}
