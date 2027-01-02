package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.dto.document.DocumentDetailDTO;
import com.ses.dto.document.DocumentDisposalListDTO;
import com.ses.dto.document.DocumentListDTO;
import com.ses.dto.document.DocumentSearchQuery;
import com.ses.entity.DocumentDisposalRequest;
import com.ses.service.DocumentService;
import com.ses.service.security.impl.FileScopeValidationService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.InputStream;

/**
 * 文書台帳 REST API コントローラー（T024）。
 */
@RestController
@RequestMapping("/api/documents")
@RequiredArgsConstructor
public class DocumentApiController {

    private final DocumentService documentService;
    private final com.ses.service.DocumentExportService documentExportService;
    private final FileScopeValidationService fileScopeValidationService;

    /** 期間・金額の前後が逆の検索は必ず0件になるため、0件と見分けられるよう断る（#1820）。 */
    private static void requireRangeOrder(DocumentSearchQuery query) {
        if (query.getStartDate() != null && query.getEndDate() != null
                && query.getEndDate().isBefore(query.getStartDate())) {
            throw com.ses.common.exception.BusinessException.of(400, "validation.dateRange");
        }
        if (query.getMinAmount() != null && query.getMaxAmount() != null
                && query.getMaxAmount().compareTo(query.getMinAmount()) < 0) {
            throw com.ses.common.exception.BusinessException.of(400, "error.document.amountRange");
        }
    }

    @GetMapping("/export/zip")
    public void exportZip(DocumentSearchQuery query, jakarta.servlet.http.HttpServletResponse response) throws java.io.IOException {
        requireRangeOrder(query);
        // 他のエクスポートと同じ同時実行制限に含める（#309）。上限超過（429）はZIPヘッダを書く前に返す。
        com.ses.service.export.ExportConcurrencyLimiter.acquire();
        try {
            response.setContentType("application/zip");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"tax_documents_export.zip\"");
            documentExportService.exportTaxZip(query, response.getOutputStream());
        } finally {
            com.ses.service.export.ExportConcurrencyLimiter.release();
        }
    }

    @GetMapping
    public ApiResult<Page<DocumentListDTO>> list(DocumentSearchQuery query) {
        requireRangeOrder(query);
        Page<DocumentListDTO> result = documentService.searchDocuments(query);
        return ApiResult.success(result);
    }

    @GetMapping("/{id}")
    public ApiResult<DocumentDetailDTO> detail(@PathVariable("id") Long id) {
        DocumentDetailDTO detail = documentService.getDocumentDetail(id);
        return ApiResult.success(detail);
    }

    @GetMapping("/{id}/versions/{versionNo}/download")
    public ResponseEntity<InputStreamResource> downloadVersion(
            @PathVariable("id") Long id,
            @PathVariable("versionNo") Integer versionNo) {

        // detail DTO は storageKey を null 化するため、FileScope 判定には DB 上の実キーを使う
        DocumentDetailDTO detail = documentService.getDocumentDetail(id);
        String fileName = "document.pdf";
        if (detail.getVersions() != null) {
            for (var v : detail.getVersions()) {
                if (v.getVersionNo().equals(versionNo)) {
                    fileName = v.getOriginalName();
                    break;
                }
            }
        }

        String storageKey = documentService.getVersionStorageKey(id, versionNo);
        if (storageKey == null) {
            throw com.ses.common.exception.BusinessException.of(404, "error.document.versionNotFound");
        }
        fileScopeValidationService.assertDownloadAllowed(storageKey);

        InputStream stream = documentService.download(id, versionNo);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + fileName + "\"")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(new InputStreamResource(stream));
    }

    @PostMapping("/{id}/legal-hold")
    public ApiResult<Void> setLegalHold(
            @PathVariable("id") Long id,
            @RequestParam("hold") boolean hold,
            @RequestParam(value = "reason", required = false) String reason) {
        documentService.placeLegalHold(id, hold, reason != null ? reason : "API要求");
        return ApiResult.success(null);
    }

    @PostMapping("/{id}/disposal")
    public ApiResult<DocumentDisposalRequest> requestDisposal(
            @PathVariable("id") Long id,
            @RequestParam("reason") String reason) {
        DocumentDisposalRequest req = documentService.requestDisposal(id, reason);
        return ApiResult.success(req);
    }

    /** 廃棄申請の一覧（#986）。 */
    @GetMapping("/disposal")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Page<DocumentDisposalListDTO>> listDisposals(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long requestId,
            @RequestParam(defaultValue = "1") Long page,
            @RequestParam(defaultValue = "20") Long pageSize) {
        return ApiResult.success(documentService.searchDisposalRequests(status, requestId, page, pageSize));
    }

    @PostMapping("/disposal/{requestId}/approve")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> approveDisposal(@PathVariable("requestId") Long requestId) {
        documentService.approveDisposal(requestId);
        return ApiResult.success(null);
    }

    @PostMapping("/disposal/{requestId}/reject")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> rejectDisposal(
            @PathVariable("requestId") Long requestId,
            @RequestParam("reason") String reason) {
        documentService.rejectDisposal(requestId, reason);
        return ApiResult.success(null);
    }

    @PostMapping("/disposal/{requestId}/execute")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> executeDisposal(@PathVariable("requestId") Long requestId) {
        documentService.executeDisposal(requestId);
        return ApiResult.success(null);
    }
}
