package com.ses.service.impl;

import com.ses.common.constant.StatusConstants;
import com.ses.dto.dashboard.UtilizationForecastDto;
import com.ses.entity.Engineer;
import com.ses.mapper.EngineerMapper;
import com.ses.service.UtilizationForecastService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 稼働率予測の母集団が現在tenantの要員だけに閉じることの回帰テスト（#1407）。
 *
 * <p>管理レポートの確定（{@code MONTHLY_CLOSING}）は
 * {@code EngineerMapper.selectPopulationForTenant} で {@code tenant_id} を絞る一方、
 * 速報が使う本予測は要員取得にtenant絞込みが無く、{@code tenant_id IS NULL} の
 * 見本要員や他tenantの要員まで母数（totalCount / benchCount）に入っていた。
 * 同じ対象月で確定と速報の母数が食い違うため、予測側も同じtenant境界で数える。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class UtilizationForecastTenantIsolationIntegrationTest {

    private static final String TENANT_A = "tenant-1407-a";
    private static final String TENANT_B = "tenant-1407-b";

    @Autowired
    private UtilizationForecastService forecastService;

    @Autowired
    private EngineerMapper engineerMapper;

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void tenantNullと他tenantの要員は母数に入らない() {
        insertEngineer(TENANT_A);
        insertEngineer(TENANT_A);
        insertEngineer(TENANT_B);
        // 見本要員のような tenant_id IS NULL のlegacy行（#1407で3名混入した形）。
        insertEngineer(null);

        AccountingTenantContextHolder.setTenantId(TENANT_A);
        UtilizationForecastDto forecastA = forecastService.getForecast(YearMonth.of(2026, 10), 1);
        assertEquals(2, forecastA.getMonthlyForecasts().get(0).getTotalCount(),
                "tenant Aの要員だけが母数になること");
        assertEquals(2, forecastA.getMonthlyForecasts().get(0).getBenchCount(),
                "契約の無いtenant Aの要員だけが待機人数になること");
        assertEquals(0, forecastA.getMonthlyForecasts().get(0).getWorkingCount());

        // tenantを切り替えれば母集団も切り替わる（既定tenantへの固定でないこと）。
        AccountingTenantContextHolder.setTenantId(TENANT_B);
        UtilizationForecastDto forecastB = forecastService.getForecast(YearMonth.of(2026, 10), 1);
        assertEquals(1, forecastB.getMonthlyForecasts().get(0).getTotalCount(),
                "tenant Bではtenant Bの要員だけが母数になること");
        assertEquals(1, forecastB.getMonthlyForecasts().get(0).getBenchCount());
    }

    private void insertEngineer(String tenantId) {
        Engineer engineer = Engineer.builder()
                .tenantId(tenantId)
                .fullName("要員1407-" + UUID.randomUUID().toString().substring(0, 8))
                .status(StatusConstants.ENGINEER_BENCH)
                .employmentType("正社員")
                .build();
        engineerMapper.insert(engineer);
    }
}
