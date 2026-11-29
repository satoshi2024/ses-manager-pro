package com.ses.controller.api;

import com.ses.config.OidcLoginUser;
import com.ses.config.ProductionBootstrapMode;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.AccountLockService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.context.transaction.BeforeTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ENT-AUTH-A2（review P2-2）: 通常の local login が無い環境（今の prod。OIDC だけ）では、OIDC の利用者の再認証のパスワードの誤りを数えず、
 * lock も見ない（比べるだけ。従来どおり）。OIDC の利用者は local のパスワードを知らないため再認証は必ず誤りになり、数えると本人の
 * {@code locked_until} が立って、機能の開放・privacy・integration hub の行為者の判定が本人を拒否するようになる（D-P3-1 と同じ）。
 */
@SpringBootTest(properties = "app.security.oidc.local-login-enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class PasswordReauthenticationOidcOnlyTest {

    private static final long USER_ID = 93_081L;
    private static final String USERNAME = "reauth-oidc-user";
    private static final String PASSWORD = "Reauth2026x";
    private static final String RUN_KEY = "reauth-oidc-only";
    private static final int ATTEMPTS = AccountLockService.MAX_FAILED + 1;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SysUserMapper sysUserMapper;

    private long deliveryId;

    @BeforeTransaction
    void insertFixture() {
        deleteRows();
        insertUser(USER_ID, USERNAME);
        jdbc.update("INSERT INTO t_engineer (id, tenant_id, legal_entity_id, full_name, employment_type, status) "
                + "VALUES (?, 'default', 1, '再認証OIDC', '正社員', '稼動中')", USER_ID);
        jdbc.update("INSERT INTO t_engineer_account_link (tenant_id, engineer_id, sys_user_id) VALUES ('default', ?, ?)",
                USER_ID, USER_ID);
        jdbc.update("""
                INSERT INTO t_report_run (tenant_id, run_key, template_id, template_version_id, snapshot_version,
                    principal_type, principal_user_id, scope_owner_type, scope_owner_id, organization_scope_json,
                    scope_policy_version, scope_hash, period_from, period_to, cutoff_kind, as_of_at, timezone_id,
                    data_as_of_at, status, snapshot_schema_version, source_policy_hash, generated_at)
                VALUES ('default', ?, 1, 1, 1, 'USER', ?, 'COMPANY', 1,
                    '{"companyWide":true,"organizationIds":[],"directUserIds":[]}', 'v1', 'run-scope',
                    '2026-08-01', '2026-08-31', '速報', CURRENT_TIMESTAMP, 'Asia/Tokyo', CURRENT_TIMESTAMP,
                    'SUCCEEDED', 'report-1.0', 'policy', CURRENT_TIMESTAMP)
                """, RUN_KEY, USER_ID);
        Long runId = jdbc.queryForObject("SELECT id FROM t_report_run WHERE run_key = ?", Long.class, RUN_KEY);
        jdbc.update("""
                INSERT INTO t_report_delivery (tenant_id, run_id, document_id, document_version_no, recipient_user_id,
                    recipient_scope_json, recipient_scope_hash, preview_status, scope_decision, notification_dedupe_key,
                    link_token_hash, link_expires_at, reauth_required)
                VALUES ('default', ?, 990001, 1, ?, '{"organizationIds":[]}', 'scope-a', 'ALLOWED', 'ALLOW', ?, ?, ?, 1)
                """, runId, USER_ID, RUN_KEY, "e".repeat(64), LocalDateTime.now().plusDays(1));
        deliveryId = jdbc.queryForObject("SELECT id FROM t_report_delivery WHERE run_id = ?", Long.class, runId);
    }

    @AfterTransaction
    void deleteFixture() {
        deleteRows();
    }

    @Test
    void 給与の再認証をOIDCのsessionで繰り返し誤っても失敗回数もlockも変わらず正しければ通る() throws Exception {
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            payroll("wrong-" + attempt).andExpect(status().isBadRequest());
            assertLockStateUnchanged();
        }
        payroll(PASSWORD).andExpect(status().isOk());
    }

    @Test
    void レポートの再認証をOIDCのsessionで繰り返し誤っても失敗回数もlockも変わらず正しければ通る() throws Exception {
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            report("wrong-" + attempt).andExpect(status().isForbidden());
            assertLockStateUnchanged();
        }
        report(PASSWORD).andExpect(status().isOk());
    }

    @Test
    void 本人のパスワード変更をOIDCのsessionで繰り返し誤っても失敗回数もlockも変わらない() throws Exception {
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            mockMvc.perform(put("/api/profile/password").session(new MockHttpSession())
                            .with(authentication(oidc("管理者"))).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"currentPassword\":\"wrong-" + attempt + "\",\"newPassword\":\"Changed2026x\"}"))
                    .andExpect(status().isBadRequest());
            assertLockStateUnchanged();
        }
    }

    /** lock を見ない（従来どおり）: 以前の失敗で lock が残っている OIDC の利用者も、再認証は比べるだけ。 */
    @Test
    void lockが残っているOIDCの利用者の再認証も比べるだけで行う() throws Exception {
        jdbc.update("UPDATE sys_user SET locked_until = ? WHERE id = ?", LocalDateTime.now().plusMinutes(20), USER_ID);

        payroll(PASSWORD).andExpect(status().isOk());
        report(PASSWORD).andExpect(status().isOk());
    }

    /** 対照: 同じ環境でも、パスワードが login に使える口座（初期管理者）の誤りは数える（計数の仕組みそのものは動いている）。 */
    @Test
    void パスワードがloginに使える口座の誤りは同じ環境でも数える() throws Exception {
        String username = ProductionBootstrapMode.BOOTSTRAP_USERNAME;
        Long adminId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
        jdbc.update("UPDATE sys_user SET failed_count = 0, locked_until = NULL WHERE id = ?", adminId);
        for (int attempt = 1; attempt <= 2; attempt++) {
            mockMvc.perform(put("/api/profile/password").session(new MockHttpSession())
                            .with(authentication(TenantTestSecurity.authentication(adminId, username, "default", "管理者")))
                            .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"currentPassword\":\"wrong-" + attempt + "\",\"newPassword\":\"Changed2026x\"}"))
                    .andExpect(status().isBadRequest());
            assertThat(jdbc.queryForObject("SELECT failed_count FROM sys_user WHERE id = ?", Integer.class, adminId))
                    .isEqualTo(attempt);
        }
    }

    private ResultActions payroll(String password) throws Exception {
        return mockMvc.perform(post("/api/my/payroll/reauthenticate").session(new MockHttpSession())
                .with(authentication(oidc("要員"))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"" + password + "\"}"));
    }

    private ResultActions report(String password) throws Exception {
        return mockMvc.perform(post("/api/management-reports/deliveries/{id}/reauthenticate", deliveryId)
                .session(new MockHttpSession()).with(authentication(oidc("管理者"))).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"password\":\"" + password + "\"}"));
    }

    private Authentication oidc(String role) {
        SysUser user = sysUserMapper.selectById(USER_ID);
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + role));
        OidcIdToken idToken = OidcIdToken.withTokenValue("reauth-oidc-id-token").subject("sub-" + USER_ID)
                .issuer("https://idp.invalid/tenant").issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300)).build();
        OidcLoginUser principal = new OidcLoginUser(user, new DefaultOidcUser(authorities, idToken), authorities);
        return new OAuth2AuthenticationToken(principal, authorities, "enterprise");
    }

    private void assertLockStateUnchanged() {
        Map<String, Object> row = jdbc.queryForMap("SELECT failed_count, locked_until FROM sys_user WHERE id = ?", USER_ID);
        assertThat(((Number) row.get("failed_count")).intValue()).isZero();
        assertThat(row.get("locked_until")).isNull();
    }

    private void insertUser(long id, String username) {
        // 共有H2のsys_user.role ENUMは要員を含まないため、DB行のroleは管理者（認可はauthoritiesが決める）
        jdbc.update("INSERT INTO sys_user (id, tenant_id, username, password, real_name, role, status, failed_count, "
                + "deleted_flag) VALUES (?, 'default', ?, ?, '再認証OIDC', '管理者', 1, 0, 0)", id, username, PASSWORD);
    }

    private void deleteRows() {
        jdbc.update("DELETE FROM t_report_delivery WHERE recipient_user_id = ?", USER_ID);
        jdbc.update("DELETE FROM t_report_run WHERE run_key = ?", RUN_KEY);
        jdbc.update("DELETE FROM t_engineer_account_link WHERE sys_user_id = ?", USER_ID);
        jdbc.update("DELETE FROM t_engineer WHERE id = ?", USER_ID);
        jdbc.update("DELETE FROM sys_user WHERE id = ?", USER_ID);
    }
}
