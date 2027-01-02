package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.DoctorInterview;
import com.ses.entity.HealthCheckup;
import com.ses.entity.HealthPolicy;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborConditionTemplate;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.StressCheckGroupAnalysis;
import com.ses.entity.StressCheckRound;
import com.ses.entity.SysUser;
import com.ses.entity.UserPermissionGroup;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.service.labor.LaborConditionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * #1437: 健康管理・労働条件ひな型の保存で、列の長さを超える文字や知らない健診種類を
 * DBのDataIntegrityViolation（500）でなく項目名つき400で断ること。
 * 項目名の引数は内部のfield名でなく画面ラベルのmessage keyであること。架空の名前だけを使う。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class HealthInvalidInputIssue1437H2Test {

    @Autowired
    private HealthServiceImpl healthService;
    @Autowired
    private LaborConditionService laborConditionService;
    @Autowired
    private UserPermissionGroupMapper userPermissionGroupMapper;
    @Autowired
    private SysUserMapper sysUserMapper;

    private int sequence;

    @BeforeEach
    void setUp() {
        SysUser officer = insertUser("issue1437-officer", "HR");
        for (Long groupId : List.of(7L, 8L)) {
            UserPermissionGroup assignment = new UserPermissionGroup();
            assignment.setTenantId("default");
            assignment.setUserId(officer.getId());
            assignment.setGroupId(groupId);
            userPermissionGroupMapper.insert(assignment);
        }
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new LoginUser(officer, List.of()), null,
                        List.of(new SimpleGrantedAuthority("ROLE_HR"))));
        HealthPolicy policy = new HealthPolicy();
        policy.setVersionLabel("v1");
        policy.setDecidedOn(LocalDate.now().minusDays(30));
        policy.setNotifiedOn(LocalDate.now().minusDays(20));
        healthService.savePolicy(policy, null);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private SysUser insertUser(String username, String role) {
        SysUser user = new SysUser();
        user.setUsername(username + "-" + (++sequence));
        user.setPassword("x");
        user.setRealName(username);
        user.setRole(role);
        user.setTenantId("default");
        user.setStatus(1);
        sysUserMapper.insert(user);
        return user;
    }

    private LaborWorkplace workplace() {
        LaborWorkplace input = new LaborWorkplace();
        input.setName("架空事業場" + (++sequence));
        input.setConfirmedHeadcount(60);
        return healthService.saveWorkplace(input);
    }

    private HealthWorker worker(LaborWorkplace workplace) {
        HealthWorker worker = new HealthWorker();
        worker.setUserId(insertUser("issue1437-worker", "営業").getId());
        worker.setWorkplaceId(workplace.getId());
        worker.setBirthDate(LocalDate.of(1990, 4, 1));
        worker.setHireDate(LocalDate.of(2024, 4, 1));
        worker.setWeeklyScheduledMinutes(2400);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        return healthService.saveWorker(worker);
    }

    private static void assertTooLong(Runnable action, String field, int max) {
        BusinessException e = assertThrows(BusinessException.class, action::run, field);
        assertEquals(400, e.getCode(), field);
        assertEquals("error.validation.fieldTooLong", e.getMessageKey(), field);
        assertEquals(field, e.getArgs()[0], field);
        assertEquals(max, e.getArgs()[1], field);
    }

    @Test
    void 事業場の長い文字は項目名つき400で断る() {
        LaborWorkplace longName = new LaborWorkplace();
        longName.setName("あ".repeat(201));
        assertTooLong(() -> healthService.saveWorkplace(longName), "health.field.name", 200);

        LaborWorkplace longAddress = new LaborWorkplace();
        longAddress.setName("架空事業場");
        longAddress.setAddress("あ".repeat(501));
        assertTooLong(() -> healthService.saveWorkplace(longAddress), "health.field.address", 500);

        LaborWorkplace longStatus = new LaborWorkplace();
        longStatus.setName("架空事業場");
        longStatus.setStatus("あ".repeat(5000));
        assertTooLong(() -> healthService.saveWorkplace(longStatus), "health.field.status", 20);

        // 上限ちょうどは保存できる
        LaborWorkplace exact = new LaborWorkplace();
        exact.setName("あ".repeat(200));
        exact.setAddress("あ".repeat(500));
        healthService.saveWorkplace(exact);
    }

    @Test
    void 健診の長い文字は項目名つき400で断る() {
        LaborWorkplace workplace = workplace();
        HealthWorker worker = worker(workplace);

        HealthCheckup longType = checkup(worker, workplace);
        longType.setCheckupType("あ".repeat(5000));
        assertTooLong(() -> healthService.saveCheckup(longType, null, null), "health.field.checkupType", 30);

        HealthCheckup longStatus = checkup(worker, workplace);
        longStatus.setStatus("あ".repeat(5000));
        assertTooLong(() -> healthService.saveCheckup(longStatus, null, null), "health.field.status", 30);

        HealthCheckup longRestriction = checkup(worker, workplace);
        longRestriction.setRestrictionNote("あ".repeat(501));
        assertTooLong(() -> healthService.saveCheckup(longRestriction, null, null), "health.field.restrictionNote", 500);

        HealthCheckup longOpinion = checkup(worker, workplace);
        longOpinion.setDoctorOpinion("あ".repeat(10001));
        assertTooLong(() -> healthService.saveCheckup(longOpinion, null, null), "health.field.doctorOpinion", 10000);
    }

    /** #1870: 健診の登録・更新も、予定の作成と同じ種類と年度だけを受け付ける。 */
    @Test
    void 健診の知らない種類と範囲外の年度は400で断る() {
        LaborWorkplace workplace = workplace();
        HealthWorker worker = worker(workplace);
        HealthCheckup saved = healthService.saveCheckup(checkup(worker, workplace), null, null);

        for (Long id : java.util.Arrays.asList(null, saved.getId())) {
            HealthCheckup type = checkup(worker, workplace);
            type.setId(id);
            type.setCheckupType("XXX");
            assertInvalid(type, "checkupType");
            for (int year : new int[] {-1, 1899, 2201}) {
                HealthCheckup fiscalYear = checkup(worker, workplace);
                fiscalYear.setId(id);
                fiscalYear.setFiscalYear(year);
                assertInvalid(fiscalYear, "fiscalYear");
            }
        }
        HealthCheckup missing = checkup(worker, workplace);
        missing.setFiscalYear(null);
        assertEquals("error.health.checkupInvalid", assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(missing, null, null)).getMessageKey());
    }

    private void assertInvalid(HealthCheckup input, String field) {
        BusinessException e = assertThrows(BusinessException.class, () -> healthService.saveCheckup(input, null, null));
        assertEquals(400, e.getCode(), field);
        assertEquals("error.validation.fieldInvalid", e.getMessageKey(), field);
        assertEquals(field, e.getArgs()[0]);
    }

    private HealthCheckup checkup(HealthWorker worker, LaborWorkplace workplace) {
        HealthCheckup checkup = new HealthCheckup();
        checkup.setWorkerId(worker.getId());
        checkup.setWorkplaceId(workplace.getId());
        checkup.setCheckupType("PERIODIC");
        checkup.setFiscalYear(2026);
        checkup.setStatus("UNBOOKED");
        return checkup;
    }

    @Test
    void 健診計画は長い種類と大きい年度を400で断る() {
        BusinessException e1 = assertThrows(BusinessException.class,
                () -> healthService.createCheckupPlan(null, 2026, "あ".repeat(5000)));
        assertEquals(400, e1.getCode());
        assertEquals("error.validation.fieldInvalid", e1.getMessageKey());
        assertEquals("checkupType", e1.getArgs()[0]);

        BusinessException e2 = assertThrows(BusinessException.class,
                () -> healthService.createCheckupPlan(null, 999999999, "PERIODIC"));
        assertEquals(400, e2.getCode());
        assertEquals("fiscalYear", e2.getArgs()[0]);
    }

    @Test
    void 制限共有の長い文は400で断る() {
        LaborWorkplace workplace = workplace();
        HealthWorker worker = worker(workplace);
        HealthCheckup saved = healthService.saveCheckup(checkup(worker, workplace), null, null);
        SysUser manager = insertUser("issue1437-manager", "マネージャー");

        assertTooLong(() -> healthService.shareRestriction(saved.getId(), manager.getId(),
                "あ".repeat(501)), "health.field.restrictionNote", 500);
        // 上限ちょうどは共有できる
        healthService.shareRestriction(saved.getId(), manager.getId(), "あ".repeat(500));
    }

    @Test
    void 面接指導の長い文字は項目名つき400で断る() {
        LaborWorkplace workplace = workplace();
        HealthWorker worker = worker(workplace);

        DoctorInterview longTrigger = new DoctorInterview();
        longTrigger.setWorkerId(worker.getId());
        longTrigger.setTriggerType("あ".repeat(5000));
        assertTooLong(() -> healthService.saveInterview(longTrigger, null), "health.field.triggerType", 30);

        DoctorInterview longOpinion = new DoctorInterview();
        longOpinion.setWorkerId(worker.getId());
        longOpinion.setDoctorOpinion("あ".repeat(10001));
        assertTooLong(() -> healthService.saveInterview(longOpinion, null), "health.field.doctorOpinion", 10000);
    }

    @Test
    void ストレスチェックと集団分析の長い文字は項目名つき400で断る() {
        LaborWorkplace workplace = workplace();

        StressCheckRound longVendor = new StressCheckRound();
        longVendor.setWorkplaceId(workplace.getId());
        longVendor.setFiscalYear(2026);
        longVendor.setVendorName("あ".repeat(5000));
        assertTooLong(() -> healthService.saveStressRound(longVendor, null), "health.field.vendor", 300);

        StressCheckRound longStatus = new StressCheckRound();
        longStatus.setWorkplaceId(workplace.getId());
        longStatus.setFiscalYear(2026);
        longStatus.setStatus("あ".repeat(5000));
        assertTooLong(() -> healthService.saveStressRound(longStatus, null), "health.field.status", 20);

        StressCheckRound bigYear = new StressCheckRound();
        bigYear.setWorkplaceId(workplace.getId());
        bigYear.setFiscalYear(999999999);
        BusinessException e = assertThrows(BusinessException.class,
                () -> healthService.saveStressRound(bigYear, null));
        assertEquals(400, e.getCode());
        assertEquals("fiscalYear", e.getArgs()[0]);

        StressCheckGroupAnalysis longGroup = new StressCheckGroupAnalysis();
        longGroup.setRoundId(1L);
        longGroup.setGroupName("あ".repeat(5000));
        longGroup.setTakenCount(20);
        assertTooLong(() -> healthService.saveGroupAnalysis(longGroup, null), "health.field.groupName", 300);

        StressCheckGroupAnalysis longNote = new StressCheckGroupAnalysis();
        longNote.setRoundId(1L);
        longNote.setGroupName("架空集団");
        longNote.setTakenCount(20);
        longNote.setImprovementNote("あ".repeat(10001));
        assertTooLong(() -> healthService.saveGroupAnalysis(longNote, null), "health.field.improvementNote", 10000);
    }

    @Test
    void 労働条件ひな型の長い文字は項目名つき400で断る() {
        LaborConditionTemplate longName = new LaborConditionTemplate();
        longName.setName("あ".repeat(5000));
        assertTooLong(() -> laborConditionService.saveTemplate(longName), "laborTemplate.name", 200);

        LaborConditionTemplate longMethod = new LaborConditionTemplate();
        longMethod.setName("架空ひな型");
        longMethod.setWagePaymentMethod("あ".repeat(501));
        assertTooLong(() -> laborConditionService.saveTemplate(longMethod), "laborCondition.wagePaymentMethod", 500);

        LaborConditionTemplate longDetail = new LaborConditionTemplate();
        longDetail.setName("架空ひな型");
        longDetail.setHolidaysDetail("あ".repeat(10001));
        assertTooLong(() -> laborConditionService.saveTemplate(longDetail), "laborCondition.holidaysDetail", 10000);

        // 上限ちょうどは保存できる
        LaborConditionTemplate exact = new LaborConditionTemplate();
        exact.setName("あ".repeat(200));
        exact.setWageClosingDay("あ".repeat(50));
        laborConditionService.saveTemplate(exact);
    }

    /** #1437再試験: 対象者の氏名201文字（画面の編集でも起きた）が500でなく400になること。 */
    @Test
    void 対象者の長い氏名と上書き理由は項目名つき400で断る() {
        LaborWorkplace workplace = workplace();
        HealthWorker saved = worker(workplace);

        HealthWorker longName = worker(workplace);
        longName.setId(saved.getId());
        longName.setUserId(saved.getUserId());
        longName.setDisplayName("あ".repeat(201));
        assertTooLong(() -> healthService.saveWorker(longName), "health.field.workerName", 200);

        HealthWorker longReason = worker(workplace);
        longReason.setId(saved.getId());
        longReason.setUserId(saved.getUserId());
        longReason.setOverrideCheckup("ELIGIBLE");
        longReason.setOverrideReason("あ".repeat(1001));
        assertTooLong(() -> healthService.saveWorker(longReason), "health.override.reason", 1000);

        HealthWorker longOverride = worker(workplace);
        longOverride.setId(saved.getId());
        longOverride.setUserId(saved.getUserId());
        longOverride.setOverrideStress("あ".repeat(21));
        longOverride.setOverrideReason("架空の理由");
        assertTooLong(() -> healthService.saveWorker(longOverride), "health.override.Stress", 20);

        // 上限ちょうど（200文字）は保存できる
        HealthWorker exact = worker(workplace);
        exact.setId(saved.getId());
        exact.setUserId(saved.getUserId());
        exact.setDisplayName("あ".repeat(200));
        healthService.saveWorker(exact);
    }
}
