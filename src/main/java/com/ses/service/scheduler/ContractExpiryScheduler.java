package com.ses.service.scheduler;

import com.ses.entity.Contract;
import com.ses.mapper.ContractMapper;
import com.ses.service.ContractExpiryService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;

/**
 * 終了日を過ぎた稼動中契約を「終了」へ遷移させ、要員を Bench へ戻す日次バッチ（#1219）。
 *
 * <p>解約契約向けの {@link CancelledContractEngineerStatusScheduler}（0:10）の
 * 通常満了版。終了日の翌日 0:05 に実行し、確定待ちの更新ドラフトがある契約は
 * 除外する（判定の詳細は {@code ContractExpiryServiceImpl}）。
 * 契約ごとに {@link ContractExpiryService#expireIfEnded} の transaction で処理し、
 * 1件の失敗は記録して次へ進む。失敗した契約は候補条件を満たしたままなので
 * 翌日のバッチで再試行される。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ContractExpiryScheduler {

    private final ContractMapper contractMapper;
    private final ContractExpiryService contractExpiryService;
    private final Clock clock;
    private final TenantAwareBatchRunner tenantAwareBatchRunner;

    @Scheduled(cron = "0 5 0 * * *")
    @SchedulerLock(name = "contractExpiryDaily", lockAtLeastFor = "PT1M", lockAtMostFor = "PT30M")
    public void expireEndedContracts() {
        tenantAwareBatchRunner.runContinuingOnFailure(this::expireForTenant);
    }

    /**
     * 1 tenant 分の処理。tenant context設定済みであること。基準日は tenant の
     * 時刻帯から取る（候補選定と再判定で日付をずらさない）。
     *
     * @return 終了へ遷移させた契約数
     */
    public int expireForTenant(String tenantId) {
        LocalDate today = LocalDate.now(clock.withZone(AccountingTenantContextHolder.getZoneId()));
        List<Contract> candidates = contractMapper.selectExpiredActiveForTenant(tenantId, today);
        if (candidates == null || candidates.isEmpty()) {
            return 0;
        }
        int expired = 0;
        for (Contract candidate : candidates) {
            try {
                if (contractExpiryService.expireIfEnded(candidate.getId(), today)) {
                    expired++;
                }
            } catch (RuntimeException e) {
                log.error("契約の自動終了に失敗しました（次の契約へ進みます）: tenantId={} contractId={}",
                        tenantId, candidate.getId(), e);
            }
        }
        if (expired > 0) {
            log.info("終了日を過ぎた契約を{}件自動終了しました: tenantId={}", expired, tenantId);
        }
        return expired;
    }
}
