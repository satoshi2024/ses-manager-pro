package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.dto.bporder.BpOrderDto;
import com.ses.dto.bporder.BpOrderIssueRequest;
import com.ses.entity.BpOrder;
import com.ses.mapper.BpOrderMapper;
import com.ses.mapper.ContractMapper;
import com.ses.service.BpOrderService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * BP注文書API（#827）。
 * 契約配下の発行・版一覧と、注文書ID指定のPDF download。境界は契約系API
 * （{@link ContractApiController} / {@link ContractDocumentApiController}）と同じ:
 * 親契約が tenant・データスコープ・組織スコープの外なら404で秘匿する。
 * 注文書は原価（委託料月額）そのものを含む書面のため、発行とPDF取得は原価閲覧権限
 * （contract.cost.view）を必須とし、一覧は権限が無ければ金額だけを伏せる
 * （単価改定履歴と同じ扱い。#636）。
 * {@code /api/bp-orders} root は ActionPermissionResolver で contract resource へ
 * 寄せてある（未登録だと管理者を含む全roleが403になるため）。
 */
@RestController
@RequiredArgsConstructor
public class BpOrderApiController {

    private final BpOrderService bpOrderService;
    private final BpOrderMapper bpOrderMapper;
    private final ContractMapper contractMapper;
    private final DataScopeService dataScopeService;
    private final OrganizationScopeService organizationScopeService;
    private final AuthorizationService authorizationService;

    /** BP注文書を発行する（補充版は旧版をSUPERSEDEDにして同番号・版+1）。 */
    @PostMapping("/api/contracts/{contractId}/bp-orders")
    public ApiResult<BpOrderDto> issue(@PathVariable Long contractId,
                                       @Valid @RequestBody(required = false) BpOrderIssueRequest request,
                                       Authentication authentication) {
        assertContractVisible(contractId);
        assertCanViewCost(authentication);
        return ApiResult.success(bpOrderService.issue(contractId,
                request == null ? new BpOrderIssueRequest() : request));
    }

    /** 発行済み注文書の版一覧（version降順）。原価閲覧権限が無ければ月額を伏せる。 */
    @GetMapping("/api/contracts/{contractId}/bp-orders")
    public ApiResult<List<BpOrderDto>> list(@PathVariable Long contractId,
                                            Authentication authentication) {
        assertContractVisible(contractId);
        List<BpOrderDto> orders = bpOrderService.listByContract(contractId);
        if (!authorizationService.isAllowed(authentication, "contract.cost.view")) {
            orders.forEach(order -> order.setMonthlyAmount(null));
        }
        return ApiResult.success(orders);
    }

    /** 台帳正本の注文書PDFをdownloadする（DOWNLOAD交付の場合は交付日時が記録される）。 */
    @GetMapping("/api/bp-orders/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@PathVariable Long id, Authentication authentication) {
        BpOrder order = bpOrderMapper.selectById(id);
        if (order == null || (order.getTenantId() != null
                && !order.getTenantId().equals(AccountingTenantContextHolder.requireTenantContext()))) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // 注文書IDから親契約を解決して契約と同じスコープで検証する（ID直指定のIDOR防止）。
        assertContractVisible(order.getContractId());
        assertCanViewCost(authentication);
        byte[] pdf = bpOrderService.downloadPdf(id);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + fileName(order) + "\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    private String fileName(BpOrder order) {
        String orderNo = order.getOrderNo() == null ? String.valueOf(order.getId())
                : order.getOrderNo().replaceAll("[^A-Za-z0-9_-]", "_");
        Integer versionNo = order.getVersionNo();
        return "bp_order_" + orderNo + (versionNo == null ? "" : "_v" + versionNo) + ".pdf";
    }

    /** 原価を含む書面の発行・取得は、原価を見られない利用者には実行させない（#636）。 */
    private void assertCanViewCost(Authentication authentication) {
        if (!authorizationService.isAllowed(authentication, "contract.cost.view")) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    /** 親契約が tenant・データスコープ・組織スコープ内であることを検証する（外は404秘匿）。 */
    private void assertContractVisible(Long contractId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (contractId == null || contractMapper.selectByIdForTenant(contractId, tenantId) == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        Set<Long> allowed = effectiveContractIds();
        if (allowed != null && !allowed.contains(contractId)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
    }

    private Set<Long> effectiveContractIds() {
        Set<Long> dataIds = dataScopeService.isScoped()
                ? dataScopeService.allowedContractIds() : null;
        if (organizationScopeService.hasFullAccess()) {
            return dataIds == null ? null : new HashSet<>(dataIds);
        }
        return organizationScopeService.intersectWithDataScope(
                organizationScopeService.allowedContractIds(java.time.LocalDate.now()), dataIds);
    }
}
