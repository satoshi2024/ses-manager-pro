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
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 再試験で開け直された健康系7件（#1374・#1381・#1382・#1390・#1426・#1468・#1472）の回帰。
 * 健診側で直っていた分のストレスチェック側の残りと、新しく出た雇入れ時・CSV部分取込みを見る。
 * 架空の名前・日付だけを使う。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class HealthReopenedBugFix20261226H2Test {

    @Autowired
    private HealthServiceImpl healthService;
    @Autowired
    private UserPermissionGroupMapper userPermissionGroupMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbc;

    private SysUser officer;
    private SysUser operator;
    private LaborWorkplace workplace;
    private HealthWorker worker;
    private int sequence;

    @BeforeEach
    void setUp() {
        officer = insertUser("reopened-officer", "HR");
        assign(officer.getId(), 7L);
        operator = insertUser("reopened-operator", "営業");
        assign(operator.getId(), 8L);

        authenticate(officer);
        HealthPolicy policy = new HealthPolicy();
        policy.setVersionLabel("v1");
        policy.setDecidedOn(LocalDate.now().minusDays(30));
        policy.setNotifiedOn(LocalDate.now().minusDays(20));
        healthService.savePolicy(policy, null);

        LaborWorkplace input = new LaborWorkplace();
        input.setName("架空事業場");
        input.setConfirmedHeadcount(60);
        workplace = healthService.saveWorkplace(input);

        for (Object[] def : new Object[][]{
                {"ANEMIA", "貧血検査", 40}, {"LIPID", "血中脂質検査", 90},
                {"URINE", "尿検査", 110}, {"BLOOD_PRESSURE", "血圧の測定", 60}}) {
            jdbc.update("INSERT INTO m_health_checkup_item "
                            + "(tenant_id, item_code, item_name, omittable_flag, sort_order) "
                            + "SELECT 'default', ?, ?, 1, ? WHERE NOT EXISTS "
                            + "(SELECT 1 FROM m_health_checkup_item WHERE tenant_id = 'default' AND item_code = ?)",
                    def[0], def[1], def[2], def[0]);
            // 初期データの行（尿検査・血圧は省略不可）が先に入る実行順でも、前提をそろえる。
            jdbc.update("UPDATE m_health_checkup_item SET omittable_flag = 1, omit_min_age = NULL, "
                            + "omit_max_age = NULL, omit_always_ages = NULL, deleted_flag = 0 "
                            + "WHERE tenant_id = 'default' AND item_code = ?", def[0]);
        }
        // 「今日から2年前」だと、年によって雇入れ時健診の対象年度に入り件数が変わるため、固定の日付にする。
        worker = worker(LocalDate.of(2020, 4, 1));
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

    private void assign(Long userId, Long groupId) {
        UserPermissionGroup assignment = new UserPermissionGroup();
        assignment.setTenantId("default");
        assignment.setUserId(userId);
        assignment.setGroupId(groupId);
        userPermissionGroupMapper.insert(assignment);
    }

    private void authenticate(SysUser user) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new LoginUser(user, List.of()), null, List.of()));
    }

    private HealthWorker worker(LocalDate hireDate) {
        authenticate(officer);
        HealthWorker input = new HealthWorker();
        input.setUserId(insertUser("reopened-worker", "営業").getId());
        input.setWorkplaceId(workplace.getId());
        input.setBirthDate(LocalDate.of(1990, 4, 1));
        input.setHireDate(hireDate);
        input.setWeeklyScheduledMinutes(2400);
        input.setStandardWeeklyMinutes(2400);
        input.setIndefiniteFlag(1);
        return healthService.saveWorker(input);
    }

    private StressCheckRound roundWithTarget() {
        authenticate(operator);
        StressCheckRound round = new StressCheckRound();
        round.setWorkplaceId(workplace.getId());
        round.setFiscalYear(2026);
        round.setPolicyNotifiedDate(LocalDate.now().minusDays(60));
        round.setOpinionHeardDate(LocalDate.now().minusDays(55));
        round.setOpinionMethod("衛生委員会");
        round.setRuleNotifiedDate(LocalDate.now().minusDays(50));
        round.setVendorName("委託先");
        round.setImplementerName("実施者");
        round.setImplementerQualification("医師");
        round.setPeriodFrom(LocalDate.now().minusDays(30));
        round.setPeriodTo(LocalDate.now().plusDays(30));
        round = healthService.saveStressRound(round, null);
        healthService.confirmStressTargets(round.getId());
        return round;
    }

    private BusinessException stressError(Long roundId, String csv) {
        return assertThrows(BusinessException.class,
                () -> healthService.importStressCsv(roundId, csv));
    }

    @Test
    void ストレスCSVは悪い行と列が分かり空と見出しだけを区別する_1374_1426() {
        StressCheckRound round = roundWithTarget();
        authenticate(operator);
        String header = "worker_id,taken,taken_date\n";

        assertEquals("error.health.csvEmpty", stressError(round.getId(), "").getMessageKey());
        assertEquals("error.health.csvEmpty", stressError(round.getId(), header).getMessageKey());
        assertEquals("error.health.csvUnknownColumnDetail",
                stressError(round.getId(), "worker_id,taken,taken_date,score\n"
                        + worker.getId() + ",1," + LocalDate.now() + ",10\n").getMessageKey());
        assertEquals("error.health.csvMissingColumnDetail",
                stressError(round.getId(), "worker_id,taken\n" + worker.getId() + ",1\n")
                        .getMessageKey());
        // 重複・対象外・形の悪い値は行（と対象者・列）が出る。
        BusinessException duplicate = stressError(round.getId(), header
                + worker.getId() + ",0,\n" + worker.getId() + ",0,\n");
        assertEquals("error.health.csvDuplicateWorkerDetail", duplicate.getMessageKey());
        assertEquals(List.of(3, worker.getId()), List.of(duplicate.getArgs()));
        BusinessException notInRound = stressError(round.getId(), header + "999999,0,\n");
        assertEquals("error.health.csvWorkerNotInRoundDetail", notInRound.getMessageKey());
        assertEquals(List.of(2, 999999L), List.of(notInRound.getArgs()));
        BusinessException badTaken = stressError(round.getId(),
                header + worker.getId() + ",yes,\n");
        assertEquals("error.health.csvColumnValueInvalid", badTaken.getMessageKey());
        assertEquals(List.of(2, "taken"), List.of(badTaken.getArgs()));
        BusinessException badDate = stressError(round.getId(),
                header + worker.getId() + ",1,2026/12/12\n");
        assertEquals(List.of(2, "taken_date"), List.of(badDate.getArgs()));
        // 受検日の拒否（#1426）も行番号が出る。
        BusinessException future = stressError(round.getId(),
                header + worker.getId() + ",1," + LocalDate.now().plusDays(1) + "\n");
        assertEquals("error.health.stressCsvTakenDateFuture", future.getMessageKey());
        assertEquals(List.of(2), List.of(future.getArgs()));

        // 確認（preview）は入れず、現在の受検状況と並べて返す。取込みは件数を返す。
        String good = header + worker.getId() + ",1," + LocalDate.now() + "\n";
        var preview = healthService.previewStressCsv(round.getId(), good);
        assertEquals(1, preview.rows().size());
        assertEquals(1, preview.rows().get(0).takenFlag());
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_stress_check_target WHERE round_id = ? AND taken_flag = 1",
                Integer.class, round.getId()));
        assertEquals(1, healthService.importStressCsv(round.getId(), good).imported());
    }

    @Test
    void 健診CSVの日付の形も列まで分かり空を区別する_1374() {
        authenticate(officer);
        assertEquals("error.health.csvEmpty", assertThrows(BusinessException.class,
                () -> healthService.importCheckupCsv(
                        "worker_id,taken_date,institution_name\n", 2026)).getMessageKey());
        BusinessException badDate = assertThrows(BusinessException.class,
                () -> healthService.importCheckupCsv(
                        "worker_id,taken_date,institution_name\n" + worker.getId()
                                + ",2026/12/12,架空機関\n", 2026));
        assertEquals("error.health.csvColumnValueInvalid", badDate.getMessageKey());
        assertEquals(List.of(2, "taken_date"), List.of(badDate.getArgs()));
    }

    @Test
    void ストレス報告に様式と年度と基準日が出て人数未入力は判定できない_1381_1382() {
        StressCheckRound round = roundWithTarget();
        authenticate(operator);
        var report = healthService.stressReport(round.getId());
        assertEquals("6の3", report.formNumber());
        assertEquals(2026, report.fiscalYear());
        assertNotNull(report.asOfDate());
        assertEquals(1, report.enrolledCount());

        // 人数未入力の事業場は義務の区分も「努力義務」と言い切らない。
        assertEquals("UNKNOWN", HealthRules.stressObligation(
                null, LocalDate.of(2026, 12, 26), LocalDate.of(2028, 4, 1)));
        assertEquals("EFFORT", HealthRules.stressObligation(
                49, LocalDate.of(2026, 12, 26), LocalDate.of(2028, 4, 1)));
        authenticate(officer);
        LaborWorkplace unknownInput = new LaborWorkplace();
        unknownInput.setName("人数未入力の事業場");
        LaborWorkplace unknown = healthService.saveWorkplace(unknownInput);
        authenticate(operator);
        StressCheckRound unknownRound = new StressCheckRound();
        unknownRound.setWorkplaceId(unknown.getId());
        unknownRound.setFiscalYear(2026);
        unknownRound = healthService.saveStressRound(unknownRound, null);
        assertEquals("UNKNOWN",
                healthService.stressRoundDetail(unknownRound.getId()).obligation());
    }

    @Test
    void 雇入れ時は年度をまたいでも同じ入社日で二重に作らない_1468() {
        HealthWorker january = worker(LocalDate.of(2026, 2, 1));
        authenticate(officer);
        // 2025年度で作ると、2026年度の確認でも計画済みの印が出て、もう1件は作らない。
        assertEquals(1, healthService.createCheckupPlan(workplace.getId(), 2025, "HIRE"));
        var preview2026 = healthService.checkupPlanPreview(workplace.getId(), "HIRE", 2026);
        assertTrue(preview2026.alreadyPlannedWorkerIds().contains(january.getId()));
        assertEquals(0, healthService.createCheckupPlan(workplace.getId(), 2026, "HIRE"));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_health_checkup WHERE worker_id = ? AND checkup_type = 'HIRE'",
                Long.class, january.getId()));
    }

    private HealthCheckupItemResult item(String code, String status, Integer finding) {
        HealthCheckupItemResult item = new HealthCheckupItemResult();
        item.setItemCode(code);
        item.setResultStatus(status);
        item.setFindingFlag(finding);
        return item;
    }

    @Test
    void 健診CSVに無い項目と所見ありは消えない_1472() {
        authenticate(officer);
        HealthCheckup checkup = new HealthCheckup();
        checkup.setWorkerId(worker.getId());
        checkup.setWorkplaceId(workplace.getId());
        checkup.setCheckupType("PERIODIC");
        checkup.setFiscalYear(2026);
        checkup.setStatus("RESULT_RECEIVED");
        checkup.setTakenDate(LocalDate.of(2026, 12, 10));
        checkup.setFindingFlag(1);
        HealthCheckupItemResult omitted = item("URINE", "OMITTED_BY_DOCTOR", null);
        omitted.setOmitReason("医師の判断");
        HealthCheckup saved = healthService.saveCheckup(checkup,
                List.of(item("ANEMIA", "DONE", 1), omitted), null);
        assertNotNull(saved.getOpinionDueDate());

        // 血圧だけのCSVでも、貧血（所見あり）と尿検査（省略理由）は残る。
        String csv = "worker_id,taken_date,institution_name,BLOOD_PRESSURE_done,BLOOD_PRESSURE_finding\n"
                + worker.getId() + ",2026-12-12,架空機関,1,0\n";
        var preview = healthService.previewCheckupCsv(csv, 2026);
        assertEquals(3, preview.rows().get(0).itemCount());
        assertEquals(1, preview.rows().get(0).findingFlag());
        assertEquals(1, healthService.importCheckupCsv(csv, 2026).imported());
        var detail = healthService.checkupDetail(saved.getId());
        assertEquals(1, detail.checkup().getFindingFlag());
        assertNotNull(detail.checkup().getOpinionDueDate());
        assertEquals(3, detail.items().size());
        assertTrue(detail.items().stream().anyMatch(i -> "ANEMIA".equals(i.getItemCode())
                && Integer.valueOf(1).equals(i.getFindingFlag())));
        assertTrue(detail.items().stream().anyMatch(i -> "URINE".equals(i.getItemCode())
                && "医師の判断".equals(i.getOmitReason())));

        // 項目の列が1つも無いCSVでも全部消えない。
        String noItems = "worker_id,taken_date,institution_name\n"
                + worker.getId() + ",2026-12-12,架空機関\n";
        assertEquals(1, healthService.importCheckupCsv(noItems, 2026).imported());
        detail = healthService.checkupDetail(saved.getId());
        assertEquals(3, detail.items().size());
        assertEquals(1, detail.checkup().getFindingFlag());
    }

    @Test
    void 画面は詳細まで動き見本と確認と様式が出る_1374_1381_1390_1468() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/health.js"));
        String css = Files.readString(Path.of("src/main/resources/static/css/common.css"));
        // 編集から詳細まで動く（健診・ストレス・面接指導）。保存後の読み直しは動かさない。
        assertTrue(js.contains("loadCheckupDetail($(this).attr('data-checkup'), true)"));
        assertTrue(js.contains("loadStressDetail($(button).attr('data-round'), true)"));
        assertTrue(js.contains("loadInterviewDetail($(button).attr('data-interview'), true)"));
        assertTrue(css.contains("#healthDetail, #healthDetail .iv-detail"));
        assertTrue(css.contains("scroll-margin-top: 5.5rem"));
        // ストレスCSVの見本・確認・件数。
        assertTrue(js.contains("health.csv.stressHeaderSample"));
        assertTrue(js.contains("/import-csv/preview"));
        assertTrue(js.contains("health.csv.imported"));
        // ストレス報告の様式・年度・基準日・確定した対象者。
        assertTrue(js.contains("health.report.stressFormName"));
        assertTrue(js.contains("health.report.confirmedTargets"));
        // 雇入れ時の理由は入社日と年度の前後で決まる。
        assertTrue(js.contains("HIRE_JUST_BEFORE"));
        assertTrue(js.contains("HIRE_AFTER_FISCAL_YEAR"));
    }
}
