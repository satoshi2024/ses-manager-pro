package com.ses.service.scheduler;

import com.ses.service.compliance.ComplianceRuleEngine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * コンプライアンスruleの夜間実行（#1222）。
 * 以前は管理者が /compliance の「ルール再実行」を押した時だけ指摘が作られていたため、
 * 抵触日を消して保存しても翌朝の期限通知（06:30）までに指摘が無かった。
 * 夜間に1回、全active契約へruleを実行してfindingを同期する。
 * 期限・抵触日の通知そのものは {@link ComplianceDeadlineScheduler}（06:30）が担う。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ComplianceRuleScheduler {

    private final ComplianceRuleEngine complianceRuleEngine;
    private final TenantAwareBatchRunner tenantAwareBatchRunner;

    @Scheduled(cron = "0 0 2 * * *")
    @SchedulerLock(name = "complianceRuleNightlyRun", lockAtLeastFor = "PT1M", lockAtMostFor = "PT1H")
    public void runRulesNightly() {
        tenantAwareBatchRunner.runContinuingOnFailure(tenant -> {
            ComplianceRuleEngine.RunResult result = complianceRuleEngine.runActiveContracts();
            log.info("[compliance rule] 夜間実行完了 tenant={} contracts={} opened={} resolved={} kept={}",
                    tenant, result.contractsEvaluated(), result.opened(), result.resolved(), result.kept());
        });
    }
}
