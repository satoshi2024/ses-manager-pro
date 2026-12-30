package com.ses.service.gl;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.gl.GlSwitchDtos.Item;
import com.ses.dto.gl.GlSwitchDtos.View;
import com.ses.entity.SysUser;
import com.ses.service.SystemConfigService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 正式帳簿の切り替え（#1574 切り替え部分・段8）の H2 結合試験。架空の数字だけを使う。
 * 自動項目（全月一致・繰越済み・経費の会計連携先）の判定、未完では切り替えられないこと、
 * 手動チェック、切り替え・戻し・再切り替え、他法人からの隔離、自動項目を手で変えられないこと、
 * 一致記録の後に仕訳が増えると再計算で切り替えられなくなること、
 * 画面が持った version による楽観ロックを確かめる。
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class GlLedgerSwitchH2IntegrationTest {

    @Autowired private GlLedgerSwitchService switchService;
    @Autowired private GlFreeeComparisonService comparisonService;
    @Autowired private GlFoundationService foundationService;
    @Autowired private GlEntryService entryService;
    @Autowired private SystemConfigService systemConfigService;    @Autowired private JdbcTemplate jdbcTemplate;

    private static final Long ENTITY_A = 9301L;
    private static final Long ENTITY_B = 9302L;
    private static final List<String> MANUAL_KEYS = List.of(
            "TAX_ACCOUNTANT_CONFIRMED", "STATUTORY_DOCS_READY", "ARCHIVE_JOURNAL",
            "ARCHIVE_GENERAL_LEDGER", "ARCHIVE_TRIAL_BALANCE", "ARCHIVE_FIXED_ASSET",
            "ARCHIVE_STATEMENTS", "ARCHIVE_RECEIPTS", "DEPOSIT_CSV_IMPORT");

    private Long periodId;
    private String originalExpenseProvider;

    @BeforeEach
    void setUp() {
        // 経費providerはシステム全体で1つの設定でキャッシュも共有されるため、元の値を控えて戻す
        originalExpenseProvider = systemConfigService.getString("expense.accounting.provider", "mock");
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, 'GL-SW-A', 'テスト法人A', '事業部', '2020-01-01', '有効', 0)", ENTITY_A);
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, 'GL-SW-B', 'テスト法人B', '事業部', '2020-01-01', '有効', 0)", ENTITY_B);
        loginAs(9100L, "管理者");
        // 第1期は3か月（2026-04〜2026-06）の短い期として作る
        jdbcTemplate.update(
                "INSERT INTO t_gl_period (tenant_id, legal_entity_id, period_number, name, start_date, end_date, status) "
                        + "VALUES ('default', ?, 1, '第1期', '2026-04-01', '2026-06-30', 'OPEN')", ENTITY_A);
        periodId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_gl_period WHERE tenant_id = 'default' AND legal_entity_id = ? AND period_number = 1",
                Long.class, ENTITY_A);
    }

    @AfterEach
    void clearAuth() {
        SecurityContextHolder.clearContext();
        setExpenseProvider(originalExpenseProvider == null ? "mock" : originalExpenseProvider);
    }

    /** BS・PL とも0件として記録し、比較サービスで実際に一致を記録する（status の直挿しはしない）。 */
    private void agreeMonth(String month) {
        comparisonService.recordEmptyTrial(ENTITY_A, month, "BS");
        comparisonService.recordEmptyTrial(ENTITY_A, month, "PL");
        assertThat(comparisonService.agree(ENTITY_A, month).getStatus()).isEqualTo("AGREED");
    }

    private void finalizePeriodWithCarryForward() {
        jdbcTemplate.update("UPDATE t_gl_period SET status = 'FINALIZED' WHERE id = ?", periodId);
        jdbcTemplate.update(
                "INSERT INTO t_gl_carry_forward (tenant_id, legal_entity_id, from_period_id, is_provisional, balances_json) "
                        + "VALUES ('default', ?, ?, 0, '{}')", ENTITY_A, periodId);
        jdbcTemplate.update(
                "INSERT INTO t_gl_entry (tenant_id, legal_entity_id, period_id, entry_number, transaction_date, "
                        + "summary, entry_type, total_debit, total_credit) "
                        + "VALUES ('default', ?, ?, 1, '2026-06-30', '損益振替', 'CARRY_FORWARD', 500000, 500000)",
                ENTITY_A, periodId);
    }

    private void completeAll() {
        agreeMonth("2026-04");
        agreeMonth("2026-05");
        agreeMonth("2026-06");
        finalizePeriodWithCarryForward();
        setExpenseProvider("ledger");
        for (String key : MANUAL_KEYS) {
            switchService.saveCheck(ENTITY_A, periodId, key, true, "確認済み", null);
        }
    }

    /**
     * 経費providerを設定する。SystemConfigService.put のキャッシュ反映は afterCommit のため、
     * ロールバックする本試験では読取りに反映されない。DBへ直接書き、キャッシュを失効させる。
     */
    private void setExpenseProvider(String provider) {
        jdbcTemplate.update("DELETE FROM m_system_config WHERE config_key = 'expense.accounting.provider'");
        jdbcTemplate.update(
                "INSERT INTO m_system_config (config_key, config_value, description) VALUES (?, ?, 'テスト用')",
                "expense.accounting.provider", provider);
        java.util.Map<?, ?> cache = (java.util.Map<?, ?>) ReflectionTestUtils.getField(systemConfigService, "cache");
        if (cache != null) {
            cache.clear();
        }
        ReflectionTestUtils.setField(systemConfigService, "loaded", false);
    }

    private static List<String> detailKeys(Item item) {
        return item.getDetailParts().stream().map(part -> part.getKey()).toList();
    }

    private static Item item(View view, String key) {
        return view.getItems().stream().filter(i -> key.equals(i.getKey())).findFirst().orElseThrow();
    }

    @Test
    void 自動項目は全月一致と期確定と確定繰越が揃うまで未完() {
        View view = switchService.getView(ENTITY_A, periodId);
        assertThat(view.getStatus()).isEqualTo("PREPARING");
        assertThat(view.getItems()).hasSize(12);
        assertThat(item(view, "ALL_MONTHS_AGREED").isAuto()).isTrue();
        assertThat(item(view, "ALL_MONTHS_AGREED").isDone()).isFalse();
        assertThat(detailKeys(item(view, "ALL_MONTHS_AGREED")))
                .containsExactly("gl.switch.detail.agreedMonths", "gl.switch.detail.missingMonths",
                        "gl.switch.detail.periodNotFinalized");
        assertThat(item(view, "ALL_MONTHS_AGREED").getDetailParts().get(0).getParams())
                .containsExactly("0", "3");
        assertThat(item(view, "CARRY_FORWARD_DONE").isDone()).isFalse();
        assertThat(view.isCanSwitch()).isFalse();

        agreeMonth("2026-04");
        agreeMonth("2026-05");
        view = switchService.getView(ENTITY_A, periodId);
        assertThat(item(view, "ALL_MONTHS_AGREED").isDone()).isFalse();
        assertThat(item(view, "ALL_MONTHS_AGREED").getDetailParts().get(0).getParams())
                .containsExactly("2", "3");
        assertThat(item(view, "ALL_MONTHS_AGREED").getDetailParts().get(1).getParams())
                .containsExactly("2026-06");

        agreeMonth("2026-06");
        // 全月一致でも期が未確定の間は未完
        view = switchService.getView(ENTITY_A, periodId);
        assertThat(item(view, "ALL_MONTHS_AGREED").isDone()).isFalse();

        finalizePeriodWithCarryForward();
        view = switchService.getView(ENTITY_A, periodId);
        assertThat(item(view, "ALL_MONTHS_AGREED").isDone()).isTrue();
        assertThat(item(view, "CARRY_FORWARD_DONE").isDone()).isTrue();
        assertThat(detailKeys(item(view, "CARRY_FORWARD_DONE")))
                .containsExactly("gl.switch.detail.carryForwardEntries");
        assertThat(item(view, "CARRY_FORWARD_DONE").getDetailParts().get(0).getParams())
                .containsExactly("1", "500000");
        // 手動項目が残る間は切り替えられない
        assertThat(view.isCanSwitch()).isFalse();
    }

    @Test
    void 未完のままでは切り替えられず自動項目は手で変えられない() {
        for (String key : MANUAL_KEYS) {
            switchService.saveCheck(ENTITY_A, periodId, key, true, null, null);
        }
        // 手動項目が全部済んでも自動項目が未完なら 409
        assertThatThrownBy(() -> switchService.executeSwitch(ENTITY_A, periodId, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(409);
                    assertThat(((BusinessException) e).getMessageKey()).isEqualTo("error.gl.switch.notReady");
                });
        assertThat(switchService.isSwitched("default", ENTITY_A)).isFalse();

        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_A, periodId, "ALL_MONTHS_AGREED", true, null, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.autoItemReadOnly"));
        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_A, periodId, "CARRY_FORWARD_DONE", true, null, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.autoItemReadOnly"));
        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_A, periodId, "EXPENSE_LEDGER_PROVIDER", true, null, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.autoItemReadOnly"));
        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_A, periodId, "NO_SUCH_ITEM", true, null, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(400));
    }

    @Test
    void 手動チェックはメモと日時と操作者を残し外すこともできる() {
        View view = switchService.saveCheck(ENTITY_A, periodId, "TAX_ACCOUNTANT_CONFIRMED", true, "税理士確認済み", null);
        Item checked = item(view, "TAX_ACCOUNTANT_CONFIRMED");
        assertThat(checked.isAuto()).isFalse();
        assertThat(checked.isDone()).isTrue();
        assertThat(checked.getNote()).isEqualTo("税理士確認済み");
        assertThat(checked.getDoneAt()).isNotNull();
        assertThat(checked.getDoneBy()).isEqualTo(9100L);

        view = switchService.saveCheck(ENTITY_A, periodId, "TAX_ACCOUNTANT_CONFIRMED", false, null, null);
        assertThat(item(view, "TAX_ACCOUNTANT_CONFIRMED").isDone()).isFalse();
        assertThat(item(view, "TAX_ACCOUNTANT_CONFIRMED").getDoneAt()).isNull();

        Integer checkEvents = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_switch_event WHERE tenant_id = 'default' AND legal_entity_id = ? "
                        + "AND event_type = 'CHECK' AND item_key = 'TAX_ACCOUNTANT_CONFIRMED'",
                Integer.class, ENTITY_A);
        assertThat(checkEvents).isEqualTo(2);
    }

    @Test
    void 全項目完了で切り替え理由必須で戻しチェックを残して再切り替えできる() {
        completeAll();
        View view = switchService.getView(ENTITY_A, periodId);
        assertThat(view.isCanSwitch()).isTrue();

        view = switchService.executeSwitch(ENTITY_A, periodId, null);
        assertThat(view.getStatus()).isEqualTo("SWITCHED");
        assertThat(view.getSwitchedAt()).isNotNull();
        assertThat(view.getSwitchedBy()).isEqualTo(9100L);
        assertThat(view.isCanSwitch()).isFalse();
        assertThat(switchService.isSwitched("default", ENTITY_A)).isTrue();
        assertThat(switchService.isSwitched("default", ENTITY_B)).isFalse();
        assertThat(switchService.isSwitched("other-tenant", ENTITY_A)).isFalse();

        assertThatThrownBy(() -> switchService.executeSwitch(ENTITY_A, periodId, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.alreadySwitched"));
        // 切り替え済みの確認表は凍結され、チェックを外せない
        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_A, periodId, "ARCHIVE_JOURNAL", false, null, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.alreadySwitched"));
        assertThatThrownBy(() -> switchService.revertSwitch(ENTITY_A, periodId, "  ", null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.reasonRequired"));

        view = switchService.revertSwitch(ENTITY_A, periodId, "保存手順の見直しのため", null);
        assertThat(view.getStatus()).isEqualTo("REVERTED");
        assertThat(view.getRevertReason()).isEqualTo("保存手順の見直しのため");
        assertThat(view.getRevertedBy()).isEqualTo(9100L);
        assertThat(switchService.isSwitched("default", ENTITY_A)).isFalse();
        // チェックは残り、自動項目の再判定も通るので再切り替えできる
        assertThat(view.getItems()).allMatch(Item::isDone);
        assertThat(view.isCanSwitch()).isTrue();

        assertThatThrownBy(() -> switchService.revertSwitch(ENTITY_A, periodId, "理由", null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.notSwitched"));

        view = switchService.executeSwitch(ENTITY_A, periodId, null);
        assertThat(view.getStatus()).isEqualTo("SWITCHED");
        assertThat(switchService.isSwitched("default", ENTITY_A)).isTrue();

        Integer switchEvents = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_switch_event WHERE tenant_id = 'default' AND legal_entity_id = ? "
                        + "AND event_type = 'SWITCH'", Integer.class, ENTITY_A);
        Integer revertEvents = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_switch_event WHERE tenant_id = 'default' AND legal_entity_id = ? "
                        + "AND event_type = 'REVERT'", Integer.class, ENTITY_A);
        assertThat(switchEvents).isEqualTo(2);
        assertThat(revertEvents).isEqualTo(1);
    }


    @Test
    void 一致記録の後に仕訳が増えると再計算で切り替えられない() {
        // 仕訳を実際に起こせるよう、設定と初期科目を用意する
        SettingSaveRequest setting = new SettingSaveRequest();
        setting.setLegalEntityId(ENTITY_A);
        setting.setEffectiveFrom(LocalDate.of(2026, 4, 1));
        setting.setBookkeepingStartDate(LocalDate.of(2026, 4, 1));
        setting.setTaxPayerType("TAXABLE");
        setting.setTaxAccountingMethod("EXCLUSIVE");
        setting.setTaxCalculationMethod("GENERAL");
        setting.setTaxRoundingMode("DOWN");
        setting.setNormalBusinessCycleMonths(2);
        foundationService.saveSetting(setting);
        foundationService.initializeDefaultAccounts(ENTITY_A);
        Map<String, AccountView> accounts = foundationService.listAccounts(ENTITY_A, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));

        completeAll();
        assertThat(switchService.getView(ENTITY_A, periodId).isCanSwitch()).isTrue();

        // 期の確定を取り消して仕訳を追加し、もう一度確定する
        // 繰越仕訳は SQL 直挿しで採番表とずれているため、追加仕訳の番号と衝突しないようずらす
        jdbcTemplate.update("UPDATE t_gl_entry SET entry_number = 9999 WHERE period_id = ? "
                + "AND entry_type = 'CARRY_FORWARD'", periodId);
        jdbcTemplate.update("UPDATE t_gl_period SET status = 'OPEN' WHERE id = ?", periodId);
        DraftSaveRequest entry = new DraftSaveRequest();
        entry.setLegalEntityId(ENTITY_A);
        entry.setTransactionDate(LocalDate.of(2026, 6, 15));
        entry.setEntryType("NORMAL");
        entry.setSummary("追加売上");
        LineRequest debit = new LineRequest();
        debit.setSide("DEBIT");
        debit.setAccountId(accounts.get("1120").getId());
        debit.setAmount(new BigDecimal("5000"));
        LineRequest credit = new LineRequest();
        credit.setSide("CREDIT");
        credit.setAccountId(accounts.get("4110").getId());
        credit.setAmount(new BigDecimal("5000"));
        entry.setLines(List.of(debit, credit));
        entryService.postDirect(entry);
        jdbcTemplate.update("UPDATE t_gl_period SET status = 'FINALIZED' WHERE id = ?", periodId);

        // 保存済み status は AGREED のままだが、実行時点の再計算で止まる
        assertThatThrownBy(() -> switchService.executeSwitch(ENTITY_A, periodId, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(409);
                    assertThat(((BusinessException) e).getMessageKey()).isEqualTo("error.gl.switch.notReady");
                });
        assertThat(switchService.isSwitched("default", ENTITY_A)).isFalse();

        View view = switchService.getView(ENTITY_A, periodId);
        assertThat(view.isCanSwitch()).isFalse();
        assertThat(item(view, "ALL_MONTHS_AGREED").isDone()).isFalse();
        assertThat(detailKeys(item(view, "ALL_MONTHS_AGREED")))
                .containsExactly("gl.switch.detail.agreedMonths", "gl.switch.detail.missingMonths");
        assertThat(item(view, "ALL_MONTHS_AGREED").getDetailParts().get(0).getParams())
                .containsExactly("2", "3");
        assertThat(item(view, "ALL_MONTHS_AGREED").getDetailParts().get(1).getParams())
                .containsExactly("2026-06");
        // 確認表の表示で RECHECK への遷移が保存される
        String juneStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM t_gl_freee_comparison WHERE tenant_id = 'default' "
                        + "AND legal_entity_id = ? AND target_month = '2026-06'",
                String.class, ENTITY_A);
        assertThat(juneStatus).isEqualTo("RECHECK");
    }

    @Test
    void 画面が持ったversionと違う保存は409になる() {
        View view = switchService.getView(ENTITY_A, periodId);
        assertThat(view.getVersion()).isEqualTo(-1);
        assertThat(item(view, "ARCHIVE_JOURNAL").getVersion()).isEqualTo(-1);
        assertThat(item(view, "ALL_MONTHS_AGREED").getVersion()).isNull();

        // 未保存（-1）で保存でき、保存後は version 0 が返る
        view = switchService.saveCheck(ENTITY_A, periodId, "ARCHIVE_JOURNAL", true, "保存済み", -1);
        assertThat(item(view, "ARCHIVE_JOURNAL").getVersion()).isEqualTo(0);
        assertThat(view.getVersion()).isEqualTo(0);

        // 古い画面（-1 のまま）の保存は上書きせず 409
        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_A, periodId, "ARCHIVE_JOURNAL", false, null, -1))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(409);
                    assertThat(((BusinessException) e).getMessageKey()).isEqualTo("error.gl.switch.conflict");
                });
        // 現在の version なら保存でき、version が進む
        view = switchService.saveCheck(ENTITY_A, periodId, "ARCHIVE_JOURNAL", true, "更新", 0);
        assertThat(item(view, "ARCHIVE_JOURNAL").getVersion()).isEqualTo(1);
        // 進む前の version での保存も 409
        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_A, periodId, "ARCHIVE_JOURNAL", false, null, 0))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(409));
        // version 未送信（null）は旧クライアント互換で照合しない
        view = switchService.saveCheck(ENTITY_A, periodId, "ARCHIVE_JOURNAL", true, null, null);
        assertThat(item(view, "ARCHIVE_JOURNAL").getVersion()).isEqualTo(2);
    }

    @Test
    void 切り替えと戻しも画面が持ったversionと違うと409になる() {
        completeAll();
        View view = switchService.getView(ENTITY_A, periodId);
        Integer version = view.getVersion();
        assertThatThrownBy(() -> switchService.executeSwitch(ENTITY_A, periodId, version + 1))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(409);
                    assertThat(((BusinessException) e).getMessageKey()).isEqualTo("error.gl.switch.conflict");
                });
        assertThat(switchService.isSwitched("default", ENTITY_A)).isFalse();

        view = switchService.executeSwitch(ENTITY_A, periodId, version);
        assertThat(view.getStatus()).isEqualTo("SWITCHED");
        assertThat(view.getVersion()).isEqualTo(version + 1);

        assertThatThrownBy(() -> switchService.revertSwitch(ENTITY_A, periodId, "理由", version))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.conflict"));
        view = switchService.revertSwitch(ENTITY_A, periodId, "理由", version + 1);
        assertThat(view.getStatus()).isEqualTo("REVERTED");
        assertThat(view.getVersion()).isEqualTo(version + 2);
    }

    @Test
    void 経費providerがledgerでない間は手で済ませられず切り替えもできない() {
        completeAll();
        // 旧・手動項目として保存されたチェック行が残っていても、自動判定では読まない
        Long switchId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_gl_ledger_switch WHERE tenant_id = 'default' AND legal_entity_id = ?",
                Long.class, ENTITY_A);
        jdbcTemplate.update(
                "INSERT INTO t_gl_switch_check (switch_id, tenant_id, legal_entity_id, item_key, done_flag) "
                        + "VALUES (?, 'default', ?, 'EXPENSE_LEDGER_PROVIDER', 1)",
                switchId, ENTITY_A);

        for (String provider : List.of("freee", "manual", "mock")) {
            setExpenseProvider(provider);
            View view = switchService.getView(ENTITY_A, periodId);
            Item expense = item(view, "EXPENSE_LEDGER_PROVIDER");
            assertThat(expense.isAuto()).isTrue();
            assertThat(expense.isDone()).isFalse();
            assertThat(detailKeys(expense)).containsExactly("gl.switch.detail.expenseProvider");
            assertThat(expense.getDetailParts().get(0).getParams()).containsExactly(provider);
            assertThat(view.isCanSwitch()).isFalse();
            assertThatThrownBy(() -> switchService.executeSwitch(ENTITY_A, periodId, view.getVersion()))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("error.gl.switch.notReady"));
        }

        setExpenseProvider("ledger");
        View view = switchService.getView(ENTITY_A, periodId);
        assertThat(item(view, "EXPENSE_LEDGER_PROVIDER").isDone()).isTrue();
        assertThat(view.isCanSwitch()).isTrue();
    }

    @Test
    void 他法人の期は見えず所属の無い利用者は403になる() {
        // 管理者でも、法人Bの文脈で法人Aの期は 404（存在を明かさない）
        assertThatThrownBy(() -> switchService.getView(ENTITY_B, periodId))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(404));
        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_B, periodId, "ARCHIVE_JOURNAL", true, null, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(404));
        assertThatThrownBy(() -> switchService.executeSwitch(ENTITY_B, periodId, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(404));

        // 第2期は切り替えの対象ではない
        jdbcTemplate.update(
                "INSERT INTO t_gl_period (tenant_id, legal_entity_id, period_number, name, start_date, end_date, status) "
                        + "VALUES ('default', ?, 2, '第2期', '2026-07-01', '2027-06-30', 'OPEN')", ENTITY_A);
        Long secondPeriodId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_gl_period WHERE tenant_id = 'default' AND legal_entity_id = ? AND period_number = 2",
                Long.class, ENTITY_A);
        assertThatThrownBy(() -> switchService.getView(ENTITY_A, secondPeriodId))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.notFirstPeriod"));

        // どの法人にも所属しないマネージャーは法人Aへアクセスできない
        loginAs(9200L, "マネージャー");
        assertThatThrownBy(() -> switchService.getView(ENTITY_A, periodId))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(403));
    }

    private static void loginAs(Long userId, String role) {
        SysUser user = new SysUser();
        user.setId(userId);
        user.setUsername("gl-sw-user-" + userId);
        user.setPassword("dummy");
        user.setRole(role);
        user.setStatus(1);
        LoginUser loginUser = new LoginUser(user,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role)),
                "default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities()));
    }
}
