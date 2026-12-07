package com.ses.operational;

import com.ses.common.exception.BusinessException;
import com.ses.config.UploadProperties;
import com.ses.dto.attendance.calendar.WorkCalendarCreateRequest;
import com.ses.dto.attendance.calendar.WorkCalendarDayInput;
import com.ses.dto.attendance.calendar.WorkCalendarDaysRequest;
import com.ses.dto.attendance.calendar.WorkCalendarSaveResult;
import com.ses.dto.attendance.calendar.WorkCalendarWeekRule;
import com.ses.dto.organization.LegalEntityAssignmentPreview;
import com.ses.dto.organization.LegalEntityAssignmentRequest;
import com.ses.mapper.FileSecurityMetadataMapper;
import com.ses.service.OrganizationLegalEntityService;
import com.ses.service.attendance.WorkCalendarAdminService;
import com.ses.service.impl.FileStorageServiceImpl;
import com.ses.service.security.ActionPermissionResolver;
import com.ses.service.security.FileScanResult;
import com.ses.service.security.FileScanner;
import com.ses.service.security.PermissionGroupManagementService;
import com.ses.service.security.impl.AuthorizationServiceImpl;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ENT-UI-A: 企業の管理者の画面の操作の並行を実 MySQL で確かめる（H2 は gap lock を持たず、READ COMMITTED の行 lock の待ちも違う）。
 *
 * <ul>
 *   <li>休日の設定: 同じ範囲の期間の重なる暦は、行が1件も無い範囲でも同時に2つ登録できない（片方は 409 か deadlock の 409）。</li>
 *   <li>休日の設定: 同じ版からの日の変更は片方だけが通る。</li>
 *   <li>組織の法人: 違う番号の一括の割当てが同時に来ても、lock の後の照合で片方が 409 になり、全ての組織が同じ番号になる。</li>
 *   <li>隔離中のファイル: 安全とウイルスの判定が同時に届いてもどの順でも公開せず、検査できない判定は公開済みの行を隔離へ戻さない。</li>
 *   <li>権限グループ: 同じ割当からの変更は片方だけが通る。管理者以外の標準の group は管理者専用の許可の行を持たない。</li>
 *   <li>V210: menu・role・HR の group の行・group の名称と、日の名称・承認した休暇の分の列。</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("mysql")
@Testcontainers
class EnterpriseSettingsConcurrencyMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_ent_ui_settings")
            .withUsername("root")
            .withPassword("ses");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
    }

    private static final LocalDate FROM = LocalDate.of(2027, 4, 1);
    private static final LocalDate TO = LocalDate.of(2027, 6, 30);

    @Autowired
    private WorkCalendarAdminService workCalendarService;
    @Autowired
    private OrganizationLegalEntityService legalEntityService;
    @Autowired
    private FileSecurityMetadataMapper metadataMapper;
    @Autowired
    private PermissionGroupManagementService permissionGroupService;
    @Autowired
    private JdbcTemplate jdbc;
    @TempDir
    Path uploads;
    /** 試験が変えた表の、元の番号（表 → 行 → 番号）。 */
    private final Map<String, Map<Long, Long>> originalNumbers = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        TenantTestSecurity.bindAs(1L, "admin", "default", "管理者");
        cleanUp();
    }

    @AfterEach
    void tearDown() {
        try {
            cleanUp();
        } finally {
            TenantTestSecurity.clear();
        }
    }

    /**
     * この試験が作った行を消し、変えた法人の番号を戻す。各 method は自分の transaction で commit するため、消さないと method の順に依る
     * （例: 自分で作った group が残ると、V210 の group が6件であることの照合が落ちる）。利用者と group の鍵は
     * {@code entuib-}（{@link #customGroup}・権限グループの並行の試験）で始まるので、その接頭辞で消す（以前の {@code entui-%} は
     * 一致せず、surefire 3.6.1 が method の順も乱数にしてから V210 の照合が落ちた）。
     */
    private void cleanUp() {
        jdbc.update("DELETE FROM m_work_calendar_day");
        jdbc.update("DELETE FROM m_work_calendar");
        jdbc.update("DELETE FROM t_user_permission_group WHERE user_id IN (SELECT id FROM sys_user WHERE username LIKE 'entuib-%')");
        jdbc.update("DELETE FROM t_user_permission_group WHERE group_id IN "
                + "(SELECT id FROM m_permission_group WHERE group_key LIKE 'entuib-%')");
        jdbc.update("DELETE FROM m_permission_group WHERE group_key LIKE 'entuib-%'");
        jdbc.update("DELETE FROM sys_user WHERE username LIKE 'entuib-%'");
        jdbc.update("DELETE FROM t_file_security_metadata WHERE stored_name LIKE 'entui%'");
        jdbc.update("DELETE FROM t_employee_attendance WHERE engineer_id IN (SELECT id FROM t_engineer WHERE full_name LIKE 'ENTUI%')");
        jdbc.update("DELETE FROM t_leave_request WHERE engineer_id IN (SELECT id FROM t_engineer WHERE full_name LIKE 'ENTUI%')");
        jdbc.update("DELETE FROM t_engineer WHERE full_name LIKE 'ENTUI%'");
        jdbc.update("DELETE FROM m_asset WHERE asset_tag LIKE 'ENTUI%'");
        jdbc.update("DELETE FROM t_document WHERE document_no LIKE 'ENTUI%'");
        jdbc.update("DELETE FROM m_organization_unit WHERE code LIKE 'ENTUI%'");
        for (Map.Entry<String, Map<Long, Long>> table : originalNumbers.entrySet()) {
            table.getValue().forEach((id, number) -> jdbc.update(
                    "UPDATE " + table.getKey() + " SET legal_entity_id = ? WHERE id = ?", number, id));
        }
        originalNumbers.clear();
    }

    /** 全ての行の番号を消す（前の値は後始末で戻す）。 */
    private void clearNumbers(String... tables) {
        for (String table : tables) {
            Map<Long, Long> numbers = originalNumbers.computeIfAbsent(table, key -> new HashMap<>());
            jdbc.queryForList("SELECT id, legal_entity_id FROM " + table).forEach(row -> numbers.putIfAbsent(
                    ((Number) row.get("id")).longValue(), (Long) row.get("legal_entity_id")));
            jdbc.update("UPDATE " + table + " SET legal_entity_id = NULL");
        }
    }

    @Test
    void 行の無い範囲でも期間の重なる暦は同時に1つしか登録できない() throws Exception {
        for (int round = 0; round < 5; round++) {
            jdbc.update("DELETE FROM m_work_calendar_day");
            jdbc.update("DELETE FROM m_work_calendar");

            List<Object> outcomes = race(() -> workCalendarService.create(company("A")),
                    () -> workCalendarService.create(company("B")));

            assertOneWinner(outcomes);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_work_calendar WHERE deleted_flag = 0", Integer.class))
                    .isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_work_calendar_day", Integer.class)).isEqualTo(91);
        }
    }

    @Test
    void 既に暦のある範囲でも期間の重なる暦は同時に1つしか登録できない() throws Exception {
        workCalendarService.create(new WorkCalendarCreateRequest("COMPANY", null, null, null, "前の期間",
                FROM.minusDays(30), FROM.minusDays(1), weekRules(), null, null, null, null));

        assertOneWinner(race(() -> workCalendarService.create(company("A")),
                () -> workCalendarService.create(company("B"))));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_work_calendar WHERE valid_from = ?", Integer.class, FROM))
                .isEqualTo(1);
    }

    @Test
    void 同じ版からの日の変更は片方だけが通る() throws Exception {
        WorkCalendarSaveResult calendar = workCalendarService.create(company("2027"));
        LocalDate monday = LocalDate.of(2027, 4, 5);

        List<Object> outcomes = race(
                () -> workCalendarService.saveDays(calendar.getId(), new WorkCalendarDaysRequest(
                        List.of(new WorkCalendarDayInput(monday, "所定休日", null, "A")), 0, null)),
                () -> workCalendarService.saveDays(calendar.getId(), new WorkCalendarDaysRequest(
                        List.of(new WorkCalendarDayInput(monday.plusDays(1), "所定休日", null, "B")), 0, null)));

        assertOneWinner(outcomes);
        assertThat(jdbc.queryForObject("SELECT version FROM m_work_calendar WHERE id = ?", Integer.class,
                calendar.getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_work_calendar_day WHERE calendar_id = ? "
                + "AND day_name IS NOT NULL", Integer.class, calendar.getId())).isEqualTo(1);
    }

    @Test
    void 違う法人の番号の同時の割当ては片方だけが通り全ての組織が同じ番号になる() throws Exception {
        clearNumbers("m_organization_unit", "m_cost_center", "m_customer", "t_engineer", "t_project", "t_contract", "t_invoice");
        jdbc.update("INSERT INTO m_organization_unit (code, name, type, valid_from, status, version, deleted_flag) "
                + "VALUES (?, '並行の試験', '部', '2026-01-01', '有効', 0, 0)", "ENTUI-" + System.nanoTime());
        LegalEntityAssignmentPreview first = legalEntityService.preview(11L);
        LegalEntityAssignmentPreview second = legalEntityService.preview(12L);

        List<Object> outcomes = race(() -> legalEntityService.assign(request(first)),
                () -> legalEntityService.assign(request(second)));

        assertOneWinner(outcomes);
        List<Long> ids = jdbc.queryForList(
                "SELECT DISTINCT legal_entity_id FROM m_organization_unit WHERE deleted_flag = 0", Long.class);
        assertThat(ids).hasSize(1).doesNotContainNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE "
                + "application_code = 'ORGANIZATION_LEGAL_ENTITY_ASSIGNED' AND after_state LIKE ?", Integer.class,
                "legalEntityId=" + ids.get(0) + ";%")).isEqualTo(1);
    }

    @Test
    void 監査が書けない時は一括の割当てを丸ごと取り消す() {
        clearNumbers("m_organization_unit", "m_cost_center", "m_customer", "t_engineer", "t_project", "t_contract", "t_invoice");
        LegalEntityAssignmentPreview preview = legalEntityService.preview(21L);
        assertThat(preview.assignable()).isTrue();
        jdbc.execute("CREATE TRIGGER trg_entui_audit_reject BEFORE INSERT ON t_audit_log FOR EACH ROW "
                + "BEGIN IF NEW.application_code = 'ORGANIZATION_LEGAL_ENTITY_ASSIGNED' THEN "
                + "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'entui audit reject'; END IF; END");
        try {
            assertThatThrownBy(() -> legalEntityService.assign(request(preview))).isInstanceOf(RuntimeException.class);
        } finally {
            jdbc.execute("DROP TRIGGER trg_entui_audit_reject");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_organization_unit WHERE legal_entity_id = 21",
                Integer.class)).as("割当てごと rollback する").isZero();
    }

    /**
     * 同じ file の再検査が同時に動き、片方（古い定義）が安全、片方（新しい定義）がウイルスと判定した時、どの順で終わっても公開したままに
     * しない。検査の替身は両方が揃ってから結果を返し、その後の行の更新と実体の移動を競わせる。
     */
    @Test
    void 安全とウイルスの判定が同時に届いてもどの順でも公開しない() throws Exception {
        UploadProperties properties = uploadProperties();
        for (int round = 0; round < 20; round++) {
            String name = quarantinedFile("UNAVAILABLE");
            CyclicBarrier scanned = new CyclicBarrier(2);
            FileStorageServiceImpl oldDefinition = storage(properties,
                    (path, kind) -> after(scanned, FileScanResult.clean("old")));
            FileStorageServiceImpl newDefinition = storage(properties,
                    (path, kind) -> after(scanned, FileScanResult.infected("new")));

            List<Object> outcomes = race(() -> oldDefinition.rescan(name), () -> newDefinition.rescan(name));

            assertThat(state(name)).as("round " + round + " " + outcomes).isEqualTo("QUARANTINED/INFECTED");
            assertThat(uploads.resolve("published").resolve(name)).doesNotExist();
            assertThat(uploads.resolve("quarantine").resolve(name)).exists();
            assertThat(outcomes.get(1)).as("ウイルスの判定は必ず書ける").isEqualTo(false);
        }
    }

    /** 先に終わった安全の判定で公開された後に、検査できなかった判定が終わっても、公開済みの行を隔離へ戻さない。 */
    @Test
    void 公開された後に終わった検査できない判定は隔離へ戻さない() throws Exception {
        UploadProperties properties = uploadProperties();
        String name = quarantinedFile("UNAVAILABLE");
        CountDownLatch scanning = new CountDownLatch(1);
        CountDownLatch published = new CountDownLatch(1);
        FileStorageServiceImpl late = storage(properties, (path, kind) -> {
            scanning.countDown();
            await(published);
            return FileScanResult.unavailable("scanner connection failed");
        });
        FileStorageServiceImpl first = storage(properties, (path, kind) -> FileScanResult.clean("v1"));

        List<Object> outcomes = race(() -> late.rescan(name), () -> {
            await(scanning);
            boolean clean = first.rescan(name);
            published.countDown();
            return clean;
        });

        assertThat(outcomes.get(1)).isEqualTo(true);
        assertThat(outcomes.get(0)).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getMessageKey()).isEqualTo("error.file.rescanConflict"));
        assertThat(state(name)).isEqualTo("PUBLISHED/CLEAN");
        assertThat(uploads.resolve("published").resolve(name)).exists();
    }

    @Test
    void 再検査を試みた日時は公開済みとウイルスの疑いの行に書かない() throws Exception {
        for (String[] row : new String[][]{{"QUARANTINED", "UNAVAILABLE", "1"}, {"QUARANTINED", "INFECTED", "0"},
                {"PUBLISHED", "CLEAN", "0"}}) {
            String name = quarantinedFile(row[1]);
            jdbc.update("UPDATE t_file_security_metadata SET storage_state = ? WHERE stored_name = ?", row[0], name);
            Long id = jdbc.queryForObject("SELECT id FROM t_file_security_metadata WHERE stored_name = ?", Long.class, name);
            assertThat(metadataMapper.markRescanAttempted(id, LocalDateTime.now(), "file is missing"))
                    .as(String.join("/", row)).isEqualTo(Integer.parseInt(row[2]));
        }
    }

    /** 同じ割当を見て開いた2人の管理者の変更は、片方だけが通り、もう片方は 409 で何も書かない。 */
    @Test
    void 同じ割当からの権限グループの変更は片方だけが通る() throws Exception {
        for (int round = 0; round < 5; round++) {
            String username = "entuib-" + System.nanoTime();
            jdbc.update("INSERT INTO sys_user (username, password, real_name, role, status, tenant_id, deleted_flag) "
                    + "VALUES (?, 'x', '並行の試験', '営業', 1, 'default', 0)", username);
            Long target = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
            Long sales = groupId("role-sales");
            jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_at, deleted_flag) "
                    + "VALUES ('default', ?, ?, NOW(), 0)", target, sales);
            Long first = customGroup("a");
            Long second = customGroup("b");
            Authentication admin = TenantTestSecurity.authentication(1L, "admin", "default", "管理者");

            List<Object> outcomes = race(
                    () -> replace(target, Set.of(sales, first), Set.of(sales), admin),
                    () -> replace(target, Set.of(sales, second), Set.of(sales), admin));

            assertOneWinner(outcomes);
            List<Long> assigned = jdbc.queryForList("SELECT group_id FROM t_user_permission_group WHERE user_id = ? "
                    + "AND deleted_flag = 0", Long.class, target);
            assertThat(assigned).contains(sales).hasSize(2);
            assertThat(assigned).containsAnyOf(first, second);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = "
                    + "'PERMISSION_GROUP_CHANGED' AND reference_id = ?", Integer.class, target)).isEqualTo(1);
        }
    }

    /** 管理者以外の標準の group は管理者専用の許可の行を持たない（持つと、利用者の登録・役割の変更が 400 で止まる）。 */
    @Test
    void 管理者以外の標準のgroupは管理者専用の許可の行を持たない() {
        List<String> granting = jdbc.queryForList("SELECT CONCAT(g.group_key, ' ', a.action_key) "
                        + "FROM t_permission_group_action a JOIN m_permission_group g ON g.id = a.group_id "
                        + "WHERE g.tenant_id = 'default' AND a.deny_flag = 0 AND a.deleted_flag = 0", String.class).stream()
                .filter(row -> AuthorizationServiceImpl.isAdministratorGrant(row.substring(row.indexOf(' ') + 1))).toList();
        assertThat(granting).as("走査が空振りしていない").contains("role-admin *", "privacy-admin privacy.*");
        assertThat(granting).allMatch(row -> row.startsWith("role-admin ") || row.startsWith("privacy-admin "));
    }

    /** 実 MySQL の方言で、文字の番号・所有法人の列の「別の番号の記録」を数える。 */
    @Test
    void 文書と資産と取込の別の番号の記録を数える() {
        clearNumbers("m_organization_unit", "m_cost_center", "m_customer", "t_engineer", "t_project", "t_contract", "t_invoice");
        String tag = "ENTUIB-" + System.nanoTime();
        jdbc.update("INSERT INTO m_asset (asset_tag, asset_name, category, owner_company_id) VALUES (?, '資産', 'PC', 7)", tag);
        jdbc.update("INSERT INTO t_document (tenant_id, legal_entity_id, document_type, document_no, direction) "
                + "VALUES ('default', '7', 'CONTRACT', ?, 'INCOMING')", tag);
        assertThat(legalEntityService.preview(7L).otherRecords()).as("同じ番号は数えない")
                .noneMatch(row -> List.of("ASSET", "DOCUMENT").contains(row.getCategory()));
        assertThat(legalEntityService.preview(1L).otherRecords())
                .anyMatch(row -> "ASSET".equals(row.getCategory()) && row.getRecordCount() == 1L)
                .anyMatch(row -> "DOCUMENT".equals(row.getCategory()) && row.getRecordCount() == 1L);
    }

    /** 休日の設定と休暇: 実 MySQL の方言で、範囲の休暇と計算済みの勤怠を数え、確認が無ければ何も書かない。 */
    @Test
    void 休暇のある期間の休日の表の登録は確認が無ければ書かない() {
        String code = "ENTUIB-" + System.nanoTime();
        jdbc.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, version, "
                + "deleted_flag) VALUES (31, ?, '休暇の試験', '部', '2026-01-01', '有効', 0, 0)", code);
        Long organizationId = jdbc.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
        jdbc.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, employment_type, status, organization_id) "
                + "VALUES ('default', 31, ?, '正社員', 'Bench', ?)", code, organizationId);
        Long engineerId = jdbc.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, code);
        jdbc.update("INSERT INTO t_leave_request (engineer_id, legal_entity_id, organization_id, leave_type, start_date, "
                + "end_date, requested_minutes, status) VALUES (?, 31, ?, '有給', '2027-04-05', '2027-04-06', 960, '承認済')",
                engineerId, organizationId);
        jdbc.update("INSERT INTO t_employee_attendance (engineer_id, legal_entity_id, organization_id, work_date, status) "
                + "VALUES (?, 31, ?, '2027-04-07', '入力中')", engineerId, organizationId);
        for (WorkCalendarCreateRequest request : List.of(
                new WorkCalendarCreateRequest("LEGAL_ENTITY", 31L, null, null, "法人", FROM, TO, weekRules(), null, null,
                        null, null),
                new WorkCalendarCreateRequest("ORGANIZATION", null, organizationId, null, "組織", FROM, TO, weekRules(),
                        null, null, null, null),
                new WorkCalendarCreateRequest("ENGINEER", null, null, engineerId, "個人", FROM, TO, weekRules(), null,
                        null, null, null))) {
            WorkCalendarSaveResult asked = workCalendarService.create(request);
            assertThat(asked.isSaved()).as(request.scopeType()).isFalse();
            assertThat(asked.getApprovedLeaves()).as(request.scopeType()).isEqualTo(1);
            assertThat(asked.getAttendanceDays()).as(request.scopeType()).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_work_calendar", Integer.class)).isZero();
    }

    @Test
    void V210は隔離中のファイルのmenuを管理者だけに付け既定のgroupの名称を業務の言葉に直す() {
        assertThat(jdbc.queryForList("SELECT CONCAT(menu_key, ':', sort_order, ':', path_prefix, ':', api_prefix) "
                + "FROM m_menu WHERE menu_key = 'file-quarantine'", String.class))
                .containsExactly("file-quarantine:265:/file-quarantine:/api/file-quarantine");
        assertThat(jdbc.queryForList("SELECT r.role FROM t_role_menu r JOIN m_menu m ON m.id = r.menu_id "
                + "WHERE m.menu_key = 'file-quarantine'", String.class)).containsExactly("管理者");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_permission_group_action WHERE action_key LIKE 'file-quarantine%'",
                Integer.class)).isZero();
        assertThat(jdbc.queryForList("SELECT CONCAT(group_key, '=', group_name) FROM m_permission_group "
                + "WHERE tenant_id = 'default' ORDER BY group_key", String.class)).containsExactlyInAnyOrder(
                "privacy-admin=個人情報の管理（管理者専用）", "role-admin=管理者（標準）", "role-hr=HR（標準）",
                "role-manager=マネージャー（標準）", "role-member=要員（標準）", "role-sales=営業（標準）");
    }

    @Test
    void V210はmenuと参照の権限と日の名称の列を足す() {
        assertThat(jdbc.queryForList("SELECT CONCAT(menu_key, ':', sort_order, ':', path_prefix, ':', api_prefix) "
                + "FROM m_menu WHERE menu_key = 'work-calendar'", String.class))
                .containsExactly("work-calendar:264:/work-calendar:/api/work-calendars");
        assertThat(jdbc.queryForList("SELECT r.role FROM t_role_menu r JOIN m_menu m ON m.id = r.menu_id "
                + "WHERE m.menu_key = 'work-calendar'", String.class)).containsExactlyInAnyOrder("管理者", "HR");
        assertThat(jdbc.queryForList("SELECT g.group_key FROM t_permission_group_action a "
                + "JOIN m_permission_group g ON g.id = a.group_id WHERE a.action_key = 'work-calendar.*' "
                + "AND a.deny_flag = 0 AND a.deleted_flag = 0", String.class)).containsOnly("role-hr");
        assertThat(ActionPermissionResolver.resolve("GET", "/api/work-calendars")).isEqualTo("work-calendar.view");
        assertThat(jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns WHERE table_schema = DATABASE() "
                + "AND table_name = 'm_work_calendar_day' AND column_name = 'day_name'", String.class)).isEqualTo("YES");
        assertThat(jdbc.queryForObject("SELECT CONCAT(is_nullable, ' ', column_type) FROM information_schema.columns "
                + "WHERE table_schema = DATABASE() AND table_name = 't_leave_request' "
                + "AND column_name = 'approved_month_minutes'", String.class)).isEqualTo("YES varchar(1000)");
    }

    private UploadProperties uploadProperties() throws IOException {
        Files.createDirectories(uploads.resolve("quarantine"));
        Files.createDirectories(uploads.resolve("published"));
        UploadProperties properties = new UploadProperties();
        properties.setBasePath(uploads.toString());
        return properties;
    }

    /** 検査の替身を使う保存の service（行は実 MySQL の mapper で更新する）。 */
    private FileStorageServiceImpl storage(UploadProperties properties, FileScanner scanner) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("scanner", scanner);
        beans.addBean("metadataMapper", metadataMapper);
        return new FileStorageServiceImpl(properties, beans.getBeanProvider(FileScanner.class),
                beans.getBeanProvider(FileSecurityMetadataMapper.class));
    }

    private String quarantinedFile(String scanStatus) throws IOException {
        String name = "entuib" + System.nanoTime() + ".txt";
        Files.createDirectories(uploads.resolve("quarantine"));
        Files.writeString(uploads.resolve("quarantine").resolve(name), "safe text");
        jdbc.update("INSERT INTO t_file_security_metadata (tenant_id, stored_name, file_kind, storage_state, scan_status) "
                + "VALUES ('default', ?, 'PROJECT_EMAIL', 'QUARANTINED', ?)", name, scanStatus);
        return name;
    }

    private String state(String name) {
        return jdbc.queryForObject("SELECT CONCAT(storage_state, '/', scan_status) FROM t_file_security_metadata "
                + "WHERE stored_name = ?", String.class, name);
    }

    private Object replace(Long userId, Set<Long> groupIds, Set<Long> expected, Authentication authentication) {
        permissionGroupService.replaceAssignments(userId, groupIds, expected, authentication);
        return true;
    }

    private Long groupId(String key) {
        return jdbc.queryForObject("SELECT id FROM m_permission_group WHERE tenant_id = 'default' AND group_key = ?",
                Long.class, key);
    }

    private Long customGroup(String suffix) {
        String key = "entuib-" + suffix + "-" + System.nanoTime();
        jdbc.update("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled, deleted_flag) "
                + "VALUES ('default', ?, '並行の試験', 1, 0)", key);
        return groupId(key);
    }

    private static FileScanResult after(CyclicBarrier barrier, FileScanResult result) {
        try {
            barrier.await(30, TimeUnit.SECONDS);
            return result;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("待ち時間を超えました");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /** 2つの操作を同時に始め、それぞれの結果（戻り値か例外）を返す。 */
    private static List<Object> race(Callable<Object> first, Callable<Object> second) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> operation : List.of(first, second)) {
                futures.add(executor.submit(() -> {
                    TenantTestSecurity.bindAs(1L, "admin", "default", "管理者");
                    try {
                        barrier.await(30, TimeUnit.SECONDS);
                        return operation.call();
                    } catch (RuntimeException e) {
                        return e;
                    } finally {
                        TenantTestSecurity.clear();
                    }
                }));
            }
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> future : futures) {
                outcomes.add(future.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            executor.shutdownNow();
        }
    }

    /** 片方だけが成功し、もう片方は業務の 409 か、行 lock の競合（API では 409）で終わる。 */
    private static void assertOneWinner(List<Object> outcomes) {
        assertThat(outcomes.stream().filter(outcome -> !(outcome instanceof Throwable)).count())
                .as("成功は1件だけ: " + outcomes).isEqualTo(1);
        assertThat(outcomes).filteredOn(outcome -> outcome instanceof Throwable).singleElement().satisfies(outcome -> {
            if (outcome instanceof BusinessException business) {
                assertThat(business.getCode()).isEqualTo(409);
            } else {
                assertThat(outcome).isInstanceOf(PessimisticLockingFailureException.class);
            }
        });
    }

    private static LegalEntityAssignmentRequest request(LegalEntityAssignmentPreview preview) {
        return new LegalEntityAssignmentRequest(preview.legalEntityId(), preview.fingerprint());
    }

    private static WorkCalendarCreateRequest company(String name) {
        return new WorkCalendarCreateRequest("COMPANY", null, null, null, name, FROM, TO, weekRules(), null, null, null, null);
    }

    private static List<WorkCalendarWeekRule> weekRules() {
        List<WorkCalendarWeekRule> rules = new ArrayList<>();
        for (int day = 1; day <= 5; day++) {
            rules.add(new WorkCalendarWeekRule(day, "通常", 480));
        }
        rules.add(new WorkCalendarWeekRule(6, "所定休日", null));
        rules.add(new WorkCalendarWeekRule(7, "法定休日", null));
        return rules;
    }
}
