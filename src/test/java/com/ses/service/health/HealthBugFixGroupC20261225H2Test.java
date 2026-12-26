package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.HealthCheckup;
import com.ses.entity.HealthCheckupItemResult;
import com.ses.entity.HealthPolicy;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.StressCheckRound;
import com.ses.entity.SysUser;
import com.ses.entity.UserPermissionGroup;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 結合テストR6 健康健診/報告/圧力7件（#1381・#1382・#1384・#1390・#1417〜#1419）の回帰。
 * 架空の名前・日付だけを使う。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class HealthBugFixGroupC20261225H2Test {

    @Autowired
    private HealthServiceImpl healthService;
    @Autowired
    private UserPermissionGroupMapper userPermissionGroupMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbc;

    private int sequence;

    @BeforeEach
    void setUp() {
        SysUser officer = insertUser("groupc-officer", "HR");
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

    private LaborWorkplace workplace(Integer headcount) {
        LaborWorkplace input = new LaborWorkplace();
        input.setName("架空事業場" + (++sequence));
        input.setConfirmedHeadcount(headcount);
        return healthService.saveWorkplace(input);
    }

    private HealthWorker worker(LaborWorkplace workplace) {
        HealthWorker worker = new HealthWorker();
        worker.setUserId(insertUser("groupc-worker", "営業").getId());
        worker.setWorkplaceId(workplace.getId());
        worker.setBirthDate(LocalDate.of(1990, 4, 1));
        worker.setHireDate(LocalDate.of(2024, 4, 1));
        worker.setWeeklyScheduledMinutes(2400);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        return healthService.saveWorker(worker);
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

    private StressCheckRound round(LaborWorkplace workplace, int fiscalYear) {
        StressCheckRound round = new StressCheckRound();
        round.setWorkplaceId(workplace.getId());
        round.setFiscalYear(fiscalYear);
        round.setPolicyNotifiedDate(LocalDate.of(2026, 4, 1));
        round.setOpinionHeardDate(LocalDate.of(2026, 4, 5));
        round.setOpinionMethod("衛生委員会");
        round.setRuleNotifiedDate(LocalDate.of(2026, 4, 10));
        round.setVendorName("委託先");
        round.setImplementerName("実施者");
        round.setImplementerQualification("医師");
        return round;
    }

    @Test
    void 報告数字に様式番号と年度と基準日が出て_人数未入力は判定できない() {
        LaborWorkplace unknown = workplace(null);
        var unknownReport = healthService.checkupReport(unknown.getId(), 2026);
        // #1381: 様式第6号・対象年度・基準日（集計した日）。
        assertEquals(6, unknownReport.formNumber());
        assertEquals(2026, unknownReport.fiscalYear());
        assertNotNull(unknownReport.asOfDate());
        assertFalse(unknownReport.asOfDate().isBefore(LocalDate.now().minusDays(1)));
        assertFalse(unknownReport.asOfDate().isAfter(LocalDate.now().plusDays(1)));
        // #1382: 未入力は「要らない」ではなく判定できない（null）。
        assertNull(unknownReport.reportRequired());

        LaborWorkplace small = workplace(49);
        assertEquals(Boolean.FALSE, healthService.checkupReport(small.getId(), 2026).reportRequired());
        LaborWorkplace large = workplace(50);
        assertEquals(Boolean.TRUE, healthService.checkupReport(large.getId(), 2026).reportRequired());
    }

    @Test
    void ストレス報告も人数未入力は判定できず_49人は不要_50人は要る() {
        // #1382同型: 未入力を「報告不要」と言い切らない（null）。
        StressCheckRound unknown = healthService.saveStressRound(round(workplace(null), 2026), null);
        assertNull(healthService.stressReport(unknown.getId()).reportRequired());

        StressCheckRound small = healthService.saveStressRound(round(workplace(49), 2026), null);
        assertEquals(Boolean.FALSE, healthService.stressReport(small.getId()).reportRequired());

        StressCheckRound large = healthService.saveStressRound(round(workplace(50), 2026), null);
        assertEquals(Boolean.TRUE, healthService.stressReport(large.getId()).reportRequired());
    }

    @Test
    void 長すぎる健診入力は欄名つき400で_上限ちょうどは保存できる() {
        LaborWorkplace workplace = workplace(60);
        HealthWorker worker = worker(workplace);

        HealthCheckup longCategory = checkup(worker, workplace);
        longCategory.setWorkCategory("あ".repeat(31));
        BusinessException e1 = assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(longCategory, null, null));
        assertEquals(400, e1.getCode());
        assertEquals("error.health.workCategoryTooLong", e1.getMessageKey());

        HealthCheckup longInstitution = checkup(worker, workplace);
        longInstitution.setInstitutionName("あ".repeat(301));
        assertEquals("error.health.institutionTooLong", assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(longInstitution, null, null)).getMessageKey());

        HealthCheckup longDoctor = checkup(worker, workplace);
        longDoctor.setDoctorName("あ".repeat(201));
        assertEquals("error.health.doctorNameTooLong", assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(longDoctor, null, null)).getMessageKey());

        HealthCheckup longExcluded = checkup(worker, workplace);
        longExcluded.setStatus("EXCLUDED");
        longExcluded.setExcludedReason("あ".repeat(1001));
        assertEquals("error.health.excludedReasonTooLong", assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(longExcluded, null, null)).getMessageKey());

        // 項目の省略理由（入力済み項目だけが対象）。
        jdbc.update("INSERT INTO m_health_checkup_item "
                        + "(tenant_id, item_code, item_name, omittable_flag, sort_order) "
                        + "SELECT 'default', 'BODY', '身体検査', 1, 30 WHERE NOT EXISTS "
                        + "(SELECT 1 FROM m_health_checkup_item WHERE tenant_id = 'default' "
                        + "AND item_code = 'BODY')");
        HealthCheckup withItem = checkup(worker, workplace);
        HealthCheckupItemResult item = new HealthCheckupItemResult();
        item.setItemCode("BODY");
        item.setResultStatus("DONE");
        item.setOmitReason("あ".repeat(1001));
        assertEquals("error.health.omitReasonTooLong", assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(withItem, List.of(item), null)).getMessageKey());

        // 上限ちょうど（就業区分30文字）は保存できる。自由文のまま。
        HealthCheckup exact = checkup(worker, workplace);
        exact.setWorkCategory("あ".repeat(30));
        exact.setInstitutionName("あ".repeat(300));
        exact.setDoctorName("あ".repeat(200));
        HealthCheckup saved = healthService.saveCheckup(exact, null, null);
        assertEquals(30, saved.getWorkCategory().length());
    }

    @Test
    void 同じ事業場年度のストレス回は409で断り_更新の衝突も409() {
        LaborWorkplace workplace = workplace(60);
        StressCheckRound saved = healthService.saveStressRound(round(workplace, 2026), null);
        assertNotNull(saved.getId());

        BusinessException duplicate = assertThrows(BusinessException.class,
                () -> healthService.saveStressRound(round(workplace, 2026), null));
        assertEquals(409, duplicate.getCode());
        assertEquals("error.health.stressRoundDuplicate", duplicate.getMessageKey());

        // 別年度は作れる。その回を既存の年度へ変えようとすると409。
        StressCheckRound other = healthService.saveStressRound(round(workplace, 2027), null);
        other.setFiscalYear(2026);
        BusinessException updateDuplicate = assertThrows(BusinessException.class,
                () -> healthService.saveStressRound(other, null));
        assertEquals(409, updateDuplicate.getCode());

        // 自分自身の更新は重複にならない。
        saved.setVendorName("別の委託先");
        assertEquals("別の委託先", healthService.saveStressRound(saved, null).getVendorName());
    }

    @Test
    void 再案内は1回目から届き_上限で飛ばした人数が返る() {
        LaborWorkplace workplace = workplace(60);
        HealthWorker worker = worker(workplace);
        StressCheckRound saved = healthService.saveStressRound(round(workplace, 2026), null);
        saved.setStatus("IN_PROGRESS");
        healthService.saveStressRound(saved, null);
        assertEquals(1, healthService.confirmStressTargets(saved.getId()));
        assertEquals(0, healthService.confirmStressTargets(saved.getId()));

        Long userId = worker.getUserId();
        var invited = healthService.inviteStressTargets(saved.getId(), false);
        assertEquals(1, invited.sent());
        assertEquals(0, invited.skippedAtLimit());
        assertEquals(1, notificationCount(userId));

        // #1418: 1回目の再案内が重複として捨てられない。
        var remind1 = healthService.inviteStressTargets(saved.getId(), true);
        assertEquals(1, remind1.sent());
        assertEquals(2, notificationCount(userId));

        var remind2 = healthService.inviteStressTargets(saved.getId(), true);
        assertEquals(1, remind2.sent());
        assertEquals(3, notificationCount(userId));

        // #1419: 上限（初期値2回）で飛ばした人数と上限が返る。通知は増えない。
        var remind3 = healthService.inviteStressTargets(saved.getId(), true);
        assertEquals(0, remind3.sent());
        assertEquals(1, remind3.skippedAtLimit());
        assertEquals(2, remind3.reminderLimit());
        assertEquals(3, notificationCount(userId));
        assertEquals(2, jdbc.queryForObject(
                "SELECT reminder_count FROM t_stress_check_target WHERE round_id = ?",
                Integer.class, saved.getId()));
    }

    /** #1412: 対象者に利用者が無くても紐付け先へ届き、アカウントが無ければ案内済みにしない。 */
    @Test
    void ストレス案内は紐付け先へ届き無ければ数えない() {
        LaborWorkplace workplace = workplace(60);
        // 対象者に利用者を入れず、要員とアカウントだけをつなぐ人。
        jdbc.update("INSERT INTO t_engineer (full_name, employment_type, tenant_id) "
                + "VALUES ('架空四郎', '正社員', 'default')");
        Long engineerId = jdbc.queryForObject("SELECT MAX(id) FROM t_engineer", Long.class);
        SysUser linkedUser = insertUser("groupc-linked", "要員");
        jdbc.update("INSERT INTO t_engineer_account_link (tenant_id, engineer_id, sys_user_id) "
                + "VALUES ('default', ?, ?)", engineerId, linkedUser.getId());
        HealthWorker linked = new HealthWorker();
        linked.setEngineerId(engineerId);
        linked.setWorkplaceId(workplace.getId());
        linked.setBirthDate(LocalDate.of(1990, 4, 1));
        linked.setHireDate(LocalDate.of(2024, 4, 1));
        linked.setWeeklyScheduledMinutes(2400);
        linked.setStandardWeeklyMinutes(2400);
        linked.setIndefiniteFlag(1);
        healthService.saveWorker(linked);
        // アカウントが全く無い人（要員だけ居て紐付けが無い）。
        jdbc.update("INSERT INTO t_engineer (full_name, employment_type, tenant_id) "
                + "VALUES ('架空五郎', '正社員', 'default')");
        Long noAccountEngineerId = jdbc.queryForObject(
                "SELECT MAX(id) FROM t_engineer", Long.class);
        HealthWorker noAccount = new HealthWorker();
        noAccount.setEngineerId(noAccountEngineerId);
        noAccount.setWorkplaceId(workplace.getId());
        noAccount.setBirthDate(LocalDate.of(1991, 4, 1));
        noAccount.setHireDate(LocalDate.of(2024, 4, 1));
        noAccount.setWeeklyScheduledMinutes(2400);
        noAccount.setStandardWeeklyMinutes(2400);
        noAccount.setIndefiniteFlag(1);
        noAccount.setDisplayName("架空五郎");
        healthService.saveWorker(noAccount);

        StressCheckRound saved = healthService.saveStressRound(round(workplace, 2026), null);
        saved.setStatus("IN_PROGRESS");
        healthService.saveStressRound(saved, null);
        assertEquals(2, healthService.confirmStressTargets(saved.getId()));

        var invited = healthService.inviteStressTargets(saved.getId(), false);
        assertEquals(1, invited.sent(), "紐付け先へ届いた1人だけを数える");
        assertEquals(1, invited.skippedNoAccount());
        assertEquals(1, notificationCount(linkedUser.getId()));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_stress_check_target WHERE round_id = ? "
                        + "AND invited_date IS NOT NULL", Integer.class, saved.getId()),
                "届かなかった人に案内日が入らない");
    }

    private long notificationCount(Long userId) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id = ? "
                        + "AND dedupe_key LIKE 'health-stress-invite:%'",
                Long.class, userId);
        return count == null ? 0 : count;
    }

    @Test
    void 画面は詳細へ動き_文字数制限と件数表示と様式表示がある() throws Exception {
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/health.js"), StandardCharsets.UTF_8);
        // #1390: 一覧の編集から詳細へスクロールする。
        assertTrue(js.contains("loadCheckupDetail($(this).attr('data-checkup'), true)"));
        assertTrue(js.contains("getElementById('healthDetail').scrollIntoView"));
        // #1384: 欄ごとのmaxlength。
        assertTrue(js.contains("c.institutionName, 300"));
        assertTrue(js.contains("c.doctorName, 200"));
        assertTrue(js.contains("c.workCategory, 30"));
        assertTrue(js.contains("c.excludedReason, 1000"));
        assertTrue(js.contains("maxlength=\"1000\" data-item-reason"));
        // #1381・#1382: 様式・年度・基準日と、未入力の案内。
        assertTrue(js.contains("health.report.formName"));
        assertTrue(js.contains("d.asOfDate"));
        assertTrue(js.contains("health.report.headcountUnknown"));
        assertTrue(js.contains("d.reportRequired === false"));
        // #1382同型: ストレス報告側にも未入力の案内がある（健診・ストレスの2か所）。
        assertEquals(2, js.split("health.report.headcountUnknown", -1).length - 1);
        // #1384同型: 面接指導の医師名・所属・就業区分にもmaxlength。
        assertTrue(js.contains("i.doctorName, 200"));
        assertTrue(js.contains("i.doctorAffiliation, 300"));
        assertTrue(js.contains("i.workCategory, 30"));
        // #1419: 確定・案内・再案内の件数と上限の表示。
        assertTrue(js.contains("health.stress.targetsConfirmed"));
        assertTrue(js.contains("health.stress.invited"));
        assertTrue(js.contains("health.stress.reminded"));
        assertTrue(js.contains("health.stress.reminderLimitReached"));
        assertTrue(js.contains("result.skippedAtLimit"));
    }
}
