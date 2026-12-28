package com.ses.service.gl;

import com.ses.config.LoginUser;
import com.ses.dto.gl.GlClosingDtos.MonthCloseRequest;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.gl.GlJournalDtos.ReverseRequest;
import com.ses.entity.MonthlyClosing;
import com.ses.entity.SysUser;
import com.ses.mapper.MonthlyClosingMapper;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 実 MySQL 8.4 上で Flyway V283〜V285・追記専用 trigger・二重取消一意制約・
 * 10並列採番（欠番/重複ゼロ）・締めと仕訳確定の同時実行を検証する。
 */
@Tag("mysql")
@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
class GeneralLedgerMySqlTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withCommand("--skip-log-bin");

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
        registry.add("spring.sql.init.mode", () -> "never");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("app.general-ledger.enabled", () -> "true");
    }

    @Autowired private GlFoundationService foundationService;
    @Autowired private GlEntryService entryService;
    @Autowired private GlPeriodClosingService closingService;
    @Autowired private MonthlyClosingMapper monthlyClosingMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static final Long ENTITY_ID = 9201L;
    private Map<String, AccountView> accts;

    @BeforeEach
    void setup() {
        loginAdmin();
        Integer orgCnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM m_organization_unit WHERE legal_entity_id = ?", Integer.class, ENTITY_ID);
        if (orgCnt == null || orgCnt == 0) {
            jdbcTemplate.update(
                    "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                            + "VALUES (?, 'GL-M1', 'MySQLテスト法人', '事業部', '2020-01-01', '有効', 0)", ENTITY_ID);
        }
        if (foundationService.getCurrentSetting(ENTITY_ID, LocalDate.of(2026, 1, 1)) == null) {
            SettingSaveRequest s = new SettingSaveRequest();
            s.setLegalEntityId(ENTITY_ID);
            s.setEffectiveFrom(LocalDate.of(2026, 1, 1));
            s.setBookkeepingStartDate(LocalDate.of(2026, 1, 1));
            s.setTaxPayerType("TAXABLE");
            s.setTaxAccountingMethod("EXCLUSIVE");
            s.setTaxCalculationMethod("GENERAL");
            s.setTaxRoundingMode("DOWN");
            s.setNormalBusinessCycleMonths(2);
            foundationService.saveSetting(s);
        }
        if (foundationService.listPeriods(ENTITY_ID).isEmpty()) {
            PeriodSaveRequest p = new PeriodSaveRequest();
            p.setLegalEntityId(ENTITY_ID);
            p.setPeriodNumber(1);
            p.setName("第1期");
            p.setStartDate(LocalDate.of(2026, 1, 1));
            p.setEndDate(LocalDate.of(2026, 12, 31));
            foundationService.createPeriod(p);
        }
        foundationService.initializeDefaultAccounts(ENTITY_ID);
        accts = foundationService.listAccounts(ENTITY_ID, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));
    }

    @Test
    void 追記専用4表はSQLのUPDATEとDELETEがtriggerで失敗し10並列採番と二重取消が正しい() throws Exception {
        EntryView base = entryService.postDirect(req(LocalDate.of(2026, 4, 1), "初回仕訳", "10000"));

        // trigger が UPDATE / DELETE を拒否
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE m_gl_master_history SET reason = 'x' LIMIT 1"))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM m_gl_master_history LIMIT 1"))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE t_gl_entry SET summary = 'x' WHERE id = ?", base.getId()))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM t_gl_entry WHERE id = ?", base.getId()))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE t_gl_line SET amount = 1 WHERE entry_id = ?", base.getId()))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM t_gl_line WHERE entry_id = ?", base.getId()))
                .hasMessageContaining("append-only");

        // 10並列確定: 番号に重複も欠番もない
        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            final int idx = i;
            futures.add(pool.submit((Callable<Integer>) () -> {
                loginAdmin();
                start.await();
                EntryView e = entryService.postDirect(req(LocalDate.of(2026, 4, 10), "並列#" + idx, "5000"));
                return e.getEntryNumber();
            }));
        }
        start.countDown();
        Set<Integer> numbers = new HashSet<>();
        for (Future<Integer> f : futures) {
            numbers.add(f.get());
        }
        assertThat(numbers).hasSize(10);
        assertThat(numbers).containsExactlyInAnyOrder(2, 3, 4, 5, 6, 7, 8, 9, 10, 11);

        // 同時二重取消: 片方だけ成功
        CountDownLatch revLatch = new CountDownLatch(1);
        AtomicInteger revSuccess = new AtomicInteger();
        List<Future<?>> revFutures = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            revFutures.add(pool.submit(() -> {
                loginAdmin();
                try {
                    revLatch.await();
                    ReverseRequest rr = new ReverseRequest();
                    rr.setReason("同時取消テスト");
                    entryService.reverseEntry(base.getId(), rr);
                    revSuccess.incrementAndGet();
                } catch (Exception ignored) {
                }
            }));
        }
        revLatch.countDown();
        for (Future<?> f : revFutures) {
            f.get();
        }
        assertThat(revSuccess.get()).isEqualTo(1);

        // 月締めと仕訳確定の同時実行: 締めた後の月に仕訳が混入しないこと
        MonthlyClosing bizMay = new MonthlyClosing();
        bizMay.setTenantId("default");
        bizMay.setWorkMonth("2026-05");
        bizMay.setConfirmedBy(1L);
        bizMay.setConfirmedAt(LocalDateTime.now());
        bizMay.setVersion(0);
        monthlyClosingMapper.insert(bizMay);

        CountDownLatch raceStart = new CountDownLatch(1);
        Future<Boolean> closeFuture = pool.submit(() -> {
            loginAdmin();
            try {
                raceStart.await();
                MonthCloseRequest mc = new MonthCloseRequest();
                mc.setLegalEntityId(ENTITY_ID);
                mc.setWorkMonth("2026-05");
                closingService.closeMonth(mc);
                return true;
            } catch (Exception e) {
                return false;
            }
        });
        Future<Integer> postFuture = pool.submit(() -> {
            loginAdmin();
            try {
                raceStart.await();
                return entryService.postDirect(req(LocalDate.of(2026, 5, 15), "競合仕訳", "3000")).getEntryNumber();
            } catch (Exception e) {
                return -1;
            }
        });
        raceStart.countDown();
        boolean closedMay = closeFuture.get();
        int postedMayNo = postFuture.get();
        // 締め後に仕訳が紛れ込んではならない（締め成功後は必ず拒否される）
        if (closedMay) {
            assertThatThrownBy(() -> entryService.postDirect(req(LocalDate.of(2026, 5, 16), "締後競合", "1000")))
                    .hasMessageContaining("monthClosed");
        } else {
            assertThat(postedMayNo).isPositive();
        }

        // 月締め履歴 trigger
        MonthlyClosing biz = new MonthlyClosing();
        biz.setTenantId("default");
        biz.setWorkMonth("2026-04");
        biz.setConfirmedBy(1L);
        biz.setConfirmedAt(LocalDateTime.now());
        biz.setVersion(0);
        monthlyClosingMapper.insert(biz);

        MonthCloseRequest close = new MonthCloseRequest();
        close.setLegalEntityId(ENTITY_ID);
        close.setWorkMonth("2026-04");
        closingService.closeMonth(close);

        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE t_gl_period_event SET reason = 'x' LIMIT 1"))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM t_gl_period_event LIMIT 1"))
                .hasMessageContaining("append-only");

        pool.shutdown();
    }

    private DraftSaveRequest req(LocalDate date, String summary, String amount) {
        DraftSaveRequest r = new DraftSaveRequest();
        r.setLegalEntityId(ENTITY_ID);
        r.setTransactionDate(date);
        r.setEntryType("NORMAL");
        r.setSummary(summary);
        LineRequest d = new LineRequest();
        d.setSide("DEBIT");
        d.setAccountId(accts.get("1120").getId());
        d.setAmount(new BigDecimal(amount));
        LineRequest c = new LineRequest();
        c.setSide("CREDIT");
        c.setAccountId(accts.get("4110").getId());
        c.setAmount(new BigDecimal(amount));
        r.setLines(List.of(d, c));
        return r;
    }

    private static void loginAdmin() {
        SysUser admin = new SysUser();
        admin.setId(1L);
        admin.setUsername("admin");
        admin.setPassword("dummy");
        admin.setRole("管理者");
        admin.setStatus(1);
        LoginUser lu = new LoginUser(admin,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_管理者")),
                "default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(lu, null, lu.getAuthorities()));
    }
}
