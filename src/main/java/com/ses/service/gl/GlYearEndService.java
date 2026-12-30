package com.ses.service.gl;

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

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

/** 決算整理・決算書・消費税集計・次期繰越（AC-12 #1576）サービス。 */
public interface GlYearEndService {

    ChecklistView getChecklist(Long legalEntityId, Long periodId);

    com.ses.dto.gl.GlBookDtos.TrialBalanceResponse getTrialBalance(Long legalEntityId, Long periodId, boolean includeClosingAdj);

    List<UnbilledRevenueCandidate> listUnbilledRevenueCandidates(Long legalEntityId, Long periodId);

    DraftView createAccrualDraft(AccrualDraftRequest request);

    DraftView createTaxSettlementDraft(TaxSettlementDraftRequest request);

    DraftView createIncomeTaxDraft(IncomeTaxDraftRequest request);

    /** 剰余金の配当の下書き。この下書きから計上した額だけを、株主資本等変動計算書の「剰余金の配当」に出す（#1611）。 */
    DraftView createDividendDraft(com.ses.dto.gl.GlYearEndDtos.DividendDraftRequest request);

    StatementsBundleView previewStatements(Long legalEntityId, Long periodId);

    StatementNotesView getNotes(Long legalEntityId, Long periodId);

    StatementNotesView saveNotes(Long legalEntityId, Long periodId, StatementNotesView notes);

    StatementVersionView saveSnapshot(Long legalEntityId, Long periodId);

    List<StatementVersionView> listStatementVersions(Long legalEntityId, Long periodId);

    StatementsBundleView getStatementVersion(Long statementId);

    ConsumptionTaxSummaryView getConsumptionTaxSummary(Long legalEntityId, Long periodId);

    CarryForwardView getCarryForward(Long legalEntityId, Long periodId);

    CarryForwardView executeProvisionalCarryForward(Long legalEntityId, Long periodId);

    StatementsBundleView finalizeAndCarryForward(FinalizePeriodRequest request);

    byte[] buildStatementsPdf(Long legalEntityId, Long periodId, Long statementId);

    void writeStatementsCsv(Long legalEntityId, Long periodId, Long statementId, String encoding, OutputStream out) throws IOException;
}
