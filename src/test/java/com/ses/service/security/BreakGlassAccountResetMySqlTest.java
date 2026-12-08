package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-BREAKGLASS-UI B2: 緊急の口座の登録し直しの並行（実 MySQL の行 lock）。lock の順は「対象の利用者行 → 申請の行 → 設定コードの行」。
 * <ul>
 *   <li>同じ口座への2つの申請は、対象の利用者行の lock で直列になり、承認待ちの申請は1つだけになる（MySQL の READ COMMITTED は
 *       該当の無い {@code FOR UPDATE} に gap lock を取らないため、申請の行の照会だけでは重複を防げない）。</li>
 *   <li>同じ申請への2つの承認は、片方だけが設定コードを発行する。</li>
 *   <li>承認と取消しが並んでも、片方だけが成立する（取消した申請から設定コードは出ない）。</li>
 * </ul>
 */
@SpringBootTest(properties = {"app.security.oidc.local-login-enabled=true",
        "app.security.oidc.break-glass-usernames=" + BreakGlassAccountResetMySqlTest.EMERGENCY,
        "app.security.mfa.encryption-key=mysql-test-mfa-encryption-key-000001"})
@ActiveProfiles("test")
@Tag("mysql")
@Testcontainers(disabledWithoutDocker = true)
class BreakGlassAccountResetMySqlTest {

    static final String EMERGENCY = "bgreset-emergency";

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
    private BreakGlassAccountResetService resetService;
    @Autowired
    private BreakGlassService breakGlassService;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void 同じ口座への2つの申請は並行しても承認待ちを1つだけ作る() throws Exception {
        Long emergency = emergency();
        Long opsA = administrator("a");
        Long opsB = administrator("b");

        List<Object> results = together(() -> outcome(() -> resetService.request(opsA, emergency, "端末の紛失", "CHG-A").getId()),
                () -> outcome(() -> resetService.request(opsB, emergency, "端末の紛失", "CHG-B").getId()));

        assertThat(results).filteredOn(Long.class::isInstance).hasSize(1);
        assertThat(results).contains("error.breakGlassReset.pending");
        assertThat(pendingResets(emergency)).isEqualTo(1);
        assertThat(resetCodes(emergency)).as("申請では出さない").isZero();
        closeAll(emergency, opsA);
    }

    @Test
    void 同じ申請への2つの承認は並行しても設定コードを1つだけ発行する() throws Exception {
        Long emergency = emergency();
        Long opsA = administrator("a");
        Long opsB = administrator("b");
        Long opsC = administrator("c");
        Long incident = withTenant(() -> resetService.request(opsA, emergency, "保持者の交代", "CHG-1").getId());

        List<Object> results = together(() -> outcome(() -> resetService.approve(opsB, "ops-b", incident, emergency).code()),
                () -> outcome(() -> resetService.approve(opsC, "ops-c", incident, emergency).code()));

        assertThat(results).filteredOn(result -> result instanceof String code && !code.startsWith("error.")).hasSize(1);
        assertThat(results).contains("error.breakGlassReset.notApprovable");
        assertThat(resetCodes(emergency)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM t_break_glass_incident WHERE id = ?", String.class, incident))
                .isEqualTo("CLOSED");
        // 一覧の行は、DATETIME の列（承認の時刻と発行の時刻はどちらも秒に丸める）でも発行の行を1つに決め、コードの状態を出す（review P3-3）
        var listed = withTenant(() -> breakGlassService.list(opsA, 1, 100)).getRecords().stream()
                .filter(row -> incident.equals(row.id())).findFirst().orElseThrow();
        assertThat(listed.status()).isEqualTo("ISSUED");
        assertThat(listed.codeState()).isEqualTo("UNUSED");
    }

    @Test
    void 承認と取消しが並んでも片方だけが成立し取消した申請からは設定コードが出ない() throws Exception {
        for (int round = 0; round < 3; round++) {
            Long emergency = emergency();
            Long opsA = administrator("a" + round);
            Long opsB = administrator("b" + round);
            String correlation = "CHG-" + round;
            Long incident = withTenant(() -> resetService.request(opsA, emergency, "端末の紛失", correlation).getId());

            List<Object> results = together(() -> outcome(() -> resetService.approve(opsB, "ops-b", incident, emergency).code()),
                    () -> outcome(() -> {
                        breakGlassService.close(opsA, incident);
                        return "CLOSED";
                    }));

            Object approved = results.get(0);
            Object closed = results.get(1);
            if ("CLOSED".equals(closed)) {
                assertThat(approved).isEqualTo("error.breakGlassReset.notApprovable");
                assertThat(resetCodes(emergency)).isZero();
                assertThat(jdbc.queryForObject("SELECT approved_by_1 FROM t_break_glass_incident WHERE id = ?", Long.class, incident))
                        .isNull();
            } else {
                assertThat(closed).isEqualTo("error.breakGlass.notClosable");
                assertThat(approved).isInstanceOf(String.class).asString().doesNotStartWith("error.");
                assertThat(resetCodes(emergency)).isEqualTo(1);
            }
        }
    }

    // ---------------------------------------------------------------- helper

    /** 緊急の口座（設定の名前の有効な管理者）。試験ごとに作り直す（名前は設定で1つのため、前の行は名前を変えて外す）。 */
    private Long emergency() {
        jdbc.update("UPDATE sys_user SET username = CONCAT('bgreset-old-', id) WHERE username = ?", EMERGENCY);
        return insert(EMERGENCY);
    }

    private Long administrator(String suffix) {
        return insert("bgreset-ops-" + suffix + "-" + UUID.randomUUID().toString().substring(0, 12));
    }

    private Long insert(String username) {
        SysUser user = new SysUser();
        user.setUsername(username);
        user.setPassword("Break-Glass-Reset-2026");
        user.setRealName("登録し直しの並行");
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        sysUserMapper.insert(user);
        return user.getId();
    }

    private int pendingResets(Long emergency) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_break_glass_incident WHERE status = 'PENDING' AND incident_key LIKE ?",
                Integer.class, "ACCOUNT\\_RESET:" + emergency + ":%");
    }

    private int resetCodes(Long emergency) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_user_activation WHERE user_id = ? AND purpose = 'BREAK_GLASS_RESET'",
                Integer.class, emergency);
    }

    private void closeAll(Long emergency, Long actor) {
        for (Long id : jdbc.queryForList("SELECT id FROM t_break_glass_incident WHERE status = 'PENDING' AND incident_key LIKE ?",
                Long.class, "ACCOUNT\\_RESET:" + emergency + ":%")) {
            withTenant(() -> {
                breakGlassService.close(actor, id);
                return null;
            });
        }
    }

    /** 成功した値か、拒否の message key。 */
    private static Object outcome(Callable<Object> action) {
        try {
            return withTenant(action);
        } catch (BusinessException e) {
            return e.getMessageKey();
        }
    }

    private static <T> T withTenant(Callable<T> action) {
        AccountingTenantContextHolder.setTenantId("default");
        try {
            return action.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            AccountingTenantContextHolder.clear();
        }
    }

    private static List<Object> together(Callable<Object> first, Callable<Object> second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> action : List.of(first, second)) {
                futures.add(executor.submit(() -> {
                    assertThat(start.await(30, TimeUnit.SECONDS)).isTrue();
                    return action.call();
                }));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }
}
