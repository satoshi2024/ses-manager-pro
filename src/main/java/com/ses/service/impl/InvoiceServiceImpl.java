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

    /** 自社向け会計帳簿のスイッチと月締めガード（#1569）。機能スイッチOFF時は既存動作を変えない。 */
    @Autowired(required = false)
    private com.ses.config.gl.GeneralLedgerProperties generalLedgerProperties;

    @Autowired(required = false)
    private com.ses.service.gl.GlPeriodClosingService glPeriodClosingService;

    /** 自動仕訳エンジン（#1570 / #1571）。機能スイッチOFF時は何もしない。 */
    @Autowired(required = false)
    private com.ses.service.gl.GlAutoPostingService glAutoPostingService;

    /** 入金取消・BP未払戻し時に銀行明細の対応づけを外す（#1573）。循環参照を避けるため任意注入。 */
    @Autowired(required = false)
    private com.ses.service.gl.GlBankStatementUnlinkService glBankStatementUnlinkService;

    /** 振込先口座（入金時の既定口座補完・検証用。#1570）。 */
    @Autowired(required = false)
    private com.ses.mapper.IssuerBankAccountMapper issuerBankAccountMapper;

    @Autowired(required = false)
    private com.ses.mapper.ContractMapper contractMapper;

    @Autowired
    private com.ses.service.security.DataScopeService dataScopeService;

    @Autowired
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @Autowired
    private com.ses.mapper.WorkRecordMapper workRecordMapper;

    /** 日次行の未来日判定用（#887）。未配線の単体テストでは判定を省く（本番では配線される）。 */
    @Autowired(required = false)
    private com.ses.mapper.WorkRecordDailyMapper workRecordDailyMapper;

    @Autowired
    private CustomerContactService customerContactService;

    /** 督促雛形の種別検証用（#1217）。未配線の単体テストsliceでは検証を省く（本番では配線される）。 */
    @Autowired(required = false)
    private com.ses.service.EmailTemplateService emailTemplateService;

    /** 発行法人プロフィール（#823）。テストslice等で無い場合はlegacy設定へフォールバックする。 */
    @Autowired(required = false)
    private com.ses.service.IssuerProfileService issuerProfileService;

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

    /** 取り消されていない仕訳がある行を消させない（#1579）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlSourceDeletionGuard glSourceDeletionGuard;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeById(java.io.Serializable id) {
        Invoice current = id == null ? null : baseMapper.selectById(id);
        if (current == null) return false;
        assertInvoiceLegalEntity(current);
        if (glSourceDeletionGuard != null) {
            glSourceDeletionGuard.assertInvoiceDeletable(current.getId());
        }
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

    /**
     * 今日より後の日の日次行を含む実績のBP支払は支払済にできない（#887の縦深防御）。
     * 入力・提出・確定・検収・請求生成のガード導入前に確定まで進んだ既存データが、
     * 支払だけ先行しないよう、請求生成と同じ判定（work_date &gt; 今日）で拒否する。
     * 承認申請時（BpPaymentApprovalAdapter）も同じ判定で早期に拒否する。
     * mapper未配線の単体テストでは判定を省く（本番では配線される）。
     */
    static void assertNoFutureDailyRows(com.ses.mapper.WorkRecordDailyMapper mapper, Long workRecordId,
                                        LocalDate today) {
        if (mapper == null || workRecordId == null) {
            return;
        }
        long futureCount = mapper.selectCount(
                new QueryWrapper<com.ses.entity.WorkRecordDaily>()
                        .eq("work_record_id", workRecordId)
                        .gt("work_date", today));
        if (futureCount > 0) {
            throw BusinessException.of(400, "error.bpPayment.futureDate");
        }
    }

    private void checkClosing(String month) {
        // 締め設定行をロックし confirm と直列化する（締め成立後の請求差分commit防止 / R3R-05）。
        monthlyClosingService.assertOpenForUpdate(month);
    }

    /** 振り替える入金の月が締め済みなら、どの入金のどの月が原因かを付けて断る（#1905）。 */
    private void checkTransferPaymentMonth(Invoice original, InvoicePayment payment) {
        String paidMonth = java.time.YearMonth.from(payment.getPaidDate()).toString();
        try {
            checkClosing(paidMonth);
        } catch (BusinessException e) {
            if (!"error.closing.hardLocked".equals(e.getMessageKey())) {
                throw e;
            }
            throw BusinessException.of(400, "error.invoice.transferPaymentMonthClosed",
                    original.getInvoiceNo() == null ? String.valueOf(original.getId()) : original.getInvoiceNo(),
                    payment.getPaidDate().toString(), paidMonth);
        }
    }

    /**
     * 対象月の翌月以降で最初に開いている月（#858-11 振替先）。
     * 未来月へは振り替えない（まだ来ていない月は請求できない #621 と同じ考え方。
     * 当月まで全て締め済みなら、翌月が来るまで再請求できない）。
     */
    private String nextOpenMonth(String billingMonth) {
        java.time.YearMonth ym = com.ses.common.util.DateUtils.parseYearMonth(billingMonth);
        java.time.YearMonth current = java.time.YearMonth.from(today());
        for (java.time.YearMonth candidate = ym.plusMonths(1);
             !candidate.isAfter(current); candidate = candidate.plusMonths(1)) {
            if (!monthlyClosingService.isClosed(candidate.toString())) {
                return candidate.toString();
            }
        }
        throw BusinessException.of(400, "error.invoice.rebillNoOpenMonth");
    }

    /**
     * 全額返還（返還済）で未請求へ戻った実績ID（#858-11）。
     * 純粋取消（rebill_excluded_flag）の返還は再請求対象にしない。
     */
    private java.util.Set<Long> returnCausedWorkRecordIds(Long customerId, String billingMonth) {
        List<Invoice> returnedOriginals = this.baseMapper.selectList(new QueryWrapper<Invoice>()
                .eq("customer_id", customerId)
                .eq("billing_month", billingMonth)
                .eq("status", "返還済"));
        java.util.Set<Long> ids = new java.util.HashSet<>();
        if (returnedOriginals == null) {
            return ids;
        }
        for (Invoice original : returnedOriginals) {
            boolean excluded = this.baseMapper.selectCount(new QueryWrapper<Invoice>()
                    .eq("original_invoice_id", original.getId())
                    .eq("invoice_type", "RETURN")
                    .eq("rebill_excluded_flag", 1)) > 0;
            if (excluded) {
                continue;
            }
            for (InvoiceItem item : itemsOf(original.getId())) {
                if (item.getWorkRecordId() != null) {
                    ids.add(item.getWorkRecordId());
                }
            }
        }
        return ids;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Invoice generate(Long customerId, String billingMonth) {
        // まだ来ていない月は請求できない。当月は可（#621）。締めロックや採番より前に拒否する。
        com.ses.common.util.DateUtils.assertMonthNotFuture(billingMonth, today(), "error.invoice.futureMonth");
        assertSalesDataScopeCustomer(customerId);
        // 締め済み月は原則請求できない。ただし全額返還で未請求へ戻った実績（返還起因）の
        // 再請求だけは、締め済み月を書き換えず翌開月へ振り替えて請求する（#858-11）。
        // 締め行はロックしたうえで判定し、confirm と直列化する。
        boolean billingMonthClosed = monthlyClosingService.lockAndIsClosed(billingMonth);
        String effectiveBillingMonth = billingMonth;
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
        if (billingMonthClosed) {
            // 振替対象は返還起因の未請求実績だけ。返還と無関係な未請求実績は
            // 締め済み月へも翌開月へも載せず、未請求のまま残す。
            java.util.Set<Long> returnCaused = returnCausedWorkRecordIds(customerId, billingMonth);
            unbilledList = unbilledList == null ? List.of() : unbilledList.stream()
                    .filter(dto -> returnCaused.contains(dto.getWorkRecordId()))
                    .toList();
            if (unbilledList.isEmpty()) {
                throw BusinessException.of(400, "error.closing.hardLocked");
            }
            effectiveBillingMonth = nextOpenMonth(billingMonth);
            // 振替先の月も締め行をロックして未締めを確認する（締め成立との競合防止）。
            checkClosing(effectiveBillingMonth);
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
        // 今日より後の日の行を含む実績は請求できない（#887）。入力・提出・確定・検収の
        // ガード導入前に検収まで進んだ既存データへの最後の縦深防御（未来月の #621 と同じ考え方）。
        if (workRecordDailyMapper != null && !workRecordIds.isEmpty()) {
            long futureCount = workRecordDailyMapper.selectCount(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<com.ses.entity.WorkRecordDaily>()
                            .in("work_record_id", workRecordIds)
                            .gt("work_date", today()));
            if (futureCount > 0) {
                throw BusinessException.of(400, "error.invoice.futureDate");
            }
        }
        List<Long> rowLegalEntities = baseMapper.selectLegalEntityIdsByWorkRecordIds(workRecordIds);
        if (rowLegalEntities == null || rowLegalEntities.size() != workRecordIds.size()
                || rowLegalEntities.stream().anyMatch(java.util.Objects::isNull)
                || rowLegalEntities.stream().distinct().count() != 1
                || !Objects.equals(rowLegalEntities.get(0), legalEntityId)) {
            throw BusinessException.of(403, "LEGAL_ENTITY_MISMATCH");
        }
        // 対象実績行をロックして同時生成を直列化し、ロック後に請求権を再確認する（#824）。
        // 未請求抽出は実績行をロックしないため、二度押し・2人同時では両方が同じ実績を
        // 読んでしまう。2本目は実績ロックで待ち、1本目の請求権を見て409になる。
        // 最後の防壁は明細の active_work_record_id 一意制約（挿入時のDuplicateKey→409）。
        baseMapper.lockWorkRecordsByIds(workRecordIds);
        List<Long> alreadyClaimed = baseMapper.selectActiveClaimWorkRecordIdsForUpdate(workRecordIds);
        if (alreadyClaimed != null && !alreadyClaimed.isEmpty()) {
            throw BusinessException.of(409, "error.invoice.alreadyGenerated");
        }
        long lockedAccepted = baseMapper.lockAcceptedAcceptancesByWorkRecordIds(workRecordIds).size();
        long requiredAcceptance = baseMapper.countAcceptanceRequiredWorkRecords(workRecordIds);
        if (lockedAccepted != requiredAcceptance) {
            throw BusinessException.of(409, "error.invoice.acceptanceChanged");
        }

        // 明細は実績ごとに基本→超過／控除の順（#824）。超過・控除金額は
        // billingAmount との残差で確定し、精算計算（SettlementCalculator#calc）と1円もずらさない。
        java.time.YearMonth ym = com.ses.common.util.DateUtils.parseYearMonth(billingMonth);
        List<InvoiceItem> items = new java.util.ArrayList<>();
        int lineNo = 1;
        for (UnbilledWorkRecordDto dto : unbilledList) {
            for (InvoiceItem item : buildWorkRecordItems(dto, ym)) {
                item.setLineNo(lineNo++);
                items.add(item);
            }
        }

        BigDecimal taxRate = systemConfigService.getDecimal("billing.tax-rate", new BigDecimal("0.10"));
        if (taxRate == null) {
            taxRate = new BigDecimal("0.10");
        }
        RoundingMode roundingMode = taxRoundingMode(
                systemConfigService.getString("billing.tax-rounding-mode", "DOWN"));

        Invoice invoice = new Invoice();
        invoice.setCustomerId(customerId);
        // 法人境界は請求生成時に解決済みの顧客法人をそのまま保存する。
        // request/customer payload由来の値は使わず、後続の公開readでも再利用できる不変の境界とする。
        invoice.setLegalEntityId(legalEntityId);
        // 承認の経路は原価部門の組織を先に見る。実績の原価部門が一つに決まらない請求書には入れない（#1892）。
        invoice.setCostCenterId(baseMapper.selectCommonCostCenterId(workRecordIds));
        invoice.setBillingMonth(effectiveBillingMonth);
        // 生成時点の適用税率・端数処理を保存する(改定後も過去請求書の表示・保存税額が矛盾しないように)。
        invoice.setTaxRate(taxRate);
        invoice.setTaxRoundingMode(roundingMode.name());
        invoice.setInvoiceType("NORMAL");
        // 振替再請求の件名は実績の対象月を出す（請求月は翌開月でも何月分か分かるように）。
        boolean hasDispatch = unbilledList.stream()
                .anyMatch(dto -> "派遣".equals(dto.getContractType()));
        boolean hasNonDispatch = unbilledList.stream()
                .anyMatch(dto -> !"派遣".equals(dto.getContractType()));
        invoice.setSubject(defaultSubject(customer, billingMonth, hasDispatch, hasNonDispatch));
        applyTaxSummary(invoice, recalcTaxSummary(items, taxRate, roundingMode));
        invoice.setStatus("未送付");
        invoice.setIssuedDate(legalEntityContextService.requireCurrentDate());
        invoice.setDueDate(calcDueDate(customer, effectiveBillingMonth,
                systemConfigService.getString("billing.payment-due-rule", "next-month-end")));
        // 発行時点の発行者・振込先・宛名を凍結する（#823/#824）。顧客側の口座上書きが優先。
        freezeSnapshots(invoice, customer);

        insertWithInvoiceNoRetry(invoice, effectiveBillingMonth);

        for (InvoiceItem item : items) {
            item.setInvoiceId(invoice.getId());
            try {
                invoiceItemMapper.insert(item);
            } catch (DuplicateKeyException e) {
                throw BusinessException.of(409, "error.invoice.alreadyGenerated");
            }
        }

        // #1145: 全額返還した原請求書への入金は、再請求したこの請求書へ振り替える。
        // 振り替えないと受け取り済みのお金が返還済請求書に残り、新請求書が全額
        // 未入金になって二重請求・督促の対象になる。
        transferPaymentsFromReturnedOriginals(invoice, workRecordIds);

        return invoice;
    }

    /**
     * 全額返還（返還済）した原請求書の入金を、同じ実績を再請求した新請求書へ
     * 振り替える（#1145）。入金行そのものを移す（複製しない）ため入金合計は
     * 二重にならない。振替額は新請求書の請求総額を上限とし、超える分は
     * 原請求書に残す（返金対象として入金履歴に残る。次に同じ実績群を
     * 再請求したときは残りが振り替わる）。1行の一部だけ振り替える場合は
     * 行を分割し、振込手数料は振替分から先に充てる。銀行入金明細の消込先
     * 請求書も一緒に移す。純粋取消（rebill_excluded）の返還は対象外。
     * 新請求書の状態は「未送付」のままにし（訂正後の請求書を送る必要がある）、
     * 送付承認で「送付済」へ遷移するときに入金状況へ引き直す（changeStatus）。
     *
     * <p>振り替える入金の入金日が属する月が締め済みの場合は、締め済み月の入金行を
     * 書き換えないため再請求ごと拒否する（締めを解除してから再請求する。運用は
     * admin-guide 8.1）。振替を取り消す入口は無く、訂正は返還・再請求の通常手続で行う。</p>
     */
    private void transferPaymentsFromReturnedOriginals(Invoice newInvoice,
                                                       List<Long> workRecordIds) {
        if (newInvoice.getId() == null || workRecordIds == null || workRecordIds.isEmpty()
                || newInvoice.getTotal() == null || newInvoice.getTotal().signum() <= 0) {
            return;
        }
        List<InvoiceItem> priorItems = invoiceItemMapper.selectList(
                new QueryWrapper<InvoiceItem>()
                        .in("work_record_id", workRecordIds)
                        .ne("invoice_id", newInvoice.getId()));
        if (priorItems == null || priorItems.isEmpty()) {
            return;
        }
        List<Long> originalIds = priorItems.stream()
                .map(InvoiceItem::getInvoiceId)
                .filter(java.util.Objects::nonNull)
                .distinct().sorted().toList();
        BigDecimal capacity = newInvoice.getTotal();
        BigDecimal transferred = BigDecimal.ZERO;
        for (Long originalId : originalIds) {
            if (capacity.signum() <= 0) {
                break;
            }
            Invoice original = this.baseMapper.selectOne(new QueryWrapper<Invoice>()
                    .eq("id", originalId)
                    .eq("customer_id", newInvoice.getCustomerId())
                    .eq("status", "返還済")
                    .last("FOR UPDATE"));
            if (original == null) {
                continue;
            }
            boolean excluded = this.baseMapper.selectCount(new QueryWrapper<Invoice>()
                    .eq("original_invoice_id", original.getId())
                    .eq("invoice_type", "RETURN")
                    .eq("rebill_excluded_flag", 1)) > 0;
            if (excluded) {
                continue;
            }
            List<InvoicePayment> payments = invoicePaymentMapper.selectList(
                    new QueryWrapper<InvoicePayment>()
                            .eq("invoice_id", original.getId())
                            .eq("cancelled_flag", 0)
                            .orderByAsc("paid_date", "id"));
            if (payments == null) {
                continue;
            }
            for (InvoicePayment payment : payments) {
                if (capacity.signum() <= 0) {
                    break;
                }
                BigDecimal amount = payment.getAmount() != null ? payment.getAmount() : BigDecimal.ZERO;
                BigDecimal fee = payment.getFee() != null ? payment.getFee() : BigDecimal.ZERO;
                BigDecimal value = amount.add(fee);
                if (value.signum() <= 0) {
                    continue;
                }
                // 締め済み月の入金行は書き換えない。入金日の月の締め行をロックして
                // 確認し、締め済みなら再請求全体を止める（transactionで巻き戻る）。
                if (payment.getPaidDate() != null) {
                    checkTransferPaymentMonth(original, payment);
                }
                BigDecimal moveValue = value.min(capacity);
                String note = "全額返還に伴う入金振替（振替元: "
                        + (original.getInvoiceNo() == null ? original.getId() : original.getInvoiceNo())
                        + "）";
                boolean isPartialTransfer = moveValue.compareTo(value) != 0;
                Long remainderPaymentId = null;
                BigDecimal movedFee = fee;
                BigDecimal movedAmount = amount;
                BigDecimal remAmount = BigDecimal.ZERO;
                BigDecimal remFee = BigDecimal.ZERO;
                if (!isPartialTransfer) {
                    invoicePaymentMapper.update(null, new UpdateWrapper<InvoicePayment>()
                            .eq("id", payment.getId())
                            .set("invoice_id", newInvoice.getId())
                            .set("remarks", appendPaymentNote(payment.getRemarks(), note)));
                } else {
                    // 一部振替: 既存行を振替分として新請求書へ移し、残りを原請求書へ
                    // 新規行で残す（銀行入金明細の消込は既存行＝振替分に付いたまま）。
                    movedFee = fee.min(moveValue);
                    movedAmount = moveValue.subtract(movedFee);
                    remAmount = amount.subtract(movedAmount);
                    remFee = fee.subtract(movedFee);
                    InvoicePayment remainder = new InvoicePayment();
                    remainder.setInvoiceId(original.getId());
                    remainder.setBankAccountId(payment.getBankAccountId());
                    remainder.setCancelledFlag(0);
                    remainder.setPaidDate(payment.getPaidDate());
                    remainder.setAmount(remAmount);
                    remainder.setFee(remFee);
                    remainder.setTransferSourcePaymentId(payment.getId());
                    remainder.setRemarks(appendPaymentNote(payment.getRemarks(),
                            "全額返還後の再請求へ一部振替した残額（振替先: "
                                    + newInvoice.getInvoiceNo() + "）"));
                    invoicePaymentMapper.insert(remainder);
                    remainderPaymentId = remainder.getId();
                    invoicePaymentMapper.update(null, new UpdateWrapper<InvoicePayment>()
                            .eq("id", payment.getId())
                            .set("invoice_id", newInvoice.getId())
                            .set("amount", movedAmount)
                            .set("fee", movedFee)
                            .set("remarks", appendPaymentNote(payment.getRemarks(), note)));
                }
                // #1570 高2 / 中1: 自動仕訳へ請求書間の入金振替（一部振替時は分割再計上情報を含む）を記録する
                if (glAutoPostingService != null && generalLedgerProperties != null && generalLedgerProperties.isEnabled()) {
                    String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
                    String payload = "{\"paymentId\":" + payment.getId()
                            + ",\"oldInvoiceId\":" + original.getId()
                            + ",\"newInvoiceId\":" + newInvoice.getId()
                            + ",\"amount\":\"" + moveValue.toPlainString() + "\""
                            + ",\"movedAmount\":\"" + movedAmount.toPlainString() + "\""
                            + ",\"movedFee\":\"" + movedFee.toPlainString() + "\""
                            + ",\"remAmount\":\"" + remAmount.toPlainString() + "\""
                            + ",\"remFee\":\"" + remFee.toPlainString() + "\""
                            + ",\"bankAccountId\":" + (payment.getBankAccountId() == null ? "null" : payment.getBankAccountId())
                            + ",\"isPartial\":" + isPartialTransfer
                            + ",\"remainderPaymentId\":" + (remainderPaymentId == null ? "null" : remainderPaymentId)
                            + ",\"transferDate\":\"" + (payment.getPaidDate() == null ? "" : payment.getPaidDate()) + "\"}";
                    glAutoPostingService.enqueue(tenantId, newInvoice.getLegalEntityId(),
                            com.ses.service.gl.GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER,
                            newInvoice.getId(),
                            "XFER:" + payment.getId() + ":" + original.getId(),
                            payment.getPaidDate(), payload,
                            com.ses.common.util.SecurityUtils.currentUserId());
                }
                if (bankDepositMapper != null) {
                    bankDepositMapper.update(null,
                            new UpdateWrapper<com.ses.entity.BankDeposit>()
                                    .eq("matched_payment_id", payment.getId())
                                    .set("matched_invoice_id", newInvoice.getId()));
                }
                capacity = capacity.subtract(moveValue);
                transferred = transferred.add(moveValue);
            }
        }
        if (transferred.signum() > 0) {
            auditInvoiceChange("POST", newInvoice.getId(), "INVOICE_PAYMENT_TRANSFER");
        }
    }

    /** 入金備考へ振替注記を足す（remarks は VARCHAR(300)）。 */
    private static String appendPaymentNote(String remarks, String note) {
        String combined = remarks == null || remarks.isBlank() ? note : remarks.trim() + " / " + note;
        return combined.length() > 300 ? combined.substring(0, 300) : combined;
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


    // ===== #824 明細・税・snapshot =====

    private static final com.fasterxml.jackson.databind.ObjectMapper SNAPSHOT_JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * 税率別集計。subtotal は対象外・非課税を含む税抜合計、tax は税率ごとに1回だけ端数処理した税額の合計。
     * exemptAmount は既存列・帳票互換のための「対象外（不課税）＋非課税」合計で、
     * 内訳は outOfScopeAmount（明細 EXEMPT）／nonTaxableAmount（明細 NONTAX）に分けて保持する（#1682）。
     * 課税売上割合では非課税売上だけが分母に入るため、この2つを混ぜて記録してはならない。
     */
    record TaxSummary(BigDecimal subtotal, BigDecimal tax, BigDecimal total,
                      BigDecimal taxable10, BigDecimal tax10,
                      BigDecimal taxable8, BigDecimal tax8, BigDecimal exemptAmount,
                      BigDecimal outOfScopeAmount, BigDecimal nonTaxableAmount) {
    }

    /**
     * 明細から税率別集計を再計算する共通処理（生成・手入力行・返還で共用）。
     * 消費税は税率ごとの対価合計に対して1回だけ端数処理する（明細ごとには計算しない）。
     * 税区分が無い旧明細は10%区分として扱うが、既存請求書の再計算には使わない。
     */
    static TaxSummary recalcTaxSummary(List<InvoiceItem> items, BigDecimal rate10, RoundingMode mode) {
        BigDecimal taxable10 = BigDecimal.ZERO;
        BigDecimal taxable8 = BigDecimal.ZERO;
        // #1682: EXEMPT は画面表示どおり対象外（不課税）、NONTAX は非課税。混ぜない。
        BigDecimal outOfScope = BigDecimal.ZERO;
        BigDecimal nonTaxable = BigDecimal.ZERO;
        if (items != null) {
            for (InvoiceItem item : items) {
                BigDecimal amount = item.getAmount() != null ? item.getAmount() : BigDecimal.ZERO;
                String category = item.getTaxCategory() != null ? item.getTaxCategory() : "10";
                switch (category) {
                    case "8R" -> taxable8 = taxable8.add(amount);
                    case "EXEMPT" -> outOfScope = outOfScope.add(amount);
                    case "NONTAX" -> nonTaxable = nonTaxable.add(amount);
                    default -> taxable10 = taxable10.add(amount);
                }
            }
        }
        BigDecimal exempt = outOfScope.add(nonTaxable);
        BigDecimal effectiveRate = rate10 != null ? rate10 : new BigDecimal("0.10");
        RoundingMode effectiveMode = mode != null ? mode : RoundingMode.DOWN;
        BigDecimal tax10 = taxable10.multiply(effectiveRate).setScale(0, effectiveMode);
        BigDecimal tax8 = taxable8.multiply(new BigDecimal("0.08")).setScale(0, effectiveMode);
        BigDecimal subtotal = taxable10.add(taxable8).add(exempt);
        BigDecimal tax = tax10.add(tax8);
        return new TaxSummary(subtotal, tax, subtotal.add(tax),
                taxable10, tax10, taxable8, tax8, exempt, outOfScope, nonTaxable);
    }

    private static void applyTaxSummary(Invoice invoice, TaxSummary summary) {
        invoice.setSubtotal(summary.subtotal());
        invoice.setTax(summary.tax());
        invoice.setTotal(summary.total());
        invoice.setTaxable10(summary.taxable10());
        invoice.setTax10(summary.tax10());
        invoice.setTaxable8(summary.taxable8());
        invoice.setTax8(summary.tax8());
        invoice.setExemptAmount(summary.exemptAmount());
    }

    /** billing.tax-rounding-mode（DOWN既定／HALF_UP／UP）。不正値は既定の切捨てへ倒す。 */
    static RoundingMode taxRoundingMode(String value) {
        if (value == null) {
            return RoundingMode.DOWN;
        }
        return switch (value.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "HALF_UP" -> RoundingMode.HALF_UP;
            case "UP" -> RoundingMode.UP;
            default -> RoundingMode.DOWN;
        };
    }

    /** 件名の既定値「{対象月}分 {顧客の既定件名 or 業務委託料}」。 */
    static String defaultSubject(Customer customer, String billingMonth) {
        return defaultSubject(customer, billingMonth, false, true);
    }

    /**
     * 件名の既定値（#1129）。派遣契約の対価は派遣料金なので、派遣だけなら
     * 「派遣料金」、派遣と準委任等が混ざるなら「業務委託料・派遣料金」とし、
     * 業務委託だけと読める件名にしない。顧客の既定件名が明示設定されていれば
     * それを尊重するが、既定件名自体が「業務委託料」のときに派遣が混ざる場合は
     * 「・派遣料金」を補う。
     */
    static String defaultSubject(Customer customer, String billingMonth,
                                 boolean hasDispatch, boolean hasNonDispatch) {
        java.time.YearMonth ym = com.ses.common.util.DateUtils.parseYearMonth(billingMonth);
        String configured = customer != null && customer.getDefaultSubject() != null
                && !customer.getDefaultSubject().isBlank()
                ? customer.getDefaultSubject().trim() : null;
        String base;
        if (configured != null) {
            base = hasDispatch && "業務委託料".equals(configured)
                    ? (hasNonDispatch ? "業務委託料・派遣料金" : "派遣料金")
                    : configured;
        } else if (hasDispatch && hasNonDispatch) {
            base = "業務委託料・派遣料金";
        } else if (hasDispatch) {
            base = "派遣料金";
        } else {
            base = "業務委託料";
        }
        String subject = ym.getYear() + "年" + ym.getMonthValue() + "月分 " + base;
        return subject.length() > 200 ? subject.substring(0, 200) : subject;
    }

    /**
     * 支払期限。顧客の支払サイト（支払月オフセット・支払日、月末=99）が
     * 設定されていればそちらを優先し、無ければ従来の billing.payment-due-rule を使う。
     * 締め日（payment_closing_day）は月単位請求の期限計算には使わない仕様
     * （画面にも入力欄を出さない。列は互換のため残し、既存値は編集で消さない）。
     * 支払月と支払日は対で設定する検証を保存時に行うため、片方だけの値で
     * 全体ルールへ黙って戻ることはない。
     */
    static LocalDate calcDueDate(Customer customer, String billingMonth, String rule) {
        if (customer != null && customer.getPaymentDay() != null
                && customer.getPaymentMonthOffset() != null) {
            java.time.YearMonth ym = com.ses.common.util.DateUtils.parseYearMonth(billingMonth)
                    .plusMonths(customer.getPaymentMonthOffset());
            int day = customer.getPaymentDay();
            return day >= 99 || day > ym.lengthOfMonth() ? ym.atEndOfMonth() : ym.atDay(Math.max(1, day));
        }
        return calcDueDate(billingMonth, rule);
    }

    /** 派遣契約か（#1129）。契約種別が引けない旧実績は従来どおり業務委託料扱い。 */
    static boolean isDispatch(UnbilledWorkRecordDto dto) {
        return dto != null && "派遣".equals(dto.getContractType());
    }

    /**
     * 実績1件から基本行＋超過／控除行を作る。基本は月額単価、超過・控除金額は
     * billingAmount との残差（精算計算と1円一致）。精算幅が無い契約は基本行だけ。
     */
    static List<InvoiceItem> buildWorkRecordItems(UnbilledWorkRecordDto dto, java.time.YearMonth ym) {
        BigDecimal billingAmount = dto.getBillingAmount() != null ? dto.getBillingAmount() : BigDecimal.ZERO;
        // #864: イニシャル未設定でも「- 様」にせず、カナ／氏名の先頭1文字＋「.」へ倒す。
        String resolvedEngineer = com.ses.common.form.EngineerDisplayNames.of(
                dto.getEngineerInitialName(), dto.getEngineerNameKana(), dto.getEngineerName());
        String engineer = resolvedEngineer != null ? resolvedEngineer : "-";
        // 内訳（基本+超過/控除）に分けるのは、精算幅と適用単価の両方がある場合だけ。
        // 適用単価が無い旧実績は内訳を推測せず基本行1行（=billingAmount）にする
        // （金額0の超過/控除行を印字しないため。合計は常時billingAmountに一致する）。
        boolean hasRange = dto.getSettlementHoursMin() != null && dto.getSettlementHoursMax() != null
                && dto.getSettlementHoursMin().signum() > 0 && dto.getSettlementHoursMax().signum() > 0
                && dto.getActualHours() != null && dto.getSellingPrice() != null;
        // 基本行は実績保存時に固定した適用単価（sellingPriceはapplied優先で解決済み）。
        // 適用単価が無い旧実績で現在の単価とbillingAmountが食い違う場合は、明細合計を
        // billingAmountへ一致させるため基本行1行（=billingAmount）へ倒す（下の残差判定）。
        BigDecimal baseAmount = hasRange ? dto.getSellingPrice() : billingAmount;
        BigDecimal residual = billingAmount.subtract(baseAmount);
        // #828: 超過・控除の導出と明細表示は精算単位で丸めた後の時間を使う
        // （実績保存時の精算計算・作業報告書と一致させる。丸めで幅内に入れば行を作らない）。
        BigDecimal settledHours = com.ses.service.billing.SettlementCalculator
                .roundToUnit(dto.getActualHours(), dto.getSettlementUnitMinutes());
        BigDecimal overHours = hasRange && dto.getOverHours() != null && dto.getOverHours().signum() > 0
                ? dto.getOverHours()
                : hasRange && settledHours.compareTo(dto.getSettlementHoursMax()) > 0
                        ? settledHours.subtract(dto.getSettlementHoursMax()) : null;
        BigDecimal underHours = hasRange && dto.getUnderHours() != null && dto.getUnderHours().signum() > 0
                ? dto.getUnderHours()
                : hasRange && settledHours.compareTo(dto.getSettlementHoursMin()) < 0
                        ? dto.getSettlementHoursMin().subtract(settledHours) : null;
        boolean residualFits = (overHours != null && residual.signum() >= 0)
                || (underHours != null && residual.signum() <= 0)
                || (overHours == null && underHours == null && residual.signum() == 0);
        if (!residualFits) {
            // 精算幅の内側なのに残差がある／残差の符号が超過・控除と逆: 単価がずれている。
            // 誤った内訳を印字せず、基本行=billingAmountの1行にする。
            baseAmount = billingAmount;
            residual = BigDecimal.ZERO;
            overHours = null;
            underHours = null;
        }

        LocalDate periodFrom = ym.atDay(1);
        LocalDate periodTo = ym.atEndOfMonth();
        if (dto.getContractStartDate() != null && dto.getContractStartDate().isAfter(periodFrom)) {
            periodFrom = dto.getContractStartDate();
        }
        if (dto.getContractEndDate() != null && dto.getContractEndDate().isBefore(periodTo)) {
            periodTo = dto.getContractEndDate();
        }

        List<InvoiceItem> result = new java.util.ArrayList<>();
        InvoiceItem base = new InvoiceItem();
        base.setWorkRecordId(dto.getWorkRecordId());
        // 二重請求防止の請求権は基本行だけが持つ（超過/控除行はNULL。#824）。
        base.setActiveWorkRecordId(dto.getWorkRecordId());
        base.setLineType("BASE");
        base.setItemName(isDispatch(dto) ? "派遣料金（基本）" : "SES業務委託料（基本）");
        base.setDetailText(workDetailText(dto));
        base.setQuantity(BigDecimal.ONE);
        base.setUnit("式");
        base.setUnitPrice(baseAmount);
        base.setTaxCategory("10");
        base.setEngineerDisplayName(engineer);
        base.setWorkPeriodFrom(periodFrom);
        base.setWorkPeriodTo(periodTo);
        base.setActualHours(settledHours);
        base.setSettlementMin(dto.getSettlementHoursMin());
        base.setSettlementMax(dto.getSettlementHoursMax());
        base.setAmount(baseAmount);
        // description（会計連携・互換用）には従来どおり要員名も残す。帳票描画は専用列を使う（#863）。
        base.setDescription(truncateDescription(base.getItemName() + " " + engineer + " 様"
                + (dto.getProjectName() != null ? " / " + dto.getProjectName() : "")));
        result.add(base);

        if (!hasRange) {
            return result;
        }
        if (overHours != null) {
            BigDecimal unitPrice = dto.getOverUnitPrice() != null ? dto.getOverUnitPrice()
                    : fallbackUnitPrice(dto, baseAmount, settledHours, true);
            result.add(settlementItem(dto, engineer, "OVER",
                    isDispatch(dto) ? "派遣料金（超過精算）" : "超過精算",
                    "実績 " + formatHours(settledHours) + " − 上限 "
                            + formatHours(dto.getSettlementHoursMax()),
                    overHours, unitPrice, residual, periodFrom, periodTo, settledHours));
        } else if (underHours != null) {
            BigDecimal unitPrice = dto.getUnderUnitPrice() != null ? dto.getUnderUnitPrice()
                    : fallbackUnitPrice(dto, baseAmount, settledHours, false);
            // 控除行の単価はマイナス、金額は残差（負）。
            result.add(settlementItem(dto, engineer, "UNDER",
                    isDispatch(dto) ? "派遣料金（控除精算）" : "控除精算",
                    "下限 " + formatHours(dto.getSettlementHoursMin()) + " − 実績 "
                            + formatHours(settledHours),
                    underHours, unitPrice.negate(), residual, periodFrom, periodTo, settledHours));
        }
        return result;
    }

    /**
     * 実績に内訳単価が無い旧実績の単価 fallback（#858）。
     * 契約の精算方式（中間割・直接指定を含む）で実績保存時と同じ内訳単価を算出する。
     */
    private static BigDecimal fallbackUnitPrice(UnbilledWorkRecordDto dto, BigDecimal baseAmount,
                                                BigDecimal settledHours, boolean over) {
        com.ses.service.billing.SettlementCalculator.Breakdown breakdown =
                com.ses.service.billing.SettlementCalculator.breakdown(
                        baseAmount, dto.getSettlementHoursMin(), dto.getSettlementHoursMax(),
                        settledHours,
                        com.ses.service.billing.SettlementMethod.parseOrUpDown(
                                dto.getContractSettlementMethod()),
                        dto.getContractOverUnitPrice(), dto.getContractUnderUnitPrice());
        BigDecimal unitPrice = over ? breakdown.overUnitPrice() : breakdown.underUnitPrice();
        if (unitPrice != null) {
            return unitPrice;
        }
        // 方式で算出できない場合（直接指定単価の欠落等）は従来の上下割表示へ倒す。
        BigDecimal divisor = over ? dto.getSettlementHoursMax() : dto.getSettlementHoursMin();
        return baseAmount.divide(divisor, 2, RoundingMode.HALF_UP);
    }

    private static InvoiceItem settlementItem(UnbilledWorkRecordDto dto, String engineer, String lineType,
                                              String itemName, String detailText, BigDecimal hours,
                                              BigDecimal unitPrice, BigDecimal amount,
                                              LocalDate periodFrom, LocalDate periodTo,
                                              BigDecimal settledHours) {
        InvoiceItem item = new InvoiceItem();
        item.setWorkRecordId(dto.getWorkRecordId());
        item.setLineType(lineType);
        item.setItemName(itemName);
        item.setDetailText(detailText);
        item.setQuantity(hours);
        item.setUnit("h");
        item.setUnitPrice(unitPrice);
        item.setTaxCategory("10");
        item.setEngineerDisplayName(engineer);
        item.setWorkPeriodFrom(periodFrom);
        item.setWorkPeriodTo(periodTo);
        item.setActualHours(settledHours);
        item.setSettlementMin(dto.getSettlementHoursMin());
        item.setSettlementMax(dto.getSettlementHoursMax());
        item.setAmount(amount);
        item.setDescription(truncateDescription(itemName + " " + engineer + " 様"
                + (dto.getProjectName() != null ? " / " + dto.getProjectName() : "")));
        return item;
    }

    /**
     * 基本行の detail_text。#863: 作業期間・実績時間・精算幅は専用列
     * （work_period_from/to・actual_hours・settlement_min/max）から描画するため
     * ここへ埋め込まない。案件名だけを補足として残す。
     */
    private static String workDetailText(UnbilledWorkRecordDto dto) {
        return dto.getProjectName() != null && !dto.getProjectName().isBlank()
                ? "案件: " + dto.getProjectName().trim() : null;
    }

    private static String formatHours(BigDecimal hours) {
        return hours == null ? "" : hours.setScale(2, RoundingMode.HALF_UP).toPlainString() + "h";
    }

    private static String truncateSubject(String text) {
        return text != null && text.length() > 200 ? text.substring(0, 200) : text;
    }

    private static String truncateDescription(String text) {
        return text != null && text.length() > 300 ? text.substring(0, 300) : text;
    }

    /**
     * 発行時点の発行者・振込先・宛名を凍結する。振込先は顧客側の上書きを優先し、
     * 実効口座を bank_account_snapshot_json（IssuerSnapshotの口座項目だけのJSON）へ残す。
     */
    private void freezeSnapshots(Invoice invoice, Customer customer) {
        com.ses.dto.form.IssuerSnapshot issuer = issuerProfileService != null
                ? issuerProfileService.resolve(invoice.getLegalEntityId(), "INVOICE") : null;
        if (issuer != null && customer != null && hasBankOverride(customer)) {
            // 顧客側の口座上書きを実効口座としてsnapshotへ入れる。上書きがある場合は
            // 顧客側の5項目だけを使い、発行法人の既定口座と項目単位で混ぜない
            // （実在しない組合せを印字しないため。空欄は空欄のまま）。
            issuer = new com.ses.dto.form.IssuerSnapshot(
                    issuer.legalEntityId(), issuer.legalName(), issuer.postalCode(),
                    issuer.addressLine1(), issuer.addressLine2(), issuer.phone(), issuer.fax(),
                    issuer.representativeTitle(), issuer.representativeName(),
                    issuer.registrationNumber(),
                    trimToNull(customer.getBankNameOverride()),
                    trimToNull(customer.getBranchNameOverride()),
                    trimToNull(customer.getAccountTypeOverride()),
                    trimToNull(customer.getAccountNumberOverride()),
                    trimToNull(customer.getAccountHolderKanaOverride()),
                    null,
                    issuer.logoDocumentId(), issuer.sealDocumentId(), issuer.defaultRemarks(),
                    issuer.staffName(), issuer.logoVersionNo(), issuer.sealVersionNo());
        }
        if (issuer != null) {
            String json = issuerProfileService.toJson(issuer);
            invoice.setIssuerSnapshotJson(json);
            // 振込先snapshotも同じ形（IssuerSnapshot）で残す。
            invoice.setBankAccountSnapshotJson(json);
        }
        com.ses.dto.form.AddresseeSnapshot addressee = resolveAddressee(customer, invoice.getIssuedDate());
        if (addressee != null) {
            invoice.setBillingContactSnapshotJson(toSnapshotJson(addressee));
        }
    }
    private static boolean hasBankOverride(Customer customer) {
        return customer != null && (isNonBlank(customer.getBankNameOverride())
                || isNonBlank(customer.getBranchNameOverride())
                || isNonBlank(customer.getAccountTypeOverride())
                || isNonBlank(customer.getAccountNumberOverride())
                || isNonBlank(customer.getAccountHolderKanaOverride()));
    }

    private static boolean isNonBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String trimToNull(String value) {
        return isNonBlank(value) ? value.trim() : null;
    }

    private static String firstNonBlank(String first, String second) {
        return isNonBlank(first) ? first.trim() : isNonBlank(second) ? second : null;
    }

    /** 請求役割を持つ有効な顧客担当者（主担当優先）を宛名snapshotにする。無ければ null。 */
    private com.ses.dto.form.AddresseeSnapshot resolveAddressee(Customer customer, LocalDate asOf) {
        if (customer == null || customerContactService == null) {
            return null;
        }
        List<com.ses.dto.customer.CustomerContactDto> candidates;
        try {
            candidates = customerContactService.recipientCandidates(customer.getId(),
                    asOf != null ? asOf : today(), "請求");
        } catch (BusinessException e) {
            // recipientCandidates は CRM scope（基準日=今日）でも判定するため、請求生成側の
            // scope（営業担当・対象月の組織）で通ってもここで拒否されうる。宛名snapshotは
            // 補助情報なので、拒否されたら会社名＋御中へ倒し、請求生成自体は止めない
            // （担当者情報は出さないので漏洩にはならない）。
            log.warn("[請求書] 請求先担当者を取得できませんでした（会社名宛名で生成）: customerId={} error={}",
                    customer.getId(), e.getMessage());
            return null;
        }
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        com.ses.dto.customer.CustomerContactDto contact = candidates.stream()
                .sorted(Comparator.comparingInt(
                        c -> Integer.valueOf(1).equals(c.getPrimaryFlag()) ? 0 : 1))
                .findFirst().orElse(null);
        if (contact == null || !isNonBlank(contact.getName())) {
            return null;
        }
        return new com.ses.dto.form.AddresseeSnapshot(customer.getCompanyName(),
                contact.getDepartment(), contact.getName(), null, customer.getAddress());
    }

    private static String toSnapshotJson(Object value) {
        try {
            return SNAPSHOT_JSON.writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("snapshotのJSON化に失敗しました", e);
        }
    }

    private static com.ses.dto.form.AddresseeSnapshot parseAddressee(String json) {
        if (!isNonBlank(json)) {
            return null;
        }
        try {
            return SNAPSHOT_JSON.readValue(json, com.ses.dto.form.AddresseeSnapshot.class);
        } catch (Exception e) {
            return null;
        }
    }

    /** bank_account_snapshot_json（IssuerSnapshotと同じ形）の口座を発行者snapshotへ反映する。 */
    private com.ses.dto.form.IssuerSnapshot applyBankSnapshot(
            com.ses.dto.form.IssuerSnapshot issuer, String bankSnapshotJson) {
        if (issuer == null || !isNonBlank(bankSnapshotJson) || issuerProfileService == null) {
            return issuer;
        }
        com.ses.dto.form.IssuerSnapshot bank = issuerProfileService.fromJson(bankSnapshotJson);
        if (bank == null) {
            return issuer;
        }
        return new com.ses.dto.form.IssuerSnapshot(
                issuer.legalEntityId(), issuer.legalName(), issuer.postalCode(),
                issuer.addressLine1(), issuer.addressLine2(), issuer.phone(), issuer.fax(),
                issuer.representativeTitle(), issuer.representativeName(), issuer.registrationNumber(),
                bank.bankName(), bank.branchName(), bank.accountType(), bank.accountNumber(),
                bank.accountHolderKana(), bank.bankInfoLegacy(),
                issuer.logoDocumentId(), issuer.sealDocumentId(), issuer.defaultRemarks(),
                issuer.staffName(), issuer.logoVersionNo(), issuer.sealVersionNo());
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
    // 月次締めの行を押さえる（INSERT … ON DUPLICATE KEY UPDATE・FOR UPDATE）ため、MySQLが断る readOnly にしない（#1894）。
    @Transactional(rollbackFor = Exception.class)
    public void validateApprovalRequest(Long id, String operation, String status) {
        Invoice invoice = this.baseMapper.selectById(id);
        if (invoice == null) {
            throw BusinessException.of("error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        assertSalesDataScopeCustomer(invoice.getCustomerId());
        if ("void".equals(operation)) {
            checkClosing(invoice.getBillingMonth());
            assertVoidable(invoice);
            return;
        }
        assertNotReturned(invoice);
        checkClosing(invoice.getBillingMonth());
        assertStatusTransition(invoice.getStatus(), status);
    }

    private void assertNotReturned(Invoice invoice) {
        if ("返還済".equals(invoice.getStatus())) {
            throw BusinessException.of(409, "error.invoice.returnedInvoiceLocked");
        }
    }

    /**
     * 手動の状態変更は 未送付⇔送付済 だけ。完済（入金済）からの変更も、
     * 入金済/一部入金 への変更も拒否する（入金行の登録/削除でのみ表現する）。
     */
    private void assertStatusTransition(String oldStatus, String status) {
        if (status == null || !ALLOWED.getOrDefault(oldStatus, Set.of()).contains(status)) {
            throw BusinessException.of("error.invoice.statusTransitionInvalid", oldStatus, status);
        }
    }

    /** 取消できるのは、入金が無い未送付の請求書だけ。 */
    private void assertVoidable(Invoice invoice) {
        // 入金行あり、または status=入金済（入金行0件のlegacy完済含む）のどちらでも取消を拒否する。
        if (!listPaymentsInternal(invoice.getId()).isEmpty() || "入金済".equals(invoice.getStatus())) {
            throw BusinessException.of("error.invoice.cancelPaidInvoice");
        }
        // 取消は未送付のみ（#824）。送付済以降の減額・取消は返還請求書で扱う。
        if (!"未送付".equals(invoice.getStatus())) {
            throw BusinessException.of(409, "error.invoice.voidNotAllowed");
        }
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
        assertNotReturned(invoice);
        checkClosing(invoice.getBillingMonth());
        String oldStatus = invoice.getStatus();
        assertStatusTransition(oldStatus, status);

        // #1145: 全額返還から振り替えた入金を持つ再請求書は、送付前は「未送付」の
        // ままにし、送付の遷移で入金状況（一部入金／入金済）へ引き直す。
        // 入金が無い通常の請求書では従来どおり「送付済」になる。
        String effectiveStatus = status;
        if ("送付済".equals(status)) {
            BigDecimal paidTotal = sumPaid(id);
            if (paidTotal.signum() > 0) {
                effectiveStatus = resolvePaymentStatus(paidTotal, effectiveTotal(invoice),
                        "送付済", returnedTotal(id).signum() != 0);
            }
        }
        invoice.setStatus(effectiveStatus);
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
        // #1570: 自動仕訳の依頼を記録（送付済=計上、送付取消=反対仕訳。スイッチOFF時はno-op）
        if (glAutoPostingService != null && generalLedgerProperties != null && generalLedgerProperties.isEnabled()) {
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
            Long actorId = com.ses.common.util.SecurityUtils.currentUserId();
            boolean isReturn = "RETURN".equals(invoice.getInvoiceType());
            if ("送付済".equals(status)) {
                glAutoPostingService.enqueue(tenantId, invoice.getLegalEntityId(),
                        isReturn ? com.ses.service.gl.GlAutoPostingService.SRC_INVOICE_RETURN
                                : com.ses.service.gl.GlAutoPostingService.SRC_INVOICE,
                        invoice.getId(),
                        isReturn ? com.ses.service.gl.GlAutoPostingService.EVT_INVOICE_RETURN_SENT
                                : com.ses.service.gl.GlAutoPostingService.EVT_INVOICE_SENT,
                        invoice.getIssuedDate(), null, actorId);
            } else if ("未送付".equals(status) && "送付済".equals(oldStatus)) {
                glAutoPostingService.enqueue(tenantId, invoice.getLegalEntityId(),
                        isReturn ? com.ses.service.gl.GlAutoPostingService.SRC_INVOICE_RETURN
                                : com.ses.service.gl.GlAutoPostingService.SRC_INVOICE,
                        invoice.getId(),
                        com.ses.service.gl.GlAutoPostingService.EVT_INVOICE_UNSENT,
                        invoice.getIssuedDate(), null, actorId);
            }
        }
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
                } catch (org.springframework.dao.PessimisticLockingFailureException lock) {
                    // GL-R01: 業務トランザクションが巻き戻っているため、補助処理の失敗として続けない
                    throw lock;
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
        if ("返還済".equals(invoice.getStatus())) {
            throw BusinessException.of(409, "error.invoice.returnedInvoiceLocked");
        }
        // #1862: 入金の画面を開いたまま「未送付」へ戻された請求書には入金させない
        // （売上の仕訳が取り消されたまま入金だけが残り、売掛金がマイナスになる）。
        if ("未送付".equals(invoice.getStatus())) {
            throw BusinessException.of(409, "error.invoice.paymentNotSent");
        }
        // 返還請求書（負の請求）への入金は概念が無いため拒否する（#824）。
        if ("RETURN".equals(invoice.getInvoiceType())
                || (invoice.getTotal() != null && invoice.getTotal().signum() < 0)) {
            throw BusinessException.of(409, "error.invoice.returnPaymentNotAllowed");
        }
        if ("入金済".equals(invoice.getStatus()) && listPaymentsInternal(invoiceId).isEmpty()) {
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
        // #1569: 会計帳簿スイッチON時のみ、業務月次締めと会計の月締めの両方を検証する。
        assertPaymentMonthOpen(invoice, request.getPaidDate());

        BigDecimal existingPaid = sumPaid(invoiceId);
        BigDecimal newTotal = existingPaid.add(request.getAmount()).add(fee);
        // 過入金拒否: 既存合計 + 新規(amount+fee) > 実効請求額（原請求額＋返還額。#858-10）。
        // 部分返還後は返還分を差し引いた残額までしか入金できない。
        if (newTotal.compareTo(effectiveTotal(invoice)) > 0) {
            throw BusinessException.of("error.invoice.overPayment");
        }

        Long resolvedBankAccountId = resolvePaymentBankAccountId(invoice.getLegalEntityId(), request.getBankAccountId());
        InvoicePayment payment = new InvoicePayment();
        payment.setInvoiceId(invoiceId);
        payment.setAmount(request.getAmount());
        payment.setFee(fee);
        payment.setBankAccountId(resolvedBankAccountId);
        payment.setPaidDate(request.getPaidDate());
        payment.setRemarks(request.getRemarks());
        payment.setCancelledFlag(0);
        invoicePaymentMapper.insert(payment);

        recalcPaymentStatus(invoice);
        // #1570: 入金仕訳依頼（スイッチOFF時はno-op）
        if (glAutoPostingService != null && generalLedgerProperties != null && generalLedgerProperties.isEnabled()) {
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
            glAutoPostingService.enqueue(tenantId, invoice.getLegalEntityId(),
                    com.ses.service.gl.GlAutoPostingService.SRC_INVOICE_PAYMENT,
                    payment.getId(),
                    com.ses.service.gl.GlAutoPostingService.EVT_INVOICE_PAYMENT_RECEIVED,
                    payment.getPaidDate(), null, com.ses.common.util.SecurityUtils.currentUserId());
        }
        return mapToResponse(payment);
    }

    private Long resolvePaymentBankAccountId(Long legalEntityId, Long requestedId) {
        if (issuerBankAccountMapper == null) {
            return requestedId;
        }
        if (requestedId != null) {
            com.ses.entity.IssuerBankAccount account = issuerBankAccountMapper.selectById(requestedId);
            if (account == null || (legalEntityId != null && !Objects.equals(legalEntityId, account.getLegalEntityId()))) {
                throw BusinessException.of(400, "error.common.invalidParameter");
            }
            return account.getId();
        }
        if (legalEntityId == null) {
            return null;
        }
        com.ses.entity.IssuerBankAccount def = issuerBankAccountMapper.selectOne(
                new QueryWrapper<com.ses.entity.IssuerBankAccount>()
                        .eq("legal_entity_id", legalEntityId)
                        .eq("default_flag", 1)
                        .last("LIMIT 1"));
        return def == null ? null : def.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.dto.invoice.InvoicePaymentDeleteResult deletePayment(Long invoiceId, Long paymentId) {
        return deletePayment(invoiceId, paymentId, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public com.ses.dto.invoice.InvoicePaymentDeleteResult deletePayment(Long invoiceId, Long paymentId, String reason) {
        Invoice invoice = this.baseMapper.selectOne(new QueryWrapper<Invoice>().eq("id", invoiceId).last("FOR UPDATE"));
        if (invoice == null) {
            throw BusinessException.of("error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        assertSalesDataScopeCustomer(invoice.getCustomerId());
        if ("返還済".equals(invoice.getStatus())) {
            throw BusinessException.of(409, "error.invoice.returnedInvoiceLocked");
        }
        if ("入金済".equals(invoice.getStatus()) && listPaymentsInternal(invoiceId).isEmpty()) {
            throw BusinessException.of("error.invoice.legacyPaidData");
        }
        InvoicePayment payment = invoicePaymentMapper.selectById(paymentId);
        if (payment == null || !invoiceId.equals(payment.getInvoiceId())
                || Integer.valueOf(1).equals(payment.getCancelledFlag())) {
            throw BusinessException.of("error.invoice.paymentNotFound");
        }
        // #1569: 会計帳簿スイッチON時のみ、業務月次締めと会計の月締めの両方を検証する。
        assertPaymentMonthOpen(invoice, payment.getPaidDate());
        List<com.ses.entity.BankDeposit> releasedDeposits = releaseBankDeposit(paymentId);
        // #1570: 消込済み入金は物理削除せず非破壊取消（履歴・証跡・仕訳逆リンクを保持）
        String trimmedReason = reason == null || reason.isBlank() ? null : reason.trim();
        if (trimmedReason != null && trimmedReason.length() > 300) {
            trimmedReason = trimmedReason.substring(0, 300);
        }
        Long actorId = com.ses.common.util.SecurityUtils.currentUserId();
        java.time.LocalDateTime now = java.time.LocalDateTime.now(
                clock != null ? clock : java.time.Clock.system(java.time.ZoneId.of("Asia/Tokyo")));
        invoicePaymentMapper.update(null, new UpdateWrapper<InvoicePayment>()
                .eq("id", paymentId)
                .eq("cancelled_flag", 0)
                .set("cancelled_flag", 1)
                .set("cancelled_at", now)
                .set("cancelled_by", actorId)
                .set("cancel_reason", trimmedReason));
        recalcPaymentStatus(invoice);
        String paymentTenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        if (glBankStatementUnlinkService != null) {
            glBankStatementUnlinkService.releaseByTarget(paymentTenantId,
                    com.ses.entity.gl.BankStatementLineLink.INVOICE_PAYMENT, paymentId);
        }
        if (glAutoPostingService != null && generalLedgerProperties != null && generalLedgerProperties.isEnabled()) {
            glAutoPostingService.enqueue(paymentTenantId, invoice.getLegalEntityId(),
                    com.ses.service.gl.GlAutoPostingService.SRC_INVOICE_PAYMENT,
                    paymentId,
                    com.ses.service.gl.GlAutoPostingService.EVT_INVOICE_PAYMENT_CANCELLED,
                    payment.getPaidDate(), null, actorId);
        }

        com.ses.dto.invoice.InvoicePaymentDeleteResult result = new com.ses.dto.invoice.InvoicePaymentDeleteResult();
        result.setWarnings(releaseFreeeReconcile(invoiceId, paymentId, releasedDeposits));
        return result;
    }

    /** #1569: 会計帳簿スイッチがONの時、入金日の業務月次締め・会計月締めの両方を確認する。 */
    private void assertPaymentMonthOpen(Invoice invoice, LocalDate paidDate) {
        if (generalLedgerProperties == null || !generalLedgerProperties.isEnabled() || paidDate == null) {
            return;
        }
        String month = java.time.YearMonth.from(paidDate).toString();
        monthlyClosingService.assertOpenForUpdate(month);
        if (glPeriodClosingService != null) {
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
            glPeriodClosingService.assertMonthOpenIfEnabled(tenantId, invoice.getLegalEntityId(), paidDate);
        }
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
            } catch (org.springframework.dao.PessimisticLockingFailureException lock) {
                // GL-R01: 業務トランザクションが巻き戻っているため、補助処理の失敗として続けない
                throw lock;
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

    /**
     * 入金一覧（公開経路）。詳細・PDFと同じ法人範囲で判定する（#1537）。
     * 組織・担当scopeはControllerのassertInvoiceVisibleが担う。
     */
    @Override
    public List<InvoicePaymentResponse> listPayments(Long invoiceId) {
        return listPayments(invoiceId, false);
    }

    @Override
    public List<InvoicePaymentResponse> listPayments(Long invoiceId, boolean includeCancelled) {
        Invoice invoice = invoiceId == null ? null : baseMapper.selectById(invoiceId);
        if (invoice == null) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        return listPaymentsInternal(invoiceId, includeCancelled);
    }

    /** 法人判定済みの内部経路（入金登録・削除・状態再計算など）専用。有効行のみ返す。 */
    private List<InvoicePaymentResponse> listPaymentsInternal(Long invoiceId) {
        return listPaymentsInternal(invoiceId, false);
    }

    private List<InvoicePaymentResponse> listPaymentsInternal(Long invoiceId, boolean includeCancelled) {
        QueryWrapper<InvoicePayment> qw = new QueryWrapper<InvoicePayment>()
                .eq("invoice_id", invoiceId);
        if (!includeCancelled) {
            qw.eq("cancelled_flag", 0);
        }
        qw.orderByAsc("paid_date", "id");
        List<InvoicePayment> payments = invoicePaymentMapper.selectList(qw);
        if (payments == null) {
            return List.of();
        }
        return payments.stream().map(this::mapToResponse).collect(Collectors.toList());
    }

    private InvoicePaymentResponse mapToResponse(InvoicePayment payment) {
        InvoicePaymentResponse res = new InvoicePaymentResponse();
        res.setId(payment.getId());
        res.setInvoiceId(payment.getInvoiceId());
        res.setAmount(payment.getAmount());
        res.setFee(payment.getFee());
        res.setBankAccountId(payment.getBankAccountId());
        res.setPaidDate(payment.getPaidDate());
        res.setRemarks(payment.getRemarks());
        res.setCancelledFlag(payment.getCancelledFlag());
        res.setCancelledAt(payment.getCancelledAt());
        res.setCancelledBy(payment.getCancelledBy());
        res.setCancelReason(payment.getCancelReason());
        return res;
    }


    private BigDecimal sumPaid(Long invoiceId) {
        BigDecimal total = BigDecimal.ZERO;
        for (InvoicePaymentResponse p : listPaymentsInternal(invoiceId)) {
            total = total.add(p.getAmount() != null ? p.getAmount() : BigDecimal.ZERO)
                         .add(p.getFee() != null ? p.getFee() : BigDecimal.ZERO);
        }
        return total;
    }

    /**
     * 入金合計に応じて請求ステータス・paid_date を再計算する（判定の一元化）。
     * paidTotal = Σ(amount+fee)、実効請求額 = 原請求額＋返還額（#858-10）:
     *   >= 実効請求額（>0） → 入金済 + paid_date=最終入金日
     *   返還ありで未完済     → 一部返還 + paid_date=null
     *   > 0                  → 一部入金 + paid_date=null
     *   == 0                 → 送付済/未送付（sent_atの有無） + paid_date=null
     * addPayment / deletePayment の双方から呼ぶ。返還済（全額返還）は対象外。
     */
    private void recalcPaymentStatus(Invoice invoice) {
        List<InvoicePaymentResponse> payments = listPaymentsInternal(invoice.getId());

        // 入金0件へ戻るときの行き先は現在のstatus（一部入金等）ではなく送付の事実で決める（#622）。
        // sent_at導入前の送付済行はここで送付済として刻み直し、以後も事実を失わない。
        boolean sent = invoice.getSentAt() != null || "送付済".equals(invoice.getStatus())
                || "一部返還".equals(invoice.getStatus());
        java.time.LocalDateTime sentAt = invoice.getSentAt() != null ? invoice.getSentAt()
                : sent ? java.time.LocalDateTime.now(clock != null ? clock
                        : java.time.Clock.system(java.time.ZoneId.of("Asia/Tokyo"))) : null;
        BigDecimal returnedTotal = returnedTotal(invoice.getId());
        PaymentStatusState state = resolvePaymentState(payments,
                (invoice.getTotal() != null ? invoice.getTotal() : BigDecimal.ZERO).add(returnedTotal),
                sent ? "送付済" : "未送付", returnedTotal.signum() != 0);

        // paid_date を null にも設定できるよう UpdateWrapper を用いる。
        this.update(new UpdateWrapper<Invoice>()
                .eq("id", invoice.getId())
                .set("status", state.status())
                .set("sent_at", sentAt)
                .set("paid_date", state.paidDate())
                .setSql("version = version + 1"));
    }

    /** status と paid_date の組（入金済のときだけ paid_date が付く）。 */
    private record PaymentStatusState(String status, LocalDate paidDate) {
    }

    /**
     * 入金行と実効請求額から status と paid_date を同じ計算で決める
     * （入金登録・削除と返還作成・取消で共有し、両者がずれないようにする。
     * PR #961 低1）。
     */
    private PaymentStatusState resolvePaymentState(List<InvoicePaymentResponse> payments,
                                                   BigDecimal effectiveTotal,
                                                   String fallbackStatus,
                                                   boolean partiallyReturned) {
        BigDecimal paidTotal = BigDecimal.ZERO;
        for (InvoicePaymentResponse p : payments) {
            paidTotal = paidTotal.add(p.getAmount() != null ? p.getAmount() : BigDecimal.ZERO)
                                 .add(p.getFee() != null ? p.getFee() : BigDecimal.ZERO);
        }
        String status = resolvePaymentStatus(paidTotal, effectiveTotal, fallbackStatus,
                partiallyReturned);
        LocalDate paidDate = null;
        if ("入金済".equals(status)) {
            paidDate = payments.stream()
                    .map(InvoicePaymentResponse::getPaidDate)
                    .filter(java.util.Objects::nonNull)
                    .max(Comparator.naturalOrder())
                    .orElse(LocalDate.now());
        }
        return new PaymentStatusState(status, paidDate);
    }

    /**
     * 入金合計と請求総額から請求ステータスを決定する（判定の一元化・テスト容易化のため純関数）。
     * paidTotal >= total → 入金済 / paidTotal > 0 → 一部入金 / それ以外 → 送付済（未送付の場合は未送付を維持）。
     */
    static String resolvePaymentStatus(BigDecimal paidTotal, BigDecimal total, String currentStatus) {
        return resolvePaymentStatus(paidTotal, total, currentStatus, false);
    }

    /**
     * 部分返還を含む状態判定（#858-10）。total は実効請求額（返還差引後）。
     * 実効請求額まで入金済みなら入金済、返還があって未完済なら一部返還を優先する
     * （一部入金と重なっても返還の事実を状態から消さない）。
     */
    static String resolvePaymentStatus(BigDecimal paidTotal, BigDecimal total, String currentStatus,
                                       boolean partiallyReturned) {
        if ((total.signum() > 0 || !partiallyReturned) && paidTotal.compareTo(total) >= 0) {
            return "入金済";
        } else if (partiallyReturned) {
            return "一部返還";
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

    @Override
    public List<InvoiceBalanceDto> reminderBalances(List<Long> invoiceIds) {
        if (invoiceIds == null || invoiceIds.isEmpty()) {
            return List.of();
        }
        List<Long> targets = invoiceIds.stream()
                .filter(java.util.Objects::nonNull).distinct().toList();
        if (targets.isEmpty()) {
            return List.of();
        }
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        Long legalEntityId = legalEntityIdForRead();
        boolean organizationScoped = !organizationScopeService.hasFullAccess();
        boolean dataScoped = dataScopeService.isSalesDataScoped();
        // 組織scopeの基準日は一覧・詳細・督促（assertInvoiceVisible）とそろえ、
        // 対象請求書の billing_month の月初日で判定する（#1512 review 中1）。
        // 現在日固定だと、異動先組織の過去月請求書が漏れ、異動前組織の
        // 過去月請求書の残高表が欠落する。billing_month が空の請求書だけ現在日。
        // 組織scopeの全件をSQLのINへ渡さない。対象との積集合だけを渡す
        // （範囲の判定自体は従来どおりSQL側でも行う）。
        List<Long> allowedInvoiceIds = null;
        if (organizationScoped) {
            java.util.Map<Long, String> billingMonthById = new java.util.HashMap<>();
            List<Invoice> targetInvoices = baseMapper.selectBatchIds(targets);
            if (targetInvoices != null) {
                for (Invoice invoice : targetInvoices) {
                    billingMonthById.put(invoice.getId(), invoice.getBillingMonth());
                }
            }
            java.util.Map<LocalDate, java.util.Set<Long>> allowedByAsOf = new java.util.HashMap<>();
            allowedInvoiceIds = targets.stream()
                    .filter(id -> {
                        String month = billingMonthById.get(id);
                        LocalDate asOf = month == null || month.isBlank()
                                ? LocalDate.now()
                                : com.ses.common.util.DateUtils.parseYearMonth(month).atDay(1);
                        return allowedByAsOf
                                .computeIfAbsent(asOf, organizationScopeService::allowedInvoiceIds)
                                .contains(id);
                    })
                    .toList();
        }
        List<Long> customerIds = dataScoped
                ? new java.util.ArrayList<>(dataScopeService.allowedCustomerIds()) : null;
        if ((allowedInvoiceIds != null && allowedInvoiceIds.isEmpty())
                || (customerIds != null && customerIds.isEmpty())) {
            return List.of();
        }
        return baseMapper.selectReminderBalances(tenantId, legalEntityId, targets,
                allowedInvoiceIds, customerIds);
    }

    /** エイジングのscopeは行取得後ではなく残高SQLのWHEREへ適用する。tenantは必ず明示する。 */
    private List<InvoiceBalanceDto> selectOutstandingBalances(LocalDate asOf) {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        Long legalEntityId = legalEntityIdForRead();
        boolean organizationScoped = !organizationScopeService.hasFullAccess();
        boolean dataScoped = dataScopeService.isSalesDataScoped();
        if (!organizationScoped && !dataScoped) {
            return baseMapper.selectOutstandingBalancesForTenant(tenantId, legalEntityId);
        }

        List<Long> invoiceIds = organizationScoped
                ? new java.util.ArrayList<>(organizationScopeService.allowedInvoiceIds(asOf)) : null;
        List<Long> customerIds = dataScoped
                ? new java.util.ArrayList<>(dataScopeService.allowedCustomerIds()) : null;
        if ((invoiceIds != null && invoiceIds.isEmpty()) || (customerIds != null && customerIds.isEmpty())) {
            return java.util.Collections.emptyList();
        }
        return baseMapper.selectOutstandingBalancesScoped(tenantId, legalEntityId, invoiceIds, customerIds);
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
        Invoice invoice = invoiceId == null ? null : baseMapper.selectById(invoiceId);
        if (invoice == null) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        return mailDeliveryMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<com.ses.entity.MailDelivery>().eq("invoice_id", invoiceId).orderByDesc("id"));
    }

    @Override
    public MailDispatchResult sendReminder(Long invoiceId, Long templateId) {
        return sendReminder(invoiceId, templateId, null);
    }

    @Override
    public MailDispatchResult sendReminder(Long invoiceId, Long templateId, Long contactId) {
        return sendReminder(invoiceId, templateId, contactId, false);
    }

    @Override
    public MailDispatchResult sendReminder(Long invoiceId, Long templateId, Long contactId,
                                           boolean useLegacyRecipient) {
        Invoice invoice = baseMapper.selectById(invoiceId);
        if (invoice == null) {
            throw BusinessException.of("error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        assertSalesDataScopeCustomer(invoice.getCustomerId());
        LocalDate today = legalEntityContextService.requireCurrentDate();
        // 返還請求書・返還済み原請求書は督促対象にしない（#824）。
        if ("RETURN".equals(invoice.getInvoiceType()) || "返還済".equals(invoice.getStatus())
                || !InvoiceService.isOverdue(invoice.getStatus(), invoice.getDueDate(), today)) {
            throw BusinessException.of("error.invoice.reminderNotAllowed");
        }
        assertReminderTemplate(templateId);
        // 同日に督促済み（受付・送信済）なら再送しない（#1217。失敗・ドライランは再送可）。
        if (reminderSentOn(invoiceId, today)) {
            throw BusinessException.of(409, "error.invoice.reminderSentToday");
        }

        Customer customer = customerMapper.selectById(invoice.getCustomerId());
        if (customer == null) {
            throw BusinessException.of("error.invoice.customerNotFound");
        }
        ReminderRecipient recipient = resolveReminderRecipient(invoice.getCustomerId(), customer, contactId, useLegacyRecipient, today);
        if (recipient == null) {
            throw BusinessException.of("error.invoice.customerEmailMissing");
        }
        String to = recipient.email();

        // 督促残高は部分返還を差し引いた実効請求額から入金を引く（#858-10）。
        BigDecimal balance = effectiveTotal(invoice).subtract(sumPaid(invoiceId));
        if (balance.signum() <= 0) {
            throw BusinessException.of("error.invoice.reminderNotAllowed");
        }
        long overdueDays = ChronoUnit.DAYS.between(invoice.getDueDate(), today);

        Map<String, String> params = new java.util.HashMap<>();
        params.put("customerName", customer.getCompanyName());
        params.put("invoiceNo", invoice.getInvoiceNo());
        params.put("total", invoice.getTotal().toPlainString());
        params.put("balance", balance.toPlainString());
        params.put("dueDate", invoice.getDueDate().toString());
        params.put("overdueDays", String.valueOf(overdueDays));

        return mailService.sendWithTemplate(templateId, params, to, invoiceId, recipient.contactId(), null,
                com.ses.entity.MailDelivery.PURPOSE_INVOICE_REMINDER);
    }

    /** 督促の宛先（担当者IDは旧連絡先宛てのとき null）。 */
    private record ReminderRecipient(Long contactId, String email) {
    }

    /**
     * 督促の宛先決定（#1217。行督促・一括督促で共通）。
     * 担当者明示時はその担当者、旧連絡先明示時は顧客の旧連絡先、それ以外は主担当（★）→旧連絡先の順。
     * 旧連絡先は今の顧客画面に入力欄が無いため、主担当を先に見ることが画面で作った顧客への送信条件になる。
     * 宛先が決まらなければ null。
     */
    private ReminderRecipient resolveReminderRecipient(Long customerId, Customer customer, Long contactId,
                                                       boolean useLegacyRecipient, LocalDate asOf) {
        if (contactId != null && customerContactService != null) {
            return new ReminderRecipient(contactId,
                    customerContactService.resolveRecipientEmail(customerId, contactId, asOf));
        }
        if (!useLegacyRecipient && customerContactService != null) {
            CustomerContactService.Recipient primary =
                    customerContactService.resolvePrimaryRecipient(customerId, asOf);
            if (primary != null && primary.email() != null && !primary.email().isBlank()) {
                return new ReminderRecipient(primary.contactId(), primary.email());
            }
        }
        String legacy = customer.getContactEmail();
        return legacy == null || legacy.isBlank() ? null : new ReminderRecipient(null, legacy);
    }

    /**
     * 督促に使える雛形か検証する（#1217）。要員提案メール等を督促に使うと変数が解決できず、
     * 解決できてしまえば誤った文面が客先へ届くため、種別「請求督促」（と旧シード名）以外は拒否する。
     */
    private void assertReminderTemplate(Long templateId) {
        if (templateId == null) {
            throw BusinessException.of(400, "error.invoice.reminderTemplateInvalid");
        }
        if (emailTemplateService == null) {
            return;
        }
        com.ses.entity.EmailTemplate template = emailTemplateService.getById(templateId);
        if (template == null || !template.hasInvoiceReminderType()) {
            throw BusinessException.of(400, "error.invoice.reminderTemplateInvalid");
        }
    }

    /**
     * その日に督促を受け付け・送信済みか（#1217）。
     * 判断: 注意表示ではなく拒否する。督促は客先向けで同日の二通目は誤送信の可能性が高く、
     * 正当な再送は翌日で足りる。送信失敗（FAILED）とドライラン（DRY_RUN、実際には届いていない）は
     * 再送を妨げない。請求書送付メールは purpose で除く。purpose 導入前の旧行は判定できない。
     */
    private boolean reminderSentOn(Long invoiceId, LocalDate date) {
        if (mailDeliveryMapper == null || invoiceId == null || date == null) {
            return false;
        }
        java.util.List<com.ses.entity.MailDelivery> sent = mailDeliveryMapper.selectList(
                new QueryWrapper<com.ses.entity.MailDelivery>()
                        .eq("invoice_id", invoiceId)
                        .eq("purpose", com.ses.entity.MailDelivery.PURPOSE_INVOICE_REMINDER)
                        .in("status", "QUEUED", "SENT")
                        .ge("queued_at", date.atStartOfDay())
                        .lt("queued_at", date.plusDays(1).atStartOfDay()));
        return sent != null && !sent.isEmpty();
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void changeBpPaymentStatus(Long id, String status, LocalDate paidDate) {
        changeBpPaymentStatus(id, status, paidDate, null, null);
    }

    @Override
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public void changeBpPaymentStatus(Long id, String status, LocalDate paidDate,
                                      Long bankAccountId, BigDecimal bankTransferFee) {
        // 未来の支払日で支払済にしない。当日は可（#623。承認申請時にもadapterで同じ検証をする）。
        if ("支払済".equals(status)) {
            com.ses.common.util.DateUtils.assertDateNotFuture(paidDate, today(), "error.bpPayment.paidDateFuture");
        }
        // 直接更新経路も承認経路と同じBP支払行をロックし、状態確認からCAS更新まで保持する。
        BpPayment bpPayment = bpPaymentMapper.selectByIdForUpdate(id);
        if (bpPayment == null) {
            throw BusinessException.of("error.invoice.bpPaymentNotFound");
        }
        
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        com.ses.entity.WorkRecord workRecord = workRecordMapper.selectByIdForTenant(
                bpPayment.getWorkRecordId(), tenantId);
        if (workRecord != null) {
            monthlyClosingService.assertOpenForUpdate(workRecord.getWorkMonth());
        }
        Long bpEntityId = resolveBpLegalEntityId(workRecord, tenantId);
        
        String oldStatus = bpPayment.getStatus();
        if (status.equals(oldStatus)) {
            return;
        }

        if ("支払済".equals(status)) {
            // 未来日行を含む既存確定実績は、請求生成と同じ判定で支払済化も拒否する（#887）。
            // 未払へ戻す操作は後始末のため妨げない。
            assertNoFutureDailyRows(workRecordDailyMapper, bpPayment.getWorkRecordId(), today());
            LocalDate effectivePaidDate = paidDate != null ? paidDate : today();
            if (generalLedgerProperties != null && generalLedgerProperties.isEnabled()) {
                monthlyClosingService.assertOpenForUpdate(java.time.YearMonth.from(effectivePaidDate).toString());
                if (glPeriodClosingService != null) {
                    glPeriodClosingService.assertMonthOpenIfEnabled(tenantId, bpEntityId, effectivePaidDate);
                }
            }
            UpdateWrapper<BpPayment> uw = new UpdateWrapper<BpPayment>()
                    .eq("id", id)
                    .eq("status", oldStatus)
                    .set("status", status)
                    .set("paid_date", effectivePaidDate)
                    .setSql("version = version + 1");
            if (bankAccountId != null) {
                uw.set("paid_bank_account_id", bankAccountId);
            }
            if (bankTransferFee != null) {
                uw.set("bank_transfer_fee", bankTransferFee.setScale(0, RoundingMode.DOWN));
            }
            int updated = bpPaymentMapper.update(null, uw);
            if (updated == 0) {
                throw BusinessException.of("error.common.optimisticLock");
            }
            if (glAutoPostingService != null && generalLedgerProperties != null && generalLedgerProperties.isEnabled()) {
                glAutoPostingService.enqueue(tenantId, bpEntityId,
                        com.ses.service.gl.GlAutoPostingService.SRC_BP_PAYMENT,
                        id, com.ses.service.gl.GlAutoPostingService.EVT_BP_PAID,
                        effectivePaidDate, null, com.ses.common.util.SecurityUtils.currentUserId());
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
                } catch (org.springframework.dao.PessimisticLockingFailureException lock) {
                    // GL-R01: 業務トランザクションが巻き戻っているため、補助処理の失敗として続けない
                    throw lock;
                } catch (RuntimeException e) {
                    log.warn("portal通知失敗: type=BP_PAYMENT_PAID bpCompanyId={} error={}",
                            bpPayment.getBpCompanyId(), e.getMessage());
                }
            }
        } else if ("未払".equals(status)) {
            // GL-R22: 支払済にする時と同じく、支払日の月の締めも確かめる。見ないと業務の状態だけが変わり、取消の仕訳が止まる
            if (generalLedgerProperties != null && generalLedgerProperties.isEnabled() && bpPayment.getPaidDate() != null) {
                monthlyClosingService.assertOpenForUpdate(java.time.YearMonth.from(bpPayment.getPaidDate()).toString());
                if (glPeriodClosingService != null) {
                    glPeriodClosingService.assertMonthOpenIfEnabled(tenantId, bpEntityId, bpPayment.getPaidDate());
                }
            }
            int updated = bpPaymentMapper.update(null, new UpdateWrapper<BpPayment>()
                    .eq("id", id)
                    .eq("status", oldStatus)
                    .set("status", status)
                    .set("paid_date", null)
                    .setSql("version = version + 1"));
            if (updated == 0) {
                throw BusinessException.of("error.common.optimisticLock");
            }
            if (glBankStatementUnlinkService != null) {
                glBankStatementUnlinkService.releaseByTarget(tenantId,
                        com.ses.entity.gl.BankStatementLineLink.BP_PAYMENT, id);
            }
            if (glAutoPostingService != null && generalLedgerProperties != null && generalLedgerProperties.isEnabled()) {
                glAutoPostingService.enqueue(tenantId, bpEntityId,
                        com.ses.service.gl.GlAutoPostingService.SRC_BP_PAYMENT,
                        id, com.ses.service.gl.GlAutoPostingService.EVT_BP_PAID_CANCELLED,
                        bpPayment.getPaidDate(), null, com.ses.common.util.SecurityUtils.currentUserId());
            }
        } else {
            throw BusinessException.of("error.invoice.statusInvalid", status);
        }
    }

    private Long resolveBpLegalEntityId(com.ses.entity.WorkRecord workRecord, String tenantId) {
        if (workRecord == null || workRecord.getContractId() == null || contractMapper == null) {
            return null;
        }
        com.ses.entity.Contract c = contractMapper.selectByIdForTenant(workRecord.getContractId(), tenantId);
        return c == null ? null : c.getLegalEntityId();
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
        assertVoidable(invoice);
        // 未送付の返還請求書の取消は、原請求書を返還前の状態へ戻す前に
        // 再請求済みでないことを確認する（#824）。返還で未請求へ戻った実績を
        // 訂正後の請求書へ載せた後に返還を取り消すと、原請求書と新請求書が
        // 同じ実績を二重に請求する。再請求済みなら取消を拒否し、
        // 先に再請求した請求書を取り消すよう案内する。
        // 部分返還（#858-10）では実績を解放していないため、この確認は
        // 全額返還（返還済）を取り消して未全額へ戻る場合だけ要る。
        Invoice original = null;
        boolean unfullReturn = false;
        if ("RETURN".equals(invoice.getInvoiceType()) && invoice.getOriginalInvoiceId() != null) {
            original = this.baseMapper.selectOne(new QueryWrapper<Invoice>()
                    .eq("id", invoice.getOriginalInvoiceId()).last("FOR UPDATE"));
            if (original != null && "返還済".equals(original.getStatus())) {
                // この返還を除いた残りの返還でなお全額なら、原請求書は返還済のまま。
                unfullReturn = !isFullyReturned(original, id);
                if (unfullReturn) {
                    List<Long> originalWorkRecordIds = itemsOf(original.getId()).stream()
                            .map(InvoiceItem::getWorkRecordId)
                            .filter(java.util.Objects::nonNull)
                            .distinct()
                            .toList();
                    if (!originalWorkRecordIds.isEmpty()) {
                        List<Long> rebilled = baseMapper
                                .selectActiveClaimWorkRecordIdsForUpdate(originalWorkRecordIds);
                        if (rebilled != null && !rebilled.isEmpty()) {
                            throw BusinessException.of(409,
                                    "error.invoice.returnVoidBlockedByRebilling");
                        }
                    }
                }
            }
        }
        boolean originalHadReturns = original != null
                && returnedTotal(original.getId()).signum() != 0;
        invoiceItemMapper.delete(new QueryWrapper<InvoiceItem>().eq("invoice_id", id));
        this.removeById(id);
        if (original != null && "返還済".equals(original.getStatus()) && unfullReturn) {
            // 原請求書を返還前の状態へ戻す（入金状況と残り返還から導出。返還済のまま
            // 実績だけ未請求に戻る状態を残さない）。請求権も基本行へ戻す。再請求と
            // 競合した場合は一意制約で失敗するため、同じ409へ倒して全体をロールバックする。
            try {
                invoiceItemMapper.update(null, new UpdateWrapper<InvoiceItem>()
                        .eq("invoice_id", original.getId())
                        .isNotNull("work_record_id")
                        .and(w -> w.eq("line_type", "BASE").or().isNull("line_type"))
                        .setSql("active_work_record_id = work_record_id"));
            } catch (DuplicateKeyException e) {
                throw BusinessException.of(409, "error.invoice.returnVoidBlockedByRebilling");
            }
            restoreOriginalStatusAfterReturnChange(original);
        } else if (original != null && originalHadReturns
                && !"返還済".equals(original.getStatus())) {
            // 部分返還の取消は請求権に触れず、残り返還と入金状況から状態だけ戻す。
            // 部分返還後に実効請求額まで入金済みだった原請求書も、返還取消で
            // 未完済へ戻ることがあるため同じ経路で引き直す。
            restoreOriginalStatusAfterReturnChange(original);
        }
    }

    // ===== #824 手入力行・件名・返還 =====

    /** 編集可能（未送付・無入金）な請求書を行ロックして返す。返還請求書も未送付なら編集可。 */
    private Invoice requireEditableInvoice(Long invoiceId) {
        Invoice invoice = this.baseMapper.selectOne(
                new QueryWrapper<Invoice>().eq("id", invoiceId).last("FOR UPDATE"));
        if (invoice == null) {
            throw BusinessException.of("error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        assertSalesDataScopeCustomer(invoice.getCustomerId());
        checkClosing(invoice.getBillingMonth());
        if (!"未送付".equals(invoice.getStatus()) || !listPaymentsInternal(invoiceId).isEmpty()) {
            throw BusinessException.of(409, "error.invoice.notEditable");
        }
        return invoice;
    }

    private List<InvoiceItem> itemsOf(Long invoiceId) {
        List<InvoiceItem> items = invoiceItemMapper.selectList(new QueryWrapper<InvoiceItem>()
                .eq("invoice_id", invoiceId)
                .orderByAsc("line_no", "id"));
        return items != null ? items : List.of();
    }

    /**
     * #864: engineer_display_name が未設定／「-」の既存明細を表示用に補正する（DBは変えない）。
     * 実績→契約→要員を辿り、イニシャル→カナ1文字→氏名1文字の順で表示名を解決する。
     * 返還請求書の明細は workRecordId を持たないため、元請求書明細の line_no で実績を引く。
     * 品目名・摘要に埋め込まれた「- 様」も合わせて置き換える。
     */
    private void resolveLegacyEngineerDisplayNames(List<InvoiceItem> items, Invoice invoice) {
        if (items == null || items.isEmpty()) {
            return;
        }
        java.util.Map<InvoiceItem, Long> workRecordIdByItem = new java.util.IdentityHashMap<>();
        for (InvoiceItem item : items) {
            if (isLegacyDashDisplay(item) && item.getWorkRecordId() != null) {
                workRecordIdByItem.put(item, item.getWorkRecordId());
            }
        }
        boolean hasUnresolvedReturnItem = items.stream().anyMatch(item ->
                isLegacyDashDisplay(item) && item.getWorkRecordId() == null);
        if (hasUnresolvedReturnItem && invoice != null && "RETURN".equals(invoice.getInvoiceType())
                && invoice.getOriginalInvoiceId() != null) {
            java.util.Map<Integer, Long> byLineNo = new java.util.HashMap<>();
            for (InvoiceItem originalItem : itemsOf(invoice.getOriginalInvoiceId())) {
                if (originalItem.getLineNo() != null && originalItem.getWorkRecordId() != null) {
                    byLineNo.put(originalItem.getLineNo(), originalItem.getWorkRecordId());
                }
            }
            for (InvoiceItem item : items) {
                if (isLegacyDashDisplay(item) && item.getWorkRecordId() == null
                        && item.getLineNo() != null && byLineNo.containsKey(item.getLineNo())) {
                    workRecordIdByItem.put(item, byLineNo.get(item.getLineNo()));
                }
            }
        }
        if (workRecordIdByItem.isEmpty()) {
            return;
        }
        List<Long> ids = workRecordIdByItem.values().stream().distinct().toList();
        List<com.ses.dto.invoice.WorkRecordEngineerNameDto> names;
        try {
            names = this.baseMapper.selectEngineerNamesByWorkRecordIds(ids);
        } catch (RuntimeException e) {
            // 表示補正は補助情報。引けなければ従来表示のまま請求書自体は出す。
            log.warn("[請求書] 要員表示名のフォールバック解決に失敗しました: error={}", e.getMessage());
            return;
        }
        if (names == null || names.isEmpty()) {
            return;
        }
        java.util.Map<Long, String> displayByWorkRecordId = new java.util.HashMap<>();
        for (com.ses.dto.invoice.WorkRecordEngineerNameDto name : names) {
            String display = com.ses.common.form.EngineerDisplayNames.of(
                    name.getInitialName(), name.getFullNameKana(), name.getFullName());
            if (name.getWorkRecordId() != null && display != null) {
                displayByWorkRecordId.put(name.getWorkRecordId(), display);
            }
        }
        for (java.util.Map.Entry<InvoiceItem, Long> entry : workRecordIdByItem.entrySet()) {
            String display = displayByWorkRecordId.get(entry.getValue());
            if (display == null) {
                continue;
            }
            InvoiceItem item = entry.getKey();
            item.setEngineerDisplayName(display);
            if (item.getItemName() != null) {
                item.setItemName(item.getItemName().replace("- 様", display + " 様"));
            }
            if (item.getDescription() != null) {
                item.setDescription(item.getDescription().replace("- 様", display + " 様"));
            }
        }
    }

    private static boolean isLegacyDashDisplay(InvoiceItem item) {
        return item != null && (item.getEngineerDisplayName() == null
                || item.getEngineerDisplayName().isBlank()
                || "-".equals(item.getEngineerDisplayName().trim()))
                && item.getLineType() != null;
    }

    /** 明細から税率別集計を再計算して請求書へ反映する（保存済みの税率・端数処理を使う）。 */
    private void recalcAndSave(Invoice invoice) {
        BigDecimal rate = invoice.getTaxRate() != null ? invoice.getTaxRate()
                : systemConfigService.getDecimal("billing.tax-rate", new BigDecimal("0.10"));
        applyTaxSummary(invoice, recalcTaxSummary(itemsOf(invoice.getId()), rate,
                taxRoundingMode(invoice.getTaxRoundingMode())));
        updateLoadedInvoice(invoice);
    }

    private void auditInvoiceChange(String method, Long invoiceId, String applicationCode) {
        if (auditLogService != null) {
            auditLogService.record(com.ses.common.util.SecurityUtils.currentUsername(), method,
                    "/api/invoices/" + invoiceId, 200, applicationCode, true);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InvoiceItem addManualItem(Long invoiceId,
                                     com.ses.dto.invoice.InvoiceItemCreateRequest request) {
        Invoice invoice = requireEditableInvoice(invoiceId);
        // 返還請求書の明細は原請求書の全額反転が不変条件のため、手入力行で崩さない（#824）。
        if ("RETURN".equals(invoice.getInvoiceType())) {
            throw BusinessException.of(409, "error.invoice.notEditable");
        }
        if (request == null || !isNonBlank(request.getItemName())
                || request.getQuantity() == null || request.getQuantity().signum() == 0
                || request.getUnitPrice() == null) {
            throw BusinessException.of(400, "error.invoice.itemInvalid");
        }
        String lineType = isNonBlank(request.getLineType())
                ? request.getLineType().trim().toUpperCase(java.util.Locale.ROOT) : "EXPENSE";
        if (!"EXPENSE".equals(lineType) && !"ADJUST".equals(lineType)) {
            throw BusinessException.of(400, "error.invoice.itemInvalid");
        }
        String taxCategory = isNonBlank(request.getTaxCategory())
                ? request.getTaxCategory().trim().toUpperCase(java.util.Locale.ROOT)
                : "EXPENSE".equals(lineType) ? "EXEMPT" : "10";
        // #1682: EXEMPT=対象外（不課税）と NONTAX=非課税を分けて選べるようにする。
        if (!Set.of("10", "8R", "EXEMPT", "NONTAX").contains(taxCategory)) {
            throw BusinessException.of(400, "error.invoice.itemInvalid");
        }
        if (request.getItemName().trim().length() > 200
                || (request.getDetailText() != null && request.getDetailText().length() > 500)
                || (request.getUnit() != null && request.getUnit().length() > 20)) {
            throw BusinessException.of(400, "error.invoice.itemInvalid");
        }
        int nextLineNo = itemsOf(invoiceId).stream()
                .map(InvoiceItem::getLineNo).filter(java.util.Objects::nonNull)
                .max(Integer::compareTo).orElse(0) + 1;
        InvoiceItem item = new InvoiceItem();
        item.setInvoiceId(invoiceId);
        item.setWorkRecordId(null);
        item.setLineType(lineType);
        item.setLineNo(nextLineNo);
        item.setItemName(request.getItemName().trim());
        item.setDetailText(isNonBlank(request.getDetailText()) ? request.getDetailText().trim() : null);
        item.setQuantity(request.getQuantity());
        item.setUnit(isNonBlank(request.getUnit()) ? request.getUnit().trim() : "式");
        item.setUnitPrice(request.getUnitPrice());
        item.setTaxCategory(taxCategory);
        item.setAmount(request.getQuantity().multiply(request.getUnitPrice())
                .setScale(0, RoundingMode.DOWN));
        item.setDescription(truncateDescription(item.getItemName()));
        invoiceItemMapper.insert(item);
        recalcAndSave(invoice);
        auditInvoiceChange("POST", invoiceId, "INVOICE_ITEM_ADD");
        return item;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteManualItem(Long invoiceId, Long itemId) {
        Invoice invoice = requireEditableInvoice(invoiceId);
        // 返還請求書の明細は原請求書の全額反転が不変条件のため削除させない（#824）。
        if ("RETURN".equals(invoice.getInvoiceType())) {
            throw BusinessException.of(409, "error.invoice.notEditable");
        }
        InvoiceItem item = itemId != null ? invoiceItemMapper.selectById(itemId) : null;
        if (item == null || !invoiceId.equals(item.getInvoiceId())) {
            throw BusinessException.of(404, "error.invoice.itemNotFound");
        }
        // 基本／超過／控除行は実績との対応を壊すため削除できない（取消は請求書ごと）。
        if (item.getWorkRecordId() != null
                || !Set.of("EXPENSE", "ADJUST").contains(
                        item.getLineType() != null ? item.getLineType() : "")) {
            throw BusinessException.of(409, "error.invoice.itemNotDeletable");
        }
        if (glSourceDeletionGuard != null) {
            glSourceDeletionGuard.assertInvoiceDeletable(invoiceId);
        }
        invoiceItemMapper.deleteById(itemId);
        recalcAndSave(invoice);
        auditInvoiceChange("DELETE", invoiceId, "INVOICE_ITEM_DELETE");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Invoice updateSubject(Long invoiceId,
                                 com.ses.dto.invoice.InvoiceSubjectUpdateRequest request) {
        Invoice invoice = requireEditableInvoice(invoiceId);
        // #1696: 編集画面を開いた時の版が必須。未送信は400、古い版は409。
        if (request == null || request.getVersion() == null || request.getVersion() < 0) {
            throw BusinessException.of(400, "error.common.versionRequired");
        }
        if (!request.getVersion().equals(invoice.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        String subject = request != null && isNonBlank(request.getSubject())
                ? request.getSubject().trim() : null;
        String remarks = request != null && isNonBlank(request.getRemarks())
                ? request.getRemarks().trim() : null;
        if ((subject != null && subject.length() > 200)
                || (remarks != null && remarks.length() > 500)) {
            throw BusinessException.of(400, "error.invoice.itemInvalid");
        }
        invoice.setSubject(subject);
        invoice.setRemarks(remarks);
        // 件名・備考のクリア（NULL化）も保存できるよう明示SETする。
        // 版も条件に入れ、読取後の並行更新を後勝ちで上書きしない（#1696）。
        boolean updated = this.update(new UpdateWrapper<Invoice>()
                .eq("id", invoiceId)
                .eq("version", request.getVersion())
                .set("subject", subject)
                .set("remarks", remarks)
                .setSql("version = version + 1"));
        if (!updated) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        invoice.setVersion(request.getVersion() + 1);
        auditInvoiceChange("PUT", invoiceId, "INVOICE_SUBJECT_UPDATE");
        return invoice;
    }

    // ===== #858-10 部分返還の累計・実効請求額 =====

    /** 原請求書に対する有効な返還請求書（取消済みは論理削除で除かれる）。 */
    private List<Invoice> returnInvoicesOf(Long originalInvoiceId) {
        List<Invoice> returns = this.baseMapper.selectList(new QueryWrapper<Invoice>()
                .eq("original_invoice_id", originalInvoiceId)
                .eq("invoice_type", "RETURN")
                .orderByAsc("id"));
        return returns != null ? returns : List.of();
    }

    /** 返還合計（税込・負額）。返還が無ければ0。 */
    private BigDecimal returnedTotal(Long originalInvoiceId) {
        BigDecimal total = BigDecimal.ZERO;
        for (Invoice returned : returnInvoicesOf(originalInvoiceId)) {
            total = total.add(returned.getTotal() != null ? returned.getTotal() : BigDecimal.ZERO);
        }
        return total;
    }

    /** 実効請求額（原請求額＋返還額）。入金上限・残高の正本。 */
    private BigDecimal effectiveTotal(Invoice invoice) {
        BigDecimal total = invoice.getTotal() != null ? invoice.getTotal() : BigDecimal.ZERO;
        if ("RETURN".equals(invoice.getInvoiceType())) {
            return total;
        }
        return total.add(returnedTotal(invoice.getId()));
    }

    /**
     * 原明細ごとの累計返還額（原明細の符号方向・税抜）。
     * 返還明細は負額で保存されるため符号を戻して集計する。
     * {@code excludeReturnInvoiceId} は返還取消時の「この返還を除いた残り」計算用。
     */
    private Map<Long, BigDecimal> returnedByOriginalItem(Long originalInvoiceId,
                                                         Long excludeReturnInvoiceId) {
        Map<Long, BigDecimal> byItem = new java.util.HashMap<>();
        for (Invoice returned : returnInvoicesOf(originalInvoiceId)) {
            if (excludeReturnInvoiceId != null && excludeReturnInvoiceId.equals(returned.getId())) {
                continue;
            }
            for (InvoiceItem item : itemsOf(returned.getId())) {
                if (item.getOriginalInvoiceItemId() != null && item.getAmount() != null) {
                    byItem.merge(item.getOriginalInvoiceItemId(), item.getAmount().negate(),
                            BigDecimal::add);
                }
            }
        }
        return byItem;
    }

    /**
     * 全明細が累計で全額返還済みか。紐付けの無い旧全額返還（#824）は
     * 返還請求書の存在自体が全額反転を意味するため、紐付け明細が1件も無く
     * 返還請求書がある場合は全額とみなす（原請求書は返還済で閉じている）。
     */
    private boolean isFullyReturned(Invoice original, Long excludeReturnInvoiceId) {
        List<Invoice> returns = returnInvoicesOf(original.getId()).stream()
                .filter(r -> excludeReturnInvoiceId == null
                        || !excludeReturnInvoiceId.equals(r.getId()))
                .toList();
        if (returns.isEmpty()) {
            return false;
        }
        Map<Long, BigDecimal> returned = returnedByOriginalItem(original.getId(),
                excludeReturnInvoiceId);
        if (returned.isEmpty()) {
            return true;
        }
        for (InvoiceItem item : itemsOf(original.getId())) {
            BigDecimal amount = item.getAmount() != null ? item.getAmount() : BigDecimal.ZERO;
            if (returned.getOrDefault(item.getId(), BigDecimal.ZERO).compareTo(amount) != 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * 返還の作成・取消後に原請求書の状態を入金状況と残り返還から引き直す。
     * status だけでなく paid_date も recalcPaymentStatus と同じ計算で同期する
     * （部分返還で実効請求額に届けば入金済＋最終入金日、返還取消で未完済へ
     * 戻れば paid_date は消える。PR #961 低1）。
     */
    private void restoreOriginalStatusAfterReturnChange(Invoice original) {
        BigDecimal returned = returnedTotal(original.getId());
        BigDecimal effective = (original.getTotal() != null ? original.getTotal() : BigDecimal.ZERO)
                .add(returned);
        PaymentStatusState state = resolvePaymentState(listPaymentsInternal(original.getId()), effective,
                "送付済", returned.signum() != 0);
        this.update(new UpdateWrapper<Invoice>()
                .eq("id", original.getId())
                .set("status", state.status())
                .set("paid_date", state.paidDate())
                .setSql("version = version + 1"));
        original.setStatus(state.status());
        original.setPaidDate(state.paidDate());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Invoice createReturnInvoice(Long invoiceId,
                                       com.ses.dto.invoice.InvoiceReturnRequest request) {
        // 原請求書行のロック下で累計を検証するため、同時の部分返還は直列化される（#858-10）。
        Invoice original = this.baseMapper.selectOne(
                new QueryWrapper<Invoice>().eq("id", invoiceId).last("FOR UPDATE"));
        if (original == null) {
            throw BusinessException.of("error.invoice.notFound");
        }
        assertInvoiceLegalEntity(original);
        assertSalesDataScopeCustomer(original.getCustomerId());
        // 返還請求書の対象月は発行月。原請求書の月が締め済みでも返還は出せる
        // （締め後に減額が分かる場面こそ返還が必要なため）。締め判定は発行月で行う。
        LocalDate issuedDate = legalEntityContextService.requireCurrentDate();
        String returnMonth = java.time.YearMonth.from(issuedDate).toString();
        checkClosing(returnMonth);
        // 返還は送付済以降の原請求書に対してだけ。返還請求書への返還は作らない。
        // 一部返還の原請求書へは残額の追加返還ができる。
        if ("RETURN".equals(original.getInvoiceType())
                || "未送付".equals(original.getStatus())
                || "返還済".equals(original.getStatus())) {
            throw BusinessException.of(409, "error.invoice.returnNotAllowed");
        }
        List<InvoiceItem> originalItems = itemsOf(invoiceId);
        // 返還明細は原明細の印字値をそのまま引き継ぐ（表示名の補正は表示時のみで保存しない。
        // 原請求書「- 様」と返還側だけ現在の表示名になる食い違いを防ぐ）。
        if (originalItems.isEmpty()) {
            throw BusinessException.of(409, "error.invoice.returnNotAllowed");
        }
        Map<Long, InvoiceItem> originalById = new java.util.HashMap<>();
        for (InvoiceItem item : originalItems) {
            originalById.put(item.getId(), item);
        }
        Map<Long, BigDecimal> alreadyReturned = returnedByOriginalItem(invoiceId, null);

        // 返還する明細と金額（原明細の符号方向・税抜）を決める。
        // lines省略時は残額全額（従来の全額反転。既返還分は差し引く）。
        Map<Long, BigDecimal> returnAmounts = new java.util.LinkedHashMap<>();
        if (request == null || request.getLines() == null || request.getLines().isEmpty()) {
            for (InvoiceItem source : originalItems) {
                BigDecimal amount = source.getAmount() != null ? source.getAmount() : BigDecimal.ZERO;
                BigDecimal remaining = amount.subtract(
                        alreadyReturned.getOrDefault(source.getId(), BigDecimal.ZERO));
                if (remaining.signum() != 0) {
                    returnAmounts.put(source.getId(), remaining);
                }
            }
        } else {
            for (com.ses.dto.invoice.InvoiceReturnRequest.Line line : request.getLines()) {
                if (line == null || line.getOriginalItemId() == null || line.getAmount() == null
                        || !originalById.containsKey(line.getOriginalItemId())) {
                    throw BusinessException.of(400, "error.invoice.returnLineInvalid");
                }
                if (returnAmounts.containsKey(line.getOriginalItemId())) {
                    throw BusinessException.of(400, "error.invoice.returnLineInvalid");
                }
                BigDecimal amount = line.getAmount();
                // 円単位・0円不可。符号は原明細と同じ方向だけ（逆符号は増額になる）。
                InvoiceItem source = originalById.get(line.getOriginalItemId());
                BigDecimal sourceAmount = source.getAmount() != null
                        ? source.getAmount() : BigDecimal.ZERO;
                if (amount.signum() == 0 || amount.stripTrailingZeros().scale() > 0
                        || amount.signum() != sourceAmount.signum()) {
                    throw BusinessException.of(400, "error.invoice.returnLineInvalid");
                }
                returnAmounts.put(line.getOriginalItemId(), amount);
            }
        }
        if (returnAmounts.isEmpty()) {
            throw BusinessException.of(409, "error.invoice.returnAlreadyExists");
        }
        // 累計返還が原明細を超えないこと（明細単位。ロック下のため競合でも崩れない）。
        for (Map.Entry<Long, BigDecimal> entry : returnAmounts.entrySet()) {
            InvoiceItem source = originalById.get(entry.getKey());
            BigDecimal sourceAmount = source.getAmount() != null
                    ? source.getAmount() : BigDecimal.ZERO;
            BigDecimal cumulative = alreadyReturned.getOrDefault(entry.getKey(), BigDecimal.ZERO)
                    .add(entry.getValue());
            if (cumulative.abs().compareTo(sourceAmount.abs()) > 0
                    || cumulative.signum() != sourceAmount.signum()) {
                throw BusinessException.of(409, "error.invoice.returnExceedsOriginal");
            }
        }
        // #1700: 基本行＋超過／控除行は同一実績（契約）の内訳であり、上限は
        // 明細ごとではなく実績単位の純額（基本600,000＋控除-37,500なら562,500）。
        // 明細単位だけでは、控除行を残したまま基本行だけを純額超まで返還でき、
        // 他契約を含む請求書では全体の実効請求額が正のため全体検証でも止まらない。
        // 今回触れる実績だけを対象に、累計返還の純額が原純額の範囲内
        // （0〜原純額）にあることを税抜で検証する。基本・超過・控除は同税区分
        // （10%）のため、税込でも同じ上限になる（税の端数は全体検証と残差吸収が担う）。
        // workRecordIdの無い手入力行は束ねる相手が無いため明細単位の検証のみ。
        java.util.Set<Long> touchedWorkRecordIds = new java.util.HashSet<>();
        for (Long itemId : returnAmounts.keySet()) {
            Long workRecordId = originalById.get(itemId).getWorkRecordId();
            if (workRecordId != null) {
                touchedWorkRecordIds.add(workRecordId);
            }
        }
        Map<Long, BigDecimal> groupOriginalNet = new java.util.HashMap<>();
        Map<Long, BigDecimal> groupCumulativeNet = new java.util.HashMap<>();
        java.util.Set<Long> groupHasDeduction = new java.util.HashSet<>();
        for (InvoiceItem source : originalItems) {
            Long workRecordId = source.getWorkRecordId();
            if (workRecordId == null || !touchedWorkRecordIds.contains(workRecordId)) {
                continue;
            }
            if (source.getAmount() != null && source.getAmount().signum() < 0) {
                groupHasDeduction.add(workRecordId);
            }
            groupOriginalNet.merge(workRecordId,
                    source.getAmount() != null ? source.getAmount() : BigDecimal.ZERO,
                    BigDecimal::add);
            groupCumulativeNet.merge(workRecordId,
                    alreadyReturned.getOrDefault(source.getId(), BigDecimal.ZERO)
                            .add(returnAmounts.getOrDefault(source.getId(), BigDecimal.ZERO)),
                    BigDecimal::add);
        }
        for (Map.Entry<Long, BigDecimal> entry : groupOriginalNet.entrySet()) {
            BigDecimal originalNet = entry.getValue();
            BigDecimal cumulativeNet = groupCumulativeNet.getOrDefault(entry.getKey(), BigDecimal.ZERO);
            boolean exceeds = originalNet.signum() >= 0
                    ? cumulativeNet.compareTo(originalNet) > 0
                    : cumulativeNet.compareTo(originalNet) < 0;
            if (exceeds) {
                // 明細金額そのものは超えていないのに純額を超えるのは、控除行を
                // 残したまま基本・超過行だけを返還した場面（#1700）。明細超過の
                // 文言だと直し方が分からないため、控除行も一緒に返還するよう
                // 伝える専用文言にする。控除が理由でない超過は従来文言のまま。
                boolean deductionIsCause = groupHasDeduction.contains(entry.getKey())
                        && cumulativeNet.compareTo(originalNet) > 0;
                throw BusinessException.of(409, deductionIsCause
                        ? "error.invoice.returnExceedsNetOfDeductions"
                        : "error.invoice.returnExceedsOriginal");
            }
            // 控除行だけの返還のように累計純額が逆符号になると、その実績の
            // 実効請求額が原純額を超えて増える。明細超過ではないため専用文言。
            boolean opposite = (originalNet.signum() > 0 && cumulativeNet.signum() < 0)
                    || (originalNet.signum() < 0 && cumulativeNet.signum() > 0)
                    || (originalNet.signum() == 0 && cumulativeNet.signum() < 0);
            if (opposite) {
                throw BusinessException.of(409, "error.invoice.returnTotalInvalid");
            }
        }
        // この返還で全明細が全額になるか（全額なら返還済へ閉じて実績を解放する）。
        boolean fullyReturned = originalItems.stream().allMatch(source -> {
            BigDecimal amount = source.getAmount() != null ? source.getAmount() : BigDecimal.ZERO;
            BigDecimal cumulative = alreadyReturned.getOrDefault(source.getId(), BigDecimal.ZERO)
                    .add(returnAmounts.getOrDefault(source.getId(), BigDecimal.ZERO));
            return cumulative.compareTo(amount) == 0;
        });
        boolean rebillExcluded = request != null && Boolean.TRUE.equals(request.getRebillExcluded());
        if (rebillExcluded && !fullyReturned) {
            // 純粋取消は実績解放と対のため、全額返還でないと意味を持たない。
            throw BusinessException.of(400, "error.invoice.rebillExcludedRequiresFullReturn");
        }
        Customer customer = customerMapper.selectById(original.getCustomerId());

        Invoice invoice = new Invoice();
        invoice.setCustomerId(original.getCustomerId());
        invoice.setLegalEntityId(original.getLegalEntityId());
        invoice.setCostCenterId(original.getCostCenterId());
        invoice.setBillingMonth(returnMonth);
        invoice.setTaxRate(original.getTaxRate());
        invoice.setTaxRoundingMode(original.getTaxRoundingMode());
        invoice.setInvoiceType("RETURN");
        invoice.setOriginalInvoiceId(original.getId());
        invoice.setRebillExcludedFlag(rebillExcluded ? 1 : 0);
        invoice.setSubject(request != null && isNonBlank(request.getSubject())
                ? request.getSubject().trim()
                : isNonBlank(original.getSubject())
                        ? truncateSubject(original.getSubject() + "（返還）")
                        : truncateSubject(defaultSubject(customer, original.getBillingMonth()) + "（返還）"));
        invoice.setRemarks(request != null && isNonBlank(request.getRemarks())
                ? request.getRemarks().trim() : original.getRemarks());
        invoice.setStatus("未送付");
        invoice.setIssuedDate(issuedDate);
        // 返還請求書に支払期限は無い（期限超過・督促の対象にしない）。
        invoice.setDueDate(null);
        // 発行者・振込先・宛名は原請求書のsnapshotを引き継ぐ（発行時点を変えない）。
        invoice.setIssuerSnapshotJson(original.getIssuerSnapshotJson());
        invoice.setBankAccountSnapshotJson(original.getBankAccountSnapshotJson());
        invoice.setBillingContactSnapshotJson(original.getBillingContactSnapshotJson());
        if (invoice.getIssuerSnapshotJson() == null && customer != null) {
            freezeSnapshots(invoice, customer);
        }

        // 明細は符号反転して複製する。実績との対応は原請求書側に残すため workRecordId は
        // 持たせない。金額指定の部分返還では数量・単価の比例配分を推測せず、
        // 数量1式・単価=返還額として金額の正本を amount に置く。
        List<InvoiceItem> items = new java.util.ArrayList<>();
        int lineNo = 1;
        for (InvoiceItem source : originalItems) {
            BigDecimal returnAmount = returnAmounts.get(source.getId());
            if (returnAmount == null) {
                continue;
            }
            boolean wholeLine = returnAmount.compareTo(
                    source.getAmount() != null ? source.getAmount() : BigDecimal.ZERO) == 0;
            InvoiceItem item = new InvoiceItem();
            item.setWorkRecordId(null);
            item.setOriginalInvoiceItemId(source.getId());
            item.setLineType(source.getLineType() != null ? source.getLineType() : "ADJUST");
            item.setLineNo(lineNo++);
            item.setItemName(source.getItemName());
            item.setDetailText(source.getDetailText());
            item.setQuantity(wholeLine ? source.getQuantity() : BigDecimal.ONE);
            item.setUnit(wholeLine ? source.getUnit() : "式");
            item.setUnitPrice(wholeLine
                    ? (source.getUnitPrice() != null ? source.getUnitPrice().negate() : null)
                    : returnAmount.negate());
            item.setTaxCategory(source.getTaxCategory() != null ? source.getTaxCategory() : "10");
            item.setEngineerDisplayName(source.getEngineerDisplayName());
            item.setWorkPeriodFrom(source.getWorkPeriodFrom());
            item.setWorkPeriodTo(source.getWorkPeriodTo());
            item.setActualHours(source.getActualHours());
            item.setSettlementMin(source.getSettlementMin());
            item.setSettlementMax(source.getSettlementMax());
            item.setAmount(returnAmount.negate());
            item.setDescription(source.getDescription());
            items.add(item);
        }
        BigDecimal rate = original.getTaxRate() != null ? original.getTaxRate()
                : systemConfigService.getDecimal("billing.tax-rate", new BigDecimal("0.10"));
        TaxSummary summary = recalcTaxSummary(items, rate,
                taxRoundingMode(original.getTaxRoundingMode()));
        summary = adjustReturnTaxResidual(original, originalItems, alreadyReturned,
                returnAmounts, summary);
        applyTaxSummary(invoice, summary);

        // 部分返還の全体検証（PR #961 review 中2）。明細単位の累計検証だけでは、
        // 控除行（負額）だけの返還で返還合計が正額になったり、基本行だけの返還で
        // 累計返還後の実効請求額が負になったりする。税込合計で、今回返還合計が
        // 負額であることと、累計返還後の実効請求額が0以上であることを、
        // 原請求書行ロック下で検証する。全額返還は原請求書の正確な反転
        // （実効請求額0への閉じ）のため対象外。
        if (!fullyReturned) {
            BigDecimal effectiveAfter = (original.getTotal() != null
                    ? original.getTotal() : BigDecimal.ZERO)
                    .add(returnedTotal(invoiceId))
                    .add(summary.total());
            if (summary.total().signum() >= 0 || effectiveAfter.signum() < 0) {
                // 明細超過ではないため専用文言（PR #961 再review 低2）。
                throw BusinessException.of(409, "error.invoice.returnTotalInvalid");
            }
        }

        insertWithInvoiceNoRetry(invoice, returnMonth);
        for (InvoiceItem item : items) {
            item.setInvoiceId(invoice.getId());
            invoiceItemMapper.insert(item);
        }
        if (fullyReturned) {
            // 原請求書は返還済へ閉じる。未回収・期限超過・督促・入金登録の対象から外れ、
            // 実績は未請求へ戻るため、訂正後の請求書を実績から作り直せる。
            // 明細の請求権も解放する（残すと再請求が一意制約で必ず失敗する。#824）。
            invoiceItemMapper.update(null, new UpdateWrapper<InvoiceItem>()
                    .eq("invoice_id", original.getId())
                    .isNotNull("active_work_record_id")
                    .set("active_work_record_id", null));
            this.update(new UpdateWrapper<Invoice>()
                    .eq("id", original.getId())
                    .set("status", "返還済")
                    // 入金済だった原請求書の paid_date を返還済に残さない（PR #961 低1）。
                    .set("paid_date", null)
                    .setSql("version = version + 1"));
            original.setStatus("返還済");
            original.setPaidDate(null);
        } else {
            // 部分返還では実績・請求権は原請求書に残し、状態だけ一部返還へ
            // （実効請求額まで入金済みなら入金済）。残額の追加返還・入金は続けられる。
            restoreOriginalStatusAfterReturnChange(original);
        }
        auditInvoiceChange("POST", invoice.getId(),
                fullyReturned ? "INVOICE_RETURN_CREATE" : "INVOICE_PARTIAL_RETURN_CREATE");
        return invoice;
    }

    /**
     * 税率区分がこの返還で全額返還に達したら、その区分の税額を
     * 「原税額 − 既返還税額」の残差で確定する（#858-10）。
     * 部分返還を複数枚に分けると税率ごとの端数処理が枚数分走り、合計が原税額と
     * 数円ずれるため、最後の1枚で残差を吸収して累計を原請求書と一致させる。
     * 区分が全額に達しない間は通常どおり税率ごとに1回の端数処理。
     */
    private TaxSummary adjustReturnTaxResidual(Invoice original, List<InvoiceItem> originalItems,
                                               Map<Long, BigDecimal> alreadyReturned,
                                               Map<Long, BigDecimal> returnAmounts,
                                               TaxSummary summary) {
        BigDecimal tax10 = summary.tax10();
        BigDecimal tax8 = summary.tax8();
        for (String category : List.of("10", "8R")) {
            BigDecimal originalTaxable = BigDecimal.ZERO;
            BigDecimal cumulativeReturned = BigDecimal.ZERO;
            for (InvoiceItem source : originalItems) {
                String sourceCategory = source.getTaxCategory() != null
                        ? source.getTaxCategory() : "10";
                if (!category.equals(sourceCategory)) {
                    continue;
                }
                originalTaxable = originalTaxable.add(
                        source.getAmount() != null ? source.getAmount() : BigDecimal.ZERO);
                cumulativeReturned = cumulativeReturned
                        .add(alreadyReturned.getOrDefault(source.getId(), BigDecimal.ZERO))
                        .add(returnAmounts.getOrDefault(source.getId(), BigDecimal.ZERO));
            }
            if (originalTaxable.signum() == 0
                    || cumulativeReturned.compareTo(originalTaxable) != 0) {
                continue;
            }
            BigDecimal originalTax = "10".equals(category) ? original.getTax10() : original.getTax8();
            if (originalTax == null) {
                continue;
            }
            BigDecimal priorReturnTax = BigDecimal.ZERO;
            for (Invoice returned : returnInvoicesOf(original.getId())) {
                BigDecimal prior = "10".equals(category) ? returned.getTax10() : returned.getTax8();
                priorReturnTax = priorReturnTax.add(prior != null ? prior : BigDecimal.ZERO);
            }
            BigDecimal residualTax = originalTax.negate().subtract(priorReturnTax);
            if ("10".equals(category)) {
                tax10 = residualTax;
            } else {
                tax8 = residualTax;
            }
        }
        BigDecimal tax = tax10.add(tax8);
        return new TaxSummary(summary.subtotal(), tax, summary.subtotal().add(tax),
                summary.taxable10(), tax10, summary.taxable8(), tax8, summary.exemptAmount(),
                summary.outOfScopeAmount(), summary.nonTaxableAmount());
    }

    @Override
    public List<String> deliveryWarnings(Long invoiceId) {
        Invoice invoice = this.getById(invoiceId);
        if (invoice == null) {
            throw BusinessException.of("error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
        assertSalesDataScopeCustomer(invoice.getCustomerId());
        return registrationWarnings(invoice);
    }

    /**
     * 送付プレビューの警告（i18nキー）。発行・送付は止めない。
     * 登録番号・振込先は発行者snapshot／プロフィール解決結果だけで判定する
     * （複数法人で他法人の company.* を見て警告が消える食い違いを防ぐ）。
     * 顧客別振込先上書きがある請求書は、すり替え防止のため確認を促す。
     */
    private List<String> registrationWarnings(Invoice invoice) {
        com.ses.dto.form.IssuerSnapshot issuer = issuerProfileService != null
                ? issuerProfileService.resolveForDocument(
                        invoice.getIssuerSnapshotJson(), invoice.getLegalEntityId(), "INVOICE")
                : null;
        issuer = applyBankSnapshot(issuer, invoice.getBankAccountSnapshotJson());
        List<String> warnings = new java.util.ArrayList<>();
        if (issuer == null || !isNonBlank(issuer.registrationNumber())) {
            warnings.add("invoice.warning.registrationNumberMissing");
        }
        if (issuer == null || !isNonBlank(issuer.bankLine())) {
            warnings.add("invoice.warning.bankAccountMissing");
        }
        Customer customer = invoice.getCustomerId() != null
                ? customerMapper.selectById(invoice.getCustomerId()) : null;
        if (hasBankOverride(customer)) {
            warnings.add("invoice.warning.customerBankOverride");
        }
        // 締め済み月の返還では実績が未請求へ戻っても、締めを解除するまで再請求できない。
        // 未請求一覧に残り続ける理由が分かるよう、返還請求書と返還済み原請求書で案内する（#824）。
        String rebillMonth = null;
        if ("返還済".equals(invoice.getStatus())) {
            rebillMonth = invoice.getBillingMonth();
        } else if ("RETURN".equals(invoice.getInvoiceType())
                && invoice.getOriginalInvoiceId() != null) {
            Invoice original = this.baseMapper.selectById(invoice.getOriginalInvoiceId());
            rebillMonth = original != null ? original.getBillingMonth() : null;
        }
        if (isNonBlank(rebillMonth)) {
            try {
                if (monthlyClosingService.isClosed(rebillMonth)) {
                    warnings.add("invoice.warning.rebillAfterReopen");
                }
            } catch (RuntimeException e) {
                // 警告は補助情報。締め状態を確認できない場合は警告なしで続ける。
                log.warn("[請求書] 締め状態を確認できませんでした: invoiceId={} month={} error={}",
                        invoice.getId(), rebillMonth, e.getMessage());
            }
        }
        return warnings;
    }

    @Override
    public com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.invoice.InvoiceListDto> pageForList(
            com.baomidou.mybatisplus.extension.plugins.pagination.Page<Invoice> page,
            com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<Invoice> query) {
        // 一覧も詳細と同じ法人範囲に絞る（#1537）。法人が一意に決まらない
        // 利用者は詳細と同じく403。定時・内部batch文脈だけtenant全体。
        // 顧客法人との一致・未削除・tenant一致も残高SQLと揃える。
        Long legalEntityId = legalEntityIdForRead();
        if (legalEntityId != null) {
            String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
            query.eq("legal_entity_id", legalEntityId);
            query.apply("EXISTS (SELECT 1 FROM m_customer c WHERE c.id = t_invoice.customer_id "
                            + "AND c.deleted_flag = 0 AND c.tenant_id = {0} AND c.legal_entity_id = {1})",
                    tenantId, legalEntityId);
        }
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
        java.util.Set<Long> pageIds = source.getRecords().stream()
                .map(Invoice::getId).filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        java.util.List<Invoice> returnRows = pageIds.isEmpty() ? java.util.List.of()
                : this.baseMapper.selectList(new QueryWrapper<Invoice>()
                        .select("original_invoice_id", "total")
                        .eq("invoice_type", "RETURN")
                        .in("original_invoice_id", pageIds));
        java.util.List<Invoice> returns = returnRows == null ? java.util.List.of() : returnRows;
        java.util.Set<Long> returnedOriginalIds = returns.stream()
                        .map(Invoice::getOriginalInvoiceId)
                        .collect(java.util.stream.Collectors.toSet());
        // 入金残高の正本は実効請求額（原請求額＋返還額）。一覧の行ごとに
        // 返還合計を集計して渡し、画面が原請求額から残高を数えないようにする（#999）。
        java.util.Map<Long, BigDecimal> returnedTotals = new java.util.HashMap<>();
        for (Invoice returned : returns) {
            if (returned.getOriginalInvoiceId() != null) {
                returnedTotals.merge(returned.getOriginalInvoiceId(),
                        returned.getTotal() != null ? returned.getTotal() : BigDecimal.ZERO,
                        BigDecimal::add);
            }
        }
        // 請求書は送付済でもメールの送信は後から失敗し得る。最新の送付結果を添える（#1266）。
        java.util.Map<Long, String> deliveryStatuses = latestDeliveryStatuses(pageIds);
        result.setRecords(source.getRecords().stream()
                .map(invoice -> {
                    com.ses.dto.invoice.InvoiceListDto dto = com.ses.dto.invoice.InvoiceListDto.from(
                            invoice, customerNames.get(invoice.getCustomerId()));
                    dto.setReturned(returnedOriginalIds.contains(invoice.getId())
                            || "返還済".equals(invoice.getStatus()));
                    BigDecimal total = invoice.getTotal() != null ? invoice.getTotal() : BigDecimal.ZERO;
                    // 返還請求書自身は返還の対象ではないため、実効額はそのままの合計。
                    BigDecimal returnedTotal = "RETURN".equals(invoice.getInvoiceType())
                            ? BigDecimal.ZERO
                            : returnedTotals.getOrDefault(invoice.getId(), BigDecimal.ZERO);
                    dto.setReturnedTotal(returnedTotal);
                    dto.setEffectiveTotal(total.add(returnedTotal));
                    dto.setDeliveryStatus(deliveryStatuses.get(invoice.getId()));
                    return dto;
                })
                .toList());
        return result;
    }

    /** 請求書ごとの最新の送付メールの状態。1ページ分をまとめて読む（N+1を作らない）。 */
    private java.util.Map<Long, String> latestDeliveryStatuses(java.util.Set<Long> invoiceIds) {
        if (mailDeliveryMapper == null || invoiceIds.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.List<com.ses.entity.MailDelivery> deliveries = mailDeliveryMapper.selectList(
                new QueryWrapper<com.ses.entity.MailDelivery>()
                        .select("id", "invoice_id", "status")
                        .eq("purpose", com.ses.entity.MailDelivery.PURPOSE_INVOICE_DELIVERY)
                        .in("invoice_id", invoiceIds)
                        .orderByAsc("id"));
        java.util.Map<Long, String> statuses = new java.util.HashMap<>();
        if (deliveries != null) {
            deliveries.forEach(delivery -> statuses.put(delivery.getInvoiceId(), delivery.getStatus()));
        }
        return statuses;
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

        // 明細は line_no 順（旧明細は line_no が無いため id 順に落ちる）。既存請求書は再計算しない。
        List<InvoiceItem> items = itemsOf(id);
        // #864: 既存明細の「- 様」は表示時に実績から要員を辿ってフォールバック表示へ直す。
        resolveLegacyEngineerDisplayNames(items, invoice);

        // 明細ごとの累計返還・残り返還可能額（部分返還UIの上限表示。#858-10）。
        if (!"RETURN".equals(invoice.getInvoiceType())) {
            Map<Long, BigDecimal> returnedByItem = returnedByOriginalItem(id, null);
            for (InvoiceItem item : items) {
                BigDecimal returned = returnedByItem.getOrDefault(item.getId(), BigDecimal.ZERO);
                item.setReturnedAmount(returned);
                item.setReturnableAmount((item.getAmount() != null ? item.getAmount()
                        : BigDecimal.ZERO).subtract(returned));
            }
        }
        InvoiceDetailDto dto = new InvoiceDetailDto();
        org.springframework.beans.BeanUtils.copyProperties(invoice, dto);
        dto.setPaidTotal(sumPaid(id));
        dto.setReturnedTotal("RETURN".equals(invoice.getInvoiceType())
                ? BigDecimal.ZERO : returnedTotal(id));
        dto.setEffectiveTotal(effectiveTotal(invoice));
        dto.setCustomer(customer);
        dto.setItems(items);
        // #1682: 対象外（不課税）と非課税の内訳は明細から出す。ヘッダーの
        // exempt_amount（両者の合計）と明細合計が一致しない旧・不整合データでは
        // 内訳を推測せず null のままにし、表示側は従来の一括表示へ倒す。
        if (invoice.getExemptAmount() != null) {
            BigDecimal outOfScope = BigDecimal.ZERO;
            BigDecimal nonTaxable = BigDecimal.ZERO;
            for (InvoiceItem item : items) {
                BigDecimal amount = item.getAmount() != null ? item.getAmount() : BigDecimal.ZERO;
                if ("EXEMPT".equals(item.getTaxCategory())) {
                    outOfScope = outOfScope.add(amount);
                } else if ("NONTAX".equals(item.getTaxCategory())) {
                    nonTaxable = nonTaxable.add(amount);
                }
            }
            if (outOfScope.add(nonTaxable).compareTo(invoice.getExemptAmount()) == 0) {
                dto.setOutOfScopeAmount(outOfScope);
                dto.setNonTaxableAmount(nonTaxable);
            }
        }
        dto.setAddressee(parseAddressee(invoice.getBillingContactSnapshotJson()));
        dto.setWarnings(registrationWarnings(invoice));
        // 返還請求書は元請求書番号・元取引年月日を印字する（適格返還請求書の記載事項。#824）。
        // 元取引年月日は文書台帳の取引年月日と同じ定義（発行日、無ければ対象月末）。
        if ("RETURN".equals(invoice.getInvoiceType()) && invoice.getOriginalInvoiceId() != null) {
            Invoice original = this.getById(invoice.getOriginalInvoiceId());
            if (original != null) {
                dto.setOriginalInvoiceNo(original.getInvoiceNo());
                dto.setOriginalTransactionDate(original.getIssuedDate() != null
                        ? original.getIssuedDate()
                        : isNonBlank(original.getBillingMonth())
                                ? com.ses.common.util.DateUtils.parseYearMonth(original.getBillingMonth())
                                        .atEndOfMonth()
                                : null);
            }
        }

        // 発行者情報は発行時点snapshot優先。無ければ法人プロフィール／legacy設定から解決する（#823）。
        com.ses.dto.form.IssuerSnapshot issuer = issuerProfileService != null
                ? issuerProfileService.resolveForDocument(invoice.getIssuerSnapshotJson(),
                        invoice.getLegalEntityId(), "INVOICE")
                : null;
        issuer = applyBankSnapshot(issuer, invoice.getBankAccountSnapshotJson());
        dto.setIssuer(issuer);
        if (issuer != null) {
            dto.setCompanyName(issuer.legalName() != null ? issuer.legalName() : "");
            dto.setCompanyRegistrationNumber(
                    issuer.registrationNumber() != null ? issuer.registrationNumber() : "");
            dto.setCompanyAddress(issuer.addressLine() != null ? issuer.addressLine() : "");
            dto.setCompanyBankInfo(issuer.bankLine() != null ? issuer.bankLine() : "");
        } else {
            dto.setCompanyName(systemConfigService.getString("company.name", ""));
            dto.setCompanyRegistrationNumber(systemConfigService.getString("company.invoice-registration-number", ""));
            dto.setCompanyAddress(systemConfigService.getString("company.address", ""));
            dto.setCompanyBankInfo(systemConfigService.getString("company.bank-info", ""));
        }
        // 適用税率は保存値(生成時点)を優先し、NULL(本対応以前の既存行)のみ現在設定へフォールバックする。
        BigDecimal rate = invoice.getTaxRate() != null
                ? invoice.getTaxRate()
                : systemConfigService.getDecimal("billing.tax-rate", new BigDecimal("0.10"));
        if (rate == null) {
            rate = new BigDecimal("0.10");
        }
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

    @Override
    public void assertAccessibleLegalEntity(Long invoiceId) {
        Invoice invoice = invoiceId == null ? null : baseMapper.selectById(invoiceId);
        if (invoice == null) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }
        assertInvoiceLegalEntity(invoice);
    }

    /** 一覧・集計で絞る法人。未配線・曖昧は詳細と同じくfail-closed。 */
    private Long legalEntityIdForRead() {
        if (legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        try {
            return legalEntityContextService.resolveLegalEntityIdForRead();
        } catch (BusinessException e) {
            // 法人が2種類以上で一意に決まらない時は閉じたままにする（#1537）が、理由と直し方は伝える（#1851）。
            if ("LEGAL_ENTITY_CONTEXT_REQUIRED".equals(e.getMessageKey())) {
                throw BusinessException.of(403, "error.invoice.legalEntityAmbiguous");
            }
            throw e;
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
        // 督促に使えない雛形は行ごとの失敗にせず、送信前に全体を拒否する（#1217）。
        assertReminderTemplate(templateId);
        java.time.LocalDate targetDate = asOf != null ? asOf : legalEntityContextService.requireCurrentDate();

        // 同一リクエスト内の重複IDは冪等にSKIP。各請求は独立の短トランザクションで処理する。
        java.util.Map<Long, String> invoiceNoById = new java.util.HashMap<>();
        for (Long id : invoiceIds) {
            if (id == null) {
                continue;
            }
            if (invoiceNoById.containsKey(id)) {
                results.add(new com.ses.dto.mail.BulkReminderRowResult(
                        id, invoiceNoById.get(id), "SKIPPED", "error.invoice.reminderDuplicate", null));
                continue;
            }
            com.ses.dto.mail.BulkReminderRowResult row = sendReminderInShortTx(id, templateId, targetDate);
            invoiceNoById.put(id, row.getInvoiceNo());
            results.add(row);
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
        String invoiceNo = null;
        try {
            Invoice invoice = this.baseMapper.selectById(id);
            if (invoice == null) {
                return new com.ses.dto.mail.BulkReminderRowResult(
                        id, null, "FAILED", "error.invoice.notFound", null);
            }
            assertInvoiceLegalEntity(invoice);
            assertSalesDataScopeCustomer(invoice.getCustomerId());
            invoiceNo = invoice.getInvoiceNo();
            if ("入金済".equals(invoice.getStatus())) {
                return new com.ses.dto.mail.BulkReminderRowResult(
                        id, invoiceNo, "SKIPPED", "error.invoice.reminderAlreadyPaid", null);
            }
            if ("RETURN".equals(invoice.getInvoiceType()) || "返還済".equals(invoice.getStatus())) {
                return new com.ses.dto.mail.BulkReminderRowResult(
                        id, invoiceNo, "SKIPPED", "error.invoice.reminderNotAllowed", null);
            }
            if (!InvoiceService.isOverdue(invoice.getStatus(), invoice.getDueDate(), targetDate)) {
                return new com.ses.dto.mail.BulkReminderRowResult(
                        id, invoiceNo, "SKIPPED", "error.invoice.reminderNotOverdue", null);
            }
            // 同日に督促済みなら二通目を送らない（#1217。行督促と同じ判断）。
            if (reminderSentOn(id, targetDate)) {
                return new com.ses.dto.mail.BulkReminderRowResult(
                        id, invoiceNo, "SKIPPED", "error.invoice.reminderSentToday", null);
            }
            com.ses.entity.Customer customer = customerMapper.selectById(invoice.getCustomerId());
            if (customer == null) {
                return new com.ses.dto.mail.BulkReminderRowResult(
                        id, invoiceNo, "FAILED", "error.invoice.customerNotFound", null);
            }
            // 宛先は行督促と同じ決定（主担当→旧連絡先）。旧連絡先だけ見ると、画面で作った顧客
            // （旧連絡先の入力欄が無い）には一括督促が1件も送れなかった（#1217）。
            ReminderRecipient recipient =
                    resolveReminderRecipient(invoice.getCustomerId(), customer, null, false, targetDate);
            if (recipient == null) {
                return new com.ses.dto.mail.BulkReminderRowResult(
                        id, invoiceNo, "FAILED", "error.invoice.customerEmailMissing", null);
            }

            BigDecimal paidTotal = BigDecimal.ZERO;
            List<InvoicePayment> payments = invoicePaymentMapper.selectList(
                    new QueryWrapper<InvoicePayment>()
                            .eq("invoice_id", id)
                            .eq("cancelled_flag", 0));
            for (InvoicePayment p : payments) {
                paidTotal = paidTotal.add(p.getAmount() != null ? p.getAmount() : BigDecimal.ZERO)
                        .add(p.getFee() != null ? p.getFee() : BigDecimal.ZERO);
            }
            BigDecimal balance = effectiveTotal(invoice).subtract(paidTotal);
            if (balance.signum() <= 0) {
                return new com.ses.dto.mail.BulkReminderRowResult(
                        id, invoiceNo, "SKIPPED", "error.invoice.reminderNotAllowed", null);
            }

            long overdueDays = ChronoUnit.DAYS.between(invoice.getDueDate(), targetDate);
            java.util.Map<String, String> params = new java.util.HashMap<>();
            params.put("invoiceNo", invoice.getInvoiceNo());
            params.put("customerName", customer.getCompanyName());
            params.put("billingMonth", invoice.getBillingMonth());
            params.put("total", invoice.getTotal() != null ? invoice.getTotal().toPlainString() : "0");
            params.put("balance", balance.toPlainString());
            params.put("dueDate", invoice.getDueDate().toString());
            params.put("overdueDays", String.valueOf(overdueDays));

            MailDispatchResult sent = mailService.sendWithTemplate(templateId, params, recipient.email(), id,
                    recipient.contactId(), null,
                    com.ses.entity.MailDelivery.PURPOSE_INVOICE_REMINDER);
            return new com.ses.dto.mail.BulkReminderRowResult(
                    id, invoiceNo, sent.getStatus(), null, sent.getDeliveryId());
        } catch (Exception e) {
            log.warn("一括督促の送信に失敗しました invoiceId={}", id, e);
            // 例外メッセージを画面へ返さない（業務コード / i18n キーのみ）。
            return new com.ses.dto.mail.BulkReminderRowResult(
                    id, invoiceNo, "FAILED", reminderFailureReason(e), null);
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
