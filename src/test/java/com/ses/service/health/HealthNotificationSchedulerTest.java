package com.ses.service.health;

import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTenantInventoryProperties;
import com.ses.service.accounting.AccountingTimezoneResolver;
import com.ses.service.scheduler.TenantAwareBatchRunner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #1469: 健康管理の日次通知はtenant context未設定で呼ばれ、通知送信が
 * TENANT_CONTEXT_REQUIREDで全件失敗していた。schedulerがinventoryの
 * tenantごとにcontextを設定して呼ぶことを固定する。
 */
@com.ses.test.DisableDefaultTenantTestContext
class HealthNotificationSchedulerTest {

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void tenantごとにcontextを設定して通知判定を呼ぶ() {
        HealthServiceImpl healthService = mock(HealthServiceImpl.class);
        List<String> seenTenants = new ArrayList<>();
        doAnswer(invocation -> {
            seenTenants.add(AccountingTenantContextHolder.getExplicitTenantId());
            return 1;
        }).when(healthService).dispatchNotifications();
        HealthNotificationScheduler scheduler =
                new HealthNotificationScheduler(healthService, runner("tenant-a", "tenant-b"));

        scheduler.dispatchToday();

        assertEquals(List.of("tenant-a", "tenant-b"), seenTenants);
        assertNull(AccountingTenantContextHolder.getExplicitTenantId());
    }

    @Test
    void 一つのtenantの失敗で残りのtenantを止めない() {
        HealthServiceImpl healthService = mock(HealthServiceImpl.class);
        List<String> seenTenants = new ArrayList<>();
        doAnswer(invocation -> {
            String tenant = AccountingTenantContextHolder.getExplicitTenantId();
            seenTenants.add(tenant);
            if ("tenant-a".equals(tenant)) {
                throw new IllegalStateException("temporary");
            }
            return 1;
        }).when(healthService).dispatchNotifications();
        HealthNotificationScheduler scheduler =
                new HealthNotificationScheduler(healthService, runner("tenant-a", "tenant-b"));

        assertThrows(IllegalStateException.class, scheduler::dispatchToday);

        assertEquals(List.of("tenant-a", "tenant-b"), seenTenants);
        assertNull(AccountingTenantContextHolder.getExplicitTenantId());
    }

    private static TenantAwareBatchRunner runner(String... tenants) {
        AccountingTenantInventoryProperties inventory = new AccountingTenantInventoryProperties();
        inventory.setIds(new LinkedHashSet<>(List.of(tenants)));
        AccountingTimezoneResolver timezoneResolver = mock(AccountingTimezoneResolver.class);
        when(timezoneResolver.resolve(any())).thenReturn(ZoneId.of("Asia/Tokyo"));
        return new TenantAwareBatchRunner(inventory, timezoneResolver);
    }
}
