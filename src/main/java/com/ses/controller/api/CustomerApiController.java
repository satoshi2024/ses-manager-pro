package com.ses.controller.api;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.common.result.ApiResult;
import com.ses.common.util.PageUtils;
import com.ses.dto.customer.CustomerSummaryDto;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Project;
import com.ses.entity.Proposal;
import com.ses.entity.SalesActivity;
import com.ses.service.ContractService;
import com.ses.service.CustomerService;
import com.ses.service.ProjectService;
import com.ses.service.ProposalService;
import com.ses.service.SalesActivityService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.TenantOwnershipResolver;
import lombok.RequiredArgsConstructor;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 顧客APIコントローラー
 */
@RestController
@RequestMapping("/api/customers")
@RequiredArgsConstructor
public class CustomerApiController {

    private final CustomerService customerService;
    private final ProjectService projectService;
    private final ProposalService proposalService;
    private final ContractService contractService;
    private final SalesActivityService salesActivityService;
    private final com.ses.service.security.DataScopeService dataScopeService;
    private final com.ses.service.security.OrganizationScopeService organizationScopeService;
    private final com.ses.service.security.AuthorizationService authorizationService;
    private final TenantOwnershipResolver tenantOwnershipResolver;
    private final com.ses.mapper.ProjectMapper projectMapper;
    private final com.ses.mapper.ContractMapper contractMapper;

    /** 法人はpayloadではなくsecurity/org contextからのみ注入する。境界依存が無い場合もfail-closedする。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    /** 主担当表示用（#210）。sliceテスト等で未配線の場合は旧列のまま返す。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.CustomerContactMapper customerContactMapper;

    /** CRM担当者の連絡先を返すかどうかの判定用。未配線の場合は安全側（旧列のまま）に倒す。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.CrmScopeService crmScopeService;

    /**
     * 顧客一覧（ページネーション）
     */
    @GetMapping
    public ApiResult<Page<Customer>> page(
            @RequestParam(defaultValue = "1") long current,
            @RequestParam(defaultValue = "10") long size,
            @RequestParam(required = false) String companyName,
            @RequestParam(required = false) String commercialFlow,
            @RequestParam(required = false) String trustLevel) {

        // A7-11: PageUtils.safePage で size<=0 の全件取得と上限超過を防ぐ
        Page<Customer> page = PageUtils.safePage(current, size);
        // データスコープ: 営業ロール制限時は担当顧客のみ。
        String tenantId = currentTenant();
        java.util.Set<Long> allowed = effectiveCustomerIds(tenantId);
        Page<Customer> result = customerService.pageForTenant(page, tenantId, allowed,
                companyName, commercialFlow, trustLevel);
        fillPrimaryContacts(result.getRecords(), tenantId);
        result.getRecords().forEach(this::maskLegacyContact);
        return ApiResult.success(result);
    }

    /**
     * ドロップダウン用顧客一覧（軽量化）
     */
    @GetMapping("/options")
    public ApiResult<List<com.ses.dto.common.OptionDto>> getOptions() {
        String tenantId = currentTenant();
        java.util.Set<Long> allowed = effectiveCustomerIds(tenantId);
        return ApiResult.success(com.ses.common.util.CustomerOptionLabels.toOptions(
                tenantOwnershipResolver.selectCustomers(tenantId, allowed, null)));
    }

    /**
     * 同じ会社名の顧客（#1790）。空白・全角半角・大文字小文字の違いは同じ名前とみなす。
     * 登録は止めず、画面が確認を出すために使う。閲覧できる顧客だけを返す。
     */
    @GetMapping("/duplicates")
    public ApiResult<List<com.ses.dto.common.OptionDto>> duplicates(
            @RequestParam String companyName, @RequestParam(required = false) Long excludeId) {
        String key = com.ses.common.util.CrmNormalize.companyKey(companyName);
        if (key == null) return ApiResult.success(List.of());
        String tenantId = currentTenant();
        return ApiResult.success(tenantOwnershipResolver
                .selectCustomers(tenantId, effectiveCustomerIds(tenantId), null).stream()
                .filter(c -> !c.getId().equals(excludeId))
                .filter(c -> key.equals(com.ses.common.util.CrmNormalize.companyKey(c.getCompanyName())))
                .limit(20)
                .map(com.ses.common.util.CustomerOptionLabels::toDistinguishedOption)
                .collect(Collectors.toList()));
    }

    /**
     * 顧客詳細
     */
    @GetMapping("/{id}")
    public ApiResult<Customer> getById(@PathVariable Long id) {
        String tenantId = currentTenant();
        java.util.Set<Long> allowed = effectiveCustomerIds(tenantId);
        if (!allowed.contains(id)) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        var entity = tenantOwnershipResolver.selectCustomer(tenantId, id);
        if (entity == null) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        fillPrimaryContacts(List.of(entity), tenantId);
        maskLegacyContact(entity);
        return ApiResult.success(entity);
    }

    /**
     * 顧客登録
     */
    @PostMapping
    public ApiResult<Boolean> save(@Valid @RequestBody com.ses.dto.customer.CustomerSaveDto customerDto) {
        Customer customer = new Customer();
        org.springframework.beans.BeanUtils.copyProperties(customerDto, customer);
        clearLegacyContactWrite(customer);
        requireLegalEntityContext().ifPresent(ctx -> customer.setLegalEntityId(ctx.requireCurrentLegalEntityId()));
        com.ses.common.util.EntityProtectUtil.protectForCreate(customer);
        if (org.springframework.util.StringUtils.hasText(customerDto.getContactPerson())
                || org.springframework.util.StringUtils.hasText(customerDto.getContactPhone())) {
            // 担当者は顧客の旧列ではなく担当者（主担当）として登録する。
            return ApiResult.success(customerService.saveWithPrimaryContact(
                    customer, customerDto.getContactPerson(), customerDto.getContactPhone()));
        }
        return ApiResult.success(customerService.save(customer));
    }

    /**
     * 顧客更新
     */
    @PutMapping("/{id}")
    public ApiResult<Boolean> update(@PathVariable Long id, @Valid @RequestBody com.ses.dto.customer.CustomerSaveDto customerDto) {
        Customer customer = new Customer();
        org.springframework.beans.BeanUtils.copyProperties(customerDto, customer);
        clearLegacyContactWrite(customer);
        customer.setId(id);
        String tenantId = currentTenant();
        java.util.Set<Long> allowed = effectiveCustomerIds(tenantId);
        if (allowed != null && !allowed.contains(id)) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        dataScopeService.assertAllowedCustomer(id);
        Customer existing = customerService.getById(id);
        if (existing == null) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        // 旧クライアントが送付方法を未送信でも、NOT NULL列をnullで上書きしない。
        if (customer.getDeliveryPreference() == null || customer.getDeliveryPreference().isBlank()) {
            customer.setDeliveryPreference(existing.getDeliveryPreference());
        }
        // 基本契約（#826）は未送信の部分更新で消さない（明示 null は NULL 保存）。
        if (!customerDto.getPresentBasicContractFields().contains("basicContractName")) {
            customer.setBasicContractName(existing.getBasicContractName());
        }
        if (!customerDto.getPresentBasicContractFields().contains("basicContractDate")) {
            customer.setBasicContractDate(existing.getBasicContractDate());
        }
        requireLegalEntityContext().ifPresent(ctx -> {
            ctx.assertCurrent(existing.getLegalEntityId());
            customer.setLegalEntityId(existing.getLegalEntityId());
        });
        customerService.updateWithOptimisticLock(customer);
        return ApiResult.success(true);
    }

    private java.util.Optional<com.ses.service.security.LegalEntityContextService> requireLegalEntityContext() {
        if (legalEntityContextService == null) {
            throw com.ses.common.exception.BusinessException.of(503, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        return java.util.Optional.of(legalEntityContextService);
    }

    /**
     * 顧客削除
     */
    @DeleteMapping("/{id}")
    public ApiResult<Boolean> delete(@PathVariable Long id, @RequestParam Integer version) {
        String tenantId = currentTenant();
        java.util.Set<Long> allowed = effectiveCustomerIds(tenantId);
        if (!allowed.contains(id)) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        dataScopeService.assertAllowedCustomer(id);
        boolean success = customerService.removeById(id, version);
        if (!success) throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        return ApiResult.success(true);
    }

    /**
     * 実績サマリ
     */
    @GetMapping("/{id}/summary")
    public ApiResult<CustomerSummaryDto> getSummary(@PathVariable Long id) {
        String tenantId = currentTenant();
        java.util.Set<Long> allowed = effectiveCustomerIds(tenantId);
        if (!allowed.contains(id)) {
            throw com.ses.common.exception.BusinessException.of(404, "error.scope.notFound");
        }
        dataScopeService.assertAllowedCustomer(id);

        CustomerSummaryDto dto = new CustomerSummaryDto();

        // 案件数
        // The validated customer is resolved again by the ownership SQL before aggregation.
        List<Long> projectIds = projectMapper.selectIdsByCustomerAndTenant(id, tenantId);
        long projectCount = projectIds.size();
        dto.setProjectCount(projectCount);

        // 稼動中契約数
        long activeContractCount = contractMapper.countByCustomerAndTenant(id, tenantId, "稼動中");
        dto.setActiveContractCount(activeContractCount);

        // 要フォロー活動数
        long pendingFollowUpCount = salesActivityService.count(new LambdaQueryWrapper<SalesActivity>()
                .eq(SalesActivity::getCustomerId, id)
                .le(SalesActivity::getNextActionDate, LocalDate.now())
                .eq(SalesActivity::getCompletedFlag, 0));
        dto.setPendingFollowUpCount(pendingFollowUpCount);

        // 提案関連
        if (projectIds.isEmpty()) {
            dto.setProposalCount(0L);
            dto.setWonCount(0L);
            dto.setWinRate(null);
        } else {
            long proposalCount = proposalService.count(new LambdaQueryWrapper<Proposal>()
                    .in(Proposal::getProjectId, projectIds));
            dto.setProposalCount(proposalCount);

            long wonCount = proposalService.count(new LambdaQueryWrapper<Proposal>()
                    .in(Proposal::getProjectId, projectIds)
                    .eq(Proposal::getStatus, "成約"));
            dto.setWonCount(wonCount);

            long lostCount = proposalService.count(new LambdaQueryWrapper<Proposal>()
                    .in(Proposal::getProjectId, projectIds)
                    .eq(Proposal::getStatus, "見送り"));

            if (wonCount + lostCount == 0) {
                dto.setWinRate(null);
            } else {
                dto.setWinRate((double) wonCount / (wonCount + lostCount));
            }
        }

        return ApiResult.success(dto);
    }

    private java.util.Set<Long> effectiveCustomerIds(String tenantId) {
        java.util.Set<Long> ownedIds = tenantOwnershipResolver.resolveCustomerIds(tenantId);
        java.util.Set<Long> dataIds = dataScopeService.isScoped()
                ? dataScopeService.allowedCustomerIds() : null;
        java.util.Set<Long> result = new java.util.HashSet<>(ownedIds);
        if (organizationScopeService.hasFullAccess()) {
            if (dataIds != null) result.retainAll(dataIds);
            return result;
        }
        java.util.Set<Long> scoped = organizationScopeService.intersectWithDataScope(
                organizationScopeService.allowedCustomerIds(java.time.LocalDate.now()), dataIds);
        if (scoped == null) return result;
        result.retainAll(scoped);
        return result;
    }

    private String currentTenant() {
        return AccountingTenantContextHolder.requireTenantContext();
    }


    /**
     * 一覧・詳細の担当者／電話番号は、旧列ではなく顧客担当者の主担当を表示する（#210）。
     * 旧列は主担当が未登録の顧客の互換表示として残す。PIIマスクは呼び出し側でこの後に適用する。
     *
     * <p>CRM担当者の連絡先は {@code /api/customers/{id}/contacts} と同じく crm 権限の内側だけに返す
     * （design §6.2。HR等CRM母集団の外のロールには旧列の互換表示のままにする）。
     * 主担当（primary_flag=1）がいない場合は先頭の担当者へ暗黙fallbackせず（design §6.1）、
     * 上書きは値がある項目だけにして主担当側のnullで旧列を消さない。
     */
    private void fillPrimaryContacts(List<Customer> customers, String tenantId) {
        if (customerContactMapper == null || customers == null || customers.isEmpty()) return;
        if (crmScopeService == null || !crmScopeService.canUseCrm()) return;
        List<Long> ids = customers.stream().map(Customer::getId).filter(java.util.Objects::nonNull).toList();
        if (ids.isEmpty()) return;
        java.util.Map<Long, com.ses.entity.CustomerContact> primaryByCustomer = new java.util.HashMap<>();
        for (com.ses.entity.CustomerContact contact : customerContactMapper
                .selectActiveForCustomersForTenant(ids, tenantId, LocalDate.now())) {
            if (contact.getPrimaryFlag() == null || contact.getPrimaryFlag() != 1) continue;
            primaryByCustomer.putIfAbsent(contact.getCustomerId(), contact);
        }
        for (Customer customer : customers) {
            com.ses.entity.CustomerContact contact = primaryByCustomer.get(customer.getId());
            if (contact == null) continue;
            if (contact.getName() != null) customer.setContactPerson(contact.getName());
            if (contact.getPhone() != null) customer.setContactPhone(contact.getPhone());
            if (contact.getEmail() != null) customer.setContactEmail(contact.getEmail());
        }
    }

    /** 旧contact_*列は移行後の互換表示専用。新規書込み経路へ流さない。 */
    private void clearLegacyContactWrite(Customer customer) {
        customer.setContactPerson(null);
        customer.setContactEmail(null);
        customer.setContactPhone(null);
    }

    /** 既存列を返す必要がある旧画面でも、連絡先APIと同じPIIマスク規則を適用する。 */
    private void maskLegacyContact(Customer customer) {
        if (customer == null || canViewPii()) return;
        customer.setContactEmail(maskEmail(customer.getContactEmail()));
        customer.setContactPhone(maskPhone(customer.getContactPhone()));
    }

    private String maskEmail(String value) {
        if (value == null || value.isBlank()) return value;
        int at = value.indexOf('@');
        return at > 1 ? value.charAt(0) + "***" + value.substring(at) : "***";
    }

    private String maskPhone(String value) {
        if (value == null || value.isBlank()) return value;
        return value.length() <= 4 ? "***" : "***" + value.substring(value.length() - 4);
    }

    private boolean canViewPii() {
        return authorizationService.isAllowed(
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication(),
                "customer.pii.view");
    }
}
