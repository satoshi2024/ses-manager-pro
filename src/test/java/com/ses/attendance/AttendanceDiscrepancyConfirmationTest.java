package com.ses.attendance;

import com.ses.dto.attendance.discrepancy.AttendanceDiscrepancyDto;
import com.ses.entity.AttendanceMonth;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.attendance.AttendanceDiscrepancyService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1689: 差異確認は専用表（tenant×要員×月で1行）に保存され、別要員の確認が
 * 互いを消さないこと。旧JSON（attendance.discrepancy.confirmed）は読み書きしない。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@Sql("/sql/engineer-schema-h2.sql")
class AttendanceDiscrepancyConfirmationTest {

    @Autowired
    private AttendanceDiscrepancyService discrepancyService;
    @Autowired
    private AttendanceMonthMapper attendanceMonthMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private long organizationId;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        TenantTestSecurity.bindAs(94001L, "94001", "default", "管理者");
        String code = "T1689-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 73001, ?, ?, '部門', '2026-01-01', '有効')", code, code);
        organizationId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    private long insertEngineerWithMonth(String name) {
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status, organization_id) "
                + "VALUES ('default', ?, '正社員', 'Bench', ?)", name, organizationId);
        long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = ?", Long.class, name);
        AttendanceMonth month = new AttendanceMonth();
        month.setEngineerId(engineerId);
        month.setLegalEntityId(73001L);
        month.setOrganizationId(organizationId);
        month.setWorkMonth(LocalDate.of(2026, 8, 1));
        month.setScheduledMinutes(14400);
        month.setWorkedMinutes(24000);
        month.setRegularMinutes(24000);
        month.setOvertimeMinutes(0);
        month.setHolidayMinutes(0);
        month.setLateNightMinutes(0);
        month.setLeaveMinutes(0);
        month.setStatus("締め済");
        month.setVersion(0);
        attendanceMonthMapper.insert(month);
        return engineerId;
    }

    private List<Map<String, Object>> confirmationRows() {
        return jdbcTemplate.queryForList(
                "SELECT tenant_id, engineer_id, work_month, reason, confirmed_by, confirmed_at "
                        + "FROM t_attendance_discrepancy_confirmation ORDER BY engineer_id");
    }

    @Test
    void 別々の要員の確認は両方残る() {
        long engineer1 = insertEngineerWithMonth("差異確認要員1-" + System.nanoTime());
        long engineer2 = insertEngineerWithMonth("差異確認要員2-" + System.nanoTime());

        discrepancyService.confirm(engineer1, "2026-08", "要員1の理由");
        discrepancyService.confirm(engineer2, "2026-08", "要員2の理由");

        List<Map<String, Object>> rows = confirmationRows();
        assertEquals(2, rows.size(), "2件とも専用表に残る");
        assertEquals("要員1の理由", rows.get(0).get("REASON"));
        assertEquals("要員2の理由", rows.get(1).get("REASON"));

        AttendanceDiscrepancyDto dto = discrepancyService.list("2026-08");
        assertEquals(2, dto.getItems().size());
        assertTrue(dto.getItems().stream().allMatch(AttendanceDiscrepancyDto.Item::isConfirmed));
    }

    @Test
    void 同じ要員月の再確認は理由と確認者を更新する() {
        long engineer1 = insertEngineerWithMonth("差異再確認要員-" + System.nanoTime());
        discrepancyService.confirm(engineer1, "2026-08", "最初の理由");
        TenantTestSecurity.bindAs(94002L, "94002", "default", "管理者");
        discrepancyService.confirm(engineer1, "2026-08", "直した理由");

        List<Map<String, Object>> rows = confirmationRows();
        assertEquals(1, rows.size(), "同じ要員・月は1行のまま");
        assertEquals("直した理由", rows.get(0).get("REASON"));
        assertEquals(94002L, ((Number) rows.get(0).get("CONFIRMED_BY")).longValue());
    }

    @Test
    void 旧JSONが壊れていても確認は保存でき旧値は変わらない() {
        long engineer1 = insertEngineerWithMonth("差異旧JSON要員-" + System.nanoTime());
        jdbcTemplate.update("DELETE FROM m_system_config WHERE config_key = 'attendance.discrepancy.confirmed'");
        jdbcTemplate.update("INSERT INTO m_system_config (config_key, config_value, description) "
                + "VALUES ('attendance.discrepancy.confirmed', '{broken json', '旧JSON')");

        discrepancyService.confirm(engineer1, "2026-08", "壊れた旧JSONでも保存できる");

        assertEquals(1, confirmationRows().size());
        String legacy = jdbcTemplate.queryForObject(
                "SELECT config_value FROM m_system_config WHERE config_key = 'attendance.discrepancy.confirmed'",
                String.class);
        assertEquals("{broken json", legacy, "旧JSONは読み書きされず元のまま残る");
        AttendanceDiscrepancyDto dto = discrepancyService.list("2026-08");
        assertTrue(dto.getItems().get(0).isConfirmed());
        assertEquals("壊れた旧JSONでも保存できる", dto.getItems().get(0).getReason());
    }
}
