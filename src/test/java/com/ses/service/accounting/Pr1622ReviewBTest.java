package com.ses.service.accounting;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.accounting.canonical.CanonicalDealResult;
import com.ses.entity.IntegrationConnection;
import com.ses.entity.IntegrationJob;
import com.ses.entity.Invoice;
import com.ses.service.InvoiceService;
import com.ses.service.accounting.impl.SalesInvoiceIntegrationServiceImpl;
import com.ses.service.accounting.impl.SalesInvoiceTransactionCoordinator;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PR #1622 review B組（中1・低2）: 切り替え中に送信停止で取消されたジョブを、戻した後に
 * 世代キーで登録し直せること。補償取消が送信停止409で登録できないときは、freeeに取引が
 * 残った要対応の印を元ジョブへ残すこと。
 */
@ExtendWith(MockitoExtension.class)
class Pr1622ReviewBTest {

    @Mock private InvoiceService invoiceService;
    @Mock private IntegrationConnectionService connectionService;
    @Mock private IntegrationJobService jobService;
    @Mock private AccountingOrganizationResolver organizationResolver;

    private SalesInvoiceIntegrationServiceImpl service;
    private IntegrationConnection connection;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        service = new SalesInvoiceIntegrationServiceImpl(
                invoiceService, null, null, connectionService, null, jobService, null,
                organizationResolver, null, new ObjectMapper(), null, null, null, null, null);
        connection = new IntegrationConnection();
        connection.setId(10L);
        connection.setTenantId("default");
        lenient().when(connectionService.getOrCreateConnection("default", null, "freee", "accounting"))
                .thenReturn(connection);
        lenient().when(connectionService.getConnection("default", null, "freee", "accounting"))
                .thenReturn(connection);
        lenient().when(organizationResolver.resolveInvoiceOrganizationId(any())).thenReturn(5L);
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    private static IntegrationJob job(Long id, String status, String key) {
        return IntegrationJob.builder().id(id).status(status).idempotencyKey(key)
                .targetType("INVOICE").targetId(100L).legalEntityId(7L).organizationId(5L)
                .connectionId(10L).tenantId("default").build();
    }

    private void invoiceSent() {
        Invoice invoice = new Invoice();
        invoice.setId(100L);
        when(invoiceService.getById(100L)).thenReturn(invoice);
        IntegrationJob latestSync = job(1L, "SUCCEEDED", "SALES_INVOICE:100:INV-1");
        latestSync.setJobType("SALES_INVOICE_SYNC");
        latestSync.setExternalId("9001");
        when(jobService.getLatestJob("INVOICE", 100L, "SALES_INVOICE_SYNC")).thenReturn(latestSync);
    }

    @Test
    void triggerSalesCancel_取消ジョブが送信停止で取消済みなら世代キーで登録し直す() {
        invoiceSent();
        when(jobService.getByIdempotencyKey("SALES_CANCEL:100:9001"))
                .thenReturn(job(2L, "CANCELLED", "SALES_CANCEL:100:9001"));
        when(jobService.getByIdempotencyKey("SALES_CANCEL:100:9001:g1"))
                .thenReturn(job(3L, "CANCELLED", "SALES_CANCEL:100:9001:g1"));
        when(jobService.getByIdempotencyKey("SALES_CANCEL:100:9001:g2")).thenReturn(null);
        IntegrationJob created = job(4L, "PENDING", "SALES_CANCEL:100:9001:g2");
        when(jobService.createJob(eq(10L), eq("SALES_INVOICE_CANCEL"), eq("INVOICE"), eq(100L),
                eq("SALES_CANCEL:100:9001:g2"), any(), any(), eq("default"), eq(7L), eq(5L)))
                .thenReturn(created);

        IntegrationJob result = service.triggerSalesCancel(100L, "REASON_OTHER", 1L);

        // 旧ジョブ（CANCELLED）が返るだけの見かけの成功ではなく、新しい世代のジョブが登録される
        assertThat(result.getId()).isEqualTo(4L);
        assertThat(result.getStatus()).isEqualTo("PENDING");
    }

    @Test
    void triggerSalesCancel_世代を進めた取消が成功済みなら取消済みとして拒否する() {
        invoiceSent();
        when(jobService.getByIdempotencyKey("SALES_CANCEL:100:9001"))
                .thenReturn(job(2L, "CANCELLED", "SALES_CANCEL:100:9001"));
        when(jobService.getByIdempotencyKey("SALES_CANCEL:100:9001:g1"))
                .thenReturn(job(3L, "SUCCEEDED", "SALES_CANCEL:100:9001:g1"));

        assertThatThrownBy(() -> service.triggerSalesCancel(100L, "REASON_OTHER", 1L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.accounting.alreadyCancelled");
    }

    @Test
    void enqueueDepositReconcile_反映ジョブが取消済みなら世代キーで登録し直す() {
        IntegrationJob latestSync = job(1L, "SUCCEEDED", "SALES_INVOICE:100:INV-1");
        latestSync.setJobType("SALES_INVOICE_SYNC");
        latestSync.setExternalId("9001");
        when(jobService.getLatestJob("INVOICE", 100L, "SALES_INVOICE_SYNC")).thenReturn(latestSync);
        when(jobService.list(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(List.of());
        when(jobService.getByIdempotencyKey("DEPOSIT_RECONCILE:50:60:9001"))
                .thenReturn(job(2L, "CANCELLED", "DEPOSIT_RECONCILE:50:60:9001"));
        when(jobService.getByIdempotencyKey("DEPOSIT_RECONCILE:50:60:9001:g1")).thenReturn(null);
        IntegrationJob created = job(3L, "PENDING", "DEPOSIT_RECONCILE:50:60:9001:g1");
        when(jobService.createJob(eq(10L), eq("DEPOSIT_RECONCILE_SYNC"), eq("BANK_DEPOSIT"), eq(50L),
                eq("DEPOSIT_RECONCILE:50:60:9001:g1"), any(), any(), eq("default"), eq(7L), eq(5L)))
                .thenReturn(created);

        IntegrationJob result = service.enqueueDepositReconcile(
                50L, "123456", 100L, 60L, new BigDecimal("110000"));

        assertThat(result.getId()).isEqualTo(3L);
        assertThat(result.getStatus()).isEqualTo("PENDING");
    }

    @Test
    void enqueueDepositReconcile_世代を進めた取消ジョブが処理中なら反映しない() {
        IntegrationJob latestSync = job(1L, "SUCCEEDED", "SALES_INVOICE:100:INV-1");
        latestSync.setJobType("SALES_INVOICE_SYNC");
        latestSync.setExternalId("9001");
        when(jobService.getLatestJob("INVOICE", 100L, "SALES_INVOICE_SYNC")).thenReturn(latestSync);
        IntegrationJob cancelling = job(3L, "PENDING", "SALES_CANCEL:100:9001:g1");
        cancelling.setJobType("SALES_INVOICE_CANCEL");
        cancelling.setPayloadSnapshot("{\"invoiceId\":100,\"externalDealId\":\"9001\",\"reason\":\"REASON_OTHER\"}");
        when(jobService.list(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class))).thenReturn(List.of(cancelling));

        assertThat(service.enqueueDepositReconcile(50L, "123456", 100L, 60L, new BigDecimal("110000")))
                .isNull();
    }

    @Test
    void coordinator_補償取消が送信停止409なら要対応の印と取引IDを元ジョブへ残す() {
        SalesInvoiceTransactionCoordinator coordinator =
                new SalesInvoiceTransactionCoordinator(jobService, null);
        IntegrationJob cancelled = job(1L, "CANCELLED", "SALES_INVOICE:100:INV-1");
        cancelled.setJobType("SALES_INVOICE_SYNC");
        when(jobService.getById(1L)).thenReturn(cancelled);
        when(jobService.getByIdempotencyKey("COMPENSATE_CANCEL:100:9001")).thenReturn(null);
        when(jobService.createJob(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(BusinessException.of(409, "error.gl.switch.freeeStopped"));
        CanonicalDealResult result = CanonicalDealResult.builder()
                .success(true).externalId("9001").providerRequestId("req-1").build();

        assertThatCode(() -> coordinator.handleSalesInvoiceResult(1L, cancelled, connection, result))
                .doesNotThrowAnyException();

        verify(jobService).recordProviderMetadata(1L, "9001", "req-1", null);
        verify(jobService).markCancelledActionRequired(1L,
                "COMPENSATION_CANCEL_NOT_QUEUED", "accounting.compensationCancel.notQueued");
    }

    @Test
    void coordinator_補償取消ジョブが取消済みなら世代キーで登録し直す() {
        SalesInvoiceTransactionCoordinator coordinator =
                new SalesInvoiceTransactionCoordinator(jobService, null);
        IntegrationJob cancelled = job(1L, "CANCELLED", "SALES_INVOICE:100:INV-1");
        cancelled.setJobType("SALES_INVOICE_SYNC");
        when(jobService.getById(1L)).thenReturn(cancelled);
        when(jobService.getByIdempotencyKey("COMPENSATE_CANCEL:100:9001"))
                .thenReturn(job(2L, "CANCELLED", "COMPENSATE_CANCEL:100:9001"));
        when(jobService.getByIdempotencyKey("COMPENSATE_CANCEL:100:9001:g1")).thenReturn(null);
        CanonicalDealResult result = CanonicalDealResult.builder()
                .success(true).externalId("9001").providerRequestId("req-1").build();

        coordinator.handleSalesInvoiceResult(1L, cancelled, connection, result);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(jobService).createJob(any(), eq("SALES_INVOICE_CANCEL"), any(), any(), key.capture(),
                any(), any(), any(), any(), any());
        assertThat(key.getValue()).isEqualTo("COMPENSATE_CANCEL:100:9001:g1");
    }
}
