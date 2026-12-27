package com.ses.service.health;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.HealthCheckup;
import com.ses.entity.HealthCheckupItemResult;
import com.ses.entity.HealthPolicy;
import com.ses.entity.HealthWorker;
import com.ses.entity.LaborWorkplace;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 結合テストR6の健康20件（#1327ほか）の回帰。架空の名前・日付だけを使う。
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class HealthBugFix20261225H2Test {

    @Autowired
    private HealthServiceImpl healthService;
    @Autowired
    private UserPermissionGroupMapper userPermissionGroupMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbc;

    private LaborWorkplace workplace;
    private int sequence;

    @BeforeEach
    void setUp() {
        SysUser officer = insertUser("bugfix-officer", "HR");
        UserPermissionGroup assignment = new UserPermissionGroup();
        assignment.setTenantId("default");
        assignment.setUserId(officer.getId());
        assignment.setGroupId(7L);
        userPermissionGroupMapper.insert(assignment);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new LoginUser(officer, List.of()), null,
                        List.of(new SimpleGrantedAuthority("ROLE_HR"))));

        LaborWorkplace input = new LaborWorkplace();
        input.setName("架空事業場");
        input.setConfirmedHeadcount(60);
        workplace = healthService.saveWorkplace(input);

        // 項目定義のseedは実行順に左右されるため、使う分を確実に用意する。
        for (Object[] def : new Object[][]{
                {"LIPID", "血中脂質検査", null, null, 90},
                {"SPUTUM", "喀痰検査", null, LocalDate.of(2027, 3, 31), 50},
                {"CREATININE", "血清クレアチニン検査", LocalDate.of(2027, 4, 1), null, 105}}) {
            jdbc.update("INSERT INTO m_health_checkup_item "
                            + "(tenant_id, item_code, item_name, omittable_flag, valid_from, valid_to, sort_order) "
                            + "SELECT 'default', ?, ?, 1, ?, ?, ? WHERE NOT EXISTS "
                            + "(SELECT 1 FROM m_health_checkup_item WHERE tenant_id = 'default' AND item_code = ?)",
                    def[0], def[1], def[2], def[3], def[4], def[0]);
            // 既存行が省略不可・有効期間違いで残る順番でも前提をそろえる（#1543 と同型）。
            // 有効期間は一意キー（tenant・code・valid_from）と衝突しうるため触らない。
            jdbc.update("UPDATE m_health_checkup_item SET item_name = ?, omittable_flag = 1, "
                            + "sort_order = ?, deleted_flag = 0 "
                            + "WHERE tenant_id = 'default' AND item_code = ?",
                    def[1], def[4], def[0]);
        }

        // 文書種別のseedは実行順に左右されるため、使う分を確実に用意する（#1466）。
        // 他の試験が m_document_type を作り直すと健康の種別行が消え、PDF登録が
        // error.document.invalidType で落ちることがあった。
        for (Object[] type : new Object[][]{
                {"HEALTH_POLICY", "健康情報の取扱規程", "INTERNAL"},
                {"HEALTH_CHECKUP_RECORD", "健康診断個人票", "INCOMING"},
                {"HEALTH_DOCTOR_REPORT", "面接指導の報告書", "INCOMING"},
                {"HEALTH_STRESS_GROUP", "ストレスチェック集団分析", "INCOMING"},
                {"HEALTH_STRESS_RULE", "ストレスチェック社内ルール", "INTERNAL"}}) {
            jdbc.update("INSERT INTO m_document_type "
                            + "(code, name, direction, retention_years, retention_start_rule, legal_hold_supported) "
                            + "SELECT ?, ?, ?, 5, 'TRANSACTION_DATE', 1 WHERE NOT EXISTS "
                            + "(SELECT 1 FROM m_document_type WHERE code = ?)",
                    type[0], type[1], type[2], type[0]);
            // 既存行が deleted_flag=1・direction違いで残る順番でも有効化する（#1543 と同型）。
            jdbc.update("UPDATE m_document_type SET name = ?, direction = ?, retention_years = 5, "
                            + "retention_start_rule = 'TRANSACTION_DATE', legal_hold_supported = 1, "
                            + "deleted_flag = 0 WHERE code = ?",
                    type[1], type[2], type[0]);
        }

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

    private HealthWorker worker(LocalDate hireDate, Integer weeklyMinutes) {
        HealthWorker worker = new HealthWorker();
        worker.setUserId(insertUser("bugfix-worker", "営業").getId());
        worker.setWorkplaceId(workplace.getId());
        worker.setBirthDate(LocalDate.of(1990, 4, 1));
        worker.setHireDate(hireDate);
        worker.setWeeklyScheduledMinutes(weeklyMinutes);
        worker.setStandardWeeklyMinutes(2400);
        worker.setIndefiniteFlag(1);
        return healthService.saveWorker(worker);
    }

    private HealthCheckup checkup(HealthWorker worker, String status) {
        HealthCheckup checkup = new HealthCheckup();
        checkup.setWorkerId(worker.getId());
        checkup.setWorkplaceId(workplace.getId());
        checkup.setCheckupType("PERIODIC");
        checkup.setFiscalYear(2026);
        checkup.setStatus(status);
        return checkup;
    }

    private HealthCheckupItemResult item(String code, String status, Integer finding) {
        HealthCheckupItemResult item = new HealthCheckupItemResult();
        item.setItemCode(code);
        item.setResultStatus(status);
        item.setFindingFlag(finding);
        return item;
    }

    @Test
    void 雇入れ時計画は新しく入った人だけが対象になる() {
        HealthWorker old = worker(LocalDate.of(2015, 4, 1), 2400);
        HealthWorker recent = worker(LocalDate.of(2026, 12, 1), 2400);
        worker(null, 2400);

        var preview = healthService.checkupPlanPreview(workplace.getId(), "HIRE", 2026);
        assertEquals(List.of(recent.getId()),
                preview.targets().stream().map(v -> v.worker().getId()).toList());
        assertTrue(preview.excluded().stream().anyMatch(v -> v.worker().getId().equals(old.getId())));
        assertEquals(1, healthService.createCheckupPlan(workplace.getId(), 2026, "HIRE"));
        // 計画済みが分かる（#1344）。
        assertEquals(List.of(recent.getId()),
                healthService.checkupPlanPreview(workplace.getId(), "HIRE", 2026)
                        .alreadyPlannedWorkerIds());
        assertEquals(0, healthService.createCheckupPlan(workplace.getId(), 2026, "HIRE"));
    }

    @Test
    void 受診日で項目定義が切り替わる() {
        assertTrue(healthService.itemDefsForDate(LocalDate.of(2027, 3, 31)).stream()
                .anyMatch(d -> "SPUTUM".equals(d.getItemCode())));
        assertTrue(healthService.itemDefsForDate(LocalDate.of(2027, 4, 1)).stream()
                .anyMatch(d -> "CREATININE".equals(d.getItemCode())));
        assertTrue(healthService.itemDefsForDate(LocalDate.of(2027, 4, 1)).stream()
                .noneMatch(d -> "SPUTUM".equals(d.getItemCode())));
    }

    @Test
    void 意見期限は受診日の変更で計算し直され完了には中身が要る() {
        HealthWorker worker = worker(LocalDate.of(2024, 4, 1), 2400);
        HealthCheckup checkup = checkup(worker, "RESULT_RECEIVED");
        checkup.setTakenDate(LocalDate.of(2026, 11, 30));
        checkup.setFindingFlag(1);
        HealthCheckup saved = healthService.saveCheckup(checkup, null, null);
        assertEquals(LocalDate.of(2027, 2, 28), saved.getOpinionDueDate());

        // 古い期限を送り返しても、受診日から計算し直す（#1360）。
        saved.setTakenDate(LocalDate.of(2026, 12, 15));
        saved.setOpinionDueDate(LocalDate.of(2027, 2, 28));
        saved = healthService.saveCheckup(saved, null, null);
        assertEquals(LocalDate.of(2027, 3, 15), saved.getOpinionDueDate());

        // 意見の文・医師名が空では完了にできない（#1361a）。
        saved.setStatus("COMPLETED");
        saved.setNotifiedDate(LocalDate.of(2026, 12, 20));
        saved.setOpinionDate(LocalDate.of(2027, 1, 10));
        saved.setMeasureText("残業を減らす");
        HealthCheckup incomplete = saved;
        BusinessException blocked = assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(incomplete, null, null));
        assertEquals("error.health.opinionAndMeasureRequired", blocked.getMessageKey());

        saved.setDoctorOpinion("就業上の配慮が必要");
        saved.setDoctorName("架空医師");
        assertEquals("COMPLETED", healthService.saveCheckup(saved, null, null).getStatus());
    }

    @Test
    void 項目の所見ありは全体が空でも完了を止め受診日なしも完了できない() {
        HealthWorker worker = worker(LocalDate.of(2024, 4, 1), 2400);
        HealthCheckup checkup = checkup(worker, "COMPLETED");
        checkup.setTakenDate(LocalDate.of(2026, 6, 1));
        checkup.setNotifiedDate(LocalDate.of(2026, 6, 20));
        // 全体の所見は空だが項目に所見あり（#1361b）。
        BusinessException blocked = assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(checkup, List.of(item("LIPID", "DONE", 1)), null));
        assertEquals("error.health.opinionAndMeasureRequired", blocked.getMessageKey());

        HealthCheckup noTaken = checkup(worker, "COMPLETED");
        noTaken.setNotifiedDate(LocalDate.of(2026, 6, 20));
        BusinessException noDate = assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(noTaken, null, null));
        assertEquals("error.health.takenDateRequired", noDate.getMessageKey());
    }

    @Test
    void 項目を未入力に戻すと行が消える() {
        HealthWorker worker = worker(LocalDate.of(2024, 4, 1), 2400);
        HealthCheckup checkup = checkup(worker, "RESULT_RECEIVED");
        checkup.setTakenDate(LocalDate.of(2026, 6, 1));
        HealthCheckup saved = healthService.saveCheckup(checkup,
                List.of(item("LIPID", "DONE", 1)), null);
        assertEquals(1, healthService.checkupDetail(saved.getId()).items().size());
        assertEquals(1, saved.getFindingFlag());

        saved.setFindingFlag(null);
        healthService.saveCheckup(saved, List.of(item("LIPID", null, null)), null);
        assertEquals(0, healthService.checkupDetail(saved.getId()).items().size());

        // 消す→保存→入れ直す→保存（#1362回帰）。論理削除した行が残るため、
        // 新規挿入だと一意キー衝突で500になる。復活更新で入れ直せること。
        HealthCheckup reentered = healthService.checkupDetail(saved.getId()).checkup();
        reentered.setFindingFlag(0);
        healthService.saveCheckup(reentered, List.of(item("LIPID", "DONE", 0)), null);
        var items = healthService.checkupDetail(saved.getId()).items();
        assertEquals(1, items.size());
        assertEquals("LIPID", items.get(0).getItemCode());
        assertEquals("DONE", items.get(0).getResultStatus());
        assertEquals(0, items.get(0).getFindingFlag());
        // 行は復活した1件だけで、削除済みの残骸と二重にならない。
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_health_checkup_item WHERE checkup_id = ?",
                Integer.class, saved.getId()));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_health_checkup_item "
                        + "WHERE checkup_id = ? AND deleted_flag = 0",
                Integer.class, saved.getId()));

        // もう一度消して入れ直しても同じく通る。
        HealthCheckup cleared = healthService.checkupDetail(saved.getId()).checkup();
        cleared.setFindingFlag(null);
        healthService.saveCheckup(cleared, List.of(item("LIPID", null, null)), null);
        assertEquals(0, healthService.checkupDetail(saved.getId()).items().size());
        HealthCheckup again = healthService.checkupDetail(saved.getId()).checkup();
        again.setFindingFlag(1);
        healthService.saveCheckup(again, List.of(item("LIPID", "DONE", 1)), null);
        assertEquals(1, healthService.checkupDetail(saved.getId()).items().size());
        assertEquals(1, healthService.checkupDetail(saved.getId()).items().get(0)
                .getFindingFlag());
    }

    @Test
    void 以前に完了した健診にはPDFだけ後から登録できる() {
        HealthWorker worker = worker(LocalDate.of(2024, 4, 1), 2400);
        HealthCheckup checkup = checkup(worker, "RESULT_RECEIVED");
        checkup.setTakenDate(LocalDate.of(2026, 6, 1));
        checkup.setFindingFlag(1);
        HealthCheckup saved = healthService.saveCheckup(checkup, null, null);
        // 必須項目が増える前に完了した古い記録（医師名・意見・本人通知が空）を再現する。
        jdbc.update("UPDATE t_health_checkup SET status = 'COMPLETED' WHERE id = ?",
                saved.getId());

        // 内容編集の保存では今の完了判定で止まる（判定自体は緩めない）。
        HealthCheckup editing = healthService.checkupDetail(saved.getId()).checkup();
        BusinessException blocked = assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(editing, null, null));
        assertEquals("error.health.notifiedDateRequired", blocked.getMessageKey());

        // PDF登録だけなら完了判定をせず登録できる（#1361）。
        MockMultipartFile pdf = new MockMultipartFile("file", "checkup.pdf",
                "application/pdf", "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.UTF_8));
        HealthCheckup uploaded = healthService.uploadCheckupDocument(saved.getId(), pdf);
        assertEquals("COMPLETED", uploaded.getStatus());
        org.junit.jupiter.api.Assertions.assertNotNull(uploaded.getDocumentId());
        assertEquals(uploaded.getDocumentId(),
                healthService.checkupDetail(saved.getId()).checkup().getDocumentId());
        // 内容の列は書き換わらない。
        assertNull(uploaded.getDoctorName());
        assertNull(uploaded.getNotifiedDate());

        // 空ファイルは従来どおり断る。
        BusinessException empty = assertThrows(BusinessException.class,
                () -> healthService.uploadCheckupDocument(saved.getId(),
                        new MockMultipartFile("file", "empty.pdf", "application/pdf",
                                new byte[0])));
        assertEquals("error.health.documentInvalid", empty.getMessageKey());
    }

    @Test
    void 制限を伝えた後の古い窓の保存は断られ文が残る() {
        HealthWorker worker = worker(LocalDate.of(2024, 4, 1), 2400);
        HealthCheckup saved = healthService.saveCheckup(checkup(worker, "UNBOOKED"), null, null);
        HealthCheckup stale = healthService.checkupDetail(saved.getId()).checkup();
        SysUser manager = insertUser("bugfix-manager", "マネージャー");
        healthService.shareRestriction(saved.getId(), manager.getId(), "夜勤は不可");

        stale.setInstitutionName("架空機関");
        assertThrows(BusinessException.class,
                () -> healthService.saveCheckup(stale, null, null));
        assertEquals("夜勤は不可",
                healthService.checkupDetail(saved.getId()).checkup().getRestrictionNote());
    }

    private String csv(HealthWorker worker, String header, String row) {
        return header + "\n" + worker.getId() + "," + row + "\n";
    }

    @Test
    void CSVは対象外と完了済みと所見の不整合を断り確認では入れない() {
        HealthWorker eligible = worker(LocalDate.of(2024, 4, 1), 2400);
        HealthWorker ineligible = worker(LocalDate.of(2024, 4, 1), null);
        String header = "worker_id,taken_date,institution_name,LIPID_done,LIPID_finding";

        // 対象外が混ざると1行も入らない（#1373）。
        String mixed = header + "\n" + eligible.getId() + ",2026-06-01,架空機関,1,0\n"
                + ineligible.getId() + ",2026-06-01,架空機関,1,0\n";
        BusinessException ineligibleError = assertThrows(BusinessException.class,
                () -> healthService.importCheckupCsv(mixed, 2026));
        assertEquals("error.health.csvWorkerIneligible", ineligibleError.getMessageKey());
        assertEquals(0, healthService.checkups(workplace.getId(), 2026, null).checkups().size());

        // 確認（preview）は検証だけで入れない（#1374）。
        String good = csv(eligible, header, "2026-06-01,架空機関,1,");
        var preview = healthService.previewCheckupCsv(good, 2026);
        assertEquals(1, preview.rows().size());
        assertNull(preview.rows().get(0).findingFlag());
        assertEquals(0, healthService.checkups(workplace.getId(), 2026, null).checkups().size());

        // 受診日に有効でない項目（CREATININEは2027年度から）は確認でも断る。
        assertEquals("error.health.itemNotValidOnDate",
                assertThrows(BusinessException.class,
                        () -> healthService.previewCheckupCsv(csv(eligible,
                                "worker_id,taken_date,institution_name,CREATININE_done",
                                "2026-06-01,架空機関,1"), 2026)).getMessageKey());

        // 所見が空なら「なし」にせず未入力で入る（#1376・#1377）。
        assertEquals(1, healthService.importCheckupCsv(good, 2026).imported());
        HealthCheckup imported = healthService.checkups(workplace.getId(), 2026, null)
                .checkups().get(0).checkup();
        assertNull(imported.getFindingFlag());

        // 所見に120は行・列を示して断る（500にしない。#1376）。
        BusinessException findingError = assertThrows(BusinessException.class,
                () -> healthService.importCheckupCsv(
                        csv(eligible, header, "2026-06-01,架空機関,1,120"), 2026));
        assertEquals("error.health.csvFindingInvalid", findingError.getMessageKey());

        // 所見だけあって実施が無いと黙って捨てずに断る（#1377）。
        BusinessException withoutDone = assertThrows(BusinessException.class,
                () -> healthService.importCheckupCsv(csv(eligible,
                        "worker_id,taken_date,institution_name,LIPID_finding",
                        "2026-06-01,架空機関,1"), 2026));
        assertEquals("error.health.csvFindingWithoutDone", withoutDone.getMessageKey());

        // 知らない列・無い番号・重複は場所が分かる（#1374）。
        assertEquals("error.health.csvUnknownColumnDetail", assertThrows(BusinessException.class,
                () -> healthService.importCheckupCsv(csv(eligible,
                        "worker_id,taken_date,institution_name,blood_pressure",
                        "2026-06-01,架空機関,120"), 2026)).getMessageKey());
        assertEquals("error.health.csvWorkerNotFound", assertThrows(BusinessException.class,
                () -> healthService.importCheckupCsv(
                        "worker_id,taken_date,institution_name\n999999,2026-06-01,架空機関\n",
                        2026)).getMessageKey());

        // 完了済みはCSVで戻らない（#1378）。
        imported.setFindingFlag(0);
        imported.setNotifiedDate(LocalDate.of(2026, 6, 20));
        imported.setStatus("COMPLETED");
        healthService.saveCheckup(imported, null, null);
        assertEquals("error.health.csvCompleted", assertThrows(BusinessException.class,
                () -> healthService.importCheckupCsv(good, 2026)).getMessageKey());
        assertEquals("COMPLETED", healthService.checkups(workplace.getId(), 2026, null)
                .checkups().get(0).checkup().getStatus());

        // 文字化け（Shift_JISをUTF-8で読んだ跡）は保存しない（#1375）。
        assertEquals("error.health.csvEncoding", assertThrows(BusinessException.class,
                () -> healthService.importCheckupCsv(
                        csv(eligible, header, "2026-06-01,���,1,0"), 2026)).getMessageKey());
    }

    @Test
    void 個人票はPDFの中身だけを受け付け空ファイルも断る() {
        HealthWorker worker = worker(LocalDate.of(2024, 4, 1), 2400);
        HealthCheckup saved = healthService.saveCheckup(checkup(worker, "UNBOOKED"), null, null);

        for (MockMultipartFile bad : List.of(
                new MockMultipartFile("file", "memo.txt", "text/plain",
                        "ただの文字".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("file", "fake.pdf", "application/pdf",
                        "ただの文字".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0]))) {
            BusinessException error = assertThrows(BusinessException.class,
                    () -> healthService.saveCheckup(
                            healthService.checkupDetail(saved.getId()).checkup(), null, bad),
                    bad.getOriginalFilename());
            assertEquals("error.health.documentInvalid", error.getMessageKey());
        }
        assertNull(healthService.checkupDetail(saved.getId()).checkup().getDocumentId());
    }
}
