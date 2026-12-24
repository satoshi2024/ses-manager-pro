package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.entity.ClientTreatmentInfo;
import com.ses.entity.TreatmentExplanationHistory;
import com.ses.service.impl.ClientTreatmentInfoServiceImpl;
import com.ses.service.impl.TreatmentExplanationServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.List;

/**
 * 派遣先からの待遇情報と、待遇の説明の記録のAPI（#1026）。
 * 既存の契約・要員メニューの配下に置き、管理者・HRだけという
 * 細分はserviceのrole確認とDataScopeで決める。
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TreatmentRecordApiController {

    private final ClientTreatmentInfoServiceImpl clientTreatmentInfoService;
    private final TreatmentExplanationServiceImpl treatmentExplanationService;

    @GetMapping("/contracts/{contractId}/client-treatment-info")
    public ApiResult<List<ClientTreatmentInfo>> listClientTreatmentInfo(@PathVariable Long contractId) {
        return ApiResult.success(clientTreatmentInfoService.list(contractId));
    }

    @PostMapping("/contracts/{contractId}/client-treatment-info")
    public ApiResult<ClientTreatmentInfo> createClientTreatmentInfo(
            @PathVariable Long contractId,
            @RequestParam String treatmentScheme,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate receivedDate,
            @RequestParam(required = false) String summary,
            @RequestParam(required = false) MultipartFile file) {
        return ApiResult.success(clientTreatmentInfoService.create(
                contractId, treatmentScheme, receivedDate, summary, file));
    }

    @GetMapping("/engineers/{engineerId}/treatment-explanations")
    public ApiResult<List<TreatmentExplanationHistory>> listExplanations(@PathVariable Long engineerId) {
        return ApiResult.success(treatmentExplanationService.list(engineerId));
    }

    @PostMapping("/engineers/{engineerId}/treatment-explanations")
    public ApiResult<TreatmentExplanationHistory> createExplanation(
            @PathVariable Long engineerId,
            @RequestParam(required = false) Long contractId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate requestedDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate explainedDate,
            @RequestParam(required = false) String explainerName,
            @RequestParam(required = false) String content,
            @RequestParam(required = false) MultipartFile materialFile) {
        return ApiResult.success(treatmentExplanationService.create(
                engineerId, contractId, requestedDate, explainedDate, explainerName, content, materialFile));
    }

    @PostMapping("/engineers/{engineerId}/treatment-explanations/{historyId}/corrections")
    public ApiResult<TreatmentExplanationHistory> correctExplanation(
            @PathVariable Long engineerId,
            @PathVariable Long historyId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate requestedDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate explainedDate,
            @RequestParam(required = false) String explainerName,
            @RequestParam(required = false) String content,
            @RequestParam(required = false) String correctionReason,
            @RequestParam(required = false) MultipartFile materialFile) {
        return ApiResult.success(treatmentExplanationService.correct(
                engineerId, historyId, requestedDate, explainedDate, explainerName, content,
                correctionReason, materialFile));
    }
}
