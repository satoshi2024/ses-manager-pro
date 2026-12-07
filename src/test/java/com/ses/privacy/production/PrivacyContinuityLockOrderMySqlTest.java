package com.ses.privacy.production;

import com.ses.common.exception.BusinessException;
import com.ses.config.AdministratorConditionCheck;
import com.ses.config.AdministratorStartupConditions;
import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.feature.Feature;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.LifecycleCase;
import com.ses.entity.LifecycleTask;
import com.ses.entity.LifecycleTemplate;
import com.ses.entity.SysUser;
import com.ses.entity.UserOrganization;
import com.ses.featureenablement.FeatureEnablementH2Fixture;
import com.ses.featureenablement.FeatureEnablementOpening;
import com.ses.featureenablement.FeatureEnablementTestConfiguration;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.condition.FeatureConditionRegistry;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.evaluation.FeatureEnablementEvaluationResults;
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
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.FeatureEnablementStateMapper;
import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.LifecycleCaseMapper;
import com.ses.mapper.LifecycleTaskMapper;
import com.ses.mapper.LifecycleTemplateMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.privacy.production.dsar.PrivacyDsarSettingSource;
import com.ses.privacy.production.retention.hold.PrivacyJournalStartupVerifier;
import com.ses.service.EngineerService;
import com.ses.service.SysUserService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.lifecycle.LifecycleCaseService;
import com.ses.service.provider.ExternalAccountProviderClient;
import com.ses.service.security.AdministratorContinuityGuard;
import com.ses.service.security.LegalEntityContextService;
import com.ses.test.InnoDbRecordLockWaits;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlTestImages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * ENT-FE-C3b（C3 の独立 review の P2-1・P3-13）: 実 MySQL 8.4 の行 lock で、管理者の継続性 guard が取る機能の開放の世代の行と、退社の完了・
 * 利用者の停止が取る行（利用者・要員・所属）の並行を確かめる。
 *
 * <ul>
 *   <li>上長（管理者）の停止 × 部下の退社の完了: 停止は世代の行を持って部下の所属の行（上長解除）を待ち、完了は部下の所属の行を持つ。部下が
 *       管理者でなければ完了は世代の行を待たないため、循環せず両方が通る（修正の前は、ここで 1213 になる）。</li>
 *   <li>上長（管理者）の停止 × 連携ユーザーが<b>管理者</b>の退社の完了（ENT-FE-C4。c3b P3-4）: 双方が世代の行を取る組合せ。世代の行より先に
 *       連携ユーザーの行で直列になり、どちらの順でも循環しない。</li>
 *   <li>退社の完了・要員の削除（連携ユーザーが privacy-admin の管理者へ変更された口座）× NF07 を開く: 世代の行で直列になり、どちらの順でも
 *       「開いているのに2名未満」にならない。</li>
 * </ul>
 * <p>完了は本番の {@code LifecycleCaseService#completeCase}、停止は {@code SysUserService#updateUserStatus}、開く操作は本番の開く操作で、
 * prod の判定だけを {@code isActive} の差替えで有効にする。行は専用の container に commit する。</p>
 */
@SpringBootTest(properties = "app.feature-enablement.source=database")
@ActiveProfiles("test")
@Import(FeatureEnablementTestConfiguration.class)
@FeatureEnablementTestConfiguration.AuditLogSpy
@Tag("mysql")
@Testcontainers
class PrivacyContinuityLockOrderMySqlTest {

    @Container
    @SuppressWarnings("resource")
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImages.image())
            .withDatabaseName("ses_privacy_continuity_lock_order")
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
    private static final String ISSUER = "https://idp.example.invalid/ent-fe-c3b-lock-order";
    private static final long LEGAL_ENTITY_ID = 1L;
    private static final long WAIT_SECONDS = 30;
    private static final LocalDate VALID_FROM = LocalDate.of(2020, 1, 1);
    private static final AtomicLong SEQUENCE = new AtomicLong(System.nanoTime() % 1_000_000_000L);
    private static final AtomicInteger TEMPLATE_VERSION = new AtomicInteger(900_000);

    @MockitoSpyBean
    private AdministratorContinuityGuard guard;
    @MockitoBean
    private LegalEntityContextService legalEntityContextService;
    @MockitoBean
    private ExternalAccountProviderClient providerClient;
    @Autowired
    private LifecycleCaseService caseService;
    @Autowired
    private EngineerService engineerService;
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
    private EngineerMapper engineerMapper;
    @Autowired
    private EngineerAccountLinkMapper engineerAccountLinkMapper;
    @Autowired
    private UserOrganizationMapper userOrganizationMapper;
    @Autowired
    private LifecycleTemplateMapper templateMapper;
    @Autowired
    private LifecycleCaseMapper caseMapper;
    @Autowired
    private LifecycleTaskMapper taskMapper;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private FeatureEnablementH2Fixture fixture;
    private FeatureEnablementServiceImpl opening;
    private FeatureEnablementOpenPreviewService previews;
    private FeatureEnablementActor opener;
    private SysUser hr;
    private long providerId;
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
                    AdministratorConditionCheck.notEvaluated(AdministratorConditionCheck.Condition.DAILY_ADMINISTRATORS, 2),
                    AdministratorConditionCheck.notEvaluated(
                            AdministratorConditionCheck.Condition.BREAK_GLASS_ADMINISTRATORS, 1));
        }
    }

    @BeforeEach
    void setUp() {
        reset(legalEntityContextService, providerClient);
        lenient().when(legalEntityContextService.requireCurrentDate()).thenReturn(LocalDate.now());
        lenient().when(legalEntityContextService.requireCurrentLegalEntityId()).thenReturn(LEGAL_ENTITY_ID);
        lenient().when(legalEntityContextService.requireTenantId()).thenReturn(TENANT);
        lenient().when(providerClient.requestRevoke(any())).thenReturn(true);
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
                    + "deleted_flag) VALUES (?, 'OIDC', ?, 'ent-fe-c3b-lock-order', 1, 0)", TENANT, ISSUER);
            provider = jdbc.queryForObject("SELECT id FROM m_identity_provider WHERE tenant_id = ? AND issuer_uri = ?",
                    Long.class, TENANT, ISSUER);
        }
        providerId = provider;
        privacyAdminGroupId = jdbc.queryForObject("SELECT id FROM m_permission_group WHERE tenant_id = ? AND group_key = "
                + "'privacy-admin'", Long.class, TENANT);
        // 前の試験の privacy-admin を外し、この試験の利用者だけを数えさせる（専用 DB）
        removePrivacyAdministrators();
        jdbc.update("DELETE FROM t_feature_enablement_state WHERE tenant_id = ?", TENANT);
        jdbc.update("DELETE FROM t_feature_enablement_setting WHERE tenant_id = ?", TENANT);
        opener = privacyAdmin(insertUser("管理者").getId());
        hr = insertUser("HR");
        fixture.settingDirectly(FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS, "30", opener);
        fixture.settingDirectly(FeatureEnablementCatalog.SETTING_NF07_PACKAGE_MAX_AGE, "30", opener);
        fixture.settingDirectly(FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE, "本人確認手順書 第3版", opener);
        holder.reload();
        FeatureConditionRegistry registry = new FeatureConditionRegistry(catalog, List.of(validator));
        opening = new FeatureEnablementServiceImpl(write, actorPolicy, registry, catalog, stateMapper, stateSource,
                featureProperties);
        previews = new FeatureEnablementOpenPreviewService(actorPolicy, registry, catalog, loader, stateSource,
                new FeatureEnablementEvaluationResults(), FeatureEnablementTenant.fixed(TENANT), featureProperties, clock);
        bind(opener.userId(), "管理者");
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
        removePrivacyAdministrators();
    }

    /**
     * 停止は guard の判定（世代の行の lock）の後・上長解除の前で止め、完了は plan の取得（部下の所属の行の lock）の後・guard の前で止めてから、
     * 停止を先に進めて部下の所属の行を待たせ、完了を進める。修正の前は、完了が世代の行を待って循環し、どちらかが 1213 で終わる。
     */
    @Test
    void 上長の停止と部下の退社の完了は循環せず両方が通る() throws Exception {
        long manager = insertUser("管理者").getId();
        Resignation resignation = resignation("要員", manager);
        CountDownLatch stopHoldsGeneration = new CountDownLatch(1);
        CountDownLatch completeHoldsAssignments = new CountDownLatch(1);
        CountDownLatch continueComplete = new CountDownLatch(1);
        AtomicLong stopConnection = new AtomicLong();
        AtomicLong completeConnection = new AtomicLong();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            AdministratorContinuityGuard.Snapshot snapshot = invocation.getArgument(0);
            if ("USER_STATUS".equals(snapshot.operation())) {
                stopHoldsGeneration.countDown();
                await(completeHoldsAssignments);
            }
            return null;
        }).when(guard).verify(any());
        doAnswer(invocation -> {
            completeConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
            completeHoldsAssignments.countDown();
            await(continueComplete);
            return invocation.callRealMethod();
        }).when(guard).captureLocked(eq("RESIGNATION_COMPLETE"), any());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> stop = pool.submit(() -> {
                bind(opener.userId(), "管理者");
                try {
                    readCommitted().executeWithoutResult(status -> {
                        stopConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                        users.updateUserStatus(manager, 0, SecurityContextHolder.getContext().getAuthentication());
                    });
                } finally {
                    clearContexts();
                }
                return null;
            });
            assertThat(stopHoldsGeneration.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("停止が世代の行まで取る").isTrue();
            Future<?> complete = pool.submit(() -> {
                bind(hr.getId(), "HR");
                try {
                    readCommitted().executeWithoutResult(status -> caseService.completeCase(resignation.caseId(), hr.getId()));
                } finally {
                    clearContexts();
                }
                return null;
            });
            // 停止は completeHoldsAssignments を待って進み、部下の所属の行で完了を待つ
            awaitWait(completeConnection, "t_user_organization", stop);
            continueComplete.countDown();

            complete.get(WAIT_SECONDS, TimeUnit.SECONDS);
            stop.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            completeHoldsAssignments.countDown();
            continueComplete.countDown();
            shutdown(pool);
        }
        assertThat(status(manager)).as("上長は停止される").isZero();
        assertThat(status(resignation.linkedUser())).as("部下は退社の完了で停止される").isZero();
        assertThat(caseStatus(resignation.caseId())).isEqualTo("COMPLETED");
        assertThat(deniedAudits()).as("判定できない拒否の監査を残さない").isZero();
    }

    /** 停止は世代の行まで取って止まり、完了は連携ユーザー（管理者）の行で待つ。停止の後に完了も通る。 */
    @Test
    void 上長の停止が先でも連携ユーザーが管理者の退社の完了は利用者の行で待ち両方が通る() throws Exception {
        long manager = insertUser("管理者").getId();
        Resignation resignation = resignation("管理者", manager);
        CountDownLatch stopHoldsGeneration = new CountDownLatch(1);
        CountDownLatch continueStop = new CountDownLatch(1);
        AtomicLong stopConnection = new AtomicLong();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            AdministratorContinuityGuard.Snapshot snapshot = invocation.getArgument(0);
            if ("USER_STATUS".equals(snapshot.operation())) {
                stopHoldsGeneration.countDown();
                await(continueStop);
            }
            return null;
        }).when(guard).verify(any());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> stop = pool.submit(() -> stop(manager, stopConnection));
            assertThat(stopHoldsGeneration.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("停止が世代の行まで取る").isTrue();
            Future<?> complete = pool.submit(() -> complete(resignation));
            awaitWait(stopConnection, "sys_user", complete);
            continueStop.countDown();

            stop.get(WAIT_SECONDS, TimeUnit.SECONDS);
            complete.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            continueStop.countDown();
            shutdown(pool);
        }
        assertBothApplied(manager, resignation);
    }

    /** 完了は連携ユーザー（管理者）の行と世代の行まで取って止まり、停止は連携ユーザーの行で待つ。完了の後に停止も通る。 */
    @Test
    void 連携ユーザーが管理者の退社の完了が先でも上長の停止は利用者の行で待ち両方が通る() throws Exception {
        long manager = insertUser("管理者").getId();
        Resignation resignation = resignation("管理者", manager);
        CountDownLatch completeHoldsGeneration = new CountDownLatch(1);
        CountDownLatch continueComplete = new CountDownLatch(1);
        AtomicLong stopConnection = new AtomicLong();
        AtomicLong completeConnection = new AtomicLong();
        doAnswer(invocation -> {
            completeConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
            Object snapshot = invocation.callRealMethod();
            completeHoldsGeneration.countDown();
            await(continueComplete);
            return snapshot;
        }).when(guard).captureLocked(eq("RESIGNATION_COMPLETE"), any());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> complete = pool.submit(() -> complete(resignation));
            assertThat(completeHoldsGeneration.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("完了が世代の行まで取る").isTrue();
            Future<?> stop = pool.submit(() -> stop(manager, stopConnection));
            awaitWait(completeConnection, "sys_user", stop);
            continueComplete.countDown();

            complete.get(WAIT_SECONDS, TimeUnit.SECONDS);
            stop.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            continueComplete.countDown();
            shutdown(pool);
        }
        assertBothApplied(manager, resignation);
    }

    @ParameterizedTest
    @EnumSource(value = Feature.class, names = {"NF07_DSAR", "NF07_RETENTION"})
    void 要員の削除が先なら開く操作は世代の行で待ち減った人数を数えて開かない(Feature feature) throws Exception {
        Resignation engineer = privacyAdminResignation();
        FeatureEnablementOpenCommand command = command(feature);
        CountDownLatch deleted = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        AtomicLong deleteConnection = new AtomicLong();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> delete = pool.submit(() -> {
                bind(opener.userId(), "管理者");
                try {
                    readCommitted().executeWithoutResult(status -> {
                        deleteConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                        assertThat(engineerService.removeById(engineer.engineerId(), engineer.engineerVersion())).isTrue();
                        deleted.countDown();
                        await(commit);
                    });
                } finally {
                    clearContexts();
                }
                return null;
            });
            assertThat(deleted.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("削除が commit の前まで進む").isTrue();
            Future<FeatureEnablementOpenResult> open = pool.submit(() -> readCommitted().execute(
                    status -> opening.open(feature, command, opener)));
            awaitWait(deleteConnection, "t_feature_enablement_generation", open);
            commit.countDown();

            delete.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertThat(open.get(WAIT_SECONDS, TimeUnit.SECONDS).opened()).isFalse();
        } finally {
            commit.countDown();
            shutdown(pool);
        }
        assertThat(fixture.state(feature)).isEqualTo("CLOSED");
        assertThat(status(engineer.linkedUser())).isZero();
        assertThat(deletedFlag(engineer.engineerId())).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource(value = Feature.class, names = {"NF07_DSAR", "NF07_RETENTION"})
    void 開く操作が先なら要員の削除は世代の行で待ち開いた状態を読んで拒否する(Feature feature) throws Exception {
        Resignation engineer = privacyAdminResignation();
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
            Future<?> delete = pool.submit(() -> {
                bind(opener.userId(), "管理者");
                try {
                    engineerService.removeById(engineer.engineerId(), engineer.engineerVersion());
                } finally {
                    clearContexts();
                }
                return null;
            });
            awaitWait(openConnection, "t_feature_enablement_generation", delete);
            commit.countDown();

            assertThat(open.get(WAIT_SECONDS, TimeUnit.SECONDS).opened()).isTrue();
            ExecutionException failure = catchThrowableOfType(() -> delete.get(WAIT_SECONDS, TimeUnit.SECONDS),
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
        assertThat(status(engineer.linkedUser())).as("削除ごと rollback する").isEqualTo(1);
        assertThat(deletedFlag(engineer.engineerId())).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = Feature.class, names = {"NF07_DSAR", "NF07_RETENTION"})
    void 退社の完了が先なら開く操作は世代の行で待ち減った人数を数えて開かない(Feature feature) throws Exception {
        Resignation resignation = privacyAdminResignation();
        FeatureEnablementOpenCommand command = command(feature);
        CountDownLatch completed = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        AtomicLong completeConnection = new AtomicLong();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> complete = pool.submit(() -> {
                bind(hr.getId(), "HR");
                try {
                    readCommitted().executeWithoutResult(status -> {
                        completeConnection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                        caseService.completeCase(resignation.caseId(), hr.getId());
                        completed.countDown();
                        await(commit);
                    });
                } finally {
                    clearContexts();
                }
                return null;
            });
            assertThat(completed.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("完了が commit の前まで進む").isTrue();
            Future<FeatureEnablementOpenResult> open = pool.submit(() -> readCommitted().execute(
                    status -> opening.open(feature, command, opener)));
            awaitWait(completeConnection, "t_feature_enablement_generation", open);
            commit.countDown();

            complete.get(WAIT_SECONDS, TimeUnit.SECONDS);
            assertThat(open.get(WAIT_SECONDS, TimeUnit.SECONDS).opened()).isFalse();
        } finally {
            commit.countDown();
            shutdown(pool);
        }
        assertThat(fixture.state(feature)).isEqualTo("CLOSED");
        assertThat(status(resignation.linkedUser())).isZero();
    }

    @ParameterizedTest
    @EnumSource(value = Feature.class, names = {"NF07_DSAR", "NF07_RETENTION"})
    void 開く操作が先なら退社の完了は世代の行で待ち開いた状態を読んで拒否する(Feature feature) throws Exception {
        Resignation resignation = privacyAdminResignation();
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
            Future<?> complete = pool.submit(() -> {
                bind(hr.getId(), "HR");
                try {
                    caseService.completeCase(resignation.caseId(), hr.getId());
                } finally {
                    clearContexts();
                }
                return null;
            });
            awaitWait(openConnection, "t_feature_enablement_generation", complete);
            commit.countDown();

            assertThat(open.get(WAIT_SECONDS, TimeUnit.SECONDS).opened()).isTrue();
            ExecutionException failure = catchThrowableOfType(() -> complete.get(WAIT_SECONDS, TimeUnit.SECONDS),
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
        assertThat(status(resignation.linkedUser())).as("完了ごと rollback する").isEqualTo(1);
        assertThat(caseStatus(resignation.caseId())).isEqualTo("ACTIVE");
    }

    // ---------------------------------------------------------------- helper

    /** 上長を停止する（本番の service。connection を控える）。 */
    private Object stop(long manager, AtomicLong connection) {
        bind(opener.userId(), "管理者");
        try {
            readCommitted().executeWithoutResult(status -> {
                connection.set(jdbc.queryForObject("SELECT CONNECTION_ID()", Long.class));
                users.updateUserStatus(manager, 0, SecurityContextHolder.getContext().getAuthentication());
            });
        } finally {
            clearContexts();
        }
        return null;
    }

    /** 退社の案件を完了する（本番の service）。 */
    private Object complete(Resignation resignation) {
        bind(hr.getId(), "HR");
        try {
            readCommitted().executeWithoutResult(status -> caseService.completeCase(resignation.caseId(), hr.getId()));
        } finally {
            clearContexts();
        }
        return null;
    }

    private void assertBothApplied(long manager, Resignation resignation) {
        assertThat(status(manager)).as("上長は停止される").isZero();
        assertThat(status(resignation.linkedUser())).as("部下は退社の完了で停止される").isZero();
        assertThat(caseStatus(resignation.caseId())).isEqualTo("COMPLETED");
        assertThat(deniedAudits()).as("判定できない拒否の監査を残さない").isZero();
    }

    private int deletedFlag(long engineerId) {
        return jdbc.queryForObject("SELECT deleted_flag FROM t_engineer WHERE id = ?", Integer.class, engineerId);
    }

    private FeatureEnablementOpenCommand command(Feature feature) {
        FeatureEnablementOpenPreviewService.Preview preview = previews.preview(feature, opener);
        assertThat(preview.allowed()).as("並行の前は開ける: %s", preview.evaluation()).isTrue();
        return FeatureEnablementOpening.command(preview);
    }

    /** 退社の案件と、その要員・連携ユーザー。 */
    private record Resignation(long caseId, long linkedUser, long engineerId, int engineerVersion) {
    }

    /** 連携ユーザーが、後から管理者（privacy-admin の2人目）へ変更された退社の案件。 */
    private Resignation privacyAdminResignation() {
        Resignation resignation = resignation("管理者", null);
        privacyAdmin(resignation.linkedUser());
        return resignation;
    }

    private Resignation resignation(String linkedRole, Long managerUserId) {
        long organization = insertOrganization();
        long linkedUser = insertUser(linkedRole).getId();
        Engineer engineer = Engineer.builder().tenantId(TENANT).legalEntityId(LEGAL_ENTITY_ID).organizationId(organization)
                .fullName("ENT-FE-C3b要員" + SEQUENCE.incrementAndGet()).status("Bench").employmentType("正社員").build();
        engineerMapper.insert(engineer);
        EngineerAccountLink link = new EngineerAccountLink();
        link.setTenantId(TENANT);
        link.setEngineerId(engineer.getId());
        link.setSysUserId(linkedUser);
        engineerAccountLinkMapper.insert(link);
        userOrganizationMapper.insert(UserOrganization.builder().tenantId(TENANT).userId(linkedUser)
                .organizationId(organization).managerUserId(managerUserId).primaryFlag(1).validFrom(VALID_FROM).version(0)
                .build());
        Integer version = jdbc.queryForObject("SELECT version FROM t_engineer WHERE id = ?", Integer.class, engineer.getId());
        return new Resignation(insertResignationCase(engineer.getId()), linkedUser, engineer.getId(),
                version == null ? 0 : version);
    }

    private long insertResignationCase(long engineerId) {
        long seq = SEQUENCE.incrementAndGet();
        LifecycleTemplate template = LifecycleTemplate.builder().templateType("RESIGNATION").name("ENT-FE-C3b " + seq)
                .versionNo(TEMPLATE_VERSION.incrementAndGet()).status("ACTIVE").validFrom(LocalDate.now().minusDays(1))
                .createdBy(hr.getId()).updatedBy(hr.getId()).build();
        templateMapper.insert(template);
        LifecycleCase lcCase = LifecycleCase.builder().tenantId(TENANT).caseNo("LC-C3B-" + seq)
                .lifecycleType("RESIGNATION").engineerId(engineerId).templateId(template.getId())
                .templateVersion(template.getVersionNo()).anchorDate(LocalDate.now()).status("ACTIVE")
                .title("ENT-FE-C3b").applicantUserId(hr.getId()).engineerSnapshotJson("{}")
                .createdBy(hr.getId()).updatedBy(hr.getId()).build();
        caseMapper.insert(lcCase);
        for (String code : List.of("RESIGN_ASSET_RETURN", "RESIGN_DOC_RETENTION")) {
            taskMapper.insert(LifecycleTask.builder().caseId(lcCase.getId()).taskCode(code).taskName(code)
                    .dueDate(LocalDate.now().plusDays(7)).assigneeRole("HR").isMandatory(1).isBlocking(1)
                    .evidenceType("NONE").isEngineerVisible(1).status("COMPLETED")
                    .createdBy(hr.getId()).updatedBy(hr.getId()).build());
        }
        return lcCase.getId();
    }

    /** 組織と初版の親子履歴を作る（writer を通さない。各文は autocommit）。 */
    private long insertOrganization() {
        String code = "C3B-" + SEQUENCE.incrementAndGet();
        jdbc.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, parent_id, valid_from, status) "
                + "VALUES (?, ?, ?, '部', NULL, ?, '有効')", LEGAL_ENTITY_ID, code, "ENT-FE-C3b組織 " + code, VALID_FROM);
        long id = jdbc.queryForObject("SELECT id FROM m_organization_unit WHERE code = ?", Long.class, code);
        jdbc.update("INSERT INTO t_organization_relation_history (organization_id, parent_id, status, valid_from) "
                + "VALUES (?, NULL, '有効', ?)", id, VALID_FROM);
        return id;
    }

    private SysUser insertUser(String role) {
        long seq = SEQUENCE.incrementAndGet();
        SysUser user = SysUser.builder().tenantId(TENANT).username("ent_fe_c3b_" + seq).password("pass")
                .realName("ENT-FE-C3b試験" + seq).email("ent-fe-c3b-" + seq + "@example.com").role(role).status(1).build();
        sysUserMapper.insert(user);
        return sysUserMapper.selectById(user.getId());
    }

    /** privacy-admin に所属し、OIDC でログインできる管理者にする。 */
    private FeatureEnablementActor privacyAdmin(long userId) {
        jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_by, deleted_flag) "
                + "VALUES (?, ?, ?, 1, 0)", TENANT, userId, privacyAdminGroupId);
        jdbc.update("INSERT INTO t_user_external_identity (tenant_id, user_id, provider_id, subject, review_status, "
                        + "reviewed_at, reviewed_by, deleted_flag) VALUES (?, ?, ?, ?, 'APPROVED', ?, 1, 0)", TENANT,
                userId, providerId, "ent-fe-c3b-" + userId, LocalDateTime.of(2026, 11, 1, 10, 0));
        return FeatureEnablementActors.of(userId, sysUserMapper.selectById(userId).getUsername());
    }

    private void removePrivacyAdministrators() {
        jdbc.update("UPDATE t_user_permission_group SET deleted_flag = 1 WHERE tenant_id = ? AND group_id = ?", TENANT,
                privacyAdminGroupId);
    }

    private int status(long userId) {
        return jdbc.queryForObject("SELECT status FROM sys_user WHERE id = ?", Integer.class, userId);
    }

    private String caseStatus(long caseId) {
        return jdbc.queryForObject("SELECT status FROM t_lifecycle_case WHERE id = ?", String.class, caseId);
    }

    private int deniedAudits() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_audit_log WHERE application_code = ? AND uri LIKE "
                + "'%unverifiable=%'", Integer.class, AdministratorContinuityGuard.AUDIT_APPLICATION_CODE);
    }

    /** 後の操作が、先の操作の transaction が持つ {@code table} の行の lock を待っていることを確かめる。 */
    private void awaitWait(AtomicLong blockerConnection, String table, Future<?> waiter) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (waiter.isDone()) {
                waiter.get();
                fail("後の操作が先の操作の " + table + " の lock を待たずに終わりました");
            }
            if (blockerConnection.get() > 0 && !InnoDbRecordLockWaits.waitEdgesOwnedBy(jdbc, blockerConnection.get(), table,
                    "PRIMARY").isEmpty()) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(50);
        }
        fail("後の操作が先の操作の " + table + " の行の lock を待つことを確認できませんでした");
    }

    private void bind(long userId, String role) {
        SysUser user = sysUserMapper.selectById(userId);
        LoginUser principal = new LoginUser(user, List.of(new SimpleGrantedAuthority("ROLE_" + role)), TENANT);
        Authentication authentication = new UsernamePasswordAuthenticationToken(principal, "n/a", principal.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(authentication);
        AccountingTenantContextHolder.setTenantId(TENANT);
    }

    private static void clearContexts() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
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
                throw new IllegalStateException("もう一方の操作を待てませんでした");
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
