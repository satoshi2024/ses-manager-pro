package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.compliance.ComplianceDocumentDeliveryDto;
import com.ses.dto.compliance.ComplianceDocumentGenerateRequest;
import com.ses.service.ComplianceDocumentService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 雇入れ時の待遇明示書API（#1026）。契約が決まる前に渡すため、
 * 契約なしで要員だけで作れる。生成・受領確認は管理者・HRだけ、
 * 一覧・ダウンロードは管理者・HRと本人だけ（serviceで確かめる）。
 */
@RestController
@RequestMapping("/api/engineers/{engineerId}/hiring-treatment-statements")
@RequiredArgsConstructor
public class HiringTreatmentStatementApiController {

    private final ComplianceDocumentService complianceDocumentService;

    @GetMapping
    public ApiResult<List<ComplianceDocumentDeliveryDto>> list(@PathVariable Long engineerId) {
        return ApiResult.success(complianceDocumentService.listHiringTreatmentStatements(engineerId));
    }

    @PostMapping("/generate")
    public ApiResult<ComplianceDocumentDeliveryDto> generate(
            @PathVariable Long engineerId,
            @RequestBody ComplianceDocumentGenerateRequest request) {
        return ApiResult.success(
                complianceDocumentService.generateHiringTreatmentStatement(engineerId, request));
    }

    @PostMapping("/{deliveryId}/confirm")
    public ApiResult<ComplianceDocumentDeliveryDto> confirm(
            @PathVariable Long engineerId,
            @PathVariable Long deliveryId,
            @RequestParam(required = false) String note,
            @RequestParam(required = false)
            @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE)
            java.time.LocalDate receivedDate) {
        return ApiResult.success(complianceDocumentService
                .confirmHiringTreatmentStatement(engineerId, deliveryId, note, receivedDate));
    }

    @GetMapping("/{deliveryId}/download")
    public ResponseEntity<byte[]> download(@PathVariable Long engineerId,
                                           @PathVariable Long deliveryId) {
        byte[] pdf = complianceDocumentService.downloadHiringTreatmentStatement(engineerId, deliveryId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"hiring-treatment-" + deliveryId + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }
}
