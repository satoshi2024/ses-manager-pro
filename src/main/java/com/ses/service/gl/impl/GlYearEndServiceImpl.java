package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.CsvUtils;
import com.ses.common.util.PdfFontUtils;
import com.ses.dto.gl.GlBankStatementDtos;
import com.ses.dto.gl.GlBookDtos.ReconciliationDiagnostics;
import com.ses.dto.gl.GlBookDtos.SubledgerGroup;
import com.ses.dto.gl.GlBookDtos.SubledgerResponse;
import com.ses.dto.gl.GlFixedAssetDtos.BsReconciliationView;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftView;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.gl.GlYearEndDtos.AccrualDraftRequest;
import com.ses.dto.gl.GlYearEndDtos.BalanceSheetView;
import com.ses.dto.gl.GlYearEndDtos.CarryForwardView;
import com.ses.dto.gl.GlYearEndDtos.ChecklistItem;
import com.ses.dto.gl.GlYearEndDtos.ChecklistView;
import com.ses.dto.gl.GlYearEndDtos.ConsumptionTaxRow;
import com.ses.dto.gl.GlYearEndDtos.ConsumptionTaxSummaryView;
import com.ses.dto.gl.GlYearEndDtos.EquityChangeRow;
import com.ses.dto.gl.GlYearEndDtos.EquityChangesView;
import com.ses.dto.gl.GlYearEndDtos.EquityColumn;
import com.ses.dto.gl.GlYearEndDtos.FinalizePeriodRequest;
import com.ses.dto.gl.GlYearEndDtos.IncomeStatementView;
import com.ses.dto.gl.GlYearEndDtos.IncomeTaxDraftRequest;
import com.ses.dto.gl.GlYearEndDtos.StatementLine;
import com.ses.dto.gl.GlYearEndDtos.StatementNotesView;
import com.ses.dto.gl.GlYearEndDtos.StatementValidationView;
import com.ses.dto.gl.GlYearEndDtos.StatementVersionView;
import com.ses.dto.gl.GlYearEndDtos.StatementsBundleView;
import com.ses.dto.gl.GlYearEndDtos.TaxSettlementDraftRequest;
import com.ses.dto.gl.GlYearEndDtos.UnbilledRevenueCandidate;
import com.ses.dto.gl.GlYearEndDtos.ValidationEquation;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.Invoice;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlCarryForward;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlFixedAsset;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlPeriodMonth;
import com.ses.entity.gl.GlSetting;
import com.ses.entity.gl.GlStatement;
import com.ses.entity.gl.GlStatementNote;
import com.ses.entity.gl.GlTaxCode;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlAutoJournalPendingMapper;
import com.ses.mapper.gl.GlBookMapper;
import com.ses.mapper.gl.GlCarryForwardMapper;
import com.ses.mapper.gl.GlDraftMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlFixedAssetMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.mapper.gl.GlPeriodMonthMapper;
import com.ses.mapper.gl.GlSettingMapper;
import com.ses.mapper.gl.GlStatementMapper;
import com.ses.mapper.gl.GlStatementNoteMapper;
import com.ses.mapper.gl.GlTaxCodeMapper;
import com.ses.service.gl.GlBankStatementService;
import com.ses.service.gl.GlBookService;
import com.ses.service.gl.GlCarryForwardReopenHook;
import com.ses.service.gl.GlConsumptionTaxCalculator;
import com.ses.service.gl.GlConsumptionTaxCalculator.TaxEstimate;
import com.ses.service.gl.GlConsumptionTaxCalculator.TaxLineAggregate;
import com.ses.service.gl.GlDefaultAccounts;
import com.ses.service.gl.GlDepreciationCalculator;
import com.ses.service.gl.GlEntryService;
import com.ses.service.gl.GlFixedAssetService;
import com.ses.service.gl.GlPeriodClosingService;
import com.ses.service.gl.GlRevenueDateResolver;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.GlTaxCalculator;
import com.ses.service.gl.GlYearEndService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.awt.Color;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 決算整理・決算書・消費税集計・次期繰越（AC-12 #1576）サービス実装。
 *
 * <p>根拠法令:</p>
 * <ul>
 *   <li>法人税法 74条（申告期限は期末翌日から2か月以内）</li>
 *   <li>法人税法施行規則 35条・57条（貸借対照表・損益計算書・株主資本等変動計算書等）</li>
 *   <li>会社計算規則 59条（計算書類・個別注記表）</li>
 *   <li>国税庁 No.6401 / No.6351 / No.6375（消費税全額控除判定・端数処理・税抜経理精算）</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class GlYearEndServiceImpl implements GlYearEndService, GlCarryForwardReopenHook {

    private static final Charset MS932 = Charset.forName("MS932");
    private static final Set<String> BOOK_ONLY_REASONS = Set.of("PUBLIC_TRANSIT", "BUSINESS_TRIP", "SMALL_AMOUNT");
    private static final String SRC_YEAR_END_TAX_SETTLEMENT = GlEntryService.SRC_YEAR_END_TAX_SETTLEMENT;
    private static final String SRC_YEAR_END_INCOME_TAX = GlEntryService.SRC_YEAR_END_INCOME_TAX;
    private static final String UNASSIGNED_SUBLEDGER_LABEL = "（補助未設定）";

    private final GlScopeService scopeService;
    private final GlPeriodMapper periodMapper;
    private final GlPeriodMonthMapper periodMonthMapper;
    private final GlSettingMapper settingMapper;
    private final GlAccountMapper accountMapper;
    private final GlBookMapper bookMapper;
    private final GlBookService bookService;
    private final GlEntryMapper entryMapper;
    private final GlEntryService entryService;
    private final GlDraftMapper draftMapper;
    private final GlAutoJournalPendingMapper pendingMapper;
    private final com.ses.mapper.gl.GlPostingRequestMapper postingRequestMapper;
    private final org.springframework.context.MessageSource messageSource;
    private final GlBankStatementService bankStatementService;
    private final GlFixedAssetService fixedAssetService;
    private final GlFixedAssetMapper fixedAssetMapper;
    private final GlPeriodClosingService periodClosingService;
    private final GlStatementMapper statementMapper;
    private final GlStatementNoteMapper noteMapper;
    private final GlCarryForwardMapper carryForwardMapper;
    private final GlTaxCodeMapper taxCodeMapper;
    private final InvoiceMapper invoiceMapper;
    private final ExpenseRequestMapper expenseRequestMapper;
    private final GlRevenueDateResolver revenueDateResolver;
    private final PdfFontUtils pdfFontUtils;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Override
    public ChecklistView getChecklist(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlPeriod period = requirePeriod(tenantId, entityId, periodId);

        List<ChecklistItem> items = new ArrayList<>();
        // 0. 前期が確定済みであること（高4・低1: 日付で前期を特定）
        GlPeriod prevPeriod = findPrevPeriod(tenantId, entityId, period);
        if (prevPeriod != null) {
            boolean prevFinal = "FINALIZED".equals(prevPeriod.getStatus());
            items.add(chk("PREV_PERIOD_FINALIZED", msg("gl.yearEnd.checklist.PREV_PERIOD_FINALIZED.label"), prevFinal,
                    prevFinal ? "OK" : "BLOCKER",
                    prevFinal ? msg("gl.yearEnd.checklist.detail.prevDone", prevPeriod.getName())
                            : msg("gl.yearEnd.checklist.detail.prevNotDone", prevPeriod.getName()),
                    null, prevFinal ? 0L : 1L, "/general-ledger/year-end"));
        }

        // 1. 全部の月を締めたか
        List<String> openMonths = new ArrayList<>();
        YearMonth cur = YearMonth.from(period.getStartDate());
        YearMonth endYm = YearMonth.from(period.getEndDate());
        long pendingTotal = 0;
        while (!cur.isAfter(endYm)) {
            String ymStr = cur.toString();
            GlPeriodMonth pm = periodMonthMapper.findWithoutLock(tenantId, entityId, ymStr);
            if (pm == null || "OPEN".equals(pm.getStatus())) {
                openMonths.add(ymStr);
            }
            pendingTotal += pendingMapper.countPending(tenantId, entityId, ymStr);
            cur = cur.plusMonths(1);
        }
        items.add(chk("ALL_MONTHS_CLOSED", msg("gl.yearEnd.checklist.ALL_MONTHS_CLOSED.label"), openMonths.isEmpty(),
                openMonths.isEmpty() ? "OK" : "BLOCKER",
                openMonths.isEmpty() ? msg("gl.yearEnd.checklist.detail.monthsClosed") : msg("gl.yearEnd.checklist.detail.monthsOpen", String.join(", ", openMonths)),
                null, (long) openMonths.size(), "/general-ledger/closing"));

        // 2. 止まった仕訳・下書きが無いこと
        long drafts = draftMapper.countByDateRange(tenantId, entityId, period.getStartDate(), period.getEndDate());
        items.add(chk("NO_PENDING_OR_DRAFTS", msg("gl.yearEnd.checklist.NO_PENDING_OR_DRAFTS.label"),
                pendingTotal == 0 && drafts == 0,
                (pendingTotal == 0 && drafts == 0) ? "OK" : "BLOCKER",
                msg("gl.yearEnd.checklist.detail.pendingDrafts", pendingTotal, drafts),
                null, pendingTotal + drafts, "/general-ledger/entries"));

        // 2b. 自動仕訳を作っている途中の依頼が無いこと（GL-R05）
        long inProgress = postingRequestMapper.countUnfinished(tenantId, entityId,
                YearMonth.from(period.getStartDate()).toString(), endYm.toString());
        items.add(chk("NO_POSTING_IN_PROGRESS",
                msg("gl.yearEnd.checklist.postingInProgress.label"), inProgress == 0,
                inProgress == 0 ? "OK" : "BLOCKER",
                msg("gl.yearEnd.checklist.postingInProgress.detail", inProgress),
                null, inProgress, "/general-ledger/closing"));

        // 3. 銀行残高照合（中4: 明細未取込かつ残高0はOK、未取込で残高ありは理由を明記し理由承認可とする）
        List<GlBankStatementDtos.AccountView> banks = bankStatementService.listAccounts(entityId);
        List<String> bankDiffs = new ArrayList<>();
        for (GlBankStatementDtos.AccountView b : banks) {
            if (b.getBankAccountId() == null) continue;
            GlBankStatementDtos.ReconciliationView rec = bankStatementService.reconcile(b.getBankAccountId(), period.getEndDate());
            if (rec == null) continue;
            String acctLabel = (b.getBankName() == null ? msg("gl.yearEnd.checklist.detail.bankAccountNo", b.getBankAccountId()) : b.getBankName());
            if (rec.getBankBalance() == null) {
                if (nz(rec.getGlBalance()).signum() != 0) {
                    bankDiffs.add(msg("gl.yearEnd.checklist.detail.bankNotImported", acctLabel, formatYen(rec.getGlBalance())));
                }
            } else if (!rec.isMatched()) {
                bankDiffs.add(msg("gl.yearEnd.checklist.detail.bankDiff", acctLabel, formatYen(rec.getDiff())));
            }
        }
        ChecklistItem bankItem = chk("BANK_RECONCILED", msg("gl.yearEnd.checklist.BANK_RECONCILED.label"), bankDiffs.isEmpty(),
                bankDiffs.isEmpty() ? "OK" : "BLOCKER",
                bankDiffs.isEmpty() ? (banks.isEmpty() ? msg("gl.yearEnd.checklist.detail.bankNone") : msg("gl.yearEnd.checklist.detail.bankAllMatch")) : String.join(" / ", bankDiffs),
                null, (long) bankDiffs.size(), "/general-ledger/bank-statements");
        bankItem.setOverridable(!bankDiffs.isEmpty());
        items.add(bankItem);

        // 4. 仮払金・仮受金 = 0
        BigDecimal advPay = nz(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, GlDefaultAccounts.CODE_ADVANCE_PAYMENT, period.getEndDate()));
        BigDecimal susRec = nz(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, GlDefaultAccounts.CODE_SUSPENSE_RECEIPT, period.getEndDate())).negate();
        boolean suspenseZero = advPay.signum() == 0 && susRec.signum() == 0;
        items.add(chk("SUSPENSE_ZERO", msg("gl.yearEnd.checklist.SUSPENSE_ZERO.label"), suspenseZero,
                suspenseZero ? "OK" : "BLOCKER",
                msg("gl.yearEnd.checklist.detail.suspense", formatYen(advPay), formatYen(susRec)),
                advPay.abs().add(susRec.abs()), null, "/general-ledger/books"));

        // 5. 残高の向きが逆の科目チェック（繰越利益剰余金の赤字は許容）
        List<Map<String, Object>> agg = bookMapper.aggregateTrialBalance(tenantId, entityId,
                period.getStartDate(), period.getEndDate(), true);
        Map<Long, Map<String, Object>> aggMap = agg.stream()
                .collect(Collectors.toMap(r -> asLong(col(r, "accountId")), r -> r));
        List<String> abnormal = new ArrayList<>();
        for (GlAccount a : listAccounts(tenantId, entityId)) {
            if (GlDefaultAccounts.CODE_RETAINED_EARNINGS.equals(a.getCode())) continue;
            Map<String, Object> m = aggMap.get(a.getId());
            if (m == null) continue;
            BigDecimal net = asBd(col(m, "priorDebit")).subtract(asBd(col(m, "priorCredit")))
                    .add(asBd(col(m, "periodDebit"))).subtract(asBd(col(m, "periodCredit")));
            BigDecimal signedNormal = "DEBIT".equals(a.getNormalBalance()) ? net : net.negate();
            if (signedNormal.signum() < 0) {
                abnormal.add(a.getCode() + " " + a.getName() + " (¥" + formatYen(signedNormal) + ")");
            }
        }
        ChecklistItem abnormalItem = chk("NO_ABNORMAL_BALANCE", msg("gl.yearEnd.checklist.NO_ABNORMAL_BALANCE.label"), abnormal.isEmpty(),
                abnormal.isEmpty() ? "OK" : "BLOCKER",
                abnormal.isEmpty() ? msg("gl.yearEnd.checklist.detail.normal") : String.join(" / ", abnormal),
                null, (long) abnormal.size(), "/general-ledger/books");
        abnormalItem.setOverridable(!abnormal.isEmpty());
        items.add(abnormalItem);

        // 6. 仕訳帳・試算表・売掛/買掛補助（科目ごとの取引先未設定残高なし）の一致（第3回低1）
        ReconciliationDiagnostics diag = bookService.diagnose(entityId, period.getEndDate());
        BigDecimal glAp2110 = nz(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, GlDefaultAccounts.CODE_AP, period.getEndDate())).negate();
        BigDecimal glAp2120 = nz(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, GlDefaultAccounts.CODE_ACCOUNTS_PAYABLE_OTHER, period.getEndDate())).negate();
        BigDecimal glAp = glAp2110.add(glAp2120);
        SubledgerResponse arSub = bookService.getSubledger(entityId, "AR", LocalDate.of(1970, 1, 1), period.getEndDate(), null);
        SubledgerResponse apSub = bookService.getSubledger(entityId, "AP", LocalDate.of(1970, 1, 1), period.getEndDate(), null);
        Map<String, BigDecimal> apSubByAcct = sumSubledgerByAccount(apSub);
        boolean apAcctMatch = glAp2110.compareTo(nz(apSubByAcct.get(GlDefaultAccounts.CODE_AP))) == 0
                && glAp2120.compareTo(nz(apSubByAcct.get(GlDefaultAccounts.CODE_ACCOUNTS_PAYABLE_OTHER))) == 0;
        List<String> unassignedParts = new ArrayList<>();
        BigDecimal unassignedAbsSum = BigDecimal.ZERO;
        for (SubledgerGroup g : safeGroups(arSub)) {
            if (UNASSIGNED_SUBLEDGER_LABEL.equals(g.getPartnerName()) && nz(g.getClosingBalance()).signum() != 0) {
                unassignedParts.add(g.getAccountCode() + " ¥" + formatYen(g.getClosingBalance()));
                unassignedAbsSum = unassignedAbsSum.add(nz(g.getClosingBalance()).abs());
            }
        }
        for (SubledgerGroup g : safeGroups(apSub)) {
            if (UNASSIGNED_SUBLEDGER_LABEL.equals(g.getPartnerName()) && nz(g.getClosingBalance()).signum() != 0) {
                unassignedParts.add(g.getAccountCode() + " ¥" + formatYen(g.getClosingBalance()));
                unassignedAbsSum = unassignedAbsSum.add(nz(g.getClosingBalance()).abs());
            }
        }
        boolean subOk = diag.isJournalTrialBalanceMatch() && diag.isSubledgerGlMatch()
                && apAcctMatch && unassignedParts.isEmpty();
        String subDetail;
        if (subOk) {
            subDetail = msg("gl.yearEnd.checklist.detail.subMatch", formatYen(diag.getGlArBalance()), formatYen(glAp));
        } else {
            List<String> parts = new ArrayList<>();
            if (!diag.isJournalTrialBalanceMatch()) {
                parts.add(msg("gl.yearEnd.checklist.detail.subJournal"));
            }
            if (!diag.isSubledgerGlMatch()) {
                parts.add(msg("gl.yearEnd.checklist.detail.subAr", formatYen(diag.getGlArBalance()), formatYen(diag.getSubledgerArBalance())));
            }
            if (!apAcctMatch) {
                parts.add(msg("gl.yearEnd.checklist.detail.subAp"));
            }
            if (!unassignedParts.isEmpty()) {
                parts.add(msg("gl.yearEnd.checklist.detail.subUnassigned", String.join(", ", unassignedParts)));
            }
            subDetail = String.join(" ・ ", parts);
        }
        items.add(chk("SUBLEDGER_MATCH", msg("gl.yearEnd.checklist.SUBLEDGER_MATCH.label"), subOk,
                subOk ? "OK" : "BLOCKER",
                subDetail,
                diag.getGlArBalance().subtract(diag.getSubledgerArBalance()).abs().add(unassignedAbsSum),
                null, "/general-ledger/books"));

        // 6b. 業務売掛残高と会計売掛金の一致（第3回中2: 未請求売上は1135未収収益、貸倒れ等の正当な差は理由付きで通過可）
        boolean hasAutoInv = bookMapper.countAutoInvoiceEntries(tenantId, entityId) > 0;
        if (!hasAutoInv) {
            items.add(chk("BUSINESS_AR_MATCH", msg("gl.yearEnd.checklist.BUSINESS_AR_MATCH.label"), true, "OK",
                    msg("gl.yearEnd.checklist.detail.arNotUsed"), BigDecimal.ZERO, null, "/general-ledger/books"));
        } else if (diag.isBusinessArMatch()) {
            items.add(chk("BUSINESS_AR_MATCH", msg("gl.yearEnd.checklist.BUSINESS_AR_MATCH.label"), true, "OK",
                    msg("gl.yearEnd.checklist.detail.arMatch", formatYen(diag.getBusinessArTotal()), formatYen(diag.getGlArBalance())),
                    BigDecimal.ZERO, null, "/general-ledger/books"));
        } else {
            BigDecimal arDiff = diag.getBusinessArTotal().subtract(diag.getGlArBalance());
            ChecklistItem arItem = chk("BUSINESS_AR_MATCH", msg("gl.yearEnd.checklist.BUSINESS_AR_MATCH.label"), false, "BLOCKER",
                    msg("gl.yearEnd.checklist.detail.arDiff", formatYen(diag.getBusinessArTotal()), formatYen(diag.getGlArBalance()), formatYen(arDiff)),
                    arDiff, (long) diag.getArMismatches().size(), "/general-ledger/books");
            arItem.setOverridable(true);
            items.add(arItem);
        }

        // 7. 固定資産・繰延資産台帳と貸借対照表の一致
        BsReconciliationView faRec = fixedAssetService.reconcileWithBalanceSheet(entityId, periodId);
        items.add(chk("FIXED_ASSET_MATCH", msg("gl.yearEnd.checklist.FIXED_ASSET_MATCH.label"), faRec.isAllMatched(),
                faRec.isAllMatched() ? "OK" : "BLOCKER",
                msg("gl.yearEnd.checklist.detail.fixedAsset", formatYen(faRec.getTotalLedgerBookValue()), formatYen(faRec.getTotalGlBalance())),
                faRec.getTotalLedgerBookValue().subtract(faRec.getTotalGlBalance()), null, "/general-ledger/fixed-assets"));

        ChecklistView v = new ChecklistView();
        v.setLegalEntityId(entityId);
        v.setPeriodId(periodId);
        v.setPeriodName(period.getName());
        v.setStartDate(period.getStartDate());
        v.setEndDate(period.getEndDate());
        v.setPeriodStatus(period.getStatus());
        v.setTaxFilingDeadline(computeTaxFilingDeadline(period.getEndDate()));
        v.setAllOk(items.stream().noneMatch(i -> "BLOCKER".equals(i.getLevel())));
        v.setItems(items);
        return v;
    }

    @Override
    public com.ses.dto.gl.GlBookDtos.TrialBalanceResponse getTrialBalance(Long legalEntityId, Long periodId, boolean includeClosingAdj) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlPeriod p = requirePeriod(tenantId, entityId, periodId);
        return bookService.getTrialBalance(entityId, p.getStartDate(), p.getEndDate(), includeClosingAdj);
    }

    @Override
    public List<UnbilledRevenueCandidate> listUnbilledRevenueCandidates(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlPeriod period = requirePeriod(tenantId, entityId, periodId);

        List<Invoice> invoices = invoiceMapper.selectList(new LambdaQueryWrapper<Invoice>()
                .eq(Invoice::getLegalEntityId, entityId)
                .eq(Invoice::getDeletedFlag, 0)
                .eq(Invoice::getInvoiceType, "NORMAL")
                .eq(Invoice::getStatus, "未送付"));
        List<UnbilledRevenueCandidate> out = new ArrayList<>();
        for (Invoice inv : invoices) {
            GlRevenueDateResolver.Resolution res = revenueDateResolver.resolveInvoiceDate(inv, tenantId);
            LocalDate revDate = res.ok() ? res.date() : inv.getIssuedDate();
            if (revDate == null || revDate.isAfter(period.getEndDate())) continue;
            long posted = entryMapper.selectCount(new LambdaQueryWrapper<GlEntry>()
                    .eq(GlEntry::getTenantId, tenantId)
                    .eq(GlEntry::getLegalEntityId, entityId)
                    .eq(GlEntry::getSourceType, "INVOICE")
                    .eq(GlEntry::getSourceId, inv.getId()));
            if (posted > 0) continue;
            UnbilledRevenueCandidate c = new UnbilledRevenueCandidate();
            c.setInvoiceId(inv.getId());
            c.setInvoiceNo(inv.getInvoiceNo());
            c.setRevenueDate(revDate);
            c.setSubtotal(nz(inv.getSubtotal()));
            c.setTaxAmount(nz(inv.getTax()));
            c.setTotal(nz(inv.getTotal()));
            c.setStatus(inv.getStatus());
            out.add(c);
        }
        return out;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DraftView createAccrualDraft(AccrualDraftRequest req) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(req.getLegalEntityId());
        GlPeriod period = requirePeriod(tenantId, entityId, req.getPeriodId());
        assertNotFinalized(period);
        if (!GlTaxCalculator.isPositiveWholeYen(req.getAmount())) {
            throw BusinessException.of(400, "error.gl.entry.amountMustBePositiveYen");
        }
        requireAccount(tenantId, entityId, req.getDebitAccountId());
        requireAccount(tenantId, entityId, req.getCreditAccountId());
        BigDecimal amt = req.getAmount().setScale(0, RoundingMode.UNNECESSARY);
        String pName = blankToNull(req.getPartnerName());

        DraftSaveRequest dr = new DraftSaveRequest();
        dr.setLegalEntityId(entityId);
        dr.setTransactionDate(period.getEndDate());
        dr.setEntryType("CLOSING_ADJ");
        dr.setSummary(req.getSummary().trim());
        dr.setLines(List.of(
                line("DEBIT", req.getDebitAccountId(), amt, pName, "OUT_OF_SCOPE", req.getSummary().trim()),
                line("CREDIT", req.getCreditAccountId(), amt, pName, "OUT_OF_SCOPE", req.getSummary().trim())
        ));
        return entryService.createDraft(dr);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public DraftView createTaxSettlementDraft(TaxSettlementDraftRequest req) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(req.getLegalEntityId());
        // 期の行を先に lock し、数えるのはその後にする（同時に押しても 1 件だけ作る。GL-R07）
        GlPeriod period = lockPeriod(tenantId, entityId, req.getPeriodId());
        assertNotFinalized(period);
        // 中2: 消費税精算は科目ではなく source_type で二重作成を判定する（税行を含む手動の決算整理仕訳を阻害しない）
        if (bookMapper.countActiveDraftsBySourceType(tenantId, entityId, SRC_YEAR_END_TAX_SETTLEMENT, period.getId()) > 0
                || bookMapper.countActiveEntriesBySourceType(tenantId, entityId, SRC_YEAR_END_TAX_SETTLEMENT, period.getId()) > 0) {
            throw BusinessException.of(409, "error.gl.yearEnd.taxSettlementAlreadyExists");
        }
        GlSetting setting = settingMapper.selectEffective(tenantId, entityId, period.getEndDate());
        boolean exclusive = setting == null || "EXCLUSIVE".equals(setting.getTaxAccountingMethod());
        Map<String, GlAccount> byCode = accountsByCode(tenantId, entityId);
        List<LineRequest> lines = new ArrayList<>();

        if (!exclusive) {
            ConsumptionTaxSummaryView summary = getConsumptionTaxSummary(entityId, req.getPeriodId());
            BigDecimal payable = req.getOverridePayableAmount() != null
                    ? req.getOverridePayableAmount()
                    : (summary.getEstimate().estimatedTotalTax() != null ? summary.getEstimate().estimatedTotalTax() : BigDecimal.ZERO);
            payable = payable.setScale(0, RoundingMode.DOWN);
            if (payable.signum() == 0) {
                throw BusinessException.of(400, "error.gl.yearEnd.taxSettlementZero");
            }
            if (payable.signum() > 0) {
                lines.add(line("DEBIT", reqByCode(byCode, GlDefaultAccounts.CODE_TAXES_AND_DUES).getId(), payable, null, "OUT_OF_SCOPE", "消費税等"));
                lines.add(line("CREDIT", reqByCode(byCode, GlDefaultAccounts.CODE_CONSUMPTION_TAX_PAYABLE).getId(), payable, null, "OUT_OF_SCOPE", "未払消費税等"));
            } else {
                BigDecimal refund = payable.negate();
                lines.add(line("DEBIT", reqByCode(byCode, GlDefaultAccounts.CODE_TAX_REFUND_RECEIVABLE).getId(), refund, null, "OUT_OF_SCOPE", "未収消費税等"));
                lines.add(line("CREDIT", reqByCode(byCode, GlDefaultAccounts.CODE_MISC_INCOME).getId(), refund, null, "OUT_OF_SCOPE", "消費税還付金"));
            }
        } else {
            // 税抜経理: 仮受消費税等（貸方残）と仮払消費税等（借方残）を相殺して0にし、差額を未払/未収、端数を雑収入/雑損失へ
            BigDecimal outputBal = nz(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, GlDefaultAccounts.CODE_OUTPUT_TAX, period.getEndDate())).negate();
            BigDecimal inputBal = nz(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, GlDefaultAccounts.CODE_INPUT_TAX, period.getEndDate()));
            BigDecimal rawNet = outputBal.subtract(inputBal);
            if (outputBal.signum() == 0 && inputBal.signum() == 0) {
                throw BusinessException.of(400, "error.gl.yearEnd.taxSettlementZero");
            }
            if (outputBal.signum() > 0) {
                lines.add(line("DEBIT", reqByCode(byCode, GlDefaultAccounts.CODE_OUTPUT_TAX).getId(), outputBal, null, null, "仮受消費税等精算"));
            } else if (outputBal.signum() < 0) {
                lines.add(line("CREDIT", reqByCode(byCode, GlDefaultAccounts.CODE_OUTPUT_TAX).getId(), outputBal.negate(), null, null, "仮受消費税等精算"));
            }
            if (inputBal.signum() > 0) {
                lines.add(line("CREDIT", reqByCode(byCode, GlDefaultAccounts.CODE_INPUT_TAX).getId(), inputBal, null, null, "仮払消費税等精算"));
            } else if (inputBal.signum() < 0) {
                lines.add(line("DEBIT", reqByCode(byCode, GlDefaultAccounts.CODE_INPUT_TAX).getId(), inputBal.negate(), null, null, "仮払消費税等精算"));
            }

            BigDecimal targetPayable;
            if (req.getOverridePayableAmount() != null) {
                targetPayable = req.getOverridePayableAmount().setScale(0, RoundingMode.DOWN);
            } else {
                ConsumptionTaxSummaryView summary = getConsumptionTaxSummary(entityId, req.getPeriodId());
                if (summary.getEstimate().fullDeductionEligible() && summary.getEstimate().estimatedTotalTax() != null) {
                    targetPayable = summary.getEstimate().estimatedTotalTax();
                } else {
                    targetPayable = rawNet;
                }
            }
            if (targetPayable.signum() > 0) {
                lines.add(line("CREDIT", reqByCode(byCode, GlDefaultAccounts.CODE_CONSUMPTION_TAX_PAYABLE).getId(), targetPayable, null, "OUT_OF_SCOPE", "未払消費税等"));
            } else if (targetPayable.signum() < 0) {
                lines.add(line("DEBIT", reqByCode(byCode, GlDefaultAccounts.CODE_TAX_REFUND_RECEIVABLE).getId(), targetPayable.negate(), null, "OUT_OF_SCOPE", "未収消費税等"));
            }
            BigDecimal diff = rawNet.subtract(targetPayable);
            if (diff.signum() > 0) {
                lines.add(line("CREDIT", reqByCode(byCode, GlDefaultAccounts.CODE_MISC_INCOME).getId(), diff, null, "OUT_OF_SCOPE", "消費税精算端数差額"));
            } else if (diff.signum() < 0) {
                lines.add(line("DEBIT", reqByCode(byCode, GlDefaultAccounts.CODE_MISC_LOSS).getId(), diff.negate(), null, "OUT_OF_SCOPE", "消費税精算端数差額"));
            }
        }

        DraftSaveRequest dr = new DraftSaveRequest();
        dr.setLegalEntityId(entityId);
        dr.setTransactionDate(period.getEndDate());
        dr.setEntryType("CLOSING_ADJ");
        dr.setSummary("消費税等の決算精算（" + period.getName() + "）");
        dr.setLines(lines);
        return entryService.createDraftWithSource(dr, SRC_YEAR_END_TAX_SETTLEMENT, period.getId(), "TAX_SETTLEMENT");
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public DraftView createIncomeTaxDraft(IncomeTaxDraftRequest req) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(req.getLegalEntityId());
        // 期の行を先に lock し、数えるのはその後にする（同時に押しても 1 件だけ作る。GL-R07）
        GlPeriod period = lockPeriod(tenantId, entityId, req.getPeriodId());
        assertNotFinalized(period);
        // 中2: 法人税等も source_type で二重作成を判定する
        if (bookMapper.countActiveDraftsBySourceType(tenantId, entityId, SRC_YEAR_END_INCOME_TAX, period.getId()) > 0
                || bookMapper.countActiveEntriesBySourceType(tenantId, entityId, SRC_YEAR_END_INCOME_TAX, period.getId()) > 0) {
            throw BusinessException.of(409, "error.gl.yearEnd.incomeTaxAlreadyExists");
        }
        if (!GlTaxCalculator.isPositiveWholeYen(req.getTaxAmount())) {
            throw BusinessException.of(400, "error.gl.entry.amountMustBePositiveYen");
        }
        Map<String, GlAccount> byCode = accountsByCode(tenantId, entityId);
        BigDecimal amt = req.getTaxAmount().setScale(0, RoundingMode.UNNECESSARY);
        String summary = (req.getSummary() == null || req.getSummary().isBlank())
                ? "法人税・住民税及び事業税の計上（" + period.getName() + "）" : req.getSummary().trim();
        DraftSaveRequest dr = new DraftSaveRequest();
        dr.setLegalEntityId(entityId);
        dr.setTransactionDate(period.getEndDate());
        dr.setEntryType("CLOSING_ADJ");
        dr.setSummary(summary);
        dr.setLines(List.of(
                line("DEBIT", reqByCode(byCode, GlDefaultAccounts.CODE_INCOME_TAX_EXPENSE).getId(), amt, null, "OUT_OF_SCOPE", "法人税等"),
                line("CREDIT", reqByCode(byCode, GlDefaultAccounts.CODE_INCOME_TAX_PAYABLE).getId(), amt, null, "OUT_OF_SCOPE", "未払法人税等")
        ));
        return entryService.createDraftWithSource(dr, SRC_YEAR_END_INCOME_TAX, period.getId(), "INCOME_TAX");
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public DraftView createDividendDraft(com.ses.dto.gl.GlYearEndDtos.DividendDraftRequest req) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(req.getLegalEntityId());
        GlPeriod period = lockPeriod(tenantId, entityId, req.getPeriodId());
        assertNotFinalized(period);
        // 配当は期の中に何度あってもよい（中間配当など）ため、件数では断らない
        if (!GlTaxCalculator.isPositiveWholeYen(req.getAmount())) {
            throw BusinessException.of(400, "error.gl.entry.amountMustBePositiveYen");
        }
        if (req.getTransactionDate().isBefore(period.getStartDate()) || req.getTransactionDate().isAfter(period.getEndDate())) {
            throw BusinessException.of(400, "error.gl.yearEnd.dividendDateOutOfPeriod");
        }
        GlAccount credit = requireAccount(tenantId, entityId, req.getCreditAccountId());
        if (!"ASSET".equals(credit.getCategory()) && !"LIABILITY".equals(credit.getCategory())) {
            throw BusinessException.of(400, "error.gl.yearEnd.dividendAccountInvalid");
        }
        BigDecimal amt = req.getAmount().setScale(0, RoundingMode.UNNECESSARY);
        DraftSaveRequest dr = new DraftSaveRequest();
        dr.setLegalEntityId(entityId);
        dr.setTransactionDate(req.getTransactionDate());
        dr.setEntryType("NORMAL");
        dr.setSummary(req.getSummary() == null || req.getSummary().isBlank()
                ? "剰余金の配当（" + period.getName() + "）" : req.getSummary().trim());
        dr.setLines(List.of(
                line("DEBIT", reqByCode(accountsByCode(tenantId, entityId), GlDefaultAccounts.CODE_RETAINED_EARNINGS).getId(),
                        amt, null, "OUT_OF_SCOPE", "剰余金の配当"),
                line("CREDIT", credit.getId(), amt, null, "OUT_OF_SCOPE", "剰余金の配当")));
        return entryService.createDraftWithSource(dr, GlEntryService.SRC_DIVIDEND, period.getId(), "DIVIDEND");
    }

    @Override
    public StatementsBundleView previewStatements(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlPeriod period = requirePeriod(tenantId, entityId, periodId);
        StatementsBundleView preview = buildBundleInternal(tenantId, entityId, period, null, "PREVIEW", null, null);
        // 編集の元になる版は、今の内容を見る時だけ付ける（スナップショットの内容を変えない。#1780）
        preview.getNotes().setVersion(currentNotesVersion(tenantId, entityId, period.getId()));
        return preview;
    }

    @Override
    public StatementNotesView getNotes(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlPeriod period = requirePeriod(tenantId, entityId, periodId);
        StatementNotesView notes = loadOrDefaultNotes(tenantId, entityId, period);
        notes.setVersion(currentNotesVersion(tenantId, entityId, period.getId()));
        return notes;
    }

    private GlStatementNote findNotes(String tenantId, Long entityId, Long periodId) {
        return noteMapper.selectOne(new LambdaQueryWrapper<GlStatementNote>()
                .eq(GlStatementNote::getTenantId, tenantId)
                .eq(GlStatementNote::getLegalEntityId, entityId)
                .eq(GlStatementNote::getPeriodId, periodId));
    }

    private Integer currentNotesVersion(String tenantId, Long entityId, Long periodId) {
        GlStatementNote existing = findNotes(tenantId, entityId, periodId);
        return existing == null ? null : existing.getVersion();
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public StatementNotesView saveNotes(Long legalEntityId, Long periodId, StatementNotesView notes) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        // 期の行で直列にし、最初の保存が重なっても一意キーの重複（500）にしない（GL-R18）
        GlPeriod period = lockPeriod(tenantId, entityId, periodId);
        assertNotFinalized(period);
        GlStatementNote existing = findNotes(tenantId, entityId, periodId);
        // 画面を開いた後にほかの人が保存していたら、黙って上書きしない（#1780）
        if (!java.util.Objects.equals(existing == null ? null : existing.getVersion(), notes.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        notes.setVersion(null);
        String json = toJson(notes);
        if (existing == null) {
            GlStatementNote n = new GlStatementNote();
            n.setTenantId(tenantId);
            n.setLegalEntityId(entityId);
            n.setPeriodId(periodId);
            n.setNotesJson(json);
            n.setUpdatedBy(scopeService.currentUserId());
            n.setVersion(0);
            noteMapper.insert(n);
            notes.setVersion(n.getVersion());
        } else {
            existing.setNotesJson(json);
            existing.setUpdatedBy(scopeService.currentUserId());
            if (noteMapper.updateById(existing) != 1) {
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
            notes.setVersion(existing.getVersion());
        }
        return notes;
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public StatementVersionView saveSnapshot(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        // 版の番号（最大+1）が重ならないよう、期の行で直列にする（GL-R18）
        GlPeriod period = lockPeriod(tenantId, entityId, periodId);
        StatementsBundleView bundle = buildBundleInternal(tenantId, entityId, period, null, "SNAPSHOT", null, null);
        ConsumptionTaxSummaryView taxSummary = getConsumptionTaxSummary(entityId, periodId);
        GlStatement saved = insertStatementSnapshot(tenantId, entityId, period, bundle, taxSummary, "SNAPSHOT");
        return toVersionView(saved);
    }

    @Override
    public List<StatementVersionView> listStatementVersions(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        requirePeriod(tenantId, entityId, periodId);
        return statementMapper.selectList(new LambdaQueryWrapper<GlStatement>()
                        .eq(GlStatement::getTenantId, tenantId)
                        .eq(GlStatement::getLegalEntityId, entityId)
                        .eq(GlStatement::getPeriodId, periodId)
                        .orderByDesc(GlStatement::getVersionNo))
                .stream().map(this::toVersionView).toList();
    }

    @Override
    public StatementsBundleView getStatementVersion(Long statementId) {
        String tenantId = scopeService.requireTenantId();
        GlStatement s = statementMapper.selectById(statementId);
        if (s == null || !Objects.equals(tenantId, s.getTenantId())) {
            throw BusinessException.of(404, "error.gl.yearEnd.statementNotFound");
        }
        scopeService.assertEntityAccess(s.getTenantId(), s.getLegalEntityId());
        GlPeriod p = periodMapper.selectById(s.getPeriodId());
        StatementsBundleView v = new StatementsBundleView();
        v.setStatementId(s.getId());
        v.setVersionNo(s.getVersionNo());
        v.setStatementStatus(s.getStatementStatus());
        v.setLegalEntityId(s.getLegalEntityId());
        v.setPeriodId(s.getPeriodId());
        v.setPeriodName(p == null ? "" : p.getName());
        v.setStartDate(p == null ? null : p.getStartDate());
        v.setEndDate(p == null ? null : p.getEndDate());
        v.setOutsourcingDisplaySection(s.getOutsourcingDisplaySection());
        v.setTaxAccountingMethod(s.getTaxAccountingMethod());
        v.setGeneratedAt(s.getGeneratedAt());
        v.setGeneratedByName(s.getGeneratedByName());
        v.setBalanceSheet(fromJson(s.getBsJson(), BalanceSheetView.class));
        v.setIncomeStatement(fromJson(s.getPlJson(), IncomeStatementView.class));
        v.setEquityChanges(fromJson(s.getSceJson(), EquityChangesView.class));
        v.setNotes(fromJson(s.getNotesJson(), StatementNotesView.class));
        v.setValidation(fromJson(s.getValidationJson(), StatementValidationView.class));
        return v;
    }

    @Override
    public ConsumptionTaxSummaryView getConsumptionTaxSummary(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlPeriod period = requirePeriod(tenantId, entityId, periodId);
        GlSetting setting = settingMapper.selectEffective(tenantId, entityId, period.getEndDate());
        boolean exclusive = setting == null || "EXCLUSIVE".equals(setting.getTaxAccountingMethod());
        String taxMethod = exclusive ? "EXCLUSIVE" : "INCLUSIVE";
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(setting == null ? "DOWN" : setting.getTaxRoundingMode());

        // 税区分マスタ（国税・地方税率の参照用）
        List<GlTaxCode> taxCodes = taxCodeMapper.selectList(new LambdaQueryWrapper<GlTaxCode>()
                .eq(GlTaxCode::getTenantId, tenantId));
        Map<String, List<GlTaxCode>> tcMap = taxCodes.stream().collect(Collectors.groupingBy(GlTaxCode::getCode));

        List<Map<String, Object>> lines = bookMapper.selectTaxLinesForPeriod(
                tenantId, entityId, period.getStartDate(), period.getEndDate());

        // 経費申請の帳簿のみ特例を一括取得
        Set<Long> expIds = lines.stream()
                .filter(l -> "EXPENSE_REQUEST".equals(Objects.toString(col(l, "sourceType"), "")))
                .map(l -> asLong(col(l, "sourceId")))
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> expReasonMap = new HashMap<>();
        if (!expIds.isEmpty()) {
            for (ExpenseRequest er : expenseRequestMapper.selectBatchIds(expIds)) {
                if (er.getLedgerOnlyReason() != null) {
                    expReasonMap.put(er.getId(), er.getLedgerOnlyReason());
                }
            }
        }

        record Key(String cat, String code, String name, BigDecimal rate, BigDecimal natRate,
                   BigDecimal locRate, BigDecimal dedRatio, boolean bookOnly) {}
        Map<Key, BigDecimal[]> bucket = new LinkedHashMap<>();
        BigDecimal sumOutTaxLine = BigDecimal.ZERO;
        BigDecimal sumInTaxLine = BigDecimal.ZERO;

        for (Map<String, Object> l : lines) {
            String code = Objects.toString(col(l, "taxCode"), "");
            // 仮受/仮払消費税等や資産/負債の相殺行は重複集計を防ぐ（収益・費用・固定資産本体行で集計）
            String acctCode = Objects.toString(col(l, "accountCode"), "");
            if (GlDefaultAccounts.CODE_OUTPUT_TAX.equals(acctCode) || GlDefaultAccounts.CODE_INPUT_TAX.equals(acctCode)) {
                continue;
            }
            String acctCat = Objects.toString(col(l, "accountCategory"), "");
            String side = Objects.toString(col(l, "side"), "");
            String name = Objects.toString(col(l, "taxCodeName"), code);
            BigDecimal rate = nz(asBdNullable(col(l, "taxRate")));
            BigDecimal dedRatio = asBdNullable(col(l, "deductibleRatio"));
            if (dedRatio == null) dedRatio = BigDecimal.ONE;

            GlTaxCode tcDef = findBestTaxCode(tcMap.get(code), rate, period.getEndDate());
            String taxCat = tcDef != null ? tcDef.getTaxCategory() : "OUT_OF_SCOPE";
            BigDecimal natRate = tcDef != null ? nz(tcDef.getNationalRate()) : BigDecimal.ZERO;
            BigDecimal locRate = tcDef != null ? nz(tcDef.getLocalRate()) : BigDecimal.ZERO;

            // 預金利息等の非課税売上を確実に含める
            if ("NON_TAXABLE".equals(taxCat) && !"REVENUE".equals(acctCat)) {
                continue;
            }

            BigDecimal rawAmt = asBd(col(l, "amount"));
            BigDecimal rawTax = nz(asBdNullable(col(l, "taxAmount")));

            BigDecimal baseAmt = rawAmt;
            BigDecimal taxAmt = rawTax;
            if (!exclusive && rate.signum() > 0) {
                BigDecimal fullTax = rawAmt.multiply(rate).divide(BigDecimal.ONE.add(rate), 0, mode);
                if ("TAXABLE_SALES".equals(taxCat) || "SALES_REFUND".equals(taxCat)) {
                    taxAmt = rawTax.signum() > 0 ? rawTax : fullTax;
                    baseAmt = rawAmt.subtract(taxAmt);
                } else if ("TAXABLE_PURCHASE".equals(taxCat) || "PURCHASE_REFUND".equals(taxCat)) {
                    taxAmt = rawTax.signum() > 0 ? rawTax : fullTax.multiply(dedRatio).setScale(0, mode);
                    baseAmt = rawAmt.subtract(fullTax);
                }
            } else if (exclusive && "TAXABLE_PURCHASE".equals(taxCat) && dedRatio.compareTo(BigDecimal.ONE) < 0) {
                // 経過措置の控除不可分は本体に含まれているため、課税仕入対価として控除対象税抜相当をそのまま保持
                baseAmt = rawAmt;
            }

            // 取消・反対側の符号調整
            int sign = 1;
            if ("TAXABLE_SALES".equals(taxCat) || "EXEMPT_EXPORT".equals(taxCat) || "NON_TAXABLE".equals(taxCat)) {
                sign = "CREDIT".equals(side) ? 1 : -1;
            } else if ("SALES_REFUND".equals(taxCat)) {
                sign = "DEBIT".equals(side) ? 1 : -1;
            } else if ("TAXABLE_PURCHASE".equals(taxCat)) {
                sign = "DEBIT".equals(side) ? 1 : -1;
            } else if ("PURCHASE_REFUND".equals(taxCat)) {
                sign = "CREDIT".equals(side) ? 1 : -1;
            }
            baseAmt = baseAmt.multiply(BigDecimal.valueOf(sign));
            taxAmt = taxAmt.multiply(BigDecimal.valueOf(sign));

            if ("TAXABLE_SALES".equals(taxCat)) sumOutTaxLine = sumOutTaxLine.add(taxAmt);
            if ("SALES_REFUND".equals(taxCat)) sumOutTaxLine = sumOutTaxLine.subtract(taxAmt);
            if ("TAXABLE_PURCHASE".equals(taxCat)) sumInTaxLine = sumInTaxLine.add(taxAmt);
            if ("PURCHASE_REFUND".equals(taxCat)) sumInTaxLine = sumInTaxLine.subtract(taxAmt);

            boolean bookOnly = false;
            if ("EXPENSE_REQUEST".equals(Objects.toString(col(l, "sourceType"), ""))) {
                Long srcId = asLong(col(l, "sourceId"));
                bookOnly = srcId != null && BOOK_ONLY_REASONS.contains(expReasonMap.getOrDefault(srcId, "NONE"));
            }

            Key k = new Key(taxCat, code, name, rate, natRate, locRate, dedRatio, bookOnly);
            BigDecimal[] acc = bucket.computeIfAbsent(k, x -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
            acc[0] = acc[0].add(baseAmt);
            acc[1] = acc[1].add(taxAmt);
            acc[2] = acc[2].add(BigDecimal.ONE);
        }

        // 固定資産売却（仕訳上は資産本体行を OUT_OF_SCOPE とし、売却税抜対価・売却消費税額を台帳から課税売上へ加算する）
        List<GlFixedAsset> soldAssets = fixedAssetMapper.selectList(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getLegalEntityId, entityId)
                .eq(GlFixedAsset::getStatus, "SOLD")
                .isNotNull(GlFixedAsset::getDisposalEntryId)
                .ge(GlFixedAsset::getDisposalDate, period.getStartDate())
                .le(GlFixedAsset::getDisposalDate, period.getEndDate())
                .gt(GlFixedAsset::getSalePriceExclTax, BigDecimal.ZERO));
        for (GlFixedAsset fa : soldAssets) {
            if (entryMapper.findReversalId(tenantId, fa.getDisposalEntryId()) != null) {
                continue;
            }
            String saleCode = (fa.getSaleTaxCode() == null || fa.getSaleTaxCode().isBlank()) ? "SALE_10" : fa.getSaleTaxCode();
            GlTaxCode tcDef = findBestTaxCode(tcMap.get(saleCode), null, fa.getDisposalDate());
            String taxCat = tcDef != null ? tcDef.getTaxCategory() : "TAXABLE_SALES";
            String tcName = tcDef != null ? tcDef.getName() : saleCode;
            BigDecimal tcRate = tcDef != null ? nz(tcDef.getTaxRate()) : new BigDecimal("0.1000");
            BigDecimal natRate = tcDef != null ? nz(tcDef.getNationalRate()) : new BigDecimal("0.0780");
            BigDecimal locRate = tcDef != null ? nz(tcDef.getLocalRate()) : new BigDecimal("0.0220");
            BigDecimal saleBase = nz(fa.getSalePriceExclTax());
            BigDecimal saleTax = nz(fa.getSaleTaxAmount());
            sumOutTaxLine = sumOutTaxLine.add(saleTax);
            Key k = new Key(taxCat, saleCode, tcName, tcRate, natRate, locRate, BigDecimal.ONE, false);
            BigDecimal[] acc = bucket.computeIfAbsent(k, x -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO});
            acc[0] = acc[0].add(saleBase);
            acc[1] = acc[1].add(saleTax);
            acc[2] = acc[2].add(BigDecimal.ONE);
        }

        List<ConsumptionTaxRow> viewRows = new ArrayList<>();
        List<TaxLineAggregate> calcRows = new ArrayList<>();
        for (var e : bucket.entrySet()) {
            Key k = e.getKey();
            BigDecimal[] acc = e.getValue();
            ConsumptionTaxRow vr = new ConsumptionTaxRow();
            vr.setTaxCategory(k.cat());
            vr.setTaxCode(k.code());
            vr.setTaxCodeName(k.name());
            vr.setTaxRate(k.rate());
            vr.setDeductibleRatio(k.dedRatio());
            vr.setBookOnlyException(k.bookOnly());
            vr.setBaseAmount(acc[0]);
            vr.setTaxAmount(acc[1]);
            vr.setLineCount(acc[2].longValue());
            viewRows.add(vr);

            calcRows.add(new TaxLineAggregate(k.cat(), k.code(), k.name(), k.rate(), k.natRate(), k.locRate(),
                    k.dedRatio(), k.bookOnly(), acc[0], acc[1], acc[2].longValue()));
        }

        int periodMonths = GlDepreciationCalculator.countCalendarMonths(period.getStartDate(), period.getEndDate());
        TaxEstimate est = GlConsumptionTaxCalculator.estimate(calcRows, periodMonths);

        BigDecimal outLedger = nz(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, GlDefaultAccounts.CODE_OUTPUT_TAX, period.getEndDate())).negate();
        BigDecimal inLedger = nz(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, GlDefaultAccounts.CODE_INPUT_TAX, period.getEndDate()));
        boolean matchesLedger;
        if (!exclusive) {
            matchesLedger = true;
        } else {
            BigDecimal periodOutLedger = nz(bookMapper.sumPeriodNetDebitByAccountCodeExclClosing(
                    tenantId, entityId, GlDefaultAccounts.CODE_OUTPUT_TAX, period.getStartDate(), period.getEndDate())).negate();
            BigDecimal periodInLedger = nz(bookMapper.sumPeriodNetDebitByAccountCodeExclClosing(
                    tenantId, entityId, GlDefaultAccounts.CODE_INPUT_TAX, period.getStartDate(), period.getEndDate()));
            matchesLedger = periodOutLedger.compareTo(est.grossOutputTaxSum()) == 0
                    && periodInLedger.compareTo(est.grossInputTaxSum()) == 0;
        }

        ConsumptionTaxSummaryView res = new ConsumptionTaxSummaryView();
        res.setLegalEntityId(entityId);
        res.setPeriodId(periodId);
        res.setPeriodName(period.getName());
        res.setStartDate(period.getStartDate());
        res.setEndDate(period.getEndDate());
        res.setTaxAccountingMethod(taxMethod);
        res.setRows(viewRows);
        res.setEstimate(est);
        res.setOutputLedgerBalance(outLedger);
        res.setInputLedgerBalance(inLedger);
        res.setMatchesLedgerTotals(matchesLedger);
        return res;
    }

    @Override
    public CarryForwardView getCarryForward(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        requirePeriod(tenantId, entityId, periodId);
        GlCarryForward cf = carryForwardMapper.selectOne(new LambdaQueryWrapper<GlCarryForward>()
                .eq(GlCarryForward::getTenantId, tenantId)
                .eq(GlCarryForward::getLegalEntityId, entityId)
                .eq(GlCarryForward::getFromPeriodId, periodId));
        return cf == null ? null : toCarryForwardView(cf);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CarryForwardView executeProvisionalCarryForward(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlPeriod period = requirePeriod(tenantId, entityId, periodId);
        // 高3: 確定済みの期では仮繰越で closing_entry_id / statement_id を消さない
        assertNotFinalized(period);
        StatementsBundleView bundle = buildBundleInternal(tenantId, entityId, period, null, "PREVIEW", null, null);
        Map<String, BigDecimal> bsBalances = extractClosingBsBalances(bundle);
        GlPeriod nextPeriod = findNextPeriod(tenantId, entityId, period);
        GlCarryForward cf = upsertCarryForward(tenantId, entityId, period.getId(),
                nextPeriod == null ? null : nextPeriod.getId(), 1, null, null, bsBalances);
        return toCarryForwardView(cf);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public StatementsBundleView finalizeAndCarryForward(FinalizePeriodRequest req) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(req.getLegalEntityId());
        // GL-R13: 状態・確認表・決算書の判定は、必ず期の行を lock した後に読む（lock の順は期 → 月）
        GlPeriod period = lockPeriod(tenantId, entityId, req.getPeriodId());
        if ("FINALIZED".equals(period.getStatus())) {
            throw BusinessException.of(409, "error.gl.period.finalized");
        }
        // 高4・低1: 前期を日付で特定し、前期が未確定のまま後期を先に確定させない（損益の二重繰越防止）
        GlPeriod prevPeriod = findPrevPeriod(tenantId, entityId, period);
        if (prevPeriod != null && !"FINALIZED".equals(prevPeriod.getStatus())) {
            throw BusinessException.of(409, "error.gl.yearEnd.prevPeriodNotFinalized");
        }

        // 1. 全月締め・下書き0・止まった仕訳0・4等式検証（中4・低5・第3回中2: 銀行/逆残高/業務売掛差は理由付きで通過可）
        String bankReason = blankToNull(req.getBankOverrideReason());
        String abnormalReason = blankToNull(req.getAbnormalBalanceOverrideReason());
        String businessArReason = blankToNull(req.getBusinessArOverrideReason());
        ChecklistView checklist = getChecklist(entityId, period.getId());
        BigDecimal arDiff = null;
        for (ChecklistItem item : checklist.getItems()) {
            if (!"BLOCKER".equals(item.getLevel())) {
                continue;
            }
            if ("BANK_RECONCILED".equals(item.getCode()) && bankReason != null) {
                continue;
            }
            if ("NO_ABNORMAL_BALANCE".equals(item.getCode()) && abnormalReason != null) {
                continue;
            }
            if ("BUSINESS_AR_MATCH".equals(item.getCode()) && businessArReason != null) {
                arDiff = item.getAmount();
                continue;
            }
            throw BusinessException.of(409, "error.gl.yearEnd.checklistFailed");
        }
        StatementsBundleView preview = buildBundleInternal(tenantId, entityId, period, null, "FINALIZED", null, null);
        if (!preview.getValidation().isAllValid()) {
            throw BusinessException.of(409, "error.gl.yearEnd.equationFailed");
        }

        // 低2・第4回低1: 例外理由（業務売掛差額を含む）を先頭に連結し、500文字超なら切り捨てず 400 を返す（仕訳・スナップショット作成前に検査）
        String combinedReason = buildCombinedFinalizeReason(req.getReason(), bankReason, abnormalReason, businessArReason, arDiff);

        // 2. 損益振替（CARRY_FORWARD）仕訳を期末日付で登録（収益・費用を 3130 繰越利益剰余金へ集約）
        Long closingEntryId = postCarryForwardEntryIfNeeded(tenantId, entityId, period);

        // 3. 確定決算書スナップショットを追記保存（t_gl_statement は追記専用）
        ConsumptionTaxSummaryView taxSummary = getConsumptionTaxSummary(entityId, period.getId());
        GlStatement saved = insertStatementSnapshot(tenantId, entityId, period, preview, taxSummary, "FINALIZED");

        // 4. 期確定（検証・繰越完了後に状態のみ FINALIZED へ遷移。承認理由を履歴へ残す）
        periodClosingService.finalizePeriodStatusOnly(period.getId(), combinedReason);

        // 5. 次期繰越（is_provisional=0）を記録
        GlPeriod nextPeriod = findNextPeriod(tenantId, entityId, period);
        upsertCarryForward(tenantId, entityId, period.getId(),
                nextPeriod == null ? null : nextPeriod.getId(),
                0, closingEntryId, saved.getId(), extractClosingBsBalances(preview));

        return getStatementVersion(saved.getId());
    }

    @Override
    public void onPeriodReopened(String tenantId, GlPeriod period, String reason) {
        GlCarryForward cf = carryForwardMapper.selectOne(new LambdaQueryWrapper<GlCarryForward>()
                .eq(GlCarryForward::getTenantId, tenantId)
                .eq(GlCarryForward::getLegalEntityId, period.getLegalEntityId())
                .eq(GlCarryForward::getFromPeriodId, period.getId()));
        // 高3: t_gl_carry_forward の closing_entry_id が NULL でも、期間内の有効な CARRY_FORWARD 仕訳を直接探して全件取消する（二重防御）
        Set<Long> targetIds = new java.util.LinkedHashSet<>();
        if (cf != null && cf.getClosingEntryId() != null) {
            targetIds.add(cf.getClosingEntryId());
        }
        List<Long> activeInPeriod = bookMapper.selectActiveCarryForwardEntryIds(
                tenantId, period.getLegalEntityId(), period.getStartDate(), period.getEndDate());
        if (activeInPeriod != null) {
            targetIds.addAll(activeInPeriod);
        }
        if (!targetIds.isEmpty()) {
            String lastYm = YearMonth.from(period.getEndDate()).toString();
            GlPeriodMonth pm = periodMonthMapper.lock(tenantId, period.getLegalEntityId(), lastYm);
            String prevStatus = pm == null ? null : pm.getStatus();
            if (pm != null && !"OPEN".equals(prevStatus)) {
                setPeriodMonthStatus(tenantId, pm.getId(), "OPEN");
            }
            try {
                for (Long targetId : targetIds) {
                    if (entryMapper.findReversalId(tenantId, targetId) == null) {
                        entryService.reverseAutoEntry(tenantId, period.getLegalEntityId(), targetId,
                                "CARRY_FORWARD", period.getId(), "CF_REOPEN:" + period.getId() + ":" + targetId,
                                period.getEndDate(), "期確定再開に伴う損益振替取消: " + reason,
                                scopeService.currentUserId(), scopeService.currentUserName());
                    }
                }
            } finally {
                if (pm != null && !"OPEN".equals(prevStatus)) {
                    setPeriodMonthStatus(tenantId, pm.getId(), prevStatus);
                }
            }
        }
        if (cf != null) {
            carryForwardMapper.update(null, new UpdateWrapper<GlCarryForward>()
                    .eq("id", cf.getId())
                    .eq("tenant_id", tenantId)
                    .set("is_provisional", 1)
                    .set("closing_entry_id", null)
                    .set("updated_at", LocalDateTime.now(clock))
                    .setSql("version = version + 1"));
        }
    }

    /** 決算書の状態の日本語の名前（帳票は日本語で固定。#1884）。 */
    private String statementStatusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "PREVIEW" -> "未確定（今の帳簿から作成）";
            case "SNAPSHOT" -> messageSource.getMessage("gl.etax.snapshotVersion", null, status, java.util.Locale.JAPANESE);
            case "FINALIZED" -> messageSource.getMessage("gl.etax.finalizedVersion", null, status, java.util.Locale.JAPANESE);
            default -> status;
        };
    }

    @Override
    public byte[] buildStatementsPdf(Long legalEntityId, Long periodId, Long statementId) {
        StatementsBundleView b = statementId != null
                ? getStatementVersion(statementId) : previewStatements(legalEntityId, periodId);
        String entityName = scopeService.allowedLegalEntities().stream()
                .filter(e -> Objects.equals(e.legalEntityId(), b.getLegalEntityId()))
                .map(GlScopeService.LegalEntityOption::name).findFirst().orElse("法人 #" + b.getLegalEntityId());

        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            BaseFont bf = pdfFontUtils.resolveCjkFont();
            Font titleFont = new Font(bf, 13, Font.BOLD);
            Font secFont = new Font(bf, 10, Font.BOLD);
            Font hdrFont = new Font(bf, 8, Font.BOLD);
            Font cellFont = new Font(bf, 8, Font.NORMAL);

            Document doc = new Document(PageSize.A4, 28, 28, 30, 30);
            PdfWriter.getInstance(doc, baos).setPageEvent(new com.ses.service.gl.GlPdfPageNumber(bf,
                    entityName + " / 決算報告書 " + b.getPeriodName()));
            doc.open();

            Paragraph title = new Paragraph("決算報告書（" + entityName + " / " + b.getPeriodName() + "）", titleFont);
            title.setAlignment(Element.ALIGN_CENTER);
            doc.add(title);
            Paragraph meta = new Paragraph("期間: " + b.getStartDate() + " 〜 " + b.getEndDate()
                    + "   状態: " + statementStatusLabel(b.getStatementStatus())
                    + (b.getVersionNo() != null ? " (v" + b.getVersionNo() + ")" : ""), cellFont);
            meta.setAlignment(Element.ALIGN_CENTER);
            meta.setSpacingAfter(10f);
            doc.add(meta);

            // 貸借対照表
            doc.add(new Paragraph("1. 貸借対照表（期末日現在）", secFont));
            PdfPTable bsTable = new PdfPTable(new float[]{1.2f, 3.2f, 1.6f});
            bsTable.setWidthPercentage(100);
            bsTable.setSpacingBefore(4f);
            bsTable.setSpacingAfter(8f);
            addHeader(bsTable, hdrFont, "コード", "科目名", "金額（円）");
            BalanceSheetView bs = b.getBalanceSheet();
            addSection(bsTable, hdrFont, "流動資産", bs.getCurrentAssets(), cellFont, "流動資産合計", bs.getTotalCurrentAssets());
            addSection(bsTable, hdrFont, "固定資産", bs.getFixedAssets(), cellFont, "固定資産合計", bs.getTotalFixedAssets());
            addSection(bsTable, hdrFont, "繰延資産", bs.getDeferredAssets(), cellFont, "繰延資産合計", bs.getTotalDeferredAssets());
            addTotal(bsTable, hdrFont, "資産合計", bs.getTotalAssets());
            addSection(bsTable, hdrFont, "流動負債", bs.getCurrentLiabilities(), cellFont, "流動負債合計", bs.getTotalCurrentLiabilities());
            addSection(bsTable, hdrFont, "固定負債", bs.getFixedLiabilities(), cellFont, "固定負債合計", bs.getTotalFixedLiabilities());
            addTotal(bsTable, hdrFont, "負債合計", bs.getTotalLiabilities());
            addSection(bsTable, hdrFont, "純資産", bs.getEquityRows(), cellFont, "純資産合計", bs.getTotalEquity());
            addTotal(bsTable, hdrFont, "負債・純資産合計", bs.getTotalLiabilitiesAndEquity());
            doc.add(bsTable);

            // 損益計算書
            doc.newPage();
            doc.add(new Paragraph("2. 損益計算書・販売費及び一般管理費内訳", secFont));
            PdfPTable plTable = new PdfPTable(new float[]{1.2f, 3.2f, 1.6f});
            plTable.setWidthPercentage(100);
            plTable.setSpacingBefore(4f);
            plTable.setSpacingAfter(8f);
            addHeader(plTable, hdrFont, "コード", "科目名", "金額（円）");
            IncomeStatementView pl = b.getIncomeStatement();
            addSection(plTable, hdrFont, "売上高", pl.getRevenueRows(), cellFont, "売上高合計", pl.getTotalRevenue());
            addSection(plTable, hdrFont, "売上原価", pl.getCostOfSalesRows(), cellFont, "売上原価合計", pl.getTotalCostOfSales());
            addTotal(plTable, hdrFont, "売上総利益", pl.getGrossProfit());
            addSection(plTable, hdrFont, "販売費及び一般管理費", pl.getSgaRows(), cellFont, "販管費合計", pl.getTotalSga());
            addTotal(plTable, hdrFont, "営業利益", pl.getOperatingIncome());
            addSection(plTable, hdrFont, "営業外収益", pl.getNonOperatingIncomeRows(), cellFont, "営業外収益合計", pl.getTotalNonOperatingIncome());
            addSection(plTable, hdrFont, "営業外費用", pl.getNonOperatingExpenseRows(), cellFont, "営業外費用合計", pl.getTotalNonOperatingExpense());
            addTotal(plTable, hdrFont, "経常利益", pl.getOrdinaryIncome());
            addSection(plTable, hdrFont, "特別利益", pl.getExtraordinaryIncomeRows(), cellFont, "特別利益合計", pl.getTotalExtraordinaryIncome());
            addSection(plTable, hdrFont, "特別損失", pl.getExtraordinaryExpenseRows(), cellFont, "特別損失合計", pl.getTotalExtraordinaryExpense());
            addTotal(plTable, hdrFont, "税引前当期純利益", pl.getIncomeBeforeTax());
            addSection(plTable, hdrFont, "法人税等", pl.getIncomeTaxRows(), cellFont, "法人税等合計", pl.getTotalIncomeTax());
            addTotal(plTable, hdrFont, "当期純利益", pl.getNetIncome());
            doc.add(plTable);

            // 株主資本等変動計算書 & 個別注記表
            doc.newPage();
            doc.add(new Paragraph("3. 株主資本等変動計算書", secFont));
            EquityChangesView sce = b.getEquityChanges();
            int colCnt = sce.getColumns().size() + 2;
            PdfPTable sceTable = new PdfPTable(colCnt);
            sceTable.setWidthPercentage(100);
            sceTable.setSpacingBefore(4f);
            sceTable.setSpacingAfter(10f);
            List<String> sceHeaders = new ArrayList<>();
            sceHeaders.add("項目");
            sce.getColumns().forEach(c -> sceHeaders.add(c.getAccountName()));
            sceHeaders.add("合計");
            addHeader(sceTable, hdrFont, sceHeaders.toArray(new String[0]));
            for (EquityChangeRow r : sce.getRows()) {
                addCell(sceTable, cellFont, r.getLabel(), Element.ALIGN_LEFT);
                for (EquityColumn c : sce.getColumns()) {
                    addCell(sceTable, cellFont, formatYen(r.getValues().getOrDefault(c.getAccountCode(), BigDecimal.ZERO)), Element.ALIGN_RIGHT);
                }
                addCell(sceTable, cellFont, formatYen(r.getTotal()), Element.ALIGN_RIGHT);
            }
            doc.add(sceTable);

            doc.add(new Paragraph("4. 個別注記表", secFont));
            StatementNotesView notes = b.getNotes();
            addNoteParagraph(doc, hdrFont, cellFont, "減価償却の方法", notes.getDepreciationPolicy());
            addNoteParagraph(doc, hdrFont, cellFont, "繰延資産の処理方法", notes.getDeferredAssetPolicy());
            addNoteParagraph(doc, hdrFont, cellFont, "消費税等の会計処理", notes.getConsumptionTaxPolicy());
            addNoteParagraph(doc, hdrFont, cellFont, "株主資本等変動計算書に関する注記", notes.getEquityChangesNote());
            if (notes.getOtherNotes() != null && !notes.getOtherNotes().isBlank()) {
                addNoteParagraph(doc, hdrFont, cellFont, "その他注記", notes.getOtherNotes());
            }

            doc.close();
            return baos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("決算書PDFの生成に失敗しました", e);
        }
    }

    @Override
    public void writeStatementsCsv(Long legalEntityId, Long periodId, Long statementId,
                                   String encoding, OutputStream out) throws IOException {
        StatementsBundleView b = statementId != null
                ? getStatementVersion(statementId) : previewStatements(legalEntityId, periodId);
        boolean sjis = "sjis".equalsIgnoreCase(encoding) || "shift-jis".equalsIgnoreCase(encoding) || "ms932".equalsIgnoreCase(encoding);
        BufferedWriter w = new BufferedWriter(new OutputStreamWriter(out, sjis ? MS932 : StandardCharsets.UTF_8));
        if (!sjis) w.write(CsvUtils.UTF8_BOM);
        CsvUtils.appendLine(w, "帳票", "区分", "科目コード", "科目名", "金額");
        writeCsvLines(w, "BS", "流動資産", b.getBalanceSheet().getCurrentAssets());
        writeCsvLines(w, "BS", "固定資産", b.getBalanceSheet().getFixedAssets());
        writeCsvLines(w, "BS", "繰延資産", b.getBalanceSheet().getDeferredAssets());
        CsvUtils.appendLine(w, "BS", "合計", "", "資産合計", nz(b.getBalanceSheet().getTotalAssets()).toPlainString());
        writeCsvLines(w, "BS", "流動負債", b.getBalanceSheet().getCurrentLiabilities());
        writeCsvLines(w, "BS", "固定負債", b.getBalanceSheet().getFixedLiabilities());
        CsvUtils.appendLine(w, "BS", "合計", "", "負債合計", nz(b.getBalanceSheet().getTotalLiabilities()).toPlainString());
        writeCsvLines(w, "BS", "純資産", b.getBalanceSheet().getEquityRows());
        CsvUtils.appendLine(w, "BS", "合計", "", "純資産合計", nz(b.getBalanceSheet().getTotalEquity()).toPlainString());
        writeCsvLines(w, "PL", "売上高", b.getIncomeStatement().getRevenueRows());
        writeCsvLines(w, "PL", "売上原価", b.getIncomeStatement().getCostOfSalesRows());
        CsvUtils.appendLine(w, "PL", "利益", "", "売上総利益", nz(b.getIncomeStatement().getGrossProfit()).toPlainString());
        writeCsvLines(w, "PL", "販管費", b.getIncomeStatement().getSgaRows());
        CsvUtils.appendLine(w, "PL", "利益", "", "営業利益", nz(b.getIncomeStatement().getOperatingIncome()).toPlainString());
        writeCsvLines(w, "PL", "営業外収益", b.getIncomeStatement().getNonOperatingIncomeRows());
        writeCsvLines(w, "PL", "営業外費用", b.getIncomeStatement().getNonOperatingExpenseRows());
        CsvUtils.appendLine(w, "PL", "利益", "", "経常利益", nz(b.getIncomeStatement().getOrdinaryIncome()).toPlainString());
        writeCsvLines(w, "PL", "特別利益", b.getIncomeStatement().getExtraordinaryIncomeRows());
        writeCsvLines(w, "PL", "特別損失", b.getIncomeStatement().getExtraordinaryExpenseRows());
        writeCsvLines(w, "PL", "法人税等", b.getIncomeStatement().getIncomeTaxRows());
        CsvUtils.appendLine(w, "PL", "利益", "", "当期純利益", nz(b.getIncomeStatement().getNetIncome()).toPlainString());
        w.flush();
    }

    // ------------------------------------------------------------ internal builders

    private StatementsBundleView buildBundleInternal(String tenantId, Long entityId, GlPeriod period,
                                                     Long statementId, String status,
                                                     Integer versionNo, LocalDateTime genAt) {
        GlSetting setting = settingMapper.selectEffective(tenantId, entityId, period.getEndDate());
        String outSec = setting == null || setting.getOutsourcingDisplaySection() == null
                ? "COST_OF_SALES" : setting.getOutsourcingDisplaySection();
        String taxMethod = setting == null ? "EXCLUSIVE" : setting.getTaxAccountingMethod();

        List<GlAccount> accounts = listAccounts(tenantId, entityId);
        // 決算書は CARRY_FORWARD を除いた当期の取引・決算整理仕訳から構築する
        List<Map<String, Object>> agg = bookMapper.aggregateTrialBalanceWithCarryForward(
                tenantId, entityId, period.getStartDate(), period.getEndDate(), true, false);
        Map<Long, Map<String, Object>> aggByAcct = agg.stream()
                .collect(Collectors.toMap(r -> asLong(col(r, "accountId")), r -> r));

        // 1. 損益計算書（P/L）
        IncomeStatementView pl = new IncomeStatementView();
        pl.setOutsourcingDisplaySection(outSec);
        pl.setRevenueRows(new ArrayList<>());
        pl.setCostOfSalesRows(new ArrayList<>());
        pl.setSgaRows(new ArrayList<>());
        pl.setNonOperatingIncomeRows(new ArrayList<>());
        pl.setNonOperatingExpenseRows(new ArrayList<>());
        pl.setExtraordinaryIncomeRows(new ArrayList<>());
        pl.setExtraordinaryExpenseRows(new ArrayList<>());
        pl.setIncomeTaxRows(new ArrayList<>());

        // 2. 貸借対照表（B/S）
        BalanceSheetView bs = new BalanceSheetView();
        bs.setCurrentAssets(new ArrayList<>());
        bs.setFixedAssets(new ArrayList<>());
        bs.setDeferredAssets(new ArrayList<>());
        bs.setCurrentLiabilities(new ArrayList<>());
        bs.setFixedLiabilities(new ArrayList<>());
        bs.setEquityRows(new ArrayList<>());

        // 期首の PL 累計（前期未確定で CARRY_FORWARD 未登録の場合に 3130 期首へ繰り入れるため）
        long prevCfCount = 0;
        GlPeriod prevPeriod = findPrevPeriod(tenantId, entityId, period);
        if (prevPeriod != null) {
            prevCfCount = bookMapper.countActiveCarryForwardEntries(tenantId, entityId,
                    prevPeriod.getStartDate(), prevPeriod.getEndDate());
        }
        BigDecimal priorUnclosedPlNetCredit = BigDecimal.ZERO;

        List<StatementLine> equityRaw = new ArrayList<>();
        for (GlAccount a : accounts) {
            Map<String, Object> m = aggByAcct.get(a.getId());
            BigDecimal priorD = m == null ? BigDecimal.ZERO : asBd(col(m, "priorDebit"));
            BigDecimal priorC = m == null ? BigDecimal.ZERO : asBd(col(m, "priorCredit"));
            BigDecimal perD = m == null ? BigDecimal.ZERO : asBd(col(m, "periodDebit"));
            BigDecimal perC = m == null ? BigDecimal.ZERO : asBd(col(m, "periodCredit"));

            if ("REVENUE".equals(a.getCategory()) || "EXPENSE".equals(a.getCategory())) {
                if (prevPeriod != null && prevCfCount == 0) {
                    priorUnclosedPlNetCredit = priorUnclosedPlNetCredit.add(priorC.subtract(priorD));
                }
                BigDecimal periodAmt = "CREDIT".equals(a.getNormalBalance())
                        ? perC.subtract(perD) : perD.subtract(perC);
                if (periodAmt.signum() == 0) continue;
                String sec = a.getDisplaySection();
                if (GlDefaultAccounts.CODE_OUTSOURCING.equals(a.getCode())) {
                    sec = outSec;
                }
                StatementLine sl = stmtLine(a, BigDecimal.ZERO, periodAmt, periodAmt, false);
                switch (sec) {
                    case "REVENUE" -> pl.getRevenueRows().add(sl);
                    case "COST_OF_SALES" -> pl.getCostOfSalesRows().add(sl);
                    case "SGA" -> pl.getSgaRows().add(sl);
                    case "NON_OPERATING_INCOME" -> pl.getNonOperatingIncomeRows().add(sl);
                    case "NON_OPERATING_EXPENSE" -> pl.getNonOperatingExpenseRows().add(sl);
                    case "EXTRAORDINARY_INCOME" -> pl.getExtraordinaryIncomeRows().add(sl);
                    case "EXTRAORDINARY_EXPENSE" -> pl.getExtraordinaryExpenseRows().add(sl);
                    case "INCOME_TAX" -> pl.getIncomeTaxRows().add(sl);
                    default -> pl.getSgaRows().add(sl);
                }
            } else {
                boolean debitNormal = "DEBIT".equals(a.getNormalBalance());
                BigDecimal opening = debitNormal ? priorD.subtract(priorC) : priorC.subtract(priorD);
                BigDecimal closing = opening.add(debitNormal ? perD.subtract(perC) : perC.subtract(perD));
                if ("EQUITY".equals(a.getCategory())) {
                    equityRaw.add(stmtLine(a, opening, closing, closing, false));
                } else {
                    if (opening.signum() == 0 && closing.signum() == 0) continue;
                    boolean isContra = "ASSET".equals(a.getCategory()) && "CREDIT".equals(a.getNormalBalance());
                    BigDecimal displayVal = isContra ? closing.negate() : closing;
                    StatementLine sl = stmtLine(a, opening, closing, displayVal, isContra);
                    switch (a.getDisplaySection()) {
                        case "CURRENT_ASSET" -> bs.getCurrentAssets().add(sl);
                        case "FIXED_ASSET" -> bs.getFixedAssets().add(sl);
                        case "DEFERRED_ASSET" -> bs.getDeferredAssets().add(sl);
                        case "CURRENT_LIABILITY" -> bs.getCurrentLiabilities().add(sl);
                        case "FIXED_LIABILITY" -> bs.getFixedLiabilities().add(sl);
                        default -> bs.getCurrentAssets().add(sl);
                    }
                }
            }
        }

        pl.setTotalRevenue(sumAmt(pl.getRevenueRows()));
        pl.setTotalCostOfSales(sumAmt(pl.getCostOfSalesRows()));
        pl.setGrossProfit(pl.getTotalRevenue().subtract(pl.getTotalCostOfSales()));
        pl.setTotalSga(sumAmt(pl.getSgaRows()));
        pl.setOperatingIncome(pl.getGrossProfit().subtract(pl.getTotalSga()));
        pl.setTotalNonOperatingIncome(sumAmt(pl.getNonOperatingIncomeRows()));
        pl.setTotalNonOperatingExpense(sumAmt(pl.getNonOperatingExpenseRows()));
        pl.setOrdinaryIncome(pl.getOperatingIncome().add(pl.getTotalNonOperatingIncome()).subtract(pl.getTotalNonOperatingExpense()));
        pl.setTotalExtraordinaryIncome(sumAmt(pl.getExtraordinaryIncomeRows()));
        pl.setTotalExtraordinaryExpense(sumAmt(pl.getExtraordinaryExpenseRows()));
        pl.setIncomeBeforeTax(pl.getOrdinaryIncome().add(pl.getTotalExtraordinaryIncome()).subtract(pl.getTotalExtraordinaryExpense()));
        pl.setTotalIncomeTax(sumAmt(pl.getIncomeTaxRows()));
        pl.setNetIncome(pl.getIncomeBeforeTax().subtract(pl.getTotalIncomeTax()));

        // 3. 株主資本等変動計算書 & 純資産（3130 繰越利益剰余金に当期純利益を反映）
        List<EquityColumn> eqCols = new ArrayList<>();
        Map<String, BigDecimal> eqOpening = new LinkedHashMap<>();
        Map<String, BigDecimal> eqIssued = new LinkedHashMap<>();
        Map<String, BigDecimal> eqDividend = new LinkedHashMap<>();
        Map<String, BigDecimal> eqNetInc = new LinkedHashMap<>();
        Map<String, BigDecimal> eqOther = new LinkedHashMap<>();
        Map<String, BigDecimal> eqEnding = new LinkedHashMap<>();

        boolean hasRetained = equityRaw.stream().anyMatch(r -> GlDefaultAccounts.CODE_RETAINED_EARNINGS.equals(r.getAccountCode()));
        if (!hasRetained) {
            GlAccount reAcct = accounts.stream()
                    .filter(a -> GlDefaultAccounts.CODE_RETAINED_EARNINGS.equals(a.getCode()))
                    .findFirst().orElse(null);
            if (reAcct != null) {
                equityRaw.add(stmtLine(reAcct, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false));
            }
        }
        // 配当の額は、専用の下書きから計上した仕訳だけで決める。3130 の減少だけでは、準備金への振替などと区別できない（#1611）
        Map<Long, BigDecimal> dividendByAccount = bookMapper.sumNetCreditBySourceType(tenantId, entityId,
                        GlEntryService.SRC_DIVIDEND, period.getStartDate(), period.getEndDate()).stream()
                .collect(Collectors.toMap(r -> asLong(col(r, "accountId")), r -> asBd(col(r, "netCredit"))));
        Map<String, BigDecimal> dividendByCode = accounts.stream().filter(a -> dividendByAccount.containsKey(a.getId()))
                .collect(Collectors.toMap(GlAccount::getCode, a -> dividendByAccount.get(a.getId()), BigDecimal::add));
        for (StatementLine er : equityRaw) {
            String code = er.getAccountCode();
            BigDecimal open = er.getOpeningBalance();
            BigDecimal periodDelta = er.getClosingBalance().subtract(er.getOpeningBalance());
            BigDecimal netIncCol = BigDecimal.ZERO;
            if (GlDefaultAccounts.CODE_RETAINED_EARNINGS.equals(code)) {
                open = open.add(priorUnclosedPlNetCredit);
                netIncCol = pl.getNetIncome();
            }
            BigDecimal dividendCol = dividendByCode.getOrDefault(code, BigDecimal.ZERO);
            BigDecimal rest = periodDelta.subtract(dividendCol);
            BigDecimal issuedCol = ("3110".equals(code) || "3120".equals(code)) && rest.signum() > 0 ? rest : BigDecimal.ZERO;
            BigDecimal otherCol = rest.subtract(issuedCol);
            BigDecimal endVal = open.add(issuedCol).add(dividendCol).add(netIncCol).add(otherCol);

            if (open.signum() == 0 && periodDelta.signum() == 0 && netIncCol.signum() == 0
                    && !GlDefaultAccounts.CODE_RETAINED_EARNINGS.equals(code)) {
                continue;
            }
            eqCols.add(eqCol(code, er.getAccountName()));
            eqOpening.put(code, open);
            eqIssued.put(code, issuedCol);
            eqDividend.put(code, dividendCol);
            eqNetInc.put(code, netIncCol);
            eqOther.put(code, otherCol);
            eqEnding.put(code, endVal);

            StatementLine bsEq = new StatementLine();
            bsEq.setAccountCode(code);
            bsEq.setAccountName(er.getAccountName());
            bsEq.setDisplaySection("EQUITY");
            bsEq.setOpeningBalance(open);
            bsEq.setClosingBalance(endVal);
            bsEq.setAmount(endVal);
            bs.getEquityRows().add(bsEq);
        }

        bs.setTotalCurrentAssets(sumAmt(bs.getCurrentAssets()));
        bs.setTotalFixedAssets(sumAmt(bs.getFixedAssets()));
        bs.setTotalDeferredAssets(sumAmt(bs.getDeferredAssets()));
        bs.setTotalAssets(bs.getTotalCurrentAssets().add(bs.getTotalFixedAssets()).add(bs.getTotalDeferredAssets()));
        bs.setTotalCurrentLiabilities(sumAmt(bs.getCurrentLiabilities()));
        bs.setTotalFixedLiabilities(sumAmt(bs.getFixedLiabilities()));
        bs.setTotalLiabilities(bs.getTotalCurrentLiabilities().add(bs.getTotalFixedLiabilities()));
        bs.setTotalEquity(sumAmt(bs.getEquityRows()));
        bs.setTotalLiabilitiesAndEquity(bs.getTotalLiabilities().add(bs.getTotalEquity()));

        Map<String, BigDecimal> eqDeltaTotal = new LinkedHashMap<>();
        for (EquityColumn c : eqCols) {
            String k = c.getAccountCode();
            eqDeltaTotal.put(k, eqEnding.get(k).subtract(eqOpening.get(k)));
        }
        EquityChangesView sce = new EquityChangesView();
        sce.setColumns(eqCols);
        sce.setRows(List.of(
                eqRow("当期首残高", eqOpening),
                eqRow("新株の発行（資本増加）", eqIssued),
                eqRow("剰余金の配当", eqDividend),
                eqRow("当期純利益", eqNetInc),
                eqRow("その他増減", eqOther),
                eqRow("当期変動額合計", eqDeltaTotal),
                eqRow("当期末残高", eqEnding)
        ));
        sce.setNetIncome(sumMap(eqNetInc));
        sce.setEndingBalances(eqEnding);
        sce.setEndingTotal(sumMap(eqEnding));

        // 4. 必須検証4式（等式2・3は仕訳集計の独立再計算と照合、等式4は前期確定繰越の有無まで厳格検証）
        StatementValidationView validation = validateEquations(
                tenantId, entityId, period, prevPeriod, accounts, aggByAcct, priorUnclosedPlNetCredit, bs, pl, sce);

        StatementsBundleView bundle = new StatementsBundleView();
        bundle.setStatementId(statementId);
        bundle.setVersionNo(versionNo);
        bundle.setStatementStatus(status);
        bundle.setLegalEntityId(entityId);
        bundle.setPeriodId(period.getId());
        bundle.setPeriodName(period.getName());
        bundle.setStartDate(period.getStartDate());
        bundle.setEndDate(period.getEndDate());
        bundle.setOutsourcingDisplaySection(outSec);
        bundle.setTaxAccountingMethod(taxMethod);
        bundle.setGeneratedAt(genAt != null ? genAt : LocalDateTime.now(clock));
        bundle.setGeneratedByName(scopeService.currentUserName());
        bundle.setBalanceSheet(bs);
        bundle.setIncomeStatement(pl);
        bundle.setEquityChanges(sce);
        bundle.setNotes(loadOrDefaultNotes(tenantId, entityId, period));
        bundle.setValidation(validation);
        return bundle;
    }

    private StatementValidationView validateEquations(String tenantId, Long entityId, GlPeriod period, GlPeriod prevPeriod,
                                                      List<GlAccount> accounts, Map<Long, Map<String, Object>> aggByAcct,
                                                      BigDecimal priorUnclosedPlNetCredit,
                                                      BalanceSheetView bs, IncomeStatementView pl, EquityChangesView sce) {
        List<ValidationEquation> eqs = new ArrayList<>();

        // 独立再計算（低: 中間Viewに依存せず仕訳集計から直接算出）
        BigDecimal rawNetIncome = BigDecimal.ZERO;
        Map<String, BigDecimal> rawEquityEnding = new LinkedHashMap<>();
        for (GlAccount a : accounts) {
            Map<String, Object> m = aggByAcct.get(a.getId());
            BigDecimal priorD = m == null ? BigDecimal.ZERO : asBd(col(m, "priorDebit"));
            BigDecimal priorC = m == null ? BigDecimal.ZERO : asBd(col(m, "priorCredit"));
            BigDecimal perD = m == null ? BigDecimal.ZERO : asBd(col(m, "periodDebit"));
            BigDecimal perC = m == null ? BigDecimal.ZERO : asBd(col(m, "periodCredit"));
            if ("REVENUE".equals(a.getCategory()) || "EXPENSE".equals(a.getCategory())) {
                rawNetIncome = rawNetIncome.add(perC.subtract(perD));
            } else if ("EQUITY".equals(a.getCategory())) {
                BigDecimal endVal = priorC.subtract(priorD).add(perC).subtract(perD);
                if (endVal.signum() != 0 || GlDefaultAccounts.CODE_RETAINED_EARNINGS.equals(a.getCode())) {
                    rawEquityEnding.put(a.getCode(), endVal);
                }
            }
        }
        rawEquityEnding.merge(GlDefaultAccounts.CODE_RETAINED_EARNINGS,
                nz(priorUnclosedPlNetCredit).add(rawNetIncome), BigDecimal::add);

        // 式1: 資産合計 = 負債合計 + 純資産合計
        BigDecimal bsDiff = bs.getTotalAssets().subtract(bs.getTotalLiabilitiesAndEquity());
        eqs.add(eq("EQ_BS_BALANCE", "資産合計 ＝ 負債合計 ＋ 純資産合計",
                bsDiff.signum() == 0, bs.getTotalAssets(), bs.getTotalLiabilitiesAndEquity(), bsDiff,
                bsDiff.signum() == 0 ? "一致" : "貸借対照表が一致していません", null, null));

        // 式2: 損益計算書の当期純利益 = 株主資本等変動計算書の当期純利益 = 仕訳集計の再計算純利益
        BigDecimal niDiff = pl.getNetIncome().subtract(sce.getNetIncome());
        boolean niRawOk = pl.getNetIncome().compareTo(rawNetIncome) == 0 && sce.getNetIncome().compareTo(rawNetIncome) == 0;
        eqs.add(eq("EQ_PL_SCE_NET_INCOME", "PL当期純利益 ＝ 株主資本等変動計算書の当期純利益",
                niDiff.signum() == 0 && niRawOk, pl.getNetIncome(), rawNetIncome, pl.getNetIncome().subtract(rawNetIncome),
                (niDiff.signum() == 0 && niRawOk) ? "一致" : "当期純利益が仕訳集計または株主資本等変動計算書と一致していません", null, null));

        // 式3: 株主資本等変動計算書の期末残高 = BS純資産各行 = 仕訳集計の再計算純資産各行
        BigDecimal eqDiffTotal = BigDecimal.ZERO;
        List<String> eqMismatch = new ArrayList<>();
        Set<String> allEqCodes = new HashSet<>(rawEquityEnding.keySet());
        for (StatementLine bsEq : bs.getEquityRows()) allEqCodes.add(bsEq.getAccountCode());
        allEqCodes.addAll(sce.getEndingBalances().keySet());
        Map<String, BigDecimal> bsEqMap = bs.getEquityRows().stream()
                .collect(Collectors.toMap(StatementLine::getAccountCode, l -> nz(l.getAmount()), BigDecimal::add));
        for (String code : allEqCodes) {
            BigDecimal bsVal = nz(bsEqMap.get(code));
            BigDecimal sceEnd = nz(sce.getEndingBalances().get(code));
            BigDecimal rawVal = nz(rawEquityEnding.get(code));
            if (sceEnd.compareTo(bsVal) != 0 || bsVal.compareTo(rawVal) != 0) {
                eqDiffTotal = eqDiffTotal.add(sceEnd.subtract(rawVal).abs().max(bsVal.subtract(rawVal).abs()));
                eqMismatch.add(code);
            }
        }
        BigDecimal rawEqTotal = sumMap(rawEquityEnding);
        eqs.add(eq("EQ_SCE_BS_EQUITY", "株主資本等変動計算書の期末額 ＝ BS純資産の各行",
                eqMismatch.isEmpty(), sce.getEndingTotal(), rawEqTotal, eqDiffTotal,
                eqMismatch.isEmpty() ? "一致" : "不一致科目: " + String.join(", ", eqMismatch),
                null, eqMismatch));

        // 式4: 前期の期末残高 = 当期の期首残高（高4: 前期の繰越記録が無い・仮繰越の場合は未検証で不合格）
        BigDecimal openDiffTotal = BigDecimal.ZERO;
        List<String> openMismatch = new ArrayList<>();
        List<String> openMismatchCodes = new ArrayList<>();
        boolean eq4Valid = true;
        String eq4Detail;
        String eq4Code = null;
        if (prevPeriod == null) {
            eq4Code = "FIRST_PERIOD";
            eq4Detail = "第1期のため前期なし（OK）";
        } else {
            GlCarryForward prevCf = carryForwardMapper.selectOne(new LambdaQueryWrapper<GlCarryForward>()
                    .eq(GlCarryForward::getTenantId, tenantId)
                    .eq(GlCarryForward::getLegalEntityId, entityId)
                    .eq(GlCarryForward::getFromPeriodId, prevPeriod.getId()));
            if (prevCf == null) {
                eq4Valid = false;
                eq4Code = "PREV_NOT_CARRIED";
                eq4Detail = "前期の繰越記録が未作成のため未検証（先に前期を確定・繰越してください）";
            } else {
                Map<String, BigDecimal> prevBalances = fromJson(prevCf.getBalancesJson(), new TypeReference<>() {});
                Map<String, BigDecimal> curOpenings = new LinkedHashMap<>();
                for (StatementLine l : bs.getCurrentAssets()) curOpenings.put(l.getAccountCode(), l.getOpeningBalance());
                for (StatementLine l : bs.getFixedAssets()) curOpenings.put(l.getAccountCode(), l.getOpeningBalance());
                for (StatementLine l : bs.getDeferredAssets()) curOpenings.put(l.getAccountCode(), l.getOpeningBalance());
                for (StatementLine l : bs.getCurrentLiabilities()) curOpenings.put(l.getAccountCode(), l.getOpeningBalance());
                for (StatementLine l : bs.getFixedLiabilities()) curOpenings.put(l.getAccountCode(), l.getOpeningBalance());
                for (StatementLine l : bs.getEquityRows()) curOpenings.put(l.getAccountCode(), l.getOpeningBalance());

                Set<String> allCodes = new HashSet<>(prevBalances.keySet());
                allCodes.addAll(curOpenings.keySet());
                for (String code : allCodes) {
                    BigDecimal pVal = nz(prevBalances.get(code));
                    BigDecimal cVal = nz(curOpenings.get(code));
                    if (pVal.compareTo(cVal) != 0) {
                        openMismatchCodes.add(code);
                        openMismatch.add(code + " (前期末 " + formatYen(pVal) + " / 当期首 " + formatYen(cVal) + ")");
                        openDiffTotal = openDiffTotal.add(cVal.subtract(pVal).abs());
                    }
                }
                if (Integer.valueOf(1).equals(prevCf.getIsProvisional())) {
                    eq4Valid = false;
                    eq4Code = "PREV_PROVISIONAL";
                    eq4Detail = openMismatch.isEmpty()
                            ? "前期が未確定（仮繰越）のため未検証（先に前期を確定してください）"
                            : "前期が仮繰越・不一致: " + String.join(", ", openMismatch);
                } else if (!openMismatch.isEmpty()) {
                    eq4Valid = false;
                    eq4Detail = "不一致: " + String.join(", ", openMismatch);
                } else {
                    eq4Detail = "一致";
                }
            }
        }
        eqs.add(eq("EQ_PRIOR_CLOSING_EQUALS_OPENING", "前期の期末残高 ＝ 当期の期首残高",
                eq4Valid, BigDecimal.ZERO, openDiffTotal, openDiffTotal, eq4Detail, eq4Code, openMismatchCodes));

        StatementValidationView v = new StatementValidationView();
        v.setAllValid(eqs.stream().allMatch(ValidationEquation::isValid));
        v.setEquations(eqs);
        return v;
    }

    /** 法人税法74条に基づく申告期限目安（末日決算は2か月後の月末、それ以外は2か月後の同日）。 */
    static LocalDate computeTaxFilingDeadline(LocalDate endDate) {
        if (endDate == null) return null;
        if (endDate.getDayOfMonth() == endDate.lengthOfMonth()) {
            return YearMonth.from(endDate).plusMonths(2).atEndOfMonth();
        }
        return endDate.plusMonths(2);
    }

    private Long postCarryForwardEntryIfNeeded(String tenantId, Long entityId, GlPeriod period) {
        List<GlAccount> accounts = listAccounts(tenantId, entityId);
        Map<String, GlAccount> byCode = accounts.stream().collect(Collectors.toMap(GlAccount::getCode, a -> a, (a, b) -> a));
        GlAccount retained = reqByCode(byCode, GlDefaultAccounts.CODE_RETAINED_EARNINGS);
        List<Map<String, Object>> agg = bookMapper.aggregateTrialBalanceWithCarryForward(
                tenantId, entityId, period.getStartDate(), period.getEndDate(), true, false);
        Map<Long, Map<String, Object>> aggByAcct = agg.stream()
                .collect(Collectors.toMap(r -> asLong(col(r, "accountId")), r -> r));

        List<LineRequest> lines = new ArrayList<>();
        BigDecimal totalDebit = BigDecimal.ZERO;
        BigDecimal totalCredit = BigDecimal.ZERO;
        for (GlAccount a : accounts) {
            if (!"REVENUE".equals(a.getCategory()) && !"EXPENSE".equals(a.getCategory())) continue;
            Map<String, Object> m = aggByAcct.get(a.getId());
            if (m == null) continue;
            // 未繰越の過去PL残も含め、期末日時点で0にする
            BigDecimal netDebit = asBd(col(m, "priorDebit")).add(asBd(col(m, "periodDebit")))
                    .subtract(asBd(col(m, "priorCredit"))).subtract(asBd(col(m, "periodCredit")));
            if (netDebit.signum() > 0) {
                lines.add(line("CREDIT", a.getId(), netDebit, null, null, "損益振替"));
                totalCredit = totalCredit.add(netDebit);
            } else if (netDebit.signum() < 0) {
                BigDecimal amt = netDebit.negate();
                lines.add(line("DEBIT", a.getId(), amt, null, null, "損益振替"));
                totalDebit = totalDebit.add(amt);
            }
        }
        if (lines.isEmpty()) {
            return null;
        }
        BigDecimal netIncome = totalDebit.subtract(totalCredit);
        if (netIncome.signum() > 0) {
            lines.add(line("CREDIT", retained.getId(), netIncome, null, null, "当期純利益の繰越"));
        } else if (netIncome.signum() < 0) {
            lines.add(line("DEBIT", retained.getId(), netIncome.negate(), null, null, "当期純損失の繰越"));
        }

        // 最終月が一時的に CLOSED ならトランザクション内だけで OPEN に開いて振替仕訳を記帳し、直後に戻す
        String lastYm = YearMonth.from(period.getEndDate()).toString();
        GlPeriodMonth pm = periodMonthMapper.lock(tenantId, entityId, lastYm);
        String prevStatus = pm == null ? null : pm.getStatus();
        if (pm != null && "CLOSED".equals(prevStatus)) {
            setPeriodMonthStatus(tenantId, pm.getId(), "OPEN");
        }
        try {
            String cfEvent = "CF:" + period.getId() + ":" + System.currentTimeMillis();
            GlEntry cfEntry = entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                    tenantId, entityId, period.getEndDate(), "CARRY_FORWARD",
                    "損益振替・次期繰越（" + period.getName() + "）",
                    "CARRY_FORWARD", period.getId(), cfEvent,
                    0, "期確定に伴う損益振替", lines,
                    scopeService.currentUserId(), scopeService.currentUserName()));
            return cfEntry.getId();
        } finally {
            if (pm != null && "CLOSED".equals(prevStatus)) {
                setPeriodMonthStatus(tenantId, pm.getId(), "CLOSED");
            }
        }
    }

    /** 期の行を FOR UPDATE で取り、待っている間に変わった状態を読む。 */
    private GlPeriod lockPeriod(String tenantId, Long entityId, Long periodId) {
        requirePeriod(tenantId, entityId, periodId);
        return periodMapper.selectByIdForUpdate(periodId, tenantId);
    }

    private void setPeriodMonthStatus(String tenantId, Long pmId, String status) {
        periodMonthMapper.update(null, new UpdateWrapper<GlPeriodMonth>()
                .eq("id", pmId)
                .eq("tenant_id", tenantId)
                .set("status", status));
    }

    private GlStatement insertStatementSnapshot(String tenantId, Long entityId, GlPeriod period,
                                                StatementsBundleView bundle, ConsumptionTaxSummaryView taxSummary,
                                                String status) {
        Integer maxVer = statementMapper.selectList(new LambdaQueryWrapper<GlStatement>()
                        .eq(GlStatement::getTenantId, tenantId)
                        .eq(GlStatement::getLegalEntityId, entityId)
                        .eq(GlStatement::getPeriodId, period.getId())
                        .orderByDesc(GlStatement::getVersionNo)
                        .last("LIMIT 1"))
                .stream().map(GlStatement::getVersionNo).findFirst().orElse(0);
        GlStatement s = new GlStatement();
        s.setTenantId(tenantId);
        s.setLegalEntityId(entityId);
        s.setPeriodId(period.getId());
        s.setVersionNo(maxVer + 1);
        s.setStatementStatus(status);
        s.setOutsourcingDisplaySection(bundle.getOutsourcingDisplaySection());
        s.setTaxAccountingMethod(bundle.getTaxAccountingMethod());
        s.setTotalAssets(bundle.getBalanceSheet().getTotalAssets());
        s.setTotalLiabilities(bundle.getBalanceSheet().getTotalLiabilities());
        s.setTotalEquity(bundle.getBalanceSheet().getTotalEquity());
        s.setNetIncome(bundle.getIncomeStatement().getNetIncome());
        s.setOperatingIncome(bundle.getIncomeStatement().getOperatingIncome());
        s.setOrdinaryIncome(bundle.getIncomeStatement().getOrdinaryIncome());
        s.setBsJson(toJson(bundle.getBalanceSheet()));
        s.setPlJson(toJson(bundle.getIncomeStatement()));
        s.setSceJson(toJson(bundle.getEquityChanges()));
        s.setNotesJson(toJson(bundle.getNotes()));
        s.setTaxSummaryJson(toJson(taxSummary));
        s.setValidationJson(toJson(bundle.getValidation()));
        s.setGeneratedBy(scopeService.currentUserId());
        s.setGeneratedByName(scopeService.currentUserName());
        s.setGeneratedAt(LocalDateTime.now(clock));
        statementMapper.insert(s);
        return s;
    }

    private StatementNotesView loadOrDefaultNotes(String tenantId, Long entityId, GlPeriod period) {
        GlStatementNote existing = noteMapper.selectOne(new LambdaQueryWrapper<GlStatementNote>()
                .eq(GlStatementNote::getTenantId, tenantId)
                .eq(GlStatementNote::getLegalEntityId, entityId)
                .eq(GlStatementNote::getPeriodId, period.getId()));
        if (existing != null && existing.getNotesJson() != null) {
            return fromJson(existing.getNotesJson(), StatementNotesView.class);
        }
        GlSetting setting = settingMapper.selectEffective(tenantId, entityId, period.getEndDate());
        boolean exclusive = setting == null || "EXCLUSIVE".equals(setting.getTaxAccountingMethod());
        List<GlFixedAsset> assets = fixedAssetMapper.selectList(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getLegalEntityId, entityId));
        boolean hasDeferred = assets.stream().anyMatch(a -> "DEFERRED".equals(a.getAssetKind()));
        StatementNotesView n = new StatementNotesView();
        n.setDepreciationPolicy("有形固定資産（工具器具備品）は200%定率法、無形固定資産（ソフトウェア）は定額法を採用しております（耐用年数省令に基づく）。");
        n.setDeferredAssetPolicy(hasDeferred
                ? "創立費・開業費等の繰延資産は、支出の効果の及ぶ期間（原則5年以内）で償却しております（税務上は任意償却）。"
                : "該当事項はありません。");
        n.setConsumptionTaxPolicy("消費税及び地方消費税の会計処理は、" + (exclusive ? "税抜方式" : "税込方式") + "によっております。");
        n.setEquityChangesNote("発行済株式の種類及び総数並びに剰余金の配当に関する事項は別途株主総会議事録のとおりです。");
        n.setOtherNotes("");
        return n;
    }

    private Map<String, BigDecimal> extractClosingBsBalances(StatementsBundleView bundle) {
        Map<String, BigDecimal> m = new LinkedHashMap<>();
        for (StatementLine l : bundle.getBalanceSheet().getCurrentAssets()) m.put(l.getAccountCode(), l.getClosingBalance());
        for (StatementLine l : bundle.getBalanceSheet().getFixedAssets()) m.put(l.getAccountCode(), l.getClosingBalance());
        for (StatementLine l : bundle.getBalanceSheet().getDeferredAssets()) m.put(l.getAccountCode(), l.getClosingBalance());
        for (StatementLine l : bundle.getBalanceSheet().getCurrentLiabilities()) m.put(l.getAccountCode(), l.getClosingBalance());
        for (StatementLine l : bundle.getBalanceSheet().getFixedLiabilities()) m.put(l.getAccountCode(), l.getClosingBalance());
        for (StatementLine l : bundle.getBalanceSheet().getEquityRows()) m.put(l.getAccountCode(), l.getClosingBalance());
        return m;
    }

    private GlCarryForward upsertCarryForward(String tenantId, Long entityId, Long fromPeriodId, Long toPeriodId,
                                              int isProvisional, Long closingEntryId, Long statementId,
                                              Map<String, BigDecimal> balances) {
        GlCarryForward existing = carryForwardMapper.selectOne(new LambdaQueryWrapper<GlCarryForward>()
                .eq(GlCarryForward::getTenantId, tenantId)
                .eq(GlCarryForward::getLegalEntityId, entityId)
                .eq(GlCarryForward::getFromPeriodId, fromPeriodId));
        LocalDateTime now = LocalDateTime.now(clock);
        if (existing == null) {
            GlCarryForward cf = new GlCarryForward();
            cf.setTenantId(tenantId);
            cf.setLegalEntityId(entityId);
            cf.setFromPeriodId(fromPeriodId);
            cf.setToPeriodId(toPeriodId);
            cf.setIsProvisional(isProvisional);
            cf.setClosingEntryId(closingEntryId);
            cf.setStatementId(statementId);
            cf.setBalancesJson(toJson(balances));
            cf.setExecutedBy(scopeService.currentUserId());
            cf.setExecutedAt(now);
            cf.setUpdatedAt(now);
            cf.setVersion(0);
            carryForwardMapper.insert(cf);
            return cf;
        }
        carryForwardMapper.update(null, new UpdateWrapper<GlCarryForward>()
                .eq("id", existing.getId())
                .eq("tenant_id", tenantId)
                .set("to_period_id", toPeriodId)
                .set("is_provisional", isProvisional)
                .set("closing_entry_id", closingEntryId)
                .set("statement_id", statementId)
                .set("balances_json", toJson(balances))
                .set("executed_by", scopeService.currentUserId())
                .set("executed_at", now)
                .set("updated_at", now)
                .setSql("version = version + 1"));
        return carryForwardMapper.selectById(existing.getId());
    }

    // ------------------------------------------------------------ helpers

    private CarryForwardView toCarryForwardView(GlCarryForward cf) {
        CarryForwardView v = new CarryForwardView();
        v.setId(cf.getId());
        v.setFromPeriodId(cf.getFromPeriodId());
        v.setToPeriodId(cf.getToPeriodId());
        v.setProvisional(Integer.valueOf(1).equals(cf.getIsProvisional()));
        v.setClosingEntryId(cf.getClosingEntryId());
        v.setStatementId(cf.getStatementId());
        v.setExecutedAt(cf.getExecutedAt());
        v.setBalances(fromJson(cf.getBalancesJson(), new TypeReference<>() {}));
        return v;
    }

    private StatementVersionView toVersionView(GlStatement s) {
        StatementVersionView v = new StatementVersionView();
        v.setId(s.getId());
        v.setVersionNo(s.getVersionNo());
        v.setStatementStatus(s.getStatementStatus());
        v.setTotalAssets(s.getTotalAssets());
        v.setTotalLiabilities(s.getTotalLiabilities());
        v.setTotalEquity(s.getTotalEquity());
        v.setNetIncome(s.getNetIncome());
        v.setGeneratedAt(s.getGeneratedAt());
        v.setGeneratedByName(s.getGeneratedByName());
        return v;
    }

    private GlPeriod requirePeriod(String tenantId, Long entityId, Long periodId) {
        GlPeriod p = periodMapper.selectById(periodId);
        if (p == null || !Objects.equals(tenantId, p.getTenantId()) || !Objects.equals(entityId, p.getLegalEntityId())) {
            throw BusinessException.of(404, "error.gl.period.notFound");
        }
        return p;
    }

    private void assertNotFinalized(GlPeriod p) {
        if ("FINALIZED".equals(p.getStatus())) {
            throw BusinessException.of(409, "error.gl.period.finalized");
        }
    }

    private GlPeriod findPrevPeriod(String tenantId, Long entityId, GlPeriod current) {
        if (current == null || current.getStartDate() == null) return null;
        return periodMapper.selectOne(new LambdaQueryWrapper<GlPeriod>()
                .eq(GlPeriod::getTenantId, tenantId)
                .eq(GlPeriod::getLegalEntityId, entityId)
                .lt(GlPeriod::getEndDate, current.getStartDate())
                .orderByDesc(GlPeriod::getEndDate)
                .last("LIMIT 1"));
    }

    private GlPeriod findNextPeriod(String tenantId, Long entityId, GlPeriod current) {
        if (current == null || current.getEndDate() == null) return null;
        return periodMapper.selectOne(new LambdaQueryWrapper<GlPeriod>()
                .eq(GlPeriod::getTenantId, tenantId)
                .eq(GlPeriod::getLegalEntityId, entityId)
                .gt(GlPeriod::getStartDate, current.getEndDate())
                .orderByAsc(GlPeriod::getStartDate)
                .last("LIMIT 1"));
    }

    private static List<SubledgerGroup> safeGroups(SubledgerResponse sub) {
        return (sub == null || sub.getGroups() == null) ? List.of() : sub.getGroups();
    }

    private static Map<String, BigDecimal> sumSubledgerByAccount(SubledgerResponse sub) {
        Map<String, BigDecimal> map = new HashMap<>();
        for (SubledgerGroup g : safeGroups(sub)) {
            map.merge(g.getAccountCode(), nz(g.getClosingBalance()), BigDecimal::add);
        }
        return map;
    }

    private static String buildCombinedFinalizeReason(String baseReason, String bankReason,
                                                      String abnormalReason, String businessArReason, BigDecimal arDiff) {
        List<String> parts = new ArrayList<>();
        // 第3回低2・第4回低1: 例外を認めた根拠（差額を含む）が欠落しないよう先頭に配置し、500文字超は切り捨てず拒否する
        if (bankReason != null) parts.add("銀行照合例外: " + bankReason);
        if (abnormalReason != null) parts.add("逆残高例外: " + abnormalReason);
        if (businessArReason != null) {
            String diffSuffix = arDiff == null ? "" : "(差額 ¥" + formatYen(arDiff) + ")";
            parts.add("業務売掛差例外" + diffSuffix + ": " + businessArReason);
        }
        if (blankToNull(baseReason) != null) parts.add(baseReason.trim());
        if (parts.isEmpty()) return null;
        String joined = String.join(" / ", parts);
        if (joined.length() > 500) {
            throw BusinessException.of(400, "error.gl.validation.reasonTooLong");
        }
        return joined;
    }

    private List<GlAccount> listAccounts(String tenantId, Long entityId) {
        return accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .orderByAsc(GlAccount::getSortOrder)
                .orderByAsc(GlAccount::getCode));
    }

    private Map<String, GlAccount> accountsByCode(String tenantId, Long entityId) {
        return listAccounts(tenantId, entityId).stream()
                .collect(Collectors.toMap(GlAccount::getCode, a -> a, (a, b) -> a));
    }

    private GlAccount requireAccount(String tenantId, Long entityId, Long accountId) {
        GlAccount a = accountMapper.selectById(accountId);
        if (a == null || !Objects.equals(tenantId, a.getTenantId()) || !Objects.equals(entityId, a.getLegalEntityId())) {
            throw BusinessException.of(404, "error.gl.account.notFound");
        }
        return a;
    }

    private static GlAccount reqByCode(Map<String, GlAccount> byCode, String code) {
        GlAccount a = byCode.get(code);
        if (a == null) throw BusinessException.of(400, "error.gl.account.notFound");
        return a;
    }

    private static GlTaxCode findBestTaxCode(List<GlTaxCode> list, BigDecimal rate, LocalDate asOf) {
        if (list == null || list.isEmpty()) return null;
        if (rate == null) {
            return list.stream()
                    .filter(t -> !t.getEffectiveFrom().isAfter(asOf) && (t.getEffectiveTo() == null || !t.getEffectiveTo().isBefore(asOf)))
                    .findFirst()
                    .orElse(list.get(0));
        }
        return list.stream()
                .filter(t -> t.getTaxRate() != null && t.getTaxRate().compareTo(rate) == 0)
                .filter(t -> !t.getEffectiveFrom().isAfter(asOf) && (t.getEffectiveTo() == null || !t.getEffectiveTo().isBefore(asOf)))
                .findFirst()
                .orElse(list.stream().filter(t -> t.getTaxRate() != null && t.getTaxRate().compareTo(rate) == 0).findFirst()
                        .orElse(list.get(0)));
    }

    private static LineRequest line(String side, Long accountId, BigDecimal amount, String partnerName, String taxCode, String desc) {
        LineRequest lr = new LineRequest();
        lr.setSide(side);
        lr.setAccountId(accountId);
        lr.setAmount(amount);
        lr.setSubledgerName(partnerName);
        lr.setTaxCode(taxCode);
        lr.setDescription(desc);
        return lr;
    }

    private static StatementLine stmtLine(GlAccount a, BigDecimal opening, BigDecimal closing, BigDecimal amt, boolean contra) {
        StatementLine l = new StatementLine();
        l.setAccountCode(a.getCode());
        l.setAccountName(a.getName());
        l.setDisplaySection(a.getDisplaySection());
        l.setOpeningBalance(opening);
        l.setClosingBalance(closing);
        l.setAmount(amt);
        l.setContra(contra);
        return l;
    }

    private static EquityColumn eqCol(String code, String name) {
        EquityColumn c = new EquityColumn();
        c.setAccountCode(code);
        c.setAccountName(name);
        return c;
    }

    private static EquityChangeRow eqRow(String label, Map<String, BigDecimal> values) {
        EquityChangeRow r = new EquityChangeRow();
        r.setLabel(label);
        r.setValues(values);
        r.setTotal(sumMap(values));
        return r;
    }

    /** 画面に返す文言を、利用者の言語で組み立てる。数は桁区切りを付けずにそのまま出す。 */
    private String msg(String key, Object... args) {
        return messageSource.getMessage(key, java.util.Arrays.stream(args).map(String::valueOf).toArray(),
                org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    private static ChecklistItem chk(String code, String label, boolean ok, String level,
                                     String detail, BigDecimal amount, Long count, String linkUrl) {
        ChecklistItem i = new ChecklistItem();
        i.setCode(code);
        i.setLabel(label);
        i.setOk(ok);
        i.setLevel(level);
        i.setDetail(detail);
        i.setAmount(amount);
        i.setCount(count);
        i.setLinkUrl(linkUrl);
        return i;
    }

    private static ValidationEquation eq(String code, String label, boolean valid,
                                         BigDecimal left, BigDecimal right, BigDecimal diff, String detail,
                                         String detailCode, List<String> detailAccounts) {
        ValidationEquation e = new ValidationEquation();
        e.setCode(code);
        e.setLabel(label);
        e.setValid(valid);
        e.setLeftValue(left);
        e.setRightValue(right);
        e.setDifference(diff);
        e.setDetail(detail);
        e.setDetailCode(detailCode);
        e.setDetailAccounts(detailAccounts);
        return e;
    }

    private static BigDecimal sumAmt(List<StatementLine> list) {
        return list.stream().map(l -> nz(l.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal sumMap(Map<String, BigDecimal> map) {
        return map.values().stream().map(GlYearEndServiceImpl::nz).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static void writeCsvLines(BufferedWriter w, String stmt, String sec, List<StatementLine> lines) throws IOException {
        for (StatementLine l : lines) {
            CsvUtils.appendLine(w, stmt, sec, l.getAccountCode(), l.getAccountName(), nz(l.getAmount()).toPlainString());
        }
    }

    private static void addHeader(PdfPTable t, Font f, String... labels) {
        for (String s : labels) {
            PdfPCell c = new PdfPCell(new Phrase(s, f));
            c.setBackgroundColor(new Color(235, 238, 242));
            c.setHorizontalAlignment(Element.ALIGN_CENTER);
            c.setPadding(3f);
            t.addCell(c);
        }
    }

    private static void addSection(PdfPTable t, Font hdr, String title, List<StatementLine> rows, Font f, String totalLabel, BigDecimal total) {
        PdfPCell sec = new PdfPCell(new Phrase("[" + title + "]", hdr));
        sec.setColspan(3);
        sec.setBackgroundColor(new Color(248, 249, 250));
        sec.setPadding(2.5f);
        t.addCell(sec);
        for (StatementLine r : rows) {
            addCell(t, f, r.getAccountCode(), Element.ALIGN_LEFT);
            addCell(t, f, r.getAccountName(), Element.ALIGN_LEFT);
            addCell(t, f, formatYen(r.getAmount()), Element.ALIGN_RIGHT);
        }
        addCell(t, hdr, "", Element.ALIGN_LEFT);
        addCell(t, hdr, totalLabel, Element.ALIGN_RIGHT);
        addCell(t, hdr, formatYen(total), Element.ALIGN_RIGHT);
    }

    private static void addTotal(PdfPTable t, Font hdr, String label, BigDecimal amount) {
        PdfPCell l = new PdfPCell(new Phrase(label, hdr));
        l.setColspan(2);
        l.setBackgroundColor(new Color(230, 236, 245));
        l.setHorizontalAlignment(Element.ALIGN_RIGHT);
        l.setPadding(3f);
        t.addCell(l);
        PdfPCell v = new PdfPCell(new Phrase(formatYen(amount), hdr));
        v.setBackgroundColor(new Color(230, 236, 245));
        v.setHorizontalAlignment(Element.ALIGN_RIGHT);
        v.setPadding(3f);
        t.addCell(v);
    }

    private static void addCell(PdfPTable t, Font f, String s, int align) {
        PdfPCell c = new PdfPCell(new Phrase(s == null ? "" : s, f));
        c.setHorizontalAlignment(align);
        c.setPadding(2.5f);
        t.addCell(c);
    }

    private static void addNoteParagraph(Document doc, Font hdr, Font f, String heading, String body) throws Exception {
        Paragraph h = new Paragraph(heading, hdr);
        h.setSpacingBefore(6f);
        doc.add(h);
        doc.add(new Paragraph(body == null ? "" : body, f));
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            throw new IllegalStateException("JSON serialization failed", e);
        }
    }

    private <T> T fromJson(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            throw new IllegalStateException("JSON deserialization failed", e);
        }
    }

    private <T> T fromJson(String json, TypeReference<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            throw new IllegalStateException("JSON deserialization failed", e);
        }
    }

    private static Object col(Map<String, Object> row, String key) {
        if (row.containsKey(key)) return row.get(key);
        for (var e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) return e.getValue();
        }
        return null;
    }

    private static Long asLong(Object o) {
        return o instanceof Number n ? n.longValue() : (o == null ? null : Long.parseLong(o.toString()));
    }

    private static BigDecimal asBd(Object o) {
        BigDecimal v = asBdNullable(o);
        return v == null ? BigDecimal.ZERO : v;
    }

    private static BigDecimal asBdNullable(Object o) {
        if (o == null) return null;
        return o instanceof BigDecimal bd ? bd : new BigDecimal(o.toString());
    }

    private static String formatYen(BigDecimal v) {
        return String.format("%,d", nz(v).longValue());
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
