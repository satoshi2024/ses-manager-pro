package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.Customer;
import com.ses.config.LoginUser;
import com.ses.service.ContractService;
import com.ses.service.CustomerService;
import com.ses.service.ProjectService;
import com.ses.service.ProposalService;
import com.ses.service.SalesActivityService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;

import java.util.Map;
import java.util.Set;
import com.ses.service.accounting.AccountingTenantContextHolder;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 顧客APIのテスト（P8 Task9）: 一覧・登録・バリデーションエラー。
 */
@WebMvcTest(CustomerApiController.class)
class CustomerApiControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private CustomerService customerService;
    @MockitoBean
    private ProjectService projectService;
    @MockitoBean
    private ProposalService proposalService;
    @MockitoBean
    private ContractService contractService;
    @MockitoBean
    private SalesActivityService salesActivityService;
    @MockitoBean
    private com.ses.service.security.DataScopeService dataScopeService;
    @MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;
    @MockitoBean
    private com.ses.service.security.AuthorizationService authorizationService;
    @MockitoBean
    private com.ses.service.security.TenantOwnershipResolver tenantOwnershipResolver;
    @MockitoBean
    private com.ses.mapper.ProjectMapper projectMapper;
    @MockitoBean
    private com.ses.mapper.ContractMapper contractMapper;
    @MockitoBean
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    @BeforeEach
    void allowFullOrganizationScope() {
        AccountingTenantContextHolder.setTenantId("default");
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(authorizationService.isAllowed(any(), anyString())).thenReturn(true);
        when(tenantOwnershipResolver.resolveCustomerIds("default")).thenReturn(Set.of());     }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void page_一覧は200() throws Exception {
        when(customerService.pageForTenant(any(), anyString(), any(), any(), any(), any())).thenReturn(new Page<>());
        mockMvc.perform(get("/api/customers").with(tenantAuthentication()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void save_正常は200() throws Exception {
        when(customerService.save(any())).thenReturn(true);
        Customer c = new Customer();
        c.setCompanyName("株式会社テスト");
        mockMvc.perform(post("/api/customers").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(c)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void save_会社名空は400() throws Exception {
        Map<String, Object> body = Map.of("contactPerson", "担当A");
        mockMvc.perform(post("/api/customers").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void save_会社名超過は項目別の文言で400になる() throws Exception {
        // #520: 汎用の「入力内容に誤りがあります。」ではなく、誤りの項目が分かる文言を返す
        Map<String, Object> body = Map.of("companyName", "あ".repeat(101));
        mockMvc.perform(post("/api/customers").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("会社名は100文字以内で入力してください"));
    }

    @Test
    void update_旧clientが送付方法を省略しても既存値を保持する() throws Exception {
        Customer existing = new Customer();
        existing.setId(10L);
        existing.setTenantId("default");
        existing.setLegalEntityId(1L);
        existing.setDeliveryPreference("PDF");
        when(tenantOwnershipResolver.resolveCustomerIds("default")).thenReturn(Set.of(10L));
        when(customerService.getById(10L)).thenReturn(existing);
        when(customerService.updateWithOptimisticLock(any())).thenReturn(true);

        mockMvc.perform(put("/api/customers/10").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"companyName\":\"株式会社更新\",\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        org.mockito.ArgumentCaptor<Customer> captor = org.mockito.ArgumentCaptor.forClass(Customer.class);
        verify(customerService).updateWithOptimisticLock(captor.capture());
        org.junit.jupiter.api.Assertions.assertEquals("PDF", captor.getValue().getDeliveryPreference());
    }

    private RequestPostProcessor tenantAuthentication() {
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setId(1L);
        user.setUsername("test-user");
        user.setPassword("password");
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        LoginUser principal = new LoginUser(user,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                .authentication(new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }
}
