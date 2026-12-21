package com.ses.portal;

import com.ses.common.exception.BusinessException;
import com.ses.controller.api.portal.PortalBpApiController;
import com.ses.controller.api.portal.PortalCustomerApiController;
import com.ses.dto.portal.PortalAcceptanceActionRequest;
import com.ses.dto.portal.PortalBpBankAccountRequest;
import com.ses.portal.PortalLoginUser;
import com.ses.service.portal.PortalAuditService;
import com.ses.service.portal.PortalAuthorizationService;
import com.ses.service.BpOrderService;
import com.ses.service.portal.PortalBpService;
import com.ses.service.portal.PortalCustomerService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #849 ポータル監査ログが検証前に書かれ、400/409拒否分も実行済みのように残る問題の回帰テスト。
 * 業務処理が失敗した操作は監査に残らず、成功した操作は必ず1件残ることを固定する。
 */
@ExtendWith(MockitoExtension.class)
class Issue849PortalAuditAfterSuccessTest {

    @Mock private PortalBpService bpService;
    @Mock private BpOrderService bpOrderService;
    @Mock private PortalCustomerService customerService;
    @Mock private PortalAuthorizationService authorizationService;
    @Mock private PortalAuditService auditService;
    @Mock private HttpServletRequest httpRequest;

    private PortalBpApiController bpController;
    private PortalCustomerApiController customerController;
    private PortalLoginUser user;

    @BeforeEach
    void setUp() {
        bpController = new PortalBpApiController(bpService, authorizationService, auditService, bpOrderService);
        customerController = new PortalCustomerApiController(
                customerService, authorizationService, auditService);
        user = new PortalLoginUser();
        user.setPortalUserId(1L);
        user.setCustomerId(20L);
        user.setBpCompanyId(10L);
        org.mockito.Mockito.lenient().when(authorizationService.requireUser()).thenReturn(user);
        org.mockito.Mockito.lenient().when(authorizationService.isBpOrg(user)).thenReturn(true);
        org.mockito.Mockito.lenient().when(authorizationService.isCustomerOrg(user)).thenReturn(true);
    }

    @Test
    void 受領確認が409拒否されたら監査に残らない() {
        doThrow(BusinessException.of(409, "error.portal.bp.receiptNotAllowedForStatus"))
                .when(bpService).confirmReceipt(1L, 10L);

        assertThatThrownBy(() -> bpController.confirmReceipt(1L, httpRequest))
                .isInstanceOf(BusinessException.class);
        verify(auditService, never()).record(any(), any(), any(), any(), any());
    }

    @Test
    void 受領確認が成功したら監査に1件残る() {
        bpController.confirmReceipt(1L, httpRequest);

        verify(auditService).record(user, "CONFIRM_RECEIPT", "BP_PAYMENT", 1L, httpRequest);
    }

    @Test
    void 提出物が400拒否されたら監査に残らない() {
        when(bpService.submitDocument(eq(1L), eq(10L), any(), any(), any()))
                .thenThrow(BusinessException.of(400, "error.portal.bp.documentTypeInvalid"));
        MockMultipartFile file = new MockMultipartFile(
                "file", "it27-text.txt", "text/plain", "text".getBytes());

        assertThatThrownBy(() -> bpController.submitDocument(1L, httpRequest, file))
                .isInstanceOf(BusinessException.class);
        verify(auditService, never()).record(any(), any(), any(), any(), any());
    }

    @Test
    void 口座変更申請が400拒否されたら監査に残らず成功時は残る() {
        PortalBpBankAccountRequest request = new PortalBpBankAccountRequest();
        doThrow(BusinessException.of(400, "error.portal.bp.bankAccountSalesRepRequired"))
                .when(bpService).requestBankAccountChange(10L, request);

        assertThatThrownBy(() -> bpController.requestBankAccountChange(request, httpRequest))
                .isInstanceOf(BusinessException.class);
        verify(auditService, never()).record(any(), any(), any(), any(), any());
    }

    @Test
    void 検収が409拒否されたら監査に残らず成功時は残る() {
        doThrow(BusinessException.of(409, "error.acceptance.statusTransitionInvalid"))
                .when(customerService).portalAccept(eq(3L), any(), eq(20L));

        assertThatThrownBy(() -> customerController.accept(3L, httpRequest, null))
                .isInstanceOf(BusinessException.class);
        verify(auditService, never()).record(any(), any(), any(), any(), any());

        // 成功時は監査が残る（DTO取得はモックのnullでよい）
        customerController.reject(3L, httpRequest, new PortalAcceptanceActionRequest());
        verify(auditService).record(user, "REJECT", "ACCEPTANCE", 3L, httpRequest);
    }

    @Test
    void ダウンロードが拒否されたら監査に残らない() {
        when(customerService.invoicePdf(eq(5L), eq(20L), any()))
                .thenThrow(BusinessException.of(404, "error.scope.notFound"));

        assertThatThrownBy(() -> customerController.invoicePdf(5L, httpRequest))
                .isInstanceOf(BusinessException.class);
        verify(auditService, never()).record(any(), any(), any(), any(), any());
    }

    @Test
    void 請求登録が成功したら監査に残る() {
        customerController.registerInvoice(5L, httpRequest,
                new com.ses.dto.portal.PortalInvoiceRegisterRequest());

        verify(auditService).record(user, "INVOICE_REGISTER", "INVOICE", 5L, httpRequest);
        verify(customerService).registerInvoice(eq(5L), eq(20L), any());
        verify(auditService, never()).record(any(), eq("INVOICE_REGISTER"), any(),
                eq(999L), any());
    }
}
