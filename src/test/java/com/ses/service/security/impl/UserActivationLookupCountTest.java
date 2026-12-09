package com.ses.service.security.impl;

import com.ses.config.MfaSecurityProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.UserActivation;
import com.ses.mapper.AccountSecurityEventMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserActivationMapper;
import com.ses.service.AuditLogService;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.AuthenticationMetrics;
import com.ses.service.security.LocalAccountPolicy;
import com.ses.service.security.LoginThrottle;
import com.ses.service.security.MfaAttemptService;
import com.ses.service.security.MfaService;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecurityNotifier;
import com.ses.service.security.UserActivationPurpose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 設定コードの照会の回数は、コードが有るか無いか・どの鍵の版で見つかったか・目的を受け付けるかで変わらない（ENT-BREAKGLASS-UI の
 * 独立 review（6f7cab34）P3-2）。MFA の鍵の版を替えた後（今の版 v2 と v1 が並ぶ間）に、見つかった版で照会を止めると、実在するコードと
 * 存在しないコードで DB の照会の回数が変わり、時間でコードの有無が分かり得た。
 */
class UserActivationLookupCountTest {

    private static final String TENANT = "default";
    private static final String KEY_V1 = "01234567890123456789012345678901";
    private static final String KEY_V2 = "abcdefghijabcdefghijabcdefghij12";

    private final UserActivationMapper activationMapper = mock(UserActivationMapper.class);
    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private final LocalAccountPolicy localAccountPolicy = mock(LocalAccountPolicy.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-09T03:00:00Z"), ZoneOffset.UTC);
    private final Map<String, UserActivation> rowsByHash = new HashMap<>();
    private MfaKeyMaterial keyMaterial;
    private UserActivationServiceImpl service;

    @BeforeEach
    void setUp() {
        MfaSecurityProperties mfa = new MfaSecurityProperties();
        mfa.setEncryptionKey(KEY_V1);
        mfa.setCurrentKeyVersion("v2");
        mfa.getKeyring().put("v2", KEY_V2);
        keyMaterial = new MfaKeyMaterial(mfa);
        assertThat(keyMaterial.keyVersions()).as("前提: 鍵の版が 2 つ").containsExactly("v2", "v1");
        OidcSecurityProperties oidc = new OidcSecurityProperties();
        oidc.setTenantId(TENANT);
        // シングルサインオンの方式: 受け付けるのは緊急の口座の登録し直しのコードだけ
        when(localAccountPolicy.acceptsActivationPurpose(any()))
                .thenAnswer(invocation -> invocation.getArgument(0) == UserActivationPurpose.BREAK_GLASS_RESET);
        when(activationMapper.selectByCodeHash(eq(TENANT), anyString()))
                .thenAnswer(invocation -> rowsByHash.get(invocation.<String>getArgument(1)));
        service = new UserActivationServiceImpl(activationMapper, sysUserMapper, localAccountPolicy, mock(MfaService.class),
                mock(MfaAttemptService.class), mock(PasswordEncoder.class), mock(PersistentSessionService.class),
                mock(AccountLockService.class), mock(SecurityNotifier.class), mock(AuthenticationMetrics.class),
                mock(LoginThrottle.class), mock(AccountSecurityEventMapper.class), mock(AuditLogService.class), oidc, mfa,
                mock(PlatformTransactionManager.class), clock);
    }

    @Test
    void 照会の回数は鍵の版の数でコードの有無と見つかった版と目的で変わらない() {
        String generalAtCurrent = store("GENERALCODEATV2XXXXX", "v2", UserActivationPurpose.INITIAL, true);
        String generalAtOld = store("GENERALCODEATV1XXXXX", "v1", UserActivationPurpose.PASSWORD_RESET, true);
        String closedReset = store("CLOSEDRESETATV2XXXXX", "v2", UserActivationPurpose.BREAK_GLASS_RESET, false);
        String usableReset = store("USABLERESETATV2XXXXX", "v2", UserActivationPurpose.BREAK_GLASS_RESET, true);
        String usableResetAtOld = store("USABLERESETATV1XXXXX", "v1", UserActivationPurpose.BREAK_GLASS_RESET, true);
        String unknown = "UNKNOWNCODEXXXXXXXXX";

        Map<String, Boolean> expected = new java.util.LinkedHashMap<>();
        expected.put(unknown, false);
        expected.put(generalAtCurrent, false);
        expected.put(generalAtOld, false);
        expected.put(closedReset, false);
        expected.put(usableReset, true);
        expected.put(usableResetAtOld, true);
        for (Map.Entry<String, Boolean> entry : expected.entrySet()) {
            clearInvocations(activationMapper);

            assertThat(service.exists(entry.getKey())).as(entry.getKey()).isEqualTo(entry.getValue());

            verify(activationMapper, times(2).description(entry.getKey() + " の照会の回数"))
                    .selectByCodeHash(eq(TENANT), anyString());
        }
        verifyNoInteractions(sysUserMapper);
    }

    private String store(String code, String keyVersion, UserActivationPurpose purpose, boolean active) {
        UserActivation row = new UserActivation();
        row.setTenantId(TENANT);
        row.setUserId(7L);
        row.setPurpose(purpose.name());
        row.setActivePurpose(active ? purpose.name() : null);
        row.setExpiresAt(LocalDateTime.now(clock).plusHours(1));
        rowsByHash.put(keyMaterial.activationCodeHash(keyVersion, TENANT, code), row);
        return code;
    }
}
