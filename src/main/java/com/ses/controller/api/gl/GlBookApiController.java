package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlBookDtos.GeneralLedgerResponse;
import com.ses.dto.gl.GlBookDtos.JournalFilter;
import com.ses.dto.gl.GlBookDtos.JournalPage;
import com.ses.dto.gl.GlBookDtos.ReconciliationDiagnostics;
import com.ses.dto.gl.GlBookDtos.SubledgerResponse;
import com.ses.dto.gl.GlBookDtos.TrialBalanceResponse;
import com.ses.service.gl.GlBookService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

/** 帳簿（AC-04 #1568）API。 */
@RestController
@RequestMapping("/api/general-ledger/books")
@RequiredArgsConstructor
public class GlBookApiController {

    private final GlBookService bookService;

    @GetMapping("/journal")
    public ApiResult<JournalPage> journal(@ModelAttribute JournalFilter filter) {
        return ApiResult.success(bookService.searchJournal(filter));
    }

    @GetMapping("/general-ledger")
    public ApiResult<GeneralLedgerResponse> generalLedger(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam Long accountId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(defaultValue = "true") boolean includeClosingAdj) {
        return ApiResult.success(bookService.getGeneralLedger(legalEntityId, accountId, dateFrom, dateTo, includeClosingAdj));
    }

    @GetMapping("/subledger")
    public ApiResult<SubledgerResponse> subledger(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam(defaultValue = "AR") String kind,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(required = false) String partnerName) {
        return ApiResult.success(bookService.getSubledger(legalEntityId, kind, dateFrom, dateTo, partnerName));
    }

    @GetMapping("/trial-balance")
    public ApiResult<TrialBalanceResponse> trialBalance(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(defaultValue = "true") boolean includeClosingAdj) {
        return ApiResult.success(bookService.getTrialBalance(legalEntityId, dateFrom, dateTo, includeClosingAdj));
    }

    @GetMapping("/diagnostics")
    public ApiResult<ReconciliationDiagnostics> diagnostics(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo) {
        return ApiResult.success(bookService.diagnose(legalEntityId, dateTo));
    }

    @GetMapping("/journal/export-csv")
    public void exportJournalCsv(@ModelAttribute JournalFilter filter,
                                 @RequestParam(defaultValue = "utf8bom") String encoding,
                                 HttpServletResponse response) throws IOException {
        boolean sjis = "sjis".equalsIgnoreCase(encoding) || "shift-jis".equalsIgnoreCase(encoding)
                || "ms932".equalsIgnoreCase(encoding);
        String filename = sjis ? "journal_sjis.csv" : "journal_utf8.csv";
        response.setContentType(sjis ? "text/csv; charset=Shift_JIS" : "text/csv; charset=UTF-8");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString());
        response.setHeader("X-Content-Type-Options", "nosniff");
        bookService.writeJournalCsv(filter, encoding, response.getOutputStream());
    }

    @GetMapping("/journal/pdf")
    public ResponseEntity<byte[]> journalPdf(@ModelAttribute JournalFilter filter) {
        return pdfResponse(bookService.buildJournalPdf(filter), "journal.pdf");
    }

    @GetMapping("/general-ledger/pdf")
    public ResponseEntity<byte[]> generalLedgerPdf(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam Long accountId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(defaultValue = "true") boolean includeClosingAdj) {
        return pdfResponse(bookService.buildGeneralLedgerPdf(legalEntityId, accountId, dateFrom, dateTo, includeClosingAdj),
                "general_ledger.pdf");
    }

    @GetMapping("/trial-balance/pdf")
    public ResponseEntity<byte[]> trialBalancePdf(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateFrom,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dateTo,
            @RequestParam(defaultValue = "true") boolean includeClosingAdj) {
        return pdfResponse(bookService.buildTrialBalancePdf(legalEntityId, dateFrom, dateTo, includeClosingAdj),
                "trial_balance.pdf");
    }

    private static ResponseEntity<byte[]> pdfResponse(byte[] bytes, String filename) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.APPLICATION_PDF)
                .body(bytes);
    }
}
