package com.ses.integration;

import com.ses.mapper.AttendanceScopeMapper;
import com.ses.service.MonthlyClosingService;
import com.ses.service.accounting.AccountingReconciliationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.gl.GlLedgerSwitchService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1574 段8（PR #1622 第2回review 高1）: 組織のtenant_idがNULLでも全法人切り替え済みなら
 * freee照合を呼ばずに月次締めできることの実Mapper回帰テスト。
 *
 * <p>m_organization_unit.tenant_idはnullable BIGINTの将来列で常時NULLのため、
 * 文字列tenant（'default'）と比較する列挙ではMySQLで0件・H2で型エラーになり、
 * 全法人切り替え後も照合条件が外れず締めが止まっていた。法人列挙は
 * GlScopeService等と同じselectAllLegalEntityIds()を正とする。ここでは
 * AttendanceScopeMapperをmockせず実SQLを通す（mockではこの不具合を検出できない）。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql(scripts = "/sql/engineer-schema-h2.sql")
class GlSwitchMonthlyClosingRealMapperTest {

    @Autowired private MonthlyClosingService monthlyClosingService;
    @Autowired private AttendanceScopeMapper attendanceScopeMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    @MockitoBean private AccountingReconciliationService reconciliationService;
    @MockitoBean private GlLedgerSwitchService glLedgerSwitchService;

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void closing_orgTenantIdNull_allLegalEntitiesSwitched_closesWithoutFreeeReconciliation() {
        AccountingTenantContextHolder.setTenantId("default");
        String suffix = "-" + System.nanoTime();
        // 本番相当: 組織行のtenant_id（BIGINT将来列）はNULLのまま、法人だけが付く。
        for (long legalEntityId : new long[]{910001L, 910002L}) {
            jdbcTemplate.update(
                    "INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type,"
                            + " parent_id, valid_from, status, version, deleted_flag)"
                            + " VALUES (NULL, ?, ?, '組織', '部', NULL, '2019-01-01', '有効', 0, 0)",
                    legalEntityId, "GLSW" + legalEntityId + suffix);
        }
        // 実Mapperの列挙がtenant_id NULLの組織の法人を返すこと自体を固定する。
        assertThat(attendanceScopeMapper.selectAllLegalEntityIds())
                .contains(910001L, 910002L);
        when(glLedgerSwitchService.isSwitched(eq("default"), anyLong())).thenReturn(true);

        monthlyClosingService.confirmClosing("2019-06", 1L, "管理者");

        verify(reconciliationService, never()).assertReconciledForClosing(anyString());
        assertThat(monthlyClosingService.isClosed("2019-06")).isTrue();
    }
}
