package com.ses.attendance;

import com.ses.entity.AttendanceMonth;
import com.ses.entity.Engineer;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.attendance.AttendanceDiscrepancyService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1689 / PR #1702 review 高2: 差異確認の初回保存が重なっても、別要員は両方残り、
 * 同じ要員・月は1行に収まること。保存は INSERT ... ON DUPLICATE KEY UPDATE の
 * 1文（UPDATE 0件→INSERT は実MySQLでgap lockデッドロックになる。実MySQL側の
 * 回帰は ConcurrentUpdate1687To1689MySqlTest）。
 *
 * <p>別threadのcommit可視性が要るため @Transactional にせず、専用H2 DBと
 * 明示cleanupで隔離する（TestIsolationAuditTest のallowlist登録済み）。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.datasource.url=jdbc:h2:mem:attendance-discrepancy-1689-test;DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;MODE=MySQL")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AttendanceDiscrepancyFirstSave1689Test {

    @Autowired
    private AttendanceDiscrepancyService discrepancyService;
    @Autowired
    private EngineerMapper engineerMapper;
    @Autowired
    private AttendanceMonthMapper attendanceMonthMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final List<Long> engineerIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long engineerId : engineerIds) {
            jdbcTemplate.update(
                    "DELETE FROM t_attendance_discrepancy_confirmation WHERE engineer_id = ?", engineerId);
            jdbcTemplate.update("DELETE FROM t_attendance_month WHERE engineer_id = ?", engineerId);
            jdbcTemplate.update("DELETE FROM t_engineer_accounting_history WHERE engineer_id = ?", engineerId);
            jdbcTemplate.update("DELETE FROM t_engineer WHERE id = ?", engineerId);
        }
        engineerIds.clear();
        TenantTestSecurity.clear();
    }

    private long insertEngineerWithMonth(String name) {
        Engineer engineer = Engineer.builder().fullName(name)
                .employmentType("正社員").status("Bench").tenantId("default").build();
        engineerMapper.insert(engineer);
        jdbcTemplate.update("DELETE FROM t_engineer_accounting_history WHERE engineer_id = ?", engineer.getId());
        engineerIds.add(engineer.getId());
        AttendanceMonth month = new AttendanceMonth();
        month.setEngineerId(engineer.getId());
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
        return engineer.getId();
    }

    private void confirmInParallel(long userA, long engineerA, String reasonA,
                                   long userB, long engineerB, String reasonB) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<?> a = executor.submit(() -> {
                TenantTestSecurity.bindAs(userA, String.valueOf(userA), "default", "管理者");
                start.await();
                discrepancyService.confirm(engineerA, "2026-08", reasonA);
                return null;
            });
            Future<?> b = executor.submit(() -> {
                TenantTestSecurity.bindAs(userB, String.valueOf(userB), "default", "管理者");
                start.await();
                discrepancyService.confirm(engineerB, "2026-08", reasonB);
                return null;
            });
            start.countDown();
            a.get(60, TimeUnit.SECONDS);
            b.get(60, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }
    }

    private List<Map<String, Object>> confirmationRows() {
        return jdbcTemplate.queryForList(
                "SELECT engineer_id, reason, confirmed_by, confirmed_at, created_at, updated_at "
                        + "FROM t_attendance_discrepancy_confirmation ORDER BY engineer_id");
    }

    @Test
    void 別要員の初回確認を同時に保存しても両方残る() throws Exception {
        long engineer1 = insertEngineerWithMonth("差異同時要員1-" + System.nanoTime());
        long engineer2 = insertEngineerWithMonth("差異同時要員2-" + System.nanoTime());

        confirmInParallel(94101L, engineer1, "要員1の理由", 94102L, engineer2, "要員2の理由");

        List<Map<String, Object>> rows = confirmationRows();
        assertEquals(2, rows.size(), "どちらも成功し、2件とも残る");
        assertEquals("要員1の理由", rows.get(0).get("REASON"));
        assertEquals("要員2の理由", rows.get(1).get("REASON"));
    }

    @Test
    void 同じ要員月の初回確認を同時に保存しても1行に収まる() throws Exception {
        long engineer = insertEngineerWithMonth("差異同時同要員-" + System.nanoTime());

        confirmInParallel(94111L, engineer, "Aの理由", 94112L, engineer, "Bの理由");

        List<Map<String, Object>> rows = confirmationRows();
        assertEquals(1, rows.size(), "同じ要員・月は1行のまま");
        assertTrue(List.of("Aの理由", "Bの理由").contains(rows.get(0).get("REASON")),
                "後勝ちの理由が残る: " + rows.get(0).get("REASON"));
    }
}
