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
import com.ses.service.security.CrmScopeService;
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
        CrmScopeService crmScope = mock(CrmScopeService.class);
        when(crmScope.canUseCrm()).thenReturn(true);
        ReflectionTestUtils.setField(controller, "crmScopeService", crmScope);

        var result = controller.page(1, 10, null, null, null).getData().getRecords();
        assertThat(result.get(0).getContactPerson()).isEqualTo("阿部 麻衣");
        assertThat(result.get(0).getContactPhone()).isEqualTo("090-0000-1015");
        assertThat(result.get(1).getContactPerson()).isEqualTo("旧担当者");
        assertThat(result.get(1).getContactPhone()).isEqualTo("03-0000-0000");
    }

    /** 主担当がいない場合は先頭の担当者へfallbackせず旧列を残す（design §6.1）。 */
    @Test
    void pageKeepsLegacyWhenNoPrimaryContact() {
        AccountingTenantContextHolder.setTenantId("default");
        var fixture = fixture(true);
        Customer customer = legacyCustomer(15L);
        Page<Customer> page = new Page<>(1, 10, 1);
        page.setRecords(List.of(customer));
        when(fixture.customerService.pageForTenant(any(), eq("default"), any(), any(), any(), any())).thenReturn(page);
        CustomerContact nonPrimary = new CustomerContact();
        nonPrimary.setCustomerId(15L);
        nonPrimary.setName("先頭の担当者");
        nonPrimary.setPhone("090-0000-9999");
        nonPrimary.setEmail("first@example.com");
        nonPrimary.setPrimaryFlag(0);
        when(fixture.contactMapper.selectActiveForCustomersForTenant(anyList(), eq("default"), any()))
                .thenReturn(List.of(nonPrimary));

        var result = fixture.controller.page(1, 10, null, null, null).getData().getRecords();
        assertThat(result.get(0).getContactPerson()).isEqualTo("旧担当者");
        assertThat(result.get(0).getContactPhone()).isEqualTo("03-0000-0000");
        assertThat(result.get(0).getContactEmail()).isEqualTo("legacy@example.com");
    }

    /** CRM権限が無いロール（HR等）には主担当の連絡先を返さず旧列のままにする（design §6.2）。 */
    @Test
    void pageKeepsLegacyWhenCrmNotAllowed() {
        AccountingTenantContextHolder.setTenantId("default");
        var fixture = fixture(false);
        Customer customer = legacyCustomer(15L);
        Page<Customer> page = new Page<>(1, 10, 1);
        page.setRecords(List.of(customer));
        when(fixture.customerService.pageForTenant(any(), eq("default"), any(), any(), any(), any())).thenReturn(page);

        var result = fixture.controller.page(1, 10, null, null, null).getData().getRecords();
        assertThat(result.get(0).getContactPerson()).isEqualTo("旧担当者");
        assertThat(result.get(0).getContactEmail()).isEqualTo("legacy@example.com");
    }

    /** 主担当のnull項目で旧列を上書きしない。 */
    @Test
    void pageDoesNotOverwriteLegacyWithNullPrimaryFields() {
        AccountingTenantContextHolder.setTenantId("default");
        var fixture = fixture(true);
        Customer customer = legacyCustomer(15L);
        Page<Customer> page = new Page<>(1, 10, 1);
        page.setRecords(List.of(customer));
        when(fixture.customerService.pageForTenant(any(), eq("default"), any(), any(), any(), any())).thenReturn(page);
        CustomerContact primary = new CustomerContact();
        primary.setCustomerId(15L);
        primary.setName("主担当");
        primary.setPrimaryFlag(1);
        when(fixture.contactMapper.selectActiveForCustomersForTenant(anyList(), eq("default"), any()))
                .thenReturn(List.of(primary));

        var result = fixture.controller.page(1, 10, null, null, null).getData().getRecords();
        assertThat(result.get(0).getContactPerson()).isEqualTo("主担当");
        assertThat(result.get(0).getContactPhone()).isEqualTo("03-0000-0000");
        assertThat(result.get(0).getContactEmail()).isEqualTo("legacy@example.com");
    }

    private Customer legacyCustomer(long id) {
        Customer customer = new Customer();
        customer.setId(id);
        customer.setContactPerson("旧担当者");
        customer.setContactPhone("03-0000-0000");
        customer.setContactEmail("legacy@example.com");
        return customer;
    }

    private record Fixture(CustomerApiController controller, CustomerService customerService,
                           CustomerContactMapper contactMapper) {
    }

    private Fixture fixture(boolean canUseCrm) {
        CustomerService customerService = mock(CustomerService.class);
        DataScopeService dataScope = mock(DataScopeService.class);
        OrganizationScopeService orgScope = mock(OrganizationScopeService.class);
        AuthorizationService authorization = mock(AuthorizationService.class);
        TenantOwnershipResolver resolver = mock(TenantOwnershipResolver.class);
        CustomerContactMapper contactMapper = mock(CustomerContactMapper.class);
        when(resolver.resolveCustomerIds("default")).thenReturn(Set.of(15L, 16L));
        when(dataScope.isScoped()).thenReturn(false);
        when(orgScope.hasFullAccess()).thenReturn(true);
        when(authorization.isAllowed(any(), anyString())).thenReturn(true);
        CustomerApiController controller = new CustomerApiController(customerService,
                mock(ProjectService.class), mock(ProposalService.class), mock(ContractService.class),
                mock(SalesActivityService.class), dataScope, orgScope, authorization, resolver,
                mock(ProjectMapper.class), mock(ContractMapper.class));
        ReflectionTestUtils.setField(controller, "customerContactMapper", contactMapper);
        CrmScopeService crmScope = mock(CrmScopeService.class);
        when(crmScope.canUseCrm()).thenReturn(canUseCrm);
        ReflectionTestUtils.setField(controller, "crmScopeService", crmScope);
        return new Fixture(controller, customerService, contactMapper);
    }
}
