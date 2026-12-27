package com.ses.service.security;

import com.ses.test.SharedMySqlTestContainer;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.TotpUtil;
import com.ses.config.LoginUser;
import com.ses.config.MfaSecurityProperties;
import com.ses.dto.security.MfaSetupResponse;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.SysUserService;
import com.ses.test.InnoDbRecordLockWaits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ENT-AUTH-D B・A4: 第二要素の保存の並行（実 MySQL）。
 * <ul>
 *   <li>登録の途中の切替え（pending の CAS）は、同じ pending の2つの確認の片方だけが成立する。作り直した後の古い確認は成立しない。</li>
 *   <li>回復コードは、並行して使っても1回だけ成立する。TOTP の同じ区切りも1回だけ。</li>
 *   <li>旧い形式の書き直し（CAS）は、並行する登録し直しを上書きしない。</li>
 *   <li>第二要素の完了は、利用者行の lock の下でパスワードの変更と直列になり、先に変更が commit すれば成立しない。</li>
 *   <li>設定コードは、並行して使っても1回だけ成立し、取消し・再発行と並んでも片方だけが成立する。節流の先払いは上限の回数だけ
 *       （ENT-AUTH-E。長い窓・停止の解除も同じ本人の行の lock で直列になる）。</li>
 * </ul>
 */
@SpringBootTest(properties = {"app.security.oidc.local-login-enabled=true",
        "app.security.mfa.encryption-key=mysql-test-mfa-encryption-key-000001",
        "app.security.login-throttle.account-per-source=10"})
@ActiveProfiles("test")
@Tag("mysql")
@Import(SecondFactorStorageMySqlTest.ClockConfiguration.class)
class SecondFactorStorageMySqlTest {

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        SharedMySqlTestContainer.registerMigratedDatabase(registry, "second_factor_storage");
    }

    private static final TestClock CLOCK = new TestClock();
    private static final String OLD = "OldPassword2026x";
    private static final String NEW = "NewPassword2026x";

    @TestConfiguration
    static class ClockConfiguration {
        @Bean
        @Primary
        Clock secondFactorMySqlTestClock() {
            return CLOCK;
        }

        /** 一般の local の利用者（次の batch で判定の部品が返す値）。 */
        @Bean
        @Primary
        MfaRequirementPolicy localUserRequirementPolicy() {
            return authentication -> MfaRequirementPolicy.Requirement.LOCAL_USER;
        }
    }

    private static final class TestClock extends Clock {
        private volatile Instant instant = Instant.now();

        @Override
        public ZoneId getZone() {
            return ZoneId.systemDefault();
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }
    }

    @Autowired
    private MfaService mfaService;
    @Autowired
    private MfaAttemptService mfaAttemptService;
    @Autowired
    private com.ses.config.CustomUserDetailsService userDetailsService;
    @Autowired
    private AccountLockService accountLockService;
    @Autowired
    private com.ses.mapper.AccountSecurityEventMapper eventMapper;
    @Autowired
    private com.ses.mapper.LoginKnownSourceMapper knownSourceMapper;
    @Autowired
    private com.ses.mapper.UserActivationMapper activationMapper;
    @Autowired
    private com.ses.mapper.LoginThrottleMapper throttleMapper;
    @Autowired
    private UserActivationService activationService;
    @Autowired
    private LoginThrottle loginThrottle;
    @Autowired
    private MfaSecurityProperties mfaProperties;
    @Autowired
    private SysUserService sysUserService;
    @Autowired
    private PersistentSessionService persistentSessionService;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private com.ses.mapper.UserMfaMapper userMfaMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private AdministratorOperationService administratorOperations;
    @Autowired
    private com.ses.service.NotificationService notificationService;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 同じ登録の確認は並行しても片方だけが切り替え作り直した後の古い確認は成立しない() throws Exception {
        SysUser user = insertUser();
        MfaSetupResponse setup = mfaService.setup(user.getId());
        String code = currentCode(setup.secret());
        List<Object> results = together(() -> enable(user, code), () -> enable(user, code));
        assertThat(results.stream().filter(Boolean.TRUE::equals)).hasSize(1);
        Map<String, Object> row = mfaRow(user);
        assertThat(row.get("pending_totp_secret")).isNull();
        assertThat(row.get("enabled_at")).isNotNull();
        assertThat(availableCodes(user)).as("回復コードは成立した側の10個だけ").isEqualTo(mfaProperties.getRecoveryCodeCount());

        MfaSetupResponse stale = mfaService.setup(user.getId());
        MfaSetupResponse latest = mfaService.setup(user.getId());
        assertThat(mfaService.isConfigured(user.getId())).isTrue();
        assertThat(enable(user, nextCode(stale.secret()))).isEqualTo(false);
        assertThat(enable(user, currentCode(latest.secret()))).isEqualTo(true);
    }

    @Test
    void 回復コードは並行して使っても1回だけ成立し監査も1件だけ残る() throws Exception {
        SysUser user = insertUser();
        MfaSetupResponse setup = mfaService.setup(user.getId());
        List<String> codes = mfaService.enable(user.getId(), currentCode(setup.secret()), change(user)).recoveryCodes();
        Callable<Object> use = () -> mfaService.authenticate(user.getId(), codes.get(0));
        List<Object> results = together(use, use);
        assertThat(results).containsExactlyInAnyOrder(MfaVerification.RECOVERY_CODE, MfaVerification.REJECTED);
        assertThat(availableCodes(user)).isEqualTo(codes.size() - 1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE username = ? "
                + "AND application_code = 'MFA_RECOVERY_CODE_USED'", Integer.class, user.getUsername())).isEqualTo(1);
        // 対照: 別の code は使える
        assertThat(mfaService.authenticate(user.getId(), codes.get(1))).isEqualTo(MfaVerification.RECOVERY_CODE);
    }

    @Test
    void 同じ確認コードは並行して使っても1回だけ成立する() throws Exception {
        SysUser user = insertUser();
        MfaSetupResponse setup = mfaService.setup(user.getId());
        mfaService.enable(user.getId(), currentCode(setup.secret()), change(user));
        String code = nextCode(setup.secret());
        Callable<Object> use = () -> mfaService.authenticate(user.getId(), code);
        assertThat(together(use, use)).containsExactlyInAnyOrder(MfaVerification.TOTP, MfaVerification.REJECTED);
    }

    @Test
    void 書き直しのCASは読んだ後に登録し直された値を上書きしない() {
        SysUser user = insertUser();
        MfaSetupResponse setup = mfaService.setup(user.getId());
        mfaService.enable(user.getId(), currentCode(setup.secret()), change(user));
        Map<String, Object> before = mfaRow(user);
        MfaSetupResponse again = mfaService.setup(user.getId());
        mfaService.enable(user.getId(), nextCode(again.secret()), change(user));
        Map<String, Object> after = mfaRow(user);
        Long id = ((Number) before.get("id")).longValue();
        assertThat(userMfaMapper.rewriteSecret(id, (String) before.get("encrypted_totp_secret"), "a1:v1:stale:stale", "v1"))
                .isZero();
        assertThat(mfaRow(user).get("encrypted_totp_secret")).isEqualTo(after.get("encrypted_totp_secret"));
        assertThat(userMfaMapper.rewriteSecret(id, (String) after.get("encrypted_totp_secret"),
                (String) after.get("encrypted_totp_secret"), "v1")).isEqualTo(1);
    }

    @Test
    void パスワードの変更のcommitを待っていた第二要素の完了は成立しない() throws Exception {
        SysUser user = insertUser();
        LoginUser principal = LoginUser.forPasswordLogin(user, List.of(new SimpleGrantedAuthority("ROLE_営業")), "default");
        MockHttpSession session = firstFactor(principal, user.getId());
        assertThat(activeSessions(user)).as("第二要素の前は数えない").isZero();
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
            Future<Boolean> completion = executor.submit(() -> completes(principal, session));
            awaitUserRowWait(changeConnection.get(), completion);
            commit.countDown();
            change.get(30, TimeUnit.SECONDS);
            assertThat(completion.get(30, TimeUnit.SECONDS)).as("失効した第二要素の前の行は成立しない").isFalse();
        } finally {
            commit.countDown();
            executor.shutdownNow();
        }
        assertThat(activeSessions(user)).isZero();

        // 対照: 変更が無ければ、第二要素の完了で数えるようになる（2回目の完了は成立しない）
        SysUser current = sysUserMapper.selectById(user.getId());
        LoginUser again = LoginUser.forPasswordLogin(current, List.of(new SimpleGrantedAuthority("ROLE_営業")), "default");
        MockHttpSession fresh = firstFactor(again, user.getId());
        assertThat(completes(again, fresh)).isTrue();
        assertThat(activeSessions(user)).isEqualTo(1);
        assertThat(completes(again, fresh)).isFalse();
    }

    @Test
    void 期限を過ぎた第二要素の前の行は成立しない() {
        SysUser user = insertUser();
        LoginUser principal = LoginUser.forPasswordLogin(user, List.of(new SimpleGrantedAuthority("ROLE_営業")), "default");
        MockHttpSession session = firstFactor(principal, user.getId());
        CLOCK.advance(SecondFactorPending.LIFETIME.plusSeconds(1));
        assertThat(completes(principal, session)).isFalse();
        assertThat(activeSessions(user)).isZero();
    }

    @Test
    void 登録の無い利用者の確認と期限切れの登録は成立しない() {
        SysUser user = insertUser();
        assertThat(mfaService.authenticate(user.getId(), "123456")).isEqualTo(MfaVerification.REJECTED);
        MfaSetupResponse setup = mfaService.setup(user.getId());
        assertThat(mfaService.authenticate(user.getId(), currentCode(setup.secret()))).isEqualTo(MfaVerification.REJECTED);
        CLOCK.advance(Duration.ofMinutes(30).plusSeconds(1));
        assertThatThrownBy(() -> mfaService.enable(user.getId(), currentCode(setup.secret()), change(user)))
                .isInstanceOf(BusinessException.class).hasMessage("error.mfa.setupExpired");
    }

    /** ENT-AUTH-D2 B3: 登録の由来と日時は、切替えと同じ文で書き、管理者の解除の後の登録にも残る。 */
    @Test
    void 登録の由来と日時を切替えと解除で記録する() {
        SysUser user = insertUser();
        mfaService.enable(user.getId(), currentCode(mfaService.setup(user.getId()).secret()), change(user));
        assertThat(mfaRow(user).get("enrollment_origin")).isEqualTo("INITIAL");
        assertThat(mfaRow(user).get("enrollment_origin_at")).isEqualTo(mfaRow(user).get("enabled_at"));
        mfaService.enable(user.getId(), nextCode(mfaService.setup(user.getId()).secret()), new MfaChangeContext(user.getUsername(),
                "MFA_ENABLED", MfaEvidenceMethod.RECOVERY_CODE, "mysql-session-hash"));
        assertThat(mfaRow(user).get("enrollment_origin")).isEqualTo("RECOVERY_CODE");
        assertThat(mfaService.restrictedUntil(user.getId())).isNotNull();
        mfaService.reset(user.getId(), "MFA_RESET_BY_ADMIN");
        assertThat(mfaRow(user).get("enrollment_origin")).isEqualTo("ADMIN_RESET");
        assertThat(mfaRow(user).get("enrollment_origin_at")).isNotNull();
        mfaService.enable(user.getId(), nextCode(mfaService.setup(user.getId()).secret()), change(user));
        assertThat(mfaRow(user).get("enrollment_origin")).isEqualTo("ADMIN_RESET");
        assertThat(mfaService.restrictedUntil(user.getId())).isNull();
    }

    /** ENT-AUTH-D2 B4: 試行は照合の前に払う。同じ本人の並行する試行は、上限の回数だけが払える（最初の試行が並んでも同じ）。 */
    @Test
    void 並行する試行は上限の回数だけ払え成功で戻り別の利用者の最初の試行とdeadlockしない() throws Exception {
        int limit = mfaProperties.getMaxAttempts();
        for (int round = 0; round < 5; round++) {
            List<SysUser> users = List.of(insertUser(), insertUser(), insertUser());
            int perUser = limit + 5;
            ExecutorService executor = Executors.newFixedThreadPool(users.size() * perUser);
            CountDownLatch start = new CountDownLatch(1);
            try {
                Map<Long, List<Future<Boolean>>> attempts = new java.util.LinkedHashMap<>();
                for (int i = 0; i < perUser; i++) {
                    int number = i;
                    for (SysUser user : users) {
                        attempts.computeIfAbsent(user.getId(), id -> new ArrayList<>()).add(executor.submit(() -> {
                            await(start);
                            return reserves(user.getId(), "192.0.2." + number);
                        }));
                    }
                }
                start.countDown();
                for (Map.Entry<Long, List<Future<Boolean>>> entry : attempts.entrySet()) {
                    int paid = 0;
                    for (Future<Boolean> attempt : entry.getValue()) {
                        paid += attempt.get(60, TimeUnit.SECONDS) ? 1 : 0;
                    }
                    assertThat(paid).as("払えた試行").isEqualTo(limit);
                }
            } finally {
                start.countDown();
                executor.shutdownNow();
            }
            SysUser user = users.get(0);
            assertThat(reserves(user.getId(), "192.0.2.200")).as("止まっている間").isFalse();
            mfaAttemptService.recordSuccess(user.getId(), attempt("192.0.2.200"));
            assertThat(reserves(user.getId(), "192.0.2.200")).as("成功で、払った分と止めた期限が戻る").isTrue();
        }
    }

    /** 失敗の計数（session・送信元ごとの行の作成）が並んでも、deadlock せず全て数える。 */
    @Test
    void 並行する失敗は全て数える() throws Exception {
        SysUser user = insertUser();
        assertThat(reserves(user.getId(), "192.0.2.1")).isTrue();
        ExecutorService executor = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> failures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                failures.add(executor.submit(() -> {
                    await(start);
                    mfaAttemptService.recordFailure(user.getId(), attempt("192.0.2.1"));
                }));
            }
            start.countDown();
            for (Future<?> failure : failures) {
                failure.get(60, TimeUnit.SECONDS);
            }
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT MAX(failed_count) FROM t_mfa_attempt_guard WHERE user_id = ?", Integer.class,
                user.getId())).as("同じ送信元の4回の失敗").isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_mfa_attempt_guard WHERE user_id = ?", Integer.class, user.getId()))
                .as("本人1行・送信元1行・session 4行").isEqualTo(6);
    }

    // ---------------------------------------------------------------- ENT-AUTH-E

    /** 設定コードの二重使用: 片方だけが成立し、パスワード・認証アプリ・回復コードは成立した側のものになる。 */
    @Test
    void 設定コードは並行して使っても1回だけ成立する() throws Exception {
        for (int round = 0; round < 5; round++) {
            SysUser user = insertUser();
            String code = issue(user);
            String secret = activationService.prepareAuthenticator(code).secret();
            String confirmation = nextCode(secret);
            List<Object> results = together(() -> completes(code, "First-Horse-2026", confirmation),
                    () -> completes(code, "Second-Horse-2026", confirmation));
            assertThat(results).containsExactlyInAnyOrder("OK", "error.activation.invalid");
            assertThat(sysUserMapper.selectById(user.getId()).getPassword())
                    .isEqualTo("OK".equals(results.get(0)) ? "First-Horse-2026" : "Second-Horse-2026");
            assertThat(availableCodes(user)).isEqualTo(mfaProperties.getRecoveryCodeCount());
            assertThat(activationRow(user).get("closed_reason")).isEqualTo("CONSUMED");
            assertThat(activationRow(user).get("active_purpose")).isNull();
            assertThat(activationRow(user).get("pending_totp_secret")).isNull();
        }
    }

    /** 使用と並ぶ取消し・再発行: 使用が先なら後の操作は成立せず、後の操作が先なら使用は成立しない（どちらも片方だけ）。 */
    @Test
    void 設定コードの使用と並ぶ取消しと再発行は片方だけが成立する() throws Exception {
        for (int round = 0; round < 6; round++) {
            boolean reissue = round % 2 == 0;
            SysUser user = insertUser();
            String code = issue(user);
            String secret = activationService.prepareAuthenticator(code).secret();
            String confirmation = nextCode(secret);
            List<Object> results = together(() -> completes(code, "First-Horse-2026", confirmation), () -> {
                try {
                    return reissue ? (Object) issue(user).length()
                            : activationService.revoke(user.getId(), "admin", user.getId(), UserActivationPurpose.INITIAL);
                } catch (BusinessException e) {
                    return e.getMessage();
                }
            });
            boolean used = "OK".equals(results.get(0));
            if (!used) {
                assertThat(results.get(0)).isEqualTo("error.activation.invalid");
                assertThat(mfaService.isConfigured(user.getId())).isFalse();
                assertThat(sysUserMapper.selectById(user.getId()).getPassword()).isEqualTo(OLD);
            }
            assertThat(results.get(1)).isEqualTo(reissue ? used ? "error.activation.alreadyEnrolled" : (Object) 39 : !used);
        }
    }

    /** 1人の1つの目的に有効なコードは1つ（並行する発行でも、後のものだけが有効）。 */
    @Test
    void 並行する発行でも有効なコードは1つだけになる() throws Exception {
        SysUser user = insertUser();
        List<Object> codes = together(() -> issue(user), () -> issue(user));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_activation WHERE user_id = ? AND active_purpose = 'INITIAL'",
                Integer.class, user.getId())).isEqualTo(1);
        assertThat(codes.stream().filter(code -> {
            try {
                return activationService.inspect((String) code) != null;
            } catch (BusinessException invalid) {
                return false;
            }
        })).hasSize(1);
    }

    /** 節流の先払い: 並行しても上限の回数だけが払え、deadlock しない（最初の試行が並んでも同じ）。成功で口座の分が戻る。 */
    @Test
    void 並行するloginの試行は上限の回数だけ払え成功で戻る() throws Exception {
        for (int round = 0; round < 5; round++) {
            String account = "throttle-" + UUID.randomUUID();
            MockHttpServletRequest request = attempt("198.51.100." + round);
            ExecutorService executor = Executors.newFixedThreadPool(16);
            CountDownLatch start = new CountDownLatch(1);
            try {
                List<Future<Boolean>> attempts = new ArrayList<>();
                for (int i = 0; i < 16; i++) {
                    attempts.add(executor.submit(() -> {
                        await(start);
                        return loginThrottle.tryAcquire(LoginThrottle.Kind.LOGIN, account, request);
                    }));
                }
                start.countDown();
                int paid = 0;
                for (Future<Boolean> attempt : attempts) {
                    paid += attempt.get(60, TimeUnit.SECONDS) ? 1 : 0;
                }
                assertThat(paid).isEqualTo(10);
            } finally {
                start.countDown();
                executor.shutdownNow();
            }
            assertThat(loginThrottle.tryAcquire(LoginThrottle.Kind.LOGIN, account, request)).isFalse();
            loginThrottle.succeed(LoginThrottle.Kind.LOGIN, account, request);
            assertThat(loginThrottle.tryAcquire(LoginThrottle.Kind.LOGIN, account, request)).isTrue();
        }
    }

    /** 停止と解除: 解除は、数えている試行の commit を待ち、その結果の停止も消す（停止の途中に割り込んで消し損ねない）。 */
    @Test
    void 解除は数えている試行のcommitを待ってその停止も消す() throws Exception {
        SysUser user = insertUser();
        assertThat(reserves(user.getId(), "192.0.2.1")).isTrue();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch counted = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        AtomicLong counting = new AtomicLong();
        try {
            Future<?> stop = executor.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                counting.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                jdbc.queryForList("SELECT id FROM t_mfa_attempt_guard WHERE user_id = ? FOR UPDATE", user.getId());
                jdbc.update("UPDATE t_mfa_attempt_guard SET failed_count = 5, long_failed_count = 20, locked_until = ? "
                        + "WHERE user_id = ?", java.time.LocalDateTime.now(CLOCK).plusHours(24), user.getId());
                counted.countDown();
                await(commit);
            }));
            assertThat(counted.await(30, TimeUnit.SECONDS)).isTrue();
            Future<?> release = executor.submit(() -> mfaAttemptService.release(user.getId()));
            List<InnoDbRecordLockWaits.WaitEdge> edges = List.of();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (edges.isEmpty() && System.nanoTime() < deadline) {
                assertThat(release.isDone()).isFalse();
                edges = InnoDbRecordLockWaits.waitEdgesOwnedBy(jdbc, counting.get(), "t_mfa_attempt_guard", null);
                java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
            }
            assertThat(edges).as("解除が行の lock を待つ").isNotEmpty();
            commit.countDown();
            stop.get(30, TimeUnit.SECONDS);
            release.get(30, TimeUnit.SECONDS);
        } finally {
            commit.countDown();
            executor.shutdownNow();
        }
        assertThat(mfaAttemptService.lockedUntil(user.getId())).isNull();
        assertThat(reserves(user.getId(), "192.0.2.1")).isTrue();
    }

    // ---------------------------------------------------------------- ENT-AUTH-E2

    /** P2-3: 本番の照合順序は、アクセントと見えない文字を区別しない。それだけで一致した行を、入力された名前の利用者としない。 */
    @Test
    void 照合順序だけで一致する名前は別の利用者として扱う() {
        SysUser user = insertUser();
        String accented = user.getUsername().replace("sfrace", "sfrac\u00e9");
        assertThat(sysUserMapper.selectByUsername(accented)).as("照合順序では一致する").isNotNull();
        assertThatThrownBy(() -> userDetailsService.loadUserByUsername(accented))
                .isInstanceOf(org.springframework.security.core.userdetails.UsernameNotFoundException.class);
        accountLockService.onLoginFailure(accented);
        assertThat(sysUserMapper.selectById(user.getId()).getFailedCount()).isZero();
        assertThat(userDetailsService.loadUserByUsername(user.getUsername().toUpperCase()).getUsername()).isEqualTo(user.getUsername());
        accountLockService.onLoginFailure(user.getUsername().toUpperCase());
        assertThat(sysUserMapper.selectById(user.getId()).getFailedCount()).isEqualTo(1);
    }

    /** P3-12: 冷却の照会（他人による・24時間以内の・冷却の種類だけ）。 */
    @Test
    void 冷却の照会は他人による24時間以内の冷却の種類だけを数える() {
        SysUser user = insertUser();
        java.time.LocalDateTime now = java.time.LocalDateTime.now(CLOCK);
        List<String> types = AccountSecurityEventType.coolingTypes();
        eventMapper.insert("default", user.getId(), "LOGIN_STOP_RELEASED", 1L, null, 0, now);
        eventMapper.insert("default", user.getId(), "ROLE_CHANGED", user.getId(), null, 0, now);
        eventMapper.insert("default", user.getId(), "ROLE_CHANGED", 1L, null, 1, now);
        eventMapper.insert("default", user.getId(), "ROLE_CHANGED", 1L, null, 0, now.minusHours(25));
        eventMapper.insert("other", user.getId(), "ROLE_CHANGED", 1L, null, 0, now);
        assertThat(eventMapper.countChangesByOthers("default", user.getId(), now.minusHours(24), types)).isZero();
        eventMapper.insert("default", user.getId(), "EXTERNAL_IDENTITY_LINKED", 1L, "理由", 0, now);
        eventMapper.insert("default", user.getId(), "ACTIVATION_COMPLETED", null, null, 0, now);
        assertThat(eventMapper.countChangesByOthers("default", user.getId(), now.minusHours(24), types)).isEqualTo(2);
        assertThat(eventMapper.selectLatestAt("default", user.getId(), "EXTERNAL_IDENTITY_LINKED")).isNotNull();
        assertThat(eventMapper.selectLatestAt("default", user.getId(), "USERNAME_CHANGED")).isNull();
    }

    /** 掃除は、期間を過ぎた行を指定の件数までだけ消す（有効な設定コードは消さない）。 */
    @Test
    void 掃除は期間を過ぎた行を件数を限って消す() {
        SysUser user = insertUser();
        java.time.LocalDateTime now = java.time.LocalDateTime.now(CLOCK);
        for (int i = 0; i < 3; i++) {
            eventMapper.insert("default", user.getId(), "ROLE_CHANGED", 1L, null, 0, now.minusDays(500));
            knownSourceMapper.insert("default", user.getId(), UUID.randomUUID().toString().replace("-", "").repeat(2), now.minusDays(500));
        }
        assertThat(eventMapper.purge(now.minusDays(400), 2)).isEqualTo(2);
        assertThat(eventMapper.purge(now.minusDays(400), 2)).isEqualTo(1);
        assertThat(knownSourceMapper.purge(now.minusDays(400), 1000)).isEqualTo(3);
        String code = issue(user);
        activationService.revoke(user.getId(), "admin", user.getId(), UserActivationPurpose.INITIAL);
        jdbc.update("UPDATE t_user_activation SET closed_at = ? WHERE user_id = ?", now.minusDays(500), user.getId());
        String active = issue(user);
        assertThat(activationMapper.purge(now.minusDays(400), 1000)).isEqualTo(1);
        assertThat(activationService.inspect(active).username()).isEqualTo(user.getUsername());
        assertThat(code).isNotEqualTo(active);
        assertThat(throttleMapper.purge(now.plusDays(1), 1)).isBetween(0, 1);
    }

    /** 端末の cookie の版は、登録し直しと失効で進む。 */
    @Test
    void 端末の版は登録し直しと失効で進み解除の後は無い() {
        SysUser user = insertUser();
        assertThat(userMfaMapper.selectDeviceGeneration("default", user.getId())).isNull();
        mfaService.enable(user.getId(), currentCode(mfaService.setup(user.getId()).secret()), change(user));
        int first = userMfaMapper.selectDeviceGeneration("default", user.getId());
        loginThrottle.forgetTrust(user.getId());
        assertThat(userMfaMapper.selectDeviceGeneration("default", user.getId())).isEqualTo(first + 1);
        mfaService.enable(user.getId(), nextCode(mfaService.setup(user.getId()).secret()), change(user));
        assertThat(userMfaMapper.selectDeviceGeneration("default", user.getId())).as("登録し直しの切替えと、端末・送信元の失効")
                .isEqualTo(first + 3);
        mfaService.reset(user.getId(), "MFA_RESET_BY_ADMIN");
        assertThat(userMfaMapper.selectDeviceGeneration("default", user.getId())).isNull();
    }

    /**
     * #1527: 覚えた端末の login と、並んだ取り消し・ロールの変更。取り消しが先なら login は確認コードへ戻り、login が先なら取り消しの後の失効が
     * その session を見る。
     */
    @Test
    void 覚えた端末のloginは並んだ取り消しとロールの変更のcommitを待って省略をやめる() throws Exception {
        for (boolean roleChange : new boolean[]{true, false}) {
            SysUser user = insertUser();
            mfaService.enable(user.getId(), currentCode(mfaService.setup(user.getId()).secret()), change(user));
            int generation = loginThrottle.deviceGeneration(user.getId());
            LoginUser principal = LoginUser.forPasswordLogin(user, List.of(new SimpleGrantedAuthority("ROLE_営業")), "default");
            List<Object> results = whileHolding(() -> {
                if (roleChange) {
                    jdbc.update("UPDATE sys_user SET role = 'HR' WHERE id = ?", user.getId());
                }
                loginThrottle.forgetDevices(user.getId());
            }, roleChange ? "sys_user" : "t_user_mfa", () -> remembered(principal, generation));
            assertThat(results).as("ロールの変更=%s", roleChange).containsExactly(false);
            assertThat(activeSessions(user)).isZero();
            // 対照: 今の版とロールなら登録し、上限に数える
            SysUser current = sysUserMapper.selectById(user.getId());
            LoginUser again = LoginUser.forPasswordLogin(current, List.of(new SimpleGrantedAuthority("ROLE_営業")), "default");
            assertThat(remembered(again, loginThrottle.deviceGeneration(user.getId()))).isTrue();
            assertThat(activeSessions(user)).isEqualTo(1);
        }

        SysUser user = insertUser();
        mfaService.enable(user.getId(), currentCode(mfaService.setup(user.getId()).secret()), change(user));
        int generation = loginThrottle.deviceGeneration(user.getId());
        LoginUser principal = LoginUser.forPasswordLogin(user, List.of(new SimpleGrantedAuthority("ROLE_営業")), "default");
        whileHolding(() -> assertThat(remembered(principal, generation)).isTrue(), "t_user_mfa", () -> {
            loginThrottle.forgetDevices(user.getId());
            persistentSessionService.revokeAllForUser(user.getId(), "USER_REVOKED_ALL");
            return true;
        });
        assertThat(activeSessions(user)).as("login が先なら、取り消しの後の失効がその session を見る").isZero();
        assertThat(remembered(principal, generation)).isFalse();
    }

    private boolean remembered(LoginUser principal, int generation) {
        return withRequest(principal, new MockHttpSession(null, "ent-auth-sf-" + UUID.randomUUID()), request ->
                persistentSessionService.registerRememberedDevice(request, SecurityContextHolder.getContext().getAuthentication(),
                        generation));
    }

    /** {@code holder} の transaction を commit の前で止め、{@code waiter} が {@code table} の行の lock を待つのを見てから commit する。 */
    private List<Object> whileHolding(Runnable holder, String table, Callable<Object> waiter) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        AtomicLong connection = new AtomicLong();
        TransactionTemplate readCommitted = new TransactionTemplate(transactionManager);
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        try {
            Future<?> first = executor.submit(() -> readCommitted.executeWithoutResult(status -> {
                connection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                holder.run();
                held.countDown();
                await(commit);
            }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
            Future<Object> second = executor.submit(waiter);
            awaitRowWait(connection.get(), second, table);
            commit.countDown();
            first.get(30, TimeUnit.SECONDS);
            return List.of(second.get(30, TimeUnit.SECONDS));
        } finally {
            commit.countDown();
            executor.shutdownNow();
        }
    }

    // ---------------------------------------------------------------- ENT-AUTH-E3

    /**
     * P2-B: 管理者の操作の通知（savepoint）で deadlock になったら、操作全体が失敗する。MySQL は transaction 全体を戻すため、握ると「成功した」と
     * 答えたまま、操作・記録・必須監査が全て消える。
     */
    @Test
    void 通知のsavepointの中のdeadlockは操作全体を失敗させる() throws Exception {
        SysUser operator = insertUser();
        SysUser target = insertUser();
        java.time.LocalDateTime at = java.time.LocalDateTime.now(CLOCK);
        String dedupeKey = "SECURITY:ACCOUNT_ROLE_CHANGED:" + at + ":" + target.getId();
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                (LoginUser) userDetailsService.loadUserByUsername(operator.getUsername()), null, List.of());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/users");
        request.getSession(true).setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(operator.getId(), "default", MfaEvidenceMethod.TOTP, CLOCK.instant()));
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch changed = new CountDownLatch(1);
        CountDownLatch prepared = new CountDownLatch(1);
        try {
            Future<Object> operation = executor.submit(() -> administratorOperations.run(AccountSecurityEventType.ROLE_CHANGED,
                    target.getId(), true, "試験", authentication, request, () -> {
                        jdbc.update("UPDATE sys_user SET real_name = '操作' WHERE id = ?", target.getId());
                        changed.countDown();
                        await(prepared);
                        return true;
                    }));
            Future<?> rival = executor.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                await(changed);
                // 重い transaction にして、deadlock の時に操作の側が取り消されるようにする
                for (int i = 0; i < 200; i++) {
                    jdbc.update("INSERT INTO t_login_known_source (tenant_id, user_id, source_hash, last_success_at) "
                            + "VALUES ('default', ?, ?, ?)", operator.getId(), String.format("%064d", i), at);
                }
                com.ses.service.accounting.AccountingTenantContextHolder.runWithTenant("default", () ->
                        notificationService.publishToUserAndGetOutboxIdWithoutDispatch(target.getId(), "ACCOUNT_SECURITY", "先", "先",
                                null, dedupeKey, null));
                prepared.countDown();
                jdbc.update("UPDATE sys_user SET real_name = '競合' WHERE id = ?", target.getId());
            }));
            rival.get(60, TimeUnit.SECONDS);
            assertThatThrownBy(() -> operation.get(60, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(org.springframework.dao.PessimisticLockingFailureException.class);
        } finally {
            changed.countDown();
            prepared.countDown();
            executor.shutdownNow();
        }
        assertThat(sysUserMapper.selectById(target.getId()).getRealName()).isEqualTo("競合");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_account_security_event WHERE user_id = ?", Integer.class, target.getId()))
                .as("操作の記録も残らない").isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = 'ACCOUNT_ROLE_CHANGED' "
                + "AND reference_id = ?", Integer.class, target.getId())).isZero();
    }

    /** P3-15: 通知を書けない時は savepoint だけを戻し、操作・記録・監査は成立する。 */
    @Test
    void 通知を書けない時はsavepointだけを戻し操作は成立する() {
        SysUser operator = insertUser();
        SysUser target = insertUser();
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                (LoginUser) userDetailsService.loadUserByUsername(operator.getUsername()), null, List.of());
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/users");
        request.getSession(true).setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(operator.getId(), "default", MfaEvidenceMethod.TOTP, CLOCK.instant()));
        jdbc.execute("RENAME TABLE t_notification_outbox TO t_notification_outbox_ent_auth_e3");
        try {
            administratorOperations.run(AccountSecurityEventType.ENABLED, target.getId(), true, "試験", authentication, request, () -> {
                jdbc.update("UPDATE sys_user SET real_name = '操作' WHERE id = ?", target.getId());
                return true;
            });
        } finally {
            jdbc.execute("RENAME TABLE t_notification_outbox_ent_auth_e3 TO t_notification_outbox");
        }
        assertThat(sysUserMapper.selectById(target.getId()).getRealName()).isEqualTo("操作");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_account_security_event WHERE user_id = ?", Integer.class, target.getId()))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_notification WHERE recipient_user_id = ?", Integer.class, target.getId()))
                .as("savepoint へ戻した通知は残らない").isZero();
    }

    private String issue(SysUser user) {
        return activationService.issue(user.getId(), "admin", user.getId(), UserActivationPurpose.INITIAL, false).code();
    }

    private Object completes(String code, String password, String confirmation) {
        try {
            activationService.complete(code, null, password, confirmation, attempt("192.0.2.9"));
            return "OK";
        } catch (BusinessException e) {
            return e.getMessage();
        }
    }

    private Map<String, Object> activationRow(SysUser user) {
        return jdbc.queryForMap("SELECT * FROM t_user_activation WHERE user_id = ?", user.getId());
    }

    private boolean reserves(Long userId, String remoteAddress) {
        try {
            mfaAttemptService.reserve(userId, attempt(remoteAddress));
            return true;
        } catch (BusinessException limited) {
            assertThat(limited.getCode()).isEqualTo(429);
            return false;
        }
    }

    private static MockHttpServletRequest attempt(String remoteAddress) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/security/mfa/verify");
        request.setRemoteAddr(remoteAddress);
        request.setSession(new MockHttpSession(null, "ent-auth-attempt-" + UUID.randomUUID()));
        return request;
    }

    // ---------------------------------------------------------------- helper

    private static MfaChangeContext change(SysUser user) {
        return new MfaChangeContext(user.getUsername(), "MFA_ENABLED", MfaEvidenceMethod.TOTP, "mysql-session-hash");
    }

    private Object enable(SysUser user, String code) {
        try {
            return mfaService.enable(user.getId(), code, change(user)).enabled();
        } catch (BusinessException e) {
            return false;
        }
    }

    private static List<Object> together(Callable<Object> first, Callable<Object> second) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Object>> futures = new ArrayList<>();
            for (Callable<Object> action : List.of(first, second)) {
                futures.add(executor.submit(() -> {
                    await(start);
                    return action.call();
                }));
            }
            start.countDown();
            List<Object> results = new ArrayList<>();
            for (Future<Object> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private MockHttpSession firstFactor(LoginUser principal, Long userId) {
        MockHttpSession session = new MockHttpSession(null, "ent-auth-sf-" + UUID.randomUUID());
        SecondFactorPending pending = new SecondFactorPending(userId, CLOCK.instant().plus(SecondFactorPending.LIFETIME));
        withRequest(principal, session, request -> {
            persistentSessionService.register(request, SecurityContextHolder.getContext().getAuthentication(), pending);
            return true;
        });
        return session;
    }

    private boolean completes(LoginUser principal, MockHttpSession session) {
        return withRequest(principal, session, request -> {
            try {
                persistentSessionService.completeSecondFactor(SecurityContextHolder.getContext().getAuthentication(),
                        (String) request.getSession().getAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE));
                return true;
            } catch (StaleLoginCredentialException e) {
                return false;
            }
        });
    }

    private static boolean withRequest(LoginUser principal, MockHttpSession session,
                                       java.util.function.Predicate<MockHttpServletRequest> action) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/security/mfa/verify");
        request.setSession(session);
        try {
            return action.test(request);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    /** 完了が、変更の transaction が持つ利用者行の lock を待つまで待つ。 */
    private void awaitUserRowWait(long blockerConnection, Future<?> waiter) {
        awaitRowWait(blockerConnection, waiter, "sys_user");
    }

    private void awaitRowWait(long blockerConnection, Future<?> waiter, String table) {
        List<InnoDbRecordLockWaits.WaitEdge> edges = List.of();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (edges.isEmpty() && System.nanoTime() < deadline) {
            assertThat(waiter.isDone()).as("完了は変更の commit の前に終わらない").isFalse();
            edges = InnoDbRecordLockWaits.waitEdgesOwnedBy(jdbc, blockerConnection, table, null);
            if (edges.isEmpty()) {
                java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
            }
        }
        assertThat(edges).as("%s の行の lock を待つ", table).isNotEmpty();
    }

    private Map<String, Object> mfaRow(SysUser user) {
        return jdbc.queryForMap("SELECT * FROM t_user_mfa WHERE user_id = ?", user.getId());
    }

    private int availableCodes(SysUser user) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM t_mfa_recovery_code WHERE user_id = ? AND used_at IS NULL "
                + "AND revoked_at IS NULL", Integer.class, user.getId());
        return count == null ? -1 : count;
    }

    private int activeSessions(SysUser user) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM t_user_session WHERE user_id = ? AND revoked_at IS NULL "
                + "AND second_factor_pending = 0", Integer.class, user.getId());
        return count == null ? -1 : count;
    }

    private static String currentCode(String secret) {
        return TotpUtil.code(secret, CLOCK.instant().getEpochSecond() / 30, 6);
    }

    private static String nextCode(String secret) {
        CLOCK.advance(Duration.ofSeconds(30));
        return currentCode(secret);
    }

    private SysUser insertUser() {
        SysUser user = new SysUser();
        user.setUsername("sfrace-" + UUID.randomUUID().toString().substring(0, 12));
        user.setPassword(OLD);
        user.setRealName("第二要素の保存の並行");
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
