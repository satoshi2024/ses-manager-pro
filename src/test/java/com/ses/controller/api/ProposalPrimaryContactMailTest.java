package com.ses.controller.api;

import com.ses.dto.mail.MailDispatchResult;
import com.ses.entity.Customer;
import com.ses.entity.CustomerContact;
import com.ses.entity.Project;
import com.ses.entity.Proposal;
import com.ses.mapper.CustomerContactMapper;
import com.ses.service.CustomerService;
import com.ses.service.EngineerService;
import com.ses.service.MailService;
import com.ses.service.OpportunityService;
import com.ses.service.ProjectService;
import com.ses.service.ProposalService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.CrmScopeService;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 提案メールの宛先は主担当（primary_flag=1）だけを使い、
 * 主担当がいない場合に先頭の担当者へ暗黙fallbackしない（design §6.1）。
 */
class ProposalPrimaryContactMailTest {

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void sendMailWithoutPrimaryContactUsesLegacyEmailNotFirstContact() {
        var fixture = fixture();
        CustomerContact nonPrimary = contact(0, "先頭の担当者", "first@example.com");
        when(fixture.contactMapper.selectActiveForCustomersForTenant(anyList(), eq("default"), any()))
                .thenReturn(List.of(nonPrimary));

        fixture.controller.sendMail(1L, Map.of("templateId", "-1"));

        ArgumentCaptor<String> to = ArgumentCaptor.forClass(String.class);
        verify(fixture.mailService).send(to.capture(), anyString(), anyString());
        assertThat(to.getValue()).isEqualTo("legacy@example.com");
    }

    @Test
    void sendMailWithPrimaryContactWithoutEmailKeepsLegacyEmail() {
        var fixture = fixture();
        CustomerContact primary = contact(1, "主担当", null);
        when(fixture.contactMapper.selectActiveForCustomersForTenant(anyList(), eq("default"), any()))
                .thenReturn(List.of(primary));

        fixture.controller.sendMail(1L, Map.of("templateId", "-1"));

        ArgumentCaptor<String> to = ArgumentCaptor.forClass(String.class);
        verify(fixture.mailService).send(to.capture(), anyString(), anyString());
        assertThat(to.getValue()).isEqualTo("legacy@example.com");
    }

    @Test
    void sendMailWithPrimaryContactUsesPrimaryEmail() {
        var fixture = fixture();
        CustomerContact primary = contact(1, "主担当", "primary@example.com");
        when(fixture.contactMapper.selectActiveForCustomersForTenant(anyList(), eq("default"), any()))
                .thenReturn(List.of(primary));

        fixture.controller.sendMail(1L, Map.of("templateId", "-1"));

        ArgumentCaptor<String> to = ArgumentCaptor.forClass(String.class);
        verify(fixture.mailService).send(to.capture(), anyString(), anyString());
        assertThat(to.getValue()).isEqualTo("primary@example.com");
    }

    private CustomerContact contact(int primaryFlag, String name, String email) {
        CustomerContact contact = new CustomerContact();
        contact.setCustomerId(15L);
        contact.setName(name);
        contact.setEmail(email);
        contact.setPrimaryFlag(primaryFlag);
        return contact;
    }

    private record Fixture(ProposalApiController controller, MailService mailService,
                           CustomerContactMapper contactMapper) {
    }

    private Fixture fixture() {
        AccountingTenantContextHolder.setTenantId("default");
        ProposalService proposalService = mock(ProposalService.class);
        ProjectService projectService = mock(ProjectService.class);
        CustomerService customerService = mock(CustomerService.class);
        MailService mailService = mock(MailService.class);
        DataScopeService dataScope = mock(DataScopeService.class);
        CustomerContactMapper contactMapper = mock(CustomerContactMapper.class);

        Proposal proposal = new Proposal();
        proposal.setId(1L);
        proposal.setEngineerId(2L);
        proposal.setProjectId(3L);
        proposal.setProposalEmailText("提案本文");
        when(proposalService.getById(1L)).thenReturn(proposal);
        Project project = new Project();
        project.setId(3L);
        project.setCustomerId(15L);
        project.setProjectName("案件");
        when(projectService.getById(3L)).thenReturn(project);
        Customer customer = new Customer();
        customer.setId(15L);
        customer.setCompanyName("顧客");
        customer.setContactPerson("旧担当者");
        customer.setContactEmail("legacy@example.com");
        when(customerService.getById(15L)).thenReturn(customer);
        when(dataScope.isScoped()).thenReturn(false);
        when(mailService.send(anyString(), anyString(), anyString()))
                .thenReturn(mock(MailDispatchResult.class));

        ProposalApiController controller = new ProposalApiController(proposalService,
                mock(OpportunityService.class), mock(EngineerService.class), projectService,
                customerService, mailService, dataScope, mock(OrganizationScopeService.class),
                mock(CrmScopeService.class), mock(com.ses.service.security.ProjectAccessService.class));
        ReflectionTestUtils.setField(controller, "customerContactMapper", contactMapper);
        return new Fixture(controller, mailService, contactMapper);
    }
}
