package com.ses.service.gl;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.gl.GlSwitchDtos.Item;
import com.ses.dto.gl.GlSwitchDtos.View;
import com.ses.entity.SysUser;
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
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 正式帳簿の切り替え（#1574 切り替え部分・段8）の H2 結合試験。架空の数字だけを使う。
 * 自動項目（全月一致・繰越済み）の判定、未完では切り替えられないこと、手動勾選、
 * 切り替え・戻し・再切り替え、他法人からの隔離、自動項目を手で変えられないことを確かめる。
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class GlLedgerSwitchH2IntegrationTest {

    @Autowired private GlLedgerSwitchService switchService;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static final Long ENTITY_A = 9301L;
    private static final Long ENTITY_B = 9302L;
    private static final List<String> MANUAL_KEYS = List.of(
            "TAX_ACCOUNTANT_CONFIRMED", "STATUTORY_DOCS_READY", "ARCHIVE_JOURNAL",
            "ARCHIVE_GENERAL_LEDGER", "ARCHIVE_TRIAL_BALANCE", "ARCHIVE_FIXED_ASSET",
            "ARCHIVE_STATEMENTS", "ARCHIVE_RECEIPTS", "EXPENSE_LEDGER_PROVIDER",
            "DEPOSIT_CSV_IMPORT");

    private Long periodId;

    @BeforeEach
    void setUp() {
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
    }

    private void agreeMonth(String month) {
        jdbcTemplate.update(
                "INSERT INTO t_gl_freee_comparison (tenant_id, legal_entity_id, target_month, status) "
                        + "VALUES ('default', ?, ?, 'AGREED')", ENTITY_A, month);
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
        for (String key : MANUAL_KEYS) {
            switchService.saveCheck(ENTITY_A, periodId, key, true, "確認済み");
        }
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
        assertThat(item(view, "ALL_MONTHS_AGREED").getDetail()).contains("0/3か月一致");
        assertThat(item(view, "CARRY_FORWARD_DONE").isDone()).isFalse();
        assertThat(view.isCanSwitch()).isFalse();

        agreeMonth("2026-04");
        agreeMonth("2026-05");
        view = switchService.getView(ENTITY_A, periodId);
        assertThat(item(view, "ALL_MONTHS_AGREED").isDone()).isFalse();
        assertThat(item(view, "ALL_MONTHS_AGREED").getDetail()).contains("2/3か月一致", "2026-06");

        agreeMonth("2026-06");
        // 全月一致でも期が未確定の間は未完
        view = switchService.getView(ENTITY_A, periodId);
        assertThat(item(view, "ALL_MONTHS_AGREED").isDone()).isFalse();

        finalizePeriodWithCarryForward();
        view = switchService.getView(ENTITY_A, periodId);
        assertThat(item(view, "ALL_MONTHS_AGREED").isDone()).isTrue();
        assertThat(item(view, "CARRY_FORWARD_DONE").isDone()).isTrue();
        assertThat(item(view, "CARRY_FORWARD_DONE").getDetail()).contains("繰越仕訳 1件", "500000円");
        // 手動項目が残る間は切り替えられない
        assertThat(view.isCanSwitch()).isFalse();
    }

    @Test
    void 未完のままでは切り替えられず自動項目は手で変えられない() {
        for (String key : MANUAL_KEYS) {
            switchService.saveCheck(ENTITY_A, periodId, key, true, null);
        }
        // 手動項目が全部済んでも自動項目が未完なら 409
        assertThatThrownBy(() -> switchService.executeSwitch(ENTITY_A, periodId))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(409);
                    assertThat(((BusinessException) e).getMessageKey()).isEqualTo("error.gl.switch.notReady");
                });
        assertThat(switchService.isSwitched("default", ENTITY_A)).isFalse();

        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_A, periodId, "ALL_MONTHS_AGREED", true, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.autoItemReadOnly"));
        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_A, periodId, "CARRY_FORWARD_DONE", true, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.autoItemReadOnly"));
        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_A, periodId, "NO_SUCH_ITEM", true, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(400));
    }

    @Test
    void 手動勾選はメモと日時と操作者を残し外すこともできる() {
        View view = switchService.saveCheck(ENTITY_A, periodId, "TAX_ACCOUNTANT_CONFIRMED", true, "税理士確認済み");
        Item checked = item(view, "TAX_ACCOUNTANT_CONFIRMED");
        assertThat(checked.isAuto()).isFalse();
        assertThat(checked.isDone()).isTrue();
        assertThat(checked.getNote()).isEqualTo("税理士確認済み");
        assertThat(checked.getDoneAt()).isNotNull();
        assertThat(checked.getDoneBy()).isEqualTo(9100L);

        view = switchService.saveCheck(ENTITY_A, periodId, "TAX_ACCOUNTANT_CONFIRMED", false, null);
        assertThat(item(view, "TAX_ACCOUNTANT_CONFIRMED").isDone()).isFalse();
        assertThat(item(view, "TAX_ACCOUNTANT_CONFIRMED").getDoneAt()).isNull();

        Integer checkEvents = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_switch_event WHERE tenant_id = 'default' AND legal_entity_id = ? "
                        + "AND event_type = 'CHECK' AND item_key = 'TAX_ACCOUNTANT_CONFIRMED'",
                Integer.class, ENTITY_A);
        assertThat(checkEvents).isEqualTo(2);
    }

    @Test
    void 全項目完了で切り替え理由必須で戻し勾選を残して再切り替えできる() {
        completeAll();
        View view = switchService.getView(ENTITY_A, periodId);
        assertThat(view.isCanSwitch()).isTrue();

        view = switchService.executeSwitch(ENTITY_A, periodId);
        assertThat(view.getStatus()).isEqualTo("SWITCHED");
        assertThat(view.getSwitchedAt()).isNotNull();
        assertThat(view.getSwitchedBy()).isEqualTo(9100L);
        assertThat(view.isCanSwitch()).isFalse();
        assertThat(switchService.isSwitched("default", ENTITY_A)).isTrue();
        assertThat(switchService.isSwitched("default", ENTITY_B)).isFalse();
        assertThat(switchService.isSwitched("other-tenant", ENTITY_A)).isFalse();

        assertThatThrownBy(() -> switchService.executeSwitch(ENTITY_A, periodId))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.alreadySwitched"));
        // 切り替え済みの確認表は凍結され、勾選を外せない
        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_A, periodId, "ARCHIVE_JOURNAL", false, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.alreadySwitched"));
        assertThatThrownBy(() -> switchService.revertSwitch(ENTITY_A, periodId, "  "))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.reasonRequired"));

        view = switchService.revertSwitch(ENTITY_A, periodId, "保存手順の見直しのため");
        assertThat(view.getStatus()).isEqualTo("REVERTED");
        assertThat(view.getRevertReason()).isEqualTo("保存手順の見直しのため");
        assertThat(view.getRevertedBy()).isEqualTo(9100L);
        assertThat(switchService.isSwitched("default", ENTITY_A)).isFalse();
        // 勾選は残り、自動項目の再判定も通るので再切り替えできる
        assertThat(view.getItems()).allMatch(Item::isDone);
        assertThat(view.isCanSwitch()).isTrue();

        assertThatThrownBy(() -> switchService.revertSwitch(ENTITY_A, periodId, "理由"))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.gl.switch.notSwitched"));

        view = switchService.executeSwitch(ENTITY_A, periodId);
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
    void 他法人の期は見えず所属の無い利用者は403になる() {
        // 管理者でも、法人Bの文脈で法人Aの期は 404（存在を明かさない）
        assertThatThrownBy(() -> switchService.getView(ENTITY_B, periodId))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(404));
        assertThatThrownBy(() -> switchService.saveCheck(ENTITY_B, periodId, "ARCHIVE_JOURNAL", true, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getCode()).isEqualTo(404));
        assertThatThrownBy(() -> switchService.executeSwitch(ENTITY_B, periodId))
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
