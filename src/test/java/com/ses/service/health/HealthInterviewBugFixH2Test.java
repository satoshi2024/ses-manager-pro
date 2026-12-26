package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.audit.AuditLogSearchCriteria;
import com.ses.entity.DoctorInterview;
import com.ses.entity.HealthPolicy;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.SysUser;
import com.ses.entity.UserPermissionGroup;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.service.AuditLogService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 結合テストR6の面接指導まわり（#1401〜#1406・#1412・#1415・#1416）の回帰。
 * 架空の名前だけを使う。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class HealthInterviewBugFixH2Test {

    @Autowired
    private HealthServiceImpl healthService;
    @Autowired
    private AuditLogService auditLogService;
    @Autowired
    private UserPermissionGroupMapper userPermissionGroupMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbc;

    private SysUser officer;
    private SysUser workerUser;
    private LaborWorkplace workplace;
    private HealthWorker worker;

    @BeforeEach
    void setUp() {
        officer = insertUser("iv-officer", "HR");
        workerUser = insertUser("iv-worker", "営業");
        assign(officer.getId(), 7L);
        authenticate(officer);

        LaborWorkplace input = new LaborWorkplace();
        input.setName("架空事業場");
        input.setConfirmedHeadcount(60);
        input.setHeadcountConfirmedOn(LocalDate.now());
        workplace = healthService.saveWorkplace(input);

        HealthPolicy policy = new HealthPolicy();
        policy.setVersionLabel("v1");
        policy.setDecidedOn(LocalDate.now().minusDays(30));
        policy.setNotifiedOn(LocalDate.now().minusDays(20));
        healthService.savePolicy(policy, null);

        HealthWorker inputWorker = new HealthWorker();
        inputWorker.setUserId(workerUser.getId());
        inputWorker.setWorkplaceId(workplace.getId());
        inputWorker.setHireDate(LocalDate.of(2024, 4, 1));
        inputWorker.setWeeklyScheduledMinutes(2400);
        inputWorker.setStandardWeeklyMinutes(2400);
        inputWorker.setIndefiniteFlag(1);
        worker = healthService.saveWorker(inputWorker);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private SysUser insertUser(String username, String role) {
        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPassword("x");
        user.setRealName(username);
        user.setRole(role);
        user.setTenantId("default");
        user.setStatus(1);
        sysUserMapper.insert(user);
        return user;
    }

    private void assign(Long userId, Long groupId) {
        UserPermissionGroup assignment = new UserPermissionGroup();
        assignment.setTenantId("default");
        assignment.setUserId(userId);
        assignment.setGroupId(groupId);
        userPermissionGroupMapper.insert(assignment);
    }

    private Authentication authenticate(SysUser user) {
        Authentication authentication = new UsernamePasswordAuthenticationToken(new LoginUser(user, List.of()),
                null, List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole())));
        SecurityContextHolder.getContext().setAuthentication(authentication);
        return authentication;
    }

    private long notifications(Long recipientUserId, String dedupeFragment) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id = ? AND dedupe_key LIKE ?",
                Long.class, recipientUserId, "%" + dedupeFragment + "%");
    }

    private DoctorInterview newInterview(Long workerId) {
        DoctorInterview interview = new DoctorInterview();
        interview.setWorkerId(workerId);
        interview.setTriggerType("LONG_HOURS");
        interview.setTargetMonth(YearMonth.now().minusMonths(1).atDay(1));
        interview.setExcessMinutes(61);
        return healthService.saveInterview(interview, null);
    }

    private HealthWorker engineerWorker(String name) {
        jdbc.update("INSERT INTO t_engineer (full_name, employment_type, tenant_id) VALUES (?, '正社員', 'default')",
                name);
        Long engineerId = jdbc.queryForObject("SELECT MAX(id) FROM t_engineer", Long.class);
        HealthWorker input = new HealthWorker();
        input.setEngineerId(engineerId);
        input.setWorkplaceId(workplace.getId());
        input.setHireDate(LocalDate.of(2024, 4, 1));
        input.setWeeklyScheduledMinutes(2400);
        input.setStandardWeeklyMinutes(2400);
        input.setIndefiniteFlag(1);
        return healthService.saveWorker(input);
    }

    /** #1402・#1403: 申出の後に古い窓から保存しても申出は消えず、再申出は担当者に届く。 */
    @Test
    void 申出後の古い保存は409で再申出も担当者に届く() {
        DoctorInterview interview = newInterview(worker.getId());
        healthService.notifyInterview(interview.getId());
        // 担当者が開いたままの画面（申出前の版）。
        DoctorInterview stale = healthService.requireInterview(interview.getId());
        assertEquals("NOTIFIED", stale.getStatus());

        authenticate(workerUser);
        DoctorInterview requested = healthService.requestOwnInterview(interview.getId(), null, null);
        assertEquals(1, requested.getRequestedFlag());
        assertTrue(requested.getVersion() > stale.getVersion(), "申出で版が上がる");

        authenticate(officer);
        stale.setNotifiedPhysicianDate(LocalDate.now());
        BusinessException conflict = assertThrows(BusinessException.class,
                () -> healthService.saveInterview(stale, null));
        assertEquals(409, conflict.getCode());
        DoctorInterview kept = healthService.requireInterview(interview.getId());
        assertEquals(1, kept.getRequestedFlag(), "申出が消えない");
        assertNotNull(kept.getRequestedDate());
        assertEquals(1, notifications(officer.getId(), "health-interview-requested:" + interview.getId() + ":"));

        // 希望しないにした後の申出は新しい申出として、もう一度担当者に届く。
        DoctorInterview declined = healthService.requireInterview(interview.getId());
        declined.setRequestedFlag(0);
        declined.setRequestedDate(null);
        healthService.saveInterview(declined, null);
        authenticate(workerUser);
        healthService.requestOwnInterview(interview.getId(), null, null);
        assertEquals(2, notifications(officer.getId(), "health-interview-requested:" + interview.getId() + ":"));
    }

    /** #1412: 後からアカウントを作って紐付けた人にも届き、アカウントが無ければ済みにしない。 */
    @Test
    void 後から紐付けたアカウントへ届き無ければ断る() {
        HealthWorker late = engineerWorker("架空三郎");
        assertNull(late.getUserId());
        DoctorInterview interview = newInterview(late.getId());

        // アカウントが無い間は「お知らせ済み」にならず、担当者に理由が返る。
        BusinessException noAccount = assertThrows(BusinessException.class,
                () -> healthService.notifyInterview(interview.getId()));
        assertEquals("error.health.workerNoAccount", noAccount.getMessageKey());
        DoctorInterview notNotified = healthService.requireInterview(interview.getId());
        assertEquals("BEFORE_NOTICE", notNotified.getStatus());
        assertNull(notNotified.getNotifiedWorkerDate());

        // 後からアカウントを作って要員と紐付けると、そのアカウントへ届く。
        SysUser lateUser = insertUser("iv-late", "要員");
        jdbc.update("INSERT INTO t_engineer_account_link (tenant_id, engineer_id, sys_user_id) "
                + "VALUES ('default', ?, ?)", late.getEngineerId(), lateUser.getId());
        DoctorInterview notified = healthService.notifyInterview(interview.getId());
        assertEquals("NOTIFIED", notified.getStatus());
        assertNotNull(notified.getNotifiedWorkerDate());
        assertEquals(1, notifications(lateUser.getId(), "health-interview-notice:" + interview.getId()));
    }

    /** #1476: 番号の無い申出でも知らせ済みの対象月の記録へ付き、別の記録を増やさない。 */
    @Test
    void 番号の無い申出は知らせ済みの記録へ付く() {
        DoctorInterview interview = newInterview(worker.getId());
        healthService.notifyInterview(interview.getId());

        authenticate(workerUser);
        DoctorInterview requested = healthService.requestOwnInterview(null, "LONG_HOURS", null);
        assertEquals(interview.getId(), requested.getId(), "対象月の記録そのものへ申出が付く");
        assertEquals(1, requested.getRequestedFlag());
        assertEquals("REQUESTED", requested.getStatus());
        assertEquals(interview.getTargetMonth(), requested.getTargetMonth());
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_doctor_interview WHERE worker_id = ?",
                Long.class, worker.getId()), "月・時間の無い別の記録が増えない");
    }

    /** PR #1486 review 低2: 古い月の知らせ済み記録へ今の申出を付けず、新しい記録を作る。 */
    @Test
    void 古い月の記録しか無い申出は新しい記録になる() {
        DoctorInterview old = new DoctorInterview();
        old.setWorkerId(worker.getId());
        old.setTriggerType("LONG_HOURS");
        old.setTargetMonth(YearMonth.now().minusYears(1).atDay(1));
        old.setExcessMinutes(61);
        DoctorInterview savedOld = healthService.saveInterview(old, null);
        healthService.notifyInterview(savedOld.getId());

        authenticate(workerUser);
        DoctorInterview requested = healthService.requestOwnInterview(null, "LONG_HOURS", null);
        org.junit.jupiter.api.Assertions.assertNotEquals(savedOld.getId(), requested.getId(),
                "1年前の月の記録へ申出が付かない");
        assertEquals(1, requested.getRequestedFlag());
        DoctorInterview oldAfter = healthService.requireInterview(savedOld.getId());
        assertEquals("NOTIFIED", oldAfter.getStatus(), "古い記録は申出ありにならない");
    }

    /** PR #1486 再レビュー 低1: 対象月が NULL の記録（長時間労働・ストレスチェック）にも申出が付き2件にならない。 */
    @Test
    void 対象月の無い知らせ済み記録にも申出が付き二重にならない() {
        DoctorInterview longHours = new DoctorInterview();
        longHours.setWorkerId(worker.getId());
        longHours.setTriggerType("LONG_HOURS");
        longHours.setTargetMonth(null);
        DoctorInterview savedLong = healthService.saveInterview(longHours, null);
        healthService.notifyInterview(savedLong.getId());

        authenticate(workerUser);
        DoctorInterview firstReq = healthService.requestOwnInterview(null, "LONG_HOURS", null);
        assertEquals(savedLong.getId(), firstReq.getId());

        // 担当者が希望を戻して未確認（NOTIFIED）に戻した後、もう一度申し出ても同じ行に付く。
        authenticate(officer);
        DoctorInterview reset = healthService.requireInterview(savedLong.getId());
        reset.setRequestedFlag(0);
        reset.setRequestedDate(null);
        healthService.saveInterview(reset, null);
        jdbc.update("UPDATE t_doctor_interview SET status = 'NOTIFIED' WHERE id = ?", savedLong.getId());

        authenticate(workerUser);
        DoctorInterview secondReq = healthService.requestOwnInterview(null, "LONG_HOURS", null);
        assertEquals(savedLong.getId(), secondReq.getId());
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_doctor_interview WHERE worker_id = ? AND trigger_type = 'LONG_HOURS'",
                Long.class, worker.getId()));

        authenticate(officer);
        DoctorInterview stress = new DoctorInterview();
        stress.setWorkerId(worker.getId());
        stress.setTriggerType("STRESS_CHECK");
        stress.setTargetMonth(null);
        DoctorInterview savedStress = healthService.saveInterview(stress, null);
        jdbc.update("UPDATE t_doctor_interview SET status = 'NOTIFIED' WHERE id = ?", savedStress.getId());

        authenticate(workerUser);
        DoctorInterview stressReq = healthService.requestOwnInterview(null, "STRESS_CHECK", null);
        assertEquals(savedStress.getId(), stressReq.getId());
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_doctor_interview WHERE worker_id = ? AND trigger_type = 'STRESS_CHECK'",
                Long.class, worker.getId()));
    }

    /** #1415・#1416: 前の段が無い保存は断り、状態は送られた値ではなくサーバーが決める。 */
    @Test
    void 段の順序を守り状態はサーバーが決める() {
        DoctorInterview measureOnly = new DoctorInterview();
        measureOnly.setWorkerId(worker.getId());
        measureOnly.setMeasureText("残業を減らす");
        BusinessException measure = assertThrows(BusinessException.class,
                () -> healthService.saveInterview(measureOnly, null));
        assertEquals("error.health.interviewStageOrder", measure.getMessageKey());

        DoctorInterview opinionOnly = new DoctorInterview();
        opinionOnly.setWorkerId(worker.getId());
        opinionOnly.setOpinionDate(LocalDate.now());
        assertThrows(BusinessException.class, () -> healthService.saveInterview(opinionOnly, null));

        DoctorInterview measureWithoutOpinion = new DoctorInterview();
        measureWithoutOpinion.setWorkerId(worker.getId());
        measureWithoutOpinion.setImplementedDate(LocalDate.now().minusDays(3));
        measureWithoutOpinion.setMeasureText("残業を減らす");
        assertThrows(BusinessException.class, () -> healthService.saveInterview(measureWithoutOpinion, null));

        // 順序どおりなら保存でき、決まりに無い状態の文字は保存されない。
        DoctorInterview full = new DoctorInterview();
        full.setWorkerId(worker.getId());
        full.setImplementedDate(LocalDate.now().minusDays(3));
        full.setDoctorName("架空医師");
        full.setOpinionDate(LocalDate.now().minusDays(1));
        full.setDoctorOpinion("就業上の配慮が必要");
        full.setMeasureText("残業を減らす");
        full.setStatus("変な状態");
        DoctorInterview saved = healthService.saveInterview(full, null);
        assertEquals("MEASURED", saved.getStatus());
        assertEquals("MEASURED", healthService.requireInterview(saved.getId()).getStatus());

        DoctorInterview garbageOnly = new DoctorInterview();
        garbageOnly.setWorkerId(worker.getId());
        garbageOnly.setStatus("変な状態");
        assertEquals("BEFORE_NOTICE", healthService.saveInterview(garbageOnly, null).getStatus());
    }

    /** #1406・#1405のデータ側: 締める前の深夜労働だけの行も速報で、100時間超は mandatory。 */
    @Test
    void 締める前の深夜労働は速報で100時間超は必須になる() {
        YearMonth month = YearMonth.now().minusMonths(2);
        HealthWorker lateNight = engineerWorker("架空深夜");
        jdbc.update("INSERT INTO t_attendance_month (engineer_id, work_month, worked_minutes, "
                        + "late_night_minutes, status) VALUES (?, ?, 2400, 2400, 'DRAFT')",
                lateNight.getEngineerId(), month.atDay(1));
        HealthWorker over100 = engineerWorker("架空長時間");
        // 対象月の日数によらず100時間を超える労働時間。
        int worked = (month.lengthOfMonth() * 2400 / 7) + 6000 + 600;
        jdbc.update("INSERT INTO t_attendance_month (engineer_id, work_month, worked_minutes, "
                        + "late_night_minutes, status) VALUES (?, ?, ?, 0, 'CLOSED')",
                over100.getEngineerId(), month.atDay(1), worked);

        var candidates = healthService.interviewCandidates(month);
        var lateNightCandidate = candidates.stream()
                .filter(c -> c.workerId().equals(lateNight.getId())).findFirst().orElseThrow();
        assertTrue(lateNightCandidate.lateNightHint());
        assertTrue(lateNightCandidate.provisional(), "締める前は深夜労働だけの行も速報");
        var over100Candidate = candidates.stream()
                .filter(c -> c.workerId().equals(over100.getId())).findFirst().orElseThrow();
        assertTrue(over100Candidate.mandatory(), "100時間超は申出が無くても実施");
        assertFalse(over100Candidate.provisional());
    }

    /** #1401: 未指名の管理者は監査ログ（一覧・CSV・URI検索）で健康の行を見られない。 */
    @Test
    void 未指名の管理者は監査ログで健康の行を見られない() {
        insertAudit("iv-worker", "POST", "/api/profile/health/interviews/request", "ses-manager", null);
        insertAudit("iv-worker", "SECURITY", "/api/health", "HEALTH_INTERVIEW_REQUESTED", "DOCTOR_INTERVIEW");
        insertAudit("iv-officer", "PUT", "/api/doctor-interviews/1", "ses-manager", null);
        insertAudit("iv-officer", "POST", "/api/stress-checks/1/invite", "ses-manager", null);
        insertAudit("someone", "POST", "/api/engineers", "ses-manager", null);

        SysUser admin = insertUser("iv-admin", "管理者");
        assign(admin.getId(), 1L);
        authenticate(admin);

        var page = auditLogService.page(1, 50, AuditLogSearchCriteria.of(null, null));
        assertTrue(page.getRecords().stream().anyMatch(r -> "/api/engineers".equals(r.getUri())),
                "通常の行は見える");
        assertTrue(page.getRecords().stream().noneMatch(r -> r.getUri() != null
                        && (r.getUri().contains("health") || r.getUri().contains("doctor-interviews")
                        || r.getUri().contains("stress-checks"))),
                "健康の行は出ない");
        assertTrue(page.getRecords().stream().noneMatch(r -> "DOCTOR_INTERVIEW".equals(r.getReferenceType())));

        // URI・対象種別で狙って検索しても出ない。CSVも同じ。
        assertEquals(0, auditLogService.pageByUri(1, 50, "/api/profile/health/interviews/request").getTotal());
        var byReference = auditLogService.page(1, 50, new AuditLogSearchCriteria(
                null, null, null, null, null, "DOCTOR_INTERVIEW", null, null));
        assertEquals(0, byReference.getTotal());
        var exported = auditLogService.exportAfter(null, 1000, AuditLogSearchCriteria.of(null, null));
        assertTrue(exported.stream().noneMatch(r -> r.getUri() != null && r.getUri().contains("health")));

        // 指名された担当者（管理者でもある人）は面接指導の行を見られるが、
        // ストレスチェック担当でなければその行は見られない。
        assign(admin.getId(), 7L);
        var officerPage = auditLogService.page(1, 50, AuditLogSearchCriteria.of(null, null));
        assertTrue(officerPage.getRecords().stream()
                .anyMatch(r -> "/api/profile/health/interviews/request".equals(r.getUri())));
        assertTrue(officerPage.getRecords().stream()
                .noneMatch(r -> r.getUri() != null && r.getUri().contains("stress-checks")));
    }

    /** #1384同型: 面接指導の医師名・所属・就業区分も列長超過は欄名つき400、上限ちょうどは保存できる。 */
    @Test
    void 長すぎる面接指導入力は欄名つき400で_上限ちょうどは保存できる() {
        DoctorInterview longDoctor = interviewInput();
        longDoctor.setDoctorName("あ".repeat(201));
        BusinessException e1 = assertThrows(BusinessException.class,
                () -> healthService.saveInterview(longDoctor, null));
        assertEquals(400, e1.getCode());
        assertEquals("error.health.doctorNameTooLong", e1.getMessageKey());

        DoctorInterview longAffiliation = interviewInput();
        longAffiliation.setDoctorAffiliation("あ".repeat(301));
        BusinessException e2 = assertThrows(BusinessException.class,
                () -> healthService.saveInterview(longAffiliation, null));
        assertEquals(400, e2.getCode());
        assertEquals("error.health.doctorAffiliationTooLong", e2.getMessageKey());

        DoctorInterview longCategory = interviewInput();
        longCategory.setWorkCategory("あ".repeat(31));
        BusinessException e3 = assertThrows(BusinessException.class,
                () -> healthService.saveInterview(longCategory, null));
        assertEquals(400, e3.getCode());
        assertEquals("error.health.workCategoryTooLong", e3.getMessageKey());

        DoctorInterview exact = interviewInput();
        exact.setDoctorName("あ".repeat(200));
        exact.setDoctorAffiliation("あ".repeat(300));
        exact.setWorkCategory("あ".repeat(30));
        DoctorInterview saved = healthService.saveInterview(exact, null);
        assertNotNull(saved.getId());
        assertEquals(300, saved.getDoctorAffiliation().length());
    }

    private DoctorInterview interviewInput() {
        DoctorInterview interview = new DoctorInterview();
        interview.setWorkerId(worker.getId());
        interview.setTriggerType("LONG_HOURS");
        interview.setTargetMonth(YearMonth.now().minusMonths(2).atDay(1));
        return interview;
    }

    /**
     * 中2: アカウントの無い人の面接指導は、画面の「対象として本人へ知らせる」
     * （notifyWorker: true）でも記録が BEFORE_NOTICE で残り、届いていないことが
     * 応答で分かる。アカウントを紐付けた後は同じ記録へ知らせられる。
     */
    @Test
    void アカウントが無くても面接指導の記録は残る() {
        YearMonth month = YearMonth.now().minusMonths(1);
        HealthWorker noAccount = engineerWorker("架空無口座");
        assertNull(noAccount.getUserId());
        int worked = (month.lengthOfMonth() * 2400 / 7) + 6000 + 600;
        jdbc.update("INSERT INTO t_attendance_month (engineer_id, work_month, worked_minutes, "
                        + "late_night_minutes, status) VALUES (?, ?, ?, 0, 'CLOSED')",
                noAccount.getEngineerId(), month.atDay(1), worked);

        DoctorInterview created = healthService.createInterview(noAccount.getId(), month, true);
        assertNotNull(created.getId());
        assertEquals("BEFORE_NOTICE", created.getStatus(), "お知らせ済みにならない");
        assertNull(created.getNotifiedWorkerDate(), "届いていないことが応答で分かる");
        // 記録が実際に残っている（取り消されていない）。
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_doctor_interview WHERE worker_id = ?",
                Long.class, noAccount.getId()));
        assertTrue(healthService.interviews(null).stream()
                .anyMatch(v -> created.getId().equals(v.interview().getId())
                        && "BEFORE_NOTICE".equals(v.interview().getStatus())));

        // もう一度押しても二重に作らず、同じ記録が BEFORE_NOTICE のまま返る。
        DoctorInterview again = healthService.createInterview(noAccount.getId(), month, true);
        assertEquals(created.getId(), again.getId());
        assertEquals("BEFORE_NOTICE", again.getStatus());
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_doctor_interview WHERE worker_id = ?",
                Long.class, noAccount.getId()));

        // アカウントを作って紐付けた後は、同じ記録へ知らせられる。
        SysUser lateUser = insertUser("iv-noaccount", "要員");
        jdbc.update("INSERT INTO t_engineer_account_link (tenant_id, engineer_id, sys_user_id) "
                + "VALUES ('default', ?, ?)", noAccount.getEngineerId(), lateUser.getId());
        DoctorInterview notified = healthService.createInterview(noAccount.getId(), month, true);
        assertEquals(created.getId(), notified.getId());
        assertEquals("NOTIFIED", notified.getStatus());
        assertNotNull(notified.getNotifiedWorkerDate());
        assertEquals(1, notifications(lateUser.getId(),
                "health-interview-notice:" + created.getId()));
    }

    /**
     * 低3: health-check.view だけを持つ人は健診画面の監査行を見られ、
     * 対象者・面接指導・ストレスチェックの行は見られない。
     * health-worker.view だけの人は逆に /health は見られても
     * /health/checkups は見られない（見え過ぎない）。
     */
    @Test
    void 健診担当だけの人は健診画面の監査行だけ見られる() {
        insertAudit("iv-officer", "GET", "/health/checkups", "ses-manager", null);
        insertAudit("iv-officer", "GET", "/api/health-checks/123", "ses-manager", null);
        insertAudit("iv-officer", "GET", "/health", "ses-manager", null);
        insertAudit("iv-officer", "GET", "/api/health-workers/123", "ses-manager", null);
        insertAudit("iv-officer", "GET", "/health/doctor-interviews", "ses-manager", null);
        insertAudit("iv-officer", "GET", "/health/stress-checks", "ses-manager", null);
        insertAudit("iv-officer", "GET", "/health/unknown-screen", "ses-manager", null);
        // 未知の対象種別を持つ健康の行も、分類が分からないものとして出さない。
        insertAudit("iv-officer", "SECURITY", "/health/unknown-ref-screen",
                "HEALTH_FUTURE_KIND", "UNKNOWN_KIND");
        // 対象種別で分類できる行（健診の廃棄）は、その分類の担当だけが見られる。
        insertAudit("iv-officer", "SECURITY", "/api/health/disposal-checkup",
                "HEALTH_RECORD_DISPOSED", "CHECKUP");
        insertAudit("someone", "POST", "/api/engineers", "ses-manager", null);

        SysUser checkOnly = insertUser("iv-check-only", "HR");
        assignOnlyAction(checkOnly.getId(), 101L, "health-check.view");
        authenticate(checkOnly);
        List<String> checkUris = auditLogService.page(1, 50, AuditLogSearchCriteria.of(null, null))
                .getRecords().stream().map(r -> r.getUri()).toList();
        assertTrue(checkUris.contains("/health/checkups"), "担当画面の行が見える");
        assertTrue(checkUris.contains("/api/health-checks/123"));
        assertTrue(checkUris.contains("/api/engineers"), "通常の行は見える");
        assertFalse(checkUris.contains("/health"), "対象者画面の行は見えない");
        assertFalse(checkUris.contains("/api/health-workers/123"));
        assertFalse(checkUris.contains("/health/doctor-interviews"));
        assertFalse(checkUris.contains("/health/stress-checks"));
        assertFalse(checkUris.contains("/health/unknown-screen"),
                "分類の分からない健康配下の行は出さない");
        assertFalse(checkUris.contains("/health/unknown-ref-screen"),
                "未知の対象種別を持つ健康の行も出さない");
        assertTrue(checkUris.contains("/api/health/disposal-checkup"),
                "対象種別で健診と分かる廃棄の行は健診担当に見える");

        SysUser workerOnly = insertUser("iv-worker-only", "HR");
        assignOnlyAction(workerOnly.getId(), 102L, "health-worker.view");
        authenticate(workerOnly);
        List<String> workerUris = auditLogService.page(1, 50, AuditLogSearchCriteria.of(null, null))
                .getRecords().stream().map(r -> r.getUri()).toList();
        assertTrue(workerUris.contains("/health"), "対象者画面の行が見える");
        assertTrue(workerUris.contains("/api/health-workers/123"));
        assertFalse(workerUris.contains("/health/checkups"),
                "/health の前方一致で健診画面まで見え過ぎない");
        assertFalse(workerUris.contains("/api/health-checks/123"));
        assertFalse(workerUris.contains("/health/doctor-interviews"));
        assertFalse(workerUris.contains("/health/stress-checks"));
        assertFalse(workerUris.contains("/health/unknown-screen"));
        assertFalse(workerUris.contains("/health/unknown-ref-screen"));
        assertFalse(workerUris.contains("/api/health/disposal-checkup"),
                "健診の廃棄の行は対象者担当には見えない");
    }

    /** 指定した action だけを持つ group を作って割り当てる。 */
    private void assignOnlyAction(Long userId, Long groupId, String actionKey) {
        jdbc.update("INSERT INTO m_permission_group (id, tenant_id, group_key, group_name, "
                        + "enabled, deleted_flag) VALUES (?, 'default', ?, ?, 1, 0)",
                groupId, "test-only-" + groupId, "test-only-" + groupId);
        jdbc.update("INSERT INTO t_permission_group_action (tenant_id, group_id, action_key, "
                        + "deny_flag, deleted_flag) VALUES ('default', ?, ?, 0, 0)",
                groupId, actionKey);
        assign(userId, groupId);
    }

    private void insertAudit(String username, String method, String uri, String code, String referenceType) {
        jdbc.update("INSERT INTO t_audit_log (username, method, uri, status, application_code, "
                        + "success_flag, reference_type) VALUES (?, ?, ?, 200, ?, TRUE, ?)",
                username, method, uri, code, referenceType);
    }
}
