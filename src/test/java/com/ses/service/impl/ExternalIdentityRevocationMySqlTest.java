package com.ses.service.impl;

import com.ses.config.LoginUser;
import com.ses.config.OidcLoginUser;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.ExternalIdentityProvisioningService;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-AUTH-F2: 実 MySQL（InnoDB の行 lock）で、外部 ID の登録の解除が並んだ時に解除済み・監査1件へ収束し、照合を終えた OIDC の
 * login の session の登録と並んでも、有効な session が残らないこと（解除と session の登録は、どちらも利用者行 → 登録の行の順で lock する）。
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class ExternalIdentityRevocationMySqlTest {

    private static final int RACE_ROUNDS = 5;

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
    private PersistentSessionService persistentSessionService;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final String suffix = "oidc-revoke-mysql-" + System.nanoTime();
    private final String issuer = "https://idp.example.test/" + suffix;
    private long adminId;
    private long secondAdminId;
    private long providerId;

    @BeforeEach
    void setUp() {
        adminId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_user WHERE username = 'admin' AND deleted_flag = 0", Long.class);
        jdbcTemplate.update("INSERT INTO m_identity_provider "
                + "(tenant_id, provider_type, issuer_uri, client_id, enabled, deleted_flag) "
                + "VALUES ('default', 'OIDC', ?, ?, 1, 0)", issuer, suffix + "-client");
        providerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_identity_provider WHERE client_id = ?", Long.class, suffix + "-client");
        secondAdminId = insertUser(suffix + "-admin2", "管理者");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        List<Long> users = jdbcTemplate.queryForList("SELECT id FROM sys_user WHERE username LIKE ?", Long.class,
                suffix + "%");
        for (String subject : jdbcTemplate.queryForList(
                "SELECT subject FROM t_user_external_identity WHERE provider_id = ?", String.class, providerId)) {
            jdbcTemplate.update("DELETE FROM t_audit_log WHERE application_code = 'OIDC_BINDING_REVOKED' AND uri LIKE ?",
                    "%subjectSha256=" + sha256Hex(subject) + "%");
        }
        jdbcTemplate.update("DELETE FROM t_user_external_identity WHERE provider_id = ?", providerId);
        jdbcTemplate.update("DELETE FROM m_identity_provider WHERE id = ?", providerId);
        for (Long userId : users) {
            jdbcTemplate.update("DELETE FROM t_user_session WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM sys_user WHERE id = ?", userId);
        }
    }

    @Test
    void 並んだ二重の解除は解除済みと監査1件に収束しsessionを失効させる() throws Exception {
        long target = insertUser(suffix + "-double", "営業");
        String subject = suffix + "-sub-double";
        long link = insertApproved(target, subject);
        insertSession(target, suffix + "-double-session");

        Queue<Throwable> failures = runTogether(
                () -> revokeAs(adminId, "admin", link, target),
                () -> revokeAs(secondAdminId, suffix + "-admin2", link, target));

        assertThat(failures).isEmpty();
        assertThat(reviewStatus(link)).isEqualTo("REVOKED");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = "
                + "'OIDC_BINDING_REVOKED' AND uri LIKE ?", Integer.class, "%subjectSha256=" + sha256Hex(subject) + "%"))
                .as("変えた解除だけが必須監査を残す").isEqualTo(1);
        assertThat(activeSessions(target)).isZero();
    }

    @Test
    void 解除と照合を終えたOIDCのsessionの登録が並んでも有効なsessionは残らない() throws Exception {
        for (int round = 0; round < RACE_ROUNDS; round++) {
            long target = insertUser(suffix + "-race-" + round, "営業");
            long link = insertApproved(target, suffix + "-sub-race-" + round);
            Authentication login = oidcLogin(target, link, suffix + "-sub-race-" + round);

            Queue<Throwable> failures = runTogether(
                    () -> revokeAs(adminId, "admin", link, target),
                    () -> registerAs(login));

            assertThat(failures).as("round %d", round)
                    .allSatisfy(failure -> assertThat(failure).isInstanceOf(StaleLoginCredentialException.class));
            assertThat(reviewStatus(link)).as("round %d", round).isEqualTo("REVOKED");
            assertThat(activeSessions(target)).as("round %d: 解除の後に有効な session が残る", round).isZero();
        }
    }

    private void revokeAs(long operatorId, String username, long link, long target) {
        authenticate(administrator(operatorId, username));
        provisioningService.revoke(providerId, link, target);
    }

    private void registerAs(Authentication login) {
        authenticate(login);
        persistentSessionService.register(new MockHttpServletRequest(), login);
    }

    private Authentication administrator(long userId, String username) {
        SysUser admin = new SysUser();
        admin.setId(userId);
        admin.setUsername(username);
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

    private static Queue<Throwable> runTogether(Runnable first, Runnable second) throws InterruptedException {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        Queue<Throwable> failures = new ConcurrentLinkedQueue<>();
        for (Runnable task : List.of(first, second)) {
            executor.submit(() -> {
                try {
                    ready.countDown();
                    start.await(10, TimeUnit.SECONDS);
                    task.run();
                } catch (Throwable failure) {
                    failures.add(failure);
                } finally {
                    SecurityContextHolder.clearContext();
                    done.countDown();
                }
            });
        }
        try {
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(done.await(30, TimeUnit.SECONDS)).isTrue();
        } finally {
            executor.shutdownNow();
        }
        return failures;
    }

    private long insertUser(String username, String role) {
        jdbcTemplate.update("INSERT INTO sys_user (username, password, real_name, role, email, status, deleted_flag) "
                + "VALUES (?, 'admin123', '解除の試験', ?, ?, 1, 0)", username, role, username + "@ses.local");
        return jdbcTemplate.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    private long insertApproved(long userId, String subject) {
        jdbcTemplate.update("INSERT INTO t_user_external_identity "
                        + "(tenant_id, user_id, provider_id, subject, linked_at, review_status, reviewed_at, reviewed_by, "
                        + "deleted_flag) VALUES ('default', ?, ?, ?, NOW(), 'APPROVED', NOW(), ?, 0)",
                userId, providerId, subject, adminId);
        return jdbcTemplate.queryForObject("SELECT id FROM t_user_external_identity WHERE provider_id = ? AND subject = ?",
                Long.class, providerId, subject);
    }

    private void insertSession(long userId, String seed) {
        jdbcTemplate.update("INSERT INTO t_user_session (tenant_id, session_id_hash, user_id, issued_at, last_seen_at, "
                        + "idle_expires_at, expires_at, second_factor_pending, deleted_flag) "
                        + "VALUES ('default', ?, ?, NOW(), NOW(), DATE_ADD(NOW(), INTERVAL 30 MINUTE), "
                        + "DATE_ADD(NOW(), INTERVAL 12 HOUR), 0, 0)",
                sha256Hex(seed), userId);
    }

    private String reviewStatus(long link) {
        return jdbcTemplate.queryForObject("SELECT review_status FROM t_user_external_identity WHERE id = ?",
                String.class, link);
    }

    private int activeSessions(long userId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_user_session WHERE user_id = ? AND revoked_at IS NULL",
                Integer.class, userId);
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
