package com.ses.controller.api;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PageUtils;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.accounting.AccountingSendPreviewDto;
import com.ses.dto.accounting.ExternalMappingSaveDto;
import com.ses.dto.accounting.canonical.CanonicalExpenseDeal;
import com.ses.dto.accounting.canonical.CanonicalPurchaseDeal;
import com.ses.dto.accounting.canonical.CanonicalSalesInvoice;
import com.ses.entity.BpPayment;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.ExternalMapping;
import com.ses.entity.IntegrationConnection;
import com.ses.entity.IntegrationJob;
import com.ses.entity.IntegrationJobEvent;
import com.ses.entity.Invoice;
import com.ses.service.CustomerService;
import com.ses.service.InvoiceService;
import com.ses.service.accounting.AccountingProvider;
import com.ses.service.accounting.AccountingProviderFactory;
import com.ses.service.accounting.AccountingReconciliationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.accounting.PurchaseExpensePaymentIntegrationService;
import com.ses.service.accounting.SalesInvoiceIntegrationService;
import com.ses.service.integration.ExternalMappingService;
import com.ses.service.integration.IntegrationConnectionService;
import com.ses.service.integration.IntegrationJobService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 会計・支払連携 REST API コントローラー (design §4, §6.1, §6.2, platform-invariants §6)。
 * <p>
 * - 管理者: 全操作可能 (接続設定、マッピング編集・検証、手動同期・再試行・取消、照合除外)。
 * - マネージャー: 参照専用 (接続一覧、マッピング一覧、ジョブ一覧/詳細、プレビュー、照合結果)。
 * - 営業 / HR / 要員: アクセス不可 (403)。
 * </p>
 */
@Slf4j
@RestController
@RequestMapping("/api/accounting")
@PreAuthorize("hasAnyRole('管理者', 'マネージャー')")
@RequiredArgsConstructor
public class AccountingIntegrationApiController {

    private final IntegrationConnectionService connectionService;
    private final ExternalMappingService mappingService;
    private final IntegrationJobService jobService;
    private final InvoiceService invoiceService;
    private final CustomerService customerService;
    private final AccountingProviderFactory providerFactory;
    private final SalesInvoiceIntegrationService salesIntegrationService;
    private final PurchaseExpensePaymentIntegrationService purchaseIntegrationService;
    private final AccountingReconciliationService reconciliationService;
    private final com.ses.service.security.OrganizationScopeService organizationScopeService;
    private final com.ses.service.accounting.AccountingOrganizationResolver organizationResolver;
    private final com.ses.mapper.BpPaymentMapper bpPaymentMapper;
    private final com.ses.mapper.ExpenseRequestMapper expenseRequestMapper;
    private final com.ses.mapper.EngineerMapper engineerMapper;
    private final com.ses.mapper.OrganizationUnitMapper organizationUnitMapper;
    private final com.ses.mapper.InvoiceMapper invoiceMapper;
    private final com.ses.mapper.IntegrationJobMapper integrationJobMapper;

    /** freee連携を使うか（freee.enabled。#1183）。falseなら接続行が残っていても使わない構成として表示する。 */
    @org.springframework.beans.factory.annotation.Value("${freee.enabled:true}")
    private boolean freeeEnabled = true;

    /** 会計接続の解除（#1183）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.accounting.FreeeAccountingConnectService freeeAccountingConnectService;

    /** 実績→契約の確認（#638）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.WorkRecordMapper workRecordMapper;

    /** マッピング内部キー候補のBP会社一覧（#1177）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.BpCompanyMapper bpCompanyMapper;

    /** 月次仕訳CSV（#1179）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.accounting.AccountingCsvExportService csvExportService;

    /** BP支払の税抜・税・税込の解決（#1565）。送信候補の金額をプレビュー・送信と同じ税込にする。 */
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
     * scope中の連携ジョブ境界へ渡す条件（#638）。
     *
     * <p>{@code IntegrationJob.organizationId} は原価センタ／担当営業の所属から導出した
     * 会計側の組織で、業務一覧の母集団（要員の所属）と一致しない。これだけで絞ると、
     * 担当営業が自組織・要員が他組織のジョブが payloadSnapshot 付きで返る。組織条件に加えて
     * 対象（請求書／BP支払→契約／経費→要員／入金→消込先請求書）が業務母集団に入ることを
     * 必要条件にし、帰属を証明できない対象種別・対象は scope 中は出さない。
     *
     * <p>帰属判定そのものは {@code IntegrationJobMapper} の相関EXISTSが行う。許可範囲の
     * 全請求書・全期間の実績→BP支払・全経費・全入金のIDを読み込んで {@code target_id IN (...)} へ
     * 展開すると、業務データが溜まるほど一覧・詳細を開くたびのINリストとメモリが伸び続けるため。
     * ここで渡すのは許可組織と直属ユーザーだけ（組織階層と配下の人数で有界）。
     * 本画面は管理者・マネージャー専用で、マネージャーの DataScope は組織scopeそのもの
     * （{@code DataScopeServiceImpl} が組織scopeへ委譲する）なので、積集合はこの条件と一致する。
     */
    private record JobScope(java.util.List<Long> organizationIds,
                            java.util.List<Long> directUserIds, java.time.LocalDate asOf) {
    }

    /** 組織scopeを受けるときだけ条件を返し、フルアクセスでは null。基準日は1回だけ決める。 */
    private JobScope jobScopeOrNull() {
        if (organizationScopeService == null || organizationScopeService.hasFullAccess()) {
            return null;
        }
        java.time.LocalDate asOf = java.time.LocalDate.now();
        return new JobScope(
                new java.util.ArrayList<>(organizationScopeService.allowedOrganizationIds(asOf)),
                new java.util.ArrayList<>(organizationScopeService.allowedDirectUserIds(asOf)),
                asOf);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * scope中のマッピング表示可否（#638）。顧客マッピングは業務母集団の顧客だけ、
     * 勘定科目・税区分のような会社共通の設定は残し、BP会社・部門・原価センタなど
     * 業務母集団へ帰属させられない種別は出さない。
     */
    private boolean mappingVisibleInScope(ExternalMapping mapping, java.util.Set<Long> allowedCustomerIds) {
        String type = mapping.getObjectType();
        if ("CUSTOMER_PARTNER".equals(type)) {
            Long customerId = mapping.getInternalId();
            if (customerId == null && mapping.getInternalCode() != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("^CUST-(\\d+)$")
                        .matcher(mapping.getInternalCode().trim());
                customerId = m.matches() ? Long.valueOf(m.group(1)) : null;
            }
            return customerId != null && allowedCustomerIds.contains(customerId);
        }
        return type != null && (type.startsWith("ACCOUNT_") || type.startsWith("TAX_"));
    }

    /** SecurityContext からユーザーIDを取得する (fail-closed)。 */
    private Long resolveActorId() {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            throw new BusinessException(401, "ユーザー認証が必要です");
        }
        return userId;
    }

    /** マネージャーの許可組織ID集合。フルアクセス時は null。 */
    private java.util.Set<Long> allowedOrgIdsOrNull() {
        if (organizationScopeService == null || organizationScopeService.hasFullAccess()) {
            return null;
        }
        return organizationScopeService.allowedOrganizationIds(java.time.LocalDate.now());
    }

    /** 許可組織に紐づく法人ID集合 (design §5.2: 接続一覧の legal_entity スコープ)。 */
    private java.util.Set<Long> allowedLegalEntityIds(java.util.Set<Long> allowedOrgIds) {
        if (allowedOrgIds == null) {
            return null;
        }
        if (allowedOrgIds.isEmpty()) {
            return java.util.Set.of();
        }
        return organizationUnitMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.OrganizationUnit>()
                        .in(com.ses.entity.OrganizationUnit::getId, allowedOrgIds))
                .stream()
                .map(com.ses.entity.OrganizationUnit::getLegalEntityId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
    }

    // === 1. 接続マスタ (Connection) API ===

    @GetMapping("/connections")
    public ApiResult<List<IntegrationConnection>> listConnections() {
        // R1-P1-06: tenant は認証済みコンテキストから解決し、利用者指定パラメータを信用しない
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        java.util.Set<Long> allowedOrgIds = allowedOrgIdsOrNull();
        java.util.Set<Long> allowedLegalEntities = allowedLegalEntityIds(allowedOrgIds);

        List<IntegrationConnection> list;
        if (allowedLegalEntities != null) {
            if (allowedLegalEntities.isEmpty()) {
                return ApiResult.success(java.util.Collections.emptyList());
            }
            list = connectionService.listConnectionsByLegalEntities(tenantId, allowedLegalEntities);
        } else {
            list = connectionService.listConnections(tenantId);
        }
        for (IntegrationConnection c : list) {
            c.setEncryptedTokens(null); // セキュリティのため確実にマスク
            if ("freee".equalsIgnoreCase(c.getProvider())) {
                // #1183: 無効化後は「接続中」と出さず、使わない構成であることを画面へ伝える
                c.setProviderEnabled(freeeEnabled);
            }
        }
        return ApiResult.success(list);
    }

    @GetMapping("/connections/{id}/health")
    public ApiResult<Boolean> checkHealth(@PathVariable("id") Long connectionId) {
        // R1-P1-06: tenant + 法人条件を SQL で適用 (権限外・他tenantは 404)
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        java.util.Set<Long> allowedLegalEntities = allowedLegalEntityIds(allowedOrgIdsOrNull());
        IntegrationConnection conn = connectionService.getByIdScoped(connectionId, tenantId, allowedLegalEntities);
        if (conn == null) {
            throw BusinessException.of(404, "error.accounting.connectionNotFound");
        }
        if (!freeeEnabled && "freee".equalsIgnoreCase(conn.getProvider())) {
            // #1183: 無効化後は接続テストでもfreeeへ通信しない
            throw BusinessException.of(400, "error.accounting.freeeDisabled");
        }
        try {
            AccountingProvider provider = providerFactory.getProvider(conn);
            boolean valid = provider.validateConnection(conn);
            return ApiResult.success(valid);
        } catch (Exception e) {
            log.warn("Health check failed for connectionId={}", connectionId);
            return ApiResult.success(false);
        }
    }

    @PostMapping("/connections/{id}/status")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> updateStatus(@PathVariable("id") Long connectionId,
                                        @RequestParam("status") String status) {
        // R1-P1-06: 管理者も tenant 境界は SQL で適用 (他tenantの状態変更を防止)
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        IntegrationConnection conn = connectionService.getByIdScoped(connectionId, tenantId, null);
        if (conn == null) {
            throw BusinessException.of(404, "error.accounting.connectionNotFound");
        }
        connectionService.updateStatus(connectionId, status);
        return ApiResult.success(null);
    }

    /**
     * 会計接続の解除（#1183。管理者だけ）。freee連携が有効ならtokenをrevokeしてから
     * ローカルのtokenを消す。無効の間は通信せずローカル消去だけを行う。
     */
    @DeleteMapping("/connections/{id}")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> disconnectConnection(@PathVariable("id") Long connectionId) {
        if (freeeAccountingConnectService == null) {
            throw BusinessException.of(500, "error.accounting.disconnectUnavailable");
        }
        // tenant境界の検証はrequireConnectable（disconnect内）が行う
        freeeAccountingConnectService.disconnect(connectionId);
        return ApiResult.success(null);
    }

    // === 2. マッピング (Mapping) API ===

    @GetMapping("/mappings")
    public ApiResult<List<ExternalMapping>> listMappings(
            @RequestParam("connectionId") Long connectionId,
            @RequestParam(value = "objectType", required = false) String objectType) {
        // R1-P1-06: マネージャーは許可接続 (許可法人) のマッピングのみ (SQL境界)。管理者も current tenant に属する接続のみ。
        String currentTenantId = AccountingTenantContextHolder.requireTenantContext();
        java.util.Set<Long> allowedOrgIds = allowedOrgIdsOrNull();
        java.util.Set<Long> allowedLegalEntities = allowedLegalEntityIds(allowedOrgIds);
        java.util.Set<Long> allowedConnectionIds = null;
        if (allowedLegalEntities != null) {
            if (allowedLegalEntities.isEmpty()) {
                return ApiResult.success(java.util.Collections.emptyList());
            }
            allowedConnectionIds = connectionService.listConnectionsByLegalEntities(
                            currentTenantId, allowedLegalEntities)
                    .stream().map(IntegrationConnection::getId).collect(java.util.stream.Collectors.toSet());
        } else {
            // 管理者: 接続が current tenant に属することを SQL で確認 (他tenantは0件)
            if (connectionService.getByIdScoped(connectionId, currentTenantId, null) == null) {
                return ApiResult.success(java.util.Collections.emptyList());
            }
        }
        List<ExternalMapping> list = mappingService.listByConnectionsScoped(connectionId, objectType, allowedConnectionIds);
        if (allowedOrgIds != null) {
            // 接続（法人）で絞るだけでは全顧客のコードと会社名が返る（#638）。
            java.util.Set<Long> allowedCustomerIds =
                    organizationScopeService.allowedCustomerIds(java.time.LocalDate.now());
            list = list.stream()
                    .filter(m -> mappingVisibleInScope(m, allowedCustomerIds)).toList();
        }
        return ApiResult.success(list);
    }

    @PostMapping("/mappings")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> saveMapping(@RequestBody ExternalMappingSaveDto request) {
        // R1-P1-06: 管理者も current tenant に属する接続のマッピングのみ変更可 (他tenantは404)
        if (request.getConnectionId() == null) {
            throw BusinessException.of(400, "error.accounting.connectionIdRequired");
        }
        IntegrationConnection conn = connectionService.getByIdScoped(
                request.getConnectionId(), AccountingTenantContextHolder.requireTenantContext(), null);
        if (conn == null) {
            throw BusinessException.of(404, "error.accounting.connectionNotFound");
        }
        // externalCode/internalId の未送信と明示クリアを区別する（#604）。画面は常に
        // externalCode を送るため、画面で消した値は従来どおりクリアされる。
        mappingService.saveOrUpdateMapping(request.toEntity(), request.getPresentFields());
        return ApiResult.success(null);
    }

    @PostMapping("/mappings/{id}/verify")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> verifyMapping(@PathVariable("id") Long mappingId) {
        // R1-P1-06: 他tenantのマッピングは verify も不可 (404)
        // R4-R3: mappingId + current tenant をconnection JOIN付きの最初のSQLで解決する。
        // 照合失敗は未検証への差し戻しをcommitした後で例外にする（service内で投げるとロールバックされる）。
        ExternalMappingService.VerifyOutcome outcome = mappingService.verifyAndSnapshotMappingScoped(
                mappingId, AccountingTenantContextHolder.requireTenantContext());
        return switch (outcome) {
            case VERIFIED -> ApiResult.success(null);
            // 他tenant・不存在は404（#1191: HTTP 200 + 本文code 404にしない）
            case NOT_FOUND -> throw BusinessException.of(404, "error.accounting.mappingNotFound");
            case UNSUPPORTED_TYPE -> throw BusinessException.of(400, "error.accounting.mappingTypeUnsupported");
            case REJECTED -> {
                ExternalMapping mapping = mappingService.getById(mappingId);
                Object typeArg = mapping == null ? "-" : com.ses.service.accounting.AccountingMappingType
                        .parse(mapping.getObjectType()).<Object>map(t -> t).orElse("-");
                throw BusinessException.of(400, "error.accounting.mappingVerifyFailed", typeArg);
            }
        };
    }

    /** マッピング登録の選択肢1件。value がそのまま内部キー／外部システムIDになる。 */
    public record MappingOption(String value, String label) {}

    /**
     * freeeマスタを名前で選ぶための一覧（#1177、管理者のみ）。
     * 未接続・取得失敗は空を返し、画面は手入力へ倒す。
     */
    @GetMapping("/mappings/external-options")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<List<MappingOption>> listExternalMappingOptions(
            @RequestParam("connectionId") Long connectionId,
            @RequestParam("objectType") String objectType) {
        IntegrationConnection conn = connectionService.getByIdScoped(
                connectionId, AccountingTenantContextHolder.requireTenantContext(), null);
        if (conn == null) {
            throw BusinessException.of(404, "error.accounting.connectionNotFound");
        }
        if (com.ses.service.accounting.AccountingMappingType.parse(objectType).isEmpty()) {
            throw BusinessException.of(400, "error.accounting.mappingTypeUnsupported");
        }
        AccountingProvider provider = providerFactory.getProvider(conn);
        return ApiResult.success(provider.listMasters(conn, objectType).stream()
                .map(o -> new MappingOption(o.externalId(),
                        o.name() != null ? o.name() + " (" + o.externalId() + ")" : o.externalId()))
                .toList());
    }

    /**
     * 内部キーを名前で選ぶための一覧（#1177、管理者のみ）。
     * 顧客・BP会社は実在の会社から、勘定科目・税区分は送信ガードが参照する固定キーを返す。
     * 部門・原価センタは固定キーが無いため空（手入力）。
     */
    @GetMapping("/mappings/internal-options")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<List<MappingOption>> listInternalMappingOptions(
            @RequestParam("objectType") String objectType) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        switch (objectType == null ? "" : objectType) {
            case "CUSTOMER_PARTNER" -> {
                return ApiResult.success(customerService.page(
                                PageUtils.safePage(1, 1000),
                                new LambdaQueryWrapper<Customer>()
                                        .eq(Customer::getTenantId, tenantId)
                                        .orderByAsc(Customer::getCompanyName))
                        .getRecords().stream()
                        .map(c -> new MappingOption("CUST-" + c.getId(),
                                c.getCompanyName() + " (CUST-" + c.getId() + ")"))
                        .toList());
            }
            case "BP_PARTNER" -> {
                if (bpCompanyMapper == null) {
                    return ApiResult.success(List.of());
                }
                // m_bp_company.tenant_id は旧来の数値tenant（既定1）。数値でない会計tenantは1へ倒す。
                Long bpTenantId;
                try {
                    bpTenantId = Long.valueOf(tenantId);
                } catch (NumberFormatException e) {
                    bpTenantId = 1L;
                }
                return ApiResult.success(bpCompanyMapper.selectPage(
                                PageUtils.safePage(1, 1000),
                                new LambdaQueryWrapper<com.ses.entity.BpCompany>()
                                        .eq(com.ses.entity.BpCompany::getTenantId, bpTenantId)
                                        .orderByAsc(com.ses.entity.BpCompany::getLegalName))
                        .getRecords().stream()
                        .map(b -> new MappingOption("BP-" + b.getId(),
                                b.getLegalName() + " (BP-" + b.getId() + ")"))
                        .toList());
            }
            case "ACCOUNT_SALES" -> {
                return ApiResult.success(List.of(new MappingOption("SALES_DEFAULT", "SALES_DEFAULT")));
            }
            case "ACCOUNT_PURCHASE" -> {
                return ApiResult.success(List.of(new MappingOption("PURCHASE_DEFAULT", "PURCHASE_DEFAULT")));
            }
            case "ACCOUNT_EXPENSE" -> {
                return ApiResult.success(List.of(new MappingOption("EXPENSE_DEFAULT", "EXPENSE_DEFAULT")));
            }
            case "ACCOUNT_BANK_FEE" -> {
                return ApiResult.success(List.of(new MappingOption("BANK_FEE_DEFAULT", "BANK_FEE_DEFAULT")));
            }
            case "TAX_BANK_FEE" -> {
                return ApiResult.success(List.of(new MappingOption("TAX_BANK_FEE", "TAX_BANK_FEE")));
            }
            case "TAX_SALES_10" -> {
                return ApiResult.success(List.of(new MappingOption("TAX_10", "TAX_10")));
            }
            case "TAX_SALES_8" -> {
                return ApiResult.success(List.of(new MappingOption("TAX_8", "TAX_8")));
            }
            case "TAX_SALES_0" -> {
                return ApiResult.success(List.of(new MappingOption("TAX_0", "TAX_0")));
            }
            case "TAX_PURCHASE_10", "TAX_PURCHASE_8", "TAX_PURCHASE_0", "TAX_PURCHASE_10_T80", "TAX_PURCHASE_10_T70", "TAX_PURCHASE_10_T50", "TAX_PURCHASE_10_T30" -> {
                return ApiResult.success(List.of(new MappingOption(objectType, objectType)));
            }
            default -> {
                return ApiResult.success(List.of());
            }
        }
    }

    /** 使わなくなったマッピングの削除（#1177、管理者のみ。他tenantは404）。 */
    @DeleteMapping("/mappings/{id}")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> deleteMapping(@PathVariable("id") Long mappingId) {
        boolean deleted = mappingService.deleteMappingScoped(
                mappingId, AccountingTenantContextHolder.requireTenantContext());
        if (!deleted) {
            throw BusinessException.of(404, "error.accounting.mappingNotFound");
        }
        return ApiResult.success(null);
    }

    // === 3. ジョブ (Job) API ===

    @GetMapping("/jobs")
    public ApiResult<Page<IntegrationJob>> listJobs(
            @RequestParam(value = "current", defaultValue = "1") long current,
            @RequestParam(value = "size", defaultValue = "20") long size,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "jobType", required = false) String jobType,
            @RequestParam(value = "targetType", required = false) String targetType) {

        Page<IntegrationJob> page = PageUtils.safePage(current, size);
        String currentTenantId = AccountingTenantContextHolder.requireTenantContext();

        // マネージャーの組織スコープ境界適用 (design §5.2, R1-P1-06)。組織だけでなく対象も
        // 業務母集団で確かめる（#638）。帰属判定はSQLのEXISTSで、件数も同じ条件で数える。
        JobScope scope = jobScopeOrNull();
        if (scope != null) {
            return ApiResult.success(integrationJobMapper.selectScopedPage(page, currentTenantId,
                    blankToNull(status), blankToNull(jobType), blankToNull(targetType),
                    scope.organizationIds(), scope.directUserIds(), scope.asOf()));
        }

        LambdaQueryWrapper<IntegrationJob> wrapper = new LambdaQueryWrapper<IntegrationJob>()
                .orderByDesc(IntegrationJob::getId);
        if (currentTenantId != null && !currentTenantId.isBlank()) {
            wrapper.eq(IntegrationJob::getTenantId, currentTenantId);
        }
        if (status != null && !status.isBlank()) {
            wrapper.eq(IntegrationJob::getStatus, status);
        }
        if (jobType != null && !jobType.isBlank()) {
            wrapper.eq(IntegrationJob::getJobType, jobType);
        }
        if (targetType != null && !targetType.isBlank()) {
            wrapper.eq(IntegrationJob::getTargetType, targetType);
        }
        return ApiResult.success(jobService.page(page, wrapper));
    }

    @GetMapping("/jobs/{id}")
    public ApiResult<IntegrationJobDetailDto> getJobDetail(@PathVariable("id") Long jobId) {
        String currentTenantId = AccountingTenantContextHolder.requireTenantContext();
        JobScope scope = jobScopeOrNull();
        IntegrationJob job;
        if (scope != null) {
            // 一覧とまったく同じ境界条件。範囲外・帰属不明は存在しない扱いにする。
            job = integrationJobMapper.selectScopedById(jobId, currentTenantId,
                    scope.organizationIds(), scope.directUserIds(), scope.asOf());
        } else {
            LambdaQueryWrapper<IntegrationJob> query = new LambdaQueryWrapper<IntegrationJob>()
                    .eq(IntegrationJob::getId, jobId);
            if (currentTenantId != null && !currentTenantId.isBlank()) {
                query.eq(IntegrationJob::getTenantId, currentTenantId);
            }
            job = jobService.getOne(query);
        }
        if (job == null) {
            throw BusinessException.of(404, "error.accounting.jobNotFound");
        }
        List<IntegrationJobEvent> events = jobService.listEvents(jobId);
        return ApiResult.success(new IntegrationJobDetailDto(job, events));
    }

    @PostMapping("/jobs/{id}/retry")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> retryJob(@PathVariable("id") Long jobId) {
        LambdaQueryWrapper<IntegrationJob> query = new LambdaQueryWrapper<IntegrationJob>()
                .eq(IntegrationJob::getId, jobId);
        String currentTenantId = AccountingTenantContextHolder.requireTenantContext();
        if (currentTenantId != null && !currentTenantId.isBlank()) {
            query.eq(IntegrationJob::getTenantId, currentTenantId);
        }
        IntegrationJob job = jobService.getOne(query);
        if (job == null) {
            throw BusinessException.of(404, "error.accounting.jobNotFound");
        }

        jobService.resetForManualRetry(jobId);
        return ApiResult.success(null);
    }

    @PostMapping("/jobs/{id}/cancel")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> cancelJob(@PathVariable("id") Long jobId,
                                     @RequestParam(value = "reason", defaultValue = "REASON_CLIENT_CANCEL") String reason) {
        LambdaQueryWrapper<IntegrationJob> query = new LambdaQueryWrapper<IntegrationJob>()
                .eq(IntegrationJob::getId, jobId);
        String currentTenantId = AccountingTenantContextHolder.requireTenantContext();
        if (currentTenantId != null && !currentTenantId.isBlank()) {
            query.eq(IntegrationJob::getTenantId, currentTenantId);
        }
        IntegrationJob job = jobService.getOne(query);
        if (job == null) {
            throw BusinessException.of(404, "error.accounting.jobNotFound");
        }

        // P1-11: 取消理由は機械可読コード (design §8.3)。未知・日本語入力は REASON_OTHER へ正規化
        jobService.cancelJob(jobId, normalizeCancelReason(reason));
        return ApiResult.success(null);
    }

    /** 取消理由コードの完全 allow-list (design §8.3)。これ以外は REASON_OTHER へ正規化。 */
    private static final java.util.Set<String> CANCEL_REASON_CODES = java.util.Set.of(
            "REASON_CLIENT_CANCEL", "REASON_AMOUNT_CORRECTION", "REASON_DUPLICATE", "REASON_DISPUTE", "REASON_OTHER");

    private static String normalizeCancelReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "REASON_CLIENT_CANCEL";
        }
        String trimmed = reason.trim();
        return CANCEL_REASON_CODES.contains(trimmed) ? trimmed : "REASON_OTHER";
    }

    // === 4. 送信プレビュー API ===

    /*
     * プレビューは送信ジョブと同じ標準DTO（照合済みマッピングの外部IDを反映）と、必要マッピングの状態を返す。
     * 以前は勘定科目・税区分を固定値で組み立てていたため、実際に送る内容と一致しなかった。
     */

    @GetMapping("/preview/sales-invoice/{invoiceId}")
    public ApiResult<AccountingSendPreviewDto<CanonicalSalesInvoice>> previewSalesInvoice(@PathVariable("invoiceId") Long invoiceId) {
        // R1-P1-06: 組織条件を最初のSQLへ適用 (権限外IDは 404)
        java.util.Set<Long> allowedOrgIds = allowedOrgIdsOrNull();
        Invoice invoice = allowedOrgIds != null
                ? invoiceMapper.selectForPreviewScoped(invoiceId, new java.util.ArrayList<>(allowedOrgIds))
                : invoiceService.getById(invoiceId);
        if (invoice == null) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }
        // 原価センタ／担当営業の所属で入った請求書も、他の一覧と同じ業務母集団を必要条件にする（#638）。
        if (allowedOrgIds != null
                && !organizationScopeService.allowedInvoiceIds(java.time.LocalDate.now()).contains(invoice.getId())) {
            throw BusinessException.of(404, "error.invoice.notFound");
        }
        return ApiResult.success(salesIntegrationService.previewSalesSync(invoice.getId()));
    }

    @GetMapping("/preview/bp-purchase/{bpPaymentId}")
    public ApiResult<AccountingSendPreviewDto<CanonicalPurchaseDeal>> previewBpPurchase(@PathVariable("bpPaymentId") Long bpPaymentId) {
        // R1-P1-06: 組織条件を最初のSQLへ適用 (権限外IDは 404)
        java.util.Set<Long> allowedOrgIds = allowedOrgIdsOrNull();
        BpPayment bp = allowedOrgIds != null
                ? bpPaymentMapper.selectForPreviewScoped(bpPaymentId, new java.util.ArrayList<>(allowedOrgIds))
                : bpPaymentMapper.selectByIdForTenant(bpPaymentId, AccountingTenantContextHolder.requireTenantContext());
        if (bp == null) {
            throw BusinessException.of(404, "error.accounting.bpPaymentNotFound");
        }
        if (allowedOrgIds != null) {
            com.ses.entity.WorkRecord workRecord = workRecordMapper == null || bp.getWorkRecordId() == null
                    ? null : workRecordMapper.selectById(bp.getWorkRecordId());
            if (workRecord == null || !organizationScopeService
                    .allowedContractIds(java.time.LocalDate.now()).contains(workRecord.getContractId())) {
                throw BusinessException.of(404, "error.accounting.bpPaymentNotFound");
            }
        }
        return ApiResult.success(purchaseIntegrationService.previewBpPurchaseSync(bp.getId()));
    }

    @GetMapping("/preview/expense/{expenseRequestId}")
    public ApiResult<AccountingSendPreviewDto<CanonicalExpenseDeal>> previewExpense(@PathVariable("expenseRequestId") Long expenseRequestId) {
        // R1-P1-06: 組織条件を最初のSQLへ適用 (UNKNOWN履歴はfail-closed、権限外IDは 404)
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        java.util.Set<Long> allowedOrgIds = allowedOrgIdsOrNull();
        ExpenseRequest exp = allowedOrgIds != null
                ? expenseRequestMapper.selectForPreviewScoped(expenseRequestId,
                new java.util.ArrayList<>(allowedOrgIds), tenantId)
                : expenseRequestMapper.selectByIdForTenant(expenseRequestId, tenantId);
        if (exp == null) {
            throw BusinessException.of(404, "error.accounting.expenseNotFound");
        }
        Engineer eng = exp.getEngineerId() != null
                ? engineerMapper.selectByIdForTenant(exp.getEngineerId(), tenantId) : null;
        if (exp.getEngineerId() != null && eng == null) {
            throw BusinessException.of(404, "error.accounting.expenseNotFound");
        }
        return ApiResult.success(purchaseIntegrationService.previewExpenseSync(exp.getId()));
    }

    /** 送信プレビューの対象候補。 */
    public record SendCandidate(Long id, String no, String name, java.math.BigDecimal amount,
                                String date, String status) {}

    private static final int SEND_CANDIDATE_LIMIT = 200;

    /**
     * BP仕入・要員経費の送信候補（送信可能ステータスのもの、新しい順に最大200件）。
     * 送信操作と同じく管理者のみ。売上請求の候補は既存の請求書一覧APIを使う。
     */
    @GetMapping("/send-candidates")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<List<SendCandidate>> listSendCandidates(@RequestParam("kind") String kind) {
        if ("purchase".equals(kind)) {
            // BP支払はtenant列を持たないため、工数実績→契約→顧客のownershipで現在tenantへ限定する
            String tenantId = AccountingTenantContextHolder.requireTenantContext();
            List<BpPayment> payments = bpPaymentMapper.selectSendCandidatesForTenant(tenantId, SEND_CANDIDATE_LIMIT);
            return ApiResult.success(payments.stream()
                    .map(p -> new SendCandidate(p.getId(), "BP-PAY-" + p.getId(),
                            p.getPayeeCompanyName() != null ? p.getPayeeCompanyName() : p.getBpCompanyNameSnapshot(),
                            // 一覧だけ税抜だとプレビューの税込額と食い違うため、送信と同じ解決で税込にする（#1565）
                            bpAmounts().resolve(p).taxInclusiveAmount(), null, p.getStatus()))
                    .toList());
        }
        if ("expense".equals(kind)) {
            String tenantId = AccountingTenantContextHolder.requireTenantContext();
            return ApiResult.success(expenseRequestMapper.selectApprovedByTenant(tenantId, SEND_CANDIDATE_LIMIT).stream()
                    .map(e -> new SendCandidate(e.getId(),
                            e.getExpenseNo() != null ? e.getExpenseNo() : "EX-" + e.getId(),
                            e.getCategory(), e.getAmount(),
                            e.getExpenseDate() != null ? e.getExpenseDate().toString() : null, e.getStatus()))
                    .toList());
        }
        throw BusinessException.of(400, "error.accounting.unknownSendKind");
    }

    // === 5. 手動連携トリガー API (管理者のみ) ===

    @PostMapping("/sync/sales-invoice/{invoiceId}")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<IntegrationJob> triggerSalesSync(@PathVariable("invoiceId") Long invoiceId) {
        Long actorId = resolveActorId();
        IntegrationJob job = salesIntegrationService.triggerSalesSync(invoiceId, actorId);
        return ApiResult.success(job);
    }

    @PostMapping("/cancel/sales-invoice/{invoiceId}")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<IntegrationJob> triggerSalesCancel(@PathVariable("invoiceId") Long invoiceId,
                                                        @RequestParam(value = "reason", required = false) String reason) {
        Long actorId = resolveActorId();
        IntegrationJob job = salesIntegrationService.triggerSalesCancel(invoiceId, reason, actorId);
        return ApiResult.success(job);
    }

    /**
     * 連携ジョブ一覧から、送信済みのfreee売上取引を取消する。
     * 取消対象は「その請求書の最新の成功した送信ジョブ」に限る。取消→再送信の後に古い行から操作すると、
     * 請求書単位の取消APIは最新の取引を消してしまうため、行と取引の対応をここで確かめる。
     */
    @PostMapping("/jobs/{id}/cancel-deal")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<IntegrationJob> cancelSyncedSalesDeal(@PathVariable("id") Long jobId,
                                                           @RequestParam(value = "reason", required = false) String reason) {
        IntegrationJob job = jobService.getOne(new LambdaQueryWrapper<IntegrationJob>()
                .eq(IntegrationJob::getId, jobId)
                .eq(IntegrationJob::getTenantId, AccountingTenantContextHolder.requireTenantContext()));
        if (job == null) {
            throw BusinessException.of(404, "error.accounting.jobNotFound");
        }
        if (!"SALES_INVOICE_SYNC".equals(job.getJobType()) || !"SUCCEEDED".equals(job.getStatus())
                || job.getExternalId() == null) {
            throw BusinessException.of(400, "error.accounting.dealNotCancellable");
        }
        IntegrationJob latest = jobService.getLatestJob("INVOICE", job.getTargetId(), "SALES_INVOICE_SYNC");
        if (latest == null || !latest.getId().equals(job.getId())) {
            throw BusinessException.of(409, "error.accounting.notLatestDeal");
        }
        return ApiResult.success(salesIntegrationService.triggerSalesCancel(job.getTargetId(), reason, resolveActorId()));
    }

    @PostMapping("/sync/bp-purchase/{bpPaymentId}")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<IntegrationJob> triggerBpPurchaseSync(@PathVariable("bpPaymentId") Long bpPaymentId) {
        Long actorId = resolveActorId();
        IntegrationJob job = purchaseIntegrationService.triggerBpPurchaseSync(bpPaymentId, actorId);
        return ApiResult.success(job);
    }

    @PostMapping("/sync/payment/{bpPaymentId}")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<IntegrationJob> triggerPaymentSync(@PathVariable("bpPaymentId") Long bpPaymentId) {
        Long actorId = resolveActorId();
        IntegrationJob job = purchaseIntegrationService.triggerPaymentSync(bpPaymentId, actorId);
        return ApiResult.success(job);
    }

    @PostMapping("/sync/expense/{expenseRequestId}")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<IntegrationJob> triggerExpenseSync(@PathVariable("expenseRequestId") Long expenseRequestId) {
        Long actorId = resolveActorId();
        IntegrationJob job = purchaseIntegrationService.triggerExpenseSync(expenseRequestId, actorId);
        return ApiResult.success(job);
    }

    // === 6. 月次照合 (Reconciliation) API ===

    @GetMapping("/reconciliation")
    public ApiResult<com.ses.dto.accounting.AccountingReconciliationSummaryDto> getReconciliation(
            @RequestParam(value = "month", required = false) String month) {
        return ApiResult.success(reconciliationService.reconcileMonth(month));
    }

    @PostMapping("/reconciliation/ignore")
    @PreAuthorize("hasRole('管理者')")
    public ApiResult<Void> ignoreDiscrepancy(
            @RequestBody IgnoreRequest request) {
        Long actorId = resolveActorId();
        reconciliationService.ignoreDiscrepancy(
                request.month(),
                request.category(),
                request.externalDealId(),
                request.internalId(),
                request.reason(),
                actorId
        );
        return ApiResult.success(null);
    }

    /**
     * 対象月の請求・BP支払・経費の仕訳CSV（#1179、管理者のみ）。
     * freeeを使わない会社向け。全社の金額を含むためマネージャーのscope閲覧とは分ける。
     */
    @GetMapping("/csv-export")
    @PreAuthorize("hasRole('管理者')")
    public org.springframework.http.ResponseEntity<byte[]> exportCsv(
            @RequestParam("month") String month) {
        if (csvExportService == null) {
            throw new BusinessException(500, "CSV出力が利用できません");
        }
        String csv = csvExportService.exportMonthCsv(month);
        return org.springframework.http.ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=accounting-" + month + ".csv")
                .contentType(org.springframework.http.MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body((com.ses.common.util.CsvUtils.UTF8_BOM + csv)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public record IgnoreRequest(String month, String category, String externalDealId, Long internalId, String reason) {}

    public record IntegrationJobDetailDto(IntegrationJob job, List<IntegrationJobEvent> events) {}
}
