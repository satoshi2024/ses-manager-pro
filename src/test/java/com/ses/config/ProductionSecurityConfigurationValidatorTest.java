package com.ses.config;

import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserMfaMapper;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProductionSecurityConfigurationValidatorTest {

    @Test
    void prodの開発用既定値は拒否する() {
        OidcSecurityProperties oidc = new OidcSecurityProperties();
        MfaSecurityProperties mfa = new MfaSecurityProperties();
        PersistentSessionProperties session = new PersistentSessionProperties();

        ProductionSecurityConfigurationValidator validator =
                new ProductionSecurityConfigurationValidator(oidc, mfa, session,
                        mock(SysUserMapper.class), mock(UserMfaMapper.class), mock(com.ses.mapper.PermissionGroupMapper.class),
                        new AiConfig(), new com.ses.common.security.OutboundUrlGuard());

        assertThrows(IllegalStateException.class, validator::validate);
    }

    @Test
    void prodは二つの有効な管理者と非既定鍵なら受理する() {
        OidcSecurityProperties oidc = new OidcSecurityProperties();
        oidc.setEnabled(true);
        oidc.setLocalLoginEnabled(false);
        oidc.setBreakGlassLoginEnabled(true);
        // prodではtenant-idが常に必須（review P2-B）
        oidc.setTenantId("default");
        oidc.setBreakGlassUsernames(Set.of("admin-b"));
        oidc.setIssuerUri("https://idp.example/tenant/v2.0");
        oidc.setAuthorizationUri("https://idp.example/authorize");
        oidc.setTokenUri("https://idp.example/token");
        oidc.setJwkSetUri("https://idp.example/jwks");
        oidc.setUserInfoUri("https://idp.example/userinfo");
        oidc.setClientId("client");
        oidc.setClientSecret("secret");
        MfaSecurityProperties mfa = new MfaSecurityProperties();
        mfa.setEncryptionKey("01234567890123456789012345678901");
        PersistentSessionProperties session = new PersistentSessionProperties();
        session.setAllowUntrackedSessions(false);
        session.setHashKey("abcdefghijklmnopqrstuvwxyz123456");

        SysUserMapper mapper = mock(SysUserMapper.class);
        when(mapper.selectByUsername(anyString())).thenAnswer(invocation -> {
            SysUser user = new SysUser();
            user.setUsername(invocation.getArgument(0));
            user.setId("admin-a".equals(invocation.getArgument(0)) ? 1L : 2L);
            user.setRole("管理者");
            user.setStatus(1);
            return user;
        });
        UserMfaMapper userMfaMapper = mock(UserMfaMapper.class);
        when(userMfaMapper.countEnrolled(org.mockito.ArgumentMatchers.eq("default"),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(1);
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        when(permissionGroupMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(1L);
        AiConfig aiConfig = new AiConfig();
        com.ses.common.security.OutboundUrlGuard outboundUrlGuard = new com.ses.common.security.OutboundUrlGuard();
        ProductionSecurityConfigurationValidator validator =
                new ProductionSecurityConfigurationValidator(oidc, mfa, session, mapper, userMfaMapper, permissionGroupMapper,
                        aiConfig, outboundUrlGuard);
        // 緊急の口座以外にOIDCでログインできる日常の管理者（起票1名・承認1名）と、初回bootstrapの完了marker
        com.ses.entity.IdentityProvider provider = new com.ses.entity.IdentityProvider();
        provider.setId(7L);
        provider.setProviderType("OIDC");
        com.ses.mapper.IdentityProviderMapper identityProviderMapper = mock(com.ses.mapper.IdentityProviderMapper.class);
        when(identityProviderMapper.selectEnabledByTenantAndIssuer(org.mockito.ArgumentMatchers.eq("default"),
                anyString())).thenReturn(provider);
        com.ses.mapper.UserExternalIdentityMapper externalIdentityMapper =
                mock(com.ses.mapper.UserExternalIdentityMapper.class);
        when(externalIdentityMapper.selectApprovedActiveUsernamesByRole("default", 7L, "管理者"))
                .thenReturn(java.util.List.of("ops-a", "ops-b", "ops-c"));
        validator.setIdentityProviderMapper(identityProviderMapper);
        validator.setUserExternalIdentityMapper(externalIdentityMapper);
        validator.setBootstrapCompletionLatch(mock(ProductionBootstrapCompletionLatch.class));

        assertDoesNotThrow(validator::validate);

        oidc.setTokenUri("http://idp.example/token");
        assertThrows(IllegalStateException.class, validator::validate);
        oidc.setTokenUri("https://idp.example/token");
        oidc.setIssuerUri("https://user@idp.example/tenant");
        assertThrows(IllegalStateException.class, validator::validate);
        oidc.setIssuerUri("https://idp.example/tenant");

        // ai.provider=gemini かつ不正なapi-urlは本番起動検証で拒否する。
        aiConfig.setProvider("gemini");
        aiConfig.setApiUrl("https://evil.example.com/v1beta/models/x:generateContent");
        assertThrows(IllegalStateException.class, validator::validate);
        aiConfig.setApiUrl("https://generativelanguage.googleapis.com/v1beta/models/gemini-1.5-flash:generateContent");
        assertDoesNotThrow(validator::validate);
    }

    // ---------------------------------------------------------------- MFA の値の範囲（ENT-AUTH-D2 B8）

    @Test
    void MFAの桁数や区切りや試行の上限が安全な範囲に無ければ起動を拒否する() {
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        when(permissionGroupMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(1L);
        MfaSecurityProperties mfa = new MfaSecurityProperties();
        mfa.setEncryptionKey("01234567890123456789012345678901");
        ProductionSecurityConfigurationValidator validator = validProductionValidator(permissionGroupMapper, mfa);
        assertDoesNotThrow(validator::validate, "既定の値");

        java.util.Map<String, java.util.function.ObjIntConsumer<MfaSecurityProperties>> settings = new java.util.LinkedHashMap<>();
        settings.put("MFA_DIGITS", MfaSecurityProperties::setDigits);
        settings.put("MFA_PERIOD_SECONDS", MfaSecurityProperties::setPeriodSeconds);
        settings.put("MFA_CLOCK_SKEW_STEPS", MfaSecurityProperties::setClockSkewSteps);
        settings.put("MFA_RECOVERY_CODE_COUNT", MfaSecurityProperties::setRecoveryCodeCount);
        settings.put("app.security.mfa.max-attempts", MfaSecurityProperties::setMaxAttempts);
        settings.put("app.security.mfa.attempt-window-seconds", MfaSecurityProperties::setAttemptWindowSeconds);
        settings.put("app.security.mfa.lock-seconds", MfaSecurityProperties::setLockSeconds);
        settings.put("app.security.mfa.long-window-max-attempts", MfaSecurityProperties::setLongWindowMaxAttempts);
        java.util.Map<String, int[]> accepted = java.util.Map.of("MFA_DIGITS", new int[]{6},
                "MFA_PERIOD_SECONDS", new int[]{30, 60}, "MFA_CLOCK_SKEW_STEPS", new int[]{0, 1},
                "MFA_RECOVERY_CODE_COUNT", new int[]{5, 20}, "app.security.mfa.max-attempts", new int[]{1, 10},
                "app.security.mfa.attempt-window-seconds", new int[]{60, 3600}, "app.security.mfa.lock-seconds", new int[]{300, 86400},
                "app.security.mfa.long-window-max-attempts", new int[]{5, 50});
        java.util.Map<String, int[]> refused = java.util.Map.of("MFA_DIGITS", new int[]{0, 5, 7, 8},
                "MFA_PERIOD_SECONDS", new int[]{0, 29, 61}, "MFA_CLOCK_SKEW_STEPS", new int[]{-1, 2},
                "MFA_RECOVERY_CODE_COUNT", new int[]{0, 4, 21}, "app.security.mfa.max-attempts", new int[]{0, -1, 11},
                "app.security.mfa.attempt-window-seconds", new int[]{0, 59, 3601}, "app.security.mfa.lock-seconds", new int[]{0, 299, 86401},
                "app.security.mfa.long-window-max-attempts", new int[]{0, 4, 51});
        int[] defaults = {mfa.getDigits(), mfa.getPeriodSeconds(), mfa.getClockSkewSteps(), mfa.getRecoveryCodeCount(),
                mfa.getMaxAttempts(), mfa.getAttemptWindowSeconds(), mfa.getLockSeconds(), mfa.getLongWindowMaxAttempts()};
        int index = 0;
        for (var setting : settings.entrySet()) {
            for (int value : accepted.get(setting.getKey())) {
                setting.getValue().accept(mfa, value);
                assertDoesNotThrow(validator::validate, setting.getKey() + "=" + value);
            }
            for (int value : refused.get(setting.getKey())) {
                setting.getValue().accept(mfa, value);
                IllegalStateException thrown = assertThrows(IllegalStateException.class, validator::validate,
                        setting.getKey() + "=" + value);
                org.assertj.core.api.Assertions.assertThat(thrown).hasMessageContaining(setting.getKey());
            }
            setting.getValue().accept(mfa, defaults[index++]);
            assertDoesNotThrow(validator::validate);
        }
    }

    /** #1527: 確認コードを省略する日数が1〜30に無い時と、管理者・知らないロールを書いた時は起動しない。 */
    @Test
    void 端末を覚える機能の日数とロールが正しくなければ起動を拒否する() {
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        when(permissionGroupMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(1L);
        ProductionSecurityConfigurationValidator validator = validProductionValidator(permissionGroupMapper);
        RememberedDeviceProperties remembered = new RememberedDeviceProperties();
        validator.setRememberedDeviceProperties(remembered);
        assertDoesNotThrow(validator::validate, "既定の値");
        for (int accepted : new int[]{1, 14, 30}) {
            remembered.setDays(accepted);
            assertDoesNotThrow(validator::validate, "日数=" + accepted);
        }
        for (int refused : new int[]{-1, 0, 31}) {
            remembered.setDays(refused);
            IllegalStateException thrown = assertThrows(IllegalStateException.class, validator::validate, "日数=" + refused);
            org.assertj.core.api.Assertions.assertThat(thrown).hasMessageContaining("REMEMBERED_DEVICE_DAYS");
        }
        remembered.setDays(30);
        for (java.util.List<String> accepted : java.util.List.of(java.util.List.<String>of(), java.util.List.of("HR"))) {
            remembered.setRoles(accepted);
            assertDoesNotThrow(validator::validate, "ロール=" + accepted);
        }
        for (String refused : java.util.List.of("管理者", "SALES", "")) {
            remembered.setRoles(java.util.List.of("営業", refused));
            IllegalStateException thrown = assertThrows(IllegalStateException.class, validator::validate, "ロール=" + refused);
            org.assertj.core.api.Assertions.assertThat(thrown).hasMessageContaining("REMEMBERED_DEVICE_ROLES");
        }
    }

    /** #1527: 一般の利用者の操作しない時間が範囲に無ければ起動しない（短すぎると使えず、長すぎると席を離れた端末が残る）。 */
    @Test
    void 一般の利用者の操作しない時間が範囲に無ければ起動を拒否する() {
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        when(permissionGroupMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(1L);
        ProductionSecurityConfigurationValidator validator = validProductionValidator(permissionGroupMapper);
        for (int accepted : new int[]{30, 60, 120}) {
            sessionOf(validator).setEmployeeIdleTimeoutMinutes(accepted);
            assertDoesNotThrow(validator::validate, "分=" + accepted);
        }
        for (int refused : new int[]{-1, 0, 29, 121}) {
            sessionOf(validator).setEmployeeIdleTimeoutMinutes(refused);
            IllegalStateException thrown = assertThrows(IllegalStateException.class, validator::validate, "分=" + refused);
            org.assertj.core.api.Assertions.assertThat(thrown).hasMessageContaining("SESSION_EMPLOYEE_IDLE_TIMEOUT_MINUTES");
        }
    }

    // ---------------------------------------------------------------- NF07 W-5（§3.1.3）

    /** ENT-AUTH-E2 P3-11: 節流と保存期間の値が範囲に無ければ起動しない。 */
    @Test
    void 節流と保存期間の値が安全な範囲に無ければ起動を拒否する() {
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        when(permissionGroupMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(1L);
        ProductionSecurityConfigurationValidator validator = validProductionValidator(permissionGroupMapper);
        java.util.List<java.util.function.BiConsumer<LoginThrottleProperties, AccountRecordProperties>> broken = java.util.List.of(
                (throttle, records) -> throttle.setAccountPerSource(1000000), (throttle, records) -> throttle.setPerSource(1000000),
                (throttle, records) -> throttle.setPerSource(1), (throttle, records) -> throttle.setPerSourceRestricted(0),
                (throttle, records) -> throttle.setWindowSeconds(1), (throttle, records) -> throttle.setBlockSeconds(86400),
                (throttle, records) -> throttle.setKnownSourceDays(3650), (throttle, records) -> records.setRetentionDays(0),
                (throttle, records) -> records.setRetentionDays(89), (throttle, records) -> records.setRetentionDays(3651));
        for (java.util.function.BiConsumer<LoginThrottleProperties, AccountRecordProperties> change : broken) {
            LoginThrottleProperties throttle = new LoginThrottleProperties();
            AccountRecordProperties records = new AccountRecordProperties();
            change.accept(throttle, records);
            validator.setLoginProtection(throttle, records);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, validator::validate);
        }
        for (int days : new int[]{90, 3650}) {
            AccountRecordProperties accepted = new AccountRecordProperties();
            accepted.setRetentionDays(days);
            validator.setLoginProtection(new LoginThrottleProperties(), accepted);
            assertDoesNotThrow(validator::validate);
        }
    }

    /** ENT-AUTH-E B17: 登録の鍵が設定に無い・値が違う時は、直し方を出して起動を止める。 */
    @Test
    void MFAの鍵と登録が合わなければ直し方を出して起動を拒否する() {
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        when(permissionGroupMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(1L);
        com.ses.service.security.impl.MfaKeyInventory inventory = mock(com.ses.service.security.impl.MfaKeyInventory.class);
        ProductionSecurityConfigurationValidator validator = validProductionValidator(permissionGroupMapper);
        validator.setMfaKeyInventory(inventory);
        when(inventory.problems()).thenReturn(java.util.List.of("認証アプリの登録の鍵（version v1）が設定にありません。戻してください"));
        IllegalStateException refused = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, validator::validate);
        org.junit.jupiter.api.Assertions.assertTrue(refused.getMessage().contains("version v1"), refused.getMessage());
        when(inventory.problems()).thenReturn(java.util.List.of());
        assertDoesNotThrow(validator::validate);
    }

    @Test
    void 全体baselineを持つgroupが全てprivacyの拒否行を持てば起動を受理する() {
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        when(permissionGroupMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(1L);
        when(permissionGroupMapper.selectWildcardGroupKeysMissingPrivacyDeny("default")).thenReturn(java.util.List.of());

        assertDoesNotThrow(validProductionValidator(permissionGroupMapper)::validate);
        org.mockito.Mockito.verify(permissionGroupMapper).selectWildcardGroupKeysMissingPrivacyDeny("default");
    }

    @Test
    void 全体baselineを持ちprivacyの拒否行を欠くgroupがあれば起動を止めgroup_keyだけを出す() {
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        when(permissionGroupMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(1L);
        when(permissionGroupMapper.selectWildcardGroupKeysMissingPrivacyDeny("default"))
                .thenReturn(java.util.List.of("ops-copy", "copied-admin"));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                validProductionValidator(permissionGroupMapper)::validate);
        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains("privacy.*"), error.getMessage());
        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains("copied-admin,ops-copy"),
                error.getMessage());
    }

    @Test
    void privacyの拒否不変条件を照会できなければ起動を止める() {
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        when(permissionGroupMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(1L);
        when(permissionGroupMapper.selectWildcardGroupKeysMissingPrivacyDeny("default"))
                .thenThrow(new IllegalStateException("db unavailable"));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                validProductionValidator(permissionGroupMapper)::validate);
        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains("privacy deny不変条件を確認できません"),
                error.getMessage());
        org.junit.jupiter.api.Assertions.assertFalse(error.getMessage().contains("db unavailable"), error.getMessage());
    }

    // ---------------------------------------------------------------- ENT-AUTH-A: 永続session・MFAの鍵の輪番

    /** 永続sessionを無効にすると、失効（パスワードの変更・利用者の無効化・MFAのreset・break-glassの終了）が全て効かなくなる。 */
    @Test
    void 永続sessionを無効にした本番設定は拒否する() {
        ProductionSecurityConfigurationValidator validator = validProductionValidator(grantedPermissionGroups());
        assertDoesNotThrow(validator::validate);

        sessionOf(validator).setEnabled(false);
        IllegalStateException error = assertThrows(IllegalStateException.class, validator::validate);
        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains("永続session")
                && error.getMessage().contains("PERSISTENT_SESSION_ENABLED"), error.getMessage());

        sessionOf(validator).setEnabled(true);
        assertDoesNotThrow(validator::validate);
    }

    /** 輪番の鍵: 空は「無い」と同じ。与えた version は現行でなくても 32 文字以上、現行の version の鍵は必須で開発用の値も不可。 */
    @Test
    void MFAの輪番の鍵は空を無いものとし与えたversionは全て検査する() {
        String key32 = "k".repeat(32);
        ProductionSecurityConfigurationValidator validator = validProductionValidator(grantedPermissionGroups());

        // 未設定（環境変数の placeholder の既定は空）は無いものと同じ
        mfaOf(validator).setKeyring(keyring("", " "));
        assertDoesNotThrow(validator::validate);
        mfaOf(validator).setKeyring(null);
        assertDoesNotThrow(validator::validate);
        mfaOf(validator).setKeyring(keyring(key32, ""));
        assertDoesNotThrow(validator::validate);

        // 現行でない version の鍵も検査する（短い鍵で後から輪番できてしまわないように）
        mfaOf(validator).setKeyring(keyring("", "k".repeat(31)));
        assertMfaKeyRefused(validator, "MFA keyring");

        // 現行を v2 にする: 鍵が無い・短い・開発用の値は拒否し、32 文字以上なら通る
        mfaOf(validator).setCurrentKeyVersion("v2");
        for (String refused : java.util.List.of("", "k".repeat(31), "dev-only-change-this-mfa-key")) {
            mfaOf(validator).setKeyring(keyring(refused, ""));
            assertMfaKeyRefused(validator, "MFA current encryption key");
        }
        mfaOf(validator).setKeyring(keyring(key32, ""));
        assertDoesNotThrow(validator::validate);
        // v1 の鍵（MFA_ENCRYPTION_KEY）は v2 の代わりにならない
        mfaOf(validator).setKeyring(null);
        assertMfaKeyRefused(validator, "MFA current encryption key");
    }

    private static void assertMfaKeyRefused(ProductionSecurityConfigurationValidator validator, String reason) {
        IllegalStateException error = assertThrows(IllegalStateException.class, validator::validate);
        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains(reason), error.getMessage());
    }

    private static java.util.Map<String, String> keyring(String v2, String v3) {
        java.util.Map<String, String> keyring = new java.util.LinkedHashMap<>();
        keyring.put("v2", v2);
        keyring.put("v3", v3);
        return keyring;
    }

    private static com.ses.mapper.PermissionGroupMapper grantedPermissionGroups() {
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        when(permissionGroupMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(1L);
        when(permissionGroupMapper.selectWildcardGroupKeysMissingPrivacyDeny("default")).thenReturn(java.util.List.of());
        return permissionGroupMapper;
    }

    private static PersistentSessionProperties sessionOf(ProductionSecurityConfigurationValidator validator) {
        return (PersistentSessionProperties) org.springframework.test.util.ReflectionTestUtils.getField(validator,
                "sessionProperties");
    }

    private static MfaSecurityProperties mfaOf(ProductionSecurityConfigurationValidator validator) {
        return (MfaSecurityProperties) org.springframework.test.util.ReflectionTestUtils.getField(validator, "mfaProperties");
    }

    // ---------------------------------------------------------------- 管理者の継続性guard（RB-ADMIN-GUARD）

    @Test
    void 継続性guard向けの判定はvalidateと同じ照会でOIDC管理者とbreak_glassを数える() {
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        when(permissionGroupMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(1L);
        when(permissionGroupMapper.selectWildcardGroupKeysMissingPrivacyDeny("default")).thenReturn(java.util.List.of());

        ProductionSecurityConfigurationValidator satisfied = administratorValidator(permissionGroupMapper,
                java.util.List.of("ops-a", "ops-b", "ops-c"), 1);
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of(
                AdministratorConditionCheck.evaluated(AdministratorConditionCheck.Condition.DAILY_ADMINISTRATORS, 3, 2, true),
                AdministratorConditionCheck.evaluated(
                        AdministratorConditionCheck.Condition.BREAK_GLASS_ADMINISTRATORS, 1, 1, true)),
                satisfied.checkAdministratorConditions());
        assertDoesNotThrow(satisfied::validate);

        // 日常の管理者が1名（緊急の口座 admin-b と admin は数えない）・admin-b のMFAが未登録: 起動時検査と同じく両方を満たさない。
        ProductionSecurityConfigurationValidator broken = administratorValidator(permissionGroupMapper,
                java.util.List.of("ops-a", "admin-b", "admin"), 0);
        java.util.List<AdministratorConditionCheck> checks = broken.checkAdministratorConditions();
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of(
                AdministratorConditionCheck.evaluated(AdministratorConditionCheck.Condition.DAILY_ADMINISTRATORS, 1, 2, false),
                AdministratorConditionCheck.evaluated(
                        AdministratorConditionCheck.Condition.BREAK_GLASS_ADMINISTRATORS, 0, 1, false)), checks);
        IllegalStateException error = assertThrows(IllegalStateException.class, broken::validate);
        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains("現在1名"), error.getMessage());
        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains("MFA enrollment完了済み"),
                error.getMessage());

        // bootstrap中は validate と同じく、どちらも判定しない（照会もしない）。
        ProductionBootstrapMode bootstrap = mock(ProductionBootstrapMode.class);
        when(bootstrap.isActive()).thenReturn(true);
        broken.setProductionBootstrapMode(bootstrap);
        checks = broken.checkAdministratorConditions();
        org.junit.jupiter.api.Assertions.assertTrue(checks.stream().noneMatch(AdministratorConditionCheck::evaluated),
                checks::toString);
        org.mockito.Mockito.verify(bootstrap, org.mockito.Mockito.never()).completePendingReopen();
    }

    @Test
    void 継続性guard向けのbreak_glassの判定はvalidateの各条件と同じく満たさない() {
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        when(permissionGroupMapper.selectCount(org.mockito.ArgumentMatchers.any())).thenReturn(1L);
        when(permissionGroupMapper.selectWildcardGroupKeysMissingPrivacyDeny("default")).thenReturn(java.util.List.of());
        // 緊急の口座 admin-b の DB の行だけを変える: 条件ごとに validate と同じ理由で満たさない。
        java.util.Map<String, java.util.function.Consumer<SysUser>> adminB = new java.util.LinkedHashMap<>();
        adminB.put("role", user -> user.setRole("営業"));
        adminB.put("status", user -> user.setStatus(0));
        adminB.put("username", user -> user.setUsername("Admin-B"));
        for (java.util.Map.Entry<String, java.util.function.Consumer<SysUser>> breaking : adminB.entrySet()) {
            ProductionSecurityConfigurationValidator validator = administratorValidator(permissionGroupMapper,
                    java.util.List.of("ops-a", "ops-b", "ops-c"), 1);
            SysUserMapper users = mock(SysUserMapper.class);
            when(users.selectByUsername(anyString())).thenAnswer(invocation -> {
                SysUser user = new SysUser();
                user.setUsername(invocation.getArgument(0));
                user.setId("admin-a".equals(invocation.getArgument(0)) ? 1L : 2L);
                user.setRole("管理者");
                user.setStatus(1);
                if ("admin-b".equals(invocation.getArgument(0))) {
                    breaking.getValue().accept(user);
                }
                return user;
            });
            org.springframework.test.util.ReflectionTestUtils.setField(validator, "sysUserMapper", users);

            assertBreakGlass(validator, 0, "有効な管理者ユーザーのusername（大文字小文字も一致）でなければなりません: admin-b",
                    breaking.getKey());
        }

        // MFA未登録、名がASCIIの英数字と「.」「_」「-」以外を含む、件数が1件でない、admin を緊急の口座にする設定も同じく満たさない。
        assertBreakGlass(administratorValidator(permissionGroupMapper, java.util.List.of("ops-a", "ops-b", "ops-c"), 0),
                0, "MFA enrollment完了済みでなければなりません: admin-b", "mfa");
        ProductionSecurityConfigurationValidator nonAscii = administratorValidator(permissionGroupMapper,
                java.util.List.of("ops-a", "ops-b", "ops-c"), 1);
        oidcOf(nonAscii).setBreakGlassUsernames(new java.util.LinkedHashSet<>(java.util.List.of("admin-é")));
        assertBreakGlass(nonAscii, 0, "ASCIIの英数字", "ascii");
        ProductionSecurityConfigurationValidator two = administratorValidator(permissionGroupMapper,
                java.util.List.of("ops-a", "ops-b", "ops-c"), 1);
        oidcOf(two).setBreakGlassUsernames(new java.util.LinkedHashSet<>(java.util.List.of("admin-a", "admin-b")));
        assertBreakGlass(two, 0, "ちょうど1件", "count");
        ProductionSecurityConfigurationValidator bootstrapAccount = administratorValidator(permissionGroupMapper,
                java.util.List.of("ops-a", "ops-b", "ops-c"), 1);
        oidcOf(bootstrapAccount).setBreakGlassUsernames(java.util.Set.of("Admin"));
        assertBreakGlass(bootstrapAccount, 0, "初期管理者adminと別の口座", "admin");
    }

    @Test
    void 継続性guard向けのOIDC管理者の判定はtenantかissuerが未設定なら判定せずmapperが無ければ確認できない() {
        com.ses.mapper.PermissionGroupMapper permissionGroupMapper = mock(com.ses.mapper.PermissionGroupMapper.class);
        for (String unset : java.util.List.of("tenant", "issuer")) {
            ProductionSecurityConfigurationValidator validator = administratorValidator(permissionGroupMapper,
                    java.util.List.of("ops-a", "ops-b", "ops-c"), 1);
            if ("tenant".equals(unset)) {
                oidcOf(validator).setTenantId(" ");
            } else {
                oidcOf(validator).setIssuerUri(" ");
            }
            org.junit.jupiter.api.Assertions.assertEquals(AdministratorConditionCheck.notEvaluated(
                            AdministratorConditionCheck.Condition.DAILY_ADMINISTRATORS, 2),
                    validator.checkAdministratorConditions().get(0), unset);
        }

        // OIDC管理者を数えるmapperが無い: validate は「確認できません」で止め、guard へは照会失敗として伝える。
        ProductionSecurityConfigurationValidator withoutMapper = administratorValidator(permissionGroupMapper,
                java.util.List.of("ops-a", "ops-b", "ops-c"), 1);
        withoutMapper.setUserExternalIdentityMapper(null);
        AdministratorConditionCheck oidc = withoutMapper.checkAdministratorConditions().get(0);
        org.junit.jupiter.api.Assertions.assertEquals(AdministratorConditionCheck.unverifiable(
                AdministratorConditionCheck.Condition.DAILY_ADMINISTRATORS, 2), oidc);
        org.junit.jupiter.api.Assertions.assertTrue(oidc.blocksStartup(), "起動時検査と同じく起動を止める側");
        IllegalStateException error = assertThrows(IllegalStateException.class, withoutMapper::validate);
        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains("管理者の人数を確認できません"),
                error.getMessage());
    }

    private static void assertBreakGlass(ProductionSecurityConfigurationValidator validator, int valid, String reason,
                                         String label) {
        AdministratorConditionCheck breakGlass = validator.checkAdministratorConditions().get(1);
        org.junit.jupiter.api.Assertions.assertEquals(AdministratorConditionCheck.evaluated(
                AdministratorConditionCheck.Condition.BREAK_GLASS_ADMINISTRATORS, valid, 1, false), breakGlass, label);
        IllegalStateException error = assertThrows(IllegalStateException.class, validator::validate, label);
        org.junit.jupiter.api.Assertions.assertTrue(error.getMessage().contains(reason), label + ": " + error.getMessage());
    }

    private static OidcSecurityProperties oidcOf(ProductionSecurityConfigurationValidator validator) {
        return (OidcSecurityProperties) org.springframework.test.util.ReflectionTestUtils.getField(validator,
                "oidcProperties");
    }

    /** OIDC管理者の照会結果と、緊急の口座 admin-b のMFA登録数だけを変えた本番設定。 */
    private static ProductionSecurityConfigurationValidator administratorValidator(
            com.ses.mapper.PermissionGroupMapper permissionGroupMapper, java.util.List<String> oidcAdministrators,
            int adminBEnrolled) {
        ProductionSecurityConfigurationValidator validator = validProductionValidator(permissionGroupMapper);
        UserMfaMapper userMfaMapper = mock(UserMfaMapper.class);
        when(userMfaMapper.countEnrolled("default", 1L)).thenReturn(1);
        when(userMfaMapper.countEnrolled("default", 2L)).thenReturn(adminBEnrolled);
        org.springframework.test.util.ReflectionTestUtils.setField(validator, "userMfaMapper", userMfaMapper);
        com.ses.mapper.UserExternalIdentityMapper externalIdentityMapper =
                mock(com.ses.mapper.UserExternalIdentityMapper.class);
        when(externalIdentityMapper.selectApprovedActiveUsernamesByRole("default", 7L, "管理者"))
                .thenReturn(oidcAdministrators);
        validator.setUserExternalIdentityMapper(externalIdentityMapper);
        return validator;
    }

    /** NF07以外の検査が全て通る本番設定（privacy の検査結果だけで起動可否が決まる）。 */
    private static ProductionSecurityConfigurationValidator validProductionValidator(
            com.ses.mapper.PermissionGroupMapper permissionGroupMapper) {
        MfaSecurityProperties mfa = new MfaSecurityProperties();
        mfa.setEncryptionKey("01234567890123456789012345678901");
        return validProductionValidator(permissionGroupMapper, mfa);
    }

    private static ProductionSecurityConfigurationValidator validProductionValidator(
            com.ses.mapper.PermissionGroupMapper permissionGroupMapper, MfaSecurityProperties mfa) {
        OidcSecurityProperties oidc = new OidcSecurityProperties();
        oidc.setEnabled(true);
        oidc.setLocalLoginEnabled(false);
        oidc.setBreakGlassLoginEnabled(true);
        oidc.setTenantId("default");
        oidc.setBreakGlassUsernames(Set.of("admin-b"));
        oidc.setIssuerUri("https://idp.example/tenant/v2.0");
        oidc.setAuthorizationUri("https://idp.example/authorize");
        oidc.setTokenUri("https://idp.example/token");
        oidc.setJwkSetUri("https://idp.example/jwks");
        oidc.setUserInfoUri("https://idp.example/userinfo");
        oidc.setClientId("client");
        oidc.setClientSecret("secret");
        PersistentSessionProperties session = new PersistentSessionProperties();
        session.setAllowUntrackedSessions(false);
        session.setHashKey("abcdefghijklmnopqrstuvwxyz123456");
        SysUserMapper mapper = mock(SysUserMapper.class);
        when(mapper.selectByUsername(anyString())).thenAnswer(invocation -> {
            SysUser user = new SysUser();
            user.setUsername(invocation.getArgument(0));
            user.setId("admin-a".equals(invocation.getArgument(0)) ? 1L : 2L);
            user.setRole("管理者");
            user.setStatus(1);
            return user;
        });
        UserMfaMapper userMfaMapper = mock(UserMfaMapper.class);
        when(userMfaMapper.countEnrolled(org.mockito.ArgumentMatchers.eq("default"),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(1);
        ProductionSecurityConfigurationValidator validator =
                new ProductionSecurityConfigurationValidator(oidc, mfa, session, mapper, userMfaMapper,
                        permissionGroupMapper, new AiConfig(), new com.ses.common.security.OutboundUrlGuard());
        com.ses.entity.IdentityProvider provider = new com.ses.entity.IdentityProvider();
        provider.setId(7L);
        provider.setProviderType("OIDC");
        com.ses.mapper.IdentityProviderMapper identityProviderMapper = mock(com.ses.mapper.IdentityProviderMapper.class);
        when(identityProviderMapper.selectEnabledByTenantAndIssuer(org.mockito.ArgumentMatchers.eq("default"),
                anyString())).thenReturn(provider);
        com.ses.mapper.UserExternalIdentityMapper externalIdentityMapper =
                mock(com.ses.mapper.UserExternalIdentityMapper.class);
        when(externalIdentityMapper.selectApprovedActiveUsernamesByRole("default", 7L, "管理者"))
                .thenReturn(java.util.List.of("ops-a", "ops-b", "ops-c"));
        validator.setIdentityProviderMapper(identityProviderMapper);
        validator.setUserExternalIdentityMapper(externalIdentityMapper);
        validator.setBootstrapCompletionLatch(mock(ProductionBootstrapCompletionLatch.class));
        return validator;
    }
}
