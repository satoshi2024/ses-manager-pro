package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.config.MfaSecurityProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.common.util.SecurityHashUtil;
import com.ses.common.util.TotpUtil;
import com.ses.dto.security.MfaSetupResponse;
import com.ses.entity.MfaRecoveryCode;
import com.ses.entity.SysUser;
import com.ses.entity.UserMfa;
import com.ses.mapper.MfaRecoveryCodeMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserMfaMapper;
import com.ses.service.AuditLogService;
import com.ses.service.security.impl.MfaServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MfaServiceImplTest {

    private static final long CURRENT_STEP = 1_700_000_000L / 30L;
    private static final String TENANT = "tenant-a";
    private static final MfaChangeContext CONTEXT = new MfaChangeContext("admin", "BREAK_GLASS_MFA_ENABLED", null, "current-hash");

    @Mock
    private UserMfaMapper userMfaMapper;
    @Mock
    private MfaRecoveryCodeMapper recoveryCodeMapper;
    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private PersistentSessionService persistentSessionService;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private SecurityNotifier securityNotifier;

    private final MfaSecurityProperties mfaProperties = new MfaSecurityProperties();
    private MfaServiceImpl service;
    private UserMfa mfa;
    private final Clock clock = Clock.fixed(Instant.ofEpochSecond(1_700_000_000L), ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        mfaProperties.setEncryptionKey("test-only-mfa-key");
        mfaProperties.setRecoveryCodeCount(3);
        OidcSecurityProperties oidcProperties = new OidcSecurityProperties();
        oidcProperties.setTenantId(TENANT);
        oidcProperties.setBreakGlassUsernames(Set.of("admin"));
        service = new MfaServiceImpl(userMfaMapper, recoveryCodeMapper, sysUserMapper, mfaProperties, oidcProperties,
                persistentSessionService, auditLogService, securityNotifier, clock);
        mfa = new UserMfa();
        mfa.setId(10L);
        mfa.setTenantId(TENANT);
        mfa.setUserId(1L);
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("admin");
        user.setStatus(1);
        lenient().when(sysUserMapper.selectById(1L)).thenReturn(user);
        lenient().when(userMfaMapper.selectOne(any())).thenReturn(mfa);
        // mapper の SQL と同じ値の移し替え（CAS は MySQL・H2 の試験が見る）
        lenient().when(userMfaMapper.savePending(eq(10L), anyString(), anyString(), any())).thenAnswer(call -> {
            mfa.setPendingTotpSecret(call.getArgument(1));
            mfa.setPendingKeyVersion(call.getArgument(2));
            mfa.setPendingCreatedAt(call.getArgument(3));
            return 1;
        });
        lenient().when(userMfaMapper.activatePending(eq(10L), anyString(), anyString(), anyString(), any(), anyLong(), anyString()))
                .thenAnswer(call -> {
                    if (!call.getArgument(1).equals(mfa.getPendingTotpSecret())) {
                        return 0;
                    }
                    mfa.setEncryptedTotpSecret(call.getArgument(2));
                    mfa.setSecretKeyVersion(call.getArgument(3));
                    mfa.setEnabledAt(call.getArgument(4));
                    mfa.setLastUsedStep(call.getArgument(5));
                    mfa.setEnrollmentOrigin(call.getArgument(6));
                    mfa.setEnrollmentOriginAt(call.getArgument(4));
                    mfa.setPendingTotpSecret(null);
                    mfa.setPendingCreatedAt(null);
                    return 1;
                });
        lenient().when(userMfaMapper.advanceLastUsedStep(eq(10L), anyString(), anyLong())).thenAnswer(
                call -> call.getArgument(1).equals(mfa.getEncryptedTotpSecret()) ? 1 : 0);
    }

    /** ENT-AUTH-E3 P3-9・P3-10: lock の順は利用者行 → 登録の行。登録し直しは端末と送信元を、回復コードの作り直しは端末を忘れる。 */
    @Test
    void 登録と作り直しは利用者行を先にlockし端末と送信元を忘れる() {
        LoginThrottle throttle = org.mockito.Mockito.mock(LoginThrottle.class);
        service.setLoginThrottle(throttle);
        service.enable(1L, TotpUtil.code(service.setup(1L).secret(), CURRENT_STEP, 6), CONTEXT);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(sysUserMapper, userMfaMapper, recoveryCodeMapper);
        order.verify(sysUserMapper).selectByIdForUpdate(1L);
        order.verify(userMfaMapper).activatePending(eq(10L), anyString(), anyString(), anyString(), any(), anyLong(), anyString());
        verify(throttle, never()).forgetTrust(any());
        service.reissueRecoveryCodes(1L, CONTEXT);
        order.verify(sysUserMapper).selectByIdForUpdate(1L);
        order.verify(recoveryCodeMapper).revokeAvailable(eq(TENANT), eq(1L), any());
        verify(throttle).forgetDevices(1L);
        service.enable(1L, TotpUtil.code(service.setup(1L).secret(), CURRENT_STEP, 6), CONTEXT);
        verify(throttle).forgetTrust(1L);
    }

    @Test
    void breakGlassだけMFA必須である() {
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken("admin", "n/a", List.of());
        UsernamePasswordAuthenticationToken ordinary =
                new UsernamePasswordAuthenticationToken("user", "n/a", List.of());

        assertTrue(service.isRequired(authentication));
        assertFalse(service.isRequired(ordinary));
    }

    /** B8: 設定で MFA を切っても、緊急の口座を「必須でない」としない（本番は起動も拒否する）。 */
    @Test
    void MFAを無効にする設定でも緊急の口座は必須のままである() {
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken("admin", "n/a", List.of());
        mfaProperties.setEnabled(false);
        assertTrue(service.isRequired(authentication));
        mfaProperties.setRequiredForBreakGlass(false);
        assertTrue(service.isRequired(authentication));
        assertFalse(service.isRequired(new UsernamePasswordAuthenticationToken("user", "n/a", List.of())));
    }

    @Test
    void 無点のıを含む別口座はbreakGlassとしてMFA登録の対象にしない() {
        // DOC-FINAL delta review P3-c: SecuritySessionApiController の TOTP 登録は isRequired を許可条件にする。
        // principal は DB の表記なので、名前の近い別口座 admın を break-glass の admin と同一視しない。
        UsernamePasswordAuthenticationToken lookalike =
                new UsernamePasswordAuthenticationToken("admın", "n/a", List.of());
        UsernamePasswordAuthenticationToken upperCase =
                new UsernamePasswordAuthenticationToken("ADMIN", "n/a", List.of());

        assertFalse(service.isRequired(lookalike));
        assertTrue(service.isRequired(upperCase), "ASCII の大文字小文字の違いは同じ口座");
    }

    @Test
    void setup_enableでsecretを暗号化保存しrecoveryCodeを一度だけ発行する() {
        MfaSetupResponse setup = service.setup(1L);
        assertNotNull(setup.secret());
        assertNotNull(setup.otpauthUri());
        assertTrue(setup.recoveryCodes().isEmpty());
        assertThat(setup.otpauthUri()).startsWith("otpauth://totp/SES%20Manager%20Pro%3Aadmin?secret=" + setup.secret()
                + "&issuer=SES%20Manager%20Pro&");

        MfaSetupResponse enabled = service.enable(1L, TotpUtil.code(setup.secret(), CURRENT_STEP, 6), CONTEXT);

        assertTrue(enabled.enabled());
        assertNotNull(enabled.recoveryCodes());
        assertTrue(enabled.recoveryCodes().size() == 3);
        assertThat(mfa.getEncryptedTotpSecret()).startsWith("a1:v1:").doesNotContain(setup.secret());
        assertThat(mfa.getLastUsedStep()).isEqualTo(CURRENT_STEP);
        // 同じ確認の code で、もう一度は切り替えられない
        assertThatThrownBy(() -> service.enable(1L, TotpUtil.code(setup.secret(), CURRENT_STEP, 6), CONTEXT))
                .isInstanceOf(BusinessException.class).hasMessage("error.mfa.setupRequired");
    }

    /** 長い利用者名（百分率の表記で長くなる）でも、QR に入る URI になる。secret は文字列表現に出ない。 */
    @Test
    void 長い利用者名でもQRに入り応答の文字列表現にsecretを出さない() {
        for (String username : List.of("a".repeat(50), "山".repeat(50), "\uD83D\uDE00".repeat(50))) {
            SysUser user = new SysUser();
            user.setId(1L);
            user.setUsername(username);
            user.setStatus(1);
            when(sysUserMapper.selectById(1L)).thenReturn(user);
            MfaSetupResponse setup = service.setup(1L);
            assertThat(com.ses.common.qr.QrCode.encodeUtf8(setup.otpauthUri()).toSvg()).startsWith("<svg ");
            assertThat(setup.toString()).doesNotContain(setup.secret()).doesNotContain("otpauth");
        }
        MfaSetupResponse setup = service.setup(1L);
        MfaSetupResponse enabled = service.enable(1L, TotpUtil.code(setup.secret(), CURRENT_STEP, 6), CONTEXT);
        assertThat(enabled.toString()).doesNotContain(enabled.recoveryCodes().get(0));
    }

    /** B1: 登録し直しの途中は、今の認証アプリがそのまま使え、確認が成功した時だけ切り替わる。 */
    @Test
    void 登録し直しの途中は今のTOTPが使え確認の後だけ切り替わる() {
        String first = enroll();
        LocalDateTime enabledAt = mfa.getEnabledAt();

        MfaSetupResponse again = service.setup(1L);
        assertThat(mfa.getEnabledAt()).as("今の登録を先に消さない").isEqualTo(enabledAt);
        assertThat(service.isConfigured(1L)).isTrue();
        verify(recoveryCodeMapper, org.mockito.Mockito.times(1)).revokeAvailable(any(), any(), any());
        assertThat(service.authenticate(1L, TotpUtil.code(first, CURRENT_STEP, 6))).isEqualTo(MfaVerification.TOTP);
        assertThat(service.authenticate(1L, TotpUtil.code(again.secret(), CURRENT_STEP, 6)))
                .as("確認の前の新しい secret は認証に使えない").isEqualTo(MfaVerification.REJECTED);
        assertThatThrownBy(() -> service.enable(1L, wrongCode(again.secret()), CONTEXT))
                .isInstanceOf(BusinessException.class).hasMessage("error.mfa.invalidCode");
        assertThat(service.authenticate(1L, TotpUtil.code(first, CURRENT_STEP, 6))).isEqualTo(MfaVerification.TOTP);

        service.enable(1L, TotpUtil.code(again.secret(), CURRENT_STEP, 6), CONTEXT);
        assertThat(service.authenticate(1L, TotpUtil.code(again.secret(), CURRENT_STEP, 6))).isEqualTo(MfaVerification.TOTP);
        assertThat(service.authenticate(1L, TotpUtil.code(first, CURRENT_STEP, 6))).isEqualTo(MfaVerification.REJECTED);
    }

    @Test
    void 登録の途中のsecretは30分で無効になる() {
        MfaSetupResponse setup = service.setup(1L);
        mfa.setPendingCreatedAt(LocalDateTime.now(clock).minusMinutes(30));
        assertThatThrownBy(() -> service.enable(1L, TotpUtil.code(setup.secret(), CURRENT_STEP, 6), CONTEXT))
                .isInstanceOf(BusinessException.class).hasMessage("error.mfa.setupExpired");
        assertThat(mfa.getEnabledAt()).isNull();
        // 対照: 30分になる前なら登録できる
        mfa.setPendingCreatedAt(LocalDateTime.now(clock).minusMinutes(30).plusSeconds(1));
        assertTrue(service.enable(1L, TotpUtil.code(setup.secret(), CURRENT_STEP, 6), CONTEXT).enabled());
    }

    @Test
    void 並行する作り直しの後は古い登録の確認で切り替えない() {
        MfaSetupResponse first = service.setup(1L);
        when(userMfaMapper.activatePending(eq(10L), anyString(), anyString(), anyString(), any(), anyLong(), anyString())).thenReturn(0);
        assertThatThrownBy(() -> service.enable(1L, TotpUtil.code(first.secret(), CURRENT_STEP, 6), CONTEXT))
                .isInstanceOf(BusinessException.class).hasMessage("error.mfa.invalidCode");
        verify(recoveryCodeMapper, never()).insert(any(MfaRecoveryCode.class));
    }

    @Test
    void 同じTOTPstepのreplayはatomic更新で拒否される() {
        String secret = enroll();
        when(userMfaMapper.advanceLastUsedStep(10L, mfa.getEncryptedTotpSecret(), CURRENT_STEP)).thenReturn(0);

        assertFalse(service.authenticate(1L, TotpUtil.code(secret, CURRENT_STEP, 6)).accepted());
        assertFalse(service.verifyTotp(1L, TotpUtil.code(secret, CURRENT_STEP, 6)));
    }

    @Test
    void 前方skewのTOTPは実際に受理したstepをCASへ渡す() {
        String secret = enroll();
        long acceptedStep = CURRENT_STEP + 1;

        assertTrue(service.authenticate(1L, TotpUtil.code(secret, acceptedStep, 6)).accepted());
        verify(userMfaMapper).advanceLastUsedStep(10L, mfa.getEncryptedTotpSecret(), acceptedStep);
    }

    @Test
    void recoveryCodeは使用済みになると再利用できない() {
        enroll();
        MfaRecoveryCode recoveryCode = legacyCode(22L, "ABCD-1234");
        when(recoveryCodeMapper.selectAvailable(TENANT, 1L)).thenReturn(List.of(recoveryCode)).thenReturn(List.of());
        when(recoveryCodeMapper.markUsed(eq(22L), any())).thenReturn(1);

        assertTrue(service.authenticate(1L, "ABCD-1234").accepted());
        assertFalse(service.authenticate(1L, "ABCD-1234").accepted());
    }

    /** B3: 80 bit・鍵付きの hash。使用は必須監査と本人への通知を残す。TOTP だけの確認には使えない。 */
    @Test
    void 回復コードは80bitで鍵付きhashで保存し使用に必須監査と通知を残す() {
        List<MfaRecoveryCode> stored = new ArrayList<>();
        when(recoveryCodeMapper.insert(any(MfaRecoveryCode.class))).thenAnswer(call -> {
            MfaRecoveryCode code = call.getArgument(0);
            code.setId(100L + stored.size());
            stored.add(code);
            return 1;
        });
        MfaSetupResponse setup = service.setup(1L);
        List<String> codes = service.enable(1L, TotpUtil.code(setup.secret(), CURRENT_STEP, 6), CONTEXT).recoveryCodes();

        assertThat(codes).hasSize(3).doesNotHaveDuplicates()
                .allSatisfy(code -> assertThat(code).matches("[A-Z2-7]{4}(-[A-Z2-7]{4}){3}"));
        assertThat(stored).allSatisfy(code -> {
            assertThat(code.getHashAlgorithm()).isEqualTo("HMAC-SHA256");
            assertThat(code.getHashKeyVersion()).isEqualTo("v1");
            assertThat(code.getCodeHash()).matches("[0-9a-f]{64}");
        });
        assertThat(stored.get(0).getCodeHash()).as("鍵なしの hash ではない")
                .isNotEqualTo(SecurityHashUtil.sha256(codes.get(0)))
                .isNotEqualTo(SecurityHashUtil.sha256(codes.get(0).replace("-", "")));

        when(recoveryCodeMapper.selectAvailable(TENANT, 1L)).thenReturn(stored);
        // 使った code は次の照会で残っていない。鍵を外した code（v9）は、残っていても使えない
        MfaRecoveryCode unusable = new MfaRecoveryCode();
        unusable.setId(199L);
        unusable.setHashAlgorithm("HMAC-SHA256");
        unusable.setHashKeyVersion("v9");
        when(recoveryCodeMapper.markUsed(anyLong(), any())).thenAnswer(call -> {
            when(recoveryCodeMapper.selectAvailable(TENANT, 1L)).thenReturn(List.of(stored.get(0), stored.get(2), unusable));
            return 1;
        });
        assertFalse(service.verifyTotp(1L, codes.get(1)));
        // 小文字・空白・ハイフンの有無は問わない
        assertThat(service.authenticate(1L, " " + codes.get(1).toLowerCase().replace("-", " ")))
                .isEqualTo(MfaVerification.RECOVERY_CODE);
        verify(recoveryCodeMapper).markUsed(eq(101L), any());
        verify(auditLogService).recordRequired("admin", "AUTH", "/api/security/mfa/verify", 200,
                "MFA_RECOVERY_CODE_USED", true);
        verify(securityNotifier).recoveryCodeUsed(1L, 2, 101L);

        // 別の利用者の行へ移した hash は一致しない（hash に本人を入れている）
        UserMfa other = new UserMfa();
        other.setId(11L);
        other.setUserId(2L);
        other.setEnabledAt(LocalDateTime.now(clock));
        other.setEncryptedTotpSecret(legacyCipher("v1", "test-only-mfa-key", TotpUtil.generateSecret()));
        when(userMfaMapper.selectOne(any())).thenReturn(other);
        when(recoveryCodeMapper.selectAvailable(TENANT, 2L)).thenReturn(stored);
        assertThat(service.authenticate(2L, codes.get(1))).isEqualTo(MfaVerification.REJECTED);
    }

    @Test
    void 使用済みにできなかった回復コードや監査を書けない使用は成立しない() {
        enroll();
        when(recoveryCodeMapper.selectAvailable(TENANT, 1L)).thenReturn(List.of(legacyCode(22L, "ABCD-1234")));
        when(recoveryCodeMapper.markUsed(eq(22L), any())).thenReturn(0);
        assertThat(service.authenticate(1L, "ABCD-1234")).as("並行して使われた").isEqualTo(MfaVerification.REJECTED);
        verify(securityNotifier, never()).recoveryCodeUsed(any(), anyInt(), any());

        when(recoveryCodeMapper.markUsed(eq(22L), any())).thenReturn(1);
        doThrow(new IllegalStateException("audit unavailable")).when(auditLogService).recordRequired(anyString(), anyString(),
                anyString(), anyInt(), eq("MFA_RECOVERY_CODE_USED"), anyBoolean());
        assertThatThrownBy(() -> service.authenticate(1L, "ABCD-1234")).isInstanceOf(IllegalStateException.class);
    }

    /** B2: 旧い形式（AAD なし）は読め、検証に成功した時だけ、読んだ値のままなら新しい形式で書き直す。 */
    @Test
    void 旧い形式のsecretは検証に成功した時だけ新しい形式へ書き直す() {
        String secret = TotpUtil.generateSecret();
        String legacy = legacyCipher("v1", "test-only-mfa-key", secret);
        mfa.setEncryptedTotpSecret(legacy);
        mfa.setEnabledAt(LocalDateTime.now(clock));

        assertThat(service.authenticate(1L, wrongCode(secret))).isEqualTo(MfaVerification.REJECTED);
        verify(userMfaMapper, never()).rewriteSecret(anyLong(), anyString(), anyString(), anyString());

        assertThat(service.authenticate(1L, TotpUtil.code(secret, CURRENT_STEP, 6))).isEqualTo(MfaVerification.TOTP);
        ArgumentCaptor<String> rewritten = ArgumentCaptor.forClass(String.class);
        verify(userMfaMapper).rewriteSecret(eq(10L), eq(legacy), rewritten.capture(), eq("v1"));
        assertThat(rewritten.getValue()).startsWith("a1:v1:");
        mfa.setEncryptedTotpSecret(rewritten.getValue());
        assertThat(service.authenticate(1L, TotpUtil.code(secret, CURRENT_STEP, 6))).isEqualTo(MfaVerification.TOTP);
        verify(userMfaMapper, org.mockito.Mockito.times(1)).rewriteSecret(anyLong(), anyString(), anyString(), anyString());
    }

    /** ENT-AUTH-E B12: 旧い形式を読まない構成（prod の既定）では、旧い形式の TOTP・回復コードは使えない。 */
    @Test
    void 旧い形式を読まない構成では旧い形式の登録と回復コードを認めない() {
        String secret = TotpUtil.generateSecret();
        mfa.setEncryptedTotpSecret(legacyCipher("v1", "test-only-mfa-key", secret));
        mfa.setEnabledAt(LocalDateTime.now(clock));
        when(recoveryCodeMapper.selectAvailable(TENANT, 1L)).thenReturn(List.of(legacyCode(22L, "ABCD-1234")));
        lenient().when(recoveryCodeMapper.markUsed(eq(22L), any())).thenReturn(1);
        mfaProperties.setLegacyFormatsReadable(false);
        assertThat(service.authenticate(1L, TotpUtil.code(secret, CURRENT_STEP, 6))).isEqualTo(MfaVerification.REJECTED);
        assertThat(service.authenticate(1L, "ABCD-1234")).isEqualTo(MfaVerification.REJECTED);
        assertThat(service.overview(1L).remainingRecoveryCodes()).isZero();
        // 対照: 読む構成では使える
        mfaProperties.setLegacyFormatsReadable(true);
        assertThat(service.authenticate(1L, "ABCD-1234")).isEqualTo(MfaVerification.RECOVERY_CODE);
    }

    /** B2: 鍵の輪番。旧い鍵が残っていれば読めて新しい鍵で書き直し、旧い鍵を外した後も書き直した値は読める。 */
    @Test
    void 鍵を替えた後は検証に成功した時に新しい鍵で書き直し旧い鍵が無ければ復号しない() {
        String secret = enroll();
        String before = mfa.getEncryptedTotpSecret();
        mfaProperties.setKeyring(Map.of("v2", "next-generation-mfa-key"));
        mfaProperties.setCurrentKeyVersion("v2");

        assertThat(service.authenticate(1L, TotpUtil.code(secret, CURRENT_STEP, 6))).isEqualTo(MfaVerification.TOTP);
        ArgumentCaptor<String> rewritten = ArgumentCaptor.forClass(String.class);
        verify(userMfaMapper).rewriteSecret(eq(10L), eq(before), rewritten.capture(), eq("v2"));
        assertThat(rewritten.getValue()).startsWith("a1:v2:");

        mfaProperties.setEncryptionKey("rotated-away");
        assertThat(service.authenticate(1L, TotpUtil.code(secret, CURRENT_STEP, 6)))
                .as("旧い鍵を外すと、書き直していない値は読めない").isEqualTo(MfaVerification.REJECTED);
        // 復号できなくても、回復コードは照合する（ENT-AUTH-E N1）
        when(recoveryCodeMapper.selectAvailable(TENANT, 1L)).thenReturn(List.of(legacyCode(22L, "ABCD-1234")));
        when(recoveryCodeMapper.markUsed(eq(22L), any())).thenReturn(1);
        assertThat(service.authenticate(1L, "ABCD-1234")).isEqualTo(MfaVerification.RECOVERY_CODE);
        mfa.setEncryptedTotpSecret(rewritten.getValue());
        assertThat(service.authenticate(1L, TotpUtil.code(secret, CURRENT_STEP, 6))).isEqualTo(MfaVerification.TOTP);
    }

    /** B2: 暗号文は tenant・本人・用途に束縛され、別の行・別の列の値に置き換えると復号できない。 */
    @Test
    void 別の利用者や登録の途中の列から移した暗号文は復号できない() {
        String secret = enroll();
        String mine = mfa.getEncryptedTotpSecret();
        mfa.setUserId(2L);
        assertThat(service.authenticate(2L, TotpUtil.code(secret, CURRENT_STEP, 6)))
                .as("別の利用者の行へ移した暗号文").isEqualTo(MfaVerification.REJECTED);
        mfa.setUserId(1L);

        MfaSetupResponse pending = service.setup(1L);
        mfa.setEncryptedTotpSecret(mfa.getPendingTotpSecret());
        assertThat(service.authenticate(1L, TotpUtil.code(pending.secret(), CURRENT_STEP, 6)))
                .as("登録の途中の暗号文を本番の列へ移した").isEqualTo(MfaVerification.REJECTED);
        assertThat(service.verifyTotp(1L, TotpUtil.code(pending.secret(), CURRENT_STEP, 6))).isFalse();
        mfa.setEncryptedTotpSecret(mine);
        mfa.setPendingTotpSecret(mine);
        assertThatThrownBy(() -> service.enable(1L, TotpUtil.code(secret, CURRENT_STEP, 6), CONTEXT))
                .as("本番の暗号文を登録の途中の列へ移した").isInstanceOf(IllegalStateException.class);
        mfa.setPendingTotpSecret(legacyCipher("v1", "test-only-mfa-key", secret));
        assertThatThrownBy(() -> service.enable(1L, TotpUtil.code(secret, CURRENT_STEP, 6), CONTEXT))
                .as("登録の途中の列に旧い形式は認めない").isInstanceOf(IllegalStateException.class);
        // 対照: 元の列の値のままなら確認できる
        assertThat(service.authenticate(1L, TotpUtil.code(secret, CURRENT_STEP, 6))).isEqualTo(MfaVerification.TOTP);
    }

    @Test
    void 概要は登録と残数と登録し直しの勧めを返す() {
        assertThat(service.overview(1L)).isEqualTo(new MfaOverview(false, null, 0, false, null));
        enroll();
        MfaRecoveryCode removedKey = new MfaRecoveryCode();
        removedKey.setHashAlgorithm("HMAC-SHA256");
        removedKey.setHashKeyVersion("v9");
        MfaRecoveryCode currentKey = new MfaRecoveryCode();
        currentKey.setHashAlgorithm("HMAC-SHA256");
        currentKey.setHashKeyVersion("v1");
        when(recoveryCodeMapper.selectAvailable(TENANT, 1L)).thenReturn(List.of(currentKey, removedKey, legacyCode(22L, "ABCD-1234")));
        when(recoveryCodeMapper.countUsedSince(eq(TENANT), eq(1L), any())).thenReturn(0).thenReturn(1);
        assertThat(service.overview(1L)).isEqualTo(new MfaOverview(true, LocalDateTime.now(clock), 2, false, null));
        assertThat(service.overview(1L).reenrollRecommended()).isTrue();
    }

    @Test
    void 回復コードの作り直しは登録済みの時だけで前のcodeを無効にする() {
        assertThatThrownBy(() -> service.reissueRecoveryCodes(1L, CONTEXT)).isInstanceOf(BusinessException.class);
        enroll();
        assertThat(service.reissueRecoveryCodes(1L, CONTEXT)).hasSize(3);
        verify(recoveryCodeMapper, org.mockito.Mockito.times(2)).revokeAvailable(eq(TENANT), eq(1L), any());
    }

    /** B3: 登録の由来を記録し、回復コードから登録し直した登録だけを24時間、権限の高い操作の確認に使わせない。 */
    @Test
    void 登録の由来を記録し回復コードからの登録し直しだけを24時間制限する() {
        assertThat(service.restrictedUntil(1L)).as("登録が無い").isNull();
        enroll();
        assertThat(mfa.getEnrollmentOrigin()).isEqualTo("INITIAL");
        assertThat(service.restrictedUntil(1L)).isNull();

        enroll(MfaEvidenceMethod.TOTP);
        assertThat(mfa.getEnrollmentOrigin()).isEqualTo("TOTP");
        assertThat(service.restrictedUntil(1L)).isNull();

        enroll(MfaEvidenceMethod.RECOVERY_CODE);
        assertThat(mfa.getEnrollmentOrigin()).isEqualTo("RECOVERY_CODE");
        LocalDateTime now = LocalDateTime.now(clock);
        assertThat(service.restrictedUntil(1L)).isEqualTo(now.plusHours(24));
        assertThat(service.overview(1L).restrictedUntil()).isEqualTo(now.plusHours(24));
        mfa.setEnrollmentOriginAt(now.minusHours(24).plusSeconds(1));
        assertThat(service.restrictedUntil(1L)).isEqualTo(now.plusSeconds(1));
        mfa.setEnrollmentOriginAt(now.minusHours(24));
        assertThat(service.restrictedUntil(1L)).as("24時間を過ぎた").isNull();

        // 登録し直しの確かめ方が分からない時・知らない由来・日時の無い由来は、制限のある側に倒す
        enroll(null);
        assertThat(mfa.getEnrollmentOrigin()).isEqualTo("RECOVERY_CODE");
        mfa.setEnrollmentOriginAt(null);
        assertThat(service.restrictedUntil(1L)).isEqualTo(now.plusHours(24));
        mfa.setEnrollmentOrigin("UNKNOWN");
        assertThat(service.restrictedUntil(1L)).isEqualTo(now.plusHours(24));
        // 由来を記録する前の登録と、管理者の解除の後の登録には制限が無い
        mfa.setEnrollmentOrigin(null);
        assertThat(service.restrictedUntil(1L)).isNull();
        mfa.setEnabledAt(null);
        mfa.setEnrollmentOrigin("ADMIN_RESET");
        enroll(null);
        assertThat(mfa.getEnrollmentOrigin()).isEqualTo("ADMIN_RESET");
        assertThat(service.restrictedUntil(1L)).isNull();
        service.reset(1L, "MFA_RESET_BY_ADMIN");
        verify(userMfaMapper).clear(10L, now);
    }

    /** P3-3・P3-5: 監査・他の session の失効・通知は、切替えと同じ所で行う。初めての登録では他の session を失効させない。 */
    @Test
    void 登録し直しと作り直しは他のsessionを失効させ必須の監査と通知を残す() {
        enroll();
        verify(persistentSessionService, never()).revokeOthers(any(), any(), any());
        verify(auditLogService).recordRequired("admin", "AUTH", "/api/security/mfa/enable", 200, "BREAK_GLASS_MFA_ENABLED", true);
        verify(securityNotifier).authenticatorRegistered(1L, LocalDateTime.now(clock));

        enroll();
        verify(persistentSessionService).revokeOthers(1L, "current-hash", "MFA_REENROLLED");
        service.reissueRecoveryCodes(1L, new MfaChangeContext("admin", "MFA_RECOVERY_CODES_REISSUED", MfaEvidenceMethod.TOTP,
                "current-hash"));
        verify(persistentSessionService).revokeOthers(1L, "current-hash", "MFA_RECOVERY_CODES_REISSUED");
        verify(auditLogService).recordRequired("admin", "AUTH", "/api/security/mfa/recovery-codes", 200,
                "MFA_RECOVERY_CODES_REISSUED", true);
        verify(securityNotifier).recoveryCodesReissued(1L, LocalDateTime.now(clock));
        // 追跡されていない session からの作り直しは、全ての session を失効させる
        service.reissueRecoveryCodes(1L, new MfaChangeContext("admin", "MFA_RECOVERY_CODES_REISSUED", MfaEvidenceMethod.TOTP, null));
        verify(persistentSessionService).revokeAllForUser(1L, "MFA_RECOVERY_CODES_REISSUED");
    }

    @Test
    void 必須の監査を書けない切替えと作り直しは例外にして通知しない() {
        MfaSetupResponse setup = service.setup(1L);
        doThrow(new IllegalStateException("audit unavailable")).when(auditLogService).recordRequired(anyString(), anyString(),
                anyString(), anyInt(), anyString(), anyBoolean());
        assertThatThrownBy(() -> service.enable(1L, TotpUtil.code(setup.secret(), CURRENT_STEP, 6), CONTEXT))
                .isInstanceOf(IllegalStateException.class);
        verify(securityNotifier, never()).authenticatorRegistered(any(), any());
        mfa.setEnabledAt(LocalDateTime.now(clock));
        assertThatThrownBy(() -> service.reissueRecoveryCodes(1L, CONTEXT)).isInstanceOf(IllegalStateException.class);
        verify(securityNotifier, never()).recoveryCodesReissued(any(), any());
    }

    private void enroll(MfaEvidenceMethod provedBy) {
        MfaSetupResponse setup = service.setup(1L);
        service.enable(1L, TotpUtil.code(setup.secret(), CURRENT_STEP, 6),
                new MfaChangeContext("admin", "BREAK_GLASS_MFA_ENABLED", provedBy, "current-hash"));
    }

    private String enroll() {
        MfaSetupResponse setup = service.setup(1L);
        service.enable(1L, TotpUtil.code(setup.secret(), CURRENT_STEP, 6), CONTEXT);
        return setup.secret();
    }

    /** どの許容の区切りとも一致しない6桁。 */
    private static String wrongCode(String secret) {
        Set<String> valid = Set.of(TotpUtil.code(secret, CURRENT_STEP - 1, 6), TotpUtil.code(secret, CURRENT_STEP, 6),
                TotpUtil.code(secret, CURRENT_STEP + 1, 6));
        for (String candidate : List.of("000000", "111111", "222222", "333333")) {
            if (!valid.contains(candidate)) {
                return candidate;
            }
        }
        throw new AssertionError();
    }

    private static MfaRecoveryCode legacyCode(long id, String code) {
        MfaRecoveryCode entity = new MfaRecoveryCode();
        entity.setId(id);
        entity.setHashAlgorithm("SHA-256");
        entity.setCodeHash(SecurityHashUtil.sha256(code));
        return entity;
    }

    /** V206 より前の形式（{@code 鍵の版:IV:暗号文}、鍵は設定値の SHA-256、AAD なし）。 */
    private static String legacyCipher(String version, String key, String secret) {
        try {
            byte[] iv = new byte[12];
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(StandardCharsets.UTF_8)), "AES"), new GCMParameterSpec(128, iv));
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            return version + ":" + encoder.encodeToString(iv) + ":"
                    + encoder.encodeToString(cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new AssertionError(e);
        }
    }
}
