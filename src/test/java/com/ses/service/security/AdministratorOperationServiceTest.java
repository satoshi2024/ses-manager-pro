package com.ses.service.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.config.OidcLoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.ProductionBootstrapMode;
import com.ses.entity.AuditLog;
import com.ses.entity.SysUser;
import com.ses.mapper.AccountSecurityEventMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AuditLogService;
import com.ses.service.security.impl.SessionAuthenticationAssuranceResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ENT-AUTH-E D1・D2: 対象が管理者の操作の確認・理由・記録・通知と、二人の確認の2人目の冷却。 */
class AdministratorOperationServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-30T01:00:00Z");
    private static final List<SimpleGrantedAuthority> ADMIN = List.of(new SimpleGrantedAuthority("ROLE_管理者"));

    private final SysUserMapper sysUserMapper = mock(SysUserMapper.class);
    private final AccountSecurityEventMapper events = mock(AccountSecurityEventMapper.class);
    private final MfaService mfaService = mock(MfaService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final SecurityNotifier notifier = mock(SecurityNotifier.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final Runnable change = mock(Runnable.class);
    private MfaRequirementPolicy.Requirement requirement = MfaRequirementPolicy.Requirement.LOCAL_USER;
    private AdministratorOperationService operations;
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        SecondFactorAccess access = new SecondFactorAccess(subject -> requirement, mfaService, null, true);
        operations = new AdministratorOperationService(sysUserMapper, events,
                new StepUpService(new SessionAuthenticationAssuranceResolver(), mfaService, clock), access, audit, notifier,
                new OidcSecurityProperties(), new ObjectMapper(), transactions, clock);
        request = new MockHttpServletRequest();
        request.getSession(true);
    }

    @Test
    void 対象が管理者なら15分以内のTOTPと理由を求めて記録と監査と通知を残す() {
        assertThatThrownBy(() -> run(local(), true, "退職者の後任")).as("証拠が無い").isInstanceOf(BusinessException.class);
        prove(NOW.minusSeconds(901));
        assertThatThrownBy(() -> run(local(), true, "退職者の後任")).isInstanceOf(StepUpRequiredException.class);
        prove(NOW.minusSeconds(60));
        assertThatThrownBy(() -> run(local(), true, " ")).isInstanceOf(OperationReasonRequiredException.class);
        assertThatThrownBy(() -> run(local(), true, "a".repeat(201))).isInstanceOf(BusinessException.class);
        verify(change, never()).run();

        run(local(), true, " 退職者の後任 ");
        InOrder order = inOrder(change, events, audit, notifier);
        order.verify(change).run();
        order.verify(events).insert("default", 9L, "ROLE_CHANGED", 1L, "退職者の後任", 0, LocalDateTime.of(2026, 11, 30, 1, 0));
        ArgumentCaptor<AuditLog> entry = ArgumentCaptor.forClass(AuditLog.class);
        order.verify(audit).recordDomainEventRequired(entry.capture());
        assertThat(entry.getValue().getApplicationCode()).isEqualTo("ACCOUNT_ROLE_CHANGED");
        assertThat(entry.getValue().getMethod()).hasSizeLessThanOrEqualTo(10);
        order.verify(notifier).administratorAccountChanged(9L, AccountSecurityEventType.ROLE_CHANGED, LocalDateTime.of(2026, 11, 30, 1, 0));
        verify(transactions).getTransaction(argThat(
                definition -> definition.getIsolationLevel() == TransactionDefinition.ISOLATION_READ_COMMITTED));
    }

    @Test
    void OIDCはIdPの保証で通り保証の無いOIDCと回復コードのsessionと24時間の制限の間は通らない() {
        run(oidc(true), true, "理由");
        verify(change).run();
        assertThatThrownBy(() -> run(oidc(false), true, "理由")).isInstanceOf(BusinessException.class);
        request.getSession().setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(1L, "default", MfaEvidenceMethod.RECOVERY_CODE, NOW));
        assertThatThrownBy(() -> run(local(), true, "理由")).hasMessage("error.stepUp.recoverySession");
        prove(NOW);
        when(mfaService.restrictedUntil(1L)).thenReturn(LocalDateTime.of(2026, 12, 1, 0, 0));
        assertThatThrownBy(() -> run(local(), true, "理由")).hasMessage("error.stepUp.restricted");
    }

    @Test
    void 対象が管理者でなければ確認を求めず記録だけを残す() {
        run(local(), false, null);
        verify(change).run();
        verify(events).insert(any(), any(), any(), any(), any(), anyInt(), any());
        verify(notifier, never()).administratorAccountChanged(any(), any(), any());
    }

    /** 免除は、本番初回の bootstrap の本人の session だけ（完了の後の再開・別の主体の session の印では免除しない。ENT-AUTH-E2 P3-5）。 */
    @Test
    void 初回のbootstrapのsessionだけが免除され冷却の対象外の印が付く() {
        requirement = MfaRequirementPolicy.Requirement.BOOTSTRAP;
        ProductionBootstrapMode mode = mock(ProductionBootstrapMode.class);
        Authentication bootstrapAdministrator = authenticated(ProductionBootstrapMode.BOOTSTRAP_USERNAME);
        request.getSession().setAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE);
        request.getSession().setAttribute(ProductionBootstrapMode.SESSION_USER_ATTRIBUTE, 1L);
        assertThatThrownBy(() -> run(bootstrapAdministrator, true, null)).as("初回かを確かめられない").isInstanceOf(BusinessException.class);
        operations.setBootstrapMode(mode);
        run(bootstrapAdministrator, true, null);
        verify(events).insert("default", 9L, "ROLE_CHANGED", 1L, null, 1, LocalDateTime.of(2026, 11, 30, 1, 0));
        assertThatThrownBy(() -> run(local(), true, null)).as("別の主体").isInstanceOf(BusinessException.class);
        when(mode.getReopenTicket()).thenReturn("SEC-1234");
        assertThatThrownBy(() -> run(bootstrapAdministrator, true, null)).as("完了の後の再開").isInstanceOf(BusinessException.class);
        prove(NOW.minusSeconds(60));
        run(bootstrapAdministrator, true, "承認された再開");
        verify(events).insert("default", 9L, "ROLE_CHANGED", 1L, "承認された再開", 0, LocalDateTime.of(2026, 11, 30, 1, 0));
        // 対照: 第二要素が必須でない構成（dev・試験の既定）の local の session には、確かめる第二要素が無い
        request.getSession().removeAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE);
        requirement = MfaRequirementPolicy.Requirement.NONE;
        run(local(), true, null);
    }

    /** ENT-AUTH-E2 P3-4・P3-23: 記録しない操作も、操作の間に管理者になった対象では成立しない。変えるものが無ければ記録しない。 */
    @Test
    void 記録しない操作も途中で管理者になった対象では成立せず変えるものが無ければ記録しない() {
        assertThat(operations.<String>runOrdinary(9L, () -> "OK")).isEqualTo("OK");
        verify(transactions).getTransaction(argThat(
                definition -> definition.getIsolationLevel() == TransactionDefinition.ISOLATION_READ_COMMITTED));
        assertThat(operations.run(AccountSecurityEventType.ACTIVATION_REVOKED, 9L, false, null, local(), request, () -> false)).isFalse();
        verify(events, never()).insert(any(), any(), any(), any(), any(), anyInt(), any());
        verify(audit, never()).recordDomainEventRequired(any());
        SysUser promoted = new SysUser();
        promoted.setRole("管理者");
        when(sysUserMapper.selectByIdAndTenant(9L, "default")).thenReturn(promoted);
        assertThatThrownBy(() -> operations.runOrdinary(9L, () -> "OK")).hasMessage("error.common.optimisticLock");
        verify(transactions).rollback(any());
    }

    /** ENT-AUTH-E3 P3-5: 管理者の氏名等の更新は、操作の間に降格されていたら成立させない。 */
    @Test
    void 管理者の記録しない更新は途中で管理者でなくなったら成立しない() {
        com.ses.entity.SysUser target = new com.ses.entity.SysUser();
        target.setRole("管理者");
        when(sysUserMapper.selectByIdAndTenant(9L, "default")).thenReturn(target);
        assertThat(operations.<String>runOrdinary(9L, true, () -> "OK")).isEqualTo("OK");
        target.setRole("営業");
        assertThatThrownBy(() -> operations.runOrdinary(9L, true, () -> "OK")).hasMessage("error.common.optimisticLock");
    }

    /** ENT-AUTH-E3 P3-2: 変化が無ければ、記録・監査・通知を残さない（確認と理由は求める）。 */
    @Test
    void 変化の無い操作は確認と理由を求めるが記録も通知もしない() {
        assertThatThrownBy(() -> operations.run(AccountSecurityEventType.EXTERNAL_IDENTITY_LINKED, 9L, true, "理由", local(), request,
                () -> "same", "changed"::equals)).isInstanceOf(BusinessException.class);
        prove(NOW.minusSeconds(60));
        assertThat(operations.<String>run(AccountSecurityEventType.EXTERNAL_IDENTITY_LINKED, 9L, true, "理由", local(), request,
                () -> "same", "changed"::equals)).isEqualTo("same");
        verify(events, never()).insert(any(), any(), any(), any(), any(), anyInt(), any());
        verify(notifier, never()).administratorAccountChanged(any(), any(), any());
        operations.<String>run(AccountSecurityEventType.EXTERNAL_IDENTITY_LINKED, 9L, true, "理由", local(), request,
                () -> "changed", "changed"::equals);
        verify(events).insert(any(), any(), any(), any(), any(), anyInt(), any());
    }

    /** ENT-AUTH-E3 P3-7: 利用者に結び付かない操作も、確認と理由を求め、必須監査に残す。 */
    @Test
    void 利用者に結び付かない操作も確認と理由と監査を通る() {
        assertThatThrownBy(() -> operations.runUnbound("ACCOUNT_LOGIN_SOURCES_RELEASED", "理由", local(), request, () -> 1))
                .isInstanceOf(BusinessException.class);
        prove(NOW.minusSeconds(60));
        assertThatThrownBy(() -> operations.runUnbound("ACCOUNT_LOGIN_SOURCES_RELEASED", " ", local(), request, () -> 1))
                .isInstanceOf(OperationReasonRequiredException.class);
        assertThat(operations.<Integer>runUnbound("ACCOUNT_LOGIN_SOURCES_RELEASED", " 全員が入れない ", local(), request, () -> 1)).isEqualTo(1);
        ArgumentCaptor<AuditLog> entry = ArgumentCaptor.forClass(AuditLog.class);
        verify(audit).recordDomainEventRequired(entry.capture());
        assertThat(entry.getValue().getApplicationCode()).isEqualTo("ACCOUNT_LOGIN_SOURCES_RELEASED");
        assertThat(entry.getValue().getAfterState()).contains("\"全員が入れない\"");
        assertThat(entry.getValue().getReferenceId()).isNull();
    }

    /** 操作の間に対象が管理者になったら、確認と理由を求めていない変更を成立させない。取消し（止める側）は通す。 */
    @Test
    void 操作の間に管理者になった対象の変更は成立しない() {
        SysUser promoted = new SysUser();
        promoted.setRole("管理者");
        when(sysUserMapper.selectByIdAndTenant(9L, "default")).thenReturn(promoted);
        assertThatThrownBy(() -> run(local(), false, null)).hasMessage("error.common.optimisticLock");
        verify(transactions).rollback(any());
        verify(events, never()).insert(any(), any(), any(), any(), any(), anyInt(), any());
        operations.run(AccountSecurityEventType.ACTIVATION_REVOKED, 9L, false, null, local(), request, () -> true);
        verify(events).insert("default", 9L, "ACTIVATION_REVOKED", 1L, null, 0, LocalDateTime.of(2026, 11, 30, 1, 0));
    }

    @Test
    void 記録か監査を書けなければ変更を取り消す() {
        prove(NOW);
        doThrow(new IllegalStateException("audit")).when(audit).recordDomainEventRequired(any());
        assertThatThrownBy(() -> run(local(), true, "理由")).isInstanceOf(IllegalStateException.class);
        verify(transactions).rollback(any());
        verify(notifier, never()).administratorAccountChanged(any(), any(), any());
    }

    @Test
    void 別の管理者に変えられてから24時間の管理者は二人の確認の2人目になれない() {
        SensitiveActorPolicy policy = new SensitiveActorPolicy(events, new OidcSecurityProperties(), clock);
        policy.requireSettled(1L);
        verify(events).countChangesByOthers("default", 1L, LocalDateTime.of(2026, 11, 29, 1, 0), AccountSecurityEventType.coolingTypes());
        when(events.countChangesByOthers(any(), any(), any(), any())).thenReturn(1);
        assertThatThrownBy(() -> policy.requireSettled(1L)).hasMessage("error.sensitiveActor.cooling");
        assertThatThrownBy(() -> policy.requireSettled(null)).isInstanceOf(BusinessException.class);
        when(events.countChangesByOthers(any(), any(), any(), any())).thenThrow(new IllegalStateException("DB"));
        assertThatThrownBy(() -> policy.requireSettled(1L)).isInstanceOf(IllegalStateException.class);
        assertThat(AccountSecurityEventType.coolingTypes()).contains("ACTIVATION_ISSUED", "ACTIVATION_COMPLETED",
                "MFA_RESET", "ROLE_CHANGED", "PERMISSION_GROUP_CHANGED", "ENABLED", "PASSWORD_SET", "EXTERNAL_IDENTITY_LINKED")
                .as("停止の解除は、他人が誤りを続けるだけで起こせるので冷却にしない（P2-10）").doesNotContain("ACTIVATION_REVOKED", "LOGIN_STOP_RELEASED");
    }

    private void run(Authentication authentication, boolean administrator, String reason) {
        operations.run(AccountSecurityEventType.ROLE_CHANGED, 9L, administrator, reason, authentication, request, () -> {
            change.run();
            return true;
        });
    }

    private void prove(Instant at) {
        request.getSession().setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(1L, "default", MfaEvidenceMethod.TOTP, at));
    }

    private static Authentication local() {
        return authenticated("admin-a");
    }

    private static Authentication authenticated(String username) {
        SysUser user = user();
        user.setUsername(username);
        return UsernamePasswordAuthenticationToken.authenticated(new LoginUser(user, ADMIN, "default"), null, ADMIN);
    }

    private static Authentication oidc(boolean assured) {
        OidcIdToken token = OidcIdToken.withTokenValue("t").subject("s").issuer("https://idp.invalid/t").issuedAt(NOW)
                .expiresAt(NOW.plusSeconds(300)).build();
        return new OAuth2AuthenticationToken(new OidcLoginUser(user(), new DefaultOidcUser(ADMIN, token), ADMIN, assured), ADMIN, "oidc");
    }

    private static SysUser user() {
        SysUser user = new SysUser();
        user.setId(1L);
        user.setUsername("admin-a");
        user.setRole("管理者");
        user.setTenantId("default");
        return user;
    }
}
