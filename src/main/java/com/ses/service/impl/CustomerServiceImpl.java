package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Invoice;
import com.ses.entity.Project;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.service.CustomerService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.TenantOwnershipResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.Serializable;
import java.util.Set;

/**
 * 顧客サービス実装クラス
 */
@Service
@RequiredArgsConstructor
public class CustomerServiceImpl extends ServiceImpl<CustomerMapper, Customer> implements CustomerService {

    private final ProjectMapper projectMapper;
    private final ContractMapper contractMapper;
    private final InvoiceMapper invoiceMapper;
    private final TenantOwnershipResolver tenantOwnershipResolver;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.AuditLogService auditLogService;

    /** 帳簿に関わる変更前後の記録（#1579）。会計帳簿のスイッチが OFF なら何もしない。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlBusinessMasterHistoryRecorder masterHistoryRecorder;

    /** すべての通常顧客作成を権威法人へ束縛する。payloadのlegalEntityIdは無視する。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean save(Customer entity) {
        if (entity == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        normalizeBillingTerms(entity);
        assertBankOverrideChangeAllowed(null, entity);
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        entity.setTenantId(tenantId);
        entity.setLegalEntityId(legalEntityContextService.requireCurrentLegalEntityId());
        // 登録者は必ずログイン中の利用者にする（画面から受け取った値は使わない。#1599）。
        entity.setCreatedBy(com.ses.common.util.SecurityUtils.currentUserId());
        boolean saved = super.save(entity);
        auditBankOverrideChange(null, entity);
        if (saved && masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
            masterHistoryRecorder.customer(null, entity);
        }
        return saved;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.CustomerContactService customerContactService;

    /** 削除前の商機の確認（#1594）。テストslice互換のため任意注入。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.OpportunityMapper opportunityMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean saveWithPrimaryContact(Customer customer, String contactName, String contactPhone) {
        boolean hasName = org.springframework.util.StringUtils.hasText(contactName);
        if (!hasName && org.springframework.util.StringUtils.hasText(contactPhone)) {
            throw BusinessException.of(400, "error.customer.validation.contactPersonRequired");
        }
        boolean saved = save(customer);
        if (saved && hasName) {
            if (customerContactService == null) {
                throw new IllegalStateException("CustomerContactService が未配線です");
            }
            customerContactService.createInitialPrimary(customer.getId(), contactName, contactPhone);
        }
        return saved;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateById(Customer entity) {
        if (entity == null || entity.getId() == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        Customer current = getById(entity.getId());
        if (current == null || current.getLegalEntityId() == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        legalEntityContextService.assertCurrent(current.getLegalEntityId());
        if (entity.getLegalEntityId() != null) {
            legalEntityContextService.assertSame(entity.getLegalEntityId(), current.getLegalEntityId());
        }
        entity.setLegalEntityId(current.getLegalEntityId());
        normalizeBillingTerms(entity);
        assertBankOverrideChangeAllowed(current, entity);
        boolean updated = super.updateById(entity);
        auditBankOverrideChange(current, entity);
        if (updated && masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
            masterHistoryRecorder.customer(current, getById(entity.getId()));
        }
        return updated;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean updateWithOptimisticLock(Customer customer) {
        if (customer == null || customer.getId() == null || customer.getVersion() == null) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Customer current = tenantOwnershipResolver.selectCustomer(tenantId, customer.getId());
        if (current == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (legalEntityContextService == null || current.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(current.getLegalEntityId());
        // 法人変更は常に拒否し、保存済みの値をcanonicalとする。
        legalEntityContextService.assertSame(current.getLegalEntityId(), customer.getLegalEntityId());
        customer.setLegalEntityId(current.getLegalEntityId());
        normalizeBillingTerms(customer);
        assertBankOverrideChangeAllowed(current, customer);
        if (baseMapper.updateByIdForTenant(customer, tenantId, customer.getVersion()) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        auditBankOverrideChange(current, customer);
        if (masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
            masterHistoryRecorder.customer(current, tenantOwnershipResolver.selectCustomer(tenantId, customer.getId()));
        }
        return true;
    }

    /**
     * 支払サイト・既定件名・振込先上書き（#824）の正規化と検証。
     * 締め日・支払日は 1〜31 または 99（月末）、支払月は締め月から 0〜12 か月。
     * 空文字は NULL（未設定＝全体ルール／発行法人の既定口座）へ倒す。
     * DTO を経由しない保存経路でも不正な支払サイトを落とさないための最終ガード。
     */
    static void normalizeBillingTerms(Customer customer) {
        if (customer == null) {
            return;
        }
        assertPaymentDay(customer.getPaymentClosingDay());
        assertPaymentDay(customer.getPaymentDay());
        Integer offset = customer.getPaymentMonthOffset();
        if (offset != null && (offset < 0 || offset > 12)) {
            throw BusinessException.of(400, "error.customer.validation.paymentMonthOffsetInvalid");
        }
        // 支払月と支払日は対で設定する（片方だけでは全体ルールへ黙って戻さない）。
        if ((offset == null) != (customer.getPaymentDay() == null)) {
            throw BusinessException.of(400, "error.customer.validation.paymentSitePairInvalid");
        }
        customer.setDefaultSubject(trimToNull(customer.getDefaultSubject()));
        // 基本契約（#826）も空文字は NULL（未設定）へ倒す。
        customer.setBasicContractName(trimToNull(customer.getBasicContractName()));
        customer.setBankNameOverride(trimToNull(customer.getBankNameOverride()));
        customer.setBranchNameOverride(trimToNull(customer.getBranchNameOverride()));
        customer.setAccountTypeOverride(trimToNull(customer.getAccountTypeOverride()));
        customer.setAccountNumberOverride(trimToNull(customer.getAccountNumberOverride()));
        customer.setAccountHolderKanaOverride(trimToNull(customer.getAccountHolderKanaOverride()));
        // 上書きがある場合は銀行名・口座番号を必須とし、口座番号の形式も検査する
        // （発行法人の既定口座と混ざった実在しない組合せを印字しないため）。
        boolean hasOverride = customer.getBankNameOverride() != null
                || customer.getBranchNameOverride() != null
                || customer.getAccountTypeOverride() != null
                || customer.getAccountNumberOverride() != null
                || customer.getAccountHolderKanaOverride() != null;
        if (hasOverride && (customer.getBankNameOverride() == null
                || customer.getAccountNumberOverride() == null
                || !customer.getAccountNumberOverride().matches("[0-9-]+"))) {
            throw BusinessException.of(400, "error.customer.validation.bankOverrideInvalid");
        }
    }

    /**
     * 振込先上書きは請求書の入金先そのものなので、変更は管理者のみに限る
     * （顧客編集権限だけでは変えられない。入金先すり替え防止）。
     * 値が変わらない保存（通常の顧客編集で既存上書きをそのまま送る場合）は通す。
     */
    static void assertBankOverrideChangeAllowed(Customer current, Customer next) {
        if (bankOverrideEquals(current, next)) {
            return;
        }
        if (!com.ses.common.constant.StatusConstants.ROLE_ADMIN.equals(
                com.ses.common.util.SecurityUtils.currentRole())) {
            throw BusinessException.of(403, "error.customer.validation.bankOverrideAdminOnly");
        }
    }

    private static boolean bankOverrideEquals(Customer a, Customer b) {
        return java.util.Objects.equals(a == null ? null : a.getBankNameOverride(),
                        b == null ? null : b.getBankNameOverride())
                && java.util.Objects.equals(a == null ? null : a.getBranchNameOverride(),
                        b == null ? null : b.getBranchNameOverride())
                && java.util.Objects.equals(a == null ? null : a.getAccountTypeOverride(),
                        b == null ? null : b.getAccountTypeOverride())
                && java.util.Objects.equals(a == null ? null : a.getAccountNumberOverride(),
                        b == null ? null : b.getAccountNumberOverride())
                && java.util.Objects.equals(a == null ? null : a.getAccountHolderKanaOverride(),
                        b == null ? null : b.getAccountHolderKanaOverride());
    }

    /** 振込先上書きの変更は専用監査イベントで残す（一般の顧客更新監査に埋もれさせない）。 */
    private void auditBankOverrideChange(Customer current, Customer next) {
        if (auditLogService == null || bankOverrideEquals(current, next)) {
            return;
        }
        auditLogService.record(com.ses.common.util.SecurityUtils.currentUsername(), "PUT",
                "/api/customers/" + next.getId(), 200, "CUSTOMER_BANK_OVERRIDE_CHANGE", true);
    }

    private static void assertPaymentDay(Integer day) {
        if (day != null && !((day >= 1 && day <= 31) || day == 99)) {
            throw BusinessException.of(400, "error.customer.validation.paymentDayInvalid");
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeById(Serializable id) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Long customerId = Long.valueOf(id.toString());
        Customer current = tenantOwnershipResolver.selectCustomer(tenantId, customerId);
        if (current == null) {
            return false;
        }
        if (legalEntityContextService == null || current.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(current.getLegalEntityId());
        return removeById(id, current.getVersion());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean removeById(Serializable id, Integer expectedVersion) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Long customerId = Long.valueOf(id.toString());
        Customer current = tenantOwnershipResolver.selectCustomer(tenantId, customerId);
        if (current == null) {
            return false;
        }
        if (legalEntityContextService == null || current.getLegalEntityId() == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        legalEntityContextService.assertCurrent(current.getLegalEntityId());
        if (expectedVersion == null) {
            throw BusinessException.of(400, "error.common.optimisticLock");
        }
        long projects = projectMapper.selectCount(new LambdaQueryWrapper<Project>().eq(Project::getCustomerId, customerId));
        if (projects > 0) {
            throw BusinessException.of("error.customer.delete.hasProjects", projects);
        }
        long contracts = contractMapper.selectCountForTenant(
                new LambdaQueryWrapper<Contract>().eq(Contract::getCustomerId, customerId), tenantId);
        if (contracts > 0) {
            throw BusinessException.of("error.customer.delete.hasContracts", contracts);
        }
        long invoices = invoiceMapper.selectCount(new LambdaQueryWrapper<Invoice>().eq(Invoice::getCustomerId, customerId));
        if (invoices > 0) {
            throw BusinessException.of("error.customer.delete.hasInvoices", invoices);
        }
        // 商機だけが残ると、顧客の無い商機が一覧に残り続ける（#1594）。先に商機を片付けてもらう。
        long opportunities = opportunityMapper == null ? 0 : opportunityMapper.selectCount(
                new LambdaQueryWrapper<com.ses.entity.Opportunity>()
                        .eq(com.ses.entity.Opportunity::getCustomerId, customerId));
        if (opportunities > 0) {
            throw BusinessException.of("error.customer.delete.hasOpportunities", opportunities);
        }
        int deleted = baseMapper.deleteByIdForTenant(customerId, tenantId, expectedVersion);
        if (deleted == 0) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
            masterHistoryRecorder.customer(current, null);
        }
        return true;
    }

    @Override
    @Transactional(readOnly = true)
    public Page<Customer> pageForTenant(Page<Customer> page, String tenantId, Set<Long> customerIds,
                                        String companyName, String commercialFlow, String trustLevel) {
        String currentTenant = AccountingTenantContextHolder.requireTenantContext();
        if (tenantId == null || !currentTenant.equals(tenantId.trim())) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }
        return baseMapper.selectPageForTenant(page, tenantId, customerIds, companyName, commercialFlow, trustLevel);
    }

    @Override
    @Transactional(readOnly = true)
    public Customer getByIdForTenant(Long customerId, String tenantId) {
        String currentTenant = AccountingTenantContextHolder.requireTenantContext();
        if (tenantId == null || !currentTenant.equals(tenantId.trim())) {
            throw BusinessException.of(403, "error.tenant.mismatch");
        }
        return tenantOwnershipResolver.selectCustomer(tenantId, customerId);
    }
}


