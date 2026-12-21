package com.ses.service.portal;

import com.ses.common.exception.BusinessException;
import com.ses.entity.BpCompany;
import com.ses.entity.BpPayment;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.BpTermsResolver;
import com.ses.service.DocumentService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.portal.impl.PortalBpServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #848 支払済（未確認）への受領確認が「既に受領確認済み」と誤409になる問題の回帰テスト。 */
@ExtendWith(MockitoExtension.class)
class Issue848BpReceiptStatusTest {

    @Mock private BpAvailabilityMapper availabilityMapper;
    @Mock private BpPaymentMapper paymentMapper;
    @Mock private BpCompanyMapper bpCompanyMapper;
    @Mock private DocumentLinkMapper documentLinkMapper;
    @Mock private DocumentVersionMapper documentVersionMapper;
    @Mock private DocumentMapper documentMapper;
    @Mock private BpCompanyService bpCompanyService;
    @Mock private BpTermsResolver bpTermsResolver;
    @Mock private DocumentService documentService;
    @Mock private ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;

    private PortalBpServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new PortalBpServiceImpl(
                availabilityMapper, paymentMapper, bpCompanyMapper, documentLinkMapper,
                documentVersionMapper, documentMapper, bpCompanyService, bpTermsResolver,
                documentService, approvalTargetAdapterRegistry,
                Clock.fixed(Instant.parse("2026-09-11T00:00:00Z"), ZoneId.of("Asia/Tokyo")));
        AccountingTenantContextHolder.setTenantId("default");
        when(bpCompanyMapper.selectByIdForTenant(eq(10L), any())).thenReturn(
                BpCompany.builder().legalName("BP社").build());
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    private BpPayment payment(String status, LocalDateTime confirmedAt) {
        BpPayment payment = new BpPayment();
        payment.setId(1L);
        payment.setBpCompanyId(10L);
        payment.setStatus(status);
        payment.setReceivedConfirmedAt(confirmedAt);
        return payment;
    }

    @Test
    void 支払済で未確認なら状態起因の409になり確認済みとは言わない() {
        when(paymentMapper.selectOne(any())).thenReturn(payment("支払済", null));

        assertThatThrownBy(() -> service.confirmReceipt(1L, 10L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(409);
                    assertThat(e.getMessage())
                            .isEqualTo("error.portal.bp.receiptNotAllowedForStatus");
                });
        verify(paymentMapper, never()).confirmReceipt(any(), any(), any());
    }

    @Test
    void 確認済みなら従来どおり確認済みの409() {
        when(paymentMapper.selectOne(any()))
                .thenReturn(payment("未払", LocalDateTime.of(2026, 9, 1, 10, 0)));

        assertThatThrownBy(() -> service.confirmReceipt(1L, 10L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(e.getMessage())
                        .isEqualTo("error.portal.bp.receiptAlreadyConfirmed"));
        verify(paymentMapper, never()).confirmReceipt(any(), any(), any());
    }

    @Test
    void 未払で未確認なら受領確認できる() {
        when(paymentMapper.selectOne(any())).thenReturn(payment("未払", null));
        when(paymentMapper.confirmReceipt(eq(1L), eq(10L), any())).thenReturn(1);

        service.confirmReceipt(1L, 10L);

        verify(paymentMapper).confirmReceipt(eq(1L), eq(10L), any());
    }

    @Test
    void CAS敗北時は再読して理由を区別する() {
        // 事前読取では未払・未確認だが、競合で支払済へ変わってCASが0件になった場合
        when(paymentMapper.selectOne(any()))
                .thenReturn(payment("未払", null), payment("支払済", null));
        when(paymentMapper.confirmReceipt(eq(1L), eq(10L), any())).thenReturn(0);

        assertThatThrownBy(() -> service.confirmReceipt(1L, 10L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(e.getMessage())
                        .isEqualTo("error.portal.bp.receiptNotAllowedForStatus"));
    }

    @Test
    void 他社の支払は404秘匿のまま() {
        when(paymentMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.confirmReceipt(99L, 10L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(404);
                    assertThat(e.getMessage()).isEqualTo("error.scope.notFound");
                });
    }
}
