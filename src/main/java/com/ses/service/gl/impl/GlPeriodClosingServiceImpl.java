package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.dto.gl.GlBookDtos.ReconciliationDiagnostics;
import com.ses.dto.gl.GlClosingDtos.CheckItem;
import com.ses.dto.gl.GlClosingDtos.MonthCloseRequest;
import com.ses.dto.gl.GlClosingDtos.MonthReopenRequest;
import com.ses.dto.gl.GlClosingDtos.MonthStatusView;
import com.ses.dto.gl.GlClosingDtos.PendingItemView;
import com.ses.dto.gl.GlClosingDtos.PeriodEventView;
import com.ses.entity.MonthlyClosing;
import com.ses.entity.gl.GlAutoJournalPending;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlPeriodEvent;
import com.ses.entity.gl.GlPeriodMonth;
import com.ses.mapper.MonthlyClosingMapper;
import com.ses.mapper.gl.GlAutoJournalPendingMapper;
import com.ses.mapper.gl.GlBookMapper;
import com.ses.mapper.gl.GlDraftMapper;
import com.ses.mapper.gl.GlPeriodEventMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.mapper.gl.GlPeriodMonthMapper;
import com.ses.service.gl.GlBookService;
import com.ses.service.gl.GlDefaultAccounts;
import com.ses.service.gl.GlPeriodClosingService;
import com.ses.service.gl.GlScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 会計の月の締め・期の確定・申告日ロック（AC-05 #1569）サービス実装。
 *
 * <p>ロック順（デッドロック防止）:
 * {@code t_monthly_closing} → {@code t_gl_period} → {@code t_gl_period_month}。</p>
 */
@Service
@RequiredArgsConstructor
public class GlPeriodClosingServiceImpl implements GlPeriodClosingService {

    private final GeneralLedgerProperties properties;
    private final GlScopeService scopeService;
    private final GlPeriodMapper periodMapper;
    private final GlPeriodMonthMapper periodMonthMapper;
    private final GlPeriodEventMapper periodEventMapper;
    private final GlAutoJournalPendingMapper pendingMapper;
    private final GlDraftMapper draftMapper;
    private final GlBookMapper bookMapper;
    private final GlBookService bookService;
    private final MonthlyClosingMapper monthlyClosingMapper;
    private final com.ses.mapper.gl.GlPostingRequestMapper postingRequestMapper;
    private final org.springframework.context.MessageSource messageSource;
    private final Clock clock;

    /** 期確定再開時の繰越仕訳取消フック（#1576）。循環参照を避けるため任意・遅延注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private com.ses.service.gl.GlCarryForwardReopenHook carryForwardReopenHook;

    /** 期確定の検証・損益振替・決算書保存・繰越を一本化するため遅延注入（#1576 高2）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    @org.springframework.context.annotation.Lazy
    private com.ses.service.gl.GlYearEndService yearEndService;

    /** 銀行の残高の確認（#1859）。取込の mapper だけを使い、銀行明細の service との循環参照を避ける。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.IssuerBankAccountMapper bankAccountMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.gl.BankStatementImportMapper bankImportMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.gl.BankStatementLineMapper bankLineMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public GlPeriod lockAndAssertMonthOpen(String tenantId, Long legalEntityId, LocalDate txDate) {
        GlPeriod period = periodMapper.selectByDate(tenantId, legalEntityId, txDate);
        if (period == null) {
            throw BusinessException.of(400, "error.gl.period.notFoundForDate", txDate.toString());
        }
        GlPeriod lockedPeriod = periodMapper.selectByIdForUpdate(period.getId(), tenantId);
        if (lockedPeriod == null || "FINALIZED".equals(lockedPeriod.getStatus())) {
            throw BusinessException.of(409, "error.gl.period.finalized");
        }
        String ym = YearMonth.from(txDate).toString();
        periodMonthMapper.initIfAbsent(tenantId, legalEntityId, lockedPeriod.getId(), ym);
        GlPeriodMonth lockedMonth = periodMonthMapper.lock(tenantId, legalEntityId, ym);
        if (lockedMonth == null || !"OPEN".equals(lockedMonth.getStatus())) {
            throw BusinessException.of(409, "error.gl.closing.monthClosed", ym);
        }
        return lockedPeriod;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assertMonthOpenIfEnabled(String tenantId, Long legalEntityId, LocalDate txDate) {
        if (!properties.isEnabled() || txDate == null || legalEntityId == null) {
            return;
        }
        String ym = YearMonth.from(txDate).toString();
        GlPeriodMonth row = periodMonthMapper.lock(tenantId, legalEntityId, ym);
        if (row != null && !"OPEN".equals(row.getStatus())) {
            throw BusinessException.of(409, "error.gl.closing.monthClosed", ym);
        }
    }

    @Override
    public void assertNoGlMonthClosedIfEnabled(String tenantId, String workMonth) {
        if (!properties.isEnabled() || workMonth == null || workMonth.isBlank()) {
            return;
        }
        List<GlPeriodMonth> closed = periodMonthMapper.selectClosedByTenantMonth(tenantId, workMonth);
        if (closed != null && !closed.isEmpty()) {
            throw BusinessException.of(409, "error.closing.glMonthClosed", workMonth);
        }
    }

    @Override
    public boolean isMonthOpen(String tenantId, Long legalEntityId, LocalDate txDate) {
        GlPeriod period = periodMapper.selectByDate(tenantId, legalEntityId, txDate);
        if (period == null || "FINALIZED".equals(period.getStatus())) {
            return false;
        }
        String ym = YearMonth.from(txDate).toString();
        GlPeriodMonth m = periodMonthMapper.selectOne(new LambdaQueryWrapper<GlPeriodMonth>()
                .eq(GlPeriodMonth::getTenantId, tenantId)
                .eq(GlPeriodMonth::getLegalEntityId, legalEntityId)
                .eq(GlPeriodMonth::getWorkMonth, ym));
        return m == null || "OPEN".equals(m.getStatus());
    }

    @Override
    public MonthStatusView getMonthStatus(Long legalEntityId, String workMonth) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        YearMonth ym = YearMonth.parse(workMonth);
        return buildMonthStatus(tenantId, entityId, ym);
    }

    @Override
    public List<MonthStatusView> listPeriodMonths(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlPeriod period = periodMapper.selectById(periodId);
        if (period == null || !Objects.equals(tenantId, period.getTenantId())
                || !Objects.equals(entityId, period.getLegalEntityId())) {
            throw BusinessException.of(404, "error.gl.period.notFound");
        }
        List<MonthStatusView> result = new ArrayList<>();
        YearMonth startYm = YearMonth.from(period.getStartDate());
        YearMonth endYm = YearMonth.from(period.getEndDate());
        String startMonthStr = startYm.toString();
        String endMonthStr = endYm.toString();

        // 月締め状態・業務月次締めをまとめて取得し N+1 を避ける
        java.util.Map<String, GlPeriodMonth> glMonths = periodMonthMapper.selectList(
                        new LambdaQueryWrapper<GlPeriodMonth>()
                                .eq(GlPeriodMonth::getTenantId, tenantId)
                                .eq(GlPeriodMonth::getLegalEntityId, entityId)
                                .ge(GlPeriodMonth::getWorkMonth, startMonthStr)
                                .le(GlPeriodMonth::getWorkMonth, endMonthStr))
                .stream().collect(java.util.stream.Collectors.toMap(GlPeriodMonth::getWorkMonth, m -> m, (a, b) -> a));
        java.util.Map<String, MonthlyClosing> bizMonths = monthlyClosingMapper.selectList(
                        new LambdaQueryWrapper<MonthlyClosing>()
                                .eq(MonthlyClosing::getTenantId, tenantId)
                                .ge(MonthlyClosing::getWorkMonth, startMonthStr)
                                .le(MonthlyClosing::getWorkMonth, endMonthStr))
                .stream().collect(java.util.stream.Collectors.toMap(MonthlyClosing::getWorkMonth, m -> m, (a, b) -> a));
        boolean hasAutoInvoiceEntries = bookMapper.countAutoInvoiceEntries(tenantId, entityId) > 0;

        YearMonth cur = startYm;
        while (!cur.isAfter(endYm)) {
            String ms = cur.toString();
            result.add(buildMonthStatus(tenantId, entityId, cur, period, glMonths.get(ms), bizMonths.get(ms), hasAutoInvoiceEntries));
            cur = cur.plusMonths(1);
        }
        return result;
    }

    private MonthStatusView buildMonthStatus(String tenantId, Long entityId, YearMonth ym) {
        String monthStr = ym.toString();
        GlPeriod period = periodMapper.selectByDate(tenantId, entityId, ym.atEndOfMonth());
        if (period == null) {
            period = periodMapper.selectByDate(tenantId, entityId, ym.atDay(1));
        }
        GlPeriodMonth monthRow = periodMonthMapper.findWithoutLock(tenantId, entityId, monthStr);
        MonthlyClosing biz = monthlyClosingMapper.selectOne(new LambdaQueryWrapper<MonthlyClosing>()
                .eq(MonthlyClosing::getTenantId, tenantId)
                .eq(MonthlyClosing::getWorkMonth, monthStr));
        boolean hasAutoInvoiceEntries = bookMapper.countAutoInvoiceEntries(tenantId, entityId) > 0;
        return buildMonthStatus(tenantId, entityId, ym, period, monthRow, biz, hasAutoInvoiceEntries);
    }

    private MonthStatusView buildMonthStatus(String tenantId, Long entityId, YearMonth ym,
                                             GlPeriod period, GlPeriodMonth monthRow,
                                             MonthlyClosing biz, boolean hasAutoInvoiceEntries) {
        String monthStr = ym.toString();
        LocalDate monthStart = ym.atDay(1);
        LocalDate monthEnd = ym.atEndOfMonth();

        String glStatus = monthRow == null ? "OPEN" : monthRow.getStatus();
        boolean bizClosed = biz != null && biz.getConfirmedAt() != null;

        long pendingCount = pendingMapper.countPending(tenantId, entityId, monthStr);
        long draftCount = draftMapper.countByDateRange(tenantId, entityId, monthStart, monthEnd);

        List<CheckItem> blockers = new ArrayList<>();
        List<CheckItem> warnings = new ArrayList<>();

        if (!bizClosed) {
            blockers.add(item("BUSINESS_NOT_CLOSED", msg("error.gl.closing.notReady.businessNotClosed"), null, null));
        }
        if (pendingCount > 0) {
            long unassigned = pendingMapper.countUnassignedPending(tenantId, monthStr);
            if (unassigned > 0) {
                blockers.add(item("PENDING_AUTO_JOURNAL",
                        msg("gl.closing.check.pendingUnassigned", pendingCount, unassigned),
                        pendingCount, null));
            } else {
                blockers.add(item("PENDING_AUTO_JOURNAL", msg("error.gl.closing.notReady.pendingAutoJournal", pendingCount), pendingCount, null));
            }
        }
        // GL-R05: 止まった一覧に出る前の依頼（作成待ち・作成中）が残ったまま締めると、締めた後の月に仕訳が入れない
        long inProgress = postingRequestMapper.countUnfinished(tenantId, entityId, monthStr, monthStr);
        if (inProgress > 0) {
            blockers.add(item("POSTING_IN_PROGRESS", msg("error.gl.closing.notReady.postingInProgress", inProgress), inProgress, null));
        }
        if (draftCount > 0) {
            blockers.add(item("DRAFTS_REMAIN", msg("error.gl.closing.notReady.draftsRemain", draftCount), draftCount, null));
        }
        ReconciliationDiagnostics diag = bookService.diagnose(entityId, monthEnd);
        if (!diag.isJournalTrialBalanceMatch()) {
            blockers.add(item("JOURNAL_TB_MISMATCH", msg("error.gl.closing.notReady.journalTbMismatch"), null,
                    diag.getJournalTotalDebit().subtract(diag.getTrialBalanceTotalDebit())));
        }
        if (!diag.isSubledgerGlMatch()) {
            blockers.add(item("SUBLEDGER_GL_MISMATCH", msg("error.gl.closing.notReady.subledgerGlMismatch"), null,
                    diag.getGlArBalance().subtract(diag.getSubledgerArBalance())));
        }
        if (!diag.isBusinessArMatch()) {
            BigDecimal arDiff = diag.getBusinessArTotal().subtract(diag.getGlArBalance());
            if (hasAutoInvoiceEntries) {
                blockers.add(item("BUSINESS_AR_MISMATCH", msg("error.gl.closing.notReady.businessArMismatch"),
                        (long) diag.getArMismatches().size(), arDiff));
            } else {
                warnings.add(item("BUSINESS_AR_MISMATCH_MANUAL_PHASE",
                        msg("gl.closing.check.businessArManual"),
                        (long) diag.getArMismatches().size(), arDiff));
            }
        }

        // #1859: 銀行明細を取り込んだ口座は、月末の残高が会計の預金残高と合うことを締める前に確かめる（理由を書けば締められる）
        List<BankDiff> bankDiffs = bankDiffsAt(tenantId, entityId, monthEnd);
        if (!bankDiffs.isEmpty()) {
            blockers.add(item("BANK_BALANCE_MISMATCH", msg("gl.closing.check.bankDiff", bankDiffText(bankDiffs)),
                    (long) bankDiffs.size(),
                    bankDiffs.stream().map(d -> d.diff().abs()).reduce(BigDecimal.ZERO, BigDecimal::add)));
        }

        // 仮払金・仮受金の残高は注意のみ
        BigDecimal advPay = safe(bookMapper.sumNetDebitByAccountCode(tenantId, entityId,
                GlDefaultAccounts.CODE_ADVANCE_PAYMENT, monthEnd));
        if (advPay.signum() != 0) {
            warnings.add(item("ADVANCE_PAYMENT_BALANCE", msg("gl.closing.check.advancePayment"), null, advPay));
        }
        BigDecimal susRec = safe(bookMapper.sumNetDebitByAccountCode(tenantId, entityId,
                GlDefaultAccounts.CODE_SUSPENSE_RECEIPT, monthEnd));
        if (susRec.signum() != 0) {
            warnings.add(item("SUSPENSE_RECEIPT_BALANCE", msg("gl.closing.check.suspenseReceipt"), null, susRec.negate()));
        }

        MonthStatusView v = new MonthStatusView();
        v.setLegalEntityId(entityId);
        v.setPeriodId(period == null ? null : period.getId());
        v.setPeriodName(period == null ? null : period.getName());
        v.setWorkMonth(monthStr);
        v.setGlStatus(glStatus);
        v.setBusinessMonthClosed(bizClosed);
        v.setClosedAt(monthRow == null ? null : monthRow.getClosedAt());
        v.setClosedBy(monthRow == null ? null : monthRow.getClosedBy());
        v.setBankDiffOverrideReason(monthRow == null ? null : monthRow.getBankDiffOverrideReason());
        v.setPendingAutoJournalCount(pendingCount);
        v.setDraftCount(draftCount);
        v.setBlockers(blockers);
        v.setWarnings(warnings);
        v.setReadyToClose("OPEN".equals(glStatus) && period != null && blockers.isEmpty());
        return v;
    }

    /** 銀行の残高と会計の預金残高の差（銀行−会計）。 */
    private record BankDiff(String label, BigDecimal diff) {
    }

    /** 月末の時点で残高が合わない口座。銀行明細をまだ取り込んでいない口座は比べようがないため対象にしない。 */
    private List<BankDiff> bankDiffsAt(String tenantId, Long entityId, LocalDate asOf) {
        if (bankAccountMapper == null || bankImportMapper == null || bankLineMapper == null) {
            return List.of();
        }
        List<com.ses.entity.IssuerBankAccount> accounts = bankAccountMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.IssuerBankAccount>()
                        .eq(com.ses.entity.IssuerBankAccount::getLegalEntityId, entityId)
                        .orderByAsc(com.ses.entity.IssuerBankAccount::getId));
        List<BankDiff> diffs = new ArrayList<>();
        for (com.ses.entity.IssuerBankAccount account : accounts) {
            BigDecimal bank = GlBankBalances.at(bankImportMapper, bankLineMapper, tenantId, account.getId(), asOf);
            if (bank == null) {
                continue;
            }
            BigDecimal diff = bank.subtract(safe(bankLineMapper.selectGlBankBalance(
                    tenantId, entityId, account.getId(), asOf)));
            if (diff.signum() != 0) {
                diffs.add(new BankDiff(account.getBankName() == null ? "#" + account.getId()
                        : account.getBankName(), diff));
            }
        }
        return diffs;
    }

    private static String bankDiffText(List<BankDiff> diffs) {
        return diffs.stream().map(d -> d.label() + " ¥" + String.format("%,d", d.diff().longValue()))
                .collect(java.util.stream.Collectors.joining(" / "));
    }

    /**
     * GL-R04: lock を待つ間にほかの人が commit した下書き・仕訳・止まった一覧を必ず見て判定するため READ COMMITTED にする。
     * REPEATABLE READ では法人の確認（普通の SELECT）の時点で見える範囲が決まり、lock が取れた後に読んでも古い。
     */
    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public GlPeriodMonth closeMonth(MonthCloseRequest request) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        YearMonth ym = YearMonth.parse(request.getWorkMonth());
        LocalDate monthEnd = ym.atEndOfMonth();

        // ロック順（デッドロック防止）: t_monthly_closing → t_gl_period → t_gl_period_month
        monthlyClosingMapper.ensureRow(tenantId, ym.toString());
        MonthlyClosing bizLocked = monthlyClosingMapper.selectForUpdate(tenantId, ym.toString());

        GlPeriod period = periodMapper.selectByDate(tenantId, entityId, monthEnd);
        if (period == null) {
            period = periodMapper.selectByDate(tenantId, entityId, ym.atDay(1));
        }
        if (period == null) {
            throw BusinessException.of(400, "error.gl.period.notFoundForDate", monthEnd.toString());
        }
        GlPeriod lockedPeriod = periodMapper.selectByIdForUpdate(period.getId(), tenantId);
        if ("FINALIZED".equals(lockedPeriod.getStatus())) {
            throw BusinessException.of(409, "error.gl.period.finalized");
        }
        periodMonthMapper.initIfAbsent(tenantId, entityId, lockedPeriod.getId(), ym.toString());
        GlPeriodMonth locked = periodMonthMapper.lock(tenantId, entityId, ym.toString());
        if ("CLOSED".equals(locked.getStatus())) {
            return locked;
        }
        if ("FINALIZED".equals(locked.getStatus())) {
            throw BusinessException.of(409, "error.gl.period.finalized");
        }

        boolean hasAutoInvoiceEntries = bookMapper.countAutoInvoiceEntries(tenantId, entityId) > 0;
        MonthStatusView check = buildMonthStatus(tenantId, entityId, ym, lockedPeriod, locked, bizLocked, hasAutoInvoiceEntries);
        String arOverride = blankToNull(request.getBusinessArOverrideReason());
        String bankOverride = blankToNull(request.getBankDiffOverrideReason());
        List<CheckItem> remainingBlockers = check.getBlockers().stream()
                .filter(b -> !("BUSINESS_AR_MISMATCH".equals(b.getCode()) && arOverride != null))
                .filter(b -> !("BANK_BALANCE_MISMATCH".equals(b.getCode()) && bankOverride != null))
                .toList();
        if (!remainingBlockers.isEmpty()) {
            CheckItem first = remainingBlockers.get(0);
            throw switch (first.getCode()) {
                case "BUSINESS_NOT_CLOSED" -> BusinessException.of(409, "error.gl.closing.notReady.businessNotClosed");
                case "PENDING_AUTO_JOURNAL" -> BusinessException.of(409, "error.gl.closing.notReady.pendingAutoJournal",
                        first.getCount() == null ? 0L : first.getCount());
                case "POSTING_IN_PROGRESS" -> BusinessException.of(409, "error.gl.closing.notReady.postingInProgress",
                        first.getCount() == null ? 0L : first.getCount());
                case "DRAFTS_REMAIN" -> BusinessException.of(409, "error.gl.closing.notReady.draftsRemain",
                        first.getCount() == null ? 0L : first.getCount());
                case "JOURNAL_TB_MISMATCH" -> BusinessException.of(409, "error.gl.closing.notReady.journalTbMismatch");
                case "SUBLEDGER_GL_MISMATCH" -> BusinessException.of(409, "error.gl.closing.notReady.subledgerGlMismatch");
                case "BANK_BALANCE_MISMATCH" -> BusinessException.of(409, "error.gl.closing.notReady.bankDiff");
                case "BUSINESS_AR_MISMATCH" -> BusinessException.of(409, "error.gl.closing.notReady.businessArMismatch");
                default -> BusinessException.of(409, "error.gl.closing.notReady.generic");
            };
        }

        // 低2・第4回低1: 例外理由（業務売掛差額を含む）を先頭に配置し、500文字超の場合は切り捨てずエラーにする
        BigDecimal arDiff = check.getBlockers().stream()
                .filter(b -> "BUSINESS_AR_MISMATCH".equals(b.getCode()))
                .map(CheckItem::getAmount)
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(null);
        String bankDiffText = check.getBlockers().stream().anyMatch(b -> "BANK_BALANCE_MISMATCH".equals(b.getCode()))
                ? bankDiffText(bankDiffsAt(tenantId, entityId, monthEnd)) : null;
        String eventReason = buildCombinedCloseReason(request.getReason(), arOverride, arDiff,
                bankOverride, bankDiffText);

        String fromStatus = locked.getStatus();
        locked.setStatus("CLOSED");
        locked.setClosedAt(LocalDateTime.now(clock));
        locked.setClosedBy(scopeService.currentUserId());
        locked.setBankDiffOverrideReason(bankOverride);
        int updated = periodMonthMapper.updateById(locked);
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        recordEvent(tenantId, entityId, lockedPeriod.getId(), ym.toString(),
                "MONTH_CLOSE", fromStatus, "CLOSED", eventReason);
        return locked;
    }

    private static String buildCombinedCloseReason(String baseReason, String arOverride, BigDecimal arDiff,
                                                   String bankOverride, String bankDiffText) {
        List<String> parts = new ArrayList<>();
        if (arOverride != null) {
            String diffSuffix = arDiff == null ? "" : "(差額 ¥" + String.format("%,d", arDiff.longValue()) + ")";
            parts.add("業務売掛差例外" + diffSuffix + ": " + arOverride);
        }
        if (bankOverride != null) {
            parts.add("銀行残高差例外" + (bankDiffText == null ? "" : "(差額 " + bankDiffText + ")") + ": " + bankOverride);
        }
        String base = blankToNull(baseReason);
        if (base != null) {
            parts.add(base);
        }
        if (parts.isEmpty()) {
            return null;
        }
        String joined = String.join(" / ", parts);
        if (joined.length() > 500) {
            throw BusinessException.of(400, "error.gl.validation.reasonTooLong");
        }
        return joined;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public GlPeriodMonth reopenMonth(MonthReopenRequest request) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        YearMonth ym = YearMonth.parse(request.getWorkMonth());
        // ロック順（デッドロック防止）: t_gl_period → t_gl_period_month
        GlPeriodMonth ref = periodMonthMapper.findWithoutLock(tenantId, entityId, ym.toString());
        if (ref == null || "OPEN".equals(ref.getStatus())) {
            throw BusinessException.of(400, "error.gl.closing.notClosed");
        }
        GlPeriod period = periodMapper.selectByIdForUpdate(ref.getPeriodId(), tenantId);
        if (period != null && "FINALIZED".equals(period.getStatus())) {
            throw BusinessException.of(409, "error.gl.period.finalized");
        }
        GlPeriodMonth locked = periodMonthMapper.lock(tenantId, entityId, ym.toString());
        if (locked == null || "OPEN".equals(locked.getStatus())) {
            throw BusinessException.of(400, "error.gl.closing.notClosed");
        }
        String fromStatus = locked.getStatus();
        int updated = periodMonthMapper.update(null, new UpdateWrapper<GlPeriodMonth>()
                .eq("id", locked.getId())
                .eq("tenant_id", tenantId)
                .eq("version", locked.getVersion())
                .set("status", "OPEN")
                .set("closed_at", null)
                .set("closed_by", null)
                .setSql("version = version + 1"));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        locked.setStatus("OPEN");
        locked.setClosedAt(null);
        locked.setClosedBy(null);
        locked.setVersion(locked.getVersion() + 1);
        recordEvent(tenantId, entityId, locked.getPeriodId(), ym.toString(),
                "MONTH_REOPEN", fromStatus, "OPEN", request.getReason().trim());
        return locked;
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public GlPeriod finalizePeriod(Long periodId, String reason) {
        String tenantId = scopeService.requireTenantId();
        GlPeriod target = periodMapper.selectById(periodId);
        if (target == null || !Objects.equals(tenantId, target.getTenantId())) {
            throw BusinessException.of(404, "error.gl.period.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(target.getLegalEntityId());
        if (yearEndService != null) {
            com.ses.dto.gl.GlYearEndDtos.FinalizePeriodRequest req = new com.ses.dto.gl.GlYearEndDtos.FinalizePeriodRequest();
            req.setLegalEntityId(entityId);
            req.setPeriodId(periodId);
            req.setReason(reason);
            yearEndService.finalizeAndCarryForward(req);
            return periodMapper.selectById(periodId);
        }
        return finalizePeriodStatusOnly(periodId, reason);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.ApplicationEventPublisher eventPublisher;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public GlPeriod finalizePeriodStatusOnly(Long periodId, String reason) {
        String tenantId = scopeService.requireTenantId();
        GlPeriod locked = periodMapper.selectByIdForUpdate(periodId, tenantId);
        if (locked == null) {
            throw BusinessException.of(404, "error.gl.period.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(locked.getLegalEntityId());
        if ("FINALIZED".equals(locked.getStatus())) {
            return locked;
        }
        YearMonth cur = YearMonth.from(locked.getStartDate());
        YearMonth end = YearMonth.from(locked.getEndDate());
        while (!cur.isAfter(end)) {
            periodMonthMapper.initIfAbsent(tenantId, entityId, locked.getId(), cur.toString());
            cur = cur.plusMonths(1);
        }
        List<GlPeriodMonth> months = periodMonthMapper.lockAllByPeriod(tenantId, entityId, locked.getId());
        for (GlPeriodMonth m : months) {
            if (!"CLOSED".equals(m.getStatus())) {
                throw BusinessException.of(409, "error.gl.period.monthsMustBeClosed", m.getWorkMonth());
            }
        }
        for (GlPeriodMonth m : months) {
            m.setStatus("FINALIZED");
            periodMonthMapper.updateById(m);
        }
        String fromStatus = locked.getStatus();
        locked.setStatus("FINALIZED");
        locked.setFinalizedAt(LocalDateTime.now(clock));
        locked.setFinalizedBy(scopeService.currentUserId());
        locked.setUpdatedBy(scopeService.currentUserId());
        periodMapper.updateById(locked);
        recordEvent(tenantId, entityId, locked.getId(), null,
                "PERIOD_FINALIZE", fromStatus, "FINALIZED", reason);
        // commitした後に、期の帳簿一式を文書台帳へ保存する（#1579）。
        if (eventPublisher != null) {
            eventPublisher.publishEvent(
                    new com.ses.service.gl.audit.GlAuditExportService.PeriodFinalizedEvent(locked.getId()));
        }
        return locked;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public GlPeriod reopenPeriod(Long periodId, String reason) {
        String tenantId = scopeService.requireTenantId();
        if (!scopeService.isAdmin()) {
            throw BusinessException.of(403, "error.gl.period.adminOnlyReopen");
        }
        if (reason == null || reason.isBlank()) {
            throw BusinessException.of(400, "error.gl.validation.reasonRequired");
        }
        GlPeriod locked = periodMapper.selectByIdForUpdate(periodId, tenantId);
        if (locked == null) {
            throw BusinessException.of(404, "error.gl.period.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(locked.getLegalEntityId());
        if (!"FINALIZED".equals(locked.getStatus())) {
            throw BusinessException.of(400, "error.gl.period.notFinalized");
        }
        if (locked.getTaxFiledDate() != null) {
            throw BusinessException.of(409, "error.gl.period.taxFiledCannotReopen");
        }
        // 高4・低1: 後の期が確定済みのときは前期を再開できない（番号空きでも効くよう日付で判定）
        Long laterFinalized = periodMapper.selectCount(new LambdaQueryWrapper<GlPeriod>()
                .eq(GlPeriod::getTenantId, tenantId)
                .eq(GlPeriod::getLegalEntityId, entityId)
                .gt(GlPeriod::getStartDate, locked.getEndDate())
                .eq(GlPeriod::getStatus, "FINALIZED"));
        if (laterFinalized != null && laterFinalized > 0) {
            throw BusinessException.of(409, "error.gl.period.nextPeriodFinalizedCannotReopen");
        }
        List<GlPeriodMonth> months = periodMonthMapper.lockAllByPeriod(tenantId, entityId, locked.getId());
        for (GlPeriodMonth m : months) {
            m.setStatus("CLOSED");
            periodMonthMapper.updateById(m);
        }
        int updated = periodMapper.update(null, new UpdateWrapper<GlPeriod>()
                .eq("id", locked.getId())
                .eq("tenant_id", tenantId)
                .eq("version", locked.getVersion())
                .set("status", "OPEN")
                .set("finalized_at", null)
                .set("finalized_by", null)
                .set("updated_by", scopeService.currentUserId())
                .setSql("version = version + 1"));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        locked.setStatus("OPEN");
        locked.setFinalizedAt(null);
        locked.setFinalizedBy(null);
        recordEvent(tenantId, entityId, locked.getId(), null,
                "PERIOD_REOPEN", "FINALIZED", "OPEN", reason.trim());
        if (carryForwardReopenHook != null) {
            carryForwardReopenHook.onPeriodReopened(tenantId, locked, reason.trim());
        }
        return locked;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public GlPeriod recordTaxFiledDate(Long periodId, LocalDate taxFiledDate, String reason) {
        String tenantId = scopeService.requireTenantId();
        if (!scopeService.isAdmin()) {
            throw BusinessException.of(403, "error.gl.period.adminOnlyReopen");
        }
        GlPeriod locked = periodMapper.selectByIdForUpdate(periodId, tenantId);
        if (locked == null) {
            throw BusinessException.of(404, "error.gl.period.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(locked.getLegalEntityId());
        if (!"FINALIZED".equals(locked.getStatus())) {
            throw BusinessException.of(409, "error.gl.period.mustFinalizeBeforeTaxFile");
        }
        if (locked.getTaxFiledDate() != null) {
            throw BusinessException.of(409, "error.gl.period.taxFiledAlreadyRecorded");
        }
        locked.setTaxFiledDate(taxFiledDate);
        locked.setTaxFiledRecordedAt(LocalDateTime.now(clock));
        locked.setTaxFiledRecordedBy(scopeService.currentUserId());
        locked.setUpdatedBy(scopeService.currentUserId());
        periodMapper.updateById(locked);
        recordEvent(tenantId, entityId, locked.getId(), null,
                "TAX_FILED_RECORD", "FINALIZED", "FINALIZED",
                "申告日: " + taxFiledDate + (blankToNull(reason) == null ? "" : " / " + reason.trim()));
        return locked;
    }

    @Override
    public List<PeriodEventView> listEvents(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        LambdaQueryWrapper<GlPeriodEvent> q = new LambdaQueryWrapper<GlPeriodEvent>()
                .eq(GlPeriodEvent::getTenantId, tenantId)
                .eq(GlPeriodEvent::getLegalEntityId, entityId)
                .orderByDesc(GlPeriodEvent::getEventAt)
                .orderByDesc(GlPeriodEvent::getId);
        if (periodId != null) {
            q.eq(GlPeriodEvent::getPeriodId, periodId);
        }
        return periodEventMapper.selectList(q).stream().map(e -> {
            PeriodEventView v = new PeriodEventView();
            v.setId(e.getId());
            v.setLegalEntityId(e.getLegalEntityId());
            v.setPeriodId(e.getPeriodId());
            v.setWorkMonth(e.getWorkMonth());
            v.setEventType(e.getEventType());
            v.setFromStatus(e.getFromStatus());
            v.setToStatus(e.getToStatus());
            v.setActorId(e.getActorId());
            v.setActorName(e.getActorName());
            v.setEventAt(e.getEventAt());
            v.setReason(e.getReason());
            return v;
        }).toList();
    }

    @Override
    public List<PendingItemView> listPendingItems(Long legalEntityId, String workMonth) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        LambdaQueryWrapper<GlAutoJournalPending> q = new LambdaQueryWrapper<GlAutoJournalPending>()
                .eq(GlAutoJournalPending::getTenantId, tenantId)
                .and(w -> {
                    w.eq(GlAutoJournalPending::getLegalEntityId, entityId);
                    if (scopeService.isAdmin()) {
                        w.or().isNull(GlAutoJournalPending::getLegalEntityId);
                    }
                })
                .orderByDesc(GlAutoJournalPending::getCreatedAt)
                .orderByDesc(GlAutoJournalPending::getId);
        if (workMonth != null && !workMonth.isBlank()) {
            q.eq(GlAutoJournalPending::getWorkMonth, workMonth.trim());
        }
        return pendingMapper.selectList(q).stream().map(this::toPendingItemView).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PendingItemView ignorePendingItem(Long id, String reason) {
        String tenantId = scopeService.requireTenantId();
        GlAutoJournalPending pending = pendingMapper.selectByIdForUpdate(id, tenantId);
        if (pending == null) {
            throw BusinessException.of(404, "error.gl.pending.notFound");
        }
        if (pending.getLegalEntityId() == null) {
            if (!scopeService.isAdmin()) {
                throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
            }
        } else {
            scopeService.assertEntityAccess(pending.getTenantId(), pending.getLegalEntityId());
        }
        if (!"PENDING".equals(pending.getStatus())) {
            throw BusinessException.of(409, "error.gl.pending.alreadyResolved");
        }
        String note = blankToNull(reason);
        LocalDateTime now = LocalDateTime.now(clock);
        Long actorId = scopeService.currentUserId();
        pendingMapper.update(null, new UpdateWrapper<GlAutoJournalPending>()
                .eq("id", pending.getId())
                .eq("tenant_id", tenantId)
                .set("status", "IGNORED")
                .set("resolution_note", note)
                .set("resolved_at", now)
                .set("resolved_by", actorId));
        pending.setStatus("IGNORED");
        pending.setResolutionNote(note);
        pending.setResolvedAt(now);
        pending.setResolvedBy(actorId);
        return toPendingItemView(pending);
    }

    private PendingItemView toPendingItemView(GlAutoJournalPending p) {
        PendingItemView v = new PendingItemView();
        v.setId(p.getId());
        v.setLegalEntityId(p.getLegalEntityId());
        v.setWorkMonth(p.getWorkMonth());
        v.setSourceType(p.getSourceType());
        v.setSourceId(p.getSourceId());
        v.setSourceEvent(p.getSourceEvent());
        v.setPostingRequestId(p.getPostingRequestId());
        v.setReasonCode(p.getReasonCode());
        v.setReasonMessage(p.getReasonMessage());
        v.setStatus(p.getStatus());
        v.setResolutionNote(p.getResolutionNote());
        v.setCreatedAt(p.getCreatedAt());
        return v;
    }

    private void recordEvent(String tenantId, Long entityId, Long periodId, String workMonth,
                             String eventType, String fromStatus, String toStatus, String reason) {
        GlPeriodEvent event = new GlPeriodEvent();
        event.setTenantId(tenantId);
        event.setLegalEntityId(entityId);
        event.setPeriodId(periodId);
        event.setWorkMonth(workMonth);
        event.setEventType(eventType);
        event.setFromStatus(fromStatus);
        event.setToStatus(toStatus);
        event.setActorId(scopeService.currentUserId());
        event.setActorName(scopeService.currentUserName());
        event.setEventAt(LocalDateTime.now(clock));
        event.setReason(blankToNull(reason));
        periodEventMapper.insert(event);
    }

    /** 締める前の確認文言は表示言語で解決する（#1678。日本語固定にしない）。 */
    private String msg(String key, Object... args) {
        return messageSource.getMessage(key, args,
                org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    private static CheckItem item(String code, String message, Long count, BigDecimal amount) {
        CheckItem c = new CheckItem();
        c.setCode(code);
        c.setMessage(message);
        c.setCount(count);
        c.setAmount(amount);
        return c;
    }

    private static BigDecimal safe(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
