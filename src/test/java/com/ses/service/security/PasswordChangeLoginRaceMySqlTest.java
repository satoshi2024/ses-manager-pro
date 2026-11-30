package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.SysUserService;
import com.ses.test.InnoDbRecordLockWaits;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-AUTH-A2（review P2-4・P3-13）: パスワードの変更と、照合を終えて session の登録の前に居る login の競合（実 MySQL の行 lock）。
 * <ul>
 *   <li>(a) 変更が先に利用者行を lock した時、待っていた登録は変更の commit の後に行を読み、古いパスワードとして拒否する。</li>
 *   <li>(a) 登録が先に commit した時、変更がその session を失効させる。</li>
 *   <li>(b) 同じ古いパスワードで照合した2つの変更は、片方だけが成立する。</li>
 * </ul>
 */
@SpringBootTest(properties = "app.security.oidc.local-login-enabled=true")
@ActiveProfiles("test")
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class PasswordChangeLoginRaceMySqlTest {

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

    private static final String OLD = "OldPassword2026x";
    private static final String NEW = "NewPassword2026x";

    @Autowired
    private SysUserService sysUserService;
    @Autowired
    private PersistentSessionService persistentSessionService;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 変更のcommitを待っていた古いパスワードのloginはsessionを登録できない() throws Exception {
        SysUser user = insertUser();
        LoginUser verified = verifiedLogin(user);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch changed = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        AtomicLong changeConnection = new AtomicLong();
        TransactionTemplate readCommitted = new TransactionTemplate(transactionManager);
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        try {
            Future<?> change = executor.submit(() -> readCommitted.executeWithoutResult(status -> {
                changeConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                sysUserService.changeOwnPassword(user.getId(), OLD, NEW, null, false);
                changed.countDown();
                await(commit);
            }));
            assertThat(changed.await(30, TimeUnit.SECONDS)).isTrue();
            Future<Boolean> login = executor.submit(() -> registers(verified));
            awaitUserRowWait(changeConnection.get(), login);
            commit.countDown();
            change.get(30, TimeUnit.SECONDS);

            assertThat(login.get(30, TimeUnit.SECONDS)).as("古いパスワードの login は登録できない").isFalse();
        } finally {
            commit.countDown();
            executor.shutdownNow();
        }
        assertThat(activeSessions(user)).isZero();
        // 対照: 新しいパスワードで照合した login は登録できる
        assertThat(registers(verifiedLogin(sysUserMapper.selectById(user.getId())))).isTrue();
        assertThat(activeSessions(user)).isEqualTo(1);
    }

    @Test
    void 変更より先に登録したsessionは変更が失効させる() {
        SysUser user = insertUser();
        assertThat(registers(verifiedLogin(user))).isTrue();

        sysUserService.changeOwnPassword(user.getId(), OLD, NEW, null, false);

        assertThat(activeSessions(user)).isZero();
        assertThat(jdbc.queryForList("SELECT revoke_reason FROM t_user_session WHERE user_id = ?", String.class,
                user.getId())).containsExactly("PASSWORD_CHANGED");
    }

    @Test
    void 同じ古いパスワードで照合した2つの変更は片方だけが成立する() throws Exception {
        SysUser user = insertUser();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Integer> first = executor.submit(() -> change(user, "FirstPassword2026x", start));
            Future<Integer> second = executor.submit(() -> change(user, "SecondPassword2026x", start));
            start.countDown();

            assertThat(List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
            String expected = first.get() == 200 ? "FirstPassword2026x" : "SecondPassword2026x";
            assertThat(sysUserMapper.selectById(user.getId()).getPassword()).isEqualTo(expected);
        } finally {
            executor.shutdownNow();
        }
    }

    /** 登録が、変更の transaction が持つ利用者行の lock を待つまで待つ。 */
    private void awaitUserRowWait(long blockerConnection, Future<?> waiter) {
        List<InnoDbRecordLockWaits.WaitEdge> edges = List.of();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (edges.isEmpty() && System.nanoTime() < deadline) {
            assertThat(waiter.isDone()).as("登録は変更の commit の前に終わらない").isFalse();
            edges = InnoDbRecordLockWaits.waitEdgesOwnedBy(jdbc, blockerConnection, "sys_user", null);
            if (edges.isEmpty()) {
                java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
            }
        }
        assertThat(edges).as("登録が利用者行の lock を待つ").isNotEmpty();
    }

    private int change(SysUser user, String newPassword, CountDownLatch start) {
        await(start);
        try {
            sysUserService.changeOwnPassword(user.getId(), OLD, newPassword, null, false);
            return 200;
        } catch (BusinessException e) {
            return e.getCode();
        }
    }

    /** 照合を終えた login（この時点の hash の指紋を持つ）。 */
    private static LoginUser verifiedLogin(SysUser user) {
        return LoginUser.forPasswordLogin(user, List.of(new SimpleGrantedAuthority("ROLE_営業")), "default");
    }

    private boolean registers(LoginUser principal) {
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(authentication);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/login");
        request.setSession(new MockHttpSession(null, "ent-auth-race-" + UUID.randomUUID()));
        try {
            persistentSessionService.register(request, authentication);
            return true;
        } catch (StaleLoginCredentialException e) {
            return false;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private int activeSessions(SysUser user) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM t_user_session WHERE user_id = ? AND revoked_at IS NULL",
                Integer.class, user.getId());
        return count == null ? 0 : count;
    }

    private SysUser insertUser() {
        SysUser user = new SysUser();
        user.setUsername("pwrace-" + UUID.randomUUID().toString().substring(0, 12));
        user.setPassword(OLD);
        user.setRealName("変更とloginの競合");
        user.setRole("営業");
        user.setStatus(1);
        sysUserMapper.insert(user);
        return sysUserMapper.selectById(user.getId());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
