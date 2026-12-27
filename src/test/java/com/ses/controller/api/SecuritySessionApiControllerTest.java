package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.config.MfaEnforcementFilter;
import com.ses.config.OidcLoginUser;
import com.ses.config.SecondFactorLoginService;
import com.ses.dto.security.MfaCodeRequest;
import com.ses.dto.security.MfaVerifyRequest;
import com.ses.dto.security.MfaEnrollmentResponse;
import com.ses.dto.security.MfaResetRequest;
import com.ses.dto.security.MfaSetupResponse;
import com.ses.dto.security.MfaStatusResponse;
import com.ses.entity.SysUser;
import com.ses.service.AuditLogService;
import com.ses.service.security.AccountLockService;
import com.ses.service.security.AdministratorMfaResetService;
import com.ses.service.security.AdministratorOperationService;
import com.ses.service.security.AuthenticationMetrics;
import com.ses.service.security.MfaAttemptLimit;
import com.ses.service.security.MfaAttemptService;
import com.ses.service.security.MfaChangeContext;
import com.ses.service.security.MfaEvidenceMethod;
import com.ses.service.security.MfaService;
import com.ses.service.security.MfaSessionEvidence;
import com.ses.service.security.MfaVerification;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.SecondFactorAccess;
import com.ses.service.security.SecondFactorPending;
import com.ses.service.security.SecurityNotifier;
import com.ses.service.security.StepUpRequiredException;
import com.ses.service.security.StepUpService;
import com.ses.service.security.impl.DefaultMfaRequirementPolicy;
import com.ses.service.security.impl.SessionAuthenticationAssuranceResolver;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SecuritySessionApiControllerTest {

    private static final Instant NOW = Instant.parse("2026-11-29T01:00:00Z");

    @Mock
    private MfaService mfaService;
    @Mock
    private PersistentSessionService persistentSessionService;
    @Mock
    private MfaAttemptService mfaAttemptService;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private AccountLockService accountLockService;
    @Mock
    private AdministratorMfaResetService administratorMfaResetService;
    @Mock
    private AdministratorOperationService administratorOperations;
    @Mock
    private SecurityNotifier securityNotifier;
    @Mock
    private ObjectProvider<MeterRegistry> registries;

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private SecuritySessionApiController controller;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        lenient().when(registries.getIfAvailable()).thenReturn(registry);
        // 確認・理由・記録・通知は AdministratorOperationServiceTest が見る。ここでは変更をそのまま実行する
        lenient().when(administratorOperations.run(any(), any(), org.mockito.ArgumentMatchers.anyBoolean(), any(), any(), any(), any()))
                .thenAnswer(call -> ((java.util.function.Supplier<?>) call.getArgument(6)).get());
        SecondFactorAccess policy = new SecondFactorAccess(new DefaultMfaRequirementPolicy(mfaService, null), mfaService, null,
                false);
        SessionAuthenticationAssuranceResolver resolver = new SessionAuthenticationAssuranceResolver();
        controller = new SecuritySessionApiController(mfaService, persistentSessionService, mfaAttemptService, auditLogService,
                policy, resolver, new SecondFactorLoginService(persistentSessionService, accountLockService, policy, mfaService, clock),
                new StepUpService(resolver, mfaService, clock), administratorMfaResetService, administratorOperations, securityNotifier,
                new AuthenticationMetrics(registries));
        request = new MockHttpServletRequest();
        response = new MockHttpServletResponse();
        authenticate(new UsernamePasswordAuthenticationToken(new LoginUser(user(), authorities(), "default"), "n/a", authorities()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void pending中の既存MFAユーザーはsetupでsecretを置換できない() {
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.isConfigured(1L)).thenReturn(true);
        HttpSession session = request.getSession(true);
        session.setAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE, Boolean.TRUE);
        session.setAttribute(SecondFactorPending.SESSION_ATTRIBUTE, new SecondFactorPending(1L, NOW.plusSeconds(60)));

        assertThrows(BusinessException.class, () -> controller.setup(current(), request));
        verify(mfaService, never()).setup(1L);
    }

    @Test
    void 未検証の管理者は自分のMFAをresetできない() {
        HttpSession session = request.getSession(true);
        session.setAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE, Boolean.TRUE);

        assertThrows(BusinessException.class,
                () -> controller.reset(1L, new MfaResetRequest("紛失"), current(), request));
        verify(administratorMfaResetService, never()).reset(any(), any(), any(), any(), any());

        // 対照: 他人の解除は管理者の操作として通す（理由を渡す）
        controller.reset(2L, new MfaResetRequest("紛失"), current(), request);
        verify(administratorMfaResetService).reset(1L, "admin", 2L, "紛失", null);
    }

    @Test
    void MFA失敗はuserSessionSourceの試行guardへ記録する() {
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.authenticate(1L, "000000")).thenReturn(MfaVerification.REJECTED);

        assertThrows(BusinessException.class, () -> controller.verify(new MfaVerifyRequest("000000", null), current(), request, response));

        // 照合の前に払う（並行する要求が、数える前に照合へ進まない。ENT-AUTH-D2 B4）
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(mfaAttemptService, mfaService);
        order.verify(mfaAttemptService).reserve(1L, request);
        order.verify(mfaService).authenticate(1L, "000000");
        order.verify(mfaAttemptService).recordFailure(1L, request);
        verify(securityNotifier, never()).secondFactorLocked(any(), any());
        assertThat(registry.counter("ses.auth.second.factor.failures", "operation", "verify").count()).isEqualTo(1);
    }

    /** #888: 確認コード・回復コードの誤りは、本人の「最近のログイン」に出る監査として残す（応答は今まで通り）。 */
    @Test
    void 確認コードと回復コードの誤りを本人の履歴用監査に残す() {
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.authenticate(1L, "000000")).thenReturn(MfaVerification.REJECTED);
        when(mfaService.authenticate(1L, "ABCD-EFGH-IJKL-MNOP")).thenReturn(MfaVerification.REJECTED);

        assertThrows(BusinessException.class, () -> controller.verify(new MfaVerifyRequest("000000", null), current(), request, response));
        assertThrows(BusinessException.class,
                () -> controller.verify(new MfaVerifyRequest("ABCD-EFGH-IJKL-MNOP", null), current(), request, response));

        verify(auditLogService).record("admin", "AUTH", "/api/security/mfa/verify", 401,
                "BREAK_GLASS_MFA_CONFIRMATION_CODE_FAILED", false);
        verify(auditLogService).record("admin", "AUTH", "/api/security/mfa/verify", 401,
                "BREAK_GLASS_MFA_RECOVERY_CODE_FAILED", false);
    }

    /** 済んだ session は6桁しか照合しないので、回復コードの形の誤入力も確認コードの誤りとして残す。 */
    @Test
    void 済んだsessionで回復コードの形を誤入力しても確認コードの誤りとして残す() {
        when(mfaService.isRequired(any())).thenReturn(true);
        putEvidence(1L, MfaEvidenceMethod.TOTP, NOW);
        when(mfaService.verifyTotp(1L, "ABCD-EFGH-IJKL-MNOP")).thenReturn(false);

        assertThrows(BusinessException.class,
                () -> controller.verify(new MfaVerifyRequest("ABCD-EFGH-IJKL-MNOP", null), current(), request, response));

        verify(mfaService, never()).authenticate(any(), any());
        verify(auditLogService).record("admin", "AUTH", "/api/security/mfa/verify", 401,
                "BREAK_GLASS_MFA_CONFIRMATION_CODE_FAILED", false);
        verify(auditLogService, never()).record(any(), any(), any(),
                org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.contains("RECOVERY_CODE_FAILED"),
                org.mockito.ArgumentMatchers.anyBoolean());
    }

    /** 監査 code の判定が落ちても、試行の記録・上限通知・401応答は変えない（best-effort）。 */
    @Test
    void 監査codeの判定が落ちても試行記録と401応答を変えない() {
        LocalDateTime lockedUntil = LocalDateTime.of(2026, 11, 29, 1, 15);
        // 1回目は入口判定（mayUseTotp）、2回目が監査 code の判定
        when(mfaService.isRequired(any())).thenReturn(true)
                .thenThrow(new IllegalStateException("requirement unavailable"));
        when(mfaService.authenticate(1L, "000000")).thenReturn(MfaVerification.REJECTED);
        when(mfaAttemptService.reserve(1L, request)).thenReturn(new MfaAttemptLimit(lockedUntil, false));

        assertThatThrownBy(() -> controller.verify(new MfaVerifyRequest("000000", null), current(), request, response))
                .isInstanceOf(BusinessException.class).hasMessage("error.mfa.invalidCode");

        verify(mfaAttemptService).recordFailure(1L, request);
        verify(securityNotifier).secondFactorLocked(1L, lockedUntil);
        verify(auditLogService, never()).record(any(), any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    /** #888: 登録時・step-up のコード誤りも残すが、設定の期限切れは誤りではないので残さない。 */
    @Test
    void 登録時とstepUpのコード誤りも履歴用監査に残し期限切れは残さない() {
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.isConfigured(1L)).thenReturn(false);
        when(mfaService.enable(org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.eq("000000"), any()))
                .thenThrow(BusinessException.of("error.mfa.invalidCode"));
        when(mfaService.enable(org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.eq("111111"), any()))
                .thenThrow(BusinessException.of("error.mfa.setupExpired"));

        assertThrows(BusinessException.class, () -> controller.enable(new MfaCodeRequest("000000"), current(), request, response));
        assertThrows(BusinessException.class, () -> controller.enable(new MfaCodeRequest("111111"), current(), request, response));

        verify(auditLogService).record("admin", "AUTH", "/api/security/mfa/enable", 401,
                "BREAK_GLASS_MFA_CONFIRMATION_CODE_FAILED", false);
        verify(auditLogService, org.mockito.Mockito.times(1)).record(any(), any(), any(),
                org.mockito.ArgumentMatchers.anyInt(), any(), org.mockito.ArgumentMatchers.anyBoolean());

        putEvidence(1L, MfaEvidenceMethod.TOTP, NOW);
        when(mfaService.verifyTotp(1L, "000000")).thenReturn(false);
        assertThrows(BusinessException.class, () -> controller.stepUp(new MfaCodeRequest("000000"), current(), request, response));
        verify(auditLogService).record("admin", "AUTH", "/api/security/step-up", 401,
                "BREAK_GLASS_MFA_CONFIRMATION_CODE_FAILED", false);
    }

    /** B4: 誤りで確認が止まったら本人へ知らせる（パスワードを知る他人が止め続けられるため）。 */
    @Test
    void 確認が止まったら本人へ通知し計数する() {
        LocalDateTime lockedUntil = LocalDateTime.of(2026, 11, 29, 1, 15);
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.authenticate(1L, "000000")).thenReturn(MfaVerification.REJECTED);
        when(mfaAttemptService.reserve(1L, request)).thenReturn(new MfaAttemptLimit(lockedUntil, false));

        assertThrows(BusinessException.class, () -> controller.verify(new MfaVerifyRequest("000000", null), current(), request, response));

        verify(securityNotifier).secondFactorLocked(1L, lockedUntil);
        assertThat(registry.counter("ses.auth.locks", "kind", "second_factor").count()).isEqualTo(1);
    }

    /** B16: 1日の上限に達したら、本人と全ての管理者へ知らせる。 */
    @Test
    void 一日の上限に達したら本人と管理者へ知らせる() {
        LocalDateTime until = LocalDateTime.of(2026, 11, 30, 1, 0);
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.authenticate(1L, "000000")).thenReturn(MfaVerification.REJECTED);
        when(mfaAttemptService.reserve(1L, request)).thenReturn(new MfaAttemptLimit(until, true));

        assertThrows(BusinessException.class, () -> controller.verify(new MfaVerifyRequest("000000", null), current(), request, response));

        verify(securityNotifier).secondFactorStopped(1L, until);
        verify(securityNotifier, never()).secondFactorLocked(any(), any());
    }

    @Test
    void 重要監査が保存できなければMFA完了にしない() {
        pendingLogin();
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.authenticate(1L, "123456")).thenReturn(MfaVerification.TOTP);
        doThrow(new IllegalStateException("audit unavailable")).when(auditLogService).recordRequired(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyBoolean());

        assertThrows(IllegalStateException.class,
                () -> controller.verify(new MfaVerifyRequest("123456", null), current(), request, response));

        assertThat(request.getSession().getAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE)).isNull();
        verify(mfaAttemptService, never()).recordSuccess(1L, request);
    }

    @Test
    void MFA検証の成功は検証済みの印を本人のuserIdへ結び付ける() {
        pendingLogin();
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.authenticate(1L, "123456")).thenReturn(MfaVerification.TOTP);
        String before = request.getSession().getId();

        controller.verify(new MfaVerifyRequest("123456", null), current(), request, response);

        assertThat(request.getSession().getAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE))
                .isEqualTo(new MfaSessionEvidence(1L, "default", MfaEvidenceMethod.TOTP, NOW));
        assertThat(request.getSession().getId()).as("検証の後に session ID を替える").isNotEqualTo(before);
    }

    @Test
    void 回復コードで入ったsessionは回復コードの証拠になり使用を計数する() {
        pendingLogin();
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.authenticate(1L, "ABCD-EFGH-IJKL-MNOP")).thenReturn(MfaVerification.RECOVERY_CODE);

        controller.verify(new MfaVerifyRequest("ABCD-EFGH-IJKL-MNOP", null), current(), request, response);

        assertThat(evidence().method()).isEqualTo(MfaEvidenceMethod.RECOVERY_CODE);
        assertThat(registry.counter("ses.auth.recovery.code.used").count()).isEqualTo(1);
    }

    @Test
    void 別の主体のMFA検証済みの印ではTOTPを再登録できない() {
        // review P3-a: 同じブラウザで別の主体が検証した証拠を引き継いでも、本人の検証が済むまで既存TOTPを置き換えさせない
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.isConfigured(1L)).thenReturn(true);
        putEvidence(99L, MfaEvidenceMethod.TOTP, NOW);
        // 廃止した印を本人のものにしても、判定は変わらない
        request.getSession().setAttribute("SES_MFA_VERIFIED", Boolean.TRUE);
        request.getSession().setAttribute("SES_MFA_VERIFIED_USER_ID", 1L);

        assertThrows(BusinessException.class, () -> controller.setup(current(), request));
        verify(mfaService, never()).setup(1L);

        // 本人（user id 1）が検証した証拠なら再登録できる
        putEvidence(1L, MfaEvidenceMethod.TOTP, NOW);
        controller.setup(current(), request);
        verify(mfaService).setup(1L);
    }

    /** C: 登録し直しは15分以内の確認が要る。確認し直せば同じ操作ができる。回復コードで入った session は登録し直しだけできる。 */
    @Test
    void 登録し直しは15分以内の確認を求め確認し直せばできる() {
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.isConfigured(1L)).thenReturn(true);
        putEvidence(1L, MfaEvidenceMethod.TOTP, NOW.minus(Duration.ofMinutes(15)).minusSeconds(1));

        assertThrows(StepUpRequiredException.class, () -> controller.setup(current(), request));
        assertThrows(StepUpRequiredException.class, () -> controller.enable(new MfaCodeRequest("123456"), current(), request, response));
        assertThrows(StepUpRequiredException.class, () -> controller.reissueRecoveryCodes(current(), request));
        verify(mfaService, never()).setup(1L);
        verify(mfaService, never()).reissueRecoveryCodes(any(), any());

        when(mfaService.verifyTotp(1L, "000000")).thenReturn(false);
        assertThrows(BusinessException.class, () -> controller.stepUp(new MfaCodeRequest("000000"), current(), request, response));
        assertThrows(StepUpRequiredException.class, () -> controller.setup(current(), request));
        when(mfaService.verifyTotp(1L, "123456")).thenReturn(true);
        controller.stepUp(new MfaCodeRequest("123456"), current(), request, response);
        verify(auditLogService).recordRequired("admin", "AUTH", "/api/security/step-up", 200, "MFA_STEP_UP_VERIFIED", true);
        assertThat(evidence().verifiedAt()).isEqualTo(NOW);

        controller.setup(current(), request);
        verify(mfaService).setup(1L);
        // 必須の監査・他の session の失効・通知は、service が作り直しと同じ transaction で行う（MfaServiceImplTest）
        MfaChangeContext expected = new MfaChangeContext("admin", "MFA_RECOVERY_CODES_REISSUED", MfaEvidenceMethod.TOTP, "row-hash");
        request.getSession().setAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE, "row-hash");
        when(mfaService.reissueRecoveryCodes(1L, expected)).thenReturn(List.of("A", "B"));
        ResponseEntity<?> reissued = controller.reissueRecoveryCodes(current(), request);
        assertThat(reissued.getHeaders().getCacheControl()).isEqualTo("no-store");
        verify(mfaService).reissueRecoveryCodes(1L, expected);
    }

    @Test
    void 回復コードで入ったsessionは登録し直しだけができstepUpと作り直しはできない() {
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.isConfigured(1L)).thenReturn(true);
        putEvidence(1L, MfaEvidenceMethod.RECOVERY_CODE, NOW.minusSeconds(60));

        assertThatThrownBy(() -> controller.stepUp(new MfaCodeRequest("123456"), current(), request, response))
                .isInstanceOf(BusinessException.class).hasMessage("error.stepUp.recoverySession");
        assertThatThrownBy(() -> controller.reissueRecoveryCodes(current(), request))
                .isInstanceOf(BusinessException.class).hasMessage("error.stepUp.recoverySession");
        verify(mfaService, never()).verifyTotp(any(), any());

        controller.setup(current(), request);
        verify(mfaService).setup(1L);
        when(mfaService.enable(1L, "123456", new MfaChangeContext("admin", "BREAK_GLASS_MFA_ENABLED",
                MfaEvidenceMethod.RECOVERY_CODE, null))).thenReturn(new MfaSetupResponse(true, null, null, List.of("A")));
        controller.enable(new MfaCodeRequest("123456"), current(), request, response);
        assertThat(evidence().method()).as("登録し直しても、この session は回復コードで入ったまま")
                .isEqualTo(MfaEvidenceMethod.RECOVERY_CODE);

        putEvidence(1L, MfaEvidenceMethod.RECOVERY_CODE, NOW.minus(Duration.ofMinutes(15)).minusSeconds(1));
        assertThatThrownBy(() -> controller.setup(current(), request))
                .isInstanceOf(BusinessException.class).hasMessage("error.stepUp.recoverySession");
    }

    /** D2: secret と QR は保存させない応答だけに載せ、文字列表現（log）に出さない。 */
    @Test
    void 登録の応答はno_storeでQRを含み文字列表現にsecretを出さない() {
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.setup(1L)).thenReturn(new MfaSetupResponse(false, "JBSWY3DPEHPK3PXP",
                "otpauth://totp/SES%3Aadmin?secret=JBSWY3DPEHPK3PXP&issuer=SES", List.of()));

        ResponseEntity<com.ses.common.result.ApiResult<MfaEnrollmentResponse>> result = controller.setup(current(), request);

        assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");
        MfaEnrollmentResponse data = result.getBody().getData();
        assertThat(data.secret()).isEqualTo("JBSWY3DPEHPK3PXP");
        assertThat(data.qrSvg()).startsWith("<svg ").doesNotContain("JBSWY3DPEHPK3PXP").doesNotContain("otpauth");
        assertThat(data.toString()).doesNotContain("JBSWY3DPEHPK3PXP").doesNotContain("svg");
    }

    /** B3: 回復コードから登録し直して24時間に満たない認証アプリでは、step-up もその先の操作もできない（試行も払わない）。 */
    @Test
    void 回復コードから登録し直した認証アプリは24時間stepUpに使えない() {
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.isConfigured(1L)).thenReturn(true);
        putEvidence(1L, MfaEvidenceMethod.TOTP, NOW);
        when(mfaService.restrictedUntil(1L)).thenReturn(LocalDateTime.of(2026, 11, 30, 1, 0));
        assertThatThrownBy(() -> controller.stepUp(new MfaCodeRequest("123456"), current(), request, response))
                .isInstanceOf(BusinessException.class).hasMessage("error.stepUp.restricted");
        assertThatThrownBy(() -> controller.reissueRecoveryCodes(current(), request))
                .isInstanceOf(BusinessException.class).hasMessage("error.stepUp.restricted");
        assertThatThrownBy(() -> controller.setup(current(), request))
                .isInstanceOf(BusinessException.class).hasMessage("error.stepUp.restricted");
        verify(mfaAttemptService, never()).reserve(any(), any());
        verify(mfaService, never()).setup(any());

        // 対照: 制限が無ければ（24時間を過ぎれば）できる
        when(mfaService.restrictedUntil(1L)).thenReturn(null);
        controller.setup(current(), request);
        verify(mfaService).setup(1L);
    }

    /** B3: 自分の登録の解除 → 登録し直しで、回復コードからの登録し直しの制限を外せない。 */
    @Test
    void 自分の登録の解除は認証アプリで確かめたsessionで制限の無い登録だけができる() {
        putEvidence(1L, MfaEvidenceMethod.RECOVERY_CODE, NOW);
        assertThatThrownBy(() -> controller.reset(1L, new MfaResetRequest("紛失"), current(), request))
                .isInstanceOf(BusinessException.class).hasMessage("error.stepUp.recoverySession");
        putEvidence(1L, MfaEvidenceMethod.TOTP, NOW);
        when(mfaService.restrictedUntil(1L)).thenReturn(LocalDateTime.of(2026, 11, 30, 1, 0));
        assertThatThrownBy(() -> controller.reset(1L, new MfaResetRequest("紛失"), current(), request))
                .isInstanceOf(BusinessException.class).hasMessage("error.stepUp.restricted");
        verify(administratorMfaResetService, never()).reset(any(), any(), any(), any(), any());

        // 対照: 制限が無ければ、認証アプリで確かめた session で解除できる
        when(mfaService.restrictedUntil(1L)).thenReturn(null);
        controller.reset(1L, new MfaResetRequest("紛失"), current(), request);
        verify(administratorMfaResetService).reset(1L, "admin", 1L, "紛失", null);
    }

    /** P3-7: 第二要素を確かめるまでは、登録済みかと「第二要素の前」かだけを返し、登録の情報を照会もしない。 */
    @Test
    void 第二要素を確かめるまでは状態の詳細を返さない() {
        pendingLogin();
        when(mfaService.isConfigured(1L)).thenReturn(true);
        assertThat(controller.mfaStatus(current(), request).getData())
                .isEqualTo(new MfaStatusResponse(null, true, true, false, null, null, null, null, null));
        verify(mfaService, never()).overview(any());
    }

    /** #1527: 覚えた端末の session は、登録し直し・回復コードの作り直し・自分の登録の解除の前に6桁を求め、確かめると続けられる。 */
    @Test
    void 覚えた端末のsessionは重要な変更の前に確認コードを求め確かめると続けられる() {
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.isConfigured(1L)).thenReturn(true);
        putEvidence(1L, MfaEvidenceMethod.REMEMBERED_DEVICE, NOW);
        assertThrows(StepUpRequiredException.class, () -> controller.setup(current(), request));
        assertThrows(StepUpRequiredException.class, () -> controller.reissueRecoveryCodes(current(), request));
        assertThrows(StepUpRequiredException.class, () -> controller.reset(1L, new MfaResetRequest("紛失"), current(), request));
        verify(mfaService, never()).setup(1L);
        verify(mfaService, never()).reissueRecoveryCodes(any(), any());
        verify(administratorMfaResetService, never()).reset(any(), any(), any(), any(), any());

        when(mfaService.verifyTotp(1L, "123456")).thenReturn(true);
        controller.stepUp(new MfaCodeRequest("123456"), current(), request, response);
        assertThat(evidence().method()).isEqualTo(MfaEvidenceMethod.TOTP);
        controller.setup(current(), request);
        controller.reset(1L, new MfaResetRequest("紛失"), current(), request);
        verify(mfaService).setup(1L);
        verify(administratorMfaResetService).reset(1L, "admin", 1L, "紛失", null);
    }

    /** #1527: 端末の版を進めてから session を失効させ、その間に終わった login の cookie も効かなくする。 */
    @Test
    void sessionの失効は端末の取り消しで前後を挟む() {
        com.ses.service.security.LoginThrottle throttle = org.mockito.Mockito.mock(com.ses.service.security.LoginThrottle.class);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "loginThrottle", throttle);
        request.getSession(true).setAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE, "row-hash");
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(throttle, persistentSessionService);

        controller.revoke(9L, current(), request);
        order.verify(throttle).forgetDevices(1L);
        order.verify(persistentSessionService).revoke(9L, 1L, "row-hash", "USER_REVOKED");
        order.verify(throttle).forgetDevices(1L);

        controller.revokeOthers(current(), request);
        order.verify(throttle).forgetTrust(1L);
        order.verify(persistentSessionService).revokeOthers(1L, "row-hash", "USER_REVOKED_OTHERS");
        order.verify(throttle).forgetDevices(1L);

        controller.revokeAll(current(), request);
        order.verify(throttle).forgetTrust(1L);
        order.verify(persistentSessionService).revokeAllForUser(1L, "USER_REVOKED_ALL");
        order.verify(throttle).forgetDevices(1L);
    }

    /** P3-8: 確認コードは文字列表現（log・例外の文言）に出さず、長い値は照合の前に拒む。 */
    @Test
    void 確認コードは文字列表現に出さず64文字までだけを受ける() {
        assertThat(new MfaCodeRequest("123456").toString()).doesNotContain("123456");
        assertThat(new MfaVerifyRequest("123456", true).toString()).doesNotContain("123456");
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertThat(validator.validate(new MfaCodeRequest("1".repeat(64)))).isEmpty();
            assertThat(validator.validate(new MfaCodeRequest("1".repeat(65)))).hasSize(1);
            assertThat(validator.validate(new MfaCodeRequest(" "))).hasSize(1);
            assertThat(validator.validate(new MfaVerifyRequest("1".repeat(64), true))).isEmpty();
            assertThat(validator.validate(new MfaVerifyRequest("1".repeat(65), true))).hasSize(1);
            assertThat(validator.validate(new MfaVerifyRequest(" ", null))).hasSize(1);
        }
    }

    /** OIDC の主体は step-up の対象外で、従来どおりこの session での確認（と、確認した本人であること）を求める。 */
    @Test
    void OIDCの主体はTOTPの証拠で強さを代用せず登録し直しにこのsessionでの確認を求める() {
        var idToken = OidcIdToken.withTokenValue("t").subject("s").issuer("https://idp.invalid/t")
                .issuedAt(NOW.minusSeconds(7200)).expiresAt(NOW.plusSeconds(60)).build();
        OidcLoginUser oidc = new OidcLoginUser(user(), new DefaultOidcUser(authorities(), idToken), authorities(), true);
        authenticate(new OAuth2AuthenticationToken(oidc, authorities(), "oidc"));
        when(mfaService.isRequired(any())).thenReturn(true);
        when(mfaService.isConfigured(1L)).thenReturn(true);

        assertThatThrownBy(() -> controller.setup(current(), request))
                .isInstanceOf(BusinessException.class).hasMessage("error.mfa.reauthenticationRequired");
        putEvidence(1L, MfaEvidenceMethod.TOTP, NOW.minus(Duration.ofHours(1)));
        // 回復コードから登録し直した認証アプリで確かめた OIDC の session からの登録し直しで、24時間の制限を外せない（ENT-AUTH-E N4）
        when(mfaService.restrictedUntil(1L)).thenReturn(LocalDateTime.of(2026, 11, 30, 1, 0));
        assertThatThrownBy(() -> controller.setup(current(), request))
                .isInstanceOf(BusinessException.class).hasMessage("error.stepUp.restricted");
        verify(mfaService, never()).setup(1L);
        when(mfaService.restrictedUntil(1L)).thenReturn(null);
        controller.setup(current(), request);
        verify(mfaService).setup(1L);
        assertThat(new SessionAuthenticationAssuranceResolver().resolve(current(), request.getSession()).level())
                .isEqualTo(com.ses.service.security.AuthenticationAssurance.Level.IDP_MFA);
    }

    private void pendingLogin() {
        HttpSession session = request.getSession(true);
        session.setAttribute(MfaEnforcementFilter.MFA_PENDING_ATTRIBUTE, Boolean.TRUE);
        session.setAttribute(SecondFactorPending.SESSION_ATTRIBUTE, new SecondFactorPending(1L, NOW.plusSeconds(60)));
    }

    private void putEvidence(Long userId, MfaEvidenceMethod method, Instant at) {
        request.getSession(true).setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(userId, "default", method, at));
    }

    private MfaSessionEvidence evidence() {
        return (MfaSessionEvidence) request.getSession().getAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE);
    }

    private static Authentication current() {
        return SecurityContextHolder.getContext().getAuthentication();
    }

    private static void authenticate(Authentication authentication) {
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    private static SysUser user() {
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("admin");
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        return user;
    }

    private static List<SimpleGrantedAuthority> authorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_管理者"));
    }
}
