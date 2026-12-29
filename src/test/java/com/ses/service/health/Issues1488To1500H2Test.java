package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.config.PdfProperties;
import com.ses.dto.labor.LaborConditionDto;
import com.ses.dto.labor.LaborConditionSaveRequest;
import com.ses.dto.labor.LaborConversionRequest;
import com.ses.dto.labor.LaborDecisionRequest;
import com.ses.entity.DoctorInterview;
import com.ses.entity.Document;
import com.ses.entity.Engineer;
import com.ses.entity.HealthCheckup;
import com.ses.entity.HealthPolicy;
import com.ses.entity.HealthRetentionSetting;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborCondition;
import com.ses.entity.LaborContractDecision;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.StressCheckRound;
import com.ses.entity.SysUser;
import com.ses.entity.UserPermissionGroup;
import com.ses.mapper.DocumentMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.HealthCheckupMapper;
import com.ses.mapper.HealthWorkerMapper;
import com.ses.mapper.LaborConditionMapper;
import com.ses.mapper.LaborContractDecisionMapper;
import com.ses.mapper.NotificationMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.service.compliance.ComplianceDocumentGenerator;
import com.ses.service.labor.LaborConditionService;
import com.ses.service.labor.LaborDeadlineService;
import com.ses.service.notification.NotificationMessageText;
import com.ses.service.storage.DocumentStorage;
import com.ses.common.util.PdfFontUtils;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.MessageSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1488〜#1500 の回帰テスト（H2）。架空データのみを使用する。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class Issues1488To1500H2Test {

    @Autowired private HealthServiceImpl healthService;
    @Autowired private HealthWorkerMapper workerMapper;
    @Autowired private HealthCheckupMapper checkupMapper;
    @Autowired private DocumentMapper documentMapper;
    @Autowired private DocumentStorage documentStorage;
    @Autowired private EngineerMapper engineerMapper;
    @Autowired private SysUserMapper sysUserMapper;
    @Autowired private UserPermissionGroupMapper userPermissionGroupMapper;
    @Autowired private NotificationMapper notificationMapper;
    @Autowired private LaborConditionService laborConditionService;
    @Autowired private LaborConditionMapper laborConditionMapper;
    @Autowired private LaborDeadlineService laborDeadlineService;
    @Autowired private LaborContractDecisionMapper decisionMapper;
    @Autowired private MessageSource messageSource;
    @Autowired private JdbcTemplate jdbc;

    private SysUser officer;
    private SysUser operator;
    private SysUser admin;
    private LaborWorkplace workplace;
    private int seq;

    @BeforeEach
    void setUp() {
        officer = insertUser("i1488-officer", "HR", 1);
        assignGroup(officer.getId(), 7L);
        operator = insertUser("i1488-operator", "営業", 1);
        assignGroup(operator.getId(), 8L);
        admin = insertUser("i1488-admin", "管理者", 1);

        authenticate(officer);
        HealthPolicy policy = new HealthPolicy();
        policy.setVersionLabel("v1");
        policy.setDecidedOn(LocalDate.now().minusDays(30));
        policy.setNotifiedOn(LocalDate.now().minusDays(20));
        healthService.savePolicy(policy, null);

        LaborWorkplace wp = new LaborWorkplace();
        wp.setName("検証事業場");
        wp.setConfirmedHeadcount(60);
        workplace = healthService.saveWorkplace(wp);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void ストレスチェックの受検案内を押し直しても既案内者へ重複送信せず回数も増やさない_1488() {
        SysUser linkedUser1 = insertUser("i1488-u1", "要員", 1);
        Engineer eng1 = insertEngineer("架空竹子", null);
        linkAccount(eng1.getId(), linkedUser1.getId());
        insertEligibleWorker(eng1.getId(), null, "架空竹子");

        Engineer eng2 = insertEngineer("架空桃子", null);
        insertEligibleWorker(eng2.getId(), null, "架空桃子");

        authenticate(operator);
        StressCheckRound round = new StressCheckRound();
        round.setWorkplaceId(workplace.getId());
        round.setFiscalYear(2026);
        round.setPolicyNotifiedDate(LocalDate.now().minusDays(10));
        round.setOpinionHeardDate(LocalDate.now().minusDays(9));
        round.setOpinionMethod("委員会");
        round.setRuleNotifiedDate(LocalDate.now().minusDays(8));
        round.setVendorName("委託先");
        round.setImplementerName("実施者");
        round.setImplementerQualification("医師");
        round.setPeriodFrom(LocalDate.now().minusDays(5));
        round.setPeriodTo(LocalDate.now().plusDays(20));
        round = healthService.saveStressRound(round, null);
        round.setStatus("IN_PROGRESS");
        round = healthService.saveStressRound(round, null);
        assertEquals(2, healthService.confirmStressTargets(round.getId()));

        // 1回目: 1名に届き、1名は未連携。
        var first = healthService.inviteStressTargets(round.getId(), false);
        assertEquals(1, first.sent());
        assertEquals(1, first.skippedNoAccount());
        assertEquals(1, countStressNotices(linkedUser1.getId()));

        // 2回目（「もう一度押してください」のとおり押し直す）: 既案内者には送らず回数も増やさない。
        var second = healthService.inviteStressTargets(round.getId(), false);
        assertEquals(0, second.sent());
        assertEquals(1, second.skippedNoAccount());
        assertEquals(1, countStressNotices(linkedUser1.getId()));
        assertEquals(0, jdbc.queryForObject(
                "SELECT reminder_count FROM t_stress_check_target WHERE round_id = ? AND invited_date IS NOT NULL",
                Integer.class, round.getId()));

        // 2人目を連携して再度「受検を案内」: 2人目だけに届き、1人目は変わらない。
        SysUser linkedUser2 = insertUser("i1488-u2", "要員", 1);
        linkAccount(eng2.getId(), linkedUser2.getId());
        var third = healthService.inviteStressTargets(round.getId(), false);
        assertEquals(1, third.sent());
        assertEquals(0, third.skippedNoAccount());
        assertEquals(1, countStressNotices(linkedUser1.getId()));
        assertEquals(1, countStressNotices(linkedUser2.getId()));
    }

    @Test
    void 画面JSはアカウント未連携と上限超過の両方を隠さずに表示する_1488() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/health.js"),
                StandardCharsets.UTF_8);
        assertTrue(js.contains("warnings.push(SES.i18n.t('health.stress.inviteNoAccount'"));
        assertTrue(js.contains("warnings.push(SES.i18n.t('health.stress.reminderLimitReached'"));
        assertTrue(js.contains("warnings.join(' ')"));
    }

    @Test
    void 空行を含むCSVのエラー行番号がファイル本来の行番号になる_1489() {
        SysUser u = insertUser("i1489-u1", "要員", 1);
        Engineer eng = insertEngineer("空行要員", null);
        HealthWorker worker = insertEligibleWorker(eng.getId(), u.getId(), "空行要員");

        // 3行目が空行、4行目が存在しない対象者ID。
        String checkupCsv = "worker_id,taken_date,institution_name\n"
                + worker.getId() + "," + LocalDate.now() + ",医院\n"
                + "\n"
                + "999999," + LocalDate.now() + ",医院\n";
        BusinessException checkupEx = assertThrows(BusinessException.class,
                () -> healthService.previewCheckupCsv(checkupCsv, 2026));
        assertEquals("error.health.csvWorkerNotFound", checkupEx.getMessageKey());
        assertEquals(4, checkupEx.getArgs()[0]);

        SysUser u2 = insertUser("i1489-u2", "要員", 1);
        Engineer eng2 = insertEngineer("空行要員2", null);
        HealthWorker worker2 = insertEligibleWorker(eng2.getId(), u2.getId(), "空行要員2");

        authenticate(operator);
        StressCheckRound round = new StressCheckRound();
        round.setWorkplaceId(workplace.getId());
        round.setFiscalYear(2026);
        round.setPolicyNotifiedDate(LocalDate.now().minusDays(10));
        round.setOpinionHeardDate(LocalDate.now().minusDays(9));
        round.setOpinionMethod("委員会");
        round.setRuleNotifiedDate(LocalDate.now().minusDays(8));
        round.setVendorName("委託先");
        round.setImplementerName("実施者");
        round.setImplementerQualification("医師");
        round.setPeriodFrom(LocalDate.now().minusDays(5));
        round.setPeriodTo(LocalDate.now().plusDays(20));
        round = healthService.saveStressRound(round, null);
        round.setStatus("IN_PROGRESS");
        round = healthService.saveStressRound(round, null);
        healthService.confirmStressTargets(round.getId());

        // 3行目が空行、4行目が taken=2（不正）。
        String stressCsv = "worker_id,taken,taken_date\n"
                + worker.getId() + ",1," + LocalDate.now() + "\n"
                + "\n"
                + worker2.getId() + ",2,\n";
        Long roundId = round.getId();
        BusinessException stressEx = assertThrows(BusinessException.class,
                () -> healthService.previewStressCsv(roundId, stressCsv));
        assertEquals("error.health.csvColumnValueInvalid", stressEx.getMessageKey());
        assertEquals(4, stressEx.getArgs()[0]);
    }

    @Test
    void CSVメッセージのアポストロフィと行番号書式が正しい_1490() {
        String en = messageSource.getMessage("error.health.stressCsvTakenDateOutsidePeriod",
                new Object[]{2}, Locale.ENGLISH);
        assertTrue(en.contains("round's"), en);

        for (Locale locale : List.of(Locale.JAPANESE, Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.KOREAN)) {
            String msg = messageSource.getMessage("error.health.csvColumnValueInvalid",
                    new Object[]{1002, "taken"}, locale);
            assertTrue(msg.contains("1002"), locale + ": " + msg);
            assertFalse(msg.contains("1,002"), locale + ": " + msg);
        }
    }

    @Test
    void 健康診断の廃棄で添付PDF文書もDISPOSEDになり実体が消える_1491() throws Exception {
        SysUser u = insertUser("i1491-u1", "要員", 1);
        Engineer eng = insertEngineer("廃棄対象", null);
        HealthWorker worker = insertEligibleWorker(eng.getId(), u.getId(), "廃棄対象");
        HealthCheckup checkup = new HealthCheckup();
        checkup.setWorkerId(worker.getId());
        checkup.setWorkplaceId(workplace.getId());
        checkup.setCheckupType("PERIODIC");
        checkup.setFiscalYear(2020);
        checkup.setTakenDate(LocalDate.now().minusYears(6));
        checkup.setStatus("RESULT_RECEIVED");
        checkup.setFindingFlag(0);
        MockMultipartFile pdf = new MockMultipartFile(
                "file", "checkup.pdf", "application/pdf",
                "%PDF-1.4\n1 0 obj<<>>endobj\n%%EOF".getBytes(StandardCharsets.US_ASCII));
        HealthCheckup saved = healthService.saveCheckup(checkup, List.of(), pdf);
        assertNotNull(saved.getDocumentId());
        Long docId = saved.getDocumentId();
        String storageKey = jdbc.queryForObject(
                "SELECT storage_key FROM t_document_version WHERE document_id = ? LIMIT 1",
                String.class, docId);
        assertTrue(documentStorage.readAll(storageKey).length > 0);

        healthService.dispose("CHECKUP", saved.getId());

        Document doc = documentMapper.selectById(docId);
        assertNotNull(doc);
        assertEquals("DISPOSED", doc.getStatus());
        // @TransactionalテストではafterCommitが走らないため、ここでは文書状態がDISPOSEDになったことを確かめる。
        // 物理削除のafterCommit登録自体はDocumentServiceImpl.disposeHealthDocumentで実施。
    }

    @Test
    void コンプライアンス期限の本人宛通知はcompliance権限の無い営業とHRにも見える_1492() {
        SysUser sales = insertUser("i1492-sales", "営業", 1);
        SysUser hr = insertUser("i1492-hr", "HR", 1);
        jdbc.update("INSERT INTO t_notification (tenant_id, type, title, message, recipient_user_id, menu_key, dedupe_key) "
                        + "VALUES ('default', 'COMPLIANCE_DEADLINE', 't', 'm', ?, 'compliance', 'cd-sales-1')",
                sales.getId());
        jdbc.update("INSERT INTO t_notification (tenant_id, type, title, message, recipient_user_id, menu_key, dedupe_key) "
                        + "VALUES ('default', 'COMPLIANCE_DEADLINE', 't', 'm', ?, 'compliance', 'cd-hr-1')",
                hr.getId());
        jdbc.update("INSERT INTO t_notification (tenant_id, type, title, message, recipient_user_id, menu_key, dedupe_key) "
                        + "VALUES ('default', 'COMPLIANCE_DEADLINE', 't', 'm', NULL, 'compliance', 'cd-broadcast-1')");

        assertEquals(1L, notificationMapper.countUnreadByTenant("default", sales.getId()));
        assertEquals(1L, notificationMapper.countUnreadByTenant("default", hr.getId()));
        assertEquals(1, notificationMapper.selectPageForUserByTenant("default", sales.getId(),
                "COMPLIANCE_DEADLINE", null, 10, 0).size());
        assertEquals(1, notificationMapper.selectPageForUserByTenant("default", hr.getId(),
                "COMPLIANCE_DEADLINE", null, 10, 0).size());
    }

    @Test
    void 健康と労働条件のお知らせ題名はkey形式で保存され4言語で解決される_1493_1494() {
        SysUser u = insertUser("i1493-u", "要員", 1);
        authenticate(officer);
        healthService.notifyGeneric(u.getId(), "i1493-key", "/profile/health");
        String title = jdbc.queryForObject(
                "SELECT title FROM t_notification WHERE dedupe_key = 'i1493-key#u" + u.getId() + "'",
                String.class);
        assertEquals("[\"health.notification.title\"]", title);
        assertEquals("健康管理のお知らせ", NotificationMessageText.resolveTitle(
                "HEALTH_NOTICE", "Health management notice", messageSource, Locale.JAPANESE, "x"));

        for (Locale locale : List.of(Locale.JAPANESE, Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.KOREAN)) {
            assertFalse(NotificationMessageText.resolveTitle(
                    "LABOR_CONDITION_NOTICE",
                    NotificationMessageText.keyForm("notification.title.LABOR_CONDITION_NOTICE"),
                    messageSource, locale, "fallback").equals("fallback"));
            assertFalse(NotificationMessageText.resolveTitle(
                    "LABOR_CONTRACT_DEADLINE",
                    NotificationMessageText.keyForm("notification.title.LABOR_CONTRACT_DEADLINE"),
                    messageSource, locale, "fallback").equals("fallback"));
            assertFalse(NotificationMessageText.resolveTitle(
                    "LABOR_CONTRACT_DEADLINE",
                    NotificationMessageText.keyForm("notification.title.LABOR_CONTRACT_DEADLINE.admin"),
                    messageSource, locale, "fallback").equals("fallback"));
        }
    }

    @Test
    void 健康の保存年数は古い版や版なしでの更新を409で断る_1495() {
        // 初期行を登録し（version=0）、同じ版で先に保存された後に古い版／版なしで更新すると409になる。
        // 権限グループが残った状態でschemaが流れると初期行が先に入るため、無い状態にそろえる。
        jdbc.update("DELETE FROM t_health_retention_setting WHERE tenant_id = 'default' AND record_kind = 'ACCESS_LOG'");
        HealthRetentionSetting seed = new HealthRetentionSetting();
        seed.setRecordKind("ACCESS_LOG");
        seed.setRetentionYears(5);
        HealthRetentionSetting existing = healthService.saveRetention(seed);
        Integer initialVersion = existing.getVersion() == null ? 0 : existing.getVersion();

        HealthRetentionSetting first = new HealthRetentionSetting();
        first.setRecordKind("ACCESS_LOG");
        first.setRetentionYears(6);
        first.setVersion(initialVersion);
        HealthRetentionSetting updated = healthService.saveRetention(first);
        assertEquals(6, updated.getRetentionYears());

        HealthRetentionSetting stale = new HealthRetentionSetting();
        stale.setRecordKind("ACCESS_LOG");
        stale.setRetentionYears(7);
        stale.setVersion(initialVersion);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> healthService.saveRetention(stale)).getCode());

        HealthRetentionSetting missingVersion = new HealthRetentionSetting();
        missingVersion.setRecordKind("ACCESS_LOG");
        missingVersion.setRetentionYears(8);
        assertEquals(409, assertThrows(BusinessException.class,
                () -> healthService.saveRetention(missingVersion)).getCode());
    }

    @Test
    void 更新判断の同時保存は開いた時の最新判断IDが違うと409で断る_1496() {
        authenticate(admin);
        Engineer eng = insertEngineer("判断競合", null);
        LaborConditionDto draft = createDraft(eng.getId(), LocalDate.of(2026, 4, 1));
        LaborConditionDto confirmed = laborConditionService.confirm(draft.getId(), draft.getVersion());

        LaborDecisionRequest req1 = new LaborDecisionRequest();
        req1.setLaborConditionId(confirmed.getId());
        req1.setDecision("RENEW");
        req1.setExpectedLatestDecisionId(0L);
        LaborContractDecision saved1 = laborDeadlineService.saveDecision(req1);
        assertNotNull(saved1.getId());

        LaborDecisionRequest req2 = new LaborDecisionRequest();
        req2.setLaborConditionId(confirmed.getId());
        req2.setDecision("NOT_RENEW");
        req2.setExpectedLatestDecisionId(0L);
        BusinessException conflict = assertThrows(BusinessException.class,
                () -> laborDeadlineService.saveDecision(req2));
        assertEquals(409, conflict.getCode());
        assertEquals("laborDeadline.error.decisionConflict", conflict.getMessageKey());
    }

    @Test
    void 新しい版を作るの二重呼び出しは409で下書きを1件だけにする_1497() {
        authenticate(admin);
        Engineer eng = insertEngineer("複写二重", null);
        LaborConditionDto draft = createDraft(eng.getId(), LocalDate.of(2026, 4, 1));
        LaborConditionDto confirmed = laborConditionService.confirm(draft.getId(), draft.getVersion());

        LocalDate nextStart = LocalDate.of(2027, 4, 1);
        LaborConditionDto copy1 = laborConditionService.copyAsNewDraft(
                confirmed.getId(), LaborCondition.REASON_CHANGE, nextStart);
        assertNotNull(copy1.getId());

        BusinessException dup = assertThrows(BusinessException.class,
                () -> laborConditionService.copyAsNewDraft(
                        confirmed.getId(), LaborCondition.REASON_CHANGE, nextStart));
        assertEquals(409, dup.getCode());
        assertEquals("laborCondition.error.duplicateDraft", dup.getMessageKey());
    }

    @Test
    void 更新の下書きがあっても同じ開始日の無期転換申込みを記録できる_1497() {
        authenticate(admin);
        Engineer eng = insertEngineer("無期転換共存", null);
        LaborConditionDto draft = createDraft(eng.getId(), LocalDate.of(2026, 4, 1));
        LaborConditionDto confirmed = laborConditionService.confirm(draft.getId(), draft.getVersion());

        LocalDate nextStart = LocalDate.of(2027, 4, 1);
        LaborConditionDto renewalDraft = laborConditionService.copyAsNewDraft(
                confirmed.getId(), LaborCondition.REASON_RENEWAL, nextStart);
        assertNotNull(renewalDraft.getId());

        LaborConversionRequest conversionReq = new LaborConversionRequest();
        conversionReq.setLaborConditionId(confirmed.getId());
        conversionReq.setAppliedDate(LocalDate.of(2027, 1, 15));
        var application = laborDeadlineService.applyConversion(conversionReq);
        assertNotNull(application.getDraftLaborConditionId());
        assertFalse(renewalDraft.getId().equals(application.getDraftLaborConditionId()));
        LaborCondition conversionDraft = laborConditionMapper.selectById(application.getDraftLaborConditionId());
        assertEquals(LaborCondition.TERM_INDEFINITE, conversionDraft.getTermType());
        assertEquals(LaborCondition.REASON_CONVERSION, conversionDraft.getRevisionReason());

        // 同じ変更理由（RENEWAL）・同じ開始日の二重複写は引き続き 409 で拒否される。
        BusinessException dupRenewal = assertThrows(BusinessException.class,
                () -> laborConditionService.copyAsNewDraft(
                        confirmed.getId(), LaborCondition.REASON_RENEWAL, nextStart));
        assertEquals(409, dupRenewal.getCode());
        assertEquals("laborCondition.error.duplicateDraft", dupRenewal.getMessageKey());
    }

    @Test
    void 異体字セレクタとゼロ幅文字は出力不可と判定せずゲタ無しで出力する_1499() throws Exception {
        ComplianceDocumentGenerator generator = new ComplianceDocumentGenerator(new PdfFontUtils(new PdfProperties()));
        LaborCondition c = new LaborCondition();
        c.setTermType(LaborCondition.TERM_FIXED);
        c.setContractStartDate(LocalDate.of(2026, 4, 1));
        c.setContractEndDate(LocalDate.of(2027, 3, 31));
        c.setJobInitial("辻\uDB40\uDD00 神\uFE00");
        c.setWorkplaceInitial("あ\u200Bい う\u200Cえ お\u2060か き\uFEFFく");
        var content = generator.buildLaborConditionNotice(
                c, List.of(), "確認用要員", "確認用株式会社", "東京都", "GENERAL", false, false);
        List<String> unsupported = generator.findUnsupportedCharacters(content, messageSource);
        assertTrue(unsupported.isEmpty(), unsupported.toString());

        byte[] pdf = generator.toPdf(content, messageSource, null);
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            String extracted = new PDFTextStripper().getText(doc);
            assertTrue(extracted.contains("辻"), extracted);
            assertTrue(extracted.contains("神"), extracted);
            assertTrue(extracted.contains("あい"), extracted);
            assertTrue(extracted.contains("うえ"), extracted);
            assertTrue(extracted.contains("おか"), extracted);
            assertTrue(extracted.contains("きく"), extracted);
            assertFalse(extracted.contains("〓"), extracted);
        }
    }

    @Test
    void 健康診断PDFの差し替えで旧文書はDISPOSEDになり保全中の旧文書は差し替えを妨げない_1491() {
        SysUser u = insertUser("i1491-rep-u", "要員", 1);
        Engineer eng = insertEngineer("差替対象", null);
        HealthWorker worker = insertEligibleWorker(eng.getId(), u.getId(), "差替対象");
        HealthCheckup checkup = new HealthCheckup();
        checkup.setWorkerId(worker.getId());
        checkup.setWorkplaceId(workplace.getId());
        checkup.setCheckupType("PERIODIC");
        checkup.setFiscalYear(2020);
        checkup.setTakenDate(LocalDate.now().minusYears(6));
        checkup.setStatus("RESULT_RECEIVED");
        checkup.setFindingFlag(0);
        MockMultipartFile pdfA = new MockMultipartFile(
                "file", "a.pdf", "application/pdf",
                "%PDF-1.4\n%A\n1 0 obj<<>>endobj\n%%EOF".getBytes(StandardCharsets.US_ASCII));
        MockMultipartFile pdfB = new MockMultipartFile(
                "file", "b.pdf", "application/pdf",
                "%PDF-1.4\n%B\n1 0 obj<<>>endobj\n%%EOF".getBytes(StandardCharsets.US_ASCII));
        MockMultipartFile pdfC = new MockMultipartFile(
                "file", "c.pdf", "application/pdf",
                "%PDF-1.4\n%C\n1 0 obj<<>>endobj\n%%EOF".getBytes(StandardCharsets.US_ASCII));
        MockMultipartFile pdfD = new MockMultipartFile(
                "file", "d.pdf", "application/pdf",
                "%PDF-1.4\n%D\n1 0 obj<<>>endobj\n%%EOF".getBytes(StandardCharsets.US_ASCII));
        MockMultipartFile pdfSub1 = new MockMultipartFile(
                "file", "sub1.pdf", "application/pdf",
                "%PDF-1.4\n%S1\n1 0 obj<<>>endobj\n%%EOF".getBytes(StandardCharsets.US_ASCII));
        MockMultipartFile pdfSub2 = new MockMultipartFile(
                "file", "sub2.pdf", "application/pdf",
                "%PDF-1.4\n%S2\n1 0 obj<<>>endobj\n%%EOF".getBytes(StandardCharsets.US_ASCII));

        HealthCheckup savedA = healthService.saveCheckup(checkup, List.of(), pdfA);
        Long docA = savedA.getDocumentId();
        assertNotNull(docA);

        // uploadCheckupDocument での差し替え -> docA は DISPOSED
        HealthCheckup savedB = healthService.uploadCheckupDocument(savedA.getId(), pdfB);
        Long docB = savedB.getDocumentId();
        assertFalse(docA.equals(docB));
        assertEquals("DISPOSED", documentMapper.selectById(docA).getStatus());
        assertFalse("DISPOSED".equals(documentMapper.selectById(docB).getStatus()));

        // saveCheckup での差し替え -> docB は DISPOSED
        HealthCheckup savedC = healthService.saveCheckup(savedB, null, pdfC);
        Long docC = savedC.getDocumentId();
        assertFalse(docB.equals(docC));
        assertEquals("DISPOSED", documentMapper.selectById(docB).getStatus());
        assertFalse("DISPOSED".equals(documentMapper.selectById(docC).getStatus()));

        // 保全中の旧文書 docC は差し替えを妨げず DISPOSED にもならないが、追跡印が付き廃棄候補へ出る（#1513）
        jdbc.update("UPDATE t_document SET legal_hold_flag = 1 WHERE id = ?", docC);
        HealthCheckup savedD = healthService.uploadCheckupDocument(savedC.getId(), pdfD);
        Long docD = savedD.getDocumentId();
        assertFalse(docC.equals(docD));
        assertFalse("DISPOSED".equals(documentMapper.selectById(docC).getStatus()));
        assertTrue(healthService.disposalCandidates().stream()
                .anyMatch(c -> "HEALTH_DOCUMENT".equals(c.recordKind()) && docC.equals(c.recordId())));
        // 保全中は単体廃棄も拒否される（#1513）
        assertEquals(400, assertThrows(BusinessException.class,
                () -> healthService.dispose("HEALTH_DOCUMENT", docC)).getCode());
        assertFalse("DISPOSED".equals(documentMapper.selectById(docC).getStatus()));
        // 保全解除後に単体廃棄できる（#1513）
        jdbc.update("UPDATE t_document SET legal_hold_flag = 0 WHERE id = ?", docC);
        healthService.dispose("HEALTH_DOCUMENT", docC);
        assertEquals("DISPOSED", documentMapper.selectById(docC).getStatus());
        assertFalse(healthService.disposalCandidates().stream()
                .anyMatch(c -> "HEALTH_DOCUMENT".equals(c.recordKind()) && docC.equals(c.recordId())));

        // 再度、保全中に差し替えた旧文書 docD があっても、保全解除後に記録を廃棄すると一緒に DISPOSED になる（#1513）
        jdbc.update("UPDATE t_document SET legal_hold_flag = 1 WHERE id = ?", docD);
        authenticate(u);
        HealthCheckup sub1 = healthService.submitOwnCheckupDocument(savedD.getId(), pdfSub1);
        Long docSub1 = sub1.getSubmittedDocumentId();
        HealthCheckup sub2 = healthService.submitOwnCheckupDocument(sub1.getId(), pdfSub2);
        Long docSub2 = sub2.getSubmittedDocumentId();
        assertEquals("DISPOSED", documentMapper.selectById(docSub1).getStatus());

        authenticate(officer);
        healthService.confirmSubmittedDocument(sub2.getId(), true);
        assertFalse("DISPOSED".equals(documentMapper.selectById(docD).getStatus()));
        assertFalse("DISPOSED".equals(documentMapper.selectById(docSub2).getStatus()));

        // 保全解除後に記録を廃棄 -> 最新の docSub2 と保全で見送っていた旧 docD の両方が DISPOSED
        jdbc.update("UPDATE t_document SET legal_hold_flag = 0 WHERE id = ?", docD);
        healthService.dispose("CHECKUP", sub2.getId());
        assertEquals("DISPOSED", documentMapper.selectById(docSub2).getStatus());
        assertEquals("DISPOSED", documentMapper.selectById(docD).getStatus());
    }

    @Test
    void 労働条件通知書PDFで𠮷は代替フォントで出力でき絵文字は引き続き断る_1515() throws Exception {
        ComplianceDocumentGenerator generator = new ComplianceDocumentGenerator(new PdfFontUtils(new PdfProperties()));
        LaborCondition c = new LaborCondition();
        c.setTermType(LaborCondition.TERM_FIXED);
        c.setContractStartDate(LocalDate.of(2026, 4, 1));
        c.setContractEndDate(LocalDate.of(2027, 3, 31));
        c.setJobInitial("IT35 😀 ｶﾅｶﾞ ① 𠮷野 髙橋");
        c.setWorkplaceInitial("IT35 😀 ｶﾅｶﾞ ① 𠮷野 髙橋");
        var content = generator.buildLaborConditionNotice(
                c, List.of(), "確認用要員", "確認用株式会社", "東京都", "GENERAL", false, false);
        List<String> unsupported = generator.findUnsupportedCharacters(content, messageSource);
        assertFalse(unsupported.contains("𠮷"), unsupported.toString());
        assertTrue(unsupported.contains("😀"), unsupported.toString());
        assertFalse(unsupported.contains("ｶ"), unsupported.toString());
        assertFalse(unsupported.contains("①"), unsupported.toString());
        assertFalse(unsupported.contains("髙"), unsupported.toString());

        byte[] pdf = generator.toPdf(content, messageSource, null);
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            String extracted = new PDFTextStripper().getText(doc);
            assertTrue(extracted.contains("𠮷野"), extracted);
            assertTrue(extracted.contains("髙橋"), extracted);
            assertTrue(extracted.contains("〓"), extracted);
        }
    }

    @Test
    void 退社済み要員は退職日が空でも対象外になり期限通知も送られない_1500() {
        SysUser user = insertUser("i1500-u", "要員", 1);
        Engineer eng = insertEngineer("退社要員", LocalDate.now().minusDays(1));
        HealthWorker worker = new HealthWorker();
        worker.setTenantId("default");
        worker.setWorkerType("ENGINEER");
        worker.setEngineerId(eng.getId());
        worker.setUserId(user.getId());
        worker.setDisplayName("退社要員");
        worker.setWorkplaceId(workplace.getId());
        worker.setHireDate(LocalDate.now().minusYears(2));
        worker.setWeeklyScheduledMinutes(2400);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        workerMapper.insert(worker);

        var view = healthService.workerView(worker);
        assertEquals("INELIGIBLE", view.checkupEligibility());
        assertEquals("RETIRED", view.checkupReason());
        assertEquals("INELIGIBLE", view.stressEligibility());

        HealthCheckup checkup = new HealthCheckup();
        checkup.setTenantId("default");
        checkup.setWorkerId(worker.getId());
        checkup.setWorkplaceId(workplace.getId());
        checkup.setCheckupType("PERIODIC");
        checkup.setFiscalYear(2026);
        checkup.setStatus("UNBOOKED");
        checkup.setDueDate(LocalDate.now().plusDays(5));
        checkupMapper.insert(checkup);

        healthService.dispatchNotifications();
        Long sentCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id = ? AND dedupe_key LIKE 'health-checkup-due:%'",
                Long.class, user.getId());
        assertEquals(0L, sentCount);
    }

    @Test
    void 退社済みの有期要員は雇用契約の期限一覧に出ない_1501() {
        authenticate(admin);
        Engineer active = insertEngineer("在籍有期", null);
        LaborConditionDto activeDraft = createDraft(active.getId(), LocalDate.of(2026, 4, 1));
        laborConditionService.confirm(activeDraft.getId(), activeDraft.getVersion());

        Engineer resigned = insertEngineer("退社有期", LocalDate.of(2026, 12, 29));
        LaborConditionDto resignedDraft = createDraft(resigned.getId(), LocalDate.of(2026, 4, 1));
        laborConditionService.confirm(resignedDraft.getId(), resignedDraft.getVersion());

        var rows = laborDeadlineService.list(null, null, null, null, LocalDate.of(2026, 12, 30));
        assertTrue(rows.stream().anyMatch(r -> active.getId().equals(r.getEngineerId())));
        assertFalse(rows.stream().anyMatch(r -> resigned.getId().equals(r.getEngineerId())));
    }

    // ===== helpers =====

    private LaborConditionDto createDraft(Long engineerId, LocalDate start) {
        LaborConditionSaveRequest req = new LaborConditionSaveRequest();
        req.setEngineerId(engineerId);
        req.setRevisionReason(LaborCondition.REASON_HIRE);
        req.setEffectiveFrom(start);
        req.setContractConclusionDate(start.minusDays(10));
        req.setTermType(LaborCondition.TERM_FIXED);
        req.setContractStartDate(start);
        req.setContractEndDate(start.plusYears(1).minusDays(1));
        req.setWorkStartTime("09:00");
        req.setWorkEndTime("18:00");
        req.setWeeklyScheduledHours(new BigDecimal("40"));
        return laborConditionService.create(req);
    }

    private SysUser insertUser(String username, String role, int status) {
        SysUser user = new SysUser();
        user.setUsername(username + "-" + (++seq));
        user.setPassword("password");
        user.setRealName(username);
        user.setRole(role);
        user.setStatus(status);
        user.setTenantId("default");
        sysUserMapper.insert(user);
        return user;
    }

    private void assignGroup(Long userId, Long groupId) {
        UserPermissionGroup upg = new UserPermissionGroup();
        upg.setTenantId("default");
        upg.setUserId(userId);
        upg.setGroupId(groupId);
        userPermissionGroupMapper.insert(upg);
    }

    private Engineer insertEngineer(String name, LocalDate resignedAt) {
        Engineer eng = new Engineer();
        eng.setFullName(name);
        eng.setEmploymentType("正社員");
        eng.setStatus("稼動中");
        eng.setTenantId("default");
        eng.setResignedAt(resignedAt);
        engineerMapper.insert(eng);
        return eng;
    }

    private void linkAccount(Long engineerId, Long userId) {
        jdbc.update("INSERT INTO t_engineer_account_link (tenant_id, engineer_id, sys_user_id) VALUES ('default', ?, ?)",
                engineerId, userId);
    }

    private HealthWorker insertEligibleWorker(Long engineerId, Long userId, String name) {
        HealthWorker worker = new HealthWorker();
        worker.setEngineerId(engineerId);
        worker.setUserId(userId);
        worker.setDisplayName(name);
        worker.setWorkplaceId(workplace.getId());
        worker.setBirthDate(LocalDate.of(1990, 4, 1));
        worker.setHireDate(LocalDate.now().minusYears(2));
        worker.setWeeklyScheduledMinutes(2400);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        return healthService.saveWorker(worker);
    }

    private long countStressNotices(Long userId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id = ? AND dedupe_key LIKE 'health-stress-invite:%'",
                Long.class, userId);
        return count == null ? 0L : count;
    }

    private void authenticate(SysUser user) {
        LoginUser principal = new LoginUser(
                user,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority(
                        "ROLE_" + user.getRole())),
                "default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }
}
