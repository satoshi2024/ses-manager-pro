package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.config.AdministratorStartupConditions;
import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.ProductionSecurityConfigurationValidator;
import com.ses.entity.SysUser;
import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserExternalIdentityMapper;
import com.ses.mapper.UserMfaMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.privacy.production.PrivacyProductionConfigurationValidator;
import com.ses.service.AuditLogService;
import com.ses.service.SysUserService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doReturn;

/**
 * RB-ADMIN-GUARD: 実際の利用者管理・権限group割当のserviceと、実際の起動時検査（{@link ProductionSecurityConfigurationValidator}・
 * {@link PrivacyProductionConfigurationValidator}。H2の実mapperで数える）をつないで、本番の判定では起動時検査を満たさなくなる
 * 無効化・削除・role変更・username変更・privacy-adminの解除を拒否し、prod以外では従来どおり通すことを確かめる。
 *
 * <p>起動時検査は {@code @Profile("prod")} のため、この試験では同じクラスを試験用の設定（fixtureのtenant・issuer・
 * break-glass username）で作り、{@link AdministratorStartupConditions} として登録する（起動時の {@code validate} は呼ばない）。
 * prodの判定（{@code Environment#acceptsProfiles}）だけを {@code isActive} の差替えで切り替える。数えるのはfixtureの
 * providerにlinkした管理者と、fixtureのbreak-glass usernameだけ（seedの管理者は数えない）。拒否の監査はtransactionの完了後に
 * 書くため、監査serviceはmockにしてcommitする行を作らない（rollback・lockの直列化・監査の行は実MySQLの
 * {@code AdministratorContinuityGuardMySqlTest} が見る）。</p>
 *
 * <p>serviceは試験のtransactionへ参加するため、試験のtransactionを加防護のwriterと同じ READ_COMMITTED で始める
 * （guardは実際のtransactionの分離レベルを確かめ、READ_COMMITTED でなければ確認できないとして拒否する）。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional(isolation = Isolation.READ_COMMITTED)
class AdministratorContinuityGuardH2Test {

    private static final String TENANT = "default";
    private static final String ISSUER = "https://idp.example.invalid/rb-admin-guard-h2";
    private static final String BREAK_GLASS_A = "rb-guard-h2-bg-a";
    private static final String BREAK_GLASS_B = "rb-guard-h2-bg-b";
    /** permission-group-seed-h2.sql の role-admin・privacy-admin。 */
    private static final long ROLE_ADMIN_GROUP = 1L;
    private static final long PRIVACY_ADMIN_GROUP = 6L;

    @MockitoSpyBean
    private AdministratorContinuityGuard guard;
    @MockitoBean
    private AuditLogService auditLogService;
    @Autowired
    private SysUserService sysUserService;
    @Autowired
    private com.ses.service.ExternalIdentityProvisioningService externalIdentityProvisioningService;
    @Autowired
    private PermissionGroupManagementService permissionGroupManagementService;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private UserPermissionGroupMapper userPermissionGroupMapper;
    @Autowired
    private JdbcTemplate jdbc;

    private long providerId;
    private SysUser operator;

    /** guard 経由の起動時検査が読む NF07 の開放状態の部品（J-17。試験ごとに戻す）。 */
    private static final java.util.concurrent.atomic.AtomicReference<com.ses.privacy.production.PrivacyEnablementStateReader>
            STATE_READER = new java.util.concurrent.atomic.AtomicReference<>();

    /** 起動時検査が読むログインの方式（ENT-AUTH-F1 裁定8。既定は無し = OIDC の数え方。試験ごとに戻す）。 */
    private static final java.util.concurrent.atomic.AtomicReference<com.ses.config.LoginModePolicy> LOGIN_MODE =
            new java.util.concurrent.atomic.AtomicReference<>();

    @Autowired
    private com.ses.mapper.FeatureEnablementStateMapper featureStateMapper;
    @Autowired
    private com.ses.mapper.FeatureEnablementGenerationMapper featureGenerationMapper;

    @TestConfiguration
    static class StartupConditionsConfiguration {

        @Bean
        AdministratorStartupConditions securityStartupConditions(SysUserMapper sysUserMapper,
                                                                 UserMfaMapper userMfaMapper,
                                                                 PermissionGroupMapper permissionGroupMapper,
                                                                 IdentityProviderMapper identityProviderMapper,
                                                                 UserExternalIdentityMapper userExternalIdentityMapper) {
            ProductionSecurityConfigurationValidator validator = new ProductionSecurityConfigurationValidator(
                    conditionProperties(), null, null, sysUserMapper, userMfaMapper, permissionGroupMapper, null, null);
            validator.setIdentityProviderMapper(identityProviderMapper);
            validator.setUserExternalIdentityMapper(userExternalIdentityMapper);
            return () -> {
                validator.setLoginModePolicy(LOGIN_MODE.get());
                return validator.checkAdministratorConditions();
            };
        }

        @Bean
        AdministratorStartupConditions privacyStartupConditions(PermissionGroupMapper permissionGroupMapper,
                                                                UserPermissionGroupMapper userPermissionGroupMapper,
                                                                IdentityProviderMapper identityProviderMapper) {
            PrivacyProductionConfigurationValidator validator = new PrivacyProductionConfigurationValidator((com.ses.featureenablement.state.FeatureEnablementStateSource) null,
                    conditionProperties(), permissionGroupMapper, userPermissionGroupMapper, identityProviderMapper);
            // J-17 の試験が NF07 の開放状態を読む部品を差し替える（既定は無し = NF07 を DB で管理しない従来の判定）
            return () -> {
                validator.setEnablementStateReader(STATE_READER.get());
                validator.setLoginModePolicy(LOGIN_MODE.get());
                return validator.checkAdministratorConditions();
            };
        }

        private static OidcSecurityProperties conditionProperties() {
            OidcSecurityProperties properties = new OidcSecurityProperties();
            properties.setTenantId(TENANT);
            properties.setIssuerUri(ISSUER);
            properties.setBreakGlassUsernames(new LinkedHashSet<>(List.of(BREAK_GLASS_A)));
            return properties;
        }
    }

    @BeforeEach
    void setUp() {
        doReturn(true).when(guard).isActive();
        // fixture の id は DB に採番させる（固定の id を入れると、H2 の MySQL mode は採番の値をその id の次へ進めるため、試験の中で
        // createUser が採番した id と、次に入れる固定の id が重なっていた。試験の行は transaction の rollback で消える）
        providerId = insertReturningId("INSERT INTO m_identity_provider (tenant_id, provider_type, issuer_uri, client_id, "
                + "enabled, deleted_flag) VALUES (?, 'OIDC', ?, 'rb-guard-h2-client', 1, 0)", TENANT, ISSUER);
        operator = sysUserMapper.selectById(user("rb-guard-h2-operator", "管理者"));
        AccountingTenantContextHolder.setTenantId(TENANT);
        SecurityContextHolder.getContext().setAuthentication(authentication());
    }

    @AfterEach
    void tearDown() {
        STATE_READER.set(null);
        LOGIN_MODE.set(null);
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 本番では無効化で日常の管理者が2名を割るなら拒否し割らない無効化は通す() {
        long first = linkedAdmin("ops-a");
        long second = linkedAdmin("ops-b");
        linkedAdmin("ops-c");

        assertDoesNotThrow(() -> sysUserService.updateUserStatus(first, 0, authentication()));
        BusinessException rejected = assertThrows(BusinessException.class,
                () -> sysUserService.updateUserStatus(second, 0, authentication()));

        assertRejected(rejected, "error.user.adminContinuity.dailyAdministrators", 1, 2);
    }

    /** ENT-AUTH-F2: 外部 ID の登録の解除も、OIDC でログインできる管理者（承認済みの登録を持つ管理者）が2名を割るなら拒否する。 */
    @Test
    void 本番では外部IDの登録の解除で日常の管理者が2名を割るなら拒否し割らない解除は通す() {
        long first = linkedAdmin("ops-a");
        long second = linkedAdmin("ops-b");
        linkedAdmin("ops-c");

        assertDoesNotThrow(() -> externalIdentityProvisioningService.revoke(providerId, linkOf(first), first));
        assertEquals("REVOKED", jdbc.queryForObject("SELECT review_status FROM t_user_external_identity WHERE user_id = ?",
                String.class, first));
        BusinessException rejected = assertThrows(BusinessException.class,
                () -> externalIdentityProvisioningService.revoke(providerId, linkOf(second), second));

        assertRejected(rejected, "error.user.adminContinuity.dailyAdministrators", 1, 2);
    }

    @Test
    void prod以外では起動時検査を割る無効化も従来どおり通す() {
        doReturn(false).when(guard).isActive();
        long first = linkedAdmin("ops-a");
        linkedAdmin("ops-b");
        linkedAdmin("ops-c");

        assertDoesNotThrow(() -> sysUserService.updateUserStatus(first, 0, authentication()));
        assertEquals(0, jdbc.queryForObject("SELECT status FROM sys_user WHERE id = ?", Integer.class, first));
    }

    @Test
    void prod以外では起動時検査を割る削除とrole変更も従来どおり通す() {
        doReturn(false).when(guard).isActive();
        long deleted = linkedAdmin("ops-a");
        long demoted = linkedAdmin("ops-b");
        linkedAdmin("ops-c");
        SysUser body = new SysUser();
        body.setRole("マネージャー");

        assertDoesNotThrow(() -> sysUserService.deleteUser(deleted, authentication()));
        assertDoesNotThrow(() -> sysUserService.updateUser(demoted, body, authentication()));

        assertEquals(1, jdbc.queryForObject("SELECT deleted_flag FROM sys_user WHERE id = ?", Integer.class, deleted));
        assertEquals("マネージャー", jdbc.queryForObject("SELECT role FROM sys_user WHERE id = ?", String.class, demoted));
    }

    @Test
    void 本番では削除で日常の管理者が2名を割るなら拒否する() {
        long first = linkedAdmin("ops-a");
        linkedAdmin("ops-b");

        BusinessException rejected = assertThrows(BusinessException.class,
                () -> sysUserService.deleteUser(first, authentication()));

        assertRejected(rejected, "error.user.adminContinuity.dailyAdministrators", 1, 2);
    }

    @Test
    void 本番ではrole変更で日常の管理者が2名を割るなら拒否する() {
        long first = linkedAdmin("ops-a");
        linkedAdmin("ops-b");
        SysUser body = new SysUser();
        body.setRole("マネージャー");

        BusinessException rejected = assertThrows(BusinessException.class,
                () -> sysUserService.updateUser(first, body, authentication()));

        assertRejected(rejected, "error.user.adminContinuity.dailyAdministrators", 1, 2);
    }

    @Test
    void 本番ではbreak_glass管理者のusername変更は起動時検査の照合を外すため拒否する() {
        long breakGlass = breakGlassAdmin(BREAK_GLASS_A);
        SysUser body = new SysUser();
        body.setUsername(BREAK_GLASS_A + "-renamed");

        BusinessException rejected = assertThrows(BusinessException.class,
                () -> sysUserService.updateUser(breakGlass, body, authentication()));

        assertRejected(rejected, "error.user.adminContinuity.breakGlassAdministrators", 0, 1);
    }

    @Test
    void 本番ではprivacy_adminの解除で2名を割るなら拒否する() {
        // role-admin は privacy.* を拒否する（V191）ため、privacy管理者は privacy-admin だけに所属する。
        long first = linkedAdmin("privacy-a", PRIVACY_ADMIN_GROUP);
        linkedAdmin("privacy-b", PRIVACY_ADMIN_GROUP);

        BusinessException rejected = assertThrows(BusinessException.class,
                () -> permissionGroupManagementService.replaceAssignments(first, Set.of(ROLE_ADMIN_GROUP),
                        authentication()));

        assertRejected(rejected, "error.user.adminContinuity.privacyAdministrators", 1, 2);
    }

    /**
     * J-17（design §14。review rb-fe-c P2-4）: NF07 を DB の開放状態で管理する間、保持・保全と DSAR が閉じていれば、
     * privacy-admin を2名未満にする解除を拒否しない。開いている時は拒否し、開放状態を読めなければ確認できない
     * として拒否する（実際の guard の READ_COMMITTED の transaction と実 SQL で確かめる）。
     */
    @Test
    void 本番でNF07が閉じていればprivacy_adminの解除を拒否せず開いていれば拒否する() {
        STATE_READER.set(databaseReader(featureStateMapper));
        long first = linkedAdmin("privacy-c", PRIVACY_ADMIN_GROUP);
        long second = linkedAdmin("privacy-d", PRIVACY_ADMIN_GROUP);

        assertDoesNotThrow(() -> permissionGroupManagementService.replaceAssignments(first, Set.of(ROLE_ADMIN_GROUP),
                authentication()), "NF07 が閉じていれば判定しない");

        linkedAdmin("privacy-e", PRIVACY_ADMIN_GROUP);
        openNf07("NF07_RETENTION");
        BusinessException rejected = assertThrows(BusinessException.class,
                () -> permissionGroupManagementService.replaceAssignments(second, Set.of(ROLE_ADMIN_GROUP),
                        authentication()));
        assertRejected(rejected, "error.user.adminContinuity.privacyAdministrators", 1, 2);
    }

    /**
     * ENT-FE-C1: guard は開いているか（{@code openLike}）だけを見る。閉じている間は解除を拒まず、開いた後（NF07 の保持・保全）は拒む。
     * 閉じれば再び拒まない。
     */
    @Test
    void 本番でNF07が閉じていれば解除でき開いた後は拒否し閉じれば解除できる() {
        STATE_READER.set(databaseReader(featureStateMapper));
        long first = linkedAdmin("privacy-f", PRIVACY_ADMIN_GROUP);
        long second = linkedAdmin("privacy-g", PRIVACY_ADMIN_GROUP);
        linkedAdmin("privacy-h", PRIVACY_ADMIN_GROUP);
        assertDoesNotThrow(() -> permissionGroupManagementService.replaceAssignments(first, Set.of(ROLE_ADMIN_GROUP),
                authentication()), "閉じている間は判定しない");

        openNf07("NF07_RETENTION");
        BusinessException rejected = assertThrows(BusinessException.class,
                () -> permissionGroupManagementService.replaceAssignments(second, Set.of(ROLE_ADMIN_GROUP),
                        authentication()));
        assertRejected(rejected, "error.user.adminContinuity.privacyAdministrators", 1, 2);

        jdbc.update("UPDATE t_feature_enablement_state SET state = 'MANUALLY_CLOSED', closed_reason = 'MANUAL_OTHER', "
                + "closed_by = ?, closed_at = TIMESTAMP '2026-11-23 10:00:00' WHERE tenant_id = ? AND feature_key = "
                + "'NF07_RETENTION'", operator.getId(), TENANT);
        assertDoesNotThrow(() -> permissionGroupManagementService.replaceAssignments(second, Set.of(ROLE_ADMIN_GROUP),
                authentication()), "閉じた後は判定しない");
    }

    @Test
    void 本番でNF07の開放状態を読めなければ利用者の管理の変更を確認できないとして拒否する() {
        com.ses.mapper.FeatureEnablementStateMapper broken = org.mockito.Mockito.mock(
                com.ses.mapper.FeatureEnablementStateMapper.class);
        org.mockito.Mockito.when(broken.selectByTenant(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new IllegalStateException("io"));
        STATE_READER.set(databaseReader(broken));
        long first = linkedAdmin("ops-u");
        linkedAdmin("ops-v");
        linkedAdmin("ops-w");
        linkedAdmin("ops-x");

        BusinessException rejected = assertThrows(BusinessException.class,
                () -> sysUserService.updateUserStatus(first, 0, authentication()));
        assertEquals(409, rejected.getCode());
        assertEquals(AdministratorContinuityGuard.UNVERIFIABLE_MESSAGE_KEY, rejected.getMessageKey());
    }

    /**
     * ENT-FE-C3b の P2-1: 3つの条件（OIDC の管理者・break-glass の管理者・privacy-admin）は、どれも role が管理者の利用者だけを数える。
     * 管理者でない利用者の停止で判定を省く根拠なので、実 SQL で固定する（条件が管理者以外も数えるようになれば、判定の省略が漏れになる）。
     */
    @Test
    void 三つの条件はどれも管理者だけを数え管理者でない利用者の停止で変わらない() {
        linkedAdmin("count-a", PRIVACY_ADMIN_GROUP);
        linkedAdmin("count-b", PRIVACY_ADMIN_GROUP);
        long breakGlass = breakGlassAdmin(BREAK_GLASS_A);
        long other = linkedAdmin("count-c", PRIVACY_ADMIN_GROUP);
        java.util.Map<String, Integer> all = counts();
        assertEquals(java.util.Map.of("DAILY_ADMINISTRATORS", 3, "BREAK_GLASS_ADMINISTRATORS", 1, "PRIVACY_ADMINISTRATORS", 3),
                all);
        for (String role : List.of("要員", "営業", "HR", "マネージャー")) {
            jdbc.update("UPDATE sys_user SET role = ? WHERE id IN (?, ?)", role, other, breakGlass);
            java.util.Map<String, Integer> active = counts();
            assertEquals(java.util.Map.of("DAILY_ADMINISTRATORS", 2, "BREAK_GLASS_ADMINISTRATORS", 0,
                    "PRIVACY_ADMINISTRATORS", 2), active, role + " は OIDC の連携・MFA・privacy-admin の所属があっても数えない");
            jdbc.update("UPDATE sys_user SET status = 0 WHERE id IN (?, ?)", other, breakGlass);
            assertEquals(active, counts(), role + " の停止で人数は変わらない");
            jdbc.update("UPDATE sys_user SET status = 1 WHERE id IN (?, ?)", other, breakGlass);
        }
    }

    /**
     * ENT-AUTH-F1 裁定8: LOCAL の方式の三つの条件は、外部 ID の連携の代わりに「local でログインできる」（有効な管理者でパスワードを持つ）で
     * 数える。認証アプリの登録は数えない。緊急の口座と管理者でない利用者・パスワードの無い利用者は数えない（seed の管理者がいるため差で見る）。
     */
    @Test
    void LOCALの方式の三つの条件は初回の設定を終えた有効な管理者を数え緊急の口座と管理者でない利用者と設定の前の管理者を除く() {
        org.springframework.mock.env.MockEnvironment environment = new org.springframework.mock.env.MockEnvironment();
        environment.setActiveProfiles("prod");
        environment.setProperty(com.ses.config.LoginMode.PROPERTY, "LOCAL");
        LOGIN_MODE.set(new com.ses.config.LoginModePolicy(environment, java.util.Map::of, java.util.Properties::new));
        java.util.Map<String, Integer> before = counts();

        // 初回の設定を終えた管理者（a は認証アプリを登録済み。b は管理者に解除され、使い終えた設定コードの行も保存期間で消えた。
        // 登録の由来 ADMIN_RESET が残るため数える。ENT-AUTH-F1b P3-1・F1c P2-N1）
        long a = user("rb-guard-h2-local-a", "管理者");
        member(a, PRIVACY_ADMIN_GROUP);
        enrolled(a);
        long b = user("rb-guard-h2-local-b", "管理者");
        member(b, PRIVACY_ADMIN_GROUP);
        resetByAdministrator(b);
        // 一度も登録していない管理者（作成の時の誰も知らないパスワードのまま・登録の途中の secret だけ）は数えない
        long notSetUp = user("rb-guard-h2-local-new", "管理者");
        member(notSetUp, PRIVACY_ADMIN_GROUP);
        long pendingOnly = user("rb-guard-h2-local-pending", "管理者");
        member(pendingOnly, PRIVACY_ADMIN_GROUP);
        jdbc.update("INSERT INTO t_user_mfa (tenant_id, user_id, pending_totp_secret, pending_key_version, pending_created_at, "
                + "deleted_flag) VALUES (?, ?, 'v1:rb-guard-h2-pending', 'v1', ?, 0)", TENANT, pendingOnly, LocalDateTime.of(2026, 11, 1, 10, 0));
        long breakGlass = breakGlassAdmin(BREAK_GLASS_A);
        member(breakGlass, PRIVACY_ADMIN_GROUP);
        long noPassword = user("rb-guard-h2-local-nopw", "管理者");
        member(noPassword, PRIVACY_ADMIN_GROUP);
        enrolled(noPassword);
        jdbc.update("UPDATE sys_user SET password = '' WHERE id = ?", noPassword);
        long sales = user("rb-guard-h2-local-sales", "営業");
        member(sales, PRIVACY_ADMIN_GROUP);
        enrolled(sales);

        java.util.Map<String, Integer> after = counts();
        assertEquals(before.get("DAILY_ADMINISTRATORS") + 2, after.get("DAILY_ADMINISTRATORS"), "外部 ID の連携は要らない");
        assertEquals(before.get("PRIVACY_ADMINISTRATORS") + 2, after.get("PRIVACY_ADMINISTRATORS"));
        assertEquals(1, after.get("BREAK_GLASS_ADMINISTRATORS"));
        // F1c P3-c: 日常の管理者と privacy-admin の2つの照会は、privacy-admin だけに属する同じ利用者を同じに数える（条件の片方だけを
        // 変えたら分かる）
        Set<String> onlyPrivacyGroup = Set.of("rb-guard-h2-local-a", "rb-guard-h2-local-b", "rb-guard-h2-local-new",
                "rb-guard-h2-local-pending", "rb-guard-h2-local-nopw");
        Set<String> daily = new java.util.TreeSet<>(sysUserMapper.selectLocalDailyAdministratorUsernames(TENANT, "管理者"));
        daily.retainAll(onlyPrivacyGroup);
        Set<String> privacy = new java.util.TreeSet<>(userPermissionGroupMapper.selectEffectiveLocalPrivacyAdminUsernames(TENANT, "管理者"));
        privacy.retainAll(onlyPrivacyGroup);
        assertEquals(Set.of("rb-guard-h2-local-a", "rb-guard-h2-local-b"), daily);
        assertEquals(daily, privacy);

        // 同じ利用者を OIDC の数え方で見ると、連携が無いため日常の管理者・privacy-admin に数えない
        LOGIN_MODE.set(null);
        java.util.Map<String, Integer> oidc = counts();
        linkedAdmin("local-linked", PRIVACY_ADMIN_GROUP);
        assertEquals(oidc.get("PRIVACY_ADMINISTRATORS") + 1, counts().get("PRIVACY_ADMINISTRATORS"));

        // 初回の設定を終えると数える
        LOGIN_MODE.set(new com.ses.config.LoginModePolicy(environment, java.util.Map::of, java.util.Properties::new));
        enrolled(notSetUp);
        assertEquals(after.get("DAILY_ADMINISTRATORS") + 1, counts().get("DAILY_ADMINISTRATORS"));
    }

    private void enrolled(long userId) {
        jdbc.update("INSERT INTO t_user_mfa (tenant_id, user_id, encrypted_totp_secret, secret_key_version, enabled_at, "
                + "deleted_flag) VALUES (?, ?, 'v1:rb-guard-h2', 'v1', ?, 0)", TENANT, userId, LocalDateTime.of(2026, 11, 1, 10, 0));
    }

    /** 管理者の解除の後（{@code UserMfaMapper#clear} と同じ列: secret と登録日時を消し、登録の由来 ADMIN_RESET を残す）。 */
    private void resetByAdministrator(long userId) {
        jdbc.update("INSERT INTO t_user_mfa (tenant_id, user_id, encrypted_totp_secret, secret_key_version, enabled_at, enrollment_origin, "
                + "enrollment_origin_at, deleted_flag) VALUES (?, ?, NULL, NULL, NULL, 'ADMIN_RESET', ?, 0)", TENANT, userId,
                LocalDateTime.of(2026, 11, 10, 9, 0));
    }

    /** 管理者でない利用者の停止・権限 group の置換は、NF07 の世代の行を lock しない（行も作らない）。管理者の変更は lock する。 */
    @Test
    void 世代の行をlockするのは対象に管理者がいる時だけ() {
        STATE_READER.set(databaseReader(featureStateMapper));
        jdbc.update("DELETE FROM t_feature_enablement_generation WHERE tenant_id = ?", TENANT);
        long member = user("rb-guard-h2-sales", "営業");
        member(member, 2L);
        assertDoesNotThrow(() -> sysUserService.updateUserStatus(member, 0, authentication()));
        assertDoesNotThrow(() -> permissionGroupManagementService.replaceAssignments(member, Set.of(), authentication()));
        SysUser created = new SysUser();
        created.setUsername("rb-guard-h2-created2");
        created.setPassword("Passw0rd123");
        created.setRealName("作成");
        created.setRole("営業");
        assertDoesNotThrow(() -> sysUserService.createUser(created, authentication()));
        assertEquals(0, generations(), "管理者を含まない変更は世代の行に触れない");

        long admin = linkedAdmin("lock-a");
        assertDoesNotThrow(() -> sysUserService.updateUserStatus(admin, 0, authentication()));
        assertEquals(1, generations(), "管理者の停止は世代の行を lock する（無ければ作る）");
    }

    /**
     * ENT-FE-C4（c3b P3-4）: 営業から管理者への昇格は人数を増やすだけなので判定せず（NF07 が開いていて1名でも通る）、世代の行にも触れない。
     * 入れ子の権限 group の再割当も同じ。逆の降格は判定し、割るなら拒否する。
     */
    @Test
    void 管理者への昇格は判定せず世代の行をlockしないが降格は判定する() {
        STATE_READER.set(databaseReader(featureStateMapper));
        openNf07("NF07_RETENTION");
        linkedAdmin("promote-a", PRIVACY_ADMIN_GROUP);
        linkedAdmin("promote-b", PRIVACY_ADMIN_GROUP);
        jdbc.update("DELETE FROM t_feature_enablement_generation WHERE tenant_id = ?", TENANT);
        long member = user("rb-guard-h2-promoted", "営業");
        member(member, 2L);
        SysUser promote = new SysUser();
        promote.setRole("管理者");
        assertDoesNotThrow(() -> sysUserService.updateUser(member, promote, authentication()));
        assertEquals("管理者", jdbc.queryForObject("SELECT role FROM sys_user WHERE id = ?", String.class, member));
        assertEquals(0, generations(), "昇格は世代の行に触れない");

        long third = linkedAdmin("promote-c", PRIVACY_ADMIN_GROUP);
        linkedAdmin("promote-d");
        SysUser demote = new SysUser();
        demote.setRole("マネージャー");
        assertDoesNotThrow(() -> sysUserService.updateUser(third, demote, authentication()), "3名から2名は割らない");
        assertEquals(1, generations(), "降格は世代の行を lock する");
        long second = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = 'rb-guard-h2-promote-b'", Long.class);
        BusinessException rejected = assertThrows(BusinessException.class,
                () -> sysUserService.updateUser(second, demote, authentication()));
        assertEquals(400, rejected.getCode());
    }

    private int generations() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM t_feature_enablement_generation WHERE tenant_id = ?", Integer.class,
                TENANT);
    }

    @Autowired
    private List<AdministratorStartupConditions> startupConditions;

    private java.util.Map<String, Integer> counts() {
        java.util.Map<String, Integer> counts = new java.util.TreeMap<>();
        startupConditions.forEach(source -> source.checkAdministratorConditions()
                .forEach(check -> counts.put(check.condition().name(), check.count())));
        return counts;
    }

    /** NF07 を DB の源で読む部品。 */
    private com.ses.privacy.production.PrivacyEnablementStateReader databaseReader(
            com.ses.mapper.FeatureEnablementStateMapper stateMapper) {
        com.ses.featureenablement.config.FeatureEnablementProperties properties =
                new com.ses.featureenablement.config.FeatureEnablementProperties();
        properties.setSource(com.ses.featureenablement.config.FeatureEnablementProperties.Source.DATABASE);
        return new com.ses.privacy.production.PrivacyEnablementStateReader(properties, stateMapper, featureGenerationMapper,
                com.ses.featureenablement.state.FeatureEnablementTenant.fixed(TENANT), java.time.Clock.systemUTC());
    }

    /** NF07 の開放単位を DB で開く（開放状態の行）。 */
    private void openNf07(String featureKey) {
        jdbc.update("INSERT INTO t_feature_enablement_state (tenant_id, feature_key, state, version, opened_by, opened_at, "
                        + "updated_at) VALUES (?, ?, 'OPEN', 1, ?, TIMESTAMP '2026-11-20 10:00:00', "
                        + "TIMESTAMP '2026-11-20 10:00:00')", TENANT, featureKey, operator.getId());
    }

    @Test
    void 本番でも前から満たさない条件は拒否せず作成も通す() {
        // 日常の管理者は1名（bootstrapで揃えている途中）。緊急の口座・privacy-adminも前から満たさない。
        long first = linkedAdmin("ops-a");

        assertDoesNotThrow(() -> sysUserService.updateUserStatus(first, 0, authentication()));
        SysUser created = new SysUser();
        created.setUsername("rb-guard-h2-created");
        created.setPassword("Passw0rd123");
        created.setRealName("作成");
        created.setRole("管理者");
        assertDoesNotThrow(() -> sysUserService.createUser(created, authentication()));
    }

    private static void assertRejected(BusinessException rejected, String key, int after, int required) {
        assertEquals(400, rejected.getCode());
        assertEquals(key, rejected.getMessageKey());
        assertArrayEquals(new Object[] {after, required}, rejected.getArgs());
    }

    private Authentication authentication() {
        LoginUser principal = new LoginUser(operator, List.of(new SimpleGrantedAuthority("ROLE_管理者")), TENANT);
        return new UsernamePasswordAuthenticationToken(principal, "n/a", principal.getAuthorities());
    }

    /** fixtureのproviderにAPPROVEDの外部identity linkを持ち、OIDCでログインできる有効な管理者（role-admin所属）。 */
    private long linkedAdmin(String name) {
        return linkedAdmin(name, ROLE_ADMIN_GROUP);
    }

    private long linkedAdmin(String name, long groupId) {
        long id = user("rb-guard-h2-" + name, "管理者");
        member(id, groupId);
        jdbc.update("INSERT INTO t_user_external_identity (tenant_id, user_id, provider_id, subject, review_status, "
                        + "reviewed_at, reviewed_by, deleted_flag) VALUES (?, ?, ?, ?, 'APPROVED', ?, 1, 0)",
                TENANT, id, providerId, "rb-guard-h2-subject-" + id, LocalDateTime.of(2026, 11, 1, 10, 0));
        return id;
    }

    /** MFA登録済みの有効な管理者（break-glass username）。 */
    private long breakGlassAdmin(String username) {
        long id = user(username, "管理者");
        member(id, ROLE_ADMIN_GROUP);
        jdbc.update("INSERT INTO t_user_mfa (tenant_id, user_id, encrypted_totp_secret, secret_key_version, enabled_at, "
                + "deleted_flag) VALUES (?, ?, 'v1:rb-guard-h2', 'v1', ?, 0)", TENANT, id, LocalDateTime.of(2026, 11, 1, 10, 0));
        return id;
    }

    private long linkOf(long userId) {
        return jdbc.queryForObject("SELECT id FROM t_user_external_identity WHERE user_id = ? AND provider_id = ?",
                Long.class, userId, providerId);
    }

    private long user(String username, String role) {
        return insertReturningId("INSERT INTO sys_user (username, password, real_name, role, status, tenant_id, deleted_flag) "
                + "VALUES (?, 'unused', ?, ?, 1, ?, 0)", username, username, role, TENANT);
    }

    /** 1行を入れ、DB が採番した id を返す。 */
    private long insertReturningId(String sql, Object... args) {
        org.springframework.jdbc.support.GeneratedKeyHolder keys = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(connection -> {
            java.sql.PreparedStatement statement = connection.prepareStatement(sql, new String[] {"id"});
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            return statement;
        }, keys);
        return keys.getKey().longValue();
    }

    private void member(long userId, long groupId) {
        jdbc.update("INSERT INTO t_user_permission_group (tenant_id, user_id, group_id, assigned_by, deleted_flag) "
                + "VALUES (?, ?, ?, 1, 0)", TENANT, userId, groupId);
    }
}
