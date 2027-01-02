package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.invoice.InvoiceBalanceDto;
import com.ses.dto.invoice.InvoicePaymentCreateRequest;
import com.ses.dto.invoice.InvoicePaymentResponse;
import com.ses.dto.reconciliation.BankDepositDto;
import com.ses.dto.reconciliation.PendingDepositDto;
import com.ses.dto.reconciliation.ReconciliationCandidateDto;
import com.ses.dto.reconciliation.ReconciliationFetchResultDto;
import com.ses.dto.reconciliation.ReconciliationInvoiceOptionDto;
import com.ses.entity.BankDeposit;
import com.ses.mapper.BankDepositMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.billing.BankDepositSource;
import com.ses.service.InvoiceService;
import com.ses.service.billing.PaymentReconciliationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 入金消込の半自動化（FR-09）実装。
 * 突合候補は永続化せず、都度 {@link InvoiceMapper#selectOutstandingBalancesForTenant} を基に算出する
 * （請求書残高は他の入金・締め処理で変動しうるため、保存済みの分類は陳腐化しやすい）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentReconciliationServiceImpl implements PaymentReconciliationService {

    // スコア配分: 金額一致(高)・名義一致(中)・時期近傍(低)。高信頼(自動消込)は「金額一致＋名義一致」のみで判定し、
    // 時期は候補順位付けの補助情報として扱う（design 2章）。
    static final int WEIGHT_AMOUNT = 50;
    /** 手数料候補（名義一致＋差が上限以下）の順位付け。金額完全一致より下に置く（#1709）。 */
    static final int WEIGHT_FEE_CANDIDATE = 40;
    static final int WEIGHT_NAME = 30;
    static final int WEIGHT_DATE = 20;
    /** 手数料候補とみなす差額の上限（円）のシステム設定キー（#1709）。 */
    static final String FEE_LIMIT_CONFIG_KEY = "reconciliation.fee-limit-yen";
    /** 設定が無い場合の手数料候補の上限（円）。 */
    static final long DEFAULT_FEE_LIMIT_YEN = 1000L;
    static final long DATE_WINDOW_DAYS = 45;
    private static final int MAX_CANDIDATES = 5;
    private static final List<String> CORPORATE_SUFFIXES = List.of(
            "株式会社", "（株）", "(株)", "有限会社", "（有）", "(有)", "合同会社",
            "合資会社", "（資）", "(資)", "合名会社", "（名）", "(名)",
            "一般社団法人", "公益社団法人", "一般財団法人", "公益財団法人", "特定非営利活動法人");
    /** 摘要・振込名義の前置き（#1712）。freeeの口座明細の摘要に付くことがある。 */
    private static final List<String> PAYER_PREFIXES = List.of(
            "振込", "フリコミ", "振替", "フリカエ", "入金", "ニユウキン");
    /** 部分一致を認める最小文字数（短い会社名が別の会社の名義に含まれるだけで一致にしない。#1712）。 */
    static final int NAME_PARTIAL_MIN_LENGTH = 4;

    private final BankDepositMapper bankDepositMapper;
    private final InvoiceMapper invoiceMapper;
    private final BankDepositSource bankDepositSource;
    private final InvoiceService invoiceService;
    private final org.springframework.context.ApplicationContext applicationContext;
    /** SESの入金消込をfreeeの取引の消込へ反映する（請求書がfreeeへ送信済みのときだけ）。テストslice等では無い。 */
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.accounting.SalesInvoiceIntegrationService> salesInvoiceIntegration;
    /** freeeへの反映ジョブを登録できなかった消込を要対応として残す（記録の失敗は消込に影響させない）。 */
    private final com.ses.service.AuditLogService auditLogService;

    /** 組織scope ∩ DataScope（#638）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.DataScopeService dataScopeService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    /** 銀行明細CSVの取込元（#1573。テストslice互換のため任意注入）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CsvBankDepositSource csvBankDepositSource;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.IssuerBankAccountMapper issuerBankAccountMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.config.gl.GeneralLedgerProperties generalLedgerProperties;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.gl.BankStatementLineMapper bankStatementLineMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.gl.BankStatementLineLinkMapper bankStatementLineLinkMapper;

    /** 消込候補の法人範囲（請求書詳細と同じ。#1537）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    /** 自社帳簿への切り替え状態（#1574 段8。テストslice互換のため任意注入）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlLedgerSwitchService glLedgerSwitchService;

    /** 振込名義の学習（#1712。テストslice互換のため任意注入）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.PayerNameAliasMapper payerNameAliasMapper;

    /** 手数料候補の上限設定（#1709。テストslice互換のため任意注入）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.SystemConfigService systemConfigService;

    /** 手数料候補とみなす差額の上限（円）。設定が無ければ {@value #DEFAULT_FEE_LIMIT_YEN} 円、負の設定は0に倒す。 */
    private BigDecimal feeLimit() {
        return configuredFeeLimit(systemConfigService);
    }

    /**
     * システム設定 {@code reconciliation.fee-limit-yen} の手数料上限（円）。
     * 銀行明細画面の候補計算も入金消込と同じ上限を使うため、取得方法をここに一本化する
     * （画面ごとに既定値へ倒すと、設定を変えた時に候補の出方が食い違う）。
     * 設定サービスが無い（テストslice等）場合は既定値、負の設定は0に倒す。
     */
    public static BigDecimal configuredFeeLimit(com.ses.service.SystemConfigService systemConfigService) {
        int configured = systemConfigService == null
                ? (int) DEFAULT_FEE_LIMIT_YEN
                : systemConfigService.getInt(FEE_LIMIT_CONFIG_KEY, (int) DEFAULT_FEE_LIMIT_YEN);
        return BigDecimal.valueOf(Math.max(0, configured));
    }

    private boolean viewerScoped() {
        return com.ses.service.security.EffectiveScopeIds.isScoped(dataScopeService, organizationScopeService);
    }

    /**
     * 消込候補・選択肢の法人を解決する（#1537）。
     * 未配線時は tenant 全体へ倒さず fail-closed（403）にする。
     */
    private Long resolveLegalEntityId() {
        if (legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        return legalEntityContextService.resolveLegalEntityIdForRead();
    }

    /**
     * 銀行入金明細（法人列を持たない共有テーブル）を強い一致（金額＋名義）で絞るべきか（#638 / #1537）。
     * scope限定時、または複数法人環境のログイン利用者（法人指定あり）は他法人入金の閲覧・消込を遮断する。
     */
    private boolean depositRestricted(Long legalEntityId) {
        if (viewerScoped()) {
            return true;
        }
        if (legalEntityId == null) {
            return false; // 明示tenantだけの定時・内部batch文脈
        }
        return legalEntityContextService == null
                || !legalEntityContextService.isSingleLegalEntityTenant();
    }

    /**
     * 消込候補・選択肢の請求書母集団。請求書一覧と同じ条件（法人・組織scopeは請求書ID、
     * 営業DataScopeは担当顧客）でSQL側を絞る。絞らないと、詳細が404/403になる範囲外の請求書が
     * 請求番号・顧客名・残高付きで返る（#638 / #1537）。
     */
    private List<InvoiceBalanceDto> outstandingBalances(String tenantId, Long legalEntityId) {
        return receivableOnly(scopedBalances(tenantId, legalEntityId));
    }

    /** 未送付の請求書には入金できない（#1862）ため、消込の候補から外す。 */
    public static List<InvoiceBalanceDto> receivableOnly(List<InvoiceBalanceDto> balances) {
        return balances == null ? List.of()
                : balances.stream().filter(balance -> !"未送付".equals(balance.getStatus())).toList();
    }

    private List<InvoiceBalanceDto> scopedBalances(String tenantId, Long legalEntityId) {
        if (!viewerScoped()) {
            return invoiceMapper.selectOutstandingBalancesForTenant(tenantId, legalEntityId);
        }
        java.time.LocalDate asOf = LocalDate.now();
        if (com.ses.service.security.EffectiveScopeIds.isOrganizationScoped(organizationScopeService)) {
            return invoiceMapper.selectOutstandingBalancesScoped(tenantId, legalEntityId,
                    new ArrayList<>(organizationScopeService.allowedInvoiceIds(asOf)), null);
        }
        java.util.Set<Long> customerIds = dataScopeService == null ? java.util.Set.of()
                : dataScopeService.allowedCustomerIds(asOf);
        return invoiceMapper.selectOutstandingBalancesScoped(tenantId, legalEntityId, null,
                customerIds == null ? List.of() : new ArrayList<>(customerIds));
    }

    @Override
    public ReconciliationFetchResultDto fetchAndReconcile(LocalDate from, LocalDate to) {
        return fetchAndReconcile(from, to, null);
    }

    @Override
    public java.util.List<com.ses.dto.reconciliation.DepositAccountOptionDto> listDepositAccounts() {
        Long legalEntityId = resolveLegalEntityId();
        if (issuerBankAccountMapper == null || legalEntityId == null) {
            return java.util.List.of();
        }
        return issuerBankAccountMapper.selectList(
                        new LambdaQueryWrapper<com.ses.entity.IssuerBankAccount>()
                                .eq(com.ses.entity.IssuerBankAccount::getLegalEntityId, legalEntityId)
                                .orderByAsc(com.ses.entity.IssuerBankAccount::getSortOrder)
                                .orderByAsc(com.ses.entity.IssuerBankAccount::getId))
                .stream()
                .map(account -> {
                    var dto = new com.ses.dto.reconciliation.DepositAccountOptionDto();
                    dto.setBankAccountId(account.getId());
                    dto.setLabel((account.getBankName() == null ? "" : account.getBankName())
                            + (account.getBranchName() == null ? "" : " " + account.getBranchName())
                            + (account.getAccountNumber() == null ? "" : " " + account.getAccountNumber()));
                    dto.setDepositSource(account.getDepositSource() == null
                            ? "FREEE" : account.getDepositSource());
                    return dto;
                })
                .toList();
    }

    @Override
    public ReconciliationFetchResultDto fetchAndReconcile(LocalDate from, LocalDate to, Long bankAccountId) {
        LocalDate resolvedTo = to != null ? to : LocalDate.now();
        LocalDate resolvedFrom = from != null ? from : resolvedTo.minusDays(30);
        if (resolvedFrom.isAfter(resolvedTo)) {
            throw BusinessException.of(400, "error.reconciliation.invalidPeriod");
        }
        // 外部取得・DB書込の前にtenant・法人境界を確認する（2法人管理者は403。#1537）。
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        Long legalEntityId = resolveLegalEntityId();
        boolean restricted = depositRestricted(legalEntityId);

        List<BankDepositDto> fetched = fetchFromSelectedSource(resolvedFrom, resolvedTo, bankAccountId, legalEntityId);

        List<BankDepositDto> newlyPersisted = new ArrayList<>();
        for (BankDepositDto d : fetched) {
            if (persistIfNew(d)) {
                newlyPersisted.add(d);
            }
        }

        List<BankDeposit> unresolved = bankDepositMapper.selectList(
                new LambdaQueryWrapper<BankDeposit>().eq(BankDeposit::getStatus, "未消込"))
                .stream().filter(this::isStatementLineUnprocessedOrFreee).toList();

        // 自動消込の前（残高がまだ残っている時点）の範囲内請求書。scope中または複数法人環境では
        // この母集団と強く一致する分だけを数え、他部門・他法人の取得件数を返さない（#638 / #1537）。
        List<InvoiceBalanceDto> balances = restricted || !unresolved.isEmpty()
                ? outstandingBalances(tenantId, legalEntityId) : List.of();
        java.util.Map<String, java.util.Set<Long>> learnedAliases = loadLearnedAliases(tenantId,
                unresolved.stream().map(BankDeposit::getPayerName).toList());
        int autoMatchedCount = 0;
        for (BankDeposit deposit : unresolved) {
            List<ReconciliationCandidateDto> candidates = scoreCandidates(deposit, balances, learnedAliases);
            Long autoInvoiceId = resolveAutoMatch(candidates);
            if (autoInvoiceId != null && tryAutoApply(deposit.getId(), autoInvoiceId)) {
                autoMatchedCount++;
            }
        }

        if (!restricted) {
            long pendingCount = bankDepositMapper.selectCount(
                    new LambdaQueryWrapper<BankDeposit>().eq(BankDeposit::getStatus, "未消込"));
            return new ReconciliationFetchResultDto(
                    fetched.size(), newlyPersisted.size(), autoMatchedCount, (int) pendingCount);
        }
        java.util.Map<String, java.util.Set<Long>> fetchedAliases = loadLearnedAliases(tenantId,
                fetched.stream().map(BankDepositDto::getPayerName).toList());
        return new ReconciliationFetchResultDto(
                (int) fetched.stream().filter(d -> provenMatchesAny(asDeposit(d), balances, fetchedAliases)).count(),
                (int) newlyPersisted.stream()
                        .filter(d -> provenMatchesAny(asDeposit(d), balances, fetchedAliases)).count(),
                autoMatchedCount, listPending().size());
    }

    /**
     * 口座の取込元（freee/CSV）で取得経路を切り替える（#1573）。
     * 口座未指定の従来取得は、CSV取込元の口座がある法人では同じ入金が2回出るため、
     * 会計帳簿スイッチONのときだけ口座選択を求める（OFFの間は従来動作を変えない）。
     */
    private List<BankDepositDto> fetchFromSelectedSource(LocalDate from, LocalDate to,
                                                         Long bankAccountId, Long legalEntityId) {
        if (bankAccountId == null) {
            if (generalLedgerProperties != null && generalLedgerProperties.isEnabled()
                    && issuerBankAccountMapper != null && legalEntityId != null) {
                Long csvAccounts = issuerBankAccountMapper.selectCount(
                        new LambdaQueryWrapper<com.ses.entity.IssuerBankAccount>()
                                .eq(com.ses.entity.IssuerBankAccount::getLegalEntityId, legalEntityId)
                                .eq(com.ses.entity.IssuerBankAccount::getDepositSource, "CSV"));
                if (csvAccounts != null && csvAccounts > 0) {
                    throw BusinessException.of(400, "error.reconciliation.accountSelectionRequired");
                }
            }
            return bankDepositSource.fetch(from, to);
        }
        if (issuerBankAccountMapper == null) {
            throw BusinessException.of(400, "error.reconciliation.accountSelectionRequired");
        }
        com.ses.entity.IssuerBankAccount account = issuerBankAccountMapper.selectById(bankAccountId);
        if (account == null || Integer.valueOf(1).equals(account.getDeletedFlag())
                || (legalEntityId != null && !legalEntityId.equals(account.getLegalEntityId()))) {
            throw BusinessException.of(404, "error.gl.bank.accountNotFound");
        }
        if ("CSV".equals(account.getDepositSource())) {
            if (csvBankDepositSource == null) {
                throw BusinessException.of(400, "error.reconciliation.csvAccountRequired");
            }
            return csvBankDepositSource.fetch(from, to, bankAccountId);
        }
        if (account.getFreeeWalletableId() == null) {
            Long csvAccounts = issuerBankAccountMapper.selectCount(
                    new LambdaQueryWrapper<com.ses.entity.IssuerBankAccount>()
                            .eq(com.ses.entity.IssuerBankAccount::getLegalEntityId, account.getLegalEntityId())
                            .eq(com.ses.entity.IssuerBankAccount::getDepositSource, "CSV"));
            if (csvAccounts != null && csvAccounts > 0) {
                throw BusinessException.of(400, "error.reconciliation.freeeWalletableIdRequired");
            }
        }
        return bankDepositSource.fetch(from, to, bankAccountId);
    }

    private boolean persistIfNew(BankDepositDto d) {
        boolean csv = "CSV".equals(d.getSourceType());
        if (csv && d.getStatementLineId() == null) {
            return false;
        }
        if (!csv && (d.getFreeeDepositId() == null || d.getFreeeDepositId().isBlank())) {
            return false;
        }
        BankDeposit entity = new BankDeposit();
        entity.setSourceType(csv ? "CSV" : "FREEE");
        entity.setTenantId(d.getTenantId());
        entity.setLegalEntityId(d.getLegalEntityId());
        entity.setBankAccountId(d.getBankAccountId());
        entity.setStatementLineId(d.getStatementLineId());
        entity.setFreeeDepositId(d.getFreeeDepositId());
        entity.setDepositDate(d.getDepositDate());
        entity.setAmount(d.getAmount() != null ? d.getAmount() : BigDecimal.ZERO);
        entity.setPayerName(d.getPayerName());
        entity.setStatus("未消込");
        try {
            bankDepositMapper.insert(entity);
            return true;
        } catch (DuplicateKeyException e) {
            // 既存の freee_deposit_id / statement_line_id（再取得時の重複）。冪等に無視する。
            return false;
        }
    }

    /**
     * 自動消込は「候補のうち金額一致＋名義一致」がちょうど1件の場合のみ行う。
     * 複数該当する場合は取り違えを避けるため自動確定せず、候補提示に回す。
     * 学習済み名義だけの一致（#1712）と手数料候補（#1709）は自動消込しない。
     */
    private Long resolveAutoMatch(List<ReconciliationCandidateDto> candidates) {
        List<ReconciliationCandidateDto> highConfidence = candidates.stream()
                .filter(c -> c.isAmountMatch() && c.isNameMatch())
                .toList();
        return highConfidence.size() == 1 ? highConfidence.get(0).getInvoiceId() : null;
    }

    /**
     * 入金行を範囲内のものと証明できる一致か（#638 / #1709）。入金行そのものは組織を持たないため、
     * 「金額一致＋名義一致」か、手数料候補（名義一致＋差が上限以下）を帰属の根拠にする。
     * 金額だけの一致は他部門の振込でも普通に起こるため、名義の表示にも消込にも使わない。
     * 手数料候補は表示と手動消込の根拠にはなるが、自動消込の根拠にはしない
     * （本当の不足を手数料として自動で消し込まないため）。
     */
    private static boolean isProvenMatch(ReconciliationCandidateDto candidate) {
        return candidate != null
                && ((candidate.isAmountMatch()
                        && (candidate.isNameMatch() || candidate.isLearnedNameMatch()))
                    || candidate.isFeeCandidate());
    }

    private boolean provenMatchesAny(BankDeposit deposit, List<InvoiceBalanceDto> balances,
                                     java.util.Map<String, java.util.Set<Long>> learnedAliases) {
        BigDecimal limit = feeLimit();
        return balances.stream().anyMatch(inv -> isProvenMatch(
                score(deposit, inv, limit, isLearnedAlias(deposit.getPayerName(), inv, learnedAliases))));
    }

    /** 学習済み名義の対応（正規化名義 → 顧客ID集合）を読み込む（#1712）。 */
    private java.util.Map<String, java.util.Set<Long>> loadLearnedAliases(
            String tenantId, List<String> payerNames) {
        if (payerNameAliasMapper == null || payerNames == null || payerNames.isEmpty()) {
            return java.util.Map.of();
        }
        List<String> keys = payerNames.stream()
                .map(PaymentReconciliationServiceImpl::payerAliasKey)
                .filter(key -> key != null && !key.isEmpty())
                .distinct()
                .toList();
        if (keys.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<String, java.util.Set<Long>> aliases = new java.util.HashMap<>();
        List<com.ses.entity.PayerNameAlias> rows = payerNameAliasMapper.selectList(
                new LambdaQueryWrapper<com.ses.entity.PayerNameAlias>()
                        .eq(com.ses.entity.PayerNameAlias::getTenantId, tenantId)
                        .in(com.ses.entity.PayerNameAlias::getAliasKey, keys));
        for (com.ses.entity.PayerNameAlias alias : rows == null ? List.<com.ses.entity.PayerNameAlias>of() : rows) {
            aliases.computeIfAbsent(alias.getAliasKey(), k -> new java.util.HashSet<>())
                    .add(alias.getCustomerId());
        }
        return aliases;
    }

    private static boolean isLearnedAlias(String payerName, InvoiceBalanceDto inv,
                                          java.util.Map<String, java.util.Set<Long>> learnedAliases) {
        if (learnedAliases == null || learnedAliases.isEmpty() || inv.getCustomerId() == null) {
            return false;
        }
        java.util.Set<Long> customerIds = learnedAliases.get(payerAliasKey(payerName));
        return customerIds != null && customerIds.contains(inv.getCustomerId());
    }

    private static BankDeposit asDeposit(BankDepositDto dto) {
        BankDeposit deposit = new BankDeposit();
        deposit.setDepositDate(dto.getDepositDate());
        deposit.setAmount(dto.getAmount());
        deposit.setPayerName(dto.getPayerName());
        return deposit;
    }

    /** 自動消込を試みる。他の入金との競合等で失敗しても呼び出し元(fetch)全体は継続する。 */
    private boolean tryAutoApply(Long depositId, Long invoiceId) {
        try {
            applicationContext.getBean(PaymentReconciliationService.class).applyAutomatically(depositId, invoiceId);
            return true;
        } catch (Exception e) {
            log.warn("入金自動消込に失敗しました depositId={} invoiceId={}", depositId, invoiceId, e);
            return false;
        }
    }

    @Override
    public List<PendingDepositDto> listPending() {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        Long legalEntityId = resolveLegalEntityId();
        boolean restricted = depositRestricted(legalEntityId);

        List<BankDeposit> unresolved = bankDepositMapper.selectList(
                new LambdaQueryWrapper<BankDeposit>()
                        .eq(BankDeposit::getStatus, "未消込")
                        .orderByAsc(BankDeposit::getDepositDate))
                .stream().filter(this::isStatementLineUnprocessedOrFreee).toList();
        if (unresolved.isEmpty()) {
            return List.of();
        }

        List<InvoiceBalanceDto> balances = outstandingBalances(tenantId, legalEntityId);
        java.util.Map<String, java.util.Set<Long>> learnedAliases = loadLearnedAliases(tenantId,
                unresolved.stream().map(BankDeposit::getPayerName).toList());
        List<PendingDepositDto> out = new ArrayList<>();
        for (BankDeposit deposit : unresolved) {
            List<ReconciliationCandidateDto> candidates = scoreCandidates(deposit, balances, learnedAliases);
            List<ReconciliationCandidateDto> top = candidates.stream().limit(MAX_CANDIDATES).toList();
            // 入金行そのものは組織・法人を持たない。scope中または複数法人環境では範囲内の請求書と
            // 強く一致する入金だけを見せ、金額が同じだけの他部門・他法人の振込名義・金額を返さない（#638 / #1537）。
            if (restricted && candidates.stream().noneMatch(
                    PaymentReconciliationServiceImpl::isProvenMatch)) {
                continue;
            }

            PendingDepositDto dto = new PendingDepositDto();
            dto.setDepositId(deposit.getId());
            dto.setDepositDate(deposit.getDepositDate());
            dto.setAmount(deposit.getAmount());
            dto.setPayerName(deposit.getPayerName());
            dto.setClassification(top.isEmpty() ? "pending" : "candidate");
            dto.setCandidates(top);
            out.add(dto);
        }
        return out;
    }

    @Override
    public List<ReconciliationInvoiceOptionDto> listInvoiceOptions() {
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        Long legalEntityId = resolveLegalEntityId();
        // selectOutstandingBalancesはtenant内・入金済除外・残高>0に限定済み（#422）。
        // 全請求書一覧（件数上限付き）を選択肢に流用しない。
        return outstandingBalances(tenantId, legalEntityId).stream()
                .map(inv -> new ReconciliationInvoiceOptionDto(
                        inv.getInvoiceId(), inv.getInvoiceNo(), inv.getCustomerName(),
                        inv.getBillingMonth(), inv.getStatus(), inv.getBalance(), inv.getDueDate(),
                        inv.getCustomerNameKana() == null || inv.getCustomerNameKana().isBlank()))
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void apply(Long depositId, Long invoiceId) {
        applyInternal(depositId, invoiceId, BigDecimal.ZERO, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void apply(Long depositId, Long invoiceId, BigDecimal fee) {
        applyInternal(depositId, invoiceId, fee, true);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void applyAutomatically(Long depositId, Long invoiceId) {
        // 自動消込では振込名義を学習しない（人が対応づけた名義だけを覚える。#1712）
        applyInternal(depositId, invoiceId, BigDecimal.ZERO, false);
    }

    private void applyInternal(Long depositId, Long invoiceId, BigDecimal fee, boolean learnPayerName) {
        if (invoiceId == null) {
            throw BusinessException.of(400, "error.reconciliation.invoiceRequired");
        }
        // 手数料は0以上の整数（円）。負・小数は受け付けない（#1709）。
        // 入金額＋手数料が残高を超える場合は addPayment の過入金検査が拒否する。
        BigDecimal feeAmount = fee == null ? BigDecimal.ZERO : fee;
        if (feeAmount.signum() < 0 || feeAmount.stripTrailingZeros().scale() > 0) {
            throw BusinessException.of(400, "error.reconciliation.feeInvalid");
        }
        String tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        Long legalEntityId = resolveLegalEntityId();
        boolean restricted = depositRestricted(legalEntityId);

        // デッドロック防止のため、銀行明細行 → 入金明細行 の固定順でロックする（GlBankStatementServiceImpl と揃える）
        BankDeposit probe = bankDepositMapper.selectById(depositId);
        com.ses.entity.gl.BankStatementLine lockedLine = null;
        if (probe != null && probe.getStatementLineId() != null && bankStatementLineMapper != null) {
            lockedLine = bankStatementLineMapper.selectByIdForUpdate(probe.getStatementLineId());
        }
        BankDeposit deposit = bankDepositMapper.selectOne(
                new QueryWrapper<BankDeposit>().eq("id", depositId).last("FOR UPDATE"));
        if (deposit == null) {
            throw BusinessException.of("error.reconciliation.depositNotFound");
        }
        if ("消込済".equals(deposit.getStatus())) {
            throw BusinessException.of(409, "error.reconciliation.alreadyReconciled");
        }
        if (deposit.getStatementLineId() != null && bankStatementLineMapper != null) {
            if (lockedLine == null || !deposit.getStatementLineId().equals(lockedLine.getId())) {
                lockedLine = bankStatementLineMapper.selectByIdForUpdate(deposit.getStatementLineId());
            }
            if (lockedLine == null
                    || !com.ses.entity.gl.BankStatementLine.UNPROCESSED.equals(lockedLine.getStatus())) {
                // 銀行明細画面で科目仕訳・振替・対象外にされた行は消込を止める（二重計上防止）
                throw BusinessException.of(409, "error.gl.bank.alreadyMatched");
            }
        }
        if (restricted) {
            // 請求書側のscope/法人検査（addPayment）だけでは、範囲外・他法人の入金行を範囲内・自法人の請求書へ
            // 消込できてしまう。行ロックを取ったこのトランザクションの中で、入金が対象の
            // 範囲内請求書と強く一致することを証明できない限り、存在しない入金として拒否する（#638 / #1537）。
            BigDecimal limit = feeLimit();
            java.util.Map<String, java.util.Set<Long>> learnedAliases =
                    loadLearnedAliases(tenantId, List.of(deposit.getPayerName() == null
                            ? "" : deposit.getPayerName()));
            boolean proven = outstandingBalances(tenantId, legalEntityId).stream()
                    .filter(inv -> invoiceId.equals(inv.getInvoiceId()))
                    .anyMatch(inv -> isProvenMatch(score(deposit, inv, limit,
                            isLearnedAlias(deposit.getPayerName(), inv, learnedAliases))));
            if (!proven) {
                throw BusinessException.of(404, "error.reconciliation.depositNotFound");
            }
        }

        boolean csvDeposit = "CSV".equals(deposit.getSourceType());
        InvoicePaymentCreateRequest request = new InvoicePaymentCreateRequest();
        request.setPaidDate(deposit.getDepositDate());
        request.setAmount(deposit.getAmount());
        request.setFee(feeAmount);
        request.setBankAccountId(deposit.getBankAccountId());
        request.setRemarks((csvDeposit ? "入金消込(銀行明細CSV) 摘要: " : "入金消込(freee) 振込名義: ")
                + (deposit.getPayerName() != null ? deposit.getPayerName() : ""));

        // 範囲外の請求書への消込は addPayment の組織scope検査（対象月時点）が404で拒否する（#638）。
        InvoicePaymentResponse payment = invoiceService.addPayment(invoiceId, request);

        int updated = bankDepositMapper.update(null, new UpdateWrapper<BankDeposit>()
                .eq("id", depositId)
                .eq("status", "未消込")
                .set("status", "消込済")
                .set("matched_invoice_id", invoiceId)
                .set("matched_payment_id", payment.getId()));
        if (updated == 0) {
            // FOR UPDATE で行ロック済みのため通常到達しないが、防御的にCASを二重チェックする。
            throw BusinessException.of(409, "error.reconciliation.alreadyReconciled");
        }

        if (learnPayerName) {
            learnPayerNameAlias(tenantId, invoiceId, deposit.getPayerName());
        }

        // freee側でも同じ口座明細で取引を消込む（反映しないと月次照合で入金が INTERNAL_ONLY のまま残り締められない）。
        // 外部APIは呼ばず、同じトランザクションで反映ジョブを登録する（入金消込が確定したときだけ送られる）。
        // 登録は savepoint（NESTED）で行う。登録の失敗・競合でSESの消込を巻き戻さない（反映は要対応として残す）
        if (csvDeposit) {
            markStatementLinePosted(deposit, payment.getId(), feeAmount);
        }
        com.ses.service.accounting.SalesInvoiceIntegrationService sync =
                salesInvoiceIntegration == null ? null : salesInvoiceIntegration.getIfAvailable();
        // 切り替え済み法人はfreeeが正式な帳簿ではないため、入金消込の反映自体を行わない。
        // 登録を試みると送信停止の409になり、正常な消込が失敗監査（FREEE_RECONCILE_NOT_QUEUED）として
        // 残ってしまう（PR #1622 review 低3）。未切り替え法人の挙動は変えない。
        boolean switched = glLedgerSwitchService != null && legalEntityId != null
                && glLedgerSwitchService.isSwitched(tenantId, legalEntityId);
        if (!csvDeposit && sync != null && switched) {
            log.info("切り替え済み法人のため、freeeへの入金消込の反映を行いません: depositId={} invoiceId={}",
                    depositId, invoiceId);
        } else if (!csvDeposit && sync != null) {
            try {
                sync.enqueueDepositReconcile(depositId, deposit.getFreeeDepositId(), invoiceId, payment.getId(),
                        deposit.getAmount(), feeAmount);
            } catch (BusinessException e) {
                if (e.getCode() == 409
                        && com.ses.service.integration.FreeeAccountingJobTypes.STOPPED_MESSAGE_KEY
                                .equals(e.getMessageKey())) {
                    // 判定後に切り替えられた等、送信停止の409は失敗ではない（要対応の監査を残さない）
                    log.info("切り替え済み法人の送信停止のため、freeeへの入金消込の反映を行いません: depositId={} invoiceId={}",
                            depositId, invoiceId);
                } else {
                    log.warn("freeeへの入金消込の反映ジョブを登録できませんでした（SESの消込は確定・要対応）: depositId={} invoiceId={} error_code=DEPOSIT_RECONCILE_ENQUEUE_FAILED exceptionClass={}",
                            depositId, invoiceId, e.getClass().getSimpleName());
                    recordEnqueueFailure(depositId);
                }
            } catch (RuntimeException e) {
                log.warn("freeeへの入金消込の反映ジョブを登録できませんでした（SESの消込は確定・要対応）: depositId={} invoiceId={} error_code=DEPOSIT_RECONCILE_ENQUEUE_FAILED exceptionClass={}",
                        depositId, invoiceId, e.getClass().getSimpleName());
                recordEnqueueFailure(depositId);
            }
        }
    }

    /**
     * 人が対応づけた振込名義を顧客ごとに覚える（#1712）。次からその顧客の候補になる。
     * 既に覚えている名義は重複登録しない。
     */
    private void learnPayerNameAlias(String tenantId, Long invoiceId, String payerName) {
        if (payerNameAliasMapper == null || payerName == null || payerName.isBlank()) {
            return;
        }
        String aliasKey = payerAliasKey(payerName);
        if (aliasKey.isEmpty()) {
            return;
        }
        com.ses.entity.Invoice invoice = invoiceService.getById(invoiceId);
        if (invoice == null || invoice.getCustomerId() == null) {
            return;
        }
        com.ses.entity.PayerNameAlias alias = new com.ses.entity.PayerNameAlias();
        alias.setTenantId(tenantId);
        alias.setCustomerId(invoice.getCustomerId());
        alias.setAliasKey(aliasKey);
        alias.setPayerName(payerName);
        try {
            payerNameAliasMapper.insert(alias);
        } catch (DuplicateKeyException ignored) {
            // 既に学習済み（冪等）
        }
    }

    /** CSV由来の入金は、対応する銀行明細が未処理の間だけ未消込一覧・自動消込へ載せる。 */
    private boolean isStatementLineUnprocessedOrFreee(BankDeposit deposit) {
        if (deposit == null || deposit.getStatementLineId() == null || bankStatementLineMapper == null) {
            return true;
        }
        com.ses.entity.gl.BankStatementLine line = bankStatementLineMapper.selectById(deposit.getStatementLineId());
        return line != null && com.ses.entity.gl.BankStatementLine.UNPROCESSED.equals(line.getStatus());
    }

    /** CSV由来の入金を消し込んだら、銀行明細行も仕訳済にして対応づける（#1573）。 */
    private void markStatementLinePosted(BankDeposit deposit, Long paymentId, BigDecimal feeAmount) {
        if (bankStatementLineMapper == null || deposit.getStatementLineId() == null) {
            return;
        }
        int updated = bankStatementLineMapper.update(null,
                new UpdateWrapper<com.ses.entity.gl.BankStatementLine>()
                        .eq("id", deposit.getStatementLineId())
                        .eq("status", com.ses.entity.gl.BankStatementLine.UNPROCESSED)
                        .set("status", com.ses.entity.gl.BankStatementLine.POSTED)
                        .setSql("version = version + 1"));
        if (updated == 0) {
            throw BusinessException.of(409, "error.gl.bank.alreadyMatched");
        }
        if (bankStatementLineLinkMapper != null) {
            com.ses.entity.gl.BankStatementLine line =
                    bankStatementLineMapper.selectById(deposit.getStatementLineId());
            if (line != null) {
                com.ses.entity.gl.BankStatementLineLink link =
                        new com.ses.entity.gl.BankStatementLineLink();
                link.setTenantId(line.getTenantId());
                link.setLegalEntityId(line.getLegalEntityId());
                link.setLineId(line.getId());
                link.setLinkType(com.ses.entity.gl.BankStatementLineLink.INVOICE_PAYMENT);
                link.setTargetId(paymentId);
                link.setAmount(deposit.getAmount());
                link.setFeeAmount(feeAmount == null ? BigDecimal.ZERO : feeAmount);
                link.setCreatedByStatement(1);
                link.setCreatedAt(java.time.LocalDateTime.now());
                try {
                    bankStatementLineLinkMapper.insert(link);
                } catch (DuplicateKeyException ignored) {
                    // 対応づけ済み（冪等）
                }
            }
        }
    }

    /** freeeへの反映を登録できなかった消込を監査ログへ残す（要対応。監査の記録失敗は呼出側へ伝えない）。 */
    private void recordEnqueueFailure(Long depositId) {
        if (auditLogService == null) {
            return;
        }
        auditLogService.record(com.ses.common.util.SecurityUtils.currentUsername(), "POST",
                "/api/reconciliation/" + depositId + "/apply", 200, "FREEE_RECONCILE_NOT_QUEUED", false);
    }

    private List<ReconciliationCandidateDto> scoreCandidates(BankDeposit deposit, List<InvoiceBalanceDto> balances,
                                                             java.util.Map<String, java.util.Set<Long>> learnedAliases) {
        BigDecimal limit = feeLimit();
        return balances.stream()
                .map(inv -> score(deposit, inv, limit,
                        isLearnedAlias(deposit.getPayerName(), inv, learnedAliases)))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingInt(ReconciliationCandidateDto::getScore).reversed()
                        .thenComparing(c -> c.getDueDate() != null ? c.getDueDate() : LocalDate.MAX))
                .toList();
    }

    /**
     * 突合候補の算出。名義が合い、残高−入金額が {@code feeLimit} 以下（0より大きい）なら
     * 手数料候補として差額を提示する（#1709）。手数料候補でも自動消込はしない
     * （自動消込は金額・名義の完全一致だけ。{@link #resolveAutoMatch}）。
     */
    public static ReconciliationCandidateDto score(BankDeposit deposit, InvoiceBalanceDto inv, BigDecimal feeLimit) {
        return score(deposit, inv, feeLimit, false);
    }

    /**
     * 突合候補の算出（学習済み名義つき。#1712）。
     * 学習済み名義は候補提示・手数料候補・範囲の証明に使うが、自動消込の根拠にはしない。
     */
    public static ReconciliationCandidateDto score(BankDeposit deposit, InvoiceBalanceDto inv, BigDecimal feeLimit,
                                                   boolean learnedNameMatch) {
        boolean amountMatch = inv.getBalance() != null && deposit.getAmount() != null
                && inv.getBalance().compareTo(deposit.getAmount()) == 0;
        boolean nameMatch = isNameMatch(inv.getCustomerName(), deposit.getPayerName())
                || isKanaNameMatch(inv.getCustomerNameKana(), deposit.getPayerName());
        boolean dateNear = inv.getDueDate() != null && deposit.getDepositDate() != null
                && Math.abs(ChronoUnit.DAYS.between(inv.getDueDate(), deposit.getDepositDate())) <= DATE_WINDOW_DAYS;
        BigDecimal difference = inv.getBalance() != null && deposit.getAmount() != null
                ? inv.getBalance().subtract(deposit.getAmount()) : null;
        boolean feeCandidate = (nameMatch || learnedNameMatch) && difference != null && feeLimit != null
                && difference.signum() > 0 && difference.compareTo(feeLimit) <= 0;

        // 期日近傍だけ（金額も名義も不一致）の請求書を候補にしない。無関係な候補が上位5件を占め、
        // 本来の請求書への消込を妨げるため（#421）。時期は金額/名義一致時の順位付け補助に限る。
        if (!amountMatch && !nameMatch && !learnedNameMatch) {
            return null;
        }
        int score = (amountMatch ? WEIGHT_AMOUNT : 0) + (feeCandidate ? WEIGHT_FEE_CANDIDATE : 0)
                + ((nameMatch || learnedNameMatch) ? WEIGHT_NAME : 0) + (dateNear ? WEIGHT_DATE : 0);

        ReconciliationCandidateDto dto = new ReconciliationCandidateDto();
        dto.setInvoiceId(inv.getInvoiceId());
        dto.setInvoiceNo(inv.getInvoiceNo());
        dto.setCustomerId(inv.getCustomerId());
        dto.setCustomerName(inv.getCustomerName());
        dto.setDueDate(inv.getDueDate());
        dto.setBalance(inv.getBalance());
        dto.setScore(score);
        dto.setAmountMatch(amountMatch);
        dto.setNameMatch(nameMatch);
        dto.setDateNear(dateNear);
        dto.setFeeCandidate(feeCandidate);
        dto.setSuggestedFee(feeCandidate ? difference : BigDecimal.ZERO);
        dto.setLearnedNameMatch(learnedNameMatch);
        dto.setCustomerNameKanaMissing(
                inv.getCustomerNameKana() == null || inv.getCustomerNameKana().isBlank());
        return dto;
    }

    /**
     * 顧客名と振込名義の正規化一致判定（#1712）。
     * 法人格を外した後の完全一致、または短い方が {@value #NAME_PARTIAL_MIN_LENGTH} 文字以上の
     * 部分一致を一致とする。1〜3文字の会社名（例「東」「エス」）が別の会社の名義
     * （例「東京商事」「エスイーエス」）に含まれるだけでは一致にしない（自動消込の取り違え防止）。
     */
    public static boolean isNameMatch(String customerName, String payerName) {
        String a = normalizeName(customerName);
        String b = normalizeName(payerName);
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        if (a.equals(b)) {
            return true;
        }
        String shorter = a.length() <= b.length() ? a : b;
        String longer = shorter == a ? b : a;
        return shorter.length() >= NAME_PARTIAL_MIN_LENGTH && longer.contains(shorter);
    }

    /** 振込名義（銀行の半角カナ）の法人略号。先頭「ｶ)」・末尾「(ｶ」・途中「(ｶ)」の形で付く。 */
    private static final String KANA_CORPORATE_ABBREVIATIONS = "カ|ユ|ド|シヤ|ザイ|トクヒ|イ|ガク|ギヨ|ノウ|シユウ|ホ|ゴ|メ|シ";
    private static final java.util.regex.Pattern KANA_ABBREVIATION_HEAD =
            java.util.regex.Pattern.compile("^[(（]?(?:" + KANA_CORPORATE_ABBREVIATIONS + ")[)）]");
    private static final java.util.regex.Pattern KANA_ABBREVIATION_TAIL =
            java.util.regex.Pattern.compile("[(（](?:" + KANA_CORPORATE_ABBREVIATIONS + ")[)）]?$");
    private static final java.util.regex.Pattern KANA_ABBREVIATION_MIDDLE =
            java.util.regex.Pattern.compile("[(（](?:" + KANA_CORPORATE_ABBREVIATIONS + ")[)）]");
    /** 会社名カナに書かれる法人格（小書き文字は大文字化した後の表記）。 */
    private static final List<String> KANA_CORPORATE_WORDS = List.of(
            "カブシキガイシヤ", "カブシキカイシヤ", "ユウゲンガイシヤ", "ユウゲンカイシヤ", "ゴウドウガイシヤ",
            "ゴウドウカイシヤ", "ゴウシガイシヤ", "ゴウシカイシヤ", "ゴウメイガイシヤ", "ゴウメイカイシヤ",
            "イツパンシヤダンホウジン", "コウエキシヤダンホウジン", "イツパンザイダンホウジン",
            "コウエキザイダンホウジン", "トクテイヒエイリカツドウホウジン");
    /** 部分一致を認める最小文字数（短い名義の偶然一致で自動消込しない）。 */
    static final int KANA_PARTIAL_MIN_LENGTH = 4;

    /**
     * 顧客の会社名カナと振込名義の一致判定。銀行の振込名義は半角カナ・大文字のみ・法人略号付き
     * （例「ｶ)ｻﾝﾌﾟﾙｼﾖｳｼﾞ」）のため、両方を同じ表記へ正規化して比べる。完全一致、または短い方が
     * {@value #KANA_PARTIAL_MIN_LENGTH} 文字以上の部分一致を一致とする。
     */
    public static boolean isKanaNameMatch(String customerKana, String payerName) {
        String a = normalizeKana(customerKana);
        String b = normalizeKana(payerName);
        if (a.isEmpty() || b.isEmpty() || !isKanaOrAlphanumeric(a) || !isKanaOrAlphanumeric(b)) {
            return false;
        }
        if (a.equals(b)) {
            return true;
        }
        String shorter = a.length() <= b.length() ? a : b;
        String longer = shorter == a ? b : a;
        return shorter.length() >= KANA_PARTIAL_MIN_LENGTH && longer.contains(shorter);
    }

    /**
     * カナ表記の正規化: NFKC（半角カナ→全角・濁点合成・全角英数字→半角）、ひらがな→カタカナ、小書き文字→大文字
     * （銀行は「ショウ」を「シヨウ」と表記する）、長音・ハイフン・空白・記号の除去、
     * 「振込」「フリコミ」等の前置きの除去、法人略号と法人格の除去、英字の大文字化（#1712）。
     */
    public static String normalizeKana(String s) {
        if (s == null || s.isBlank()) {
            return "";
        }
        String n = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(n.length());
        for (char ch : n.toCharArray()) {
            if (ch >= 'ぁ' && ch <= 'ゖ') {
                ch = (char) (ch + ('ァ' - 'ぁ'));
            }
            sb.append(switch (ch) {
                case 'ァ' -> 'ア'; case 'ィ' -> 'イ'; case 'ゥ' -> 'ウ'; case 'ェ' -> 'エ'; case 'ォ' -> 'オ';
                case 'ッ' -> 'ツ'; case 'ャ' -> 'ヤ'; case 'ュ' -> 'ユ'; case 'ョ' -> 'ヨ'; case 'ヮ' -> 'ワ';
                case 'ヵ' -> 'カ'; case 'ヶ' -> 'ケ';
                default -> ch;
            });
        }
        n = sb.toString().replaceAll("[\\s　ー‐－\\-・.．,，、]", "").toUpperCase();
        n = stripPayerPrefixes(n);
        n = KANA_ABBREVIATION_HEAD.matcher(n).replaceFirst("");
        n = KANA_ABBREVIATION_TAIL.matcher(n).replaceFirst("");
        n = KANA_ABBREVIATION_MIDDLE.matcher(n).replaceAll("");
        for (String word : KANA_CORPORATE_WORDS) {
            n = n.replace(word, "");
        }
        return n;
    }

    /** カタカナと英数字だけか（英数字を含む会社名カナ・振込名義も照合する。#1712）。漢字は対象外。 */
    private static boolean isKanaOrAlphanumeric(String s) {
        return s.chars().allMatch(c -> (c >= 'ァ' && c <= 'ヺ') || c == 'ヽ' || c == 'ヾ'
                || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9'));
    }

    /** 「振込」「フリコミ」等の前置きを外す（繰り返し付いていても外す）。 */
    private static String stripPayerPrefixes(String n) {
        boolean stripped = true;
        while (stripped) {
            stripped = false;
            for (String prefix : PAYER_PREFIXES) {
                if (n.startsWith(prefix) && n.length() > prefix.length()) {
                    n = n.substring(prefix.length());
                    stripped = true;
                }
            }
        }
        return n;
    }

    /**
     * 顧客名・振込名義の正規化: NFKC（全角・半角の英数字と半角カナをそろえる）、空白の除去、
     * 「振込」等の前置きの除去、法人格の除去、英字の小文字化（#1712）。
     */
    static String normalizeName(String s) {
        if (s == null) {
            return "";
        }
        String n = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
                .replaceAll("[\\s　]+", "");
        n = stripPayerPrefixes(n.toUpperCase());
        for (String suffix : CORPORATE_SUFFIXES) {
            n = n.replace(suffix, "");
        }
        return n.toLowerCase();
    }

    /**
     * 学習（#1712）のキーになる正規化した振込名義。
     * カナ・英数字の名義はカナ正規化、それ以外は名前正規化を使う。
     * 法人格・略号・前置きの表記ゆれを吸収し、同じ会社の名義は同じキーになる。
     */
    public static String payerAliasKey(String payerName) {
        String kana = normalizeKana(payerName);
        if (!kana.isEmpty() && isKanaOrAlphanumeric(kana)) {
            return kana;
        }
        return normalizeName(payerName);
    }
}
