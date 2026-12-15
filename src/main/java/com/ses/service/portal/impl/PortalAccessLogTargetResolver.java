package com.ses.service.portal.impl;

import com.ses.entity.Acceptance;
import com.ses.entity.BpPayment;
import com.ses.entity.Contract;
import com.ses.entity.Invoice;
import com.ses.entity.PortalAccessLog;
import com.ses.entity.PortalOrganization;
import com.ses.entity.Quotation;
import com.ses.entity.SalesOrder;
import com.ses.mapper.AcceptanceMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.mapper.SalesOrderMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * portalアクセスログの対象（種別:ID）を業務番号へ解決する（#536）。
 * 監査は業務処理の前に記録されるため、他顧客の文書IDへの試行も残り得る。
 * 番号は対象が当該ログの組織（顧客/BP会社）に属する場合だけ返し、それ以外は解決しない（null）。
 */
@Component
@RequiredArgsConstructor
public class PortalAccessLogTargetResolver {

    private final QuotationMapper quotationMapper;
    private final SalesOrderMapper salesOrderMapper;
    private final ContractMapper contractMapper;
    private final InvoiceMapper invoiceMapper;
    private final AcceptanceMapper acceptanceMapper;
    private final BpPaymentMapper bpPaymentMapper;

    /**
     * ログIDごとの対象業務番号を返す。
     *
     * @param logs      可視範囲を通過したログ
     * @param orgsById  ログの組織（portal組織ID→組織）
     */
    public Map<Long, String> targetNumbers(List<PortalAccessLog> logs, Map<Long, PortalOrganization> orgsById) {
        Map<Long, String> result = new HashMap<>();
        if (logs == null || logs.isEmpty()) {
            return result;
        }
        Map<Long, Quotation> quotations = load(logs, "QUOTATION", quotationMapper::selectBatchIds, Quotation::getId);
        Map<Long, SalesOrder> salesOrders = load(logs, "SALES_ORDER", salesOrderMapper::selectBatchIds, SalesOrder::getId);
        Map<Long, Invoice> invoices = load(logs, "INVOICE", invoiceMapper::selectBatchIds, Invoice::getId);
        Map<Long, Acceptance> acceptances = load(logs, "ACCEPTANCE", acceptanceMapper::selectBatchIds, Acceptance::getId);
        Map<Long, BpPayment> bpPayments = load(logs, "BP_PAYMENT", bpPaymentMapper::selectBatchIds, BpPayment::getId);
        Set<Long> contractIds = logs.stream()
                .filter(log -> "CONTRACT".equals(log.getTargetType()))
                .map(PortalAccessLog::getTargetId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        acceptances.values().stream().map(Acceptance::getContractId).filter(Objects::nonNull).forEach(contractIds::add);
        Map<Long, Contract> contracts = contractIds.isEmpty() ? Map.of()
                : toMap(contractMapper.selectBatchIds(contractIds), Contract::getId);

        for (PortalAccessLog log : logs) {
            PortalOrganization org = log.getPortalOrgId() == null ? null : orgsById.get(log.getPortalOrgId());
            if (org == null || log.getTargetId() == null || log.getTargetType() == null) {
                continue;
            }
            Long id = log.getTargetId();
            String number = switch (log.getTargetType()) {
                case "QUOTATION" -> {
                    Quotation q = quotations.get(id);
                    yield q != null && sameCustomer(org, q.getCustomerId()) ? q.getQuotationNo() : null;
                }
                case "SALES_ORDER" -> {
                    SalesOrder o = salesOrders.get(id);
                    yield o != null && sameCustomer(org, o.getCustomerId()) ? o.getOrderNo() : null;
                }
                case "CONTRACT" -> {
                    Contract c = contracts.get(id);
                    yield c != null && sameCustomer(org, c.getCustomerId()) ? c.getContractNo() : null;
                }
                case "INVOICE" -> {
                    Invoice i = invoices.get(id);
                    yield i != null && sameCustomer(org, i.getCustomerId()) ? i.getInvoiceNo() : null;
                }
                case "ACCEPTANCE" -> {
                    Acceptance a = acceptances.get(id);
                    Contract c = a == null || a.getContractId() == null ? null : contracts.get(a.getContractId());
                    yield c != null && sameCustomer(org, c.getCustomerId())
                            ? joinNonBlank(c.getContractNo(), a.getWorkMonth()) : null;
                }
                case "BP_PAYMENT" -> {
                    // BP支払には業務番号が無いため、自組織の支払であることだけ確認して支払IDで示す
                    BpPayment p = bpPayments.get(id);
                    yield p != null && "BP".equals(org.getType()) && org.getBpCompanyId() != null
                            && org.getBpCompanyId().equals(p.getBpCompanyId()) ? "#" + p.getId() : null;
                }
                default -> null;
            };
            if (number != null && !number.isBlank()) {
                result.put(log.getId(), number);
            }
        }
        return result;
    }

    private static boolean sameCustomer(PortalOrganization org, Long customerId) {
        return "CUSTOMER".equals(org.getType()) && org.getCustomerId() != null
                && org.getCustomerId().equals(customerId);
    }

    private static String joinNonBlank(String first, String second) {
        if (first == null || first.isBlank()) {
            return null;
        }
        return second == null || second.isBlank() ? first : first + " " + second;
    }

    private static <T> Map<Long, T> load(List<PortalAccessLog> logs, String targetType,
                                         Function<Collection<Long>, List<T>> loader, Function<T, Long> idGetter) {
        Set<Long> ids = logs.stream()
                .filter(log -> targetType.equals(log.getTargetType()))
                .map(PortalAccessLog::getTargetId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return ids.isEmpty() ? Map.of() : toMap(loader.apply(ids), idGetter);
    }

    private static <T> Map<Long, T> toMap(List<T> rows, Function<T, Long> idGetter) {
        return rows == null ? Map.of() : rows.stream()
                .filter(row -> idGetter.apply(row) != null)
                .collect(Collectors.toMap(idGetter, row -> row, (a, b) -> a));
    }
}
