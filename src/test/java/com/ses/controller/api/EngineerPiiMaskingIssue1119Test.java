package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.config.LoginUser;
import com.ses.entity.Engineer;
import com.ses.entity.SysUser;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.EngineerSalesService;
import com.ses.service.EngineerService;
import com.ses.service.ProposalService;
import com.ses.service.RetentionRiskService;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #1119: 営業・マネージャーへ返す要員一覧・詳細に生年月日・性別を含めない。
 * 管理者・HRには従来どおり返し、伏せられたロールの保存で既存値が消えないことも固定する。
 */
@WebMvcTest(EngineerApiController.class)
class EngineerPiiMaskingIssue1119Test {

    @Autowired
    private MockMvc mockMvc;
    @MockitoBean
    private com.ses.service.EngineerBpRegistrationService engineerBpRegistrationService;
    @MockitoBean
    private EngineerService engineerService;
    @MockitoBean
    private EngineerSalesService engineerSalesService;
    @MockitoBean
    private DataScopeService dataScopeService;
    @MockitoBean
    private OrganizationScopeService organizationScopeService;
    @MockitoBean
    private ProposalService proposalService;
    @MockitoBean
    private RetentionRiskService retentionRiskService;
    @MockitoBean
    private EngineerAccountLinkService engineerAccountLinkService;
    @MockitoBean
    private com.ses.service.security.TenantOwnershipResolver tenantOwnershipResolver;
    @MockitoBean
    private com.ses.mapper.EngineerMapper engineerMapper;
    @MockitoBean
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    @BeforeEach
    void setUp() {
        when(dataScopeService.isScoped()).thenReturn(false);
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(tenantOwnershipResolver.resolveEngineerIds("default")).thenReturn(Set.of(8L));
        when(engineerSalesService.mapPrimaryByEngineerIds(any())).thenReturn(Map.of());
        when(retentionRiskService.scoreBatchFor(any())).thenReturn(Map.of());
        when(engineerAccountLinkService.findLinkedEngineerIds(any())).thenReturn(Set.of());
        when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(1L);
    }

    private Engineer engineerWithPii() {
        Engineer engineer = Engineer.builder().fullName("対象 要員").status("Bench")
                .employmentType("正社員").build();
        engineer.setId(8L);
        engineer.setTenantId("default");
        engineer.setLegalEntityId(1L);
        engineer.setGender("女性");
        engineer.setBirthDate(LocalDate.of(1990, 5, 10));
        return engineer;
    }

    @Test
    void 営業の詳細応答に生年月日と性別が入らない() throws Exception {
        when(tenantOwnershipResolver.selectEngineer("default", 8L)).thenReturn(engineerWithPii());

        mockMvc.perform(get("/api/engineers/8").with(authenticationAs("営業")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName").value("対象 要員"))
                .andExpect(jsonPath("$.data.gender").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.birthDate").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void マネージャーの詳細応答にも入らない() throws Exception {
        when(tenantOwnershipResolver.selectEngineer("default", 8L)).thenReturn(engineerWithPii());

        mockMvc.perform(get("/api/engineers/8").with(authenticationAs("マネージャー")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gender").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.birthDate").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void HRと管理者の詳細応答には従来どおり入る() throws Exception {
        when(tenantOwnershipResolver.selectEngineer("default", 8L))
                .thenAnswer(invocation -> engineerWithPii());

        for (String role : List.of("HR", "管理者")) {
            mockMvc.perform(get("/api/engineers/8").with(authenticationAs(role)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.gender").value("女性"))
                    .andExpect(jsonPath("$.data.birthDate").value("1990-05-10"));
        }
    }

    @Test
    void 営業の一覧応答に生年月日と性別が入らない() throws Exception {
        Page<Engineer> page = new Page<>(1, 50, 1);
        page.setRecords(List.of(engineerWithPii()));
        when(engineerMapper.selectPageForTenant(any(), eq("default"), any(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), anyBoolean())).thenReturn(page);

        mockMvc.perform(get("/api/engineers").param("current", "1").param("size", "50")
                        .with(authenticationAs("営業")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].fullName").value("対象 要員"))
                .andExpect(jsonPath("$.data.records[0].gender").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.records[0].birthDate").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void HRの一覧応答には従来どおり入る() throws Exception {
        Page<Engineer> page = new Page<>(1, 50, 1);
        page.setRecords(List.of(engineerWithPii()));
        when(engineerMapper.selectPageForTenant(any(), eq("default"), any(), isNull(), isNull(),
                isNull(), isNull(), isNull(), isNull(), anyBoolean())).thenReturn(page);

        mockMvc.perform(get("/api/engineers").param("current", "1").param("size", "50")
                        .with(authenticationAs("HR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].gender").value("女性"))
                .andExpect(jsonPath("$.data.records[0].birthDate").value("1990-05-10"));
    }

    @Test
    void 営業が空欄で保存しても既存の生年月日と性別が消えない() throws Exception {
        when(tenantOwnershipResolver.selectEngineer("default", 8L)).thenReturn(engineerWithPii());
        when(engineerService.updateWithStatusGuard(any(Engineer.class))).thenReturn(true);

        // 編集モーダルが伏せられた欄を明示的なnullで送る形
        String body = "{\"fullName\":\"対象 要員\",\"employmentType\":\"正社員\",\"status\":\"Bench\","
                + "\"birthDate\":null,\"gender\":null,\"version\":1}";
        mockMvc.perform(put("/api/engineers/8").with(authenticationAs("営業")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());

        ArgumentCaptor<Engineer> saved = ArgumentCaptor.forClass(Engineer.class);
        verify(engineerService).updateWithStatusGuard(saved.capture());
        assertThat(saved.getValue().getGender()).isEqualTo("女性");
        assertThat(saved.getValue().getBirthDate()).isEqualTo(LocalDate.of(1990, 5, 10));
    }

    @Test
    void 営業が値を送っても既存の生年月日と性別は書き換わらない() throws Exception {
        when(tenantOwnershipResolver.selectEngineer("default", 8L)).thenReturn(engineerWithPii());
        when(engineerService.updateWithStatusGuard(any(Engineer.class))).thenReturn(true);

        String body = "{\"fullName\":\"対象 要員\",\"employmentType\":\"正社員\",\"status\":\"Bench\","
                + "\"birthDate\":\"2000-01-01\",\"gender\":\"男性\",\"version\":1}";
        mockMvc.perform(put("/api/engineers/8").with(authenticationAs("営業")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());

        ArgumentCaptor<Engineer> saved = ArgumentCaptor.forClass(Engineer.class);
        verify(engineerService).updateWithStatusGuard(saved.capture());
        assertThat(saved.getValue().getGender()).isEqualTo("女性");
        assertThat(saved.getValue().getBirthDate()).isEqualTo(LocalDate.of(1990, 5, 10));
    }

    @Test
    void HRは生年月日と性別を空にできる() throws Exception {
        when(tenantOwnershipResolver.selectEngineer("default", 8L)).thenReturn(engineerWithPii());
        when(engineerService.updateWithStatusGuard(any(Engineer.class))).thenReturn(true);

        String body = "{\"fullName\":\"対象 要員\",\"employmentType\":\"正社員\",\"status\":\"Bench\","
                + "\"birthDate\":null,\"gender\":null,\"version\":1}";
        mockMvc.perform(put("/api/engineers/8").with(authenticationAs("HR")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());

        ArgumentCaptor<Engineer> saved = ArgumentCaptor.forClass(Engineer.class);
        verify(engineerService).updateWithStatusGuard(saved.capture());
        assertThat(saved.getValue().getGender()).isNull();
        assertThat(saved.getValue().getBirthDate()).isNull();
        // 明示的に空にした扱い（出現記録）が残り、サービス側で既存値に戻されない
        assertThat(saved.getValue().getPresentAlwaysFields()).contains("gender", "birthDate");
    }

    @Test
    void 営業の新規登録では生年月日と性別を保存しない() throws Exception {
        when(engineerService.save(any(Engineer.class))).thenReturn(true);

        String body = "{\"fullName\":\"新規 要員\",\"employmentType\":\"正社員\",\"status\":\"Bench\","
                + "\"birthDate\":\"1990-05-10\",\"gender\":\"女性\"}";
        mockMvc.perform(post("/api/engineers").with(authenticationAs("営業")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gender").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.data.birthDate").value(org.hamcrest.Matchers.nullValue()));

        ArgumentCaptor<Engineer> saved = ArgumentCaptor.forClass(Engineer.class);
        verify(engineerService).save(saved.capture());
        assertThat(saved.getValue().getGender()).isNull();
        assertThat(saved.getValue().getBirthDate()).isNull();
    }

    @Test
    void HRの新規登録では生年月日と性別を保存する() throws Exception {
        when(engineerService.save(any(Engineer.class))).thenReturn(true);

        String body = "{\"fullName\":\"新規 要員\",\"employmentType\":\"正社員\",\"status\":\"Bench\","
                + "\"birthDate\":\"1990-05-10\",\"gender\":\"女性\"}";
        mockMvc.perform(post("/api/engineers").with(authenticationAs("HR")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gender").value("女性"))
                .andExpect(jsonPath("$.data.birthDate").value("1990-05-10"));
    }

    private RequestPostProcessor authenticationAs(String role) {
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("user-" + role);
        user.setPassword("password");
        user.setRole(role);
        user.setStatus(1);
        user.setTenantId("default");
        LoginUser principal = new LoginUser(user,
                List.of(new SimpleGrantedAuthority("ROLE_" + role)));
        return authentication(new UsernamePasswordAuthenticationToken(
                principal, null, principal.getAuthorities()));
    }
}
