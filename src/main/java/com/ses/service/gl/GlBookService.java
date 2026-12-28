package com.ses.service.gl;

import com.ses.dto.gl.GlBookDtos.GeneralLedgerResponse;
import com.ses.dto.gl.GlBookDtos.JournalFilter;
import com.ses.dto.gl.GlBookDtos.JournalPage;
import com.ses.dto.gl.GlBookDtos.ReconciliationDiagnostics;
import com.ses.dto.gl.GlBookDtos.SubledgerResponse;
import com.ses.dto.gl.GlBookDtos.TrialBalanceResponse;

import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDate;

/** 帳簿（仕訳帳・総勘定元帳・補助簿・試算表・CSV/PDF・照合点検）サービス。 */
public interface GlBookService {

    JournalPage searchJournal(JournalFilter filter);

    GeneralLedgerResponse getGeneralLedger(Long legalEntityId, Long accountId,
                                           LocalDate dateFrom, LocalDate dateTo, boolean includeClosingAdj);

    SubledgerResponse getSubledger(Long legalEntityId, String kind,
                                   LocalDate dateFrom, LocalDate dateTo, String partnerName);

    TrialBalanceResponse getTrialBalance(Long legalEntityId, LocalDate dateFrom, LocalDate dateTo,
                                         boolean includeClosingAdj);

    ReconciliationDiagnostics diagnose(Long legalEntityId, LocalDate dateTo);

    /** 仕訳帳 CSV を月次ストリームで出力する（UTF-8 BOM または Shift-JIS / MS932）。 */
    void writeJournalCsv(JournalFilter filter, String encoding, OutputStream out) throws IOException;

    /** 印刷用 PDF（JOURNAL / GENERAL_LEDGER / TRIAL_BALANCE）を生成する。 */
    byte[] buildJournalPdf(JournalFilter filter);

    byte[] buildGeneralLedgerPdf(Long legalEntityId, Long accountId,
                                 LocalDate dateFrom, LocalDate dateTo, boolean includeClosingAdj);

    byte[] buildTrialBalancePdf(Long legalEntityId, LocalDate dateFrom, LocalDate dateTo,
                                boolean includeClosingAdj);
}
