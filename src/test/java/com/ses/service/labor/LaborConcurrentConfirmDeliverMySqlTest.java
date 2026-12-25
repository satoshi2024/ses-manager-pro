package com.ses.service.labor;

import com.ses.common.exception.BusinessException;
import com.ses.dto.labor.LaborConditionDto;
import com.ses.dto.labor.LaborConditionSaveRequest;
import com.ses.dto.labor.LaborNoticeDto;
import com.ses.dto.labor.LaborNoticeGenerateRequest;
import com.ses.service.security.OrganizationScopeService;
import com.ses.test.SharedMySqlTestContainer;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * 労働条件の同時確定（#1320）と通知書の同時交付（#1370）の実MySQL回帰。
 *
 * <p>どちらも REPEATABLE-READ の読み取り時点が原因で、H2 では再現しない。
 * #1320 は期間の重なる2つの下書きを同時に確定しても1つだけが確定し、
 * もう一方は400（期間の重なり）になること。#1370 は同じ通知書を同時に
 * 交付しても両方成功し、交付の記録は1件で同じ交付IDを返すこと。</p>
 *
 * <p>名前はすべて架空。並行実行のためテスト全体は transaction で囲まない。</p>
 */
@SpringBootTest(properties = "app.security.oidc.tenant-id=")
@ActiveProfiles("test")
@Tag("mysql")
class LaborConcurrentConfirmDeliverMySqlTest {

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        SharedMySqlTestContainer.registerMigratedDatabase(registry,
                "labor_concurrent_confirm_deliver");
    }

    @Autowired
    private LaborConditionService conditionService;
    @Autowired
    private LaborNoticeService noticeService;
    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private OrganizationScopeService organizationScopeService;

    @BeforeEach
    void setUp() {
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        bindHr();
    }

    @AfterEach
    void tearDown() {
        TenantTestSecurity.clear();
    }

    private static void bindHr() {
        TenantTestSecurity.bindAs(1L, "labor-concurrent-hr", "default", "HR");
    }

    @Test
    void 期間の重なる版を同時に確定しても1つだけが確定する() throws Exception {
        long engineerId = insertEngineer();
        long firstId = conditionService.create(fullRequest(engineerId)).getId();
        long secondId = conditionService.create(fullRequest(engineerId)).getId();

        List<Outcome<LaborConditionDto>> outcomes = runConcurrently(
                () -> conditionService.confirm(firstId, 0),
                () -> conditionService.confirm(secondId, 0));

        long succeeded = outcomes.stream().filter(o -> o.error() == null).count();
        assertEquals(1, succeeded, "同時確定で成功するのは1件だけ: " + outcomes);
        Outcome<LaborConditionDto> failed = outcomes.stream()
                .filter(o -> o.error() != null).findFirst().orElseThrow();
        assertTrue(failed.error() instanceof BusinessException,
                "失敗側は業務エラー（500ではない）: " + failed.error());
        BusinessException business = (BusinessException) failed.error();
        assertEquals(400, business.getCode());
        assertEquals("laborCondition.error.periodOverlap", business.getMessageKey());

        // DB上も確定は1件だけで、もう一方は下書きのまま残る。
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_labor_condition "
                        + "WHERE engineer_id = ? AND status = 'CONFIRMED' AND deleted_flag = 0",
                Integer.class, engineerId));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_labor_condition "
                        + "WHERE engineer_id = ? AND status = 'DRAFT' AND deleted_flag = 0",
                Integer.class, engineerId));
    }

    @Test
    void 同じ通知書を同時に交付しても両方成功し記録は1件になる() throws Exception {
        long engineerId = insertEngineer();
        long conditionId = conditionService.create(fullRequest(engineerId)).getId();
        conditionService.confirm(conditionId, 0);

        List<Outcome<LaborNoticeDto>> outcomes = runConcurrently(
                () -> noticeService.generateAndDeliver(conditionId, paperRequest()),
                () -> noticeService.generateAndDeliver(conditionId, paperRequest()));

        for (Outcome<LaborNoticeDto> outcome : outcomes) {
            assertTrue(outcome.error() == null,
                    "同時交付は両方成功する（500にならない）: " + outcome.error());
        }
        assertEquals(outcomes.get(0).value().getDeliveryId(),
                outcomes.get(1).value().getDeliveryId(),
                "両方とも同じ交付を返す");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM t_document_delivery "
                        + "WHERE labor_condition_id = ? AND deleted_flag = 0",
                Integer.class, conditionId));
    }

    private record Outcome<T>(T value, Throwable error) {
    }

    /** 2つの処理を同じ合図で同時に走らせる。各スレッドで認証とテナントを張り直す。 */
    private <T> List<Outcome<T>> runConcurrently(Callable<T> first, Callable<T> second)
            throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Outcome<T>>> futures = new ArrayList<>();
            for (Callable<T> task : List.of(first, second)) {
                futures.add(pool.submit(() -> {
                    bindHr();
                    try {
                        ready.countDown();
                        if (!go.await(10, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("同時実行の開始待機がタイムアウトしました");
                        }
                        return new Outcome<>(task.call(), null);
                    } catch (Throwable error) {
                        return new Outcome<>(null, error);
                    } finally {
                        TenantTestSecurity.clear();
                    }
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS), "両スレッドが開始位置に着く");
            go.countDown();
            List<Outcome<T>> outcomes = new ArrayList<>();
            for (Future<Outcome<T>> future : futures) {
                outcomes.add(future.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private long insertEngineer() {
        String name = "同時実行確認用要員-" + System.nanoTime();
        jdbc.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status) "
                + "VALUES ('default', ?, '正社員', 'Bench')", name);
        return jdbc.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = ?", Long.class, name);
    }

    private LaborNoticeGenerateRequest paperRequest() {
        LaborNoticeGenerateRequest request = new LaborNoticeGenerateRequest();
        request.setDeliveryMethod("PAPER");
        return request;
    }

    /** 確定・通知書交付まで通る一式（LaborConditionApiTest の fullBody と同じ値）。 */
    private LaborConditionSaveRequest fullRequest(long engineerId) {
        LaborConditionSaveRequest request = new LaborConditionSaveRequest();
        request.setEngineerId(engineerId);
        request.setRevisionReason("HIRE");
        request.setContractConclusionDate(LocalDate.of(2026, 3, 15));
        request.setEffectiveFrom(LocalDate.of(2026, 4, 1));
        request.setEffectiveTo(LocalDate.of(2027, 3, 31));
        request.setTermType("FIXED_TERM");
        request.setContractStartDate(LocalDate.of(2026, 4, 1));
        request.setContractEndDate(LocalDate.of(2027, 3, 31));
        request.setContinuousStartDate(LocalDate.of(2026, 4, 1));
        request.setProbationFlag(0);
        request.setRenewalType("POSSIBLE");
        request.setRenewalCriteria("業務量と勤務成績");
        request.setRenewalLimitType("NONE");
        request.setWorkplaceInitial("本社");
        request.setWorkplaceScope("会社の定める事業所");
        request.setJobInitial("システム開発");
        request.setJobScope("会社の定める業務");
        request.setWorkStartTime("09:00");
        request.setWorkEndTime("18:00");
        request.setBreakMinutes(60);
        request.setWorkStyle("FIXED");
        request.setWeeklyScheduledHours(BigDecimal.valueOf(40));
        request.setOvertimeFlag(1);
        request.setOvertimeDetail("月20時間程度");
        request.setHolidaysDetail("土日祝");
        request.setLeaveDetail("年次有給休暇");
        request.setWageType("MONTHLY");
        request.setWageAmount(BigDecimal.valueOf(400000));
        request.setOvertimePremiumRate(BigDecimal.valueOf(25));
        request.setHolidayPremiumRate(BigDecimal.valueOf(35));
        request.setLateNightPremiumRate(BigDecimal.valueOf(25));
        request.setWageClosingDay("月末");
        request.setWagePaymentDay("翌月25日");
        request.setWagePaymentMethod("銀行振込");
        request.setDeductionFlag(1);
        request.setDeductionDetail("社会保険料等");
        request.setSalaryRaiseFlag(1);
        request.setBonusFlag(1);
        request.setRetirementAllowanceFlag(1);
        request.setRetirementAge(65);
        request.setResignationNoticeDays(30);
        request.setDismissalGroundsDetail("就業規則による");
        request.setSocialInsuranceDetail("健康保険・厚生年金");
        request.setEmploymentInsuranceDetail("雇用保険");
        request.setConsultationContactDetail("人事部");
        request.setExplanationRequestContactDetail("人事部長");
        request.setWorkRulesLocation("社内ポータル");
        return request;
    }
}
