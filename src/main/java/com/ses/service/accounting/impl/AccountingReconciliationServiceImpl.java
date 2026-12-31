package com.ses.service.accounting.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.accounting.AccountingReconciliationSummaryDto;
import com.ses.dto.accounting.AccountingReconciliationSummaryDto.ReconciliationItemDto;
import com.ses.dto.accounting.canonical.CanonicalPaymentSync;
import com.ses.entity.*;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.InvoicePaymentMapper;
import com.ses.mapper.SystemConfigMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.accounting.AccountingOrganizationResolver;
import com.ses.service.accounting.AccountingProvider;
import com.ses.service.accounting.AccountingProviderFactory;
import com.ses.service.accounting.AccountingReconciliationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import com.ses.service.security.OrganizationScopeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;

/**
 * 会計・支払月次照合サービス実装 (B3 / design §5, §6.1, §6.2, §6.3 / P1-09).
 * <p>
 * - 売上、BP仕入、要員経費、請求書入金 (t_invoice_payment) の 4 母集団完全照合。
 * - freee 取引一覧の実外部金額突合。
 * - 振込手数料込み総消込突合 (amount + fee) および曖昧入金 (PAYMENT_AMBIGUOUS) の fail-closed。
 * - 未接続・トークンなし・外部 API 取得失敗・50ページ到達時の厳格 fail-closed (readyForClosing = false)。
 * - 生例外・PII の完全遮断。
 * </p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AccountingReconciliationServiceImpl implements AccountingReconciliationService {

    private final InvoiceMapper invoiceMapper;
    private final BpPaymentMapper bpPaymentMapper;
    private final CustomerMapper customerMapper;
    private final WorkRecordMapper workRecordMapper;
    private final ExpenseRequestMapper expenseRequestMapper;
    private final InvoicePaymentMapper invoicePaymentMapper;
    private final EngineerMapper engineerMapper;
    private final IntegrationJobService jobService;
    private final IntegrationConnectionService connectionService;
    private final AccountingProviderFactory providerFactory;
    private final AccountingOrganizationResolver organizationResolver;
    private final OrganizationScopeService organizationScopeService;
    private final SystemConfigMapper systemConfigMapper;
    private final ObjectMapper objectMapper;

    private static final String IGNORE_CONFIG_PREFIX = "accounting.reconciliation.ignore.";

    /**
     * freee連携を使うか（{@code freee.enabled}、prodの既定はfalse）。falseは「freeeを使わない構成」であり、
     * 未接続を理由に月次締めを止めない（#650）。初期値trueはSpringの外でnewした場合に従来の挙動を保つため。
     */
    @org.springframework.beans.factory.annotation.Value("${freee.enabled:true}")
    private boolean freeeEnabled = true;

    /** 締め済み月かどうか（#1178の理由文言用）。循環を避けるためサービスでなくMapperを任意注入する。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.MonthlyClosingMapper monthlyClosingMapper;

    /** 入金消込の差額取引の帰属確認（#1709）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.BankDepositMapper bankDepositMapper;

    /** BP支払の税抜・税・税込の解決（#1565）。送信金額と同じ税込で照合する。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.accounting.BpPurchaseAmountResolver bpAmountResolver;

    /** 税率・端数設定の読み取り（resolver未注入時のフォールバックでも同じ設定を使う）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.SystemConfigService systemConfigService;

    private com.ses.service.accounting.BpPurchaseAmountResolver bpAmounts() {
        return bpAmountResolver != null ? bpAmountResolver
                : new com.ses.service.accounting.BpPurchaseAmountResolver(systemConfigService);
    }

    private boolean isMonthClosed(String tenantId, String month) {
        if (monthlyClosingMapper == null) {
            return false;
        }
        com.ses.entity.MonthlyClosing row = monthlyClosingMapper.selectByTenantAndMonth(tenantId, month);
        return row != null && row.getConfirmedAt() != null;
    }

    @Override
    public AccountingReconciliationSummaryDto reconcileMonth(String month) {
        return reconcileMonth(month, true);
    }

    /**
     * @param applyViewerScope 閲覧者の組織scopeで母集団を絞るか（#638）。
     *                         月次締めの可否は全社の差異で決まるため、確定経路では絞らない。
     *                         絞ったまま判定すると範囲外の差異が残っていても月が締まってしまう。
     */
    private AccountingReconciliationSummaryDto reconcileMonth(String month, boolean applyViewerScope) {
        // R4-T06: 月はテナントタイムゾーン基準の「今月」を既定とする (design §6.1)
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        java.time.ZoneId zoneId = AccountingTenantContextHolder.getZoneId();
        if (month == null || month.isBlank()) {
            month = YearMonth.now(zoneId).toString();
        }

        if (!freeeEnabled) {
            // freeeを使わない構成では外部照合の母集団自体が無い。未送信・未接続を差異として数えると
            // 一度も締められないため、照合対象外として返す（#650）。freee有効時の未接続は従来どおりfail-closed。
            YearMonth.parse(month);
            // scope限定の閲覧は全社の締め可否を断言できない。照合対象外でも「締可」とは表示しない（#638）。
            boolean scopeLimited = applyViewerScope
                    && organizationScopeService != null && !organizationScopeService.hasFullAccess();
            return AccountingReconciliationSummaryDto.builder()
                    .month(month)
                    .readyForClosing(!scopeLimited)
                    .reconciliationSkipped(true)
                    .scopeLimited(scopeLimited)
                    .items(List.of())
                    .build();
        }

        YearMonth ymMonth = YearMonth.parse(month);
        LocalDate startOfMonth = ymMonth.atDay(1);
        LocalDate endOfMonth = ymMonth.atEndOfMonth();

        List<ReconciliationItemDto> items = new ArrayList<>();
        Map<String, String> ignoreMap = loadIgnoreMap(month);
        // 締め済み月は送信ガードが止めるため、未送信の理由に対処（締め解除して送信／除外理由の記録）を出す（#1178）。
        boolean monthClosed = isMonthClosed(tenantId, month);

        IntegrationConnection conn = resolveConnection(tenantId, null, "freee", "accounting");
        boolean externalFetchFailed = false;
        boolean externalConnectionMissing = false;
        AccountingProvider provider = null;
        List<CanonicalPaymentSync> extDeals = new ArrayList<>();    // deal単位 (売上/仕入/経費照合・EXTERNAL_ONLY)
        List<CanonicalPaymentSync> extPayments = new ArrayList<>(); // payment単位 (入金 1:1 消込)

        // 外部 API からのデータ取得 (P1-09: トークンなし、未接続、API 障害、50ページ上限、重複ID時は fail-closed)
        // #650: 再認証が必要な接続（REAUTH_REQUIRED）はトークンが残っていても取得できない。
        // 汎用の外部取得失敗に混ぜず、接続不足として独立した理由で返す（締め時の案内も接続必須になる）。
        boolean reauthRequired = conn != null && "REAUTH_REQUIRED".equals(conn.getStatus());
        if (conn == null || reauthRequired
                || conn.getEncryptedTokens() == null || conn.getEncryptedTokens().isBlank()) {
            externalFetchFailed = true;
            externalConnectionMissing = true;
            items.add(ReconciliationItemDto.builder()
                    .category("EXTERNAL_FETCH_ERROR")
                    .partnerName("外部サービス")
                    .partnerNameKey("accounting.reconcile.externalService")
                    .status("AMOUNT_MISMATCH")
                    .discrepancyReason(reauthRequired
                            ? "外部連携の再認証が必要なため外部照合を実行できませんでした (エラーコード: REAUTH_REQUIRED)"
                            : "外部連携接続マスタまたは認証トークンが未設定のため外部照合を実行できませんでした (エラーコード: UNAUTHORIZED)")
                    .discrepancyReasonKey(reauthRequired
                            ? "accounting.reconcileReason.reauthRequired"
                            : "accounting.reconcileReason.unauthorized")
                    .build());
        } else {
            try {
                provider = providerFactory.getProvider(conn);
                com.ses.dto.accounting.PaymentFetchResult fetchResult = provider.fetchPayments(conn, startOfMonth, endOfMonth);
                extDeals = fetchResult != null && fetchResult.getDeals() != null ? fetchResult.getDeals() : new ArrayList<>();
                extPayments = fetchResult != null && fetchResult.getPayments() != null ? fetchResult.getPayments() : new ArrayList<>();
                if (fetchResult != null && (fetchResult.isPageCapReached() || fetchResult.isDuplicateDealId()
                        || fetchResult.isDuplicatePaymentId() || fetchResult.isFetchFailed())) {
                    externalFetchFailed = true;
                    // 表示名キー・引数は差異を作る側で原文と一緒に持つ（日本語文言の一致で後から決めると、
                    // 文言を変えたときに黙って翻訳されなくなるため。#603）
                    String reason;
                    String reasonKey;
                    List<String> reasonArgs = null;
                    if (fetchResult.isPageCapReached()) {
                        reason = "外部取引一覧の取得が50ページ(5,000件)上限に到達しました。絞り込みまたはfreee側の確認が必要です (エラーコード: PAGE_CAP_REACHED)";
                        reasonKey = "accounting.reconcileReason.pageCap";
                    } else if (fetchResult.isDuplicateDealId()) {
                        reason = "外部取引一覧に重複する取引IDが含まれており、照合を実行できません (エラーコード: DUPLICATE_DEAL_ID)";
                        reasonKey = "accounting.reconcileReason.duplicateDeal";
                    } else if (fetchResult.isDuplicatePaymentId()) {
                        reason = "外部取引一覧に重複する決済IDが含まれており、照合を実行できません (エラーコード: DUPLICATE_PAYMENT_ID)";
                        reasonKey = "accounting.reconcileReason.duplicatePayment";
                    } else {
                        String errorCode = fetchResult.getErrorCode() != null ? fetchResult.getErrorCode() : "EXTERNAL_API_ERROR";
                        reason = "外部システムからの取引実績取得に失敗しました (エラーコード: " + errorCode + ")";
                        reasonKey = "accounting.reconcileReason.fetchFailed";
                        reasonArgs = List.of(errorCode);
                    }
                    items.add(ReconciliationItemDto.builder()
                            .category("EXTERNAL_FETCH_ERROR")
                            .partnerName("外部サービス")
                            .partnerNameKey("accounting.reconcile.externalService")
                            .status("AMOUNT_MISMATCH")
                            .discrepancyReason(reason)
                            .discrepancyReasonKey(reasonKey)
                            .discrepancyReasonArgs(reasonArgs)
                            .build());
                }
            } catch (Exception e) {
                log.error("External payments fetch failed for month={}, error_code=EXTERNAL_API_ERROR", month);
                externalFetchFailed = true;
                items.add(ReconciliationItemDto.builder()
                        .category("EXTERNAL_FETCH_ERROR")
                        .partnerName("外部サービス")
                        .partnerNameKey("accounting.reconcile.externalService")
                        .status("AMOUNT_MISMATCH")
                        .discrepancyReason("外部システムからの取引実績取得に失敗しました (エラーコード: EXTERNAL_API_ERROR)")
                        .discrepancyReasonKey("accounting.reconcileReason.fetchFailed")
                        .discrepancyReasonArgs(List.of("EXTERNAL_API_ERROR"))
                        .build());
            }
        }

        // 組織スコープの事前判定 (P1-06)
        boolean isManager = applyViewerScope
                && (organizationScopeService != null && !organizationScopeService.hasFullAccess());
        LocalDate scopeAsOf = LocalDate.now(zoneId);
        Set<Long> allowedOrgIds = isManager ? organizationScopeService.allowedOrganizationIds(scopeAsOf) : Collections.emptySet();
        // 会計側の組織導出（原価センタ／担当営業の所属）は業務一覧の母集団（要員の所属）と一致しない。
        // 営業部所属のマネージャーに、契約一覧では0件の全社BP支払が見えていた（#638）ため、
        // scoped SQLの結果を業務母集団との積集合へさらに絞る（広げる方向には使わない）。
        // 明示された原価センタが許可組織のものでも例外にしない。原価センタは他部門の要員の
        // 請求・BP支払へ付けられ得るため、他の一覧と同じ業務母集団を必要条件にする（#638）。
        Set<Long> allowedInvoiceIds = isManager
                ? organizationScopeService.allowedInvoiceIds(scopeAsOf) : null;
        Set<Long> allowedContractIds = isManager
                ? organizationScopeService.allowedContractIds(scopeAsOf) : null;

        // 外部取引 (deal単位) のマッピング用インデックス (dealId -> CanonicalPaymentSync)
        Map<String, CanonicalPaymentSync> extDealMap = new HashMap<>();
        for (CanonicalPaymentSync ext : extDeals) {
            if (ext.getDealId() != null) {
                extDealMap.put(ext.getDealId(), ext);
            }
        }
        Set<String> matchedExternalDealIds = new HashSet<>();
        // 一覧は決済済み全件＋対象月に発生した未決済。前月以前に発生した未決済や、2回の取得の間に決済済みになった
        // 取引は一覧に無いので、送信ジョブの取引IDを個別に照会してから「削除または未存在」と判定する。
        SentDealResolver sentDeals = new SentDealResolver(externalFetchFailed ? null : provider, conn, extDealMap);

        // ============================================================
        // 1. 母集団 1: 売上請求 (t_invoice)
        // ============================================================
        // R1-P1-06: マネージャーは組織条件を最初のSQLへ適用 (空集合時は DB レベルで 1=0)
        List<Invoice> invoices;
        if (isManager) {
            invoices = invoiceMapper.selectForReconciliationScoped(month, new java.util.ArrayList<>(allowedOrgIds))
                    .stream().filter(inv -> allowedInvoiceIds.contains(inv.getId())).toList();
        } else {
            invoices = invoiceMapper.selectList(new LambdaQueryWrapper<Invoice>()
                    .eq(Invoice::getBillingMonth, month));
        }

        // 返還請求書はfreeeへ送らないため照合母集団から外す（INTERNAL_ONLYにしない）。
        // 原請求書のfreee取引の取消・修正はfreee側で行う。
        // 全額返還で「返還済」になった原請求書も送れないため同じく外す（#1178 / GE-16）。
        // 送信済みだった場合はfreee取引が EXTERNAL_ONLY として残り、freee側の取消を促す。
        invoices = invoices.stream()
                .filter(inv -> !"RETURN".equals(inv.getInvoiceType()))
                .filter(inv -> !"返還済".equals(inv.getStatus()))
                .toList();
        for (Invoice inv : invoices) {
            Customer cust = inv.getCustomerId() != null ? customerMapper.selectById(inv.getCustomerId()) : null;
            String partnerName = cust != null ? cust.getCompanyName() : "顧客ID:" + inv.getCustomerId();
            String partnerNameKey = cust != null ? null : "accounting.reconcile.customerId";
            List<String> partnerNameArgs = cust != null ? null : List.of(String.valueOf(inv.getCustomerId()));

            IntegrationJob latestJob = jobService.getLatestJob("INVOICE", inv.getId(), "SALES_INVOICE_SYNC");
            String itemKey = "SALES:" + inv.getId();
            String ignoreReason = ignoreMap.get(itemKey);

            if (latestJob != null && "SUCCEEDED".equals(latestJob.getStatus()) && latestJob.getExternalId() != null) {
                String dealId = latestJob.getExternalId();
                CanonicalPaymentSync extDeal = sentDeals.find(dealId);

                if (extDeal == null) {
                    // P1-09: 外部取引が削除または未存在の場合は INTERNAL_ONLY (fail-closed)
                    items.add(ReconciliationItemDto.builder()
                            .category("SALES")
                            .internalId(inv.getId())
                            .internalNo(inv.getInvoiceNo())
                            .partnerName(partnerName)
                            .partnerNameKey(partnerNameKey)
                            .partnerNameArgs(partnerNameArgs)
                            .internalAmount(inv.getTotal())
                            .externalDealId(dealId)
                            .externalRefNo(inv.getInvoiceNo())
                            .externalAmount(BigDecimal.ZERO)
                            .status(ignoreReason != null ? "IGNORED"
                                    : sentDeals.lookupFailed(dealId) ? "AMOUNT_MISMATCH" : "INTERNAL_ONLY")
                            .discrepancyReason(sentDeals.lookupFailed(dealId)
                                    ? "freee取引の照会に失敗しました (dealId=" + dealId + ")"
                                    : "freee取引が削除または未存在 (dealId=" + dealId + ")")
                            .discrepancyReasonKey(sentDeals.lookupFailed(dealId)
                                    ? "accounting.reconcileReason.lookupFailed" : "accounting.reconcileReason.dealMissing")
                            .discrepancyReasonArgs(List.of(dealId))
                            .ignoreReason(ignoreReason)
                            .build());
                } else {
                    matchedExternalDealIds.add(dealId);
                    BigDecimal extAmount = extDeal.getAmount();
                    boolean amountMatches = inv.getTotal() != null && extAmount != null && inv.getTotal().compareTo(extAmount) == 0;

                    if (amountMatches) {
                        items.add(ReconciliationItemDto.builder()
                                .category("SALES")
                                .internalId(inv.getId())
                                .internalNo(inv.getInvoiceNo())
                                .partnerName(partnerName)
                                .partnerNameKey(partnerNameKey)
                                .partnerNameArgs(partnerNameArgs)
                                .internalAmount(inv.getTotal())
                                .externalDealId(dealId)
                                .externalRefNo(inv.getInvoiceNo())
                                .externalAmount(extAmount)
                                .status(ignoreReason != null ? "IGNORED" : "MATCHED")
                                .ignoreReason(ignoreReason)
                                .build());
                    } else {
                        items.add(ReconciliationItemDto.builder()
                                .category("SALES")
                                .internalId(inv.getId())
                                .internalNo(inv.getInvoiceNo())
                                .partnerName(partnerName)
                                .partnerNameKey(partnerNameKey)
                                .partnerNameArgs(partnerNameArgs)
                                .internalAmount(inv.getTotal())
                                .externalDealId(dealId)
                                .externalRefNo(inv.getInvoiceNo())
                                .externalAmount(extAmount)
                                .status(ignoreReason != null ? "IGNORED" : "AMOUNT_MISMATCH")
                                .discrepancyReason("外部取引金額不一致 (内部: " + inv.getTotal() + ", 外部: " + extAmount + ")")
                                .discrepancyReasonKey("accounting.reconcileReason.amountMismatch")
                                .discrepancyReasonArgs(List.of(String.valueOf(inv.getTotal()), String.valueOf(extAmount)))
                                .ignoreReason(ignoreReason)
                                .build());
                    }
                }
            } else if (latestJob != null && "FAILED".equals(latestJob.getStatus()) && "AMOUNT_MISMATCH".equals(latestJob.getErrorCode())) {
                items.add(ReconciliationItemDto.builder()
                        .category("SALES")
                        .internalId(inv.getId())
                        .internalNo(inv.getInvoiceNo())
                        .partnerName(partnerName)
                        .partnerNameKey(partnerNameKey)
                        .partnerNameArgs(partnerNameArgs)
                        .internalAmount(inv.getTotal())
                        .externalDealId(latestJob.getExternalId())
                        .externalRefNo(inv.getInvoiceNo())
                        .externalAmount(BigDecimal.ZERO)
                        .status(ignoreReason != null ? "IGNORED" : "AMOUNT_MISMATCH")
                        .discrepancyReason("外部取引との金額不一致")
                        .discrepancyReasonKey("accounting.reconcileReason.amountMismatchGeneric")
                        .ignoreReason(ignoreReason)
                        .build());
            } else {
                items.add(ReconciliationItemDto.builder()
                        .category("SALES")
                        .internalId(inv.getId())
                        .internalNo(inv.getInvoiceNo())
                        .partnerName(partnerName)
                        .partnerNameKey(partnerNameKey)
                        .partnerNameArgs(partnerNameArgs)
                        .internalAmount(inv.getTotal())
                        .status(ignoreReason != null ? "IGNORED" : "INTERNAL_ONLY")
                        .discrepancyReason(monthClosed
                                ? "締め済みの月のため送信できません。締めを解除して送信するか、除外理由を記録してください"
                                : "freee売上未送信または連携未完了")
                        .discrepancyReasonKey(monthClosed
                                ? "accounting.reconcileReason.closedMonthNotSent"
                                : "accounting.reconcileReason.salesNotSent")
                        .ignoreReason(ignoreReason)
                        .build());
            }
        }

        // ============================================================
        // 2. 母集団 2: BP仕入 (t_bp_payment / t_work_record)
        // ============================================================
        // R1-P1-06: マネージャーは組織条件を最初のSQLへ適用
        List<BpPayment> bpPayments;
        if (isManager) {
            bpPayments = onlyAllowedContracts(
                    bpPaymentMapper.selectForReconciliationScoped(month, new java.util.ArrayList<>(allowedOrgIds)),
                    allowedContractIds);
        } else {
            List<WorkRecord> workRecords = workRecordMapper.selectByWorkMonthForTenant(month, tenantId);
            List<Long> wrIds = workRecords.stream().map(WorkRecord::getId).toList();
            bpPayments = wrIds.isEmpty() ? Collections.emptyList() :
                    bpPaymentMapper.selectList(new LambdaQueryWrapper<BpPayment>().in(BpPayment::getWorkRecordId, wrIds));
        }

        for (BpPayment bp : bpPayments) {
            IntegrationJob latestJob = jobService.getLatestJob("BP_PAYMENT", bp.getId(), "BP_PURCHASE_SYNC");
            String itemKey = "PURCHASE:" + bp.getId();
            String ignoreReason = ignoreMap.get(itemKey);
            // 内部金額は送信金額と同じ税込で照合する（#1565）。税抜額で比べると
            // 正しく税込送信された取引がすべて金額不一致になる。
            var bpAmounts = bpAmounts().resolve(bp);
            BigDecimal internalAmount = bpAmounts.taxInclusiveAmount();

            if (latestJob != null && "SUCCEEDED".equals(latestJob.getStatus()) && latestJob.getExternalId() != null) {
                String dealId = latestJob.getExternalId();
                CanonicalPaymentSync extDeal = sentDeals.find(dealId);

                if (extDeal == null) {
                    // P1-09: 外部取引が削除または未存在の場合は INTERNAL_ONLY (fail-closed)
                    items.add(ReconciliationItemDto.builder()
                            .category("PURCHASE")
                            .internalId(bp.getId())
                            .internalNo("BP-" + bp.getId())
                            .partnerName(bp.getPayeeCompanyName())
                            .internalAmount(internalAmount)
                            .externalDealId(dealId)
                            .externalRefNo("BP-" + bp.getId())
                            .externalAmount(BigDecimal.ZERO)
                            .status(ignoreReason != null ? "IGNORED"
                                    : sentDeals.lookupFailed(dealId) ? "AMOUNT_MISMATCH" : "INTERNAL_ONLY")
                            .discrepancyReason(sentDeals.lookupFailed(dealId)
                                    ? "freee取引の照会に失敗しました (dealId=" + dealId + ")"
                                    : "freee仕入取引が削除または未存在 (dealId=" + dealId + ")")
                            .discrepancyReasonKey(sentDeals.lookupFailed(dealId)
                                    ? "accounting.reconcileReason.lookupFailed" : "accounting.reconcileReason.purchaseDealMissing")
                            .discrepancyReasonArgs(List.of(dealId))
                            .ignoreReason(ignoreReason)
                            .build());
                } else {
                    matchedExternalDealIds.add(dealId);
                    BigDecimal extAmount = extDeal.getAmount();
                    boolean amountMatches = internalAmount != null && extAmount != null
                            && internalAmount.compareTo(extAmount) == 0;

                    if (amountMatches) {
                        items.add(ReconciliationItemDto.builder()
                                .category("PURCHASE")
                                .internalId(bp.getId())
                                .internalNo("BP-" + bp.getId())
                                .partnerName(bp.getPayeeCompanyName())
                                .internalAmount(internalAmount)
                                .externalDealId(dealId)
                                .externalRefNo("BP-" + bp.getId())
                                .externalAmount(extAmount)
                                .externalSettled(extDeal.isSettled())
                                .status(ignoreReason != null ? "IGNORED" : "MATCHED")
                                .ignoreReason(ignoreReason)
                                .build());
                    } else {
                        // 税抜のまま送った古い取引は外部金額が税抜額と一致する。
                        // 普通の不一致と区別し、差額と決済状態を一覧で分かるようにする。
                        // 送信済み取引は自動で書き換えず、freee画面で人が直す（#1565）。
                        // ただし締め済みの月は直さない決まりのため、修正を勧めず
                        // 除外理由の記録を案内する（締めを解除して締め直す時だけ直す）。
                        boolean taxExclusiveLegacy = extAmount != null
                                && bpAmounts.taxAmount() != null && bpAmounts.taxAmount().signum() > 0
                                && bpAmounts.taxExclusiveAmount() != null
                                && bpAmounts.taxExclusiveAmount().compareTo(extAmount) == 0;
                        BigDecimal difference = internalAmount != null && extAmount != null
                                ? internalAmount.subtract(extAmount) : null;
                        String legacyReason = null;
                        String legacyReasonKey = null;
                        if (taxExclusiveLegacy) {
                            String head = "税抜のまま送信された古い取引です (内部税込: " + internalAmount
                                    + ", 外部: " + extAmount + ", 差: " + difference + ")。";
                            if (monthClosed) {
                                legacyReason = head + "締め済みの月のためfreeeの取引は直さず、除外理由を記録してください"
                                        + "。締めを解除して締め直す場合は、その時に直すか除外理由を記録してください"
                                        + (extDeal.isSettled()
                                                ? "。決済済みのため、直す前に実際の振込額を確かめてください" : "");
                                legacyReasonKey = extDeal.isSettled()
                                        ? "accounting.reconcileReason.purchaseTaxExclusiveLegacySettledClosedMonth"
                                        : "accounting.reconcileReason.purchaseTaxExclusiveLegacyClosedMonth";
                            } else {
                                legacyReason = head + "freeeの画面で取引金額を税込へ直してください"
                                        + (extDeal.isSettled()
                                                ? "。決済済みのため、直す前に実際の振込額を確かめてください" : "");
                                legacyReasonKey = extDeal.isSettled()
                                        ? "accounting.reconcileReason.purchaseTaxExclusiveLegacySettled"
                                        : "accounting.reconcileReason.purchaseTaxExclusiveLegacy";
                            }
                        }
                        items.add(ReconciliationItemDto.builder()
                                .category("PURCHASE")
                                .internalId(bp.getId())
                                .internalNo("BP-" + bp.getId())
                                .partnerName(bp.getPayeeCompanyName())
                                .internalAmount(internalAmount)
                                .externalDealId(dealId)
                                .externalRefNo("BP-" + bp.getId())
                                .externalAmount(extAmount)
                                .externalSettled(extDeal.isSettled())
                                .status(ignoreReason != null ? "IGNORED" : "AMOUNT_MISMATCH")
                                .discrepancyReason(taxExclusiveLegacy
                                        ? legacyReason
                                        : "外部取引金額不一致 (内部: " + internalAmount + ", 外部: " + extAmount + ")")
                                .discrepancyReasonKey(taxExclusiveLegacy
                                        ? legacyReasonKey
                                        : "accounting.reconcileReason.amountMismatch")
                                .discrepancyReasonArgs(taxExclusiveLegacy
                                        ? List.of(String.valueOf(internalAmount), String.valueOf(extAmount),
                                                String.valueOf(difference))
                                        : List.of(String.valueOf(internalAmount), String.valueOf(extAmount)))
                                .ignoreReason(ignoreReason)
                                .build());
                    }
                }
            } else {
                items.add(ReconciliationItemDto.builder()
                        .category("PURCHASE")
                        .internalId(bp.getId())
                        .internalNo("BP-" + bp.getId())
                        .partnerName(bp.getPayeeCompanyName())
                        .internalAmount(internalAmount)
                        .status(ignoreReason != null ? "IGNORED" : "INTERNAL_ONLY")
                        .discrepancyReason(monthClosed
                                ? "締め済みの月のため送信できません。締めを解除して送信するか、除外理由を記録してください"
                                : "freee仕入未送信")
                        .discrepancyReasonKey(monthClosed
                                ? "accounting.reconcileReason.closedMonthNotSent"
                                : "accounting.reconcileReason.purchaseNotSent")
                        .ignoreReason(ignoreReason)
                        .build());
            }
        }

        // ============================================================
        // 3. 母集団 3: 経費精算 (t_expense_request)
        // ============================================================
        // R1-P1-06: マネージャーは組織条件を最初のSQLへ適用 (UNKNOWN履歴はfail-closed)
        List<ExpenseRequest> expenses;
        if (isManager) {
            expenses = expenseRequestMapper.selectForReconciliationScoped(startOfMonth, endOfMonth,
                    new java.util.ArrayList<>(allowedOrgIds), tenantId);
        } else {
            expenses = expenseRequestMapper.selectForReconciliationByTenant(startOfMonth, endOfMonth, tenantId);
        }

        for (ExpenseRequest exp : expenses) {
            IntegrationJob latestJob = jobService.getLatestJob("EXPENSE_REQUEST", exp.getId(), "EXPENSE_DEAL_SYNC");
            String itemKey = "EXPENSE:" + exp.getId();
            String ignoreReason = ignoreMap.get(itemKey);

            Engineer eng = exp.getEngineerId() != null
                    ? engineerMapper.selectByIdForTenant(exp.getEngineerId(), tenantId) : null;
            String engineerName = eng != null ? eng.getFullName() : "要員ID:" + exp.getEngineerId();
            String partnerNameKey = eng != null ? null : "accounting.reconcile.engineerId";
            List<String> partnerNameArgs = eng != null ? null : List.of(String.valueOf(exp.getEngineerId()));

            if (latestJob != null && "SUCCEEDED".equals(latestJob.getStatus()) && latestJob.getExternalId() != null) {
                String dealId = latestJob.getExternalId();
                CanonicalPaymentSync extDeal = sentDeals.find(dealId);

                if (extDeal == null) {
                    // P1-09: 外部経費取引が削除または未存在の場合は INTERNAL_ONLY (fail-closed)
                    items.add(ReconciliationItemDto.builder()
                            .category("EXPENSE")
                            .internalId(exp.getId())
                            .internalNo(exp.getExpenseNo() != null ? exp.getExpenseNo() : "EX-" + exp.getId())
                            .partnerName(engineerName)
                            .partnerNameKey(partnerNameKey)
                            .partnerNameArgs(partnerNameArgs)
                            .internalAmount(exp.getAmount())
                            .externalDealId(dealId)
                            .externalRefNo(exp.getExpenseNo())
                            .externalAmount(BigDecimal.ZERO)
                            .status(ignoreReason != null ? "IGNORED"
                                    : sentDeals.lookupFailed(dealId) ? "AMOUNT_MISMATCH" : "INTERNAL_ONLY")
                            .discrepancyReason(sentDeals.lookupFailed(dealId)
                                    ? "freee取引の照会に失敗しました (dealId=" + dealId + ")"
                                    : "freee経費取引が削除または未存在 (dealId=" + dealId + ")")
                            .discrepancyReasonKey(sentDeals.lookupFailed(dealId)
                                    ? "accounting.reconcileReason.lookupFailed" : "accounting.reconcileReason.expenseDealMissing")
                            .discrepancyReasonArgs(List.of(dealId))
                            .ignoreReason(ignoreReason)
                            .build());
                } else {
                    matchedExternalDealIds.add(dealId);
                    BigDecimal extAmount = extDeal.getAmount();
                    boolean amountMatches = exp.getAmount() != null && extAmount != null && exp.getAmount().compareTo(extAmount) == 0;

                    if (amountMatches) {
                        items.add(ReconciliationItemDto.builder()
                                .category("EXPENSE")
                                .internalId(exp.getId())
                                .internalNo(exp.getExpenseNo() != null ? exp.getExpenseNo() : "EX-" + exp.getId())
                                .partnerName(engineerName)
                                .partnerNameKey(partnerNameKey)
                                .partnerNameArgs(partnerNameArgs)
                                .internalAmount(exp.getAmount())
                                .externalDealId(dealId)
                                .externalRefNo(exp.getExpenseNo())
                                .externalAmount(extAmount)
                                .status(ignoreReason != null ? "IGNORED" : "MATCHED")
                                .ignoreReason(ignoreReason)
                                .build());
                    } else {
                        items.add(ReconciliationItemDto.builder()
                                .category("EXPENSE")
                                .internalId(exp.getId())
                                .internalNo(exp.getExpenseNo() != null ? exp.getExpenseNo() : "EX-" + exp.getId())
                                .partnerName(engineerName)
                                .partnerNameKey(partnerNameKey)
                                .partnerNameArgs(partnerNameArgs)
                                .internalAmount(exp.getAmount())
                                .externalDealId(dealId)
                                .externalRefNo(exp.getExpenseNo())
                                .externalAmount(extAmount)
                                .status(ignoreReason != null ? "IGNORED" : "AMOUNT_MISMATCH")
                                .discrepancyReason("外部経費取引金額不一致 (内部: " + exp.getAmount() + ", 外部: " + extAmount + ")")
                                .discrepancyReasonKey("accounting.reconcileReason.expenseAmountMismatch")
                                .discrepancyReasonArgs(List.of(String.valueOf(exp.getAmount()), String.valueOf(extAmount)))
                                .ignoreReason(ignoreReason)
                                .build());
                    }
                }
            } else if ("承認済".equals(exp.getStatus()) || "会計連携済".equals(exp.getStatus())) {
                items.add(ReconciliationItemDto.builder()
                        .category("EXPENSE")
                        .internalId(exp.getId())
                        .internalNo(exp.getExpenseNo() != null ? exp.getExpenseNo() : "EX-" + exp.getId())
                        .partnerName(engineerName)
                        .partnerNameKey(partnerNameKey)
                        .partnerNameArgs(partnerNameArgs)
                        .internalAmount(exp.getAmount())
                        .status(ignoreReason != null ? "IGNORED" : "INTERNAL_ONLY")
                        .discrepancyReason(monthClosed
                                ? "締め済みの月のため送信できません。締めを解除して送信するか、除外理由を記録してください"
                                : "freee経費取引未送信")
                        .discrepancyReasonKey(monthClosed
                                ? "accounting.reconcileReason.closedMonthNotSent"
                                : "accounting.reconcileReason.expenseNotSent")
                        .ignoreReason(ignoreReason)
                        .build());
            }
        }

        // ============================================================
        // 4. 母集団 4: 請求書入金消込 (t_invoice_payment / P1-09)
        // ============================================================
        // R1-P1-06: マネージャーは組織条件を最初のSQLへ適用
        List<InvoicePayment> payments;
        if (isManager) {
            payments = invoicePaymentMapper.selectForReconciliationScoped(startOfMonth, endOfMonth, new java.util.ArrayList<>(allowedOrgIds))
                    .stream().filter(ip -> allowedInvoiceIds.contains(ip.getInvoiceId())).toList();
        } else {
            payments = invoicePaymentMapper.selectList(new LambdaQueryWrapper<InvoicePayment>()
                    .ge(InvoicePayment::getPaidDate, startOfMonth)
                    .le(InvoicePayment::getPaidDate, endOfMonth)
                    .eq(InvoicePayment::getCancelledFlag, 0));
        }

        Set<String> consumedExternalPaymentKeys = new HashSet<>();

        for (InvoicePayment ip : payments) {
            Invoice inv = invoiceMapper.selectById(ip.getInvoiceId());
            if (isManager && inv != null) {
                Long orgId = organizationResolver.resolveInvoiceOrganizationId(inv);
                if (orgId == null || !allowedOrgIds.contains(orgId)) {
                    continue;
                }
            }

            Customer cust = (inv != null && inv.getCustomerId() != null) ? customerMapper.selectById(inv.getCustomerId()) : null;
            String partnerName = cust != null ? cust.getCompanyName() : "請求ID:" + ip.getInvoiceId();
            String partnerNameKey = cust != null ? null : "accounting.reconcile.invoiceId";
            List<String> partnerNameArgs = cust != null ? null : List.of(String.valueOf(ip.getInvoiceId()));

            BigDecimal internalGross = ip.getAmount() != null ? ip.getAmount() : BigDecimal.ZERO;
            if (ip.getFee() != null) {
                internalGross = internalGross.add(ip.getFee()); // 振込手数料込み総消込金額 (P1-09)
            }

            String itemKey = "PAYMENT:" + ip.getId();
            String ignoreReason = ignoreMap.get(itemKey);

            BigDecimal targetAmount = internalGross;
            LocalDate paidDate = ip.getPaidDate();

            // P1-09: 未消費の外部決済から、金額・日付(非NULL必須)が一致する候補を {dealId}:{paymentId} で 1:1 抽出。
            // 決済日不明 (paymentDate NULL) の外部決済は照合対象にせず fail-closed 側へ倒す。
            List<CanonicalPaymentSync> candidateExtPayments = extPayments.stream()
                    .filter(ext -> ext.getAmount() != null && ext.getAmount().compareTo(targetAmount) == 0
                            && ext.getPaymentDate() != null
                            && (paidDate == null || paidDate.equals(ext.getPaymentDate()))
                            && ext.getDealId() != null && ext.getPaymentId() != null
                            && !consumedExternalPaymentKeys.contains(ext.getDealId() + ":" + ext.getPaymentId()))
                    .toList();

            if (candidateExtPayments.size() == 1) {
                CanonicalPaymentSync extMatch = candidateExtPayments.get(0);
                consumedExternalPaymentKeys.add(extMatch.getDealId() + ":" + extMatch.getPaymentId());
                matchedExternalDealIds.add(extMatch.getDealId());

                items.add(ReconciliationItemDto.builder()
                        .category("PAYMENT")
                        .internalId(ip.getId())
                        .internalNo("PAY-" + ip.getId())
                        .partnerName(partnerName)
                        .partnerNameKey(partnerNameKey)
                        .partnerNameArgs(partnerNameArgs)
                        .internalAmount(internalGross)
                        .externalDealId(extMatch.getDealId())
                        .externalRefNo(extMatch.getReferenceNo() != null ? extMatch.getReferenceNo() : extMatch.getPaymentId())
                        .externalAmount(extMatch.getAmount())
                        .status(ignoreReason != null ? "IGNORED" : "MATCHED")
                        .ignoreReason(ignoreReason)
                        .build());
            } else if (candidateExtPayments.size() > 1) {
                // 同日同額の複数決済で1:1特定不可 -> PAYMENT_AMBIGUOUS (P1-09: fail-closed)
                items.add(ReconciliationItemDto.builder()
                        .category("PAYMENT")
                        .internalId(ip.getId())
                        .internalNo("PAY-" + ip.getId())
                        .partnerName(partnerName)
                        .partnerNameKey(partnerNameKey)
                        .partnerNameArgs(partnerNameArgs)
                        .internalAmount(internalGross)
                        .status(ignoreReason != null ? "IGNORED" : "AMOUNT_MISMATCH")
                        .discrepancyReason("PAYMENT_AMBIGUOUS: 同額の外部決済レコードが複数件存在し、1:1の特定ができません")
                        .discrepancyReasonKey("accounting.reconcileReason.paymentAmbiguous")
                        .ignoreReason(ignoreReason)
                        .build());
            } else {
                items.add(ReconciliationItemDto.builder()
                        .category("PAYMENT")
                        .internalId(ip.getId())
                        .internalNo("PAY-" + ip.getId())
                        .partnerName(partnerName)
                        .partnerNameKey(partnerNameKey)
                        .partnerNameArgs(partnerNameArgs)
                        .internalAmount(internalGross)
                        .status(ignoreReason != null ? "IGNORED" : "INTERNAL_ONLY")
                        .discrepancyReason("外部決済レコードが見つかりません")
                        .discrepancyReasonKey("accounting.reconcileReason.paymentNotFound")
                        .ignoreReason(ignoreReason)
                        .build());
            }
        }

        // ============================================================
        // 5. 外部のみ存在する取引 (EXTERNAL_ONLY)  — deal単位で判定
        // ============================================================
        // 外部のみの取引は組織へ帰属させられないため、scope中は出さない（全社の取引先名・金額が返る）。
        // SESが送った取引は、内部レコードの対象月（請求月・稼働月）とfreee発生日がずれても
        // 「外部のみ」ではない（#648）。対象月の母集団に入らなかった取引も、成功した送信ジョブが
        // あればSESの記録として扱う（金額等の突合は内部レコードの対象月の照合で行う）。
        Set<String> sesSentDealIds = isManager ? Set.of()
                : sesSentDealIds(tenantId, conn, extDeals, matchedExternalDealIds);
        for (CanonicalPaymentSync ext : isManager ? List.<CanonicalPaymentSync>of() : extDeals) {
            if (ext.getDealId() != null && !matchedExternalDealIds.contains(ext.getDealId())
                    && !sesSentDealIds.contains(ext.getDealId())) {
                String extKey = "EXTERNAL:" + ext.getDealId();
                String ignoreReason = ignoreMap.get(extKey);
                items.add(ReconciliationItemDto.builder()
                        .category("EXTERNAL_DEAL")
                        .partnerName(ext.getPartnerName() != null ? ext.getPartnerName() : "外部取引先")
                        .partnerNameKey(ext.getPartnerName() != null ? null : "accounting.reconcile.externalPartner")
                        .externalDealId(ext.getDealId())
                        .externalRefNo(ext.getReferenceNo())
                        .externalAmount(ext.getAmount())
                        .status(ignoreReason != null ? "IGNORED" : "EXTERNAL_ONLY")
                        .discrepancyReason("外部システムにのみ存在する取引（自動内部登録は行われません）")
                        .discrepancyReasonKey("accounting.reconcileReason.externalOnly")
                        .ignoreReason(ignoreReason)
                        .build());
            }
        }

        // 集計
        int matched = 0, internalOnly = 0, externalOnly = 0, mismatch = 0, ignored = 0;
        for (ReconciliationItemDto item : items) {
            switch (item.getStatus()) {
                case "MATCHED" -> matched++;
                case "INTERNAL_ONLY" -> internalOnly++;
                case "EXTERNAL_ONLY" -> externalOnly++;
                case "AMOUNT_MISMATCH" -> mismatch++;
                case "IGNORED" -> ignored++;
            }
        }

        // 重大不一致が0件かつ外部取得失敗がない場合にのみ月次締め可能 (P1-09: fail-closed)
        if (sentDeals.anyLookupFailed()) {
            externalFetchFailed = true; // 個別照会の失敗も外部取得失敗として締めを止める
        }
        // scope限定の照合は範囲外の内部差異も EXTERNAL_ONLY（全面抑止）も見ていないため、
        // 見える範囲が全件一致でも全社の締め可否は断言できない（#638）。締め可否は
        // applyViewerScope=false の全社母集団（assertReconciledForClosing）だけが決める。
        boolean readyForClosing = !isManager && !externalFetchFailed
                && (mismatch == 0 && internalOnly == 0 && externalOnly == 0);

        return AccountingReconciliationSummaryDto.builder()
                .month(month)
                .matchedCount(matched)
                .internalOnlyCount(internalOnly)
                .externalOnlyCount(externalOnly)
                .amountMismatchCount(mismatch)
                .ignoredCount(ignored)
                .readyForClosing(readyForClosing)
                .externalFetchFailed(externalFetchFailed)
                .externalConnectionMissing(externalConnectionMissing)
                .scopeLimited(isManager)
                .items(items)
                .build();
    }


    @Override
    @Transactional(rollbackFor = Exception.class)
    public void ignoreDiscrepancy(String month, String category, String externalDealId, Long internalId, String reason, Long userId) {
        if (reason == null || reason.isBlank()) {
            throw new BusinessException(400, "除外・無視理由を入力してください");
        }

        String itemKey = (internalId != null) ? category + ":" + internalId : "EXTERNAL:" + externalDealId;
        Map<String, String> ignoreMap = loadIgnoreMap(month);
        ignoreMap.put(itemKey, reason);

        saveIgnoreMap(month, ignoreMap);
        log.info("Recorded reconciliation ignore: month={}, key={}, reason={}, userId={}", month, itemKey, reason, userId);
    }

    /** BP支払を実績→契約で業務母集団へ絞る。実績を引けない行・空scopeは範囲外として落とす（#638）。 */
    private List<BpPayment> onlyAllowedContracts(List<BpPayment> payments, Set<Long> allowedContractIds) {
        if (payments == null || payments.isEmpty()
                || allowedContractIds == null || allowedContractIds.isEmpty()) {
            return List.of();
        }
        List<Long> workRecordIds = payments.stream().map(BpPayment::getWorkRecordId)
                .filter(Objects::nonNull).distinct().toList();
        if (workRecordIds.isEmpty()) {
            return List.of();
        }
        Map<Long, Long> contractByWorkRecord = new HashMap<>();
        workRecordMapper.selectBatchIds(workRecordIds)
                .forEach(w -> contractByWorkRecord.put(w.getId(), w.getContractId()));
        return payments.stream()
                .filter(bp -> allowedContractIds.contains(contractByWorkRecord.get(bp.getWorkRecordId())))
                .toList();
    }

    /**
     * 外部取引のうち、成功したSES送信ジョブ（売上・BP仕入・経費）が作った取引ID（#648）。
     * tenantと接続で絞り、取消ジョブが成功した取引は除く（取消後もfreeeに残っていれば差異として出す）。
     * 送信後に対象レコードが無効化（論理削除）・削除された取引も除く — 成功ジョブだけで無条件に
     * 抑制すると、どの対象月の母集団にも入らない孤児のfreee取引が不可視のまま月を締められてしまう。
     * 抑制してよいのは、対象が現存し、自分の対象月（請求月・稼働月・経費日）の母集団に入って
     * そちらの照合で突合される取引だけである。
     */
    private Set<String> sesSentDealIds(String tenantId, IntegrationConnection conn,
                                       List<CanonicalPaymentSync> extDeals, Set<String> matchedDealIds) {
        Set<String> unmatched = new HashSet<>();
        for (CanonicalPaymentSync ext : extDeals) {
            if (ext.getDealId() != null && !matchedDealIds.contains(ext.getDealId())) {
                unmatched.add(ext.getDealId());
            }
        }
        if (unmatched.isEmpty()) {
            return Set.of();
        }
        List<IntegrationJob> jobs = jobService.list(new LambdaQueryWrapper<IntegrationJob>()
                .eq(IntegrationJob::getTenantId, tenantId)
                .eq(conn != null, IntegrationJob::getConnectionId, conn == null ? null : conn.getId())
                .eq(IntegrationJob::getStatus, "SUCCEEDED")
                // PURCHASE_DEAL_SYNC は Worker が BP仕入として処理する旧種別名。送信ジョブの
                // 一覧から漏らすと、その取引だけが毎月「外部のみ」になる（#648）。
                .in(IntegrationJob::getJobType, List.of("SALES_INVOICE_SYNC", "BP_PURCHASE_SYNC",
                        "PURCHASE_DEAL_SYNC", "EXPENSE_DEAL_SYNC", "SALES_INVOICE_CANCEL"))
                .in(IntegrationJob::getExternalId, unmatched));
        Set<String> sent = new HashSet<>();
        Set<String> cancelled = new HashSet<>();
        Map<String, Boolean> targetAlive = new HashMap<>();
        for (IntegrationJob job : jobs == null ? List.<IntegrationJob>of() : jobs) {
            if ("SALES_INVOICE_CANCEL".equals(job.getJobType())) {
                cancelled.add(job.getExternalId());
            } else if (targetAlive.computeIfAbsent(job.getJobType() + ":" + job.getTargetId(),
                    key -> sentTargetStillReconciled(tenantId, job))) {
                sent.add(job.getExternalId());
            }
        }
        sent.removeAll(cancelled);
        // 入金消込の反映でSESが作った差額取引（手数料。#1709）も外部のみにしない。
        // 消込が取り消された入金の差額取引は、freee側の後始末を促すため抑制しない。
        List<IntegrationJob> adjustmentJobs = jobService.list(new LambdaQueryWrapper<IntegrationJob>()
                .eq(IntegrationJob::getTenantId, tenantId)
                .eq(conn != null, IntegrationJob::getConnectionId, conn == null ? null : conn.getId())
                .eq(IntegrationJob::getStatus, "SUCCEEDED")
                .eq(IntegrationJob::getJobType, "DEPOSIT_RECONCILE_SYNC")
                .in(IntegrationJob::getAdjustmentExternalId, unmatched));
        for (IntegrationJob job : adjustmentJobs == null ? List.<IntegrationJob>of() : adjustmentJobs) {
            if (adjustmentTargetStillReconciled(job)) {
                sent.add(job.getAdjustmentExternalId());
            }
        }
        return sent;
    }

    /** 差額取引を作った入金消込がまだ有効か（入金明細が消込済みのままか。#1709）。 */
    private boolean adjustmentTargetStillReconciled(IntegrationJob job) {
        if (bankDepositMapper == null || job.getTargetId() == null) {
            return bankDepositMapper == null;
        }
        com.ses.entity.BankDeposit deposit = bankDepositMapper.selectById(job.getTargetId());
        return deposit != null && "消込済".equals(deposit.getStatus());
    }

    /**
     * 送信ジョブの対象が現存し、自分の対象月の照合母集団に入るか（#648）。
     * 論理削除済みは各mapperの通常取得で引けない。母集団の条件は照合本体と同じ所有権クエリと
     * 対象月キー（請求月・稼働月・経費日）の有無で判定し、対象月が定まらない行は抑制しない。
     */
    private boolean sentTargetStillReconciled(String tenantId, IntegrationJob job) {
        Long targetId = job.getTargetId();
        if (targetId == null) {
            return false;
        }
        return switch (job.getJobType() == null ? "" : job.getJobType()) {
            case "SALES_INVOICE_SYNC" -> {
                Invoice invoice = invoiceMapper.selectById(targetId);
                // 返還済み・返還請求書は照合母集団から外れるため、送信済み取引は
                // EXTERNAL_ONLY として残し、freee側の取消・修正を促す（#1178）。
                yield invoice != null && invoice.getBillingMonth() != null
                        && !invoice.getBillingMonth().isBlank()
                        && !"RETURN".equals(invoice.getInvoiceType())
                        && !"返還済".equals(invoice.getStatus());
            }
            case "BP_PURCHASE_SYNC", "PURCHASE_DEAL_SYNC" -> {
                // 実績→契約→顧客の所有権込みで引く（実績や契約が消えたBP支払は母集団に入らない）。
                BpPayment bp = bpPaymentMapper.selectByIdForTenant(targetId, tenantId);
                WorkRecord workRecord = bp == null || bp.getWorkRecordId() == null ? null
                        : workRecordMapper.selectByIdForTenant(bp.getWorkRecordId(), tenantId);
                yield workRecord != null && workRecord.getWorkMonth() != null
                        && !workRecord.getWorkMonth().isBlank();
            }
            case "EXPENSE_DEAL_SYNC" -> {
                // 要員・account link・利用者の所有権込み（経費母集団と同じ条件）。
                ExpenseRequest expense = expenseRequestMapper.selectByIdForTenant(targetId, tenantId);
                yield expense != null && expense.getExpenseDate() != null;
            }
            default -> false;
        };
    }

    @Override
    public void assertReconciledForClosing(String month) {
        // 締め可否は閲覧者scopeで狭めない全社母集団で判定する（#638）。
        AccountingReconciliationSummaryDto summary = reconcileMonth(month, false);
        if (summary.isExternalConnectionMissing()) {
            // 日本語直書きはSafeErrorPolicyで汎用文言に置き換わるため、必ずi18nキーで返す（#650）。
            throw BusinessException.of(400, "error.accounting.connectionRequiredForClosing");
        }
        if (!summary.isReadyForClosing()) {
            // 判定は全社母集団だが、scope限定の利用者へ全社の照合件数を返さない（#625）。
            if (organizationScopeService != null && !organizationScopeService.hasFullAccess()) {
                throw BusinessException.of(400, "error.accounting.reconciliationNotReadyForClosingScoped");
            }
            throw BusinessException.of(400, "error.accounting.reconciliationNotReadyForClosing",
                    summary.getMatchedCount(), summary.getInternalOnlyCount(),
                    summary.getExternalOnlyCount(), summary.getAmountMismatchCount(),
                    summary.isExternalFetchFailed());
        }
    }

    /**
     * 送信ジョブの取引IDから外部取引を引く。一覧（決済済み）にあればそれを使い、無ければ1件ずつ照会する。
     * 結果は照合1回の中でキャッシュする。照会失敗（UNKNOWN）は「削除」と区別して記録する。
     */
    static final class SentDealResolver {
        private final AccountingProvider provider;
        private final IntegrationConnection connection;
        private final Map<String, CanonicalPaymentSync> listed;
        private final Map<String, AccountingProvider.DealLookup> lookedUp = new HashMap<>();

        SentDealResolver(AccountingProvider provider, IntegrationConnection connection,
                         Map<String, CanonicalPaymentSync> listed) {
            this.provider = provider;
            this.connection = connection;
            this.listed = listed;
        }

        CanonicalPaymentSync find(String dealId) {
            CanonicalPaymentSync inList = listed.get(dealId);
            if (inList != null || provider == null || dealId == null) {
                return inList;
            }
            AccountingProvider.DealLookup lookup = lookedUp.computeIfAbsent(dealId,
                    id -> provider.lookupDeal(connection, id));
            if (!"FOUND".equals(lookup.status())) {
                return null;
            }
            return CanonicalPaymentSync.builder().dealId(dealId).amount(lookup.amount()).settled(false).build();
        }

        boolean lookupFailed(String dealId) {
            AccountingProvider.DealLookup lookup = lookedUp.get(dealId);
            return lookup != null && "UNKNOWN".equals(lookup.status());
        }

        boolean anyLookupFailed() {
            return lookedUp.values().stream().anyMatch(l -> "UNKNOWN".equals(l.status()));
        }
    }

    private IntegrationConnection resolveConnection(String tenantId, Long legalEntityId, String provider, String product) {
        return connectionService.getOrCreateConnection(tenantId, legalEntityId, provider, product);
    }

    private Map<String, String> loadIgnoreMap(String month) {
        String key = IGNORE_CONFIG_PREFIX + month;
        SystemConfig config = systemConfigMapper.selectOne(new LambdaQueryWrapper<SystemConfig>()
                .eq(SystemConfig::getConfigKey, key));
        if (config == null || config.getConfigValue() == null || config.getConfigValue().isBlank()) {
            return new HashMap<>();
        }
        try {
            return objectMapper.readValue(config.getConfigValue(), new TypeReference<Map<String, String>>() {});
        } catch (Exception e) {
            log.warn("Failed to parse ignore map for month={}: {}", month, e.getMessage());
            return new HashMap<>();
        }
    }

    private void saveIgnoreMap(String month, Map<String, String> map) {
        String key = IGNORE_CONFIG_PREFIX + month;
        String json;
        try {
            json = objectMapper.writeValueAsString(map);
        } catch (Exception e) {
            throw new RuntimeException("Failed to serialize ignore map", e);
        }

        SystemConfig existing = systemConfigMapper.selectOne(new LambdaQueryWrapper<SystemConfig>()
                .eq(SystemConfig::getConfigKey, key));
        if (existing != null) {
            existing.setConfigValue(json);
            systemConfigMapper.updateById(existing);
        } else {
            SystemConfig config = new SystemConfig();
            config.setConfigKey(key);
            config.setConfigValue(json);
            config.setDescription("月次照合差異除外リスト: " + month);
            systemConfigMapper.insert(config);
        }
    }
}
