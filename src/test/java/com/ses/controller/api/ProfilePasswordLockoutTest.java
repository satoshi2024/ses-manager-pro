package com.ses.controller.api;

import com.ses.service.security.AccountLockService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ENT-AUTH-A2: 本人のパスワードの変更（{@code PUT /api/profile/password}）の現在のパスワードの照合。
 * <ul>
 *   <li>review P2-3: 誤りを login と同じ失敗回数・lock に数える（数えないと、session を奪った者が lock も無く総当たりし、当たれば
 *       そのままパスワードを変えられる）。</li>
 *   <li>review P2-4(b): 照合してから更新するまでにパスワードが変わっていたら 409（古いパスワードで照合した要求で、本人の変更を上書きさせない）。</li>
 * </ul>
 */
@SpringBootTest(properties = "app.security.oidc.local-login-enabled=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class ProfilePasswordLockoutTest {

    private static final String PASSWORD = "Initial2026x";
    private static final String NEW_PASSWORD = "Changed2026x";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @MockitoSpyBean
    private PasswordEncoder passwordEncoder;

    private final String username = "pwlock-" + UUID.randomUUID().toString().substring(0, 8);
    private Long userId;
    private Authentication principal;

    @BeforeEach
    void setUp() {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag) VALUES ('default', ?, ?, ?, '管理者', 1, 0, 0, 0)",
                username, PASSWORD, username);
        userId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        principal = TenantTestSecurity.authentication(userId, username, "default", "管理者");
    }

    @Test
    void 現在のパスワードの誤りはloginと同じ回数でlockしlock中は正しくても変更できない() throws Exception {
        for (int attempt = 1; attempt < AccountLockService.MAX_FAILED; attempt++) {
            change("wrong-" + attempt).andExpect(status().isBadRequest());
            assertThat(failedCount()).isEqualTo(attempt);
        }
        String wrong = change("wrong-last").andExpect(status().isBadRequest()).andReturn().getResponse()
                .getContentAsString();
        assertThat(locked()).as("login と同じ回数で lock する").isTrue();

        String correct = change(PASSWORD).andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        assertThat(correct).as("lock 中は当否を区別できない").isEqualTo(wrong);
        assertThat(password()).isEqualTo(PASSWORD);

        // 対照: lock が解ければ同じパスワードで変更できる
        jdbc.update("UPDATE sys_user SET locked_until = NULL, failed_count = 0 WHERE id = ?", userId);
        change(PASSWORD).andExpect(status().isOk());
        assertThat(password()).isEqualTo(NEW_PASSWORD);
    }

    @Test
    void 照合の後に別の所でパスワードが変わっていたら上書きせず409にする() throws Exception {
        doAnswer(invocation -> {
            // 現在のパスワードを照合した後、更新の前に、別の要求（本人）の変更が先に確定する
            jdbc.update("UPDATE sys_user SET password = 'OwnerChanged2026x' WHERE id = ?", userId);
            return invocation.callRealMethod();
        }).when(passwordEncoder).encode(argThat(raw -> raw != null && NEW_PASSWORD.contentEquals(raw)));

        change(PASSWORD).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(409));

        assertThat(password()).as("先に確定した変更を上書きしない").isEqualTo("OwnerChanged2026x");
    }

    private ResultActions change(String currentPassword) throws Exception {
        return mockMvc.perform(put("/api/profile/password").session(new MockHttpSession())
                .with(authentication(principal)).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + currentPassword + "\",\"newPassword\":\"" + NEW_PASSWORD + "\"}"));
    }

    private int failedCount() {
        Integer count = jdbc.queryForObject("SELECT COALESCE(failed_count, 0) FROM sys_user WHERE id = ?", Integer.class,
                userId);
        return count == null ? 0 : count;
    }

    private boolean locked() {
        Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE id = ? AND locked_until IS NOT NULL",
                Integer.class, userId);
        return rows != null && rows == 1;
    }

    private String password() {
        return jdbc.queryForObject("SELECT password FROM sys_user WHERE id = ?", String.class, userId);
    }
}
