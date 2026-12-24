package com.ses.service.survey;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.Notification;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1153（引き算で隠した組織の回答が分かる）/ #1154（自由記述本文）/
 * #1155（対象指定・回答率・催促）の回帰テスト。
 */
@SpringBootTest
@Transactional
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:survey-issue1153-test;DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SurveyPrivacyTargetIssue1153Test {

    @Autowired
    private SurveyService surveyService;
    @Autowired
    private EngineerMapper engineerMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private EngineerAccountLinkMapper accountLinkMapper;
    @Autowired
    private NotificationMapper notificationMapper;
    @Autowired
    private SystemConfigService systemConfigService;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        systemConfigService.put("survey.min-answers", "3", "テスト用閾値");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void 隠した組織は引き算で分からないよう見えている組織も隠し自由記述は名前なしで読める() {
        long hrUser = insertUser("HR");
        long orgA = createOrg();
        long orgB = createOrg();
        // 開発1部相当: 3人が 5,4,3。開発2部相当: 1人だけが 1（閾値3未満で非表示）。
        long[] engineersA = new long[3];
        long[] usersA = new long[3];
        for (int i = 0; i < 3; i++) {
            engineersA[i] = createEngineer(orgA);
            usersA[i] = insertUser("管理者");
            link(engineersA[i], usersA[i]);
        }
        long engineerB = createEngineer(orgB);
        long userB = insertUser("管理者");
        link(engineerB, userB);

        authenticate(hrUser, "HR");
        SurveyService.TemplateDto template = surveyService.createTemplate(
                "issue1153-" + System.nanoTime(), "満足度", "", List.of(
                        new SurveyService.QuestionDef("q1", "満足度", "SCALE1_5_COMMENT", false)));
        SurveyService.CampaignDto campaign = surveyService.createCampaign(template.id(), "集計", null, null);
        surveyService.activateCampaign(campaign.id());

        int[] values = {5, 4, 3};
        for (int i = 0; i < 3; i++) {
            authenticate(usersA[i], "要員");
            surveyService.submitAnswers(engineersA[i], campaign.id(), true, List.of(
                    new SurveyService.AnswerInput("q1", values[i], "コメントA" + i, "PUBLIC")));
        }
        authenticate(userB, "要員");
        surveyService.submitAnswers(engineerB, campaign.id(), true, List.of(
                new SurveyService.AnswerInput("q1", 1, "コメントB", "PUBLIC")));

        authenticate(hrUser, "HR");
        SurveyService.AggregateResult aggregate = surveyService.aggregate(campaign.id());

        // 全体は見える（4件・平均3.25）。
        SurveyService.QuestionAggregate q1 = aggregate.questions().get(0);
        assertEquals(4, q1.answeredCount());
        assertEquals(new BigDecimal("3.25"), q1.average());
        // 自由記述本文はHRが名前なしで読める（#1154）。
        assertEquals(4, q1.comments().size());
        assertTrue(q1.comments().contains("コメントB"));

        // 隠した組織（1人）の引き算ができないよう、見えていた3人の組織も隠れる（#1153）。
        // どちらか一方でも平均・件数・回答要員数が出ると 13-12=1 と分かってしまう。
        assertEquals(2, aggregate.segments().size());
        assertTrue(aggregate.retentionRisk().hidden(),
                "隠したsegmentがあるときは混ぜた平均から復元できないようリテンション集計も出さない");
        assertTrue(aggregate.segments().stream().allMatch(seg -> seg.hidden()
                        && seg.answeredEngineers() == 0 && seg.questions().isEmpty()),
                "相補的に隠したsegmentも件数・設問を出さない: " + aggregate.segments());
    }

    @Test
    void 自由記述は閾値未満では本文も出ない() {
        long hrUser = insertUser("HR");
        long org = createOrg();
        long[] engineers = new long[2];
        long[] users = new long[2];
        for (int i = 0; i < 2; i++) {
            engineers[i] = createEngineer(org);
            users[i] = insertUser("管理者");
            link(engineers[i], users[i]);
        }
        authenticate(hrUser, "HR");
        SurveyService.TemplateDto template = surveyService.createTemplate(
                "issue1154-" + System.nanoTime(), "自由記述", "", List.of(
                        new SurveyService.QuestionDef("q1", "意見", "COMMENT", false)));
        SurveyService.CampaignDto campaign = surveyService.createCampaign(template.id(), "自由記述", null, null);
        surveyService.activateCampaign(campaign.id());
        for (int i = 0; i < 2; i++) {
            authenticate(users[i], "要員");
            surveyService.submitAnswers(engineers[i], campaign.id(), true, List.of(
                    new SurveyService.AnswerInput("q1", null, "本文" + i, "PUBLIC")));
        }
        authenticate(hrUser, "HR");
        SurveyService.QuestionAggregate q1 = surveyService.aggregate(campaign.id()).questions().get(0);
        assertTrue(q1.hidden());
        assertTrue(q1.comments().isEmpty(), "閾値未満では本文を出さない");
        assertEquals(0, q1.commentCount());
    }

    @Test
    void 対象指定と回答率と催促() {
        long hrUser = insertUser("HR");
        long org = createOrg();
        long[] engineers = new long[5];
        long[] users = new long[5];
        for (int i = 0; i < 5; i++) {
            engineers[i] = createEngineer(org);
            users[i] = insertUser("管理者");
            link(engineers[i], users[i]);
        }
        authenticate(hrUser, "HR");
        SurveyService.TemplateDto template = surveyService.createTemplate(
                "issue1155-" + System.nanoTime(), "満足度", "", List.of(
                        new SurveyService.QuestionDef("q1", "満足度", "SCALE1_5", false)));
        // 対象は先頭4人だけ。
        SurveyService.CampaignDto campaign = surveyService.createCampaign(
                template.id(), "対象指定", null, null,
                List.of(engineers[0], engineers[1], engineers[2], engineers[3]));
        assertEquals(4, campaign.targetEngineerIds().size());
        surveyService.activateCampaign(campaign.id());

        // 配信通知は対象だけ。
        assertEquals(1, countNotification(users[0], "SURVEY_CAMPAIGN"));
        assertEquals(1, countNotification(users[3], "SURVEY_CAMPAIGN"));
        assertEquals(0, countNotification(users[4], "SURVEY_CAMPAIGN"));

        // 対象外は一覧に出ず、回答もできない。
        authenticate(users[4], "要員");
        assertTrue(surveyService.myActiveCampaigns(engineers[4]).stream()
                .noneMatch(c -> c.id().equals(campaign.id())));
        BusinessException ex = assertThrows(BusinessException.class, () ->
                surveyService.submitAnswers(engineers[4], campaign.id(), true, List.of(
                        new SurveyService.AnswerInput("q1", 5, null, "PUBLIC"))));
        assertEquals(403, ex.getCode());

        // 対象3人が回答 → 回答率 3/4 = 75.0%
        for (int i = 0; i < 3; i++) {
            authenticate(users[i], "要員");
            surveyService.submitAnswers(engineers[i], campaign.id(), true, List.of(
                    new SurveyService.AnswerInput("q1", 4, null, "PUBLIC")));
        }
        authenticate(hrUser, "HR");
        SurveyService.AggregateResult aggregate = surveyService.aggregate(campaign.id());
        assertEquals(4, aggregate.targetCount());
        assertEquals(3L, aggregate.answeredCount());
        assertEquals(new BigDecimal("75.0"), aggregate.responseRatePercent());

        // 催促は未回答の対象1人だけ。
        assertEquals(1, surveyService.remindNonRespondents(campaign.id()));
        assertEquals(0, countNotification(users[0], "SURVEY_REMINDER"));
        assertEquals(1, countNotification(users[3], "SURVEY_REMINDER"));
        assertEquals(0, countNotification(users[4], "SURVEY_REMINDER"));
    }

    private long countNotification(Long userId, String type) {
        return notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getType, type)
                .eq(Notification::getRecipientUserId, userId));
    }

    long insertUser(String role) {
        SysUser user = SysUser.builder()
                .username("s1153-" + System.nanoTime())
                .password("x")
                .realName("テスト")
                .role(role)
                .status(1)
                .tenantId("default")
                .build();
        sysUserMapper.insert(user);
        return user.getId();
    }

    long createEngineer(Long organizationId) {
        Engineer engineer = Engineer.builder()
                .fullName("要員-" + System.nanoTime())
                .employmentType("正社員")
                .status("Bench")
                .organizationId(organizationId)
                .tenantId("default")
                .build();
        engineerMapper.insert(engineer);
        jdbcTemplate.update("DELETE FROM t_engineer_accounting_history WHERE engineer_id = ?", engineer.getId());
        return engineer.getId();
    }

    long createOrg() {
        String code = "S1153ORG-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 70002, ?, ?, '部門', '2026-01-01', '有効')", code, "組織-" + System.nanoTime());
        return jdbcTemplate.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
    }

    void link(Long engineerId, Long sysUserId) {
        EngineerAccountLink link = new EngineerAccountLink();
        link.setTenantId("default");
        link.setEngineerId(engineerId);
        link.setSysUserId(sysUserId);
        accountLinkMapper.insert(link);
    }

    void authenticate(long userId, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(String.valueOf(userId), "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }
}
