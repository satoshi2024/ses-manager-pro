package com.ses.portal;

import com.ses.entity.PortalOrganization;
import com.ses.entity.PortalUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockCookie;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #1200/#1202/#1204 の回帰テスト。
 * 招待メール（会社名・期限）・一覧の会社列・取消・再送、パスワード再設定（列挙防止・
 * 1回限り・期限・管理者送信・ログイン中変更）、利用規約本文の編集発行と同意hash。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@com.ses.test.DisableDefaultTenantTestContext
class PortalInvitationPasswordResetTermsTest extends PortalTestSupport {

    private static final Pattern TOKEN_IN_BODY = Pattern.compile("token=([0-9a-f]+)");

    @Autowired
    protected MockMvc mockMvc;
    @Autowired
    protected JdbcTemplate jdbcTemplate;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    protected com.ses.service.MailService mailService;
    @Autowired
    protected TransactionTemplate transactionTemplate;
    @Autowired
    protected com.ses.service.SystemConfigService systemConfigService;
    @Autowired
    protected com.ses.service.portal.PortalAuthService authService;

    @BeforeEach
    void setTenantContext() {
        com.ses.service.accounting.AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clearTenantContext() {
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @Override
    protected JdbcTemplate jdbcTemplate() {
        return jdbcTemplate;
    }

    private String unique() {
        return java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private RequestPostProcessor adminUser() {
        return authentication(com.ses.test.TenantTestSecurity.authentication(
                1L, "admin", "default", "管理者"));
    }

    /** rate limitのIP単位bucketをテスト間で共有しないための送信元IP。 */
    private RequestPostProcessor remoteAddr(String ip) {
        return request -> {
            request.setRemoteAddr(ip);
            return request;
        };
    }

    private MockHttpServletRequestBuilder portalPost(String url, CsrfPair csrf, String ip) {
        return post(url).cookie(csrf.cookie()).header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                .with(remoteAddr(ip));
    }

    /** mailServiceへ渡された本文を宛先ごとに集める。 */
    private List<String> mailBodiesTo(String email) {
        ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(mailService, org.mockito.Mockito.atLeast(0))
                .send(eq(email), any(), bodies.capture(), isNull());
        return bodies.getAllValues();
    }

    private String tokenFromMail(String email) {
        List<String> bodies = mailBodiesTo(email);
        assertFalse(bodies.isEmpty(), "メールが送信されているはず: " + email);
        Matcher matcher = TOKEN_IN_BODY.matcher(bodies.get(bodies.size() - 1));
        assertTrue(matcher.find(), "メール本文にtokenリンクがあるはず");
        return matcher.group(1);
    }

    private long createInvitation(long orgId, String email) throws Exception {
        String response = mockMvc.perform(post("/api/portal-admin/orgs/" + orgId + "/invitations")
                        .with(adminUser()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"role\":\"MEMBER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tokenHash").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        Matcher matcher = Pattern.compile("\"id\"\\s*:\\s*(\\d+)").matcher(response);
        assertTrue(matcher.find());
        return Long.parseLong(matcher.group(1));
    }

    private void acceptInvitation(CsrfPair csrf, String ip, String token, String email, int expected)
            throws Exception {
        mockMvc.perform(portalPost("/api/portal/auth/accept-invitation", csrf, ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\",\"email\":\"" + email
                                + "\",\"displayName\":\"担当者\",\"password\":\"Password123\"}"))
                .andExpect(status().is(expected));
    }

    @Test
    void 招待メールに会社名と期限が入り一覧に会社と状態が出て取消と再送ができる() throws Exception {
        CsrfPair csrf = fetchPortalCsrf(mockMvc);
        String ip = "10.120.0.1";
        PortalOrganization org = createCustomerOrg("inv-" + unique());
        String companyName = jdbcTemplate.queryForObject(
                "SELECT company_name FROM m_customer WHERE id = ?", String.class, org.getCustomerId());

        // --- 招待メールに相手の会社名と期限の日時が入る ---
        String email = "inv-cancel-" + unique() + "@example.com";
        long invitationId = createInvitation(org.getId(), email);
        String body = mailBodiesTo(email).get(0);
        assertTrue(body.contains(companyName), "招待メールに相手の会社名が入るはず: " + body);
        assertTrue(body.contains("有効期限:"), "招待メールに期限の日時が入るはず: " + body);
        assertTrue(Pattern.compile("\\d{4}年\\d{1,2}月\\d{1,2}日 \\d{2}:\\d{2}").matcher(body).find(),
                "期限は日時で書かれるはず: " + body);
        String cancelledToken = tokenFromMail(email);

        // --- 一覧に会社・状態が出てtokenHashは出ない ---
        mockMvc.perform(get("/api/portal-admin/invitations?current=1&size=100&orgId=" + org.getId())
                        .with(adminUser()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].organizationName").value(companyName))
                .andExpect(jsonPath("$.data.records[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.records[0].tokenHash").doesNotExist());

        // --- 取消すると受諾できず、再送もできない ---
        mockMvc.perform(post("/api/portal-admin/invitations/" + invitationId + "/cancel")
                        .with(adminUser()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));
        acceptInvitation(csrf, ip, cancelledToken, email, 409);
        mockMvc.perform(post("/api/portal-admin/invitations/" + invitationId + "/resend")
                        .with(adminUser()).with(csrf()))
                .andExpect(status().isConflict());
        // 取消済みの招待があっても同じ宛先へ招待し直せる
        createInvitation(org.getId(), email);

        // --- 再送でtokenが差し替わり旧リンクは無効になる ---
        String email2 = "inv-resend-" + unique() + "@example.com";
        long invitationId2 = createInvitation(org.getId(), email2);
        String oldToken = tokenFromMail(email2);
        mockMvc.perform(post("/api/portal-admin/invitations/" + invitationId2 + "/resend")
                        .with(adminUser()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));
        String newToken = tokenFromMail(email2);
        assertNotEquals(oldToken, newToken, "再送でtokenが差し替わるはず");
        acceptInvitation(csrf, ip, oldToken, email2, 404);
        acceptInvitation(csrf, ip, newToken, email2, 200);
        // 使用済みは取消・再送できない
        mockMvc.perform(post("/api/portal-admin/invitations/" + invitationId2 + "/cancel")
                        .with(adminUser()).with(csrf()))
                .andExpect(status().isConflict());

        // --- 期限切れの招待は再送で復活できる ---
        String email3 = "inv-expired-" + unique() + "@example.com";
        long invitationId3 = createInvitation(org.getId(), email3);
        jdbcTemplate.update("UPDATE t_portal_invitation SET expires_at = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusHours(1)), invitationId3);
        mockMvc.perform(post("/api/portal-admin/invitations/" + invitationId3 + "/resend")
                        .with(adminUser()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));
        acceptInvitation(csrf, ip, tokenFromMail(email3), email3, 200);
    }

    @Test
    void パスワード再設定は列挙できず1回限りで期限切れは使えない() throws Exception {
        CsrfPair csrf = fetchPortalCsrf(mockMvc);
        String ip = "10.120.0.2";
        PortalOrganization portalOrg = createCustomerOrg("reset-" + unique());
        String email = "reset-" + unique() + "@example.com";
        createUser(portalOrg, email);

        // 未登録emailでも同じ200で、メールは送られない（列挙防止）
        String unknownEmail = "unknown-" + unique() + "@example.com";
        mockMvc.perform(portalPost("/api/portal/auth/password-reset/request", csrf, ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + unknownEmail + "\"}"))
                .andExpect(status().isOk());
        verify(mailService, never())
                .send(eq(unknownEmail), any(), any(), isNull());

        // 登録emailへ再設定リンクが届く
        mockMvc.perform(portalPost("/api/portal/auth/password-reset/request", csrf, ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\"}"))
                .andExpect(status().isOk());
        String resetBody = mailBodiesTo(email).get(0);
        assertTrue(resetBody.contains("有効期限:"), "再設定メールに期限の日時が入るはず: " + resetBody);
        String token = tokenFromMail(email);
        // tokenはhashだけがDBに残る
        String tokenHash = jdbcTemplate.queryForObject(
                "SELECT token_hash FROM t_portal_password_reset ORDER BY id DESC LIMIT 1", String.class);
        assertEquals(64, tokenHash.length());
        assertNotEquals(token, tokenHash);

        // email不一致は拒否されtokenは消費されない
        mockMvc.perform(portalPost("/api/portal/auth/password-reset/confirm", csrf, ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\",\"email\":\"other-" + unique()
                                + "@example.com\",\"password\":\"NewPassword123\"}"))
                .andExpect(status().isBadRequest());

        // 正しい確定でパスワードが変わる
        mockMvc.perform(portalPost("/api/portal/auth/password-reset/confirm", csrf, ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\",\"email\":\"" + email
                                + "\",\"password\":\"NewPassword123\"}"))
                .andExpect(status().isOk());
        // 同じtokenの再使用は409（1回限り）
        mockMvc.perform(portalPost("/api/portal/auth/password-reset/confirm", csrf, ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\",\"email\":\"" + email
                                + "\",\"password\":\"Another123\"}"))
                .andExpect(status().isConflict());
        // 旧パスワードでは入れず、新パスワードで入れる（MFA未設定のためMFA_SETUPまで進む）
        mockMvc.perform(portalPost("/api/portal/auth/login", csrf, ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(portalPost("/api/portal/auth/login", csrf, ip)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"NewPassword123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("MFA_SETUP"));

        // 期限切れtokenは使えない
        String email2 = "reset-expired-" + unique() + "@example.com";
        PortalUser user2 = createUser(portalOrg, email2);
        mockMvc.perform(post("/api/portal-admin/users/" + user2.getId() + "/password-reset")
                        .with(adminUser()).with(csrf()))
                .andExpect(status().isOk());
        String expiredToken = tokenFromMail(email2);
        jdbcTemplate.update("UPDATE t_portal_password_reset SET expires_at = ? WHERE user_id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusHours(1)), user2.getId());
        // password-resetのrate limit bucket（request+confirm共用・IP単位）を
        // 前半の試行で使い切っているため、期限切れの検証は別IPから行う
        mockMvc.perform(portalPost("/api/portal/auth/password-reset/confirm", csrf, "10.120.0.3")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + expiredToken + "\",\"email\":\"" + email2
                                + "\",\"password\":\"NewPassword123\"}"))
                .andExpect(status().isBadRequest());

        // 停止中userへ管理者は再設定リンクを送れない
        jdbcTemplate.update("UPDATE t_portal_user SET status = 'SUSPENDED' WHERE id = ?", user2.getId());
        mockMvc.perform(post("/api/portal-admin/users/" + user2.getId() + "/password-reset")
                        .with(adminUser()).with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    void ログイン中のパスワード変更は現在照合必須で全sessionが失効する() throws Exception {
        CsrfPair csrf = fetchPortalCsrf(mockMvc);
        PortalOrganization org = createCustomerOrg("change-" + unique());
        UserFixture fixture = readyUser(org, "change-" + unique() + "@example.com");
        MockCookie session = fixture.sessionCookie();

        // 現在のパスワード誤りは401
        mockMvc.perform(put("/api/portal/auth/password").cookie(session).cookie(csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"Wrong123\",\"newPassword\":\"NewPassword123\"}"))
                .andExpect(status().isUnauthorized());
        // 同じパスワードへの変更は400
        mockMvc.perform(put("/api/portal/auth/password").cookie(session).cookie(csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isBadRequest());
        // 正しい変更後はsessionが失効する
        mockMvc.perform(put("/api/portal/auth/password").cookie(session).cookie(csrf.cookie())
                        .header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD
                                + "\",\"newPassword\":\"NewPassword123\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/portal/auth/me").cookie(session))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 利用規約本文を編集して発行でき同意に本文hashが残る() throws Exception {
        PortalOrganization portalOrg = createCustomerOrg("terms-" + unique());
        PortalUser user = createUser(portalOrg, "terms-" + unique() + "@example.com");
        // 設定行がまだ無い環境では既定の1として扱う（queryForObjectは0行で例外になる）
        String currentVersion = org.springframework.dao.support.DataAccessUtils.singleResult(
                jdbcTemplate.queryForList(
                        "SELECT config_value FROM m_system_config WHERE config_key = 'portal.terms.current-version'",
                        String.class));
        int nextVersion = Integer.parseInt(currentVersion == null ? "1" : currentVersion) + 1;
        String newBody = "第1条（目的）\n本規約はテスト用の改定本文です。問い合わせ先: support@example.com";
        try {
            // 現行と同じ本文（既定本文）では発行できない。
            // 409の例外でtransactionがrollback-onlyになるため、発行用transactionの外で確かめる。
            String defaultBody = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(mockMvc.perform(get("/api/portal-admin/terms").with(adminUser()))
                            .andExpect(status().isOk())
                            .andReturn().getResponse().getContentAsString())
                    .path("data").path("defaultBody").asText();
            String sameBodyJson = new com.fasterxml.jackson.databind.ObjectMapper()
                    .writeValueAsString(java.util.Map.of(
                            "version", String.valueOf(nextVersion), "body", defaultBody));
            mockMvc.perform(put("/api/portal-admin/terms").with(adminUser()).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(sameBodyJson))
                    .andExpect(status().isConflict());
            transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            transactionTemplate.executeWithoutResult(status -> {
                try {
                    // 本文を編集して発行できる
                    String publishJson = new com.fasterxml.jackson.databind.ObjectMapper()
                            .writeValueAsString(java.util.Map.of(
                                    "version", String.valueOf(nextVersion), "body", newBody));
                    // 応答の現行版は設定キャッシュ失効（afterCommit）前で旧版を返すため、
                    // 版・本文はコミット後のGET（下）で検証する。
                    mockMvc.perform(put("/api/portal-admin/terms").with(adminUser()).with(csrf())
                                    .contentType(MediaType.APPLICATION_JSON).content(publishJson))
                            .andExpect(status().isOk());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            // コミット後は発行した版・本文が現行として見える
            mockMvc.perform(get("/api/portal-admin/terms").with(adminUser()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.version").value(String.valueOf(nextVersion)))
                    .andExpect(jsonPath("$.data.body").value(newBody));
            // 利用者の規約画面に発行した本文が出る
            MockCookie session = issueSession(user);
            mockMvc.perform(get("/portal/terms").cookie(session))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("テスト用の改定本文")));
            // 同意記録に本文hashが残る
            authService.consentTerms(user.getId(), String.valueOf(nextVersion), new MockHttpServletRequest());
            String bodyHash = jdbcTemplate.queryForObject(
                    "SELECT terms_body_hash FROM t_portal_terms_consent WHERE user_id = ? AND terms_version = ?",
                    String.class, user.getId(), String.valueOf(nextVersion));
            assertEquals(com.ses.common.util.SecurityHashUtil.sha256(newBody), bodyHash);
        } finally {
            transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            transactionTemplate.executeWithoutResult(status -> {
                systemConfigService.put("portal.terms.current-version",
                        currentVersion == null ? "1" : currentVersion, "test");
                jdbcTemplate.update("DELETE FROM t_portal_terms_version WHERE version = ?",
                        String.valueOf(nextVersion));
            });
            transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        }
    }
}
