package com.ses.service.gl;

import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;

import static com.ses.service.gl.GlAutoPostingService.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** GL-R01〜R06: 自動仕訳の依頼・元データ・月の締めの同時実行（実 MySQL）。 */
@Tag("mysql")
@Testcontainers
class GlReviewPostingMySqlTest extends AbstractGlReviewMySqlTest {

    @Container
    static final MySQLContainer<?> MYSQL = newContainer();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        register(registry, MYSQL);
    }

    // ---------------------------------------------------------------- GL-R01

    @org.springframework.beans.factory.annotation.Autowired
    private com.ses.service.impl.DocumentNumberSequence documentNumberSequence;

    @Test
    void R01_依頼の登録でdeadlockになったら業務を成功にせず全部巻き戻す() throws Exception {
        long invoiceId = invoice("送付済");
        long shared = customer();
        long businessFirst = nextId();
        CountDownLatch bothHold = new CountDownLatch(2);

        // 相手: 同じ一意キーの依頼を先に入れ、業務側が持つ行を後で取りに行く。更新行を多くして業務側を犠牲にする
        Future<?> other = pool.submit(() -> tx().executeWithoutResult(st -> {
            for (int i = 0; i < 60; i++) {
                customer();
            }
            jdbc.update("INSERT INTO t_gl_posting_request (tenant_id, legal_entity_id, source_type, source_id, source_event, "
                    + "event_seq, work_month, transaction_date, status, attempt_count) "
                    + "VALUES ('default', ?, 'INVOICE', ?, 'INVOICE_SENT', 1, '2026-03', '2026-03-31', 'PENDING', 0)", entityId, invoiceId);
            bothHold.countDown();
            await(bothHold);
            sleep(700);
            jdbc.update("UPDATE m_customer SET company_name = '相手が更新' WHERE id = ?", shared);
            st.setRollbackOnly();
        }));

        assertThatThrownBy(() -> tx().executeWithoutResult(st -> {
            jdbc.update("INSERT INTO m_customer (id, tenant_id, legal_entity_id, company_name, deleted_flag) "
                    + "VALUES (?, 'default', ?, '業務の1件目', 0)", businessFirst, entityId);
            jdbc.update("UPDATE m_customer SET company_name = '業務が更新' WHERE id = ?", shared);
            bothHold.countDown();
            await(bothHold);
            autoPostingService.enqueue(TENANT, entityId, SRC_INVOICE, invoiceId, EVT_INVOICE_SENT,
                    LocalDate.of(2026, 3, 31), null, 1L);
            jdbc.update("UPDATE t_invoice SET remarks = '業務の2件目' WHERE id = ?", invoiceId);
        })).isInstanceOf(PessimisticLockingFailureException.class);
        other.get();

        assertThat(count("SELECT COUNT(*) FROM m_customer WHERE id = ?", businessFirst)).as("1件目").isZero();
        assertThat(count("SELECT COUNT(*) FROM t_invoice WHERE id = ? AND remarks = '業務の2件目'", invoiceId)).as("2件目").isZero();
    }

    // ---------------------------------------------------------------- GL-R02

    @ParameterizedTest
    @ValueSource(strings = {EVT_INVOICE_SENT, EVT_INVOICE_PAYMENT_RECEIVED, EVT_BP_ACCRUED, EVT_BP_PAID, EVT_EXPENSE_APPROVED, EVT_EXPENSE_PAID})
    void R02_同じ元データの別の依頼を同時に処理しても仕訳は1本(String event) throws Exception {
        Source s = source(event);
        Long a = request(s.type(), s.id(), event);
        Long b = request(s.type(), s.id(), event);
        assertThat(a).isNotEqualTo(b);

        Hold period = holdPeriod();
        Future<?> fa = async(() -> autoPostingService.dispatchRequest(a));
        Future<?> fb = async(() -> autoPostingService.dispatchRequest(b));
        sleep(1200);
        period.release();
        fa.get();
        fb.get();

        assertThat(activeEntries(s.type(), s.entryEvent())).as(event).isEqualTo(1);
        assertThat(List.of(requestStatus(a), requestStatus(b))).containsExactlyInAnyOrder("POSTED", "SKIPPED");
    }

    @Test
    void R02_元データごとに生きている自動仕訳は1本だけとDBでも守る() {
        long invoiceId = invoice("送付済");
        assertThat(autoPostingService.dispatchRequest(request(SRC_INVOICE, invoiceId, EVT_INVOICE_SENT)).getStatus()).isEqualTo("POSTED");
        GlEntryService.AutoEntryCommand again = new GlEntryService.AutoEntryCommand(TENANT, entityId, LocalDate.of(2026, 3, 31),
                "NORMAL", "二重の計上", SRC_INVOICE, invoiceId, EVT_INVOICE_SENT, 0, null,
                List.of(line("DEBIT", "1130", "110000"), line("CREDIT", "4110", "110000")), 1L, "admin");
        assertThatThrownBy(() -> entryService.postAutoEntry(again)).hasMessageContaining("sourceAlreadyPosted");
        assertThat(activeEntries(SRC_INVOICE, EVT_INVOICE_SENT)).isEqualTo(1);

        // 取り消した後は、同じ元データでもう一度計上できる
        jdbc.update("UPDATE t_invoice SET status = '未送付' WHERE id = ?", invoiceId);
        assertThat(autoPostingService.dispatchRequest(request(SRC_INVOICE, invoiceId, EVT_INVOICE_UNSENT)).getStatus()).isEqualTo("POSTED");
        jdbc.update("UPDATE t_invoice SET status = '送付済' WHERE id = ?", invoiceId);
        assertThat(autoPostingService.dispatchRequest(request(SRC_INVOICE, invoiceId, EVT_INVOICE_SENT)).getStatus()).isEqualTo("POSTED");
        assertThat(activeEntries(SRC_INVOICE, EVT_INVOICE_SENT)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- GL-R03

    @ParameterizedTest
    @ValueSource(strings = {EVT_INVOICE_SENT, EVT_INVOICE_PAYMENT_RECEIVED, EVT_BP_ACCRUED, EVT_BP_PAID, EVT_EXPENSE_APPROVED, EVT_EXPENSE_PAID})
    void R03_計上がcommitする前に取消が動いても取消の仕訳ができる(String event) throws Exception {
        Source s = source(event);
        Long posting = request(s.type(), s.id(), event);

        Hold period = holdPeriod();
        Future<?> fp = async(() -> autoPostingService.dispatchRequest(posting));
        waitUntilProcessing(posting);
        sleep(500);
        Future<Long> fc = async(() -> {
            if (SRC_INVOICE.equals(s.type())) {
                // 業務の「未送付に戻す」。計上側が請求書の行を持っている間は、ここで終わりを待つ
                jdbc.update("UPDATE t_invoice SET status = '未送付' WHERE id = ?", s.id());
            }
            Long cancel = request(s.type(), s.id(), s.cancelEvent());
            autoPostingService.dispatchRequest(cancel);
            return cancel;
        });
        sleep(1000);
        period.release();
        fp.get();

        assertThat(requestStatus(posting)).isEqualTo("POSTED");
        assertThat(requestStatus(fc.get())).isEqualTo("POSTED");
        assertThat(activeEntries(s.type(), s.entryEvent())).as(event).isZero();
    }

    @Test
    void R03_計上が元データのlockを取る前に取消が動いたらSKIPPEDにせず後でやり直す() {
        long bpId = bpPayment("未払");
        Long posting = request(SRC_BP_PAYMENT, bpId, EVT_BP_ACCRUED);
        jdbc.update("UPDATE t_gl_posting_request SET status = 'PROCESSING', updated_at = NOW() WHERE id = ?", posting);
        Long cancel = request(SRC_BP_PAYMENT, bpId, EVT_BP_ACCRUAL_CANCELLED);

        autoPostingService.dispatchRequest(cancel);
        assertThat(requestStatus(cancel)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT next_attempt_at FROM t_gl_posting_request WHERE id = ?", LocalDateTime.class, cancel)).isNotNull();

        jdbc.update("UPDATE t_gl_posting_request SET status = 'PENDING' WHERE id = ?", posting);
        autoPostingService.dispatchRequest(posting);
        assertThat(activeEntries(SRC_BP_PAYMENT, EVT_BP_ACCRUED)).isEqualTo(1);
        autoPostingService.dispatchRequest(cancel);
        assertThat(requestStatus(cancel)).isEqualTo("POSTED");
        assertThat(activeEntries(SRC_BP_PAYMENT, EVT_BP_ACCRUED)).isZero();
    }

    // ---------------------------------------------------------------- GL-R04

    @ParameterizedTest
    @ValueSource(strings = {"DRAFT", "STOPPED"})
    void R04_締めがlockを待つ間に入った下書きや止まった一覧を見て締めを断る(String kind) throws Exception {
        Hold period = holdPeriod();
        Future<Throwable> closing = async(() -> {
            try {
                closeMonth("2026-04");
                return null;
            } catch (RuntimeException e) {
                return e;
            }
        });
        sleep(1000);
        if ("DRAFT".equals(kind)) {
            DraftSaveRequest dr = journal(LocalDate.of(2026, 4, 10), "NORMAL", "1120", "4110", "1000");
            entryService.createDraft(dr);
        } else {
            jdbc.update("INSERT INTO t_gl_auto_journal_pending (tenant_id, legal_entity_id, work_month, source_type, source_id, "
                    + "source_event, reason_code, reason_message, status, created_at) "
                    + "VALUES ('default', ?, '2026-04', 'INVOICE', 1, 'INVOICE_SENT', 'X', '架空', 'PENDING', NOW())", entityId);
        }
        period.release();

        assertThat(closing.get()).isNotNull()
                .hasMessageContaining("DRAFT".equals(kind) ? "draftsRemain" : "pendingAutoJournal");
        assertThat(glMonthStatus("2026-04")).isEqualTo("OPEN");
    }

    // ---------------------------------------------------------------- GL-R05

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "PROCESSING", "UNASSIGNED"})
    void R05_作成待ちや作成中の依頼が残る月は締められない(String kind) {
        Long id = request(SRC_BP_PAYMENT, bpPayment("未払"), EVT_BP_ACCRUED);
        if ("PROCESSING".equals(kind)) {
            jdbc.update("UPDATE t_gl_posting_request SET status = 'PROCESSING' WHERE id = ?", id);
        } else if ("UNASSIGNED".equals(kind)) {
            jdbc.update("UPDATE t_gl_posting_request SET legal_entity_id = NULL WHERE id = ?", id);
        }
        assertThatThrownBy(() -> closeMonth("2026-03")).hasMessageContaining("postingInProgress");
        assertThat(glMonthStatus("2026-03")).isEqualTo("OPEN");
        assertThat(yearEndService.getChecklist(entityId, periodId).getItems())
                .anySatisfy(i -> {
                    assertThat(i.getCode()).isEqualTo("NO_POSTING_IN_PROGRESS");
                    assertThat(i.getLevel()).isEqualTo("BLOCKER");
                });
        // 依頼と関係の無い月は、今までどおり締められる
        closeMonth("2026-02");
        assertThat(glMonthStatus("2026-02")).isEqualTo("CLOSED");
    }

    // ---------------------------------------------------------------- GL-R16・R24

    @Test
    void R16_同じ依頼番号の即時確定は同時に送っても1回だけ計上する() throws Exception {
        DraftSaveRequest dr = journal(LocalDate.of(2026, 3, 10), "NORMAL", "1120", "4110", "1000");
        dr.setRequestKey("11111111-aaaa-bbbb-cccc-000000000001");
        assertThat(runTwice(() -> entryService.postDirect(dr))).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE legal_entity_id = ?", entityId)).isEqualTo(1);

        // 失敗した時は番号も残らず、直して同じ番号で送り直せる
        DraftSaveRequest broken = journal(LocalDate.of(2026, 3, 10), "NORMAL", "1120", "4110", "1000");
        broken.setRequestKey("11111111-aaaa-bbbb-cccc-000000000002");
        broken.getLines().get(0).setAmount(new java.math.BigDecimal("999"));
        assertThatThrownBy(() -> entryService.postDirect(broken)).isInstanceOf(com.ses.common.exception.BusinessException.class);
        broken.getLines().get(0).setAmount(new java.math.BigDecimal("1000"));
        entryService.postDirect(broken);
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE legal_entity_id = ?", entityId)).isEqualTo(2);
    }

    /** #1855: 3 つ以上が同時に届いても deadlock にならず、全員が同じ仕訳を受け取る。 */
    @Test
    void 同じ依頼番号の即時確定を5つ同時に送ると全部が同じ仕訳を返す() throws Exception {
        DraftSaveRequest dr = journal(LocalDate.of(2026, 3, 11), "NORMAL", "1120", "4110", "1000");
        dr.setRequestKey("11111111-aaaa-bbbb-cccc-000000001855");
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<Long>> results = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            results.add(async(() -> {
                go.await();
                return entryService.postDirect(dr).getId();
            }));
        }
        go.countDown();
        java.util.Set<Long> entryIds = new java.util.HashSet<>();
        for (java.util.concurrent.Future<Long> result : results) {
            entryIds.add(result.get());
        }
        assertThat(entryIds).hasSize(1);
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE legal_entity_id = ?", entityId)).isEqualTo(1);
    }

    /** #1854: 見積番号・注文番号は、同時に採番しても待つだけで、重ならず deadlock にもならない。 */
    @Test
    void 番号の採番は6つ同時でも重ならない() throws Exception {
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<Long>> results = new java.util.ArrayList<>();
        for (int i = 0; i < 6; i++) {
            results.add(async(() -> {
                go.await();
                return tx().execute(st -> {
                    // 先に読んで、古い snapshot のまま採番する時の動きも確かめる
                    jdbc.queryForList("SELECT MAX(quotation_no) FROM t_quotation");
                    return documentNumberSequence.next("QUOTATION", "209912", 7);
                });
            }));
        }
        go.countDown();
        List<Long> numbers = new java.util.ArrayList<>();
        for (java.util.concurrent.Future<Long> result : results) {
            numbers.add(result.get());
        }
        assertThat(numbers).containsExactlyInAnyOrder(8L, 9L, 10L, 11L, 12L, 13L);
    }

    @Test
    void R24_軽減8パーセントの売上返還は消費税の集計で返還等対価に出る() {
        long original = invoice("送付済");
        long ret = nextId();
        jdbc.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, taxable_10, tax_10, taxable_8, tax_8, exempt_amount, issued_date, invoice_type, "
                + "original_invoice_id, deleted_flag) VALUES (?, ?, (SELECT c.id FROM m_customer c WHERE c.legal_entity_id = ? LIMIT 1), ?, "
                + "'2026-03', '送付済', -10000, -800, -10800, 0, 0, -10000, -800, 0, '2026-03-31', 'RETURN', ?, 0)",
                ret, entityId, entityId, "INV-RET-" + ret, original);
        Long req = request(SRC_INVOICE_RETURN, ret, EVT_INVOICE_RETURN_SENT);
        autoPostingService.dispatchRequest(req);
        assertThat(requestStatus(req)).isEqualTo("POSTED");

        var summary = yearEndService.getConsumptionTaxSummary(entityId, periodId);
        assertThat(summary.getEstimate().salesRefundExcl()).isEqualByComparingTo("10000");
        assertThat(summary.getEstimate().refundNationalTax()).isEqualByComparingTo("624");
        assertThat(summary.getEstimate().taxableSalesExcl()).isEqualByComparingTo("0");
    }

    // ---------------------------------------------------------------- GL-R06

    @Test
    void R06_lock待ちのtimeoutは後で自動でやり直し上限を超えたら止まった一覧へ出す() throws Exception {
        Long id = request(SRC_INVOICE, invoice("送付済"), EVT_INVOICE_SENT);
        Hold period = holdPeriod();
        autoPostingService.dispatchRequest(id);
        period.release();
        assertThat(requestStatus(id)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT next_attempt_at FROM t_gl_posting_request WHERE id = ?", LocalDateTime.class, id)).isNotNull();
        assertThat(count("SELECT COUNT(*) FROM t_gl_auto_journal_pending WHERE posting_request_id = ?", id)).isZero();

        // 次の時刻が来るまでは拾わず、来たら scheduler の処理で仕訳になる
        assertThat(autoPostingService.processPendingForTenant(TENANT, 100)).isZero();
        jdbc.update("UPDATE t_gl_posting_request SET next_attempt_at = '2020-01-01' WHERE id = ?", id);
        assertThat(autoPostingService.processPendingForTenant(TENANT, 100)).isEqualTo(1);
        assertThat(requestStatus(id)).isEqualTo("POSTED");
        assertThat(activeEntries(SRC_INVOICE, EVT_INVOICE_SENT)).isEqualTo(1);

        Long limit = request(SRC_INVOICE, invoice("送付済"), EVT_INVOICE_SENT);
        jdbc.update("UPDATE t_gl_posting_request SET attempt_count = 4 WHERE id = ?", limit);
        Hold again = holdPeriod();
        autoPostingService.dispatchRequest(limit);
        again.release();
        assertThat(requestStatus(limit)).isEqualTo("STOPPED");
        assertThat(count("SELECT COUNT(*) FROM t_gl_auto_journal_pending WHERE posting_request_id = ? AND status = 'PENDING'", limit)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- helpers

    record Source(String type, long id, String entryEvent, String cancelEvent) {}

    private Source source(String event) {
        return switch (event) {
            case EVT_INVOICE_SENT -> new Source(SRC_INVOICE, invoice("送付済"), event, EVT_INVOICE_UNSENT);
            case EVT_INVOICE_PAYMENT_RECEIVED -> {
                long id = invoicePayment(invoice("入金済"));
                yield new Source(SRC_INVOICE_PAYMENT, id, "PAYMENT:" + id, EVT_INVOICE_PAYMENT_CANCELLED);
            }
            case EVT_BP_ACCRUED -> new Source(SRC_BP_PAYMENT, bpPayment("未払"), event, EVT_BP_ACCRUAL_CANCELLED);
            case EVT_BP_PAID -> new Source(SRC_BP_PAYMENT, bpPayment("支払済"), event, EVT_BP_PAID_CANCELLED);
            case EVT_EXPENSE_APPROVED -> new Source(SRC_EXPENSE_REQUEST, expense("承認済"), event, EVT_EXPENSE_APPROVAL_CANCELLED);
            case EVT_EXPENSE_PAID -> new Source(SRC_EXPENSE_REQUEST, expense("支払済"), event, EVT_EXPENSE_PAID_CANCELLED);
            default -> throw new IllegalArgumentException(event);
        };
    }

    private void waitUntilProcessing(Long id) {
        for (int i = 0; i < 50 && !"PROCESSING".equals(requestStatus(id)); i++) {
            sleep(50);
        }
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
