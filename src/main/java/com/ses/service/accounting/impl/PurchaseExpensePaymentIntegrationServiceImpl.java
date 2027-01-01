package com.ses.service.accounting.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.accounting.AccountingSendPreviewDto;
import com.ses.dto.accounting.canonical.CanonicalDealResult;
import com.ses.dto.accounting.canonical.CanonicalExpenseDeal;
import com.ses.dto.accounting.canonical.CanonicalPaymentSync;
import com.ses.dto.accounting.canonical.CanonicalPurchaseDeal;
import com.ses.entity.*;
import com.ses.mapper.BpBankAccountMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.BpCompanyService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.accounting.AccountingJobLegalEntityResolver;
import com.ses.service.accounting.AccountingOrganizationResolver;
import com.ses.service.accounting.AccountingProvider;
import com.ses.service.accounting.AccountingProviderFactory;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTimezoneResolver;
import com.ses.service.accounting.PurchaseExpensePaymentIntegrationService;
import com.ses.service.integration.ExternalMappingService;
import com.ses.service.integration.ExternalMappingService.MappingCheck;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HexFormat;
import java.util.List;

/**
 * BP仕入・経費・支払実績同期連携サービス実装 (B2 / design §4, §6.1, §6.3, G9)。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PurchaseExpensePaymentIntegrationServiceImpl implements PurchaseExpensePaymentIntegrationService {

    private final BpPaymentMapper bpPaymentMapper;
    private final BpCompanyService bpCompanyService;
    private final BpBankAccountMapper bpBankAccountMapper;
    private final EngineerMapper engineerMapper;
    private final ExpenseRequestMapper expenseRequestMapper;
    private final WorkRecordMapper workRecordMapper;
    private final MonthlyClosingService monthlyClosingService;
    private final IntegrationConnectionService connectionService;
    private final ExternalMappingService mappingService;
    private final IntegrationJobService jobService;
    private final AccountingProviderFactory providerFactory;
    private final AccountingOrganizationResolver organizationResolver;
    private final AccountingTimezoneResolver timezoneResolver;
    private final ObjectMapper objectMapper;
    private final AccountingJobLegalEntityResolver legalEntityResolver;
    private final com.ses.service.accounting.AccountingSendKeyResolver sendKeyResolver;
    /** freee取引の作成を確認できたときだけ申請者へ「経費を会計へ連携しました」を通知する（自動送信と同じdedupeKey）。 */
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.expense.ExpenseAccountingNotifier> expenseAccountingNotifier;

    /** 自社向け会計帳簿（#1571）。スイッチOFF時は従来動作のまま。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.config.gl.GeneralLedgerProperties generalLedgerProperties;

    /** BP支払の税抜・税・税込の解決（#1565）。送信・プレビュー・支払同期で同じ計算を使う。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.accounting.BpPurchaseAmountResolver bpAmountResolver;

    /** 税率・端数設定の読み取り（resolver未注入時のフォールバックでも同じ設定を使う）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.SystemConfigService systemConfigService;

    private com.ses.service.accounting.BpPurchaseAmountResolver bpAmounts() {
        return bpAmountResolver != null ? bpAmountResolver
                : new com.ses.service.accounting.BpPurchaseAmountResolver(systemConfigService);
    }

    /**
     * BP仕入に使う税区分マッピングの種別（内部キーも同じ）。税率と控除割合で決める（#1610）。
     * 対応する種別が無い組み合わせは null を返し、金額と税区分が食い違ったまま送らない（#1565）。
     *
     * <p>登録の有無も控除割合も記録が無い行（会計帳簿OFF・古い行）は未登録と決めつけず、
     * 従来どおり全額控除の10%にする。未登録と記録があるのに控除割合が無い行は、割合を推測せず止める。</p>
     */
    static String purchaseTaxMappingType(BpPayment bpPayment, BigDecimal rate) {
        if (rate == null) {
            return null;
        }
        if (rate.signum() == 0) {
            return "TAX_PURCHASE_0";
        }
        BigDecimal ratio = bpPayment.getDeductibleRatio();
        if (ratio == null && Integer.valueOf(0).equals(bpPayment.getInvoiceRegisteredFlag())) {
            return null;
        }
        boolean full = ratio == null || ratio.compareTo(BigDecimal.ONE) == 0;
        if (rate.compareTo(new BigDecimal("0.08")) == 0) {
            return full ? "TAX_PURCHASE_8" : null;
        }
        if (rate.compareTo(new BigDecimal("0.10")) != 0) {
            return null;
        }
        if (full) {
            return DEFAULT_PURCHASE_TAX;
        }
        for (int percent : new int[]{80, 70, 50, 30}) {
            if (ratio.compareTo(BigDecimal.valueOf(percent, 2)) == 0) {
                return DEFAULT_PURCHASE_TAX + "_T" + percent;
            }
        }
        return null;
    }

    private static final String DEFAULT_PURCHASE_TAX = "TAX_PURCHASE_10";

    private String purchaseTaxMappingType(BpPayment bpPayment) {
        return purchaseTaxMappingType(bpPayment, bpAmounts().resolve(bpPayment).taxRate());
    }

    /** ジョブへ残す種別。10%の全額控除は従来のジョブと同じ内容（ハッシュ）になるよう null にする。 */
    private String nonDefaultPurchaseTax(BpPayment bpPayment) {
        String type = purchaseTaxMappingType(bpPayment);
        return DEFAULT_PURCHASE_TAX.equals(type) ? null : type;
    }

    /**
     * BP仕入送信のblocker（メッセージキー）。送信ガードとプレビューで同じ判定を使う。
     * 税率だけでなく、請求書税額を転記した行の未確認（古い税額のまま送らない）と、
     * 税率と税額の明らかな矛盾（税率10%・税額0円等）も止める（PR #1607 中2・中3）。
     */
    private List<String> bpPurchaseBlockerKeys(BpPayment bpPayment) {
        List<String> blockers = new java.util.ArrayList<>();
        if (!isSendableBpStatus(bpPayment.getStatus())) {
            blockers.add("error.accounting.bpPaymentNotSendable");
        }
        if (purchaseTaxMappingType(bpPayment) == null) {
            blockers.add("error.accounting.bpTaxRateUnsupported");
        }
        if (com.ses.service.accounting.BpPurchaseAmountResolver.isInvoiceTaxUnconfirmed(bpPayment)) {
            blockers.add(taxCheckBlockerKey("error.accounting.bpInvoiceTaxUnconfirmed", bpPayment));
        }
        var amounts = bpAmounts().resolve(bpPayment);
        if (com.ses.service.accounting.BpPurchaseAmountResolver.hasTaxRateAmountContradiction(
                amounts.taxExclusiveAmount(), amounts.taxRate(), amounts.taxAmount())) {
            blockers.add(taxCheckBlockerKey("error.accounting.bpTaxAmountMismatch", bpPayment));
        }
        return blockers;
    }

    /**
     * 税確認で直すよう案内するblockerのキー（PR #1607 第2回 低2）。
     * 支払済の行は税確認の保存が409で拒否され（GlAutoPostingServiceImpl.updateBpPaymentTax）、
     * 会計帳簿OFFの環境では税確認ボタン自体が表示されずAPIも遮断される
     * （invoice.jsのisGlLedgerVisible、GeneralLedgerSwitchFilter）ため、
     * そのまま「税確認で確認してください」と案内しても実行できない。
     * 支払状態と会計帳簿スイッチで、実行できる手順の文言へ分ける。
     * スイッチは環境設定でしか切り替えられないため、OFF時は管理者への有効化依頼を案内する。
     */
    private String taxCheckBlockerKey(String baseKey, BpPayment bpPayment) {
        boolean paid = isPaidBpStatus(bpPayment.getStatus());
        boolean glEnabled = generalLedgerProperties != null && generalLedgerProperties.isEnabled();
        if (paid && !glEnabled) {
            return baseKey + "PaidGlDisabled";
        }
        if (paid) {
            return baseKey + "Paid";
        }
        if (!glEnabled) {
            return baseKey + "GlDisabled";
        }
        return baseKey;
    }

    /** BP支払が支払済みかどうか（旧行の英語表記PAIDも支払済みとして扱う）。 */
    private static boolean isPaidBpStatus(String status) {
        return "支払済".equals(status) || "PAID".equalsIgnoreCase(status);
    }

    /**
     * 作成済みBP仕入送信ジョブのsnapshotが、現在のBP支払に対してまだ送れる内容かどうか
     * （PR #1607 第2回 低3）。
     *
     * <p>失敗・再試行待ちのジョブを再試行すると、保存済みsnapshotをそのまま送る。
     * 送信ガード（転記税額の未確認・税率と税額の矛盾・10%以外の税率等）が入る前に
     * 作られたジョブや、作成後に金額・税情報が変わったジョブでは、古い税額のまま
     * freeeへ送られてしまう。そのため実行時にも現在のBP支払で送信ガードを通し直し、
     * snapshotの税抜・消費税・税込・税率・vatが現在の解決結果と一致することまで
     * 確かめる。現在の行を直しただけでは古いsnapshotは直らないため、金額が食い違う
     * ジョブも送らない。</p>
     *
     * <p>変わっていないジョブはそのまま通るため、通常の再試行の冪等性
     * （前回作成済み取引の確認・採用）は壊れない。取引先・勘定科目・税区分の
     * マッピング外部IDや発生日・備考は、プレビューで確認したsnapshotのまま送る
     * 従来の設計どおりここでは見直さない。送信済みのfreee取引は書き換えない。</p>
     */
    private boolean isStaleBpPurchaseSnapshot(IntegrationJob job, CanonicalPurchaseDeal canonical,
                                              BpPayment current) {
        if (current.getAmount() == null || current.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            return true;
        }
        if (!bpPurchaseBlockerKeys(current).isEmpty()) {
            return true;
        }
        if (canonical.getBpPaymentId() == null
                || !canonical.getBpPaymentId().equals(job.getTargetId())) {
            return true;
        }
        var amounts = bpAmounts().resolve(current);
        return !amountEquals(canonical.getTaxExclusiveAmount(), amounts.taxExclusiveAmount())
                || !amountEquals(canonical.getTaxAmount(), amounts.taxAmount())
                || !amountEquals(canonical.getAmount(), amounts.taxInclusiveAmount())
                || !amountEquals(canonical.getTaxRate(), amounts.taxRate())
                || !java.util.Objects.equals(canonical.getTaxMappingType(), nonDefaultPurchaseTax(current))
                || !vatEquals(canonical.getVat(), vatToSend(canonical.getTaxCode(), amounts.taxAmount()));
    }

    private static boolean amountEquals(BigDecimal left, BigDecimal right) {
        return left != null && right != null && left.compareTo(right) == 0;
    }

    private static boolean vatEquals(BigDecimal left, BigDecimal right) {
        return left == null ? right == null : amountEquals(left, right);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlAutoPostingService glAutoPostingService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlRevenueDateResolver glRevenueDateResolver;

    private LocalDate resolveBpIssueDate(BpPayment bpPayment) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        if (bpPayment.getWorkRecordId() != null) {
            if (generalLedgerProperties != null && generalLedgerProperties.isEnabled() && glRevenueDateResolver != null) {
                LocalDate glDate = glRevenueDateResolver.resolveFromWorkRecord(bpPayment.getWorkRecordId(), tenantId);
                if (glDate != null) {
                    return glDate;
                }
            }
            WorkRecord wr = workRecordMapper.selectByIdForTenant(bpPayment.getWorkRecordId(), tenantId);
            if (wr != null && wr.getWorkMonth() != null && !wr.getWorkMonth().isBlank()) {
                return java.time.YearMonth.parse(wr.getWorkMonth().trim()).atEndOfMonth();
            }
        }
        throw BusinessException.of(400, "error.accounting.bpWorkMonthMissing");
    }

    /** BP仕入送信に必要なマッピング（種別, 内部キー）。送信ガードとプレビューで同じ定義を使う。 */
    private List<String[]> requiredPurchaseMappings(BpPayment bpPayment) {
        // 対応する種別が無い行はblockerで止まる。プレビューの表示だけ従来の種別にする
        String type = purchaseTaxMappingType(bpPayment);
        String tax = type != null ? type : DEFAULT_PURCHASE_TAX;
        return List.of(
                new String[]{"BP_PARTNER", bpCompanyCode(bpPayment)},
                new String[]{"ACCOUNT_PURCHASE", "PURCHASE_DEFAULT"},
                new String[]{tax, tax});
    }

    /** 要員経費送信に必要なマッピング。要員はfreee取引先として送らないため取引先マッピングは不要。 */
    private static final List<String[]> REQUIRED_EXPENSE_MAPPINGS = List.of(
            new String[]{"ACCOUNT_EXPENSE", "EXPENSE_DEFAULT"},
            new String[]{"TAX_PURCHASE_10", "TAX_PURCHASE_10"});

    /** freeeへ送信できる経費ステータス（承認後）。下書き・申請中は送らない。 */
    private static final java.util.Set<String> SENDABLE_EXPENSE_STATUSES = java.util.Set.of("承認済", "会計連携済", "支払済");

    /**
     * BP支払のステータス適格性（送信ガードとプレビューで同源、#647）。
     * ステータス未設定（null）の旧行は従来どおり送信を許すため、プレビューでもblockerにしない。
     * 「支払済」も送れる（#1178。経費の SENDABLE_EXPENSE_STATUSES と同じ扱い）。先にSESで
     * 支払済みにした分を送れないと月次照合に「未送信」が残り続ける。freee側の決済登録は
     * 従来どおりfreeeで行い、「支払同期」で確認する。二重送信は送信キー側で409になる。
     */
    private static boolean isSendableBpStatus(String status) {
        return status == null || "未払".equals(status) || "承認済".equals(status) || "支払済".equals(status)
                || "CONFIRMED".equalsIgnoreCase(status) || "APPROVED".equalsIgnoreCase(status)
                || "PAID".equalsIgnoreCase(status);
    }

    private static boolean isSendableExpenseStatus(String status) {
        return status != null && SENDABLE_EXPENSE_STATUSES.contains(status);
    }

    private static String bpCompanyCode(BpPayment bpPayment) {
        return bpPayment.getBpCompanyId() != null ? "BP-" + bpPayment.getBpCompanyId() : "BP-UNKNOWN";
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IntegrationJob triggerBpPurchaseSync(Long bpPaymentId, Long triggeredByUserId) {
        // BP支払はtenant列を持たないため、工数実績→契約→顧客のownershipで現在tenantへ限定する
        BpPayment bpPayment = bpPaymentMapper.selectByIdForTenant(bpPaymentId, AccountingTenantContextHolder.requireTenantContext());
        if (bpPayment == null) {
            throw BusinessException.of(404, "error.accounting.bpPaymentNotFound");
        }

        // P1-08: 金額 NULL 厳格チェック
        if (bpPayment.getAmount() == null || bpPayment.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw BusinessException.of(400, "error.accounting.bpAmountInvalid");
        }

        // ステータス・税率・転記税額の未確認・税率と税額の矛盾はプレビューと同じ判定で止める
        List<String> blockers = bpPurchaseBlockerKeys(bpPayment);
        if (!blockers.isEmpty()) {
            throw BusinessException.of(400, blockers.get(0));
        }

        // 口座変更未承認ガード
        if (bpPayment.getBpCompanyId() != null) {
            Long pendingAccounts = bpBankAccountMapper.selectCount(
                    new LambdaQueryWrapper<com.ses.entity.BpBankAccount>()
                            .eq(com.ses.entity.BpBankAccount::getBpCompanyId, bpPayment.getBpCompanyId())
                            .eq(com.ses.entity.BpBankAccount::getApprovalStatus, "PENDING"));
            if (pendingAccounts != null && pendingAccounts > 0) {
                throw BusinessException.of(400, "error.accounting.bpBankAccountPending");
            }
        }

        // 月次締めチェック (締め済み月への更新拒否)
        if (bpPayment.getWorkRecordId() != null) {
            WorkRecord wr = workRecordMapper.selectByIdForTenant(bpPayment.getWorkRecordId(),
                    AccountingTenantContextHolder.requireTenantContext());
            if (wr != null && wr.getWorkMonth() != null && !wr.getWorkMonth().isBlank()) {
                monthlyClosingService.assertOpenForUpdate(wr.getWorkMonth().trim());
            }
        }

        IntegrationConnection conn = resolveConnection(AccountingTenantContextHolder.requireTenantContext(), null, "freee", "accounting");

        // マッピング検証ガード
        for (String[] required : requiredPurchaseMappings(bpPayment)) {
            mappingService.assertMappingVerified(conn.getId(), required[0], required[1]);
        }

        // P1-08: 業務日付 (issueDate) を対象月 (work_month) 末日に固定 (翌日再試行でもハッシュ不変)
        // NF09: ジョブの法人はBP支払の工数実績が属する契約の法人。未設定・接続の法人と不一致ならジョブを作らない
        Long legalEntityId = legalEntityResolver.require(conn, legalEntityResolver.ofBpPayment(bpPayment));

        CanonicalPurchaseDeal canonical = buildPurchaseCanonical(bpPayment, conn.getId(), resolveBpIssueDate(bpPayment));
        // 前の世代が外部へ送信した後に取消された場合は、作成前に同じ管理番号の取引がfreeeに無いことを確認させる
        // （今回の取引先・発生日に加えて、取消された世代の取引先・発生日も走査する）
        java.util.List<com.ses.dto.accounting.canonical.PriorDealScope> priorScopes =
                sendKeyResolver.priorDealScopes("BP_PAYMENT", bpPayment.getId(), "BP_PURCHASE_SYNC");
        if (!priorScopes.isEmpty()) {
            canonical.setVerifyNoExistingDeal(Boolean.TRUE);
            canonical.setPriorDealScopes(priorScopes);
        }

        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(canonical);
        } catch (Exception e) {
            throw new RuntimeException("Canonical JSON serialization failed", e);
        }

        String payloadHash = calculateSha256(payloadJson);
        String idempotencyKey = sendKeyResolver.resolve("BP_PURCHASE:" + bpPayment.getId(),
                "BP_PAYMENT", bpPayment.getId(), "BP_PURCHASE_SYNC", null, payloadHash);
        Long orgId = organizationResolver.resolveBpPaymentOrganizationId(bpPayment);

        log.info("Enqueueing BP purchase sync job for bpPaymentId={}, idempotencyKey={}, orgId={}", bpPaymentId, idempotencyKey, orgId);
        return jobService.createJob(
                conn.getId(), "BP_PURCHASE_SYNC", "BP_PAYMENT", bpPayment.getId(), idempotencyKey, payloadHash,
                payloadJson, conn.getTenantId(), legalEntityId, orgId);
    }

    @Override
    public AccountingSendPreviewDto<CanonicalPurchaseDeal> previewBpPurchaseSync(Long bpPaymentId) {
        // BP支払はtenant列を持たないため、工数実績→契約→顧客のownershipで現在tenantへ限定する
        BpPayment bpPayment = bpPaymentMapper.selectByIdForTenant(bpPaymentId, AccountingTenantContextHolder.requireTenantContext());
        if (bpPayment == null) {
            throw BusinessException.of(404, "error.accounting.bpPaymentNotFound");
        }
        // プレビューは参照のみ: 接続は作成しない
        IntegrationConnection conn = connectionService.getConnection(AccountingTenantContextHolder.requireTenantContext(), null, "freee", "accounting");
        Long connectionId = conn != null ? conn.getId() : null;
        List<MappingCheck> checks = requiredPurchaseMappings(bpPayment).stream()
                .map(required -> mappingService.inspect(connectionId, required[0], required[1]))
                .toList();
        LocalDate issueDate;
        try {
            issueDate = resolveBpIssueDate(bpPayment);
        } catch (BusinessException e) {
            issueDate = null; // 対象月未設定は送信時に error.accounting.bpWorkMonthMissing で拒否される
        }
        // 送信ガードと同じ判定をプレビューでも行い、理由付きで送信不可にする（#647、PR #1607 中2・中3）。
        List<String> blockers = bpPurchaseBlockerKeys(bpPayment);
        return AccountingSendPreviewDto.of("PURCHASE", buildPurchaseCanonical(bpPayment, connectionId, issueDate),
                checks, conn != null && "CONNECTED".equals(conn.getStatus()),
                legalEntityResolver.check(conn, legalEntityResolver.ofBpPayment(bpPayment)), blockers);
    }

    /**
     * 送信ジョブへ保存する標準DTO。照合済みマッピングの外部ID（取引先・勘定科目・税区分）を反映する。
     * 金額は税込で送る（#1565）。税抜・税も併せて保存し、プレビューで人が確かめられるようにする。
     */
    private CanonicalPurchaseDeal buildPurchaseCanonical(BpPayment bpPayment, Long connectionId, LocalDate issueDate) {
        String bpCompanyCode = bpCompanyCode(bpPayment);
        ExternalMapping partnerMapping = mappingService.getMapping(connectionId, "BP_PARTNER", bpCompanyCode);
        ExternalMapping purchaseAccount = mappingService.getMapping(connectionId, "ACCOUNT_PURCHASE", "PURCHASE_DEFAULT");
        String taxType = purchaseTaxMappingType(bpPayment);
        ExternalMapping taxMapping = taxType != null ? mappingService.getMapping(connectionId, taxType, taxType) : null;
        String taxCode = taxMapping != null ? taxMapping.getExternalId() : null;
        var amounts = bpAmounts().resolve(bpPayment);
        return CanonicalPurchaseDeal.builder()
                .bpPaymentId(bpPayment.getId())
                .bpCompanyId(bpPayment.getBpCompanyId())
                .bpCompanyCode(bpCompanyCode)
                .partnerExternalId(partnerMapping != null ? partnerMapping.getExternalId() : null)
                .bpCompanyName(bpPayment.getPayeeCompanyName() != null ? bpPayment.getPayeeCompanyName() : "BP会社ID:" + bpPayment.getBpCompanyId())
                .issueDate(issueDate)
                .dueDate(issueDate != null ? issueDate.plusMonths(1) : null)
                .amount(amounts.taxInclusiveAmount())
                .taxExclusiveAmount(amounts.taxExclusiveAmount())
                .taxAmount(amounts.taxAmount())
                .vat(vatToSend(taxCode, amounts.taxAmount()))
                .taxRate(amounts.taxRate())
                .accountItemCode(purchaseAccount != null ? purchaseAccount.getExternalId() : null)
                .taxMappingType(nonDefaultPurchaseTax(bpPayment))
                .taxCode(taxCode)
                .remarks(bpPayment.getRemarks() != null ? bpPayment.getRemarks() : "BP外注費: " + bpPayment.getId())
                .build();
    }

    /**
     * freee明細のvatへ指定する税額（#1565の実測に基づく）。
     * 全額控除の課税仕入10%（税区分コード136）で税額がある場合だけ指定する。
     * 端数を切上げ・四捨五入する設定では、vatを指定しないとfreee側の税額が
     * 1円ずれるためである。経過措置（控70等）では全額の税額を指定しても
     * エラーにならず誤った税額で入ってしまい、非課税等の税の無い区分では
     * 400になるため、それ以外の区分では指定せずfreeeの計算に任せる。
     */
    static BigDecimal vatToSend(String taxCode, BigDecimal taxAmount) {
        if (taxAmount == null || taxAmount.signum() <= 0) {
            return null;
        }
        return "136".equals(taxCode != null ? taxCode.trim() : null) ? taxAmount : null;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IntegrationJob triggerPaymentSync(Long bpPaymentId, Long triggeredByUserId) {
        // BP支払はtenant列を持たないため、工数実績→契約→顧客のownershipで現在tenantへ限定する
        BpPayment bpPayment = bpPaymentMapper.selectByIdForTenant(bpPaymentId, AccountingTenantContextHolder.requireTenantContext());
        if (bpPayment == null) {
            throw BusinessException.of(404, "error.accounting.bpPaymentNotFound");
        }

        IntegrationConnection conn = resolveConnection(AccountingTenantContextHolder.requireTenantContext(), null, "freee", "accounting");
        IntegrationJob latestPurchase = jobService.getLatestJob("BP_PAYMENT", bpPaymentId, "BP_PURCHASE_SYNC");
        if (latestPurchase == null || !"SUCCEEDED".equals(latestPurchase.getStatus()) || latestPurchase.getExternalId() == null) {
            throw BusinessException.of(400, "error.accounting.syncedDealMissing");
        }

        // NF09: 支払実績同期は仕入取引を作成したジョブと同じ法人で実行する（旧ジョブに法人が無ければBP支払の法人）
        Long legalEntityId = latestPurchase.getLegalEntityId() != null
                ? latestPurchase.getLegalEntityId()
                : legalEntityResolver.require(conn, legalEntityResolver.ofBpPayment(bpPayment));

        // 照合額は送信金額と同じ税込（#1565）。税抜のまま送った古い取引は
        // 決済額が税抜額と一致するため、実行時に「税抜のままの古い取引」として区別する。
        BigDecimal expectedAmount = bpAmounts().resolve(bpPayment).taxInclusiveAmount();
        // キーに照合額を含める。含めないと、税抜額で作られた古いジョブが残っている
        // BP支払で、税込額の新しいジョブが同一キー・異なるペイロードの409になる（#1565）。
        String idempotencyKey = "PAYMENT_SYNC:" + bpPayment.getId() + ":" + latestPurchase.getExternalId()
                + ":" + (expectedAmount != null ? expectedAmount.toPlainString() : "null");
        String payload = "{\"bpPaymentId\":" + bpPaymentId + ",\"externalDealId\":\"" + latestPurchase.getExternalId() + "\",\"expectedAmount\":" + expectedAmount + "}";
        String payloadHash = calculateSha256(payload);
        Long orgId = organizationResolver.resolveBpPaymentOrganizationId(bpPayment);

        // 同じキー（支払ID・取引ID・税込額）の既存ジョブがある場合、createJobはそのまま返す。
        // FAILEDのまま返すと「freeeを直してから支払同期してください」という案内どおりに
        // 押しても実行されず、画面だけ「登録しました」と出てしまう（PR #1607 中1）。
        // 支払同期ボタンは明示的な実行指示なので、FAILED / RETRYABLEは再試行へ戻す。
        // 同期済みでも、BP支払が現在も支払済のときだけ理由付きで拒否する。
        // 同期後に手作業で未払へ戻した行は、取消済みと同じく世代を進めて
        // 新しく登録し直せる（PR #1607 第2回 低1）。未払でも支払済でもない
        // 状態は実行時のCAS（未払→支払済）を通らないため、登録せず理由を返す。
        // 取消済みは世代を進めて新しく登録する
        // （送信ジョブのAccountingSendKeyResolver・取消ジョブの既存判定と同じ考え方）。
        String key = idempotencyKey;
        for (int generation = 0; generation < 1000; generation++) {
            IntegrationJob existing = jobService.getByIdempotencyKey(key);
            if (existing == null) {
                break;
            }
            String status = existing.getStatus() == null ? "" : existing.getStatus();
            if ("FAILED".equals(status) || "RETRYABLE".equals(status)) {
                jobService.resetForManualRetry(existing.getId());
                log.info("支払同期の既存ジョブを再試行へ戻しました: jobId={} bpPaymentId={}",
                        existing.getId(), bpPaymentId);
                return jobService.getById(existing.getId());
            }
            if ("SUCCEEDED".equals(status)) {
                if (isPaidBpStatus(bpPayment.getStatus())) {
                    throw BusinessException.of(409, "error.accounting.paymentSyncAlreadySynced");
                }
                if (!"未払".equals(bpPayment.getStatus())) {
                    throw BusinessException.of(409, "error.accounting.paymentSyncBpStatusNotUnpaid");
                }
                // 未払へ戻した行の再同期: 世代を進めて新しいジョブを登録する
                key = idempotencyKey + ":g" + (generation + 1);
                continue;
            }
            if ("CANCELLED".equals(status)) {
                key = idempotencyKey + ":g" + (generation + 1);
                continue;
            }
            break; // PENDING / RUNNING: 既存ジョブへ統合される（createJobの冪等性）
        }

        log.info("Enqueueing payment sync job for bpPaymentId={}, externalDealId={}, orgId={}", bpPaymentId, latestPurchase.getExternalId(), orgId);
        return jobService.createJob(
                conn.getId(), "PAYMENT_SYNC", "BP_PAYMENT", bpPayment.getId(), key, payloadHash,
                payload, conn.getTenantId(), legalEntityId, orgId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IntegrationJob triggerExpenseSync(Long expenseRequestId, Long triggeredByUserId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        ExpenseRequest expense = expenseRequestMapper.selectByIdForTenant(expenseRequestId, tenantId);
        if (expense == null) {
            throw BusinessException.of(404, "error.accounting.expenseNotFound");
        }

        // P1-08: 金額・日付 NULL 厳格チェック
        if (expense.getAmount() == null || expense.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw BusinessException.of(400, "error.accounting.expenseAmountInvalid");
        }
        if (expense.getExpenseDate() == null) {
            throw BusinessException.of(400, "error.accounting.expenseDateMissing");
        }
        monthlyClosingService.assertOpenForUpdate(java.time.YearMonth.from(expense.getExpenseDate()).toString());

        // 承認後であれば送信できる。経費モジュールの会計連携ジョブ（ExpenseAccountingJobScheduler）が先に
        // 会計連携済へ進めることがあり、承認済のみに限るとfreeeへ送れなくなる。
        if (!isSendableExpenseStatus(expense.getStatus())) {
            throw BusinessException.of(400, "error.accounting.expenseNotSendable");
        }

        // freeeの管理番号（ref_number）は20文字以内。経費番号をそのまま使うため送信前に拒否する
        String expenseRefNumber = expense.getExpenseNo() != null ? expense.getExpenseNo() : "EX-" + expense.getId();
        if (expenseRefNumber.length() > 20) {
            throw BusinessException.of(400, "error.accounting.refNumberTooLong");
        }

        IntegrationConnection conn = resolveConnection(tenantId, null, "freee", "accounting");

        for (String[] required : REQUIRED_EXPENSE_MAPPINGS) {
            mappingService.assertMappingVerified(conn.getId(), required[0], required[1]);
        }

        // NF09: ジョブの法人は要員の法人。未設定・接続の法人と不一致ならジョブを作らない
        Long legalEntityId = legalEntityResolver.require(conn, legalEntityResolver.ofExpense(expense));

        CanonicalExpenseDeal canonical = buildExpenseCanonical(expense, conn.getId());
        // 前の世代が外部へ送信した後に取消された場合は、作成前に同じ管理番号の取引がfreeeに無いことを確認させる
        // （今回の取引先・発生日に加えて、取消された世代の取引先・発生日も走査する）
        java.util.List<com.ses.dto.accounting.canonical.PriorDealScope> priorScopes =
                sendKeyResolver.priorDealScopes("EXPENSE_REQUEST", expense.getId(), "EXPENSE_DEAL_SYNC");
        if (!priorScopes.isEmpty()) {
            canonical.setVerifyNoExistingDeal(Boolean.TRUE);
            canonical.setPriorDealScopes(priorScopes);
        }

        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(canonical);
        } catch (Exception e) {
            throw new RuntimeException("Canonical JSON serialization failed", e);
        }

        String payloadHash = calculateSha256(payloadJson);
        String idempotencyKey = sendKeyResolver.resolve("EXPENSE:" + expense.getId() + ":" + canonical.getExpenseNo(),
                "EXPENSE_REQUEST", expense.getId(), "EXPENSE_DEAL_SYNC", null, payloadHash);
        Long orgId = organizationResolver.resolveExpenseOrganizationId(expense);

        log.info("Enqueueing expense sync job for expenseId={}, idempotencyKey={}, orgId={}", expenseRequestId, idempotencyKey, orgId);
        return jobService.createJob(
                conn.getId(), "EXPENSE_DEAL_SYNC", "EXPENSE_REQUEST", expense.getId(), idempotencyKey, payloadHash,
                payloadJson, conn.getTenantId(), legalEntityId, orgId);
    }

    @Override
    public AccountingSendPreviewDto<CanonicalExpenseDeal> previewExpenseSync(Long expenseRequestId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        ExpenseRequest expense = expenseRequestMapper.selectByIdForTenant(expenseRequestId, tenantId);
        if (expense == null) {
            throw BusinessException.of(404, "error.accounting.expenseNotFound");
        }
        // プレビューは参照のみ: 接続は作成しない
        IntegrationConnection conn = connectionService.getConnection(tenantId, null, "freee", "accounting");
        Long connectionId = conn != null ? conn.getId() : null;
        List<MappingCheck> checks = REQUIRED_EXPENSE_MAPPINGS.stream()
                .map(required -> mappingService.inspect(connectionId, required[0], required[1]))
                .toList();
        // 下書き・申請中は送信ガードが拒否するため、プレビューでも理由付きで送信不可にする（#647）。
        List<String> blockers = isSendableExpenseStatus(expense.getStatus())
                ? List.of() : List.of("error.accounting.expenseNotSendable");
        return AccountingSendPreviewDto.of("EXPENSE", buildExpenseCanonical(expense, connectionId), checks,
                conn != null && "CONNECTED".equals(conn.getStatus()),
                legalEntityResolver.check(conn, legalEntityResolver.ofExpense(expense)), blockers);
    }

    /** 送信ジョブへ保存する標準DTO。照合済みマッピングの外部ID（勘定科目・税区分）を反映する。 */
    private CanonicalExpenseDeal buildExpenseCanonical(ExpenseRequest expense, Long connectionId) {
        ExternalMapping expenseAccount = mappingService.getMapping(connectionId, "ACCOUNT_EXPENSE", "EXPENSE_DEFAULT");
        ExternalMapping taxMapping = mappingService.getMapping(connectionId, "TAX_PURCHASE_10", "TAX_PURCHASE_10");
        return CanonicalExpenseDeal.builder()
                .expenseId(expense.getId())
                .expenseNo(expense.getExpenseNo() != null ? expense.getExpenseNo() : "EX-" + expense.getId())
                .engineerId(expense.getEngineerId())
                .engineerCode("ENG-" + expense.getEngineerId())
                .category(expense.getCategory())
                .amount(expense.getAmount())
                .expenseDate(expense.getExpenseDate())
                .accountItemCode(expenseAccount != null ? expenseAccount.getExternalId() : null)
                .taxCode(taxMapping != null ? taxMapping.getExternalId() : null)
                .description(expense.getDescription())
                .build();
    }

    @Override
    public void processBpPurchaseJob(Long jobId) {
        IntegrationJob job = jobService.claimJob(jobId);
        if (job == null) {
            return;
        }

        IntegrationConnection conn = connectionService.getById(job.getConnectionId());
        if (conn == null) {
            jobService.markFailed(jobId, "CONNECTION_NOT_FOUND", "外部連携接続情報が見つかりません");
            return;
        }

        // P1-07: Snapshot 必須・SHA-256 検証
        if (job.getPayloadSnapshot() == null || job.getPayloadSnapshot().isBlank()) {
            jobService.markFailed(jobId, "LEGACY_SNAPSHOT_MISSING", "Snapshotが存在しないジョブは実行できません");
            return;
        }

        String calculatedHash = calculateSha256(job.getPayloadSnapshot());
        if (job.getPayloadHash() != null && !job.getPayloadHash().equals(calculatedHash)) {
            jobService.markFailed(jobId, "PAYLOAD_HASH_MISMATCH", "SnapshotのSHA-256ハッシュが一致しません");
            return;
        }

        AccountingTenantContextHolder.runWithTenant(job.getTenantId(), timezoneResolver.resolve(job.getTenantId()), () -> {
            try {
                CanonicalPurchaseDeal canonical = objectMapper.readValue(job.getPayloadSnapshot(), CanonicalPurchaseDeal.class);

                // 税込化（#1565）前に作られたジョブのsnapshotは税抜金額しか持たない。
                // そのまま実行すると税抜の取引を作ってしまうため、金額を書き換えずに止め、
                // 取消して再送信してもらう（前回試行で取引が作成済みの可能性もあるため）。
                if (canonical.getTaxExclusiveAmount() == null) {
                    jobService.markFailed(jobId, "LEGACY_TAX_EXCLUSIVE_SNAPSHOT",
                            "error.accounting.legacyPurchaseSnapshot");
                    return;
                }

                // 作成済みジョブの再試行はsnapshotをそのまま送るため、送信ガードが入る前に
                // 作られたジョブや作成後に税情報が変わったジョブが、古い税額で送られてしまう
                // （PR #1607 第2回 低3）。実行時に現在のBP支払（ジョブのtenant範囲）で
                // 送信ガードを通し直し、snapshotの金額・税率が現在と食い違うジョブは
                // freeeを呼ばずに失敗にする。案内は税確認のうえ取消して登録し直すこと
                // （取消後の再送信は世代が進み、作成前に既存取引を確認する）。
                // PENDINGの残りも、FAILEDを再試行した旧ジョブも、ここを通る。
                BpPayment currentPayment = bpPaymentMapper.selectByIdForTenant(
                        job.getTargetId(), job.getTenantId());
                if (currentPayment == null) {
                    jobService.markFailed(jobId, "BP_PAYMENT_NOT_FOUND",
                            "error.accounting.bpPaymentNotFound");
                    return;
                }
                if (isStaleBpPurchaseSnapshot(job, canonical, currentPayment)) {
                    jobService.markFailed(jobId, "BP_PURCHASE_STALE_SNAPSHOT",
                            "error.accounting.bpPurchaseStaleSnapshot");
                    return;
                }

                AccountingProvider provider = providerFactory.getProvider(conn);
                // 再試行（試行2回目以降）は前回の試行で作成済みの取引を確認してからPOSTする（再POSTで二重に作らない）
                CanonicalDealResult result = provider.upsertPurchaseDeal(conn, canonical,
                        AccountingProvider.DealCreateGuard.of(canonical.getVerifyNoExistingDeal(), job.getAttemptCount()));
                // #1713: freeeが取引IDを返したら成否にかかわらず先に保存する。
                // AMOUNT_MISMATCH等の失敗でも、freeeに残った取引を画面から辿れるようにする。
                recordDealIdIfPresent(jobId, result);

                if (result.isSuccess()) {
                    if (result.isAdoptedExisting()) {
                        // 新しく作成せずfreeeに既にあった取引を採用した（再試行・タイムアウト後の照合）。新規作成と区別して残す
                        jobService.recordJobEvent(jobId, "ADOPTED_EXISTING_DEAL", "accounting.event.adoptedExistingDeal", null);
                    }
                    jobService.markSucceeded(jobId, result.getExternalId(), result.getProviderRequestId(),
                            "freee仕入取引作成成功: dealId=" + result.getExternalId());
                } else {
                    if (result.isRetryable()) {
                        jobService.markRetryable(jobId, result.getErrorCode(), result.getErrorMessageSafe(),
                                result.getRetryAfterSeconds());
                    } else {
                        jobService.markFailed(jobId, result.getErrorCode(), result.getErrorMessageSafe());
                    }
                }
            } catch (com.ses.common.exception.TokenRefreshInProgressException e) {
                log.warn("Token refresh in progress during BP purchase job {}: rescheduling retry in 5s", jobId);
                jobService.markRetryable(jobId, "TOKEN_REFRESH_IN_PROGRESS", "他ノードでトークン更新中のため再試行待ち", 5);
            } catch (Exception e) {
                log.error("Error executing BP purchase job: error_code=JOB_EXECUTION_EXCEPTION, jobId={}, jobType=BP_PURCHASE_SYNC", jobId);
                jobService.markRetryable(jobId, "JOB_EXECUTION_EXCEPTION", "BP仕入取引作成中にシステムエラーが発生しました", 60);
            }
        });
    }

    @Override
    public void processPaymentSyncJob(Long jobId) {
        IntegrationJob job = jobService.claimJob(jobId);
        if (job == null) {
            return;
        }

        IntegrationConnection conn = connectionService.getById(job.getConnectionId());
        if (conn == null) {
            jobService.markFailed(jobId, "CONNECTION_NOT_FOUND", "外部連携接続情報が見つかりません");
            return;
        }

        // P1-07: Snapshot 必須・SHA-256 検証
        if (job.getPayloadSnapshot() == null || job.getPayloadSnapshot().isBlank()) {
            jobService.markFailed(jobId, "LEGACY_SNAPSHOT_MISSING", "Snapshotが存在しないジョブは実行できません");
            return;
        }

        String calculatedHash = calculateSha256(job.getPayloadSnapshot());
        if (job.getPayloadHash() != null && !job.getPayloadHash().equals(calculatedHash)) {
            jobService.markFailed(jobId, "PAYLOAD_HASH_MISMATCH", "SnapshotのSHA-256ハッシュが一致しません");
            return;
        }

        AccountingTenantContextHolder.runWithTenant(job.getTenantId(), timezoneResolver.resolve(job.getTenantId()), () -> {
            try {
                com.fasterxml.jackson.databind.JsonNode node = objectMapper.readTree(job.getPayloadSnapshot());
                String externalDealId = node.has("externalDealId") ? node.get("externalDealId").asText() : null;
                BigDecimal expectedAmount = node.has("expectedAmount") ? new BigDecimal(node.get("expectedAmount").asText()) : null;

                if (externalDealId == null || externalDealId.isBlank()) {
                    jobService.markFailed(jobId, "DEAL_ID_MISSING_IN_SNAPSHOT", "Snapshotに外部取引IDが含まれていません");
                    return;
                }
                // #1713: 対象のfreee取引IDは既知。金額不一致等の失敗でもジョブ詳細で辿れるよう先に保存する。
                jobService.recordProviderMetadata(jobId, externalDealId, null, null);

                // 税込化（#1565）前に作られた支払同期ジョブは照合額が税抜額のまま残る。
                // freeeの決済額も税抜額だと「一致」と誤判定して支払済にし、会計帳簿ONでは
                // 支払仕訳まで依頼してしまう（PR #1607 中4）。実行時に現在の税込額を計算し、
                // ジョブの照合額と違えば実行せず失敗にする（PENDING / RETRYABLEの残りも、
                // FAILEDを再試行した旧ジョブも、ここを通る）。送信済み取引・金額は書き換えない。
                // 金額が後から変わったジョブも同じく古い照合額では判定しない。
                BpPayment currentPayment = bpPaymentMapper.selectById(job.getTargetId());
                if (currentPayment == null) {
                    jobService.markFailed(jobId, "BP_PAYMENT_NOT_FOUND", "error.accounting.bpPaymentNotFound");
                    return;
                }
                BigDecimal currentTaxInclusive = bpAmounts().resolve(currentPayment).taxInclusiveAmount();
                if (expectedAmount == null || currentTaxInclusive == null
                        || expectedAmount.compareTo(currentTaxInclusive) != 0) {
                    jobService.markFailed(jobId, "PAYMENT_SYNC_STALE_EXPECTED_AMOUNT",
                            "error.accounting.paymentSyncStaleExpectedAmount");
                    return;
                }

                AccountingProvider provider = providerFactory.getProvider(conn);
                CanonicalPaymentSync syncResult = provider.fetchDealPayment(conn, externalDealId);

                if (syncResult == null || !syncResult.isSettled()) {
                    jobService.markRetryable(jobId, "PAYMENT_NOT_SETTLED", "外部取引的の決済がまだ完了していません", 300);
                    return;
                }

                // dealId 一致確認 (P1-08)
                if (!externalDealId.equals(syncResult.getDealId())) {
                    jobService.markFailed(jobId, "DEAL_ID_MISMATCH", "外部取引IDが一致しません");
                    return;
                }

                // 金額一致確認 (P1-08: NULL厳格チェック)。照合額は税込（#1565）。
                if (expectedAmount == null || syncResult.getAmount() == null
                        || expectedAmount.compareTo(syncResult.getAmount()) != 0) {
                    // 税抜のまま送った古い取引は決済額が税抜額と一致する。普通の
                    // 不一致と区別し、freee側で人が直す対象であることを示す。
                    // 送信済み取引を自動で書き換えることはしない。
                    boolean taxExclusiveLegacy = false;
                    BpPayment current = bpPaymentMapper.selectById(job.getTargetId());
                    if (current != null && syncResult.getAmount() != null) {
                        var amounts = bpAmounts().resolve(current);
                        taxExclusiveLegacy = amounts.taxAmount() != null
                                && amounts.taxAmount().signum() > 0
                                && amounts.taxExclusiveAmount() != null
                                && amounts.taxExclusiveAmount().compareTo(syncResult.getAmount()) == 0
                                && expectedAmount != null
                                && amounts.taxInclusiveAmount() != null
                                && amounts.taxInclusiveAmount().compareTo(expectedAmount) == 0;
                    }
                    jobService.markFailed(jobId, "AMOUNT_MISMATCH", taxExclusiveLegacy
                            ? "error.accounting.paymentSyncTaxExclusiveLegacy"
                            : "error.accounting.paymentSyncAmountMismatch");
                    return;
                }

                // 支払日確認 (P1-08: NULL厳格チェック)
                if (syncResult.getPaymentDate() == null) {
                    jobService.markFailed(jobId, "PAYMENT_DATE_MISSING", "外部決済日が取得できませんでした");
                    return;
                }

                // BP支払ステータス更新 (CAS 条件付き)
                int updated = bpPaymentMapper.update(null, new LambdaUpdateWrapper<BpPayment>()
                        .set(BpPayment::getStatus, "支払済")
                        .set(BpPayment::getPaidDate, syncResult.getPaymentDate())
                        .eq(BpPayment::getId, job.getTargetId())
                        .eq(BpPayment::getStatus, "未払"));

                if (updated == 0) {
                    BpPayment current = bpPaymentMapper.selectById(job.getTargetId());
                    if (current != null && !"支払済".equals(current.getStatus())) {
                        jobService.markFailed(jobId, "CAS_CONFLICT", "BP支払ステータスの更新競合が発生しました");
                        return;
                    }
                } else if (generalLedgerProperties != null && generalLedgerProperties.isEnabled()
                        && glAutoPostingService != null) {
                    // #1571: freee決済同期の確定時にも支払仕訳を依頼する
                    glAutoPostingService.enqueue(job.getTenantId(), job.getLegalEntityId(),
                            com.ses.service.gl.GlAutoPostingService.SRC_BP_PAYMENT,
                            job.getTargetId(),
                            com.ses.service.gl.GlAutoPostingService.EVT_BP_PAID,
                            syncResult.getPaymentDate(), null, null);
                }

                jobService.markSucceeded(jobId, syncResult.getDealId(), null,
                        "決済同期完了: dealId=" + syncResult.getDealId() + ", paymentDate=" + syncResult.getPaymentDate());

            } catch (com.ses.common.exception.TokenRefreshInProgressException e) {
                log.warn("Token refresh in progress during payment sync job {}: rescheduling retry in 5s", jobId);
                jobService.markRetryable(jobId, "TOKEN_REFRESH_IN_PROGRESS", "他ノードでトークン更新中のため再試行待ち", 5);
            } catch (Exception e) {
                log.error("Error executing payment sync job: error_code=JOB_EXECUTION_EXCEPTION, jobId={}, jobType=PAYMENT_SYNC", jobId);
                jobService.markRetryable(jobId, "PAYMENT_SYNC_EXCEPTION", "支払実績同期処理中にシステムエラーが発生しました", 60);
            }
        });
    }

    @Override
    public void processExpenseJob(Long jobId) {
        IntegrationJob job = jobService.claimJob(jobId);
        if (job == null) {
            return;
        }

        IntegrationConnection conn = connectionService.getById(job.getConnectionId());
        if (conn == null) {
            jobService.markFailed(jobId, "CONNECTION_NOT_FOUND", "外部連携接続情報が見つかりません");
            return;
        }

        // P1-07: Snapshot 必須・SHA-256 検証
        if (job.getPayloadSnapshot() == null || job.getPayloadSnapshot().isBlank()) {
            jobService.markFailed(jobId, "LEGACY_SNAPSHOT_MISSING", "Snapshotが存在しないジョブは実行できません");
            return;
        }

        String calculatedHash = calculateSha256(job.getPayloadSnapshot());
        if (job.getPayloadHash() != null && !job.getPayloadHash().equals(calculatedHash)) {
            jobService.markFailed(jobId, "PAYLOAD_HASH_MISMATCH", "SnapshotのSHA-256ハッシュが一致しません");
            return;
        }

        AccountingTenantContextHolder.runWithTenant(job.getTenantId(), timezoneResolver.resolve(job.getTenantId()), () -> {
            try {
                CanonicalExpenseDeal canonical = objectMapper.readValue(job.getPayloadSnapshot(), CanonicalExpenseDeal.class);
                String tenantId = AccountingTenantContextHolder.requireTenantContext();
                if (expenseRequestMapper.selectByIdForTenant(job.getTargetId(), tenantId) == null) {
                    jobService.markFailed(jobId, "TENANT_SCOPE_VIOLATION", "経費申請のtenant所有権を確認できません");
                    return;
                }

                AccountingProvider provider = providerFactory.getProvider(conn);
                // 再試行（試行2回目以降）は前回の試行で作成済みの取引を確認してからPOSTする（再POSTで二重に作らない）
                CanonicalDealResult result = provider.upsertExpenseDeal(conn, canonical,
                        AccountingProvider.DealCreateGuard.of(canonical.getVerifyNoExistingDeal(), job.getAttemptCount()));
                // #1713: 作成成功後の月次締め確認・申請状態CASより先に取引IDを保存する。
                // そこで失敗（再試行待ち・CAS_CONFLICT）しても、freeeに残った取引IDがジョブに残る。
                // AMOUNT_MISMATCH等の失敗結果が持つIDも同様に保存する。
                recordDealIdIfPresent(jobId, result);

                if (result.isSuccess()) {
                    if (canonical.getExpenseDate() != null) {
                        monthlyClosingService.assertOpenForUpdate(
                                java.time.YearMonth.from(canonical.getExpenseDate()).toString());
                    }
                    // 経費ステータス更新 (CAS: 承認済 -> 会計連携済) (P1-08)
                    int updated = expenseRequestMapper.updateStatusForTenant(
                            job.getTargetId(), tenantId, "承認済", "会計連携済");

                    if (updated != 1) {
                        // 経費モジュール側が先に会計連携済・支払済へ進めた場合、freee取引は作成済みなので成功として記録する。
                        // 承認前へ戻った（差戻し等）場合だけは不整合として人の確認に回す。
                        ExpenseRequest current = expenseRequestMapper.selectByIdForTenant(job.getTargetId(), tenantId);
                        boolean advanced = current != null
                                && ("会計連携済".equals(current.getStatus()) || "支払済".equals(current.getStatus()));
                        if (!advanced) {
                            jobService.markFailed(jobId, "CAS_CONFLICT",
                                    "経費申請ステータスのCAS更新に失敗しました (承認済ではありません)");
                            return;
                        }
                    }

                    if (result.isAdoptedExisting()) {
                        // 新しく作成せずfreeeに既にあった取引を採用した（再試行・タイムアウト後の照合）。新規作成と区別して残す
                        jobService.recordJobEvent(jobId, "ADOPTED_EXISTING_DEAL", "accounting.event.adoptedExistingDeal", null);
                    }
                    jobService.markSucceeded(jobId, result.getExternalId(), result.getProviderRequestId(),
                            "freee経費取引作成成功: dealId=" + result.getExternalId());
                    notifyExpenseAccountingSent(job.getTargetId(), tenantId);
                } else {
                    if (result.isRetryable()) {
                        jobService.markRetryable(jobId, result.getErrorCode(), result.getErrorMessageSafe(),
                                result.getRetryAfterSeconds());
                    } else {
                        jobService.markFailed(jobId, result.getErrorCode(), result.getErrorMessageSafe());
                    }
                }
            } catch (com.ses.common.exception.TokenRefreshInProgressException e) {
                log.warn("Token refresh in progress during expense job {}: rescheduling retry in 5s", jobId);
                jobService.markRetryable(jobId, "TOKEN_REFRESH_IN_PROGRESS", "他ノードでトークン更新中のため再試行待ち", 5);
            } catch (Exception e) {
                log.error("Error executing expense job: error_code=JOB_EXECUTION_EXCEPTION, jobId={}, jobType=EXPENSE_DEAL_SYNC", jobId);
                jobService.markRetryable(jobId, "EXPENSE_JOB_EXCEPTION", "経費取引連携処理中にエラーが発生しました", 60);
            }
        });
    }

    /** freeeが返した取引IDを、後続の業務確認・状態遷移より先にジョブへ保存する（#1713）。 */
    private void recordDealIdIfPresent(Long jobId, CanonicalDealResult result) {
        if (result != null && result.getExternalId() != null && !result.getExternalId().isBlank()) {
            jobService.recordProviderMetadata(jobId, result.getExternalId(),
                    result.getProviderRequestId(), null);
        }
    }

    /** 通知の失敗でfreee取引の作成結果（SUCCEEDED）を巻き戻さない。 */
    private void notifyExpenseAccountingSent(Long expenseId, String tenantId) {
        com.ses.service.expense.ExpenseAccountingNotifier notifier = expenseAccountingNotifier.getIfAvailable();
        if (notifier == null) {
            return;
        }
        try {
            ExpenseRequest expense = expenseRequestMapper.selectByIdForTenant(expenseId, tenantId);
            if (expense != null) {
                notifier.notifySent(expense);
            }
        } catch (RuntimeException e) {
            log.warn("経費の会計連携通知に失敗しました（freee取引は作成済み）: expenseId={} exceptionClass={}",
                    expenseId, e.getClass().getSimpleName());
        }
    }

    private IntegrationConnection resolveConnection(String tenantId, Long legalEntityId, String provider, String product) {
        return connectionService.getOrCreateConnection(tenantId, legalEntityId, provider, product);
    }

    private String calculateSha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 not supported", e);
        }
    }
}
