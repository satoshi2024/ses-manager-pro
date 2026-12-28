package com.ses.service.gl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.entity.Contract;
import com.ses.entity.Invoice;
import com.ses.entity.InvoiceItem;
import com.ses.entity.WorkRecord;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.InvoiceItemMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.WorkRecordMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 売上・BP外注費の計上日を一元解決する部品（#1570 / #1571）。
 *
 * <p>決定ルール（2026-12-28）:
 * 準委任・派遣・請負のいずれも、契約期間と対象月が重なる期間の最後の日を計上日とする。
 * <ul>
 *   <li>返還請求書（{@code invoice_type = 'RETURN'}）: 返還請求書の {@code issued_date}。</li>
 *   <li>全額返還後の再請求書: 元の返還請求書の {@code issued_date}（同じ月へ戻して差額のみ計上）。</li>
 *   <li>通常請求書: 明細 {@code t_invoice_item.work_period_to} の最大値。複数月が混在する場合は停止。
 *       列が空の旧明細は {@code t_work_record.work_month} と {@code t_contract.end_date} から補完。
 *       手入力行のみなら {@code billing_month} の末日。</li>
 * </ul></p>
 */
@Component
@RequiredArgsConstructor
public class GlRevenueDateResolver {

    private final InvoiceMapper invoiceMapper;
    private final InvoiceItemMapper invoiceItemMapper;
    private final WorkRecordMapper workRecordMapper;
    private final ContractMapper contractMapper;

    public record Resolution(LocalDate date, String errorCode, String errorMessage) {
        public boolean ok() {
            return date != null && errorCode == null;
        }

        public static Resolution success(LocalDate date) {
            return new Resolution(date, null, null);
        }

        public static Resolution error(String code, String message) {
            return new Resolution(null, code, message);
        }
    }

    /** 請求書（通常・返還・再請求）の売上計上日を解決する。 */
    public Resolution resolveInvoiceDate(Invoice invoice, String tenantId) {
        if (invoice == null) {
            return Resolution.error("INVOICE_NOT_FOUND", "請求書が見つかりません");
        }
        if ("RETURN".equals(invoice.getInvoiceType())) {
            if (invoice.getIssuedDate() == null) {
                return Resolution.error("RETURN_DATE_MISSING", "返還請求書の発行日が未設定です");
            }
            return Resolution.success(invoice.getIssuedDate());
        }

        List<InvoiceItem> items = invoiceItemMapper.selectList(
                new LambdaQueryWrapper<InvoiceItem>()
                        .eq(InvoiceItem::getInvoiceId, invoice.getId())
                        .orderByAsc(InvoiceItem::getLineNo, InvoiceItem::getId));

        // 全額返還後の再請求かを確認し、該当すれば返還請求書と同じ計上日に揃える
        LocalDate rebillReturnDate = findRebillReturnIssuedDate(invoice, items);
        if (rebillReturnDate != null) {
            return Resolution.success(rebillReturnDate);
        }

        List<LocalDate> periodEnds = new ArrayList<>();
        Set<YearMonth> workMonths = new LinkedHashSet<>();
        boolean hasWorkRecordItems = false;

        if (items != null) {
            for (InvoiceItem item : items) {
                if (item.getWorkPeriodTo() != null) {
                    periodEnds.add(item.getWorkPeriodTo());
                    workMonths.add(YearMonth.from(item.getWorkPeriodTo()));
                } else if (item.getWorkRecordId() != null) {
                    hasWorkRecordItems = true;
                    LocalDate derived = resolveFromWorkRecord(item.getWorkRecordId(), tenantId);
                    if (derived == null) {
                        return Resolution.error("REVENUE_DATE_UNRESOLVED",
                                "明細の作業期間が空で、勤務実績・契約から計上日を特定できません");
                    }
                    periodEnds.add(derived);
                    workMonths.add(YearMonth.from(derived));
                }
            }
        }

        if (workMonths.size() > 1) {
            return Resolution.error("MIXED_WORK_MONTHS",
                    "請求明細に異なる対象月の作業期間が混在しているため自動仕訳できません");
        }
        if (!periodEnds.isEmpty()) {
            LocalDate maxEnd = periodEnds.stream().max(LocalDate::compareTo).orElse(null);
            return Resolution.success(maxEnd);
        }
        if (!hasWorkRecordItems && invoice.getBillingMonth() != null && !invoice.getBillingMonth().isBlank()) {
            try {
                return Resolution.success(YearMonth.parse(invoice.getBillingMonth().trim()).atEndOfMonth());
            } catch (RuntimeException ignored) {
                // fall through
            }
        }
        return Resolution.error("REVENUE_DATE_UNRESOLVED", "請求書の対象月・作業期間から計上日を特定できません");
    }

    /** 勤務実績と契約期間から、契約期間と対象月の重複末日を算出する（BP外注費の計上日・役務終了日とも共用）。 */
    public LocalDate resolveFromWorkRecord(Long workRecordId, String tenantId) {
        if (workRecordId == null) {
            return null;
        }
        WorkRecord wr = workRecordMapper.selectByIdForTenant(workRecordId, tenantId);
        if (wr == null || wr.getWorkMonth() == null || wr.getWorkMonth().isBlank()) {
            return null;
        }
        Contract contract = wr.getContractId() == null ? null
                : contractMapper.selectByIdForTenant(wr.getContractId(), tenantId);
        return overlapEndDate(wr.getWorkMonth(),
                contract == null ? null : contract.getStartDate(),
                contract == null ? null : contract.getEndDate());
    }

    /** 契約期間と対象月が重なる期間の最後の日を返す（純粋計算）。 */
    public static LocalDate overlapEndDate(String workMonth, LocalDate contractStart, LocalDate contractEnd) {
        if (workMonth == null || workMonth.isBlank()) {
            return null;
        }
        YearMonth ym = YearMonth.parse(workMonth.trim());
        LocalDate monthStart = ym.atDay(1);
        LocalDate monthEnd = ym.atEndOfMonth();
        LocalDate end = monthEnd;
        if (contractEnd != null && contractEnd.isBefore(end)) {
            end = contractEnd;
        }
        if (contractStart != null && end.isBefore(contractStart)) {
            return null;
        }
        if (end.isBefore(monthStart)) {
            return null;
        }
        return end;
    }

    private LocalDate findRebillReturnIssuedDate(Invoice newInvoice, List<InvoiceItem> newItems) {
        if (newItems == null || newItems.isEmpty()) {
            return null;
        }
        List<Long> wrIds = newItems.stream()
                .map(InvoiceItem::getWorkRecordId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (wrIds.isEmpty()) {
            return null;
        }
        List<InvoiceItem> priorItems = invoiceItemMapper.selectList(
                new LambdaQueryWrapper<InvoiceItem>()
                        .in(InvoiceItem::getWorkRecordId, wrIds)
                        .ne(InvoiceItem::getInvoiceId, newInvoice.getId()));
        if (priorItems == null || priorItems.isEmpty()) {
            return null;
        }
        Set<Long> priorInvoiceIds = priorItems.stream()
                .map(InvoiceItem::getInvoiceId)
                .filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        if (priorInvoiceIds.isEmpty()) {
            return null;
        }
        List<Invoice> returnedOriginals = invoiceMapper.selectList(
                new LambdaQueryWrapper<Invoice>()
                        .in(Invoice::getId, priorInvoiceIds)
                        .eq(Invoice::getCustomerId, newInvoice.getCustomerId())
                        .eq(Invoice::getStatus, "返還済")
                        .orderByDesc(Invoice::getId));
        if (returnedOriginals == null || returnedOriginals.isEmpty()) {
            return null;
        }
        for (Invoice original : returnedOriginals) {
            List<Invoice> returns = invoiceMapper.selectList(
                    new LambdaQueryWrapper<Invoice>()
                            .eq(Invoice::getOriginalInvoiceId, original.getId())
                            .eq(Invoice::getInvoiceType, "RETURN")
                            .orderByDesc(Invoice::getId));
            if (returns == null) {
                continue;
            }
            for (Invoice ret : returns) {
                if (!Integer.valueOf(1).equals(ret.getRebillExcludedFlag()) && ret.getIssuedDate() != null) {
                    return ret.getIssuedDate();
                }
            }
        }
        return null;
    }
}
