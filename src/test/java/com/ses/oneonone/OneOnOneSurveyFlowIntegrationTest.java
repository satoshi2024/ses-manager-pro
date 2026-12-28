package com.ses.oneonone;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.EngineerSales;
import com.ses.entity.Notification;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSalesMapper;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.oneonone.OneOnOneRequestService;
import com.ses.service.survey.SurveyService;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1on1 / survey / privacy（T092 B2）統合テスト。
 * 1on1状態機械・confidential可視範囲（HR/管理者のみ）、surveyの未回答除外集計・匿名閾値・
 * confidential質問の非表示・キャンペーン配信通知を検証する（design §5/§6.1/§6.2, R4.1〜R4.4）。
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:oneonone-survey-flow-test;DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class OneOnOneSurveyFlowIntegrationTest {

    @Autowired
    private OneOnOneRequestService oneOnOneService;
    @Autowired
    private SurveyService surveyService;
    @Autowired
    private EngineerMapper engineerMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private EngineerAccountLinkMapper accountLinkMapper;
    @Autowired
    private EngineerSalesMapper engineerSalesMapper;
    @Autowired
    private NotificationMapper notificationMapper;
    @Autowired
    private SystemConfigService systemConfigService;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @Autowired
    private com.ses.mapper.UserOrganizationMapper userOrganizationMapper;
    @Autowired
    private com.ses.mapper.SurveyTemplateMapper surveyTemplateMapper;
    @Autowired
    private com.ses.mapper.SurveyCampaignMapper surveyCampaignMapper;
    @Autowired
    private com.ses.mapper.SurveyResponseMapper surveyResponseMapper;

    @BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
        // 匿名閾値を1にして平均値を確認可能にする（threshold検証はテスト末尾で3へ変更する）
        systemConfigService.put("survey.min-answers", "1", "テスト用閾値");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void oneOnOneフローが申請から日程確定実施済まで進みconfidentialは営業から見えない() {
        long engineerUser = insertUser("管理者");
        long salesUser = insertUser("営業");
        long hrUser = insertUser("HR");
        long orgId = createOrg();
        long engineerId = createEngineer(orgId);
        link(engineerId, engineerUser);
        assignSales(engineerId, salesUser);

        authenticate(engineerUser, "要員");
        OneOnOneRequestService.OneOnOneDto created = oneOnOneService.create(engineerId, salesUser,
                List.of(LocalDate.now().plusDays(3)));
        assertEquals("申請", created.status());

        // 営業: 担当要員の1on1を閲覧・日程確定・実施済
        authenticate(salesUser, "営業");
        OneOnOneRequestService.OneOnOneDto detailSales = oneOnOneService.detailManagement(created.id());
        assertNull(detailSales.privateNoteRef(), "営業にはprivate_note_refを出さない（design §6.2）");

        OneOnOneRequestService.OneOnOneDto scheduled =
                oneOnOneService.schedule(created.id(), LocalDate.now().plusDays(4));
        assertEquals("日程確定", scheduled.status());
        assertNotNull(scheduled.scheduledAt());

        // 予定日より前は実施済にできない（#1557の同型）。
        BusinessException early = assertThrows(BusinessException.class,
                () -> oneOnOneService.complete(created.id(), "早すぎる実施済"));
        assertEquals("error.oneOnOne.notStartedYet", early.getMessageKey());
        assertEquals("日程確定", oneOnOneService.detailManagement(created.id()).status());

        // 予定日が来た状態にして実施済にする。
        jdbcTemplate.update("UPDATE t_one_on_one_request SET scheduled_at = CURRENT_DATE"
                + " WHERE id = ?", created.id());

        OneOnOneRequestService.OneOnOneDto done =
                oneOnOneService.complete(created.id(), "面談実施。問題なし。");
        assertEquals("実施済", done.status());

        // HR: confidentialを保存して閲覧できる。営業の詳細にはprivate_note_refが入らない
        authenticate(hrUser, "HR");
        OneOnOneRequestService.OneOnOneDto hrView = oneOnOneService.savePrivateNote(created.id(), "要員が負荷を訴えている（HR限定向け）");
        assertNotNull(hrView.privateNoteRef());

        authenticate(salesUser, "営業");
        OneOnOneRequestService.OneOnOneDto salesView = oneOnOneService.detailManagement(created.id());
        assertNull(salesView.privateNoteRef());
        assertEquals("面談実施。問題なし。", salesView.employeeVisibleNote());

        // マネージャーにもprivateは出ない（配下要員として組織scope設定）
        long managerUser = insertUser("マネージャー");
        assignManager(managerUser, orgId);
        authenticate(managerUser, "マネージャー");
        OneOnOneRequestService.OneOnOneDto managerView = oneOnOneService.detailManagement(created.id());
        assertNull(managerView.privateNoteRef());

        // 本人は自分の実施記録を見られる
        authenticate(engineerUser, "要員");
        OneOnOneRequestService.OneOnOneDto own = oneOnOneService.detailOwn(engineerId, created.id());
        assertEquals("面談実施。問題なし。", own.employeeVisibleNote());
    }

    @Test
    void 取消済と実施済の1on1は管理側から再度取消できない() {
        long engineerUser = insertUser("管理者");
        long salesUser = insertUser("営業");
        long orgId = createOrg();
        long engineerId = createEngineer(orgId);
        link(engineerId, engineerUser);
        assignSales(engineerId, salesUser);

        authenticate(engineerUser, "要員");
        OneOnOneRequestService.OneOnOneDto created = oneOnOneService.create(engineerId, salesUser,
                List.of(LocalDate.now().plusDays(3)));

        authenticate(salesUser, "営業");
        // 理由なしの取消は画面を経由しないAPI直叩きでも拒否し、状態を変えない（#519）
        for (String blank : new String[] {null, "", "  "}) {
            BusinessException required = assertThrows(BusinessException.class,
                    () -> oneOnOneService.cancel(created.id(), blank));
            assertEquals(400, required.getCode());
            assertEquals("error.oneOnOne.cancelReasonRequired", required.getMessageKey());
        }
        BusinessException tooLong = assertThrows(BusinessException.class,
                () -> oneOnOneService.cancel(created.id(), "あ".repeat(2001)));
        assertEquals("error.oneOnOne.cancelReasonTooLong", tooLong.getMessageKey());
        assertEquals("申請", oneOnOneService.detailManagement(created.id()).status(),
                "理由の検証で拒否した取消は状態を変えない");

        OneOnOneRequestService.OneOnOneDto cancelled =
                oneOnOneService.cancel(created.id(), "  日程調整がつかないため  ");
        assertEquals("取消", cancelled.status());
        assertEquals("日程調整がつかないため", cancelled.cancellationReason(),
                "理由はtrimして管理側の記録に残す（#519）");
        assertEquals("日程調整がつかないため",
                oneOnOneService.detailManagement(created.id()).cancellationReason());
        authenticate(engineerUser, "要員");
        assertNull(oneOnOneService.detailOwn(engineerId, created.id()).cancellationReason(),
                "管理側の取消理由は要員本人のDTOに出さない");
        authenticate(salesUser, "営業");
        BusinessException again = assertThrows(BusinessException.class,
                () -> oneOnOneService.cancel(created.id(), "再度取消"));
        assertEquals(400, again.getCode());
        assertEquals("error.oneOnOne.invalidTransition", again.getMessageKey(),
                "取消済からの取消は不正な遷移として拒否する（#519）");

        authenticate(engineerUser, "要員");
        OneOnOneRequestService.OneOnOneDto second = oneOnOneService.create(engineerId, salesUser,
                List.of(LocalDate.now().plusDays(3)));
        authenticate(salesUser, "営業");
        oneOnOneService.schedule(second.id(), LocalDate.now().plusDays(4));
        assertEquals("取消", oneOnOneService.cancel(second.id(), "相手都合").status(), "日程確定は取消できる");

        // 実施済は取消できない（実施記録を取消で消さない）
        authenticate(engineerUser, "要員");
        OneOnOneRequestService.OneOnOneDto third = oneOnOneService.create(engineerId, salesUser,
                List.of(LocalDate.now().plusDays(3)));
        authenticate(salesUser, "営業");
        oneOnOneService.schedule(third.id(), LocalDate.now());
        assertEquals("実施済", oneOnOneService.complete(third.id(), "面談実施。").status());
        BusinessException completed = assertThrows(BusinessException.class,
                () -> oneOnOneService.cancel(third.id(), "取消希望"));
        assertEquals(400, completed.getCode());
        assertEquals("error.oneOnOne.invalidTransition", completed.getMessageKey(),
                "実施済からの取消は不正な遷移として拒否する");
        assertEquals("実施済", oneOnOneService.detailManagement(third.id()).status(),
                "拒否後も実施済のままである");
    }

    @Test
    void 当日でも開始時刻前の1on1は実施済にできない() {
        long engineerUser = insertUser("管理者");
        long salesUser = insertUser("営業");
        long orgId = createOrg();
        long engineerId = createEngineer(orgId);
        link(engineerId, engineerUser);
        assignSales(engineerId, salesUser);

        authenticate(engineerUser, "要員");
        OneOnOneRequestService.OneOnOneDto created = oneOnOneService.create(engineerId, salesUser,
                List.of(LocalDate.now().plusDays(1)));
        authenticate(salesUser, "営業");
        // 当日23:58開始。1on1側の日付判定だけでは通ってしまう（レビュー低1）。
        oneOnOneService.schedule(created.id(), LocalDate.now().atTime(23, 58), 60, null, null, null);
        BusinessException early = assertThrows(BusinessException.class,
                () -> oneOnOneService.complete(created.id(), "早すぎる実施済"));
        assertEquals("error.interview.notStartedYet", early.getMessageKey());
        assertEquals("日程確定", oneOnOneService.detailManagement(created.id()).status(),
                "拒否後は1on1も日程確定のままである");
    }

    @Test
    void surveyは未回答を母数に含めず匿名閾値未満を非表示にする() {
        long engineerUserA = insertUser("管理者");
        long engineerUserB = insertUser("管理者");
        long orgId = createOrg();
        long engineerA = createEngineer(orgId);
        long engineerB = createEngineer(orgId);
        link(engineerA, engineerUserA);
        link(engineerB, engineerUserB);

        authenticate(engineerUserA, "要員");
        assertThrows(BusinessException.class, () -> surveyService.createTemplate(
                        "satisfaction-" + System.nanoTime(), "稼働満足度", "", List.of(
                                new SurveyService.QuestionDef("q1", "満足度", "SCALE1_5", false))),
                "要員はテンプレートを作成できない");

        long hrUser = insertUser("HR");
        authenticate(hrUser, "HR");
        SurveyService.TemplateDto template = surveyService.createTemplate(
                "satisfaction-" + System.nanoTime(), "稼働満足度",
                "", List.of(
                        new SurveyService.QuestionDef("q1", "満足度", "SCALE1_5", false),
                        new SurveyService.QuestionDef("q2", "負荷感", "SCALE1_5_COMMENT", true)));
        SurveyService.CampaignDto campaign = surveyService.createCampaign(template.id(), "2026-08期", null, null);

        authenticate(engineerUserA, "要員");
        assertThrows(BusinessException.class, () -> surveyService.activateCampaign(campaign.id()),
                "要員はキャンペーンを配信開始できない");

        authenticate(hrUser, "HR");
        surveyService.activateCampaign(campaign.id());

        // 配信通知
        assertEquals(1, countNotification(engineerUserA, "SURVEY_CAMPAIGN", "survey-campaign:" + campaign.id()));

        // 回答（A: q1=4のみ（q2未回答）、B: q1=3、q2=2＋confidentialコメント）
        authenticate(engineerUserA, "要員");
        surveyService.submitAnswers(engineerA, campaign.id(), true, List.of(
                new SurveyService.AnswerInput("q1", 4, null, "PUBLIC")));
        authenticate(engineerUserB, "要員");
        surveyService.submitAnswers(engineerB, campaign.id(), true, List.of(
                new SurveyService.AnswerInput("q1", 3, null, "PUBLIC"),
                new SurveyService.AnswerInput("q2", 2, "confidential相談", "CONFIDENTIAL")));

        // HR集計: q1平均=(4+3)/2=3.5、q2平均=2.00（Aのq2未回答は母数から除外。0点として数えると1.00になる）
        authenticate(hrUser, "HR");
        SurveyService.AggregateResult aggregate = surveyService.aggregate(campaign.id());
        SurveyService.QuestionAggregate q1 = aggregate.questions().get(0);
        SurveyService.QuestionAggregate q2 = aggregate.questions().get(1);
        assertEquals(2, q1.answeredCount());
        assertEquals(new BigDecimal("3.50"), q1.average());
        assertEquals(1, q2.answeredCount(), "未回答（Aのq2）は母数から除外する（design §6.1）");
        assertEquals(new BigDecimal("2.00"), q2.average(), "未回答を0点として数えると(2+0)/2=1.00になるはず");

        // マネージャー: confidential質問（q2）は非表示（配下要員として組織scope設定）
        long managerUser = insertUser("マネージャー");
        assignManager(managerUser, orgId);
        authenticate(managerUser, "マネージャー");
        SurveyService.AggregateResult managerAgg = surveyService.aggregate(campaign.id());
        assertTrue(managerAgg.questions().get(1).hidden(), "confidential質問はマネージャーへ非表示（design §6.2）");
        assertTrue(managerAgg.questions().get(0).average() != null);

        // 匿名閾値: 回答数2 < 閾値3 → 非表示（design §5）
        systemConfigService.put("survey.min-answers", "3", "テスト用閾値");
        SurveyService.AggregateResult thresholdAgg = surveyService.aggregate(campaign.id());
        assertTrue(thresholdAgg.questions().get(0).hidden(), "最低回答数未満の質問は非表示（design §5）");
        assertEquals(0, thresholdAgg.questions().get(0).answeredCount(), "非表示時は実回答数も伏せる");
        assertEquals(0, thresholdAgg.questions().get(0).commentCount(), "非表示時は実コメント数も伏せる");
        assertTrue(thresholdAgg.segments().stream().filter(seg -> seg.hidden())
                .allMatch(seg -> seg.answeredEngineers() == 0), "非表示segmentは回答要員数も伏せる");
        assertEquals(0, thresholdAgg.retentionRisk().totalEvaluatedEngineers(), "非表示時は評価対象数も伏せる");

        // 個別回答はHR/管理者のみ。マネージャーは403
        authenticate(managerUser, "マネージャー");
        assertThrows(BusinessException.class, () -> surveyService.responses(campaign.id()));
        authenticate(hrUser, "HR");
        List<SurveyService.ResponseView> responses = surveyService.responses(campaign.id());
        assertTrue(responses.stream().anyMatch(r -> "confidential相談".equals(r.comment())
                && "CONFIDENTIAL".equals(r.commentVisibility())));
    }

    @Test
    void 自組織外のマネージャーを指定すると400になる() {
        long hrUser = insertUser("HR");
        long engineerUser = insertUser("要員");
        long managerAUser = insertUser("マネージャー");
        long managerBUser = insertUser("マネージャー");

        long orgA = createOrg();
        long orgB = createOrg();

        assignManager(managerAUser, orgA);
        assignManager(managerBUser, orgB);

        long engineerId = createEngineer(orgA);
        link(engineerId, engineerUser);

        authenticate(engineerUser, "要員");
        // orgAのマネージャーAはOK
        OneOnOneRequestService.OneOnOneDto ok = oneOnOneService.create(engineerId, managerAUser,
                List.of(LocalDate.now().plusDays(3)));
        assertNotNull(ok);

        // orgBのマネージャーBはNG (400)
        BusinessException ex = assertThrows(BusinessException.class, () ->
                oneOnOneService.create(engineerId, managerBUser, List.of(LocalDate.now().plusDays(4))));
        assertEquals(400, ex.getCode());

        // 無効(status=0)のマネージャーはNG (400) (R1-P1-07)
        sysUserMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<com.ses.entity.SysUser>()
                .eq("id", managerAUser).set("status", 0));
        BusinessException exInactive = assertThrows(BusinessException.class, () ->
                oneOnOneService.create(engineerId, managerAUser, List.of(LocalDate.now().plusDays(4))));
        assertEquals(400, exInactive.getCode());
    }

    @Test
    void confidential秘密メモはHRのみまたは指定管理者のみ閲覧可能() {
        long hrUser = insertUser("HR");
        long regularAdmin = insertUser("管理者");
        long salesUser = insertUser("営業");
        long engineerUser = insertUser("要員");
        long orgId = createOrg();
        long engineerId = createEngineer(orgId);
        link(engineerId, engineerUser);
        assignPrimarySales(engineerId, salesUser);

        authenticate(engineerUser, "要員");
        OneOnOneRequestService.OneOnOneDto created = oneOnOneService.create(engineerId, salesUser,
                List.of(LocalDate.now().plusDays(2)));

        // HRが秘密メモを登録
        authenticate(hrUser, "HR");
        oneOnOneService.savePrivateNote(created.id(), "HRのみの秘密メモ");

        // 一般管理者（明示権限グループ割当なし）はprivateNoteRefがnull (R1-P1-07)
        authenticate(regularAdmin, "管理者");
        OneOnOneRequestService.OneOnOneDto adminView = oneOnOneService.detailManagement(created.id());
        assertNull(adminView.privateNoteRef(), "未指定一般管理者にはconfidentialメモは不可視");

        // HRは閲覧可能
        authenticate(hrUser, "HR");
        OneOnOneRequestService.OneOnOneDto hrView = oneOnOneService.detailManagement(created.id());
        assertNotNull(hrView.privateNoteRef(), "HRにはconfidentialメモが可視");
    }

    @Test
    void サーベイ期間境界値と期間外の検証() {
        long hrUser = insertUser("HR");
        long engineerUser = insertUser("要員");
        long engineerId = createEngineer();
        link(engineerId, engineerUser);

        authenticate(hrUser, "HR");
        SurveyService.TemplateDto t = surveyService.createTemplate("KEY-BOUND-" + System.nanoTime(), "期間テスト", null,
                List.of(new SurveyService.QuestionDef("q1", "設問1", "SCALE1_5", false)));

        // 期間: 本日から2日後まで
        LocalDate today = LocalDate.now();
        LocalDate twoDaysLater = today.plusDays(2);
        SurveyService.CampaignDto c = surveyService.createCampaign(t.id(), "期間検証キャンペーン", today, twoDaysLater);
        surveyService.activateCampaign(c.id());

        // 本日（開始日当日）はmyActiveCampaignsに含まれ回答可能
        authenticate(engineerUser, "要員");
        List<SurveyService.CampaignDto> active = surveyService.myActiveCampaigns(engineerId);
        assertTrue(active.stream().anyMatch(camp -> camp.id().equals(c.id())));

        surveyService.submitAnswers(engineerId, c.id(), true, List.of(
                new SurveyService.AnswerInput("q1", 4, null, "PUBLIC")));

        // 終了日翌日以降は回答不可
        surveyCampaignMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<com.ses.entity.SurveyCampaign>()
                .eq("id", c.id())
                .set("period_from", today.minusDays(5))
                .set("period_to", today.minusDays(1)));

        BusinessException exAfter = assertThrows(BusinessException.class, () ->
                surveyService.submitAnswers(engineerId, c.id(), true, List.of(
                        new SurveyService.AnswerInput("q1", 5, null, "PUBLIC"))));
        assertEquals(400, exAfter.getCode());
    }

    @Test
    void サーベイ作成後に元テンプレートが更新されてもsnapshotVersionと回答定義が保持される() {
        long hrUser = insertUser("HR");
        long engineerUser = insertUser("要員");
        long engineerId = createEngineer();
        link(engineerId, engineerUser);

        authenticate(hrUser, "HR");
        SurveyService.TemplateDto t = surveyService.createTemplate("KEY-VER-UPD-" + System.nanoTime(), "バージョンテスト", null,
                List.of(new SurveyService.QuestionDef("q1", "設問1(v1)", "SCALE1_5", false)));

        SurveyService.CampaignDto c = surveyService.createCampaign(t.id(), "バージョン検証キャンペーン", null, null);
        surveyService.activateCampaign(c.id());
        assertEquals(1, c.templateVersion());

        // 元テンプレートを更新（v2へ）
        surveyTemplateMapper.update(null, new com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<com.ses.entity.SurveyTemplate>()
                .eq("id", t.id())
                .set("version", 2)
                .set("questions_json", "[{\"key\":\"q_v2\",\"label\":\"新設問\",\"type\":\"SCALE1_5\",\"confidential\":false}]"));

        // 要員が回答送信 -> snapshotVersion (v1) が保存・返却されること (R1-P1-08)
        authenticate(engineerUser, "要員");
        SurveyService.MyCampaignDetail detail = surveyService.myCampaignDetail(engineerId, c.id());
        assertEquals(1, detail.templateVersion(), "キャンペーンのsnapshot version (1) が返るべき");
        assertEquals("q1", detail.questions().get(0).key(), "snapshotの設問が返るべき");

        surveyService.submitAnswers(engineerId, c.id(), true, List.of(
                new SurveyService.AnswerInput("q1", 5, null, "PUBLIC")));

        com.ses.entity.SurveyResponse resp = surveyResponseMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.ses.entity.SurveyResponse>()
                        .eq(com.ses.entity.SurveyResponse::getCampaignId, c.id())
                        .eq(com.ses.entity.SurveyResponse::getEngineerId, engineerId));
        assertNotNull(resp);
        assertEquals(1, resp.getTemplateVersion(), "回答行のtemplate_versionはsnapshot version 1であるべき");
    }

    @Test
    void 匿名性閾値未満の質問別リスク分析は集計から除外される() {
        long hrUser = insertUser("HR");
        long engUser1 = insertUser("要員");
        long engUser2 = insertUser("要員");
        long engId1 = createEngineer();
        long engId2 = createEngineer();
        link(engId1, engUser1);
        link(engId2, engUser2);

        authenticate(hrUser, "HR");
        SurveyService.TemplateDto t = surveyService.createTemplate("KEY-ANON-" + System.nanoTime(), "匿名性テスト", null,
                List.of(new SurveyService.QuestionDef("q1", "設問1", "SCALE1_5", false)));
        SurveyService.CampaignDto c = surveyService.createCampaign(t.id(), "匿名性キャンペーン", null, null);
        surveyService.activateCampaign(c.id());

        // 2名回答
        authenticate(engUser1, "要員");
        surveyService.submitAnswers(engId1, c.id(), true, List.of(new SurveyService.AnswerInput("q1", 2, null, "PUBLIC")));
        authenticate(engUser2, "要員");
        surveyService.submitAnswers(engId2, c.id(), true, List.of(new SurveyService.AnswerInput("q1", 1, null, "PUBLIC")));

        // minAnswers=3の場合、回答数2件は閾値未満（R1-P1-10）
        systemConfigService.put("survey.min-answers", "3", "テスト用閾値3");
        authenticate(hrUser, "HR");
        SurveyService.AggregateResult agg = surveyService.aggregate(c.id());
        assertNotNull(agg);
        assertTrue(agg.retentionRisk().hidden(), "回答数がminAnswers未満のためリスクサマリーはhidden");
        assertTrue(agg.retentionRisk().topRiskFactors().isEmpty(), "回答数がminAnswers未満のためリスクファクターは非表示");
        assertTrue(agg.questions().get(0).hidden(), "質問別集計も非表示");
    }

    @Test
    void コメント形式の設問はコメント件数で匿名閾値を判定し非表示の理由を返す() {
        long hrUser = insertUser("HR");
        long orgId = createOrg();
        long[] engineers = new long[3];
        long[] users = new long[3];
        for (int i = 0; i < 3; i++) {
            users[i] = insertUser("要員");
            engineers[i] = createEngineer(orgId);
            link(engineers[i], users[i]);
        }

        authenticate(hrUser, "HR");
        SurveyService.TemplateDto t = surveyService.createTemplate("KEY-COMMENT-" + System.nanoTime(), "コメント集計", null,
                List.of(new SurveyService.QuestionDef("q1", "現場での困りごとはありますか", "COMMENT", false),
                        new SurveyService.QuestionDef("q2", "人事への相談", "COMMENT", true)));
        SurveyService.CampaignDto c = surveyService.createCampaign(t.id(), "コメント集計キャンペーン", null, null);
        surveyService.activateCampaign(c.id());

        for (int i = 0; i < 3; i++) {
            authenticate(users[i], "要員");
            surveyService.submitAnswers(engineers[i], c.id(), true, List.of(
                    new SurveyService.AnswerInput("q1", null, "困りごと" + i, "PUBLIC"),
                    new SurveyService.AnswerInput("q2", null, i < 2 ? "相談" + i : null, "CONFIDENTIAL")));
        }

        systemConfigService.put("survey.min-answers", "3", "テスト用閾値3");
        authenticate(hrUser, "HR");
        SurveyService.AggregateResult agg = surveyService.aggregate(c.id());
        SurveyService.QuestionAggregate q1 = agg.questions().get(0);
        assertEquals("COMMENT", q1.type());
        assertEquals(3, q1.commentCount());
        assertTrue(!q1.hidden(), "コメント3件は閾値3以上なので表示する（点数回答0件でも非表示にしない）");
        assertNull(q1.hiddenReason());
        SurveyService.QuestionAggregate q2 = agg.questions().get(1);
        assertTrue(q2.hidden(), "コメント2件は閾値3未満なので非表示");
        assertEquals(SurveyService.HIDDEN_INSUFFICIENT_ANSWERS, q2.hiddenReason());

        long managerUser = insertUser("マネージャー");
        assignManager(managerUser, orgId);
        authenticate(managerUser, "マネージャー");
        SurveyService.AggregateResult managerAgg = surveyService.aggregate(c.id());
        assertTrue(managerAgg.questions().get(1).hidden());
        assertEquals(SurveyService.HIDDEN_CONFIDENTIAL, managerAgg.questions().get(1).hiddenReason(),
                "機密設問は回答数不足ではなく機密である理由で非表示にする");
    }

    // ----------------------------------------------------------------
    // ヘルパー
    // ----------------------------------------------------------------

    void assignPrimarySales(Long engineerId, Long salesUserId) {
        engineerSalesMapper.delete(new LambdaQueryWrapper<EngineerSales>()
                .eq(EngineerSales::getEngineerId, engineerId));
        EngineerSales es = new EngineerSales();
        es.setEngineerId(engineerId);
        es.setSalesUserId(salesUserId);
        es.setPrimaryFlag(1);
        es.setAssignedAt(java.time.LocalDate.now());
        engineerSalesMapper.insert(es);
    }

    private long countNotification(Long userId, String type, String dedupeKeyBase) {
        return notificationMapper.selectCount(new LambdaQueryWrapper<Notification>()
                .eq(Notification::getType, type)
                .eq(Notification::getDedupeKey, dedupeKeyBase + "#u" + userId)
                .eq(Notification::getRecipientUserId, userId));
    }

    long insertUser(String role) {
        SysUser user = SysUser.builder()
                .username("b2-" + System.nanoTime())
                .password("x")
                .realName("B2テスト")
                .role("要員".equals(role) ? "管理者" : role)
                .status(1)
                .tenantId("default")
                .build();
        sysUserMapper.insert(user);
        return user.getId();
    }

    long createEngineer(Long organizationId) {
        Engineer engineer = Engineer.builder()
                .fullName("B2要員-" + System.nanoTime())
                .employmentType("正社員")
                .status("Bench")
                .organizationId(organizationId)
                .tenantId("default")
                .build();
        engineerMapper.insert(engineer);
        jdbcTemplate.update("DELETE FROM t_engineer_accounting_history WHERE engineer_id = ?", engineer.getId());
        return engineer.getId();
    }

    long createEngineer() {
        return createEngineer(null);
    }

    long createOrg() {
        String code = "B2ORG-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 70002, ?, ?, '部門', '2026-01-01', '有効')", code, "B2組織-" + System.nanoTime());
        return jdbcTemplate.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
    }

    void assignManager(Long managerUserId, Long organizationId) {
        jdbcTemplate.update("DELETE FROM t_user_organization WHERE user_id = ?", managerUserId);
        com.ses.entity.UserOrganization row = new com.ses.entity.UserOrganization();
        row.setTenantId("default");
        row.setUserId(managerUserId);
        row.setOrganizationId(organizationId);
        row.setPrimaryFlag(1);
        row.setValidFrom(LocalDate.of(2026, 1, 1));
        row.setValidTo(null);
        userOrganizationMapper.insert(row);
    }

    void link(Long engineerId, Long sysUserId) {
        accountLinkMapper.delete(new LambdaQueryWrapper<EngineerAccountLink>()
                .eq(EngineerAccountLink::getEngineerId, engineerId));
        accountLinkMapper.delete(new LambdaQueryWrapper<EngineerAccountLink>()
                .eq(EngineerAccountLink::getSysUserId, sysUserId));
        EngineerAccountLink link = new EngineerAccountLink();
        link.setTenantId("default");
        link.setEngineerId(engineerId);
        link.setSysUserId(sysUserId);
        accountLinkMapper.insert(link);
    }

    void assignSales(Long engineerId, Long salesUserId) {
        EngineerSales sales = EngineerSales.builder()
                .engineerId(engineerId)
                .salesUserId(salesUserId)
                .primaryFlag(1)
                .assignedAt(LocalDate.now())
                .build();
        engineerSalesMapper.insert(sales);
    }

    void authenticate(long userId, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(String.valueOf(userId), "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }
}
