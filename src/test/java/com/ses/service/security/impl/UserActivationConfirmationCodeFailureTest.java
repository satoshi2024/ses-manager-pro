package com.ses.service.security.impl;

import com.ses.common.exception.BusinessException;
import com.ses.config.MfaSecurityProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.SysUser;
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
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #888: 確認コードの誤りを「最近のログイン」に残す監査は best-effort で、
 * 利用者検索や監査記録が失敗しても401の応答を500に変えないこと。
 */
class UserActivationConfirmationCodeFailureTest {

    private static final String TENANT = "default";
    private static final String CODE = "RESETCODE0123456789ABCDE";

    private final UserActivationMapper activationMapper = mock(UserActivationMapper.class);
    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private final LocalAccountPolicy localAccountPolicy = mock(LocalAccountPolicy.class);
    private final MfaService mfaService = mock(MfaService.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-09T03:00:00Z"), ZoneOffset.UTC);
    private UserActivationServiceImpl service;
    private SysUser user;

    @BeforeEach
    void setUp() {
        MfaSecurityProperties mfa = new MfaSecurityProperties();
        mfa.setEncryptionKey("01234567890123456789012345678901");
        OidcSecurityProperties oidc = new OidcSecurityProperties();
        oidc.setTenantId(TENANT);

        UserActivation row = new UserActivation();
        row.setId(9L);
        row.setTenantId(TENANT);
        row.setUserId(7L);
        row.setPurpose(UserActivationPurpose.PASSWORD_RESET.name());
        row.setActivePurpose(UserActivationPurpose.PASSWORD_RESET.name());
        row.setExpiresAt(LocalDateTime.now(clock).plusHours(1));
        when(activationMapper.selectByCodeHash(eq(TENANT), anyString())).thenReturn(row);
        when(activationMapper.selectByIdForUpdate(9L)).thenReturn(row);
        when(localAccountPolicy.acceptsActivationPurpose(any())).thenReturn(true);
        when(localAccountPolicy.isManaged(any())).thenReturn(true);
        // 認証アプリ登録済みのため、新パスワードと確認コードの両方を求める状態になる。
        when(mfaService.isConfigured(7L)).thenReturn(true);
        when(mfaService.verifyTotp(7L, "000000")).thenReturn(false);

        user = new SysUser();
        user.setId(7L);
        user.setUsername("sales01");
        user.setStatus(1);
        user.setTenantId(TENANT);
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(user);

        service = new UserActivationServiceImpl(activationMapper, sysUserMapper, localAccountPolicy, mfaService,
                mock(MfaAttemptService.class), mock(PasswordEncoder.class), mock(PersistentSessionService.class),
                mock(AccountLockService.class), mock(SecurityNotifier.class), mock(AuthenticationMetrics.class),
                mock(LoginThrottle.class), mock(AccountSecurityEventMapper.class), auditLogService, oidc, mfa,
                mock(PlatformTransactionManager.class), clock);
    }

    private void completeWithWrongCode() {
        service.complete(CODE, null, "Correct-Horse-42!x", "000000", mock(HttpServletRequest.class));
    }

    @Test
    void 履歴用の利用者検索が失敗しても確認コード誤りは401のまま() {
        // 1回目（新パスワード検査前の利用者確認）は成功し、履歴記録用の2回目だけ失敗させる。
        when(sysUserMapper.selectByIdAndTenant(7L, TENANT))
                .thenReturn(user)
                .thenThrow(new RuntimeException("db down"));

        assertThatThrownBy(this::completeWithWrongCode)
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.mfa.invalidCode")
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(401);
        verify(auditLogService, never()).record(anyString(), anyString(), anyString(), anyInt(),
                anyString(), anyBoolean());
    }

    @Test
    void 履歴の監査記録が失敗しても確認コード誤りは401のまま() {
        when(sysUserMapper.selectByIdAndTenant(7L, TENANT)).thenReturn(user);
        org.mockito.Mockito.doThrow(new RuntimeException("audit down"))
                .when(auditLogService).record(anyString(), anyString(), anyString(), anyInt(),
                        anyString(), anyBoolean());

        assertThatThrownBy(this::completeWithWrongCode)
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("error.mfa.invalidCode")
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(401);
    }
}
