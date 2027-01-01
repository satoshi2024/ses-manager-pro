package com.ses.service.accounting.provider;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.accounting.IntegrationTokensDto;
import com.ses.dto.accounting.canonical.*;
import com.ses.entity.IntegrationConnection;
import com.ses.service.accounting.AccountingProvider;
import com.ses.service.integration.IntegrationConnectionService;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Pattern;

/**
 * freee 会計 API アダプター (design §2, §6.3, platform-invariants §7)。
 * <p>
 * - Official API Schema DTO を分離し、内部業務モデルへの漏洩を防ぐ。
 * - 200/400/401/403/429/500/Timeout を厳密に分類。
 * - 401 受信時はトークン強制リフレッシュ後に最大1回リプレイ (P1-03)。
 * - タイムアウト時の未知結果照合 (ref_number による重複防止) を実装 (P1-03)。
 * - エラー本文の PII / 秘密情報サニタイズを徹底 (P1-10)。
 * - 外部マスタ (取引先/勘定科目/税区分/部門) の存在照合 (P1-05)。
 * </p>
 */
@Slf4j
@Component("freeeAccountingProvider")
@RequiredArgsConstructor
public class FreeeAccountingProvider implements AccountingProvider {

    private static final Pattern PII_REDACT_PATTERN = Pattern.compile(
            "(?i)(bearer\\s+[a-zA-Z0-9_\\-\\.~]+|[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}|\\b\\d{2,4}-\\d{2,4}-\\d{4}\\b)");

    private final RestTemplate restTemplate;
    private final IntegrationConnectionService connectionService;
    private final ObjectMapper objectMapper;

    @Value("${freee.api.base-url:https://api.freee.co.jp}")
    private String apiBaseUrl;

    /** payroll と同じキー。dummy 既定は禁止（prod は PostConstruct で fail-closed）。 */
    @Value("${freee.client-id:}")
    private String clientId;

    @Value("${freee.client-secret:}")
    private String clientSecret;

    @Value("${freee.oauth-base-url:https://accounts.secure.freee.co.jp/public_api}")
    private String oauthBaseUrl;

    @Value("${spring.profiles.active:}")
    private String activeProfiles;

    /**
     * freee連携を使うか（{@code freee.enabled}。{@code FreeeIntegrationServiceImpl} と同じ値、prodの既定はfalse。FINAL-FIX）。
     * falseの間は、prodでもclient設定を起動時に要求せず、tokenの更新でfreeeへclient設定を送らない（認可の開始・code交換は
     * {@code FreeeIntegrationServiceImpl} が止める）。接続行と有効なaccess tokenが残っていても、送信・取得・接続テストを
     * 含む全てのfreee通信を止める（#1183。緊急停止がtoken期限まで効かない事故の防止）。
     * 初期値trueは、Springの外でnewした場合に従来の挙動を保つため。
     */
    @Value("${freee.enabled:true}")
    private boolean freeeEnabled = true;

    /** 有効profileの判定（{@code @ActiveProfiles("prod")} の試験でもprodの検査を走らせる）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.core.env.Environment environment;

    @jakarta.annotation.PostConstruct
    void rejectDummyOrMissingCredentialsInProd() {
        boolean prod = (activeProfiles != null
                && java.util.Arrays.stream(activeProfiles.split(","))
                .map(String::trim)
                .anyMatch("prod"::equalsIgnoreCase))
                || (environment != null
                && environment.acceptsProfiles(org.springframework.core.env.Profiles.of("prod")));
        if (!prod) {
            return;
        }
        if (!freeeEnabled) {
            log.info("freee連携は無効です（freee.enabled=false）。freee会計のclient設定の起動時検査を行いません");
            return;
        }
        if (clientId == null || clientId.isBlank() || "dummy-client-id".equals(clientId)
                || clientSecret == null || clientSecret.isBlank() || "dummy-client-secret".equals(clientSecret)) {
            throw new IllegalStateException(
                    "Fail-fast: freee.enabled=true requires freee.client-id / freee.client-secret (FREEE_CLIENT_ID/SECRET) in prod; dummy defaults are forbidden");
        }
    }

    private String tokenUrl() {
        String base = oauthBaseUrl == null ? "" : oauthBaseUrl.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/token";
    }

    /**
     * 呼出し側の接続オブジェクトは古いスナップショットになり得るため、常にDBの正本を再読込する。
     * freeeのcompany_idが欠落・不正な接続では、誤法人へのHTTP呼出しを防ぐため直ちに拒否する。
     */
    private IntegrationConnection requireAuthoritativeConnection(IntegrationConnection supplied) {
        requireFreeeEnabled();
        if (supplied == null || supplied.getId() == null) {
            throw new IllegalStateException("freee接続情報が存在しません");
        }
        IntegrationConnection authoritative = connectionService.getById(supplied.getId());
        Long companyId = authoritative == null ? null : authoritative.getExternalCompanyId();
        if (authoritative == null || companyId == null || companyId <= 0) {
            throw new IllegalStateException("freee外部事業所IDが未設定または不正です (connectionId="
                    + supplied.getId() + ")");
        }
        return authoritative;
    }

    /**
     * #1183: freee連携が無効（freee.enabled=false / FREEE_ENABLED=false）なら、残っている
     * access tokenの期限内でもfreeeへ一切通信しない。全ての送信・取得・接続テストは
     * {@link #requireAuthoritativeConnection} を通るため、ここが単一の遮断点になる。
     */
    private void requireFreeeEnabled() {
        if (!freeeEnabled) {
            throw com.ses.common.exception.BusinessException.of(400, "error.accounting.freeeDisabled");
        }
    }

    @Override
    public String providerName() {
        return "freee";
    }

    @Override
    public CanonicalDealResult upsertSalesInvoice(IntegrationConnection connection, CanonicalSalesInvoice invoice) {
        return upsertSalesInvoice(connection, invoice, DealCreateGuard.of(invoice.getVerifyNoExistingDeal(), 1));
    }

    @Override
    public CanonicalDealResult upsertSalesInvoice(IntegrationConnection connection, CanonicalSalesInvoice invoice,
                                                  DealCreateGuard guard) {
        connection = requireAuthoritativeConnection(connection);
        log.info("Upserting sales invoice to freee: invoiceNo={}, customerCode={}, total={}",
                invoice.getInvoiceNo(), invoice.getCustomerCode(), invoice.getTotal());

        if (invoice.getDetails() == null || invoice.getDetails().isEmpty()
                || invoice.getDetails().stream().anyMatch(d -> parseTaxCode(d.getTaxCode()) == null)) {
            return taxCodeMissingResult();
        }
        FreeeDealCreateRequest request = buildSalesDealRequest(connection, invoice);
        return executeDealCreationWithRecovery(connection, "/api/1/deals", request, invoice.getTotal(), invoice.getInvoiceNo(), guard,
                invoice.getPriorDealScopes());
    }

    @Override
    public CanonicalDealResult cancelSalesInvoice(IntegrationConnection connection, String externalDealId, String reason) {
        connection = requireAuthoritativeConnection(connection);
        log.info("Cancelling sales deal in freee: externalDealId={}, reason={}", externalDealId, reason);

        String url = apiBaseUrl + "/api/1/deals/" + externalDealId + "?company_id=" + connection.getExternalCompanyId();

        // 1. まず取引の存在と状態を確認 (404 判定・冪等性保証)
        try {
            executeWith401Recovery(connection, headers -> {
                HttpEntity<?> entity = new HttpEntity<>(headers);
                return restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
            });
        } catch (HttpClientErrorException httpEx) {
            if (httpEx.getStatusCode().value() == 404) {
                log.info("Deal externalDealId={} is already absent in freee (404), treating cancel as successful", externalDealId);
                return CanonicalDealResult.builder()
                        .success(true)
                        .externalId(externalDealId)
                        .providerRequestId(extractRequestId(httpEx.getResponseHeaders()))
                        .errorMessageSafe("外部取引は既に削除・取消されています (404 冪等完了)")
                        .build();
            }
        } catch (Exception ignored) {
            // 状態確認エラー時は削除 API 自体へ進む
        }

        // 2. 取引削除 API 実行
        try {
            ResponseEntity<String> response = executeWith401Recovery(connection, headers -> {
                HttpEntity<?> entity = new HttpEntity<>(headers);
                return restTemplate.exchange(url, HttpMethod.DELETE, entity, String.class);
            }, true);

            String reqId = extractRequestId(response.getHeaders());
            return CanonicalDealResult.builder()
                    .success(true)
                    .externalId(externalDealId)
                    .providerRequestId(reqId)
                    .errorMessageSafe("freee 取引取消完了")
                    .build();
        } catch (HttpClientErrorException httpEx) {
            if (httpEx.getStatusCode().value() == 404) {
                return CanonicalDealResult.builder()
                        .success(true)
                        .externalId(externalDealId)
                        .providerRequestId(extractRequestId(httpEx.getResponseHeaders()))
                        .errorMessageSafe("外部取引は既に削除済です (404)")
                        .build();
            }
            return handleApiException(httpEx, "DELETE /api/1/deals/" + externalDealId, connection, true);
        } catch (Exception e) {
            return handleApiException(e, "DELETE /api/1/deals/" + externalDealId, connection, true);
        }
    }

    @Override
    public CanonicalDealResult upsertPurchaseDeal(IntegrationConnection connection, CanonicalPurchaseDeal purchase) {
        return upsertPurchaseDeal(connection, purchase, DealCreateGuard.of(purchase.getVerifyNoExistingDeal(), 1));
    }

    @Override
    public CanonicalDealResult upsertPurchaseDeal(IntegrationConnection connection, CanonicalPurchaseDeal purchase,
                                                  DealCreateGuard guard) {
        connection = requireAuthoritativeConnection(connection);
        log.info("Upserting purchase deal to freee: bpPaymentId={}, bpCompanyCode={}, amount={}",
                purchase.getBpPaymentId(), purchase.getBpCompanyCode(), purchase.getAmount());

        if (parseTaxCode(purchase.getTaxCode()) == null) {
            return taxCodeMissingResult();
        }
        FreeeDealCreateRequest request = buildPurchaseDealRequest(connection, purchase);
        String refNumber = "BP-" + purchase.getBpPaymentId();
        return executeDealCreationWithRecovery(connection, "/api/1/deals", request, purchase.getAmount(), refNumber, guard,
                purchase.getPriorDealScopes());
    }

    @Override
    public CanonicalDealResult upsertExpenseDeal(IntegrationConnection connection, CanonicalExpenseDeal expense) {
        return upsertExpenseDeal(connection, expense, DealCreateGuard.of(expense.getVerifyNoExistingDeal(), 1));
    }

    @Override
    public CanonicalDealResult upsertExpenseDeal(IntegrationConnection connection, CanonicalExpenseDeal expense,
                                                 DealCreateGuard guard) {
        connection = requireAuthoritativeConnection(connection);
        log.info("Upserting expense deal to freee: expenseNo={}, engineerCode={}, amount={}",
                expense.getExpenseNo(), expense.getEngineerCode(), expense.getAmount());

        if (parseTaxCode(expense.getTaxCode()) == null) {
            return taxCodeMissingResult();
        }
        FreeeDealCreateRequest request = buildExpenseDealRequest(connection, expense);
        return executeDealCreationWithRecovery(connection, "/api/1/deals", request, expense.getAmount(), expense.getExpenseNo(), guard,
                expense.getPriorDealScopes());
    }

    @Override
    public com.ses.dto.accounting.PaymentFetchResult fetchPayments(IntegrationConnection connection, LocalDate fromDate, LocalDate toDate) {
        connection = requireAuthoritativeConnection(connection);
        log.info("Fetching payments from freee: companyId={}, fromDate={}, toDate={}",
                connection.getExternalCompanyId(), fromDate, toDate);

        // #1716: 送信抑制中はfreeeへ送らず、制限として返す
        if (connection.getSendSuspendedUntil() != null
                && connection.getSendSuspendedUntil().isAfter(java.time.LocalDateTime.now())) {
            return com.ses.dto.accounting.PaymentFetchResult.builder()
                    .deals(List.of()).payments(List.of())
                    .fetchFailed(true)
                    .errorCode("RATE_LIMITED".equals(connection.getSendSuspensionKind())
                            ? "RATE_LIMITED" : "RATE_LIMIT_SUSPECTED")
                    .build();
        }
        List<CanonicalPaymentSync> deals = new ArrayList<>();
        List<CanonicalPaymentSync> payments = new ArrayList<>();
        Set<String> seenDealIds = new HashSet<>();
        Set<String> seenPaymentKeys = new HashSet<>();
        int limit = 100;
        int maxPages = 50;
        boolean pageCapReached = false;
        boolean duplicateDealId = false;
        boolean duplicatePaymentId = false;
        boolean fetchFailed = false;
        String errorCode = null;

        // 1回目: 決済済み取引（発生日で絞らない）。入金母集団は payments[].date 基準で、発生日の固定期間で
        //   絞ると支払サイトを欠落させる（R4-R4）。deals母集団だけを後段で対象月に絞る。
        // 2回目: 対象月に発生した未決済取引。freeeで直接作られた未入金の取引もEXTERNAL_ONLYとして
        //   検出するため（決済済みだけでは未入金の取引が母集団に入らない）。一部入金があれば入金母集団にも入る。
        String[] passes = fromDate == null || toDate == null
                ? new String[]{"&status=settled"}
                : new String[]{"&status=settled",
                        "&status=unsettled&start_issue_date=" + fromDate + "&end_issue_date=" + toDate};
        passLoop:
        for (String pass : passes) {
        // 重複IDの判定は取得ごと（ページ跨ぎ）に行う。2回の取得の間に決済済みの取引が未決済へ戻ると（入金の削除等）
        // 両方に現れるが、それは外部データの不整合ではないため、先に取得した決済済み側を採用して読み飛ばす。
        // 逆に未決済の取引が2回の取得の間に決済済みになると、どちらにも現れない（freeeの一覧に時点指定が無いため）。
        // SESが送信した取引は一覧に無くても照合側が1件ずつ照会するため欠落しない。freeeで直接作られた取引の
        // 外部のみ検出だけが次回の照合へ持ち越しになる。
        Set<String> seenInPass = new HashSet<>();
        for (int page = 0; page < maxPages; page++) {
            int offset = page * limit;
            String url = apiBaseUrl + "/api/1/deals?company_id=" + connection.getExternalCompanyId()
                    + pass + "&limit=" + limit
                    + "&offset=" + offset;

            try {
                ResponseEntity<String> response = executeWith401Recovery(connection, headers -> {
                    HttpEntity<?> entity = new HttpEntity<>(headers);
                    return restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
                });

                if (response.getBody() == null || response.getBody().isBlank()) {
                    break;
                }

                JsonNode root = objectMapper.readTree(response.getBody());
                JsonNode dealsNode = root.get("deals");
                if (dealsNode == null || !dealsNode.isArray() || dealsNode.isEmpty()) {
                    break;
                }

                for (JsonNode d : dealsNode) {
                    String dealId = d.has("id") ? String.valueOf(d.get("id").asLong()) : null;
                    if (dealId != null && !seenInPass.add(dealId)) {
                        // R1-P1-09: 同じ取得内のページ跨ぎ重複IDは外部データ不整合として fail-closed
                        duplicateDealId = true;
                        log.warn("Duplicate dealId={} detected while fetching payments (fail-closed)", dealId);
                        continue;
                    }
                    if (dealId != null && !seenDealIds.add(dealId)) {
                        log.info("dealId={} が決済済み・未決済の両方の取得に現れたため（取得の間に未決済へ戻った）、決済済み側を採用します", dealId);
                        continue;
                    }
                    BigDecimal dealAmount = d.has("amount") ? BigDecimal.valueOf(d.get("amount").asLong()) : BigDecimal.ZERO;
                    String refNumber = d.has("ref_number") && !d.get("ref_number").isNull() ? d.get("ref_number").asText() : null;
                    String issueDateStr = d.has("issue_date") && !d.get("issue_date").isNull() ? d.get("issue_date").asText() : null;
                    LocalDate issueDate = issueDateStr != null ? LocalDate.parse(issueDateStr) : null;
                    boolean settled = d.has("status") && "settled".equalsIgnoreCase(d.get("status").asText());
                    // R1-P1-09: deals母集団は発生日が対象月内のもののみ (月跨ぎの前後月発行dealは deals へ含めない)
                    boolean dealInMonth = issueDate == null || (!issueDate.isBefore(fromDate) && !issueDate.isAfter(toDate));

                    // 1. deal単位エントリ (売上/仕入/経費の母集団照合・EXTERNAL_ONLY表示用)
                    if (dealInMonth) {
                        deals.add(CanonicalPaymentSync.builder()
                                .dealId(dealId)
                                .amount(dealAmount)
                                .issueDate(issueDate)
                                .settled(settled)
                                .refNumber(refNumber)
                                .build());
                    }

                    // 2. payment単位エントリ (入金 1:1 消込用): freee payments[] を展開する (R1-P1-09)
                    JsonNode paymentsNode = d.get("payments");
                    if (paymentsNode != null && paymentsNode.isArray()) {
                        for (JsonNode p : paymentsNode) {
                            String paymentId = p.has("id") ? String.valueOf(p.get("id").asLong()) : null;
                            if (paymentId == null) {
                                log.warn("Payment without id under dealId={} (fail-closed for reconciliation)", dealId);
                                continue;
                            }
                            String paymentKey = dealId + ":" + paymentId;
                            if (!seenPaymentKeys.add(paymentKey)) {
                                duplicatePaymentId = true;
                                log.warn("Duplicate payment key={} detected while fetching payments (fail-closed)", paymentKey);
                                continue;
                            }
                            BigDecimal paymentAmount = p.has("amount") && !p.get("amount").isNull()
                                    ? BigDecimal.valueOf(p.get("amount").asLong()) : null;
                            LocalDate paymentDate = p.has("date") && !p.get("date").isNull()
                                    ? LocalDate.parse(p.get("date").asText()) : null;
                            // R1-P1-09: 入金母集団は決済日が対象月内のもののみ (月跨ぎ決済を取得)
                            if (paymentDate == null || paymentDate.isBefore(fromDate) || paymentDate.isAfter(toDate)) {
                                continue;
                            }

                            payments.add(CanonicalPaymentSync.builder()
                                    .dealId(dealId)
                                    .paymentId(paymentId)
                                    .amount(paymentAmount)
                                    .paymentDate(paymentDate)
                                    .issueDate(issueDate)
                                    .settled(settled)
                                    .refNumber(refNumber)
                                    .build());
                        }
                    }
                }

                if (dealsNode.size() < limit) {
                    break;
                }
                if (page == maxPages - 1) {
                    // 最終ページまで全件返却された -> 次のページが存在し得る
                    pageCapReached = true;
                }
            } catch (HttpClientErrorException.Forbidden e) {
                // #1711/#1716: 取得の403も利用制限の可能性として接続を止める
                CanonicalDealResult forbidden = forbiddenResult(connection, e,
                        "error.accounting.freeeForbidden", false);
                fetchFailed = true;
                errorCode = forbidden.getErrorCode();
                break passLoop;
            } catch (HttpClientErrorException.TooManyRequests e) {
                int retryAfter = parseRetryAfterSeconds(e, 60);
                connectionService.registerRateLimited(connection.getId(), retryAfter);
                fetchFailed = true;
                errorCode = "RATE_LIMITED";
                break passLoop;
            } catch (Exception e) {
                log.error("Failed to fetch payments from freee on page {}: error_code=EXTERNAL_API_ERROR", page);
                fetchFailed = true;
                errorCode = "EXTERNAL_API_ERROR";
                break passLoop;
            }
        }
        }
        return com.ses.dto.accounting.PaymentFetchResult.builder()
                .deals(deals)
                .payments(payments)
                .pageCapReached(pageCapReached)
                .duplicateDealId(duplicateDealId)
                .duplicatePaymentId(duplicatePaymentId)
                .fetchFailed(fetchFailed)
                .errorCode(errorCode)
                .build();
    }

    /** FR-09: 入金明細の取得ページ上限（100件×50ページ）。超過分は次回の期間指定で取得する。 */
    private static final int DEPOSIT_PAGE_LIMIT = 100;
    private static final int DEPOSIT_MAX_PAGES = 50;

    /**
     * FR-09 入金消込: 口座明細（freee会計 wallet_txns）の入金を取得する。
     *
     * <p>以前は売上取引（deals?type=income）を「入金」として取得していたが、それは請求（売掛）であって着金ではなく、
     * 取引に振込名義も無い。SESが送信した売上取引がそのまま「入金」に見えてしまうため、口座の入金明細を使う。
     * 振込名義は明細の摘要（description）。取得失敗は部分結果で消込を進めず例外にする。</p>
     */
    public List<com.ses.dto.reconciliation.BankDepositDto> fetchBankDeposits(IntegrationConnection connection,
                                                                            LocalDate fromDate, LocalDate toDate) {
        return fetchBankDeposits(connection, fromDate, toDate, null);
    }

    /**
     * FR-09 入金消込: 指定口座（walletable_id）の freee 口座明細（wallet_txns）の入金を取得する。
     * walletableId が null の場合は全銀行口座の入金を返す。
     */
    public List<com.ses.dto.reconciliation.BankDepositDto> fetchBankDeposits(IntegrationConnection connection,
                                                                            LocalDate fromDate, LocalDate toDate,
                                                                            Long walletableId) {
        connection = requireAuthoritativeConnection(connection);
        // #1716: 送信抑制中はfreeeへ送らない。抑制が解けた後の取得で続きを取り込む
        // （入金はfreee_deposit_idで一意のため二重に取り込まない）
        if (connection.getSendSuspendedUntil() != null
                && connection.getSendSuspendedUntil().isAfter(java.time.LocalDateTime.now())) {
            throw com.ses.common.exception.BusinessException.of(429,
                    "RATE_LIMITED".equals(connection.getSendSuspensionKind())
                            ? "error.accounting.freeeRateLimited"
                            : "error.accounting.freeeRateLimitSuspected");
        }
        Long companyId = connection.getExternalCompanyId();
        List<com.ses.dto.reconciliation.BankDepositDto> deposits = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (int page = 0; page < DEPOSIT_MAX_PAGES; page++) {
            String url = apiBaseUrl + "/api/1/wallet_txns?company_id=" + companyId
                    + "&walletable_type=bank_account&entry_side=income"
                    + (walletableId != null ? "&walletable_id=" + walletableId : "")
                    + "&start_date=" + fromDate + "&end_date=" + toDate
                    + "&limit=" + DEPOSIT_PAGE_LIMIT + "&offset=" + (page * DEPOSIT_PAGE_LIMIT);
            JsonNode txns;
            try {
                ResponseEntity<String> response = executeWith401Recovery(connection, headers -> {
                    HttpEntity<?> entity = new HttpEntity<>(headers);
                    return restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
                });
                txns = response.getBody() == null || response.getBody().isBlank()
                        ? null : objectMapper.readTree(response.getBody()).get("wallet_txns");
            } catch (HttpClientErrorException.Forbidden e) {
                // #1711/#1716: 入金取得の403も利用制限の可能性として接続を止めて待たせる
                CanonicalDealResult forbidden = forbiddenResult(connection, e,
                        "error.accounting.freeeForbidden", false);
                if ("PLAN_LIMITATION".equals(forbidden.getErrorCode())) {
                    throw com.ses.common.exception.BusinessException.of(403,
                            "error.accounting.freeeForbidden");
                }
                throw com.ses.common.exception.BusinessException.of(429,
                        "error.accounting.freeeRateLimitSuspected");
            } catch (HttpClientErrorException.TooManyRequests e) {
                // #1716: 429はRetry-Afterの間この接続を止め、解けた後の取得で続きを取り込む
                int retryAfter = parseRetryAfterSeconds(e, 60);
                connectionService.registerRateLimited(connection.getId(), retryAfter);
                log.warn("freee入金明細の取得がレート制限になりました: page={} retry_after={}s", page, retryAfter);
                throw com.ses.common.exception.BusinessException.of(429,
                        "error.accounting.freeeRateLimited");
            } catch (Exception e) {
                log.warn("freee入金明細の取得に失敗しました: page={} error_code=EXTERNAL_API_ERROR exceptionClass={}",
                        page, e.getClass().getSimpleName());
                throw com.ses.common.exception.BusinessException.of(502, "error.reconciliation.fetchFailed");
            }
            if (txns == null || !txns.isArray() || txns.isEmpty()) {
                break;
            }
            for (JsonNode t : txns) {
                if (!t.hasNonNull("id") || !t.hasNonNull("date") || !t.hasNonNull("amount")) {
                    continue; // 識別できない明細は消込対象にしない
                }
                if (walletableId != null && t.hasNonNull("walletable_id")
                        && t.get("walletable_id").asLong() != walletableId) {
                    continue; // 防御的に別口座の明細を混ぜない
                }
                String id = String.valueOf(t.get("id").asLong());
                if (!seenIds.add(id)) {
                    continue; // ページ跨ぎの重複は1件として扱う（t_bank_deposit側もfreee_deposit_idで一意）
                }
                com.ses.dto.reconciliation.BankDepositDto d = new com.ses.dto.reconciliation.BankDepositDto();
                d.setFreeeDepositId(id);
                d.setDepositDate(LocalDate.parse(t.get("date").asText()));
                d.setAmount(BigDecimal.valueOf(t.get("amount").asLong()));
                d.setPayerName(t.path("description").asText(""));
                deposits.add(d);
            }
            if (txns.size() < DEPOSIT_PAGE_LIMIT) {
                break;
            }
        }
        log.info("freee入金明細を取得しました: companyId={} walletableId={} from={} to={} count={}",
                companyId, walletableId, fromDate, toDate, deposits.size());
        return deposits;
    }

    @Override
    public DealLookup lookupDeal(IntegrationConnection connection, String externalDealId) {
        if (externalDealId == null || !externalDealId.matches("\\d{1,19}")) {
            return DealLookup.notFound(); // 数値でないID（旧seedの仮IDなど）はfreeeに存在し得ない
        }
        try {
            IntegrationConnection authoritative = requireAuthoritativeConnection(connection);
            String url = apiBaseUrl + "/api/1/deals/" + externalDealId + "?company_id=" + authoritative.getExternalCompanyId();
            ResponseEntity<String> response = executeWith401Recovery(authoritative, headers -> {
                HttpEntity<?> entity = new HttpEntity<>(headers);
                return restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
            });
            JsonNode deal = response.getBody() == null ? null : objectMapper.readTree(response.getBody()).get("deal");
            if (deal == null || !deal.hasNonNull("id")) {
                return DealLookup.unknown();
            }
            return DealLookup.found(deal.hasNonNull("amount") ? BigDecimal.valueOf(deal.get("amount").asLong()) : null);
        } catch (HttpClientErrorException.NotFound e) {
            return DealLookup.notFound();
        } catch (Exception e) {
            log.warn("freee取引の照会に失敗しました: error_code=EXTERNAL_API_ERROR dealId={} exceptionClass={}",
                    externalDealId, e.getClass().getSimpleName());
            return DealLookup.unknown();
        }
    }

    /**
     * SESで入金消込した入金を、freeeの口座明細で未決済の取引を消込む API（POST /api/1/wallet_txns/{id}/reconcile）へ反映する。
     * 振込手数料が引かれた入金（#1709）は、取引の決済金額を入金額＋手数料とし、差額取引
     * （adjustment_deal）に手数料の科目・税区分で負の金額を入れて、合計を口座明細の金額に一致させる
     * （freee公式仕様: deals[].amount の合計＋adjustment_deal の合計＝明細の金額。
     * adjustment_deal.deal_lines[].amount は税込の符号付き整数で0は不可、account_item_id は必須）。
     * 手数料0のときは差額取引を送らない。freeeは同一パラメータの再実行に同じ応答を返すため、
     * タイムアウト後の再試行でも差額取引は増えない。差額取引のIDは応答の new_deal_id で返る。
     * 明細が別の取引で、または取引が別の明細で既に消込済みなら409（再試行しない）。
     * 符号と税区分は本物のfreeeのテスト事業所で確かめてから本番に出すこと（#1709）。
     */
    @Override
    public CanonicalDealResult reconcileDeposit(IntegrationConnection connection, String walletTxnId,
                                                String externalDealId, BigDecimal amount, BigDecimal fee,
                                                String feeAccountItemId, String feeTaxCode) {
        connection = requireAuthoritativeConnection(connection);
        BigDecimal feeAmount = fee == null ? BigDecimal.ZERO : fee;
        if (walletTxnId == null || !walletTxnId.matches("\\d{1,19}")
                || externalDealId == null || !externalDealId.matches("\\d{1,19}")
                || amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 0
                || feeAmount.signum() < 0 || feeAmount.stripTrailingZeros().scale() > 0
                || (feeAmount.signum() > 0
                    && (feeAccountItemId == null || !feeAccountItemId.matches("\\d{1,19}")
                        || feeTaxCode == null || !feeTaxCode.matches("\\d{1,19}")))) {
            return CanonicalDealResult.builder()
                    .success(false)
                    .errorCode("INVALID_SNAPSHOT")
                    .errorMessageSafe("error.accounting.freeeValidation")
                    .retryable(false)
                    .build();
        }
        java.util.Map<String, Object> deal = new java.util.LinkedHashMap<>();
        deal.put("deal_id", Long.parseLong(externalDealId));
        deal.put("amount", amount.add(feeAmount).longValueExact());
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("company_id", connection.getExternalCompanyId());
        body.put("deals", List.of(deal));
        if (feeAmount.signum() > 0) {
            java.util.Map<String, Object> adjustmentLine = new java.util.LinkedHashMap<>();
            adjustmentLine.put("account_item_id", Long.parseLong(feeAccountItemId));
            adjustmentLine.put("tax_code", Long.parseLong(feeTaxCode));
            adjustmentLine.put("amount", feeAmount.negate().longValueExact());
            body.put("adjustment_deal", java.util.Map.of("deal_lines", List.of(adjustmentLine)));
        }
        String url = apiBaseUrl + "/api/1/wallet_txns/" + walletTxnId + "/reconcile";
        try {
            ResponseEntity<JsonNode> response = executeWith401Recovery(connection, headers -> {
                HttpEntity<Object> entity = new HttpEntity<>(body, headers);
                return restTemplate.exchange(url, HttpMethod.POST, entity, JsonNode.class);
            }, true);
            String adjustmentDealId = null;
            JsonNode responseBody = response.getBody();
            if (responseBody != null && responseBody.hasNonNull("new_deal_id")
                    && responseBody.get("new_deal_id").canConvertToLong()) {
                adjustmentDealId = String.valueOf(responseBody.get("new_deal_id").asLong());
            }
            log.info("freeeの口座明細で取引を消込みました: walletTxnId={} dealId={} adjustmentDealId={}",
                    walletTxnId, externalDealId, adjustmentDealId);
            return CanonicalDealResult.builder()
                    .success(true)
                    .externalId(externalDealId)
                    .adjustmentDealId(adjustmentDealId)
                    .providerRequestId(extractRequestId(response.getHeaders()))
                    .build();
        } catch (com.ses.common.exception.TokenRefreshInProgressException e) {
            throw e; // 他ノードのトークン更新待ち: Workerが短い間隔で再試行する
        } catch (HttpClientErrorException.Forbidden e) {
            // 口座明細の消込は「[会計] 明細 更新」の権限が要る（取引の作成とは別）。実freeeで、明細の参照だけでは403になった。
            // ただし利用制限の403と見分けが付かないため、初めての403は待って再試行する（#1711）。
            // 待った後も403なら、必要な権限を案内して失敗にする。
            return forbiddenResult(connection, e, "error.accounting.freeeWalletTxnWriteForbidden", true);
        } catch (HttpClientErrorException.Conflict e) {
            log.warn("freeeの口座明細または取引が既に別の明細・取引と消込済みです: walletTxnId={} dealId={} error_code=DEPOSIT_ALREADY_RECONCILED",
                    walletTxnId, externalDealId);
            return CanonicalDealResult.builder()
                    .success(false)
                    .errorCode("DEPOSIT_ALREADY_RECONCILED")
                    .errorMessageSafe("error.accounting.freeeDepositAlreadyReconciled")
                    .providerRequestId(extractRequestId(e.getResponseHeaders()))
                    .retryable(false)
                    .build();
        } catch (Exception e) {
            return handleApiException(e, "POST /api/1/wallet_txns/{id}/reconcile", connection, true);
        }
    }

    @Override
    public CanonicalPaymentSync fetchDealPayment(IntegrationConnection connection, String externalDealId) {
        connection = requireAuthoritativeConnection(connection);
        String url = apiBaseUrl + "/api/1/deals/" + externalDealId + "?company_id=" + connection.getExternalCompanyId();

        try {
            ResponseEntity<String> response = executeWith401Recovery(connection, headers -> {
                HttpEntity<?> entity = new HttpEntity<>(headers);
                return restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
            });

            if (response.getBody() == null) return null;
            JsonNode root = objectMapper.readTree(response.getBody());
            JsonNode deal = root.get("deal");
            if (deal == null) return null;

            String dealId = deal.has("id") ? String.valueOf(deal.get("id").asLong()) : externalDealId;
            BigDecimal dealAmount = deal.has("amount") && !deal.get("amount").isNull()
                    ? BigDecimal.valueOf(deal.get("amount").asLong()) : null;
            boolean settled = deal.has("status") && "settled".equalsIgnoreCase(deal.get("status").asText());
            LocalDate paymentDate = null;
            BigDecimal amount = dealAmount;

            JsonNode payments = deal.get("payments");
            if (payments != null && payments.isArray() && !payments.isEmpty()) {
                // 一部だけの決済を決済済みと見なさない（#1565）。決済額は
                // payments[] の合計、決済日は最後の決済日とする（分割払い対応）。
                BigDecimal paidTotal = BigDecimal.ZERO;
                boolean anyAmount = false;
                for (JsonNode p : payments) {
                    if (p.has("amount") && !p.get("amount").isNull()) {
                        paidTotal = paidTotal.add(BigDecimal.valueOf(p.get("amount").asLong()));
                        anyAmount = true;
                    }
                    // R1-P1-08: 決済日は payments[].date のみから取得する。
                    // 欠落時は issue_date / 現在日付へ代用せず NULL のまま返し、Worker の PAYMENT_DATE_MISSING で拒否させる。
                    if (p.has("date") && !p.get("date").isNull()) {
                        LocalDate date = LocalDate.parse(p.get("date").asText());
                        if (paymentDate == null || date.isAfter(paymentDate)) {
                            paymentDate = date;
                        }
                    }
                }
                if (anyAmount) {
                    amount = paidTotal;
                }
                if (!settled) {
                    // statusがsettledでない場合、決済合計が取引額へ届いたときだけ
                    // 決済済みとする。取引額が読めない旧応答だけ従来どおり
                    // 決済記録の存在で判定する。
                    settled = dealAmount == null
                            ? anyAmount
                            : anyAmount && paidTotal.compareTo(dealAmount) >= 0;
                }
            }

            return CanonicalPaymentSync.builder()
                    .dealId(dealId)
                    .amount(amount)
                    .paymentDate(paymentDate)
                    .settled(settled)
                    .build();
        } catch (Exception e) {
            log.warn("Failed to fetch deal payment: error_code=EXTERNAL_API_ERROR (dealId={})", externalDealId);
            return null;
        }
    }
    @Override
    public boolean validateConnection(IntegrationConnection connection) {
        try {
            connection = requireAuthoritativeConnection(connection);
            String url = apiBaseUrl + "/api/1/users/me";
            ResponseEntity<String> response = executeWith401Recovery(connection, headers -> {
                HttpEntity<?> entity = new HttpEntity<>(headers);
                return restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
            });
            return response.getStatusCode().is2xxSuccessful();
        } catch (Exception e) {
            log.warn("freee connection validation failed: error_code=EXTERNAL_API_ERROR");
            return false;
        }
    }

    @Override
    public boolean verifyMaster(IntegrationConnection connection, String objectType, String externalId, String externalCode) {
        if (externalId == null || externalId.isBlank() || objectType == null) return false;
        try {
            connection = requireAuthoritativeConnection(connection);
        } catch (IllegalStateException | BusinessException e) {
            // freee無効時（#1183）はBusinessExceptionになる。boolean経路は通信せずfalse（fail-closed）。
            log.warn("freee master verification skipped: error_code=CONNECTION_COMPANY_ID_INVALID");
            return false;
        }
        Long companyId = connection.getExternalCompanyId();

        String path;
        boolean isListSearch = false;
        switch (objectType) {
            case "CUSTOMER_PARTNER", "BP_PARTNER" -> {
                path = "/api/1/partners/" + externalId + "?company_id=" + companyId;
            }
            case "ACCOUNT_SALES", "ACCOUNT_PURCHASE", "ACCOUNT_EXPENSE", "ACCOUNT_OUTSOURCING", "ACCOUNT_BANK_FEE" -> {
                path = "/api/1/account_items?company_id=" + companyId;
                isListSearch = true;
            }
            case "TAX_SALES_10", "TAX_SALES_8", "TAX_SALES_0", "TAX_PURCHASE_10", "TAX_EXPENSE_10",
                 "TAX_PURCHASE_8", "TAX_PURCHASE_0", "TAX_PURCHASE_10_T80", "TAX_PURCHASE_10_T70", "TAX_PURCHASE_10_T50", "TAX_PURCHASE_10_T30", "TAX_BANK_FEE" -> {
                path = "/api/1/taxes/companies/" + companyId;
                isListSearch = true;
            }
            case "SECTION", "COST_CENTER" -> {
                path = "/api/1/sections?company_id=" + companyId;
                isListSearch = true;
            }
            default -> {
                log.warn("Unknown mapping objectType={}, fail-closed", objectType);
                return false; // fail-closed
            }
        }

        try {
            String url = apiBaseUrl + path;
            ResponseEntity<String> res = executeWith401Recovery(connection, headers -> {
                HttpEntity<?> entity = new HttpEntity<>(headers);
                return restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
            });
            if (!res.getStatusCode().is2xxSuccessful() || res.getBody() == null) {
                return false;
            }

            if (!isListSearch) {
                // Partner single object response
                JsonNode root = objectMapper.readTree(res.getBody());
                JsonNode partner = root.get("partner");
                if (partner != null && partner.has("id")) {
                    return String.valueOf(partner.get("id").asLong()).equals(externalId);
                }
                return false;
            }

            JsonNode root = objectMapper.readTree(res.getBody());
            switch (objectType) {
                case "ACCOUNT_SALES", "ACCOUNT_PURCHASE", "ACCOUNT_EXPENSE", "ACCOUNT_OUTSOURCING", "ACCOUNT_BANK_FEE" -> {
                    JsonNode items = root.get("account_items");
                    if (items != null && items.isArray()) {
                        for (JsonNode it : items) {
                            if (it.has("id") && String.valueOf(it.get("id").asLong()).equals(externalId)) {
                                return true;
                            }
                        }
                    }
                    return false;
                }
                case "TAX_SALES_10", "TAX_SALES_8", "TAX_SALES_0", "TAX_PURCHASE_10", "TAX_EXPENSE_10",
                 "TAX_PURCHASE_8", "TAX_PURCHASE_0", "TAX_PURCHASE_10_T80", "TAX_PURCHASE_10_T70", "TAX_PURCHASE_10_T50", "TAX_PURCHASE_10_T30", "TAX_BANK_FEE" -> {
                    JsonNode taxes = root.get("taxes");
                    if (taxes != null && taxes.isArray()) {
                        for (JsonNode t : taxes) {
                            if (t.has("code") && String.valueOf(t.get("code").asInt()).equals(externalId)) {
                                return isExpectedTransitionalTax(objectType, t);
                            }
                        }
                    }
                    return false;
                }
                case "SECTION", "COST_CENTER" -> {
                    JsonNode sections = root.get("sections");
                    if (sections != null && sections.isArray()) {
                        for (JsonNode s : sections) {
                            if (s.has("id") && String.valueOf(s.get("id").asLong()).equals(externalId)) {
                                return true;
                            }
                        }
                    }
                    return false;
                }
                default -> {
                    return false;
                }
            }
        } catch (HttpClientErrorException.NotFound e) {
            log.warn("freee master not found: objectType={}, externalId={}", objectType, externalId);
            return false;
        } catch (Exception e) {
            log.warn("freee master verification error: error_code=EXTERNAL_API_ERROR (objectType={}, externalId={})", objectType, externalId);
            return false;
        }
    }

    /**
     * マッピング登録用に freee マスタを名前付きで一覧する（#1177）。
     * 取引先だけ件数が増え得るため offset で辿る（上限1,000件。超えた分は手入力で補う）。
     * 取得失敗は例外にせず空を返し、画面を手入力へ倒す（登録自体は止めない）。
     */
    @Override
    public List<ExternalMasterOption> listMasters(IntegrationConnection connection, String objectType) {
        if (objectType == null) return List.of();
        final IntegrationConnection authoritative;
        try {
            authoritative = requireAuthoritativeConnection(connection);
        } catch (IllegalStateException e) {
            log.warn("freee master list skipped: error_code=CONNECTION_COMPANY_ID_INVALID");
            return List.of();
        }
        Long companyId = authoritative.getExternalCompanyId();
        String basePath;
        String arrayKey;
        boolean paged;
        switch (objectType) {
            case "CUSTOMER_PARTNER", "BP_PARTNER" -> {
                basePath = "/api/1/partners?company_id=" + companyId;
                arrayKey = "partners";
                paged = true;
            }
            case "ACCOUNT_SALES", "ACCOUNT_PURCHASE", "ACCOUNT_EXPENSE", "ACCOUNT_OUTSOURCING", "ACCOUNT_BANK_FEE" -> {
                basePath = "/api/1/account_items?company_id=" + companyId;
                arrayKey = "account_items";
                paged = false;
            }
            case "TAX_SALES_10", "TAX_SALES_8", "TAX_SALES_0", "TAX_PURCHASE_10", "TAX_EXPENSE_10",
                 "TAX_PURCHASE_8", "TAX_PURCHASE_0", "TAX_PURCHASE_10_T80", "TAX_PURCHASE_10_T70", "TAX_PURCHASE_10_T50", "TAX_PURCHASE_10_T30", "TAX_BANK_FEE" -> {
                basePath = "/api/1/taxes/companies/" + companyId;
                arrayKey = "taxes";
                paged = false;
            }
            case "SECTION", "COST_CENTER" -> {
                basePath = "/api/1/sections?company_id=" + companyId;
                arrayKey = "sections";
                paged = false;
            }
            default -> {
                return List.of();
            }
        }
        boolean tax = arrayKey.equals("taxes");
        List<ExternalMasterOption> options = new ArrayList<>();
        try {
            int offset = 0;
            while (true) {
                String url = apiBaseUrl + basePath + (paged ? "&limit=100&offset=" + offset : "");
                ResponseEntity<String> res = executeWith401Recovery(authoritative, headers -> {
                    HttpEntity<?> entity = new HttpEntity<>(headers);
                    return restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
                });
                if (!res.getStatusCode().is2xxSuccessful() || res.getBody() == null) {
                    return List.of();
                }
                JsonNode items = objectMapper.readTree(res.getBody()).get(arrayKey);
                if (items == null || !items.isArray() || items.isEmpty()) {
                    break;
                }
                for (JsonNode item : items) {
                    JsonNode idNode = tax ? item.get("code") : item.get("id");
                    if (idNode == null || idNode.isNull()) continue;
                    // 税区分の name は英語スラッグ（sales_with_tax_10 等）で経理担当者が選びにくいため、
                    // 日本語名称 name_ja を優先する（#1605）。他の種別は従来どおり name を優先する。
                    String name = tax ? textOrNull(item.get("name_ja")) : textOrNull(item.get("name"));
                    if (name == null) name = tax ? textOrNull(item.get("name")) : textOrNull(item.get("name_ja"));
                    options.add(new ExternalMasterOption(idNode.asText(), name, textOrNull(item.get("code"))));
                }
                if (!paged || items.size() < 100 || options.size() >= 1000) {
                    break;
                }
                offset += items.size();
            }
        } catch (Exception e) {
            log.warn("freee master list failed: error_code=EXTERNAL_API_ERROR (objectType={})", objectType);
            return List.of();
        }
        return options;
    }

    /**
     * 試算表（貸借対照表 trial_bs ＋ 損益計算書 trial_pl）を日付範囲で取得する（#1574）。
     * freee API の定義どおり {@code start_date} / {@code end_date} で期間を指定し、
     * 科目行（{@code balances} のうち {@code account_item_id} を持つ行）だけを返す
     * （分類の合計行は科目ではないため除く）。{@code up_to_date} は応答の最上位
     * （定義によっては報告書オブジェクト内）から読む。読み取り専用で書き込みはしない。
     * 通信・HTTP エラーは例外として呼び出し側へ返し、CSV 取込への案内に使う
     * （応答本文はログにも例外にも含めない）。
     */
    @Override
    public CanonicalTrialBalance fetchTrialBalance(IntegrationConnection connection,
                                                   LocalDate startDate, LocalDate endDate) {
        IntegrationConnection authoritative = requireAuthoritativeConnection(connection);
        Long companyId = authoritative.getExternalCompanyId();
        List<CanonicalTrialBalance.Row> rows = new ArrayList<>();
        boolean upToDate = true;
        List<String> reasons = new ArrayList<>();
        for (String[] report : new String[][]{{"BS", "trial_bs"}, {"PL", "trial_pl"}}) {
            // breakdown_display_type は account_item_display_type=group の時だけ指定できる
            // （freee 公開 API スキーマ）。科目単位の行は account_item_display_type=account_item
            // で得る。実 freee での応答は未確認（接続しない方針のため fixture のみ）。
            String url = apiBaseUrl + "/api/1/reports/" + report[1]
                    + "?company_id=" + companyId
                    + "&start_date=" + startDate
                    + "&end_date=" + endDate
                    + "&account_item_display_type=account_item";
            ResponseEntity<String> res;
            try {
                res = executeWith401Recovery(authoritative, headers -> {
                    HttpEntity<?> entity = new HttpEntity<>(headers);
                    return restTemplate.exchange(url, HttpMethod.GET, entity, String.class);
                });
            } catch (BusinessException e) {
                throw e;
            } catch (RuntimeException e) {
                // 応答本文を含む例外をそのまま外へ出さない（P1-10）
                throw new IllegalStateException("freee trial balance fetch failed: report=" + report[1]
                        + " error_code=" + e.getClass().getSimpleName());
            }
            if (!res.getStatusCode().is2xxSuccessful() || res.getBody() == null) {
                throw new IllegalStateException("freee trial balance fetch failed: report=" + report[1]);
            }
            JsonNode root;
            try {
                root = objectMapper.readTree(res.getBody());
            } catch (Exception e) {
                throw new IllegalStateException("freee trial balance response is not JSON: report=" + report[1]);
            }
            JsonNode reportNode = root.get(report[1]);
            if (reportNode == null || !reportNode.isObject()) {
                throw new IllegalStateException("freee trial balance response missing " + report[1]);
            }
            // up_to_date は最上位が正。欠けている場合は報告書オブジェクト内を見る。
            JsonNode upNode = root.has("up_to_date") ? root.get("up_to_date") : reportNode.get("up_to_date");
            if (upNode == null || !upNode.isBoolean()) {
                // 集計の新しさが分からない応答では「差なし」と判定させない（fail-closed）。
                upToDate = false;
                reasons.add("up_to_date_missing: 集計が最新かどうかを確認できませんでした");
            } else if (!upNode.asBoolean()) {
                upToDate = false;
            }
            JsonNode reasonNode = root.has("up_to_date_reasons")
                    ? root.get("up_to_date_reasons") : reportNode.get("up_to_date_reasons");
            if (reasonNode != null && reasonNode.isArray()) {
                for (JsonNode r : reasonNode) {
                    String code = textOrNull(r.get("code"));
                    String message = textOrNull(r.get("message"));
                    if (code != null || message != null) {
                        reasons.add((code == null ? "" : code) + ": " + (message == null ? "" : message));
                    }
                }
            }
            JsonNode balances = reportNode.get("balances");
            if (balances == null || !balances.isArray()) {
                throw new IllegalStateException("freee trial balance response missing balances: report=" + report[1]);
            }
            for (JsonNode b : balances) {
                JsonNode itemId = b.get("account_item_id");
                if (itemId == null || itemId.isNull()) {
                    continue; // 分類の合計行（科目ではない）
                }
                rows.add(CanonicalTrialBalance.Row.builder()
                        .reportType(report[0])
                        .accountItemId(itemId.asLong())
                        .accountItemName(textOrNull(b.get("account_item_name")))
                        .openingBalance(decimalOrZero(b.get("opening_balance")))
                        .debitAmount(decimalOrZero(b.get("debit_amount")))
                        .creditAmount(decimalOrZero(b.get("credit_amount")))
                        .closingBalance(decimalOrZero(b.get("closing_balance")))
                        .build());
            }
        }
        return CanonicalTrialBalance.builder()
                .upToDate(upToDate)
                .upToDateReasons(reasons.isEmpty() ? null : String.join(" / ", reasons))
                .rows(rows)
                .build();
    }

    private static BigDecimal decimalOrZero(JsonNode node) {
        if (node == null || node.isNull()) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(node.asText().trim());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private static String textOrNull(JsonNode node) {
        return node == null || node.isNull() || node.asText().isBlank() ? null : node.asText();
    }

    // === 401 Recovery & Unknown-Outcome Pipeline ===

    private CanonicalDealResult executeDealCreationWithRecovery(IntegrationConnection connection,
                                                                 String path,
                                                                 FreeeDealCreateRequest request,
                                                                 BigDecimal expectedTotal,
                                                                 String refNumber,
                                                                 DealCreateGuard guard,
                                                                 List<PriorDealScope> priorScopes) {
        String url = apiBaseUrl + path;
        // 送信するのと同じ管理番号で確認する（経費番号が無い場合などは request 側の値）
        String scanRef = request != null && request.getRefNumber() != null ? request.getRefNumber() : refNumber;
        if (guard != null && guard != DealCreateGuard.NONE) {
            CanonicalDealResult guarded = guardDealCreation(connection, request, scanRef, expectedTotal, guard, priorScopes);
            if (guarded != null) {
                return guarded;
            }
        }
        try {
            ResponseEntity<JsonNode> response = executeWith401Recovery(connection, headers -> {
                HttpEntity<FreeeDealCreateRequest> entity = new HttpEntity<>(request, headers);
                return restTemplate.exchange(url, HttpMethod.POST, entity, JsonNode.class);
            }, true);

            String reqId = extractRequestId(response.getHeaders());
            JsonNode root = response.getBody();
            JsonNode deal = root == null ? null : root.get("deal");
            Long dealId = deal == null || !deal.isObject() ? null : parsePositiveLong(deal.get("id"));
            if (dealId == null) {
                return CanonicalDealResult.builder()
                        .success(false)
                        .externalId(null)
                        .providerRequestId(reqId)
                        .errorCode("INVALID_DEAL_ID")
                        .errorMessageSafe("error.accounting.freeeInvalidResponse")
                        .retryable(false)
                        .build();
            }

            FreeeDealDto parsedDeal = objectMapper.treeToValue(deal, FreeeDealDto.class);
            Long actualAmount = parsedDeal.getAmount();

            // 金額整合性チェック
            if (expectedTotal != null && actualAmount != null
                    && expectedTotal.compareTo(BigDecimal.valueOf(actualAmount)) != 0) {
                log.error("freee response amount mismatch: expected={}, actual={}", expectedTotal, actualAmount);
                return CanonicalDealResult.builder()
                        .success(false)
                        .externalId(String.valueOf(dealId))
                        .providerRequestId(reqId)
                        .errorCode("AMOUNT_MISMATCH")
                        .errorMessageSafe("error.accounting.freeeAmountMismatch")
                        .retryable(false)
                        .build();
            }

            return CanonicalDealResult.builder()
                    .success(true)
                    .externalId(String.valueOf(dealId))
                    .providerRequestId(reqId)
                    .responseTotal(actualAmount != null ? BigDecimal.valueOf(actualAmount) : expectedTotal)
                    .build();

        } catch (com.ses.common.exception.TokenRefreshInProgressException e) {
            throw e; // 他ノードのトークン更新待ち: Workerが短い間隔で再試行する
        } catch (Exception e) {
            // タイムアウトまたはネットワーク切断時の未知結果照合 (P1-03)
            if ((e instanceof ResourceAccessException || e.getCause() instanceof java.net.SocketTimeoutException)
                    && scanRef != null && !scanRef.isBlank()) {
                log.warn("取引作成がタイムアウトしたため、freeeに作成されたかを照合します: refNumber={}", scanRef);
                CanonicalDealResult verified = verifyDealCreatedByRefNumber(connection, request, scanRef, expectedTotal);
                if (verified != null) {
                    return verified;
                }
            }
            return handleApiException(e, "POST " + path, connection, true);
        }
    }

    /**
     * 取引作成前の既存取引確認（{@link DealCreateGuard}）。
     *
     * <ul>
     *   <li>REFUSE_IF_EXISTS: 前の世代が送信後に取消された再送信。今回の範囲に加えて、取消された世代ごとの
     *       取引先・発生日の範囲も走査し、同じ管理番号の取引があれば作成しない</li>
     *   <li>ADOPT_OWN_OR_REFUSE: 同じジョブの再試行。前回の試行で作成済みの取引（管理番号・金額・事業所が一致する1件）は
     *       採用して成功を返し、それ以外の同じ管理番号の取引があれば作成しない（再POSTで二重に作らない）</li>
     * </ul>
     * 見つかれば確定で拒否。見つからないとき、確認できない走査（照会失敗・応答形式の異常）があれば再試行待ち、
     * 件数を確定できない走査（ページ上限）があれば作成せずに失敗させる。ADOPT_OWN_OR_REFUSE で見つかったのが
     * 前回の試行で作成した1件だけでも、走査が確認できていなければ再試行待ち・ページ上限なら失敗にする（採用も拒否もしない）。
     *
     * @return 作成を止める（または採用した）結果。作成してよければ null
     */
    private CanonicalDealResult guardDealCreation(IntegrationConnection connection, FreeeDealCreateRequest request,
                                                  String refNumber, BigDecimal expectedTotal, DealCreateGuard guard,
                                                  List<PriorDealScope> priorScopes) {
        if (refNumber == null || refNumber.isBlank()) {
            return checkUnconfirmed(refNumber, guard);
        }
        java.util.LinkedHashSet<ScanScope> scopes = new java.util.LinkedHashSet<>();
        scopes.add(ScanScope.of(request));
        if (guard == DealCreateGuard.REFUSE_IF_EXISTS && priorScopes != null) {
            String type = request != null ? request.getType() : null;
            for (PriorDealScope scope : priorScopes) {
                scopes.add(new ScanScope(type, scope == null ? null : parseFreeeId(scope.getPartnerExternalId()),
                        scope == null ? null : scope.getIssueDate()));
            }
        }

        java.util.Map<String, JsonNode> matches = new java.util.LinkedHashMap<>();
        boolean unconfirmed = false;
        boolean limitReached = false;
        for (ScanScope scope : scopes) {
            DealScan scan = scanScope(connection, scope, refNumber);
            if (scan.status() == DealScan.Status.RATE_LIMITED) {
                // #1711: 確認中の403（利用制限の可能性）は権限誤りと決めつけず、
                // 接続の送信を止めたうえで待って再試行する。確定した権限誤りは失敗にする
                boolean confirmed = "PLAN_LIMITATION".equals(scan.errorCode());
                return CanonicalDealResult.builder()
                        .success(false)
                        .errorCode(scan.errorCode())
                        .errorMessageSafe(confirmed
                                ? "error.accounting.freeeForbidden"
                                : "RATE_LIMITED".equals(scan.errorCode())
                                        ? "error.accounting.freeeRateLimited"
                                        : "error.accounting.freeeRateLimitSuspected")
                        .retryable(!confirmed)
                        .retryAfterSeconds(scan.retryAfterSeconds())
                        .build();
            }
            for (JsonNode d : scan.matches()) {
                String key = d.hasNonNull("id") ? d.get("id").asText() : "row-" + matches.size();
                matches.putIfAbsent(key, d);
            }
            unconfirmed |= scan.status() == DealScan.Status.UNCONFIRMED;
            limitReached |= scan.status() == DealScan.Status.LIMIT;
        }

        if (matches.isEmpty()) {
            if (unconfirmed) {
                return checkUnconfirmed(refNumber, guard);
            }
            if (limitReached) {
                // 待っても件数は確定しない（再試行しても同じ）。作成せずに失敗させ、理由を画面に出す
                return existingDealCheckLimit(refNumber, guard);
            }
            return null;
        }
        if (guard == DealCreateGuard.ADOPT_OWN_OR_REFUSE && matches.size() == 1) {
            JsonNode d = matches.values().iterator().next();
            String adopted = strictlyMatchingDealId(d, expectedTotal, connection.getExternalCompanyId());
            if (adopted != null && unconfirmed) {
                // 見つかったのは前回の試行で作成した取引（管理番号・金額・事業所が一致する1件）だけだが、走査を最後まで
                // 確認できていない（他に同じ管理番号の取引があるかは不明）。採用も拒否もせず再試行待ちにする
                // （以前は既存取引ありで終わり、正しい取引の削除へ誘導し得た）
                // #1713: 再試行待ちの間も、その取引IDをジョブに残す。
                return checkUnconfirmed(refNumber, guard, adopted);
            }
            if (adopted != null && limitReached) {
                return existingDealCheckLimit(refNumber, guard, adopted);
            }
            if (adopted != null) {
                log.info("再試行: 前回の試行で作成済みの取引を採用します（再POSTしない）: refNumber={} dealId={}", refNumber, adopted);
                return CanonicalDealResult.builder()
                        .success(true)
                        .externalId(adopted)
                        .responseTotal(expectedTotal)
                        .adoptedExisting(true)
                        .build();
            }
        }
        log.warn("同じ管理番号の取引がfreeeに既にあるため作成しません: refNumber={} count={} guard={} error_code=EXISTING_DEAL_FOUND",
                refNumber, matches.size(), guard);
        // #1713: 一致が1件だけならその取引IDを結果に持たせ、失敗ジョブに残す
        // （金額不一致で作成された取引の再試行や、取消後再送信の拒否でも画面から辿れる）。
        // 複数件ではどれが対象か確定できないためIDは持たせない。
        String singleMatchId = null;
        if (matches.size() == 1) {
            Long dealId = parsePositiveLong(matches.values().iterator().next().get("id"));
            singleMatchId = dealId == null ? null : String.valueOf(dealId);
        }
        return CanonicalDealResult.builder()
                .success(false)
                .externalId(singleMatchId)
                .errorCode("EXISTING_DEAL_FOUND")
                .errorMessageSafe("error.accounting.existingDealFound")
                .retryable(false)
                .build();
    }

    /** 既存取引の確認が件数上限に達した（件数を確定できない）。作成せず、再試行しない失敗にする。 */
    private CanonicalDealResult existingDealCheckLimit(String refNumber, DealCreateGuard guard) {
        return existingDealCheckLimit(refNumber, guard, null);
    }

    private CanonicalDealResult existingDealCheckLimit(String refNumber, DealCreateGuard guard,
                                                       String knownDealId) {
        log.warn("既存取引の確認が件数上限に達したため作成しません: refNumber={} guard={} error_code=EXISTING_DEAL_CHECK_LIMIT",
                refNumber, guard);
        return CanonicalDealResult.builder()
                .success(false)
                .externalId(knownDealId)
                .errorCode("EXISTING_DEAL_CHECK_LIMIT")
                .errorMessageSafe("error.accounting.existingDealCheckLimit")
                .retryable(false)
                .build();
    }

    private CanonicalDealResult checkUnconfirmed(String refNumber, DealCreateGuard guard) {
        return checkUnconfirmed(refNumber, guard, null);
    }

    private CanonicalDealResult checkUnconfirmed(String refNumber, DealCreateGuard guard,
                                                 String knownDealId) {
        log.warn("既存取引を確認できないため作成を保留します: refNumber={} guard={} error_code=EXISTING_DEAL_CHECK_FAILED",
                refNumber, guard);
        return CanonicalDealResult.builder()
                .success(false)
                .externalId(knownDealId)
                .errorCode("EXISTING_DEAL_CHECK_FAILED")
                .errorMessageSafe("error.accounting.existingDealCheckFailed")
                .retryable(true)
                .retryAfterSeconds(300)
                .build();
    }

    /** 管理番号・金額・事業所がすべて一致し、取引IDが正しい場合だけそのIDを返す。 */
    private String strictlyMatchingDealId(JsonNode d, BigDecimal expectedTotal, Long expectedCompanyId) {
        Long dealId = parsePositiveLong(d.get("id"));
        Long amount = d.hasNonNull("amount") ? d.get("amount").asLong() : null;
        Long companyId = d.hasNonNull("company_id") ? d.get("company_id").asLong() : null;
        boolean sameAmount = expectedTotal != null && amount != null
                && expectedTotal.compareTo(BigDecimal.valueOf(amount)) == 0;
        boolean sameCompany = expectedCompanyId != null && java.util.Objects.equals(companyId, expectedCompanyId);
        return dealId != null && sameAmount && sameCompany ? String.valueOf(dealId) : null;
    }

    /** 既存取引の走査範囲（収支区分・取引先・発生日）。 */
    record ScanScope(String type, Long partnerId, LocalDate issueDate) {
        /** 作成する取引と同じ範囲。 */
        static ScanScope of(FreeeDealCreateRequest request) {
            if (request == null) {
                return new ScanScope(null, null, null);
            }
            LocalDate issueDate;
            try {
                issueDate = request.getIssueDate() == null ? null : LocalDate.parse(request.getIssueDate());
            } catch (java.time.format.DateTimeParseException e) {
                issueDate = null;
            }
            return new ScanScope(request.getType(), request.getPartnerId(), issueDate);
        }
    }

    /**
     * 1つの範囲を走査する。freeeは存在しない取引先IDの指定を400で拒否するため（前の世代の取引先が削除された等）、
     * 取引先で絞った走査が拒否されたら、取引先で絞らずに同じ発生日（無ければ収支区分だけ）で走査し直す。
     */
    private DealScan scanScope(IntegrationConnection connection, ScanScope scope, String refNumber) {
        DealScan scan = scanDealsByRefNumber(connection,
                dealScanFilter(scope.type(), scope.partnerId(), scope.issueDate()), refNumber);
        if (scan.status() == DealScan.Status.REJECTED && scope.partnerId() != null) {
            log.warn("既存取引の確認で取引先の指定が拒否されたため、取引先で絞らずに確認します: refNumber={} partnerId={}",
                    refNumber, scope.partnerId());
            scan = scanDealsByRefNumber(connection, dealScanFilter(scope.type(), null, scope.issueDate()), refNumber);
        }
        return scan.status() == DealScan.Status.REJECTED ? DealScan.unconfirmed() : scan;
    }

    /**
     * 管理番号での既存取引の走査結果。REJECTED は走査条件がfreeeに拒否された（1ページ目の400）。
     * UNCONFIRMED・LIMIT でも、それまでに見つけた取引は matches に残す（見つかれば拒否する）。
     */
    record DealScan(Status status, List<JsonNode> matches, String errorCode, int retryAfterSeconds) {
        enum Status { CONFIRMED, UNCONFIRMED, LIMIT, REJECTED, RATE_LIMITED }

        DealScan(Status status, List<JsonNode> matches) {
            this(status, matches, null, 0);
        }

        static DealScan unconfirmed() {
            return new DealScan(Status.UNCONFIRMED, List.of());
        }
    }

    /** 1回の確認で読む最大ページ数（100件×50ページ）。超えると件数を確定できない。 */
    static final int DEAL_SCAN_MAX_PAGES = 50;
    /** 取引先で絞れるときの発生日の幅（取消後の訂正で請求書の発生日が変わっても見つけられるように）。 */
    static final int DEAL_SCAN_PARTNER_DATE_RANGE_DAYS = 366;

    /**
     * 管理番号（ref_number）と事業所が一致するfreee取引を探す。freeeの取引一覧は管理番号で絞れないため、
     * 呼出側が {@link #dealScanFilter} で決めた条件（収支区分・取引先・発生日）で走査する。
     * 照会失敗と応答形式の異常（deals が配列でない等）は確認できない扱い（作成しない側へ倒す）。それまでに見つけた
     * 取引は残す。1ページ目の400は走査条件の拒否（REJECTED）として返し、呼出側が取引先なしで走査し直す。
     * 他ノードのトークン更新待ちは確認失敗にせず、そのまま呼出元へ返す（Workerが短い間隔で再試行する）。
     */
    DealScan scanDealsByRefNumber(IntegrationConnection connection, String filter, String refNumber) {
        Long expectedCompanyId = connection.getExternalCompanyId();
        int limit = 100;
        List<JsonNode> matches = new ArrayList<>();
        for (int page = 0; page < DEAL_SCAN_MAX_PAGES; page++) {
            String checkUrl = apiBaseUrl + "/api/1/deals?company_id=" + expectedCompanyId + filter
                    + "&limit=" + limit + "&offset=" + (page * limit);
            try {
                ResponseEntity<String> res = executeWith401Recovery(connection, headers -> {
                    HttpEntity<?> entity = new HttpEntity<>(headers);
                    return restTemplate.exchange(checkUrl, HttpMethod.GET, entity, String.class);
                });
                JsonNode deals = res.getBody() == null || res.getBody().isBlank()
                        ? null : objectMapper.readTree(res.getBody()).get("deals");
                if (deals == null || !deals.isArray()) {
                    log.warn("既存取引の確認で想定外の応答形式: page={} error_code=INVALID_RESPONSE", page);
                    return new DealScan(DealScan.Status.UNCONFIRMED, matches);
                }
                for (JsonNode d : deals) {
                    if (!d.hasNonNull("ref_number") || !refNumber.equals(d.get("ref_number").asText())) {
                        continue;
                    }
                    Long companyId = d.hasNonNull("company_id") ? d.get("company_id").asLong() : null;
                    if (companyId == null || java.util.Objects.equals(companyId, expectedCompanyId)) {
                        matches.add(d); // 事業所不明の行も安全側（既存あり）に数える
                    }
                }
                if (deals.size() < limit) {
                    return new DealScan(DealScan.Status.CONFIRMED, matches);
                }
            } catch (com.ses.common.exception.TokenRefreshInProgressException e) {
                throw e;
            } catch (HttpClientErrorException.TooManyRequests e) {
                // #1716: 確認中の429もRetry-Afterに従い、接続の送信を止めて待つ
                int retryAfter = parseRetryAfterSeconds(e, 60);
                connectionService.registerRateLimited(connection.getId(), retryAfter);
                log.warn("既存取引の確認がレート制限になりました: status_code=429 retry_after={}s", retryAfter);
                return new DealScan(DealScan.Status.RATE_LIMITED, matches, "RATE_LIMITED", retryAfter);
            } catch (HttpClientErrorException.Forbidden e) {
                // #1711: 確認中の403も利用制限の可能性として扱う（接続の送信抑制はここで設定）
                CanonicalDealResult forbidden = forbiddenResult(connection, e,
                        "error.accounting.freeeForbidden", false);
                return new DealScan(DealScan.Status.RATE_LIMITED, matches,
                        forbidden.getErrorCode(),
                        forbidden.getRetryAfterSeconds() != null ? forbidden.getRetryAfterSeconds() : 0);
            } catch (HttpClientErrorException.BadRequest e) {
                if (page == 0) {
                    log.warn("既存取引の確認の走査条件がfreeeに拒否されました: error_code=VALIDATION_ERROR");
                    return new DealScan(DealScan.Status.REJECTED, List.of());
                }
                log.warn("既存取引の確認が途中で拒否されました: page={} error_code=VALIDATION_ERROR", page);
                return new DealScan(DealScan.Status.UNCONFIRMED, matches);
            } catch (Exception ex) {
                log.warn("既存取引の確認に失敗: page={} error_code=UNKNOWN_ERROR", page);
                return new DealScan(DealScan.Status.UNCONFIRMED, matches);
            }
        }
        return new DealScan(DealScan.Status.LIMIT, matches); // 全ページ満杯: 続きがあり得るため確定できない
    }

    /**
     * 既存取引の走査条件。収支区分は常に付ける。取引先があれば取引先と発生日の前後1年、無ければ同じ発生日で絞る。
     * 取引先も発生日も無ければ収支区分だけ（件数が多ければ上限に達し、作成せずに失敗する）。
     */
    static String dealScanFilter(String type, Long partnerId, LocalDate issueDate) {
        StringBuilder filter = new StringBuilder();
        if (type != null && !type.isBlank()) {
            filter.append("&type=").append(type);
        }
        if (partnerId != null) {
            filter.append("&partner_id=").append(partnerId);
            if (issueDate != null) {
                filter.append("&start_issue_date=").append(issueDate.minusDays(DEAL_SCAN_PARTNER_DATE_RANGE_DAYS))
                        .append("&end_issue_date=").append(issueDate.plusDays(DEAL_SCAN_PARTNER_DATE_RANGE_DAYS));
            }
        } else if (issueDate != null) {
            filter.append("&start_issue_date=").append(issueDate).append("&end_issue_date=").append(issueDate);
        }
        return filter.toString();
    }

    /**
     * POSTがタイムアウトした後、その試行でfreeeに取引が作成されたかを確認する（P1-03）。
     * 作成時の事前確認と同じ範囲（{@link #dealScanFilter}）で走査し、管理番号・金額・事業所が一致する取引が
     * ちょうど1件なら作成済みとして採用する。0件・複数・走査を確定できない場合は null（再試行時の事前確認に任せる）。
     */
    private CanonicalDealResult verifyDealCreatedByRefNumber(IntegrationConnection connection,
                                                             FreeeDealCreateRequest request,
                                                             String refNumber,
                                                             BigDecimal expectedTotal) {
        DealScan scan = scanScope(connection, ScanScope.of(request), refNumber);
        if (scan.status() != DealScan.Status.CONFIRMED) {
            log.warn("タイムアウト後の照合を確定できないため成功扱いにしません（再試行時の事前確認に任せる）: refNumber={} status={}",
                    refNumber, scan.status());
            return null;
        }
        Long expectedCompanyId = request != null && request.getCompanyId() != null
                ? request.getCompanyId() : connection.getExternalCompanyId();
        List<String> strictlyMatchedDealIds = new ArrayList<>();
        for (JsonNode d : scan.matches()) {
            String dealId = strictlyMatchingDealId(d, expectedTotal, expectedCompanyId);
            if (dealId != null) {
                strictlyMatchedDealIds.add(dealId);
            }
        }
        if (strictlyMatchedDealIds.size() == 1) {
            String dealId = strictlyMatchedDealIds.get(0);
            log.info("タイムアウト後の照合で作成済みの取引を確認しました: refNumber={} dealId={}", refNumber, dealId);
            return CanonicalDealResult.builder()
                    .success(true)
                    .externalId(dealId)
                    .responseTotal(expectedTotal)
                    .adoptedExisting(true)
                    .errorMessageSafe("タイムアウト後に外部照合により取引作成を確認 (dealId=" + dealId + ")")
                    .build();
        }
        if (strictlyMatchedDealIds.size() > 1) {
            log.warn("タイムアウト後の照合で一致する取引が複数あるため成功扱いにしません: refNumber={} dealIds={}",
                    refNumber, strictlyMatchedDealIds);
            return null; // 曖昧: 二重登録防止のため成功扱いしない
        }
        log.warn("タイムアウト後の照合で一致する取引が無いため成功扱いにしません（再試行時の事前確認に任せる）: refNumber={}", refNumber);
        return null;
    }

    private Long parsePositiveLong(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        try {
            long value;
            if (node.isIntegralNumber()) {
                BigInteger integerValue = node.bigIntegerValue();
                if (integerValue.compareTo(BigInteger.ONE) < 0
                        || integerValue.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0) {
                    return null;
                }
                value = integerValue.longValue();
            } else if (node.isTextual()) {
                value = Long.parseLong(node.textValue());
            } else {
                return null;
            }
            return value > 0 ? value : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** 読み取り（GET）の実行。成功しても書き込みの403の印は消さない（#1711）。 */
    private <T> ResponseEntity<T> executeWith401Recovery(IntegrationConnection connection,
                                                         RestExecution<T> execution) {
        return executeWith401Recovery(connection, execution, false);
    }

    /**
     * @param write 書き込み（POST・DELETE）なら true。成功したら利用制限の疑い（両方）と
     *              書き込みの権限確定を消す。読み取りの成功では読み取りの印だけを消す。
     */
    private <T> ResponseEntity<T> executeWith401Recovery(IntegrationConnection connection,
                                                         RestExecution<T> execution,
                                                         boolean write) {
        requireFreeeEnabled();
        com.ses.dto.accounting.TokenSnapshot tokenSnapshot = connectionService.getTokenSnapshot(connection.getId());
        if (tokenSnapshot == null || tokenSnapshot.getAccessToken() == null || tokenSnapshot.getAccessToken().isBlank()) {
            throw new IllegalStateException("連携トークンが設定されていません (connectionId=" + connection.getId() + ")");
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(tokenSnapshot.getAccessToken());
        Integer observedVersion = tokenSnapshot.getTokenVersion();

        try {
            // #1716: 日次上限の接近を数える（401後の再送も1回として数える）
            connectionService.recordApiCall(connection.getId());
            ResponseEntity<T> response = execution.execute(headers);
            // #1711: 成功すれば解けたと言える403の印だけを消す。読み取りの成功で消すのは
            // 読み取りの印（疑い・確定）だけ。書き込みの印まで消すと、送信前のGETが
            // 成功するたびに印が消え、書き込み権限不足の403がいつまでも
            // 「利用制限の可能性」のまま確定しない。書き込みの成功では書き込みの確定を消す。
            connectionService.clearForbiddenSuspect(connection.getId(), write);
            return response;
        } catch (HttpClientErrorException httpEx) {
            if (httpEx.getStatusCode().value() == 401) {
                log.warn("Received 401 from freee API, attempting forced token refresh with observedVersion={} and single replay", observedVersion);
                try {
                    // トークン強制リフレッシュ (P1-03: 実際にヘッダーで使用した token_version を渡す)
                    IntegrationTokensDto refreshed = connectionService.forceRefreshToken(
                            connection.getId(),
                            observedVersion,
                            this::refreshFreeeTokens);
                    if (refreshed != null && refreshed.getAccessToken() != null) {
                        HttpHeaders newHeaders = new HttpHeaders();
                        newHeaders.setContentType(MediaType.APPLICATION_JSON);
                        newHeaders.setBearerAuth(refreshed.getAccessToken());
                        // 最大1回のリプレイ実行
                        connectionService.recordApiCall(connection.getId());
                        ResponseEntity<T> replayed = execution.execute(newHeaders);
                        connectionService.clearForbiddenSuspect(connection.getId(), write);
                        return replayed;
                    }
                } catch (com.ses.common.exception.TokenRefreshInProgressException refreshInProgress) {
                    // 他ノードがトークンを更新中: 認証失敗（401）ではないため置き換えずに返す（短い間隔で再試行させる）
                    throw refreshInProgress;
                } catch (Exception refreshEx) {
                    log.error("Token refresh or replay failed on 401: error_code=UNAUTHORIZED");
                    throw httpEx;
                }
            }
            throw httpEx;
        }
    }

    private IntegrationTokensDto refreshFreeeTokens(IntegrationTokensDto currentTokens) {
        if (!freeeEnabled) {
            // 無効の間はclient設定が無いことがあり、空のclient設定をfreeeへ送らない（呼出し側は元の401として扱う）
            throw new IllegalStateException("freee連携は無効です（freee.enabled=false）。tokenを更新しません");
        }
        if (currentTokens == null || currentTokens.getRefreshToken() == null || currentTokens.getRefreshToken().isBlank()) {
            throw new IllegalStateException("リフレッシュトークンが存在しません");
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "refresh_token");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("refresh_token", currentTokens.getRefreshToken());

        HttpEntity<MultiValueMap<String, String>> request = new HttpEntity<>(form, headers);
        ResponseEntity<Map> response = restTemplate.exchange(tokenUrl(), HttpMethod.POST, request, Map.class);
        if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
            Map<?, ?> body = response.getBody();
            String newAccessToken = (String) body.get("access_token");
            String newRefreshToken = (String) body.get("refresh_token");
            Number expiresIn = (Number) body.get("expires_in");

            // S15-P1-02: refresh_token欠落時は旧tokenへフォールバックせずfail-closed（REAUTH誘発）
            if (newAccessToken == null || newAccessToken.isBlank()
                    || newRefreshToken == null || newRefreshToken.isBlank()) {
                throw new IllegalStateException(
                        "invalid_grant: freee token response missing access_token/refresh_token (fail-closed)");
            }

            return IntegrationTokensDto.builder()
                    .accessToken(newAccessToken)
                    .refreshToken(newRefreshToken)
                    .expiresIn(expiresIn != null ? expiresIn.longValue() : 3600L)
                    .build();
        }
        throw new RuntimeException("freee token refresh failed with status: " + response.getStatusCode());
    }

    @FunctionalInterface
    private interface RestExecution<T> {
        ResponseEntity<T> execute(HttpHeaders headers);
    }

    /**
     * freeeの入力エラー（400/422）のうち、運用者が自分で直せる既知の理由を本システムのmessage keyへ置き換える。
     * 応答本文はこの判定にだけ使い、ログ・DTO・ジョブには渡さない（R1-P1-10）。該当しなければ null。
     * 文言は実freeeで確認したもの（期首日より前の発生日、存在しない取引先ID）。
     */
    static String classifyFreeeValidation(HttpClientErrorException httpEx) {
        String body;
        try {
            body = httpEx.getResponseBodyAsString(java.nio.charset.StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            return null;
        }
        if (body == null || body.isBlank()) {
            return null;
        }
        if (body.contains("期首日")) {
            return "error.accounting.freeeBeforeFiscalYear";
        }
        if (body.contains("存在しない取引先")) {
            return "error.accounting.freeePartnerNotFound";
        }
        return null;
    }

    /**
     * 403の分類（#1711）。応答のエラーの種別だけを秘密を除いてログに残し、
     * 権限誤りとはっきり分かる場合（user_do_not_have_permission）は待たずに失敗にする。
     * それ以外は接続側の判定（初めて＝利用制限の可能性として約10分待つ／
     * 待った後も403＝権限・プラン誤りと確定）に従う。
     */
    private CanonicalDealResult forbiddenResult(IntegrationConnection connection,
                                                HttpClientErrorException httpEx,
                                                String confirmedMessageKey,
                                                boolean write) {
        String errorType = safeFreeeErrorType(httpEx);
        String reqId = extractRequestId(httpEx.getResponseHeaders());
        if ("user_do_not_have_permission".equals(errorType)) {
            connectionService.registerForbiddenConfirmed(connection.getId(), write);
            log.warn("freee forbidden (permission): status_code=403 error_type={} error_code=PLAN_LIMITATION",
                    errorType);
            return CanonicalDealResult.builder()
                    .success(false)
                    .providerRequestId(reqId)
                    .errorCode("PLAN_LIMITATION")
                    .errorMessageSafe(confirmedMessageKey)
                    .retryable(false)
                    .build();
        }
        String decision = connectionService.registerForbidden(connection.getId(), write);
        if (IntegrationConnectionService.FORBIDDEN_CONFIRMED.equals(decision)) {
            log.warn("freee forbidden after wait: status_code=403 error_type={} error_code=PLAN_LIMITATION",
                    errorType);
            return CanonicalDealResult.builder()
                    .success(false)
                    .providerRequestId(reqId)
                    .errorCode("PLAN_LIMITATION")
                    .errorMessageSafe(confirmedMessageKey)
                    .retryable(false)
                    .build();
        }
        log.warn("freee forbidden (possible rate limit): status_code=403 error_type={} "
                + "error_code=RATE_LIMIT_SUSPECTED retry_after={}s",
                errorType, IntegrationConnectionService.FORBIDDEN_SUSPEND_SECONDS);
        return CanonicalDealResult.builder()
                .success(false)
                .providerRequestId(reqId)
                .errorCode("RATE_LIMIT_SUSPECTED")
                .errorMessageSafe("error.accounting.freeeRateLimitSuspected")
                .retryable(true)
                .retryAfterSeconds(IntegrationConnectionService.FORBIDDEN_SUSPEND_SECONDS)
                .build();
    }

    /** 応答本文からエラーの種別（code/errorの列挙値）だけを取り出す。自由文・秘密は出さない（#1711）。 */
    private String safeFreeeErrorType(HttpClientErrorException httpEx) {
        try {
            String body = httpEx.getResponseBodyAsString(java.nio.charset.StandardCharsets.UTF_8);
            if (body == null || body.isBlank()) {
                return "-";
            }
            JsonNode root = objectMapper.readTree(body);
            String code = root.path("code").asText(null);
            if (code == null || code.isBlank()) {
                code = root.path("error").asText(null);
            }
            if (code == null || code.isBlank()) {
                return "-";
            }
            return code.matches("[A-Za-z0-9_.\\-]{1,64}") ? code : "unrecognized";
        } catch (Exception e) {
            return "-";
        }
    }

    /** Retry-After（秒数またはHTTP日付）を秒数へ。読めなければ既定値、範囲は1秒〜1日に収める（#1716）。 */
    static int parseRetryAfterSeconds(HttpClientErrorException httpEx, int defaultSeconds) {
        List<String> headers = httpEx.getResponseHeaders() != null
                ? httpEx.getResponseHeaders().get("Retry-After") : null;
        if (headers == null || headers.isEmpty() || headers.get(0) == null) {
            return defaultSeconds;
        }
        String value = headers.get(0).trim();
        try {
            return Math.max(1, Math.min(Integer.parseInt(value), 86_400));
        } catch (NumberFormatException ignored) {
            // HTTP日付形式の可能性を見る
        }
        try {
            java.time.ZonedDateTime at = java.time.ZonedDateTime.parse(value,
                    java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME);
            long seconds = java.time.Duration.between(java.time.ZonedDateTime.now(at.getZone()), at).getSeconds();
            return (int) Math.max(1, Math.min(seconds, 86_400));
        } catch (Exception ignored) {
            return defaultSeconds;
        }
    }

    private CanonicalDealResult handleApiException(Exception e, String apiPath, IntegrationConnection connection,
                                                  boolean write) {
        if (e instanceof com.ses.common.exception.TokenRefreshInProgressException) {
            log.warn("freee API呼出し中に他ノードのトークン更新待ちになりました: api_path={} error_code=TOKEN_REFRESH_IN_PROGRESS", apiPath);
            return CanonicalDealResult.builder()
                    .success(false)
                    .errorCode("TOKEN_REFRESH_IN_PROGRESS")
                    .errorMessageSafe("他ノードでトークン更新中のため再試行待ち")
                    .retryable(true)
                    .retryAfterSeconds(5)
                    .build();
        }
        if (e instanceof HttpClientErrorException httpEx) {
            int statusCode = httpEx.getStatusCode().value();
            String reqId = extractRequestId(httpEx.getResponseHeaders());

            // R1-P1-10: 外部応答本文・例外メッセージは一切ログ・DTO・jobへ渡さない (固定文言のみ)
            if (statusCode == 400 || statusCode == 422) {
                // 応答本文は記録しない。既知の理由だけを本システムのmessage keyへ置き換える（運用者が直せるように）
                String reasonKey = classifyFreeeValidation(httpEx);
                log.warn("freee validation error: status_code={}, error_code=VALIDATION_ERROR reason={}",
                        statusCode, reasonKey == null ? "UNCLASSIFIED" : reasonKey);
                return CanonicalDealResult.builder()
                        .success(false)
                        .providerRequestId(reqId)
                        .errorCode("VALIDATION_ERROR")
                        .errorMessageSafe(reasonKey != null ? reasonKey : "error.accounting.freeeValidation")
                        .retryable(false) // 400/422はリトライしない (design §6.3)
                        .build();
            } else if (statusCode == 401) {
                log.warn("freee unauthorized: status_code=401, error_code=UNAUTHORIZED");
                return CanonicalDealResult.builder()
                        .success(false)
                        .providerRequestId(reqId)
                        .errorCode("UNAUTHORIZED")
                        .errorMessageSafe("error.accounting.freeeUnauthorized")
                        .retryable(false)
                        .build();
            } else if (statusCode == 403) {
                // #1711: freeeの利用制限は429ではなく403で返り、約10分で回復する。
                // 初めての403は利用制限の可能性として接続の送信を止め、自動で再試行する。
                // 待った後も403なら権限・プラン誤りとして失敗にする。
                return forbiddenResult(connection, httpEx, "error.accounting.freeeForbidden", write);
            } else if (statusCode == 429) {
                int retryAfter = parseRetryAfterSeconds(httpEx, 60);
                // #1716: この接続の送信をRetry-Afterの間止める（ほかのジョブも送らない）
                connectionService.registerRateLimited(connection.getId(), retryAfter);
                log.warn("freee rate limited: status_code=429, retryAfter={}", retryAfter);
                return CanonicalDealResult.builder()
                        .success(false)
                        .providerRequestId(reqId)
                        .errorCode("RATE_LIMITED")
                        .errorMessageSafe("error.accounting.freeeRateLimited")
                        .retryable(true)
                        .retryAfterSeconds(retryAfter)
                        .build();
            } else {
                log.warn("freee http client error: status_code={}, error_code=HTTP_CLIENT_ERROR", statusCode);
                return CanonicalDealResult.builder()
                        .success(false)
                        .providerRequestId(reqId)
                        .errorCode("HTTP_CLIENT_ERROR")
                        .errorMessageSafe("error.accounting.freeeHttpError")
                        .retryable(false)
                        .build();
            }
        } else if (e instanceof HttpServerErrorException serverEx) {
            String reqId = extractRequestId(serverEx.getResponseHeaders());
            log.error("freee server error: status_code={}, error_code=SERVER_ERROR", serverEx.getStatusCode());
            return CanonicalDealResult.builder()
                    .success(false)
                    .providerRequestId(reqId)
                    .errorCode("SERVER_ERROR")
                    .errorMessageSafe("error.accounting.freeeServerError")
                    .retryable(true)
                    .retryAfterSeconds(30)
                    .build();
        } else if (e instanceof ResourceAccessException resourceEx) {
            log.error("freee API connection timeout / network error: error_code=TIMEOUT");
            return CanonicalDealResult.builder()
                    .success(false)
                    .errorCode("TIMEOUT")
                    .errorMessageSafe("error.accounting.freeeTimeout")
                    .retryable(true)
                    .retryAfterSeconds(30)
                    .build();
        }

        log.error("Unexpected error calling freee API: api_path={}, error_code=UNKNOWN_ERROR", apiPath);
        return CanonicalDealResult.builder()
                .success(false)
                .errorCode("UNKNOWN_ERROR")
                .errorMessageSafe("予期せぬエラーが発生しました")
                .retryable(false)
                .build();
    }

    private HttpHeaders buildAuthHeaders(IntegrationConnection connection) {
        IntegrationTokensDto tokens = connectionService.getDecryptedTokens(connection.getId());
        if (tokens == null || tokens.getAccessToken() == null || tokens.getAccessToken().isBlank()) {
            throw new IllegalStateException("連携トークンが設定されていません (connectionId=" + connection.getId() + ")");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(tokens.getAccessToken());
        return headers;
    }

    private String extractRequestId(HttpHeaders headers) {
        if (headers == null) return null;
        List<String> vals = headers.get("X-Freee-Request-ID");
        return (vals != null && !vals.isEmpty()) ? vals.get(0) : null;
    }

    /**
     * エラーレスポンスの JSON Allow-list 抽出および PII・機密情報サニタイズ (P1-10)。
     */
    public String sanitizeErrorResponse(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) return "";

        StringBuilder sanitized = new StringBuilder();
        try {
            JsonNode root = objectMapper.readTree(rawBody);
            if (root.has("errors") && root.get("errors").isArray()) {
                for (JsonNode err : root.get("errors")) {
                    if (err.has("messages") && err.get("messages").isArray()) {
                        for (JsonNode m : err.get("messages")) {
                            if (sanitized.length() > 0) sanitized.append("; ");
                            sanitized.append(m.asText());
                        }
                    } else if (err.has("message")) {
                        if (sanitized.length() > 0) sanitized.append("; ");
                        sanitized.append(err.get("message").asText());
                    }
                }
            } else if (root.has("message")) {
                sanitized.append(root.get("message").asText());
            } else if (root.has("error_description")) {
                sanitized.append(root.get("error_description").asText());
            } else if (root.has("error")) {
                sanitized.append(root.get("error").asText());
            }
        } catch (Exception ignored) {
            // JSON パース失敗時は英数記号のみ抽出
        }

        String result = sanitized.length() > 0 ? sanitized.toString() : "入力値またはリクエスト内容に問題があります";
        // PII / トークン相当の正規表現除去
        result = PII_REDACT_PATTERN.matcher(result).replaceAll("[REDACTED]");
        if (result.length() > 200) {
            result = result.substring(0, 200) + "...";
        }
        return result;
    }

    private FreeeDealCreateRequest buildSalesDealRequest(IntegrationConnection connection, CanonicalSalesInvoice invoice) {
        // 税区分はマッピングで照合済みの値だけを使う。既定値で送らない（#1565）。
        // 以前の既定値21は課税売上10%ではなく5%の区分だった。
        List<FreeeDealDetailDto> details = new ArrayList<>();
        for (CanonicalSalesInvoice.Detail d : invoice.getDetails()) {
            details.add(FreeeDealDetailDto.builder()
                    .taxCode(parseTaxCode(d.getTaxCode()))
                    .accountItemId(parseFreeeId(d.getAccountItemCode()))
                    .amount(d.getAmount() != null ? d.getAmount().longValue() : 0L)
                    // 税額0のvat指定は税の無い区分で400になるため送らない（#1565の実測）
                    .vat(d.getVat() != null && d.getVat().signum() > 0 ? d.getVat().longValue() : null)
                    .description(d.getDescription())
                    .build());
        }

        return FreeeDealCreateRequest.builder()
                .companyId(connection.getExternalCompanyId())
                .issueDate(invoice.getIssueDate() != null ? invoice.getIssueDate().toString() : LocalDate.now().toString())
                .dueDate(invoice.getDueDate() != null ? invoice.getDueDate().toString() : null)
                .type("income")
                .partnerId(parseFreeeId(invoice.getPartnerExternalId()))
                // 旧snapshot（partnerExternalId導入前に登録されたjob）だけ従来どおり取引先コードで送る
                .partnerCode(invoice.getPartnerExternalId() == null ? invoice.getCustomerCode() : null)
                .refNumber(invoice.getInvoiceNo())
                .details(details)
                .build();
    }

    private FreeeDealCreateRequest buildPurchaseDealRequest(IntegrationConnection connection, CanonicalPurchaseDeal purchase) {
        // 税区分はマッピングで照合済みの値だけを使う。既定値で送らない（#1565）。
        // 以前の既定値108は課税仕入10%ではなく課対仕入8%だった。
        // 金額は税込。vatは全額控除10%の場合だけ標準DTOに入っている。
        List<FreeeDealDetailDto> details = List.of(FreeeDealDetailDto.builder()
                .taxCode(parseTaxCode(purchase.getTaxCode()))
                .accountItemId(parseFreeeId(purchase.getAccountItemCode()))
                .amount(purchase.getAmount() != null ? purchase.getAmount().longValue() : 0L)
                .vat(purchase.getVat() != null && purchase.getVat().signum() > 0
                        ? purchase.getVat().longValue() : null)
                .description(purchase.getRemarks() != null ? purchase.getRemarks() : "BP外注費: " + purchase.getBpCompanyName())
                .build());

        return FreeeDealCreateRequest.builder()
                .companyId(connection.getExternalCompanyId())
                .issueDate(purchase.getIssueDate() != null ? purchase.getIssueDate().toString() : LocalDate.now().toString())
                .dueDate(purchase.getDueDate() != null ? purchase.getDueDate().toString() : null)
                .type("expense")
                .partnerId(parseFreeeId(purchase.getPartnerExternalId()))
                .partnerCode(purchase.getPartnerExternalId() == null ? purchase.getBpCompanyCode() : null)
                .refNumber("BP-" + purchase.getBpPaymentId())
                .details(details)
                .build();
    }

    private FreeeDealCreateRequest buildExpenseDealRequest(IntegrationConnection connection, CanonicalExpenseDeal expense) {
        // 経費の金額は領収書の支払額（税込）。税区分の既定値は使わない（#1565）。
        List<FreeeDealDetailDto> details = List.of(FreeeDealDetailDto.builder()
                .taxCode(parseTaxCode(expense.getTaxCode()))
                .accountItemId(parseFreeeId(expense.getAccountItemCode()))
                .amount(expense.getAmount() != null ? expense.getAmount().longValue() : 0L)
                .description(expense.getDescription() != null ? expense.getDescription() : "経費: " + expense.getCategory())
                .build());

        return FreeeDealCreateRequest.builder()
                .companyId(connection.getExternalCompanyId())
                .issueDate(expense.getExpenseDate() != null ? expense.getExpenseDate().toString() : LocalDate.now().toString())
                .type("expense")
                // 要員はfreee取引先として管理しないため取引先は指定しない。要員コードを取引先コードとして送ると、
                // 取引先コード無効の事業所では400、有効でも該当取引先が無ければ400になる。
                .refNumber(expense.getExpenseNo())
                .details(details)
                .build();
    }

    /**
     * 経過措置の種別（TAX_PURCHASE_10_Tnn）は、選んだfreee税区分の割合と税率まで確かめる（#1610）。
     * 全額控除の区分や別の割合を選んでも送信は通り、控除額だけが誤るため。名称はfreeeの公開仕様
     * （name: purchase_with_tax_10_exempt_70、name_ja: 課対仕入（控70） 10%）に合わせる。返品の区分は認めない。
     */
    static boolean isExpectedTransitionalTax(String objectType, JsonNode tax) {
        if (!objectType.startsWith("TAX_PURCHASE_10_T")) {
            return true;
        }
        String ratio = objectType.substring("TAX_PURCHASE_10_T".length());
        String name = tax.path("name").asText("");
        String nameJa = tax.path("name_ja").asText("");
        return name.matches("purchase_with_\\w+_10_exempt_" + ratio)
                || (nameJa.contains("仕入") && nameJa.contains("控" + ratio) && nameJa.trim().endsWith("10%"));
    }

    /** マッピングのfreee ID（取引先・勘定科目）を数値へ変換する。int範囲を超えるIDも扱えるようLongにする。数値でない値は送らない。 */
    static Long parseFreeeId(String externalId) {
        if (externalId == null || externalId.isBlank()) {
            return null;
        }
        try {
            long id = Long.parseLong(externalId.trim());
            return id > 0 ? id : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 税区分コードを数値へ変換する。欠落・数値でない場合はnullを返し、
     * 呼び出し側で送信を止める。既定の税区分で送ると、意図しない税率で
     * 取引が作られてしまう（#1565: 旧既定値108は8%、21は5%だった）。
     */
    private Integer parseTaxCode(String str) {
        if (str == null || str.isBlank()) return null;
        try {
            int code = Integer.parseInt(str.trim());
            return code > 0 ? code : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private CanonicalDealResult taxCodeMissingResult() {
        return CanonicalDealResult.builder()
                .success(false)
                .errorCode("TAX_CODE_MISSING")
                .errorMessageSafe("error.accounting.taxCodeMappingMissing")
                .retryable(false)
                .build();
    }

    // === Official API Schema DTOs ===

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public static class FreeeDealCreateRequest {
        @JsonProperty("company_id")
        private Long companyId;

        @JsonProperty("issue_date")
        private String issueDate;

        @JsonProperty("due_date")
        private String dueDate;

        @JsonProperty("type")
        private String type;

        /** freee取引先ID（照合済みマッピングの外部ID）。partner_code とは同時に送らない。 */
        @JsonProperty("partner_id")
        private Long partnerId;

        /** 旧snapshot互換のみ。事業所設定で取引先コードが有効な場合に限りfreee側で解決される。 */
        @JsonProperty("partner_code")
        private String partnerCode;

        @JsonProperty("ref_number")
        private String refNumber;

        @JsonProperty("details")
        private List<FreeeDealDetailDto> details;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FreeeDealDetailDto {
        @JsonProperty("tax_code")
        private Integer taxCode;

        @JsonProperty("account_item_id")
        private Long accountItemId;

        @JsonProperty("amount")
        private Long amount;

        /** 明細の消費税額。nullなら送らない（freeeが税込金額から計算する）。 */
        @JsonProperty("vat")
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        private Long vat;

        @JsonProperty("description")
        private String description;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FreeeDealCreateResponse {
        @JsonProperty("deal")
        private FreeeDealDto deal;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FreeeDealDto {
        @JsonProperty("id")
        private Long id;

        @JsonProperty("amount")
        private Long amount;

        @JsonProperty("status")
        private String status;

        @JsonProperty("issue_date")
        private String issueDate;
    }
}
