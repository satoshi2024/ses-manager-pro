package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.CsvUtils;
import com.ses.common.util.PageUtils;
import com.ses.common.util.PdfFontUtils;
import com.ses.dto.gl.GlBookDtos.ArMismatchItem;
import com.ses.dto.gl.GlBookDtos.DailyTotal;
import com.ses.dto.gl.GlBookDtos.GeneralLedgerResponse;
import com.ses.dto.gl.GlBookDtos.GeneralLedgerRow;
import com.ses.dto.gl.GlBookDtos.JournalFilter;
import com.ses.dto.gl.GlBookDtos.JournalPage;
import com.ses.dto.gl.GlBookDtos.ReconciliationDiagnostics;
import com.ses.dto.gl.GlBookDtos.SubledgerGroup;
import com.ses.dto.gl.GlBookDtos.SubledgerResponse;
import com.ses.dto.gl.GlBookDtos.SubledgerRow;
import com.ses.dto.gl.GlBookDtos.TrialBalanceResponse;
import com.ses.dto.gl.GlBookDtos.TrialBalanceRow;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.entity.Invoice;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlLine;
import com.ses.entity.gl.GlSetting;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlBookMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlSettingMapper;
import com.ses.service.gl.GlBookService;
import com.ses.service.gl.GlDefaultAccounts;
import com.ses.service.gl.GlRevenueDateResolver;
import com.ses.service.gl.GlScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 帳簿（AC-04 #1568）サービス実装。
 * 複製テーブルを持たず、すべて確定仕訳（t_gl_entry / t_gl_line）から都度計算する。
 */
@Service
@RequiredArgsConstructor
public class GlBookServiceImpl implements GlBookService {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Charset MS932 = Charset.forName("MS932");

    private final GlScopeService scopeService;
    private final GlAccountMapper accountMapper;
    private final GlEntryMapper entryMapper;
    private final GlBookMapper bookMapper;
    private final GlSettingMapper settingMapper;
    private final com.ses.mapper.gl.GlPeriodMapper periodMapper;
    private final InvoiceMapper invoiceMapper;
    private final GlRevenueDateResolver revenueDateResolver;
    private final PdfFontUtils pdfFontUtils;
    private final Clock clock;

    @Override
    public JournalPage searchJournal(JournalFilter filter) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(filter.getLegalEntityId());

        Page<GlEntry> pageReq = PageUtils.safePage(filter.getPage(), filter.getSize());
        LambdaQueryWrapper<GlEntry> wrapper = buildEntryQuery(tenantId, entityId, filter);
        wrapper.orderByAsc(GlEntry::getTransactionDate)
                .orderByAsc(GlEntry::getEntryNumber);
        Page<GlEntry> paged = entryMapper.selectPage(pageReq, wrapper);

        List<GlEntry> records = paged.getRecords();
        Map<Long, List<GlLine>> linesByEntry = fetchLinesMap(tenantId, records);

        BigDecimal totalDebit = BigDecimal.ZERO;
        BigDecimal totalCredit = BigDecimal.ZERO;
        List<EntryView> items = new ArrayList<>();
        for (GlEntry e : records) {
            totalDebit = totalDebit.add(safe(e.getTotalDebit()));
            totalCredit = totalCredit.add(safe(e.getTotalCredit()));
            items.add(GlEntryServiceImpl.mapEntryView(
                    e, linesByEntry.getOrDefault(e.getId(), List.of()), List.of(), null, List.of()));
        }

        JournalPage res = new JournalPage();
        res.setItems(items);
        res.setTotal(paged.getTotal());
        res.setPage((int) paged.getCurrent());
        res.setSize((int) paged.getSize());
        res.setTotalDebit(totalDebit);
        res.setTotalCredit(totalCredit);
        return res;
    }

    private LambdaQueryWrapper<GlEntry> buildEntryQuery(String tenantId, Long entityId, JournalFilter filter) {
        LambdaQueryWrapper<GlEntry> w = new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, tenantId)
                .eq(GlEntry::getLegalEntityId, entityId);
        if (filter.getDateFrom() != null) {
            w.ge(GlEntry::getTransactionDate, filter.getDateFrom());
        }
        if (filter.getDateTo() != null) {
            w.le(GlEntry::getTransactionDate, filter.getDateTo());
        }
        if (filter.getMinAmount() != null) {
            w.ge(GlEntry::getTotalDebit, filter.getMinAmount());
        }
        if (filter.getMaxAmount() != null) {
            w.le(GlEntry::getTotalDebit, filter.getMaxAmount());
        }
        if (hasText(filter.getSummary())) {
            w.like(GlEntry::getSummary, filter.getSummary().trim());
        }
        if (filter.getEntryNumber() != null) {
            w.eq(GlEntry::getEntryNumber, filter.getEntryNumber());
        }
        if (filter.getEnteredFrom() != null) {
            w.ge(GlEntry::getEnteredAt, filter.getEnteredFrom().atStartOfDay());
        }
        if (filter.getEnteredTo() != null) {
            w.lt(GlEntry::getEnteredAt, filter.getEnteredTo().plusDays(1).atStartOfDay());
        }
        if (filter.getEnteredBy() != null) {
            w.eq(GlEntry::getEnteredBy, filter.getEnteredBy());
        }
        if (hasText(filter.getEntryType())) {
            w.eq(GlEntry::getEntryType, filter.getEntryType().trim());
        }
        if (hasText(filter.getTaxCode())) {
            w.apply("EXISTS (SELECT 1 FROM t_gl_line fl3 WHERE fl3.entry_id = t_gl_entry.id AND fl3.tax_code = {0})",
                    filter.getTaxCode().trim());
        }
        if (Boolean.TRUE.equals(filter.getLateOnly())) {
            w.eq(GlEntry::getLateEntryFlag, 1);
        }
        if (!filter.isIncludeClosingAdj()) {
            String baseCond = "NOT (entry_type = 'CLOSING_ADJ' OR (entry_type = 'REVERSAL' AND EXISTS ("
                    + "SELECT 1 FROM t_gl_entry oe WHERE oe.id = t_gl_entry.original_entry_id AND oe.entry_type = 'CLOSING_ADJ'";
            if (filter.getDateFrom() != null && filter.getDateTo() != null) {
                w.apply(baseCond + " AND oe.transaction_date >= {0} AND oe.transaction_date <= {1})))",
                        filter.getDateFrom(), filter.getDateTo());
            } else if (filter.getDateFrom() != null) {
                w.apply(baseCond + " AND oe.transaction_date >= {0})))", filter.getDateFrom());
            } else if (filter.getDateTo() != null) {
                w.apply(baseCond + " AND oe.transaction_date <= {0})))", filter.getDateTo());
            } else {
                w.apply(baseCond + ")))");
            }
        }
        // 取引先・科目の条件はサブクエリ（EXISTS）でAND結合する
        if (filter.getAccountId() != null) {
            w.apply("EXISTS (SELECT 1 FROM t_gl_line fl WHERE fl.entry_id = t_gl_entry.id AND fl.account_id = {0})",
                    filter.getAccountId());
        }
        if (hasText(filter.getPartnerName())) {
            String like = "%" + filter.getPartnerName().trim() + "%";
            w.apply("EXISTS (SELECT 1 FROM t_gl_line fl2 WHERE fl2.entry_id = t_gl_entry.id AND fl2.subledger_name LIKE {0})",
                    like);
        }
        return w;
    }

    @Override
    public GeneralLedgerResponse getGeneralLedger(Long legalEntityId, Long accountId,
                                                  LocalDate dateFrom, LocalDate dateTo,
                                                  boolean includeClosingAdj) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlAccount account = accountMapper.selectById(accountId);
        if (account == null || !Objects.equals(tenantId, account.getTenantId())
                || !Objects.equals(entityId, account.getLegalEntityId())) {
            throw BusinessException.of(404, "error.gl.account.notFound");
        }
        requireDateOrder(dateFrom, dateTo);
        LocalDate from = dateFrom != null ? dateFrom : LocalDate.now(clock).withDayOfMonth(1);
        LocalDate to = dateTo != null ? dateTo : LocalDate.now(clock);

        Map<String, Object> prior = bookMapper.aggregatePriorBalance(tenantId, entityId, accountId, from, includeClosingAdj);
        BigDecimal priorDebit = asBd(col(prior, "priorDebit"));
        BigDecimal priorCredit = asBd(col(prior, "priorCredit"));
        boolean debitNormal = "DEBIT".equals(account.getNormalBalance());
        BigDecimal opening = debitNormal ? priorDebit.subtract(priorCredit) : priorCredit.subtract(priorDebit);

        List<Map<String, Object>> rawLines = bookMapper.selectLedgerLinesForAccount(
                tenantId, entityId, accountId, from, to, includeClosingAdj);

        // entry_id 単位でまとめて相手科目（2科目以上なら「諸口」）を解決する
        Map<Long, List<Map<String, Object>>> byEntry = new LinkedHashMap<>();
        for (Map<String, Object> row : rawLines) {
            byEntry.computeIfAbsent(asLong(col(row, "entryId")), k -> new ArrayList<>()).add(row);
        }

        BigDecimal running = opening;
        BigDecimal totalDebit = BigDecimal.ZERO;
        BigDecimal totalCredit = BigDecimal.ZERO;
        List<GeneralLedgerRow> rows = new ArrayList<>();

        for (List<Map<String, Object>> entryLines : byEntry.values()) {
            List<Map<String, Object>> targetLines = entryLines.stream()
                    .filter(r -> Objects.equals(asLong(col(r, "accountId")), accountId))
                    .toList();
            for (Map<String, Object> target : targetLines) {
                String side = Objects.toString(col(target, "side"), "");
                String oppositeSide = "DEBIT".equals(side) ? "CREDIT" : "DEBIT";
                Set<String> oppositeNames = entryLines.stream()
                        .filter(r -> oppositeSide.equals(Objects.toString(col(r, "side"), "")))
                        .map(r -> Objects.toString(col(r, "accountName"), ""))
                        .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
                String counterpart = oppositeNames.isEmpty() ? "—"
                        : (oppositeNames.size() == 1 ? oppositeNames.iterator().next() : "諸口");

                BigDecimal amt = asBd(col(target, "amount"));
                BigDecimal debit = "DEBIT".equals(side) ? amt : BigDecimal.ZERO;
                BigDecimal credit = "CREDIT".equals(side) ? amt : BigDecimal.ZERO;
                totalDebit = totalDebit.add(debit);
                totalCredit = totalCredit.add(credit);
                running = debitNormal ? running.add(debit).subtract(credit) : running.add(credit).subtract(debit);

                GeneralLedgerRow row = new GeneralLedgerRow();
                row.setEntryId(asLong(col(target, "entryId")));
                row.setEntryNumber(asInt(col(target, "entryNumber")));
                row.setTransactionDate(asDate(col(target, "transactionDate")));
                row.setEnteredAt(asDateTime(col(target, "enteredAt")));
                row.setEntryType(Objects.toString(col(target, "entryType"), ""));
                row.setCounterpartAccount(counterpart);
                row.setSummary(Objects.toString(col(target, "summary"), ""));
                row.setSubledgerName(Objects.toString(col(target, "subledgerName"), null));
                row.setDebit(debit);
                row.setCredit(credit);
                row.setBalance(running);
                row.setSourceType(Objects.toString(col(target, "sourceType"), null));
                row.setSourceId(asLong(col(target, "sourceId")));
                row.setLateEntryFlag(asInt(col(target, "lateEntryFlag")));
                row.setPriorMonthFlag(asInt(col(target, "priorMonthFlag")));
                row.setOriginalEntryId(asLong(col(target, "originalEntryId")));
                rows.add(row);
            }
        }

        GeneralLedgerResponse res = new GeneralLedgerResponse();
        res.setLegalEntityId(entityId);
        res.setAccountId(accountId);
        res.setAccountCode(account.getCode());
        res.setAccountName(account.getName());
        res.setNormalBalance(account.getNormalBalance());
        res.setDateFrom(from);
        res.setDateTo(to);
        res.setOpeningBalance(opening);
        res.setTotalDebit(totalDebit);
        res.setTotalCredit(totalCredit);
        res.setClosingBalance(running);
        res.setRows(rows);
        return res;
    }

    @Override
    public SubledgerResponse getSubledger(Long legalEntityId, String kind,
                                          LocalDate dateFrom, LocalDate dateTo,
                                          String partnerName) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        requireDateOrder(dateFrom, dateTo);
        LocalDate from = dateFrom != null ? dateFrom : LocalDate.now(clock).withDayOfMonth(1);
        LocalDate to = dateTo != null ? dateTo : LocalDate.now(clock);
        String subKind = (kind == null || kind.isBlank()) ? "AR" : kind.trim().toUpperCase();

        List<String> targetCodes = resolveSubledgerAccountCodes(tenantId, entityId, subKind);
        if (targetCodes.isEmpty()) {
            SubledgerResponse empty = new SubledgerResponse();
            empty.setSubledgerKind(subKind);
            empty.setDateFrom(from);
            empty.setDateTo(to);
            empty.setTotalDebit(BigDecimal.ZERO);
            empty.setTotalCredit(BigDecimal.ZERO);
            empty.setClosingBalance(BigDecimal.ZERO);
            empty.setGroups(List.of());
            empty.setDailyTotals(List.of());
            return empty;
        }

        List<Map<String, Object>> lines = bookMapper.selectSubledgerLines(
                tenantId, entityId, targetCodes, to, blankToNull(partnerName));

        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (Map<String, Object> l : lines) {
            String key = Objects.toString(col(l, "accountCode"), "") + "||" + Objects.toString(col(l, "subledgerName"), "");
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(l);
        }

        BigDecimal grandDebit = BigDecimal.ZERO;
        BigDecimal grandCredit = BigDecimal.ZERO;
        BigDecimal grandClosing = BigDecimal.ZERO;
        Map<LocalDate, BigDecimal> dailyMap = new TreeMap<>();
        List<SubledgerGroup> groups = new ArrayList<>();

        for (List<Map<String, Object>> gLines : grouped.values()) {
            Map<String, Object> first = gLines.get(0);
            boolean debitNormal = "DEBIT".equals(Objects.toString(col(first, "normalBalance"), "DEBIT"));
            BigDecimal opening = BigDecimal.ZERO;
            BigDecimal debitSum = BigDecimal.ZERO;
            BigDecimal creditSum = BigDecimal.ZERO;
            List<SubledgerRow> rows = new ArrayList<>();

            for (Map<String, Object> l : gLines) {
                LocalDate txDate = asDate(col(l, "transactionDate"));
                BigDecimal amt = asBd(col(l, "amount"));
                BigDecimal d = "DEBIT".equals(Objects.toString(col(l, "side"), "")) ? amt : BigDecimal.ZERO;
                BigDecimal c = "CREDIT".equals(Objects.toString(col(l, "side"), "")) ? amt : BigDecimal.ZERO;
                if (txDate.isBefore(from)) {
                    opening = debitNormal ? opening.add(d).subtract(c) : opening.add(c).subtract(d);
                    continue;
                }
                debitSum = debitSum.add(d);
                creditSum = creditSum.add(c);
                BigDecimal running = rows.isEmpty() ? opening : rows.get(rows.size() - 1).getBalance();
                running = debitNormal ? running.add(d).subtract(c) : running.add(c).subtract(d);

                SubledgerRow r = new SubledgerRow();
                r.setEntryId(asLong(col(l, "entryId")));
                r.setEntryNumber(asInt(col(l, "entryNumber")));
                r.setTransactionDate(txDate);
                r.setEntryType(Objects.toString(col(l, "entryType"), ""));
                r.setSummary(Objects.toString(col(l, "summary"), ""));
                r.setDescription(Objects.toString(col(l, "description"), null));
                r.setQuantity(asBdNullable(col(l, "quantity")));
                r.setUnitPrice(asBdNullable(col(l, "unitPrice")));
                r.setDebit(d);
                r.setCredit(c);
                r.setBalance(running);
                r.setTaxCode(Objects.toString(col(l, "taxCode"), null));
                r.setTaxAmount(asBd(col(l, "taxAmount")));
                r.setCounterpartyRegNo(Objects.toString(col(l, "counterpartyRegNo"), null));
                r.setSourceType(Objects.toString(col(l, "sourceType"), null));
                r.setSourceId(asLong(col(l, "sourceId")));
                rows.add(r);

                BigDecimal dayNet = debitNormal ? d : c;
                if (dayNet.signum() > 0) {
                    dailyMap.merge(txDate, dayNet, BigDecimal::add);
                }
            }
            BigDecimal closing = rows.isEmpty() ? opening : rows.get(rows.size() - 1).getBalance();
            if (opening.signum() == 0 && rows.isEmpty()) {
                continue;
            }
            SubledgerGroup g = new SubledgerGroup();
            g.setAccountCode(Objects.toString(col(first, "accountCode"), ""));
            g.setAccountName(Objects.toString(col(first, "accountName"), ""));
            String pName = Objects.toString(col(first, "subledgerName"), "");
            g.setPartnerName(pName.isEmpty() ? "（補助未設定）" : pName);
            g.setOpeningBalance(opening);
            g.setTotalDebit(debitSum);
            g.setTotalCredit(creditSum);
            g.setClosingBalance(closing);
            g.setRows(rows);
            groups.add(g);

            grandDebit = grandDebit.add(debitSum);
            grandCredit = grandCredit.add(creditSum);
            grandClosing = grandClosing.add(closing);
        }

        SubledgerResponse res = new SubledgerResponse();
        res.setSubledgerKind(subKind);
        res.setDateFrom(from);
        res.setDateTo(to);
        res.setTotalDebit(grandDebit);
        res.setTotalCredit(grandCredit);
        res.setClosingBalance(grandClosing);
        res.setGroups(groups);
        res.setDailyTotals(dailyMap.entrySet().stream().map(e -> {
            DailyTotal dt = new DailyTotal();
            dt.setDate(e.getKey());
            dt.setAmount(e.getValue());
            return dt;
        }).toList());
        return res;
    }

    private List<String> resolveSubledgerAccountCodes(String tenantId, Long entityId, String kind) {
        return switch (kind) {
            case "AR" -> List.of(GlDefaultAccounts.CODE_AR);
            case "AP" -> List.of(GlDefaultAccounts.CODE_AP, GlDefaultAccounts.CODE_ACCOUNTS_PAYABLE_OTHER);
            case "BANK" -> List.of(GlDefaultAccounts.CODE_BANK);
            case "CASH" -> List.of(GlDefaultAccounts.CODE_CASH);
            case "SALES" -> accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                            .eq(GlAccount::getTenantId, tenantId)
                            .eq(GlAccount::getLegalEntityId, entityId)
                            .eq(GlAccount::getCategory, "REVENUE"))
                    .stream().map(GlAccount::getCode).toList();
            case "PURCHASE_EXPENSE" -> accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                            .eq(GlAccount::getTenantId, tenantId)
                            .eq(GlAccount::getLegalEntityId, entityId)
                            .eq(GlAccount::getCategory, "EXPENSE"))
                    .stream().map(GlAccount::getCode).toList();
            default -> throw BusinessException.of(400, "error.gl.book.invalidSubledgerKind");
        };
    }

    @Override
    public TrialBalanceResponse getTrialBalance(Long legalEntityId, LocalDate dateFrom, LocalDate dateTo,
                                                boolean includeClosingAdj) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        return buildTrialBalanceInternal(tenantId, entityId, dateFrom, dateTo, includeClosingAdj, false);
    }

    private TrialBalanceResponse buildTrialBalanceInternal(String tenantId, Long entityId,
                                                           LocalDate dateFrom, LocalDate dateTo,
                                                           boolean includeClosingAdj, boolean includeCarryForward) {
        requireDateOrder(dateFrom, dateTo);
        LocalDate from = dateFrom != null ? dateFrom : LocalDate.now(clock).withDayOfMonth(1);
        LocalDate to = dateTo != null ? dateTo : LocalDate.now(clock);

        // 前期が未確定（CARRY_FORWARD仕訳なし）なら、当期の開始日より前のPL累計だけを仮に繰越利益剰余金（3130）へ振り替えて「仮」表示する
        boolean provisionalOpening = false;
        LocalDate currentPeriodStart = null;
        if (!includeCarryForward && from.getYear() > 1970) {
            com.ses.entity.gl.GlPeriod curPeriod = periodMapper.selectByDate(tenantId, entityId, from);
            if (curPeriod != null) {
                currentPeriodStart = curPeriod.getStartDate();
                com.ses.entity.gl.GlPeriod prevPeriod = periodMapper.selectOne(
                        new LambdaQueryWrapper<com.ses.entity.gl.GlPeriod>()
                                .eq(com.ses.entity.gl.GlPeriod::getTenantId, tenantId)
                                .eq(com.ses.entity.gl.GlPeriod::getLegalEntityId, entityId)
                                .lt(com.ses.entity.gl.GlPeriod::getEndDate, curPeriod.getStartDate())
                                .orderByDesc(com.ses.entity.gl.GlPeriod::getEndDate)
                                .last("LIMIT 1"));
                if (prevPeriod != null && !"FINALIZED".equals(prevPeriod.getStatus())) {
                    long cfCnt = bookMapper.countActiveCarryForwardEntries(tenantId, entityId,
                            prevPeriod.getStartDate(), prevPeriod.getEndDate());
                    if (cfCnt == 0) {
                        provisionalOpening = true;
                    }
                }
            }
        }

        List<GlAccount> accounts = accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .orderByAsc(GlAccount::getSortOrder)
                .orderByAsc(GlAccount::getCode));
        List<Map<String, Object>> agg = bookMapper.aggregateTrialBalanceWithCarryForward(
                tenantId, entityId, from, to, includeClosingAdj, includeCarryForward);
        Map<Long, Map<String, Object>> aggByAccount = agg.stream()
                .collect(Collectors.toMap(r -> asLong(col(r, "accountId")), r -> r));

        // 仮繰越の場合、当期開始日より前（前期以前）の収益・費用差額だけを集計し、当期前月までのPLは損益科目に残す
        BigDecimal provisionalPlPriorNetDebit = BigDecimal.ZERO;
        Map<Long, BigDecimal> prevPeriodPlNetDebitByAccount = new LinkedHashMap<>();
        if (provisionalOpening && currentPeriodStart != null) {
            List<Map<String, Object>> prevPlAgg = bookMapper.aggregatePlBeforeDate(tenantId, entityId, currentPeriodStart);
            for (Map<String, Object> pm : prevPlAgg) {
                Long aid = asLong(col(pm, "accountId"));
                BigDecimal net = asBd(col(pm, "priorDebit")).subtract(asBd(col(pm, "priorCredit")));
                prevPeriodPlNetDebitByAccount.put(aid, net);
                provisionalPlPriorNetDebit = provisionalPlPriorNetDebit.add(net);
            }
        }

        BigDecimal sumOpenD = BigDecimal.ZERO;
        BigDecimal sumOpenC = BigDecimal.ZERO;
        BigDecimal sumPerD = BigDecimal.ZERO;
        BigDecimal sumPerC = BigDecimal.ZERO;
        BigDecimal sumCloseD = BigDecimal.ZERO;
        BigDecimal sumCloseC = BigDecimal.ZERO;

        List<TrialBalanceRow> rows = new ArrayList<>();
        for (GlAccount a : accounts) {
            Map<String, Object> m = aggByAccount.get(a.getId());
            BigDecimal priorD = m == null ? BigDecimal.ZERO : asBd(col(m, "priorDebit"));
            BigDecimal priorC = m == null ? BigDecimal.ZERO : asBd(col(m, "priorCredit"));
            BigDecimal perD = m == null ? BigDecimal.ZERO : asBd(col(m, "periodDebit"));
            BigDecimal perC = m == null ? BigDecimal.ZERO : asBd(col(m, "periodCredit"));

            BigDecimal netPrior;
            if (provisionalOpening && ("REVENUE".equals(a.getCategory()) || "EXPENSE".equals(a.getCategory()))) {
                netPrior = priorD.subtract(priorC)
                        .subtract(prevPeriodPlNetDebitByAccount.getOrDefault(a.getId(), BigDecimal.ZERO));
            } else if (provisionalOpening && GlDefaultAccounts.CODE_RETAINED_EARNINGS.equals(a.getCode())) {
                netPrior = priorD.subtract(priorC).add(provisionalPlPriorNetDebit);
            } else {
                netPrior = priorD.subtract(priorC);
            }

            if (netPrior.signum() == 0 && perD.signum() == 0 && perC.signum() == 0) {
                continue;
            }
            BigDecimal openD = netPrior.signum() > 0 ? netPrior : BigDecimal.ZERO;
            BigDecimal openC = netPrior.signum() < 0 ? netPrior.negate() : BigDecimal.ZERO;

            BigDecimal netClose = netPrior.add(perD).subtract(perC);
            BigDecimal closeD = netClose.signum() > 0 ? netClose : BigDecimal.ZERO;
            BigDecimal closeC = netClose.signum() < 0 ? netClose.negate() : BigDecimal.ZERO;

            TrialBalanceRow row = new TrialBalanceRow();
            row.setAccountId(a.getId());
            row.setAccountCode(a.getCode());
            row.setAccountName(a.getName());
            row.setCategory(a.getCategory());
            row.setDisplaySection(a.getDisplaySection());
            row.setNormalBalance(a.getNormalBalance());
            row.setOpeningDebit(openD);
            row.setOpeningCredit(openC);
            row.setPeriodDebit(perD);
            row.setPeriodCredit(perC);
            row.setClosingDebit(closeD);
            row.setClosingCredit(closeC);
            rows.add(row);

            sumOpenD = sumOpenD.add(openD);
            sumOpenC = sumOpenC.add(openC);
            sumPerD = sumPerD.add(perD);
            sumPerC = sumPerC.add(perC);
            sumCloseD = sumCloseD.add(closeD);
            sumCloseC = sumCloseC.add(closeC);
        }

        TrialBalanceResponse res = new TrialBalanceResponse();
        res.setLegalEntityId(entityId);
        res.setDateFrom(from);
        res.setDateTo(to);
        res.setIncludeClosingAdj(includeClosingAdj);
        res.setProvisionalOpening(provisionalOpening);
        res.setRows(rows);
        res.setSumOpeningDebit(sumOpenD);
        res.setSumOpeningCredit(sumOpenC);
        res.setSumPeriodDebit(sumPerD);
        res.setSumPeriodCredit(sumPerC);
        res.setSumClosingDebit(sumCloseD);
        res.setSumClosingCredit(sumCloseC);
        res.setBalanced(sumOpenD.compareTo(sumOpenC) == 0
                && sumPerD.compareTo(sumPerC) == 0
                && sumCloseD.compareTo(sumCloseC) == 0);
        return res;
    }

    @Override
    public ReconciliationDiagnostics diagnose(Long legalEntityId, LocalDate dateTo) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        LocalDate to = dateTo != null ? dateTo : LocalDate.now(clock);
        LocalDate epoch = LocalDate.of(1970, 1, 1);

        Map<String, Object> jt = bookMapper.sumJournalTotals(tenantId, entityId, to);
        BigDecimal jDebit = asBd(col(jt, "totalDebit"));
        BigDecimal jCredit = asBd(col(jt, "totalCredit"));
        TrialBalanceResponse tb = buildTrialBalanceInternal(tenantId, entityId, epoch, to, true, true);
        boolean jtMatch = jDebit.compareTo(jCredit) == 0
                && jDebit.compareTo(tb.getSumPeriodDebit()) == 0
                && jCredit.compareTo(tb.getSumPeriodCredit()) == 0;

        BigDecimal glAr = safe(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, GlDefaultAccounts.CODE_AR, to));
        SubledgerResponse subAr = getSubledger(entityId, "AR", epoch, to, null);
        BigDecimal subArBal = safe(subAr.getClosingBalance());
        boolean subMatch = glAr.compareTo(subArBal) == 0;

        GlSetting setting = settingMapper.selectLatest(tenantId, entityId);
        LocalDate startDate = setting == null ? null
                : (setting.getAutoPostingStartDate() != null ? setting.getAutoPostingStartDate() : setting.getBookkeepingStartDate());

        // 入金振替仕訳（高2）の請求書別売掛残高調整を Java 側で合算（H2/MySQLの方言差を回避）
        Map<Long, BigDecimal> transferAdjByInvoice = new LinkedHashMap<>();
        List<Map<String, Object>> xferLines = bookMapper.selectPaymentTransferArLines(tenantId, entityId, to);
        if (xferLines != null) {
            for (Map<String, Object> xl : xferLines) {
                Long newInvId = asLong(col(xl, "newInvoiceId"));
                Long oldInvId = parseTransferOldInvoiceId(Objects.toString(col(xl, "origSourceEvent"), null));
                String entryType = Objects.toString(col(xl, "entryType"), "");
                String side = Objects.toString(col(xl, "side"), "");
                BigDecimal amt = asBd(col(xl, "amount"));
                if ("REVERSAL".equals(entryType)) {
                    if ("CREDIT".equals(side) && oldInvId != null) {
                        transferAdjByInvoice.merge(oldInvId, amt.negate(), BigDecimal::add);
                    } else if ("DEBIT".equals(side) && newInvId != null) {
                        transferAdjByInvoice.merge(newInvId, amt, BigDecimal::add);
                    }
                } else {
                    if ("DEBIT".equals(side) && oldInvId != null) {
                        transferAdjByInvoice.merge(oldInvId, amt, BigDecimal::add);
                    } else if ("CREDIT".equals(side) && newInvId != null) {
                        transferAdjByInvoice.merge(newInvId, amt.negate(), BigDecimal::add);
                    }
                }
            }
        }

        // 高1: 請求書の計上日（仕訳済は仕訳日、未仕訳は役務提供基準の解決日）で判定し、翌月発行・月またぎ返還再請求・未送付再請求の差を防ぐ
        List<Map<String, Object>> bizRows = bookMapper.selectBusinessArByInvoice(tenantId, entityId, to, startDate);
        // 低3: 未仕訳の請求書を一括取得して N+1 selectById を防ぐ
        List<Long> unpostedIds = bizRows.stream()
                .filter(r -> asDate(col(r, "postedInvoiceDate")) == null)
                .map(r -> asLong(col(r, "invoiceId")))
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, Invoice> unpostedInvoiceMap = new LinkedHashMap<>();
        if (!unpostedIds.isEmpty()) {
            List<Invoice> loaded = invoiceMapper.selectBatchIds(unpostedIds);
            if (loaded != null) {
                for (Invoice inv : loaded) {
                    unpostedInvoiceMap.put(inv.getId(), inv);
                }
            }
        }
        BigDecimal bizTotal = BigDecimal.ZERO;
        List<ArMismatchItem> mismatches = new ArrayList<>();
        for (Map<String, Object> r : bizRows) {
            Long invId = asLong(col(r, "invoiceId"));
            String status = Objects.toString(col(r, "status"), "");
            boolean isUnsent = "未送付".equals(status);
            LocalDate postedDate = asDate(col(r, "postedInvoiceDate"));
            LocalDate revDate = postedDate;
            if (revDate == null) {
                Invoice inv = invId == null ? null : unpostedInvoiceMap.get(invId);
                if (inv != null) {
                    GlRevenueDateResolver.Resolution res = revenueDateResolver.resolveInvoiceDate(inv, tenantId);
                    revDate = res.ok() ? res.date() : inv.getIssuedDate();
                } else {
                    revDate = asDate(col(r, "issuedDate"));
                }
            }
            BigDecimal rawInvTotal = asBd(col(r, "invoiceTotal"));
            BigDecimal paid = asBd(col(r, "paidTotal"));
            BigDecimal paidBeforeStart = asBd(col(r, "paidBeforeStart"));
            BigDecimal invGlBal = asBd(col(r, "glArBalance"))
                    .add(transferAdjByInvoice.getOrDefault(invId, BigDecimal.ZERO));
            boolean isPreStart = postedDate == null && startDate != null && revDate != null && revDate.isBefore(startDate);
            if (isPreStart) {
                // 高1(回3) / 中1(回4): 開始日より前の請求書は請求書別比較から外し、
                // 基準日(to)までに計上済みの分だけ請求額を足して月末までの入金を引く（後月の請求書を数えない）
                boolean preRecognized = !isUnsent && (revDate == null || !revDate.isAfter(to));
                BigDecimal preInvTotal = preRecognized ? rawInvTotal : BigDecimal.ZERO;
                bizTotal = bizTotal.add(preInvTotal.subtract(paid));
                continue;
            }
            boolean hasPaymentOrGl = paid.signum() != 0 || invGlBal.signum() != 0;
            boolean recognizedByTo = !isUnsent && (revDate == null || !revDate.isAfter(to));
            // 計上日が対象月末より後（または未送付）でも、月末までの入金や会計売掛金がある請求書は請求額0で照合する（高1）
            if (!recognizedByTo && !hasPaymentOrGl) {
                continue;
            }
            BigDecimal effectiveInvTotal = recognizedByTo ? rawInvTotal : BigDecimal.ZERO;
            BigDecimal bizBal = effectiveInvTotal.subtract(paid);
            bizTotal = bizTotal.add(bizBal);
            // 中2(回4): 開始日より前の入金は自動仕訳されないため、請求書別比較では引かない（合計 bizTotal では引く）
            BigDecimal bizBalForCompare = effectiveInvTotal.subtract(paid.subtract(paidBeforeStart));
            BigDecimal diff = bizBalForCompare.subtract(invGlBal);
            if (diff.signum() != 0) {
                ArMismatchItem item = new ArMismatchItem();
                item.setInvoiceId(invId);
                item.setInvoiceNo(Objects.toString(col(r, "invoiceNo"), ""));
                item.setCustomerName(Objects.toString(col(r, "customerName"), ""));
                item.setBusinessBalance(bizBalForCompare);
                item.setGlBalance(invGlBal);
                item.setDifference(diff);
                mismatches.add(item);
            }
        }
        boolean bizArMatch = bizTotal.compareTo(glAr) == 0 && mismatches.isEmpty();

        ReconciliationDiagnostics d = new ReconciliationDiagnostics();
        d.setDateTo(to);
        d.setJournalTrialBalanceMatch(jtMatch);
        d.setJournalTotalDebit(jDebit);
        d.setJournalTotalCredit(jCredit);
        d.setTrialBalanceTotalDebit(tb.getSumPeriodDebit());
        d.setTrialBalanceTotalCredit(tb.getSumPeriodCredit());
        d.setSubledgerGlMatch(subMatch);
        d.setGlArBalance(glAr);
        d.setSubledgerArBalance(subArBal);
        d.setBusinessArMatch(bizArMatch);
        d.setBusinessArTotal(bizTotal);
        d.setArMismatches(mismatches);
        d.setAllOk(jtMatch && subMatch && bizArMatch);
        return d;
    }

    /** "XFER:<paymentId>:<oldInvoiceId>" から旧請求書IDを取り出す。 */
    private static Long parseTransferOldInvoiceId(String sourceEvent) {
        if (sourceEvent == null || !sourceEvent.startsWith("XFER:")) {
            return null;
        }
        int lastColon = sourceEvent.lastIndexOf(':');
        if (lastColon <= 4 || lastColon >= sourceEvent.length() - 1) {
            return null;
        }
        try {
            return Long.parseLong(sourceEvent.substring(lastColon + 1));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    @Override
    public void writeJournalCsv(JournalFilter filter, String encoding, OutputStream out) throws IOException {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(filter.getLegalEntityId());

        boolean sjis = "sjis".equalsIgnoreCase(encoding) || "shift-jis".equalsIgnoreCase(encoding)
                || "ms932".equalsIgnoreCase(encoding);
        Charset charset = sjis ? MS932 : StandardCharsets.UTF_8;
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, charset));
        if (!sjis) {
            writer.write(CsvUtils.UTF8_BOM);
        }

        CsvUtils.appendLine(writer,
                "仕訳番号", "取引日", "入力時刻", "仕訳種別", "行番号", "借貸",
                "科目コード", "科目名", "補助区分", "補助名", "金額",
                "税区分コード", "税区分名", "税率", "控除割合", "税額",
                "相手方登録番号", "摘要", "行摘要", "元仕訳番号",
                "遅入力印", "前月分印", "入力者", "確定者", "理由");

        // メモリへ全件載せず、月単位でストリーム出力する
        LocalDate start = filter.getDateFrom() != null ? filter.getDateFrom() : findMinEntryDate(tenantId, entityId);
        LocalDate end = filter.getDateTo() != null ? filter.getDateTo() : LocalDate.now(clock);
        if (start != null && !end.isBefore(start)) {
            YearMonth ym = YearMonth.from(start);
            YearMonth endYm = YearMonth.from(end);
            while (!ym.isAfter(endYm)) {
                LocalDate chunkFrom = ym.atDay(1).isBefore(start) ? start : ym.atDay(1);
                LocalDate chunkTo = ym.atEndOfMonth().isAfter(end) ? end : ym.atEndOfMonth();
                JournalFilter chunkFilter = copyFilter(filter, chunkFrom, chunkTo);
                List<GlEntry> entries = entryMapper.selectList(
                        buildEntryQuery(tenantId, entityId, chunkFilter)
                                .orderByAsc(GlEntry::getTransactionDate)
                                .orderByAsc(GlEntry::getEntryNumber));
                if (!entries.isEmpty()) {
                    Map<Long, List<GlLine>> linesMap = fetchLinesMap(tenantId, entries);
                    Map<Long, Integer> origEntryNumbers = fetchOriginalEntryNumbers(tenantId, entries);
                    for (GlEntry e : entries) {
                        String origNo = e.getOriginalEntryId() == null ? ""
                                : String.valueOf(origEntryNumbers.getOrDefault(e.getOriginalEntryId(), 0));
                        if ("0".equals(origNo)) {
                            origNo = "";
                        }
                        for (GlLine l : linesMap.getOrDefault(e.getId(), List.of())) {
                            CsvUtils.appendLine(writer,
                                    String.valueOf(e.getEntryNumber()),
                                    e.getTransactionDate().toString(),
                                    e.getEnteredAt() == null ? "" : e.getEnteredAt().format(TS_FMT),
                                    entryTypeLabel(e.getEntryType()),
                                    String.valueOf(l.getLineNo()),
                                    "DEBIT".equals(l.getSide()) ? "借方" : "貸方",
                                    l.getAccountCode(),
                                    l.getAccountName(),
                                    subledgerTypeLabel(l.getSubledgerType()),
                                    nz(l.getSubledgerName()),
                                    l.getAmount().toPlainString(),
                                    nz(l.getTaxCode()),
                                    nz(l.getTaxCodeName()),
                                    l.getTaxRate() == null ? "" : l.getTaxRate().toPlainString(),
                                    l.getDeductibleRatio() == null ? "" : l.getDeductibleRatio().toPlainString(),
                                    l.getTaxAmount() == null ? "0" : l.getTaxAmount().toPlainString(),
                                    nz(l.getCounterpartyRegNo()),
                                    nz(e.getSummary()),
                                    nz(l.getDescription()),
                                    origNo,
                                    Integer.valueOf(1).equals(e.getLateEntryFlag()) ? "遅入力" : "",
                                    Integer.valueOf(1).equals(e.getPriorMonthFlag()) ? "前月分" : "",
                                    nz(e.getEnteredByName()),
                                    nz(e.getConfirmedByName()),
                                    nz(e.getReason()));
                        }
                    }
                    writer.flush();
                }
                ym = ym.plusMonths(1);
            }
        }
        writer.flush();
    }

    @Override
    public byte[] buildJournalPdf(JournalFilter filter) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(filter.getLegalEntityId());
        String entityName = resolveEntityName(entityId);
        List<GlEntry> entries = entryMapper.selectList(
                buildEntryQuery(tenantId, entityId, filter)
                        .orderByAsc(GlEntry::getTransactionDate)
                        .orderByAsc(GlEntry::getEntryNumber)
                        .last("LIMIT 5001"));
        if (entries.size() > 5000) {
            throw BusinessException.of(400, "error.gl.book.pdfRowLimitExceeded", 5000);
        }
        Map<Long, List<GlLine>> linesMap = fetchLinesMap(tenantId, entries);

        return renderPdf("仕訳帳", entityName, periodLabel(filter.getDateFrom(), filter.getDateTo()),
                PageSize.A4.rotate(), (doc, font, headerFont, smallFont) -> {
                    PdfPTable table = new PdfPTable(new float[]{0.8f, 1.4f, 0.9f, 2.0f, 1.3f, 2.0f, 1.3f, 3.0f, 1.0f});
                    table.setWidthPercentage(100);
                    addHeaderCells(table, headerFont, "番号", "取引日", "種別", "借方科目", "借方金額", "貸方科目", "貸方金額", "摘要", "印");
                    for (GlEntry e : entries) {
                        List<GlLine> lines = linesMap.getOrDefault(e.getId(), List.of());
                        List<GlLine> debits = lines.stream().filter(l -> "DEBIT".equals(l.getSide())).toList();
                        List<GlLine> credits = lines.stream().filter(l -> "CREDIT".equals(l.getSide())).toList();
                        int maxRows = Math.max(debits.size(), credits.size());
                        for (int i = 0; i < maxRows; i++) {
                            GlLine d = i < debits.size() ? debits.get(i) : null;
                            GlLine c = i < credits.size() ? credits.get(i) : null;
                            String flags = (Integer.valueOf(1).equals(e.getLateEntryFlag()) ? "遅 " : "")
                                    + (Integer.valueOf(1).equals(e.getPriorMonthFlag()) ? "前月" : "");
                            addCell(table, smallFont, i == 0 ? String.valueOf(e.getEntryNumber()) : "", Element.ALIGN_RIGHT);
                            addCell(table, smallFont, i == 0 ? e.getTransactionDate().toString() : "", Element.ALIGN_CENTER);
                            addCell(table, smallFont, i == 0 ? entryTypeLabel(e.getEntryType()) : "", Element.ALIGN_CENTER);
                            addCell(table, smallFont, d == null ? "" : d.getAccountCode() + " " + d.getAccountName(), Element.ALIGN_LEFT);
                            addCell(table, smallFont, d == null ? "" : formatYen(d.getAmount()), Element.ALIGN_RIGHT);
                            addCell(table, smallFont, c == null ? "" : c.getAccountCode() + " " + c.getAccountName(), Element.ALIGN_LEFT);
                            addCell(table, smallFont, c == null ? "" : formatYen(c.getAmount()), Element.ALIGN_RIGHT);
                            addCell(table, smallFont, i == 0 ? nz(e.getSummary()) : "", Element.ALIGN_LEFT);
                            addCell(table, smallFont, i == 0 ? flags.trim() : "", Element.ALIGN_CENTER);
                        }
                    }
                    doc.add(table);
                });
    }

    @Override
    public byte[] buildGeneralLedgerPdf(Long legalEntityId, Long accountId,
                                        LocalDate dateFrom, LocalDate dateTo,
                                        boolean includeClosingAdj) {
        GeneralLedgerResponse gl = getGeneralLedger(legalEntityId, accountId, dateFrom, dateTo, includeClosingAdj);
        String entityName = resolveEntityName(gl.getLegalEntityId());
        String title = "総勘定元帳（" + gl.getAccountCode() + " " + gl.getAccountName() + "）";

        return renderPdf(title, entityName, periodLabel(gl.getDateFrom(), gl.getDateTo()),
                PageSize.A4, (doc, font, headerFont, smallFont) -> {
                    PdfPTable table = new PdfPTable(new float[]{1.2f, 0.8f, 1.8f, 2.7f, 1.2f, 1.2f, 1.3f});
                    table.setWidthPercentage(100);
                    addHeaderCells(table, headerFont, "取引日", "番号", "相手科目", "摘要", "借方", "貸方", "残高");
                    addCell(table, smallFont, "", Element.ALIGN_CENTER);
                    addCell(table, smallFont, "", Element.ALIGN_CENTER);
                    addCell(table, smallFont, "前期繰越", Element.ALIGN_LEFT);
                    addCell(table, smallFont, "", Element.ALIGN_LEFT);
                    addCell(table, smallFont, "", Element.ALIGN_RIGHT);
                    addCell(table, smallFont, "", Element.ALIGN_RIGHT);
                    addCell(table, smallFont, formatYen(gl.getOpeningBalance()), Element.ALIGN_RIGHT);
                    for (GeneralLedgerRow r : gl.getRows()) {
                        addCell(table, smallFont, r.getTransactionDate().toString(), Element.ALIGN_CENTER);
                        addCell(table, smallFont, String.valueOf(r.getEntryNumber()), Element.ALIGN_RIGHT);
                        addCell(table, smallFont, nz(r.getCounterpartAccount()), Element.ALIGN_LEFT);
                        addCell(table, smallFont, nz(r.getSummary()), Element.ALIGN_LEFT);
                        addCell(table, smallFont, r.getDebit().signum() == 0 ? "" : formatYen(r.getDebit()), Element.ALIGN_RIGHT);
                        addCell(table, smallFont, r.getCredit().signum() == 0 ? "" : formatYen(r.getCredit()), Element.ALIGN_RIGHT);
                        addCell(table, smallFont, formatYen(r.getBalance()), Element.ALIGN_RIGHT);
                    }
                    addHeaderCells(table, headerFont, "合計", "", "", "",
                            formatYen(gl.getTotalDebit()), formatYen(gl.getTotalCredit()), formatYen(gl.getClosingBalance()));
                    doc.add(table);
                });
    }

    @Override
    public byte[] buildTrialBalancePdf(Long legalEntityId, LocalDate dateFrom, LocalDate dateTo,
                                       boolean includeClosingAdj) {
        TrialBalanceResponse tb = getTrialBalance(legalEntityId, dateFrom, dateTo, includeClosingAdj);
        String entityName = resolveEntityName(tb.getLegalEntityId());
        String title = "合計残高試算表" + (includeClosingAdj ? "（決算整理後）" : "（決算整理前）");

        return renderPdf(title, entityName, periodLabel(tb.getDateFrom(), tb.getDateTo()),
                PageSize.A4.rotate(), (doc, font, headerFont, smallFont) -> {
                    PdfPTable table = new PdfPTable(new float[]{1.0f, 2.5f, 1.3f, 1.3f, 1.3f, 1.3f, 1.3f, 1.3f});
                    table.setWidthPercentage(100);
                    addHeaderCells(table, headerFont, "コード", "勘定科目", "期首借方残", "期首貸方残", "期間借方", "期間貸方", "期末借方残", "期末貸方残");
                    for (TrialBalanceRow r : tb.getRows()) {
                        addCell(table, smallFont, r.getAccountCode(), Element.ALIGN_LEFT);
                        addCell(table, smallFont, r.getAccountName(), Element.ALIGN_LEFT);
                        addCell(table, smallFont, formatYen(r.getOpeningDebit()), Element.ALIGN_RIGHT);
                        addCell(table, smallFont, formatYen(r.getOpeningCredit()), Element.ALIGN_RIGHT);
                        addCell(table, smallFont, formatYen(r.getPeriodDebit()), Element.ALIGN_RIGHT);
                        addCell(table, smallFont, formatYen(r.getPeriodCredit()), Element.ALIGN_RIGHT);
                        addCell(table, smallFont, formatYen(r.getClosingDebit()), Element.ALIGN_RIGHT);
                        addCell(table, smallFont, formatYen(r.getClosingCredit()), Element.ALIGN_RIGHT);
                    }
                    addHeaderCells(table, headerFont, "合計", "",
                            formatYen(tb.getSumOpeningDebit()), formatYen(tb.getSumOpeningCredit()),
                            formatYen(tb.getSumPeriodDebit()), formatYen(tb.getSumPeriodCredit()),
                            formatYen(tb.getSumClosingDebit()), formatYen(tb.getSumClosingCredit()));
                    doc.add(table);
                });
    }

    @FunctionalInterface
    private interface PdfBodyWriter {
        void write(Document doc, Font font, Font headerFont, Font smallFont) throws Exception;
    }

    private byte[] renderPdf(String title, String entityName, String period, Rectangle pageSize, PdfBodyWriter writer) {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            BaseFont bf = pdfFontUtils.resolveCjkFont();
            Font titleFont = new Font(bf, 14, Font.BOLD);
            Font metaFont = new Font(bf, 9, Font.NORMAL);
            Font headerFont = new Font(bf, 8, Font.BOLD);
            Font smallFont = new Font(bf, 7.5f, Font.NORMAL);

            Document doc = new Document(pageSize, 24, 24, 32, 30);
            PdfWriter pdfWriter = PdfWriter.getInstance(doc, baos);
            pdfWriter.setPageEvent(new PageFooterEvent(bf, entityName + " / " + title));
            doc.open();

            Paragraph pTitle = new Paragraph(title, titleFont);
            pTitle.setAlignment(Element.ALIGN_CENTER);
            doc.add(pTitle);
            Paragraph pMeta = new Paragraph("法人: " + entityName + "    期間: " + period
                    + "    出力日: " + LocalDate.now(clock), metaFont);
            pMeta.setSpacingAfter(8f);
            doc.add(pMeta);

            writer.write(doc, metaFont, headerFont, smallFont);
            doc.close();
            return baos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("帳簿PDFの生成に失敗しました", e);
        }
    }

    private static class PageFooterEvent extends PdfPageEventHelper {
        private final BaseFont font;
        private final String leftText;

        PageFooterEvent(BaseFont font, String leftText) {
            this.font = font;
            this.leftText = leftText;
        }

        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            PdfContentByte cb = writer.getDirectContent();
            Font f = new Font(font, 8, Font.NORMAL, Color.DARK_GRAY);
            ColumnText.showTextAligned(cb, Element.ALIGN_LEFT,
                    new Phrase(leftText, f), document.left(), document.bottom() - 16, 0);
            ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT,
                    new Phrase("Page " + writer.getPageNumber(), f), document.right(), document.bottom() - 16, 0);
        }
    }

    private static void addHeaderCells(PdfPTable table, Font font, String... labels) {
        for (String label : labels) {
            PdfPCell cell = new PdfPCell(new Phrase(label, font));
            cell.setBackgroundColor(new Color(235, 238, 242));
            cell.setHorizontalAlignment(Element.ALIGN_CENTER);
            cell.setPadding(3f);
            table.addCell(cell);
        }
    }

    private static void addCell(PdfPTable table, Font font, String text, int align) {
        PdfPCell cell = new PdfPCell(new Phrase(text == null ? "" : text, font));
        cell.setHorizontalAlignment(align);
        cell.setPadding(2.5f);
        table.addCell(cell);
    }

    private Map<Long, List<GlLine>> fetchLinesMap(String tenantId, List<GlEntry> entries) {
        if (entries.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = entries.stream().map(GlEntry::getId).toList();
        List<GlLine> all = bookMapper.selectLinesByEntryIds(tenantId, ids);
        Map<Long, List<GlLine>> map = new LinkedHashMap<>();
        for (GlLine l : all) {
            map.computeIfAbsent(l.getEntryId(), k -> new ArrayList<>()).add(l);
        }
        return map;
    }

    private LocalDate findMinEntryDate(String tenantId, Long entityId) {
        GlEntry first = entryMapper.selectOne(new LambdaQueryWrapper<GlEntry>()
                .eq(GlEntry::getTenantId, tenantId)
                .eq(GlEntry::getLegalEntityId, entityId)
                .orderByAsc(GlEntry::getTransactionDate)
                .last("LIMIT 1"));
        return first == null ? null : first.getTransactionDate();
    }

    private String resolveEntityName(Long entityId) {
        return scopeService.allowedLegalEntities().stream()
                .filter(e -> Objects.equals(e.legalEntityId(), entityId))
                .map(GlScopeService.LegalEntityOption::name)
                .findFirst().orElse("法人 #" + entityId);
    }

    /** 開始日が終了日より後の期間は、条件を無視したように見える結果を返さず断る（#1808）。 */
    private static void requireDateOrder(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw BusinessException.of(400, "error.gl.validation.dateOrder");
        }
    }

    private static JournalFilter copyFilter(JournalFilter src, LocalDate from, LocalDate to) {
        JournalFilter c = new JournalFilter();
        c.setLegalEntityId(src.getLegalEntityId());
        c.setDateFrom(from);
        c.setDateTo(to);
        c.setMinAmount(src.getMinAmount());
        c.setMaxAmount(src.getMaxAmount());
        c.setPartnerName(src.getPartnerName());
        c.setAccountId(src.getAccountId());
        c.setSummary(src.getSummary());
        c.setEntryNumber(src.getEntryNumber());
        c.setEnteredFrom(src.getEnteredFrom());
        c.setEnteredTo(src.getEnteredTo());
        c.setEnteredBy(src.getEnteredBy());
        c.setEntryType(src.getEntryType());
        c.setTaxCode(src.getTaxCode());
        c.setLateOnly(src.getLateOnly());
        c.setIncludeClosingAdj(src.isIncludeClosingAdj());
        return c;
    }

    private static String periodLabel(LocalDate from, LocalDate to) {
        return (from == null ? "指定なし" : from.toString()) + " 〜 " + (to == null ? "指定なし" : to.toString());
    }

    private Map<Long, Integer> fetchOriginalEntryNumbers(String tenantId, List<GlEntry> entries) {
        List<Long> origIds = entries.stream()
                .map(GlEntry::getOriginalEntryId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (origIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Integer> map = new LinkedHashMap<>();
        for (Map<String, Object> row : entryMapper.selectEntryNumbersByIds(tenantId, origIds)) {
            Long id = asLong(col(row, "id"));
            Integer no = asInt(col(row, "entryNumber"));
            if (id != null && no != null) {
                map.put(id, no);
            }
        }
        return map;
    }

    private static String formatYen(BigDecimal v) {
        return String.format("%,d", safe(v).longValue());
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /**
     * 仕訳種別の表示名（#1698）。仕訳帳PDF・CSVに NORMAL 等の内部の値をそのまま出さない。
     * 画面（gl.label.entryType）の日本語と揃える。知らない値はそのまま返す。
     */
    static String entryTypeLabel(String entryType) {
        if (entryType == null) {
            return "";
        }
        return switch (entryType) {
            case "NORMAL" -> "通常";
            case "OPENING" -> "開始残高";
            case "CLOSING_ADJ" -> "決算整理";
            case "CARRY_FORWARD" -> "損益振替";
            case "REVERSAL" -> "取消";
            case "CORRECTION" -> "訂正";
            default -> entryType;
        };
    }

    /** 補助区分の表示名（#1698）。画面（gl.label.subledgerType）の日本語と揃える。 */
    static String subledgerTypeLabel(String subledgerType) {
        if (subledgerType == null) {
            return "";
        }
        return switch (subledgerType) {
            case "NONE" -> "なし";
            case "PARTNER" -> "取引先";
            case "BANK_ACCOUNT" -> "銀行口座";
            case "EMPLOYEE" -> "従業員";
            case "FIXED_ASSET" -> "固定資産";
            default -> subledgerType;
        };
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static BigDecimal safe(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    /** H2 は別名を大文字化、MySQL はそのまま返すため大小文字を吸収して参照する。 */
    private static Object col(Map<String, Object> row, String key) {
        if (row == null) {
            return null;
        }
        if (row.containsKey(key)) {
            return row.get(key);
        }
        String upper = key.toUpperCase(java.util.Locale.ROOT);
        if (row.containsKey(upper)) {
            return row.get(upper);
        }
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static BigDecimal asBd(Object o) {
        if (o == null) {
            return BigDecimal.ZERO;
        }
        return o instanceof BigDecimal bd ? bd : new BigDecimal(o.toString());
    }

    private static BigDecimal asBdNullable(Object o) {
        if (o == null) {
            return null;
        }
        return o instanceof BigDecimal bd ? bd : new BigDecimal(o.toString());
    }

    private static Long asLong(Object o) {
        if (o == null) {
            return null;
        }
        return o instanceof Number n ? n.longValue() : Long.valueOf(o.toString());
    }

    private static Integer asInt(Object o) {
        if (o == null) {
            return null;
        }
        return o instanceof Number n ? n.intValue() : Integer.valueOf(o.toString());
    }

    private static LocalDate asDate(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof LocalDate ld) {
            return ld;
        }
        if (o instanceof java.sql.Date sd) {
            return sd.toLocalDate();
        }
        return LocalDate.parse(o.toString());
    }

    private static LocalDateTime asDateTime(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof LocalDateTime ldt) {
            return ldt;
        }
        if (o instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        return LocalDateTime.parse(o.toString().replace(' ', 'T'));
    }
}
