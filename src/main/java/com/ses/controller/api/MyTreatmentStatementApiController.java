package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.compliance.ComplianceDocumentDeliveryDto;
import com.ses.service.ComplianceDocumentService;
import com.ses.service.EngineerAccountLinkService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 本人に交付された明示書（#1026、#1091）。雇入れ時・派遣時の待遇明示書と
 * 就業条件明示書を、要員本人が自分の分だけ見られる。
 * 他の要員の明示書はIDを直接呼んでも取れない（serviceでも本人を確かめる）。
 */
@RestController
@RequestMapping("/api/my/treatment-statements")
@RequiredArgsConstructor
public class MyTreatmentStatementApiController {

    private final ComplianceDocumentService complianceDocumentService;
    private final EngineerAccountLinkService engineerAccountLinkService;

    /** 労働条件通知書の受領確認（#1258）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.labor.LaborNoticeService laborNoticeService;

    @GetMapping
    public ApiResult<List<ComplianceDocumentDeliveryDto>> list() {
        return ApiResult.success(
                complianceDocumentService.listMyDocuments(ownEngineerId()));
    }

    @GetMapping("/{deliveryId}/download")
    public ResponseEntity<byte[]> download(@PathVariable Long deliveryId) {
        byte[] pdf = complianceDocumentService
                .downloadMyDocument(ownEngineerId(), deliveryId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"treatment-statement-" + deliveryId + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    /**
     * 「受け取りました」（#1258）。受け取りの記録であって労働条件への同意ではない。
     * もう一度押しても変わらない。
     */
    @PostMapping("/{deliveryId}/receipt")
    public ApiResult<com.ses.dto.labor.LaborNoticeDto> confirmReceipt(
            @PathVariable Long deliveryId) {
        if (laborNoticeService == null) {
            throw BusinessException.of(403, "error.forbidden");
        }
        return ApiResult.success(laborNoticeService.confirmOwnReceipt(ownEngineerId(), deliveryId));
    }

    private Long ownEngineerId() {
        Long engineerId = engineerAccountLinkService
                .findEngineerIdByUserId(SecurityUtils.currentUserId());
        if (engineerId == null) {
            throw BusinessException.of(403, "error.forbidden");
        }
        return engineerId;
    }
}
