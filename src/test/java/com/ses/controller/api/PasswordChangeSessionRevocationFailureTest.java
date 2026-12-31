package com.ses.controller.api;

import com.ses.entity.SysUser;
import com.ses.service.SysUserService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.PersistentSessionService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.context.transaction.BeforeTransaction;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/**
 * ENT-AUTH-A3（review P3-4・P3-5・P3-7）: session を失効できない時は、本人のパスワードの変更・管理者の設定・無効化・削除のどれも失敗し、
 * 利用者の行を変えない（古いパスワード・無効化した利用者の session を残したまま、行だけを変えない）。
 *
 * <p>service の transaction の rollback まで見るため、test の transaction を終えてから呼ぶ。利用者の行は test の transaction の前に確定し、
 * 後で削除する。
 */
@SpringBootTest(properties = "app.security.oidc.local-login-enabled=true")
@ActiveProfiles("test")
@Transactional
class PasswordChangeSessionRevocationFailureTest {

    private static final long TARGET_ID = 93_091L;
    private static final long OPERATOR_ID = 93_092L;
    private static final String PASSWORD = "Initial2026x";
    private static final String NEW_PASSWORD = "Changed2026x";

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SysUserService sysUserService;

    private final Authentication operator =
            TenantTestSecurity.authentication(OPERATOR_ID, "revoke-fail-op", "default", "管理者");

    @BeforeTransaction
    void insertFixture() {
        deleteRows();
        insertAdministrator(TARGET_ID, "revoke-fail-target");
        insertAdministrator(OPERATOR_ID, "revoke-fail-op");
    }

    @AfterTransaction
    void deleteFixture() {
        deleteRows();
    }

    @AfterEach
    void clearContexts() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 失効のserviceが無ければ変更も設定も無効化も削除も失敗し利用者の行を変えない() {
        TestTransaction.end();
        ObjectProvider<PersistentSessionService> none =
                new DefaultListableBeanFactory().getBeanProvider(PersistentSessionService.class);

        withSessionServiceProvider(none, () -> assertEveryOperationFails(IllegalStateException.class));
    }

    @Test
    void 失効が例外になれば変更も設定も無効化も削除も失敗し利用者の行を変えない() {
        TestTransaction.end();
        PersistentSessionService failing = mock(PersistentSessionService.class);
        doThrow(new UnsupportedOperationException("revoke failed")).when(failing).revokeAllForUser(any(), any());
        doThrow(new UnsupportedOperationException("revoke failed")).when(failing).revokeOthers(any(), any(), any());
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("persistentSessionService", failing);

        withSessionServiceProvider(beans.getBeanProvider(PersistentSessionService.class),
                () -> assertEveryOperationFails(UnsupportedOperationException.class));
    }

    private void assertEveryOperationFails(Class<? extends RuntimeException> type) {
        Map<String, Object> before = row();
        // 本人の変更（追跡中の session・追跡していない session の両方）
        assertThatThrownBy(() -> sysUserService.changeOwnPassword(TARGET_ID, PASSWORD, NEW_PASSWORD, "current-hash", false))
                .isInstanceOf(type);
        assertThat(row()).as("本人の変更（追跡中）").isEqualTo(before);
        assertThatThrownBy(() -> sysUserService.changeOwnPassword(TARGET_ID, PASSWORD, NEW_PASSWORD, null, false))
                .isInstanceOf(type);
        assertThat(row()).as("本人の変更（未追跡）").isEqualTo(before);
        // bootstrap の本人の変更
        assertThatThrownBy(() -> sysUserService.changeOwnPassword(TARGET_ID, PASSWORD, NEW_PASSWORD, null, true))
                .isInstanceOf(type);
        assertThat(row()).as("bootstrap の本人の変更").isEqualTo(before);
        // 管理者の設定・無効化・削除
        SysUser update = new SysUser();
        update.setPassword(NEW_PASSWORD);
        update.setVersion(0);
        assertThatThrownBy(() -> asOperator(() -> sysUserService.updateUser(TARGET_ID, update, operator)))
                .isInstanceOf(type);
        assertThat(row()).as("管理者の設定").isEqualTo(before);
        assertThatThrownBy(() -> asOperator(() -> sysUserService.updateUserStatus(TARGET_ID, 0, operator)))
                .isInstanceOf(type);
        assertThat(row()).as("無効化").isEqualTo(before);
        assertThatThrownBy(() -> asOperator(() -> sysUserService.deleteUser(TARGET_ID, operator))).isInstanceOf(type);
        assertThat(row()).as("削除").isEqualTo(before);
    }

    /** 対照: 同じ fixture で、失効できる構成なら本人の変更が成立する（失敗は fixture の誤りではない）。 */
    @Test
    void 失効できれば本人の変更は成立する() {
        TestTransaction.end();
        sysUserService.changeOwnPassword(TARGET_ID, PASSWORD, NEW_PASSWORD, null, false);
        assertThat(row().get("password")).isEqualTo(NEW_PASSWORD);
    }

    // ---------------------------------------------------------------- helper

    private void asOperator(Runnable action) {
        SecurityContextHolder.getContext().setAuthentication(operator);
        try {
            AccountingTenantContextHolder.runWithTenant("default", action);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void withSessionServiceProvider(ObjectProvider<PersistentSessionService> replacement, Runnable action) {
        Object target = AopTestUtils.getUltimateTargetObject(sysUserService);
        Object original = ReflectionTestUtils.getField(target, "persistentSessionServiceProvider");
        ReflectionTestUtils.setField(target, "persistentSessionServiceProvider", replacement);
        try {
            action.run();
        } finally {
            ReflectionTestUtils.setField(target, "persistentSessionServiceProvider", original);
        }
    }

    private Map<String, Object> row() {
        return jdbc.queryForMap("SELECT password, status, deleted_flag, password_change_required FROM sys_user WHERE id = ?",
                TARGET_ID);
    }

    private void insertAdministrator(long id, String username) {
        jdbc.update("INSERT INTO sys_user (id, tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag) VALUES (?, 'default', ?, ?, '失効の失敗', '管理者', 1, 0, 0, 0)",
                id, username, PASSWORD);
    }

    private void deleteRows() {
        jdbc.update("DELETE FROM sys_user WHERE id IN (?, ?)", TARGET_ID, OPERATOR_ID);
    }
}
