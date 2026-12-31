package com.ses.service;

import com.ses.common.exception.BusinessException;
import com.ses.dto.file.StoredFile;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.SystemConfig;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.service.attendance.AttendanceDiscrepancyService;
import com.ses.service.impl.ProposalServiceImpl;
import com.ses.service.skillsheet.SkillSheetGenerator;
import com.ses.test.SharedMySqlTestContainer;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * #1687〜#1689 の同時実行を実MySQL・複数接続で確かめる。
 *
 * <ul>
 *   <li>#1687: 生成を止めた間に別transactionが成約・編集をcommitしても、出力は
 *       skill_sheet_pathだけを書き、成約・単価・メール文・備考が残る。</li>
 *   <li>#1688: 同じ項目を同じexpectedValueで同時に保存すると片方だけ成功し他方は409。
 *       別々の項目なら両方成功する。</li>
 *   <li>#1689: 記録が無い状態から別要員の確認を同時に保存しても2件とも残る。
 *       同じ要員・月の同時初回保存も1行に収まる。</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("mysql")
class ConcurrentUpdate1687To1689MySqlTest {

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        SharedMySqlTestContainer.registerMigratedDatabase(registry, "concurrent_1687_1689");
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ProposalServiceImpl proposalService;
    @Autowired
    private SystemConfigService systemConfigService;
    @Autowired
    private AttendanceDiscrepancyService discrepancyService;
    @Autowired
    private AttendanceMonthMapper attendanceMonthMapper;

    @MockitoBean
    private SkillSheetGenerator skillSheetGenerator;
    @MockitoBean
    private FileStorageService fileStorageService;

    private long insertEngineer(String name) {
        jdbc.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status) "
                + "VALUES ('default', ?, '正社員', 'Bench')", name);
        return jdbc.queryForObject("SELECT id FROM t_engineer WHERE full_name = ?", Long.class, name);
    }

    @Test
    void 生成中に成約がcommitされても出力は状態を戻さない() throws Exception {
        String suffix = String.valueOf(System.nanoTime());
        long engineerId = insertEngineer("競合出力要員" + suffix);
        jdbc.update("INSERT INTO m_customer (company_name) VALUES (?)", "競合出力顧客" + suffix);
        long customerId = jdbc.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = ?", Long.class, "競合出力顧客" + suffix);
        jdbc.update("INSERT INTO t_project (project_name, customer_id) VALUES (?, ?)",
                "競合出力案件" + suffix, customerId);
        long projectId = jdbc.queryForObject(
                "SELECT id FROM t_project WHERE project_name = ?", Long.class, "競合出力案件" + suffix);
        jdbc.update("INSERT INTO t_proposal (engineer_id, project_id, status, proposed_unit_price, "
                + "proposal_email_text, remarks) VALUES (?, ?, '結果待ち', 500000, '旧メール文', '旧備考')",
                engineerId, projectId);
        long proposalId = jdbc.queryForObject(
                "SELECT id FROM t_proposal WHERE engineer_id = ? AND project_id = ?",
                Long.class, engineerId, projectId);

        CountDownLatch generationStarted = new CountDownLatch(1);
        CountDownLatch releaseGeneration = new CountDownLatch(1);
        when(skillSheetGenerator.generatePdf(anyLong(), any())).thenAnswer(invocation -> {
            generationStarted.countDown();
            if (!releaseGeneration.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("生成解放待ちがタイムアウト");
            }
            return new byte[]{1, 2, 3};
        });
        StoredFile stored = new StoredFile();
        stored.setStoredName("skillsheet-concurrent-" + suffix + ".pdf");
        when(fileStorageService.store(any(byte[].class), any(), any())).thenReturn(stored);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<String> export = executor.submit(() -> {
                TenantTestSecurity.bindAs(95001L, "95001", "default", "管理者");
                try {
                    return proposalService.exportAndSaveSkillSheet(proposalId, false, null, "PDF");
                } finally {
                    TenantTestSecurity.clear();
                }
            });
            assertTrue(generationStarted.await(30, TimeUnit.SECONDS), "生成が始まる");
            // 別transaction（autocommit）で成約＋編集をcommitする
            jdbc.update("UPDATE t_proposal SET status = '成約', proposed_unit_price = 600000, "
                    + "proposal_email_text = '新メール文', remarks = '新備考', closed_at = NOW() WHERE id = ?",
                    proposalId);
            releaseGeneration.countDown();
            assertEquals(stored.getStoredName(), export.get(30, TimeUnit.SECONDS));
        } finally {
            releaseGeneration.countDown();
            executor.shutdownNow();
        }

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, proposed_unit_price, proposal_email_text, remarks, skill_sheet_path "
                        + "FROM t_proposal WHERE id = ?", proposalId);
        assertEquals("成約", row.get("status"), "成約が古い状態へ戻らない");
        assertEquals(600000, ((Number) row.get("proposed_unit_price")).intValue());
        assertEquals("新メール文", row.get("proposal_email_text"));
        assertEquals("新備考", row.get("remarks"));
        assertEquals(stored.getStoredName(), row.get("skill_sheet_path"));
    }

    private SystemConfig configRow(String key, String value, String expected) {
        SystemConfig c = new SystemConfig(key, value, null);
        c.setExpectedValue(expected);
        return c;
    }

    private String configValue(String key) {
        return jdbc.queryForObject(
                "SELECT config_value FROM m_system_config WHERE config_key = ?", String.class, key);
    }

    private List<Object> runConcurrently(Callable<Object> first, Callable<Object> second) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Object> f1 = executor.submit(() -> {
                barrier.await(30, TimeUnit.SECONDS);
                return first.call();
            });
            Future<Object> f2 = executor.submit(() -> {
                barrier.await(30, TimeUnit.SECONDS);
                return second.call();
            });
            return List.of(f1.get(60, TimeUnit.SECONDS), f2.get(60, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }

    private Object saveConfig(String key, String value, String expected) {
        try {
            systemConfigService.updateAll(List.of(configRow(key, value, expected)));
            return "OK";
        } catch (BusinessException e) {
            return e.getCode();
        }
    }

    @Test
    void 同じ設定項目の同時保存は片方だけ成功し他方は409() throws Exception {
        String suffix = String.valueOf(System.nanoTime());
        String base = "基準社名" + suffix;
        jdbc.update("UPDATE m_system_config SET config_value = ? WHERE config_key = 'company.name'", base);

        List<Object> results = runConcurrently(
                () -> saveConfig("company.name", "A社名" + suffix, base),
                () -> saveConfig("company.name", "B社名" + suffix, base));

        assertEquals(1, results.stream().filter("OK"::equals).count(), "片方だけ成功する: " + results);
        assertEquals(1, results.stream().filter(r -> Integer.valueOf(409).equals(r)).count(),
                "他方は409で競合を知らされる: " + results);
        assertTrue(List.of("A社名" + suffix, "B社名" + suffix).contains(configValue("company.name")),
                "成功した側の値が残る");
    }

    @Test
    void 別々の設定項目の同時保存は両方成功する() throws Exception {
        String suffix = String.valueOf(System.nanoTime());
        jdbc.update("UPDATE m_system_config SET config_value = ? WHERE config_key = 'company.name'",
                "基準社名" + suffix);
        jdbc.update("UPDATE m_system_config SET config_value = ? WHERE config_key = 'company.address'",
                "基準住所" + suffix);

        List<Object> results = runConcurrently(
                () -> saveConfig("company.name", "新社名" + suffix, "基準社名" + suffix),
                () -> saveConfig("company.address", "新住所" + suffix, "基準住所" + suffix));

        assertEquals(List.of("OK", "OK"), results);
        assertEquals("新社名" + suffix, configValue("company.name"));
        assertEquals("新住所" + suffix, configValue("company.address"));
    }

    private long insertEngineerWithMonth(String name) {
        long engineerId = insertEngineer(name);
        AttendanceMonth month = new AttendanceMonth();
        month.setEngineerId(engineerId);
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

    private Object confirmAs(long userId, long engineerId, String reason) {
        TenantTestSecurity.bindAs(userId, String.valueOf(userId), "default", "管理者");
        try {
            discrepancyService.confirm(engineerId, "2026-08", reason);
            return "OK";
        } finally {
            TenantTestSecurity.clear();
        }
    }

    @Test
    void 記録が無い状態から別要員の確認を同時保存しても両方残る() throws Exception {
        String suffix = String.valueOf(System.nanoTime());
        long engineer1 = insertEngineerWithMonth("競合確認要員1" + suffix);
        long engineer2 = insertEngineerWithMonth("競合確認要員2" + suffix);

        List<Object> results = runConcurrently(
                () -> confirmAs(95011L, engineer1, "要員1の理由"),
                () -> confirmAs(95012L, engineer2, "要員2の理由"));

        assertEquals(List.of("OK", "OK"), results);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT engineer_id, reason, confirmed_by FROM t_attendance_discrepancy_confirmation "
                        + "WHERE engineer_id IN (?, ?) ORDER BY engineer_id", engineer1, engineer2);
        assertEquals(2, rows.size(), "2件とも残る");
        assertEquals("要員1の理由", rows.get(0).get("reason"));
        assertEquals("要員2の理由", rows.get(1).get("reason"));
    }

    @Test
    void 同じ要員月の同時初回保存は一行に収まる() throws Exception {
        String suffix = String.valueOf(System.nanoTime());
        long engineer = insertEngineerWithMonth("競合確認同一要員" + suffix);

        List<Object> results = runConcurrently(
                () -> confirmAs(95021L, engineer, "Aの理由"),
                () -> confirmAs(95022L, engineer, "Bの理由"));

        assertEquals(List.of("OK", "OK"), results);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT reason FROM t_attendance_discrepancy_confirmation WHERE engineer_id = ?", engineer);
        assertEquals(1, rows.size(), "同じ要員・月は1行");
        assertTrue(List.of("Aの理由", "Bの理由").contains(rows.get(0).get("reason")));
    }
}
