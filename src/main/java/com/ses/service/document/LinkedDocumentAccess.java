package com.ses.service.document;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.util.DateUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.BpOrder;
import com.ses.entity.BpPayment;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Document;
import com.ses.entity.DocumentLink;
import com.ses.entity.Invoice;
import com.ses.entity.Quotation;
import com.ses.entity.WorkRecord;
import com.ses.mapper.BpOrderMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DocumentLinkMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.ContractCostVisibility;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.MenuAccessService;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.security.QuotationScope;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 業務の画面と同じ人にだけ見せる文書の規則（#1507）。文書台帳の一覧・詳細（{@code DocumentServiceImpl}）と
 * ダウンロード（{@code FileScopeValidationService}）が、どれもこの1か所で判定する。一覧に出る文書は必ず開け、
 * 開けない文書は一覧に出ない。
 *
 * <p>元の業務画面を開けること（{@link MenuAccessService}）と、紐付く業務データが閲覧者の範囲内にあることの
 * 両方を満たす人が、閲覧とダウンロードだけできる。法的ホールドと廃棄申請は管理者だけに限る。
 * 管理者はこの規則の対象外（従来どおり全て見える）。</p>
 */
@Component
@RequiredArgsConstructor
public class LinkedDocumentAccess {

    /** この規則で見せる文書種別と、元の業務データ・画面。 */
    private enum Rule {
        QUOTATION(Set.of("QUOTATION"), "QUOTATION", "/quotation",
                "t_quotation x JOIN m_customer c ON c.id = x.customer_id AND x.deleted_flag = 0"),
        /** 法人境界の検査は、請求書の種別として台帳の一覧・詳細が別に行う。 */
        INVOICE(Set.of("INVOICE_OUT"), "INVOICE", "/invoice",
                "t_invoice x JOIN m_customer c ON c.id = x.customer_id AND x.deleted_flag = 0"),
        WORK_RECORD(Set.of("WORK_REPORT"), "WORK_RECORD", "/work-record",
                "t_work_record x JOIN t_contract c ON c.id = x.contract_id"),
        /** 原価（委託料月額）そのものを含むため、契約の画面に加えて原価の閲覧権限が要る。 */
        BP_ORDER(Set.of("BP_ORDER", "BP_ORDER_ACK"), "BP_ORDER", "/contract",
                "t_bp_order x JOIN t_contract c ON c.id = x.contract_id AND x.deleted_flag = 0"),
        /** BP支払は請求の画面にある。 */
        BP_PAYMENT(Set.of("BP_SUBMISSION"), "BP_PAYMENT", "/invoice",
                "t_bp_payment x JOIN t_work_record w ON w.id = x.work_record_id AND x.deleted_flag = 0"
                        + " JOIN t_contract c ON c.id = w.contract_id");

        private final Set<String> documentTypes;
        private final String targetType;
        private final String screenPath;
        /** 削除されていない業務データ（x）から、tenantを持つ行（c）までの結合。 */
        private final String ownerJoin;

        Rule(Set<String> documentTypes, String targetType, String screenPath, String ownerJoin) {
            this.documentTypes = documentTypes;
            this.targetType = targetType;
            this.screenPath = screenPath;
            this.ownerJoin = ownerJoin;
        }
    }

    /**
     * 台帳では管理者以外に見せない種別。発行元の画像は設定画面、管理レポートは配布の画面、資格証憑は資格の画面、
     * 会計帳簿の期別保存ZIPは「会計帳簿 → 書類・調査用出力」（法人の範囲と会計の閲覧権限を確かめる）が、それぞれ専用の経路で開く。
     */
    private static final Set<String> DEDICATED_ROUTE_TYPES =
            Set.of("ISSUER_IMAGE", "MANAGEMENT_REPORT", "CERTIFICATION_EVIDENCE", "GL_PERIOD_ARCHIVE");
    /** 台帳の規則を持たず、上の種別として一覧から隠す紐付け先。 */
    private static final Set<String> DEDICATED_ROUTE_TARGETS = Set.of("ISSUER_PROFILE", "CERTIFICATION_RECORD");

    /** 生成した契約書・締結済みの契約書の種別。 */
    public static final String CONTRACT_TYPE = "CONTRACT";
    private static final String BP_CONTRACT_EXISTS = "EXISTS (SELECT 1 FROM t_contract_document cd"
            + " JOIN m_contract_template t ON t.id = cd.template_id"
            + " WHERE cd.contract_id = %s AND UPPER(TRIM(t.audience)) = 'BP')";

    private static final String ADMIN_ROLE = "管理者";
    private static final int CHUNK = 500;

    private final MenuAccessService menuAccessService;
    private final DataScopeService dataScopeService;
    private final DocumentLinkMapper documentLinkMapper;
    private final QuotationMapper quotationMapper;
    private final CustomerMapper customerMapper;
    private final InvoiceMapper invoiceMapper;
    private final WorkRecordMapper workRecordMapper;
    private final BpPaymentMapper bpPaymentMapper;
    private final BpOrderMapper bpOrderMapper;
    private final ContractMapper contractMapper;
    private final OrganizationScopeService organizationScopeService;
    private final AuthorizationService authorizationService;

    /** この規則で見せる、または一覧から隠すと決めている紐付け先か。 */
    public static boolean covers(String targetType) {
        return rule(targetType) != null || DEDICATED_ROUTE_TARGETS.contains(targetType);
    }

    /** 閲覧とダウンロードだけを開いた種別で、法的ホールド・廃棄申請を管理者に限るもの。 */
    public static boolean isAdminOperatedType(String documentType) {
        return Arrays.stream(Rule.values()).anyMatch(rule -> rule.documentTypes.contains(documentType));
    }

    /** 判定する部品が無い構成で、一覧から外す種別（fail-closed）。 */
    public static Set<String> allRuledDocumentTypes() {
        return Stream.concat(DEDICATED_ROUTE_TYPES.stream(),
                        Arrays.stream(Rule.values()).flatMap(rule -> rule.documentTypes.stream()))
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 現在の利用者には、業務データの範囲に関わらず見せない文書種別。 */
    public Set<String> hiddenDocumentTypes() {
        if (ADMIN_ROLE.equals(SecurityUtils.currentRole())) {
            return Set.of();
        }
        return Stream.concat(DEDICATED_ROUTE_TYPES.stream(),
                        Arrays.stream(Rule.values()).filter(rule -> !canOpenScreen(rule))
                                .flatMap(rule -> rule.documentTypes.stream()))
                .collect(Collectors.toUnmodifiableSet());
    }

    /** 現在の利用者（管理者以外）が、この紐付け先の文書を見てよいか。 */
    public boolean canView(String targetType, Long targetId, String tenantId) {
        Rule rule = rule(targetType);
        return rule != null && targetId != null && canOpenScreen(rule)
                && visibleTargetIds(rule, List.of(targetId), tenantId).contains(targetId);
    }

    /** 範囲の制限がある利用者が、この規則で見てよい文書のID。 */
    public Set<Long> visibleDocumentIds(String tenantId) {
        return visibleDocumentIds(tenantId, null);
    }

    /**
     * 範囲の制限がある利用者が、この規則で見てよい文書のID。{@code onlyDocumentIds} を渡すと、その文書の link だけを
     * 読む（通知ベルのように一部の文書だけを判定したい時、tenant 全体の業務文書を読まない。#1525 review 中1）。
     */
    public Set<Long> visibleDocumentIds(String tenantId, java.util.Collection<Long> onlyDocumentIds) {
        Set<Long> documentIds = new HashSet<>();
        if (onlyDocumentIds != null && onlyDocumentIds.isEmpty()) {
            return documentIds;
        }
        for (Rule rule : Rule.values()) {
            if (!canOpenScreen(rule)) {
                continue;
            }
            List<DocumentLink> links = documentLinkMapper.selectList(new LambdaQueryWrapper<DocumentLink>()
                    .select(DocumentLink::getDocumentId, DocumentLink::getTargetId)
                    .eq(DocumentLink::getTenantId, tenantId)
                    .eq(DocumentLink::getTargetType, rule.targetType)
                    .in(onlyDocumentIds != null, DocumentLink::getDocumentId, onlyDocumentIds));
            if (links == null || links.isEmpty()) {
                continue;
            }
            Set<Long> visible = visibleTargetIds(rule, links.stream().map(DocumentLink::getTargetId)
                    .filter(Objects::nonNull).distinct().toList(), tenantId);
            links.stream().filter(link -> visible.contains(link.getTargetId()))
                    .map(DocumentLink::getDocumentId).forEach(documentIds::add);
        }
        return documentIds;
    }

    /**
     * 範囲の制限が無い利用者の一覧から、業務データが削除された・別tenantの文書を外す。
     * 詳細はその文書を開かせないため、一覧にも出さない。
     */
    public void excludeOrphans(LambdaQueryWrapper<Document> wrapper, String tenantId) {
        for (Rule rule : Rule.values()) {
            wrapper.and(w -> w.notIn(Document::getDocumentType, rule.documentTypes)
                    .or().apply("EXISTS (SELECT 1 FROM t_document_link l JOIN " + rule.ownerJoin
                            + " WHERE l.document_id = t_document.id AND l.deleted_flag = 0"
                            + " AND l.target_type = {0} AND x.id = l.target_id"
                            + " AND c.tenant_id = {1} AND c.deleted_flag = 0)", rule.targetType, tenantId));
        }
    }

    /**
     * 原価を見られない利用者へ見せない契約書（#1869）。BP向けの契約書は委託料（原価）をそのまま載せる。
     * 台帳は同じ契約の顧客向け・BP向けの契約書を1つの文書の版として持つため、BP向けが1件でもある契約の文書ごと外す。
     */
    public void excludeBpContracts(LambdaQueryWrapper<Document> wrapper) {
        if (canViewCost()) {
            return;
        }
        wrapper.and(w -> w.ne(Document::getDocumentType, CONTRACT_TYPE)
                .or().apply("NOT EXISTS (SELECT 1 FROM t_document_link l WHERE l.document_id = t_document.id"
                        + " AND l.target_type = 'CONTRACT' AND " + String.format(BP_CONTRACT_EXISTS, "l.target_id") + ")"));
    }

    /** {@link #excludeBpContracts} と同じ条件で、渡した文書のうち現在の利用者へ見せないもの。 */
    public Set<Long> hiddenBpContractIds(Collection<Long> contractTypeDocumentIds) {
        if (contractTypeDocumentIds.isEmpty() || canViewCost()) {
            return Set.of();
        }
        return documentLinkMapper.selectList(new LambdaQueryWrapper<DocumentLink>()
                        .select(DocumentLink::getDocumentId)
                        .in(DocumentLink::getDocumentId, contractTypeDocumentIds)
                        .eq(DocumentLink::getTargetType, "CONTRACT")
                        .apply(String.format(BP_CONTRACT_EXISTS, "t_document_link.target_id")))
                .stream().map(DocumentLink::getDocumentId).collect(Collectors.toSet());
    }

    private boolean canViewCost() {
        return ADMIN_ROLE.equals(SecurityUtils.currentRole()) || ContractCostVisibility.canViewCurrent(authorizationService);
    }

    private boolean canOpenScreen(Rule rule) {
        return menuAccessService.canCurrentUserOpenPath(rule.screenPath)
                && (rule != Rule.BP_ORDER || authorizationService.isAllowed(
                        SecurityContextHolder.getContext().getAuthentication(), "contract.cost.view"));
    }

    private Set<Long> visibleTargetIds(Rule rule, List<Long> targetIds, String tenantId) {
        return switch (rule) {
            case QUOTATION -> visibleQuotationIds(targetIds, tenantId);
            case INVOICE -> visibleInvoiceIds(targetIds, tenantId);
            case WORK_RECORD -> visibleWorkRecordIds(targetIds, tenantId);
            case BP_ORDER -> visibleBpOrderIds(targetIds, tenantId);
            case BP_PAYMENT -> visibleBpPaymentIds(targetIds, tenantId);
        };
    }

    /** 見積の表にtenantの列は無いので、顧客のtenantで確かめる。 */
    private Set<Long> visibleQuotationIds(List<Long> ids, String tenantId) {
        List<Quotation> quotations = load(ids, chunk -> quotationMapper.selectList(
                new LambdaQueryWrapper<Quotation>().in(Quotation::getId, chunk)));
        Set<Long> customers = customersInTenant(quotations.stream().map(Quotation::getCustomerId).toList(), tenantId);
        return quotations.stream()
                .filter(quotation -> customers.contains(quotation.getCustomerId()))
                .filter(quotation -> QuotationScope.isVisible(dataScopeService, quotation))
                .map(Quotation::getId).collect(Collectors.toSet());
    }

    /** 請求の画面と同じく、請求月の初日の組織範囲と、担当データだけの営業の担当顧客で絞る。 */
    private Set<Long> visibleInvoiceIds(List<Long> ids, String tenantId) {
        List<Invoice> invoices = load(ids, chunk -> invoiceMapper.selectList(
                new LambdaQueryWrapper<Invoice>().in(Invoice::getId, chunk)));
        Set<Long> customers = customersInTenant(invoices.stream().map(Invoice::getCustomerId).toList(), tenantId);
        Set<Long> salesCustomers = dataScopeService.isSalesDataScoped() ? dataScopeService.allowedCustomerIds() : null;
        boolean everyOrganization = organizationScopeService.hasFullAccess();
        Map<LocalDate, Set<Long>> allowedByMonth = new HashMap<>();
        return invoices.stream()
                .filter(invoice -> customers.contains(invoice.getCustomerId()))
                .filter(invoice -> salesCustomers == null || salesCustomers.contains(invoice.getCustomerId()))
                .filter(invoice -> everyOrganization || allowedByMonth.computeIfAbsent(
                        firstDay(invoice.getBillingMonth()), organizationScopeService::allowedInvoiceIds)
                        .contains(invoice.getId()))
                .map(Invoice::getId).collect(Collectors.toSet());
    }

    /** 勤怠の画面と同じく、対象月の初日の契約の範囲で絞る。 */
    private Set<Long> visibleWorkRecordIds(List<Long> ids, String tenantId) {
        List<WorkRecord> records = load(ids, chunk -> workRecordMapper.selectList(new LambdaQueryWrapper<WorkRecord>()
                .select(WorkRecord::getId, WorkRecord::getContractId, WorkRecord::getWorkMonth)
                .in(WorkRecord::getId, chunk)));
        Set<Long> contracts = contractsInTenant(records.stream().map(WorkRecord::getContractId).toList(), tenantId);
        boolean scoped = dataScopeService.isScoped();
        Map<LocalDate, Set<Long>> allowedByMonth = new HashMap<>();
        return records.stream()
                .filter(record -> contracts.contains(record.getContractId()))
                .filter(record -> !scoped || allowedByMonth.computeIfAbsent(
                        firstDay(record.getWorkMonth()), dataScopeService::allowedContractIdsAsOf)
                        .contains(record.getContractId()))
                .map(WorkRecord::getId).collect(Collectors.toSet());
    }

    /** 契約の画面のBP注文書と同じく、現在の契約の範囲で絞る。 */
    private Set<Long> visibleBpOrderIds(List<Long> ids, String tenantId) {
        List<BpOrder> orders = load(ids, chunk -> bpOrderMapper.selectList(
                new LambdaQueryWrapper<BpOrder>().select(BpOrder::getId, BpOrder::getContractId)
                        .in(BpOrder::getId, chunk)));
        Set<Long> contracts = contractsInTenant(orders.stream().map(BpOrder::getContractId).toList(), tenantId);
        Set<Long> allowed = dataScopeService.isScoped() ? dataScopeService.allowedContractIds() : null;
        return orders.stream()
                .filter(order -> contracts.contains(order.getContractId()))
                .filter(order -> allowed == null || allowed.contains(order.getContractId()))
                .map(BpOrder::getId).collect(Collectors.toSet());
    }

    /** BP支払の画面と同じく、元の工数実績を見られる人に見せる。 */
    private Set<Long> visibleBpPaymentIds(List<Long> ids, String tenantId) {
        List<BpPayment> payments = load(ids, chunk -> bpPaymentMapper.selectList(
                new LambdaQueryWrapper<BpPayment>().select(BpPayment::getId, BpPayment::getWorkRecordId)
                        .in(BpPayment::getId, chunk)));
        Set<Long> records = visibleWorkRecordIds(payments.stream().map(BpPayment::getWorkRecordId)
                .filter(Objects::nonNull).toList(), tenantId);
        return payments.stream().filter(payment -> records.contains(payment.getWorkRecordId()))
                .map(BpPayment::getId).collect(Collectors.toSet());
    }

    private Set<Long> contractsInTenant(Collection<Long> contractIds, String tenantId) {
        return load(contractIds, chunk -> contractMapper.selectList(new LambdaQueryWrapper<Contract>()
                .select(Contract::getId).in(Contract::getId, chunk).eq(Contract::getTenantId, tenantId)))
                .stream().map(Contract::getId).collect(Collectors.toSet());
    }

    /** 対象月が無い古い行は、業務の画面と同じく今日の範囲で見る。 */
    private static LocalDate firstDay(String month) {
        return month == null || month.isBlank() ? LocalDate.now() : DateUtils.parseYearMonth(month).atDay(1);
    }

    private Set<Long> customersInTenant(Collection<Long> customerIds, String tenantId) {
        return load(customerIds, chunk -> customerMapper.selectList(new LambdaQueryWrapper<Customer>()
                .select(Customer::getId).in(Customer::getId, chunk).eq(Customer::getTenantId, tenantId)))
                .stream().map(Customer::getId).collect(Collectors.toSet());
    }

    private static <T> List<T> load(Collection<Long> ids, Function<List<Long>, List<T>> query) {
        List<Long> distinct = ids.stream().filter(Objects::nonNull).distinct().toList();
        List<T> rows = new ArrayList<>();
        for (int from = 0; from < distinct.size(); from += CHUNK) {
            List<T> part = query.apply(distinct.subList(from, Math.min(from + CHUNK, distinct.size())));
            if (part != null) {
                rows.addAll(part);
            }
        }
        return rows;
    }

    private static Rule rule(String targetType) {
        return Arrays.stream(Rule.values()).filter(rule -> rule.targetType.equals(targetType))
                .findFirst().orElse(null);
    }
}
