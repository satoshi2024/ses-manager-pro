package com.ses.operational;

import com.ses.common.exception.BusinessException;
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
import com.ses.service.security.ActionPermissionResolver;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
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
 *   <li>隔離中のファイル: 公開済みの行を、後から終わった再検査の結果で隔離へ戻さない。</li>
 *   <li>V210: menu・role・HR の group の行・group の名称と、日の名称の列。</li>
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
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        TenantTestSecurity.bindAs(1L, "admin", "default", "管理者");
        jdbc.update("DELETE FROM m_work_calendar_day");
        jdbc.update("DELETE FROM m_work_calendar");
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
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
        jdbc.update("UPDATE m_organization_unit SET legal_entity_id = NULL");
        jdbc.update("UPDATE m_cost_center SET legal_entity_id = NULL");
        for (String table : List.of("m_customer", "t_engineer", "t_project", "t_contract", "t_invoice")) {
            jdbc.update("UPDATE " + table + " SET legal_entity_id = NULL");
        }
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
        for (String table : List.of("m_organization_unit", "m_cost_center", "m_customer", "t_engineer", "t_project",
                "t_contract", "t_invoice")) {
            jdbc.update("UPDATE " + table + " SET legal_entity_id = NULL");
        }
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

    /** 公開済みの行を、後から終わった再検査の結果で隔離へ戻さない（条件付きの更新）。 */
    @Test
    void 公開済みの行は再検査の後の結果で隔離へ戻らない() {
        String name = "entui-" + System.nanoTime() + ".txt";
        jdbc.update("INSERT INTO t_file_security_metadata (tenant_id, stored_name, file_kind, storage_state, scan_status) "
                + "VALUES ('default', ?, 'PROJECT_EMAIL', 'PUBLISHED', 'CLEAN')", name);
        Long id = jdbc.queryForObject("SELECT id FROM t_file_security_metadata WHERE stored_name = ?", Long.class, name);

        assertThat(metadataMapper.updateRescanRejected(id, "UNAVAILABLE", LocalDateTime.now(), null, "late")).isZero();
        assertThat(jdbc.queryForObject("SELECT storage_state FROM t_file_security_metadata WHERE id = ?", String.class, id))
                .isEqualTo("PUBLISHED");
        jdbc.update("UPDATE t_file_security_metadata SET storage_state = 'QUARANTINED', scan_status = 'PENDING' WHERE id = ?", id);
        assertThat(metadataMapper.updateRescanRejected(id, "INFECTED", LocalDateTime.now(), "v1", "x")).isEqualTo(1);
        jdbc.update("DELETE FROM t_file_security_metadata WHERE id = ?", id);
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
