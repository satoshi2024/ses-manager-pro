package com.ses.service.gl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.gl.GlBankStatementDtos.MatchExistingRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchPaymentsRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralSaveRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationRunRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DisposalRequest;
import com.ses.dto.gl.GlFixedAssetDtos.FixedAssetSaveRequest;
import com.ses.dto.gl.GlJournalDtos.CorrectRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.dto.gl.GlJournalDtos.ReverseRequest;
import com.ses.dto.gl.GlYearEndDtos.FinalizePeriodRequest;
import com.ses.dto.gl.GlYearEndDtos.IncomeTaxDraftRequest;
import com.ses.dto.gl.GlYearEndDtos.TaxSettlementDraftRequest;
import com.ses.service.InvoiceService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** GL-R07〜R23: 決算の下書き・固定資産・前払費用・期の確定・銀行明細の同時実行（実 MySQL）。 */
@Tag("mysql")
@Testcontainers
class GlReviewLedgerMySqlTest extends AbstractGlReviewMySqlTest {

    @Container
    static final MySQLContainer<?> MYSQL = newContainer();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        register(registry, MYSQL);
    }

    @Autowired GlBankStatementService bankService;
    @Autowired InvoiceService invoiceService;
    @Autowired GlFreeeComparisonService comparisonService;

    // ---------------------------------------------------------------- GL-R07

    @ParameterizedTest
    @ValueSource(strings = {"TAX_SETTLEMENT", "INCOME_TAX"})
    void R07_決算の下書きを同時に2回押しても1件だけ(String kind) throws Exception {
        entryService.postDirect(journal(LocalDate.of(2026, 5, 1), "NORMAL", "1120", "2180", "50000"));
        Hold period = holdPeriod();
        Future<Integer> two = pool.submit(() -> runTwice(() -> {
            if ("INCOME_TAX".equals(kind)) {
                IncomeTaxDraftRequest r = new IncomeTaxDraftRequest();
                r.setLegalEntityId(entityId);
                r.setPeriodId(periodId);
                r.setTaxAmount(new BigDecimal("70000"));
                return yearEndService.createIncomeTaxDraft(r);
            }
            TaxSettlementDraftRequest r = new TaxSettlementDraftRequest();
            r.setLegalEntityId(entityId);
            r.setPeriodId(periodId);
            r.setOverridePayableAmount(new BigDecimal("50000"));
            return yearEndService.createTaxSettlementDraft(r);
        }));
        Thread.sleep(1000);
        period.release();
        two.get();
        assertThat(drafts("%")).isEqualTo(1);
    }

    // ---------------------------------------------------------------- GL-R08

    @Test
    void R08_前払費用の振替の下書きを同時に2回作っても1件だけで台帳とつながる() throws Exception {
        for (int m = 1; m <= 6; m++) {
            deferral("2026-%02d".formatted(m));
        }
        for (int m = 1; m <= 6; m++) {
            String ym = "2026-%02d".formatted(m);
            runTwice(() -> fixedAssetService.generateDeferralDrafts(entityId, ym));
        }
        // 予定ごと・月ごとに 1 件。下書きはすべて予定の行からたどれる
        int planned = count("SELECT COUNT(*) FROM t_deferral_schedule_line l JOIN t_deferral_schedule s ON s.id = l.schedule_id "
                + "WHERE s.legal_entity_id = ? AND l.status = 'DRAFT'", entityId);
        assertThat(planned).isEqualTo(6);
        assertThat(drafts("%")).isEqualTo(planned);
        assertThat(count("SELECT COUNT(*) FROM t_gl_draft d WHERE d.legal_entity_id = ? AND NOT EXISTS "
                + "(SELECT 1 FROM t_deferral_schedule_line l WHERE l.draft_id = d.id)", entityId)).as("切れた下書き").isZero();
    }

    // ---------------------------------------------------------------- GL-R09

    @Test
    void R09_決算整理を2回訂正しても決算整理前の試算表は変わらない() {
        LocalDate day = LocalDate.of(2026, 10, 31);
        EntryView adj = entryService.postDirect(journal(day, "CLOSING_ADJ", "6240", "2110", "30000"));
        assertThat(periodDebit(false)).isEqualByComparingTo("0");

        EntryView first = correct(adj.getId(), day, "20000");
        EntryView second = correct(first.getId(), day, "25000");

        assertThat(periodDebit(false)).as("決算整理前").isEqualByComparingTo("0");
        assertThat(periodNet("6240")).as("決算整理後").isEqualByComparingTo("25000");
        // 元の仕訳から訂正をたどれる
        assertThat(entryService.getEntry(adj.getId()).getLinkedCorrectionEntryIds()).containsExactly(first.getId());
        assertThat(entryService.getEntry(first.getId()).getLinkedCorrectionEntryIds()).containsExactly(second.getId());
    }

    // ---------------------------------------------------------------- GL-R10

    @Test
    void R10_取消した償却を同時に2回やり直しても下書きは1件で台帳とつながる() throws Exception {
        long asset = asset("FA-R10", "400000");
        fixedAssetService.runDepreciation(depr("YEAR_END", null));
        reverse(postOnlyDraft());

        runTwice(() -> fixedAssetService.runDepreciation(depr("YEAR_END", null)));

        assertThat(drafts("%")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM t_gl_draft d WHERE d.legal_entity_id = ? AND d.deleted_flag = 0 AND NOT EXISTS "
                + "(SELECT 1 FROM t_fixed_asset_depreciation p WHERE p.draft_id = d.id AND p.fixed_asset_id = ?)",
                entityId, asset)).as("切れた下書き").isZero();
    }

    @Test
    void R10_月次と期末の償却を同時に動かしても片方だけが作られる() throws Exception {
        asset("FA-R10B", "400000");
        CountDownLatch go = new CountDownLatch(1);
        Callable<Boolean> monthly = () -> {
            go.await();
            return ok(() -> fixedAssetService.runDepreciation(depr("MONTHLY", "2026-12")));
        };
        Callable<Boolean> yearEnd = () -> {
            go.await();
            return ok(() -> fixedAssetService.runDepreciation(depr("YEAR_END", null)));
        };
        Future<Boolean> a = async(monthly);
        Future<Boolean> b = async(yearEnd);
        go.countDown();
        a.get();
        b.get();
        BigDecimal total = jdbc.queryForObject("SELECT COALESCE(SUM(l.amount), 0) FROM t_gl_draft_line l JOIN t_gl_draft d ON d.id = l.draft_id "
                + "WHERE d.legal_entity_id = ? AND l.side = 'DEBIT'", BigDecimal.class, entityId);
        BigDecimal yearAmount = jdbc.queryForObject("SELECT MAX(depreciation_limit) FROM t_fixed_asset_depreciation "
                + "WHERE legal_entity_id = ?", BigDecimal.class, entityId);
        assertThat(total).as("償却費の合計が 1 年分の限度額を超えない").isLessThanOrEqualTo(yearAmount);
    }

    @Test
    void R10_初回の償却を同時に2回押しても500にならない() throws Exception {
        asset("FA-R10C", "400000");
        // runTwice は BusinessException と lock の競合だけを許す（一意キーの重複はそのまま失敗になる）
        runTwice(() -> fixedAssetService.runDepreciation(depr("YEAR_END", null)));
        assertThat(drafts("%")).isEqualTo(1);
    }

    // ---------------------------------------------------------------- GL-R11

    @Test
    void R11_除却を同時に2回押しても下書きは1件() throws Exception {
        // 償却しない資産（期中の償却が 0）なので一意キーに当たらない
        long id = asset("FA-R11", "400000");
        DisposalRequest r = new DisposalRequest();
        r.setDisposalType("RETIREMENT");
        r.setDisposalDate(LocalDate.of(2026, 1, 1));
        runTwice(() -> fixedAssetService.disposeAsset(id, r));
        assertThat(count("SELECT COUNT(*) FROM t_gl_draft WHERE legal_entity_id = ? AND summary LIKE '固定資産除却%'", entityId))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM t_fixed_asset a JOIN t_gl_draft d ON d.id = a.disposal_draft_id WHERE a.id = ?", id))
                .isEqualTo(1);
    }

    // ---------------------------------------------------------------- GL-R12

    @ParameterizedTest
    @ValueSource(strings = {"NEW", "LEGACY_MANUAL"})
    void R12_台帳から作った仕訳は訂正できず取消だけできる(String kind) {
        deferral("2026-05");
        asset("FA-R12", "400000");
        fixedAssetService.generateDeferralDrafts(entityId, "2026-05");
        fixedAssetService.runDepreciation(depr("YEAR_END", null));
        for (Long draftId : jdbc.queryForList("SELECT id FROM t_gl_draft WHERE legal_entity_id = ?", Long.class, entityId)) {
            if ("LEGACY_MANUAL".equals(kind)) {
                // 専用の種類を付ける前に作った下書き
                jdbc.update("UPDATE t_gl_draft SET source_type = 'MANUAL', source_id = NULL, source_event = NULL WHERE id = ?", draftId);
            }
            EntryView posted = entryService.postDraft(draftId, null);
            assertThatThrownBy(() -> correct(posted.getId(), posted.getTransactionDate(), "1"))
                    .isInstanceOf(BusinessException.class);
            reverse(posted);
        }
        assertThat(count("SELECT COUNT(*) FROM t_fixed_asset_depreciation WHERE legal_entity_id = ? AND status = 'REVERSED'",
                entityId)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- GL-R13

    @Test
    void R13_期の確定がlockを待つ間に下書きが入ったら確定しない() throws Exception {
        entryService.postDirect(journal(LocalDate.of(2026, 5, 1), "NORMAL", "1120", "4110", "100000"));
        for (int m = 1; m <= 12; m++) {
            closeMonth("2026-%02d".formatted(m));
        }
        FinalizePeriodRequest r = new FinalizePeriodRequest();
        r.setLegalEntityId(entityId);
        r.setPeriodId(periodId);
        r.setReason("架空の確定");
        assertThat(yearEndService.getChecklist(entityId, periodId).getItems().stream()
                .filter(i -> "BLOCKER".equals(i.getLevel())).map(i -> i.getCode() + ":" + i.getDetail())).isEmpty();

        Hold period = holdPeriod();
        Future<Boolean> finalizing = async(() -> ok(() -> yearEndService.finalizeAndCarryForward(r)));
        Thread.sleep(1500);
        entryService.createDraft(journal(LocalDate.of(2026, 5, 10), "NORMAL", "1120", "4110", "1000"));
        period.release();

        assertThat(finalizing.get()).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM t_gl_period WHERE id = ?", String.class, periodId)).isNotEqualTo("FINALIZED");
    }

    // ---------------------------------------------------------------- GL-R14

    @Test
    void R14_期間の重なる銀行CSVを同時に取り込んでも明細は二重にならない() throws Exception {
        long account = bankAccount();
        MockMultipartFile a = csv("a.csv", "2026-8-21");
        MockMultipartFile b = csv("b.csv", "2026-8-20");
        Hold hold = hold("SELECT id FROM t_issuer_bank_account WHERE id = ? FOR UPDATE", account);
        Future<Boolean> f1 = async(() -> ok(() -> bankService.importStatement(account, a)));
        Future<Boolean> f2 = async(() -> ok(() -> bankService.importStatement(account, b)));
        Thread.sleep(1500);
        hold.release();
        f1.get();
        f2.get();
        assertThat(count("SELECT COUNT(*) FROM t_bank_statement_line WHERE bank_account_id = ?", account)).isEqualTo(2);
    }

    // ---------------------------------------------------------------- GL-R15

    @Test
    void R15_BP支払が別の画面で先に支払済になったら古い状態のまま対応づけない() throws Exception {
        openBusinessMonth("2026-03");
        long account = bankAccount();
        long other = bankAccount();
        long bp = bpPayment("未払");
        long line = bankLine(account, "WITHDRAWAL", "550000");
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> screen = pool.submit(() -> tx().executeWithoutResult(st -> {
            jdbc.update("UPDATE t_bp_payment SET status = '支払済', paid_date = '2026-03-31', paid_bank_account_id = ?, "
                    + "version = version + 1 WHERE id = ?", other, bp);
            held.countDown();
            waitFor(release);
        }));
        held.await();
        MatchPaymentsRequest r = new MatchPaymentsRequest();
        r.setBpPaymentIds(List.of(bp));
        Future<Boolean> match = async(() -> ok(() -> bankService.matchPayments(line, r)));
        Thread.sleep(1500);
        release.countDown();
        screen.get();

        // 別の口座で支払済なので断る。対応づけだけが残らない
        assertThat(match.get()).isFalse();
        assertThat(count("SELECT COUNT(*) FROM t_bank_statement_line_link WHERE line_id = ?", line)).isZero();
    }

    @Test
    void R15_取り消している途中の仕訳へは対応づけない() throws Exception {
        long account = bankAccount();
        DraftSaveRequest dr = journal(LocalDate.of(2026, 3, 31), "NORMAL", "1120", "4110", "7000");
        dr.getLines().get(0).setSubledgerType("BANK_ACCOUNT");
        dr.getLines().get(0).setSubledgerId(account);
        EntryView entry = entryService.postDirect(dr);
        long line = bankLine(account, "DEPOSIT", "7000");
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> cancelling = async(() -> {
            tx().executeWithoutResult(st -> {
                reverse(entry);
                held.countDown();
                waitFor(release);
            });
            return null;
        });
        held.await();
        MatchExistingRequest r = new MatchExistingRequest();
        r.setLinkType("GL_ENTRY");
        r.setTargetId(entry.getId());
        Future<Boolean> match = async(() -> ok(() -> bankService.matchExisting(line, r)));
        Thread.sleep(1500);
        release.countDown();
        cancelling.get();

        assertThat(match.get()).isFalse();
        assertThat(count("SELECT COUNT(*) FROM t_bank_statement_line_link WHERE line_id = ?", line)).isZero();
    }

    // ---------------------------------------------------------------- GL-R17・R18

    @Test
    void R17_少額特例の年間の上限は同時に保存しても超えない() throws Exception {
        for (int i = 0; i < 10; i++) {
            fixedAssetService.createAsset(sme("FA-S" + i, "280000"));
        }
        // 残り 200,000 円に 150,000 円を 2 件
        CountDownLatch go = new CountDownLatch(1);
        Future<Boolean> a = async(() -> { go.await(); return ok(() -> fixedAssetService.createAsset(sme("FA-SA", "150000"))); });
        Future<Boolean> b = async(() -> { go.await(); return ok(() -> fixedAssetService.createAsset(sme("FA-SB", "150000"))); });
        go.countDown();
        assertThat((a.get() ? 1 : 0) + (b.get() ? 1 : 0)).isEqualTo(1);
    }

    @Test
    void R18_注記の初回の保存を同時に2回押しても500にならない() throws Exception {
        Hold period = holdPeriod();
        Future<Integer> two = pool.submit(() -> runTwice(() -> yearEndService.saveNotes(entityId, periodId,
                new com.ses.dto.gl.GlYearEndDtos.StatementNotesView())));
        Thread.sleep(800);
        period.release();
        two.get();
        assertThat(count("SELECT COUNT(*) FROM t_gl_statement_note WHERE period_id = ?", periodId)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- GL-R20・R21

    @Test
    void R20_償却の下書きがcommitされる前に始めた変更も断る() throws Exception {
        long id = asset("FA-R20B", "400000");
        FixedAssetSaveRequest edit = assetReq("FA-R20B", "900000");
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Future<?> run = async(() -> {
            tx().executeWithoutResult(st -> {
                fixedAssetService.runDepreciation(depr("YEAR_END", null));
                held.countDown();
                waitFor(release);
            });
            return null;
        });
        held.await();
        Future<Boolean> update = async(() -> ok(() -> fixedAssetService.updateAsset(id, edit)));
        Thread.sleep(1000);
        release.countDown();
        run.get();
        assertThat(update.get()).isFalse();
    }

    @Test
    void R21_振替の下書きが残る前払費用は消せない() {
        long id = deferral("2026-05");
        fixedAssetService.generateDeferralDrafts(entityId, "2026-05");
        assertThatThrownBy(() -> fixedAssetService.deleteDeferral(id)).isInstanceOf(BusinessException.class);
    }

    // ---------------------------------------------------------------- GL-R22・R23

    @Test
    void R22_支払月が締まっていたらBPの支払済を戻せない() {
        openBusinessMonth("2026-03");
        long bp = bpPayment("支払済");
        jdbc.update("UPDATE t_bp_payment SET paid_date = '2026-04-30' WHERE id = ?", bp);
        closeMonth("2026-04");
        assertThatThrownBy(() -> invoiceService.changeBpPaymentStatus(bp, "未払", null)).isInstanceOf(BusinessException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM t_bp_payment WHERE id = ?", String.class, bp)).isEqualTo("支払済");
    }

    @Test
    void R23_銀行の対応づけは業務の取消と同じ順にlockしdeadlockにならない() throws Exception {
        openBusinessMonth("2026-03");
        long account = bankAccount();
        long bp = bpPayment("未払");
        long line = bankLine(account, "WITHDRAWAL", "550000");
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        // 業務の取消と同じ順: BP → 銀行明細
        Future<?> business = pool.submit(() -> tx().executeWithoutResult(st -> {
            jdbc.queryForList("SELECT id FROM t_bp_payment WHERE id = ? FOR UPDATE", bp);
            held.countDown();
            waitFor(release);
            jdbc.queryForList("SELECT id FROM t_bank_statement_line WHERE id = ? FOR UPDATE", line);
        }));
        held.await();
        MatchPaymentsRequest r = new MatchPaymentsRequest();
        r.setBpPaymentIds(List.of(bp));
        Future<?> match = async(() -> bankService.matchPayments(line, r));
        Thread.sleep(1000);
        release.countDown();
        business.get();
        match.get();
        assertThat(count("SELECT COUNT(*) FROM t_bank_statement_line_link WHERE line_id = ?", line)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- #1902・#1903

    @Test
    void 同じ版のBP支払の税を2人が同時に保存しても片方だけが通る_1902() throws Exception {
        openBusinessMonth("2026-03");
        long bp = bpPayment("未払");
        Integer opened = jdbc.queryForObject("SELECT version FROM t_bp_payment WHERE id = ?", Integer.class, bp);
        Hold row = hold("SELECT id FROM t_bp_payment WHERE id = ? FOR UPDATE", bp);
        Future<Boolean> a = async(() -> ok(() -> autoPostingService.updateBpPaymentTax(bp, tax(opened, "49999"))));
        Future<Boolean> b = async(() -> ok(() -> autoPostingService.updateBpPaymentTax(bp, tax(opened, "49998"))));
        Thread.sleep(1000);
        row.release();
        assertThat(List.of(a.get(), b.get())).containsExactlyInAnyOrder(true, false);
        assertThat(jdbc.queryForObject("SELECT tax_amount FROM t_bp_payment WHERE id = ?", BigDecimal.class, bp))
                .isEqualByComparingTo(a.get() ? "49999" : "49998");
    }

    private static com.ses.dto.gl.GlAutoPostingDtos.BpPaymentTaxUpdateRequest tax(Integer version, String amount) {
        com.ses.dto.gl.GlAutoPostingDtos.BpPaymentTaxUpdateRequest r = new com.ses.dto.gl.GlAutoPostingDtos.BpPaymentTaxUpdateRequest();
        r.setVersion(version);
        r.setServiceEndDate(LocalDate.of(2026, 3, 31));
        r.setTaxRate(new BigDecimal("0.1"));
        r.setTaxAmount(new BigDecimal(amount));
        r.setCompanyBearsPayment(true);
        return r;
    }

    @Test
    void 取込済みの月の試算表を同時に取り込んでも控えは1件だけ増える_1903() throws Exception {
        String month = "2026-05";
        comparisonService.importTrialFromCsv(entityId, month, trial());
        // ほかの取込が終わっていない間は、待たずに断る
        Hold other = hold("SELECT id FROM t_gl_freee_comparison WHERE legal_entity_id = ? AND target_month = ? FOR UPDATE", entityId, month);
        for (Callable<?> body : List.<Callable<?>>of(
                () -> comparisonService.importTrialFromCsv(entityId, month, trial()),
                () -> comparisonService.recordEmptyTrial(entityId, month, "PL"))) {
            assertThatThrownBy(body::call).isInstanceOf(BusinessException.class).hasMessageContaining("optimisticLock");
        }
        other.release();
        assertThat(trialSnapshots(month)).isEqualTo(1);
        // 取込が終わった後の取り直しは、今までどおり追記する
        comparisonService.importTrialFromCsv(entityId, month, trial());
        assertThat(trialSnapshots(month)).isEqualTo(2);
    }

    @Test
    void まだ取り込んでいない月の同時の取込もdeadlockにならず成功した分だけ残る_1903() throws Exception {
        for (int m = 6; m <= 9; m++) {
            String month = "2026-0" + m;
            int succeeded = runTwice(() -> comparisonService.importTrialFromCsv(entityId, month, trial()));
            assertThat(succeeded).isGreaterThanOrEqualTo(1);
            assertThat(trialSnapshots(month)).isEqualTo(succeeded);
        }
    }

    private int trialSnapshots(String month) {
        return count("SELECT COUNT(*) FROM t_gl_freee_trial_snapshot WHERE legal_entity_id = ? AND target_month = ?", entityId, month);
    }

    private static java.io.InputStream trial() {
        return new java.io.ByteArrayInputStream("""
                区分,勘定科目ID,勘定科目名,期首残高,借方金額,貸方金額,期末残高
                BS,101,普通預金,0,1000,0,1000
                PL,301,売上高,0,0,1000,1000
                """.getBytes(StandardCharsets.UTF_8));
    }

    // ---------------------------------------------------------------- helpers

    /** 成功したか。断られた（BusinessException）・lock の競合だけを失敗として扱い、ほかの例外（500 になる物）はそのまま投げる。 */
    private static boolean ok(Callable<?> body) throws Exception {
        try {
            body.call();
            return true;
        } catch (BusinessException | org.springframework.dao.PessimisticLockingFailureException e) {
            return false;
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 作業月の業務の締めを開ける（BP の状態を変えられるようにする）。 */
    private void openBusinessMonth(String ym) {
        jdbc.update("UPDATE t_monthly_closing SET confirmed_at = NULL, confirmed_by = NULL WHERE tenant_id = ? AND work_month = ?",
                TENANT, ym);
    }

    private int drafts(String summaryLike) {
        return count("SELECT COUNT(*) FROM t_gl_draft WHERE legal_entity_id = ? AND deleted_flag = 0 AND summary LIKE ?", entityId, summaryLike);
    }

    private EntryView postOnlyDraft() {
        Long id = jdbc.queryForObject("SELECT id FROM t_gl_draft WHERE legal_entity_id = ?", Long.class, entityId);
        return entryService.postDraft(id, null);
    }

    private EntryView reverse(EntryView entry) {
        ReverseRequest r = new ReverseRequest();
        r.setReason("架空の取消");
        return entryService.reverseEntry(entry.getId(), r);
    }

    private EntryView correct(Long entryId, LocalDate day, String yen) {
        CorrectRequest c = new CorrectRequest();
        c.setReason("架空の訂正");
        c.setCorrectedDate(day);
        c.setCorrectedSummary("架空の訂正");
        c.setCorrectedLines(List.of(line("DEBIT", "6240", yen), line("CREDIT", "2110", yen)));
        return entryService.correctEntry(entryId, c);
    }

    private BigDecimal periodDebit(boolean includeClosingAdj) {
        return bookService.getTrialBalance(entityId, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), includeClosingAdj)
                .getSumPeriodDebit();
    }

    private BigDecimal periodNet(String code) {
        return bookService.getTrialBalance(entityId, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), true).getRows().stream()
                .filter(r -> code.equals(r.getAccountCode())).findFirst().orElseThrow().getClosingDebit();
    }

    private long asset(String code, String cost) {
        return fixedAssetService.createAsset(assetReq(code, cost)).getId();
    }

    private FixedAssetSaveRequest assetReq(String code, String cost) {
        FixedAssetSaveRequest r = new FixedAssetSaveRequest();
        r.setLegalEntityId(entityId);
        r.setAssetCode(code);
        r.setName("架空の備品");
        r.setAssetKind("TANGIBLE");
        r.setAssetCategory("TOOLS_EQUIPMENT");
        r.setAcquisitionCost(new BigDecimal(cost));
        r.setAcquisitionDate(LocalDate.of(2026, 1, 1));
        r.setInServiceDate(LocalDate.of(2026, 1, 1));
        r.setAccountId(accts.get("1210").getId());
        r.setAccumDeprAccountId(accts.get("1219").getId());
        r.setExpenseAccountId(accts.get("6250").getId());
        r.setDepreciationTreatment("NORMAL");
        r.setDepreciationMethod("DECLINING_BALANCE_200");
        r.setUsefulLifeYears(4);
        r.setPostingMode("INDIRECT");
        return r;
    }

    private FixedAssetSaveRequest sme(String code, String cost) {
        FixedAssetSaveRequest r = assetReq(code, cost);
        r.setDepreciationTreatment("SME_IMMEDIATE");
        return r;
    }

    private DepreciationRunRequest depr(String scope, String month) {
        DepreciationRunRequest r = new DepreciationRunRequest();
        r.setLegalEntityId(entityId);
        r.setPeriodId(periodId);
        r.setRunScope(scope);
        r.setTargetMonth(month);
        return r;
    }

    private long deferral(String month) {
        DeferralSaveRequest r = new DeferralSaveRequest();
        r.setLegalEntityId(entityId);
        r.setName("架空の保険料 " + month);
        r.setPrepaidAccountId(accts.get("1140").getId());
        r.setExpenseAccountId(accts.get("6230").getId());
        r.setTotalAmount(new BigDecimal("12000"));
        r.setStartMonth(month);
        r.setEndMonth(month);
        r.setPaymentDate(LocalDate.of(2026, 1, 1));
        return fixedAssetService.createDeferral(r).getId();
    }

    private long bankAccount() {
        long id = nextId();
        jdbc.update("INSERT INTO t_issuer_bank_account (id, legal_entity_id, bank_name, branch_name, branch_number, "
                + "account_type, account_number, deposit_source, default_flag, sort_order, deleted_flag) "
                + "VALUES (?, ?, '架空銀行', '東京営業部', '211', '普通', ?, 'FREEE', 0, 1, 0)", id, entityId, "7" + id);
        return id;
    }

    private long bankLine(long account, String direction, String amount) {
        long importId = nextId();
        jdbc.update("INSERT INTO t_bank_statement_import (id, tenant_id, legal_entity_id, bank_account_id, format_code, file_name, "
                + "file_sha256, stored_name, file_size, period_from, period_to, opening_balance, closing_balance, line_count, "
                + "imported_line_count, duplicate_line_count, imported_at) VALUES (?, 'default', ?, ?, 'TRUNK_WEB_PASSBOOK_CSV', "
                + "'x.csv', SHA2(?, 256), 'x', 1, '2026-03-01', '2026-03-31', 0, 0, 1, 1, 0, NOW())", importId, entityId, account, importId);
        long id = nextId();
        jdbc.update("INSERT INTO t_bank_statement_line (id, tenant_id, legal_entity_id, bank_account_id, import_id, line_no, tx_date, "
                + "direction, amount, balance_after, description) VALUES (?, 'default', ?, ?, ?, 1, '2026-03-31', ?, ?, 0, '架空')",
                id, entityId, account, importId, direction, new BigDecimal(amount));
        return id;
    }

    private MockMultipartFile csv(String name, String from) {
        String account = jdbc.queryForObject("SELECT account_number FROM t_issuer_bank_account WHERE legal_entity_id = ?",
                String.class, entityId);
        String header = String.join(",", "顧客名１", "顧客名２", "顧客名３", "顧客名４", "顧客名５", "店名", "店番号",
                "代表電話番号", "科目名", "口座番号", "対象日（自）_年", "対象日（自）_月", "対象日（自）_日",
                "対象日（至）_年", "対象日（至）_月", "対象日（至）_日", "月", "日", "ご入金", "ご出金", "金種内訳", "摘要", "残高");
        String text = String.join("\r\n", header,
                csvRow(account, from, "", "", "", "", "", "¥0"),
                csvRow(account, from, "8", "21", "¥10,000", "", "", "¥10,000"),
                csvRow(account, from, "8", "31", "", "¥10,000", "振込　トウキヨウ", "¥0")) + "\r\n";
        return new MockMultipartFile("file", name, "text/csv", ("\uFEFF" + text).getBytes(StandardCharsets.UTF_8));
    }

    private static String csvRow(String account, String from, String month, String day, String in, String out, String memo, String balance) {
        String[] f = from.split("-");
        return String.join(",", "", "", "", "", "架空商事　様", "東京営業部", "211", "00-0000-0000", "普通預金", account,
                f[0], f[1], f[2], "2026", "8", "31", month, day, quote(in), quote(out), "おはじめ", memo, quote(balance));
    }

    private static String quote(String s) {
        return s.isEmpty() ? "" : "\"" + s + "\"";
    }
}
