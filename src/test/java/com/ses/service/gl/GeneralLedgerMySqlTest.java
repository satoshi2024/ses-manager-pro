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
import com.ses.dto.gl.GlYearEndDtos.CarryForwardView;
import com.ses.dto.gl.GlYearEndDtos.FinalizePeriodRequest;
import com.ses.dto.gl.GlYearEndDtos.StatementsBundleView;
import com.ses.entity.MonthlyClosing;
import com.ses.entity.SysUser;
import com.ses.mapper.MonthlyClosingMapper;
import com.ses.mapper.gl.GlPeriodMonthMapper;
import com.ses.service.MonthlyClosingService;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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
    @Autowired private GlAutoPostingService autoPostingService;
    @Autowired private GlPeriodClosingService closingService;
    @Autowired private GlYearEndService yearEndService;
    @Autowired private GlBookService bookService;
    @Autowired private com.ses.service.gl.audit.GlAuditExportService auditExportService;
    @Autowired private com.ses.service.gl.etax.GlEtaxDetailService etaxDetailService;
    @Autowired private MonthlyClosingService monthlyClosingService;
    @Autowired private MonthlyClosingMapper monthlyClosingMapper;
    @Autowired private GlPeriodMonthMapper periodMonthMapper;
    @Autowired private PlatformTransactionManager txManager;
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
        int minNum = numbers.stream().mapToInt(Integer::intValue).min().orElseThrow();
        int maxNum = numbers.stream().mapToInt(Integer::intValue).max().orElseThrow();
        assertThat(maxNum - minNum).as("並列採番が欠番なく10連番であること（先に実行された別テストの仕訳があっても通る）").isEqualTo(9);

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

        // 月締めと仕訳確定の競合（順序1: 月締めが先 → 確定は必ず 409 monthClosed で拒否）
        MonthlyClosing bizMay = new MonthlyClosing();
        bizMay.setTenantId("default");
        bizMay.setWorkMonth("2026-05");
        bizMay.setConfirmedBy(1L);
        bizMay.setConfirmedAt(LocalDateTime.now());
        bizMay.setVersion(0);
        monthlyClosingMapper.insert(bizMay);

        TransactionTemplate tt = new TransactionTemplate(txManager);
        CountDownLatch closeCommitted = new CountDownLatch(1);
        Future<Boolean> closeFirst = pool.submit(() -> {
            loginAdmin();
            MonthCloseRequest mc = new MonthCloseRequest();
            mc.setLegalEntityId(ENTITY_ID);
            mc.setWorkMonth("2026-05");
            closingService.closeMonth(mc);
            closeCommitted.countDown();
            return true;
        });
        assertThat(closeFirst.get()).isTrue();
        closeCommitted.await();
        assertThatThrownBy(() -> entryService.postDirect(req(LocalDate.of(2026, 5, 16), "締後仕訳", "1000")))
                .hasMessageContaining("monthClosed");
        // 入金登録の月締めガードも確実に拒否する
        assertThatThrownBy(() -> closingService.assertMonthOpenIfEnabled("default", ENTITY_ID, LocalDate.of(2026, 5, 20)))
                .hasMessageContaining("monthClosed");

        // 順序2: 仕訳確定が先にロックを保持 → 月締めは待機し、確定コミット後に締めが通り確定済仕訳が残る
        MonthlyClosing bizJun = new MonthlyClosing();
        bizJun.setTenantId("default");
        bizJun.setWorkMonth("2026-06");
        bizJun.setConfirmedBy(1L);
        bizJun.setConfirmedAt(LocalDateTime.now());
        bizJun.setVersion(0);
        monthlyClosingMapper.insert(bizJun);

        CountDownLatch postLocked = new CountDownLatch(1);
        Future<Integer> postFirst = pool.submit(() -> tt.execute(status -> {
            loginAdmin();
            EntryView e = entryService.postDirect(req(LocalDate.of(2026, 6, 15), "先行仕訳", "3000"));
            postLocked.countDown();
            try {
                Thread.sleep(200);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            return e.getEntryNumber();
        }));
        postLocked.await();
        Future<Boolean> closeAfter = pool.submit(() -> {
            loginAdmin();
            MonthCloseRequest mc = new MonthCloseRequest();
            mc.setLegalEntityId(ENTITY_ID);
            mc.setWorkMonth("2026-06");
            closingService.closeMonth(mc);
            return true;
        });
        assertThat(postFirst.get()).isPositive();
        assertThat(closeAfter.get()).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_entry WHERE legal_entity_id = ? AND transaction_date = '2026-06-15'",
                Integer.class, ENTITY_ID)).isEqualTo(1);

        // 中4: 業務月次締めの解除と会計月締めの同時実行（業務OPEN + 会計CLOSED の不整合が起きないこと）
        for (int round = 0; round < 3; round++) {
            String ym = "2026-0" + (7 + round);
            MonthlyClosing bizR = new MonthlyClosing();
            bizR.setTenantId("default");
            bizR.setWorkMonth(ym);
            bizR.setConfirmedBy(1L);
            bizR.setConfirmedAt(LocalDateTime.now());
            bizR.setVersion(0);
            monthlyClosingMapper.insert(bizR);

            CountDownLatch race = new CountDownLatch(1);
            Future<Boolean> reopenF = pool.submit(() -> {
                loginAdmin();
                try {
                    race.await();
                    monthlyClosingService.reopenClosing(ym, 1L, "管理者");
                    return true;
                } catch (Exception e) {
                    return false;
                }
            });
            Future<Boolean> glCloseF = pool.submit(() -> {
                loginAdmin();
                try {
                    race.await();
                    MonthCloseRequest mc = new MonthCloseRequest();
                    mc.setLegalEntityId(ENTITY_ID);
                    mc.setWorkMonth(ym);
                    closingService.closeMonth(mc);
                    return true;
                } catch (Exception e) {
                    return false;
                }
            });
            race.countDown();
            boolean reopened = reopenF.get();
            boolean glClosed = glCloseF.get();
            // 両方成功（業務が開いているのに会計が締まっている）は絶対に起こらない
            assertThat(reopened && glClosed).as("round " + ym + " で業務OPEN+会計CLOSEDが発生").isFalse();
        }

        // 開始残高: REPEATABLE READ で先行 SELECT した2つの transaction から同時登録しても1件のみ成功、取消後は再登録できる
        DraftSaveRequest op1 = req(LocalDate.of(2026, 1, 1), "開始残高1", "50000");
        op1.setEntryType("OPENING");
        DraftSaveRequest op2 = req(LocalDate.of(2026, 1, 1), "開始残高2", "50000");
        op2.setEntryType("OPENING");
        CountDownLatch opSnapReady = new CountDownLatch(2);
        CountDownLatch opGo = new CountDownLatch(1);
        AtomicInteger opSuccess = new AtomicInteger();
        AtomicInteger opConflict = new AtomicInteger();
        List<EntryView> createdOpenings = java.util.Collections.synchronizedList(new ArrayList<>());
        List<Future<?>> opFutures = new ArrayList<>();
        for (DraftSaveRequest opReq : List.of(op1, op2)) {
            opFutures.add(pool.submit(() -> {
                loginAdmin();
                try {
                    tt.executeWithoutResult(status -> {
                        // 先行の通常 SELECT で REPEATABLE READ snapshot を固定してから同時実行する（中2）
                        jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_gl_entry WHERE tenant_id = 'default'", Integer.class);
                        opSnapReady.countDown();
                        try {
                            opGo.await();
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw new RuntimeException(ie);
                        }
                        createdOpenings.add(entryService.postDirect(opReq));
                    });
                    opSuccess.incrementAndGet();
                } catch (Exception e) {
                    if (String.valueOf(e.getMessage()).contains("openingAlreadyExists")) {
                        opConflict.incrementAndGet();
                    } else {
                        throw new RuntimeException(e);
                    }
                }
            }));
        }
        opSnapReady.await();
        opGo.countDown();
        for (Future<?> f : opFutures) {
            f.get();
        }
        assertThat(opSuccess.get()).isEqualTo(1);
        assertThat(opConflict.get()).isEqualTo(1);
        EntryView opened = createdOpenings.get(0);
        assertThatThrownBy(() -> entryService.postDirect(op2)).hasMessageContaining("openingAlreadyExists");
        ReverseRequest opRev = new ReverseRequest();
        opRev.setReason("開始残高やり直し");
        entryService.reverseEntry(opened.getId(), opRev);
        EntryView reopenedOpening = entryService.postDirect(op1);
        assertThat(reopenedOpening.getEntryNumber()).isPositive();

        // 中3(2回目): 承認経路のように先行 SELECT で REPEATABLE READ snapshot を固定した transaction から
        // reopenClosing を呼んでも、先に commit された会計月締めを見落とさず 409 glMonthClosed で拒否する
        MonthlyClosing bizNov = new MonthlyClosing();
        bizNov.setTenantId("default");
        bizNov.setWorkMonth("2026-11");
        bizNov.setConfirmedBy(1L);
        bizNov.setConfirmedAt(LocalDateTime.now());
        bizNov.setVersion(0);
        monthlyClosingMapper.insert(bizNov);

        CountDownLatch reopenSnapFixed = new CountDownLatch(1);
        CountDownLatch novGlClosed = new CountDownLatch(1);
        Future<Throwable> reopenAfterSnap = pool.submit(() -> {
            loginAdmin();
            try {
                tt.executeWithoutResult(status -> {
                    jdbcTemplate.queryForList(
                            "SELECT id FROM t_gl_period_month WHERE tenant_id = 'default' AND work_month = '2026-11'");
                    reopenSnapFixed.countDown();
                    try {
                        novGlClosed.await();
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new RuntimeException(ie);
                    }
                    monthlyClosingService.reopenClosing("2026-11", 1L, "管理者");
                });
                return null;
            } catch (Throwable t) {
                return t;
            }
        });
        reopenSnapFixed.await();
        MonthCloseRequest closeNov = new MonthCloseRequest();
        closeNov.setLegalEntityId(ENTITY_ID);
        closeNov.setWorkMonth("2026-11");
        closingService.closeMonth(closeNov);
        novGlClosed.countDown();
        Throwable reopenErr = reopenAfterSnap.get();
        assertThat(reopenErr).isNotNull().hasMessageContaining("glMonthClosed");

        // 中1(2回目): 科目不足で止まった定期ひな形は並列2回実行しても PENDING が1行だけ。科目復旧後の生成で RESOLVED になり月締めできる
        Long rentId = accts.get("6200").getId();
        jdbcTemplate.update("UPDATE m_gl_account SET enabled = 0 WHERE id = ?", rentId);
        CountDownLatch pendLatch = new CountDownLatch(1);
        List<Future<?>> pendFutures = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            pendFutures.add(pool.submit(() -> {
                loginAdmin();
                try {
                    pendLatch.await();
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                entryService.generateMonthlyRecurringDrafts(ENTITY_ID, "2026-12");
            }));
        }
        pendLatch.countDown();
        for (Future<?> f : pendFutures) {
            f.get();
        }
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_auto_journal_pending WHERE tenant_id = 'default' "
                        + "AND legal_entity_id = ? AND work_month = '2026-12' AND status = 'PENDING'",
                Integer.class, ENTITY_ID)).isEqualTo(1);
        jdbcTemplate.update("UPDATE m_gl_account SET enabled = 1 WHERE id = ?", rentId);
        entryService.generateMonthlyRecurringDrafts(ENTITY_ID, "2026-12");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_auto_journal_pending WHERE tenant_id = 'default' "
                        + "AND legal_entity_id = ? AND work_month = '2026-12' AND status = 'PENDING'",
                Integer.class, ENTITY_ID)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_auto_journal_pending WHERE tenant_id = 'default' "
                        + "AND legal_entity_id = ? AND work_month = '2026-12' AND status = 'RESOLVED'",
                Integer.class, ENTITY_ID)).isEqualTo(1);
        MonthlyClosing bizDec = new MonthlyClosing();
        bizDec.setTenantId("default");
        bizDec.setWorkMonth("2026-12");
        bizDec.setConfirmedBy(1L);
        bizDec.setConfirmedAt(LocalDateTime.now());
        bizDec.setVersion(0);
        monthlyClosingMapper.insert(bizDec);
        // 作成された12月の定期下書きを削除して月締め可能になることを確認
        for (var d : entryService.listDrafts(ENTITY_ID)) {
            if (d.getTransactionDate().getMonthValue() == 12) {
                entryService.deleteDraft(d.getId());
            }
        }
        MonthCloseRequest closeDec = new MonthCloseRequest();
        closeDec.setLegalEntityId(ENTITY_ID);
        closeDec.setWorkMonth("2026-12");
        closingService.closeMonth(closeDec);
        assertThat(periodMonthMapper.findWithoutLock("default", ENTITY_ID, "2026-12").getStatus())
                .isEqualTo("CLOSED");

        // 毎月下書きの二重作成防止: 確定後も同じ月は再生成されない
        int firstGen = entryService.generateMonthlyRecurringDrafts(ENTITY_ID, "2026-10");
        assertThat(firstGen).isGreaterThan(0);
        assertThat(entryService.generateMonthlyRecurringDrafts(ENTITY_ID, "2026-10")).isZero();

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

    @Test
    void stage2_業務ロールバックで作成依頼が消え並列実行でも仕訳は1件のみ作成される() throws Exception {
        // V286〜V288 の新テーブル・列が MySQL 8.4 で存在すること
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM m_gl_posting_rule", Integer.class)).isGreaterThan(0);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM m_gl_expense_category", Integer.class)).isGreaterThan(0);
        // V290（#1574 比較部分）の新テーブルが MySQL 8.4 で存在すること
        for (String table : List.of("m_gl_freee_account_mapping", "t_gl_freee_trial_snapshot",
                "t_gl_freee_trial_row", "t_gl_freee_journal_import", "t_gl_freee_journal_line",
                "t_gl_freee_comparison", "t_gl_freee_diff_reason")) {
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class))
                    .as(table).isNotNull();
        }
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(included_report_types) FROM t_gl_freee_trial_snapshot", Integer.class))
                .isNotNull();
        // V291（#1573 銀行明細CSV）の新テーブル・列が MySQL 8.4 で存在すること
        for (String table : List.of("t_bank_statement_import", "t_bank_statement_line",
                "t_bank_statement_line_link", "m_bank_rule")) {
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class))
                    .as(table).isNotNull();
        }
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(branch_number) FROM t_issuer_bank_account", Integer.class)).isNotNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(deposit_source) FROM t_issuer_bank_account", Integer.class)).isNotNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(freee_walletable_id) FROM t_issuer_bank_account", Integer.class)).isNotNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(statement_line_id) FROM t_bank_deposit", Integer.class)).isNotNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(created_by_statement) FROM t_bank_statement_line_link", Integer.class)).isNotNull();

        // 7〜9月は、別のtestの「締めの解除と締めの競争」の勝ち負けで締まることがあるため使わない
        jdbcTemplate.update("INSERT INTO m_customer (id, tenant_id, legal_entity_id, company_name, deleted_flag) "
                + "VALUES (99201, 'default', ?, 'MySQL架空顧客', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (99201, ?, 99201, 'INV-MYSQL-001', '2026-02', '送付済', 100000, 10000, 110000, '2026-03-05', 'NORMAL', 0)", ENTITY_ID);

        // 1. 業務トランザクションがロールバックすると t_gl_posting_request も一緒に消える
        final Long[] rolledBackReqId = new Long[1];
        TransactionTemplate tx = new TransactionTemplate(txManager);
        assertThatThrownBy(() -> tx.executeWithoutResult(st -> {
            rolledBackReqId[0] = autoPostingService.enqueue("default", ENTITY_ID,
                    GlAutoPostingService.SRC_INVOICE, 99201L, GlAutoPostingService.EVT_INVOICE_SENT,
                    LocalDate.of(2026, 2, 28), null, 1L);
            throw new RuntimeException("simulate business rollback");
        })).hasMessageContaining("simulate business rollback");
        assertThat(rolledBackReqId[0]).isNotNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_posting_request WHERE id = ?", Integer.class, rolledBackReqId[0])).isZero();

        // 2. 正常commit後に4スレッド同時に dispatchRequest しても確定仕訳は1件のみ
        Long reqId = tx.execute(st -> autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 99201L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 2, 28), null, 1L));
        ExecutorService exec = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            futures.add(exec.submit(() -> {
                start.await();
                autoPostingService.dispatchRequest(reqId);
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        exec.shutdown();
        Integer entryCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_entry WHERE source_type = 'INVOICE' AND source_id = 99201 AND source_event = 'INVOICE_SENT'",
                Integer.class);
        assertThat(entryCount).isEqualTo(1);
    }

    @Test
    void stage4_V293償却率99行とV294決算書triggerと繰越確定再開v2が実MySQLで動作する() {
        // V293 償却率表（2〜100年 全99行）および新テーブル確認
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM m_gl_depreciation_rate", Integer.class))
                .isEqualTo(99);
        for (String table : List.of("t_fixed_asset", "t_fixed_asset_depreciation",
                "t_deferral_schedule", "t_deferral_schedule_line",
                "t_gl_statement", "t_gl_statement_note", "t_gl_carry_forward")) {
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class))
                    .as(table).isNotNull();
        }
        // V293/V294 補完科目（1135/1180/7210/7310/7320）が初期法人へ存在すること
        for (String code : List.of("1135", "1180", "7210", "7310", "7320")) {
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM m_gl_account WHERE legal_entity_id = ? AND code = ?",
                    Integer.class, ENTITY_ID, code)).as("account " + code).isEqualTo(1);
        }

        // 別法人で第1期を締め→決算確定→t_gl_statement trigger 検証→再開→再確定 v2
        Long yeEntity = 9202L;
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, 'GL-M2', 'MySQL決算テスト法人', '事業部', '2020-01-01', '有効', 0)", yeEntity);
        SettingSaveRequest s = new SettingSaveRequest();
        s.setLegalEntityId(yeEntity);
        s.setEffectiveFrom(LocalDate.of(2027, 1, 1));
        s.setBookkeepingStartDate(LocalDate.of(2027, 1, 1));
        s.setTaxPayerType("TAXABLE");
        s.setTaxAccountingMethod("EXCLUSIVE");
        s.setTaxCalculationMethod("GENERAL");
        s.setTaxRoundingMode("DOWN");
        s.setNormalBusinessCycleMonths(2);
        foundationService.saveSetting(s);
        foundationService.initializeDefaultAccounts(yeEntity);
        PeriodSaveRequest pReq = new PeriodSaveRequest();
        pReq.setLegalEntityId(yeEntity);
        pReq.setPeriodNumber(1);
        pReq.setName("第1期");
        pReq.setStartDate(LocalDate.of(2027, 1, 1));
        pReq.setEndDate(LocalDate.of(2027, 1, 31));
        var p1 = foundationService.createPeriod(pReq);
        var ac = foundationService.listAccounts(yeEntity, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));
        DraftSaveRequest dr = new DraftSaveRequest();
        dr.setLegalEntityId(yeEntity);
        dr.setTransactionDate(LocalDate.of(2027, 1, 15));
        dr.setEntryType("NORMAL");
        dr.setSummary("MySQL決算売上");
        LineRequest d = new LineRequest();
        d.setSide("DEBIT");
        d.setAccountId(ac.get("1120").getId());
        d.setAmount(new BigDecimal("100000"));
        LineRequest c = new LineRequest();
        c.setSide("CREDIT");
        c.setAccountId(ac.get("4110").getId());
        c.setAmount(new BigDecimal("100000"));
        c.setTaxCode("OUT_OF_SCOPE");
        dr.setLines(List.of(d, c));
        entryService.postDirect(dr);

        MonthlyClosing biz = new MonthlyClosing();
        biz.setTenantId("default");
        biz.setWorkMonth("2027-01");
        biz.setConfirmedBy(1L);
        biz.setConfirmedAt(LocalDateTime.now());
        biz.setVersion(0);
        monthlyClosingMapper.insert(biz);
        MonthCloseRequest mc = new MonthCloseRequest();
        mc.setLegalEntityId(yeEntity);
        mc.setWorkMonth("2027-01");
        closingService.closeMonth(mc);

        FinalizePeriodRequest fin = new FinalizePeriodRequest();
        fin.setLegalEntityId(yeEntity);
        fin.setPeriodId(p1.getId());
        fin.setReason("MySQL第1期確定");
        StatementsBundleView v1 = yearEndService.finalizeAndCarryForward(fin);
        assertThat(v1.getVersionNo()).isEqualTo(1);

        // trigger が t_gl_statement の UPDATE / DELETE を拒否
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE t_gl_statement SET net_income = 0 WHERE id = ?", v1.getStatementId()))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM t_gl_statement WHERE id = ?", v1.getStatementId()))
                .hasMessageContaining("append-only");

        // 再開 → is_provisional=1, closing_entry_id=null → 再確定で v2 追記
        closingService.reopenPeriod(p1.getId(), "MySQL再開テスト");
        CarryForwardView cf = yearEndService.getCarryForward(yeEntity, p1.getId());
        assertThat(cf.isProvisional()).isTrue();
        assertThat(cf.getClosingEntryId()).isNull();

        StatementsBundleView v2 = yearEndService.finalizeAndCarryForward(fin);
        assertThat(v2.getVersionNo()).isEqualTo(2);
    }

    @Test
    void stage5_期の確定がcommitされると帳簿一式が文書台帳へ保存され再確定で新しい保存ができる() throws Exception {
        Long entity = 9203L;
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, 'GL-M3', 'MySQL保存テスト法人', '事業部', '2020-01-01', '有効', 0)", entity);
        SettingSaveRequest s = new SettingSaveRequest();
        s.setLegalEntityId(entity);
        s.setEffectiveFrom(LocalDate.of(2027, 2, 1));
        s.setBookkeepingStartDate(LocalDate.of(2027, 2, 1));
        s.setTaxPayerType("TAXABLE");
        s.setTaxAccountingMethod("EXCLUSIVE");
        s.setTaxCalculationMethod("GENERAL");
        s.setTaxRoundingMode("DOWN");
        s.setNormalBusinessCycleMonths(2);
        foundationService.saveSetting(s);
        foundationService.initializeDefaultAccounts(entity);
        PeriodSaveRequest pReq = new PeriodSaveRequest();
        pReq.setLegalEntityId(entity);
        pReq.setPeriodNumber(1);
        pReq.setName("第1期");
        pReq.setStartDate(LocalDate.of(2027, 2, 1));
        pReq.setEndDate(LocalDate.of(2027, 2, 28));
        Long periodId = foundationService.createPeriod(pReq).getId();
        Map<String, AccountView> ac = foundationService.listAccounts(entity, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));
        DraftSaveRequest dr = new DraftSaveRequest();
        dr.setLegalEntityId(entity);
        dr.setTransactionDate(LocalDate.of(2027, 2, 15));
        dr.setEntryType("NORMAL");
        dr.setSummary("MySQL保存売上");
        LineRequest d = new LineRequest();
        d.setSide("DEBIT");
        d.setAccountId(ac.get("1120").getId());
        d.setAmount(new BigDecimal("70000"));
        LineRequest c = new LineRequest();
        c.setSide("CREDIT");
        c.setAccountId(ac.get("4110").getId());
        c.setAmount(new BigDecimal("70000"));
        c.setTaxCode("OUT_OF_SCOPE");
        dr.setLines(List.of(d, c));
        entryService.postDirect(dr);
        MonthlyClosing biz = new MonthlyClosing();
        biz.setTenantId("default");
        biz.setWorkMonth("2027-02");
        biz.setConfirmedBy(1L);
        biz.setConfirmedAt(LocalDateTime.now());
        biz.setVersion(0);
        monthlyClosingMapper.insert(biz);
        MonthCloseRequest mc = new MonthCloseRequest();
        mc.setLegalEntityId(entity);
        mc.setWorkMonth("2027-02");
        closingService.closeMonth(mc);

        FinalizePeriodRequest fin = new FinalizePeriodRequest();
        fin.setLegalEntityId(entity);
        fin.setPeriodId(periodId);
        fin.setReason("MySQL保存テスト確定");
        yearEndService.finalizeAndCarryForward(fin);

        var first = auditExportService.overview(entity).getPeriods().get(0).getArchive();
        assertThat(first).as("確定のcommitの後に自動で保存される").isNotNull();
        // 売上70,000と、損益振替70,000
        assertThat(first.getEntryCount()).isEqualTo(2);
        assertThat(first.getTotalDebit()).isEqualByComparingTo("140000");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT CONCAT(document_type, '/', status, '/', retention_until, '/', legal_entity_id) FROM t_document WHERE id = ?",
                String.class, first.getDocumentId()))
                .startsWith("GL_PERIOD_ARCHIVE/CONFIRMED/").endsWith("/" + entity);
        java.time.LocalDate retentionUntil = jdbcTemplate.queryForObject(
                "SELECT retention_until FROM t_document WHERE id = ?", java.time.LocalDate.class, first.getDocumentId());
        assertThat(retentionUntil).isAfterOrEqualTo(LocalDate.of(2037, 5, 1));
        byte[] zip;
        try (var in = auditExportService.openArchive(auditExportService.requireArchive(first.getId()))) {
            zip = in.readAllBytes();
        }
        assertThat(java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(zip))).isEqualTo(first.getFileSha256());
        // 同じ確定の保存は1つだけ
        assertThat(auditExportService.archive(periodId).getId()).isEqualTo(first.getId());

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE t_gl_audit_export SET entry_count = 0 WHERE id = ?", first.getId()))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM t_gl_audit_export WHERE id = ?", first.getId()))
                .hasMessageContaining("append-only");

        // 再開して確定し直すと、前の保存を残したまま新しい保存ができる
        closingService.reopenPeriod(periodId, "MySQL保存テスト再開");
        assertThat(auditExportService.overview(entity).getPeriods()).isEmpty();
        yearEndService.finalizeAndCarryForward(fin);
        var second = auditExportService.overview(entity).getPeriods().get(0).getArchive();
        assertThat(second.getId()).isNotEqualTo(first.getId());
        assertThat(second.getDocumentId()).isNotEqualTo(first.getDocumentId());
        assertThat(auditExportService.overview(entity).getExports()).hasSize(2);
    }

    @Test
    void stage5_マスタ履歴のV295で足した対象を保存でき知らない対象は拒否する() {
        for (String type : List.of("CUSTOMER", "BP_COMPANY", "LEGAL_ENTITY", "ISSUER_BANK_ACCOUNT", "BP_BANK_ACCOUNT",
                "FIXED_ASSET", "TEMPLATE")) {
            assertThat(insertHistory(type)).as(type).isEqualTo(1);
        }
        assertThatThrownBy(() -> insertHistory("UNKNOWN")).hasMessageContaining("chk_gl_master_history_type");
    }

    private int insertHistory(String type) {
        return jdbcTemplate.update("INSERT INTO m_gl_master_history (tenant_id, legal_entity_id, master_type, master_id, "
                + "operation, after_json, changed_at) VALUES ('default', NULL, ?, 1, 'CREATE', '{}', NOW(3))", type);
    }

    @Test
    void stage6_電子申告の出した記録は変えられず内訳明細書の行を帳簿から作り値を保存できる() {
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(DISTINCT form_code) FROM m_etax_form", Integer.class)).isEqualTo(9);
        Long periodId = foundationService.listPeriods(ENTITY_ID).get(0).getId();
        // 7〜9月は別の試験が締めと解除を競わせ、結果で締まることがある。どの試験も締めない3月に入れる
        entryService.postDirect(req(LocalDate.of(2026, 3, 1), "架空の入金", "700000"));

        var view = etaxDetailService.view(periodId);
        assertThat(view.forms()).hasSize(9);
        var bank = view.forms().get(0).sections().get(0).rows().get(0);
        // 期の損益振替を除いた額が、同じ条件で作る決算書と1円まで合う
        assertThat(view.forms()).allSatisfy(f -> assertThat(f.issues()).extracting(i -> i.code())
                .doesNotContain("DETAIL_LEDGER_MISMATCH"));
        var r = new com.ses.dto.gl.GlEtaxDtos.DetailRowRequest();
        r.setFormCode("HOI010");
        r.setSectionCode("1");
        r.setSourceKey(bank.sourceKey());
        r.setValues(Map.of(3, "架空銀行"));
        etaxDetailService.saveRow(periodId, r);
        var saved = etaxDetailService.view(periodId).forms().get(0).sections().get(0).rows().get(0);
        assertThat(saved.values()).contains("架空銀行");
        assertThat(saved.amount()).isEqualTo(bank.amount());
        etaxDetailService.deleteRow(periodId, saved.id(), saved.version());
        assertThatThrownBy(() -> jdbcTemplate.update("INSERT INTO t_gl_etax_form_row (tenant_id, legal_entity_id, period_id, "
                + "form_code, section_code, row_kind, values_json) VALUES ('default', ?, ?, 'HOI010', '1', 'SUPPLEMENT', '{}')",
                ENTITY_ID, periodId)).hasMessageContaining("chk_gl_etax_form_row_kind");

        jdbcTemplate.update("INSERT INTO t_gl_etax_export (tenant_id, legal_entity_id, period_id, statement_id, export_kind, "
                + "target_code, format_version, file_name, file_sha256, file_size, exported_by, exported_at) "
                + "VALUES ('default', ?, ?, 1, 'DETAIL', 'HOI010', '4.0', 'x.csv', REPEAT('0', 64), 1, 1, NOW())", ENTITY_ID, periodId);
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE t_gl_etax_export SET file_name = 'y.csv'"))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update("DELETE FROM t_gl_etax_export")).hasMessageContaining("append-only");
    }

    @Test
    void stage6_似た名前の相手を分け2人が同時に写しても行を二重に作らない() throws Exception {
        Long entity = 9205L;
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, 'GL-M5', 'MySQL内訳テスト法人', '事業部', '2020-01-01', '有効', 0)", entity);
        SettingSaveRequest s = new SettingSaveRequest();
        s.setLegalEntityId(entity);
        s.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        s.setBookkeepingStartDate(LocalDate.of(2026, 1, 1));
        s.setTaxPayerType("TAXABLE");
        s.setTaxAccountingMethod("EXCLUSIVE");
        s.setTaxCalculationMethod("GENERAL");
        s.setTaxRoundingMode("DOWN");
        s.setNormalBusinessCycleMonths(2);
        foundationService.saveSetting(s);
        foundationService.initializeDefaultAccounts(entity);
        List<Long> periods = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            PeriodSaveRequest p = new PeriodSaveRequest();
            p.setLegalEntityId(entity);
            p.setPeriodNumber(i + 1);
            p.setName("第" + (i + 1) + "期");
            p.setStartDate(LocalDate.of(2026 + i, 1, 1));
            p.setEndDate(LocalDate.of(2026 + i, 12, 31));
            periods.add(foundationService.createPeriod(p).getId());
        }
        Map<String, AccountView> ac = foundationService.listAccounts(entity, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));
        for (String name : List.of("ハナ商事", "バナ商事", "ABC商事", "abc商事")) {
            DraftSaveRequest dr = req(LocalDate.of(2026, 9, 1), "架空の売上", "600000");
            dr.setLegalEntityId(entity);
            dr.getLines().get(0).setAccountId(ac.get("1130").getId());
            dr.getLines().get(0).setSubledgerName(name);
            dr.getLines().get(1).setAccountId(ac.get("4110").getId());
            dr.getLines().get(1).setTaxCode("OUT_OF_SCOPE");
            entryService.postDirect(dr);
        }
        var partners = etaxDetailService.view(periods.get(0)).forms().stream().filter(f -> "HOI030".equals(f.code()))
                .findFirst().orElseThrow().sections().get(0).rows().stream().filter(r -> "LISTED".equals(r.status())).toList();
        assertThat(partners).hasSize(4).allSatisfy(r -> assertThat(r.amount()).isEqualTo("600000"));

        var officer = new com.ses.dto.gl.GlEtaxDtos.DetailRowRequest();
        officer.setFormCode("HOI141");
        officer.setSectionCode("14-1");
        officer.setValues(Map.of(5, "架空太郎"));
        etaxDetailService.saveRow(periods.get(0), officer);
        // 1人目が写してcommitする前に、2人目が同じ期への写しを始める
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        CountDownLatch copied = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> {
                org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
                TransactionTemplate tx = new TransactionTemplate(txManager);
                tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
                return tx.execute(st -> {
                    int n = etaxDetailService.copyPrevious(periods.get(1));
                    copied.countDown();
                    try {
                        Thread.sleep(2_000);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    return n;
                });
            });
            var second = pool.submit(() -> {
                org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(auth);
                assertThat(copied.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                return etaxDetailService.copyPrevious(periods.get(1));
            });
            assertThat(first.get(60, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(second.get(60, java.util.concurrent.TimeUnit.SECONDS)).isZero();
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_gl_etax_form_row WHERE period_id = ? AND deleted_flag = 0",
                Integer.class, periods.get(1))).isEqualTo(1);
    }

    @Test
    void 仕訳5万件の期の試算表を3秒以内に出せる() {
        Long entity = 9204L;
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, 'GL-M4', 'MySQL性能テスト法人', '事業部', '2020-01-01', '有効', 0)", entity);
        foundationService.initializeDefaultAccounts(entity);
        PeriodSaveRequest pReq = new PeriodSaveRequest();
        pReq.setLegalEntityId(entity);
        pReq.setPeriodNumber(1);
        pReq.setName("第1期");
        pReq.setStartDate(LocalDate.of(2025, 1, 1));
        pReq.setEndDate(LocalDate.of(2025, 12, 31));
        Long periodId = foundationService.createPeriod(pReq).getId();
        String numbers = "(SELECT a.d + b.d * 10 + c.d * 100 + e.d * 1000 + f.d * 10000 + 1 AS n FROM "
                + java.util.stream.Stream.of("a", "b", "c", "e").map(x -> "(SELECT 0 d" + " UNION ALL SELECT 1 UNION ALL SELECT 2"
                + " UNION ALL SELECT 3 UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7"
                + " UNION ALL SELECT 8 UNION ALL SELECT 9) " + x).collect(Collectors.joining(" CROSS JOIN "))
                + " CROSS JOIN (SELECT 0 d UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4) f) s";
        assertThat(jdbcTemplate.update("INSERT INTO t_gl_entry (tenant_id, legal_entity_id, period_id, entry_number, "
                + "transaction_date, summary, entry_type, total_debit, total_credit) "
                + "SELECT 'default', ?, ?, n, DATE_ADD('2025-01-01', INTERVAL MOD(n, 365) DAY), CONCAT('性能', n), 'NORMAL', 1000 + n, 1000 + n "
                + "FROM " + numbers, entity, periodId)).isEqualTo(50_000);
        // 1件に借方・貸方の2行。科目は10個の費用と預金に散らす
        for (String side : List.of("DEBIT", "CREDIT")) {
            boolean debit = "DEBIT".equals(side);
            assertThat(jdbcTemplate.update("INSERT INTO t_gl_line (tenant_id, entry_id, line_no, side, account_id, account_code, "
                    + "account_name, account_category, display_section, normal_balance, subledger_type, amount) "
                    + "SELECT 'default', e.id, " + (debit ? 1 : 2) + ", '" + side + "', a.id, a.code, a.name, a.category, a.display_section, "
                    + "a.normal_balance, a.subledger_type, e.total_debit FROM t_gl_entry e INNER JOIN "
                    + "(SELECT x.*, ROW_NUMBER() OVER (ORDER BY x.code) - 1 AS rn FROM m_gl_account x WHERE x.legal_entity_id = ? AND "
                    + (debit ? "x.category = 'EXPENSE'" : "x.code = '1120'") + ") a ON a.rn = "
                    + (debit ? "MOD(e.entry_number, 10)" : "0") + " WHERE e.legal_entity_id = ?", entity, entity)).isEqualTo(50_000);
        }
        jdbcTemplate.execute("ANALYZE TABLE t_gl_entry, t_gl_line");
        LocalDate from = LocalDate.of(2025, 1, 1);
        LocalDate to = LocalDate.of(2025, 12, 31);
        bookService.getTrialBalance(entity, from, from, true);

        long started = System.nanoTime();
        var trial = bookService.getTrialBalance(entity, from, to, true);
        long millis = (System.nanoTime() - started) / 1_000_000;
        System.out.println("[性能] 仕訳50,000件の試算表: " + millis + "ms");

        // 1000 × 50,000 + 1..50,000 の合計
        assertThat(trial.getSumPeriodDebit()).isEqualByComparingTo("1300025000");
        assertThat(trial.getSumPeriodCredit()).isEqualByComparingTo("1300025000");
        assertThat(millis).as("試算表の時間(ms)").isLessThan(3_000);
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
