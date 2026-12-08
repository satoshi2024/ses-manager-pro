package com.ses.config;

import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserExternalIdentityMapper;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.StaleLoginCredentialException;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ENT-AUTH-F2: 利用者管理の画面の「シングルサインオン」の tab が使う API（登録の一覧・登録先の候補・解除）を、実際の H2・filter・
 * 例外の変換を通して確かめる。設定の tenant だけ・管理者だけ・解除の 403／404／400、解除した登録で OIDC のログインも session の登録も
 * できないこと、解除した外部 ID を同じ利用者へ・別の利用者へ登録し直せること、tab を OIDC の構成でだけ出すこと。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class ExternalIdentityRevocationH2Test {

    private static final String REVOKE_REASON = "退職のため登録を解除する";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private IdentityProviderMapper identityProviderMapper;
    @Autowired
    private UserExternalIdentityMapper externalIdentityMapper;
    @Autowired
    private OidcSecurityProperties oidcSecurityProperties;
    @Autowired
    private PersistentSessionService persistentSessionService;

    private String prefix;
    private String issuer;
    private long providerId;
    private long otherTenantProviderId;
    private long admin;
    private long admin2;
    private long sales;
    private long sales2;
    private long inactive;
    private long otherTenantUser;
    private long salesLink;
    private long adminLink;
    private long admin2Link;
    private long otherTenantLink;

    @BeforeEach
    void setUp() {
        prefix = "entf2" + System.nanoTime();
        issuer = "https://idp.example.test/" + prefix;
        providerId = provider("default", issuer);
        otherTenantProviderId = provider("tenant-other", issuer);
        admin = user(prefix + "-admin", "管理者", "default", 1);
        admin2 = user(prefix + "-admin2", "管理者", "default", 1);
        sales = user(prefix + "-sales", "営業", "default", 1);
        sales2 = user(prefix + "-sales2", "営業", "default", 1);
        inactive = user(prefix + "-inactive", "営業", "default", 0);
        otherTenantUser = user(prefix + "-other", "営業", "tenant-other", 1);
        salesLink = link("default", sales, providerId, prefix + "-sub-sales");
        adminLink = link("default", admin, providerId, prefix + "-sub-admin");
        admin2Link = link("default", admin2, providerId, prefix + "-sub-admin2");
        otherTenantLink = link("tenant-other", otherTenantUser, providerId, prefix + "-sub-other");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        TenantTestSecurity.clear();
    }

    @Test
    void 一覧は設定tenantの登録だけを名前と承認者と本人の印つきで出し利用者で絞り件数の上限を守る() throws Exception {
        mockMvc.perform(asAdmin(get(links(providerId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.records[*].id", containsInAnyOrder(
                        (int) salesLink, (int) adminLink, (int) admin2Link)))
                .andExpect(jsonPath("$.data.records[*].id", not(hasItem((int) otherTenantLink))))
                .andExpect(jsonPath("$.data.records[?(@.id == " + salesLink + ")].username").value(prefix + "-sales"))
                .andExpect(jsonPath("$.data.records[?(@.id == " + salesLink + ")].realName").value("氏名" + prefix + "-sales"))
                .andExpect(jsonPath("$.data.records[?(@.id == " + salesLink + ")].reviewerUsername").value(prefix + "-admin"))
                .andExpect(jsonPath("$.data.records[?(@.id == " + salesLink + ")].reviewStatus").value("APPROVED"))
                .andExpect(jsonPath("$.data.records[?(@.id == " + salesLink + ")].self").value(false))
                .andExpect(jsonPath("$.data.records[?(@.id == " + adminLink + ")].self").value(true));

        mockMvc.perform(asAdmin(get(links(providerId)).param("userId", String.valueOf(sales))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].id").value((int) salesLink));
        mockMvc.perform(asAdmin(get(links(providerId)).param("current", "0").param("size", "100000")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.size").value(100));
        // 別 tenant の接続先は、同じ issuer でも扱わない
        mockMvc.perform(asAdmin(get(links(otherTenantProviderId))))
                .andExpect(status().isForbidden());
        mockMvc.perform(asAdmin(get(links(otherTenantProviderId) + "/candidates")))
                .andExpect(status().isForbidden());
    }

    @Test
    void 候補は設定tenantの有効な利用者だけを利用者名と氏名で探す() throws Exception {
        mockMvc.perform(asAdmin(get(links(providerId) + "/candidates").param("keyword", prefix)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].id", containsInAnyOrder(
                        (int) admin, (int) admin2, (int) sales, (int) sales2)));
        mockMvc.perform(asAdmin(get(links(providerId) + "/candidates").param("keyword", "氏名" + prefix + "-sales")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].id", containsInAnyOrder((int) sales, (int) sales2)));
    }

    @Test
    void 管理者以外は一覧も候補も解除もできず登録は変わらない() throws Exception {
        for (String role : List.of("営業", "HR", "マネージャー", "要員")) {
            UsernamePasswordAuthenticationToken authentication =
                    TenantTestSecurity.authentication(sales, prefix + "-sales", "default", role);
            mockMvc.perform(get(links(providerId)).with(SecurityMockMvcRequestPostProcessors.authentication(authentication)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get(links(providerId) + "/candidates")
                            .with(SecurityMockMvcRequestPostProcessors.authentication(authentication)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(revokeRequest(providerId, salesLink, REVOKE_REASON)
                            .with(SecurityMockMvcRequestPostProcessors.authentication(authentication)))
                    .andExpect(status().isForbidden());
        }
        assertThat(reviewStatus(salesLink)).isEqualTo("APPROVED");
        assertThat(countAudits("OIDC_BINDING_REVOKED", salesLink)).isZero();
    }

    @Test
    void 解除は登録を解除済みにしsessionを失効させ記録を残し以後OIDCのログインもsessionの登録もできない() throws Exception {
        OidcLoginUserService loginService = loginService(prefix + "-sub-sales");
        OidcLoginUser before = (OidcLoginUser) loginService.loadUser(loginRequest());
        assertThat(before.getSysUser().getId()).isEqualTo(sales);
        assertThat(before.getExternalIdentityId()).isEqualTo(salesLink);
        registerSession(before);
        assertThat(activeSessions(sales)).isEqualTo(1);
        // 解除の前に照合を終え、session の登録がまだのログイン
        OidcLoginUser pending = (OidcLoginUser) loginService.loadUser(loginRequest());
        SecurityContextHolder.clearContext();

        mockMvc.perform(asAdmin(revokeRequest(providerId, salesLink, REVOKE_REASON)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewStatus").value("REVOKED"))
                .andExpect(jsonPath("$.data.userId").value((int) sales));

        assertThat(reviewStatus(salesLink)).isEqualTo("REVOKED");
        assertThat(activeSessions(sales)).isZero();
        assertThat(jdbc.queryForList("SELECT revoke_reason FROM t_user_session WHERE user_id = ?", String.class, sales))
                .containsExactly("OIDC_BINDING_REVOKED");
        assertThat(countAudits("OIDC_BINDING_REVOKED", salesLink)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT method FROM t_audit_log WHERE application_code = 'OIDC_BINDING_REVOKED' "
                + "AND uri LIKE ?", String.class, "/internal/oidc-bindings/" + salesLink + "/revoke?%")).isEqualTo("REVOKE");
        List<Map<String, Object>> events = jdbc.queryForList("SELECT operator_user_id, reason FROM t_account_security_event "
                + "WHERE user_id = ? AND event_type = 'EXTERNAL_IDENTITY_REVOKED'", sales);
        assertThat(events).hasSize(1);
        assertThat(((Number) events.get(0).get("operator_user_id")).longValue()).isEqualTo(admin);
        assertThat(events.get(0).get("reason")).isEqualTo(REVOKE_REASON);
        assertThat(countAccountAudits(sales)).isEqualTo(1);

        // 解除済みの登録の解除は、何も変えず記録も増やさない
        mockMvc.perform(asAdmin(revokeRequest(providerId, salesLink, REVOKE_REASON)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewStatus").value("REVOKED"));
        assertThat(countAudits("OIDC_BINDING_REVOKED", salesLink)).isEqualTo(1);
        assertThat(countAccountAudits(sales)).isEqualTo(1);

        assertThatThrownBy(() -> loginService.loadUser(loginRequest()))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                        e -> assertThat(e.getError().getErrorCode()).isEqualTo("oidc_identity_revoked"));
        // 照合を解除の前に終えていても、session は残らない（この呼び出しは試験の transaction を rollback-only にするため最後に置く）
        assertThatThrownBy(() -> registerSession(pending)).isInstanceOf(StaleLoginCredentialException.class);
        assertThat(activeSessions(sales)).isZero();
    }

    @Test
    void 管理者の登録の解除も理由を口座の記録に残す() throws Exception {
        mockMvc.perform(asAdmin(revokeRequest(providerId, admin2Link, "担当の交代")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewStatus").value("REVOKED"));

        assertThat(reviewStatus(admin2Link)).isEqualTo("REVOKED");
        assertThat(jdbc.queryForList("SELECT reason FROM t_account_security_event WHERE user_id = ? "
                + "AND event_type = 'EXTERNAL_IDENTITY_REVOKED'", String.class, admin2)).containsExactly("担当の交代");
        assertThat(jdbc.queryForObject("SELECT after_state FROM t_audit_log WHERE application_code = "
                + "'ACCOUNT_EXTERNAL_IDENTITY_REVOKED' AND reference_id = ?", String.class, admin2))
                .contains("\"administrator\":true");
    }

    @Test
    void 本人の登録と別の接続先や別tenantの登録と理由の無い解除は拒否し何も変えない() throws Exception {
        long secondProvider = provider("default", issuer + "/second");

        mockMvc.perform(asAdmin(revokeRequest(providerId, adminLink, REVOKE_REASON)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("自分の登録は解除できません。ほかの管理者に依頼してください"));
        mockMvc.perform(asAdmin(revokeRequest(secondProvider, salesLink, REVOKE_REASON)))
                .andExpect(status().isNotFound());
        mockMvc.perform(asAdmin(revokeRequest(providerId, otherTenantLink, REVOKE_REASON)))
                .andExpect(status().isNotFound());
        mockMvc.perform(asAdmin(revokeRequest(providerId, Long.MAX_VALUE, REVOKE_REASON)))
                .andExpect(status().isNotFound());
        mockMvc.perform(asAdmin(revokeRequest(otherTenantProviderId, otherTenantLink, REVOKE_REASON)))
                .andExpect(status().isForbidden());
        mockMvc.perform(asAdmin(revokeRequest(providerId, salesLink, " ")))
                .andExpect(status().isBadRequest());

        assertThat(List.of(reviewStatus(adminLink), reviewStatus(salesLink), reviewStatus(otherTenantLink)))
                .containsOnly("APPROVED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_account_security_event WHERE event_type = "
                + "'EXTERNAL_IDENTITY_REVOKED' AND user_id IN (?, ?, ?)", Integer.class, admin, sales, otherTenantUser))
                .isZero();
    }

    @Test
    void 解除した外部IDは同じ利用者へ登録し直せ別の利用者への訂正もでき解除していなければ別の利用者へは登録できない()
            throws Exception {
        String subject = prefix + "-sub-sales";
        mockMvc.perform(asAdmin(revokeRequest(providerId, salesLink, REVOKE_REASON))).andExpect(status().isOk());

        mockMvc.perform(asAdmin(provisionRequest(sales, subject)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value((int) salesLink))
                .andExpect(jsonPath("$.data.reviewStatus").value("APPROVED"));
        assertThat(reviewStatus(salesLink)).isEqualTo("APPROVED");
        assertThat(approvalAudits(salesLink)).anySatisfy(uri -> assertThat(uri).contains("from=REVOKED"));

        // 解除していない外部 ID は、別の利用者へ登録できない
        mockMvc.perform(asAdmin(provisionRequest(sales2, subject)))
                .andExpect(status().isConflict());

        // 誤った利用者へ登録した時の訂正: 解除してから、別の利用者へ登録し直す
        mockMvc.perform(asAdmin(revokeRequest(providerId, salesLink, "誤った利用者へ登録したため"))).andExpect(status().isOk());
        mockMvc.perform(asAdmin(provisionRequest(sales2, subject)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value((int) salesLink))
                .andExpect(jsonPath("$.data.userId").value((int) sales2))
                .andExpect(jsonPath("$.data.reviewStatus").value("APPROVED"));
        assertThat(jdbc.queryForObject("SELECT user_id FROM t_user_external_identity WHERE id = ?", Long.class, salesLink))
                .isEqualTo(sales2);
        assertThat(approvalAudits(salesLink)).anySatisfy(uri ->
                assertThat(uri).contains("from=REVOKED", "userId=" + sales2, "previousUserId=" + sales));
        // 訂正の後は、元の利用者の一覧に出ず、新しい利用者の一覧に出る
        mockMvc.perform(asAdmin(get(links(providerId)).param("userId", String.valueOf(sales))))
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(asAdmin(get(links(providerId)).param("userId", String.valueOf(sales2))))
                .andExpect(jsonPath("$.data.total").value(1));
    }

    /** review P2-1: 接続先と別の tenant の利用者へは、外部 ID を登録できない（404）。登録の行も作らない。 */
    @Test
    void 接続先と別のtenantの利用者へは外部IDを登録できず行も作らない() throws Exception {
        String subject = prefix + "-sub-cross-provision";

        mockMvc.perform(asAdmin(provisionRequest(otherTenantUser, subject)))
                .andExpect(status().isNotFound());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_external_identity WHERE subject = ?",
                Integer.class, subject)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = 'OIDC_BINDING_APPROVED' "
                + "AND uri LIKE ?", Integer.class, "%userId=" + otherTenantUser + "%")).isZero();
    }

    /** review P2-1: 登録が別の tenant の利用者を指していても、その利用者としてはログインできない。 */
    @Test
    void 登録の利用者が接続先と別のtenantにいればOIDCのログインを拒否する() {
        String subject = prefix + "-sub-cross-login";
        link("default", otherTenantUser, providerId, subject);

        assertThatThrownBy(() -> loginService(subject).loadUser(loginRequest()))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                        e -> assertThat(e.getError().getErrorCode()).isEqualTo("oidc_user_inactive"));
    }

    /** review P3-2: 保留中の登録はログインを許していなかったので、解除しても利用者のほかの session は切らない。 */
    @Test
    void 承認済みでない登録の解除は利用者のsessionを切らず記録は残す() throws Exception {
        long quarantined = link("default", sales2, providerId, prefix + "-sub-quarantined");
        jdbc.update("UPDATE t_user_external_identity SET review_status = 'QUARANTINED', reviewed_at = NULL, "
                + "reviewed_by = NULL WHERE id = ?", quarantined);
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO t_user_session (tenant_id, session_id_hash, user_id, issued_at, last_seen_at, "
                        + "idle_expires_at, expires_at, second_factor_pending, deleted_flag) "
                        + "VALUES ('default', ?, ?, ?, ?, ?, ?, 0, 0)",
                prefix + "-local-session", sales2, now, now, now.plusMinutes(30), now.plusHours(12));
        assertThat(activeSessions(sales2)).isEqualTo(1);

        mockMvc.perform(asAdmin(revokeRequest(providerId, quarantined, "誤って取り込んだ外部ID")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewStatus").value("REVOKED"));

        assertThat(reviewStatus(quarantined)).isEqualTo("REVOKED");
        assertThat(activeSessions(sales2)).as("保留中の登録の解除では、ほかの方法のログインを切らない").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT uri FROM t_audit_log WHERE application_code = 'OIDC_BINDING_REVOKED' "
                + "AND uri LIKE ?", String.class, "/internal/oidc-bindings/" + quarantined + "/%"))
                .contains("from=QUARANTINED", "to=REVOKED");
        assertThat(jdbc.queryForList("SELECT reason FROM t_account_security_event WHERE user_id = ? "
                + "AND event_type = 'EXTERNAL_IDENTITY_REVOKED'", String.class, sales2)).containsExactly("誤って取り込んだ外部ID");
    }

    @Test
    void 利用者管理の画面はOIDCの構成でだけシングルサインオンのtabを出し文言をkeyのまま出さない() throws Exception {
        String hidden = page();
        assertThat(hidden).doesNotContain("id=\"sso-tab\"", "id=\"ssoLinkModal\"", "/js/modules/user-sso.js");

        boolean original = oidcSecurityProperties.isEnabled();
        oidcSecurityProperties.setEnabled(true);
        try {
            String shown = page();
            assertThat(shown).contains("id=\"sso-tab\"", "id=\"sso-pane\"", "id=\"ssoLinkModal\"",
                    "/js/modules/user-sso.js", "シングルサインオン", "起動時の設定から登録");
            Matcher raw = Pattern.compile("user\\.sso\\.[A-Za-z0-9_.]+").matcher(shown);
            assertThat(raw.find() ? raw.group() : null).as("message key がそのまま出ている").isNull();
        } finally {
            oidcSecurityProperties.setEnabled(original);
        }
    }

    private String page() throws Exception {
        return mockMvc.perform(asAdmin(get("/user/list")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder builder) {
        return builder.with(SecurityMockMvcRequestPostProcessors.authentication(
                TenantTestSecurity.authentication(admin, prefix + "-admin", "default", "管理者")));
    }

    private MockHttpServletRequestBuilder revokeRequest(long provider, long link, String reason) {
        return post(links(provider) + "/" + link + "/revoke").with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"" + reason + "\"}");
    }

    private MockHttpServletRequestBuilder provisionRequest(long userId, String subject) {
        return post(links(providerId)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"userId\":" + userId + ",\"subject\":\"" + subject + "\"}");
    }

    private static String links(long provider) {
        return "/api/identity-providers/" + provider + "/external-identities";
    }

    private OidcLoginUserService loginService(String subject) {
        return new OidcLoginUserService(sysUserMapper, identityProviderMapper, externalIdentityMapper,
                oidcSecurityProperties, request -> {
                    Instant issuedAt = Instant.now().minusSeconds(1);
                    return new DefaultOidcUser(List.of(), new OidcIdToken("id-token", issuedAt, issuedAt.plusSeconds(300),
                            Map.of("iss", issuer, "sub", subject)));
                });
    }

    private OidcUserRequest loginRequest() {
        ClientRegistration registration = ClientRegistration.withRegistrationId("enterprise")
                .clientId(prefix + "-client")
                .clientSecret("secret")
                .authorizationUri(issuer + "/authorize")
                .tokenUri(issuer + "/token")
                .jwkSetUri(issuer + "/jwks")
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("openid")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .issuerUri(issuer)
                .userNameAttributeName("sub")
                .build();
        Instant issuedAt = Instant.now().minusSeconds(1);
        return new OidcUserRequest(registration,
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "token", issuedAt, issuedAt.plusSeconds(300)),
                new OidcIdToken("id-token", issuedAt, issuedAt.plusSeconds(300), Map.of("iss", issuer, "sub", "x")));
    }

    private void registerSession(OidcLoginUser principal) {
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(authentication);
        try {
            persistentSessionService.register(new MockHttpServletRequest(), authentication);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private long provider(String tenant, String issuerUri) {
        jdbc.update("INSERT INTO m_identity_provider (tenant_id, provider_type, issuer_uri, client_id, enabled, deleted_flag) "
                + "VALUES (?, 'OIDC', ?, ?, 1, 0)", tenant, issuerUri, prefix + "-client");
        return jdbc.queryForObject("SELECT id FROM m_identity_provider WHERE tenant_id = ? AND issuer_uri = ?",
                Long.class, tenant, issuerUri);
    }

    private long user(String username, String role, String tenant, int status) {
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, 'secret-hash', ?, ?, ?, ?, 0)", username, "氏名" + username, role, status, tenant);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    private long link(String tenant, long userId, long provider, String subject) {
        LocalDateTime linkedAt = LocalDateTime.now().minusDays(1);
        jdbc.update("INSERT INTO t_user_external_identity (tenant_id, user_id, provider_id, subject, linked_at, "
                        + "review_status, reviewed_at, reviewed_by, deleted_flag) VALUES (?, ?, ?, ?, ?, 'APPROVED', ?, ?, 0)",
                tenant, userId, provider, subject, linkedAt, linkedAt, admin);
        return jdbc.queryForObject("SELECT id FROM t_user_external_identity WHERE tenant_id = ? AND subject = ?",
                Long.class, tenant, subject);
    }

    private String reviewStatus(long link) {
        return jdbc.queryForObject("SELECT review_status FROM t_user_external_identity WHERE id = ?", String.class, link);
    }

    private int activeSessions(long userId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_user_session WHERE user_id = ? AND revoked_at IS NULL "
                + "AND deleted_flag = 0", Integer.class, userId);
    }

    private int countAudits(String code, long link) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = ? AND uri LIKE ?",
                Integer.class, code, "/internal/oidc-bindings/" + link + "/%");
    }

    private int countAccountAudits(long userId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = "
                + "'ACCOUNT_EXTERNAL_IDENTITY_REVOKED' AND reference_id = ?", Integer.class, userId);
    }

    private List<String> approvalAudits(long link) {
        return jdbc.queryForList("SELECT uri FROM t_audit_log WHERE application_code = 'OIDC_BINDING_APPROVED' "
                + "AND uri LIKE ?", String.class, "/internal/oidc-bindings/" + link + "/%");
    }
}
