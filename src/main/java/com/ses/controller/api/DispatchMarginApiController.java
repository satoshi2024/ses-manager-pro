package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.dto.dispatch.DispatchMarginDtos;
import com.ses.entity.DispatchMarginSnapshot;
import com.ses.service.DispatchMarginService;
import com.ses.service.dispatch.DispatchMarginExportService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * マージン率等の情報提供API（#1027「派遣管理」の「情報提供」タブ）。
 * 到達可否はmenu・action権限（dispatch-management.*）とserviceのrole確認の両方で決まる。
 * 管理者とHRだけが読み書きでき、マネージャー・営業・要員は403。
 * ログインしないで見られる公開ページは作らない。
 */
@RestController
@RequestMapping("/api/dispatch-management/margin")
@RequiredArgsConstructor
public class DispatchMarginApiController {

    private final DispatchMarginService dispatchMarginService;
    private final DispatchMarginExportService exportService;

    @GetMapping("/wages")
    public ApiResult<List<DispatchMarginDtos.WageDto>> listWages(
            @RequestParam(required = false) String targetMonth,
            @RequestParam(required = false) Long engineerId) {
        return ApiResult.success(dispatchMarginService.listWages(targetMonth, engineerId));
    }

    @PostMapping("/wages")
    public ApiResult<DispatchMarginDtos.WageDto> createWage(
            @Valid @RequestBody DispatchMarginDtos.WageSaveRequest request) {
        return ApiResult.success(dispatchMarginService.createWage(request));
    }

    @PutMapping("/wages/{id}")
    public ApiResult<DispatchMarginDtos.WageDto> updateWage(
            @PathVariable Long id, @Valid @RequestBody DispatchMarginDtos.WageSaveRequest request) {
        return ApiResult.success(dispatchMarginService.updateWage(id, request));
    }

    @DeleteMapping("/wages/{id}")
    public ApiResult<Boolean> deleteWage(@PathVariable Long id) {
        dispatchMarginService.deleteWage(id);
        return ApiResult.success(true);
    }

    /** CSV取込の見本ダウンロード。 */
    @GetMapping("/wages/csv-template")
    public ResponseEntity<byte[]> wageCsvTemplate() {
        byte[] body = dispatchMarginService.wageCsvTemplate().getBytes(StandardCharsets.UTF_8);
        return download(body, "dispatch-wage-template.csv", MediaType.parseMediaType("text/csv;charset=UTF-8"));
    }

    @PostMapping("/wages/import")
    public ApiResult<DispatchMarginDtos.CsvImportResult> importWages(
            @RequestParam("file") MultipartFile file) throws IOException {
        return ApiResult.success(dispatchMarginService.importWagesCsv(file.getBytes()));
    }

    @GetMapping("/summary")
    public ApiResult<DispatchMarginDtos.SummaryDto> summary(
            @RequestParam Long officeId, @RequestParam int fiscalYear,
            @RequestParam(required = false) String workerCountBasis) {
        return ApiResult.success(dispatchMarginService.summary(officeId, fiscalYear, workerCountBasis));
    }

    @PostMapping("/snapshots")
    public ApiResult<DispatchMarginDtos.SnapshotDto> confirm(
            @Valid @RequestBody DispatchMarginDtos.ConfirmRequest request) {
        return ApiResult.success(dispatchMarginService.confirm(request));
    }

    @GetMapping("/snapshots")
    public ApiResult<List<DispatchMarginDtos.SnapshotDto>> listSnapshots(
            @RequestParam(required = false) Long officeId,
            @RequestParam(required = false) Integer fiscalYear) {
        return ApiResult.success(dispatchMarginService.listSnapshots(officeId, fiscalYear));
    }

    /** 公開の記録を足す・直す・消す（#1523）。versionは確定snapshotの版。 */
    @PostMapping("/snapshots/{id}/publications")
    public ApiResult<DispatchMarginDtos.SnapshotDto> addPublication(
            @PathVariable Long id, @Valid @RequestBody DispatchMarginDtos.PublicationRequest request) {
        return ApiResult.success(dispatchMarginService.addPublication(id, request));
    }

    @PutMapping("/snapshots/{id}/publications/{publicationId}")
    public ApiResult<DispatchMarginDtos.SnapshotDto> updatePublication(
            @PathVariable Long id, @PathVariable Long publicationId,
            @Valid @RequestBody DispatchMarginDtos.PublicationRequest request) {
        return ApiResult.success(dispatchMarginService.updatePublication(id, publicationId, request));
    }

    @DeleteMapping("/snapshots/{id}/publications/{publicationId}")
    public ApiResult<DispatchMarginDtos.SnapshotDto> deletePublication(
            @PathVariable Long id, @PathVariable Long publicationId, @RequestParam Integer version) {
        return ApiResult.success(dispatchMarginService.deletePublication(id, publicationId, version));
    }

    /** 貼り付けHTML断片・PDF・CSVの出力。個人名・派遣先名・個人の賃金は含まない。 */
    @GetMapping("/snapshots/{id}/export")
    public ResponseEntity<byte[]> export(@PathVariable Long id,
                                         @RequestParam(defaultValue = "html") String format) {
        DispatchMarginSnapshot snapshot = dispatchMarginService.requireSnapshot(id);
        String baseName = "dispatch-margin-" + snapshot.getFiscalYear() + "-v" + snapshot.getVersionNo();
        return switch (format) {
            case "html" -> download(exportService.htmlFragment(snapshot).getBytes(StandardCharsets.UTF_8),
                    baseName + ".html", MediaType.parseMediaType("text/html;charset=UTF-8"));
            case "csv" -> download(exportService.csv(snapshot), baseName + ".csv",
                    MediaType.parseMediaType("text/csv;charset=UTF-8"));
            case "pdf" -> download(exportService.pdf(snapshot), baseName + ".pdf", MediaType.APPLICATION_PDF);
            default -> throw BusinessException.of(400, "dispatchMargin.error.exportFormat");
        };
    }

    private ResponseEntity<byte[]> download(byte[] body, String fileName, MediaType contentType) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(contentType);
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(fileName, StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).body(body);
    }
}
