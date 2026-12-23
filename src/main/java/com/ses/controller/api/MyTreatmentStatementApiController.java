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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 本人の雇入れ時待遇明示書（#1026）。要員本人が自分の分だけを見られる。
 * 他の要員の明示書はIDを直接呼んでも取れない（serviceでも本人を確かめる）。
 */
@RestController
@RequestMapping("/api/my/treatment-statements")
@RequiredArgsConstructor
public class MyTreatmentStatementApiController {

    private final ComplianceDocumentService complianceDocumentService;
    private final EngineerAccountLinkService engineerAccountLinkService;

    @GetMapping
    public ApiResult<List<ComplianceDocumentDeliveryDto>> list() {
        return ApiResult.success(
                complianceDocumentService.listHiringTreatmentStatements(ownEngineerId()));
    }

    @GetMapping("/{deliveryId}/download")
    public ResponseEntity<byte[]> download(@PathVariable Long deliveryId) {
        byte[] pdf = complianceDocumentService
                .downloadHiringTreatmentStatement(ownEngineerId(), deliveryId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"hiring-treatment-" + deliveryId + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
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
