package com.ses.portal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.util.TotpUtil;
import com.ses.entity.PortalUser;
import com.ses.service.portal.PortalAdminService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockCookie;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * ポータルのログインで、二段階認証コードとパスワードの総当たりを止めること。
 * IP単位の制限に掛からないよう送信元を毎回替え、利用者ごとの制限だけで止まることを見る。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@com.ses.test.DisableDefaultTenantTestContext
class PortalLoginBruteForceTest extends PortalTestSupport {

    private static final AtomicInteger IP_SEQUENCE = new AtomicInteger();

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private PortalAdminService portalAdminService;

    private CsrfPair csrf;

    @Override
    protected JdbcTemplate jdbcTemplate() {
        return jdbcTemplate;
    }

    @BeforeEach
    void setUp() throws Exception {
        csrf = fetchPortalCsrf(mockMvc);
    }

    @Test
    void 誤ったコードを5回続けると正しいコードでも入れない() throws Exception {
        String secret = TotpUtil.generateSecret();
        PortalUser user = mfaUser(secret);
        for (int i = 0; i < 5; i++) {
            assertEquals(401, login(user.getEmail(), PASSWORD, wrongCode(secret)).getResponse().getStatus());
        }
        assertEquals(429, login(user.getEmail(), PASSWORD, totpCode(secret)).getResponse().getStatus());
    }

    @Test
    void 正しいパスワードと誤ったコードではパスワードの失敗回数が0に戻らない() throws Exception {
        String secret = TotpUtil.generateSecret();
        PortalUser user = mfaUser(secret);
        for (int i = 0; i < 4; i++) {
            assertEquals(401, login(user.getEmail(), "wrong-password", null).getResponse().getStatus());
        }
        assertEquals(200, login(user.getEmail(), PASSWORD, null).getResponse().getStatus());
        assertEquals(401, login(user.getEmail(), PASSWORD, wrongCode(secret)).getResponse().getStatus());
        // 5回目の誤りでロックされる
        assertEquals(401, login(user.getEmail(), "wrong-password", null).getResponse().getStatus());
        assertEquals(429, login(user.getEmail(), PASSWORD, totpCode(secret)).getResponse().getStatus());
    }

    @Test
    void コードまで合うと失敗回数が消える() throws Exception {
        String secret = TotpUtil.generateSecret();
        PortalUser user = mfaUser(secret);
        for (int i = 0; i < 4; i++) {
            login(user.getEmail(), "wrong-password", null);
            login(user.getEmail(), PASSWORD, wrongCode(secret));
        }
        assertEquals(200, login(user.getEmail(), PASSWORD, totpCode(secret)).getResponse().getStatus());
        assertEquals(401, login(user.getEmail(), "wrong-password", null).getResponse().getStatus());
        assertEquals(401, login(user.getEmail(), PASSWORD, wrongCode(secret)).getResponse().getStatus());
        assertEquals(200, login(user.getEmail(), PASSWORD, null).getResponse().getStatus());
    }

    @Test
    void mfaCompleteは登録の有無もパスワードの正誤も応答で区別しない() throws Exception {
        PortalUser noMfa = createUser(createCustomerOrg("oracle-" + unique()), unique() + "@example.com");
        PortalUser withMfa = mfaUser(TotpUtil.generateSecret());

        MvcResult unknown = complete(unique() + "@example.com", "000000", PASSWORD, null);
        assertEquals(401, unknown.getResponse().getStatus());
        for (PortalUser user : new PortalUser[]{noMfa, withMfa}) {
            for (String password : new String[]{"wrong-password", PASSWORD}) {
                MvcResult known = complete(user.getEmail(), "000000", password, null);
                assertEquals(401, known.getResponse().getStatus());
                assertEquals(objectMapper.readTree(body(unknown)).path("message"),
                        objectMapper.readTree(body(known)).path("message"));
            }
        }
    }

    @Test
    void mfaCompleteは他人のメールアドレスのticketを受け付けない() throws Exception {
        PortalUser owner = createUser(createCustomerOrg("owner-" + unique()), unique() + "@example.com");
        PortalUser other = createUser(createCustomerOrg("other-" + unique()), unique() + "@example.com");
        MvcResult setup = login(owner.getEmail(), PASSWORD, null);
        String code = totpCode(setupSecret(setup));
        assertEquals(401, complete(other.getEmail(), code, null, ticket(setup)).getResponse().getStatus());
        assertEquals(200, complete(owner.getEmail(), code, null, ticket(setup)).getResponse().getStatus());
    }

    @Test
    void 初回の設定でも誤ったコードは5回で止まり管理者のMFAリセットで解除される() throws Exception {
        PortalUser user = createUser(createCustomerOrg("setup-" + unique()), unique() + "@example.com");
        MvcResult setup = login(user.getEmail(), PASSWORD, null);
        String secret = setupSecret(setup);
        for (int i = 0; i < 5; i++) {
            assertEquals(401, complete(user.getEmail(), wrongCode(secret), null, ticket(setup))
                    .getResponse().getStatus());
        }
        assertEquals(429, complete(user.getEmail(), totpCode(secret), null, ticket(setup))
                .getResponse().getStatus());

        portalAdminService.resetUserMfa(user.getId());
        MvcResult again = login(user.getEmail(), PASSWORD, null);
        assertEquals(200, complete(user.getEmail(), totpCode(setupSecret(again)), null, ticket(again))
                .getResponse().getStatus());
    }

    private PortalUser mfaUser(String secret) {
        PortalUser user = createUser(createCustomerOrg("brute-" + unique()), unique() + "@example.com");
        return enableMfa(user, secret);
    }

    private MvcResult login(String email, String password, String code) throws Exception {
        var body = objectMapper.createObjectNode().put("email", email).put("password", password).put("mfaCode", code);
        return mockMvc.perform(portalPost("/api/portal/auth/login").content(body.toString())).andReturn();
    }

    private MvcResult complete(String email, String code, String password, MockCookie ticket) throws Exception {
        var body = objectMapper.createObjectNode().put("email", email).put("code", code).put("password", password);
        MockHttpServletRequestBuilder request = portalPost("/api/portal/auth/mfa/complete").content(body.toString());
        return mockMvc.perform(ticket == null ? request : request.cookie(ticket)).andReturn();
    }

    private MockHttpServletRequestBuilder portalPost(String url) {
        String ip = "10.77." + IP_SEQUENCE.incrementAndGet() / 250 + "." + (IP_SEQUENCE.get() % 250 + 1);
        return post(url).contentType(MediaType.APPLICATION_JSON)
                .cookie(csrf.cookie()).header("X-XSRF-TOKEN-PORTAL", csrf.headerValue())
                .with(request -> {
                    request.setRemoteAddr(ip);
                    return request;
                });
    }

    private JsonNode data(MvcResult result) throws Exception {
        return objectMapper.readTree(body(result)).path("data");
    }

    private String setupSecret(MvcResult result) throws Exception {
        assertEquals("MFA_SETUP", data(result).path("status").asText());
        return data(result).path("mfaSetup").path("secret").asText();
    }

    private static String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static MockCookie ticket(MvcResult result) {
        return new MockCookie("PORTAL_MFA_SETUP", result.getResponse().getCookie("PORTAL_MFA_SETUP").getValue());
    }

    /** 受け付ける幅（前後1step）と、試験中にstepが進む分のどのコードとも一致しない6桁。 */
    private static String wrongCode(String secret) {
        long step = Instant.now().getEpochSecond() / 30;
        for (int candidate = 0; ; candidate++) {
            String code = String.format("%06d", candidate);
            boolean valid = false;
            for (long s = step - 2; s <= step + 3; s++) {
                valid |= code.equals(TotpUtil.code(secret, s, 6));
            }
            if (!valid) {
                return code;
            }
        }
    }

    private static String unique() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
