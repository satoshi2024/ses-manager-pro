package com.ses.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.Engineer;
import com.ses.service.EngineerService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import com.ses.config.LoginUser;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 要員登録APIの入力バリデーション検証（P8 Task1）
 */
@WebMvcTest(EngineerApiController.class)
class EngineerApiControllerValidationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private com.ses.service.EngineerBpRegistrationService engineerBpRegistrationService;

    @MockitoBean
    private EngineerService engineerService;

    @MockitoBean
    private com.ses.service.EngineerSalesService engineerSalesService;

    @MockitoBean
    private com.ses.service.security.DataScopeService dataScopeService;

    @MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @MockitoBean
    private com.ses.service.RetentionRiskService retentionRiskService;

    @MockitoBean
    private com.ses.service.EngineerAccountLinkService engineerAccountLinkService;
    @MockitoBean
    private com.ses.service.security.TenantOwnershipResolver tenantOwnershipResolver;
    @MockitoBean
    private com.ses.mapper.EngineerMapper engineerMapper;
    @MockitoBean
    private com.ses.service.security.LegalEntityContextService legalEntityContextService;

    @BeforeEach
    void allowFullScopeForExistingControllerCases() {
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(tenantOwnershipResolver.resolveEngineerIds("default"))
                .thenReturn(java.util.Set.of(1L));
    }

    /** 氏名・雇用形態が揃った正常な要員は登録成功（code=200） */
    @Test
    void save_validEngineer_returns200() throws Exception {
        when(engineerService.save(any(Engineer.class))).thenReturn(true);

        Engineer engineer = Engineer.builder()
                .fullName("山田太郎")
                .employmentType("正社員")
                .status("Bench")
                .expectedUnitPrice(new BigDecimal("60"))
                .build();

        mockMvc.perform(post("/api/engineers").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(engineer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    /** 氏名が空の場合は code=400 と日本語メッセージを返す */
    @Test
    void save_blankFullName_returns400() throws Exception {
        Engineer engineer = Engineer.builder()
                .fullName("")
                .employmentType("正社員")
                .status("Bench")
                .build();

        mockMvc.perform(post("/api/engineers").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(engineer)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("氏名は必須です")));
    }

    /** 希望単価が負値の場合は code=400 を返す */
    @Test
    void save_negativeUnitPrice_returns400() throws Exception {
        Engineer engineer = Engineer.builder()
                .fullName("山田太郎")
                .employmentType("正社員")
                .status("Bench")
                .expectedUnitPrice(new BigDecimal("-1"))
                .build();

        mockMvc.perform(post("/api/engineers").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(engineer)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }


    /** #266: 氏名101文字は500ではなく項目別の400になる */
    @Test
    void save_fullNameTooLong_returns400WithFieldMessage() throws Exception {
        Engineer engineer = Engineer.builder()
                .fullName("あ".repeat(101))
                .employmentType("正社員")
                .status("Bench")
                .build();

        mockMvc.perform(post("/api/engineers").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(engineer)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("氏名は100文字以内で入力してください")));
        org.mockito.Mockito.verify(engineerService, org.mockito.Mockito.never()).save(any(Engineer.class));
    }

    /** #266: 希望単価11桁は500ではなく項目別の400になる */
    @Test
    void save_expectedUnitPriceTooManyDigits_returns400WithFieldMessage() throws Exception {
        Engineer engineer = Engineer.builder()
                .fullName("山田太郎")
                .employmentType("正社員")
                .status("Bench")
                .expectedUnitPrice(new BigDecimal("99999999999"))
                .build();

        mockMvc.perform(post("/api/engineers").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(engineer)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("希望単価は10桁以内の整数で入力してください")));
        org.mockito.Mockito.verify(engineerService, org.mockito.Mockito.never()).save(any(Engineer.class));
    }

    /** #266: フリガナ・最寄り駅の桁あふれも項目別の400になる */
    @Test
    void save_kanaAndStationTooLong_returns400WithFieldMessages() throws Exception {
        Engineer engineer = Engineer.builder()
                .fullName("山田太郎")
                .fullNameKana("ア".repeat(101))
                .nearestStation("駅".repeat(101))
                .employmentType("正社員")
                .status("Bench")
                .build();

        mockMvc.perform(post("/api/engineers").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(engineer)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("フリガナは100文字以内で入力してください")))
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("最寄り駅は100文字以内で入力してください")));
    }

    /** #266: 上限ちょうど（氏名100文字・希望単価10桁）は登録できる */
    @Test
    void save_boundaryValues_returns200() throws Exception {
        when(engineerService.save(any(Engineer.class))).thenReturn(true);
        Engineer engineer = Engineer.builder()
                .fullName("あ".repeat(100))
                .employmentType("正社員")
                .status("Bench")
                .expectedUnitPrice(new BigDecimal("9999999999"))
                .build();

        mockMvc.perform(post("/api/engineers").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(engineer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }


    /** #267: イニシャル11文字は500ではなく項目別の400になる */
    @Test
    void save_initialNameTooLong_returns400WithFieldMessage() throws Exception {
        Engineer engineer = Engineer.builder()
                .fullName("山田太郎")
                .initialName("K.T.T.R.U.I")
                .employmentType("正社員")
                .status("Bench")
                .build();

        mockMvc.perform(post("/api/engineers").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(engineer)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("イニシャルは10文字以内で入力してください")));
        org.mockito.Mockito.verify(engineerService, org.mockito.Mockito.never()).save(any(Engineer.class));
    }

    @MockitoBean
    private com.ses.service.ProposalService proposalService;

    @Test
    void getProposalHistory_returns200() throws Exception {
        when(proposalService.getProposalHistory(1L)).thenReturn(java.util.List.of());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/engineers/1/proposal-history")
                        .with(tenantAuthentication()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    /** #794: 経験年数101・-1は項目別文言付き400になる */
    @Test
    void save_experienceYearsOutOfRange_returns400WithFieldMessage() throws Exception {
        for (int years : new int[]{101, -1}) {
            Engineer engineer = Engineer.builder()
                    .fullName("山田太郎")
                    .employmentType("正社員")
                    .status("Bench")
                    .experienceYears(years)
                    .build();
            mockMvc.perform(post("/api/engineers").with(tenantAuthentication()).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(engineer)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers
                            .containsString("経験年数は0〜100の範囲で入力してください")));
        }
        org.mockito.Mockito.verify(engineerService, org.mockito.Mockito.never()).save(any(Engineer.class));
    }

    private RequestPostProcessor tenantAuthentication() {
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setId(1L);
        user.setUsername("test-admin");
        user.setPassword("password");
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        LoginUser principal = new LoginUser(user,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                .authentication(new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    /** #984: 雇用形態BPの登録は、所属BPと一緒に保存する経路へ渡る。 */
    @Test
    void save_BP要員は会社IDと一緒に登録経路へ渡る() throws Exception {
        mockMvc.perform(post("/api/engineers").with(tenantAuthentication()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"山田太郎\",\"employmentType\":\"BP\",\"bpCompanyId\":7}"))
                .andExpect(status().isOk());

        org.mockito.Mockito.verify(engineerBpRegistrationService)
                .save(any(Engineer.class), org.mockito.ArgumentMatchers.eq(7L));
        org.mockito.Mockito.verify(engineerService, org.mockito.Mockito.never()).save(any(Engineer.class));
    }
}
