package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.form.FormFormats;
import com.ses.dto.bporder.BpOrderDto;
import com.ses.dto.bporder.BpOrderIssueRequest;
import com.ses.dto.bporder.BpOrderSnapshot;
import com.ses.dto.compliance.ProcurementComplianceFinding;
import com.ses.dto.document.DocumentRegisterRequest;
import com.ses.dto.form.IssuerSnapshot;
import com.ses.entity.BpCompany;
import com.ses.entity.BpOrder;
import com.ses.entity.BpTerms;
import com.ses.entity.Contract;
import com.ses.entity.Document;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerBpAffiliation;
import com.ses.mapper.BpCompanyMapper;
import com.ses.mapper.BpOrderMapper;
import com.ses.mapper.BpOrderNumberSequenceMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.BpComplianceService;
import com.ses.service.BpOrderService;
import com.ses.service.BpPaymentDueDateResolver;
import com.ses.service.BpTermsResolver;
import com.ses.service.DocumentService;
import com.ses.service.EngineerBpAffiliationService;
import com.ses.service.IssuerProfileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * BP注文書の発行・交付・受領（#827）。
 *
 * <p>初版の宛先BPは要員の有効所属（判定日は契約開始日と今日の遅い方、契約側の
 * コンプライアンス検査と同じ方式）から解決し、補充版は初版の宛先を引き継ぐ
 * （所属変更後に引き直さない）。検査の受領日は契約開始月の月末
 * （作業月末）で、60日判定もその日を起算にする。台帳登録に失敗したら発行自体を
 * 500で失敗させる（握り潰さない）。顧客名・売単価・粗利は snapshot/PDF/DTO の
 * どこにも入れない（契約の remarks も内部メモの可能性があるため写さない）。</p>
 *
 * <p>注文番号は発行法人×注文日の年の連番（#858 項目6。補充版は同番号）。
 * 台帳登録は業務transactionの外で独立にcommitされるため、登録後の確定失敗や
 * 後続処理の失敗では、業務transactionのrollback完了後に台帳文書を補償取消し、
 * 孤児文書を残さない（#858 項目12）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BpOrderServiceImpl implements BpOrderService {

    static final String STATUS_ISSUED = "ISSUED";
    static final String STATUS_SUPERSEDED = "SUPERSEDED";
    static final String DELIVERY_PORTAL = "PORTAL";
    static final String DELIVERY_DOWNLOAD = "DOWNLOAD";

    /** 未定事項があっても発行できない検査ERROR。 */
    private static final Set<String> NON_UNDECIDABLE_CODES = Set.of(
            "EXCEEDS_MAX_PAYMENT_DAYS",
            "FEE_BEARER_PAYEE_WARNING",
            "INVALID_BP_COMPANY",
            "MISSING_CONTRACT");

    private static final long ACK_FILE_MAX_BYTES = 10L * 1024 * 1024;

    /**
     * 未定事項に指定できる項目（画面の選択肢 BP_ORDER_UNDECIDED_FIELDS と同範囲。
     * 表示名は messages の bpOrder.undecided.field.*）。
     */
    private static final Set<String> UNDECIDED_FIELDS = Set.of(
            "contractDate", "period", "jobDescription", "workLocation",
            "inspectionDueDate", "paymentMethod", "costPrice",
            "paymentDay", "terms", "paymentDueDate");

    private final BpOrderMapper bpOrderMapper;
    private final BpOrderNumberSequenceMapper bpOrderNumberSequenceMapper;
    private final ContractMapper contractMapper;
    private final BpCompanyMapper bpCompanyMapper;
    private final EngineerMapper engineerMapper;
    private final EngineerBpAffiliationService engineerBpAffiliationService;
    private final BpComplianceService bpComplianceService;
    private final BpTermsResolver bpTermsResolver;
    private final IssuerProfileService issuerProfileService;
    private final DocumentService documentService;
    private final BpOrderPdfServiceImpl bpOrderPdfService;
    private final ObjectMapper objectMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<FormIssueHistoryService>
            formIssueHistoryProvider;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.common.util.PdfFontUtils pdfFontUtils;
    /** BPポータルへの注文書発行通知（#1203。未配線sliceではnull）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.portal.PortalNotificationService>
            portalNotificationServiceProvider;

    // ---------------------------------------------------------------- 発行

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpOrderDto issue(Long contractId, BpOrderIssueRequest request) {
        BpOrderIssueRequest req = request == null ? new BpOrderIssueRequest() : request;
        Contract contract = contractId == null ? null : contractMapper.selectById(contractId);
        if (contract == null) {
            throw BusinessException.of(404, "error.bpOrder.contractNotFound");
        }
        // 補充版の宛先BPは初版から引き継ぐ。要員の現在所属で引き直すと、所属変更後の
        // 補充版が初版と別BP宛てになり、同一注文書の補充として成立しない。
        List<BpOrder> existing = selectByContract(contractId);
        Long bpCompanyId = existing.isEmpty()
                ? resolveBpCompanyId(contract)
                : existing.get(existing.size() - 1).getBpCompanyId();
        // 取引停止中のBP会社へ注文書を発行しない（#1142）。補充版も含め、
        // 宛先会社が停止中なら発行自体を止める（既存版はそのまま残る）。
        BpCompany destination = bpCompanyMapper.selectById(bpCompanyId);
        if (destination != null && "SUSPENDED".equalsIgnoreCase(destination.getStatus())) {
            throw BusinessException.of(400, "error.bpOrder.bpCompanySuspended");
        }
        String deliveryMethod = resolveDeliveryMethod(req.getDeliveryMethod());
        LocalDate orderDate = req.getOrderDate() != null ? req.getOrderDate()
                : contract.getContractDate() != null ? contract.getContractDate() : LocalDate.now();

        // 検査: 受領日=契約開始月の月末（作業月末）。開始日が無い場合は注文月の月末で代用し、
        // MISSING_SERVICE_PERIOD 自体は未定事項で補える側に倒す。
        LocalDate receiptDate = contract.getStartDate() != null
                ? YearMonth.from(contract.getStartDate()).atEndOfMonth()
                : YearMonth.from(orderDate).atEndOfMonth();
        BpTerms terms = bpTermsResolver.resolveTermsAsOf(bpCompanyId, receiptDate);
        List<BpOrderIssueRequest.UndecidedItem> undecidedItems =
                validateUndecidedItems(req.getUndecidedItems(), contract, terms, YearMonth.from(receiptDate));
        List<ProcurementComplianceFinding> findings =
                bpComplianceService.evaluateContractCompliance(bpCompanyId, contract, receiptDate);
        List<String> warnings = assertIssuable(findings, undecidedItems);

        BpCompany bpCompany = bpCompanyMapper.selectById(bpCompanyId);
        if (bpCompany == null) {
            // 検査の INVALID_BP_COMPANY で通常はここへ来ない（並行削除への備え）。
            throw BusinessException.of(400, "error.bpOrder.complianceBlocked", "INVALID_BP_COMPANY");
        }
        IssuerSnapshot issuer = issuerProfileService.resolve(contract.getLegalEntityId(), "BP_ORDER");

        int versionNo = existing.isEmpty() ? 1 : existing.get(0).getVersionNo() + 1;
        // 注文番号（#858 項目6）: 初版は発行法人×注文日の年の連番で採番し、
        // 補充版は初版の番号を引き継ぐ（追補で番号を変えない）。
        String tenantId = tenantIdOf(contract);
        String orderNo = existing.isEmpty()
                ? allocateOrderNo(tenantId, contract.getLegalEntityId(), orderDate.getYear())
                : existing.get(0).getOrderNo();

        BpOrder order = new BpOrder();
        order.setTenantId(tenantId);
        order.setLegalEntityId(contract.getLegalEntityId());
        order.setContractId(contractId);
        order.setBpCompanyId(bpCompanyId);
        order.setOrderNo(orderNo);
        order.setVersionNo(versionNo);
        order.setOrderDate(orderDate);
        order.setStatus(STATUS_ISSUED);
        // snapshot は台帳登録前に組み立てるが、行自体は同一transaction内で後から埋める。
        order.setContentSnapshotJson("{}");
        order.setUndecidedItemsJson(undecidedItems.isEmpty() ? null : toJson(undecidedItems));
        order.setDeliveryMethod(deliveryMethod);
        order.setDeliveredAt(DELIVERY_PORTAL.equals(deliveryMethod) ? LocalDateTime.now() : null);
        try {
            bpOrderMapper.insert(order);
        } catch (DuplicateKeyException e) {
            throw BusinessException.of(409, "error.bpOrder.versionConflict");
        }

        BpOrderSnapshot snapshot = buildSnapshot(orderNo, versionNo, orderDate, contract, bpCompany,
                terms, req, undecidedItems, issuer);
        String snapshotJson = toJson(snapshot);
        byte[] pdf = bpOrderPdfService.generate(snapshot);
        Long documentId = registerOrderDocument(order, bpCompany, contract, pdf);
        try {
            order.setContentSnapshotJson(snapshotJson);
            order.setDocumentId(documentId);
            bpOrderMapper.updateById(order);
            // 発行操作はDTOだけを返しPDFを渡さないため、ここでは担当者名の
            // snapshotだけを固定して数えない。最初の交付（ダウンロード）を
            // 1回目とし、初回から再発行印が付かないようにする（PR #961 高2）。
            FormIssueHistoryService history = formIssueHistoryProvider == null ? null
                    : formIssueHistoryProvider.getIfAvailable();
            if (history != null) {
                history.captureSnapshot(order.getTenantId(), FormIssueHistoryService.BP_ORDER,
                        order.getId(),
                        snapshot.issuer() == null ? null : snapshot.issuer().staffName(),
                        null, null);
            }

            // 旧版を置き換える（最新版だけが ISSUED）。
            if (!existing.isEmpty()) {
                bpOrderMapper.update(null, new UpdateWrapper<BpOrder>()
                        .eq("contract_id", contractId)
                        .lt("version_no", versionNo)
                        .eq("status", STATUS_ISSUED)
                        .set("status", STATUS_SUPERSEDED));
            }
        } catch (RuntimeException e) {
            // 台帳登録は独立commit済み。後続が失敗して発行がrollbackするなら
            // 台帳文書も補償取消し、孤児文書を残さない（#858 項目12）。
            compensateCancelDocument(documentId);
            throw e;
        }
        // #1203: 注文書の発行・差し替え（補充版）をBPポータル組織へ通知する（失敗は発行を妨げない）。
        // ポータル組織が無いBP会社では通知側が何もしない。
        com.ses.service.portal.PortalNotificationService notification =
                portalNotificationServiceProvider != null ? portalNotificationServiceProvider.getIfAvailable() : null;
        if (notification != null && bpCompanyId != null) {
            try {
                notification.notifyBpOrganization(bpCompanyId, "BP_ORDER_ISSUED",
                        "portal.notification.bpOrderIssued.subject",
                        "portal.notification.bpOrderIssued.body",
                        new Object[]{orderNo, versionNo}, "/portal/bp");
            } catch (RuntimeException e) {
                log.warn("portal通知失敗: type=BP_ORDER_ISSUED bpCompanyId={} errorType={}",
                        bpCompanyId, com.ses.common.util.LogRedaction.exceptionType(e));
            }
        }
        return toDto(order, snapshot, warnings);
    }

    /**
     * 注文番号を発行法人×年の連番で採番する（#858 項目6）。
     *
     * <p>連番行の増分は発行transactionの中で行うため、同じ法人×年の並行発行は
     * 行ロックで直列化され、発行失敗でrollbackすれば連番も戻る（欠番なし）。
     * 採番前に既存注文書番号の最大末尾へ連番行を追随させるので、旧全体id採番の
     * 行が残る法人×年でも既存番号から継続し、衝突しない（既存番号は変更しない）。
     * 既存が無い法人×年は {@code PO-{年}-0001} から始まる。法人未設定
     * （legal_entity_id NULL）は0として1つの連番にまとめる。</p>
     */
    private String allocateOrderNo(String tenantId, Long legalEntityId, int orderYear) {
        long legalEntityKey = legalEntityId == null ? 0L : legalEntityId;
        String prefix = "PO-" + orderYear + "-";
        long existingMaximum = 0L;
        List<String> existingOrderNos = bpOrderNumberSequenceMapper
                .selectExistingOrderNos(tenantId, legalEntityKey, prefix);
        if (existingOrderNos != null) {
            for (String existingOrderNo : existingOrderNos) {
                if (existingOrderNo == null || !existingOrderNo.startsWith(prefix)) {
                    continue;
                }
                String suffix = existingOrderNo.substring(prefix.length());
                // 採番が振る形（数字だけ）の末尾だけを数える。手入力等の形違いは
                // 採番の番号と一致しないため、数えなくても衝突しない。
                if (suffix.matches("[0-9]{1,15}")) {
                    existingMaximum = Math.max(existingMaximum, Long.parseLong(suffix));
                }
            }
        }
        bpOrderNumberSequenceMapper.ensureRow(tenantId, legalEntityKey, orderYear, existingMaximum);
        if (bpOrderNumberSequenceMapper.increment(tenantId, legalEntityKey, orderYear) != 1) {
            throw BusinessException.of(500, "error.bpOrder.numberingFailed");
        }
        Long lastNumber = bpOrderNumberSequenceMapper
                .selectLastNumber(tenantId, legalEntityKey, orderYear);
        if (lastNumber == null || lastNumber <= existingMaximum) {
            throw BusinessException.of(500, "error.bpOrder.numberingFailed");
        }
        return prefix + String.format(Locale.ROOT, "%04d", lastNumber);
    }

    /** 宛先BP: 要員の有効所属（判定日は契約開始日と今日の遅い方）。無ければ400。 */
    private Long resolveBpCompanyId(Contract contract) {
        if (contract.getEngineerId() == null) {
            throw BusinessException.of(400, "error.bpOrder.noBpAffiliation", "-");
        }
        LocalDate today = LocalDate.now();
        LocalDate asOf = contract.getStartDate() != null && contract.getStartDate().isAfter(today)
                ? contract.getStartDate() : today;
        EngineerBpAffiliation affiliation =
                engineerBpAffiliationService.getActiveAffiliationAsOf(contract.getEngineerId(), asOf);
        if (affiliation == null || affiliation.getBpCompanyId() == null) {
            Engineer engineer = engineerMapper.selectById(contract.getEngineerId());
            String engineerName = engineer == null ? "-" : engineer.getFullName();
            // 所属はあるが判定日を覆っていない場合は期間確認を案内する（#1659 横掃）。
            java.util.List<EngineerBpAffiliation> history =
                    engineerBpAffiliationService.getAffiliationHistory(contract.getEngineerId());
            if (history != null && !history.isEmpty()) {
                throw BusinessException.of(400, "error.bpOrder.noBpAffiliationAsOf",
                        engineerName, asOf.toString());
            }
            throw BusinessException.of(400, "error.bpOrder.noBpAffiliation", engineerName);
        }
        return affiliation.getBpCompanyId();
    }

    private String resolveDeliveryMethod(String deliveryMethod) {
        if (!StringUtils.hasText(deliveryMethod)) {
            return DELIVERY_PORTAL;
        }
        String normalized = deliveryMethod.trim().toUpperCase(Locale.ROOT);
        if (!DELIVERY_PORTAL.equals(normalized) && !DELIVERY_DOWNLOAD.equals(normalized)) {
            throw BusinessException.of(400, "error.bpOrder.invalidDeliveryMethod");
        }
        return normalized;
    }

    /**
     * 未定事項の検証。項目は画面の選択肢と同じ許可リスト内のみ、重複不可、
     * 既に値が決まっている項目を未定とはできない（書面の値と未定明示の矛盾防止）。
     * 違反はすべて400。
     */
    private List<BpOrderIssueRequest.UndecidedItem> validateUndecidedItems(
            List<BpOrderIssueRequest.UndecidedItem> items, Contract contract, BpTerms terms,
            YearMonth workMonth) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        Set<String> seen = new HashSet<>();
        for (BpOrderIssueRequest.UndecidedItem item : items) {
            if (item == null || !StringUtils.hasText(item.getField())
                    || !StringUtils.hasText(item.getReason()) || item.getDecideBy() == null) {
                throw BusinessException.of(400, "error.bpOrder.undecidedInvalid");
            }
            String field = item.getField().trim();
            if (!UNDECIDED_FIELDS.contains(field) || !seen.add(field)
                    || hasDecidedValue(field, contract, terms, workMonth)) {
                throw BusinessException.of(400, "error.bpOrder.undecidedInvalid");
            }
            item.setField(field);
        }
        return items;
    }

    /** その項目に既に決まった値があるか（未定事項として指定できない状態か）。 */
    private boolean hasDecidedValue(String field, Contract contract, BpTerms terms, YearMonth workMonth) {
        return switch (field) {
            case "contractDate" -> contract.getContractDate() != null;
            // 開始・終了のどちらかが欠けていれば期間は未定として指定できる。
            case "period" -> contract.getStartDate() != null && contract.getEndDate() != null;
            case "jobDescription" -> StringUtils.hasText(contract.getJobDescription());
            case "workLocation" -> StringUtils.hasText(contract.getWorkLocation());
            case "inspectionDueDate" -> contract.getInspectionDueDate() != null;
            // 印字は契約→取引条件の順で解決するため、どちらかにあれば決まっている。
            case "paymentMethod" -> StringUtils.hasText(contract.getPaymentMethod())
                    || (terms != null && StringUtils.hasText(terms.getPaymentMethod()));
            case "costPrice" -> contract.getCostPrice() != null
                    && contract.getCostPrice().compareTo(BigDecimal.ZERO) > 0;
            case "paymentDay" -> BpPaymentDueDateResolver.hasValidPaymentDay(terms);
            case "terms" -> terms != null;
            // 検査・印字と同じ単一経路で期日が解決できれば決まっている。
            case "paymentDueDate" -> BpPaymentDueDateResolver
                    .resolve(contract, terms, workMonth).dueDate() != null;
            default -> false;
        };
    }

    /**
     * 検査ERRORの分類。未定で補えるもの（MISSING_* / VAGUE_PAYMENT_DAY / MISSING_TERMS）は
     * 対応する未定事項（field または code で対応付け）があれば通し、無ければ止める。
     * WARNING は止めず code を返す。
     */
    private List<String> assertIssuable(List<ProcurementComplianceFinding> findings,
                                        List<BpOrderIssueRequest.UndecidedItem> undecidedItems) {
        List<String> blockingCodes = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (findings != null) {
            for (ProcurementComplianceFinding finding : findings) {
                if (finding == null || finding.getCode() == null) {
                    continue;
                }
                if ("WARNING".equalsIgnoreCase(finding.getSeverity())) {
                    warnings.add(finding.getCode());
                    continue;
                }
                if (!"ERROR".equalsIgnoreCase(finding.getSeverity())) {
                    continue;
                }
                String code = finding.getCode();
                if (NON_UNDECIDABLE_CODES.contains(code) || !isUndecidable(code)
                        || !hasUndecidedItem(undecidedItems, finding)) {
                    blockingCodes.add(finding.codeWithDetail());
                }
            }
        }
        if (!blockingCodes.isEmpty()) {
            String codes = blockingCodes.stream().distinct().collect(Collectors.joining(","));
            throw BusinessException.of(400, "error.bpOrder.complianceBlocked", codes);
        }
        return warnings;
    }

    private boolean isUndecidable(String code) {
        return code.startsWith("MISSING_") || "VAGUE_PAYMENT_DAY".equals(code);
    }

    private boolean hasUndecidedItem(List<BpOrderIssueRequest.UndecidedItem> items,
                                     ProcurementComplianceFinding finding) {
        for (BpOrderIssueRequest.UndecidedItem item : items) {
            String field = item.getField() == null ? "" : item.getField().trim();
            if (field.equals(finding.getField()) || field.equals(finding.getCode())) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- snapshot

    private BpOrderSnapshot buildSnapshot(String orderNo, int versionNo, LocalDate orderDate,
                                          Contract contract, BpCompany bpCompany, BpTerms terms,
                                          BpOrderIssueRequest req,
                                          List<BpOrderIssueRequest.UndecidedItem> undecidedItems,
                                          IssuerSnapshot issuer) {
        Engineer engineer = contract.getEngineerId() == null
                ? null : engineerMapper.selectById(contract.getEngineerId());
        BigDecimal cost = contract.getCostPrice();
        BigDecimal monthlyAmount = cost != null && cost.compareTo(BigDecimal.ZERO) > 0 ? cost : null;

        // #858/#993: BP向け単価は原価側の精算方式（原価単価が両方あれば直接指定、無ければ売側方式・直接指定時は上下割）で算出する。
        com.ses.service.billing.SettlementMethod costMethod =
                com.ses.service.billing.SettlementCalculator.costMethod(
                        com.ses.service.billing.SettlementMethod.parseOrUpDown(contract.getSettlementMethod()),
                        contract.getCostOverUnitPrice(), contract.getCostUnderUnitPrice());
        PaymentTermsText payment = paymentTermsText(contract, terms, orderDate);
        return new BpOrderSnapshot(
                orderNo,
                versionNo,
                orderDate,
                contract.getContractDate(),
                bpCompany.getLegalName(),
                StringUtils.hasText(bpCompany.getRepresentative()) ? bpCompany.getRepresentative().trim() : null,
                StringUtils.hasText(bpCompany.getAddress()) ? bpCompany.getAddress().trim() : null,
                engineer == null ? null : engineer.getFullName(),
                trimToNull(contract.getJobDescription()),
                trimToNull(contract.getWorkLocation()),
                contract.getStartDate(),
                contract.getEndDate(),
                monthlyAmount,
                contract.getSettlementHoursMin(),
                contract.getSettlementHoursMax(),
                com.ses.service.billing.SettlementCalculator.overUnitPriceYen(monthlyAmount,
                        contract.getSettlementHoursMin(), contract.getSettlementHoursMax(),
                        costMethod, contract.getCostOverUnitPrice()),
                com.ses.service.billing.SettlementCalculator.underUnitPriceYen(monthlyAmount,
                        contract.getSettlementHoursMin(), contract.getSettlementHoursMax(),
                        costMethod, contract.getCostUnderUnitPrice()),
                trimToNull(contract.getFractionRule()),
                contract.getInspectionDueDate(),
                contract.getInspectionDueDate() == null ? null
                        : FormFormats.date(contract.getInspectionDueDate(), Locale.JAPANESE),
                payment.text(),
                payment.firstDueDate(),
                paymentMethodText(contract, terms),
                feeBearerText(terms),
                trimToNull(contract.getContractType()),
                basicContractText(bpCompany),
                trimToNull(req.getRemarks()),
                undecidedItems.isEmpty() ? null : undecidedItems,
                issuer);
    }

    private record PaymentTermsText(String text, LocalDate firstDueDate) {
    }

    /**
     * 支払期日の文。解決は検査と同じ単一経路（{@link BpPaymentDueDateResolver}:
     * BpTerms規則優先、契約の具体的支払期日は有効な規則が無い場合のみ）。
     * 規則由来なら「作業月の{offset}か月後の{day}日（例: {最初の作業月}分 →
     * {具体日}）」、具体日由来ならその日、どちらも無ければ未定（NULL）。
     */
    private PaymentTermsText paymentTermsText(Contract contract, BpTerms terms, LocalDate orderDate) {
        YearMonth firstMonth = YearMonth.from(
                contract.getStartDate() != null ? contract.getStartDate() : orderDate);
        BpPaymentDueDateResolver.Resolved resolved =
                BpPaymentDueDateResolver.resolve(contract, terms, firstMonth);
        if (resolved.fromTermsRule()) {
            int offset = resolved.monthOffset();
            int day = resolved.paymentDay();
            String rule = offset == 0
                    ? "作業月の" + day + "日"
                    : "作業月の" + offset + "か月後の" + day + "日";
            String text = rule + "（例: " + firstMonth.getYear() + "年" + firstMonth.getMonthValue()
                    + "月分 → " + FormFormats.date(resolved.dueDate(), Locale.JAPANESE) + "）";
            return new PaymentTermsText(text, resolved.dueDate());
        }
        if (resolved.dueDate() != null) {
            return new PaymentTermsText(
                    FormFormats.date(resolved.dueDate(), Locale.JAPANESE), resolved.dueDate());
        }
        return new PaymentTermsText(null, null);
    }

    private String paymentMethodText(Contract contract, BpTerms terms) {
        if (StringUtils.hasText(contract.getPaymentMethod())) {
            return contract.getPaymentMethod().trim();
        }
        if (terms != null && StringUtils.hasText(terms.getPaymentMethod())) {
            return "BANK_TRANSFER".equalsIgnoreCase(terms.getPaymentMethod().trim())
                    ? "銀行振込" : terms.getPaymentMethod().trim();
        }
        return null;
    }

    private String feeBearerText(BpTerms terms) {
        if (terms == null || !StringUtils.hasText(terms.getFeeBearer())) {
            return null;
        }
        if ("PAYER".equalsIgnoreCase(terms.getFeeBearer())) {
            return "振込手数料は発注者（当社）負担";
        }
        if ("PAYEE".equalsIgnoreCase(terms.getFeeBearer())) {
            String text = "振込手数料は受注者（貴社）負担";
            if (StringUtils.hasText(terms.getFeeBearerExceptionReason())) {
                text += "（" + terms.getFeeBearerExceptionReason().trim() + "）";
            }
            return text;
        }
        return null;
    }

    /**
     * 基本契約行（#858 項目7）。BP会社の基本契約名・締結日から
     * 「○年○月○日付 ○○に基づく」を組み立て、発行時点snapshotへ固定する
     * （マスタを後から変えても発行済み注文書の印字は変わらない。補充版は
     * その発行時点のマスタで組み立て直す）。名称だけなら「○○に基づく」、
     * 締結日だけなら名称を「業務委託基本契約」とする。どちらも無ければNULLで
     * 行を出さない。
     */
    private String basicContractText(BpCompany bpCompany) {
        String name = trimToNull(bpCompany.getBasicContractName());
        LocalDate date = bpCompany.getBasicContractDate();
        if (name == null && date == null) {
            return null;
        }
        if (name == null) {
            name = "業務委託基本契約";
        }
        return date == null
                ? name + "に基づく"
                : FormFormats.date(date, Locale.JAPANESE) + "付 " + name + "に基づく";
    }

    /** 注文書PDFを台帳登録して確定する。失敗は発行失敗（500）として投げる。 */
    private Long registerOrderDocument(BpOrder order, BpCompany bpCompany, Contract contract, byte[] pdf) {
        DocumentRegisterRequest req = DocumentRegisterRequest.builder()
                .tenantId(order.getTenantId())
                .legalEntityId(order.getLegalEntityId())
                .documentType("BP_ORDER")
                .title("注文書(BP向け): " + order.getOrderNo())
                .documentNo(order.getOrderNo())
                .counterpartyType("BP")
                .counterpartyId(order.getBpCompanyId())
                .counterpartyNameSnapshot(bpCompany.getLegalName())
                .transactionDate(order.getOrderDate())
                .amount(contract.getCostPrice())
                .direction("OUTGOING")
                .sourceType("GENERATED")
                .businessKey("BP_ORDER:" + order.getId())
                .versionDiscriminator(String.valueOf(order.getVersionNo()))
                .originalName("bp_order_" + order.getOrderNo() + "_v" + order.getVersionNo() + ".pdf")
                .contentType("application/pdf")
                .targetType("BP_ORDER")
                .targetId(order.getId())
                .build();
        return registerAndConfirm(req, pdf, true, order.getId());
    }

    /**
     * 台帳登録して確定する。登録は業務transactionの外で独立にcommitされるため、
     * 登録後に確定が失敗したら登録済み文書を補償取消し、孤児文書を残さない
     * （#858 項目12）。台帳側の業務拒否（重複・scan拒否等）は500に化けさせず
     * そのまま返す。
     */
    private Long registerAndConfirm(DocumentRegisterRequest req, byte[] content,
                                    boolean generated, Long orderId) {
        Long documentId = null;
        try (InputStream is = new ByteArrayInputStream(content)) {
            Document doc = generated
                    ? documentService.registerGenerated(req, is)
                    : documentService.registerReceived(req, is);
            documentId = doc.getId();
            documentService.confirm(documentId);
            return documentId;
        } catch (BusinessException e) {
            compensateCancelDocument(documentId);
            throw e;
        } catch (IOException | RuntimeException e) {
            compensateCancelDocument(documentId);
            // Storage書込み失敗（容量不足を含む）は台帳登録失敗に化けさせず、保存場所の
            // 問題として出す（#1247。通常は文書台帳側で変換済みの業務例外として届く）。
            if (com.ses.service.storage.DocumentStorageException.isStorageWriteFailure(e)) {
                log.error("[BP注文書] 文書保存に失敗しました: orderId={} failureKind={} "
                                + "exceptionClass={} causeMessage={} detail={}",
                        orderId,
                        com.ses.service.storage.DocumentStorageException.failureKindName(e),
                        com.ses.common.util.LogRedaction.exceptionType(e),
                        com.ses.common.util.LogRedaction.redact(
                                com.ses.service.storage.DocumentStorageException.rootCauseMessage(e)),
                        com.ses.common.util.LogRedaction.safeThrowableSummary(e));
                throw BusinessException.withCause(500, "error.file.storageWriteFailed", e);
            }
            log.error("[BP注文書] 台帳登録に失敗しました: orderId={} exceptionClass={} detail={}",
                    orderId,
                    com.ses.common.util.LogRedaction.exceptionType(e),
                    com.ses.common.util.LogRedaction.safeThrowableSummary(e));
            throw BusinessException.of(500, "error.bpOrder.ledgerRegistrationFailed");
        }
    }

    /**
     * 独立commit済みの台帳文書を補償取消する（#858 項目12）。
     *
     * <p>確定（confirm）は業務transactionの中で文書行lockを取るため、rollback前に
     * 別transactionで取消すとlock競合で止まる。業務transactionがある場合は
     * rollback完了後（afterCompletion）に取消し、無い場合（単体呼出し等）は
     * その場で取消す。取消自体の失敗は元の失敗を上書きせず、ログに残す
     * （その場合は台帳にCANCELLEDでない文書が残るため、要確認として記録する）。</p>
     */
    private void compensateCancelDocument(Long documentId) {
        if (documentId == null) {
            return;
        }
        Runnable cancel = () -> {
            try {
                documentService.cancelRegistration(documentId);
            } catch (RuntimeException e) {
                log.error("[BP注文書] 孤児文書の補償取消に失敗しました（台帳に残存・要確認）: "
                        + "documentId={} error={}", documentId, e.getMessage());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == TransactionSynchronization.STATUS_ROLLED_BACK) {
                        cancel.run();
                    }
                }
            });
        } else {
            cancel.run();
        }
    }

    // ---------------------------------------------------------------- 一覧・download

    @Override
    public List<BpOrderDto> listByContract(Long contractId) {
        return selectByContract(contractId).stream()
                .map(order -> toDto(order, parseSnapshot(order), List.of()))
                .toList();
    }

    @Override
    public byte[] downloadPdf(Long orderId) {
        BpOrder order = orderId == null ? null : bpOrderMapper.selectById(orderId);
        if (order == null) {
            throw BusinessException.of(404, "error.bpOrder.orderNotFound");
        }
        return downloadAndRecordDelivery(order);
    }

    @Override
    public List<BpOrderDto> portalList(Long bpCompanyId) {
        if (bpCompanyId == null) {
            return List.of();
        }
        return bpOrderMapper.selectList(new LambdaQueryWrapper<BpOrder>()
                        .eq(BpOrder::getBpCompanyId, bpCompanyId)
                        .eq(BpOrder::getStatus, STATUS_ISSUED)
                        .orderByDesc(BpOrder::getOrderDate)
                        .orderByDesc(BpOrder::getId))
                .stream()
                .map(order -> toDto(order, parseSnapshot(order), List.of()))
                .toList();
    }

    @Override
    public byte[] portalDownloadPdf(Long orderId, Long bpCompanyId) {
        return downloadAndRecordDelivery(requirePortalOrder(orderId, bpCompanyId));
    }

    /** 台帳正本を返し、DOWNLOAD交付で未交付なら交付日時を記録する。 */
    private byte[] downloadAndRecordDelivery(BpOrder order) {
        if (order.getDocumentId() == null) {
            throw BusinessException.of(500, "error.bpOrder.pdfNotFound");
        }
        byte[] pdf;
        try (InputStream is = documentService.download(order.getDocumentId(), null)) {
            pdf = is.readAllBytes();
        } catch (IOException | RuntimeException e) {
            log.error("[BP注文書] 台帳PDFの取得に失敗しました: orderId={} documentId={} error={}",
                    order.getId(), order.getDocumentId(), e.getMessage());
            throw BusinessException.of(500, "error.bpOrder.pdfNotFound");
        }
        if (DELIVERY_DOWNLOAD.equals(order.getDeliveryMethod()) && order.getDeliveredAt() == null) {
            LocalDateTime now = LocalDateTime.now();
            bpOrderMapper.update(null, new UpdateWrapper<BpOrder>()
                    .eq("id", order.getId())
                    .isNull("delivered_at")
                    .set("delivered_at", now));
            order.setDeliveredAt(now);
        }
        // 再ダウンロードは再発行として数え、写しに再発行印を重ねる（正本は不変。#858項目4）
        FormIssueHistoryService history = formIssueHistoryProvider == null ? null
                : formIssueHistoryProvider.getIfAvailable();
        if (history == null || pdfFontUtils == null) {
            return pdf;
        }
        BpOrderSnapshot snapshot = parseSnapshot(order);
        FormIssueHistoryService.IssueState state = history.recordIssue(order.getTenantId(),
                FormIssueHistoryService.BP_ORDER, order.getId(),
                snapshot == null || snapshot.issuer() == null
                        ? null : snapshot.issuer().staffName(),
                null, null);
        if (!state.reissue()) {
            return pdf;
        }
        try {
            return com.ses.common.form.FormLayout.stampReissue(pdf, state.reissueDate(),
                    Locale.JAPANESE, pdfFontUtils.resolveCjkFont());
        } catch (Exception e) {
            history.compensate(order.getTenantId(), FormIssueHistoryService.BP_ORDER, order.getId());
            log.error("[BP注文書] 再発行印の重ね描きに失敗しました: orderId={} error={}",
                    order.getId(), e.getMessage());
            throw BusinessException.of(500, "error.bpOrder.pdfNotFound");
        }
    }

    // ---------------------------------------------------------------- 受領

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpOrderDto acknowledge(Long orderId, Long bpCompanyId, Long portalUserId) {
        BpOrder order = requirePortalOrder(orderId, bpCompanyId);
        assertLatest(order);
        if (order.getAcknowledgedAt() != null) {
            return toDto(order, parseSnapshot(order), List.of());
        }
        LocalDateTime now = LocalDateTime.now();
        bpOrderMapper.update(null, new UpdateWrapper<BpOrder>()
                .eq("id", order.getId())
                .isNull("acknowledged_at")
                .set("acknowledged_at", now)
                .set("acknowledged_by", portalUserId)
                .set("ack_method", "PORTAL")
                .set(order.getDeliveredAt() == null, "delivered_at", now));
        BpOrder updated = bpOrderMapper.selectById(order.getId());
        return toDto(updated == null ? order : updated, parseSnapshot(order), List.of());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BpOrderDto uploadAcknowledgement(Long orderId, Long bpCompanyId, Long portalUserId,
                                            MultipartFile file) {
        BpOrder order = requirePortalOrder(orderId, bpCompanyId);
        assertLatest(order);
        // #1205: 受領確認（PORTAL）を先に押しても注文請書は後から提出できる。
        // 既に注文請書を提出済み（UPLOAD）の時だけ二重提出として断る。
        boolean alreadyClicked = order.getAcknowledgedAt() != null;
        if (alreadyClicked && !"PORTAL".equals(order.getAckMethod())) {
            throw BusinessException.of(409, "error.bpOrder.alreadyAcknowledged");
        }
        byte[] bytes = readAckFile(file);
        BpCompany bpCompany = bpCompanyMapper.selectById(bpCompanyId);
        BpOrderSnapshot snapshot = parseSnapshot(order);
        // 受領を先に条件付きupdateで確保する（#858 項目12）。台帳登録は独立commit
        // されるため、登録してから受領競合で409にすると孤児文書が残る。確保に
        // 失敗した並行受領は台帳へ何も登録せず409になる。登録・確定が失敗すれば
        // この確保もrollbackし、登録済み文書は補償取消する。
        LocalDateTime now = LocalDateTime.now();
        // 確保の条件は読み取った状態に固定する: 未受領なら acknowledged_at が空のまま、
        // 受領確認済みなら ack_method が PORTAL のままの時だけ UPLOAD へ進める（並行提出の敗者は0件）。
        UpdateWrapper<BpOrder> claim = new UpdateWrapper<BpOrder>()
                .eq("id", order.getId())
                .set("ack_method", "UPLOAD")
                .set(order.getDeliveredAt() == null, "delivered_at", now);
        if (alreadyClicked) {
            claim.eq("ack_method", "PORTAL");
        } else {
            claim.isNull("acknowledged_at")
                    .set("acknowledged_at", now)
                    .set("acknowledged_by", portalUserId);
        }
        int claimedRows = bpOrderMapper.update(null, claim);
        if (claimedRows == 0) {
            throw BusinessException.of(409, "error.bpOrder.alreadyAcknowledged");
        }
        DocumentRegisterRequest req = DocumentRegisterRequest.builder()
                .tenantId(order.getTenantId())
                .legalEntityId(order.getLegalEntityId())
                .documentType("BP_ORDER_ACK")
                .title("注文請書(BP受領): " + order.getOrderNo())
                .documentNo(order.getOrderNo())
                .counterpartyType("BP")
                .counterpartyId(bpCompanyId)
                .counterpartyNameSnapshot(bpCompany == null ? null : bpCompany.getLegalName())
                .transactionDate(LocalDate.now())
                .amount(snapshot == null ? null : snapshot.monthlyAmount())
                .direction("INCOMING")
                .sourceType("RECEIVED")
                .businessKey("BP_ORDER_ACK:" + order.getId())
                // 受領確保済みの1件だけが登録するため冪等キーは試行ごとに分ける。
                // 失敗して補償取消した文書と同じキーで再登録すると、取消済み文書が
                // 返って確定できず再受領が永久に失敗するため。
                .versionDiscriminator(order.getVersionNo() + ":" + UUID.randomUUID())
                .originalName(file.getOriginalFilename())
                .contentType(file.getContentType())
                // t_document_version.created_by はNOT NULL。ポータル主体には内部user IDが無いため
                // BPの担当営業を明示する（BP提出物の先例と同じ）。
                .createdBy(bpCompany == null ? null : bpCompany.getPrimarySalesUserId())
                .targetType("BP_ORDER")
                .targetId(order.getId())
                .build();
        Long ackDocumentId = registerAndConfirm(req, bytes, false, order.getId());
        try {
            int updatedRows = bpOrderMapper.update(null, new UpdateWrapper<BpOrder>()
                    .eq("id", order.getId())
                    .isNull("ack_document_id")
                    .set("ack_document_id", ackDocumentId));
            if (updatedRows == 0) {
                throw BusinessException.of(409, "error.bpOrder.alreadyAcknowledged");
            }
        } catch (RuntimeException e) {
            compensateCancelDocument(ackDocumentId);
            throw e;
        }
        BpOrder updated = bpOrderMapper.selectById(order.getId());
        return toDto(updated == null ? order : updated, snapshot, List.of());
    }

    private byte[] readAckFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw BusinessException.of(400, "error.bpOrder.ackFileRequired");
        }
        if (file.getSize() > ACK_FILE_MAX_BYTES) {
            throw BusinessException.of(400, "error.bpOrder.ackFileTooLarge");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw BusinessException.of(400, "error.bpOrder.ackFileRequired");
        }
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().trim();
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!"pdf".equals(extension)
                || !com.ses.common.enums.FileKind.CONTRACT_PDF.isContentTypeAllowed("pdf", file.getContentType())
                || !com.ses.common.enums.FileKind.isEvidenceContentAllowed("pdf", bytes)) {
            throw BusinessException.of(400, "error.bpOrder.ackFileTypeInvalid");
        }
        return bytes;
    }

    @Override
    public Optional<LocalDateTime> latestAcknowledgedAt(Long contractId) {
        List<BpOrder> orders = selectByContract(contractId);
        if (orders.isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(orders.get(0).getAcknowledgedAt());
    }

    // ---------------------------------------------------------------- 共通

    private List<BpOrder> selectByContract(Long contractId) {
        if (contractId == null) {
            return List.of();
        }
        return bpOrderMapper.selectList(new LambdaQueryWrapper<BpOrder>()
                .eq(BpOrder::getContractId, contractId)
                .orderByDesc(BpOrder::getVersionNo));
    }

    /** ポータル境界: id と bp_company_id の両方で解決し、他BPは404で秘匿する。 */
    private BpOrder requirePortalOrder(Long orderId, Long bpCompanyId) {
        if (orderId == null || bpCompanyId == null) {
            throw BusinessException.of(404, "error.bpOrder.orderNotFound");
        }
        BpOrder order = bpOrderMapper.selectOne(new LambdaQueryWrapper<BpOrder>()
                .eq(BpOrder::getId, orderId)
                .eq(BpOrder::getBpCompanyId, bpCompanyId));
        if (order == null) {
            throw BusinessException.of(404, "error.bpOrder.orderNotFound");
        }
        return order;
    }

    /** 受領は最新版のみ。旧版（SUPERSEDED）への受領は409。 */
    private void assertLatest(BpOrder order) {
        if (!STATUS_ISSUED.equals(order.getStatus())) {
            throw BusinessException.of(409, "error.bpOrder.notLatestVersion");
        }
    }

    private BpOrderDto toDto(BpOrder order, BpOrderSnapshot snapshot, List<String> warnings) {
        return BpOrderDto.builder()
                .id(order.getId())
                .contractId(order.getContractId())
                .bpCompanyId(order.getBpCompanyId())
                .bpCompanyName(snapshot != null && StringUtils.hasText(snapshot.bpCompanyName())
                        ? snapshot.bpCompanyName() : bpCompanyName(order.getBpCompanyId()))
                .orderNo(order.getOrderNo())
                .versionNo(order.getVersionNo())
                .orderDate(order.getOrderDate())
                .status(order.getStatus())
                .monthlyAmount(snapshot == null ? null : snapshot.monthlyAmount())
                .deliveredAt(order.getDeliveredAt())
                .deliveryMethod(order.getDeliveryMethod())
                .acknowledgedAt(order.getAcknowledgedAt())
                .ackMethod(order.getAckMethod())
                .documentId(order.getDocumentId())
                .undecidedItems(parseUndecidedItems(order))
                .warnings(warnings == null ? List.of() : warnings)
                .createdAt(order.getCreatedAt())
                .build();
    }

    private String bpCompanyName(Long bpCompanyId) {
        if (bpCompanyId == null) {
            return null;
        }
        BpCompany company = bpCompanyMapper.selectById(bpCompanyId);
        return company == null ? null : company.getLegalName();
    }

    private String tenantIdOf(Contract contract) {
        if (StringUtils.hasText(contract.getTenantId())) {
            return contract.getTenantId();
        }
        String explicit = com.ses.service.accounting.AccountingTenantContextHolder.getExplicitTenantId();
        return StringUtils.hasText(explicit) ? explicit : "default";
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw BusinessException.of(500, "error.bpOrder.snapshotFailed");
        }
    }

    private BpOrderSnapshot parseSnapshot(BpOrder order) {
        if (order == null || !StringUtils.hasText(order.getContentSnapshotJson())
                || "{}".equals(order.getContentSnapshotJson().trim())) {
            return null;
        }
        try {
            return objectMapper.readValue(order.getContentSnapshotJson(), BpOrderSnapshot.class);
        } catch (Exception e) {
            log.warn("[BP注文書] snapshotの読取に失敗しました: orderId={} error={}",
                    order.getId(), e.getMessage());
            return null;
        }
    }

    private List<BpOrderIssueRequest.UndecidedItem> parseUndecidedItems(BpOrder order) {
        if (order == null || !StringUtils.hasText(order.getUndecidedItemsJson())) {
            return List.of();
        }
        try {
            List<BpOrderIssueRequest.UndecidedItem> items = objectMapper.readValue(
                    order.getUndecidedItemsJson(),
                    new TypeReference<List<BpOrderIssueRequest.UndecidedItem>>() {
                    });
            return items == null ? List.of() : items;
        } catch (Exception e) {
            log.warn("[BP注文書] 未定事項の読取に失敗しました: orderId={} error={}",
                    order.getId(), e.getMessage());
            return List.of();
        }
    }
}
