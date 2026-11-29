package com.ses.controller.api;

import com.ses.service.security.AccountLockService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.context.transaction.BeforeTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ENT-AUTH-A: 給与の本人照会の再認証のパスワードの失敗を login と同じ失敗回数・lock に数える（数えないと、session を奪った者が lock も無く
 * パスワードを総当たりできる）。失敗の記録は呼出元と別の transaction で確定するため、利用者の行はテストTXの前に確定し、後で削除する。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class MyPayrollReauthenticationLockoutTest {

    private static final long USER_ID = 93071L;
    private static final long ENGINEER_ID = 93071L;
    private static final String PASSWORD = "Payroll2026x";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeTransaction
    void insertFixture() {
        deleteRows();
        // 共有H2のsys_user.role ENUMは要員を含まないため、DB行のroleは管理者（認可はauthoritiesが決める）
        jdbc.update("INSERT INTO sys_user (id, username, password, real_name, role, email, tenant_id, status, failed_count) "
                + "VALUES (?, ?, ?, '給与再認証', '管理者', ?, 'default', 1, 0)", USER_ID, "my-payroll-lock-" + USER_ID, PASSWORD,
                USER_ID + "@example.invalid");
        jdbc.update("INSERT INTO t_engineer (id, tenant_id, legal_entity_id, full_name, employment_type, status) "
                + "VALUES (?, 'default', 1, '給与再認証', '正社員', '稼動中')", ENGINEER_ID);
        jdbc.update("INSERT INTO t_engineer_account_link (tenant_id, engineer_id, sys_user_id) VALUES ('default', ?, ?)",
                ENGINEER_ID, USER_ID);
    }

    @AfterTransaction
    void deleteFixture() {
        deleteRows();
    }

    @Test
    void 失敗はloginと同じ回数でlockしlock中は正しいパスワードでも同じ応答になる() throws Exception {
        MockHttpSession session = new MockHttpSession();
        for (int attempt = 1; attempt < AccountLockService.MAX_FAILED; attempt++) {
            reauthenticate(session, "wrong-" + attempt).andExpect(status().isBadRequest());
            assertThat(failedCount()).isEqualTo(attempt);
        }
        // 対照: lock の前は正しいパスワードで通る
        reauthenticate(session, PASSWORD).andExpect(status().isOk());

        reauthenticate(session, "wrong-last").andExpect(status().isBadRequest());
        assertThat(locked()).as("login と同じ回数で lock する").isTrue();

        MockHttpSession another = new MockHttpSession();
        String wrongMessage = reauthenticate(another, "wrong-again").andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        String correctMessage = reauthenticate(another, PASSWORD).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400)).andReturn().getResponse().getContentAsString();
        assertThat(correctMessage).as("lock 中は当否を区別できない").isEqualTo(wrongMessage);
        assertThat(another.getAttribute(MyPayrollApiController.SESSION_REAUTH_AT)).isNull();

        // 対照: lock が解ければ同じパスワードで通る
        jdbc.update("UPDATE sys_user SET locked_until = NULL, failed_count = 0 WHERE id = ?", USER_ID);
        reauthenticate(another, PASSWORD).andExpect(status().isOk());
        assertThat(another.getAttribute(MyPayrollApiController.SESSION_REAUTH_AT)).isNotNull();
    }

    private ResultActions reauthenticate(MockHttpSession session, String password) throws Exception {
        return mockMvc.perform(post("/api/my/payroll/reauthenticate").session(session)
                .with(authentication(TenantTestSecurity.authentication(USER_ID, "my-payroll-lock-" + USER_ID, "default",
                        "要員")))
                .with(csrf()).contentType("application/json").content("{\"password\":\"" + password + "\"}"));
    }

    private int failedCount() {
        Integer count = jdbc.queryForObject("SELECT COALESCE(failed_count, 0) FROM sys_user WHERE id = ?", Integer.class,
                USER_ID);
        return count == null ? 0 : count;
    }

    private boolean locked() {
        Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE id = ? AND locked_until IS NOT NULL",
                Integer.class, USER_ID);
        return rows != null && rows == 1;
    }

    private void deleteRows() {
        jdbc.update("DELETE FROM t_engineer_account_link WHERE sys_user_id = ?", USER_ID);
        jdbc.update("DELETE FROM t_engineer WHERE id = ?", ENGINEER_ID);
        jdbc.update("DELETE FROM sys_user WHERE id = ?", USER_ID);
    }
}
