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

    /** すべての通常顧客作成を権威法人へ束縛する。payloadのlegalEntityIdは無視する。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean save(Customer entity) {
        if (entity == null || legalEntityContextService == null) {
            throw BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED");
        }
        normalizeBillingTerms(entity);
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        entity.setTenantId(tenantId);
        entity.setLegalEntityId(legalEntityContextService.requireCurrentLegalEntityId());
        return super.save(entity);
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
        return super.updateById(entity);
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
        if (baseMapper.updateByIdForTenant(customer, tenantId, customer.getVersion()) != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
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
        customer.setDefaultSubject(trimToNull(customer.getDefaultSubject()));
        customer.setBankNameOverride(trimToNull(customer.getBankNameOverride()));
        customer.setBranchNameOverride(trimToNull(customer.getBranchNameOverride()));
        customer.setAccountTypeOverride(trimToNull(customer.getAccountTypeOverride()));
        customer.setAccountNumberOverride(trimToNull(customer.getAccountNumberOverride()));
        customer.setAccountHolderKanaOverride(trimToNull(customer.getAccountHolderKanaOverride()));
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
        int deleted = baseMapper.deleteByIdForTenant(customerId, tenantId, expectedVersion);
        if (deleted == 0) {
            throw BusinessException.of(409, "error.common.optimisticLock");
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


