package com.ses.attendance;

import com.ses.common.exception.BusinessException;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.FreeeEmployeeLink;
import com.ses.entity.OvertimeFollowup;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.EmployeeAttendanceMapper;
import com.ses.mapper.FreeeEmployeeLinkMapper;
import com.ses.mapper.OvertimeFollowupMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.attendance.AttendanceSyncService;
import com.ses.service.attendance.provider.MockAttendanceProvider;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.test.TenantTestSecurity;
import com.ses.dto.attendance.sync.AttendanceSyncResultDto;
import com.ses.dto.attendance.sync.ExternalAttendanceRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** T072 B1: freee/provider同期の冪等送信・read-only照合・締め済み月拒否+finding・CSV出力。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AttendanceSyncServiceTest {

    @Autowired
    private AttendanceSyncService attendanceSyncService;

    @Autowired
    private AttendanceMonthMapper attendanceMonthMapper;

    @Autowired
    private EmployeeAttendanceMapper employeeAttendanceMapper;

    @Autowired
    private FreeeEmployeeLinkMapper freeeEmployeeLinkMapper;

    @Autowired
    private OvertimeFollowupMapper overtimeFollowupMapper;

    @Autowired
    private MockAttendanceProvider mockAttendanceProvider;

    @Autowired
    private SystemConfigService systemConfigService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long engineerId;
    private long organizationId;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        systemConfigService.put("attendance.sync.provider", "mock", "test");
        mockAttendanceProvider.reset();
        String name = "T072-" + System.nanoTime();
        String code = "T072-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 72001, ?, ?, '部門', '2026-01-01', '有効')", code, name);
        organizationId = jdbcTemplate.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status, organization_id) VALUES ('default', ?, '正社員', 'Bench', ?)",
                name, organizationId);
        engineerId = jdbcTemplate.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, name);
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    private void authenticate(long userId, String role) {
        TenantTestSecurity.bindAs(userId, String.valueOf(userId), "default", role);
    }

    private AttendanceMonth insertMonth(String status, String month) {
        AttendanceMonth monthRow = new AttendanceMonth();
        monthRow.setEngineerId(engineerId);
        monthRow.setLegalEntityId(72001L);
        monthRow.setOrganizationId(organizationId);
        monthRow.setWorkMonth(LocalDate.parse(month + "-01"));
        monthRow.setScheduledMinutes(14400);
        monthRow.setWorkedMinutes(9600);
        monthRow.setRegularMinutes(8640);
        monthRow.setOvertimeMinutes(960);
        monthRow.setHolidayMinutes(0);
        monthRow.setLateNightMinutes(120);
        monthRow.setLeaveMinutes(0);
        monthRow.setStatus(status);
        monthRow.setVersion(0);
        attendanceMonthMapper.insert(monthRow);
        return monthRow;
    }

    /** 法人B（72002）配下の要員を追加し、そのengineerIdを返す（R5-P1-01）。 */
    private long insertEngineerOtherLegalEntity() {
        String name = "T072B-" + System.nanoTime();
        String code = "T072B-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 72002, ?, ?, '部門', '2026-01-01', '有効')", code, name);
        long otherOrgId = jdbcTemplate.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status, organization_id) VALUES ('default', ?, '正社員', 'Bench', ?)",
                name, otherOrgId);
        return jdbcTemplate.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, name);
    }

    /** 指定engineerの締め済み月を法人Bで作る（R5-P1-01）。 */
    private AttendanceMonth insertClosedMonthOtherLegalEntity(long otherEngineerId, long otherOrgId, String month) {
        AttendanceMonth monthRow = new AttendanceMonth();
        monthRow.setEngineerId(otherEngineerId);
        monthRow.setLegalEntityId(72002L);
        monthRow.setOrganizationId(otherOrgId);
        monthRow.setWorkMonth(LocalDate.parse(month + "-01"));
        monthRow.setScheduledMinutes(14400);
        monthRow.setWorkedMinutes(9600);
        monthRow.setRegularMinutes(8640);
        monthRow.setOvertimeMinutes(960);
        monthRow.setHolidayMinutes(0);
        monthRow.setLateNightMinutes(120);
        monthRow.setLeaveMinutes(0);
        monthRow.setStatus("締め済");
        monthRow.setVersion(0);
        attendanceMonthMapper.insert(monthRow);
        return monthRow;
    }

    @Test
    void HRのpullは担当法人の要員だけを処理し_他法人要員はskipする() {
        // R5-P1-01: HR-Aは法人A（72001）担当。法人B（72002）の要員の外部レコードは
        // reject/reconcileとも処理せず、finding書込もPII返却もしない。
        jdbcTemplate.update("INSERT INTO sys_user (id, username, password, real_name, role, status) "
                + "VALUES (93101, 'hr-t072a', 'x', 'HR-A', 'HR', 1)");
        // HR-Aを法人A（72001）へ紐付ける
        jdbcTemplate.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (93101, ?, 1, '2026-01-01', 0)", organizationId);
        long otherEngineerId = insertEngineerOtherLegalEntity();
        authenticate(93101L, "HR");

        // 法人Aの自社要員: 締め済み月 → 拒否対象
        insertMonth("締め済", "2026-08");
        // 法人Bの他社要員: 締め済み月 → scope外なのでskip
        insertClosedMonthOtherLegalEntity(otherEngineerId, otherOrgIdOf(otherEngineerId), "2026-08");

        // 外部レコード: A要員1件（締め済み更新）＋B要員1件（締め済み更新）
        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-hr-a-1")
                .engineerId(engineerId)
                .workDate(LocalDate.of(2026, 8, 3))
                .updatedAt("2026-08-11T01:00:00Z")
                .build());
        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-hr-b-1")
                .engineerId(otherEngineerId)
                .workDate(LocalDate.of(2026, 8, 3))
                .updatedAt("2026-08-11T02:00:00Z")
                .build());

        AttendanceSyncResultDto result = attendanceSyncService.syncPull("2026-08");
        assertTrue(result.isSuccess());
        // #1714: scope外の人は取得自体をしない（他法人要員の外部データを取らない）ため、
        // 取得件数は担当法人の1件だけになる。
        assertEquals(1, result.getPulledCount(), "scope外の人は取得しない");
        assertEquals(1, result.getRejectedCount(), "A要員（担当法人）の締め済み更新だけ拒否");

        // A要員（自社）のfindingは書かれる
        OvertimeFollowup findingA = overtimeFollowupMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<OvertimeFollowup>()
                        .eq(OvertimeFollowup::getEngineerId, engineerId)
                        .eq(OvertimeFollowup::getPeriodMonth, LocalDate.of(2026, 8, 1))
                        .eq(OvertimeFollowup::getWarningCode, "EXT_OVERWRITE_REJECTED"));
        assertNotNull(findingA, "担当法人のfindingは書かれる");
        // B要員（他法人）のfindingは書かれない
        OvertimeFollowup findingB = overtimeFollowupMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<OvertimeFollowup>()
                        .eq(OvertimeFollowup::getEngineerId, otherEngineerId)
                        .eq(OvertimeFollowup::getPeriodMonth, LocalDate.of(2026, 8, 1))
                        .eq(OvertimeFollowup::getWarningCode, "EXT_OVERWRITE_REJECTED"));
        assertEquals(null, findingB, "他法人要員のfindingは書かれない（scope外skip）");
        // 照合PII（差異サンプル）にも他法人要員は出ない
        if (result.getDifferences() != null) {
            assertFalse(result.getDifferences().stream()
                            .anyMatch(d -> otherEngineerId == d.getEngineerId()),
                    "他法人要員のPIIは結果DTOに返らない");
        }
    }

    @Test
    void 管理者のpullは全要員を処理する() {
        authenticate(93001L, "管理者");
        insertMonth("締め済", "2026-08");
        long otherEngineerId = insertEngineerOtherLegalEntity();
        insertClosedMonthOtherLegalEntity(otherEngineerId, otherOrgIdOf(otherEngineerId), "2026-08");

        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-admin-a-1")
                .engineerId(engineerId)
                .workDate(LocalDate.of(2026, 8, 3))
                .updatedAt("2026-08-11T01:00:00Z")
                .build());
        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-admin-b-1")
                .engineerId(otherEngineerId)
                .workDate(LocalDate.of(2026, 8, 3))
                .updatedAt("2026-08-11T02:00:00Z")
                .build());

        AttendanceSyncResultDto result = attendanceSyncService.syncPull("2026-08");
        assertEquals(2, result.getRejectedCount(), "管理者は全法人の締め済み更新を拒否");
    }

    @Test
    void HRAが先にpullしても法人Bのcursorは進まず_後続の法人B処理が漏れない() {
        // R5-P2-03: 法人A担当HR-Aが先にpullしても、法人Bのcursorは進まない。
        // 法人BのHR-B（または管理者）が後続pullすると、法人B配下の締め済み拒否が実行される。
        jdbcTemplate.update("INSERT INTO sys_user (id, username, password, real_name, role, status) "
                + "VALUES (93101, 'hr-t072a', 'x', 'HR-A', 'HR', 1)");
        jdbcTemplate.update("INSERT INTO sys_user (id, username, password, real_name, role, status) "
                + "VALUES (93102, 'hr-t072b', 'x', 'HR-B', 'HR', 1)");
        jdbcTemplate.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (93101, ?, 1, '2026-01-01', 0)", organizationId);
        long otherEngineerId = insertEngineerOtherLegalEntity();
        long otherOrgId = otherOrgIdOf(otherEngineerId);
        jdbcTemplate.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (93102, ?, 1, '2026-01-01', 0)", otherOrgId);

        // 法人A: 自社要員の締め済み月。法人B: 他社要員の締め済み月
        insertMonth("締め済", "2026-08");
        insertClosedMonthOtherLegalEntity(otherEngineerId, otherOrgId, "2026-08");

        // 法人B配下の外部レコード（締め済み月への更新）
        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-b-only-1")
                .engineerId(otherEngineerId)
                .workDate(LocalDate.of(2026, 8, 3))
                .updatedAt("2026-08-11T03:00:00Z")
                .build());

        // HR-Aが先にpull → 法人Bのレコードはscope外skip、法人Bのcursorは進まない
        authenticate(93101L, "HR");
        AttendanceSyncResultDto first = attendanceSyncService.syncPull("2026-08");
        assertTrue(first.isSuccess());
        assertEquals(0, first.getRejectedCount(), "HR-Aは法人Bの締め済み更新を拒否しない");
        List<String> cursorB = jdbcTemplate.queryForList(
                "SELECT config_value FROM m_system_config WHERE config_key = 'attendance.sync.freee.cursor.le.72002'",
                String.class);
        assertTrue(cursorB.isEmpty(), "法人Bのcursorは進んでいない（行が存在しない）");

        // HR-Bが後続pull → 法人B配下の締め済み拒否が実行される
        authenticate(93102L, "HR");
        AttendanceSyncResultDto second = attendanceSyncService.syncPull("2026-08");
        assertTrue(second.isSuccess());
        assertEquals(1, second.getRejectedCount(), "HR-Bは自法人の締め済み更新を拒否できる");
        assertEquals(1, second.getPulledCount(), "法人Bのcursorが進んでいないので再取得できる");
    }

    private long otherOrgIdOf(long otherEngineerId) {
        return jdbcTemplate.queryForObject(
                "SELECT organization_id FROM t_engineer WHERE id = ?", Long.class, otherEngineerId);
    }

    @Test
    void pushは承認締め済み月だけを冪等送信し_重複送信で外部1件() {
        authenticate(93001L, "管理者");
        insertMonth("承認済", "2026-08");
        insertMonth("入力中", "2026-07");

        AttendanceSyncResultDto first = attendanceSyncService.syncPush("2026-08");
        assertTrue(first.isSuccess());
        assertEquals(1, first.getPushedCount(), "承認済み月1件だけ送信");
        assertEquals(0, first.getRejectedCount());

        AttendanceSyncResultDto second = attendanceSyncService.syncPush("2026-08");
        assertTrue(second.isSuccess());
        assertEquals(0, second.getPushedCount());
        assertEquals(1, second.getDuplicateSkippedCount(), "同一payloadは外部1件（冪等キーで重複判定）");
    }

    @Test
    void pullは締め済み月への外部更新を拒否してfindingにする() {
        authenticate(93001L, "管理者");
        insertMonth("締め済", "2026-08");
        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-overwrite-1")
                .engineerId(engineerId)
                .workDate(LocalDate.of(2026, 8, 3))
                .clockIn(LocalTime.of(9, 0))
                .clockOut(LocalTime.of(23, 0))
                .breakMinutes(60)
                .regularMinutes(480)
                .overtimeMinutes(360)
                .holidayMinutes(0)
                .lateNightMinutes(60)
                .workType("通常")
                .updatedAt("2026-08-11T01:00:00Z")
                .build());

        AttendanceSyncResultDto result = attendanceSyncService.syncPull("2026-08");
        assertTrue(result.isSuccess());
        assertEquals(1, result.getPulledCount());
        assertEquals(1, result.getRejectedCount(), "締め済み月への外部更新は拒否");

        // finding: t_overtime_followupにEXT_OVERWRITE_REJECTEDが永続化される
        OvertimeFollowup finding = overtimeFollowupMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<OvertimeFollowup>()
                        .eq(OvertimeFollowup::getEngineerId, engineerId)
                        .eq(OvertimeFollowup::getPeriodMonth, LocalDate.of(2026, 8, 1))
                        .eq(OvertimeFollowup::getWarningCode, "EXT_OVERWRITE_REJECTED"));
        assertNotNull(finding, "拒否はfindingとして永続化される");
        assertEquals("未対応", finding.getStatus());

        // 外部レコードは登録されない（read-only照合。source='freee'行を作らない）
        assertEquals(0, employeeAttendanceMapper.selectCount(null));

        // 同じcursorで再実行しても拒否は冪等（UNIQUE）
        AttendanceSyncResultDto again = attendanceSyncService.syncPull("2026-08");
        assertEquals(0, again.getPulledCount(), "cursor以降が無ければ取得0件");
    }

    @Test
    void pullは入力中月の外部レコードを照合に使うがDBへ登録しない() {
        authenticate(93001L, "管理者");
        insertMonth("入力中", "2026-08");
        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-ok-1")
                .engineerId(engineerId)
                .workDate(LocalDate.of(2026, 8, 3))
                .clockIn(LocalTime.of(9, 0))
                .clockOut(LocalTime.of(18, 0))
                .breakMinutes(60)
                .regularMinutes(480)
                .updatedAt("2026-08-11T01:00:00Z")
                .build());

        AttendanceSyncResultDto result = attendanceSyncService.syncPull("2026-08");
        assertTrue(result.isSuccess());
        assertEquals(1, result.getPulledCount());
        assertEquals(0, result.getRejectedCount(), "入力中月は拒否しない");
        assertEquals(0, employeeAttendanceMapper.selectCount(null), "照合に使うだけでDB登録しない");
        assertNotNull(result.getCursor());
        assertEquals("2026-08-11T01:00:00Z", result.getCursor());
        // R5-P2-02: 照合の実体（本システムに該当日次なし→unmatched）
        assertEquals(1, result.getUnmatchedCount());
    }

    @Test
    void pullは外部レコードを本システム日次と照合して一致と差異を集計する() {
        authenticate(93001L, "管理者");
        insertMonth("入力中", "2026-08");
        // 本システム日次: 08-03 09:00-18:00 break60 reg480
        jdbcTemplate.update("INSERT INTO t_employee_attendance (engineer_id, legal_entity_id, organization_id, work_date, "
                + "clock_in, clock_out, break_minutes, regular_minutes, overtime_minutes, holiday_minutes, late_night_minutes, "
                + "work_type, source, status) "
                + "VALUES (?, 72001, ?, '2026-08-03', '09:00', '18:00', 60, 480, 0, 0, 0, '通常', 'manual', '入力中')",
                engineerId, organizationId);

        // 外部レコード1: 本システムと一致
        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-match-1")
                .engineerId(engineerId)
                .workDate(LocalDate.of(2026, 8, 3))
                .clockIn(LocalTime.of(9, 0))
                .clockOut(LocalTime.of(18, 0))
                .breakMinutes(60)
                .regularMinutes(480)
                .updatedAt("2026-08-11T01:00:00Z")
                .build());
        // 外部レコード2: 差異あり（残業60分多い）
        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-diff-1")
                .engineerId(engineerId)
                .workDate(LocalDate.of(2026, 8, 3))
                .clockIn(LocalTime.of(9, 0))
                .clockOut(LocalTime.of(19, 0))
                .breakMinutes(60)
                .regularMinutes(480)
                .overtimeMinutes(60)
                .updatedAt("2026-08-11T02:00:00Z")
                .build());
        // 外部レコード3: 本システムに該当日次なし
        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-unmatch-1")
                .engineerId(engineerId)
                .workDate(LocalDate.of(2026, 8, 4))
                .updatedAt("2026-08-11T03:00:00Z")
                .build());

        AttendanceSyncResultDto result = attendanceSyncService.syncPull("2026-08");
        assertTrue(result.isSuccess());
        assertEquals(3, result.getPulledCount());
        assertEquals(1, result.getMatchedCount(), "一致1件");
        assertEquals(1, result.getDiffCount(), "差異1件");
        assertEquals(1, result.getUnmatchedCount(), "該当なし1件");
        assertEquals(2, result.getDifferences().size(), "差異サンプルは2件（diff＋unmatch）");
        assertEquals("ext-diff-1", result.getDifferences().get(0).getSourceExternalId());
        // 照合はread-only: 本システム日次（manual）は1件のまま、外部レコードは登録されない
        assertEquals(1, employeeAttendanceMapper.selectCount(null),
                "本システム日次1件のみ（外部レコードはDB登録されない）");
    }

    @Test
    void pullはtimezone設定でzoneなしupdated_atを正規化する() {
        systemConfigService.put("attendance.sync.timezone", "UTC", "test");
        authenticate(93001L, "管理者");
        insertMonth("入力中", "2026-08");
        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-tz-1")
                .engineerId(engineerId)
                .workDate(LocalDate.of(2026, 8, 3))
                .updatedAt("2026-08-11T10:00:00")
                .build());

        attendanceSyncService.syncPull("2026-08");
        String cursor = jdbcTemplate.queryForObject(
                "SELECT config_value FROM m_system_config WHERE config_key = 'attendance.sync.freee.cursor.le.72001'",
                String.class);
        assertEquals("2026-08-11T10:00:00Z", cursor, "zoneなしupdated_atはtenant timezone（UTC）で解釈される");
    }

    @Test
    void pullはcursorを保存し_再実行で差分だけ取得する() {
        authenticate(93001L, "管理者");
        insertMonth("入力中", "2026-08");
        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-c1")
                .engineerId(engineerId)
                .workDate(LocalDate.of(2026, 8, 3))
                .updatedAt("2026-08-10T01:00:00Z")
                .build());

        attendanceSyncService.syncPull("2026-08");
        String cursor = jdbcTemplate.queryForObject(
                "SELECT config_value FROM m_system_config WHERE config_key = 'attendance.sync.freee.cursor.le.72001'",
                String.class);
        assertNotNull(cursor);
        assertEquals("2026-08-10T01:00:00Z", cursor);

        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-c2")
                .engineerId(engineerId)
                .workDate(LocalDate.of(2026, 8, 4))
                .updatedAt("2026-08-12T01:00:00Z")
                .build());
        AttendanceSyncResultDto second = attendanceSyncService.syncPull("2026-08");
        assertEquals(1, second.getPulledCount(), "cursor以降の差分だけ取得");
        assertEquals("2026-08-12T01:00:00Z", second.getCursor());
    }

    @Test
    void HRは法人scope内の月だけを送信する() {
        jdbcTemplate.update("INSERT INTO sys_user (id, username, password, real_name, role, status) "
                + "VALUES (93101, 'hr-t072', 'x', 'HR要員', 'HR', 1)");
        authenticate(93101L, "HR");
        // HRに法人72001を紐付ける
        jdbcTemplate.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) "
                + "VALUES (93101, ?, 1, '2026-01-01', 0)", organizationId);
        insertMonth("承認済", "2026-08");

        AttendanceSyncResultDto result = attendanceSyncService.syncPush("2026-08");
        assertTrue(result.isSuccess());
        assertEquals(1, result.getPushedCount());
    }

    @Test
    void 営業は同期APIを拒否される() {
        authenticate(93201L, "営業");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> attendanceSyncService.syncPush("2026-08"));
        assertEquals(403, ex.getCode());
    }

    @Test
    void csv出力は承認締め済み月の勤怠をBOM付きUTF8で返す() {
        authenticate(93001L, "管理者");
        insertMonth("承認済", "2026-08");
        jdbcTemplate.update("INSERT INTO t_employee_attendance (engineer_id, legal_entity_id, organization_id, work_date, "
                + "clock_in, clock_out, break_minutes, regular_minutes, overtime_minutes, holiday_minutes, late_night_minutes, "
                + "work_type, source, status) "
                + "VALUES (?, 72001, ?, '2026-08-03', '09:00', '18:00', 60, 480, 0, 0, 0, '通常', 'manual', '入力中')",
                engineerId, organizationId);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        attendanceSyncService.exportCsv("2026-08", out);
        String csv = out.toString(StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFF"), "UTF-8 BOM付き");
        assertTrue(csv.contains("要員ID"));
        assertTrue(csv.contains(String.valueOf(engineerId)));
        assertTrue(csv.contains("2026-08-03"));
    }

    @Test
    void csv出力はmaxRows超過でBusinessException() {
        authenticate(93001L, "管理者");
        insertMonth("承認済", "2026-08");
        jdbcTemplate.update("INSERT INTO t_employee_attendance (engineer_id, legal_entity_id, organization_id, work_date, "
                + "clock_in, clock_out, break_minutes, regular_minutes, overtime_minutes, holiday_minutes, late_night_minutes, "
                + "work_type, source, status) "
                + "VALUES (?, 72001, ?, '2026-08-03', '09:00', '18:00', 60, 480, 0, 0, 0, '通常', 'manual', '入力中')",
                engineerId, organizationId);
        jdbcTemplate.update("INSERT INTO t_employee_attendance (engineer_id, legal_entity_id, organization_id, work_date, "
                + "clock_in, clock_out, break_minutes, regular_minutes, overtime_minutes, holiday_minutes, late_night_minutes, "
                + "work_type, source, status) "
                + "VALUES (?, 72001, ?, '2026-08-04', '09:00', '18:00', 60, 480, 0, 0, 0, '通常', 'manual', '入力中')",
                engineerId, organizationId);

        Object previous = ReflectionTestUtils.getField(attendanceSyncService, "configuredMaxRows");
        try {
            ReflectionTestUtils.setField(attendanceSyncService, "configuredMaxRows", 1);
            BusinessException ex = assertThrows(BusinessException.class,
                    () -> attendanceSyncService.exportCsv("2026-08", new ByteArrayOutputStream()));
            assertEquals("error.export.maxRows", ex.getMessageKey());
            assertEquals(400, ex.getCode());
        } finally {
            ReflectionTestUtils.setField(attendanceSyncService, "configuredMaxRows", previous);
        }
    }

    @Test
    void lastResultは実行結果を返す() {
        authenticate(93001L, "管理者");
        insertMonth("承認済", "2026-08");
        attendanceSyncService.syncPush("2026-08");
        AttendanceSyncResultDto last = attendanceSyncService.lastResult();
        assertNotNull(last);
        assertEquals("mock", last.getProvider());
        assertEquals(1, last.getPushedCount());
    }

    @Test
    void 本番で模擬連携のままでは送信も照合取得もできない_1180() {
        authenticate(93002L, "管理者");
        insertMonth("承認済", "2026-08");
        Object previous = ReflectionTestUtils.getField(attendanceSyncService, "environment");
        try {
            // prod profileを有効化したEnvironmentへ差し替える
            org.springframework.mock.env.MockEnvironment prod =
                    new org.springframework.mock.env.MockEnvironment();
            prod.setActiveProfiles("prod");
            ReflectionTestUtils.setField(attendanceSyncService, "environment", prod);

            assertTrue(attendanceSyncService.mockBlockedInProduction());
            assertFalse(attendanceSyncService.providerAvailable());
            BusinessException push = assertThrows(BusinessException.class,
                    () -> attendanceSyncService.syncPush("2026-08"));
            assertEquals("error.attendance.sync.mockInProduction", push.getMessage());
            BusinessException pull = assertThrows(BusinessException.class,
                    () -> attendanceSyncService.syncPull("2026-08"));
            assertEquals("error.attendance.sync.mockInProduction", pull.getMessage());
            // CSV出力は模擬連携でも利用できる（fallback経路を塞がない）
            ByteArrayOutputStream csv = new ByteArrayOutputStream();
            attendanceSyncService.exportCsv("2026-08", csv);
            assertTrue(csv.size() > 0);
        } finally {
            ReflectionTestUtils.setField(attendanceSyncService, "environment", previous);
        }
        assertFalse(attendanceSyncService.mockBlockedInProduction());
    }

    @Test
    void pullの拒否通知は管理者と同一法人のHRだけに届き所属なしや別法人や別tenantには届かない() {
        long otherEngineerId = insertEngineerOtherLegalEntity();
        long otherOrgId = otherOrgIdOf(otherEngineerId);
        jdbcTemplate.update("INSERT INTO sys_user (id, tenant_id, username, password, real_name, role, status) VALUES "
                + "(93401, 'default', 'sync-admin', 'x', '管理者', '管理者', 1), "
                + "(93402, 'default', 'sync-hr-a', 'x', 'HR-A', 'HR', 1), "
                + "(93403, 'default', 'sync-hr-b', 'x', 'HR-B', 'HR', 1), "
                + "(93404, 'default', 'sync-hr-none', 'x', 'HR-なし', 'HR', 1), "
                + "(93405, 'other-tenant', 'sync-hr-other-t', 'x', 'HR-別tenant', 'HR', 1)");
        jdbcTemplate.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, deleted_flag) VALUES "
                + "(93402, ?, 1, '2026-01-01', 0), "
                + "(93403, ?, 1, '2026-01-01', 0), "
                + "(93405, ?, 1, '2026-01-01', 0)", organizationId, otherOrgId, organizationId);

        insertMonth("締め済", "2026-08");
        mockAttendanceProvider.seedExternalRecord(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-notify-a-1")
                .engineerId(engineerId)
                .workDate(LocalDate.of(2026, 8, 3))
                .updatedAt("2026-08-11T01:00:00Z")
                .build());

        authenticate(93401L, "管理者");
        AttendanceSyncResultDto result = attendanceSyncService.syncPull("2026-08");
        assertEquals(1, result.getRejectedCount());

        List<Long> recipients = jdbcTemplate.queryForList(
                "SELECT recipient_user_id FROM t_notification WHERE type = 'ATT_SYNC_REJECTED' "
                        + "AND link_url = ? AND recipient_user_id IN (93401, 93402, 93403, 93404, 93405) "
                        + "ORDER BY recipient_user_id",
                Long.class, com.ses.common.constant.NotificationLinks.attendance("2026-08", engineerId));
        assertEquals(List.of(93401L, 93402L), recipients);
    }

    @Test
    void pushは403で残りの人を送らずに止め_送れていない人を結果に出す_1711() {
        authenticate(93001L, "管理者");
        insertMonth("承認済", "2026-08");
        // 2人目の承認済み月
        String name2 = "T072C-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status, organization_id) VALUES ('default', ?, '正社員', 'Bench', ?)",
                name2, organizationId);
        long engineerId2 = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = ?", Long.class, name2);
        AttendanceMonth second = new AttendanceMonth();
        second.setEngineerId(engineerId2);
        second.setLegalEntityId(72001L);
        second.setOrganizationId(organizationId);
        second.setWorkMonth(LocalDate.parse("2026-08-01"));
        second.setScheduledMinutes(14400);
        second.setWorkedMinutes(9600);
        second.setRegularMinutes(8640);
        second.setOvertimeMinutes(960);
        second.setHolidayMinutes(0);
        second.setLateNightMinutes(120);
        second.setLeaveMinutes(0);
        second.setStatus("承認済");
        second.setVersion(0);
        attendanceMonthMapper.insert(second);

        // 1人目で403（利用制限の可能性）になるproviderへ差し替える
        java.util.concurrent.atomic.AtomicInteger pushCalls = new java.util.concurrent.atomic.AtomicInteger();
        com.ses.service.attendance.AttendanceProvider failing =
                new com.ses.service.attendance.AttendanceProvider() {
                    @Override public String source() { return "mock"; }
                    @Override public boolean available() { return true; }
                    @Override public boolean pushMonthly(
                            com.ses.dto.attendance.sync.AttendanceMonthlyPayload payload,
                            String idempotencyKey, String correlationId) {
                        pushCalls.incrementAndGet();
                        throw BusinessException.of(429, "error.payroll.rateLimitSuspected");
                    }
                    @Override public java.util.List<ExternalAttendanceRecord> fetchUpdatedSince(String cursor) {
                        return java.util.List.of();
                    }
                };
        Object originalProviders = ReflectionTestUtils.getField(attendanceSyncService, "providers");
        ReflectionTestUtils.setField(attendanceSyncService, "providers", java.util.List.of(failing));
        try {
            AttendanceSyncResultDto result = attendanceSyncService.syncPush("2026-08");
            assertEquals(1, pushCalls.get(), "403の後は残りの人を送らない");
            assertEquals(0, result.getPushedCount());
            assertFalse(result.isSuccess());
            assertTrue(result.getErrors().stream()
                            .anyMatch(e -> e.contains("error.payroll.rateLimitSuspected")),
                    "制限の理由が結果に出る: " + result.getErrors());
            // 送れていない人は失敗にせず未完了のまま残し、抑制の約10分を待って続ける
            var persons = attendanceSyncService.persons("2026-08", "push");
            assertEquals(2, persons.size());
            assertTrue(persons.stream().allMatch(person -> "PENDING".equals(person.getStatus())),
                    "2人とも未完了のまま残る: " + persons);
            var run = attendanceSyncService.latestRuns("2026-08").stream()
                    .filter(r -> "push".equals(r.getDirection())).findFirst().orElseThrow();
            assertEquals("WAITING", run.getStatus());
            assertTrue(run.getNextAttemptAt().isAfter(java.time.LocalDateTime.now().plusSeconds(500)),
                    "60秒で空振りせず抑制の約10分を待つ: " + run.getNextAttemptAt());
        } finally {
            ReflectionTestUtils.setField(attendanceSyncService, "providers", originalProviders);
        }
    }
}
