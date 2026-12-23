package com.ses.service.scheduler;

import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTenantInventoryProperties;
import com.ses.service.accounting.AccountingTimezoneResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/**
 * inventoryに明示されたtenantごとにbatchを実行する共通runner。
 * HTTP sessionや親threadのThreadLocalを参照せず、各tenantをrunWithTenantで囲む。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TenantAwareBatchRunner {

    private final AccountingTenantInventoryProperties tenantInventory;
    private final AccountingTimezoneResolver timezoneResolver;

    /** tenantごとの処理結果を合計する。inventory空はrequireNormalizedIds()で停止する。 */
    public int runAndSum(ToIntFunction<String> task) {
        int total = 0;
        for (String tenantId : tenantInventory.requireNormalizedIds()) {
            ZoneId zone = timezoneResolver.resolve(tenantId);
            total += AccountingTenantContextHolder.runWithTenant(tenantId, zone,
                    () -> task.applyAsInt(tenantId));
        }
        return total;
    }

    /**
     * tenantごとに処理する。例外は握り潰さず、残りのtenantへ進まずに呼出元へ伝播する。
     * 全tenantの結果が揃うことを前提にする処理（孤児ファイルの清掃など）があるため、既定はこの動きにする。
     */
    public void run(Consumer<String> task) {
        for (String tenantId : tenantInventory.requireNormalizedIds()) {
            ZoneId zone = timezoneResolver.resolve(tenantId);
            AccountingTenantContextHolder.runWithTenant(tenantId, zone,
                    () -> task.accept(tenantId));
        }
    }

    /**
     * tenantごとに独立した処理を、1 tenantの失敗で残りのtenantを止めずに行う（#1008）。
     * 全tenantを処理したうえで最初の例外を呼出元へ伝播し、失敗自体は握り潰さない。
     */
    public void runContinuingOnFailure(Consumer<String> task) {
        RuntimeException firstFailure = null;
        for (String tenantId : tenantInventory.requireNormalizedIds()) {
            try {
                ZoneId zone = timezoneResolver.resolve(tenantId);
                AccountingTenantContextHolder.runWithTenant(tenantId, zone,
                        () -> task.accept(tenantId));
            } catch (RuntimeException e) {
                log.error("tenantの処理に失敗しました（残りのtenantは続けます）: tenantId={}", tenantId, e);
                if (firstFailure == null) {
                    firstFailure = e;
                } else if (firstFailure != e) {
                    firstFailure.addSuppressed(e);
                }
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
    }
}
