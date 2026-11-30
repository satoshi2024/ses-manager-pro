package com.ses.service.security;

import com.ses.common.util.TotpUtil;
import com.ses.config.MfaSecurityProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.SysUser;
import com.ses.entity.UserMfa;
import com.ses.mapper.MfaRecoveryCodeMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserMfaMapper;
import com.ses.service.AuditLogService;
import com.ses.service.security.impl.MfaKeyInventory;
import com.ses.service.security.impl.MfaServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** ENT-AUTH-E B17: 起動の時の、MFA の鍵の設定と DB の登録の照合。 */
class MfaKeyInventoryTest {

    private static final String KEY = "01234567890123456789012345678901";

    private final UserMfaMapper mapper = mock(UserMfaMapper.class);
    private final MfaSecurityProperties properties = new MfaSecurityProperties();

    @BeforeEach
    void setUp() {
        properties.setEncryptionKey(KEY);
        UserMfa row = enrolled(5L);
        UserMfa broken = enrolled(6L);
        broken.setUserId(7L);
        when(mapper.selectSecretKeyVersions()).thenReturn(List.of("v1"));
        when(mapper.selectSamplesByKeyVersion(eq("v1"), anyInt())).thenReturn(List.of(broken, row));
        when(mapper.selectRecoveryCodeKeyVersions()).thenReturn(List.of("v1"));
    }

    @Test
    void 鍵の版と値が登録と合っていれば問題は無く1行の破損では止めない() {
        assertThat(inventory().problems()).isEmpty();
        // 輪番で新しい鍵を足しても、登録した時の鍵が残っていれば問題は無い
        properties.setKeyring(Map.of("v2", "abcdefghabcdefghabcdefghabcdefgh"));
        properties.setCurrentKeyVersion("v2");
        assertThat(inventory().problems()).isEmpty();
        // 登録がまだ無い（初回の配備）・旧い形式の行だけの版は、値を確かめられない
        when(mapper.selectSamplesByKeyVersion(eq("v1"), anyInt())).thenReturn(List.of());
        assertThat(inventory().problems()).isEmpty();
    }

    @Test
    void 鍵の値の取り違えと鍵の欠落と照会の失敗を直し方つきで示し鍵を出さない() {
        properties.setEncryptionKey("98765432109876543210987654321098");
        assertThat(inventory().problems()).singleElement().asString().contains("version v1", "値が、登録した時と違います")
                .doesNotContain("9876543210");
        properties.setEncryptionKey("");
        assertThat(inventory().problems()).hasSize(2).allSatisfy(problem -> assertThat(problem).contains("設定にありません", "MFA_KEYRING_V2"));
        properties.setEncryptionKey(KEY);
        when(mapper.selectSecretKeyVersions()).thenThrow(new IllegalStateException("DB"));
        assertThat(inventory().problems()).singleElement().asString().contains("照合できません");
    }

    /** ENT-AUTH-E2 P3-2: 1行しか無い版の破損では、他の登録が復号できる限り止めない。どの登録も復号できなければ止める。 */
    @Test
    void 一行だけの版の破損は他の登録が復号できる限り止めない() {
        UserMfa broken = enrolled(8L);
        broken.setUserId(9L);
        properties.setKeyring(Map.of("v2", "abcdefghabcdefghabcdefghabcdefgh"));
        when(mapper.selectSecretKeyVersions()).thenReturn(List.of("v1", "v2"));
        when(mapper.selectSamplesByKeyVersion(eq("v2"), anyInt())).thenReturn(List.of(broken));
        // 止めない代わりに、数に出す（緊急の口座の1行だけがその版かもしれない。ENT-AUTH-E3 P3-13）
        AuthenticationMetrics metrics = mock(AuthenticationMetrics.class);
        MfaKeyInventory counted = inventory();
        counted.setAuthenticationMetrics(metrics);
        assertThat(counted.problems()).isEmpty();
        org.mockito.Mockito.verify(metrics).mfaKeyMismatch();
        when(mapper.selectSecretKeyVersions()).thenReturn(List.of("v2"));
        assertThat(inventory().problems()).singleElement().asString().contains("version v2", "値が、登録した時と違います");
    }

    /** 本番の部品で登録した行。 */
    private UserMfa enrolled(Long userId) {
        SysUser user = new SysUser();
        user.setId(userId);
        user.setUsername("user");
        user.setStatus(1);
        UserMfa row = new UserMfa();
        row.setId(userId);
        row.setTenantId("default");
        row.setUserId(userId);
        SysUserMapper users = mock(SysUserMapper.class);
        when(users.selectById(any())).thenReturn(user);
        UserMfaMapper enrolling = mock(UserMfaMapper.class);
        when(enrolling.selectOne(any())).thenReturn(row);
        when(enrolling.selectById(any())).thenReturn(row);
        when(enrolling.savePending(any(), any(), any(), any())).thenAnswer(call -> {
            row.setPendingTotpSecret(call.getArgument(1));
            row.setPendingKeyVersion(call.getArgument(2));
            row.setPendingCreatedAt(call.getArgument(3));
            return 1;
        });
        when(enrolling.activatePending(any(), any(), any(), any(), any(), anyLong(), any())).thenAnswer(call -> {
            row.setEncryptedTotpSecret(call.getArgument(2));
            row.setSecretKeyVersion(call.getArgument(3));
            return 1;
        });
        MfaServiceImpl service = new MfaServiceImpl(enrolling, mock(MfaRecoveryCodeMapper.class), users, properties,
                new OidcSecurityProperties(), mock(PersistentSessionService.class), mock(AuditLogService.class),
                mock(SecurityNotifier.class), Clock.systemUTC());
        MfaSetupMaterial material = service.newSetupMaterial(userId);
        service.enrollFromActivation(userId, material.encrypted(), TotpUtil.code(material.secret(),
                Instant.now().getEpochSecond() / 30, 6), MfaEnrollmentOrigin.INITIAL);
        assertThat(row.getEncryptedTotpSecret()).startsWith("a1:v1:");
        return row;
    }

    private MfaKeyInventory inventory() {
        return new MfaKeyInventory(mapper, properties);
    }
}
