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

    /**
     * tenantごとの処理結果を合計する。inventory空はrequireNormalizedIds()で停止する。
     * 1 tenantの失敗で残りのtenantを止めない（#1008同型）: 全tenantを処理したうえで
     * 最初の例外を呼出元へ伝播し、失敗自体は握り潰さない。
     */
    public int runAndSum(ToIntFunction<String> task) {
        int total = 0;
        RuntimeException firstFailure = null;
        for (String tenantId : tenantInventory.requireNormalizedIds()) {
            try {
                ZoneId zone = timezoneResolver.resolve(tenantId);
                total += AccountingTenantContextHolder.runWithTenant(tenantId, zone,
                        () -> task.applyAsInt(tenantId));
            } catch (RuntimeException e) {
                log.error("tenant batch failed (continuing with remaining tenants): tenantId={}",
                        tenantId, e);
                firstFailure = accumulate(firstFailure, e);
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
        return total;
    }

    /** tenantごとに処理する。1 tenantの失敗で残りを止めず、全件後に最初の例外を伝播する。 */
    public void run(Consumer<String> task) {
        RuntimeException firstFailure = null;
        for (String tenantId : tenantInventory.requireNormalizedIds()) {
            try {
                ZoneId zone = timezoneResolver.resolve(tenantId);
                AccountingTenantContextHolder.runWithTenant(tenantId, zone,
                        () -> task.accept(tenantId));
            } catch (RuntimeException e) {
                log.error("tenant batch failed (continuing with remaining tenants): tenantId={}",
                        tenantId, e);
                firstFailure = accumulate(firstFailure, e);
            }
        }
        if (firstFailure != null) {
            throw firstFailure;
        }
    }

    private static RuntimeException accumulate(RuntimeException first, RuntimeException next) {
        if (first == null) {
            return next;
        }
        first.addSuppressed(next);
        return first;
    }
}
