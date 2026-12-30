package com.ses.service.gl;

import com.ses.config.LoginUser;
import com.ses.dto.gl.GlClosingDtos.MonthCloseRequest;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.entity.SysUser;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * 設計者レビュー（review-2026-12-30.md、GL-R01〜R24）の同時実行を実 MySQL で確かめる試験の土台。
 *
 * <p>H2 では行 lock と見える範囲（REPEATABLE READ の snapshot）の動きが違うため代わりにならない。
 * 試験ごとに新しい法人・会計期間を作り、ほかの試験の仕訳・締めに影響されないようにする。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
abstract class AbstractGlReviewMySqlTest {

    static final String TENANT = "default";
    /** lock 待ちの timeout を試験の中で起こすため短くする（行を持つ時間はこれより短くする）。 */
    static final int LOCK_WAIT_SECONDS = 5;

    private static final AtomicLong SEQ = new AtomicLong(970_000);

    static MySQLContainer<?> newContainer() {
        return new MySQLContainer<>(MySqlTestImages.image())
                .withCommand("--skip-log-bin", "--innodb-lock-wait-timeout=" + LOCK_WAIT_SECONDS);
    }

    static void register(DynamicPropertyRegistry registry, MySQLContainer<?> mysql) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
        registry.add("spring.datasource.driver-class-name", mysql::getDriverClassName);
        registry.add("spring.sql.init.mode", () -> "never");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("app.general-ledger.enabled", () -> "true");
    }

    @Autowired GlFoundationService foundationService;
    @Autowired GlEntryService entryService;
    @Autowired GlAutoPostingService autoPostingService;
    @Autowired GlPeriodClosingService closingService;
    @Autowired GlYearEndService yearEndService;
    @Autowired GlFixedAssetService fixedAssetService;
    @Autowired GlBookService bookService;
    @Autowired PlatformTransactionManager txManager;
    @Autowired JdbcTemplate jdbc;

    long entityId;
    long periodId;
    Map<String, AccountView> accts;
    ExecutorService pool;

    @BeforeEach
    void newLegalEntity() {
        loginAdmin();
        pool = Executors.newFixedThreadPool(6);
        entityId = nextId();
        jdbc.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (?, ?, '架空レビュー法人', '事業部', '2020-01-01', '有効', 0)", entityId, "GLR-" + entityId);
        SettingSaveRequest s = new SettingSaveRequest();
        s.setLegalEntityId(entityId);
        s.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        s.setBookkeepingStartDate(LocalDate.of(2026, 1, 1));
        s.setTaxPayerType("TAXABLE");
        s.setTaxAccountingMethod("EXCLUSIVE");
        s.setTaxCalculationMethod("GENERAL");
        s.setTaxRoundingMode("DOWN");
        s.setNormalBusinessCycleMonths(2);
        foundationService.saveSetting(s);
        PeriodSaveRequest p = new PeriodSaveRequest();
        p.setLegalEntityId(entityId);
        p.setPeriodNumber(1);
        p.setName("第1期");
        p.setStartDate(LocalDate.of(2026, 1, 1));
        p.setEndDate(LocalDate.of(2026, 12, 31));
        periodId = foundationService.createPeriod(p).getId();
        foundationService.initializeDefaultAccounts(entityId);
        accts = foundationService.listAccounts(entityId, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));
        for (int m = 1; m <= 12; m++) {
            jdbc.update("INSERT IGNORE INTO t_monthly_closing (tenant_id, work_month, confirmed_by, confirmed_at, version) "
                    + "VALUES (?, ?, 1, NOW(), 0)", TENANT, "2026-%02d".formatted(m));
        }
        jdbc.update("UPDATE t_monthly_closing SET confirmed_at = NOW(), confirmed_by = 1 WHERE tenant_id = ?", TENANT);
    }

    @AfterEach
    void shutdown() throws InterruptedException {
        pool.shutdownNow();
        pool.awaitTermination(10, TimeUnit.SECONDS);
        // 締めの判定は tenant 全体の法人未確定の依頼も数えるため、試験の依頼を残さない
        jdbc.update("DELETE FROM t_gl_auto_journal_pending");
        jdbc.update("DELETE FROM t_gl_posting_request");
    }

    static long nextId() {
        return SEQ.incrementAndGet();
    }

    TransactionTemplate tx() {
        return new TransactionTemplate(txManager);
    }

    <T> Future<T> async(Callable<T> body) {
        return pool.submit(() -> {
            loginAdmin();
            return body.call();
        });
    }

    /** 期の行 lock を別のトランザクションで持つ。{@link Hold#release()} で放す。 */
    Hold holdPeriod() throws Exception {
        return hold("SELECT id FROM t_gl_period WHERE id = ? FOR UPDATE", periodId);
    }

    Hold hold(String sql, Object... args) throws Exception {
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> f = pool.submit(() -> tx().executeWithoutResult(st -> {
            jdbc.queryForList(sql, args);
            held.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        held.await();
        return new Hold(release, f);
    }

    record Hold(CountDownLatch latch, Future<?> holder) {
        void release() throws Exception {
            latch.countDown();
            holder.get();
        }
    }

    /** 同じ処理を 2 本同時に始め、成功した数を返す。失敗は期待した種類（BusinessException・lock 競合）だけを許す。 */
    int runTwice(Callable<?> body) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        Callable<Boolean> one = () -> {
            go.await();
            try {
                body.call();
                return true;
            } catch (com.ses.common.exception.BusinessException | org.springframework.dao.PessimisticLockingFailureException e) {
                return false;
            }
        };
        Future<Boolean> a = async(one);
        Future<Boolean> b = async(one);
        go.countDown();
        return (a.get() ? 1 : 0) + (b.get() ? 1 : 0);
    }

    void closeMonth(String ym) {
        MonthCloseRequest mc = new MonthCloseRequest();
        mc.setLegalEntityId(entityId);
        mc.setWorkMonth(ym);
        closingService.closeMonth(mc);
    }

    String glMonthStatus(String ym) {
        List<String> rows = jdbc.queryForList(
                "SELECT status FROM t_gl_period_month WHERE tenant_id = ? AND legal_entity_id = ? AND work_month = ?",
                String.class, TENANT, entityId, ym);
        return rows.isEmpty() ? "OPEN" : rows.get(0);
    }

    int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    /** 取り消されていない自動仕訳の本数。 */
    int activeEntries(String sourceType, String sourceEvent) {
        return count("SELECT COUNT(*) FROM t_gl_entry e WHERE e.legal_entity_id = ? AND e.source_type = ? AND e.source_event = ? "
                + "AND e.entry_type <> 'REVERSAL' "
                + "AND NOT EXISTS (SELECT 1 FROM t_gl_entry r WHERE r.reversed_target_id = e.id)", entityId, sourceType, sourceEvent);
    }

    DraftSaveRequest journal(LocalDate date, String entryType, String debit, String credit, String yen) {
        DraftSaveRequest dr = new DraftSaveRequest();
        dr.setLegalEntityId(entityId);
        dr.setTransactionDate(date);
        dr.setEntryType(entryType);
        dr.setSummary("架空の仕訳");
        dr.setLines(List.of(line("DEBIT", debit, yen), line("CREDIT", credit, yen)));
        return dr;
    }

    LineRequest line(String side, String code, String yen) {
        LineRequest l = new LineRequest();
        l.setSide(side);
        l.setAccountId(accts.get(code).getId());
        l.setAmount(new BigDecimal(yen));
        l.setTaxCode("OUT_OF_SCOPE");
        return l;
    }

    // ---- 業務データの fixture（すべて架空） ----

    long customer() {
        long id = nextId();
        jdbc.update("INSERT INTO m_customer (id, tenant_id, legal_entity_id, company_name, deleted_flag) "
                + "VALUES (?, 'default', ?, '架空顧客', 0)", id, entityId);
        return id;
    }

    long invoice(String status) {
        long id = nextId();
        jdbc.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (?, ?, ?, ?, '2026-03', ?, 100000, 10000, 110000, '2026-03-31', 'NORMAL', 0)",
                id, entityId, customer(), "INV-R-" + id, status);
        return id;
    }

    long invoicePayment(long invoiceId) {
        long id = nextId();
        jdbc.update("INSERT INTO t_invoice_payment (id, invoice_id, paid_date, amount, fee, cancelled_flag) "
                + "VALUES (?, ?, '2026-03-31', 110000, 0, 0)", id, invoiceId);
        return id;
    }

    long engineer() {
        long id = nextId();
        jdbc.update("INSERT INTO t_engineer (id, tenant_id, legal_entity_id, full_name, employment_type, deleted_flag) "
                + "VALUES (?, 'default', ?, '架空 太郎', '正社員', 0)", id, entityId);
        return id;
    }

    /** 契約・実績まで作った BP 支払（税確認済み・税込 550,000 円）。 */
    long bpPayment(String status) {
        long id = nextId();
        long customerId = customer();
        long engineerId = engineer();
        jdbc.update("INSERT INTO t_project (id, legal_entity_id, customer_id, project_name, deleted_flag) "
                + "VALUES (?, ?, ?, '架空案件', 0)", id, entityId, customerId);
        jdbc.update("INSERT INTO t_contract (id, tenant_id, legal_entity_id, customer_id, engineer_id, project_id, "
                + "start_date, end_date, selling_price, cost_price, contract_type, deleted_flag) "
                + "VALUES (?, 'default', ?, ?, ?, ?, '2026-01-01', '2026-12-31', 800000, 500000, '準委任', 0)",
                id, entityId, customerId, engineerId, id);
        jdbc.update("INSERT INTO t_work_record (id, contract_id, work_month, actual_hours, billing_amount, payment_amount, status) "
                + "VALUES (?, ?, '2026-03', 160, 800000, 500000, '確定')", id, id);
        jdbc.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_name_snapshot, payee_company_name, "
                + "layer_order, amount, tax_rate, tax_amount, tax_inclusive_amount, tax_confirmed_flag, tax_amount_from_invoice, "
                + "service_end_date, invoice_registered_flag, deductible_ratio, company_bears_payment_flag, status, paid_date, deleted_flag) "
                + "VALUES (?, ?, '架空BP', '架空BP', 1, 500000, 0.1000, 50000, 550000, 1, 1, '2026-03-31', 1, 1.0000, 1, ?, ?, 0)",
                id, id, status, "支払済".equals(status) ? "2026-03-31" : null);
        return id;
    }

    long expense(String status) {
        long id = nextId();
        jdbc.update("INSERT INTO t_expense_request (id, engineer_id, expense_no, expense_date, category, amount, "
                + "description, counterparty_name, has_invoice_reg, ledger_only_reason, status, paid_date, version, deleted_flag) "
                + "VALUES (?, ?, ?, '2026-03-20', '交通費', 11000, '移動費', '架空交通', 1, 'NONE', ?, ?, 1, 0)",
                id, engineer(), "EX-" + id, status, "支払済".equals(status) ? "2026-03-31" : null);
        return id;
    }

    /** 業務トランザクションの外で依頼だけを作る（その場では処理しない）。 */
    Long request(String sourceType, long sourceId, String event) {
        return autoPostingService.enqueue(TENANT, entityId, sourceType, sourceId, event,
                LocalDate.of(2026, 3, 31), null, 1L);
    }

    String requestStatus(Long id) {
        return jdbc.queryForObject("SELECT status FROM t_gl_posting_request WHERE id = ?", String.class, id);
    }

    static void loginAdmin() {
        SysUser admin = new SysUser();
        admin.setId(1L);
        admin.setUsername("admin");
        admin.setPassword("dummy");
        admin.setRole("管理者");
        admin.setStatus(1);
        LoginUser lu = new LoginUser(admin, List.of(new SimpleGrantedAuthority("ROLE_管理者")), TENANT);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(lu, null, lu.getAuthorities()));
    }
}
