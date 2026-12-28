package com.ses.service.gl;

import com.ses.dto.gl.GlFoundationDtos.AccountSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.MasterHistoryView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.TaxCodeScheduleView;
import com.ses.dto.gl.GlFoundationDtos.TaxPreviewResponse;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlSetting;
import com.ses.entity.gl.GlTaxCode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** 会計帳簿土台（AC-02 #1566）のサービスインターフェース。 */
public interface GlFoundationService {

    List<GlScopeService.LegalEntityOption> listLegalEntities();

    GlSetting getCurrentSetting(Long legalEntityId, LocalDate asOf);

    List<GlSetting> listSettings(Long legalEntityId);

    GlSetting saveSetting(SettingSaveRequest request);

    List<GlPeriod> listPeriods(Long legalEntityId);

    GlPeriod createPeriod(PeriodSaveRequest request);

    GlPeriod updatePeriod(Long periodId, PeriodSaveRequest request);

    List<AccountView> listAccounts(Long legalEntityId, boolean includeDisabled);

    int initializeDefaultAccounts(Long legalEntityId);

    AccountView createAccount(AccountSaveRequest request);

    AccountView updateAccount(Long accountId, AccountSaveRequest request);

    void deleteAccount(Long accountId, String reason);

    List<TaxCodeScheduleView> listTaxCodes(LocalDate asOf);

    GlTaxCode resolveTaxCode(String tenantId, String code, LocalDate txDate);

    TaxPreviewResponse previewTax(Long legalEntityId, String taxCode, LocalDate txDate,
                                  BigDecimal amount, boolean inclusive);

    List<MasterHistoryView> listMasterHistory(Long legalEntityId, String masterType, int limit);

    int defaultFiscalYearStartMonth();
}
