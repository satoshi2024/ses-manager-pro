package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlBookDtos.TrialBalanceResponse;
import com.ses.dto.gl.GlJournalDtos.DraftView;
import com.ses.dto.gl.GlYearEndDtos.AccrualDraftRequest;
import com.ses.dto.gl.GlYearEndDtos.CarryForwardView;
import com.ses.dto.gl.GlYearEndDtos.ChecklistView;
import com.ses.dto.gl.GlYearEndDtos.ConsumptionTaxSummaryView;
import com.ses.dto.gl.GlYearEndDtos.FinalizePeriodRequest;
import com.ses.dto.gl.GlYearEndDtos.IncomeTaxDraftRequest;
import com.ses.dto.gl.GlYearEndDtos.StatementNotesView;
import com.ses.dto.gl.GlYearEndDtos.StatementVersionView;
import com.ses.dto.gl.GlYearEndDtos.StatementsBundleView;
import com.ses.dto.gl.GlYearEndDtos.TaxSettlementDraftRequest;
import com.ses.dto.gl.GlYearEndDtos.UnbilledRevenueCandidate;
import com.ses.service.gl.GlYearEndService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 決算整理・決算書・消費税集計・次期繰越（AC-12 #1576）REST API。 */
@RestController
@RequestMapping("/api/general-ledger/year-end")
@RequiredArgsConstructor
public class GlYearEndApiController {

    private final GlYearEndService yearEndService;

    @GetMapping("/checklist")
    public ApiResult<ChecklistView> checklist(@RequestParam(required = false) Long legalEntityId,
                                              @RequestParam Long periodId) {
        return ApiResult.success(yearEndService.getChecklist(legalEntityId, periodId));
    }

    @GetMapping("/unbilled-revenue-candidates")
    public ApiResult<List<UnbilledRevenueCandidate>> unbilledCandidates(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam Long periodId) {
        return ApiResult.success(yearEndService.listUnbilledRevenueCandidates(legalEntityId, periodId));
    }

    @PostMapping("/adjustments/accrual-draft")
    public ApiResult<DraftView> accrualDraft(@Valid @RequestBody AccrualDraftRequest request) {
        return ApiResult.success(yearEndService.createAccrualDraft(request));
    }

    @PostMapping("/adjustments/tax-settlement-draft")
    public ApiResult<DraftView> taxSettlementDraft(@Valid @RequestBody TaxSettlementDraftRequest request) {
        return ApiResult.success(yearEndService.createTaxSettlementDraft(request));
    }

    @PostMapping("/adjustments/income-tax-draft")
    public ApiResult<DraftView> incomeTaxDraft(@Valid @RequestBody IncomeTaxDraftRequest request) {
        return ApiResult.success(yearEndService.createIncomeTaxDraft(request));
    }

    @PostMapping("/adjustments/dividend-draft")
    public ApiResult<DraftView> dividendDraft(@Valid @RequestBody com.ses.dto.gl.GlYearEndDtos.DividendDraftRequest request) {
        return ApiResult.success(yearEndService.createDividendDraft(request));
    }

    @GetMapping("/trial-balance")
    public ApiResult<TrialBalanceResponse> trialBalance(@RequestParam(required = false) Long legalEntityId,
                                                        @RequestParam Long periodId,
                                                        @RequestParam(defaultValue = "true") boolean includeClosingAdj) {
        return ApiResult.success(yearEndService.getTrialBalance(legalEntityId, periodId, includeClosingAdj));
    }

    @GetMapping("/statements/preview")
    public ApiResult<StatementsBundleView> previewStatements(@RequestParam(required = false) Long legalEntityId,
                                                             @RequestParam Long periodId) {
        return ApiResult.success(yearEndService.previewStatements(legalEntityId, periodId));
    }

    @GetMapping("/statements/notes")
    public ApiResult<StatementNotesView> getNotes(@RequestParam(required = false) Long legalEntityId,
                                                  @RequestParam Long periodId) {
        return ApiResult.success(yearEndService.getNotes(legalEntityId, periodId));
    }

    @PutMapping("/statements/notes")
    public ApiResult<StatementNotesView> saveNotes(@RequestParam(required = false) Long legalEntityId,
                                                   @RequestParam Long periodId,
                                                   @RequestBody StatementNotesView notes) {
        return ApiResult.success(yearEndService.saveNotes(legalEntityId, periodId, notes));
    }

    @PostMapping("/statements/snapshot")
    public ApiResult<StatementVersionView> snapshot(@RequestParam(required = false) Long legalEntityId,
                                                    @RequestParam Long periodId) {
        return ApiResult.success(yearEndService.saveSnapshot(legalEntityId, periodId));
    }

    @GetMapping("/statements/versions")
    public ApiResult<List<StatementVersionView>> versions(@RequestParam(required = false) Long legalEntityId,
                                                          @RequestParam Long periodId) {
        return ApiResult.success(yearEndService.listStatementVersions(legalEntityId, periodId));
    }

    @GetMapping("/statements/{statementId}")
    public ApiResult<StatementsBundleView> getVersion(@PathVariable Long statementId) {
        return ApiResult.success(yearEndService.getStatementVersion(statementId));
    }

    @GetMapping("/statements/export/pdf")
    public ResponseEntity<byte[]> exportPdf(@RequestParam(required = false) Long legalEntityId,
                                            @RequestParam(required = false) Long periodId,
                                            @RequestParam(required = false) Long statementId) {
        byte[] pdf = yearEndService.buildStatementsPdf(legalEntityId, periodId, statementId);
        String filename = URLEncoder.encode("financial_statements.pdf", StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + filename)
                .body(pdf);
    }

    @GetMapping("/statements/export/csv")
    public void exportCsv(@RequestParam(required = false) Long legalEntityId,
                          @RequestParam(required = false) Long periodId,
                          @RequestParam(required = false) Long statementId,
                          @RequestParam(defaultValue = "utf8") String encoding,
                          HttpServletResponse response) throws IOException {
        String filename = URLEncoder.encode("financial_statements.csv", StandardCharsets.UTF_8);
        boolean sjis = "sjis".equalsIgnoreCase(encoding) || "shift-jis".equalsIgnoreCase(encoding);
        response.setContentType("text/csv; charset=" + (sjis ? "Shift_JIS" : "UTF-8"));
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + filename);
        yearEndService.writeStatementsCsv(legalEntityId, periodId, statementId, encoding, response.getOutputStream());
    }

    @GetMapping("/consumption-tax-summary")
    public ApiResult<ConsumptionTaxSummaryView> taxSummary(@RequestParam(required = false) Long legalEntityId,
                                                           @RequestParam Long periodId) {
        return ApiResult.success(yearEndService.getConsumptionTaxSummary(legalEntityId, periodId));
    }

    @GetMapping("/carry-forward")
    public ApiResult<CarryForwardView> getCarryForward(@RequestParam(required = false) Long legalEntityId,
                                                       @RequestParam Long periodId) {
        return ApiResult.success(yearEndService.getCarryForward(legalEntityId, periodId));
    }

    @PostMapping("/carry-forward/provisional")
    public ApiResult<CarryForwardView> provisionalCarryForward(@RequestParam(required = false) Long legalEntityId,
                                                               @RequestParam Long periodId) {
        return ApiResult.success(yearEndService.executeProvisionalCarryForward(legalEntityId, periodId));
    }

    @PostMapping("/finalize")
    public ApiResult<StatementsBundleView> finalizePeriod(@Valid @RequestBody FinalizePeriodRequest request) {
        return ApiResult.success(yearEndService.finalizeAndCarryForward(request));
    }
}
