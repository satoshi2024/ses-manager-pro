package com.ses.controller.api.gl;

import com.ses.common.result.ApiResult;
import com.ses.dto.gl.GlFoundationDtos.AccountSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.MasterHistoryView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.TaxCodeScheduleView;
import com.ses.dto.gl.GlFoundationDtos.TaxPreviewResponse;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlSetting;
import com.ses.service.gl.GlFoundationService;
import com.ses.service.gl.GlScopeService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** 会計帳簿土台API（AC-02 #1566）。 */
@RestController
@RequestMapping("/api/general-ledger")
@RequiredArgsConstructor
public class GlFoundationApiController {

    private final GlFoundationService foundationService;

    @GetMapping("/legal-entities")
    public ApiResult<List<GlScopeService.LegalEntityOption>> legalEntities() {
        return ApiResult.success(foundationService.listLegalEntities());
    }

    @GetMapping("/meta")
    public ApiResult<Map<String, Object>> meta() {
        return ApiResult.success(Map.of(
                "defaultFiscalYearStartMonth", foundationService.defaultFiscalYearStartMonth()
        ));
    }

    @GetMapping("/settings/current")
    public ApiResult<GlSetting> currentSetting(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return ApiResult.success(foundationService.getCurrentSetting(legalEntityId, asOf));
    }

    @GetMapping("/settings")
    public ApiResult<List<GlSetting>> listSettings(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(foundationService.listSettings(legalEntityId));
    }

    @PostMapping("/settings")
    public ApiResult<GlSetting> saveSetting(@Valid @RequestBody SettingSaveRequest request) {
        return ApiResult.success(foundationService.saveSetting(request));
    }

    @GetMapping("/periods")
    public ApiResult<List<GlPeriod>> listPeriods(@RequestParam(required = false) Long legalEntityId) {
        return ApiResult.success(foundationService.listPeriods(legalEntityId));
    }

    @PostMapping("/periods")
    public ApiResult<GlPeriod> createPeriod(@Valid @RequestBody PeriodSaveRequest request) {
        return ApiResult.success(foundationService.createPeriod(request));
    }

    @PutMapping("/periods/{id}")
    public ApiResult<GlPeriod> updatePeriod(@PathVariable Long id,
                                            @Valid @RequestBody PeriodSaveRequest request) {
        return ApiResult.success(foundationService.updatePeriod(id, request));
    }

    @GetMapping("/accounts")
    public ApiResult<List<AccountView>> listAccounts(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam(defaultValue = "false") boolean includeDisabled) {
        return ApiResult.success(foundationService.listAccounts(legalEntityId, includeDisabled));
    }

    @PostMapping("/accounts/initialize-defaults")
    public ApiResult<Map<String, Object>> initializeDefaultAccounts(@RequestParam Long legalEntityId) {
        int inserted = foundationService.initializeDefaultAccounts(legalEntityId);
        return ApiResult.success(Map.of("inserted", inserted));
    }

    @PostMapping("/accounts")
    public ApiResult<AccountView> createAccount(@Valid @RequestBody AccountSaveRequest request) {
        return ApiResult.success(foundationService.createAccount(request));
    }

    @PutMapping("/accounts/{id}")
    public ApiResult<AccountView> updateAccount(@PathVariable Long id,
                                                @Valid @RequestBody AccountSaveRequest request) {
        return ApiResult.success(foundationService.updateAccount(id, request));
    }

    @DeleteMapping("/accounts/{id}")
    public ApiResult<Void> deleteAccount(@PathVariable Long id,
                                         @RequestParam(required = false) String reason) {
        foundationService.deleteAccount(id, reason);
        return ApiResult.success(null);
    }

    @GetMapping("/tax-codes")
    public ApiResult<List<TaxCodeScheduleView>> listTaxCodes(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return ApiResult.success(foundationService.listTaxCodes(asOf));
    }

    @GetMapping("/tax-codes/preview")
    public ApiResult<TaxPreviewResponse> previewTax(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam String taxCode,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate transactionDate,
            @RequestParam BigDecimal amount,
            @RequestParam(defaultValue = "false") boolean inclusive) {
        return ApiResult.success(foundationService.previewTax(legalEntityId, taxCode, transactionDate, amount, inclusive));
    }

    @GetMapping("/master-history")
    public ApiResult<List<MasterHistoryView>> listMasterHistory(
            @RequestParam(required = false) Long legalEntityId,
            @RequestParam(required = false) String masterType,
            @RequestParam(defaultValue = "100") int limit) {
        return ApiResult.success(foundationService.listMasterHistory(legalEntityId, masterType, limit));
    }
}
