package com.ses.config.feature;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * NF10（定期管理レポート）が ON なのに scheduler が止まっている起動を、WARN 1 行で知らせる
 * （2026-12-17 利用者決定。通常運用では scheduler を有効にする）。
 *
 * <p>起動は止めない。初回起動（Bootstrap）・DB を戻した直後の確認・drain では
 * {@code APP_SCHEDULING_ENABLED=false} が正しい状態であり、その間もこの WARN が出る。
 * scheduler を有効にする順番は {@code deploy-runbook.md} §4（§5.5 → §4.7 の 1〜4 →
 * {@code APP_SCHEDULING_ENABLED=true} で再起動）に従う。
 *
 * <p>scheduler の有効・無効の判定は {@link com.ses.config.SchedulingConfig} の
 * {@code @ConditionalOnProperty(name = "app.scheduling.enabled", havingValue = "true", matchIfMissing = true)}
 * と同じにする: 未設定は有効、{@code true}（大文字小文字を問わない）以外は無効。
 * 真偽値として読めない値で起動を止めないため、boolean へ bind せず文字列で読む。
 */
@Slf4j
@Component
public class Nf10SchedulerDisabledWarning {

    /** 監視の log 検索用の固定コード。 */
    public static final String LOG_CODE = "NF10_SCHEDULER_DISABLED";

    private final FeatureSwitches featureSwitches;
    private final Environment environment;

    public Nf10SchedulerDisabledWarning(FeatureSwitches featureSwitches, Environment environment) {
        this.featureSwitches = featureSwitches;
        this.environment = environment;
    }

    @PostConstruct
    void warnIfSchedulerDisabled() {
        if (featureSwitches.isEnabled(Feature.NF10) && !schedulingEnabled()) {
            log.warn("{}: NF10（定期管理レポート）はONですが scheduler が止まっているため、定期の作成・配布は動きません"
                    + "（APP_SCHEDULING_ENABLED=true で再起動してください。起動は続けます）", LOG_CODE);
        }
    }

    /** {@code SchedulingConfig} と同じ判定。未設定は有効。 */
    boolean schedulingEnabled() {
        String value = environment.getProperty("app.scheduling.enabled");
        return value == null || "true".equalsIgnoreCase(value.trim());
    }
}
