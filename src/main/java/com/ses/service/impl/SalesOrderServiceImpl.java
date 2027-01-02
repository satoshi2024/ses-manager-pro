package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.PageUtils;
import com.ses.dto.order.SalesOrderDetailDto;
import com.ses.dto.order.SalesOrderListDto;
import com.ses.dto.order.SalesOrderSaveRequest;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Quotation;
import com.ses.entity.SalesOrder;
import com.ses.entity.SalesOrderLine;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.mapper.SalesOrderLineMapper;
import com.ses.mapper.SalesOrderMapper;
import com.ses.service.ContractService;
import com.ses.service.DocumentService;
import com.ses.service.SalesOrderPdfService;
import com.ses.service.SalesOrderService;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 注文サービス実装。
 * 状態遷移（design §5.3）と見積→注文→契約の連携の唯一の権威。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SalesOrderServiceImpl extends ServiceImpl<SalesOrderMapper, SalesOrder>
        implements SalesOrderService {

    private static final String DEFAULT_TENANT_ID = "default";

    /** 状態遷移の唯一の権威（design §5.3の決定表）。フロントJSはこの複製であり、変更時は両方追随する。 */
    private static final Map<String, Set<String>> ALLOWED_STATUS_TRANSITIONS = Map.of(
            StatusConstants.ORDER_DRAFT, Set.of(StatusConstants.ORDER_RECEIVED, StatusConstants.ORDER_CANCELLED),
            StatusConstants.ORDER_RECEIVED, Set.of(StatusConstants.ORDER_ACK_SUBMITTED, StatusConstants.ORDER_CANCELLED),
            StatusConstants.ORDER_ACK_SUBMITTED, Set.of(StatusConstants.ORDER_CONTRACTED, StatusConstants.ORDER_CANCELLED),
            // 契約化→取消は許可遷移だが承認必須（approval経由のみ。直接遷移は changeStatus が拒否する）
            StatusConstants.ORDER_CONTRACTED, Set.of(StatusConstants.ORDER_COMPLETED, StatusConstants.ORDER_CANCELLED),
            StatusConstants.ORDER_COMPLETED, Set.of(),
            StatusConstants.ORDER_CANCELLED, Set.of());

    private final SalesOrderLineMapper lineMapper;
    private final QuotationMapper quotationMapper;
    private final ProjectMapper projectMapper;
    private final EngineerMapper engineerMapper;
    private final CustomerMapper customerMapper;
    private final CustomerContactMapper customerContactMapper;
    private final ContractMapper contractMapper;
    private final ApprovalRequestMapper approvalRequestMapper;
    private final ContractService contractService;
    private final DataScopeService dataScopeService;
    private final DocumentService documentService;    private final DocumentMapper documentMapper;
    private final SalesOrderPdfService salesOrderPdfService;
    private final com.ses.service.security.OrganizationScopeService organizationScopeService;
    /** 発行法人プロフィール（#823）。テストslice等で無い場合は凍結しない。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.IssuerProfileService issuerProfileService;
    /** 見積明細（#825/#826）。無い場合は親項目から1行で注文を作る。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.QuotationLineMapper quotationLineMapper;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<FormIssueHistoryService>
            formIssueHistoryProvider;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.common.util.PdfFontUtils pdfFontUtils;
    /** portal通知（R4.1）。portal未導入環境ではnull（Optional dependency） */
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.portal.PortalNotificationService>
            portalNotificationServiceProvider;

    // ===== 一覧・詳細・scope =====

    @Override
    public Page<SalesOrderListDto> pageOrders(long current, long size, String status, String keyword,
                                              LocalDate dateFrom, LocalDate dateTo) {
        List<Long> customerIds = scopedCustomerIds();
        Page<SalesOrderListDto> page = PageUtils.safePage(current, size);
        return baseMapper.selectPageWithNames(page, status, keyword, dateFrom, dateTo, customerIds);
    }

    @Override
    public SalesOrderDetailDto detail(Long id) {
        SalesOrder order = require(id);
        assertAllowedOrder(id);
        SalesOrderDetailDto dto = new SalesOrderDetailDto();
        dto.setId(order.getId());
        dto.setOrderNo(order.getOrderNo());
        dto.setCustomerPoNo(order.getCustomerPoNo());
        dto.setCustomerId(order.getCustomerId());
        com.ses.entity.Customer customer = order.getCustomerId() == null ? null
                : customerMapper.selectById(order.getCustomerId());
        dto.setCustomerName(customer == null ? null : customer.getCompanyName());
        dto.setContactId(order.getContactId());
        com.ses.entity.CustomerContact contact = order.getContactId() == null ? null
                : customerContactMapper.selectById(order.getContactId());
        dto.setContactName(contact == null ? null : contact.getName());
        dto.setQuotationId(order.getQuotationId());
        Quotation quotation = order.getQuotationId() == null ? null : quotationMapper.selectById(order.getQuotationId());
        dto.setQuotationNo(quotation == null ? null : quotation.getQuotationNo());
        dto.setLegalEntityId(order.getLegalEntityId());
        dto.setOrderDate(order.getOrderDate());
        dto.setStartDate(order.getStartDate());
        dto.setEndDate(order.getEndDate());
        dto.setStatus(order.getStatus());
        // 金額snapshotは受領確認で固定する。それまでは明細の合計を出す（一覧と同じ）。
        dto.setTotalAmountSnapshot(order.getTotalAmountSnapshot() != null
                ? order.getTotalAmountSnapshot() : calcTotal(order.getId()));
        dto.setPaymentTermsSnapshot(order.getPaymentTermsSnapshot());
        dto.setAcknowledgedDate(order.getAcknowledgedDate());
        dto.setCustomerPoDate(order.getCustomerPoDate());
        dto.setWorkLocation(order.getWorkLocation());
        dto.setContractType(order.getContractType());
        dto.setSettlementUnitMinutes(order.getSettlementUnitMinutes());
        dto.setSettlementMethod(order.getSettlementMethod());
        dto.setSourceDocumentId(order.getSourceDocumentId());
        dto.setAcknowledgementDocumentId(order.getAcknowledgementDocumentId());
        dto.setVersion(order.getVersion());
        dto.setLines(loadLines(order.getId()));
        dto.setDiffs(computeDiffs(order));
        return dto;
    }

    private List<SalesOrderDetailDto.Line> loadLines(Long orderId) {
        List<SalesOrderLine> lines = lineMapper.selectList(new LambdaQueryWrapper<SalesOrderLine>()
                .eq(SalesOrderLine::getOrderId, orderId)
                .orderByAsc(SalesOrderLine::getLineNo));
        List<SalesOrderDetailDto.Line> result = new ArrayList<>();
        for (SalesOrderLine line : lines) {
            SalesOrderDetailDto.Line dto = new SalesOrderDetailDto.Line();
            dto.setId(line.getId());
            dto.setLineNo(line.getLineNo());
            dto.setProjectId(line.getProjectId());
            com.ses.entity.Project project = line.getProjectId() == null ? null
                    : projectMapper.selectById(line.getProjectId());
            dto.setProjectName(project == null ? null : project.getProjectName());
            dto.setEngineerId(line.getEngineerId());
            com.ses.entity.Engineer engineer = engineerMapper.selectById(line.getEngineerId());
            dto.setEngineerName(engineer == null ? null : engineer.getFullName());
            dto.setQuantity(line.getQuantity());
            dto.setUnitPrice(line.getUnitPrice());
            dto.setSettlementMin(line.getSettlementMin());
            dto.setSettlementMax(line.getSettlementMax());
            dto.setAmount(line.getAmount());
            dto.setRemarks(line.getRemarks());
            dto.setWorkDescription(line.getWorkDescription());
            dto.setPeriodFrom(line.getPeriodFrom());
            dto.setPeriodTo(line.getPeriodTo());
            dto.setOverUnitPrice(line.getOverUnitPrice());
            dto.setUnderUnitPrice(line.getUnderUnitPrice());
            Contract contract = contractMapper.selectByOrderLineForTenant(line.getId(),
                    com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
            if (contract != null) {
                dto.setContractId(contract.getId());
                dto.setContractNo(contract.getContractNo());
            }
            result.add(dto);
        }
        return result;
    }

    @Override
    public void assertAllowedOrder(Long orderId) {
        SalesOrder order = require(orderId);
        if (dataScopeService.isScoped()
                && !dataScopeService.allowedCustomerIds().contains(order.getCustomerId())) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
    }

    // ===== 作成・更新・削除 =====

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SalesOrder createFromRequest(SalesOrderSaveRequest request) {
        if (request.getCustomerId() == null) {
            throw BusinessException.of("error.order.customerRequired");
        }
        dataScopeService.assertAllowedCustomer(request.getCustomerId());
        validateRequest(request);
        assertQuotationUsable(request.getCustomerId(), request.getQuotationId(), null);
        SalesOrder order = new SalesOrder();
        order.setCustomerId(request.getCustomerId());
        order.setContactId(request.getContactId());
        order.setQuotationId(request.getQuotationId());
        order.setLegalEntityId(request.getLegalEntityId());
        order.setCustomerPoNo(normalizePo(request.getCustomerPoNo()));
        order.setOrderDate(request.getOrderDate());
        order.setStartDate(request.getStartDate());
        order.setEndDate(request.getEndDate());
        order.setStatus(StatusConstants.ORDER_DRAFT);
        // 下書きの間は支払条件snapshotに編集値を保持（受領確認で固定）。未入力はNULL=未確定。
        order.setPaymentTermsSnapshot(trimToNull(request.getPaymentTerms()));
        order.setAcknowledgedDate(request.getAcknowledgedDate());
        order.setCustomerPoDate(request.getCustomerPoDate());
        order.setWorkLocation(trimToNull(request.getWorkLocation()));
        order.setContractType(trimToNull(request.getContractType()));
        order.setSettlementUnitMinutes(request.getSettlementUnitMinutes());
        order.setSettlementMethod(request.getSettlementMethod());
        try {
            insertWithNoRetry(order);
        } catch (DuplicateKeyException e) {
            // 事前確認とINSERTの間に同じ見積の注文が入った場合も500にせず409で返す（#632）。
            if (order.getQuotationId() != null && findByQuotationId(order.getQuotationId()) != null) {
                throw BusinessException.of(409, "error.order.quotationAlreadyUsed");
            }
            throw e;
        }
        insertLines(order.getId(), request.getLines(), request.getSettlementMethod());
        return order;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SalesOrder updateFromRequest(Long id, SalesOrderSaveRequest request) {
        // #1691: 行ロックの中で状態と版を確かめる。ロックなしで読むと、同時保存の
        // 後勝ちで明細（物理削除→再作成）だけが差し替わり、受注後の明細も変わり得る。
        SalesOrder order = id == null ? null : this.baseMapper.selectByIdForUpdate(id);
        if (order == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        assertAllowedOrder(id);
        if (!StatusConstants.ORDER_DRAFT.equals(order.getStatus())) {
            throw BusinessException.of(409, "error.order.notEditable", order.getStatus());
        }
        if (request.getVersion() == null) {
            throw BusinessException.of(400, "error.common.optimisticLock");
        }
        if (!Objects.equals(request.getVersion(), order.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (request.getCustomerId() != null && !Objects.equals(order.getCustomerId(), request.getCustomerId())) {
            dataScopeService.assertAllowedCustomer(request.getCustomerId());
        }
        // 精算方式が未送信の更新は既存方式で明細（直接指定単価）を検証する（#858）。
        if (!request.getPresentAlwaysFields().contains("settlementMethod")) {
            request.setSettlementMethod(order.getSettlementMethod());
        }
        validateRequest(request);
        // quotationId 未送信（null）は既存の見積紐付けを保持する（updateById の not_null 戦略でも消えない）。
        // 保持する場合も、顧客だけ差し替えて別顧客の見積が残らないよう実効値の組み合わせで検証する（#633）。
        Long effectiveCustomerId = request.getCustomerId() != null ? request.getCustomerId() : order.getCustomerId();
        Long effectiveQuotationId = request.getQuotationId() != null ? request.getQuotationId() : order.getQuotationId();
        assertQuotationUsable(effectiveCustomerId, effectiveQuotationId, order.getId());
        order.setCustomerId(effectiveCustomerId);
        // 任意項目は明示送信された場合だけ上書きする（未送信の部分更新で黙って消さない。明示 null は NULL 保存）。
        java.util.Set<String> present = request.getPresentAlwaysFields();
        if (present.contains("contactId")) order.setContactId(request.getContactId());
        order.setQuotationId(effectiveQuotationId);
        order.setLegalEntityId(request.getLegalEntityId());
        if (present.contains("customerPoNo")) order.setCustomerPoNo(normalizePo(request.getCustomerPoNo()));
        order.setOrderDate(request.getOrderDate());
        if (present.contains("startDate")) order.setStartDate(request.getStartDate());
        if (present.contains("endDate")) order.setEndDate(request.getEndDate());
        if (present.contains("paymentTerms")) order.setPaymentTermsSnapshot(trimToNull(request.getPaymentTerms()));
        // #826 の任意項目も明示送信された場合だけ上書きする（未送信で消さない）。
        if (present.contains("acknowledgedDate")) order.setAcknowledgedDate(request.getAcknowledgedDate());
        if (present.contains("customerPoDate")) order.setCustomerPoDate(request.getCustomerPoDate());
        if (present.contains("workLocation")) order.setWorkLocation(trimToNull(request.getWorkLocation()));
        if (present.contains("contractType")) order.setContractType(trimToNull(request.getContractType()));
        if (present.contains("settlementUnitMinutes")) {
            order.setSettlementUnitMinutes(request.getSettlementUnitMinutes());
        }
        if (present.contains("settlementMethod")) order.setSettlementMethod(request.getSettlementMethod());
        // 片側だけ更新した場合も実効期間で検証する。
        if (order.getStartDate() != null && order.getEndDate() != null
                && order.getEndDate().isBefore(order.getStartDate())) {
            throw BusinessException.of("error.order.dateRangeInvalid");
        }
        try {
            if (this.baseMapper.updateById(order) != 1) {
                // 明細に触る前に止める（見出しと明細が別々の人の内容になる混在を作らない）。
                throw BusinessException.of(409, "error.common.optimisticLock");
            }
        } catch (DuplicateKeyException e) {
            SalesOrder other = order.getQuotationId() == null ? null : findByQuotationId(order.getQuotationId());
            if (other != null && !Objects.equals(other.getId(), order.getId())) {
                throw BusinessException.of(409, "error.order.quotationAlreadyUsed");
            }
            throw e;
        }
        // 下書き差替は物理削除→再作成（論理削除だと (order_id, line_no) UNIQUEと衝突する）
        lineMapper.deletePhysicalByOrderId(order.getId());
        insertLines(order.getId(), request.getLines(), request.getSettlementMethod());
        return order;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteOrder(Long id) {
        // #1691: 状態確認と削除の間に「受注」が割り込まないよう行ロックの中で確かめる。
        SalesOrder order = id == null ? null : this.baseMapper.selectByIdForUpdate(id);
        if (order == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        assertAllowedOrder(id);
        if (!StatusConstants.ORDER_DRAFT.equals(order.getStatus())) {
            throw BusinessException.of(409, "error.order.deleteNotAllowed", order.getStatus());
        }
        lineMapper.deletePhysicalByOrderId(id);
        if (this.baseMapper.deleteById(id) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    @Override
    public boolean isCustomerPoDuplicate(Long customerId, String customerPoNo) {
        return isCustomerPoDuplicate(customerId, customerPoNo, null);
    }

    @Override
    public boolean isCustomerPoDuplicate(Long customerId, String customerPoNo, Long excludeOrderId) {
        // scope外顧客のPO存在をbooleanで漏らさない（R09-P2-06: IDOR防止）
        if (customerId != null) {
            dataScopeService.assertAllowedCustomer(customerId);
        }
        String po = normalizePo(customerPoNo);
        if (po == null) {
            return false;
        }
        LambdaQueryWrapper<SalesOrder> wrapper = new LambdaQueryWrapper<SalesOrder>()
                .eq(SalesOrder::getCustomerId, customerId)
                .eq(SalesOrder::getCustomerPoNo, po);
        if (excludeOrderId != null) {
            wrapper.ne(SalesOrder::getId, excludeOrderId);
        }
        return this.baseMapper.selectCount(wrapper) > 0;
    }

    // ===== 状態機械 =====

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SalesOrder changeStatus(Long id, String newStatus) {
        SalesOrder order = baseMapper.selectByIdForUpdate(id);
        if (order == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        assertAllowedOrder(id);
        Set<String> allowed = ALLOWED_STATUS_TRANSITIONS.getOrDefault(order.getStatus(), Set.of());
        if (newStatus == null || !allowed.contains(newStatus)) {
            throw BusinessException.of(409, "error.order.statusTransitionInvalid", order.getStatus(), newStatus);
        }
        if (StatusConstants.ORDER_CANCELLED.equals(newStatus)
                && StatusConstants.ORDER_CONTRACTED.equals(order.getStatus())) {
            // 契約化→取消は承認必須（design §5.3）。直接遷移は拒否し承認APIへ誘導する。
            throw BusinessException.of(400, "error.order.cancelRequiresApproval");
        }
        if (StatusConstants.ORDER_RECEIVED.equals(newStatus)) {
            // 注文確定時点で金額・支払条件snapshotを固定する（design §5.1）。
            // totalAmountSnapshot は税抜月額合計のまま（税込は注文請PDF・台帳側で算出。#826）。
            order.setTotalAmountSnapshot(calcTotal(order.getId()));
            // 請書日は受領確認で固定する（既存値があれば保持。#826）。
            if (order.getAcknowledgedDate() == null) {
                order.setAcknowledgedDate(LocalDate.now());
            }
            // 宛名snapshotを凍結する（contact優先、無ければ会社名+御中。#826）。
            if (order.getCustomerContactSnapshotJson() == null && order.getCustomerId() != null) {
                Customer customer = customerMapper.selectById(order.getCustomerId());
                if (customer != null) {
                    order.setCustomerContactSnapshotJson(toJson(resolveAddressee(order, customer)));
                }
            }
            // 発行者snapshotも同じ時点で凍結する（#823）。注文請PDFはこれを優先する。
            if (order.getIssuerSnapshotJson() == null && issuerProfileService != null) {
                Long legalEntityId = order.getLegalEntityId();
                if (legalEntityId == null && order.getCustomerId() != null) {
                    Customer customer = customerMapper.selectById(order.getCustomerId());
                    legalEntityId = customer != null ? customer.getLegalEntityId() : null;
                }
                com.ses.dto.form.IssuerSnapshot issuer =
                        issuerProfileService.resolve(legalEntityId, "SALES_ORDER");
                if (issuer != null) {
                    order.setIssuerSnapshotJson(issuerProfileService.toJson(issuer));
                }
            }
        }
        order.setStatus(newStatus);
        this.baseMapper.updateById(order);
        // R4.1: 注文請の公開（注文請提出）を顧客portal組織へ通知（失敗は業務を妨げない）
        if (StatusConstants.ORDER_ACK_SUBMITTED.equals(newStatus) && order.getCustomerId() != null) {
            com.ses.service.portal.PortalNotificationService notification =
                    portalNotificationServiceProvider != null ? portalNotificationServiceProvider.getIfAvailable() : null;
            if (notification != null) {
                try {
                    notification.notifyCustomerOrganization(order.getCustomerId(),
                            "DOCUMENT_PUBLISHED_SALES_ORDER",
                            "portal.notification.documentPublishedSalesOrder.subject",
                            "portal.notification.documentPublishedSalesOrder.body",
                            new Object[]{order.getOrderNo()}, "/portal/customer");
                } catch (RuntimeException e) {
                    log.warn("portal通知失敗: type=DOCUMENT_PUBLISHED_SALES_ORDER orderId={} error={}",
                            id, e.getMessage());
                }
            }
        }
        return order;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void applyCancellation(Long id) {
        SalesOrder order = baseMapper.selectByIdForUpdate(id);
        if (order == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (!StatusConstants.ORDER_CONTRACTED.equals(order.getStatus())
                && !StatusConstants.ORDER_RECEIVED.equals(order.getStatus())
                && !StatusConstants.ORDER_ACK_SUBMITTED.equals(order.getStatus())) {
            throw BusinessException.of(409, "error.order.statusTransitionInvalid",
                    order.getStatus(), StatusConstants.ORDER_CANCELLED);
        }
        order.setStatus(StatusConstants.ORDER_CANCELLED);
        this.baseMapper.updateById(order);
    }

    // ===== 採番 =====

    /** 番号の採番（#1854）。テストslice等で無い場合は登録済みの最大値の次を使う。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DocumentNumberSequence documentNumberSequence;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public String generateOrderNo(LocalDate baseDate) {
        String prefix = "O-" + baseDate.format(DateTimeFormatter.ofPattern("yyyyMM")) + "-";
        String maxNo = this.baseMapper.selectMaxOrderNo(prefix);
        long max = maxNo == null ? 0 : Long.parseLong(maxNo.substring(prefix.length()));
        // #1854: 同時の登録でも番号が重ならないよう、月ごとの採番の行から受け取る
        long next = documentNumberSequence == null ? max + 1
                : documentNumberSequence.next(DocumentNumberSequence.SALES_ORDER,
                        baseDate.format(DateTimeFormatter.ofPattern("yyyyMM")), max);
        return prefix + String.format("%04d", next);
    }

    // ===== 見積→注文→契約 =====

    @Override
    @Transactional(rollbackFor = Exception.class)
    public SalesOrder createDraftFromQuotation(Long quotationId) {
        // 同一見積の並行 create を直列化する（order_no 採番競合と二重 INSERT を防ぐ / S09-P1-01）。
        Quotation quotation = quotationMapper.selectByIdForUpdate(quotationId);
        if (quotation == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        dataScopeService.assertAllowedCustomer(quotation.getCustomerId());
        // 冪等: 同一見積から生成済みの注文があればそれを返す。
        SalesOrder existing = findByQuotationId(quotationId);
        if (existing != null) {
            return existing;
        }
        // #670: 見積→注文draft経路でも下書き・期限切れ等から新規生成しない
        // （生成済み注文がある場合は上の冪等返却が先に効く）。
        assertQuotationOrderable(quotation);
        // 見積明細（#825）があれば行ごとに注文明細を作る。明細が無い旧見積は親項目から1行。
        List<com.ses.entity.QuotationLine> quotationLines = loadQuotationLines(quotationId);
        if (quotationLines.isEmpty()) {
            if (quotation.getEngineerId() == null) {
                throw BusinessException.of(400, "error.order.quotationEngineerRequired");
            }
        } else {
            for (com.ses.entity.QuotationLine qLine : quotationLines) {
                if (qLine.getEngineerId() == null) {
                    throw BusinessException.of(400, "error.order.quotationEngineerRequired");
                }
            }
        }
        // 削除済み注文が uk_sales_order_quotation を塞いでいれば空ける（#632。見積行ロック内）。
        this.baseMapper.clearQuotationIdOfDeletedOrders(quotationId);
        SalesOrder order = new SalesOrder();
        order.setCustomerId(quotation.getCustomerId());
        order.setContactId(quotation.getContactId());
        order.setQuotationId(quotation.getId());
        order.setOrderDate(LocalDate.now());
        // 期間は見積の作業期間を引き継ぐ（無ければ従来どおり有効期限を開始日にする）。
        order.setStartDate(quotation.getWorkPeriodFrom() != null
                ? quotation.getWorkPeriodFrom() : quotation.getValidUntil());
        order.setEndDate(quotation.getWorkPeriodTo());
        order.setStatus(StatusConstants.ORDER_DRAFT);
        // 取引条件は見積から引き継ぎ、注文請書の単価・精算条件を見積と一致させる（#826）。
        order.setWorkLocation(quotation.getWorkLocation());
        order.setContractType(quotation.getContractType());
        order.setSettlementUnitMinutes(quotation.getSettlementUnitMinutes());
        order.setSettlementMethod(StringUtils.hasText(quotation.getSettlementMethod())
                ? quotation.getSettlementMethod() : "上下割");
        order.setPaymentTermsSnapshot(quotation.getPaymentTerms());
        try {
            insertWithNoRetry(order);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            // uk_sales_order_quotation 競合の最終防衛（ロック抜け時）: 先行txの勝者を返す。
            SalesOrder winner = findByQuotationId(quotationId);
            if (winner != null) {
                return winner;
            }
            throw e;
        }

        if (quotationLines.isEmpty()) {
            SalesOrderLine line = new SalesOrderLine();
            line.setOrderId(order.getId());
            line.setLineNo(1);
            line.setProjectId(quotation.getProjectId());
            line.setEngineerId(quotation.getEngineerId());
            line.setQuantity(1);
            line.setUnitPrice(quotation.getUnitPrice());
            line.setSettlementMin(quotation.getSettlementHoursMin());
            line.setSettlementMax(quotation.getSettlementHoursMax());
            line.setAmount(quotation.getUnitPrice());
            line.setWorkDescription(quotation.getTitle());
            line.setPeriodFrom(quotation.getWorkPeriodFrom());
            line.setPeriodTo(quotation.getWorkPeriodTo());
            com.ses.service.billing.SettlementMethod method =
                    com.ses.service.billing.SettlementMethod.parseOrUpDown(quotation.getSettlementMethod());
            line.setOverUnitPrice(com.ses.service.billing.SettlementCalculator.overUnitPriceYen(
                    quotation.getUnitPrice(), quotation.getSettlementHoursMin(),
                    quotation.getSettlementHoursMax(), method, null));
            line.setUnderUnitPrice(com.ses.service.billing.SettlementCalculator.underUnitPriceYen(
                    quotation.getUnitPrice(), quotation.getSettlementHoursMin(),
                    quotation.getSettlementHoursMax(), method, null));
            lineMapper.insert(line);
            return order;
        }
        int lineNo = 1;
        for (com.ses.entity.QuotationLine qLine : quotationLines) {
            SalesOrderLine line = new SalesOrderLine();
            line.setOrderId(order.getId());
            line.setLineNo(lineNo++);
            line.setProjectId(quotation.getProjectId());
            line.setEngineerId(qLine.getEngineerId());
            line.setQuantity(1);
            line.setUnitPrice(qLine.getUnitPrice());
            line.setSettlementMin(qLine.getSettlementMin());
            line.setSettlementMax(qLine.getSettlementMax());
            line.setAmount(qLine.getUnitPrice());
            line.setWorkDescription(qLine.getWorkDescription());
            line.setPeriodFrom(quotation.getWorkPeriodFrom());
            line.setPeriodTo(quotation.getWorkPeriodTo());
            // 超過・控除単価は見積行の保存値を引き継ぐ（無ければ精算方式で算出。#858）。
            com.ses.service.billing.SettlementMethod method =
                    com.ses.service.billing.SettlementMethod.parseOrUpDown(quotation.getSettlementMethod());
            line.setOverUnitPrice(qLine.getOverUnitPrice() != null ? qLine.getOverUnitPrice()
                    : com.ses.service.billing.SettlementCalculator.overUnitPriceYen(
                            qLine.getUnitPrice(), qLine.getSettlementMin(), qLine.getSettlementMax(),
                            method, null));
            line.setUnderUnitPrice(qLine.getUnderUnitPrice() != null ? qLine.getUnderUnitPrice()
                    : com.ses.service.billing.SettlementCalculator.underUnitPriceYen(
                            qLine.getUnitPrice(), qLine.getSettlementMin(), qLine.getSettlementMax(),
                            method, null));
            lineMapper.insert(line);
        }
        return order;
    }

    /** 見積明細の取得（#825/#826）。mapperが無い・取得失敗時は空（親項目fallback）。 */
    private List<com.ses.entity.QuotationLine> loadQuotationLines(Long quotationId) {
        if (quotationLineMapper == null || quotationId == null) {
            return List.of();
        }
        List<com.ses.entity.QuotationLine> lines = quotationLineMapper.selectByQuotationId(quotationId);
        return lines == null ? List.of() : lines;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public List<Contract> createContractDrafts(Long orderId) {
        SalesOrder order = require(orderId);
        assertAllowedOrder(orderId);
        if (!StatusConstants.ORDER_ACK_SUBMITTED.equals(order.getStatus())
                && !StatusConstants.ORDER_CONTRACTED.equals(order.getStatus())) {
            throw BusinessException.of(409, "error.order.contractNotAllowed", order.getStatus());
        }
        // 条件差分があれば承認済みでない限り契約化できない（R2.3）。
        List<SalesOrderDetailDto.DiffItem> diffs = computeDiffs(order);
        if (!diffs.isEmpty() && !hasApprovedConditionDiff(orderId)) {
            throw BusinessException.of(409, "error.order.conditionDiffApprovalRequired");
        }
        List<SalesOrderLine> lines = lineMapper.selectList(new LambdaQueryWrapper<SalesOrderLine>()
                .eq(SalesOrderLine::getOrderId, orderId)
                .orderByAsc(SalesOrderLine::getLineNo));
        List<Contract> contracts = new ArrayList<>();
        for (SalesOrderLine line : lines) {
            // 注文明細の案件が未設定の場合は生成元見積の案件を引き継ぐ
            // （t_contract.project_id はMySQLでNOT NULLのため、nullのままだと契約化が失敗する）
            if (line.getProjectId() == null && order.getQuotationId() != null) {
                Quotation quotation = quotationMapper.selectById(order.getQuotationId());
                if (quotation != null && quotation.getProjectId() != null) {
                    line.setProjectId(quotation.getProjectId());
                    lineMapper.updateById(line);
                }
            }
            Contract existing = contractMapper.selectByOrderLineForTenant(line.getId(),
                    com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
            if (existing != null) {
                contracts.add(existing); // 冪等: 1明細→1契約（order_line_id UNIQUE）
                continue;
            }
            contracts.add(contractService.createDraftFromSalesOrderLine(line, order));
        }
        boolean allDone = lines.stream().allMatch(l -> contractMapper.selectByOrderLineForTenant(l.getId(),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext()) != null);
        if (allDone && !StatusConstants.ORDER_CONTRACTED.equals(order.getStatus())) {
            changeStatus(orderId, StatusConstants.ORDER_CONTRACTED);
        }
        return contracts;
    }

    /** 注文条件と見積/契約の差分（R2.3）。承認対象判定にも使う。 */
    @Override
    public List<SalesOrderDetailDto.DiffItem> computeDiffs(SalesOrder order) {
        List<SalesOrderDetailDto.DiffItem> diffs = new ArrayList<>();
        Quotation quotation = order.getQuotationId() == null ? null
                : quotationMapper.selectById(order.getQuotationId());
        List<SalesOrderLine> lines = lineMapper.selectList(new LambdaQueryWrapper<SalesOrderLine>()
                .eq(SalesOrderLine::getOrderId, order.getId())
                .orderByAsc(SalesOrderLine::getLineNo));
        // 見積明細（#825）がある場合は要員が一致する見積行と比較する（同一要員が複数行なら順に消費）。
        // 一致する行が無い・明細が無い旧見積は親項目と比較する（従来互換）。
        List<com.ses.entity.QuotationLine> quotationLines = quotation == null
                ? List.of() : new ArrayList<>(loadQuotationLines(quotation.getId()));
        for (SalesOrderLine line : lines) {
            String engineerName = engineerName(line.getEngineerId());
            if (quotation != null) {
                com.ses.entity.QuotationLine matched = null;
                for (int i = 0; i < quotationLines.size(); i++) {
                    if (Objects.equals(quotationLines.get(i).getEngineerId(), line.getEngineerId())) {
                        matched = quotationLines.remove(i);
                        break;
                    }
                }
                addDiff(diffs, "unitPrice", "単価", engineerName,
                        matched != null ? matched.getUnitPrice() : quotation.getUnitPrice(),
                        line.getUnitPrice(), "QUOTATION");
                addDiff(diffs, "settlementMin", "精算下限", engineerName,
                        matched != null ? matched.getSettlementMin() : quotation.getSettlementHoursMin(),
                        line.getSettlementMin(), "QUOTATION");
                addDiff(diffs, "settlementMax", "精算上限", engineerName,
                        matched != null ? matched.getSettlementMax() : quotation.getSettlementHoursMax(),
                        line.getSettlementMax(), "QUOTATION");
            }
            Contract contract = contractMapper.selectByOrderLineForTenant(line.getId(),
                    com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
            if (contract != null) {
                addDiff(diffs, "unitPrice", "単価", engineerName,
                        contract.getSellingPrice(), line.getUnitPrice(), "CONTRACT");
                addDiff(diffs, "settlementMin", "精算下限", engineerName,
                        contract.getSettlementHoursMin(), line.getSettlementMin(), "CONTRACT");
                addDiff(diffs, "settlementMax", "精算上限", engineerName,
                        contract.getSettlementHoursMax(), line.getSettlementMax(), "CONTRACT");
            }
        }
        return diffs;
    }

    private boolean hasApprovedConditionDiff(Long orderId) {
        return approvalRequestMapper.selectCount(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<com.ses.entity.ApprovalRequest>()
                        .eq("tenant_id", com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext())
                        .eq("request_type", "order.conditionDiff")
                        .eq("target_type", "SALES_ORDER")
                        .eq("target_id", orderId)
                        .eq("status", "approved")) > 0;
    }

    // ===== 内部ヘルパー =====

    private void insertWithNoRetry(SalesOrder order) {
        final int maxAttempts = 3;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            order.setOrderNo(generateOrderNo(LocalDate.now()));
            try {
                this.baseMapper.insert(order);
                return;
            } catch (DuplicateKeyException e) {
                // 見積紐付け注文: order_no / quotation_id いずれの UNIQUE 競合でも採番再試行しない。
                // 先行tx未コミットだと findByQuotationId が空のまま3回尽きて numberGenerateFailed になるため、
                // 呼出元（createDraftFromQuotation）へ委譲して勝者行を返す（S09-P1-01）。
                if (order.getQuotationId() != null) {
                    throw e;
                }
                // 同時採番の衝突。次のループで最新の最大値から再採番する
                order.setId(null);
            }
        }
        throw BusinessException.of("error.order.numberGenerateFailed");
    }

    /**
     * 注文へ紐付ける見積の検証（#632 / #633）。見積行をロックして作成・更新を直列化し、
     * 見積の顧客と注文の顧客が一致すること、有効な別の注文が同じ見積を使っていないことを確かめる。
     * 論理削除済み注文だけが見積を保持している場合は、その紐付けを外して使い直せるようにする。
     */
    private void assertQuotationUsable(Long customerId, Long quotationId, Long excludeOrderId) {
        if (quotationId == null) {
            return;
        }
        Quotation quotation = quotationMapper.selectByIdForUpdate(quotationId);
        if (quotation == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        // scope外顧客の見積の存在・顧客を漏らさない。
        dataScopeService.assertAllowedCustomer(quotation.getCustomerId());
        if (!Objects.equals(customerId, quotation.getCustomerId())) {
            throw BusinessException.of(400, "error.order.quotationCustomerMismatch");
        }
        SalesOrder existing = findByQuotationId(quotationId);
        if (existing != null && !Objects.equals(existing.getId(), excludeOrderId)) {
            throw BusinessException.of(409, "error.order.quotationAlreadyUsed");
        }
        // #670: 新しく紐付ける見積は受注済み・有効期限内だけ。既に同じ見積を保持する
        // 注文の更新（見積を差し替えない編集）は、後から期限が過ぎても誤って止めない。
        if (existing == null || !Objects.equals(existing.getId(), excludeOrderId)) {
            assertQuotationOrderable(quotation);
        }
        if (existing == null) {
            this.baseMapper.clearQuotationIdOfDeletedOrders(quotationId);
        }
    }

    /**
     * 注文へ新しく紐付けられる見積か（#670）。見積の状態は下書き・提出済・受注・失注の
     * 4つで、注文の生成元になれるのは受注だけ（契約ドラフト生成の規則と揃える）。
     * 有効期限切れは #634（提出・受注の拒否）と同じく validUntil が今日より前で判定し、
     * 期限未設定（NULL）は期限なしとして通す。
     */
    private void assertQuotationOrderable(Quotation quotation) {
        if (!"受注".equals(quotation.getStatus())) {
            throw BusinessException.of(409, "error.order.quotationNotAccepted");
        }
        if (quotation.getValidUntil() != null && quotation.getValidUntil().isBefore(LocalDate.now())) {
            throw BusinessException.of(409, "error.order.quotationExpired");
        }
    }

    private SalesOrder findByQuotationId(Long quotationId) {
        if (quotationId == null) {
            return null;
        }
        return this.baseMapper.selectOne(new LambdaQueryWrapper<SalesOrder>()
                .eq(SalesOrder::getQuotationId, quotationId).last("LIMIT 1"));
    }

    private void insertLines(Long orderId, List<SalesOrderSaveRequest.Line> lines,
                             String settlementMethod) {
        com.ses.service.billing.SettlementMethod method =
                com.ses.service.billing.SettlementMethod.parseOrUpDown(settlementMethod);
        int lineNo = 1;
        for (SalesOrderSaveRequest.Line req : lines) {
            SalesOrderLine line = new SalesOrderLine();
            line.setOrderId(orderId);
            line.setLineNo(lineNo++);
            line.setProjectId(req.getProjectId());
            line.setEngineerId(req.getEngineerId());
            line.setQuantity(1);
            line.setUnitPrice(req.getUnitPrice());
            line.setSettlementMin(req.getSettlementMin());
            line.setSettlementMax(req.getSettlementMax());
            line.setAmount(req.getUnitPrice());
            line.setRemarks(trimToNull(req.getRemarks()));
            line.setWorkDescription(trimToNull(req.getWorkDescription()));
            line.setPeriodFrom(req.getPeriodFrom());
            line.setPeriodTo(req.getPeriodTo());
            // 超過・控除単価（#858）: 直接指定は手入力値をそのまま保存し、他方式は方式で算出する。
            if (method == com.ses.service.billing.SettlementMethod.DIRECT) {
                line.setOverUnitPrice(req.getOverUnitPrice());
                line.setUnderUnitPrice(req.getUnderUnitPrice());
            } else {
                line.setOverUnitPrice(com.ses.service.billing.SettlementCalculator.overUnitPriceYen(
                        req.getUnitPrice(), req.getSettlementMin(), req.getSettlementMax(),
                        method, null));
                line.setUnderUnitPrice(com.ses.service.billing.SettlementCalculator.underUnitPriceYen(
                        req.getUnitPrice(), req.getSettlementMin(), req.getSettlementMax(),
                        method, null));
            }
            lineMapper.insert(line);
        }
    }

    private BigDecimal calcTotal(Long orderId) {
        List<SalesOrderLine> lines = lineMapper.selectList(new LambdaQueryWrapper<SalesOrderLine>()
                .eq(SalesOrderLine::getOrderId, orderId));
        BigDecimal total = BigDecimal.ZERO;
        for (SalesOrderLine line : lines) {
            BigDecimal amount = line.getAmount() != null ? line.getAmount() : BigDecimal.ZERO;
            total = total.add(amount);
        }
        return total;
    }

    private List<Long> scopedCustomerIds() {
        if (!dataScopeService.isScoped()) {
            return null; // 全件（SQL側で条件を付けない）
        }
        Set<Long> ids = dataScopeService.allowedCustomerIds();
        return ids == null ? List.of() : new ArrayList<>(ids);
    }

    private void validateRequest(SalesOrderSaveRequest request) {
        if (request.getLegalEntityId() == null) {
            throw BusinessException.of(400, "error.order.legalEntityRequired");
        }
        java.time.LocalDate legalEntityAsOf = request.getOrderDate() != null
                ? request.getOrderDate() : java.time.LocalDate.now();
        boolean visibleLegalEntity = organizationScopeService
                .listVisibleOrganizations(request.getLegalEntityId(), legalEntityAsOf)
                .stream()
                .anyMatch(unit -> Objects.equals(request.getLegalEntityId(), unit.getLegalEntityId()));
        if (!visibleLegalEntity) {
            throw BusinessException.of(400, "error.order.legalEntityNotFound");
        }
        if (request.getOrderDate() == null) {
            throw BusinessException.of("error.order.orderDateRequired");
        }
        if (request.getLines() == null || request.getLines().isEmpty()) {
            throw BusinessException.of("error.order.lineRequired");
        }
        for (SalesOrderSaveRequest.Line line : request.getLines()) {
            if (line.getEngineerId() == null) {
                throw BusinessException.of("error.order.engineerRequired");
            }
            if (line.getUnitPrice() == null) {
                throw BusinessException.of("error.order.unitPriceRequired");
            }
            if (line.getSettlementMin() != null && line.getSettlementMax() != null
                    && line.getSettlementMin().compareTo(line.getSettlementMax()) > 0) {
                throw BusinessException.of("error.order.settlementRangeInvalid");
            }
            if (line.getPeriodFrom() != null && line.getPeriodTo() != null
                    && line.getPeriodTo().isBefore(line.getPeriodFrom())) {
                throw BusinessException.of("error.order.linePeriodInvalid");
            }
        }
        if (request.getEndDate() != null && request.getStartDate() != null
                && request.getEndDate().isBefore(request.getStartDate())) {
            throw BusinessException.of("error.order.dateRangeInvalid");
        }
        // ===== #826 取引条件の検証（customerPoDate は任意で検証なし） =====
        if (request.getSettlementUnitMinutes() != null
                && (request.getSettlementUnitMinutes() < 1
                        || request.getSettlementUnitMinutes() > 1440)) {
            throw BusinessException.of("error.order.settlementUnitMinutesInvalid");
        }
        // 精算方式（#858 項目2）: 上下割・中間割・直接指定。未設定は上下割、未知値は400。
        // 更新で未送信の場合は呼出元が既存方式を補完済みのため、ここでは常に正規化する。
        com.ses.service.billing.SettlementMethod method =
                com.ses.service.billing.SettlementMethod.parse(request.getSettlementMethod());
        if (method == null) {
            throw BusinessException.of("error.order.settlementMethodInvalid");
        }
        request.setSettlementMethod(method.value());
        for (SalesOrderSaveRequest.Line line : request.getLines()) {
            if (method == com.ses.service.billing.SettlementMethod.DIRECT) {
                if (!com.ses.service.billing.SettlementCalculator
                            .isValidDirectUnitPrice(line.getOverUnitPrice())
                        || !com.ses.service.billing.SettlementCalculator
                            .isValidDirectUnitPrice(line.getUnderUnitPrice())) {
                    throw BusinessException.of("error.order.directUnitPriceRequired");
                }
            }
            // 直接指定以外は送られた超過・控除単価を検証せず無視する（insertLines が方式で算出し直す。
            // 単価0円明細の算出結果0を再保存で送り返しても拒否しない）。
        }
    }


    // ===== 文書（原本受領・注文請PDF・download） =====

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.entity.SalesOrder uploadSourceDocument(Long orderId, org.springframework.web.multipart.MultipartFile file) {
        SalesOrder order = require(orderId);
        assertAllowedOrder(orderId);
        if (order.getSourceDocumentId() != null) {
            throw BusinessException.of(409, "error.order.sourceDocumentAlreadyRegistered");
        }
        if (file == null || file.isEmpty()) {
            throw BusinessException.of(400, "error.order.sourceDocumentRequired");
        }
        if (file.getSize() > 10L * 1024 * 1024) {
            throw BusinessException.of(400, "error.order.sourceDocumentTooLarge");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (java.io.IOException e) {
            throw BusinessException.of(400, "error.order.sourceDocumentReadFailed");
        }
        // 同一原本hashの二重登録は拒否（R2.4）。警告と拒否を混同しない。
        String sha256 = com.ses.service.impl.DocumentServiceImpl.computeSha256(bytes);
        Long existing = documentMapper.findDocumentIdBySha256AndType(
                DEFAULT_TENANT_ID, sha256, "ORDER_RECEIVED");
        if (existing != null) {
            throw BusinessException.of(409, "error.order.duplicateSourceDocument");
        }
        com.ses.entity.Customer customer = customerMapper.selectById(order.getCustomerId());
        com.ses.dto.document.DocumentRegisterRequest req =
                com.ses.dto.document.DocumentRegisterRequest.builder()
                        .documentType("ORDER_RECEIVED")
                        .title("注文書（受領）: " + order.getOrderNo())
                        .documentNo(order.getOrderNo())
                        .counterpartyType("CUSTOMER")
                        .counterpartyId(order.getCustomerId())
                        .counterpartyNameSnapshot(customer == null ? null : customer.getCompanyName())
                        .transactionDate(order.getOrderDate())
                        .amount(order.getTotalAmountSnapshot())
                        .direction("INCOMING")
                        .originalName(file.getOriginalFilename())
                        .contentType(file.getContentType())
                        .sourceType("RECEIVED")
                        .businessKey("ORDER_RECEIVED:" + order.getId())
                        .versionDiscriminator("1")
                        .targetType("SALES_ORDER")
                        .targetId(order.getId())
                        .build();
        com.ses.entity.Document doc;
        try (java.io.InputStream is = new java.io.ByteArrayInputStream(bytes)) {
            doc = documentService.registerReceived(req, is);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw BusinessException.of(409, "error.order.duplicateSourceDocument");
        } catch (java.io.IOException e) {
            throw BusinessException.of(500, "error.order.sourceDocumentSaveFailed");
        }
        documentService.confirm(doc.getId());
        // 部分更新はカラムを明示したUpdateWrapperで行う（@TableField(ALWAYS)混在のnull上書き防止）
        this.update(new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<SalesOrder>()
                .eq("id", orderId)
                .set("source_document_id", doc.getId()));
        return require(orderId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public byte[] generateAcknowledgementPdf(Long orderId, java.util.Locale locale) {
        SalesOrder order = require(orderId);
        assertAllowedOrder(orderId);
        if (!Set.of(
                StatusConstants.ORDER_RECEIVED,
                StatusConstants.ORDER_ACK_SUBMITTED,
                StatusConstants.ORDER_CONTRACTED,
                StatusConstants.ORDER_COMPLETED).contains(order.getStatus())) {
            throw BusinessException.of(409, "error.order.ackNotAllowed", order.getStatus());
        }
        // 初回発行後は動的再生成せず、archive正本を返す。
        if (!StatusConstants.ORDER_RECEIVED.equals(order.getStatus())) {
            // 進行済みなのに正本が無いのはデータ不整合のため fail-closed（500）とする。
            // 未発行のダウンロード（409）とは区別する（#758）。
            if (order.getAcknowledgementDocumentId() == null) {
                throw BusinessException.of(500, "error.order.acknowledgementArchiveFailed");
            }
            // 発行済みへの再送（古い表示の別タブ・再クリック）は冪等に正本を
            // 返すだけで、交付として数えない。画面は生成応答のPDFを保存しない
            // ため、計数すると誰も受け取っていない1回目が消費され、最初の
            // 「注文請DL」に再発行印が付く（PR #961 4回目review 低任意）。
            // 交付の計数は downloadAcknowledgementPdf 経路だけが行う。
            try (java.io.InputStream archived =
                         documentService.download(order.getAcknowledgementDocumentId(), null)) {
                return archived.readAllBytes();
            } catch (java.io.IOException e) {
                throw BusinessException.of(500, "error.order.acknowledgementArchiveFailed");
            }
        }
        // 登録はNOT_SUPPORTEDで別途commitされるため、外側txのREPEATABLE READ snapshotから
        // 引き直すと初回発行時に見えず500になる（#239）。登録結果のdocumentIdを直接使う。
        com.ses.service.SalesOrderPdfService.GeneratedPdf generated =
                salesOrderPdfService.generate(order, locale);
        if (generated == null || generated.documentId() == null) {
            throw BusinessException.of(500, "error.order.acknowledgementArchiveFailed");
        }
        this.update(new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<SalesOrder>()
                .eq("id", orderId)
                .set("acknowledgement_document_id", generated.documentId()));
        // archive登録・関連付け成功後だけ、注文請提出へ状態CAS遷移する。
        changeStatus(orderId, StatusConstants.ORDER_ACK_SUBMITTED);
        return generated.pdf();
    }

    @Override
    public java.io.InputStream downloadAcknowledgementPdf(Long orderId) {
        return downloadAcknowledgementPdf(orderId, java.util.Locale.JAPANESE);
    }

    /**
     * 台帳正本の写しを返す。生成では数えないため最初の交付が1回目
     * （印なし）、2回目以降は写しに「再発行（初回発行日）」を重ねる
     * （正本は変えない。#858項目4、PR #961 再review 中2）。
     */
    @Override
    public java.io.InputStream downloadAcknowledgementPdf(Long orderId, java.util.Locale locale) {
        SalesOrder order = require(orderId);
        assertAllowedOrder(orderId);
        if (order.getAcknowledgementDocumentId() == null) {
            // 未発行はサーバー障害ではなく現在の状態ではダウンロードできない業務エラー（#758）。
            throw BusinessException.of(409, "error.order.acknowledgementNotIssued");
        }
        byte[] pdf;
        try (java.io.InputStream archived =
                     documentService.download(order.getAcknowledgementDocumentId(), null)) {
            pdf = archived.readAllBytes();
        } catch (java.io.IOException e) {
            throw BusinessException.of(500, "error.order.acknowledgementArchiveFailed");
        }
        FormIssueHistoryService history = formIssueHistoryProvider == null ? null
                : formIssueHistoryProvider.getIfAvailable();
        if (history == null || pdfFontUtils == null) {
            return new java.io.ByteArrayInputStream(pdf);
        }
        // 履歴が無い旧請書はこの出力が初回記録になるため、snapshotには現在値を渡す
        Customer customer = order.getCustomerId() == null ? null
                : customerMapper.selectById(order.getCustomerId());
        String staffName = null;
        if (issuerProfileService != null && order.getIssuerSnapshotJson() != null) {
            com.ses.dto.form.IssuerSnapshot issuer =
                    issuerProfileService.fromJson(order.getIssuerSnapshotJson());
            staffName = issuer == null ? null : issuer.staffName();
        }
        FormIssueHistoryService.IssueState state = history.recordIssue(order.getTenantId(),
                FormIssueHistoryService.SALES_ORDER, orderId, staffName,
                customer == null ? null : customer.getBasicContractName(),
                customer == null ? null : customer.getBasicContractDate());
        if (!state.reissue()) {
            return new java.io.ByteArrayInputStream(pdf);
        }
        try {
            return new java.io.ByteArrayInputStream(com.ses.common.form.FormLayout.stampReissue(
                    pdf, state.reissueDate(),
                    locale == null ? java.util.Locale.JAPANESE : locale,
                    pdfFontUtils.resolveCjkFont(locale)));
        } catch (Exception e) {
            history.compensate(order.getTenantId(), FormIssueHistoryService.SALES_ORDER, orderId);
            throw BusinessException.of(500, "error.order.acknowledgementArchiveFailed");
        }
    }

    @Override
    public void assertDocumentLinkedToOrder(Long orderId, Long documentId) {
        SalesOrder order = require(orderId);
        assertAllowedOrder(orderId);
        if (!Objects.equals(order.getSourceDocumentId(), documentId)
                && !Objects.equals(order.getAcknowledgementDocumentId(), documentId)) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
    }

    /**
     * 注文の原本/注文請文書をscopeチェック付きで開く。
     *
     * <p>注文請書は台帳正本をそのまま返さず、計数＋再発行印判定の
     * {@link #downloadAcknowledgementPdf(Long, java.util.Locale)} を通す
     * （PR #961 再review 中2）。画面の「注文請DL」を専用経路へ配線する
     * だけではこの汎用経路の直呼びが無計数のまま残るため、サーバ側でも
     * 統一する。原本（受領注文書）は交付帳票ではないため数えない。
     * 権限（file.download）・注文scopeは両経路とも同じ。</p>
     */
    public java.io.InputStream downloadDocument(Long orderId, Long documentId) {
        assertDocumentLinkedToOrder(orderId, documentId);
        SalesOrder order = require(orderId);
        if (Objects.equals(order.getAcknowledgementDocumentId(), documentId)) {
            return downloadAcknowledgementPdf(orderId,
                    org.springframework.context.i18n.LocaleContextHolder.getLocale());
        }
        return documentService.download(documentId, null);
    }

    private SalesOrder require(Long id) {
        SalesOrder order = id == null ? null : this.baseMapper.selectById(id);
        if (order == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return order;
    }

    @Override
    public String normalizePo(String po) {
        return trimToNull(po);
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    /** 宛名snapshotの組み立て（#826。contact優先、無ければ会社名のみ＝御中）。 */
    private com.ses.dto.form.AddresseeSnapshot resolveAddressee(SalesOrder order, Customer customer) {
        if (order.getContactId() != null) {
            com.ses.entity.CustomerContact contact = customerContactMapper.selectById(order.getContactId());
            if (contact != null && order.getCustomerId() != null
                    && order.getCustomerId().equals(contact.getCustomerId())
                    && StringUtils.hasText(contact.getName())) {
                return new com.ses.dto.form.AddresseeSnapshot(customer.getCompanyName(),
                        contact.getDepartment(), contact.getName(), null, customer.getAddress());
            }
        }
        return new com.ses.dto.form.AddresseeSnapshot(customer.getCompanyName(),
                null, null, null, customer.getAddress());
    }

    private static String toJson(Object value) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("snapshotのJSON化に失敗しました", e);
        }
    }

    private void addDiff(List<SalesOrderDetailDto.DiffItem> diffs, String field, String label,
                         String engineerName, BigDecimal before, BigDecimal after, String target) {
        // BigDecimalはscale違い(600000.00 vs 600000)でも金額として等しいためcompareToで比較する
        if (!amountEquals(before, after)) {
            SalesOrderDetailDto.DiffItem item = new SalesOrderDetailDto.DiffItem();
            item.setField(field);
            item.setLabel(label + "（" + engineerName + "）");
            item.setBefore(before == null ? "未設定" : before.toPlainString());
            item.setAfter(after == null ? "未設定" : after.toPlainString());
            item.setTarget(target);
            diffs.add(item);
        }
    }

    private String engineerName(Long engineerId) {
        com.ses.entity.Engineer engineer = engineerId == null ? null : engineerMapper.selectById(engineerId);
        return engineer == null ? String.valueOf(engineerId) : engineer.getFullName();
    }

    private static boolean amountEquals(BigDecimal a, BigDecimal b) {
        if (a == null && b == null) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return a.compareTo(b) == 0;
    }
}
