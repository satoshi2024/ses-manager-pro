package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.dto.bporder.BpOrderDto;
import com.ses.dto.bporder.BpOrderIssueRequest;
import com.ses.entity.BpOrder;
import com.ses.entity.Contract;
import com.ses.mapper.BpOrderMapper;
import com.ses.mapper.ContractMapper;
import com.ses.service.BpOrderService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.ActionPermissionResolver;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * BP注文書API（#827）の境界検証。親契約スコープ外は404秘匿、原価閲覧権限が無ければ
 * 発行・PDF取得は403、一覧は月額だけ伏せる（契約系APIと同じ境界）。
 */
class BpOrderApiControllerTest {

    private final BpOrderService bpOrderService = mock(BpOrderService.class);
    private final BpOrderMapper bpOrderMapper = mock(BpOrderMapper.class);
    private final ContractMapper contractMapper = mock(ContractMapper.class);
    private final DataScopeService dataScopeService = mock(DataScopeService.class);
    private final OrganizationScopeService organizationScopeService =
            mock(OrganizationScopeService.class);
    private final AuthorizationService authorizationService = mock(AuthorizationService.class);
    private final Authentication authentication = mock(Authentication.class);

    private final BpOrderApiController controller = new BpOrderApiController(
            bpOrderService, bpOrderMapper, contractMapper, dataScopeService,
            organizationScopeService, authorizationService);

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("tenant-a");
        when(contractMapper.selectByIdForTenant(any(), eq("tenant-a"))).thenReturn(new Contract());
        when(dataScopeService.isScoped()).thenReturn(false);
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(authorizationService.isAllowed(any(), eq("contract.cost.view"))).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 発行はserviceへ委譲しbody無しでも空requestを渡す() {
        BpOrderDto issued = new BpOrderDto();
        issued.setOrderNo("PO-2026-0001");
        when(bpOrderService.issue(eq(10L), any())).thenReturn(issued);

        BpOrderDto result = controller.issue(10L, null, authentication).getData();

        assertThat(result.getOrderNo()).isEqualTo("PO-2026-0001");
        ArgumentCaptor<BpOrderIssueRequest> captor =
                ArgumentCaptor.forClass(BpOrderIssueRequest.class);
        verify(bpOrderService).issue(eq(10L), captor.capture());
        assertThat(captor.getValue()).isNotNull();
    }

    @Test
    void 発行は他tenantの契約なら404でserviceを呼ばない() {
        when(contractMapper.selectByIdForTenant(10L, "tenant-a")).thenReturn(null);

        assertThatThrownBy(() -> controller.issue(10L, new BpOrderIssueRequest(), authentication))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(404);
        verify(bpOrderService, never()).issue(any(), any());
    }

    @Test
    void 発行はデータスコープ外の契約なら404() {
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.allowedContractIds()).thenReturn(Set.of(99L));

        assertThatThrownBy(() -> controller.issue(10L, new BpOrderIssueRequest(), authentication))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(404);
        verify(bpOrderService, never()).issue(any(), any());
    }

    @Test
    void 発行は原価閲覧権限が無ければ403() {
        when(authorizationService.isAllowed(any(), eq("contract.cost.view"))).thenReturn(false);

        assertThatThrownBy(() -> controller.issue(10L, new BpOrderIssueRequest(), authentication))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(403);
        verify(bpOrderService, never()).issue(any(), any());
    }

    @Test
    void 一覧は原価閲覧権限が無ければ月額だけ伏せる() {
        BpOrderDto order = new BpOrderDto();
        order.setOrderNo("PO-2026-0001");
        order.setMonthlyAmount(new BigDecimal("600000"));
        when(bpOrderService.listByContract(10L)).thenReturn(List.of(order));
        when(authorizationService.isAllowed(any(), eq("contract.cost.view"))).thenReturn(false);

        List<BpOrderDto> result = controller.list(10L, authentication).getData();

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getOrderNo()).isEqualTo("PO-2026-0001");
        assertThat(result.get(0).getMonthlyAmount()).isNull();
    }

    @Test
    void 一覧は原価閲覧権限があれば月額を返す() {
        BpOrderDto order = new BpOrderDto();
        order.setMonthlyAmount(new BigDecimal("600000"));
        when(bpOrderService.listByContract(10L)).thenReturn(List.of(order));

        List<BpOrderDto> result = controller.list(10L, authentication).getData();

        assertThat(result.get(0).getMonthlyAmount()).isEqualByComparingTo("600000");
    }

    private BpOrder order(long id, long contractId) {
        BpOrder order = new BpOrder();
        order.setId(id);
        order.setContractId(contractId);
        order.setOrderNo("PO-2026-0001");
        order.setVersionNo(2);
        return order;
    }

    @Test
    void PDF取得は注文番号と版のファイル名で返す() {
        when(bpOrderMapper.selectById(5L)).thenReturn(order(5L, 10L));
        when(bpOrderService.downloadPdf(5L)).thenReturn(new byte[]{1, 2, 3});

        ResponseEntity<byte[]> response = controller.pdf(5L, authentication);

        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                .contains("bp_order_PO-2026-0001_v2.pdf");
        assertThat(response.getBody()).isEqualTo(new byte[]{1, 2, 3});
    }

    @Test
    void PDF取得は存在しない注文書なら404() {
        when(bpOrderMapper.selectById(5L)).thenReturn(null);

        assertThatThrownBy(() -> controller.pdf(5L, authentication))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(404);
        verify(bpOrderService, never()).downloadPdf(any());
    }

    @Test
    void PDF取得は他tenantの注文書なら404() {
        BpOrder otherTenant = order(5L, 10L);
        otherTenant.setTenantId("tenant-b");
        when(bpOrderMapper.selectById(5L)).thenReturn(otherTenant);

        assertThatThrownBy(() -> controller.pdf(5L, authentication))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(404);
        verify(bpOrderService, never()).downloadPdf(any());
    }

    @Test
    void PDF取得は親契約が組織スコープ外なら404() {
        when(bpOrderMapper.selectById(5L)).thenReturn(order(5L, 10L));
        when(organizationScopeService.hasFullAccess()).thenReturn(false);
        when(organizationScopeService.allowedContractIds(any())).thenReturn(Set.of(99L));
        when(organizationScopeService.intersectWithDataScope(any(), any()))
                .thenReturn(Set.of(99L));

        assertThatThrownBy(() -> controller.pdf(5L, authentication))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(404);
        verify(bpOrderService, never()).downloadPdf(any());
    }

    @Test
    void PDF取得は原価閲覧権限が無ければ403() {
        when(bpOrderMapper.selectById(5L)).thenReturn(order(5L, 10L));
        when(authorizationService.isAllowed(any(), eq("contract.cost.view"))).thenReturn(false);

        assertThatThrownBy(() -> controller.pdf(5L, authentication))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(403);
        verify(bpOrderService, never()).downloadPdf(any());
    }

    @Test
    void bpOrdersRootはcontract権限へ解決される() {
        // 未登録rootは管理者を含む全roleで403になるため、登録自体を固定する。
        assertThat(ActionPermissionResolver.resolve("GET", "/api/bp-orders/5/pdf"))
                .isEqualTo("contract.view");
        assertThat(ActionPermissionResolver.resolve("POST", "/api/contracts/10/bp-orders"))
                .isEqualTo("contract.create");
        assertThat(ActionPermissionResolver.resolve("GET", "/api/contracts/10/bp-orders"))
                .isEqualTo("contract.view");
    }
}
