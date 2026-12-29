package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlFixedAssetDtos.Beppyo16SummaryView;
import com.ses.dto.gl.GlFixedAssetDtos.BsReconciliationView;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralDraftRunResult;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralSaveRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralView;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationHistoryView;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationPreviewItem;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationRunRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationRunResult;
import com.ses.dto.gl.GlFixedAssetDtos.DisposalRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DisposalResult;
import com.ses.dto.gl.GlFixedAssetDtos.FixedAssetSaveRequest;
import com.ses.dto.gl.GlFixedAssetDtos.FixedAssetView;
import com.ses.dto.gl.GlFixedAssetDtos.LinkableMAssetView;
import com.ses.entity.gl.GlDepreciationRate;
import com.ses.service.gl.GlDepreciationCalculator;
import com.ses.service.gl.GlFixedAssetService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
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

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/** 固定資産台帳・減価償却・前払費用・繰延資産（AC-11 #1575）REST API。 */
@RestController
@RequestMapping("/api/general-ledger/fixed-assets")
@RequiredArgsConstructor
public class GlFixedAssetApiController {

    private final GlFixedAssetService service;

    @GetMapping("/evaluate-treatments")
    public ApiResult<GlDepreciationCalculator.TreatmentEvaluation> evaluateTreatments(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam BigDecimal acquisitionCost,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate acquisitionDate,
            @RequestParam(defaultValue = "TANGIBLE") String assetKind,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate inServiceDate,
            @RequestParam(required = false) Long excludeAssetId) {
        return ApiResult.success(service.evaluateTreatments(
                legalEntityId, acquisitionCost, acquisitionDate, assetKind, inServiceDate, excludeAssetId));
    }

    @GetMapping("/rates")
    public ApiResult<List<GlDepreciationRate>> listRates() {
        return ApiResult.success(service.listRates());
    }

    @GetMapping("/m-assets")
    public ApiResult<List<LinkableMAssetView>> listMAssets(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(service.listLinkableMAssets(legalEntityId));
    }

    @GetMapping
    public ApiResult<List<FixedAssetView>> listAssets(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(service.listAssets(legalEntityId));
    }

    @GetMapping("/{id}")
    public ApiResult<FixedAssetView> getAsset(@PathVariable Long id) {
        return ApiResult.success(service.getAsset(id));
    }

    @PostMapping
    public ApiResult<FixedAssetView> createAsset(@Valid @RequestBody FixedAssetSaveRequest request) {
        return ApiResult.success(service.createAsset(request));
    }

    @PutMapping("/{id}")
    public ApiResult<FixedAssetView> updateAsset(@PathVariable Long id,
                                                 @Valid @RequestBody FixedAssetSaveRequest request) {
        return ApiResult.success(service.updateAsset(id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResult<Void> deleteAsset(@PathVariable Long id) {
        service.deleteAsset(id);
        return ApiResult.success(null);
    }

    @PostMapping("/depreciation/preview")
    public ApiResult<List<DepreciationPreviewItem>> previewDepreciation(
            @Valid @RequestBody DepreciationRunRequest request) {
        return ApiResult.success(service.previewDepreciation(request));
    }

    @PostMapping("/depreciation/run")
    public ApiResult<DepreciationRunResult> runDepreciation(
            @Valid @RequestBody DepreciationRunRequest request) {
        return ApiResult.success(service.runDepreciation(request));
    }

    @GetMapping("/depreciation/history")
    public ApiResult<List<DepreciationHistoryView>> history(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam(required = false) Long periodId) {
        return ApiResult.success(service.listDepreciationHistory(legalEntityId, periodId));
    }

    @PostMapping("/{id}/dispose")
    public ApiResult<DisposalResult> dispose(@PathVariable Long id,
                                             @Valid @RequestBody DisposalRequest request) {
        return ApiResult.success(service.disposeAsset(id, request));
    }

    @GetMapping("/reconcile")
    public ApiResult<BsReconciliationView> reconcile(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam Long periodId) {
        return ApiResult.success(service.reconcileWithBalanceSheet(legalEntityId, periodId));
    }

    @GetMapping("/beppyo16-summary")
    public ApiResult<Beppyo16SummaryView> beppyo16(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam Long periodId) {
        return ApiResult.success(service.getBeppyo16Summary(legalEntityId, periodId));
    }

    @GetMapping("/export/csv")
    public void exportCsv(@RequestParam(required = false) Long legalEntityId,
                          @RequestParam(required = false) Long periodId,
                          @RequestParam(defaultValue = "utf8") String encoding,
                          HttpServletResponse response) throws IOException {
        String filename = URLEncoder.encode("fixed_assets.csv", StandardCharsets.UTF_8);
        boolean sjis = "sjis".equalsIgnoreCase(encoding) || "shift-jis".equalsIgnoreCase(encoding);
        response.setContentType("text/csv; charset=" + (sjis ? "Shift_JIS" : "UTF-8"));
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + filename);
        service.writeFixedAssetCsv(legalEntityId, periodId, encoding, response.getOutputStream());
    }

    @GetMapping("/export/pdf")
    public ResponseEntity<byte[]> exportPdf(@RequestParam(required = false) Long legalEntityId,
                                            @RequestParam(required = false) Long periodId) {
        byte[] pdf = service.buildFixedAssetPdf(legalEntityId, periodId);
        String filename = URLEncoder.encode("fixed_assets.pdf", StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + filename)
                .body(pdf);
    }

    @GetMapping("/deferrals")
    public ApiResult<List<DeferralView>> listDeferrals(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(service.listDeferrals(legalEntityId));
    }

    @PostMapping("/deferrals")
    public ApiResult<DeferralView> createDeferral(@Valid @RequestBody DeferralSaveRequest request) {
        return ApiResult.success(service.createDeferral(request));
    }

    @PutMapping("/deferrals/{id}")
    public ApiResult<DeferralView> updateDeferral(@PathVariable Long id,
                                                  @Valid @RequestBody DeferralSaveRequest request) {
        return ApiResult.success(service.updateDeferral(id, request));
    }

    @DeleteMapping("/deferrals/{id}")
    public ApiResult<Void> deleteDeferral(@PathVariable Long id) {
        service.deleteDeferral(id);
        return ApiResult.success(null);
    }

    @PostMapping("/deferrals/generate-drafts")
    public ApiResult<DeferralDraftRunResult> generateDeferralDrafts(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam String workMonth) {
        return ApiResult.success(service.generateDeferralDrafts(legalEntityId, workMonth));
    }
}
