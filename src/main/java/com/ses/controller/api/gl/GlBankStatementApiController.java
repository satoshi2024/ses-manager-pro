package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlBankStatementDtos.AccountSettingRequest;
import com.ses.dto.gl.GlBankStatementDtos.AccountView;
import com.ses.dto.gl.GlBankStatementDtos.ExcludeRequest;
import com.ses.dto.gl.GlBankStatementDtos.ImportView;
import com.ses.dto.gl.GlBankStatementDtos.LineView;
import com.ses.dto.gl.GlBankStatementDtos.MatchAccountRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchExistingRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchInvoiceRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchInvoicesRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchPaymentsRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchTransferRequest;
import com.ses.dto.gl.GlBankStatementDtos.PreviewView;
import com.ses.dto.gl.GlBankStatementDtos.ReconciliationView;
import com.ses.dto.gl.GlBankStatementDtos.RuleSaveRequest;
import com.ses.dto.gl.GlBankStatementDtos.RuleView;
import com.ses.dto.gl.GlBankStatementDtos.UnlinkRequest;
import com.ses.service.gl.GlBankStatementService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.format.annotation.DateTimeFormat;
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
import java.time.LocalDate;
import java.util.List;

/**
 * 銀行明細CSVの取込・対応づけ・残高照合 API（#1573）。
 * 既存の /api/general-ledger 配下のため、権限は general-ledger.*（V283）で判定する。
 */
@RestController
@RequestMapping("/api/general-ledger/bank-statements")
@RequiredArgsConstructor
public class GlBankStatementApiController {

    private final GlBankStatementService bankStatementService;

    @GetMapping("/accounts")
    public ApiResult<List<AccountView>> accounts(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(bankStatementService.listAccounts(legalEntityId));
    }

    @PutMapping("/accounts/{bankAccountId}/setting")
    public ApiResult<AccountView> updateAccountSetting(@PathVariable Long bankAccountId,
                                                       @RequestBody @Valid AccountSettingRequest request) {
        return ApiResult.success(bankStatementService.updateAccountSetting(bankAccountId, request));
    }

    /** 取込前の確認（確定するまで何も保存しない）。 */
    @PostMapping("/preview")
    public ApiResult<PreviewView> preview(@RequestParam Long bankAccountId,
                                          @RequestParam("file") MultipartFile file) {
        return ApiResult.success(bankStatementService.preview(bankAccountId, file));
    }

    @PostMapping("/import")
    public ApiResult<ImportView> importStatement(@RequestParam Long bankAccountId,
                                                 @RequestParam("file") MultipartFile file) {
        return ApiResult.success(bankStatementService.importStatement(bankAccountId, file));
    }

    @GetMapping("/imports")
    public ApiResult<List<ImportView>> imports(@RequestParam Long bankAccountId) {
        return ApiResult.success(bankStatementService.listImports(bankAccountId));
    }

    /** 取り込んだ元のfileを同じ中身で落とす。 */
    @GetMapping("/imports/{importId}/original")
    public ResponseEntity<Resource> downloadOriginal(@PathVariable Long importId) {
        GlBankStatementService.DownloadedOriginal downloaded = bankStatementService.downloadOriginal(importId);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(downloaded.originalName(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(downloaded.resource());
    }

    @GetMapping("/lines")
    public ApiResult<List<LineView>> lines(
            @RequestParam Long bankAccountId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false, defaultValue = "200") int limit) {
        return ApiResult.success(bankStatementService.listLines(bankAccountId, status, from, to, limit));
    }

    @PostMapping("/lines/{lineId}/match-invoice")
    public ApiResult<LineView> matchInvoice(@PathVariable Long lineId,
                                            @RequestBody @Valid MatchInvoiceRequest request) {
        return ApiResult.success(bankStatementService.matchInvoice(lineId, request));
    }

    /** 1 つの入金を複数の請求書・登録済みの入金へ分けて対応づける（#1858）。 */
    @PostMapping("/lines/{lineId}/match-invoices")
    public ApiResult<LineView> matchInvoices(@PathVariable Long lineId,
                                             @RequestBody @Valid MatchInvoicesRequest request) {
        return ApiResult.success(bankStatementService.matchInvoices(lineId, request));
    }

    @PostMapping("/lines/{lineId}/match-payments")
    public ApiResult<LineView> matchPayments(@PathVariable Long lineId,
                                             @RequestBody @Valid MatchPaymentsRequest request) {
        return ApiResult.success(bankStatementService.matchPayments(lineId, request));
    }

    @PostMapping("/lines/{lineId}/match-account")
    public ApiResult<LineView> matchAccount(@PathVariable Long lineId,
                                            @RequestBody @Valid MatchAccountRequest request) {
        return ApiResult.success(bankStatementService.matchAccount(lineId, request));
    }

    @PostMapping("/lines/{lineId}/match-transfer")
    public ApiResult<LineView> matchTransfer(@PathVariable Long lineId,
                                             @RequestBody @Valid MatchTransferRequest request) {
        return ApiResult.success(bankStatementService.matchTransfer(lineId, request));
    }

    @PostMapping("/lines/{lineId}/match-existing")
    public ApiResult<LineView> matchExisting(@PathVariable Long lineId,
                                             @RequestBody @Valid MatchExistingRequest request) {
        return ApiResult.success(bankStatementService.matchExisting(lineId, request));
    }

    @PostMapping("/lines/{lineId}/unlink")
    public ApiResult<LineView> unlink(@PathVariable Long lineId,
                                      @RequestBody(required = false) @Valid UnlinkRequest request) {
        return ApiResult.success(bankStatementService.unlinkLine(lineId, request));
    }

    @PostMapping("/lines/{lineId}/exclude")
    public ApiResult<LineView> exclude(@PathVariable Long lineId,
                                       @RequestBody @Valid ExcludeRequest request) {
        return ApiResult.success(bankStatementService.excludeLine(lineId, request));
    }

    @GetMapping("/rules")
    public ApiResult<List<RuleView>> rules(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(bankStatementService.listRules(legalEntityId));
    }

    @PostMapping("/rules")
    public ApiResult<RuleView> saveRule(@RequestBody @Valid RuleSaveRequest request) {
        return ApiResult.success(bankStatementService.saveRule(request));
    }

    @DeleteMapping("/rules/{ruleId}")
    public ApiResult<Void> deleteRule(@PathVariable Long ruleId) {
        bankStatementService.deleteRule(ruleId);
        return ApiResult.success(null);
    }

    @GetMapping("/reconciliation")
    public ApiResult<ReconciliationView> reconciliation(
            @RequestParam Long bankAccountId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return ApiResult.success(bankStatementService.reconcile(bankAccountId, asOf));
    }
}
