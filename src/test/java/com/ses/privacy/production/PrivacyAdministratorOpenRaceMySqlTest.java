package com.ses.privacy.production;

import com.ses.common.exception.BusinessException;
import com.ses.config.AdministratorConditionCheck;
import com.ses.config.AdministratorStartupConditions;
import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.feature.Feature;
import com.ses.entity.SysUser;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementOpening;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureConditionRegistry;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.evaluation.AdministratorChangeReevaluator;
import com.ses.featureenablement.evaluation.FeatureEnablementEvaluationResults;
import com.ses.featureenablement.evaluation.FeatureEnablementEvaluationService;
import com.ses.featureenablement.service.FeatureEnablementActor;
import com.ses.featureenablement.service.FeatureEnablementActorPolicy;
import com.ses.featureenablement.service.FeatureEnablementActors;
import com.ses.featureenablement.service.FeatureEnablementOpenCommand;
import com.ses.featureenablement.service.FeatureEnablementOpenPreviewService;
import com.ses.featureenablement.service.FeatureEnablementOpenResult;
import com.ses.featureenablement.service.FeatureEnablementServiceImpl;
import com.ses.featureenablement.service.FeatureEnablementWriteSupport;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.featureenablement.state.FeatureEnablementSnapshotLoader;
import com.ses.featureenablement.state.FeatureEnablementStateSource;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import com.ses.mapper.FeatureEnablementStateMapper;
import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.privacy.production.dsar.PrivacyDsarSettingSource;
import com.ses.privacy.production.retention.hold.PrivacyJournalStartupVerifier;
import com.ses.service.SysUserService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.AdministratorContinuityGuard;
import com.ses.service.security.PermissionGroupManagementService;
import com.ses.test.InnoDbRecordLockWaits;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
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

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ENT-FE-C3（C1 review の P3-5）: 実 MySQL 8.4 の行 lock で、NF07 を開く操作と privacy-admin を減らす操作の並行を確かめる。業務の中の二人の
 * 確認（hold の解除の2つの claim・規則の登録者と有効化者・開示の作成者と承認者）は privacy-admin が2名以上いることを前提にするため、どちらの
 * 順でも「開いているのに2名未満」にならない。
 *
 * <p>減らす操作は、権限 group の置換・停止・削除・role の変更（どれも管理者の継続性 guard の対象）を、保持・保全と本人請求の2つの機能で
 * 確かめる（ENT-FE-C3b の P3-13。退社の完了は {@code PrivacyContinuityLockOrderMySqlTest}）。</p>
 * <ul>
 *   <li>開く操作が先: 減らす操作は世代の行の lock で開く操作の commit を待ち、開いた状態を読んで 2名未満になる変更を拒否する（400）。</li>
 *   <li>減らす操作が先: 開く操作は世代の行の lock で待ち、減った人数を数えて開かない。</li>
 *   <li>同時: 何度繰り返しても「OPEN かつ 2名未満」にならず、deadlock も lock 待ちの timeout も起きない。</li>
 * </ul>
 * <p>評価器・継続性 guard が呼ぶ判定・開放状態の読取りは本番の実装（{@code PrivacyProductionConfigurationValidator}・
 * {@code PrivacyEnablementStateReader}）で、prod の判定だけを {@code isActive} の差替えで有効にする。保持・保全の Journal の検査の結果は
 * 差替えで AVAILABLE にする（Journal は本 test の対象外）。</p>
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@Tag("mysql")
@Testcontainers
class PrivacyAdministratorOpenRaceMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_privacy_admin_open_race")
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

    private static final String TENANT = FeatureEnablementH2Fixture.TENANT;
    private static final String ISSUER = "https://idp.example.invalid/ent-fe-c3-race";
    private static final long WAIT_SECONDS = 30;

    @SpyBean
    private AdministratorContinuityGuard guard;
    @Autowired
    private PermissionGroupManagementService permissionGroups;
    @Autowired
    private SysUserService users;
    @Autowired
    private PrivacyProductionConfigurationValidator validator;
    @Autowired
    private FeatureEnablementWriteSupport write;
    @Autowired
    private FeatureEnablementActorPolicy actorPolicy;
    @Autowired
    private FeatureEnablementCatalog catalog;
    @Autowired
    private FeatureEnablementStateMapper stateMapper;
    @Autowired
    private FeatureEnablementStateSource stateSource;
    @Autowired
    private FeatureEnablementProperties featureProperties;
    @Autowired
    private FeatureEnablementSnapshotLoader loader;
    @Autowired
    private FeatureEnablementSnapshotHolder holder;
    @Autowired
    private Clock clock;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private com.ses.featureenablement.state.FeatureEnablementOverlay overlay;
    @Autowired
    private com.ses.featureenablement.service.FeatureEnablementService featureEnablementService;
    @Autowired
    private com.ses.featureenablement.service.FeatureSignOffExtensionService extensions;
    @Autowired
    private com.ses.featureenablement.evaluation.FeatureEnablementEvaluationWriter evaluationWriter;
    @Autowired
    private com.ses.featureenablement.service.FeatureEnablementNotifier notifier;
    @Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.SystemConfigService> systemConfig;
    @Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.featureenablement.evaluation.FeatureEnablementDayStartHook>
            dayStartHooks;

    private FeatureEnablementH2Fixture fixture;
    private FeatureEnablementServiceImpl opening;
    private FeatureEnablementOpenPreviewService previews;
    private FeatureEnablementActor opener;
    private FeatureEnablementActor leaving;
    private long providerId;
    private long roleAdminGroupId;
    private long privacyAdminGroupId;

    @TestConfiguration
    static class ValidatorConfiguration {

        /** 本番の評価器・継続性 guard の判定（prod profile の bean を、試験の tenant・issuer で組み立てる）。 */
        @Bean
        PrivacyProductionConfigurationValidator privacyProductionConfigurationValidator(
                FeatureEnablementStateSource stateSource, FeatureEnablementSnapshotHolder holder,
                PermissionGroupMapper permissionGroupMapper, UserPermissionGroupMapper userPermissionGroupMapper,
                IdentityProviderMapper identityProviderMapper, PrivacyEnablementStateReader reader) {
            OidcSecurityProperties oidc = new OidcSecurityProperties();
            oidc.setTenantId(TENANT);
            oidc.setIssuerUri(ISSUER);
            oidc.setBreakGlassUsernames(new LinkedHashSet<>(Set.of("admin")));
            ProductionPrivacyProviderRegistry registry = mock(ProductionPrivacyProviderRegistry.class);
            when(registry.providers()).thenReturn(List.of(
                    mock(com.ses.privacy.production.provider.ProductionPrivacyProvider.class)));
            PrivacyProductionConfigurationValidator validator = new PrivacyProductionConfigurationValidator(stateSource,
                    new PrivacyDsarSettingSource.Database(holder), oidc, permissionGroupMapper, userPermissionGroupMapper,
                    identityProviderMapper, registry);
            validator.setEnablementStateReader(reader);
            return validator;
        }

        /** OIDC の管理者と break-glass の人数は本 test の対象外（判定しない）。 */
        @Bean
        AdministratorStartupConditions otherStartupConditions() {
            return () -> List.of(
                    AdministratorConditionCheck.notEvaluated(AdministratorConditionCheck.Condition.OIDC_ADMINISTRATORS, 3),
                    AdministratorConditionCheck.notEvaluated(
                            AdministratorConditionCheck.Condition.BREAK_GLASS_ADMINISTRATORS, 2));
        }
    }

    @BeforeEach
    void setUp() {
        doReturn(true).when(guard).isActive();
        // bean の生成の後に注入される実物（Journal は未設定）を差し替える
        PrivacyJournalStartupVerifier journal = mock(PrivacyJournalStartupVerifier.class);
        PrivacyJournalStartupVerifier.Result available = new PrivacyJournalStartupVerifier.Result(
                PrivacyJournalStartupVerifier.Availability.AVAILABLE, List.of());
        when(journal.reverify()).thenReturn(available);
        when(journal.enablementResult()).thenReturn(available);
        validator.setJournalVerifier(journal);
        fixture = new FeatureEnablementH2Fixture(jdbc, catalog);
        Long provider = jdbc.query("SELECT id FROM m_identity_provider WHERE tenant_id = ? AND issuer_uri = ?",
                rs -> rs.next() ? rs.getLong(1) : null, TENANT, ISSUER);
        if (provider == null) {
            jdbc.update("INSERT INTO m_identity_provider (tenant_id, provider_type, issuer_uri, client_id, enabled, "
                    + "deleted_flag) VALUES (?, 'OIDC', ?, 'ent-fe-c3-race', 1, 0)", TENANT, ISSUER);
            provider = jdbc.queryForObject("SELECT id FROM m_identity_provider WHERE tenant_id = ? AND issuer_uri = ?",
                    Long.class, TENANT, ISSUER);
        }
        providerId = provider;
        roleAdminGroupId = groupId("role-admin");
        privacyAdminGroupId = groupId("privacy-admin");
        // 前の試験の privacy-admin を外し、この試験の2名だけを数えさせる（専用 DB）
        jdbc.update("UPDATE t_user_permission_group SET deleted_flag = 1 WHERE tenant_id = ? AND group_id = ?", TENANT,
                privacyAdminGroupId);
        jdbc.update("DELETE FROM t_feature_enablement_state WHERE tenant_id = ?", TENANT);
        jdbc.update("DELETE FROM t_feature_enablement_setting WHERE tenant_id = ?", TENANT);
        opener = privacyAdmin();
        leaving = privacyAdmin();
        fixture.settingDirectly(FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS, "30", opener);
        fixture.settingDirectly(FeatureEnablementCatalog.SETTING_NF07_PACKAGE_MAX_AGE, "30", opener);
        fixture.settingDirectly(FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE, "本人確認手順書 第3版", opener);
        holder.reload();
        FeatureConditionRegistry registry = new FeatureConditionRegistry(catalog, List.of(validator));
        opening = new FeatureEnablementServiceImpl(write, actorPolicy, registry, catalog, stateMapper, stateSource,
                featureProperties);
        previews = new FeatureEnablementOpenPreviewService(actorPolicy, registry, catalog, loader, stateSource,
                new FeatureEnablementEvaluationResults(), FeatureEnablementTenant.fixed(TENANT), featureProperties, clock);
        bind(opener);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
        // commit した admin の利用者を、ほかの test（別 class は別の DB）の数え方に残さない
        jdbc.update("UPDATE t_user_permission_group SET deleted_flag = 1 WHERE tenant_id = ? AND group_id = ?", TENANT,
                privacyAdminGroupId);
    }

    /** privacy-admin を1名減らす操作。 */
    enum Reduction { GROUP, STATUS, DELETE, ROLE }

    static Stream<Arguments> reductions() {
        return Stream.of(Feature.NF07_DSAR, Feature.NF07_RETENTION).flatMap(feature -> Stream.of(Reduction.values())
                .map(reduction -> Arguments.of(feature, reduction)));
    }

    @ParameterizedTest
    @MethodSource("reductions")
    void 開く操作が先なら減らす操作は世代の行で待ち開いた状態を読んで拒否する(Feature feature, Reduction reduction) throws Exception {
        FeatureEnablementOpenCommand command = command(feature);
        CountDownLatch opened = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        AtomicLong openConnection = new AtomicLong();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<FeatureEnablementOpenResult> open = pool.submit(() -> readCommitted().execute(status -> {
                openConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                FeatureEnablementOpenResult result = opening.open(feature, command, opener);
                opened.countDown();
                await(commit);
                return result;
            }));
            assertThat(opened.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            Future<?> reduce = pool.submit(() -> {
                reduce(reduction);
                return null;
            });
            awaitWaitOnGeneration(openConnection.get(), reduce);
            commit.countDown();

            assertThat(open.get(WAIT_SECONDS, TimeUnit.SECONDS).opened()).isTrue();
            ExecutionException failure = catchThrowableOfType(() -> reduce.get(WAIT_SECONDS, TimeUnit.SECONDS),
                    ExecutionException.class);
            assertThat(failure.getCause()).isInstanceOfSatisfying(BusinessException.class, rejected -> {
                assertThat(rejected.getCode()).isEqualTo(400);
                assertThat(rejected.getMessageKey()).isEqualTo("error.user.adminContinuity.privacyAdministrators");
                assertThat(rejected.getArgs()).containsExactly(1, 2);
            });
        } finally {
            commit.countDown();
            shutdown(pool);
        }
        assertThat(fixture.state(feature)).isEqualTo("OPEN");
        assertThat(privacyAdministrators()).isEqualTo(2);
    }

    @ParameterizedTest
    @MethodSource("reductions")
    void 減らす操作が先なら開く操作は世代の行で待ち減った人数を数えて開かない(Feature feature, Reduction reduction) throws Exception {
        FeatureEnablementOpenCommand command = command(feature);
        CountDownLatch reduced = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        AtomicLong reduceConnection = new AtomicLong();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> reduce = pool.submit(() -> {
                try {
                    readCommitted().executeWithoutResult(status -> {
                        reduceConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                        reduce(reduction);
                        // commit の後の通知の配送が tenant を要る（reduce は終わりに文脈を消す。本番では要求の終わりまで残る）
                        bind(opener);
                        reduced.countDown();
                        await(commit);
                    });
                } finally {
                    SecurityContextHolder.clearContext();
                    AccountingTenantContextHolder.clear();
                }
                return null;
            });
            assertThat(reduced.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            Future<FeatureEnablementOpenResult> open = pool.submit(() -> readCommitted().execute(
                    status -> opening.open(feature, command, opener)));
            awaitWaitOnGeneration(reduceConnection.get(), open);
            commit.countDown();

            reduce.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertThat(open.get(WAIT_SECONDS, TimeUnit.SECONDS).outcome()).as("確かめた内容（2名）と違う")
                    .isEqualTo(FeatureEnablementOpenResult.Outcome.CONTENT_CHANGED);
        } finally {
            commit.countDown();
            shutdown(pool);
        }
        assertThat(fixture.state(feature)).isEqualTo("CLOSED");
        assertThat(privacyAdministrators()).isEqualTo(1);
        // opening は proxy の無い実体なので、transaction の中で呼ぶ（本番は proxy の @Transactional）
        assertThat(readCommitted().execute(status -> FeatureEnablementOpening.attempt(previews, opening, feature, opener))
                .outcome()).as("確かめ直しても開けない").isEqualTo(FeatureEnablementOpenResult.Outcome.CONDITIONS_UNSATISFIED);
    }

    @Test
    void 同時に行っても開いているのに二名未満にはならずlockの失敗も起きない() throws Exception {
        for (int round = 0; round < 10; round++) {
            jdbc.update("DELETE FROM t_feature_enablement_state WHERE tenant_id = ?", TENANT);
            jdbc.update("DELETE FROM t_user_permission_group WHERE user_id = ?", leaving.userId());
            jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_by, deleted_flag) "
                    + "VALUES (?, ?, ?, 1, 0)", TENANT, leaving.userId(), privacyAdminGroupId);
            holder.reload();
            FeatureEnablementOpenCommand command = command(Feature.NF07_DSAR);
            List<Object> outcomes = race(() -> readCommitted().execute(
                    status -> opening.open(Feature.NF07_DSAR, command, opener)), () -> {
                reduce(Reduction.GROUP);
                return "reduced";
            });

            assertThat(outcomes).allSatisfy(outcome -> assertThat(outcome)
                    .isNotInstanceOf(org.springframework.dao.DataAccessException.class));
            boolean open = "OPEN".equals(fixture.state(Feature.NF07_DSAR));
            int administrators = privacyAdministrators();
            assertThat(open && administrators < 2).as("round %d: open=%s administrators=%d", round, open, administrators)
                    .isFalse();
            if (open) {
                assertThat(outcomes.get(1)).isInstanceOf(BusinessException.class);
            } else {
                assertThat(outcomes.get(1)).isEqualTo("reduced");
            }
        }
    }

    /**
     * ENT-UI-D（FE review の P3-12）: 実際の commit の後に、別の thread が新しい接続で評価し直す。2名を保つ変更では開いたまま、guard を経ない
     * 減員（外部の認証の取消し）の後は、次の管理者の変更の commit で定期の評価を待たずに閉じる。
     */
    @Test
    void 管理者を含む変更のcommitの後に別のthreadが評価し直して閉じる() throws Exception {
        FeatureEnablementActor third = privacyAdmin();
        FeatureEnablementActor bystander = fixture.admin();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        FeatureEnablementEvaluationService evaluation = new FeatureEnablementEvaluationService(featureProperties, holder,
                new FeatureConditionRegistry(catalog, List.of(validator)), catalog, overlay, featureEnablementService, extensions,
                evaluationWriter, notifier, systemConfig, dayStartHooks, FeatureEnablementTenant.fixed(TENANT), clock);
        AdministratorChangeReevaluator reevaluator = new AdministratorChangeReevaluator(evaluation, pool, transactionManager);
        guard.setAdministratorChangeListeners(new org.springframework.beans.factory.support.StaticListableBeanFactory(
                java.util.Map.of("reevaluator", reevaluator)).getBeanProvider(
                com.ses.service.security.AdministratorChangeListener.class));
        try {
            FeatureEnablementOpenCommand command = command(Feature.NF07_DSAR);
            assertThat(readCommitted().execute(status -> opening.open(Feature.NF07_DSAR, command, opener)).opened()).isTrue();

            reduce(Reduction.GROUP);
            pool.submit(() -> { }).get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertThat(fixture.state(Feature.NF07_DSAR)).as("2名いる間は開いたまま").isEqualTo("OPEN");

            jdbc.update("UPDATE t_user_external_identity SET review_status = 'REVOKED' WHERE user_id = ?", third.userId());
            assertThat(fixture.state(Feature.NF07_DSAR)).isEqualTo("OPEN");
            bind(opener);
            users.updateUserStatus(bystander.userId(), 0, SecurityContextHolder.getContext().getAuthentication());
            pool.submit(() -> { }).get(WAIT_SECONDS, TimeUnit.SECONDS);

            assertThat(fixture.state(Feature.NF07_DSAR)).isEqualTo("AUTO_CLOSED");
            assertThat(fixture.closedReason(Feature.NF07_DSAR)).isEqualTo("privacyAdmins.insufficient[current=1;required=2]");
        } finally {
            guard.setAdministratorChangeListeners(null);
            shutdown(pool);
            overlay.open(Feature.NF07_DSAR, com.ses.featureenablement.state.FeatureEnablementOverlay.AUTO_CLOSE_PENDING);
        }
    }

    private FeatureEnablementOpenCommand command(Feature feature) {
        FeatureEnablementOpenPreviewService.Preview preview = previews.preview(feature, opener);
        assertThat(preview.allowed()).as("並行の前は開ける: %s", preview.evaluation()).isTrue();
        return FeatureEnablementOpening.command(preview);
    }

    /** privacy-admin の1名を、開く人が減らす（継続性 guard の対象の操作）。 */
    private void reduce(Reduction reduction) {
        bind(opener);
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        try {
            switch (reduction) {
                case GROUP -> permissionGroups.replaceAssignments(leaving.userId(), Set.of(roleAdminGroupId), authentication);
                case STATUS -> users.updateUserStatus(leaving.userId(), 0, authentication);
                case DELETE -> users.deleteUser(leaving.userId(), authentication);
                case ROLE -> {
                    SysUser body = new SysUser();
                    body.setRole("マネージャー");
                    users.updateUser(leaving.userId(), body, authentication);
                }
            }
        } finally {
            SecurityContextHolder.clearContext();
            AccountingTenantContextHolder.clear();
        }
    }

    private List<Object> race(Callable<Object> first, Callable<Object> second) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Object>> futures = List.of(first, second).stream().map(call -> pool.submit((Callable<Object>) () -> {
                barrier.await(WAIT_SECONDS, TimeUnit.SECONDS);
                try {
                    return call.call();
                } catch (RuntimeException e) {
                    return e;
                }
            })).toList();
            return List.of(futures.get(0).get(WAIT_SECONDS, TimeUnit.SECONDS),
                    futures.get(1).get(WAIT_SECONDS, TimeUnit.SECONDS));
        } finally {
            shutdown(pool);
        }
    }

    /** 後の操作が、先の操作の transaction が持つ世代の行の lock を待っていることを確かめる。 */
    private void awaitWaitOnGeneration(long blockerConnection, Future<?> waiter) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (waiter.isDone()) {
                waiter.get();
                fail("後の操作が先の操作の lock を待たずに終わりました");
            }
            if (!InnoDbRecordLockWaits.waitEdgesOwnedBy(jdbc, blockerConnection, "t_feature_enablement_generation",
                    "PRIMARY").isEmpty()) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(50);
        }
        fail("後の操作が先の操作の世代の行の lock を待つことを確認できませんでした");
    }

    private int privacyAdministrators() {
        return jdbc.queryForObject("SELECT COUNT(DISTINCT u.id) FROM t_user_permission_group g JOIN sys_user u ON u.id = "
                        + "g.user_id WHERE g.tenant_id = ? AND g.group_id = ? AND g.deleted_flag = 0 AND u.deleted_flag = 0 "
                        + "AND u.status = 1 AND u.role = '管理者'", Integer.class, TENANT, privacyAdminGroupId);
    }

    private FeatureEnablementActor privacyAdmin() {
        FeatureEnablementActor actor = fixture.admin();
        jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_by, deleted_flag) "
                + "VALUES (?, ?, ?, 1, 0)", TENANT, actor.userId(), privacyAdminGroupId);
        jdbc.update("INSERT INTO t_user_external_identity (tenant_id, user_id, provider_id, subject, review_status, "
                        + "reviewed_at, reviewed_by, deleted_flag) VALUES (?, ?, ?, ?, 'APPROVED', ?, 1, 0)", TENANT,
                actor.userId(), providerId, "ent-fe-c3-race-" + actor.userId(), LocalDateTime.of(2026, 11, 1, 10, 0));
        return FeatureEnablementActors.of(actor.userId(), actor.username());
    }

    private long groupId(String key) {
        return jdbc.queryForObject("SELECT id FROM m_permission_group WHERE tenant_id = ? AND group_key = ?", Long.class,
                TENANT, key);
    }

    private void bind(FeatureEnablementActor actor) {
        SysUser user = sysUserMapper.selectById(actor.userId());
        LoginUser principal = new LoginUser(user, List.of(new SimpleGrantedAuthority("ROLE_管理者")), TENANT);
        Authentication authentication = new UsernamePasswordAuthenticationToken(principal, "n/a", principal.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(authentication);
        AccountingTenantContextHolder.setTenantId(TENANT);
    }

    private TransactionTemplate readCommitted() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        template.setTimeout((int) (WAIT_SECONDS * 4));
        return template;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(WAIT_SECONDS * 2, TimeUnit.SECONDS)) {
                throw new IllegalStateException("先の操作の解放を待てませんでした");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void shutdown(ExecutorService pool) throws InterruptedException {
        pool.shutdownNow();
        assertThat(pool.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
    }
}
