package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.DoctorInterview;
import com.ses.entity.HealthPolicy;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborWorkplace;
import com.ses.entity.StressCheckGroupAnalysis;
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

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 結合テストR6のストレスチェック8件（#1426〜#1433）の回帰。架空の名前・日付だけを使う。
 * 健康情報は指名者限定のまま（割当ての無い管理者・HRへ開かない）ことも合わせて確かめる。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class HealthStressBugFix20261226H2Test {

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
    private SysUser manager;
    private SysUser workerUser;
    private LaborWorkplace workplace;
    private HealthWorker worker;
    private int sequence;

    @BeforeEach
    void setUp() {
        officer = insertUser("stressfix-officer", "HR");
        assign(officer.getId(), 7L);
        operator = insertUser("stressfix-operator", "営業");
        assign(operator.getId(), 8L);
        manager = insertUser("stressfix-manager", "マネージャー");
        workerUser = insertUser("stressfix-worker", "営業");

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

        HealthWorker workerInput = new HealthWorker();
        workerInput.setUserId(workerUser.getId());
        workerInput.setWorkplaceId(workplace.getId());
        workerInput.setHireDate(LocalDate.now().minusYears(2));
        workerInput.setWeeklyScheduledMinutes(2400);
        workerInput.setStandardWeeklyMinutes(2400);
        workerInput.setIndefiniteFlag(1);
        worker = healthService.saveWorker(workerInput);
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

    /** 実施期間が今日を含む回を作り、対象者を確定する。 */
    private StressCheckRound roundWithTarget(int fiscalYear) {
        authenticate(operator);
        StressCheckRound round = new StressCheckRound();
        round.setWorkplaceId(workplace.getId());
        round.setFiscalYear(fiscalYear);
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

    private StressCheckGroupAnalysis groupWithDocument(Long roundId) {
        authenticate(operator);
        StressCheckGroupAnalysis group = new StressCheckGroupAnalysis();
        group.setRoundId(roundId);
        group.setGroupName("全部門");
        group.setTakenCount(10);
        group = healthService.saveGroupAnalysis(group, null);
        jdbc.update("INSERT INTO t_document (tenant_id, document_type, title, direction, status) "
                + "VALUES ('default', 'HEALTH_STRESS_GROUP', 'x', 'INCOMING', 'CONFIRMED')");
        Long documentId = jdbc.queryForObject("SELECT MAX(id) FROM t_document", Long.class);
        jdbc.update("UPDATE t_stress_check_group_analysis SET document_id = ? WHERE id = ?",
                documentId, group.getId());
        group.setDocumentId(documentId);
        return group;
    }

    @Test
    void csvのあり得ない受検日は理由が分かる文で断る_1426() {
        StressCheckRound round = roundWithTarget(2026);
        authenticate(operator);
        String header = "worker_id,taken,taken_date\n" + worker.getId() + ",";
        assertEquals("error.health.stressCsvTakenDateFuture",
                assertThrows(BusinessException.class, () -> healthService.importStressCsv(
                        round.getId(), header + "1," + LocalDate.now().plusDays(1) + "\n")).getMessageKey());
        assertEquals("error.health.stressCsvTakenDateNotAllowed",
                assertThrows(BusinessException.class, () -> healthService.importStressCsv(
                        round.getId(), header + "0," + LocalDate.now() + "\n")).getMessageKey());
        assertEquals("error.health.stressCsvTakenDateRequired",
                assertThrows(BusinessException.class, () -> healthService.importStressCsv(
                        round.getId(), header + "1,\n")).getMessageKey());
        assertEquals("error.health.stressCsvTakenDateOutsidePeriod",
                assertThrows(BusinessException.class, () -> healthService.importStressCsv(
                        round.getId(), header + "1," + LocalDate.now().minusYears(6) + "\n")).getMessageKey());
        // 正しい行は入る。受けていない人の日付なしも入る。
        assertEquals(1, healthService.importStressCsv(
                round.getId(), header + "1," + LocalDate.now() + "\n").imported());
        assertEquals(1, healthService.importStressCsv(round.getId(), header + "0,\n").imported());
    }

    @Test
    void 閲覧者の指名し直しは期限の変更になり_一覧と取消しができる_1427_1428() {
        StressCheckRound round = roundWithTarget(2026);
        StressCheckGroupAnalysis group = groupWithDocument(round.getId());
        authenticate(operator);
        LocalDate first = LocalDate.now().plusDays(10);
        LocalDate extended = LocalDate.now().plusDays(40);
        healthService.grantGroupViewer(group.getId(), manager.getId(), first);
        // 同じ人を新しい期限でもう一度指名しても500にならず、期限が変わる。
        assertEquals(extended,
                healthService.grantGroupViewer(group.getId(), manager.getId(), extended).getExpiresOn());
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_stress_check_group_viewer WHERE analysis_id = ? AND user_id = ?",
                Long.class, group.getId(), manager.getId()));

        // 詳細に指名した人と期限が出る。
        var detail = healthService.stressRoundDetail(round.getId());
        assertEquals(1, detail.groupViewers().size());
        assertEquals(manager.getId(), detail.groupViewers().get(0).userId());
        assertEquals(extended, detail.groupViewers().get(0).expiresOn());
        assertFalse(detail.groupViewers().get(0).userName().isBlank());

        // 取り消せる。取り消した後は一覧から消え、もう一度指名もできる。
        healthService.revokeGroupViewer(group.getId(), manager.getId());
        assertTrue(healthService.stressRoundDetail(round.getId()).groupViewers().isEmpty());
        assertThrows(BusinessException.class,
                () -> healthService.revokeGroupViewer(group.getId(), manager.getId()));
        healthService.grantGroupViewer(group.getId(), manager.getId(), first);
        assertEquals(1, healthService.stressRoundDetail(round.getId()).groupViewers().size());

        // 期限が切れた後の指名し直しも期限の更新として受ける。
        jdbc.update("UPDATE t_stress_check_group_viewer SET expires_on = ? WHERE analysis_id = ?",
                LocalDate.now().minusDays(1), group.getId());
        assertEquals(extended,
                healthService.grantGroupViewer(group.getId(), manager.getId(), extended).getExpiresOn());
    }

    @Test
    void 指名された人と健康担当者には入口とお知らせがあり_未指名の管理者には出ない_1429() {
        StressCheckRound round = roundWithTarget(2026);
        StressCheckGroupAnalysis group = groupWithDocument(round.getId());
        authenticate(operator);
        LocalDate expires = LocalDate.now().plusDays(30);
        healthService.grantGroupViewer(group.getId(), manager.getId(), expires);

        // 指名されたお知らせが届き、入口は自分の健康画面。
        Long notices = jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_notification WHERE recipient_user_id = ? "
                        + "AND dedupe_key LIKE 'health-stress-group-viewer:%' AND link_url = '/profile/health'",
                Long.class, manager.getId());
        assertEquals(1L, notices);

        // 対象者として登録されていない指名者でも、開ける集団分析が自分の健康に出る。
        authenticate(manager);
        var managerProfile = healthService.profileHealth();
        assertNull(managerProfile.worker());
        assertEquals(1, managerProfile.groupAnalyses().size());
        assertEquals(group.getId(), managerProfile.groupAnalyses().get(0).analysisId());
        assertEquals(expires, managerProfile.groupAnalyses().get(0).expiresOn());

        // 健康情報の担当者にも入口が出る（期限なし）。
        authenticate(officer);
        var officerProfile = healthService.profileHealth();
        assertEquals(1, officerProfile.groupAnalyses().size());
        assertNull(officerProfile.groupAnalyses().get(0).expiresOn());

        // 割当ての無い管理者・HRには出ない（指名者限定を緩めない）。
        SysUser admin = insertUser("stressfix-admin", "管理者");
        authenticate(admin);
        assertTrue(healthService.profileHealth().groupAnalyses().isEmpty());
        SysUser plainHr = insertUser("stressfix-hr", "HR");
        authenticate(plainHr);
        assertTrue(healthService.profileHealth().groupAnalyses().isEmpty());

        // 期限が切れた指名者には出ない。
        jdbc.update("UPDATE t_stress_check_group_viewer SET expires_on = ? WHERE analysis_id = ?",
                LocalDate.now().minusDays(1), group.getId());
        authenticate(manager);
        assertTrue(healthService.profileHealth().groupAnalyses().isEmpty());
    }

    @Test
    void 集団分析の文書リンクは開ける人だけに出す_1430() {
        StressCheckRound round = roundWithTarget(2026);
        StressCheckGroupAnalysis group = groupWithDocument(round.getId());

        // ストレスチェック担当者は登録できても開けないので、開ける一覧に入らない。
        authenticate(operator);
        assertTrue(healthService.stressRoundDetail(round.getId()).openableGroupAnalysisIds().isEmpty());

        // 健康情報の担当者は開ける（担当者もストレスチェックの割当てがあれば詳細を見られる）。
        assign(officer.getId(), 8L);
        authenticate(officer);
        assertEquals(List.of(group.getId()),
                healthService.stressRoundDetail(round.getId()).openableGroupAnalysisIds());

        // 指名された担当者（期限内）は開ける一覧に入る（自己指名はできないため別の担当者が指名する）。
        SysUser operator2 = insertUser("stressfix-operator2", "営業");
        assign(operator2.getId(), 8L);
        authenticate(operator2);
        healthService.grantGroupViewer(group.getId(), operator.getId(), LocalDate.now().plusDays(5));
        authenticate(operator);
        assertEquals(List.of(group.getId()),
                healthService.stressRoundDetail(round.getId()).openableGroupAnalysisIds());
    }

    @Test
    void 本人の申出は回と結び付き_報告の面接指導人数に数えられる_1431() {
        StressCheckRound round = roundWithTarget(2026);

        // 画面が回の番号を送らなくても、本人の対象の回へ結び付く。
        authenticate(workerUser);
        DoctorInterview requested = healthService.requestOwnInterview(null, "STRESS_CHECK", null);
        assertEquals(round.getId(), requested.getStressRoundId());

        // 健康担当者が実施日を入れて保存すると、報告の人数が1になる。
        authenticate(officer);
        DoctorInterview interview = healthService.requireInterview(requested.getId());
        interview.setImplementedDate(LocalDate.now());
        healthService.saveInterview(interview, null);
        authenticate(operator);
        assertEquals(1L, healthService.stressReport(round.getId()).interviewCount());
    }

    @Test
    void 回と結び付いていない既存の申出も担当者の保存で結び付く_1431() {
        StressCheckRound round = roundWithTarget(2026);
        authenticate(officer);
        DoctorInterview interview = new DoctorInterview();
        interview.setWorkerId(worker.getId());
        interview.setTriggerType("STRESS_CHECK");
        interview.setRequestedFlag(1);
        interview.setRequestedDate(LocalDate.now());
        interview = healthService.saveInterview(interview, null);
        assertEquals(round.getId(), interview.getStressRoundId());

        // 既存行の回の番号が空でも、実施日の保存で結び付いて報告に数えられる。
        jdbc.update("UPDATE t_doctor_interview SET stress_round_id = NULL WHERE id = ?", interview.getId());
        DoctorInterview stored = healthService.requireInterview(interview.getId());
        assertNull(stored.getStressRoundId());
        stored.setImplementedDate(LocalDate.now());
        healthService.saveInterview(stored, null);
        authenticate(operator);
        assertEquals(1L, healthService.stressReport(round.getId()).interviewCount());
    }

    @Test
    void 翌年度の申出は前年度の未対応記録に吸収されない_1431() {
        StressCheckRound first = roundWithTarget(2026);
        authenticate(workerUser);
        DoctorInterview firstRequest = healthService.requestOwnInterview(null, "STRESS_CHECK", null);
        assertEquals(first.getId(), firstRequest.getStressRoundId());

        // 翌年度の回（実施期間は来年）ができたら、その回を指定した申出は新しい記録になる。
        authenticate(operator);
        StressCheckRound next = new StressCheckRound();
        next.setWorkplaceId(workplace.getId());
        next.setFiscalYear(2027);
        next.setPeriodFrom(LocalDate.now().plusYears(1).minusDays(30));
        next.setPeriodTo(LocalDate.now().plusYears(1).plusDays(30));
        next = healthService.saveStressRound(next, null);
        healthService.confirmStressTargets(next.getId());

        authenticate(workerUser);
        DoctorInterview nextRequest = healthService.requestOwnInterview(null, "STRESS_CHECK", next.getId());
        assertEquals(next.getId(), nextRequest.getStressRoundId());
        assertFalse(firstRequest.getId().equals(nextRequest.getId()));
        // 本人が対象でない回は受け付けない。
        StressCheckRound other = roundWithTarget(2028);
        authenticate(workerUser);
        jdbc.update("DELETE FROM t_stress_check_target WHERE round_id = ? AND worker_id = ?",
                other.getId(), worker.getId());
        assertThrows(BusinessException.class,
                () -> healthService.requestOwnInterview(null, "STRESS_CHECK", other.getId()));
    }

    @Test
    void 担当者保存でも対象でない回へは結び付けられない_自review() {
        StressCheckRound round = roundWithTarget(2026);
        StressCheckRound other = roundWithTarget(2027);
        jdbc.update("DELETE FROM t_stress_check_target WHERE round_id = ? AND worker_id = ?",
                other.getId(), worker.getId());
        authenticate(officer);
        DoctorInterview interview = new DoctorInterview();
        interview.setWorkerId(worker.getId());
        interview.setTriggerType("STRESS_CHECK");
        interview.setRequestedFlag(1);
        interview.setRequestedDate(LocalDate.now());
        interview.setStressRoundId(other.getId());
        // 本人が対象でない回を指定しても報告の人数に数えさせない（本人の申出と同じ規則）。
        assertThrows(BusinessException.class, () -> healthService.saveInterview(interview, null));

        interview.setStressRoundId(round.getId());
        DoctorInterview saved = healthService.saveInterview(interview, null);
        assertEquals(round.getId(), saved.getStressRoundId());
    }

    @Test
    void 終わった日が見えて直せる_1432() {
        StressCheckRound round = roundWithTarget(2026);
        authenticate(operator);
        round.setStatus("IN_PROGRESS");
        round = healthService.saveStressRound(round, null);
        round.setStatus("FINISHED");
        round.setFinishedDate(null);
        round = healthService.saveStressRound(round, null);
        // 終了にした日が終わった日として残り、一覧・詳細の値に出る。
        assertEquals(LocalDate.now(), round.getFinishedDate());
        assertEquals(LocalDate.now(),
                healthService.stressRoundDetail(round.getId()).round().getFinishedDate());

        // 実際に終わった日に直せる。空で保存しても当日にずれない。
        LocalDate actual = LocalDate.now().minusDays(3);
        round.setFinishedDate(actual);
        round = healthService.saveStressRound(round, null);
        assertEquals(actual, round.getFinishedDate());
        round.setFinishedDate(null);
        round = healthService.saveStressRound(round, null);
        assertEquals(actual, round.getFinishedDate());

        // 未来の日は終わった日にできない。
        StressCheckRound future = round;
        future.setFinishedDate(LocalDate.now().plusDays(1));
        assertEquals("error.health.finishedDateFuture",
                assertThrows(BusinessException.class,
                        () -> healthService.saveStressRound(future, null)).getMessageKey());

    }

    @Test
    void 実施期間の前後が逆なら保存できない_1433() {
        authenticate(operator);
        StressCheckRound round = new StressCheckRound();
        round.setWorkplaceId(workplace.getId());
        round.setFiscalYear(2026);
        round.setPeriodFrom(LocalDate.now().plusDays(30));
        round.setPeriodTo(LocalDate.now().minusDays(30));
        assertEquals("error.health.stressPeriodReversed",
                assertThrows(BusinessException.class,
                        () -> healthService.saveStressRound(round, null)).getMessageKey());

        // 既存の回を逆の期間へ直すこともできない。
        StressCheckRound saved = roundWithTarget(2027);
        authenticate(operator);
        saved.setPeriodFrom(LocalDate.now().plusDays(10));
        saved.setPeriodTo(LocalDate.now().minusDays(10));
        assertThrows(BusinessException.class, () -> healthService.saveStressRound(saved, null));
    }
}
