package com.ses.service.security;

import com.ses.config.OidcSecurityProperties;
import com.ses.dto.security.AccountActivityResponse.Kind;
import com.ses.dto.security.AccountActivityRow;
import com.ses.entity.SysUser;
import com.ses.mapper.AccountSecurityEventMapper;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.SysUserMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** 本人の「最近のログイン」の種類への対応付け（#888: 確認コード・回復コードの誤りの行）。 */
@ExtendWith(MockitoExtension.class)
class AccountActivityServiceTest {

    @Mock
    private AuditLogMapper auditLogMapper;
    @Mock
    private AccountSecurityEventMapper eventMapper;
    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private PersistentSessionService persistentSessionService;

    @Test
    void 確認コードと回復コードの誤りが専用の種類になり成功と区別できる() {
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("sales");
        user.setCreatedAt(LocalDateTime.of(2026, 1, 1, 0, 0));
        when(sysUserMapper.selectByIdAndTenant(1L, "default")).thenReturn(user);
        LocalDateTime at = LocalDateTime.of(2026, 12, 21, 17, 13, 14);
        when(auditLogMapper.selectAccountActivity(eq("sales"), any(), anyCollection(), anyInt())).thenReturn(List.of(
                new AccountActivityRow("LOGIN_SUCCESS", at.plusSeconds(6)),
                new AccountActivityRow("MFA_RECOVERY_CODE_FAILED", at.plusSeconds(3)),
                new AccountActivityRow("MFA_CONFIRMATION_CODE_FAILED", at),
                new AccountActivityRow("BREAK_GLASS_MFA_CONFIRMATION_CODE_FAILED", at.minusSeconds(3)),
                new AccountActivityRow("BOOTSTRAP_MFA_RECOVERY_CODE_FAILED", at.minusSeconds(6))));
        when(eventMapper.selectRecent(eq("default"), eq(1L), any(), anyInt())).thenReturn(List.of());
        AccountActivityService service = new AccountActivityService(auditLogMapper, eventMapper, sysUserMapper,
                persistentSessionService, new OidcSecurityProperties(),
                Clock.fixed(Instant.parse("2026-12-21T08:20:00Z"), ZoneOffset.UTC));

        assertThat(service.activity(1L).events()).extracting(event -> event.kind()).containsExactly(
                Kind.SIGNED_IN, Kind.RECOVERY_CODE_FAILED, Kind.CONFIRMATION_CODE_FAILED,
                Kind.CONFIRMATION_CODE_FAILED, Kind.RECOVERY_CODE_FAILED);
    }
}
