package com.ses.privacy.production.exportpackage;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.Objects;

/**
 * 撤去した DSAR の開示 package の削除（production-bridge-phased-plan.md §3.5.2「期限超過・交付記録で PURGED」）。毎時実行する。
 * DSAR の画面と流れは撤去したが、撤去の前に作られた package（本人の情報の副本）を期限を超えて残さないため、この削除だけを残す。
 *
 * <p>{@code purge_after} を過ぎた package と、終了状態（CONFIRMED・BLOCKED・CANCELLED 等）の case に残った package を PURGED にし、
 * 実体を消す（{@link PrivacyExportPackagePurger#purgeDue}）。機能スイッチでは止めない（期限を超えて package を残さない。I-9。
 * {@code FeatureSwitchRouteCoverageTest} の UNGATED_SCHEDULERS）。package が1件も無ければ照会1回で
 * 終わる。test profile は {@code app.scheduling.enabled=false} で定期実行そのものが止まる。
 *
 * <p>破壊的経路 D14（deploy-runbook §4.4・plan §3.4.1）で、NF07 hold の gate には接続しない（対象外）。package は F2 provider が
 * 読んだ値の交付用の副本で原本は別に保存され（D1〜D11 が守る）、package の表は catalog に無く hold の対象ではない。接続すると hold を
 * 使った tenant では UNCLASSIFIED で1件も消せず、設定した最長保存期間を超えて副本を残す（I-9。I-4 も対象外とする）。
 */
public class PrivacyExportPackagePurgeScheduler {

    private final PrivacyExportPackagePurger purger;

    public PrivacyExportPackagePurgeScheduler(PrivacyExportPackagePurger purger) {
        this.purger = Objects.requireNonNull(purger, "purger");
    }

    /**
     * 定期実行の入口。ShedLock の PROXY_METHOD は primitive を返す method を lock できないため {@code void} にする
     * （件数は {@link PrivacyExportPackagePurger#purgeDue} が返す）。
     */
    @Scheduled(cron = "0 15 * * * ?", zone = "Asia/Tokyo")
    @SchedulerLock(name = "privacyDsarPackagePurgeHourly", lockAtLeastFor = "PT1M", lockAtMostFor = "PT30M")
    public void purgeHourly() {
        purger.purgeDue(null);
    }
}
