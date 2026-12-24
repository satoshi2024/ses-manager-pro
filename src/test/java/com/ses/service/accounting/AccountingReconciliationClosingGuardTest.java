package com.ses.service.accounting;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.accounting.AccountingReconciliationSummaryDto;
import com.ses.dto.closing.MonthlyClosingSummaryDto;
import com.ses.entity.IntegrationConnection;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.InvoicePaymentMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.SystemConfigMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.MonthlyClosingService;
import com.ses.service.accounting.impl.AccountingReconciliationServiceImpl;
import com.ses.service.impl.MonthlyClosingApprovalAdapter;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #650: freeeを使わない構成（freee.enabled=false）では外部照合で締めを止めず、
 * freee有効で会計接続が無い場合は申請・締めの両方で理由のi18nキーを返す。
 */
class AccountingReconciliationClosingGuardTest {

    private final IntegrationConnectionService connectionService = mock(IntegrationConnectionService.class);
    private final OrganizationScopeService organizationScopeService = mock(OrganizationScopeService.class);

    private AccountingReconciliationServiceImpl service(boolean freeeEnabled) {
        AccountingReconciliationServiceImpl impl = new AccountingReconciliationServiceImpl(
                mock(InvoiceMapper.class), mock(BpPaymentMapper.class), mock(CustomerMapper.class),
                mock(WorkRecordMapper.class), mock(ExpenseRequestMapper.class), mock(InvoicePaymentMapper.class),
                mock(EngineerMapper.class), mock(IntegrationJobService.class), connectionService,
                mock(AccountingProviderFactory.class), mock(AccountingOrganizationResolver.class),
                organizationScopeService, mock(SystemConfigMapper.class), new ObjectMapper());
        ReflectionTestUtils.setField(impl, "freeeEnabled", freeeEnabled);
        return impl;
    }

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    @DisplayName("freee無効構成では未接続でも照合対象外として締められる")
    void freeeDisabledSkipsReconciliation() {
        AccountingReconciliationServiceImpl impl = service(false);

        AccountingReconciliationSummaryDto summary = impl.reconcileMonth("2024-01");

        assertThat(summary.isReadyForClosing()).isTrue();
        assertThat(summary.isReconciliationSkipped()).isTrue();
        assertThat(summary.isExternalConnectionMissing()).isFalse();
        assertThat(summary.getItems()).isEmpty();
        assertThatCode(() -> impl.assertReconciledForClosing("2024-01")).doesNotThrowAnyException();
        verify(connectionService, never()).getOrCreateConnection(any(), any(), any(), any());
    }

    @Test
    @DisplayName("freee有効で会計接続が無い場合は接続不足の理由キーで締めを拒否する")
    void freeeEnabledWithoutConnectionFailsClosedWithReason() {
        IntegrationConnection connection = new IntegrationConnection();
        connection.setId(1L);
        when(connectionService.getOrCreateConnection("default", null, "freee", "accounting"))
                .thenReturn(connection);
        AccountingReconciliationServiceImpl impl = service(true);

        AccountingReconciliationSummaryDto summary = impl.reconcileMonth("2024-01");
        assertThat(summary.isReadyForClosing()).isFalse();
        assertThat(summary.isExternalConnectionMissing()).isTrue();

        assertThatThrownBy(() -> impl.assertReconciledForClosing("2024-01"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.accounting.connectionRequiredForClosing");
    }

    @Test
    @DisplayName("会計接続が無い締めは承認申請の時点で理由付きで止まる（reopenは止めない）")
    void closingRequestRejectedAtRequestTime() {
        MonthlyClosingService closing = mock(MonthlyClosingService.class);
        MonthlyClosingSummaryDto summary = new MonthlyClosingSummaryDto();
        summary.setAccountingConnectionMissing(true);
        when(closing.summary("2024-01")).thenReturn(summary);
        MonthlyClosingApprovalAdapter adapter = new MonthlyClosingApprovalAdapter(closing, new ObjectMapper(),
                mock(ApprovalActionMapper.class), mock(SysUserMapper.class));

        assertThatThrownBy(() -> adapter.snapshot(null, Map.of("operation", "confirm", "month", "2024-01")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.accounting.connectionRequiredForClosing");
        assertThatCode(() -> adapter.snapshot(null, Map.of("operation", "reopen", "month", "2024-01", "reason", "訂正のため")))
                .doesNotThrowAnyException();
    }
}
