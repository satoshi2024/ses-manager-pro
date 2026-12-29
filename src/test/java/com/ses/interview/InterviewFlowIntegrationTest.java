package com.ses.interview;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Candidate;
import com.ses.entity.CustomerContact;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.Proposal;
import com.ses.entity.SysUser;
import com.ses.mapper.CandidateMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.interview.CalendarConnectionService;
import com.ses.service.interview.InterviewService;
import com.ses.service.oneonone.OneOnOneRequestService;
import org.apache.ibatis.cache.CacheKey;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #1254〜#1256 受入れ基準の統合テスト（実在データは使わない）。 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:interview-flow-test;DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@Transactional
class InterviewFlowIntegrationTest {

    @Autowired InterviewService interviewService;
    @Autowired CalendarConnectionService calendarService;
    @Autowired OneOnOneRequestService oneOnOneService;
    @Autowired SysUserMapper sysUserMapper;
    @Autowired EngineerMapper engineerMapper;
    @Autowired ProposalMapper proposalMapper;
    @Autowired CandidateMapper candidateMapper;
    @Autowired CustomerContactMapper customerContactMapper;
    @Autowired EngineerAccountLinkMapper accountLinkMapper;
    @Autowired NotificationMapper notificationMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.ses.mapper.InterviewScheduleMapper scheduleMapper;
    @Autowired org.mybatis.spring.SqlSessionTemplate sqlSessionTemplate;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    com.ses.service.SystemConfigService systemConfigService;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    com.ses.service.MailService mailService;

    @BeforeEach
    void setUp() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Test
    void 提案面談の登録確定変更と派遣制限と段階不変() {
        long sales = insertUser("営業", "sales@example.com");
        long engineerId = createEngineer("山田太郎", "Y.T");
        long proposalId = createProposal(engineerId);
        authenticate(sales, "営業");

        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING",
                LocalDateTime.now().plusDays(2).withHour(10).withMinute(0),
                List.of(participant("ENGINEER", engineerId), participant("USER", sales))));
        assertEquals("ADJUSTING", created.status());
        assertTrue(created.warnings().contains("interview.warning.outsourcingNomination"));
        // 段階は自動で変わらない
        assertEquals("書類選考中", proposalMapper.selectById(proposalId).getStatus());
        // かんばんの次の面談
        assertNotNull(interviewService.nextForSubject("PROPOSAL", proposalId));

        InterviewService.InterviewDto confirmed = interviewService.confirm(created.id(), created.version());
        assertEquals("CONFIRMED", confirmed.status());
        String uid = confirmed.calendarUid();
        int sequence = confirmed.calendarSequence();

        InterviewService.InterviewDto moved = interviewService.reschedule(confirmed.id(),
                confirmed.startAt().plusDays(1), null, confirmed.version());
        assertEquals(uid, moved.calendarUid(), "UIDは変わらない");
        assertEquals(sequence + 1, moved.calendarSequence(), "SEQUENCEが1増える");
        Long history = jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_interview_history WHERE schedule_id = ?", Long.class, created.id());
        assertTrue(history >= 3, "履歴に前後が残る");

        // 同時更新は409
        BusinessException conflict = assertThrows(BusinessException.class,
                () -> interviewService.cancel(moved.id(), confirmed.version()));
        assertEquals(409, conflict.getCode());

        // 派遣では面談を登録できない。職場見学は本人の希望が必須。
        BusinessException dispatch = assertThrows(BusinessException.class, () -> interviewService.create(
                request("PROPOSAL", proposalId, "CLIENT_MEETING", "DISPATCH",
                        LocalDateTime.now().plusDays(3), List.of())));
        assertEquals(400, dispatch.getCode());
        assertThrows(BusinessException.class, () -> interviewService.create(
                request("PROPOSAL", proposalId, "WORKPLACE_VISIT", "DISPATCH",
                        LocalDateTime.now().plusDays(3), List.of())));
        InterviewService.SaveRequest visit = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "WORKPLACE_VISIT", 1, "DISPATCH", true, LocalDate.now(),
                LocalDateTime.now().plusDays(3), null, "ONSITE", "現地", null, null,
                null, null, null, List.of());
        assertNotNull(interviewService.create(visit).id());
        // 紹介予定派遣は面談も選べる
        assertNotNull(interviewService.create(request("PROPOSAL", proposalId, "CLIENT_MEETING",
                "TEMP_TO_PERM", LocalDateTime.now().plusDays(4), List.of())).id());
        // https以外の会議URLは拒否
        InterviewService.SaveRequest badUrl = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "UNDECIDED", false, null,
                LocalDateTime.now().plusDays(5), null, "ONLINE", null, "http://example.com",
                null, null, null, null, List.of());
        assertThrows(BusinessException.class, () -> interviewService.create(badUrl));
    }

    @Test
    void 候補者面接はマネージャーに見えず要員応答にメモが無い() {
        long hr = insertUser("HR", "hr@example.com");
        long manager = insertUser("マネージャー", "mgr@example.com");
        long engineerId = createEngineer("佐藤花子", "S.H");
        Candidate candidate = new Candidate();
        candidate.setTenantId("default");
        candidate.setName("候補者A");
        candidate.setContactEmail("candidate@example.com");
        candidate.setCurrentStage("書類選考");
        candidateMapper.insert(candidate);

        authenticate(hr, "HR");
        InterviewService.SaveRequest req = new InterviewService.SaveRequest(
                "CANDIDATE", candidate.getId(), "RECRUIT_INTERVIEW", 1, null, false, null,
                LocalDateTime.now().plusDays(2), null, "ONLINE", null, "https://meet.example.com/x",
                null, "社内メモ秘密", "結果メモ秘密", null,
                List.of(participant("CANDIDATE", candidate.getId()), participant("ENGINEER", engineerId)));
        InterviewService.InterviewDto created = interviewService.create(req);
        assertNotNull(interviewService.nextForSubject("CANDIDATE", candidate.getId()));

        authenticate(manager, "マネージャー");
        assertTrue(interviewService.list(null, null, null, null, null, null, 1, 50)
                .getRecords().stream().noneMatch(r -> r.id().equals(created.id())),
                "マネージャーの一覧に出ない");
        BusinessException notFound = assertThrows(BusinessException.class,
                () -> interviewService.detail(created.id()));
        assertEquals(404, notFound.getCode());

        // 要員本人: 日時・場所・URLだけ（メモ項目自体が無いDTO）
        List<InterviewService.MyInterviewDto> mine = interviewService.myInterviews(engineerId);
        assertEquals(1, mine.size());
        assertEquals("https://meet.example.com/x", mine.get(0).meetingUrl());
    }

    @Test
    void 候補日確定と案内メールと通知の二重防止() {
        long sales = insertUser("営業", "sales2@example.com");
        long engineerId = createEngineer("鈴木一郎", "S.I");
        long proposalId = createProposal(engineerId);
        CustomerContact contact = new CustomerContact();
        contact.setCustomerId(1L);
        contact.setName("顧客担当");
        contact.setEmail("contact@example.com");
        contact.setValidFrom(java.time.LocalDate.now());
        customerContactMapper.insert(contact);
        authenticate(sales, "営業");

        LocalDateTime base = LocalDateTime.now().plusDays(3).withHour(10).withMinute(0).withSecond(0).withNano(0);
        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING", base,
                List.of(participant("ENGINEER", engineerId), participant("USER", sales),
                        participant("CUSTOMER_CONTACT", contact.getId()))));
        List<InterviewService.SlotDto> slots = interviewService.addSlots(created.id(), List.of(
                new InterviewService.SlotInput(base, null),
                new InterviewService.SlotInput(base.plusHours(2), null),
                new InterviewService.SlotInput(base.plusDays(1), null)));
        assertEquals(3, slots.size());
        String copy = interviewService.slotCopyText(created.id(), "ja");
        assertTrue(copy.contains("1) ") && copy.contains("10:00〜11:00"), copy);

        long notificationsBefore = notificationMapper.selectCount(null);
        InterviewService.InterviewDto confirmed =
                interviewService.confirmSlot(created.id(), slots.get(1).id(), created.version());
        assertEquals("CONFIRMED", confirmed.status());
        assertEquals(base.plusHours(2), confirmed.startAt());
        List<InterviewService.SlotDto> after = interviewService.slots(created.id());
        assertEquals(1, after.stream().filter(s -> "CONFIRMED".equals(s.status())).count());
        assertEquals(2, after.stream().filter(s -> "DECLINED".equals(s.status())).count());
        assertTrue(notificationMapper.selectCount(null) > notificationsBefore, "社内参加者に通知");

        // 案内メール: 社外宛てに要員氏名・社内メモを出さない
        InterviewService.MailPreview preview = interviewService.mailPreview(created.id(),
                new InterviewService.MailRequest("INVITE", null, false, null, null));
        assertFalse(preview.subject().contains("鈴木一郎"));
        assertFalse(preview.body().contains("鈴木一郎"), preview.body());
        assertTrue(preview.body().contains("S.I"), preview.body());
        List<InterviewService.MailResultDto> sent = interviewService.sendMail(created.id(),
                new InterviewService.MailRequest("INVITE", null, false, null, null));
        assertEquals(2, sent.size(), "1通1宛先（メール未登録の要員は送らない）");
        assertTrue(sent.stream().allMatch(m -> m.mailDeliveryId() != null));
        assertEquals(2, interviewService.mailHistory(created.id()).size());

        // 前日通知は2回出ない。取消した予定には出ない。
        LocalDateTime dayBefore = confirmed.startAt().toLocalDate().minusDays(1).atTime(17, 0);
        int first = interviewService.dispatchReminders(dayBefore);
        int second = interviewService.dispatchReminders(dayBefore.plusMinutes(1));
        assertTrue(first > 0);
        assertEquals(0, second, "前日の通知が2回出ない");
    }

    @Test
    void 購読URLは本人の予定だけで作り直しで旧URLが無効になる() {
        long sales = insertUser("営業", "sales3@example.com");
        long other = insertUser("営業", "other@example.com");
        long engineerId = createEngineer("高橋次郎", "T.J");
        long proposalId = createProposal(engineerId);
        authenticate(sales, "営業");
        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING",
                LocalDateTime.now().plusDays(2), List.of(participant("USER", sales))));
        interviewService.confirm(created.id(), created.version());

        CalendarConnectionService.IssuedSubscription issued =
                calendarService.issueSubscription(false, false, false);
        String token = issued.url().substring(issued.url().lastIndexOf('/') + 1).replace(".ics", "");
        String feed = calendarService.feed(token);
        assertNotNull(feed);
        assertTrue(feed.contains("METHOD:PUBLISH"));
        assertTrue(feed.contains(created.calendarUid()));
        assertFalse(feed.contains("高橋次郎"), "要員名は初期値で出さない");
        assertFalse(feed.contains("@example.com"), "参加者のメールを出さない");
        // DBに平文tokenが無い
        Long plain = jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_user_calendar_subscription WHERE token_hash = ?",
                Long.class, token);
        assertEquals(0L, plain);

        CalendarConnectionService.IssuedSubscription reissued =
                calendarService.issueSubscription(false, false, false);
        assertNull(calendarService.feed(token), "作り直すと旧URLは404相当");
        String newToken = reissued.url().substring(reissued.url().lastIndexOf('/') + 1).replace(".ics", "");
        assertNotNull(calendarService.feed(newToken));
        calendarService.disableSubscription();
        assertNull(calendarService.feed(newToken), "停止したURLも404相当");
        assertNull(calendarService.feed("wrong-token"));

        // 他人の購読には自分の予定が出ない
        authenticate(other, "営業");
        CalendarConnectionService.IssuedSubscription otherIssued =
                calendarService.issueSubscription(false, false, false);
        String otherToken = otherIssued.url().substring(otherIssued.url().lastIndexOf('/') + 1)
                .replace(".ics", "");
        assertFalse(calendarService.feed(otherToken).contains(created.calendarUid()));
        // provider未設定では接続ボタン相当のconfiguredがfalse
        assertFalse(calendarService.providerConfigured("GOOGLE"));
        assertFalse(calendarService.providerConfigured("MICROSOFT"));
    }

    @Test
    void oneOnOne時刻付き確定で予定が結び付き通知が届く() {
        long sales = insertUser("営業", "sales4@example.com");
        long engineerUser = insertUser("管理者", "eng@example.com");
        long engineerId = createEngineer("伊藤三郎", "I.S");
        EngineerAccountLink link = new EngineerAccountLink();
        link.setTenantId("default");
        link.setEngineerId(engineerId);
        link.setSysUserId(engineerUser);
        accountLinkMapper.insert(link);
        // 担当営業にする
        jdbc.update("INSERT INTO t_engineer_sales (engineer_id, sales_user_id, primary_flag, assigned_at) "
                + "VALUES (?, ?, 1, CURRENT_DATE)", engineerId, sales);

        authenticate(engineerUser, "要員");
        OneOnOneRequestService.OneOnOneDto created = oneOnOneService.create(engineerId, sales,
                List.of(LocalDate.now().plusDays(3)));
        authenticate(sales, "営業");
        LocalDateTime start = LocalDateTime.now().plusDays(3).withHour(14).withMinute(0).withSecond(0).withNano(0);
        OneOnOneRequestService.OneOnOneDto scheduled = oneOnOneService.schedule(
                created.id(), start, 45, "ONLINE", null, "https://meet.example.com/1on1");
        assertEquals(start.toLocalDate(), scheduled.scheduledAt());
        InterviewService.InterviewDto linked = interviewService.nextForSubject("ONE_ON_ONE", created.id());
        assertNotNull(linked);
        assertEquals(start, linked.startAt());
        assertEquals(start.plusMinutes(45), linked.endAt());
        assertEquals("ONE_ON_ONE", linked.kind());
        Long notifications = jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id = ?", Long.class, engineerUser);
        assertTrue(notifications > 0, "本人に通知が届く");
        // #1283 review 中1: 要員本人あては本人が開ける画面、相手（管理側）は従来の管理画面。
        assertEquals("/my/one-on-ones", jdbc.queryForObject(
                "SELECT link_url FROM t_notification WHERE recipient_user_id = ? AND type = 'ONE_ON_ONE_SCHEDULED'",
                String.class, engineerUser));
        assertEquals("/one-on-ones", jdbc.queryForObject(
                "SELECT link_url FROM t_notification WHERE recipient_user_id = ? AND type = 'ONE_ON_ONE_SCHEDULED'",
                String.class, sales));
        assertEquals("/my/interviews", jdbc.queryForObject(
                "SELECT link_url FROM t_notification WHERE recipient_user_id = ? AND type = 'INTERVIEW_CONFIRMED'",
                String.class, engineerUser));
        assertEquals("/interview/list", jdbc.queryForObject(
                "SELECT link_url FROM t_notification WHERE recipient_user_id = ? AND type = 'INTERVIEW_CONFIRMED'",
                String.class, sales));
        // 前日リマインダーも受信者ごとに同じ判定で寄せる。
        int reminded = interviewService.dispatchReminders(
                start.toLocalDate().minusDays(1).atTime(17, 0));
        assertTrue(reminded > 0);
        assertEquals("/my/interviews", jdbc.queryForObject(
                "SELECT link_url FROM t_notification WHERE recipient_user_id = ? AND type = 'INTERVIEW_REMINDER'",
                String.class, engineerUser));
        assertEquals("/interview/list", jdbc.queryForObject(
                "SELECT link_url FROM t_notification WHERE recipient_user_id = ? AND type = 'INTERVIEW_REMINDER'",
                String.class, sales));
    }

    @Test
    void イニシャル未登録でも社外メールに氏名を出さず_空で場所とメモを消せる() {
        long sales = insertUser("営業", "sales5@example.com");
        long engineerId = createEngineer("無名次郎", null);
        long proposalId = createProposal(engineerId);
        CustomerContact contact = new CustomerContact();
        contact.setCustomerId(1L);
        contact.setName("顧客担当2");
        contact.setEmail("contact2@example.com");
        contact.setValidFrom(java.time.LocalDate.now());
        customerContactMapper.insert(contact);
        authenticate(sales, "営業");

        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING",
                LocalDateTime.now().plusDays(2).withHour(10).withMinute(0),
                List.of(participant("ENGINEER", engineerId),
                        participant("CUSTOMER_CONTACT", contact.getId()))));
        // 既定の下書き: イニシャルが無いときは氏名でなく「要員」。
        InterviewService.MailPreview preview = interviewService.mailPreview(created.id(),
                new InterviewService.MailRequest("INVITE", null, false, null, null));
        assertFalse(preview.body().contains("無名次郎"), preview.body());
        assertTrue(preview.body().contains("要員"), preview.body());
        // 本文に氏名を直接書いても、社外宛ての下書きでは伏せる。
        InterviewService.MailPreview custom = interviewService.mailPreview(created.id(),
                new InterviewService.MailRequest("INVITE", null, false,
                        "無名次郎様の面談", "対象は無名次郎です"));
        assertFalse(custom.subject().contains("無名次郎"), custom.subject());
        assertFalse(custom.body().contains("無名次郎"), custom.body());

        // 場所・会議URL・メモは空で消せる（nullを書く）。
        InterviewService.SaveRequest clearing = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                created.startAt(), created.endAt(), "ONSITE", null, null, null,
                null, null, created.version(), null);
        InterviewService.InterviewDto updated = interviewService.update(created.id(), clearing);
        assertNull(updated.locationText());
        assertNull(updated.internalMemo());
        assertNull(interviewService.detail(created.id()).locationText());
    }

    @Test
    void まとめて取り消すと確定済みは通知と外部カレンダー取消同期が入る() {
        long sales = insertUser("営業", "sales5@example.com");
        long engineerId = createEngineer("中村四郎", "N.S");
        long proposalId = createProposal(engineerId);
        authenticate(sales, "営業");
        // 参加者（本人）のカレンダー接続がある状態にする
        jdbc.update("INSERT INTO t_user_calendar_connection "
                + "(tenant_id, user_id, provider, external_calendar_id, status, version, deleted_flag) "
                + "VALUES ('default', ?, 'GOOGLE', 'cal-1', 'CONNECTED', 0, 0)", sales);
        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING",
                LocalDateTime.now().plusDays(2), List.of(participant("USER", sales))));
        InterviewService.InterviewDto confirmed = interviewService.confirm(created.id(), created.version());
        long notificationsBefore = notificationMapper.selectCount(null);

        int cancelled = interviewService.cancelFuture("PROPOSAL", proposalId);

        assertEquals(1, cancelled);
        assertEquals("CANCELLED", interviewService.detail(created.id()).status());
        assertEquals(confirmed.calendarSequence() + 1,
                interviewService.detail(created.id()).calendarSequence());
        assertTrue(notificationMapper.selectCount(null) > notificationsBefore, "取消の通知が届く");
        String action = jdbc.queryForObject(
                "SELECT action FROM t_calendar_sync_job WHERE schedule_id = ?", String.class, created.id());
        assertEquals("CANCEL", action, "外部カレンダーの取消同期が積まれる");
        String jobStatus = jdbc.queryForObject(
                "SELECT status FROM t_calendar_sync_job WHERE schedule_id = ?", String.class, created.id());
        assertEquals("PENDING", jobStatus);
    }

    @Test
    void 対象の候補は一覧と同じ範囲で一覧のSQLは件数で増えない() {
        long sales = insertUser("営業", "scope-a@example.com");
        long other = insertUser("営業", "scope-b@example.com");
        long mine = createEngineer("架空一郎", "K.I");
        long theirs = createEngineer("架空二郎", "K.N");
        jdbc.update("INSERT INTO t_engineer_sales (engineer_id, sales_user_id, primary_flag, assigned_at) "
                + "VALUES (?, ?, 1, CURRENT_DATE)", mine, sales);
        jdbc.update("INSERT INTO t_engineer_sales (engineer_id, sales_user_id, primary_flag, assigned_at) "
                + "VALUES (?, ?, 1, CURRENT_DATE)", theirs, other);
        org.mockito.Mockito.doReturn("true").when(systemConfigService)
                .getString("scope.sales-own-data-only", "false");
        long myProposal = createProposal(mine);
        long theirProposal = createProposal(theirs);
        authenticate(other, "営業");
        interviewService.create(request("PROPOSAL", theirProposal, "CLIENT_MEETING", "UNDECIDED",
                LocalDateTime.now().plusDays(2), List.of()));
        authenticate(sales, "営業");
        interviewService.create(request("PROPOSAL", myProposal, "CLIENT_MEETING", "UNDECIDED",
                LocalDateTime.now().plusDays(2), List.of(participant("USER", sales))));

        List<InterviewService.SubjectOption> options = interviewService.subjectOptions("PROPOSAL");
        assertTrue(options.stream().anyMatch(o -> o.id() == myProposal && o.name().startsWith("架空一郎 / ")));
        assertTrue(options.stream().noneMatch(o -> o.id() == theirProposal), "他の営業の提案は出ない");

        int one = countQueries(() -> interviewService.list(null, null, null, null, null, null, 1, 50));
        for (int i = 0; i < 4; i++) {
            interviewService.create(request("PROPOSAL", createProposal(mine), "CLIENT_MEETING", "UNDECIDED",
                    LocalDateTime.now().plusDays(3 + i), List.of(participant("USER", sales))));
        }
        int five = countQueries(() -> interviewService.list(null, null, null, null, null, null, 1, 50));
        assertEquals(one, five, "一覧のSQLは件数で増えない");
    }


    @Test
    void 開始前の面談は実施済にも不参加にもできない() {
        // #1557: どちらも戻せない終わりの状態なので、開始前はサーバで断る。
        long sales = insertUser("営業", "notstarted@example.com");
        long engineerId = createEngineer("開始前一郎", "N.S");
        long proposalId = createProposal(engineerId);
        authenticate(sales, "営業");
        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING",
                LocalDateTime.now().plusDays(2).withHour(14).withMinute(0)
                        .withSecond(0).withNano(0),
                List.of(participant("ENGINEER", engineerId), participant("USER", sales))));
        InterviewService.InterviewDto confirmed =
                interviewService.confirm(created.id(), created.version());

        BusinessException complete = assertThrows(BusinessException.class,
                () -> interviewService.complete(confirmed.id(), null, confirmed.version()));
        assertEquals(400, complete.getCode());
        assertEquals("error.interview.notStartedYet", complete.getMessageKey());
        BusinessException noShow = assertThrows(BusinessException.class,
                () -> interviewService.noShow(confirmed.id(), confirmed.version()));
        assertEquals("error.interview.notStartedYet", noShow.getMessageKey());
        assertEquals("CONFIRMED", interviewService.detail(confirmed.id()).status(),
                "断られた後も確定のまま");

        // 開始済みなら実施済にできる。
        InterviewService.InterviewDto started = interviewService.reschedule(confirmed.id(),
                LocalDateTime.now().minusHours(1), null, confirmed.version());
        assertEquals("DONE",
                interviewService.complete(started.id(), null, started.version()).status());
    }

    @Test
    void 終結した面談は保存で日時を変えられずメモだけ保存できる() {
        long sales = insertUser("営業", "term@example.com");
        long engineerId = createEngineer("終結一郎", "S.I");
        long proposalId = createProposal(engineerId);
        authenticate(sales, "営業");
        LocalDateTime start = LocalDateTime.now().minusDays(2).withHour(14).withMinute(0)
                .withSecond(0).withNano(0);
        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING", start,
                List.of(participant("ENGINEER", engineerId), participant("USER", sales))));
        InterviewService.InterviewDto confirmed =
                interviewService.confirm(created.id(), created.version());
        InterviewService.InterviewDto done =
                interviewService.complete(confirmed.id(), null, confirmed.version());

        // #1318: 実施済の日時を「保存」で動かせない。
        InterviewService.SaveRequest moved = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                start.plusDays(1), start.plusDays(1).plusHours(1), "ONSITE", "会議室A", null,
                null, "社内メモ", null, done.version(),
                List.of(participant("ENGINEER", engineerId), participant("USER", sales)));
        BusinessException blocked = assertThrows(BusinessException.class,
                () -> interviewService.update(done.id(), moved));
        assertEquals("error.interview.terminalNotEditable", blocked.getMessageKey());
        assertEquals(start, interviewService.detail(done.id()).startAt());

        // 結果メモだけなら保存できる。
        InterviewService.SaveRequest memoOnly = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                done.startAt(), done.endAt(), "ONSITE", "会議室A", null,
                null, "社内メモ", "結果メモ後記", done.version(),
                List.of(participant("ENGINEER", engineerId), participant("USER", sales)));
        assertEquals("結果メモ後記", interviewService.update(done.id(), memoOnly).resultMemo());

        // #1348: 対象の変更は黙って無視せず断る。
        long otherProposal = createProposal(engineerId);
        InterviewService.InterviewDto current = interviewService.detail(done.id());
        InterviewService.SaveRequest subjectChanged = new InterviewService.SaveRequest(
                "PROPOSAL", otherProposal, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                current.startAt(), current.endAt(), "ONSITE", "会議室A", null,
                null, "社内メモ", "結果メモ後記", current.version(), null);
        BusinessException subject = assertThrows(BusinessException.class,
                () -> interviewService.update(done.id(), subjectChanged));
        assertEquals("error.interview.subjectImmutable", subject.getMessageKey());
    }

    @Test
    void 入力不足と長さ超過は項目別の文で断る() {
        long sales = insertUser("営業", "valid@example.com");
        long engineerId = createEngineer("検証二郎", "K.J");
        long proposalId = createProposal(engineerId);
        authenticate(sales, "営業");
        LocalDateTime start = LocalDateTime.now().plusDays(2);

        // #1328: 対象未選択
        BusinessException noSubject = assertThrows(BusinessException.class, () ->
                interviewService.create(request("PROPOSAL", null, "CLIENT_MEETING",
                        "OUTSOURCING", start, List.of())));
        assertEquals("error.interview.subjectRequired", noSubject.getMessageKey());

        // #1331: 場所501文字・会議URL1001文字・参加者氏名201文字
        InterviewService.SaveRequest longLocation = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                start, null, "ONSITE", "あ".repeat(501), null, null, null, null, null, List.of());
        assertEquals("error.interview.locationTooLong", assertThrows(BusinessException.class,
                () -> interviewService.create(longLocation)).getMessageKey());
        InterviewService.SaveRequest longUrl = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                start, null, "ONLINE", null, "https://example.com/" + "a".repeat(1000),
                null, null, null, null, List.of());
        assertEquals("error.interview.meetingUrlTooLong", assertThrows(BusinessException.class,
                () -> interviewService.create(longUrl)).getMessageKey());

        // #1329: 氏名の無いその他・人を選んでいない行
        InterviewService.SaveRequest noName = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                start, null, "ONSITE", "会議室A", null, null, null, null, null,
                List.of(new InterviewService.ParticipantInput(
                        "OTHER", null, " ", "only@example.com")));
        assertEquals("error.interview.participantNameRequired",
                assertThrows(BusinessException.class,
                        () -> interviewService.create(noName)).getMessageKey());
        InterviewService.SaveRequest noPerson = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                start, null, "ONSITE", "会議室A", null, null, null, null, null,
                List.of(new InterviewService.ParticipantInput("USER", null, null, null)));
        assertEquals("error.interview.participantPersonRequired",
                assertThrows(BusinessException.class,
                        () -> interviewService.create(noPerson)).getMessageKey());
        InterviewService.SaveRequest longName = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                start, null, "ONSITE", "会議室A", null, null, null, null, null,
                List.of(new InterviewService.ParticipantInput(
                        "OTHER", null, "あ".repeat(201), "long@example.com")));
        assertEquals("error.interview.participantNameTooLong",
                assertThrows(BusinessException.class,
                        () -> interviewService.create(longName)).getMessageKey());
    }

    @Test
    void 確定済み取消済みに候補日を追加も確定もできない() {
        long sales = insertUser("営業", "slots@example.com");
        long engineerId = createEngineer("候補三郎", "K.S");
        long proposalId = createProposal(engineerId);
        authenticate(sales, "営業");
        LocalDateTime start = LocalDateTime.now().plusDays(3).withHour(10).withMinute(0)
                .withSecond(0).withNano(0);
        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING", start, List.of()));
        List<InterviewService.SlotDto> slots = interviewService.addSlots(created.id(),
                List.of(new InterviewService.SlotInput(start.plusHours(2), null)));
        InterviewService.InterviewDto confirmed =
                interviewService.confirm(created.id(), created.version());

        // #1354
        assertEquals("error.interview.slotsAdjustingOnly",
                assertThrows(BusinessException.class, () -> interviewService.addSlots(
                        confirmed.id(),
                        List.of(new InterviewService.SlotInput(start.plusDays(1), null))))
                        .getMessageKey());
        assertEquals("error.interview.slotsAdjustingOnly",
                assertThrows(BusinessException.class, () -> interviewService.confirmSlot(
                        confirmed.id(), slots.get(0).id(), confirmed.version()))
                        .getMessageKey());
        assertEquals(start, interviewService.detail(created.id()).startAt());

        InterviewService.InterviewDto cancelled =
                interviewService.cancel(confirmed.id(), confirmed.version());
        assertEquals("error.interview.slotsAdjustingOnly",
                assertThrows(BusinessException.class, () -> interviewService.addSlots(
                        cancelled.id(),
                        List.of(new InterviewService.SlotInput(start.plusDays(2), null))))
                        .getMessageKey());
    }

    @Test
    void 一覧は対象名と主催者で絞り込める() {
        long sales = insertUser("営業", "filter@example.com");
        long other = insertUser("営業", "filter2@example.com");
        long engineerId = createEngineer("絞込四郎", "S.S");
        long proposalId = createProposal(engineerId);
        authenticate(sales, "営業");
        InterviewService.InterviewDto mine = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "UNDECIDED",
                LocalDateTime.now().plusDays(2), List.of(participant("USER", sales))));

        // #1345: 要員名・主催者で絞り込み、主催者名が返る。
        var byName = interviewService.list(null, null, null, null, null, null,
                "絞込四郎", 1, 50);
        assertTrue(byName.getRecords().stream().anyMatch(r -> r.id().equals(mine.id())));
        assertEquals("面談テスト", byName.getRecords().stream()
                .filter(r -> r.id().equals(mine.id())).findFirst().orElseThrow().organizerName());
        var byOrganizer = interviewService.list(null, null, sales, null, null, null,
                null, 1, 50);
        assertTrue(byOrganizer.getRecords().stream().anyMatch(r -> r.id().equals(mine.id())));
        var byOther = interviewService.list(null, null, other, null, null, null,
                null, 1, 50);
        assertTrue(byOther.getRecords().stream().noneMatch(r -> r.id().equals(mine.id())));
        var noMatch = interviewService.list(null, null, null, null, null, null,
                "存在しない名前XYZ", 1, 50);
        assertTrue(noMatch.getRecords().stream().noneMatch(r -> r.id().equals(mine.id())));
    }

    @Test
    void 案内メールは変数を解決し未解決は止め候補者変更に空の対象行を出さない() {
        long sales = insertUser("営業", "mailvars@example.com");
        long engineerId = createEngineer("架空 太郎", null);
        long proposalId = createProposal(engineerId);
        CustomerContact contact = new CustomerContact();
        contact.setCustomerId(jdbc.queryForObject(
                "SELECT customer_id FROM t_project WHERE id = (SELECT project_id FROM t_proposal WHERE id = ?)",
                Long.class, proposalId));
        contact.setName("顧客担当者");
        contact.setEmail("contact-vars@example.com");
        contact.setValidFrom(java.time.LocalDate.now());
        customerContactMapper.insert(contact);
        authenticate(sales, "営業");
        LocalDateTime start = LocalDateTime.now().plusDays(2).withHour(10).withMinute(0)
                .withSecond(0).withNano(0);
        InterviewService.SaveRequest req = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                start, null, "ONSITE", "架空太郎様 面談室", null, null, null, null, null,
                List.of(participant("ENGINEER", engineerId),
                        participant("CUSTOMER_CONTACT", contact.getId())));
        InterviewService.InterviewDto created = interviewService.create(req);

        // #1371: 画面が案内する変数が置き換わる。#1364: 空白なしの氏名も場所で伏せる。
        InterviewService.MailPreview preview = interviewService.mailPreview(created.id(),
                new InterviewService.MailRequest("INVITE", null, false,
                        "{customer_name} {project_name}",
                        "{contact_person}様 {sender_name} 日時:{interview_datetime} 場所:{interview_location}"));
        assertFalse(preview.subject().contains("{"), preview.subject());
        assertFalse(preview.body().contains("{"), preview.body());
        assertTrue(preview.body().contains("顧客担当者様"), preview.body());
        assertFalse(preview.body().contains("架空"), preview.body());
        assertTrue(preview.body().contains("要員様 面談室"), preview.body());

        // #1371: 置き換えられない変数は下書きでも止める。#1592: 画面へ内部の変数名は出さない。
        BusinessException unresolved = assertThrows(BusinessException.class, () ->
                interviewService.mailPreview(created.id(),
                        new InterviewService.MailRequest("INVITE", null, false,
                                "件名", "{gender}")));
        assertEquals("error.interview.mailItemsMissing", unresolved.getMessageKey());

        // #1364: .ics の LOCATION にも氏名を出さない。
        interviewService.sendMail(created.id(),
                new InterviewService.MailRequest("INVITE", null, false, null, null));
        org.mockito.ArgumentCaptor<com.ses.dto.mail.MailAttachment> captor =
                org.mockito.ArgumentCaptor.forClass(com.ses.dto.mail.MailAttachment.class);
        org.mockito.Mockito.verify(mailService, org.mockito.Mockito.atLeastOnce())
                .sendWithAttachment(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.isNull(), captor.capture(),
                        org.mockito.ArgumentMatchers.anyString());
        String ics = new String(captor.getValue().content(),
                java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(ics.contains("架空"), ics);
        assertTrue(ics.contains("LOCATION:要員様 面談室"), ics);

        // #1372: 採用面接の変更メールに「対象: 様」を出さない。
        long hr = insertUser("HR", "mailvars-hr@example.com");
        Candidate candidate = new Candidate();
        candidate.setTenantId("default");
        candidate.setName("応募次郎");
        candidate.setContactEmail("candidate-vars@example.com");
        candidate.setCurrentStage("書類選考");
        candidateMapper.insert(candidate);
        authenticate(hr, "HR");
        InterviewService.InterviewDto recruit = interviewService.create(
                new InterviewService.SaveRequest("CANDIDATE", candidate.getId(),
                        "RECRUIT_INTERVIEW", 1, null, false, null, start.plusDays(1), null,
                        "ONSITE", "会議室B", null, null, null, null, null,
                        List.of(participant("CANDIDATE", candidate.getId()),
                                participant("USER", hr))));
        InterviewService.MailPreview change = interviewService.mailPreview(recruit.id(),
                new InterviewService.MailRequest("CHANGE", null, false, null, null));
        assertFalse(change.body().contains("対象: 様"), change.body());
        assertFalse(change.body().contains("{engineer_initial}"), change.body());
    }


    @Test
    void 面談の予定で変えた日時取消実施済が1on1側にも写る() {
        // #1383
        long sales = insertUser("営業", "sync1on1@example.com");
        long engineerUser = insertUser("要員", "sync1on1-eng@example.com");
        long engineerId = createEngineer("同期一郎", "D.I");
        EngineerAccountLink link = new EngineerAccountLink();
        link.setTenantId("default");
        link.setEngineerId(engineerId);
        link.setSysUserId(engineerUser);
        accountLinkMapper.insert(link);
        jdbc.update("INSERT INTO t_engineer_sales (engineer_id, sales_user_id, primary_flag, assigned_at) "
                + "VALUES (?, ?, 1, CURRENT_DATE)", engineerId, sales);

        authenticate(engineerUser, "要員");
        OneOnOneRequestService.OneOnOneDto created = oneOnOneService.create(engineerId, sales,
                List.of(LocalDate.now().plusDays(3)));
        authenticate(sales, "営業");
        LocalDateTime start = LocalDateTime.now().plusDays(3).withHour(15).withMinute(0)
                .withSecond(0).withNano(0);
        oneOnOneService.schedule(created.id(), start, 30, "ONLINE", null,
                "https://meet.example.com/sync");
        InterviewService.InterviewDto linked = interviewService.nextForSubject("ONE_ON_ONE", created.id());
        assertNotNull(linked);

        // 面談の予定で日時を変更すると1on1の日付も動く。
        InterviewService.InterviewDto moved = interviewService.reschedule(linked.id(),
                start.plusDays(1).withHour(16), null, linked.version());
        assertEquals(start.plusDays(1).toLocalDate(), jdbc.queryForObject(
                "SELECT scheduled_at FROM t_one_on_one_request WHERE id = ?",
                java.sql.Date.class, created.id()).toLocalDate());
        assertEquals("日程確定", jdbc.queryForObject(
                "SELECT status FROM t_one_on_one_request WHERE id = ?", String.class, created.id()));

        // 面談の予定で実施済にすると1on1も実施済になる（開始済みにしてから。#1557）。
        InterviewService.InterviewDto started = interviewService.reschedule(moved.id(),
                LocalDateTime.now().minusHours(1), null, moved.version());
        interviewService.complete(started.id(), null, started.version());
        assertEquals("実施済", jdbc.queryForObject(
                "SELECT status FROM t_one_on_one_request WHERE id = ?", String.class, created.id()));

        // 別の1on1を面談の予定で取り消すと1on1も取消になる。
        authenticate(engineerUser, "要員");
        OneOnOneRequestService.OneOnOneDto second = oneOnOneService.create(engineerId, sales,
                List.of(LocalDate.now().plusDays(5)));
        authenticate(sales, "営業");
        oneOnOneService.schedule(second.id(), start.plusDays(2), 30, "ONLINE", null,
                "https://meet.example.com/sync2");
        InterviewService.InterviewDto linked2 =
                interviewService.nextForSubject("ONE_ON_ONE", second.id());
        interviewService.cancel(linked2.id(), linked2.version());
        assertEquals("取消", jdbc.queryForObject(
                "SELECT status FROM t_one_on_one_request WHERE id = ?", String.class, second.id()));
    }

    @Test
    void 社内メモだけの保存では日時変更の通知を出さず取消メールは状態と合わないと断る() {
        // #1387 / #1388
        long sales = insertUser("営業", "memo-only@example.com");
        long other = insertUser("営業", "memo-other@example.com");
        long engineerId = createEngineer("備忘一郎", "B.I");
        long proposalId = createProposal(engineerId);
        authenticate(sales, "営業");
        LocalDateTime start = LocalDateTime.now().plusDays(4).withHour(10).withMinute(0)
                .withSecond(0).withNano(0);
        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING", start,
                List.of(participant("USER", sales), participant("USER", other))));

        // 調整中の面談へ取消メールは送れない（下書きの時点でも断る）。
        assertEquals("error.interview.mailKindStatusMismatch",
                assertThrows(BusinessException.class, () -> interviewService.sendMail(created.id(),
                        new InterviewService.MailRequest("CANCEL", null, false, null, null)))
                        .getMessageKey());
        assertThrows(BusinessException.class, () -> interviewService.mailPreview(created.id(),
                new InterviewService.MailRequest("CANCEL", null, false, null, null)));

        InterviewService.InterviewDto confirmed =
                interviewService.confirm(created.id(), created.version());
        long changedBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE type = 'INTERVIEW_CHANGED'",
                Long.class);
        // 社内メモだけを書き換えて保存しても日時変更の通知は増えない。
        InterviewService.SaveRequest memoOnly = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                confirmed.startAt(), confirmed.endAt(), "ONSITE", "会議室A", null, null,
                "書き換えた社内メモ", null, confirmed.version(),
                List.of(participant("USER", sales), participant("USER", other)));
        InterviewService.InterviewDto saved = interviewService.update(confirmed.id(), memoOnly);
        assertEquals(changedBefore, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE type = 'INTERVIEW_CHANGED'",
                Long.class).longValue());
        // 日時を変えた保存では通知が出る。
        InterviewService.SaveRequest movedReq = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                saved.startAt().plusHours(1), saved.endAt().plusHours(1), "ONSITE", "会議室A",
                null, null, "書き換えた社内メモ", null, saved.version(),
                List.of(participant("USER", sales), participant("USER", other)));
        interviewService.update(saved.id(), movedReq);
        assertTrue(jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE type = 'INTERVIEW_CHANGED'",
                Long.class) > changedBefore);

        // 取り消した後は取消メールを送れる。案内メールは送れない。
        InterviewService.InterviewDto current = interviewService.detail(created.id());
        interviewService.cancel(current.id(), current.version());
        assertFalse(interviewService.sendMail(created.id(),
                new InterviewService.MailRequest("CANCEL", null, false, null, null)).isEmpty());
        assertThrows(BusinessException.class, () -> interviewService.sendMail(created.id(),
                new InterviewService.MailRequest("INVITE", null, false, null, null)));
    }

    @Test
    void 保存しても参加者の番号と送信履歴の宛先名が残る() {
        // #1389
        long sales = insertUser("営業", "history-name@example.com");
        long other = insertUser("営業", "history-other@example.com");
        long engineerId = createEngineer("履歴一郎", "R.I");
        long proposalId = createProposal(engineerId);
        authenticate(sales, "営業");
        LocalDateTime start = LocalDateTime.now().plusDays(4).withHour(11).withMinute(0)
                .withSecond(0).withNano(0);
        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING", start,
                List.of(participant("USER", sales), participant("USER", other))));
        interviewService.sendMail(created.id(),
                new InterviewService.MailRequest("INVITE", null, false, null, null));
        List<InterviewService.MailResultDto> history = interviewService.mailHistory(created.id());
        assertEquals(2, history.size());
        assertTrue(history.stream().allMatch(m -> m.participantName() != null
                && !m.participantName().isBlank()), "履歴に宛先名が載る");
        java.util.Set<Long> participantIdsBefore = created.participants().stream()
                .map(InterviewService.ParticipantDto::id).collect(java.util.stream.Collectors.toSet());

        // 回数だけ変えて保存しても参加者の番号は変わらない。
        InterviewService.SaveRequest roundTwo = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 2, "OUTSOURCING", false, null,
                created.startAt(), created.endAt(), "ONSITE", "会議室A", null, null,
                "社内メモ", null, created.version(),
                List.of(participant("USER", sales), participant("USER", other)));
        InterviewService.InterviewDto saved = interviewService.update(created.id(), roundTwo);
        assertEquals(participantIdsBefore, saved.participants().stream()
                .map(InterviewService.ParticipantDto::id).collect(java.util.stream.Collectors.toSet()));
        List<InterviewService.MailResultDto> after = interviewService.mailHistory(created.id());
        assertTrue(after.stream().allMatch(m -> participantIdsBefore.contains(m.participantId())
                && m.participantName() != null && !m.participantName().isBlank()));
    }

    @Test
    void 要員参加の面談でも定期実行の文脈なしで直前通知が届き前日分と重ならない() {
        // #1385 / #1386
        long sales = insertUser("営業", "reminder@example.com");
        long engineerUser = insertUser("要員", "reminder-eng@example.com");
        long engineerId = createEngineer("通知一郎", "T.I");
        EngineerAccountLink link = new EngineerAccountLink();
        link.setTenantId("default");
        link.setEngineerId(engineerId);
        link.setSysUserId(engineerUser);
        accountLinkMapper.insert(link);
        long proposalId = createProposal(engineerId);
        authenticate(sales, "営業");
        // 当日確定の再現: 開始30分前にdispatchする（日付を跨がないよう固定時刻にする）。
        LocalDateTime start = LocalDateTime.now().plusDays(3).withHour(10).withMinute(0)
                .withSecond(0).withNano(0);
        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING", start,
                List.of(participant("ENGINEER", engineerId), participant("USER", sales))));
        interviewService.confirm(created.id(), created.version());

        // 定期実行と同じくtenant文脈もログイン文脈も無い状態で呼ぶ。
        SecurityContextHolder.clearContext();
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
        int sent = interviewService.dispatchReminders(start.minusMinutes(30));
        assertTrue(sent >= 2, "主催者と要員本人へ届く: " + sent);
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id = ? "
                        + "AND type = 'INTERVIEW_REMINDER'", Long.class, engineerUser).longValue());
        // 当日確定では前日分を重ねて出さない（直前分だけ）。
        assertEquals(0L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_interview_reminder WHERE schedule_id = ? "
                        + "AND reminder_kind = 'DAY_BEFORE'", Long.class, created.id()).longValue());
        assertTrue(jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_interview_reminder WHERE schedule_id = ? "
                        + "AND reminder_kind = 'BEFORE_START'", Long.class, created.id()) > 0);
        // 本文は文言key形式で保存される（#1391）。
        String body = jdbc.queryForObject(
                "SELECT message FROM t_notification WHERE recipient_user_id = ? "
                        + "AND type = 'INTERVIEW_REMINDER'", String.class, engineerUser);
        assertTrue(body.contains("notification.msg.INTERVIEW_REMINDER"), body);
    }

    @Test
    void 要員の購読URLに自分の面談が出て顧客名は会社名になる() {
        // #1398 / #1399
        long sales = insertUser("営業", "feed-sales@example.com");
        long engineerUser = insertUser("要員", "feed-eng@example.com");
        long engineerId = createEngineer("購読一郎", "K.I");
        EngineerAccountLink link = new EngineerAccountLink();
        link.setTenantId("default");
        link.setEngineerId(engineerId);
        link.setSysUserId(engineerUser);
        accountLinkMapper.insert(link);
        long proposalId = createProposal(engineerId);
        Long customerId = jdbc.queryForObject(
                "SELECT customer_id FROM t_project WHERE id = "
                        + "(SELECT project_id FROM t_proposal WHERE id = ?)",
                Long.class, proposalId);
        String companyName = jdbc.queryForObject(
                "SELECT company_name FROM m_customer WHERE id = ?", String.class, customerId);
        CustomerContact contact = new CustomerContact();
        contact.setCustomerId(customerId);
        contact.setName("顧客担当個人名");
        contact.setEmail("feed-contact@example.com");
        contact.setValidFrom(LocalDate.now());
        customerContactMapper.insert(contact);
        // 要員本人の外部カレンダー接続（同期jobが積まれるかも見る）。
        jdbc.update("INSERT INTO t_user_calendar_connection "
                + "(tenant_id, user_id, provider, external_calendar_id, status, version, deleted_flag) "
                + "VALUES ('default', ?, 'GOOGLE', 'cal-eng', 'CONNECTED', 0, 0)", engineerUser);

        authenticate(sales, "営業");
        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING",
                LocalDateTime.now().plusDays(2),
                List.of(participant("ENGINEER", engineerId),
                        participant("CUSTOMER_CONTACT", contact.getId()))));
        interviewService.confirm(created.id(), created.version());
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_calendar_sync_job j "
                        + "JOIN t_user_calendar_connection c ON c.id = j.connection_id "
                        + "WHERE j.schedule_id = ? AND c.user_id = ?",
                Long.class, created.id(), engineerUser).longValue(),
                "要員本人の接続にも同期jobが積まれる");

        authenticate(engineerUser, "要員");
        CalendarConnectionService.IssuedSubscription issued =
                calendarService.issueSubscription(true, false, false);
        String token = issued.url().substring(issued.url().lastIndexOf('/') + 1).replace(".ics", "");
        String feed = calendarService.feed(token);
        assertNotNull(feed);
        assertTrue(feed.contains(created.calendarUid()), "要員参加の面談が購読に出る: " + feed);
        assertTrue(feed.contains(companyName), "顧客名は会社名: " + feed);
        assertFalse(feed.contains("顧客担当個人名"), "顧客担当者の個人名は出さない: " + feed);
    }

    private int countQueries(Runnable action) {
        QueryCounter counter = queryCounter();
        // 同じ内容の読み直しがキャッシュで省かれないように、数える前に揃える。
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        sqlSessionTemplate.clearCache();
        counter.count.set(0);
        action.run();
        return counter.count.get();
    }

    private QueryCounter queryCounter() {
        var configuration = sqlSessionTemplate.getConfiguration();
        return configuration.getInterceptors().stream().filter(QueryCounter.class::isInstance)
                .map(QueryCounter.class::cast).findFirst().orElseGet(() -> {
                    QueryCounter counter = new QueryCounter();
                    configuration.addInterceptor(counter);
                    return counter;
                });
    }

    @Intercepts({
            @Signature(type = Executor.class, method = "query",
                    args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}),
            @Signature(type = Executor.class, method = "query",
                    args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class,
                            CacheKey.class, BoundSql.class})})
    static class QueryCounter implements Interceptor {
        final AtomicInteger count = new AtomicInteger();

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            count.incrementAndGet();
            return invocation.proceed();
        }
    }

    @Test
    void 参加者から外すと外部カレンダーの取消が積まれ担当者交代でも前の担当者が取り消される() {
        // #1425
        long sales1 = insertUser("営業", "cal-remove1@example.com");
        long sales2 = insertUser("営業", "cal-remove2@example.com");
        long engineerId = createEngineer("取消一郎", "C.I");
        long proposalId = createProposal(engineerId);
        for (long user : List.of(sales1, sales2)) {
            jdbc.update("INSERT INTO t_user_calendar_connection "
                    + "(tenant_id, user_id, provider, external_calendar_id, status, version, deleted_flag) "
                    + "VALUES ('default', ?, 'GOOGLE', ?, 'CONNECTED', 0, 0)",
                    user, "cal-" + user);
        }
        jdbc.update("INSERT INTO t_user_calendar_connection "
                + "(tenant_id, user_id, provider, external_calendar_id, status, version, deleted_flag) "
                + "VALUES ('default', ?, 'MICROSOFT', ?, 'CONNECTED', 0, 0)",
                sales2, "cal-ms-" + sales2);
        authenticate(sales1, "営業");
        LocalDateTime start = LocalDateTime.now().plusDays(5).withHour(10).withMinute(0)
                .withSecond(0).withNano(0);
        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING", start,
                List.of(participant("USER", sales1), participant("USER", sales2))));
        InterviewService.InterviewDto confirmed =
                interviewService.confirm(created.id(), created.version());
        assertEquals(2L, syncJobCount(created.id(), sales2, "UPSERT"));
        // 外部に予定ができた状態にする。
        jdbc.update("UPDATE t_calendar_sync_job SET status = 'SUCCEEDED', "
                + "external_event_id = 'ev-1' WHERE schedule_id = ?", created.id());

        // 参加者から sales2 を外して保存する。
        InterviewService.SaveRequest removed = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                confirmed.startAt(), confirmed.endAt(), "ONSITE", "会議室A", null, null,
                "社内メモ", null, confirmed.version(),
                List.of(participant("USER", sales1)));
        InterviewService.InterviewDto saved = interviewService.update(created.id(), removed);
        assertEquals(2L, syncJobCount(created.id(), sales2, "CANCEL"),
                "外した人の接続（Google・Microsoft）へ取消が積まれる");
        assertEquals(2L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_calendar_sync_job j "
                        + "JOIN t_user_calendar_connection c ON c.id = j.connection_id "
                        + "WHERE j.schedule_id = ? AND c.user_id = ? AND j.status = 'PENDING'",
                Long.class, created.id(), sales2).longValue());
        assertEquals(1L, syncJobCount(created.id(), sales1, "UPSERT"));

        // その後の日時変更でも、外した人へは取消のまま伝わる。
        InterviewService.InterviewDto moved = interviewService.reschedule(created.id(),
                saved.startAt().plusHours(1), null, saved.version());
        assertEquals(2L, syncJobCount(created.id(), sales2, "CANCEL"));

        // 担当者を sales2 へ替えると、sales1（参加者には残る）ではなく
        // 参加者でも担当者でもなくなった側が取り消される。ここでは参加者を
        // sales2 だけにして担当者も sales2 にし、sales1 の取消を確認する。
        InterviewService.SaveRequest organizerChanged = new InterviewService.SaveRequest(
                "PROPOSAL", proposalId, "CLIENT_MEETING", 1, "OUTSOURCING", false, null,
                moved.startAt(), moved.endAt(), "ONSITE", "会議室A", null, sales2,
                "社内メモ", null, moved.version(),
                List.of(participant("USER", sales2)));
        interviewService.update(created.id(), organizerChanged);
        assertEquals(1L, syncJobCount(created.id(), sales1, "CANCEL"),
                "前の担当者の外部の予定が取り消される");
        assertEquals(2L, syncJobCount(created.id(), sales2, "UPSERT"),
                "新しい担当者へは作成・変更が積まれる");
    }

    private long syncJobCount(long scheduleId, long userId, String action) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_calendar_sync_job j "
                        + "JOIN t_user_calendar_connection c ON c.id = j.connection_id "
                        + "WHERE j.schedule_id = ? AND c.user_id = ? AND j.action = ?",
                Long.class, scheduleId, userId, action);
    }

    @Test
    void マネージャーは候補者を参加者へ直指定で追加できない() {
        // #1435の同型: 選択肢を隠すだけでなく、番号の直指定でも氏名・メールを写さない。
        long manager = insertUser("マネージャー", "mgr-candidate@example.com");
        long sales = insertUser("営業", "sales-candidate@example.com");
        long engineerId = createEngineer("候補参加一郎", "K.I");
        long proposalId = createProposal(engineerId);
        Candidate candidate = new Candidate();
        candidate.setTenantId("default");
        candidate.setName("候補者花子");
        candidate.setContactEmail("candidate@example.com");
        candidateMapper.insert(candidate);
        // マネージャーがこの提案の面談自体は登録できる状態にする
        // （組織scopeで提案が見えないと、候補者の判定前に404になる）。
        jdbc.update("INSERT INTO m_organization_unit "
                + "(tenant_id, code, name, type, valid_from, status) "
                + "VALUES (1, ?, '面談テスト組織', '事業部', '2026-01-01', '有効')",
                "IV-MGR-" + System.nanoTime());
        Long organizationId = jdbc.queryForObject(
                "SELECT MAX(id) FROM m_organization_unit", Long.class);
        jdbc.update("INSERT INTO t_user_organization "
                + "(user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (?, ?, 1, '2026-01-01', 0)", manager, organizationId);
        jdbc.update("UPDATE t_engineer SET organization_id = ? WHERE id = ?",
                organizationId, engineerId);

        authenticate(manager, "マネージャー");
        BusinessException denied = assertThrows(BusinessException.class,
                () -> interviewService.create(request(
                        "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING",
                        LocalDateTime.now().plusDays(2),
                        List.of(participant("CANDIDATE", candidate.getId())))));
        assertEquals(403, denied.getCode());

        // 候補者を見られる営業は従来どおり追加できる。
        authenticate(sales, "営業");
        InterviewService.InterviewDto created = interviewService.create(request(
                "PROPOSAL", proposalId, "CLIENT_MEETING", "OUTSOURCING",
                LocalDateTime.now().plusDays(2),
                List.of(participant("CANDIDATE", candidate.getId()))));
        assertEquals("候補者花子", created.participants().get(0).displayName());
    }

    @Test
    void 相手が異動しても主催マネージャーは1on1と面談予定を開けて取り消せる_1502() {
        long mgr1 = insertUser("マネージャー", "mgr1-1502@example.jp");
        long mgr2 = insertUser("マネージャー", "mgr2-1502@example.jp");
        long mgr3 = insertUser("マネージャー", "mgr3-1502@example.jp");
        long engineerUser = insertUser("要員", "eng-1502@example.jp");

        jdbc.update("INSERT INTO m_organization_unit (tenant_id, code, name, type, valid_from, status) "
                + "VALUES (1, ?, '開発1部', '事業部', '2026-01-01', '有効')", "ORG1-" + System.nanoTime());
        Long org1 = jdbc.queryForObject("SELECT MAX(id) FROM m_organization_unit", Long.class);
        jdbc.update("INSERT INTO m_organization_unit (tenant_id, code, name, type, valid_from, status) "
                + "VALUES (1, ?, '開発2部', '事業部', '2026-01-01', '有効')", "ORG2-" + System.nanoTime());
        Long org2 = jdbc.queryForObject("SELECT MAX(id) FROM m_organization_unit", Long.class);
        jdbc.update("INSERT INTO m_organization_unit (tenant_id, code, name, type, valid_from, status) "
                + "VALUES (1, ?, '開発3部', '事業部', '2026-01-01', '有効')", "ORG3-" + System.nanoTime());
        Long org3 = jdbc.queryForObject("SELECT MAX(id) FROM m_organization_unit", Long.class);

        jdbc.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (?, ?, 1, '2026-01-01', 0)", mgr1, org1);
        jdbc.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (?, ?, 1, '2026-01-01', 0)", mgr2, org2);
        jdbc.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (?, ?, 1, '2026-01-01', 0)", mgr3, org3);

        long engineerId = createEngineer("異動太郎", "I.T");
        jdbc.update("UPDATE t_engineer SET organization_id = ? WHERE id = ?", org1, engineerId);
        EngineerAccountLink link = new EngineerAccountLink();
        link.setTenantId("default");
        link.setEngineerId(engineerId);
        link.setSysUserId(engineerUser);
        accountLinkMapper.insert(link);

        authenticate(engineerUser, "要員");
        OneOnOneRequestService.OneOnOneDto created = oneOnOneService.create(engineerId, mgr1,
                List.of(LocalDate.now().plusDays(3)));

        authenticate(mgr1, "マネージャー");
        LocalDateTime start = LocalDateTime.now().plusDays(3).withHour(15).withMinute(0).withSecond(0).withNano(0);
        oneOnOneService.schedule(created.id(), start, 60, "ONLINE", null, "https://meet.example.com/1502");
        InterviewService.InterviewDto linked = interviewService.nextForSubject("ONE_ON_ONE", created.id());
        assertNotNull(linked);

        // 要員が別部署（org2）へ異動
        jdbc.update("UPDATE t_engineer SET organization_id = ? WHERE id = ?", org2, engineerId);

        // 無関係な部署の mgr3 は引き続き見えない（404）
        authenticate(mgr3, "マネージャー");
        assertTrue(interviewService.list("ONE_ON_ONE", null, null, null, null, null, null, 1, 20)
                .getRecords().stream().noneMatch(r -> linked.id().equals(r.id())));
        assertTrue(oneOnOneService.pageManagement(null, null, 1, 20)
                .getRecords().stream().noneMatch(r -> created.id().equals(r.id())));
        assertEquals(404, assertThrows(BusinessException.class,
                () -> interviewService.detail(linked.id())).getCode());
        assertEquals(404, assertThrows(BusinessException.class,
                () -> oneOnOneService.detailManagement(created.id())).getCode());

        // 主催者 mgr1 は異動後も面談予定と1on1の一覧・詳細・名前検索・取消ができる（秘密メモは不可視）
        authenticate(mgr1, "マネージャー");
        assertTrue(interviewService.list("ONE_ON_ONE", null, null, null, null, null, null, 1, 20)
                .getRecords().stream().anyMatch(r -> linked.id().equals(r.id())));
        assertEquals(linked.id(), interviewService.detail(linked.id()).id());
        assertTrue(oneOnOneService.pageManagement(null, null, 1, 20)
                .getRecords().stream().anyMatch(r -> created.id().equals(r.id())));
        assertTrue(oneOnOneService.pageManagement("異動太郎", null, 1, 20)
                .getRecords().stream().anyMatch(r -> created.id().equals(r.id())));
        OneOnOneRequestService.OneOnOneDto detail = oneOnOneService.detailManagement(created.id());
        assertNull(detail.privateNoteRef());

        OneOnOneRequestService.OneOnOneDto cancelled = oneOnOneService.cancel(created.id(), "異動に伴う再調整");
        assertEquals("取消", cancelled.status());
        assertEquals("CANCELLED", interviewService.detail(linked.id()).status());
    }

    // #1510: 退社した人の先の面談に印を付け、退社の前に残りの件数を数える。

    @Test
    void 退社済みの要員の退職日より後の面談にだけ印が付き復職で消える_1510() {
        long admin = insertUser("管理者", "resigned-1510@example.com");
        authenticate(admin, "管理者");
        long engineerId = createEngineer("架空退社", "K.T");
        LocalDate resignedAt = LocalDate.now().plusDays(5);
        // 対象の要員だけ・参加者だけ・退職日の当日・無関係の要員
        long bySubject = interviewService.create(request("PROPOSAL", createProposal(engineerId), "CLIENT_MEETING",
                "UNDECIDED", resignedAt.plusDays(1).atTime(0, 0), List.of())).id();
        long other = createEngineer("架空在籍", "K.Z");
        long byParticipant = interviewService.create(request("PROPOSAL", createProposal(other), "CLIENT_MEETING",
                "UNDECIDED", resignedAt.plusDays(2).atTime(10, 0),
                List.of(participant("ENGINEER", engineerId), participant("ENGINEER", other)))).id();
        long sameDay = interviewService.create(request("PROPOSAL", createProposal(engineerId), "CLIENT_MEETING",
                "UNDECIDED", resignedAt.atTime(22, 0), List.of(participant("ENGINEER", engineerId)))).id();
        assertMarks(bySubject, null, null);

        jdbc.update("UPDATE t_engineer SET resigned_at = ? WHERE id = ?", resignedAt, engineerId);
        sqlSessionTemplate.clearCache();
        assertMarks(bySubject, resignedAt, null);
        assertMarks(byParticipant, null, resignedAt);
        assertMarks(sameDay, null, null);
        assertEquals("ADJUSTING", interviewService.detail(bySubject).status(), "面談の状態は自動で変わらない");

        jdbc.update("UPDATE t_engineer SET resigned_at = NULL WHERE id = ?", engineerId);
        sqlSessionTemplate.clearCache();
        assertMarks(bySubject, null, null);
        assertMarks(byParticipant, null, null);
    }

    @Test
    void 退職日より後に残る面談だけを数え取消と実施済と前の面談は数えない_1510() {
        long admin = insertUser("管理者", "count-1510@example.com");
        authenticate(admin, "管理者");
        long engineerId = createEngineer("架空件数", "K.K");
        LocalDate resignation = LocalDate.now().plusDays(5);
        LocalDateTime from = resignation.plusDays(1).atStartOfDay();
        long proposalId = createProposal(engineerId);
        createAt(proposalId, resignation.atTime(23, 0), List.of());
        long cancelled = createAt(proposalId, from.plusHours(9), List.of());
        long done = createAt(proposalId, from.plusHours(9), List.of());
        jdbc.update("UPDATE t_interview_schedule SET status = 'CANCELLED' WHERE id = ?", cancelled);
        jdbc.update("UPDATE t_interview_schedule SET status = 'DONE' WHERE id = ?", done);
        assertEquals(0, scheduleMapper.countRemainingForEngineer("default", engineerId, from));

        // 対象かつ参加者でも1件と数える
        createAt(proposalId, from, List.of(participant("ENGINEER", engineerId)));
        long other = createEngineer("架空別人", "K.B");
        createAt(createProposal(other), from.plusDays(1), List.of(participant("ENGINEER", engineerId)));
        createAt(createProposal(other), from.plusDays(1), List.of(participant("ENGINEER", other)));
        // 1on1は対象の要員で数える
        jdbc.update("INSERT INTO t_one_on_one_request (engineer_id, counterpart_user_id, status, "
                + "candidate_dates_json) VALUES (?, ?, '日程確定', '[]')",
                engineerId, admin);
        Long oneOnOne = jdbc.queryForObject("SELECT MAX(id) FROM t_one_on_one_request", Long.class);
        interviewService.create(request("ONE_ON_ONE", oneOnOne, "ONE_ON_ONE", "UNDECIDED", from.plusDays(2), List.of()));
        assertEquals(3, scheduleMapper.countRemainingForEngineer("default", engineerId, from));
        assertEquals(0, scheduleMapper.countRemainingForEngineer("tenant-b", engineerId, from));
    }

    @Test
    void 退社済みの印を付けても一覧のSQLは件数で増えない_1510() {
        long admin = insertUser("管理者", "sql-1510@example.com");
        authenticate(admin, "管理者");
        createAt(createProposal(resignedEngineer()), LocalDateTime.now().plusDays(3),
                List.of(participant("ENGINEER", resignedEngineer())));
        int one = countQueries(() -> interviewService.list(null, null, null, null, null, null, 1, 100));
        for (int i = 0; i < 4; i++) {
            createAt(createProposal(resignedEngineer()), LocalDateTime.now().plusDays(3),
                    List.of(participant("ENGINEER", resignedEngineer())));
        }
        assertEquals(one, countQueries(() -> interviewService.list(null, null, null, null, null, null, 1, 100)));
    }

    private long resignedEngineer() {
        long id = createEngineer("架空退社済み", "K.S");
        jdbc.update("UPDATE t_engineer SET resigned_at = ? WHERE id = ?", LocalDate.now().minusDays(1), id);
        return id;
    }

    private long createAt(long proposalId, LocalDateTime start, List<InterviewService.ParticipantInput> participants) {
        return interviewService.create(request("PROPOSAL", proposalId, "CLIENT_MEETING", "UNDECIDED",
                start, participants)).id();
    }

    /** 一覧と詳細で同じ印が付く。 */
    private void assertMarks(long scheduleId, LocalDate subject, LocalDate participant) {
        InterviewService.InterviewDto listed = interviewService.list(null, null, null, null, null, null, 1, 100)
                .getRecords().stream().filter(r -> r.id() == scheduleId).findFirst().orElseThrow();
        for (InterviewService.InterviewDto dto : List.of(listed, interviewService.detail(scheduleId))) {
            assertEquals(subject, dto.subjectResignedAt());
            assertEquals(participant, dto.participants().stream().map(InterviewService.ParticipantDto::resignedAt)
                    .filter(java.util.Objects::nonNull).findFirst().orElse(null));
        }
    }

    // ------------------------------------------------------------ helpers

    private InterviewService.SaveRequest request(String subjectType, Long subjectId, String kind,
                                                 String contractForm, LocalDateTime start,
                                                 List<InterviewService.ParticipantInput> participants) {
        return new InterviewService.SaveRequest(subjectType, subjectId, kind, 1, contractForm,
                false, null, start, null, "ONSITE", "会議室A", null, null,
                "社内メモ", null, null, participants);
    }

    private InterviewService.ParticipantInput participant(String type, Long id) {
        return new InterviewService.ParticipantInput(type, id, null, null);
    }

    private long insertUser(String role, String email) {
        SysUser user = new SysUser();
        user.setUsername("iv-" + System.nanoTime());
        user.setPassword("x");
        user.setRealName("面談テスト");
        user.setRole(role);
        user.setEmail(email);
        user.setStatus(1);
        user.setTenantId("default");
        sysUserMapper.insert(user);
        return user.getId();
    }

    private long createEngineer(String name, String initial) {
        Engineer engineer = new Engineer();
        engineer.setFullName(name);
        engineer.setInitialName(initial);
        engineer.setEmploymentType("正社員");
        engineer.setStatus("Bench");
        engineer.setTenantId("default");
        engineerMapper.insert(engineer);
        jdbc.update("DELETE FROM t_engineer_accounting_history WHERE engineer_id = ?", engineer.getId());
        return engineer.getId();
    }

    private long createProposal(long engineerId) {
        jdbc.update("INSERT INTO m_customer (company_name) VALUES (?)", "顧客-" + System.nanoTime());
        Long customerId = jdbc.queryForObject("SELECT MAX(id) FROM m_customer", Long.class);
        jdbc.update("INSERT INTO t_project (project_name, customer_id) VALUES (?, ?)",
                "案件-" + System.nanoTime(), customerId);
        Long projectId = jdbc.queryForObject("SELECT MAX(id) FROM t_project", Long.class);
        Proposal proposal = new Proposal();
        proposal.setEngineerId(engineerId);
        proposal.setProjectId(projectId);
        proposal.setStatus("書類選考中");
        proposalMapper.insert(proposal);
        return proposal.getId();
    }

    private void authenticate(long userId, String role) {
        // データ範囲のキャッシュは1リクエスト分なので、利用者を替えるときは文脈を外す。
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(String.valueOf(userId), "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }
}
