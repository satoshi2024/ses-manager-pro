package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.labor.LaborConversionRequest;
import com.ses.dto.labor.LaborConditionDto;
import com.ses.dto.labor.LaborConditionListDto;
import com.ses.dto.labor.LaborConditionSaveRequest;
import com.ses.dto.labor.LaborDeadlineDto;
import com.ses.dto.labor.LaborDecisionRequest;
import com.ses.dto.labor.LaborNoticeDto;
import com.ses.dto.labor.LaborNoticeGenerateRequest;
import com.ses.entity.LaborConditionTemplate;
import com.ses.entity.LaborContractDecision;
import com.ses.entity.LaborConversionApplication;
import com.ses.service.labor.LaborConditionService;
import com.ses.service.labor.LaborDeadlineService;
import com.ses.service.labor.LaborNoticeService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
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

import java.time.LocalDate;
import java.util.List;

/**
 * 労働条件台帳・通知書・雇用契約期限API（#1257〜#1259）。
 * {@code /api/engineers/{id}/…} の下に置かない（engineer.view と判定され
 * 営業が入口を通ってしまうため）。resource は labor-condition で、
 * role-hr と role-manager だけに seed する。細分は service でも確かめる。
 */
@RestController
@RequestMapping("/api/labor-conditions")
@RequiredArgsConstructor
public class LaborConditionApiController {

    private final LaborConditionService laborConditionService;
    private final LaborNoticeService laborNoticeService;
    private final LaborDeadlineService laborDeadlineService;

    @GetMapping
    public ApiResult<LaborConditionListDto> list(
            @RequestParam(required = false) Long engineerId,
            @RequestParam(required = false) Long candidateId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(required = false) Boolean undeliveredOnly) {
        return ApiResult.success(
                laborConditionService.list(engineerId, candidateId, asOf, undeliveredOnly));
    }

    @GetMapping("/{id}")
    public ApiResult<LaborConditionDto> get(@PathVariable Long id) {
        return ApiResult.success(laborConditionService.get(id));
    }

    @PostMapping
    public ApiResult<LaborConditionDto> create(@RequestBody LaborConditionSaveRequest request) {
        return ApiResult.success(laborConditionService.create(request));
    }

    @PutMapping("/{id}")
    public ApiResult<LaborConditionDto> update(@PathVariable Long id,
                                               @RequestBody LaborConditionSaveRequest request) {
        return ApiResult.success(laborConditionService.updateDraft(id, request));
    }

    @PostMapping("/{id}/confirm")
    public ApiResult<LaborConditionDto> confirm(@PathVariable Long id,
                                                @RequestParam(required = false) Integer version) {
        return ApiResult.success(laborConditionService.confirm(id, version));
    }

    @DeleteMapping("/{id}")
    public ApiResult<Boolean> delete(@PathVariable Long id,
                                     @RequestParam(required = false) Integer version) {
        laborConditionService.deleteDraft(id, version);
        return ApiResult.success(true);
    }

    @PostMapping("/{id}/copy")
    public ApiResult<LaborConditionDto> copy(
            @PathVariable Long id,
            @RequestParam String revisionReason,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate effectiveFrom) {
        return ApiResult.success(laborConditionService.copyAsNewDraft(
                id, revisionReason, effectiveFrom == null ? LocalDate.now() : effectiveFrom));
    }

    // ===== ひな型 =====

    @GetMapping("/templates")
    public ApiResult<List<LaborConditionTemplate>> templates(
            @RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(laborConditionService.listTemplates(legalEntityId));
    }

    @PostMapping("/templates")
    public ApiResult<LaborConditionTemplate> saveTemplate(
            @RequestBody LaborConditionTemplate template) {
        return ApiResult.success(laborConditionService.saveTemplate(template));
    }

    @DeleteMapping("/templates/{id}")
    public ApiResult<Boolean> deleteTemplate(@PathVariable Long id,
                                             @RequestParam(required = false) Integer version) {
        laborConditionService.deleteTemplate(id, version);
        return ApiResult.success(true);
    }

    // ===== 通知書 =====

    @PostMapping("/{id}/notice")
    public ApiResult<LaborNoticeDto> generateNotice(
            @PathVariable Long id,
            @RequestBody(required = false) LaborNoticeGenerateRequest request) {
        return ApiResult.success(laborNoticeService.generateAndDeliver(id, request));
    }

    @GetMapping("/{id}/notices")
    public ApiResult<List<LaborNoticeDto>> notices(@PathVariable Long id) {
        return ApiResult.success(laborNoticeService.listForCondition(id));
    }

    @GetMapping("/notices")
    public ApiResult<List<LaborNoticeDto>> noticesForPerson(
            @RequestParam(required = false) Long engineerId,
            @RequestParam(required = false) Long candidateId) {
        return ApiResult.success(laborNoticeService.listForPerson(engineerId, candidateId));
    }

    @GetMapping("/notices/{deliveryId}/download")
    public ResponseEntity<byte[]> downloadNotice(@PathVariable Long deliveryId) {
        byte[] pdf = laborNoticeService.download(deliveryId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"labor-condition-notice-" + deliveryId + ".pdf\"")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    @PostMapping("/notices/{deliveryId}/receipt")
    public ApiResult<LaborNoticeDto> recordReceipt(
            @PathVariable Long deliveryId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate receivedDate,
            @RequestParam(required = false) String note) {
        return ApiResult.success(laborNoticeService.recordReceipt(deliveryId, receivedDate, note));
    }

    // ===== 期限・判断・無期転換 =====

    @GetMapping("/deadlines")
    public ApiResult<List<LaborDeadlineDto>> deadlines(
            @RequestParam(required = false) Integer withinDays,
            @RequestParam(required = false) Boolean noticeRequiredOnly,
            @RequestParam(required = false) Boolean conversionOnly,
            @RequestParam(required = false) Boolean undeliveredOnly) {
        return ApiResult.success(laborDeadlineService.list(
                withinDays, noticeRequiredOnly, conversionOnly, undeliveredOnly, LocalDate.now()));
    }

    @PostMapping("/decisions")
    public ApiResult<LaborContractDecision> saveDecision(
            @RequestBody LaborDecisionRequest request) {
        return ApiResult.success(laborDeadlineService.saveDecision(request));
    }

    @GetMapping("/decisions")
    public ApiResult<List<LaborContractDecision>> decisions(
            @RequestParam(required = false) Long laborConditionId) {
        return ApiResult.success(laborDeadlineService.listDecisions(laborConditionId));
    }

    @GetMapping("/decisions/latest")
    public ApiResult<LaborContractDecision> latestDecision(@RequestParam Long laborConditionId) {
        return ApiResult.success(laborDeadlineService.latestDecision(laborConditionId));
    }

    @PostMapping("/conversions")
    public ApiResult<LaborConversionApplication> applyConversion(
            @RequestBody LaborConversionRequest request) {
        return ApiResult.success(laborDeadlineService.applyConversion(request));
    }

    @GetMapping("/conversions")
    public ApiResult<List<LaborConversionApplication>> conversions() {
        return ApiResult.success(laborDeadlineService.listConversions());
    }
}
