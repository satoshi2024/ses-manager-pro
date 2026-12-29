package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlComparisonDtos.ComparisonView;
import com.ses.dto.gl.GlComparisonDtos.EmptyTrialRequest;
import com.ses.dto.gl.GlComparisonDtos.ImportRequest;
import com.ses.dto.gl.GlComparisonDtos.MappingSaveRequest;
import com.ses.dto.gl.GlComparisonDtos.MappingView;
import com.ses.dto.gl.GlComparisonDtos.ReasonSaveRequest;
import com.ses.service.gl.GlFreeeComparisonService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/**
 * freee との月次比較（AC-10 #1574 比較部分）API。
 * 既存の {@code /api/general-ledger} 配下（権限は V283 の general-ledger.*）。
 */
@RestController
@RequestMapping("/api/general-ledger/comparison")
@RequiredArgsConstructor
public class GlFreeeComparisonApiController {

    private final GlFreeeComparisonService comparisonService;

    @GetMapping
    public ApiResult<ComparisonView> comparison(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam String targetMonth,
            @RequestParam(required = false) Long accountId) {
        return ApiResult.success(comparisonService.getComparison(legalEntityId, targetMonth, accountId));
    }

    @GetMapping("/mappings")
    public ApiResult<List<MappingView>> mappings(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(comparisonService.listMappings(legalEntityId));
    }

    @PostMapping("/mappings")
    public ApiResult<MappingView> saveMapping(@Valid @RequestBody MappingSaveRequest request) {
        return ApiResult.success(comparisonService.saveMapping(request));
    }

    @DeleteMapping("/mappings/{id}")
    public ApiResult<Void> deleteMapping(@PathVariable Long id) {
        comparisonService.deleteMapping(id);
        return ApiResult.success(null);
    }

    @PostMapping("/import-trial-api")
    public ApiResult<ComparisonView> importTrialFromApi(@Valid @RequestBody ImportRequest request) {
        return ApiResult.success(comparisonService.importTrialFromApi(
                request.getLegalEntityId(), request.getTargetMonth()));
    }

    @PostMapping("/import-trial-csv")
    public ApiResult<ComparisonView> importTrialFromCsv(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam String targetMonth,
            @RequestParam("file") MultipartFile file) throws IOException {
        return ApiResult.success(comparisonService.importTrialFromCsv(
                legalEntityId, targetMonth, file.getInputStream()));
    }

    @PostMapping("/import-trial-empty")
    public ApiResult<ComparisonView> recordEmptyTrial(@Valid @RequestBody EmptyTrialRequest request) {
        return ApiResult.success(comparisonService.recordEmptyTrial(
                request.getLegalEntityId(), request.getTargetMonth(), request.getReportType()));
    }

    @PostMapping("/import-journal-csv")
    public ApiResult<ComparisonView> importJournalFromCsv(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam String targetMonth,
            @RequestParam("file") MultipartFile file) throws IOException {
        return ApiResult.success(comparisonService.importJournalFromCsv(
                legalEntityId, targetMonth, file.getInputStream()));
    }

    @PostMapping("/reasons")
    public ApiResult<ComparisonView> saveReason(@Valid @RequestBody ReasonSaveRequest request) {
        return ApiResult.success(comparisonService.saveReason(request));
    }

    @PostMapping("/agree")
    public ApiResult<ComparisonView> agree(@Valid @RequestBody ImportRequest request) {
        return ApiResult.success(comparisonService.agree(request.getLegalEntityId(), request.getTargetMonth()));
    }
}
