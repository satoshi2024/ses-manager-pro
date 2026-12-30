package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlEltaxAssetDtos.AssetUpdateRequest;
import com.ses.dto.gl.GlEltaxAssetDtos.AssetView;
import com.ses.dto.gl.GlEltaxAssetDtos.AssetsView;
import com.ses.dto.gl.GlEltaxAssetDtos.ExportRequest;
import com.ses.dto.gl.GlEtaxDtos.CodeSearchResult;
import com.ses.dto.gl.GlEtaxDtos.DetailRowRequest;
import com.ses.dto.gl.GlEtaxDtos.DetailView;
import com.ses.dto.gl.GlEtaxDtos.MappingDefaultsRequest;
import com.ses.dto.gl.GlEtaxDtos.MappingRow;
import com.ses.dto.gl.GlEtaxDtos.MappingSaveRequest;
import com.ses.dto.gl.GlEtaxDtos.Overview;
import com.ses.dto.gl.GlEtaxDtos.StatementCheck;
import com.ses.service.gl.eltax.GlEltaxAssetService;
import com.ses.service.gl.etax.GlEtaxDetailService;
import com.ses.service.gl.etax.GlEtaxStatementService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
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

import java.nio.charset.StandardCharsets;
import java.util.List;

/** 電子申告用のファイル: 財務諸表CSV（AC-13 #1577）と勘定科目内訳明細書CSV（AC-14 #1578）、償却資産の種類別明細書CSV（AC-16 #1580）のAPI。 */
@RestController
@RequestMapping("/api/general-ledger/etax")
@RequiredArgsConstructor
public class GlEtaxApiController {

    private final GlEtaxStatementService statementService;
    private final GlEtaxDetailService detailService;
    private final GlEltaxAssetService eltaxAssetService;

    @GetMapping
    public ApiResult<Overview> overview(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(statementService.overview(legalEntityId));
    }

    @GetMapping("/codes")
    public ApiResult<CodeSearchResult> codes(@RequestParam(required = false) String statementType,
                                             @RequestParam(required = false) String q) {
        return ApiResult.success(statementService.searchCodes(statementType, q));
    }

    @GetMapping("/mapping")
    public ApiResult<List<MappingRow>> mapping(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(statementService.mapping(legalEntityId));
    }

    @PutMapping("/mapping/{accountId}")
    public ApiResult<MappingRow> saveMapping(@PathVariable Long accountId,
                                             @Valid @RequestBody MappingSaveRequest request) {
        return ApiResult.success(statementService.saveMapping(accountId, request));
    }

    @PostMapping("/mapping/defaults")
    public ApiResult<Integer> applyDefaults(@Valid @RequestBody MappingDefaultsRequest request) {
        return ApiResult.success(statementService.applyDefaults(request.getLegalEntityId()));
    }

    @GetMapping("/statements/{statementId}/check")
    public ApiResult<StatementCheck> check(@PathVariable Long statementId,
                                           @RequestParam(defaultValue = "false") boolean renew) {
        return ApiResult.success(statementService.check(statementId, renew));
    }

    @GetMapping("/statements/{statementId}/download")
    public ResponseEntity<byte[]> download(@PathVariable Long statementId,
                                           @RequestParam(defaultValue = "ALL") String target,
                                           @RequestParam(defaultValue = "false") boolean renew) {
        GlEtaxStatementService.ExportFile file = statementService.export(statementId, target, renew);
        return file(file.fileName(), "text/csv; charset=Shift_JIS", file.content());
    }

    // ---- 勘定科目内訳明細書（#1578） ----

    @GetMapping("/details/{periodId}")
    public ApiResult<DetailView> details(@PathVariable Long periodId) {
        return ApiResult.success(detailService.view(periodId));
    }

    @PostMapping("/details/{periodId}/rows")
    public ApiResult<Void> saveRow(@PathVariable Long periodId, @Valid @RequestBody DetailRowRequest request) {
        detailService.saveRow(periodId, request);
        return ApiResult.success(null);
    }

    @DeleteMapping("/details/{periodId}/rows/{rowId}")
    public ApiResult<Void> deleteRow(@PathVariable Long periodId, @PathVariable Long rowId,
                                     @RequestParam(required = false) Integer version) {
        detailService.deleteRow(periodId, rowId, version);
        return ApiResult.success(null);
    }

    @PostMapping("/details/{periodId}/copy-previous")
    public ApiResult<Integer> copyPrevious(@PathVariable Long periodId) {
        return ApiResult.success(detailService.copyPrevious(periodId));
    }

    @GetMapping("/details/{periodId}/download")
    public ResponseEntity<byte[]> downloadDetails(@PathVariable Long periodId,
                                                  @RequestParam(defaultValue = "ALL") String target) {
        GlEtaxStatementService.ExportFile file = detailService.export(periodId, target);
        return file(file.fileName(), file.fileName().endsWith(".zip") ? "application/zip" : "text/csv; charset=Shift_JIS",
                file.content());
    }

    @GetMapping("/details/{periodId}/checklist/download")
    public ResponseEntity<byte[]> downloadChecklist(@PathVariable Long periodId) {
        GlEtaxStatementService.ExportFile file = detailService.checklist(periodId);
        return file(file.fileName(), "application/pdf", file.content());
    }

    // ---- 償却資産の種類別明細書（#1580） ----

    @GetMapping("/assets")
    public ApiResult<AssetsView> assets(@RequestParam(required = false) Long legalEntityId,
                                        @RequestParam(required = false) Integer year) {
        return ApiResult.success(eltaxAssetService.assets(legalEntityId, year));
    }

    @PostMapping("/assets/export")
    public ResponseEntity<byte[]> exportAssets(@Valid @RequestBody ExportRequest request) {
        GlEtaxStatementService.ExportFile file = eltaxAssetService.export(request);
        return file(file.fileName(), "text/csv; charset=Shift_JIS", file.content());
    }

    @PutMapping("/assets/{assetId}")
    public ApiResult<AssetView> updateAsset(@PathVariable Long assetId,
                                            @Valid @RequestBody AssetUpdateRequest request) {
        return ApiResult.success(eltaxAssetService.updateAsset(assetId, request));
    }

    static ResponseEntity<byte[]> file(String name, String contentType, byte[] content) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_TYPE, contentType)
                .body(content);
    }
}
