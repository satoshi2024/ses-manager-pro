package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlAuditDtos.AccountingDocumentView;
import com.ses.dto.gl.GlAuditDtos.ArchiveRequest;
import com.ses.dto.gl.GlAuditDtos.AuditExportOverview;
import com.ses.entity.gl.GlAuditExport;
import com.ses.service.gl.audit.GlAccountingDocumentService;
import com.ses.service.gl.audit.GlAuditExportService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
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

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.List;

/** 会計の書類・調査用出力・期ごとの保存（AC-15 #1579）API。 */
@RestController
@RequestMapping("/api/general-ledger")
@RequiredArgsConstructor
public class GlAuditApiController {

    private final GlAccountingDocumentService documentService;
    private final GlAuditExportService exportService;

    @GetMapping("/documents")
    public ApiResult<List<AccountingDocumentView>> documents() {
        return ApiResult.success(documentService.list());
    }

    @GetMapping("/documents/{code}")
    public ApiResult<AccountingDocumentView> document(@PathVariable String code) {
        return ApiResult.success(documentService.get(code));
    }

    @GetMapping("/documents/{code}/pdf")
    public ResponseEntity<byte[]> documentPdf(@PathVariable String code) {
        byte[] pdf = documentService.pdf(code);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        disposition(GlAccountingDocumentService.pdfFileName(code)))
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    @GetMapping("/audit-exports")
    public ApiResult<AuditExportOverview> overview(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(exportService.overview(legalEntityId));
    }

    @GetMapping("/audit-exports/download")
    public void download(@RequestParam(required = false) Long legalEntityId,
                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
                         @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
                         HttpServletResponse response) throws IOException {
        GlAuditExportService.ExportFile file = exportService.export(legalEntityId, dateFrom, dateTo);
        try {
            zipHeaders(response, file.fileName(), Files.size(file.path()));
            Files.copy(file.path(), response.getOutputStream());
        } finally {
            GlAuditExportService.deleteQuietly(file.path());
        }
    }

    @GetMapping("/audit-exports/{id}/file")
    public void archiveFile(@PathVariable Long id, HttpServletResponse response) throws IOException {
        GlAuditExport archive = exportService.requireArchive(id);
        try (InputStream in = exportService.openArchive(archive)) {
            zipHeaders(response, archive.getFileName(), archive.getFileSize());
            in.transferTo(response.getOutputStream());
        }
    }

    @PostMapping("/audit-exports/archive")
    public ApiResult<GlAuditExport> archive(@Valid @RequestBody ArchiveRequest request) {
        return ApiResult.success(exportService.archive(request.getPeriodId()));
    }

    private static void zipHeaders(HttpServletResponse response, String fileName, long size) {
        response.setContentType("application/zip");
        response.setContentLengthLong(size);
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, disposition(fileName));
        response.setHeader("X-Content-Type-Options", "nosniff");
    }

    private static String disposition(String fileName) {
        return ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build().toString();
    }
}
