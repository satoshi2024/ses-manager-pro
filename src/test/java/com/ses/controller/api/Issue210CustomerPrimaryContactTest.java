package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.entity.Customer;
import com.ses.entity.CustomerContact;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.service.ContractService;
import com.ses.service.CustomerService;
import com.ses.service.ProjectService;
import com.ses.service.ProposalService;
import com.ses.service.SalesActivityService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.AuthorizationService;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.security.TenantOwnershipResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #210: 一覧・詳細の担当者／電話番号は主担当を表示する。 */
class Issue210CustomerPrimaryContactTest {

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void pageFillsPrimaryContactAndKeepsLegacyFallback() {
        AccountingTenantContextHolder.setTenantId("default");
        CustomerService customerService = mock(CustomerService.class);
        DataScopeService dataScope = mock(DataScopeService.class);
        OrganizationScopeService orgScope = mock(OrganizationScopeService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        TenantOwnershipResolver resolver = mock(TenantOwnershipResolver.class);
        CustomerContactMapper contactMapper = mock(CustomerContactMapper.class);

        Customer withPrimary = new Customer();
        withPrimary.setId(15L);
        Customer legacyOnly = new Customer();
        legacyOnly.setId(16L);
        legacyOnly.setContactPerson("旧担当者");
        legacyOnly.setContactPhone("03-0000-0000");
        Page<Customer> page = new Page<>(1, 10, 2);
        page.setRecords(List.of(withPrimary, legacyOnly));

        when(resolver.resolveCustomerIds("default")).thenReturn(Set.of(15L, 16L));
        when(dataScope.isScoped()).thenReturn(false);
        when(orgScope.hasFullAccess()).thenReturn(true);
        when(customerService.pageForTenant(any(), eq("default"), any(), any(), any(), any())).thenReturn(page);
        when(authorization.isAllowed(any(), anyString())).thenReturn(true);

        CustomerContact primary = new CustomerContact();
        primary.setCustomerId(15L);
        primary.setName("阿部 麻衣");
        primary.setPhone("090-0000-1015");
        primary.setEmail("abe@example.com");
        primary.setPrimaryFlag(1);
        CustomerContact other = new CustomerContact();
        other.setCustomerId(15L);
        other.setName("別の担当者");
        other.setPhone("090-0000-9999");
        when(contactMapper.selectActiveForCustomersForTenant(anyList(), eq("default"), any()))
                .thenReturn(List.of(primary, other));

        CustomerApiController controller = new CustomerApiController(customerService,
                mock(ProjectService.class), mock(ProposalService.class), mock(ContractService.class),
                mock(SalesActivityService.class), dataScope, orgScope, authorization, resolver,
                mock(ProjectMapper.class), mock(ContractMapper.class));
        ReflectionTestUtils.setField(controller, "customerContactMapper", contactMapper);

        var result = controller.page(1, 10, null, null, null).getData().getRecords();
        assertThat(result.get(0).getContactPerson()).isEqualTo("阿部 麻衣");
        assertThat(result.get(0).getContactPhone()).isEqualTo("090-0000-1015");
        assertThat(result.get(1).getContactPerson()).isEqualTo("旧担当者");
        assertThat(result.get(1).getContactPhone()).isEqualTo("03-0000-0000");
    }
}
