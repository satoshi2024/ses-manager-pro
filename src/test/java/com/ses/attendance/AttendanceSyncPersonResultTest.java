package com.ses.attendance;

import com.ses.common.exception.BusinessException;
import com.ses.dto.attendance.sync.AttendanceMonthlyPayload;
import com.ses.dto.attendance.sync.AttendanceSyncPersonDto;
import com.ses.dto.attendance.sync.AttendanceSyncResultDto;
import com.ses.dto.attendance.sync.AttendanceSyncRunDto;
import com.ses.dto.attendance.sync.ExternalAttendanceRecord;
import com.ses.entity.AttendanceMonth;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.attendance.AttendanceProvider;
import com.ses.service.attendance.AttendanceSyncService;
import com.ses.service.attendance.AttendanceSyncServiceImpl;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #1714: 人ごと結果の保存・失敗した人だけの送り直し・同時実行の排他・送り直し要否。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AttendanceSyncPersonResultTest {

    @Autowired
    private AttendanceSyncService attendanceSyncService;
    @Autowired
    private AttendanceMonthMapper attendanceMonthMapper;
    @Autowired
    private SystemConfigService systemConfigService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private StubProvider stub;
    private Object originalProviders;
    private long organizationId;

    /** 失敗・タイムアウト・重複を人ごとに再現するprovider（sourceはmockとして選択させる）。 */
    static class StubProvider implements AttendanceProvider {
        final List<Long> pushCalls = new ArrayList<>();
        final List<Long> fetchCalls = new ArrayList<>();
        final Map<Long, RuntimeException> pushFailures = new HashMap<>();
        final Map<Long, RuntimeException> fetchFailures = new HashMap<>();
        final Map<Long, Boolean> pushAccepted = new HashMap<>();
        final Map<Long, Runnable> pushHooks = new HashMap<>();
        List<Long> pullTargets = List.of();
        final Map<Long, List<ExternalAttendanceRecord>> pullRecords = new HashMap<>();

        @Override
        public String source() {
            return "mock";
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public boolean pushMonthly(AttendanceMonthlyPayload payload, String idempotencyKey, String correlationId) {
            pushCalls.add(payload.getEngineerId());
            Runnable hook = pushHooks.get(payload.getEngineerId());
            if (hook != null) {
                hook.run();
            }
            RuntimeException failure = pushFailures.get(payload.getEngineerId());
            if (failure != null) {
                throw failure;
            }
            return pushAccepted.getOrDefault(payload.getEngineerId(), true);
        }

        @Override
        public List<ExternalAttendanceRecord> fetchUpdatedSince(String cursor) {
            return List.of();
        }

        @Override
        public List<Long> pullTargetEngineerIds() {
            return pullTargets;
        }

        @Override
        public List<ExternalAttendanceRecord> fetchForMonthEngineer(java.time.YearMonth month, String cursor,
                                                                    Long engineerId) {
            fetchCalls.add(engineerId);
            RuntimeException failure = fetchFailures.get(engineerId);
            if (failure != null) {
                throw failure;
            }
            return pullRecords.getOrDefault(engineerId, List.of());
        }
    }

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        systemConfigService.put("attendance.sync.provider", "mock", "test");
        stub = new StubProvider();
        originalProviders = ReflectionTestUtils.getField(attendanceSyncService, "providers");
        ReflectionTestUtils.setField(attendanceSyncService, "providers", List.of(stub));
        String code = "T1714-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_organization_unit (tenant_id, legal_entity_id, code, name, type, valid_from, status) "
                + "VALUES (1, 72001, ?, ?, '部門', '2026-01-01', '有効')", code, code);
        organizationId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
        TenantTestSecurity.bindAs(93001L, "93001", "default", "管理者");
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(attendanceSyncService, "providers", originalProviders);
        TenantTestSecurity.clear();
    }

    private long insertEngineerWithMonth(String status, String month) {
        String name = "T1714-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status, organization_id) "
                + "VALUES ('default', ?, '正社員', 'Bench', ?)", name, organizationId);
        long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = ?", Long.class, name);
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
        return engineerId;
    }

    private AttendanceSyncPersonDto person(long engineerId, String direction) {
        return attendanceSyncService.persons("2026-08", direction).stream()
                .filter(p -> p.getEngineerId() == engineerId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("人ごと結果がありません: " + engineerId));
    }

    @Test
    void 一部失敗しても成功が人ごとに残り_失敗と確認できていない人だけを送り直せる() {
        long ok = insertEngineerWithMonth("承認済", "2026-08");
        long failed = insertEngineerWithMonth("承認済", "2026-08");
        long unknown = insertEngineerWithMonth("承認済", "2026-08");
        stub.pushFailures.put(failed, BusinessException.of(400, "error.payroll.providerRejected"));
        // タイムアウト相当（freeeに反映されたか分からない）
        stub.pushFailures.put(unknown, BusinessException.of(503, "error.payroll.providerUnavailable"));

        AttendanceSyncResultDto result = attendanceSyncService.syncPush("2026-08");
        assertEquals(List.of(ok, failed, unknown), stub.pushCalls, "1人につき送信は1回だけ");
        assertFalse(result.isSuccess());
        assertEquals(1, result.getPushedCount());
        assertEquals(2, result.getErrors().size());

        // 画面を開き直しても人ごとの結果が見える
        assertEquals("SUCCEEDED", person(ok, "push").getStatus());
        assertNotNull(person(ok, "push").getSentAt());
        assertEquals("FAILED", person(failed, "push").getStatus());
        assertEquals("UNKNOWN", person(unknown, "push").getStatus());

        // 失敗した人だけを送り直す。確認できていなかった人はfreee側が同じ値（重複）で成功になる
        stub.pushFailures.clear();
        stub.pushAccepted.put(unknown, false);
        stub.pushCalls.clear();
        AttendanceSyncResultDto retry = attendanceSyncService.retryFailed("2026-08", "push");
        assertTrue(retry.isSuccess());
        assertEquals(List.of(failed, unknown), stub.pushCalls, "送信は失敗した2人分だけ");
        assertEquals(1, retry.getPushedCount());
        assertEquals(1, retry.getDuplicateSkippedCount(), "反映済みの人はPUTを重ねず成功");
        assertEquals("SUCCEEDED", person(failed, "push").getStatus());
        assertEquals("SUCCEEDED", person(unknown, "push").getStatus());
        assertEquals("DUPLICATE", person(unknown, "push").getOutcome());
    }

    @Test
    void 同じ法人月の同期が実行中なら断り_期限切れリースは引き継げる() {
        long engineerId = insertEngineerWithMonth("承認済", "2026-08");
        jdbcTemplate.update("INSERT INTO t_attendance_sync_lease "
                        + "(tenant_id, legal_entity_key, work_month, direction, run_id, lease_token, expires_at) "
                        + "VALUES ('default', 72001, '2026-08', 'push', NULL, 'other-token', "
                        + "DATEADD('MINUTE', 10, CURRENT_TIMESTAMP))");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> attendanceSyncService.syncPush("2026-08"));
        assertEquals(409, ex.getCode());
        assertEquals("error.attendance.sync.alreadyRunning", ex.getMessage());
        assertTrue(stub.pushCalls.isEmpty(), "実行中なら誰にも送らない");

        // 落ちた実行のリース（期限切れ）は引き継いで続きを進められる
        jdbcTemplate.update("UPDATE t_attendance_sync_lease SET expires_at = DATEADD('MINUTE', -1, CURRENT_TIMESTAMP) "
                + "WHERE tenant_id = 'default' AND legal_entity_key = 72001 AND work_month = '2026-08' AND direction = 'push'");
        AttendanceSyncResultDto result = attendanceSyncService.syncPush("2026-08");
        assertTrue(result.isSuccess());
        assertEquals(List.of(engineerId), stub.pushCalls);
    }

    @Test
    void 送信後に勤怠を直すと送り直しが必要と分かり_その人だけ送り直せる() {
        long engineerId = insertEngineerWithMonth("承認済", "2026-08");
        attendanceSyncService.syncPush("2026-08");
        assertFalse(person(engineerId, "push").isResendRequired());

        jdbcTemplate.update("UPDATE t_attendance_month SET worked_minutes = worked_minutes + 60, "
                + "overtime_minutes = overtime_minutes + 60 WHERE engineer_id = ?", engineerId);
        assertTrue(person(engineerId, "push").isResendRequired(), "送った後で値が変われば送り直しが必要");

        stub.pushCalls.clear();
        attendanceSyncService.retryFailed("2026-08", "push");
        assertEquals(List.of(engineerId), stub.pushCalls);
        assertFalse(person(engineerId, "push").isResendRequired());
    }

    @Test
    void 途中で止まって未完了の人が残っても_残りの人だけを続けられる() {
        long done = insertEngineerWithMonth("承認済", "2026-08");
        attendanceSyncService.syncPush("2026-08");
        assertEquals("SUCCEEDED", person(done, "push").getStatus());

        // アプリが止まった状態を再現する: 次の人の行が未完了のまま残っている
        long remaining = insertEngineerWithMonth("承認済", "2026-08");
        jdbcTemplate.update("INSERT INTO t_attendance_sync_person "
                        + "(tenant_id, legal_entity_id, engineer_id, work_month, direction, status, attempt_count) "
                        + "VALUES ('default', 72001, ?, '2026-08', 'push', 'PENDING', 0)", remaining);

        stub.pushCalls.clear();
        attendanceSyncService.retryFailed("2026-08", "push");
        assertEquals(List.of(remaining), stub.pushCalls, "送信済みの人には送らない");
        assertEquals("SUCCEEDED", person(remaining, "push").getStatus());
    }

    @Test
    void 取得で1人が500でもほかの人の分は保存される() {
        long failed = insertEngineerWithMonth("入力中", "2026-08");
        long ok = insertEngineerWithMonth("入力中", "2026-08");
        stub.pullTargets = List.of(failed, ok);
        stub.fetchFailures.put(failed, BusinessException.of(503, "error.payroll.providerUnavailable"));
        stub.pullRecords.put(ok, List.of(ExternalAttendanceRecord.builder()
                .sourceExternalId("ext-1714-ok")
                .engineerId(ok)
                .workDate(LocalDate.of(2026, 8, 3))
                .updatedAt("2026-08-11T01:00:00Z")
                .build()));

        AttendanceSyncResultDto result = attendanceSyncService.syncPull("2026-08");
        assertFalse(result.isSuccess());
        assertEquals(1, result.getPulledCount(), "成功した人の分は捨てない");
        assertEquals("FAILED", person(failed, "pull").getStatus());
        assertEquals("SUCCEEDED", person(ok, "pull").getStatus());
        assertEquals(1, person(ok, "pull").getPulledCount());

        stub.fetchFailures.clear();
        stub.fetchCalls.clear();
        AttendanceSyncResultDto retry = attendanceSyncService.retryFailed("2026-08", "pull");
        assertTrue(retry.isSuccess());
        assertEquals(List.of(failed), stub.fetchCalls, "取得し直すのは失敗した人だけ");
        assertEquals("SUCCEEDED", person(failed, "pull").getStatus());
    }

    private AttendanceSyncRunDto latestPushRun() {
        return attendanceSyncService.latestRuns("2026-08").stream()
                .filter(r -> "push".equals(r.getDirection()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("実行がありません"));
    }

    private void makeRunDue() {
        jdbcTemplate.update("UPDATE t_attendance_sync_run SET next_attempt_at = DATEADD('SECOND', -1, CURRENT_TIMESTAMP) "
                + "WHERE work_month = '2026-08' AND direction = 'push'");
    }

    @Test
    void 受付はすぐ返り_裏ジョブが最後まで進んで進み具合が見える_1715() {
        long a = insertEngineerWithMonth("承認済", "2026-08");
        long b = insertEngineerWithMonth("承認済", "2026-08");

        java.util.List<AttendanceSyncRunDto> runs = attendanceSyncService.enqueue("2026-08", "push", false);
        assertEquals(1, runs.size());
        assertEquals("PENDING", runs.get(0).getStatus());
        assertEquals(2, runs.get(0).getTotalCount());
        assertTrue(stub.pushCalls.isEmpty(), "受付の時点ではまだ送らない（画面はすぐ返る）");

        // 画面を閉じても裏で進む。開き直すと進み具合と人ごと結果が見える
        assertEquals(1, attendanceSyncService.processDueRuns(5));
        assertEquals(List.of(a, b), stub.pushCalls);
        AttendanceSyncRunDto done = latestPushRun();
        assertEquals("SUCCEEDED", done.getStatus());
        assertEquals(2, done.getDoneCount());
        assertEquals(0, done.getFailedCount());
        assertEquals("SUCCEEDED", person(a, "push").getStatus());
    }

    @Test
    void 再起動しても続きから進み_送信済みの人には送らない_1715() {
        long done = insertEngineerWithMonth("承認済", "2026-08");
        long remaining = insertEngineerWithMonth("承認済", "2026-08");
        attendanceSyncService.enqueue("2026-08", "push", false);
        // 1人目まで送ってアプリが止まった状態を再現する
        jdbcTemplate.update("UPDATE t_attendance_sync_person SET status = 'SUCCEEDED', outcome = 'PUSHED', "
                + "sent_at = CURRENT_TIMESTAMP WHERE engineer_id = ? AND direction = 'push'", done);
        jdbcTemplate.update("UPDATE t_attendance_sync_run SET status = 'RUNNING' WHERE work_month = '2026-08'");
        jdbcTemplate.update("UPDATE t_attendance_sync_lease SET expires_at = DATEADD('MINUTE', -1, CURRENT_TIMESTAMP) "
                + "WHERE work_month = '2026-08' AND direction = 'push'");

        assertEquals(1, attendanceSyncService.processDueRuns(5));
        assertEquals(List.of(remaining), stub.pushCalls, "送信済みの人には送らない");
        assertEquals("SUCCEEDED", latestPushRun().getStatus());
        assertEquals("SUCCEEDED", person(remaining, "push").getStatus());
    }

    @Test
    void 制限429で残りが止まり_RetryAfterの後に続く_1715() {
        long a = insertEngineerWithMonth("承認済", "2026-08");
        long b = insertEngineerWithMonth("承認済", "2026-08");
        stub.pushFailures.put(a, BusinessException.rateLimited("error.payroll.rateLimited", 120));
        attendanceSyncService.enqueue("2026-08", "push", false);

        attendanceSyncService.processDueRuns(5);
        assertEquals(List.of(a), stub.pushCalls, "制限に当たったら残りの人へ進まない");
        AttendanceSyncRunDto waiting = latestPushRun();
        assertEquals("WAITING", waiting.getStatus());
        assertNotNull(waiting.getNextAttemptAt());
        assertTrue(waiting.getNextAttemptAt().isAfter(java.time.LocalDateTime.now().plusSeconds(100)),
                "Retry-After: 120 の間止まる");
        assertEquals("PENDING", person(a, "push").getStatus(), "制限で止めた人は失敗にしない");

        // 時刻が来る前は進まない
        stub.pushFailures.clear();
        stub.pushCalls.clear();
        assertEquals(0, attendanceSyncService.processDueRuns(5));
        assertTrue(stub.pushCalls.isEmpty());

        makeRunDue();
        assertEquals(1, attendanceSyncService.processDueRuns(5));
        assertEquals(List.of(a, b), stub.pushCalls, "時刻が来たら続きから進む");
        assertEquals("SUCCEEDED", latestPushRun().getStatus());
    }

    @Test
    void 制限の可能性がある403は一度待ってから続け_待った後も403なら権限の誤りとして失敗にする_1715() {
        long a = insertEngineerWithMonth("承認済", "2026-08");
        long b = insertEngineerWithMonth("承認済", "2026-08");
        stub.pushFailures.put(a, BusinessException.of(403, "error.payroll.rateLimitSuspected"));
        attendanceSyncService.enqueue("2026-08", "push", false);

        attendanceSyncService.processDueRuns(5);
        assertEquals(List.of(a), stub.pushCalls, "403で残りの人へ進まない");
        assertEquals("WAITING", latestPushRun().getStatus());
        assertEquals("PENDING", person(a, "push").getStatus());

        // 待った後も403なら権限の誤り。残りを次々に送らず失敗にして終える
        makeRunDue();
        stub.pushCalls.clear();
        attendanceSyncService.processDueRuns(5);
        assertEquals(List.of(a), stub.pushCalls);
        assertEquals("FAILED", person(a, "push").getStatus());
        assertEquals("FAILED", person(b, "push").getStatus());
        assertEquals("FAILED", latestPushRun().getStatus());
    }

    @Test
    void 権限誤りが確定したら待機せず残りを失敗にして終える() {
        long a = insertEngineerWithMonth("承認済", "2026-08");
        long b = insertEngineerWithMonth("承認済", "2026-08");
        stub.pushFailures.put(a, BusinessException.of(403, "error.payroll.permissionDenied"));
        attendanceSyncService.enqueue("2026-08", "push", false);

        assertEquals(1, attendanceSyncService.processDueRuns(5));
        assertEquals(List.of(a), stub.pushCalls, "権限誤りの後は残りの人を送らない");
        AttendanceSyncRunDto done = latestPushRun();
        assertEquals("FAILED", done.getStatus(), "待機（WAITING）には入らない");
        assertNull(done.getNextAttemptAt());
        assertEquals("FAILED", person(a, "push").getStatus());
        assertEquals("FAILED", person(b, "push").getStatus());

        stub.pushCalls.clear();
        assertEquals(0, attendanceSyncService.processDueRuns(5), "終わった実行は再開しない");
        assertTrue(stub.pushCalls.isEmpty());
    }

    @Test
    void 制限403の抑制は残り秒数の間一度で待つ_秒数が無くても60秒で空振りしない() {
        long a = insertEngineerWithMonth("承認済", "2026-08");
        insertEngineerWithMonth("承認済", "2026-08");
        // 例外が抑制の残り秒数を運ぶ場合
        stub.pushFailures.put(a, BusinessException.rateLimited("error.payroll.rateLimitSuspected", 600));
        attendanceSyncService.enqueue("2026-08", "push", false);
        attendanceSyncService.processDueRuns(5);
        assertEquals("WAITING", latestPushRun().getStatus());
        assertTrue(latestPushRun().getNextAttemptAt()
                        .isAfter(java.time.LocalDateTime.now().plusSeconds(500)),
                "抑制の残り600秒を一度で待つ: " + latestPushRun().getNextAttemptAt());
        assertEquals("PENDING", person(a, "push").getStatus());
    }

    @Test
    void 秒数の無い403抑制でも約10分待つ() {
        long a = insertEngineerWithMonth("承認済", "2026-08");
        stub.pushFailures.put(a, BusinessException.of(429, "error.payroll.rateLimitSuspected"));
        attendanceSyncService.enqueue("2026-08", "push", false);
        attendanceSyncService.processDueRuns(5);
        assertEquals("WAITING", latestPushRun().getStatus());
        assertTrue(latestPushRun().getNextAttemptAt()
                        .isAfter(java.time.LocalDateTime.now().plusSeconds(500)),
                "60秒刻みで空振りしない: " + latestPushRun().getNextAttemptAt());
    }

    @Test
    void リースを失った実行は成功にせず取り消す_1715() {
        long a = insertEngineerWithMonth("承認済", "2026-08");
        long b = insertEngineerWithMonth("承認済", "2026-08");
        attendanceSyncService.enqueue("2026-08", "push", false);
        // 1人目の送信中にリースを別の実行へ引き継がれた状態を再現する
        stub.pushHooks.put(a, () -> jdbcTemplate.update(
                "UPDATE t_attendance_sync_lease SET lease_token = 'other-token' "
                        + "WHERE work_month = '2026-08' AND direction = 'push'"));

        assertEquals(1, attendanceSyncService.processDueRuns(5));
        assertEquals(List.of(a), stub.pushCalls);
        assertEquals("SUCCEEDED", person(a, "push").getStatus());
        assertEquals("PENDING", person(b, "push").getStatus());
        // 未完了の人が残る実行をSUCCEEDEDにもWAITINGにもせず、再開時と同じCANCELLEDにする。
        // 対象者の行が引き継いだ側へ移って未完了が見えなくなっても「成功」にならないため。
        assertEquals("CANCELLED", latestPushRun().getStatus());
        assertNull(latestPushRun().getNextAttemptAt());
        assertFalse(attendanceSyncService.lastResult().isSuccess(),
                "直近結果も成功として表示しない");

        // 取り消した実行は、リースが戻っても再開しない（未完了の人は送り直しで進む）
        String leaseToken = jdbcTemplate.queryForObject(
                "SELECT lease_token FROM t_attendance_sync_run WHERE work_month = '2026-08' AND direction = 'push'",
                String.class);
        jdbcTemplate.update("UPDATE t_attendance_sync_lease SET lease_token = ? "
                + "WHERE work_month = '2026-08' AND direction = 'push'", leaseToken);
        makeRunDue();
        stub.pushCalls.clear();
        assertEquals(0, attendanceSyncService.processDueRuns(5));
        assertTrue(stub.pushCalls.isEmpty());
        assertEquals("CANCELLED", latestPushRun().getStatus());
    }

    @Test
    void 制限待機の合計が72時間を超えたら失敗として確定する_1711() {
        long a = insertEngineerWithMonth("承認済", "2026-08");
        long b = insertEngineerWithMonth("承認済", "2026-08");
        stub.pushFailures.put(a, BusinessException.rateLimited("error.payroll.rateLimited", 120));
        attendanceSyncService.enqueue("2026-08", "push", false);

        attendanceSyncService.processDueRuns(5);
        assertEquals("WAITING", latestPushRun().getStatus());
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT send_wait_started_at FROM t_attendance_sync_run "
                        + "WHERE work_month = '2026-08' AND direction = 'push'",
                java.time.LocalDateTime.class), "最初の待機で待機開始日時を刻む");

        // 待機開始から72時間を超えた状態で再び制限に当たったら、WAITINGを繰り返さず失敗にする
        jdbcTemplate.update("UPDATE t_attendance_sync_run SET send_wait_started_at = "
                + "DATEADD('HOUR', -73, CURRENT_TIMESTAMP) WHERE work_month = '2026-08' AND direction = 'push'");
        makeRunDue();
        stub.pushCalls.clear();
        assertEquals(1, attendanceSyncService.processDueRuns(5));
        assertEquals(List.of(a), stub.pushCalls, "上限超過の後は残りの人へ進まない");
        AttendanceSyncRunDto done = latestPushRun();
        assertEquals("FAILED", done.getStatus(), "待機（WAITING）には入らない");
        assertNull(done.getNextAttemptAt());
        assertEquals("FAILED", person(a, "push").getStatus());
        assertEquals("FAILED", person(b, "push").getStatus());
        assertEquals("error.accounting.freeeRateLimitWaitExceeded",
                person(a, "push").getErrorMessage());

        stub.pushCalls.clear();
        assertEquals(0, attendanceSyncService.processDueRuns(5), "終わった実行は再開しない");
        assertTrue(stub.pushCalls.isEmpty());
    }

    @Test
    void 待機中の実行が多くても期限の来た実行が進む() {
        // 再開予定が未来のWAITINGが取得枠を埋めても、期限の来た実行を拾う
        for (int i = 0; i < 25; i++) {
            jdbcTemplate.update("INSERT INTO t_attendance_sync_run "
                    + "(tenant_id, legal_entity_id, work_month, direction, provider, status, "
                    + "total_count, next_attempt_at, rate_limit_pause_count, version) "
                    + "VALUES ('default', 72001, '2026-07', 'push', 'mock', 'WAITING', 1, "
                    + "DATEADD('HOUR', 1, CURRENT_TIMESTAMP), 0, 0)");
        }
        long a = insertEngineerWithMonth("承認済", "2026-08");
        attendanceSyncService.enqueue("2026-08", "push", false);

        assertEquals(1, attendanceSyncService.processDueRuns(5));
        assertEquals(List.of(a), stub.pushCalls);
        assertEquals("SUCCEEDED", latestPushRun().getStatus());
    }

    @Test
    void 受付は取引で登録し_片方向だけ残らない() throws Exception {
        // 実行行・リース・対象者行がそろう前にWorkerへ見えないよう取引で登録する
        assertTrue(AttendanceSyncServiceImpl.class
                        .getMethod("enqueue", String.class, String.class, boolean.class)
                        .isAnnotationPresent(Transactional.class),
                "enqueueは@Transactionalで登録する");
        long engineerId = insertEngineerWithMonth("承認済", "2026-08");
        stub.pullTargets = List.of(engineerId);
        // pull側のリースが既に動いている場合は、push側だけ登録されない
        jdbcTemplate.update("INSERT INTO t_attendance_sync_lease "
                        + "(tenant_id, legal_entity_key, work_month, direction, run_id, lease_token, expires_at) "
                        + "VALUES ('default', 72001, '2026-08', 'pull', NULL, 'other-token', "
                        + "DATEADD('MINUTE', 10, CURRENT_TIMESTAMP))");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> attendanceSyncService.enqueue("2026-08", "all", false));
        assertEquals(409, ex.getCode());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_attendance_sync_run WHERE work_month = '2026-08'",
                Integer.class).intValue(), "片方向の実行だけ残らない");
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_attendance_sync_person WHERE work_month = '2026-08'",
                Integer.class).intValue(), "対象者行だけ残らない");
        assertTrue(stub.pushCalls.isEmpty());
    }
}
