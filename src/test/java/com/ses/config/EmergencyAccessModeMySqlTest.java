package com.ses.config;

import com.ses.entity.SysUser;
import com.ses.mapper.BreakGlassIncidentMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserMfaMapper;
import com.ses.service.AuditLogService;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecurityNotifier;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ENT-AUTH-F1c P3-d: 配備の設定による緊急の入口を実 MySQL 8 で確かめる（H2 の {@code EmergencyAccessModeH2Test} の MySQL 版）。
 *
 * <ul>
 *   <li>54 文字の ticket は {@code t_break_glass_incident.incident_key}（{@code VARCHAR(64)}。接頭辞 {@code EMERGENCY:} を含めて64文字）に
 *       入り、55 文字は DB に届く前に起動を拒む（F1b P2-1）。</li>
 *   <li>設定を外した2つの task が同時に起動しても、incident を閉じる更新と必須の監査 {@code EMERGENCY_ACCESS_CLOSED} は1件だけ残る
 *       （F1b P2-2。後の task は行 lock を待ち、先の commit の後の更新が0行になって監査ごと rollback する）。どちらの task も起動を拒まない。</li>
 * </ul>
 *
 * <p>部品は試験の context の実物（mapper・監査・transaction・永続 session）で、prod の判定だけを {@link MockEnvironment} で与える。
 * 同時の起動は、各回で新しい ticket の入口を開いてから2つの task を同時に走らせ、それを数回くり返す。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("mysql")
@Testcontainers
class EmergencyAccessModeMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_emergency_access")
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

    private static final String TENANT = "default";
    private static final long WAIT_SECONDS = 60;
    private static final int RACE_ROUNDS = 5;
    private static final AtomicLong SEQUENCE = new AtomicLong(System.nanoTime() % 1_000_000_000L);

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ApplicationContext context;
    @Autowired
    private SysUserMapper sysUserMapper;

    private final Clock clock = Clock.system(ZoneId.of("Asia/Tokyo"));

    @Test
    void ticketが54文字なら実MySQLの表にincidentを書けて55文字は起動を拒む() {
        String emergency = emergencyAccount();
        String prefix = "F1c-" + SEQUENCE.incrementAndGet() + "-";
        String longest = prefix + "9".repeat(EmergencyAccessMode.MAX_TICKET_LENGTH - prefix.length());

        EmergencyAccessMode mode = mode(emergency, longest);
        mode.validateAtStartup();
        mode.openWhenReady();

        assertThat(jdbc.queryForObject("SELECT incident_key FROM t_break_glass_incident WHERE tenant_id = ? AND incident_key = ? "
                + "AND status = 'ACTIVE'", String.class, TENANT, EmergencyAccessMode.INCIDENT_KEY_PREFIX + longest)).hasSize(64);
        assertThat(audits(EmergencyAccessMode.AUDIT_CODE, "%ticket=" + longest + "&%")).isEqualTo(1);

        assertThatThrownBy(() -> mode(emergency, longest + "9").validateAtStartup()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("3〜54");
    }

    @Test
    void 設定を外した2つのtaskが同時に起動しても閉じるのは1件で必須の監査も1件() throws Exception {
        String emergency = emergencyAccount();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < RACE_ROUNDS; round++) {
                String ticket = "F1c-race-" + SEQUENCE.incrementAndGet();
                EmergencyAccessMode opener = mode(emergency, ticket);
                opener.validateAtStartup();
                opener.openWhenReady();
                assertThat(status(ticket)).isEqualTo("ACTIVE");

                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<Object>> tasks = new ArrayList<>();
                for (int task = 0; task < 2; task++) {
                    EmergencyAccessMode closer = mode(emergency, null);
                    closer.validateAtStartup();
                    tasks.add(pool.submit(() -> {
                        ready.countDown();
                        if (!start.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("同時の起動を始められません");
                        }
                        closer.openWhenReady();
                        return null;
                    }));
                }
                assertThat(ready.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
                start.countDown();
                for (Future<Object> task : tasks) {
                    // どちらの task も起動を拒まない（先に閉じられていれば、後の task は何もしない）
                    task.get(WAIT_SECONDS, TimeUnit.SECONDS);
                }

                assertThat(status(ticket)).as("round %d", round).isEqualTo("CLOSED");
                assertThat(jdbc.queryForObject("SELECT closed_at FROM t_break_glass_incident WHERE tenant_id = ? AND incident_key = ?",
                        LocalDateTime.class, TENANT, EmergencyAccessMode.INCIDENT_KEY_PREFIX + ticket)).isNotNull();
                assertThat(audits(EmergencyAccessMode.CLOSE_AUDIT_CODE, "%ticket=" + ticket + "&closed=restart%"))
                        .as("閉じる更新と必須の監査は1件だけ（round %d）", round).isEqualTo(1);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---------------------------------------------------------------- helper

    /** 認証アプリを登録済みの緊急の口座（設定の tenant の有効な管理者）。 */
    private String emergencyAccount() {
        long seq = SEQUENCE.incrementAndGet();
        SysUser user = SysUser.builder().tenantId(TENANT).username("f1c-emergency-" + seq).password("not-a-hash")
                .realName("緊急の口座").email("f1c-emergency-" + seq + "@example.com").role("管理者").status(1).build();
        sysUserMapper.insert(user);
        jdbc.update("INSERT INTO t_user_mfa (tenant_id, user_id, encrypted_totp_secret, secret_key_version, enabled_at, deleted_flag) "
                + "VALUES (?, ?, 'v1:f1c-mysql', 'v1', ?, 0)", TENANT, user.getId(), LocalDateTime.of(2026, 11, 1, 10, 0));
        return user.getUsername();
    }

    private EmergencyAccessMode mode(String emergency, String ticket) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("prod");
        if (ticket != null) {
            environment.setProperty(EmergencyAccessMode.TICKET_PROPERTY, ticket);
            environment.setProperty(EmergencyAccessMode.EXPIRES_AT_PROPERTY, OffsetDateTime.now(clock)
                    .withOffsetSameInstant(ZoneOffset.ofHours(9)).plus(Duration.ofHours(2)).withNano(0)
                    .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        }
        OidcSecurityProperties oidc = new OidcSecurityProperties();
        oidc.setTenantId(TENANT);
        oidc.setBreakGlassUsernames(Set.of(emergency));
        return new EmergencyAccessMode(environment, clock, fixed(oidc), context.getBeanProvider(SysUserMapper.class),
                context.getBeanProvider(BreakGlassIncidentMapper.class), context.getBeanProvider(AuditLogService.class),
                fixed((SecurityNotifier) null), context.getBeanProvider(PlatformTransactionManager.class),
                fixed((ProductionBootstrapMode) null), context.getBeanProvider(UserMfaMapper.class),
                context.getBeanProvider(PersistentSessionService.class));
    }

    private String status(String ticket) {
        return jdbc.queryForObject("SELECT status FROM t_break_glass_incident WHERE tenant_id = ? AND incident_key = ?", String.class,
                TENANT, EmergencyAccessMode.INCIDENT_KEY_PREFIX + ticket);
    }

    private int audits(String applicationCode, String uriPattern) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = ? AND uri LIKE ?", Integer.class,
                applicationCode, uriPattern);
        return count == null ? 0 : count;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> fixed(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        when(provider.getObject()).thenReturn(value);
        return provider;
    }
}
