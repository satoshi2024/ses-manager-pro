package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.dto.mail.MailDispatchResult;
import com.ses.entity.Customer;
import com.ses.entity.EmailTemplate;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.Proposal;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.CustomerService;
import com.ses.service.EmailTemplateService;
import com.ses.service.EngineerService;
import com.ses.service.MailService;
import com.ses.service.ProjectService;
import com.ses.service.ProposalService;
import com.ses.service.SystemConfigService;
import com.ses.service.OpportunityService;
import com.ses.service.security.CrmScopeService;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1172: 提案メールの変数が全部置き換わること、未解決が残れば送らないこと、
 * プレビューで不足変数を知らせること。
 */
class ProposalMailVariablesTest {

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void preview_初期テンプレート変数を解決し不足分だけ知らせる() {
        Fixture f = fixture();

        var result = f.controller().mailPreview(1L, Map.of("templateId", "5", "to", "client@example.com"));

        Map<String, Object> data = result.getData();
        assertThat((String) data.get("subject")).contains("A.様（Javaエンジニア）").doesNotContain("{engineer_initial}");
        String body = (String) data.get("body");
        assertThat(body)
                .contains("東都システム株式会社")
                .contains("自社株式会社の営業 太郎でございます")
                .contains("【年齢】30歳")
                .contains("【希望単価】70万円")
                .contains("TEL: 03-0000-0000")
                .doesNotContain("{sender_name}", "{age}", "{expected_price}");
        // 面談候補日時は提案に無いので不足として返る
        assertThat((List<String>) data.get("missingVariables")).containsExactly("interview_date_1");
        verify(f.mailService(), never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void sendMail_未解決変数が残れば送らず400() {
        Fixture f = fixture();

        assertThatThrownBy(() -> f.controller().sendMail(1L, Map.of("templateId", "5", "to", "client@example.com")))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.mail.unresolvedVariables"));
        verify(f.mailService(), never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void sendMail_不足変数を入力すれば送信でき自動解決値は上書きされない() {
        Fixture f = fixture();

        f.controller().sendMail(1L, Map.of(
                "templateId", "5",
                "to", "client@example.com",
                "variables", Map.of("interview_date_1", "2027年1月10日 10:00", "sender_name", "なりすまし")));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(f.mailService()).send(anyString(), anyString(), body.capture());
        assertThat(body.getValue())
                .contains("第1希望：2027年1月10日 10:00")
                .contains("営業 太郎")
                .doesNotContain("なりすまし", "{interview_date_1}");
    }

    /**
     * PR #1110 review 中2: 自動解決値は camelCase で入るため、snake_case だけでなく
     * 表記違い（camelCase・大文字・区切り違い）の入力でも上書きできないこと。
     */
    @Test
    void sendMail_自動解決値は表記違いの入力でも上書きされない() {
        for (String key : List.of("sender_name", "senderName", "SenderName", "SENDER_NAME",
                "sender__name", "company_name", "companyName", "engineer_initial")) {
            Fixture f = fixture();
            java.util.Map<String, Object> variables = new java.util.LinkedHashMap<>();
            variables.put("interview_date_1", "2027年1月10日 10:00");
            variables.put(key, "なりすまし");

            f.controller().sendMail(1L, Map.of(
                    "templateId", "5",
                    "to", "client@example.com",
                    "variables", variables));

            ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            verify(f.mailService()).send(anyString(), anyString(), body.capture());
            assertThat(body.getValue())
                    .as("key=%s", key)
                    .contains("自社株式会社の営業 太郎でございます")
                    .doesNotContain("なりすまし");
        }
    }

    /** 不足変数は camelCase 表記で入力しても snake_case のテンプレート変数を埋められること。 */
    @Test
    void sendMail_不足変数はcamelCase入力でも埋められ表記違いの後続入力で上書きされない() {
        Fixture f = fixture();
        java.util.Map<String, Object> variables = new java.util.LinkedHashMap<>();
        variables.put("interviewDate1", "2027年1月10日 10:00");
        variables.put("interview_date_1", "2027年2月20日 11:00");

        f.controller().sendMail(1L, Map.of(
                "templateId", "5",
                "to", "client@example.com",
                "variables", variables));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(f.mailService()).send(anyString(), anyString(), body.capture());
        assertThat(body.getValue())
                .contains("第1希望：2027年1月10日 10:00")
                .doesNotContain("2027年2月20日", "{interview_date_1}");
    }

    @Test
    void preview_営業には性別と年齢を解決せず入力でも補えない() {
        Fixture f = fixture();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("sales1", null,
                        List.of(new SimpleGrantedAuthority("ROLE_営業"))));

        var result = f.controller().mailPreview(1L, Map.of(
                "templateId", "5", "to", "client@example.com",
                "variables", Map.of("gender", "男性", "age", "30",
                        "interview_date_1", "2027年1月10日 10:00")));

        Map<String, Object> data = result.getData();
        assertThat((String) data.get("body")).doesNotContain("男性", "30歳");
        assertThat((List<String>) data.get("missingVariables")).contains("gender", "age");
    }

    private record Fixture(ProposalApiController controller, MailService mailService) {
    }

    private Fixture fixture() {
        ProposalService proposalService = mock(ProposalService.class);
        EngineerService engineerService = mock(EngineerService.class);
        ProjectService projectService = mock(ProjectService.class);
        CustomerService customerService = mock(CustomerService.class);
        MailService mailService = mock(MailService.class);
        DataScopeService dataScope = mock(DataScopeService.class);
        EmailTemplateService templateService = mock(EmailTemplateService.class);
        SysUserMapper sysUserMapper = mock(SysUserMapper.class);
        SystemConfigService configService = mock(SystemConfigService.class);

        Proposal proposal = new Proposal();
        proposal.setId(1L);
        proposal.setEngineerId(2L);
        proposal.setProjectId(3L);
        proposal.setProposedUnitPrice(new BigDecimal("700000"));
        when(proposalService.getById(1L)).thenReturn(proposal);

        Engineer engineer = new Engineer();
        engineer.setId(2L);
        engineer.setFullName("青木 一郎");
        engineer.setInitialName("A.");
        engineer.setGender("男性");
        engineer.setBirthDate(LocalDate.now().minusYears(30));
        engineer.setExperienceYears(5);
        engineer.setJapaneseLevel("N1");
        engineer.setAvailableDate(LocalDate.of(2027, 2, 1));
        engineer.setResumeSummary("Java開発経験5年");
        when(engineerService.getById(2L)).thenReturn(engineer);

        Project project = new Project();
        project.setId(3L);
        project.setCustomerId(15L);
        project.setProjectName("基幹刷新");
        when(projectService.getById(3L)).thenReturn(project);

        Customer customer = new Customer();
        customer.setId(15L);
        customer.setCompanyName("東都システム株式会社");
        customer.setContactPerson("顧客 花子");
        customer.setContactEmail("client@example.com");
        when(customerService.getById(15L)).thenReturn(customer);
        when(dataScope.isScoped()).thenReturn(false);

        EmailTemplate template = new EmailTemplate();
        template.setId(5L);
        template.setSubjectTemplate("【ご提案】{engineer_initial}様（{main_skill}エンジニア）のご紹介");
        template.setBodyTemplate("{customer_name}\n{contact_person}様\n{company_name}の{sender_name}でございます。\n"
                + "【氏名】{engineer_initial}（{gender}）\n【年齢】{age}歳\n【経験年数】{experience_years}年\n"
                + "【日本語レベル】{japanese_level}\n【稼動可能日】{available_date}\n【希望単価】{expected_price}万円\n"
                + "{resume_summary}\n第1希望：{interview_date_1}\nTEL: {sender_phone}\nEmail: {sender_email}");
        when(templateService.getById(5L)).thenReturn(template);

        SysUser sender = new SysUser();
        sender.setId(9L);
        sender.setUsername("sales1");
        sender.setRealName("営業 太郎");
        sender.setEmail("sales@example.com");
        sender.setRole("営業");
        when(sysUserMapper.selectById(9L)).thenReturn(sender);
        // 性別・年齢を解決できる管理者・HRで実行する（営業では伏せる。#1119）。
        var principal = new com.ses.config.LoginUser(sender,
                List.of(new SimpleGrantedAuthority("ROLE_HR")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));

        when(configService.getString("company.name", "")).thenReturn("自社株式会社");
        when(configService.getString("company.phone", "")).thenReturn("03-0000-0000");
        when(configService.getString("company.email", "")).thenReturn("info@example.com");
        when(mailService.send(anyString(), anyString(), anyString()))
                .thenReturn(mock(MailDispatchResult.class));

        ProposalApiController controller = new ProposalApiController(proposalService,
                mock(OpportunityService.class), engineerService, projectService,
                customerService, mailService, dataScope, mock(OrganizationScopeService.class),
                mock(CrmScopeService.class), mock(com.ses.service.security.ProjectAccessService.class));
        ReflectionTestUtils.setField(controller, "emailTemplateService", templateService);
        ReflectionTestUtils.setField(controller, "sysUserMapper", sysUserMapper);
        ReflectionTestUtils.setField(controller, "systemConfigService", configService);

        com.ses.mapper.EngineerSkillMapper engineerSkillMapper = mock(com.ses.mapper.EngineerSkillMapper.class);
        com.ses.mapper.SkillTagMapper skillTagMapper = mock(com.ses.mapper.SkillTagMapper.class);
        com.ses.entity.EngineerSkill engineerSkill = new com.ses.entity.EngineerSkill();
        engineerSkill.setEngineerId(2L);
        engineerSkill.setSkillId(7L);
        engineerSkill.setExperienceYears(5);
        when(engineerSkillMapper.selectList(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(engineerSkill));
        com.ses.entity.SkillTag java = new com.ses.entity.SkillTag();
        java.setId(7L);
        java.setSkillName("Java");
        when(skillTagMapper.selectBatchIds(org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(List.of(java));
        ReflectionTestUtils.setField(controller, "engineerSkillMapper", engineerSkillMapper);
        ReflectionTestUtils.setField(controller, "skillTagMapper", skillTagMapper);
        return new Fixture(controller, mailService);
    }
}
