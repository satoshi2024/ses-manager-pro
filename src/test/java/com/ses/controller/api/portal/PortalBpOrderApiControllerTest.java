package com.ses.controller.api.portal;

import com.ses.common.exception.BusinessException;
import com.ses.dto.bporder.BpOrderDto;
import com.ses.portal.PortalLoginUser;
import com.ses.service.BpOrderService;
import com.ses.service.portal.PortalAuditService;
import com.ses.service.portal.PortalAuthorizationService;
import com.ses.service.portal.PortalBpService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * BPポータル注文書API（#827）の境界検証。bpCompanyId・portalUserId は認証済み
 * principal からだけ取り、download・受領・注文請書uploadは監査へ記録する。
 * 他BP宛ての秘匿（404）は service 側境界のためここでは委譲先の引数を固定する。
 */
class PortalBpOrderApiControllerTest {

    private final PortalBpService bpService = mock(PortalBpService.class);
    private final PortalAuthorizationService authorizationService =
            mock(PortalAuthorizationService.class);
    private final PortalAuditService auditService = mock(PortalAuditService.class);
    private final BpOrderService bpOrderService = mock(BpOrderService.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);

    private final PortalBpApiController controller = new PortalBpApiController(
            bpService, authorizationService, auditService, bpOrderService);

    private PortalLoginUser bpUser;

    @BeforeEach
    void setUp() {
        bpUser = new PortalLoginUser();
        bpUser.setPortalUserId(7L);
        bpUser.setBpCompanyId(20L);
        bpUser.setOrgType("BP");
        when(authorizationService.requireUser()).thenReturn(bpUser);
        when(authorizationService.isBpOrg(bpUser)).thenReturn(true);
    }

    @Test
    void 一覧は自社bpCompanyIdで取得する() {
        BpOrderDto order = new BpOrderDto();
        order.setOrderNo("PO-2026-0001");
        when(bpOrderService.portalList(20L)).thenReturn(List.of(order));

        List<BpOrderDto> result = controller.orders().getData();

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getOrderNo()).isEqualTo("PO-2026-0001");
    }

    @Test
    void BP組織でなければ403でserviceを呼ばない() {
        when(authorizationService.isBpOrg(bpUser)).thenReturn(false);

        assertThatThrownBy(() -> controller.orders())
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(403);
        verify(bpOrderService, never()).portalList(any());
    }

    @Test
    void PDF取得は自社境界でdownloadし監査へ記録する() {
        when(bpOrderService.portalDownloadPdf(5L, 20L)).thenReturn(new byte[]{1, 2});

        ResponseEntity<byte[]> response = controller.orderPdf(5L, request);

        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .contains("bp_order_5.pdf");
        assertThat(response.getBody()).isEqualTo(new byte[]{1, 2});
        verify(auditService).record(bpUser, "DOWNLOAD_BP_ORDER", "BP_ORDER", 5L, request);
    }

    @Test
    void 受領確認はportalUserIdを渡し監査へ記録する() {
        BpOrderDto acknowledged = new BpOrderDto();
        acknowledged.setOrderNo("PO-2026-0001");
        when(bpOrderService.acknowledge(5L, 20L, 7L)).thenReturn(acknowledged);

        BpOrderDto result = controller.acknowledgeOrder(5L, request).getData();

        assertThat(result.getOrderNo()).isEqualTo("PO-2026-0001");
        verify(auditService).record(bpUser, "ACKNOWLEDGE_BP_ORDER", "BP_ORDER", 5L, request);
    }

    @Test
    void 注文請書uploadはfileを渡し監査へ記録する() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "ack.pdf", "application/pdf", new byte[]{1});
        BpOrderDto acknowledged = new BpOrderDto();
        when(bpOrderService.uploadAcknowledgement(5L, 20L, 7L, file))
                .thenReturn(acknowledged);

        BpOrderDto result = controller.uploadOrderAcknowledgement(5L, request, file).getData();

        assertThat(result).isSameAs(acknowledged);
        verify(auditService).record(bpUser, "UPLOAD_BP_ORDER_ACK", "BP_ORDER", 5L, request);
    }

    @Test
    void 注文請書uploadは空fileなら400でserviceを呼ばない() {
        MockMultipartFile empty = new MockMultipartFile(
                "file", "ack.pdf", "application/pdf", new byte[0]);

        assertThatThrownBy(() -> controller.uploadOrderAcknowledgement(5L, request, empty))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400);
        verify(bpOrderService, never()).uploadAcknowledgement(any(), any(), any(), any());
        verify(auditService, never()).record(any(), any(), any(), any(), any());
    }

    // #859: 監査は業務成功後にだけ書く。404/409拒否分は記録されない。
    @Test
    void PDF取得が404拒否されたら監査に残らない() {
        when(bpOrderService.portalDownloadPdf(999999L, 20L))
                .thenThrow(BusinessException.of(404, "error.scope.notFound"));

        assertThatThrownBy(() -> controller.orderPdf(999999L, request))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(404);
        verify(auditService, never()).record(any(), any(), any(), any(), any());
    }

    @Test
    void 受領確認が404拒否されたら監査に残らない() {
        when(bpOrderService.acknowledge(999999L, 20L, 7L))
                .thenThrow(BusinessException.of(404, "error.scope.notFound"));

        assertThatThrownBy(() -> controller.acknowledgeOrder(999999L, request))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(404);
        verify(auditService, never()).record(any(), any(), any(), any(), any());
    }

    @Test
    void 注文請書uploadが409拒否されたら監査に残らない() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "ack.pdf", "application/pdf", new byte[]{1});
        when(bpOrderService.uploadAcknowledgement(5L, 20L, 7L, file))
                .thenThrow(BusinessException.of(409, "error.bpOrder.alreadyAcknowledged"));

        assertThatThrownBy(() -> controller.uploadOrderAcknowledgement(5L, request, file))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(409);
        verify(auditService, never()).record(any(), any(), any(), any(), any());
    }

    @Test
    void 監査記録の失敗は受領確認を妨げない() {
        doThrow(new RuntimeException("audit down"))
                .when(auditService).record(any(), any(), any(), any(), any());
        when(bpOrderService.acknowledge(5L, 20L, 7L)).thenReturn(new BpOrderDto());

        BpOrderDto result = controller.acknowledgeOrder(5L, request).getData();

        assertThat(result).isNotNull();
        verify(bpOrderService).acknowledge(eq(5L), eq(20L), eq(7L));
    }
}
