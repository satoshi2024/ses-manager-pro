package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.dto.InvoiceDetailDto;
import com.ses.dto.invoice.AgingReportDto;
import com.ses.dto.invoice.InvoiceBalanceDto;
import com.ses.dto.invoice.UnbilledWorkRecordDto;
import com.ses.dto.mail.MailDispatchResult;
import com.ses.entity.Customer;
import com.ses.entity.Invoice;
import com.ses.entity.InvoiceItem;
import com.ses.entity.InvoicePayment;
import com.ses.dto.invoice.InvoicePaymentCreateRequest;
import com.ses.dto.invoice.InvoicePaymentResponse;
import java.util.stream.Collectors;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.InvoiceItemMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.InvoicePaymentMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.entity.BpPayment;
import com.ses.service.InvoiceService;
import com.ses.service.MailService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.CustomerContactService;
import com.ses.service.SystemConfigService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;

@Service
@lombok.extern.slf4j.Slf4j
public class InvoiceServiceImpl extends ServiceImpl<InvoiceMapper, Invoice> implements InvoiceService {

    // 手動ステータス遷移は 未送付⇄送付済 のみ。入金済/一部入金 は入金行の登録/削除からのみ遷移する。
    private static final Map<String, Set<String>> ALLOWED = Map.of(
        "未送付", Set.of("送付済"),
        "送付済", Set.of("未送付")
    );

    @Autowired
    private InvoiceItemMapper invoiceItemMapper;

    @Autowired
    private CustomerMapper customerMapper;

    @Autowired
    private SystemConfigService systemConfigService;

    @Autowired
    private BpPaymentMapper bpPaymentMapper;

    @Autowired
    private InvoicePaymentMapper invoicePaymentMapper;

    /**
     * 入金消込(FR-09)の解除に使う。PaymentReconciliationService ではなく Mapper を直接持つのは、
     * 同サービスが InvoiceService に依存しており循環参照になるため。
     */
    @Autowired
    private com.ses.mapper.BankDepositMapper bankDepositMapper;

    /**
     * 入金消込の取消をfreeeへの反映（DEPOSIT_RECONCILE_SYNC）へ伝える。売上連携サービスは InvoiceService に依存するため、
     * 循環しないよう遅延取得する（テストslice等では無い）。
     */
    @Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.accounting.SalesInvoiceIntegrationService>
            salesInvoiceIntegrationProvider;

    /** freee側に消込が残る入金消込の取消を要対応として監査に残す。 */
    @Autowired(required = false)
    private com.ses.service.AuditLogService auditLogService;

    @Autowired
    private MailService mailService;

    @Autowired
    private MonthlyClosingService monthlyClosingService;

    @Autowired
    private com.ses.service.security.DataScopeService dataScopeService;

    @Autowired
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @Autowired
    private com.ses.mapper.WorkRecordMapper workRecordMapper;

    @Autowired
    private CustomerContactService customerContactService;

    /** 請求生成時の法人は顧客payloadではなく組織/security contextから解決する。 */
    @Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    @Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.portal.PortalNotificationService>
            portalNotificationServiceProvider;

    /** generic invoice saveも顧客法人との再認可を通す。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean save(Invoice entity) {
        if (entity == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        Customer customer = entity.getCustomerId() == null ? null : customerMapper.selectById(entity.getCustomerId());
        if (customer == null || customer.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(customer.getLegalEntityId());
        if (entity.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(entity.getLegalEntityId(), customer.getLegalEntityId());
        }
        entity.setLegalEntityId(customer.getLegalEntityId());
        return super.save(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateById(Invoice entity) {
        if (entity == null || entity.getId() == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        Invoice current = baseMapper.selectById(entity.getId());
        if (current == null) throw BusinessException.of(404, "error.invoice.notFound");
        assertInvoiceLegalEntity(current);
        if (entity.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(entity.getLegalEntityId(), current.getLegalEntityId());
        }
        entity.setLegalEntityId(current.getLegalEntityId());
        return super.updateById(entity);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeById(java.io.Serializable id) {
        Invoice current = id == null ? null : baseMapper.selectById(id);
        if (current == null) return false;
        assertInvoiceLegalEntity(current);
        return super.removeById(id);
    }

    @Autowired(required = false)
    private org.springframework.transaction.PlatformTransactionManager transactionManager;

    /** 共通Clock Bean（Asia/Tokyo）。法人contextの日付が取れない場合の業務日。 */
    @Autowired(required = false)
    private java.time.Clock clock;

    /** 業務日。共通Clock Bean（Asia/Tokyo）で決める。承認適用など法人contextを前提にできない
     *  経路（BP支払確定）でも同じ判定になるよう、requireCurrentDateには依存しない。 */
    private LocalDate today() {
        return com.ses.common.util.DateUtils.currentDate(clock);
    }

    private void checkClosing(String month) {
        // 締め設定行をロックし confirm と直列化する（締め成立後の請求差分commit防止 / R3R-05）。
        monthlyClosingService.assertOpenForUpdate(month);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Invoice generate(Long customerId, String billingMonth) {
        // まだ来ていない月は請求できない。当月は可（#621）。締めロックや採番より前に拒否する。
        com.ses.common.util.DateUtils.assertMonthNotFuture(billingMonth, today(), "error.invoice.futureMonth");
        assertSalesDataScopeCustomer(customerId);
        checkClosing(billingMonth);
        Customer customer = customerMapper.selectById(customerId);
        Long legalEntityId = customer == null ? null : customer.getLegalEntityId();
        if (legalEntityContextService == null || customer == null || legalEntityId == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(legalEntityId);
        LocalDate billingAsOf = com.ses.common.util.DateUtils.parseYearMonth(billingMonth).atDay(1);
        List<UnbilledWorkRecordDto> unbilledList;
        boolean scoped = organizationScopeService != null && !organizationScopeService.hasFullAccess();
        java.util.List<Long> scopedOrganizationIds = scoped
                ? new java.util.ArrayList<>(organizationScopeService.allowedOrganizationIds(billingAsOf)) : null;
        java.util.List<Long> scopedDirectUserIds = scoped
                ? new java.util.ArrayList<>(organizationScopeService.allowedDirectUserIds(billingAsOf)) : null;
        if (scoped) {
            unbilledList = baseMapper.selectUnbilledWorkRecordsScoped(customerId, billingMonth, billingAsOf,
                    scopedOrganizationIds, scopedDirectUserIds);
        } else {
            unbilledList = baseMapper.selectUnbilledWorkRecords(customerId, billingMonth);
        }
        if (unbilledList == null || unbilledList.isEmpty()) {
            // 確定実績はあるが検収（または検収不要の理由）が足りないだけの場合は、次にすることが
            // 分かる文言を返す（#624）。件数確認も同じ組織scope内で行い、範囲外の実績の有無を漏らさない。
            long confirmed = scoped
                    ? baseMapper.countConfirmedUnbilledWorkRecordsScoped(customerId, billingMonth, billingAsOf,
                            scopedOrganizationIds, scopedDirectUserIds)
                    : baseMapper.countConfirmedUnbilledWorkRecords(customerId, billingMonth);
            throw BusinessException.of(confirmed > 0
                    ? "error.invoice.acceptancePending" : "error.invoice.noWorkRecord");
        }

        // 検収済acceptance行をFOR UPDATEでロックし、検収取消（applyCancellation）と直列化する
        // （design §5.3: 競合した場合は請求生成側をversion CAS相当で失敗させる）。
        // 検収不要契約は対象外のため、検収要のwork record件数とロックできた検収済acceptance件数が
        // 一致しなければ、SELECT後に検収取消が確定したことを意味し409で中断する。
        List<Long> workRecordIds = unbilledList.stream()
                .map(UnbilledWorkRecordDto::getWorkRecordId)
                .collect(java.util.stream.Collectors.toList());
        List<Long> rowLegalEntities = baseMapper.selectLegalEntityIdsByWorkRecordIds(workRecordIds);
        if (rowLegalEntities == null || rowLegalEntities.size() != workRecordIds.size()
                || rowLegalEntities.stream().anyMatch(java.util.Objects::isNull)
                || rowLegalEntities.stream().distinct().count() != 1
                || !Objects.equals(rowLegalEntities.get(0), legalEntityId)) {
            throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
        }
        long lockedAccepted = baseMapper.lockAcceptedAcceptancesByWorkRecordIds(workRecordIds).size();
        long requiredAcceptance = baseMapper.countAcceptanceRequiredWorkRecords(workRecordIds);
        if (lockedAccepted != requiredAcceptance) {
            throw BusinessException.of(409, "error.invoice.acceptanceChanged");
        }

        BigDecimal subtotal = BigDecimal.ZERO;
        for (UnbilledWorkRecordDto dto : unbilledList) {
            if (dto.getBillingAmount() != null) {
                subtotal = subtotal.add(dto.getBillingAmount());
            }
        }

        BigDecimal taxRate = systemConfigService.getDecimal("billing.tax-rate", new BigDecimal("0.10"));
        BigDecimal tax = subtotal.multiply(taxRate).setScale(0, RoundingMode.DOWN);
        BigDecimal total = subtotal.add(tax);

        Invoice invoice = new Invoice();
        invoice.setCustomerId(customerId);
        // 法人境界は請求生成時に解決済みの顧客法人をそのまま保存する。
        // request/customer payload由来の値は使わず、後続の公開readでも再利用できる不変の境界とする。
        invoice.setLegalEntityId(legalEntityId);
        invoice.setBillingMonth(billingMonth);
        invoice.setSubtotal(subtotal);
        invoice.setTax(tax);
        invoice.setTotal(total);
        // 生成時点の適用税率を保存する(税率改定後も過去請求書の表示・保存税額が矛盾しないように)。
        invoice.setTaxRate(taxRate);
        invoice.setStatus("未送付");
        invoice.setIssuedDate(legalEntityContextService.requireCurrentDate());
        invoice.setDueDate(calcDueDate(billingMonth,
                systemConfigService.getString("billing.payment-due-rule", "next-month-end")));

        insertWithInvoiceNoRetry(invoice, billingMonth);

        for (UnbilledWorkRecordDto dto : unbilledList) {
            InvoiceItem item = new InvoiceItem();
            item.setInvoiceId(invoice.getId());
            item.setWorkRecordId(dto.getWorkRecordId());
            item.setDescription(String.format("【%s】%s", dto.getEngineerName(), dto.getProjectName()));
            item.setAmount(dto.getBillingAmount() != null ? dto.getBillingAmount() : BigDecimal.ZERO);
            try {
                invoiceItemMapper.insert(item);
            } catch (DuplicateKeyException e) {
                throw BusinessException.of(409, "error.invoice.alreadyGenerated");
            }
        }

        return invoice;
    }

    /**
     * 採番→INSERTをリトライ付きで行う。invoice_no はUNIQUE制約を持つため、
     * 複数インスタンス・複数スレッドからの同時採番で番号が衝突しても
     * DuplicateKeyExceptionを捕捉して再採番することで整合性を保つ
     * （旧実装は synchronized による単一JVM内のみのロックで、複数インスタンス
     * 構成では衝突を防げなかった）。
     */
    private void insertWithInvoiceNoRetry(Invoice invoice, String billingMonth) {
        final int maxAttempts = 3;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            invoice.setInvoiceNo(generateInvoiceNo(billingMonth));
            try {
                // 採番競合リトライの各試行でも、最終INSERT直前に法人境界を再確認する。
                assertInvoiceLegalEntity(invoice);
                this.baseMapper.insert(invoice);
                return;
            } catch (DuplicateKeyException e) {
                // 同時採番の衝突。次のループで最新の最大値から再採番する
            }
        }
        throw BusinessException.of("error.invoice.numberGenerateFailed");
    }

    /**
     * 請求月と支払期限ルールから支払期限を算出する。
     * next-next-month-end は翌々月末、それ以外(不正値含む)は翌月末。
     */
    static LocalDate calcDueDate(String billingMonth, String rule) {
        java.time.YearMonth ym = com.ses.common.util.DateUtils.parseYearMonth(billingMonth);
        int plus = "next-next-month-end".equals(rule) ? 2 : 1;
        return ym.plusMonths(plus).atEndOfMonth();
    }

    @Override
    public String generateInvoiceNo(String billingMonth) {
        String monthStr = billingMonth.replace("-", "");
        String prefix = "INV-" + monthStr + "-";
        
        String maxNo = baseMapper.selectMaxInvoiceNoIncludingDeleted(prefix);
        if (maxNo == null) {
            return prefix + "0001";
        }
        
        int seq = Integer.parseInt(maxNo.substring(prefix.length()));
        return String.format("%s%04d", prefix, seq + 1);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void changeStatus(Long id, String status, LocalDate paidDate) {
        // 同一請求書の全更新を直列化するため FOR UPDATE で行ロックする（R3R-18）。
        Invoice invoice = this.baseMapper.selectOne(new QueryWrapper<Invoice>().eq("id", id).last("FOR UPDATE"));
        if (invoice == null) {
            throw BusinessException.of("error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        assertSalesDataScopeCustomer(invoice.getCustomerId());
        checkClosing(invoice.getBillingMonth());
        // 完済（入金済）からの手動状態変更は拒否する（入金行由来の最終状態を保護）。
        if ("入金済".equals(invoice.getStatus())) {
            throw BusinessException.of("error.invoice.statusTransitionInvalid", invoice.getStatus(), status);
        }

        String oldStatus = invoice.getStatus();
        // 入金済/一部入金 への手動遷移は廃止（入金行の登録/削除でのみ表現する）。
        if (!ALLOWED.getOrDefault(oldStatus, Set.of()).contains(status)) {
            throw BusinessException.of("error.invoice.statusTransitionInvalid", oldStatus, status);
        }

        invoice.setStatus(status);
        // 送付の事実はstatusと別に刻む。入金でstatusが変わっても、入金削除時に元の送付状態へ戻せる（#622）。
        invoice.setSentAt("送付済".equals(status)
                ? java.time.LocalDateTime.now(clock != null ? clock : java.time.Clock.system(java.time.ZoneId.of("Asia/Tokyo")))
                : null);
        // この行は直前の FOR UPDATE で取得し、法人・DataScope・締め状態を
        // 既に検証済みの同一エンティティであるため、再SELECTを挟まず更新する。
        // updateById(entity) の再読込は通常の外部更新には必要だが、ここでは
        // Mockito/H2を含む読み取りスナップショットとの二重読込を避け、ロック中の
        // 行に対する検証済み更新を維持する。
        updateLoadedInvoice(invoice);
        // R4.1: 請求書の公開（送付済）を顧客portal組織へ通知（失敗は業務を妨げない）
        if ("送付済".equals(status) && invoice.getCustomerId() != null) {
            com.ses.service.portal.PortalNotificationService notification =
                    portalNotificationServiceProvider != null ? portalNotificationServiceProvider.getIfAvailable() : null;
            if (notification != null) {
                try {
                    notification.notifyCustomerOrganization(invoice.getCustomerId(), "DOCUMENT_PUBLISHED_INVOICE",
                            "portal.notification.documentPublishedInvoice.subject",
                            "portal.notification.documentPublishedInvoice.body",
                            new Object[]{invoice.getInvoiceNo()}, "/portal/customer");
                } catch (RuntimeException e) {
                    log.warn("portal通知失敗: type=DOCUMENT_PUBLISHED_INVOICE id={} error={}", id, e.getMessage());
                }
            }
        }
    }

    // ===== 債権管理（ar-management / P2） =====
    @Autowired
    private com.ses.mapper.MailDeliveryMapper mailDeliveryMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InvoicePaymentResponse addPayment(Long invoiceId, InvoicePaymentCreateRequest request) {
        Invoice invoice = this.baseMapper.selectOne(new QueryWrapper<Invoice>().eq("id", invoiceId).last("FOR UPDATE"));
        // 取消(void=論理削除)済み・存在しない請求書には入金できない。
        if (invoice == null) {
            throw BusinessException.of("error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        assertInvoiceWriteScope(invoice);
        assertSalesDataScopeCustomer(invoice.getCustomerId());
        if ("入金済".equals(invoice.getStatus()) && listPayments(invoiceId).isEmpty()) {
            throw BusinessException.of("error.invoice.legacyPaidData");
        }
        if (request.getAmount() == null || request.getAmount().signum() <= 0) {
            throw BusinessException.of("error.invoice.paymentAmountInvalid");
        }
        BigDecimal fee = request.getFee() != null ? request.getFee() : BigDecimal.ZERO;
        if (fee.signum() < 0) {
            throw BusinessException.of("error.invoice.paymentAmountInvalid");
        }
        if (request.getPaidDate() == null) {
            throw BusinessException.of("error.invoice.paymentDateRequired");
        }
        // まだ受け取っていない入金で一部入金/入金済にしない。当日は可（#623）。
        com.ses.common.util.DateUtils.assertDateNotFuture(request.getPaidDate(), today(),
                "error.invoice.paymentDateFuture");

        BigDecimal existingPaid = sumPaid(invoiceId);
        BigDecimal newTotal = existingPaid.add(request.getAmount()).add(fee);
        // 過入金拒否: 既存合計 + 新規(amount+fee) > total。
        if (newTotal.compareTo(invoice.getTotal()) > 0) {
            throw BusinessException.of("error.invoice.overPayment");
        }

        InvoicePayment payment = new InvoicePayment();
        payment.setInvoiceId(invoiceId);
        payment.setAmount(request.getAmount());
        payment.setFee(fee);
        payment.setPaidDate(request.getPaidDate());
        payment.setRemarks(request.getRemarks());
        invoicePaymentMapper.insert(payment);

        recalcPaymentStatus(invoice);
        return mapToResponse(payment);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.dto.invoice.InvoicePaymentDeleteResult deletePayment(Long invoiceId, Long paymentId) {
        Invoice invoice = this.baseMapper.selectOne(new QueryWrapper<Invoice>().eq("id", invoiceId).last("FOR UPDATE"));
        if (invoice == null) {
            throw BusinessException.of("error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        assertSalesDataScopeCustomer(invoice.getCustomerId());
        if ("入金済".equals(invoice.getStatus()) && listPayments(invoiceId).isEmpty()) {
            throw BusinessException.of("error.invoice.legacyPaidData");
        }
        InvoicePayment payment = invoicePaymentMapper.selectById(paymentId);
        if (payment == null || !invoiceId.equals(payment.getInvoiceId())) {
            throw BusinessException.of("error.invoice.paymentNotFound");
        }
        List<com.ses.entity.BankDeposit> releasedDeposits = releaseBankDeposit(paymentId);
        invoicePaymentMapper.deleteById(paymentId);
        recalcPaymentStatus(invoice);

        com.ses.dto.invoice.InvoicePaymentDeleteResult result = new com.ses.dto.invoice.InvoicePaymentDeleteResult();
        result.setWarnings(releaseFreeeReconcile(invoiceId, paymentId, releasedDeposits));
        return result;
    }

    /**
     * 入金消込(FR-09)で作られた入金を削除する際、対応する銀行入金明細の消込を取り消して
     * 未消込キューへ戻す。
     *
     * <p>t_invoice_payment は物理行で、t_bank_deposit.matched_payment_id が
     * {@code ON DELETE RESTRICT} で参照している。先に解除しないと入金の削除自体が
     * FK違反で落ち（画面には500が返る）、誤って自動消込された入金を取り消す手段が
     * 一切無くなる（消込を戻すAPIも無いため入金が固定されてしまう）。
     * 解除して未消込に戻せば、正しい請求書へ消込し直せる。</p>
     *
     * @return 未消込へ戻した入金明細（freeeへの反映の後始末に使う）
     */
    private List<com.ses.entity.BankDeposit> releaseBankDeposit(Long paymentId) {
        List<com.ses.entity.BankDeposit> matched = bankDepositMapper.selectList(
                new QueryWrapper<com.ses.entity.BankDeposit>().eq("matched_payment_id", paymentId));
        bankDepositMapper.update(null, new UpdateWrapper<com.ses.entity.BankDeposit>()
                .eq("matched_payment_id", paymentId)
                .set("status", "未消込")
                .set("matched_invoice_id", null)
                .set("matched_payment_id", null));
        return matched == null ? List.of() : matched;
    }

    /**
     * 未消込へ戻した入金明細のfreeeへの反映（DEPOSIT_RECONCILE_SYNC）を後始末する。未完了の反映ジョブは取消し、
     * freeeへ反映済み（または反映された可能性がある）なら、freee側で手動の取消が必要な旨を警告として返し、監査に残す。
     *
     * <p>後始末の失敗ではSES側の入金削除（消込の取消）を止めない。後始末は savepoint（NESTED）で実行されるため
     * このトランザクションを rollback-only にせず、残った反映ジョブもWorkerが送る直前に消込の状態を確かめて取消す。
     * 失敗したときはfreeeの状態を確認できないため、安全側で警告を返す。</p>
     */
    private List<String> releaseFreeeReconcile(Long invoiceId, Long paymentId,
                                               List<com.ses.entity.BankDeposit> releasedDeposits) {
        if (releasedDeposits.isEmpty() || salesInvoiceIntegrationProvider == null) {
            return new java.util.ArrayList<>();
        }
        com.ses.service.accounting.SalesInvoiceIntegrationService sync = salesInvoiceIntegrationProvider.getIfAvailable();
        if (sync == null) {
            return new java.util.ArrayList<>();
        }
        java.util.LinkedHashSet<String> warnings = new java.util.LinkedHashSet<>();
        for (com.ses.entity.BankDeposit deposit : releasedDeposits) {
            String warning;
            try {
                warning = sync.releaseDepositReconcile(deposit.getId(), paymentId);
            } catch (RuntimeException e) {
                log.warn("入金消込の取消をfreeeへの反映ジョブへ伝えられませんでした（SESの取消は確定・要対応）: depositId={} paymentId={} error_code=DEPOSIT_RECONCILE_RELEASE_FAILED exceptionClass={}",
                        deposit.getId(), paymentId, e.getClass().getSimpleName());
                warning = com.ses.service.accounting.SalesInvoiceIntegrationService.RELEASE_WARNING_UNCERTAIN;
            }
            if (warning != null) {
                warnings.add(warning);
            }
        }
        if (!warnings.isEmpty() && auditLogService != null) {
            auditLogService.record(com.ses.common.util.SecurityUtils.currentUsername(), "DELETE",
                    "/api/invoices/" + invoiceId + "/payments/" + paymentId, 200, "FREEE_UNRECONCILE_REQUIRED", false);
        }
        return new java.util.ArrayList<>(warnings);
    }

    @Override
    public List<InvoicePaymentResponse> listPayments(Long invoiceId) {
        return invoicePaymentMapper.selectList(new QueryWrapper<InvoicePayment>()
                .eq("invoice_id", invoiceId)
                .orderByAsc("paid_date", "id"))
                .stream().map(this::mapToResponse).collect(Collectors.toList());
    }

    private InvoicePaymentResponse mapToResponse(InvoicePayment payment) {
        InvoicePaymentResponse res = new InvoicePaymentResponse();
        res.setId(payment.getId());
        res.setInvoiceId(payment.getInvoiceId());
        res.setAmount(payment.getAmount());
        res.setFee(payment.getFee());
        res.setPaidDate(payment.getPaidDate());
        res.setRemarks(payment.getRemarks());
        return res;
    }


    private BigDecimal sumPaid(Long invoiceId) {
        BigDecimal total = BigDecimal.ZERO;
        for (InvoicePaymentResponse p : listPayments(invoiceId)) {
            total = total.add(p.getAmount() != null ? p.getAmount() : BigDecimal.ZERO)
                         .add(p.getFee() != null ? p.getFee() : BigDecimal.ZERO);
        }
        return total;
    }

    /**
     * 入金合計に応じて請求ステータス・paid_date を再計算する（判定の一元化）。
     * paidTotal = Σ(amount+fee):
     *   >= total  → 入金済 + paid_date=最終入金日
     *   > 0       → 一部入金 + paid_date=null
     *   == 0      → 送付済/未送付（sent_atの有無） + paid_date=null
     * addPayment / deletePayment の双方から呼ぶ。
     */
    private void recalcPaymentStatus(Invoice invoice) {
        List<InvoicePaymentResponse> payments = listPayments(invoice.getId());
        BigDecimal paidTotal = BigDecimal.ZERO;
        for (InvoicePaymentResponse p : payments) {
            paidTotal = paidTotal.add(p.getAmount() != null ? p.getAmount() : BigDecimal.ZERO)
                                 .add(p.getFee() != null ? p.getFee() : BigDecimal.ZERO);
        }

        // 入金0件へ戻るときの行き先は現在のstatus（一部入金等）ではなく送付の事実で決める（#622）。
        // sent_at導入前の送付済行はここで送付済として刻み直し、以後も事実を失わない。
        boolean sent = invoice.getSentAt() != null || "送付済".equals(invoice.getStatus());
        java.time.LocalDateTime sentAt = invoice.getSentAt() != null ? invoice.getSentAt()
                : sent ? java.time.LocalDateTime.now(clock != null ? clock
                        : java.time.Clock.system(java.time.ZoneId.of("Asia/Tokyo"))) : null;
        String status = resolvePaymentStatus(paidTotal, invoice.getTotal(), sent ? "送付済" : "未送付");
        LocalDate paidDate = null;
        if ("入金済".equals(status)) {
            paidDate = payments.stream()
                    .map(InvoicePaymentResponse::getPaidDate)
                    .filter(java.util.Objects::nonNull)
                    .max(Comparator.naturalOrder())
                    .orElse(LocalDate.now());
        }

        // paid_date を null にも設定できるよう UpdateWrapper を用いる。
        this.update(new UpdateWrapper<Invoice>()
                .eq("id", invoice.getId())
                .set("status", status)
                .set("sent_at", sentAt)
                .set("paid_date", paidDate)
                .setSql("version = version + 1"));
    }

    /**
     * 入金合計と請求総額から請求ステータスを決定する（判定の一元化・テスト容易化のため純関数）。
     * paidTotal >= total → 入金済 / paidTotal > 0 → 一部入金 / それ以外 → 送付済（未送付の場合は未送付を維持）。
     */
    static String resolvePaymentStatus(BigDecimal paidTotal, BigDecimal total, String currentStatus) {
        if (paidTotal.compareTo(total) >= 0) {
            return "入金済";
        } else if (paidTotal.signum() > 0) {
            return "一部入金";
        } else {
            if ("未送付".equals(currentStatus)) {
                return "未送付";
            }
            return "送付済";
        }
    }

    @Override
    public AgingReportDto aging(LocalDate asOf) {
        LocalDate base = asOf != null ? asOf : LocalDate.now();
        List<InvoiceBalanceDto> balances = selectOutstandingBalances(base);

        Map<Long, AgingReportDto.Row> byCustomer = new LinkedHashMap<>();
        AgingReportDto.Row total = new AgingReportDto.Row();
        total.setCustomerId(null);

        for (InvoiceBalanceDto b : balances) {
            BigDecimal balance = b.getBalance() != null ? b.getBalance() : BigDecimal.ZERO;
            if (balance.signum() <= 0) {
                continue;
            }
            // 未送付は売掛の期日区分に混ぜず「未送付」列へ別掲する（R2-2）。
            String bucket = "未送付".equals(b.getStatus()) ? "unsent" : classifyBucket(b.getDueDate(), base);

            AgingReportDto.Row row = byCustomer.computeIfAbsent(b.getCustomerId(), k -> {
                AgingReportDto.Row r = new AgingReportDto.Row();
                r.setCustomerId(b.getCustomerId());
                r.setCustomerName(b.getCustomerName());
                return r;
            });
            row.add(bucket, balance);
            total.add(bucket, balance);
        }

        AgingReportDto dto = new AgingReportDto();
        dto.setAsOf(base);
        dto.setRows(new java.util.ArrayList<>(byCustomer.values()));
        dto.setTotal(total);
        return dto;
    }

    @Override
    public List<InvoiceBalanceDto> agingDetail(Long customerId, String bucket, LocalDate asOf) {
        LocalDate base = asOf != null ? asOf : LocalDate.now();
        List<InvoiceBalanceDto> out = new java.util.ArrayList<>();
        for (InvoiceBalanceDto b : selectOutstandingBalances(base)) {
            BigDecimal balance = b.getBalance() != null ? b.getBalance() : BigDecimal.ZERO;
            if (balance.signum() <= 0) {
                continue;
            }
            if (customerId != null && !customerId.equals(b.getCustomerId())) {
                continue;
            }
            // aging() と同一の区分ロジックでセルを再構成する。
            String rowBucket = "未送付".equals(b.getStatus()) ? "unsent" : classifyBucket(b.getDueDate(), base);
            if (bucket != null && !bucket.equals(rowBucket)) {
                continue;
            }
            out.add(b);
        }
        return out;
    }

    /** エイジングのscopeは行取得後ではなく残高SQLのWHEREへ適用する。tenantは必ず明示する。 */
    private List<InvoiceBalanceDto> selectOutstandingBalances(LocalDate asOf) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        boolean organizationScoped = !organizationScopeService.hasFullAccess();
        boolean dataScoped = dataScopeService.isSalesDataScoped();
        if (!organizationScoped && !dataScoped) {
            return baseMapper.selectOutstandingBalancesForTenant(tenantId);
        }

        List<Long> invoiceIds = organizationScoped
                ? new java.util.ArrayList<>(organizationScopeService.allowedInvoiceIds(asOf)) : null;
        List<Long> customerIds = dataScoped
                ? new java.util.ArrayList<>(dataScopeService.allowedCustomerIds()) : null;
        if ((invoiceIds != null && invoiceIds.isEmpty()) || (customerIds != null && customerIds.isEmpty())) {
            return java.util.Collections.emptyList();
        }
        return baseMapper.selectOutstandingBalancesScoped(tenantId, invoiceIds, customerIds);
    }

    /**
     * 支払期限と基準日から経過区分を判定する。
     * 期限未設定=noDueDate / 経過0日(=当日以前)＝期限内 notDue /
     * 1-30=d1to30 / 31-60=d31to60 / 61-90=d61to90 / 91+=d91plus。
     */
    static String classifyBucket(LocalDate dueDate, LocalDate asOf) {
        if (dueDate == null) {
            return "noDueDate";
        }
        long overdue = ChronoUnit.DAYS.between(dueDate, asOf);
        if (overdue <= 0) {
            return "notDue";
        } else if (overdue <= 30) {
            return "d1to30";
        } else if (overdue <= 60) {
            return "d31to60";
        } else if (overdue <= 90) {
            return "d61to90";
        } else {
            return "d91plus";
        }
    }

    @Override
    public java.util.List<com.ses.entity.MailDelivery> listReminders(Long invoiceId) {
        return mailDeliveryMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<com.ses.entity.MailDelivery>().eq("invoice_id", invoiceId).orderByDesc("id"));
    }

    @Override
    public MailDispatchResult sendReminder(Long invoiceId, Long templateId) {
        return sendReminder(invoiceId, templateId, null);
    }

    @Override
    public MailDispatchResult sendReminder(Long invoiceId, Long templateId, Long contactId) {
        Invoice invoice = baseMapper.selectById(invoiceId);
        if (invoice == null) {
            throw BusinessException.of("error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        assertSalesDataScopeCustomer(invoice.getCustomerId());
        LocalDate today = legalEntityContextService.requireCurrentDate();
        if (!InvoiceService.isOverdue(invoice.getStatus(), invoice.getDueDate(), today)) {
            throw BusinessException.of("error.invoice.reminderNotAllowed");
        }

        Customer customer = customerMapper.selectById(invoice.getCustomerId());
        String to = contactId != null && customerContactService != null
                ? customerContactService.resolveRecipientEmail(invoice.getCustomerId(), contactId, today)
                : customer != null ? customer.getContactEmail() : null;
        if (to == null || to.isBlank()) {
            throw BusinessException.of("error.invoice.customerEmailMissing");
        }

        BigDecimal balance = invoice.getTotal().subtract(sumPaid(invoiceId));
        long overdueDays = ChronoUnit.DAYS.between(invoice.getDueDate(), today);

        Map<String, String> params = new java.util.HashMap<>();
        params.put("customerName", customer.getCompanyName());
        params.put("invoiceNo", invoice.getInvoiceNo());
        params.put("total", invoice.getTotal().toPlainString());
        params.put("balance", balance.toPlainString());
        params.put("dueDate", invoice.getDueDate().toString());
        params.put("overdueDays", String.valueOf(overdueDays));

        if (contactId != null) {
            return mailService.sendWithTemplate(templateId, params, to, invoiceId, contactId, null);
        }
        return mailService.sendWithTemplate(templateId, params, to, invoiceId);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void changeBpPaymentStatus(Long id, String status, LocalDate paidDate) {
        // 未来の支払日で支払済にしない。当日は可（#623。承認申請時にもadapterで同じ検証をする）。
        if ("支払済".equals(status)) {
            com.ses.common.util.DateUtils.assertDateNotFuture(paidDate, today(), "error.bpPayment.paidDateFuture");
        }
        // 直接更新経路も承認経路と同じBP支払行をロックし、状態確認からCAS更新まで保持する。
        BpPayment bpPayment = bpPaymentMapper.selectByIdForUpdate(id);
        if (bpPayment == null) {
            throw BusinessException.of("error.invoice.bpPaymentNotFound");
        }
        
        com.ses.entity.WorkRecord workRecord = workRecordMapper.selectByIdForTenant(
                bpPayment.getWorkRecordId(),
                com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
        if (workRecord != null) {
            monthlyClosingService.assertOpenForUpdate(workRecord.getWorkMonth());
        }
        
        String oldStatus = bpPayment.getStatus();
        if (status.equals(oldStatus)) {
            return;
        }

        if ("支払済".equals(status)) {
            int updated = bpPaymentMapper.update(null, new UpdateWrapper<BpPayment>()
                    .eq("id", id)
                    .eq("status", oldStatus)
                    .set("status", status)
                    .set("paid_date", paidDate != null ? paidDate : LocalDate.now())
                    .setSql("version = version + 1"));
            if (updated == 0) {
                throw BusinessException.of("error.common.optimisticLock");
            }
            // R4.1: 支払済をBP portal組織へ通知（送信失敗は業務を妨げない）
            com.ses.service.portal.PortalNotificationService notification =
                    portalNotificationServiceProvider != null ? portalNotificationServiceProvider.getIfAvailable() : null;
            if (notification != null && bpPayment.getBpCompanyId() != null) {
                try {
                    notification.notifyBpOrganization(bpPayment.getBpCompanyId(), "BP_PAYMENT_PAID",
                            "portal.notification.bpPaymentPaid.subject",
                            "portal.notification.bpPaymentPaid.body",
                            new Object[]{workRecord == null ? "" : workRecord.getWorkMonth()}, "/portal/bp");
                } catch (RuntimeException e) {
                    log.warn("portal通知失敗: type=BP_PAYMENT_PAID bpCompanyId={} error={}",
                            bpPayment.getBpCompanyId(), e.getMessage());
                }
            }
        } else if ("未払".equals(status)) {
            int updated = bpPaymentMapper.update(null, new UpdateWrapper<BpPayment>()
                    .eq("id", id)
                    .eq("status", oldStatus)
                    .set("status", status)
                    .set("paid_date", null)
                    .setSql("version = version + 1"));
            if (updated == 0) {
                throw BusinessException.of("error.common.optimisticLock");
            }
        } else {
            throw BusinessException.of("error.invoice.statusInvalid", status);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void voidInvoice(Long id) {
        // FOR UPDATE で行ロックし入金追加/状態変更と直列化する（R3R-18）。
        Invoice invoice = this.baseMapper.selectOne(new QueryWrapper<Invoice>().eq("id", id).last("FOR UPDATE"));
        if (invoice == null) {
            throw BusinessException.of("error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        assertSalesDataScopeCustomer(invoice.getCustomerId());
        checkClosing(invoice.getBillingMonth());
        List<InvoicePaymentResponse> payments = listPayments(id);
        // 入金行あり、または status=入金済（入金行0件のlegacy完済含む）のどちらでも取消を拒否する。
        if (!payments.isEmpty() || "入金済".equals(invoice.getStatus())) {
            throw BusinessException.of("error.invoice.cancelPaidInvoice");
        }
        invoiceItemMapper.delete(new QueryWrapper<InvoiceItem>().eq("invoice_id", id));
        this.removeById(id);
    }

    @Override
    public com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.invoice.InvoiceListDto> pageForList(
            com.baomidou.mybatisplus.extension.plugins.pagination.Page<Invoice> page,
            com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Invoice> query) {
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<Invoice> source = this.page(page, query);
        java.util.Set<Long> customerIds = source.getRecords().stream()
                .map(Invoice::getCustomerId).filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, String> customerNames = customerIds.isEmpty() ? java.util.Map.of()
                : customerMapper.selectBatchIds(customerIds).stream()
                        .collect(java.util.stream.Collectors.toMap(Customer::getId, Customer::getCompanyName, (a, b) -> a));
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.invoice.InvoiceListDto> result =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(
                        source.getCurrent(), source.getSize(), source.getTotal());
        result.setRecords(source.getRecords().stream()
                .map(invoice -> com.ses.dto.invoice.InvoiceListDto.from(
                        invoice, customerNames.get(invoice.getCustomerId())))
                .toList());
        return result;
    }

    @Override
    public InvoiceDetailDto detail(Long id) {
        Invoice invoice = this.getById(id);
        if (invoice == null) {
            throw BusinessException.of("error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        assertSalesDataScopeCustomer(invoice.getCustomerId());

        Customer customer = customerMapper.selectById(invoice.getCustomerId());
        
        QueryWrapper<InvoiceItem> itemQuery = new QueryWrapper<>();
        itemQuery.eq("invoice_id", id);
        List<InvoiceItem> items = invoiceItemMapper.selectList(itemQuery);

        InvoiceDetailDto dto = new InvoiceDetailDto();
        org.springframework.beans.BeanUtils.copyProperties(invoice, dto);
        dto.setCustomer(customer);
        dto.setItems(items);

        // 適格請求書の記載事項(発行者情報・適用税率)をシステム設定から詰める
        dto.setCompanyName(systemConfigService.getString("company.name", ""));
        dto.setCompanyRegistrationNumber(systemConfigService.getString("company.invoice-registration-number", ""));
        dto.setCompanyAddress(systemConfigService.getString("company.address", ""));
        dto.setCompanyBankInfo(systemConfigService.getString("company.bank-info", ""));
        // 適用税率は保存値(生成時点)を優先し、NULL(本対応以前の既存行)のみ現在設定へフォールバックする。
        BigDecimal rate = invoice.getTaxRate() != null
                ? invoice.getTaxRate()
                : systemConfigService.getDecimal("billing.tax-rate", new BigDecimal("0.10"));
        dto.setTaxRatePercent(rate.multiply(new BigDecimal("100")).stripTrailingZeros().toPlainString());

        return dto;
    }

    /**
     * 営業固有のDataScopeだけを請求書操作へ適用する。
     * マネージャーの履歴請求書はController/SQLの対象月組織scopeで判定する。
     */
    private void assertSalesDataScopeCustomer(Long customerId) {
        if (dataScopeService.isSalesDataScoped()) {
            dataScopeService.assertAllowedCustomer(customerId);
        }
    }

    /** 請求書の全更新経路を、保存済み顧客法人と現在の権威法人へ再束縛する。 */
    private void assertInvoiceLegalEntity(Invoice invoice) {
        if (legalEntityContextService == null || invoice == null
                || invoice.getLegalEntityId() == null || invoice.getCustomerId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        Customer customer = customerMapper.selectById(invoice.getCustomerId());
        if (customer == null || customer.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(invoice.getLegalEntityId());
        legalEntityContextService.assertSame(invoice.getLegalEntityId(), customer.getLegalEntityId());
    }

    /** FOR UPDATEで取得し、直前に法人境界を検証した請求書を更新する。 */
    private boolean updateLoadedInvoice(Invoice invoice) {
        if (invoice == null || invoice.getId() == null || invoice.getLegalEntityId() == null
                || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        assertInvoiceLegalEntity(invoice);
        return super.updateById(invoice);
    }

    /** 入金書込では請求書の対象月時点の組織scopeを必ず先に検証する。 */
    private void assertInvoiceWriteScope(Invoice invoice) {
        if (organizationScopeService == null || organizationScopeService.hasFullAccess()) {
            return;
        }
        LocalDate monthStart = com.ses.common.util.DateUtils.parseYearMonth(invoice.getBillingMonth()).atDay(1);
        if (!organizationScopeService.allowedInvoiceIds(monthStart).contains(invoice.getId())) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
    }



















    @Override
    public java.util.List<com.ses.dto.mail.BulkReminderRowResult> sendReminders(
            java.util.List<Long> invoiceIds, Long templateId, java.time.LocalDate asOf) {
        java.util.List<com.ses.dto.mail.BulkReminderRowResult> results = new java.util.ArrayList<>();
        if (invoiceIds == null || invoiceIds.isEmpty()) {
            return results;
        }
        java.time.LocalDate targetDate = asOf != null ? asOf : legalEntityContextService.requireCurrentDate();

        // 同一リクエスト内の重複IDは冪等にSKIP。各請求は独立の短トランザクションで処理する。
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (Long id : invoiceIds) {
            if (id == null) {
                continue;
            }
            if (!seen.add(id)) {
                results.add(new com.ses.dto.mail.BulkReminderRowResult(
                        id, "SKIPPED", "error.invoice.reminderDuplicate", null));
                continue;
            }
            results.add(sendReminderInShortTx(id, templateId, targetDate));
        }
        return results;
    }

    /** 請求1件分を REQUIRES_NEW で実行し、長トランザクションでメール送信を抱え込まない。 */
    private com.ses.dto.mail.BulkReminderRowResult sendReminderInShortTx(
            Long invoiceId, Long templateId, java.time.LocalDate targetDate) {
        if (transactionManager == null) {
            return sendOneReminderRow(invoiceId, templateId, targetDate);
        }
        org.springframework.transaction.support.TransactionTemplate tx =
                new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return tx.execute(status -> sendOneReminderRow(invoiceId, templateId, targetDate));
    }

    private com.ses.dto.mail.BulkReminderRowResult sendOneReminderRow(
            Long id, Long templateId, java.time.LocalDate targetDate) {
        try {
            Invoice invoice = this.baseMapper.selectById(id);
            if (invoice == null) {
                return new com.ses.dto.mail.BulkReminderRowResult(id, "FAILED", "error.invoice.notFound", null);
            }
            assertInvoiceLegalEntity(invoice);
            assertSalesDataScopeCustomer(invoice.getCustomerId());
            if ("入金済".equals(invoice.getStatus())) {
                return new com.ses.dto.mail.BulkReminderRowResult(
                        id, "SKIPPED", "error.invoice.reminderAlreadyPaid", null);
            }
            if (!InvoiceService.isOverdue(invoice.getStatus(), invoice.getDueDate(), targetDate)) {
                return new com.ses.dto.mail.BulkReminderRowResult(
                        id, "SKIPPED", "error.invoice.reminderNotOverdue", null);
            }
            com.ses.entity.Customer customer = customerMapper.selectById(invoice.getCustomerId());
            if (customer == null) {
                return new com.ses.dto.mail.BulkReminderRowResult(
                        id, "FAILED", "error.invoice.customerNotFound", null);
            }
            String to = customer.getContactEmail();
            if (to == null || to.isBlank()) {
                return new com.ses.dto.mail.BulkReminderRowResult(
                        id, "FAILED", "error.invoice.customerEmailMissing", null);
            }

            BigDecimal paidTotal = BigDecimal.ZERO;
            List<InvoicePayment> payments = invoicePaymentMapper.selectList(
                    new QueryWrapper<InvoicePayment>().eq("invoice_id", id));
            for (InvoicePayment p : payments) {
                paidTotal = paidTotal.add(p.getAmount() != null ? p.getAmount() : BigDecimal.ZERO)
                        .add(p.getFee() != null ? p.getFee() : BigDecimal.ZERO);
            }
            BigDecimal balance = invoice.getTotal().subtract(paidTotal);

            long overdueDays = ChronoUnit.DAYS.between(invoice.getDueDate(), targetDate);
            java.util.Map<String, String> params = new java.util.HashMap<>();
            params.put("invoiceNo", invoice.getInvoiceNo());
            params.put("customerName", customer.getCompanyName());
            params.put("billingMonth", invoice.getBillingMonth());
            params.put("total", invoice.getTotal() != null ? invoice.getTotal().toPlainString() : "0");
            params.put("balance", balance.toPlainString());
            params.put("dueDate", invoice.getDueDate().toString());
            params.put("overdueDays", String.valueOf(overdueDays));

            MailDispatchResult sent = mailService.sendWithTemplate(templateId, params, to, id);
            return new com.ses.dto.mail.BulkReminderRowResult(
                    id, sent.getStatus(), null, sent.getDeliveryId());
        } catch (Exception e) {
            log.warn("一括督促の送信に失敗しました invoiceId={}", id, e);
            // 例外メッセージを画面へ返さない（業務コード / i18n キーのみ）。
            return new com.ses.dto.mail.BulkReminderRowResult(
                    id, "FAILED", reminderFailureReason(e), null);
        }
    }

    /** 業務例外の messageKey（error.*）のみ通し、それ以外は汎用キーへ伏せる。 */
    static String reminderFailureReason(Exception e) {
        if (e instanceof BusinessException be) {
            String key = be.getMessageKey();
            if (key != null && key.startsWith("error.")) {
                return key;
            }
            String message = be.getMessage();
            if (message != null && message.startsWith("error.")) {
                return message;
            }
        }
        return "error.invoice.reminderFailed";
    }
}
