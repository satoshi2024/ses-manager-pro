package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.dispatch.DispatchAnnualReportDtos;
import com.ses.entity.DispatchAnnualReportSnapshot;
import com.ses.service.DispatchAnnualReportService;
import com.ses.service.dispatch.DispatchAnnualReportExcelService;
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

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 労働者派遣事業報告書（様式第11号）の集計API（#1028「派遣管理」の「事業報告」タブ）。
 * 到達可否はmenu・action権限（dispatch-management.*）とserviceのrole確認の両方で決まる。
 * 管理者とHRだけが読み書きでき、マネージャー・営業・要員は403。
 * 様式PDFへ直接は書かず、書き写し用Excelを出す。提出は会社が行う。
 */
@RestController
@RequestMapping("/api/dispatch-management/annual-report")
@RequiredArgsConstructor
public class DispatchAnnualReportApiController {

    private final DispatchAnnualReportService dispatchAnnualReportService;
    private final DispatchAnnualReportExcelService excelService;

    @GetMapping("/summary")
    public ApiResult<DispatchAnnualReportDtos.Summary> summary(
            @RequestParam Long officeId, @RequestParam int fiscalYear) {
        return ApiResult.success(dispatchAnnualReportService.summary(officeId, fiscalYear));
    }

    @PutMapping("/draft")
    public ApiResult<DispatchAnnualReportDtos.Summary> saveDraft(
            @Valid @RequestBody DispatchAnnualReportDtos.SaveRequest request) {
        return ApiResult.success(dispatchAnnualReportService.saveDraft(request));
    }

    @PostMapping("/confirm")
    public ApiResult<DispatchAnnualReportDtos.Snapshot> confirm(
            @Valid @RequestBody DispatchAnnualReportDtos.SaveRequest request) {
        return ApiResult.success(dispatchAnnualReportService.confirm(request));
    }

    @GetMapping("/snapshots")
    public ApiResult<List<DispatchAnnualReportDtos.Snapshot>> snapshots(
            @RequestParam(required = false) Long officeId,
            @RequestParam(required = false) Integer fiscalYear) {
        return ApiResult.success(dispatchAnnualReportService.listSnapshots(officeId, fiscalYear));
    }

    /** 書き写し用Excel。出力は監査ログに残る（金額は書かない）。 */
    @GetMapping("/snapshots/{id}/excel")
    public ResponseEntity<byte[]> excel(@PathVariable Long id) {
        DispatchAnnualReportSnapshot snapshot =
                dispatchAnnualReportService.requireSnapshotForExport(id);
        byte[] content = excelService.export(snapshot);
        String filename = "dispatch-annual-report-" + snapshot.getFiscalYear()
                + "-v" + snapshot.getVersionNo() + ".xlsx";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(filename, StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(content);
    }

    @PostMapping("/submissions")
    public ApiResult<DispatchAnnualReportDtos.Deadline> recordSubmission(
            @Valid @RequestBody DispatchAnnualReportDtos.SubmissionRequest request) {
        return ApiResult.success(dispatchAnnualReportService.recordSubmission(request));
    }

    @DeleteMapping("/submissions")
    public ApiResult<Void> deleteSubmission(@RequestParam Long officeId,
                                            @RequestParam int fiscalYear,
                                            @RequestParam String reportKind) {
        dispatchAnnualReportService.deleteSubmission(officeId, fiscalYear, reportKind);
        return ApiResult.success(null);
    }

    @PutMapping("/customers/{customerId}/related")
    public ApiResult<Void> setRelatedFlag(
            @PathVariable Long customerId,
            @Valid @RequestBody DispatchAnnualReportDtos.RelatedFlagRequest request) {
        dispatchAnnualReportService.setRelatedFlag(customerId, request.getRelated());
        return ApiResult.success(null);
    }

    @GetMapping("/classifications")
    public ApiResult<DispatchAnnualReportDtos.ClassificationOptions> classifications(
            @RequestParam Long officeId, @RequestParam int fiscalYear) {
        return ApiResult.success(
                dispatchAnnualReportService.classificationOptions(officeId, fiscalYear));
    }
}
