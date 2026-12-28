package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlJournalDtos.AttachmentView;
import com.ses.dto.gl.GlJournalDtos.CorrectRequest;
import com.ses.dto.gl.GlJournalDtos.DraftPostRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftView;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.dto.gl.GlJournalDtos.IntegrityReport;
import com.ses.dto.gl.GlJournalDtos.ReverseRequest;
import com.ses.dto.gl.GlJournalDtos.TemplateView;
import com.ses.service.gl.GlEntryService;
import com.ses.service.gl.GlJournalIntegrityService;
import com.ses.service.gl.GlPeriodClosingService;
import com.ses.service.gl.GlScopeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** 仕訳（AC-03 #1567）API。 */
@RestController
@RequestMapping("/api/general-ledger")
@RequiredArgsConstructor
public class GlEntryApiController {

    private final GlEntryService entryService;
    private final GlJournalIntegrityService integrityService;
    private final GlPeriodClosingService closingService;
    private final GlScopeService scopeService;

    @GetMapping("/drafts")
    public ApiResult<List<DraftView>> listDrafts(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(entryService.listDrafts(legalEntityId));
    }

    @GetMapping("/drafts/{id}")
    public ApiResult<DraftView> getDraft(@PathVariable Long id) {
        return ApiResult.success(entryService.getDraft(id));
    }

    @PostMapping("/drafts")
    public ApiResult<DraftView> createDraft(@Valid @RequestBody DraftSaveRequest request) {
        return ApiResult.success(entryService.createDraft(request));
    }

    @PutMapping("/drafts/{id}")
    public ApiResult<DraftView> updateDraft(@PathVariable Long id,
                                            @Valid @RequestBody DraftSaveRequest request) {
        return ApiResult.success(entryService.updateDraft(id, request));
    }

    @DeleteMapping("/drafts/{id}")
    public ApiResult<Void> deleteDraft(@PathVariable Long id) {
        entryService.deleteDraft(id);
        return ApiResult.success(null);
    }

    @PostMapping("/drafts/{id}/post")
    public ApiResult<EntryView> postDraft(@PathVariable Long id,
                                          @RequestBody(required = false) DraftPostRequest request) {
        return ApiResult.success(entryService.postDraft(id, request == null ? null : request.getVersion()));
    }

    @PostMapping("/drafts/{id}/attachments")
    public ApiResult<AttachmentView> uploadDraftAttachment(@PathVariable Long id,
                                                           @RequestParam("file") MultipartFile file) {
        return ApiResult.success(entryService.uploadDraftAttachment(id, file));
    }

    @PostMapping("/entries")
    public ApiResult<EntryView> postDirect(@Valid @RequestBody DraftSaveRequest request) {
        return ApiResult.success(entryService.postDirect(request));
    }

    @GetMapping("/entries/{id}")
    public ApiResult<EntryView> getEntry(@PathVariable Long id) {
        return ApiResult.success(entryService.getEntry(id));
    }

    @GetMapping("/entries/by-source")
    public ApiResult<List<EntryView>> bySource(@RequestParam(required = false) Long legalEntityId,
                                               @RequestParam String sourceType,
                                               @RequestParam Long sourceId) {
        return ApiResult.success(entryService.findEntriesBySource(legalEntityId, sourceType, sourceId));
    }

    @PostMapping("/entries/{id}/reverse")
    public ApiResult<EntryView> reverse(@PathVariable Long id,
                                        @Valid @RequestBody ReverseRequest request) {
        return ApiResult.success(entryService.reverseEntry(id, request));
    }

    @PostMapping("/entries/{id}/correct")
    public ApiResult<EntryView> correct(@PathVariable Long id,
                                        @Valid @RequestBody CorrectRequest request) {
        return ApiResult.success(entryService.correctEntry(id, request));
    }

    @PostMapping("/entries/{id}/attachments")
    public ApiResult<AttachmentView> uploadEntryAttachment(@PathVariable Long id,
                                                           @RequestParam("file") MultipartFile file) {
        return ApiResult.success(entryService.uploadEntryAttachment(id, file));
    }

    @GetMapping("/attachments/{id}/download")
    public ResponseEntity<Resource> downloadAttachment(@PathVariable Long id) {
        GlEntryService.DownloadedAttachment att = entryService.downloadAttachment(id);
        MediaType mt = att.contentType() != null && !att.contentType().isBlank()
                ? MediaType.parseMediaType(att.contentType())
                : MediaType.APPLICATION_OCTET_STREAM;
        ContentDisposition cd = ContentDisposition.attachment()
                .filename(att.originalName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(mt)
                .body(att.resource());
    }

    @GetMapping("/templates")
    public ApiResult<List<TemplateView>> listTemplates() {
        return ApiResult.success(entryService.listTemplates());
    }

    @PostMapping("/templates/generate-monthly")
    public ApiResult<Map<String, Object>> generateMonthly(@RequestParam Long legalEntityId,
                                                          @RequestParam String workMonth) {
        int count = entryService.generateMonthlyRecurringDrafts(legalEntityId, workMonth);
        long pending = closingService.listPendingItems(legalEntityId, workMonth).stream()
                .filter(p -> "PENDING".equals(p.getStatus()))
                .count();
        return ApiResult.success(Map.of("created", count, "pending", pending));
    }

    @GetMapping("/integrity-check")
    public ApiResult<IntegrityReport> integrityCheck(@RequestParam(required = false) Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        List<Long> allowedIds;
        if (legalEntityId != null) {
            allowedIds = List.of(scopeService.requireLegalEntityAccess(legalEntityId));
        } else {
            allowedIds = scopeService.allowedLegalEntities().stream()
                    .map(GlScopeService.LegalEntityOption::legalEntityId)
                    .toList();
        }
        return ApiResult.success(integrityService.checkTenant(tenantId, allowedIds, false));
    }
}
