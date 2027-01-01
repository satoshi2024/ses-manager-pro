package com.ses.service.accounting.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.accounting.AccountingSendPreviewDto;
import com.ses.dto.accounting.canonical.CanonicalDealResult;
import com.ses.dto.accounting.canonical.CanonicalSalesInvoice;
import com.ses.entity.Customer;
import com.ses.entity.ExternalMapping;
import com.ses.entity.IntegrationConnection;
import com.ses.entity.IntegrationJob;
import com.ses.entity.Invoice;
import com.ses.service.CustomerService;
import com.ses.service.InvoiceService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.accounting.AccountingJobLegalEntityResolver;
import com.ses.service.accounting.AccountingOrganizationResolver;
import com.ses.service.accounting.AccountingProvider;
import com.ses.service.accounting.AccountingProviderFactory;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.AccountingTimezoneResolver;
import com.ses.service.accounting.SalesInvoiceIntegrationService;
import com.ses.service.integration.ExternalMappingService;
import com.ses.service.integration.ExternalMappingService.MappingCheck;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * 売上請求書・取引連携サービス実装 (B1 / design §4, §6.1, §6.3)。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SalesInvoiceIntegrationServiceImpl implements SalesInvoiceIntegrationService {

    private final InvoiceService invoiceService;
    private final CustomerService customerService;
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
    private final com.ses.mapper.InvoiceItemMapper invoiceItemMapper;
    /** 入金消込の反映: freeeへ送る直前・登録時に、SESの入金明細の消込状態を確かめる。 */
    private final com.ses.mapper.BankDepositMapper bankDepositMapper;

    /** 入金消込の反映: 請求書送信後に登録するジョブの手数料を入金記録から取る（#1709）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.InvoicePaymentMapper invoicePaymentMapper;

    /** 自動仕訳スイッチON時の売上計上日（役務提供基準）解決（#1570）。OFF時は未使用で従来通り issuedDate を送る。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlAutoPostingService glAutoPostingService;

    /** freee取引の管理番号（ref_number）の上限文字数。 */
    private static final int FREEE_REF_NUMBER_MAX = 20;

    /** 会計連携できる請求書ステータス (P1-07)。 */
    private static final Set<String> SENDABLE_STATUSES = Set.of("送付済", "入金済", "一部入金");

    /** 売上送信に必要なマッピング（種別, 内部キー）。送信ガードとプレビューで同じ定義を使う。 */
    private static List<String[]> requiredMappings(Invoice invoice) {
        return List.of(
                new String[]{"CUSTOMER_PARTNER", customerCode(invoice)},
                new String[]{"ACCOUNT_SALES", "SALES_DEFAULT"},
                taxMapping(invoice));
    }

    /**
     * 請求書の適用税率に対応する税区分マッピング（種別, 内部キー）。税率は保存値（0.10形式）を正とし、
     * 未保存の旧請求書は従来どおり10%として扱う。対応していない税率は送らずに拒否する
     * （10%の税区分で送ると消費税額が請求書と食い違うため）。
     */
    static String[] taxMapping(Invoice invoice) {
        java.math.BigDecimal rate = invoice.getTaxRate() == null ? new java.math.BigDecimal("0.10") : invoice.getTaxRate();
        java.math.BigDecimal percent = rate.compareTo(java.math.BigDecimal.ONE) < 0
                ? rate.multiply(new java.math.BigDecimal("100")) : rate;
        percent = percent.stripTrailingZeros();
        if (percent.compareTo(new java.math.BigDecimal("10")) == 0) {
            return new String[]{"TAX_SALES_10", "TAX_10"};
        }
        if (percent.compareTo(new java.math.BigDecimal("8")) == 0) {
            return new String[]{"TAX_SALES_8", "TAX_8"};
        }
        if (percent.signum() == 0) {
            return new String[]{"TAX_SALES_0", "TAX_0"};
        }
        throw BusinessException.of(400, "error.accounting.taxRateUnsupported");
    }

    /** freeeの取引明細の備考の上限文字数。 */
    static final int FREEE_DETAIL_DESCRIPTION_MAX = 250;

    /**
     * 請求明細ごとのfreee取引明細。請求書の消費税額を明細の税抜金額で按分し（端数は金額の大きい明細へ寄せる）、
     * 明細の税込金額・消費税額の合計が請求書の合計・消費税額と一致するようにする。明細が1件以下、
     * 明細合計が小計と一致しない、0円以下・円未満を含む等で按分できない場合は、従来どおり請求書合計の1明細にする。
     */
    static List<CanonicalSalesInvoice.Detail> buildDetails(Invoice invoice, List<com.ses.entity.InvoiceItem> items,
                                                           String accountItemCode, String taxCode) {
        String fallback = invoice.getRemarks() != null ? invoice.getRemarks() : "SES請求: " + invoice.getInvoiceNo();
        List<CanonicalSalesInvoice.Detail> single = List.of(CanonicalSalesInvoice.Detail.builder()
                .description(truncate(fallback))
                .amount(invoice.getTotal())
                .accountItemCode(accountItemCode)
                .taxCode(taxCode)
                .build());
        java.math.BigDecimal subtotal = invoice.getSubtotal();
        java.math.BigDecimal tax = invoice.getTax();
        java.math.BigDecimal total = invoice.getTotal();
        if (items == null || items.size() < 2 || subtotal == null || tax == null || total == null
                || subtotal.signum() <= 0 || tax.signum() < 0 || !isWholeYen(tax)
                || subtotal.add(tax).compareTo(total) != 0) {
            return single;
        }
        java.math.BigDecimal itemSum = java.math.BigDecimal.ZERO;
        for (com.ses.entity.InvoiceItem item : items) {
            if (item.getAmount() == null || item.getAmount().signum() <= 0 || !isWholeYen(item.getAmount())) {
                return single;
            }
            itemSum = itemSum.add(item.getAmount());
        }
        if (itemSum.compareTo(subtotal) != 0) {
            return single;
        }
        long taxYen = tax.longValueExact();
        long subtotalYen = subtotal.longValueExact();
        long[] vat = new long[items.size()];
        long allocated = 0;
        int largest = 0;
        for (int i = 0; i < items.size(); i++) {
            long amount = items.get(i).getAmount().longValueExact();
            vat[i] = java.math.BigInteger.valueOf(amount).multiply(java.math.BigInteger.valueOf(taxYen))
                    .divide(java.math.BigInteger.valueOf(subtotalYen)).longValueExact();
            allocated += vat[i];
            if (amount > items.get(largest).getAmount().longValueExact()) {
                largest = i;
            }
        }
        vat[largest] += taxYen - allocated;
        List<CanonicalSalesInvoice.Detail> details = new java.util.ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            com.ses.entity.InvoiceItem item = items.get(i);
            String description = item.getDescription() == null || item.getDescription().isBlank()
                    ? fallback : item.getDescription();
            details.add(CanonicalSalesInvoice.Detail.builder()
                    .description(truncate(description))
                    .amount(item.getAmount().add(java.math.BigDecimal.valueOf(vat[i])))
                    .vat(java.math.BigDecimal.valueOf(vat[i]))
                    .accountItemCode(accountItemCode)
                    .taxCode(taxCode)
                    .build());
        }
        return details;
    }

    private static boolean isWholeYen(java.math.BigDecimal value) {
        return value.stripTrailingZeros().scale() <= 0;
    }

    private static String truncate(String text) {
        return text.length() <= FREEE_DETAIL_DESCRIPTION_MAX ? text : text.substring(0, FREEE_DETAIL_DESCRIPTION_MAX);
    }

    /**
     * 返還請求書（invoice_type=RETURN）・負額請求書は freee へ売上として連携しない（#824）。
     * 負額の売上取引を作ると freee 側の売上・消費税が二重に減るため、元の取引の取消・修正は
     * freee 側の操作（取消ジョブ／手修正）に寄せる。送付（メール）自体は止めない。
     */
    static boolean isReturnOrNegative(Invoice invoice) {
        return invoice != null && ("RETURN".equals(invoice.getInvoiceType())
                || (invoice.getTotal() != null && invoice.getTotal().signum() < 0)
                || (invoice.getSubtotal() != null && invoice.getSubtotal().signum() < 0));
    }

    private static String customerCode(Invoice invoice) {
        return "CUST-" + invoice.getCustomerId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IntegrationJob triggerSalesSync(Long invoiceId, Long triggeredByUserId) {
        Invoice invoice = invoiceService.getById(invoiceId);
        if (invoice == null) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }

        // ステータス適格性ガード (送付済 / 入金済 / 一部入金 のみ許可) (P1-07)
        if (!SENDABLE_STATUSES.contains(invoice.getStatus())) {
            throw BusinessException.of(400, "error.accounting.invoiceNotSendable");
        }
        if (isReturnOrNegative(invoice)) {
            throw BusinessException.of(400, "error.accounting.returnInvoiceNotSyncable");
        }

        // freeeの管理番号（ref_number）は20文字以内。請求書番号をそのまま使うため送信前に拒否する
        if (invoice.getInvoiceNo() != null && invoice.getInvoiceNo().length() > FREEE_REF_NUMBER_MAX) {
            throw BusinessException.of(400, "error.accounting.refNumberTooLong");
        }

        // 月次締めチェック (締め済み月への更新拒否)
        if (invoice.getBillingMonth() != null) {
            monthlyClosingService.assertOpenForUpdate(invoice.getBillingMonth());
        }

        IntegrationConnection conn = resolveConnection(AccountingTenantContextHolder.requireTenantContext(), null, "freee", "accounting");

        // マッピング検証ガード (未登録・未検証は送信不可)
        for (String[] required : requiredMappings(invoice)) {
            mappingService.assertMappingVerified(conn.getId(), required[0], required[1]);
        }

        // NF09: ジョブの法人は請求書の法人。未設定・接続の法人と不一致ならジョブを作らない（Workerで無言失敗させない）
        Long legalEntityId = legalEntityResolver.require(conn, legalEntityResolver.ofInvoice(invoice));

        CanonicalSalesInvoice canonical = buildSyncCanonical(invoice, conn.getId());
        // 前の世代が外部へ送信した後に取消された場合は、作成前に同じ管理番号の取引がfreeeに無いことを確認させる
        // （今回の取引先・発生日に加えて、取消された世代の取引先・発生日も走査する）
        java.util.List<com.ses.dto.accounting.canonical.PriorDealScope> priorScopes =
                sendKeyResolver.priorDealScopes("INVOICE", invoice.getId(), "SALES_INVOICE_SYNC");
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
        // 取消後の再送信を可能にするため、キーは世代付き（世代0は従来形式）
        String idempotencyKey = sendKeyResolver.resolve("SALES_INVOICE:" + invoice.getId() + ":" + invoice.getInvoiceNo(),
                "INVOICE", invoice.getId(), "SALES_INVOICE_SYNC", "SALES_INVOICE_CANCEL", payloadHash);
        Long orgId = organizationResolver.resolveInvoiceOrganizationId(invoice);

        log.info("Enqueueing sales sync job for invoiceId={}, idempotencyKey={}, orgId={}", invoiceId, idempotencyKey, orgId);
        return jobService.createJob(
                conn.getId(), "SALES_INVOICE_SYNC", "INVOICE", invoice.getId(), idempotencyKey, payloadHash,
                payloadJson, conn.getTenantId(), legalEntityId, orgId);
    }

    @Override
    public AccountingSendPreviewDto<CanonicalSalesInvoice> previewSalesSync(Long invoiceId) {
        Invoice invoice = invoiceService.getById(invoiceId);
        if (invoice == null) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }
        // プレビューは参照のみ: 接続は作成しない（未作成ならマッピングはすべて未登録扱い）
        IntegrationConnection conn = connectionService.getConnection(AccountingTenantContextHolder.requireTenantContext(), null, "freee", "accounting");
        Long connectionId = conn != null ? conn.getId() : null;
        List<MappingCheck> checks = requiredMappings(invoice).stream()
                .map(required -> mappingService.inspect(connectionId, required[0], required[1]))
                .toList();
        // 送信ガードと同じ状態判定をプレビューでも行い、未送付等は理由付きで送信不可にする（#647）。
        List<String> blockers = new java.util.ArrayList<>();
        if (invoice.getStatus() == null || !SENDABLE_STATUSES.contains(invoice.getStatus())) {
            blockers.add("error.accounting.invoiceNotSendable");
        }
        if (isReturnOrNegative(invoice)) {
            blockers.add("error.accounting.returnInvoiceNotSyncable");
        }
        return AccountingSendPreviewDto.of("SALES", buildSyncCanonical(invoice, connectionId), checks,
                conn != null && "CONNECTED".equals(conn.getStatus()),
                legalEntityResolver.check(conn, legalEntityResolver.ofInvoice(invoice)), blockers);
    }

    /** 送信ジョブへ保存する標準DTO。照合済みマッピングの外部ID（取引先・勘定科目・税区分）を反映する。 */
    private CanonicalSalesInvoice buildSyncCanonical(Invoice invoice, Long connectionId) {
        Customer customer = customerService.getById(invoice.getCustomerId());
        String customerCode = customerCode(invoice);
        String customerName = customer != null ? customer.getCompanyName() : "顧客ID:" + invoice.getCustomerId();

        ExternalMapping partnerMapping = mappingService.getMapping(connectionId, "CUSTOMER_PARTNER", customerCode);
        ExternalMapping salesAccount = mappingService.getMapping(connectionId, "ACCOUNT_SALES", "SALES_DEFAULT");
        String[] taxKey = taxMapping(invoice);
        ExternalMapping taxMapping = mappingService.getMapping(connectionId, taxKey[0], taxKey[1]);
        List<com.ses.entity.InvoiceItem> items = invoiceItemMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.InvoiceItem>()
                        .eq(com.ses.entity.InvoiceItem::getInvoiceId, invoice.getId())
                        .orderByAsc(com.ses.entity.InvoiceItem::getId));

        java.time.LocalDate glIssueDate = glAutoPostingService == null
                ? null : glAutoPostingService.resolveFreeeSalesIssueDateIfEnabled(invoice);
        return CanonicalSalesInvoice.builder()
                .invoiceId(invoice.getId())
                .invoiceNo(invoice.getInvoiceNo())
                .customerId(invoice.getCustomerId())
                .customerCode(customerCode)
                .partnerExternalId(partnerMapping != null ? partnerMapping.getExternalId() : null)
                .customerName(customerName)
                .issueDate(glIssueDate != null ? glIssueDate : invoice.getIssuedDate())
                .dueDate(invoice.getDueDate())
                .subtotal(invoice.getSubtotal())
                .tax(invoice.getTax())
                .total(invoice.getTotal())
                .taxRate(invoice.getTaxRate())
                .remarks(invoice.getRemarks())
                .details(buildDetails(invoice, items,
                        salesAccount != null ? salesAccount.getExternalId() : null,
                        taxMapping != null ? taxMapping.getExternalId() : null))
                .build();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public IntegrationJob triggerSalesCancel(Long invoiceId, String cancelReason, Long triggeredByUserId) {
        Invoice invoice = invoiceService.getById(invoiceId);
        if (invoice == null) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }

        if (invoice.getBillingMonth() != null) {
            monthlyClosingService.assertOpenForUpdate(invoice.getBillingMonth());
        }

        IntegrationConnection conn = resolveConnection(AccountingTenantContextHolder.requireTenantContext(), null, "freee", "accounting");
        IntegrationJob latestSync = jobService.getLatestJob("INVOICE", invoiceId, "SALES_INVOICE_SYNC");
        if (latestSync == null || !"SUCCEEDED".equals(latestSync.getStatus()) || latestSync.getExternalId() == null) {
            throw BusinessException.of(400, "error.accounting.syncedDealMissing");
        }

        // NF09: 取消は取引を作成したジョブと同じ法人で実行する（旧ジョブに法人が無ければ請求書の法人）
        Long legalEntityId = latestSync.getLegalEntityId() != null
                ? latestSync.getLegalEntityId()
                : legalEntityResolver.require(conn, legalEntityResolver.ofInvoice(invoice));

        // P1-11: 取消理由は機械可読コード (design §8.3) を保存・送信する。未知の入力は REASON_OTHER へ正規化
        String reason = normalizeCancelReason(cancelReason);
        String baseKey = "SALES_CANCEL:" + invoice.getId() + ":" + latestSync.getExternalId();
        String payload = "{\"invoiceId\":" + invoiceId + ",\"externalDealId\":\"" + latestSync.getExternalId() + "\",\"reason\":\"" + reason + "\"}";
        String payloadHash = calculateSha256(payload);
        // 取消済み・取消処理中の取引は理由付きで返す（既存ジョブを黙って返すと「登録しました」と誤表示になる）。
        // ただし取消ジョブ自体がCANCELLED（切り替え中にWorkerが送信停止で取消した場合等）は閉じた世代として
        // 次の世代キーで新しく登録する。同じキーのまま返すと、戻した後に取消を押しても旧ジョブが返るだけで
        // 実行されず（再試行もCANCELLEDは対象外で400）、再送信も「送信済み」409で詰まる（PR #1622 review 中1）。
        // 世代0は従来キー、以降は :gN（送信ジョブ・支払同期と同じ採番）。
        String idempotencyKey = baseKey;
        for (int generation = 0; generation < 1000; generation++) {
            idempotencyKey = generation == 0 ? baseKey : baseKey + ":g" + generation;
            IntegrationJob existingCancel = jobService.getByIdempotencyKey(idempotencyKey);
            if (existingCancel == null) {
                break;
            }
            String status = existingCancel.getStatus() == null ? "" : existingCancel.getStatus();
            if ("CANCELLED".equals(status)) {
                continue;
            }
            if ("SUCCEEDED".equals(status)) {
                throw BusinessException.of(409, "error.accounting.alreadyCancelled");
            }
            if ("FAILED".equals(status)) {
                // 取消ジョブ自体は取消せない。失敗した取消ジョブを再試行するよう案内する（送信ジョブ向けの案内は出さない）
                throw BusinessException.of(409, "error.accounting.cancelRetryRequired");
            }
            if (!payloadHash.equals(existingCancel.getPayloadHash())) {
                throw BusinessException.of(409, "error.accounting.jobInProgress");
            }
            break; // 処理中で内容も同じ: 既存ジョブへ統合される（createJobの冪等性）
        }
        Long orgId = organizationResolver.resolveInvoiceOrganizationId(invoice);

        log.info("Enqueueing sales cancel job for invoiceId={}, externalDealId={}, orgId={}", invoiceId, latestSync.getExternalId(), orgId);
        return jobService.createJob(
                conn.getId(), "SALES_INVOICE_CANCEL", "INVOICE", invoice.getId(), idempotencyKey, payloadHash,
                payload, conn.getTenantId(), legalEntityId, orgId);
    }

    private final SalesInvoiceTransactionCoordinator transactionCoordinator;

    @Override
    public void processSalesInvoiceJob(Long jobId) {
        IntegrationJob job = jobService.claimJob(jobId);
        if (job == null) {
            return;
        }

        IntegrationConnection conn = connectionService.getById(job.getConnectionId());
        if (conn == null) {
            jobService.markFailed(jobId, "CONNECTION_NOT_FOUND", "外部連携接続情報が見つかりません");
            return;
        }

        // P1-07: Snapshot 必須・SHA-256 ハッシュ検証・業務テーブル再読込全廃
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
                CanonicalSalesInvoice canonical = objectMapper.readValue(job.getPayloadSnapshot(), CanonicalSalesInvoice.class);
                // 返還請求書・負額の売上取引は作らない（#824。trigger側ガードの迂回・旧ジョブ対策）。
                if ((canonical.getTotal() != null && canonical.getTotal().signum() < 0)
                        || (canonical.getSubtotal() != null && canonical.getSubtotal().signum() < 0)) {
                    jobService.markFailed(jobId, "RETURN_INVOICE_NOT_SYNCABLE",
                            "返還請求書（負額）はfreeeへ売上として連携できません");
                    return;
                }

                AccountingProvider provider = providerFactory.getProvider(conn);
                // 再試行（試行2回目以降）は前回の試行で作成済みの取引を確認してからPOSTする（再POSTで二重に作らない）
                CanonicalDealResult result = provider.upsertSalesInvoice(conn, canonical,
                        AccountingProvider.DealCreateGuard.of(canonical.getVerifyNoExistingDeal(), job.getAttemptCount()));

                // #1713: freeeが取引IDを返したら、コーディネーターのトランザクションより先に
                // 別トランザクションで保存する。AMOUNT_MISMATCH等の失敗や、反映時の例外で
                // ロールバックしても、freeeに残った取引IDがジョブに残る。
                if (result.getExternalId() != null && !result.getExternalId().isBlank()) {
                    jobService.recordProviderMetadata(jobId, result.getExternalId(),
                            result.getProviderRequestId(), null);
                }

                // P1-02: トランザクションコーディネーター (Spring プロキシ経由) で原子反映
                transactionCoordinator.handleSalesInvoiceResult(jobId, job, conn, result);

            } catch (com.ses.common.exception.TokenRefreshInProgressException e) {
                log.warn("Token refresh in progress during sales invoice job {}: rescheduling retry in 5s", jobId);
                jobService.markRetryable(jobId, "TOKEN_REFRESH_IN_PROGRESS", "他ノードでトークン更新中のため再試行待ち", 5);
            } catch (Exception e) {
                log.error("Error executing sales invoice job: error_code=JOB_EXECUTION_EXCEPTION, jobId={}, jobType=SALES_INVOICE_SYNC", jobId);
                jobService.markRetryable(jobId, "JOB_EXECUTION_EXCEPTION", "売上連携処理中にシステムエラーが発生しました", 60);
            }
        });
    }

    @Override
    public void handleSalesInvoiceResult(Long jobId, IntegrationJob job, IntegrationConnection conn, CanonicalDealResult result) {
        transactionCoordinator.handleSalesInvoiceResult(jobId, job, conn, result);
    }

    @Override
    public void processSalesCancelJob(Long jobId) {
        IntegrationJob job = jobService.claimJob(jobId);
        if (job == null) {
            return;
        }

        IntegrationConnection conn = connectionService.getById(job.getConnectionId());
        if (conn == null) {
            jobService.markFailed(jobId, "CONNECTION_NOT_FOUND", "外部連携接続情報が見つかりません");
            return;
        }

        // P1-07: 取消 Worker も Snapshot 必須・SHA-256 検証・最新sync job再検索全廃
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
                String externalDealId = node.has("externalDealId") && !node.get("externalDealId").isNull() ? node.get("externalDealId").asText() : null;
                String reason = node.has("reason") && !node.get("reason").isNull() ? node.get("reason").asText() : "REASON_CLIENT_CANCEL";

                if (externalDealId == null || externalDealId.isBlank()) {
                    jobService.markFailed(jobId, "DEAL_ID_MISSING_IN_SNAPSHOT", "Snapshotに対象の外部取引IDが含まれていません");
                    return;
                }
                // #1713: 取消対象のfreee取引IDは既知。取消に失敗してもジョブ詳細で辿れるよう先に保存する。
                jobService.recordProviderMetadata(jobId, externalDealId, null, null);

                AccountingProvider provider = providerFactory.getProvider(conn);
                CanonicalDealResult result = provider.cancelSalesInvoice(conn, externalDealId, reason);

                if (result.isSuccess()) {
                    jobService.markSucceeded(jobId, result.getExternalId(), result.getProviderRequestId(),
                            "freee取引取消完了: dealId=" + result.getExternalId());
                } else {
                    if (result.isRetryable()) {
                        jobService.markRetryable(jobId, result.getErrorCode(), result.getErrorMessageSafe(),
                                result.getRetryAfterSeconds());
                    } else {
                        jobService.markFailed(jobId, result.getErrorCode(), result.getErrorMessageSafe());
                    }
                }
            } catch (com.ses.common.exception.TokenRefreshInProgressException e) {
                log.warn("Token refresh in progress during sales cancel job {}: rescheduling retry in 5s", jobId);
                jobService.markRetryable(jobId, "TOKEN_REFRESH_IN_PROGRESS", "他ノードでトークン更新中のため再試行待ち", 5);
            } catch (Exception e) {
                log.error("Error executing sales cancel job: error_code=JOB_EXECUTION_EXCEPTION, jobId={}, jobType=SALES_INVOICE_CANCEL", jobId);
                jobService.markRetryable(jobId, "JOB_EXECUTION_EXCEPTION", "売上取引取消処理中にシステムエラーが発生しました", 60);
            }
        });
    }

    /** 入金消込の反映ジョブ種別（SESの入金消込 → freeeの口座明細で取引を消込）。 */
    static final String DEPOSIT_RECONCILE_JOB_TYPE = "DEPOSIT_RECONCILE_SYNC";

    /** 反映ジョブの取消理由: SESで消込が取り消された・消込先が変わった・取引が取消された（freeeへは反映されていない）。 */
    static final String DEPOSIT_RECONCILE_STALE = "DEPOSIT_RECONCILE_STALE";

    /** 反映ジョブの要対応: SESで消込を取り消したが、freeeに反映済み（または反映された可能性がある）。 */
    static final String DEPOSIT_RECONCILE_ACTION_REQUIRED = "DEPOSIT_RECONCILE_ACTION_REQUIRED";

    /** 反映ジョブの取消理由（画面に出す message key）。 */
    static final String DEPOSIT_RECONCILE_STALE_MESSAGE = "error.accounting.depositReconcileStale";

    /**
     * freeeが確定的に拒否した、またはfreeeへ送っていない失敗の理由コード。これらで終わった試行はfreeeに反映されていない。
     * それ以外（タイムアウト・5xx・401・システムエラー・試行上限など）は反映されたかを確定できない。
     */
    private static final Set<String> NOT_REFLECTED_ERROR_CODES = Set.of(
            "DEPOSIT_ALREADY_RECONCILED", "PLAN_LIMITATION", "VALIDATION_ERROR", "HTTP_CLIENT_ERROR",
            // 利用制限の待機・待機超過そのものはfreeeへ反映されていない。ただし以前に結果不明の
            // 試行があれば反映の可能性が残るため、ジョブイベントと合わせて判定する
            // （{@link #mayHaveReachedFreee(IntegrationJob, Integer)}）。
            "RATE_LIMITED", "RATE_LIMIT_SUSPECTED", "RATE_LIMIT_WAIT_EXCEEDED",
            "INVALID_SNAPSHOT", "TOKEN_REFRESH_IN_PROGRESS", "CONNECTION_NOT_FOUND", "LEGACY_SNAPSHOT_MISSING",
            "PAYLOAD_HASH_MISMATCH", "SCOPE_MISSING", "MAPPING_MISSING", "MAPPING_UNVERIFIED",
            DEPOSIT_RECONCILE_STALE);

    /** 手数料の差額取引の勘定科目マッピング（種別, 内部キー。#1709）。 */
    static final String[] BANK_FEE_ACCOUNT_MAPPING = {"ACCOUNT_BANK_FEE", "BANK_FEE_DEFAULT"};
    /** 手数料の差額取引の税区分マッピング（種別, 内部キー。#1709）。 */
    static final String[] BANK_FEE_TAX_MAPPING = {"TAX_BANK_FEE", "TAX_BANK_FEE"};

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NESTED, rollbackFor = Exception.class)
    public IntegrationJob enqueueDepositReconcile(Long depositId, String walletTxnId, Long invoiceId, Long paymentId,
                                                  java.math.BigDecimal amount) {
        return enqueueDepositReconcileInternal(depositId, walletTxnId, invoiceId, paymentId, amount,
                java.math.BigDecimal.ZERO);
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NESTED, rollbackFor = Exception.class)
    public IntegrationJob enqueueDepositReconcile(Long depositId, String walletTxnId, Long invoiceId, Long paymentId,
                                                  java.math.BigDecimal amount, java.math.BigDecimal fee) {
        return enqueueDepositReconcileInternal(depositId, walletTxnId, invoiceId, paymentId, amount, fee);
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NESTED, rollbackFor = Exception.class)
    public int enqueueDepositReconcilesForInvoice(Long invoiceId) {
        if (invoiceId == null) {
            return 0;
        }
        List<com.ses.entity.BankDeposit> deposits = bankDepositMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.BankDeposit>()
                        .eq(com.ses.entity.BankDeposit::getMatchedInvoiceId, invoiceId)
                        .eq(com.ses.entity.BankDeposit::getStatus, "消込済")
                        .orderByAsc(com.ses.entity.BankDeposit::getId));
        int queued = 0;
        for (com.ses.entity.BankDeposit deposit : deposits) {
            // 手数料は入金明細ではなく入金記録（payment）から取る（#1709）。
            // 先に手数料つきで消し込んでから請求書を送った場合も、同じ手数料で反映する。
            java.math.BigDecimal fee = java.math.BigDecimal.ZERO;
            if (invoicePaymentMapper != null && deposit.getMatchedPaymentId() != null) {
                com.ses.entity.InvoicePayment payment =
                        invoicePaymentMapper.selectById(deposit.getMatchedPaymentId());
                if (payment != null && payment.getFee() != null) {
                    fee = payment.getFee();
                }
            }
            if (enqueueDepositReconcileInternal(deposit.getId(), deposit.getFreeeDepositId(), invoiceId,
                    deposit.getMatchedPaymentId(), deposit.getAmount(), fee) != null) {
                queued++;
            }
        }
        if (queued > 0) {
            log.info("請求書のfreee送信後に、消込済みの入金明細の反映ジョブを登録しました: invoiceId={} 件数={}", invoiceId, queued);
        }
        return queued;
    }

    private IntegrationJob enqueueDepositReconcileInternal(Long depositId, String walletTxnId, Long invoiceId,
                                                           Long paymentId, java.math.BigDecimal amount,
                                                           java.math.BigDecimal fee) {
        java.math.BigDecimal feeAmount = fee == null ? java.math.BigDecimal.ZERO : fee;
        if (depositId == null || invoiceId == null || paymentId == null || walletTxnId == null
                || !walletTxnId.matches("\\d{1,19}") || amount == null || amount.signum() <= 0
                || feeAmount.signum() < 0 || feeAmount.stripTrailingZeros().scale() > 0) {
            return null;
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // 入金明細はfreeeの会計接続から取り込んだもの。接続が無ければ反映先も無い（ここで接続は作らない）
        IntegrationConnection conn = connectionService.getConnection(tenantId, null, "freee", "accounting");
        if (conn == null) {
            log.info("会計接続が無いため、freeeへの入金消込の反映を行いません: depositId={}", depositId);
            return null;
        }
        // 反映先はこの請求書をfreeeへ送信した取引。未送信・取消済みなら反映しない（送信が成功した時点で登録し直す）
        IntegrationJob latestSync = jobService.getLatestJob("INVOICE", invoiceId, "SALES_INVOICE_SYNC");
        if (latestSync == null || !"SUCCEEDED".equals(latestSync.getStatus())
                || latestSync.getExternalId() == null || latestSync.getExternalId().isBlank()) {
            log.info("請求書がfreeeへ未送信のため、freeeへの入金消込の反映を行いません: depositId={} invoiceId={}",
                    depositId, invoiceId);
            return null;
        }
        // 送信した接続と今の会計接続が違えば、その取引は今の事業所に無い（別の事業所へ書き込まない）
        if (latestSync.getConnectionId() != null && !latestSync.getConnectionId().equals(conn.getId())) {
            log.info("請求書を送信した接続が今の会計接続と異なるため、入金消込の反映を行いません: depositId={} invoiceId={}",
                    depositId, invoiceId);
            return null;
        }
        String dealId = latestSync.getExternalId();
        if (isDealCancelledOrCancelling(invoiceId, dealId)) {
            log.info("freeeの取引が取消済み・取消中のため、入金消込の反映を行いません: depositId={} invoiceId={} dealId={}",
                    depositId, invoiceId, dealId);
            return null;
        }
        // NF09: 取引を作成したジョブの法人。旧ジョブに法人が無ければ請求書の法人（決められなければ登録しない）
        Long legalEntityId = latestSync.getLegalEntityId();
        if (legalEntityId == null) {
            AccountingJobLegalEntityResolver.LegalEntityCheck check =
                    legalEntityResolver.check(conn, legalEntityResolver.ofInvoice(invoiceService.getById(invoiceId)));
            if (!check.ok()) {
                log.warn("請求書の法人を決められないため、入金消込の反映ジョブを登録しません（SESの消込は確定）: depositId={} invoiceId={} status={}",
                        depositId, invoiceId, check.status());
                return null;
            }
            legalEntityId = check.legalEntityId();
        }

        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("depositId", depositId);
        payload.put("walletTxnId", walletTxnId);
        payload.put("invoiceId", invoiceId);
        payload.put("paymentId", paymentId);
        payload.put("externalDealId", dealId);
        payload.put("amount", amount);
        payload.put("fee", feeAmount);
        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("入金消込の反映内容をシリアライズできません", e);
        }
        String payloadHash = calculateSha256(payloadJson);
        // キーはSESの入金行ごと: 入金を削除して同じ請求書へ消込し直すと別のジョブになる（以前は入金明細×取引で固定され、
        // 2回目の消込が「同じキーで別内容」の409になってSESの消込ごと巻き戻っていた）
        String baseKey = depositReconcileKey(depositId, paymentId, dealId);
        // 既存ジョブがCANCELLED（切り替え中の送信停止・消込取消で止まった場合等）は閉じた世代として
        // 次の世代キーで登録し直す。同じキーのまま返すと、戻した後に消込し直しても旧ジョブが返るだけで
        // freeeへ反映されない（売上取消ジョブと同じ型。PR #1622 review 中1の横掃）。
        String idempotencyKey = baseKey;
        for (int generation = 0; generation < 1000; generation++) {
            idempotencyKey = generation == 0 ? baseKey : baseKey + ":g" + generation;
            IntegrationJob existing = jobService.getByIdempotencyKey(idempotencyKey);
            if (existing == null) {
                break;
            }
            if ("CANCELLED".equals(existing.getStatus())) {
                continue;
            }
            if (existing.getPayloadHash() != null && !existing.getPayloadHash().equals(payloadHash)) {
                log.warn("同じ入金の反映ジョブが別の内容で登録済みのため、新たに登録しません（SESの消込は確定）: depositId={} jobId={} error_code=DEPOSIT_RECONCILE_CONFLICT",
                        depositId, existing.getId());
                return null;
            }
            return existing;
        }
        log.info("freeeへの入金消込の反映ジョブを登録します: depositId={} invoiceId={} dealId={}", depositId, invoiceId, dealId);
        return jobService.createJob(conn.getId(), DEPOSIT_RECONCILE_JOB_TYPE, "BANK_DEPOSIT", depositId, idempotencyKey,
                payloadHash, payloadJson, conn.getTenantId(), legalEntityId, latestSync.getOrganizationId());
    }

    /** 入金消込の反映ジョブの冪等キー（入金明細・SESの入金行・freee取引の組）。 */
    static String depositReconcileKey(Long depositId, Long paymentId, String dealId) {
        return "DEPOSIT_RECONCILE:" + depositId + ":" + paymentId + ":" + dealId;
    }

    /**
     * この取引の取消（手動の取消・通信中取消の補償取消）が成功している、または処理中・失敗で残っているか。
     * 取消が終わる前の取引へ消込を反映すると、取消（取引の削除）とfreee上で食い違うため反映しない。
     */
    private boolean isDealCancelledOrCancelling(Long invoiceId, String dealId) {
        // 世代キー（:gN）で登録し直された取消ジョブも漏らさないよう、基礎キーだけでなく
        // この請求書の取消ジョブ全体を走査し、スナップショットの取引IDで照合する。
        // スナップショットを読めない旧ジョブは冪等キーで取引を特定し、特定できなければ安全側で対象とみなす。
        List<IntegrationJob> cancels = jobService.list(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<IntegrationJob>()
                        .eq(IntegrationJob::getJobType, "SALES_INVOICE_CANCEL")
                        .eq(IntegrationJob::getTargetType, "INVOICE")
                        .eq(IntegrationJob::getTargetId, invoiceId)
                        .orderByAsc(IntegrationJob::getId));
        for (IntegrationJob cancel : cancels == null ? List.<IntegrationJob>of() : cancels) {
            if ("CANCELLED".equals(cancel.getStatus())) {
                continue;
            }
            String snapshotDealId = cancelSnapshotDealId(cancel);
            if (snapshotDealId != null) {
                if (snapshotDealId.equals(dealId)) {
                    return true;
                }
                continue;
            }
            // スナップショットが無い旧ジョブは冪等キー（基礎キー・世代キー）で取引を特定する。
            // どちらでも特定できないものは安全側で対象とみなす（反映しない）。
            String key = cancel.getIdempotencyKey();
            if (key == null || isCancelKeyForDeal(key, "SALES_CANCEL:" + invoiceId + ":" + dealId)
                    || isCancelKeyForDeal(key, "COMPENSATE_CANCEL:" + invoiceId + ":" + dealId)) {
                return true;
            }
        }
        return false;
    }

    /** 取消ジョブの冪等キーがこの取引の基礎キーまたは世代キー（:gN）か。取引IDの前方一致で誤認しない。 */
    private static boolean isCancelKeyForDeal(String key, String baseKey) {
        return key.equals(baseKey) || key.startsWith(baseKey + ":g");
    }

    /** 取消ジョブのスナップショット（externalDealId）の取引ID。読めなければ null。 */
    private String cancelSnapshotDealId(IntegrationJob cancel) {
        if (cancel.getPayloadSnapshot() == null || cancel.getPayloadSnapshot().isBlank()) {
            return null;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode node =
                    objectMapper.readTree(cancel.getPayloadSnapshot()).get("externalDealId");
            return node == null || node.isNull() || node.asText().isBlank() ? null : node.asText();
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NESTED, rollbackFor = Exception.class)
    public String releaseDepositReconcile(Long depositId, Long paymentId) {
        if (depositId == null) {
            return null;
        }
        List<IntegrationJob> jobs = jobService.list(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<IntegrationJob>()
                        .eq(IntegrationJob::getJobType, DEPOSIT_RECONCILE_JOB_TYPE)
                        .eq(IntegrationJob::getTargetType, "BANK_DEPOSIT")
                        .eq(IntegrationJob::getTargetId, depositId)
                        .orderByAsc(IntegrationJob::getId));
        boolean reflected = false;
        boolean uncertain = false;
        for (IntegrationJob job : jobs) {
            String status = job.getStatus();
            if ("SUCCEEDED".equals(status)) {
                // freeeでは消込済み。SESから取り消す手段は無いため、要対応の印を付けて画面で手動の取消を案内する
                // （前の入金行で既に印を付けたジョブは数えない）
                if (!DEPOSIT_RECONCILE_ACTION_REQUIRED.equals(job.getErrorCode()) && snapshotPaymentMatches(job, paymentId)) {
                    jobService.markActionRequired(job.getId(), DEPOSIT_RECONCILE_ACTION_REQUIRED, RELEASE_WARNING_REFLECTED);
                    reflected = true;
                }
            } else if ("PENDING".equals(status) || "RETRYABLE".equals(status) || "FAILED".equals(status)) {
                // まだfreeeで消込されていないジョブは取消す。以前の試行が結果不明（タイムアウト等）なら反映された可能性を残す
                boolean mayHaveReached = mayHaveReachedFreee(job, job.getAttemptCount());
                boolean cancelled = jobService.cancelBySystem(job,
                        mayHaveReached ? DEPOSIT_RECONCILE_ACTION_REQUIRED : DEPOSIT_RECONCILE_STALE,
                        mayHaveReached ? RELEASE_WARNING_UNCERTAIN : DEPOSIT_RECONCILE_STALE_MESSAGE);
                if (!cancelled) {
                    // 取消の直前にWorkerが実行を始めた等。反映されたかは実行結果まで分からない
                    jobService.recordJobEvent(job.getId(), "ACTION_REQUIRED", RELEASE_WARNING_UNCERTAIN, null);
                    uncertain = true;
                } else if (mayHaveReached) {
                    uncertain = true;
                }
            } else if ("RUNNING".equals(status)) {
                // freeeへ送信中。成功した場合はWorkerが送信後に消込の状態を確かめて要対応の印を付ける
                jobService.recordJobEvent(job.getId(), "ACTION_REQUIRED", RELEASE_WARNING_UNCERTAIN, null);
                uncertain = true;
            }
        }
        if (reflected || uncertain) {
            log.warn("SESで入金消込を取り消しましたが、freeeに消込が残っている可能性があります（要対応）: depositId={} reflected={} error_code={}",
                    depositId, reflected, DEPOSIT_RECONCILE_ACTION_REQUIRED);
        }
        return reflected ? RELEASE_WARNING_REFLECTED : uncertain ? RELEASE_WARNING_UNCERTAIN : null;
    }

    /**
     * 以前の試行がfreeeに反映された可能性があるか。一度も送っていなければ無い。送った後でも、確定的な拒否
     * （{@link #NOT_REFLECTED_ERROR_CODES}）で終わっていれば無い。それ以外（結果不明）は可能性ありとする。
     */
    static boolean mayHaveReachedFreee(Integer priorAttempts, String lastErrorCode) {
        if (priorAttempts == null || priorAttempts <= 0) {
            return false;
        }
        return lastErrorCode == null || !NOT_REFLECTED_ERROR_CODES.contains(lastErrorCode);
    }

    /**
     * 以前の試行がfreeeに反映された可能性があるか（履歴込み）。
     * 最後のエラーコードが利用制限の待機・待機超過でも、以前に結果不明の試行
     * （{@code RESULT_UNKNOWN} イベント）があれば可能性を残す。待機だけ・確定的な拒否だけの
     * ジョブは要対応に誤って印付けない。履歴が読めない場合は、待機コードでも試行回数が
     * 残っていれば安全側で可能性ありとする。
     */
    private boolean mayHaveReachedFreee(IntegrationJob job, Integer priorAttempts) {
        if (mayHaveReachedFreee(priorAttempts, job.getErrorCode())) {
            return true;
        }
        if (job.getId() == null || jobService == null) {
            return false;
        }
        List<com.ses.entity.IntegrationJobEvent> events = jobService.listEvents(job.getId());
        if (events != null && events.stream().anyMatch(e ->
                com.ses.service.integration.IntegrationJobService.RESULT_UNKNOWN_EVENT.equals(e.getToStatus()))) {
            return true;
        }
        boolean waitCode = "RATE_LIMITED".equals(job.getErrorCode())
                || "RATE_LIMIT_SUSPECTED".equals(job.getErrorCode())
                || "RATE_LIMIT_WAIT_EXCEEDED".equals(job.getErrorCode());
        return waitCode && priorAttempts != null && priorAttempts > 0
                && (events == null || events.isEmpty());
    }

    /** 反映ジョブのスナップショットの入金行がこの入金行か（読めなければ安全側で同じとみなす）。 */
    private boolean snapshotPaymentMatches(IntegrationJob job, Long paymentId) {
        if (paymentId == null || job.getPayloadSnapshot() == null || job.getPayloadSnapshot().isBlank()) {
            return true;
        }
        try {
            Long snapshotPaymentId = longOrNull(objectMapper.readTree(job.getPayloadSnapshot()), "paymentId");
            return snapshotPaymentId == null || snapshotPaymentId.equals(paymentId);
        } catch (Exception e) {
            return true;
        }
    }

    private static Long longOrNull(com.fasterxml.jackson.databind.JsonNode node, String field) {
        com.fasterxml.jackson.databind.JsonNode value = node == null ? null : node.get(field);
        return value != null && !value.isNull() && value.canConvertToLong() ? value.asLong() : null;
    }

    /**
     * 手数料の差額取引の科目・税区分マッピング（外部IDの組）を解決する（#1709）。
     * どちらかが未登録・未検証・数値でない場合は null（推測で送らない）。
     */
    private String[] resolveBankFeeMapping(Long connectionId) {
        if (mappingService == null || connectionId == null) {
            return null;
        }
        MappingCheck account = mappingService.inspect(connectionId,
                BANK_FEE_ACCOUNT_MAPPING[0], BANK_FEE_ACCOUNT_MAPPING[1]);
        MappingCheck tax = mappingService.inspect(connectionId,
                BANK_FEE_TAX_MAPPING[0], BANK_FEE_TAX_MAPPING[1]);
        if (!account.ok() || !tax.ok()
                || account.externalId() == null || !account.externalId().matches("\\d{1,19}")
                || tax.externalId() == null || !tax.externalId().matches("\\d{1,19}")) {
            return null;
        }
        return new String[]{account.externalId(), tax.externalId()};
    }

    /** 手数料マッピングのどちらかが未登録か（未検証・不正な外部IDと区別してエラーコードを分ける）。 */
    private boolean bankFeeMappingMissing(Long connectionId) {
        if (mappingService == null || connectionId == null) {
            return true;
        }
        return "MISSING".equals(mappingService.inspect(connectionId,
                        BANK_FEE_ACCOUNT_MAPPING[0], BANK_FEE_ACCOUNT_MAPPING[1]).status())
                || "MISSING".equals(mappingService.inspect(connectionId,
                        BANK_FEE_TAX_MAPPING[0], BANK_FEE_TAX_MAPPING[1]).status());
    }

    /**
     * 入金明細がまだこのジョブの請求書・入金行・口座明細で消込済みか。行ロック付きで読むため、同じ行を更新している
     * SESの消込取消（入金の削除）があれば、その確定を待ってから判定する。
     */
    private boolean depositStillReconciled(Long depositId, Long invoiceId, Long paymentId, String walletTxnId) {
        if (depositId == null || invoiceId == null || paymentId == null) {
            return false;
        }
        com.ses.entity.BankDeposit deposit = bankDepositMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<com.ses.entity.BankDeposit>()
                        .eq("id", depositId).last("FOR UPDATE"));
        return deposit != null
                && "消込済".equals(deposit.getStatus())
                && invoiceId.equals(deposit.getMatchedInvoiceId())
                && paymentId.equals(deposit.getMatchedPaymentId())
                && (deposit.getFreeeDepositId() == null || deposit.getFreeeDepositId().equals(walletTxnId));
    }

    @Override
    public void processDepositReconcileJob(Long jobId) {
        IntegrationJob job = jobService.claimJob(jobId);
        if (job == null) {
            return;
        }
        IntegrationConnection conn = connectionService.getById(job.getConnectionId());
        if (conn == null) {
            jobService.markFailed(jobId, "CONNECTION_NOT_FOUND", "外部連携接続情報が見つかりません");
            return;
        }
        if (job.getPayloadSnapshot() == null || job.getPayloadSnapshot().isBlank()) {
            jobService.markFailed(jobId, "LEGACY_SNAPSHOT_MISSING", "Snapshotが存在しないジョブは実行できません");
            return;
        }
        if (job.getPayloadHash() != null && !job.getPayloadHash().equals(calculateSha256(job.getPayloadSnapshot()))) {
            jobService.markFailed(jobId, "PAYLOAD_HASH_MISMATCH", "SnapshotのSHA-256ハッシュが一致しません");
            return;
        }

        AccountingTenantContextHolder.runWithTenant(job.getTenantId(), timezoneResolver.resolve(job.getTenantId()), () -> {
            try {
                com.fasterxml.jackson.databind.JsonNode node = objectMapper.readTree(job.getPayloadSnapshot());
                String walletTxnId = node.path("walletTxnId").asText(null);
                String dealId = node.path("externalDealId").asText(null);
                java.math.BigDecimal amount = node.hasNonNull("amount") ? node.get("amount").decimalValue() : null;
                // 手数料の項目が無い古いジョブは0円として扱う（#1709）
                java.math.BigDecimal fee = node.hasNonNull("fee") ? node.get("fee").decimalValue()
                        : java.math.BigDecimal.ZERO;
                if (walletTxnId == null || dealId == null || amount == null) {
                    jobService.markFailed(jobId, "INVALID_SNAPSHOT", "Snapshotに口座明細ID・取引ID・金額が含まれていません");
                    return;
                }
                // #1713: 消込対象のfreee取引IDは既知。反映に失敗してもジョブ詳細で辿れるよう先に保存する。
                jobService.recordProviderMetadata(jobId, dealId, null, null);
                Long depositId = longOrNull(node, "depositId");
                Long invoiceId = longOrNull(node, "invoiceId");
                Long paymentId = longOrNull(node, "paymentId");
                // 送る直前に、SESの消込がまだこのジョブの内容のままかを確かめる。取消・消込し直し・取引の取消の後に
                // 残った古いジョブ（再試行待ち・権限を直して手動再試行したFAILED等）をfreeeへ書き込まない
                if (!depositStillReconciled(depositId, invoiceId, paymentId, walletTxnId)
                        || isDealCancelledOrCancelling(invoiceId, dealId)) {
                    cancelStaleDepositReconcileJob(job);
                    return;
                }
                // 手数料がある場合は差額取引の科目・税区分マッピングが必須（#1709）。
                // 未設定・未検証のまま推測で送らず、設定を促すエラーで失敗させる
                // （設定後に手動再試行すれば送れる）。
                String feeAccountItemId = null;
                String feeTaxCode = null;
                if (fee.signum() > 0) {
                    String[] resolved = resolveBankFeeMapping(conn.getId());
                    if (resolved == null) {
                        boolean missing = bankFeeMappingMissing(conn.getId());
                        log.warn("手数料の科目・税区分マッピングが未設定・未検証のため、freeeへの入金消込の反映を行いません: jobId={} error_code={}",
                                jobId, missing ? "MAPPING_MISSING" : "MAPPING_UNVERIFIED");
                        jobService.markFailed(jobId, missing ? "MAPPING_MISSING" : "MAPPING_UNVERIFIED",
                                "error.accounting.bankFeeMappingRequired");
                        return;
                    }
                    feeAccountItemId = resolved[0];
                    feeTaxCode = resolved[1];
                }
                AccountingProvider provider = providerFactory.getProvider(conn);
                CanonicalDealResult result = provider.reconcileDeposit(conn, walletTxnId, dealId, amount, fee,
                        feeAccountItemId, feeTaxCode);
                if (result.isSuccess()) {
                    jobService.markSucceeded(jobId, dealId, result.getProviderRequestId(),
                            "freeeの口座明細で取引を消込: dealId=" + dealId
                                    + (result.getAdjustmentDealId() != null
                                            ? " adjustmentDealId=" + result.getAdjustmentDealId() : ""));
                    if (result.getAdjustmentDealId() != null) {
                        // 差額取引のIDを保存する（月次照合でEXTERNAL_ONLYに出さない。#1709）
                        jobService.update(new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<IntegrationJob>()
                                .eq("id", jobId)
                                .set("adjustment_external_id", result.getAdjustmentDealId()));
                    }
                    // freeeへ送っている間にSESで消込が取り消されていたら、freee側の消込だけが残る。要対応の印を付ける
                    if (!depositStillReconciled(depositId, invoiceId, paymentId, walletTxnId)) {
                        log.warn("freeeへの消込の反映中にSESで消込が取り消されました（要対応）: jobId={} depositId={} error_code={}",
                                jobId, depositId, DEPOSIT_RECONCILE_ACTION_REQUIRED);
                        jobService.markActionRequired(jobId, DEPOSIT_RECONCILE_ACTION_REQUIRED, RELEASE_WARNING_REFLECTED);
                    }
                } else if (result.isRetryable()) {
                    jobService.markRetryable(jobId, result.getErrorCode(), result.getErrorMessageSafe(),
                            result.getRetryAfterSeconds());
                } else {
                    jobService.markFailed(jobId, result.getErrorCode(), result.getErrorMessageSafe());
                }
            } catch (com.ses.common.exception.TokenRefreshInProgressException e) {
                log.warn("他ノードでトークン更新中のため、入金消込の反映ジョブを5秒後に再試行します: jobId={} error_code=TOKEN_REFRESH_IN_PROGRESS", jobId);
                jobService.markRetryable(jobId, "TOKEN_REFRESH_IN_PROGRESS", "他ノードでトークン更新中のため再試行待ち", 5);
            } catch (Exception e) {
                log.error("入金消込の反映ジョブの実行中にエラーが発生しました: error_code=JOB_EXECUTION_EXCEPTION jobId={} jobType={}",
                        jobId, DEPOSIT_RECONCILE_JOB_TYPE);
                jobService.markRetryable(jobId, "JOB_EXECUTION_EXCEPTION", "入金消込の反映中にシステムエラーが発生しました", 60);
            }
        });
    }

    /**
     * SESの消込と内容が合わなくなった反映ジョブを、freeeへ送らずに取消す。以前の試行が結果不明なら
     * （freeeに反映された可能性があるため）要対応の理由で取消す。
     */
    private void cancelStaleDepositReconcileJob(IntegrationJob claimed) {
        int priorAttempts = claimed.getAttemptCount() == null ? 0 : claimed.getAttemptCount() - 1;
        boolean mayHaveReached = mayHaveReachedFreee(claimed, priorAttempts);
        log.warn("SESの入金消込がジョブの内容と異なるため、freeeへ反映せずに取消します: jobId={} error_code={}",
                claimed.getId(), mayHaveReached ? DEPOSIT_RECONCILE_ACTION_REQUIRED : DEPOSIT_RECONCILE_STALE);
        jobService.cancelBySystem(claimed,
                mayHaveReached ? DEPOSIT_RECONCILE_ACTION_REQUIRED : DEPOSIT_RECONCILE_STALE,
                mayHaveReached ? RELEASE_WARNING_UNCERTAIN : DEPOSIT_RECONCILE_STALE_MESSAGE);
    }

    @Override
    public CanonicalSalesInvoice buildCanonicalInvoice(Long invoiceId) {
        Invoice invoice = invoiceService.getById(invoiceId);
        if (invoice == null) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }
        Customer customer = customerService.getById(invoice.getCustomerId());
        String customerCode = "CUST-" + invoice.getCustomerId();
        String customerName = customer != null ? customer.getCompanyName() : "顧客ID:" + invoice.getCustomerId();

        java.time.LocalDate glIssueDate = glAutoPostingService == null
                ? null : glAutoPostingService.resolveFreeeSalesIssueDateIfEnabled(invoice);
        return CanonicalSalesInvoice.builder()
                .invoiceId(invoice.getId())
                .invoiceNo(invoice.getInvoiceNo())
                .customerId(invoice.getCustomerId())
                .customerCode(customerCode)
                .customerName(customerName)
                .issueDate(glIssueDate != null ? glIssueDate : invoice.getIssuedDate())
                .dueDate(invoice.getDueDate())
                .subtotal(invoice.getSubtotal())
                .tax(invoice.getTax())
                .total(invoice.getTotal())
                .taxRate(invoice.getTaxRate())
                .remarks(invoice.getRemarks())
                .details(List.of(CanonicalSalesInvoice.Detail.builder()
                        .description(invoice.getRemarks() != null ? invoice.getRemarks() : "SES請求: " + invoice.getInvoiceNo())
                        .amount(invoice.getTotal())
                        .build()))
                .build();
    }

    private IntegrationConnection resolveConnection(String tenantId, Long legalEntityId, String provider, String product) {
        return connectionService.getOrCreateConnection(tenantId, legalEntityId, provider, product);
    }

    /** 取消理由の機械可読コードへの正規化 (design §8.3)。5コードの完全 allow-list、それ以外は REASON_OTHER。 */
    static String normalizeCancelReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "REASON_CLIENT_CANCEL";
        }
        String trimmed = reason.trim();
        java.util.Set<String> allowed = java.util.Set.of(
                "REASON_CLIENT_CANCEL", "REASON_AMOUNT_CORRECTION", "REASON_DUPLICATE", "REASON_DISPUTE", "REASON_OTHER");
        return allowed.contains(trimmed) ? trimmed : "REASON_OTHER";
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
