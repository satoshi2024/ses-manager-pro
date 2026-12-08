package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.config.OidcLoginUser;
import com.ses.dto.security.ExternalIdentityProvisionRequest;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.ExternalIdentityProvisioningService;
import com.ses.service.security.AccountSecurityEventType;
import com.ses.service.security.AdministratorContinuityGuard;
import com.ses.service.security.AdministratorOperationService;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.StaleLoginCredentialException;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

/**
 * ENT-AUTH-F2 review P3-1・P3-6: 実 MySQL（InnoDB の行 lock）で、解除済みの外部 ID を別の利用者へ登録し直す操作（誤った利用者の訂正）が、
 * login の session の登録と解除と同時に走っても、deadlock せず、承認済みでない登録の有効な session が残らないこと。
 *
 * <p>本番の lock の順を通すため、管理者の継続性 guard を {@code isActive} の差替えで有効にし、画面の API と同じ
 * {@link AdministratorOperationService}（READ_COMMITTED）から呼ぶ。lock の順はどれも利用者行 → 登録の行（解除は、その前に guard が
 * 全管理者と対象の利用者行を lock する。登録し直しは新しい利用者行を先に lock するので、書換えの外部キーの照合で後から待たない）。
 * 対象の利用者は管理者でない（管理者が対象の解除は、起動時条件の部品が無い試験の profile では guard が 409 で止めるため）。</p>
 *
 * <p>container はこの class 専用で、round ごとに別の利用者と subject を使う。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class ExternalIdentityRelinkConcurrencyMySqlTest {

    private static final int RACE_ROUNDS = 5;
    private static final String MOVE = "move";
    private static final String LOGIN = "login";
    private static final String REVOKE = "revoke";

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_manager_db")
            .withUsername("root")
            .withPassword("ses");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
        registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.sql.init.mode", () -> "never");
    }

    @Autowired
    private ExternalIdentityProvisioningService provisioningService;
    @Autowired
    private AdministratorOperationService administratorOperations;
    @Autowired
    private PersistentSessionService persistentSessionService;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @MockitoSpyBean
    private AdministratorContinuityGuard guard;

    private final String suffix = "oidc-relink-mysql-" + System.nanoTime();
    private final String issuer = "https://idp.example.test/" + suffix;
    private long adminId;
    private long providerId;

    @BeforeEach
    void setUp() {
        doReturn(true).when(guard).isActive();
        adminId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_user WHERE username = 'admin' AND deleted_flag = 0", Long.class);
        jdbcTemplate.update("INSERT INTO m_identity_provider "
                + "(tenant_id, provider_type, issuer_uri, client_id, enabled, deleted_flag) "
                + "VALUES ('default', 'OIDC', ?, ?, 1, 0)", issuer, suffix + "-client");
        providerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_identity_provider WHERE client_id = ?", Long.class, suffix + "-client");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    /**
     * 解除済みの subject を新しい利用者へ登録し直す操作・新しい利用者の login の session の登録・新しい利用者を対象にした解除が同時に走る。
     * 登録し直しの前は、新しい利用者の login も解除も通らない（登録が別の利用者のもの）。後なら、login と解除は利用者行で直列になる。
     */
    @Test
    void 登録し直しと新しい利用者のloginと解除が同時に走ってもdeadlockせず承認済みでない登録のsessionは残らない() throws Exception {
        for (int round = 0; round < RACE_ROUNDS; round++) {
            long previous = insertUser(suffix + "-next-prev-" + round);
            long next = insertUser(suffix + "-next-new-" + round);
            String subject = suffix + "-next-sub-" + round;
            long link = insertRevoked(previous, subject);
            Authentication login = oidcLogin(next, link, subject);

            Map<String, Throwable> failures = runTogether(Map.of(
                    MOVE, () -> moveAs(next, subject),
                    LOGIN, () -> registerAs(login),
                    REVOKE, () -> revokeAs(link, next)));

            assertThat(failures).as("round %d: 登録し直しは通る", round).doesNotContainKey(MOVE);
            assertExpectedFailures(failures, round);
            assertThat(userOf(link)).as("round %d", round).isEqualTo(next);
            String status = reviewStatus(link);
            if ("REVOKED".equals(status)) {
                assertThat(failures).as("round %d: 解除が登録し直しの後に通った", round).doesNotContainKey(REVOKE);
                assertThat(activeSessions(next)).as("round %d: 解除した登録の session が残る", round).isZero();
            } else {
                assertThat(status).as("round %d", round).isEqualTo("APPROVED");
                assertThat(failures.get(REVOKE)).as("round %d: 解除は登録し直しの前に走り、別の利用者の登録として止まる", round)
                        .isInstanceOf(BusinessException.class);
            }
            assertThat(activeSessions(previous)).as("round %d", round).isZero();
        }
    }

    /**
     * 解除済みの subject を新しい利用者へ登録し直す操作・元の利用者の（解除の前に照合を終えた）login の session の登録・元の利用者を対象にした
     * 解除（古い画面からの二度目の解除）が同時に走る。元の利用者の session はどの順でも残らない。
     */
    @Test
    void 登録し直しと元の利用者のloginと元の利用者への解除が同時に走ってもdeadlockせず元の利用者のsessionは残らない() throws Exception {
        for (int round = 0; round < RACE_ROUNDS; round++) {
            long previous = insertUser(suffix + "-prev-prev-" + round);
            long next = insertUser(suffix + "-prev-new-" + round);
            String subject = suffix + "-prev-sub-" + round;
            long link = insertRevoked(previous, subject);
            Authentication staleLogin = oidcLogin(previous, link, subject);

            Map<String, Throwable> failures = runTogether(Map.of(
                    MOVE, () -> moveAs(next, subject),
                    LOGIN, () -> registerAs(staleLogin),
                    REVOKE, () -> revokeAs(link, previous)));

            assertThat(failures).as("round %d: 登録し直しは通る", round).doesNotContainKey(MOVE);
            assertExpectedFailures(failures, round);
            assertThat(failures.get(LOGIN)).as("round %d: 解除済みの登録の login は通らない", round)
                    .isInstanceOf(StaleLoginCredentialException.class);
            assertThat(reviewStatus(link)).as("round %d", round).isEqualTo("APPROVED");
            assertThat(userOf(link)).as("round %d", round).isEqualTo(next);
            assertThat(activeSessions(previous)).as("round %d: 元の利用者の session が残る", round).isZero();
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = "
                    + "'OIDC_BINDING_REVOKED' AND uri LIKE ?", Integer.class, "/internal/oidc-bindings/" + link + "/%"))
                    .as("round %d: 解除済みの登録の解除は何も変えない", round).isZero();
        }
    }

    /** 許す失敗は、通らない login（照合の後に登録が変わった）と、別の利用者の登録になった解除（409）だけ。deadlock・lock 待ちの超過は許さない。 */
    private static void assertExpectedFailures(Map<String, Throwable> failures, int round) {
        Throwable login = failures.get(LOGIN);
        if (login != null) {
            assertThat(login).as("round %d: login", round).isInstanceOf(StaleLoginCredentialException.class);
        }
        Throwable revoke = failures.get(REVOKE);
        if (revoke != null) {
            assertThat(revoke).as("round %d: 解除", round).isInstanceOf(BusinessException.class);
            assertThat(((BusinessException) revoke).getCode()).as("round %d: 解除 %s", round, revoke).isEqualTo(409);
        }
    }

    private void moveAs(long userId, String subject) {
        authenticate(administrator());
        ExternalIdentityProvisionRequest request = new ExternalIdentityProvisionRequest();
        request.setUserId(userId);
        request.setSubject(subject);
        administratorOperations.runOrdinary(userId, () -> provisioningService.provision(providerId, request));
    }

    private void revokeAs(long link, long expectedUserId) {
        Authentication admin = administrator();
        authenticate(admin);
        administratorOperations.run(AccountSecurityEventType.EXTERNAL_IDENTITY_REVOKED, expectedUserId, false,
                "誤った利用者の訂正の試験", admin, new MockHttpServletRequest(),
                () -> provisioningService.revoke(providerId, link, expectedUserId),
                ExternalIdentityProvisioningService.Revoked::changed);
    }

    private void registerAs(Authentication login) {
        authenticate(login);
        persistentSessionService.register(new MockHttpServletRequest(), login);
    }

    private Authentication administrator() {
        SysUser admin = new SysUser();
        admin.setId(adminId);
        admin.setUsername("admin");
        admin.setRole("管理者");
        LoginUser principal = new LoginUser(admin, List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        return new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
    }

    /** {@code OidcLoginUserService} が照合を終えた主体（照合に使った登録を持つ）。 */
    private Authentication oidcLogin(long userId, long link, String subject) {
        SysUser user = sysUserMapper.selectById(userId);
        Instant issuedAt = Instant.now().minusSeconds(1);
        DefaultOidcUser oidcUser = new DefaultOidcUser(List.of(), new OidcIdToken("id-token", issuedAt,
                issuedAt.plusSeconds(300), Map.of("iss", issuer, "sub", subject)));
        OidcLoginUser principal = new OidcLoginUser(user, oidcUser,
                List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole())), false, link);
        return new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
    }

    private static void authenticate(Authentication authentication) {
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
    }

    /** 全ての task を同時に始め、task ごとの失敗を返す。30 秒で終わらなければ（lock 待ちの循環を含む）失敗にする。 */
    private static Map<String, Throwable> runTogether(Map<String, Runnable> tasks) throws InterruptedException {
        Map<String, Runnable> ordered = new LinkedHashMap<>(tasks);
        ExecutorService executor = Executors.newFixedThreadPool(ordered.size());
        CountDownLatch ready = new CountDownLatch(ordered.size());
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(ordered.size());
        Map<String, Throwable> failures = new ConcurrentHashMap<>();
        ordered.forEach((name, task) -> executor.submit(() -> {
            try {
                ready.countDown();
                start.await(10, TimeUnit.SECONDS);
                task.run();
            } catch (Throwable failure) {
                failures.put(name, failure);
            } finally {
                SecurityContextHolder.clearContext();
                done.countDown();
            }
        }));
        try {
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(done.await(30, TimeUnit.SECONDS)).as("lock 待ちが終わらない").isTrue();
        } finally {
            executor.shutdownNow();
        }
        return failures;
    }

    private long insertUser(String username) {
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, role, email, status, deleted_flag) "
                + "VALUES (?, 'admin123', '訂正の試験', '営業', ?, 1, 0)", username, username + "@ses.local");
        return jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    /** 解除済みの登録（承認した人は残る）。 */
    private long insertRevoked(long userId, String subject) {
        jdbcTemplate.update("INSERT INTO t_user_external_identity "
                        + "(tenant_id, user_id, provider_id, subject, linked_at, review_status, reviewed_at, reviewed_by, "
                        + "deleted_flag) VALUES ('default', ?, ?, ?, NOW(), 'REVOKED', NOW(), ?, 0)",
                userId, providerId, subject, adminId);
        return jdbcTemplate.queryForObject("SELECT id FROM t_user_external_identity WHERE provider_id = ? AND subject = ?",
                Long.class, providerId, subject);
    }

    private String reviewStatus(long link) {
        return jdbcTemplate.queryForObject("SELECT review_status FROM t_user_external_identity WHERE id = ?",
                String.class, link);
    }

    private long userOf(long link) {
        return jdbcTemplate.queryForObject("SELECT user_id FROM t_user_external_identity WHERE id = ?", Long.class, link);
    }

    private int activeSessions(long userId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_user_session WHERE user_id = ? AND revoked_at IS NULL",
                Integer.class, userId);
    }
}
