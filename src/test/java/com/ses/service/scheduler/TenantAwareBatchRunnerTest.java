package com.ses.service.scheduler;

import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTenantInventoryProperties;
import com.ses.service.accounting.AccountingTimezoneResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1008: runContinuingOnFailure は1 tenantの失敗で残りのtenantを止めず、全tenant処理後に例外を伝播する。
 * run / runAndSum は最初の失敗で止まる（全tenantの結果が揃う前提の処理が使うため）。
 */
class TenantAwareBatchRunnerTest {

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    private TenantAwareBatchRunner runner() {
        AccountingTenantInventoryProperties inventory = new AccountingTenantInventoryProperties();
        inventory.setIds(new LinkedHashSet<>(List.of("tenant-a", "tenant-b", "tenant-c")));
        AccountingTimezoneResolver timezoneResolver = mock(AccountingTimezoneResolver.class);
        when(timezoneResolver.resolve(org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(ZoneId.of("Asia/Tokyo"));
        return new TenantAwareBatchRunner(inventory, timezoneResolver);
    }

    @Test
    void runContinuingOnFailureは失敗tenantの後ろも処理してから例外を伝播する() {
        List<String> processed = new ArrayList<>();

        RuntimeException ex = assertThrows(RuntimeException.class, () -> runner().runContinuingOnFailure(tenantId -> {
            processed.add(tenantId);
            assertEquals(tenantId, AccountingTenantContextHolder.getExplicitTenantId());
            if ("tenant-a".equals(tenantId)) {
                throw new RuntimeException("boom-a");
            }
        }));

        assertEquals(List.of("tenant-a", "tenant-b", "tenant-c"), processed);
        assertEquals("boom-a", ex.getMessage());
    }

    @Test
    void runとrunAndSumは最初の失敗で止まり例外を伝播する() {
        List<String> processed = new ArrayList<>();

        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> runner().runAndSum(tenantId -> {
                    processed.add(tenantId);
                    if ("tenant-b".equals(tenantId)) {
                        throw new RuntimeException("boom-b");
                    }
                    return 1;
                }));

        assertEquals(List.of("tenant-a", "tenant-b"), processed);
        assertEquals("boom-b", ex.getMessage());

        processed.clear();
        assertThrows(RuntimeException.class, () -> runner().run(tenantId -> {
            processed.add(tenantId);
            throw new RuntimeException("boom");
        }));
        assertEquals(List.of("tenant-a"), processed);
    }

    @Test
    void 全tenant成功なら合計を返す() {
        assertEquals(6, runner().runAndSum(tenantId -> 2));
    }
}
