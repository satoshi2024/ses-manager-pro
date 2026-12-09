package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.AuditLog;
import com.ses.entity.BreakGlassIncident;
import com.ses.entity.SysUser;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.BreakGlassIncidentMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ENT-BREAKGLASS-UI B2: 緊急の口座の登録し直し（申請1名・別の管理者1名の承認・承認の後にだけ1回の設定コード）。正しい流れと、拒む流れ
 * （承認の前は出さない・起票者と承認者は別・期限・重ねた申請・対象の誤り・冷却・方式）を確かめる。
 */
class BreakGlassAccountResetServiceTest {

    private static final long EMERGENCY = 1L;
    private static final long OPS_A = 11L;
    private static final long OPS_B = 12L;
    private static final long SALES = 30L;
    private static final long INCIDENT = 50L;

    private final BreakGlassIncidentMapper incidentMapper = mock(BreakGlassIncidentMapper.class);
    private final SysUserMapper userMapper = mock(SysUserMapper.class);
    private final AuditLogMapper auditMapper = mock(AuditLogMapper.class);
    private final UserActivationService activationService = mock(UserActivationService.class);
    private final LocalAccountPolicy accountPolicy = mock(LocalAccountPolicy.class);
    private final MfaService mfaService = mock(MfaService.class);
    private final SensitiveActorPolicy actorPolicy = mock(SensitiveActorPolicy.class);
    private final OidcSecurityProperties properties = new OidcSecurityProperties();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-08T03:00:00Z"), ZoneId.of("Asia/Tokyo"));
    private final Map<Long, SysUser> users = new HashMap<>();
    private final Map<Long, BreakGlassIncident> incidents = new HashMap<>();
    private BreakGlassAccountResetService service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        properties.setTenantId("default");
        properties.setBreakGlassUsernames(Set.of("bg-01"));
        users.put(EMERGENCY, user(EMERGENCY, "bg-01", "管理者"));
        users.put(OPS_A, user(OPS_A, "ops-a", "管理者"));
        users.put(OPS_B, user(OPS_B, "ops-b", "管理者"));
        users.put(SALES, user(SALES, "sales", "営業"));
        when(userMapper.selectByIdAndTenant(anyLong(), eq("default"))).thenAnswer(invocation -> users.get(invocation.<Long>getArgument(0)));
        when(userMapper.selectByIdForUpdate(anyLong())).thenAnswer(invocation -> users.get(invocation.<Long>getArgument(0)));
        when(userMapper.selectByUsernameAndTenant(anyString(), eq("default"))).thenAnswer(invocation -> users.values().stream()
                .filter(row -> row.getUsername().equals(invocation.getArgument(0))).findFirst().orElse(null));
        when(accountPolicy.isBreakGlassResetOpen()).thenReturn(true);
        when(accountPolicy.isBreakGlassResettable(any())).thenAnswer(invocation -> {
            SysUser row = invocation.getArgument(0);
            return row != null && "bg-01".equals(row.getUsername()) && "管理者".equals(row.getRole())
                    && Integer.valueOf(1).equals(row.getStatus());
        });
        when(auditMapper.insert(any(AuditLog.class))).thenReturn(1);
        when(incidentMapper.insert(any(BreakGlassIncident.class))).thenAnswer(invocation -> {
            BreakGlassIncident row = invocation.getArgument(0);
            row.setId(INCIDENT);
            incidents.put(INCIDENT, row);
            return 1;
        });
        when(incidentMapper.updateById(any(BreakGlassIncident.class))).thenReturn(1);
        when(incidentMapper.selectByIdForUpdate(eq("default"), anyLong()))
                .thenAnswer(invocation -> incidents.get(invocation.<Long>getArgument(1)));
        when(incidentMapper.selectByIdAndTenant(eq("default"), anyLong()))
                .thenAnswer(invocation -> incidents.get(invocation.<Long>getArgument(1)));
        when(activationService.issueBreakGlassReset(anyLong(), anyString(), anyLong())).thenAnswer(invocation ->
                new UserActivationService.Issued("CODE-0001", UserActivationPurpose.BREAK_GLASS_RESET, now().plusHours(24)));
        service = new BreakGlassAccountResetService(incidentMapper, userMapper, auditMapper, activationService, accountPolicy,
                mfaService, actorPolicy, properties, clock);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 申請は承認待ちのloginを許さない行を作り設定コードは出さない() {
        BreakGlassIncident created = service.request(OPS_A, EMERGENCY, " 端末の紛失 ", " CHG-1 ");

        assertThat(created.getStatus()).isEqualTo("PENDING");
        assertThat(BreakGlassIncidentKind.of(created.getIncidentKey())).isEqualTo(BreakGlassIncidentKind.ACCOUNT_RESET);
        assertThat(BreakGlassIncidentKind.accountResetTarget(created.getIncidentKey())).isEqualTo(EMERGENCY);
        assertThat(created.getIncidentKey()).hasSizeLessThanOrEqualTo(64);
        assertThat(created.getIdpOutageConfirmed()).as("login を許す行の条件を満たさない").isZero();
        assertThat(created.getAllowedActions()).isEmpty();
        assertThat(created.getReason()).isEqualTo("端末の紛失");
        assertThat(created.getCorrelationId()).isEqualTo("CHG-1");
        assertThat(created.getRequestedBy()).isEqualTo(OPS_A);
        assertThat(created.getEnabledUntil()).isEqualTo(now().plus(Duration.ofHours(24)));
        verify(actorPolicy).requireSettled(OPS_A);
        verify(activationService, never()).issueBreakGlassReset(anyLong(), anyString(), anyLong());
        ArgumentCaptor<AuditLog> audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditMapper).insert(audit.capture());
        assertThat(audit.getValue().getApplicationCode()).isEqualTo(BreakGlassAccountResetService.REQUESTED_AUDIT);
        assertThat(audit.getValue().getReferenceId()).isEqualTo(EMERGENCY);
        assertThat(audit.getValue().getMethod()).isEqualTo("SECURITY");
        InOrder order = inOrder(userMapper, incidentMapper);
        order.verify(userMapper).selectByIdForUpdate(EMERGENCY);
        order.verify(incidentMapper).selectOpenAccountResetForUpdate(eq("default"), eq("ACCOUNT_RESET:1:"), any());
        order.verify(incidentMapper).insert(any(BreakGlassIncident.class));
    }

    @Test
    void 申請の入力と対象の誤りは拒み行を作らない() {
        assertRejected(() -> service.request(OPS_A, null, "理由", "CHG"), 400, "error.breakGlassReset.invalidRequest");
        assertRejected(() -> service.request(OPS_A, EMERGENCY, " ", "CHG"), 400, "error.breakGlassReset.invalidRequest");
        assertRejected(() -> service.request(OPS_A, EMERGENCY, "x".repeat(201), "CHG"), 400, "error.breakGlassReset.invalidRequest");
        assertRejected(() -> service.request(OPS_A, EMERGENCY, "理由", ""), 400, "error.breakGlassReset.invalidRequest");
        assertRejected(() -> service.request(OPS_A, EMERGENCY, "理由", "c".repeat(101)), 400, "error.breakGlassReset.invalidRequest");
        assertRejected(() -> service.request(OPS_A, 999L, "理由", "CHG"), 404, "error.user.notFound");
        assertRejected(() -> service.request(OPS_A, OPS_B, "理由", "CHG"), 409, "error.breakGlassReset.notTarget");
        SysUser otherTenant = user(40L, "bg-01", "管理者");
        otherTenant.setTenantId("other");
        users.put(40L, otherTenant);
        assertRejected(() -> service.request(OPS_A, 40L, "理由", "CHG"), 404, "error.user.notFound");
        users.get(EMERGENCY).setStatus(0);
        assertRejected(() -> service.request(OPS_A, EMERGENCY, "理由", "CHG"), 409, "error.breakGlassReset.notTarget");
        users.get(EMERGENCY).setStatus(1);
        assertRejected(() -> service.request(SALES, EMERGENCY, "理由", "CHG"), 403, "error.accessDenied");
        assertRejected(() -> service.request(EMERGENCY, EMERGENCY, "理由", "CHG"), 403, "error.breakGlassReset.selfNotAllowed");
        verify(incidentMapper, never()).insert(any(BreakGlassIncident.class));
        verify(auditMapper, never()).insert(any(AuditLog.class));
    }

    @Test
    void 承認待ちの申請がある口座には重ねて申請できない() {
        when(incidentMapper.selectOpenAccountResetForUpdate(eq("default"), eq("ACCOUNT_RESET:1:"), any()))
                .thenReturn(pendingRow(OPS_B));

        assertRejected(() -> service.request(OPS_A, EMERGENCY, "理由", "CHG"), 409, "error.breakGlassReset.pending");
        verify(incidentMapper, never()).insert(any(BreakGlassIncident.class));
    }

    @Test
    void 冷却の間の管理者は申請も承認もできず設定コードを出さない() {
        doThrow(BusinessException.of(403, "error.sensitiveActor.cooling")).when(actorPolicy).requireSettled(OPS_A);
        assertRejected(() -> service.request(OPS_A, EMERGENCY, "理由", "CHG"), 403, "error.sensitiveActor.cooling");

        incidents.put(INCIDENT, pendingRow(OPS_A));
        doThrow(BusinessException.of(403, "error.sensitiveActor.cooling")).when(actorPolicy).requireSettled(eq(OPS_B), eq(OPS_A));
        assertRejected(() -> service.approve(OPS_B, "ops-b", INCIDENT, EMERGENCY), 403, "error.sensitiveActor.cooling");
        verify(activationService, never()).issueBreakGlassReset(anyLong(), anyString(), anyLong());
        verify(incidentMapper, never()).updateById(any(BreakGlassIncident.class));
    }

    @Test
    void 別の管理者の承認で設定コードを1つ発行し申請を閉じる() {
        incidents.put(INCIDENT, pendingRow(OPS_A));

        UserActivationService.Issued issued = service.approve(OPS_B, "ops-b", INCIDENT, EMERGENCY);

        assertThat(issued.code()).isEqualTo("CODE-0001");
        assertThat(issued.purpose()).isEqualTo(UserActivationPurpose.BREAK_GLASS_RESET);
        BreakGlassIncident row = incidents.get(INCIDENT);
        assertThat(row.getStatus()).isEqualTo("CLOSED");
        assertThat(row.getApprovedBy1()).isEqualTo(OPS_B);
        assertThat(row.getApprovedAt1()).isEqualTo(now());
        assertThat(row.getClosedBy()).isEqualTo(OPS_B);
        assertThat(row.getIdpOutageConfirmed()).as("承認しても login を許す行にしない").isZero();
        verify(actorPolicy).requireSettled(OPS_B, OPS_A);
        ArgumentCaptor<AuditLog> audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditMapper).insert(audit.capture());
        assertThat(audit.getValue().getApplicationCode()).isEqualTo(BreakGlassAccountResetService.APPROVED_AUDIT);
        // lock の順は「対象の利用者行 → 申請の行 → 設定コードの行」
        InOrder order = inOrder(userMapper, incidentMapper, activationService);
        order.verify(userMapper).selectByIdForUpdate(EMERGENCY);
        order.verify(incidentMapper).selectByIdForUpdate("default", INCIDENT);
        order.verify(activationService).issueBreakGlassReset(OPS_B, "ops-b", EMERGENCY);
        order.verify(incidentMapper).updateById(row);

        assertRejected(() -> service.approve(OPS_A, "ops-a", INCIDENT, EMERGENCY), 409, "error.breakGlassReset.notApprovable");
        verify(activationService).issueBreakGlassReset(anyLong(), anyString(), anyLong());
    }

    @Test
    void 起票者自身と承認済みと取下げ済みと期限切れと別の対象と他の種類の行は承認できず設定コードを出さない() {
        incidents.put(INCIDENT, pendingRow(OPS_A));
        assertRejected(() -> service.approve(OPS_A, "ops-a", INCIDENT, EMERGENCY), 409, "error.breakGlass.distinctApproverRequired");

        BreakGlassIncident approved = pendingRow(OPS_A);
        approved.setApprovedBy1(OPS_B);
        incidents.put(INCIDENT, approved);
        assertRejected(() -> service.approve(OPS_B, "ops-b", INCIDENT, EMERGENCY), 409, "error.breakGlass.distinctApproverRequired");

        BreakGlassIncident cancelled = pendingRow(OPS_A);
        cancelled.setStatus("CLOSED");
        incidents.put(INCIDENT, cancelled);
        assertRejected(() -> service.approve(OPS_B, "ops-b", INCIDENT, EMERGENCY), 409, "error.breakGlassReset.notApprovable");

        BreakGlassIncident expired = pendingRow(OPS_A);
        expired.setEnabledUntil(now());
        incidents.put(INCIDENT, expired);
        assertRejected(() -> service.approve(OPS_B, "ops-b", INCIDENT, EMERGENCY), 409, "error.breakGlassReset.notApprovable");

        incidents.put(INCIDENT, pendingRow(OPS_A));
        assertRejected(() -> service.approve(OPS_B, "ops-b", INCIDENT, OPS_A), 409, "error.breakGlassReset.notApprovable");
        assertRejected(() -> service.approve(OPS_B, "ops-b", INCIDENT, null), 409, "error.breakGlassReset.notApprovable");

        BreakGlassIncident normal = pendingRow(OPS_A);
        normal.setIncidentKey("6f1c2b0e-0000-4000-8000-000000000001");
        incidents.put(INCIDENT, normal);
        assertRejected(() -> service.approve(OPS_B, "ops-b", INCIDENT, EMERGENCY), 409, "error.breakGlassReset.notApprovable");
        assertRejected(() -> service.pending(INCIDENT), 409, "error.breakGlassReset.notApprovable");
        assertRejected(() -> service.pending(404L), 409, "error.breakGlassReset.notApprovable");

        incidents.put(INCIDENT, pendingRow(OPS_A));
        assertRejected(() -> service.approve(SALES, "sales", INCIDENT, EMERGENCY), 403, "error.accessDenied");
        verify(activationService, never()).issueBreakGlassReset(anyLong(), anyString(), anyLong());
        verify(incidentMapper, never()).updateById(any(BreakGlassIncident.class));
    }

    @Test
    void 対象が緊急の口座でなくなっていれば発行で拒み申請を閉じない() {
        incidents.put(INCIDENT, pendingRow(OPS_A));
        when(activationService.issueBreakGlassReset(OPS_B, "ops-b", EMERGENCY))
                .thenThrow(BusinessException.of(409, "error.breakGlassReset.notTarget"));

        assertRejected(() -> service.approve(OPS_B, "ops-b", INCIDENT, EMERGENCY), 409, "error.breakGlassReset.notTarget");
        assertThat(incidents.get(INCIDENT).getStatus()).isEqualTo("PENDING");
        verify(incidentMapper, never()).updateById(any(BreakGlassIncident.class));
    }

    @Test
    void 申請した管理者が無効化やロールの変更や削除で有効な管理者でなくなれば承認で拒み申請を閉じない() {
        // 無効化
        incidents.put(INCIDENT, pendingRow(OPS_A));
        users.get(OPS_A).setStatus(0);
        assertRejected(() -> service.approve(OPS_B, "ops-b", INCIDENT, EMERGENCY), 409, "error.breakGlassReset.requesterInactive");
        assertThat(incidents.get(INCIDENT).getStatus()).isEqualTo("PENDING");

        // ロールの変更
        users.get(OPS_A).setStatus(1);
        users.get(OPS_A).setRole("営業");
        assertRejected(() -> service.approve(OPS_B, "ops-b", INCIDENT, EMERGENCY), 409, "error.breakGlassReset.requesterInactive");

        // 削除（tenant の中に行が無い）
        users.remove(OPS_A);
        assertRejected(() -> service.approve(OPS_B, "ops-b", INCIDENT, EMERGENCY), 409, "error.breakGlassReset.requesterInactive");

        verify(activationService, never()).issueBreakGlassReset(anyLong(), anyString(), anyLong());
        verify(incidentMapper, never()).updateById(any(BreakGlassIncident.class));
        verify(auditMapper, never()).insert(any(AuditLog.class));

        // 申請した管理者が有効な管理者に戻れば、同じ申請を承認できる（拒否は申請者の状態だけによる）
        users.put(OPS_A, user(OPS_A, "ops-a", "管理者"));
        assertThat(service.approve(OPS_B, "ops-b", INCIDENT, EMERGENCY).code()).isEqualTo("CODE-0001");
    }

    @Test
    void 緊急の口座のログインの入口を閉じた構成では申請も承認も受け付けない() {
        when(accountPolicy.isBreakGlassResetOpen()).thenReturn(false);
        incidents.put(INCIDENT, pendingRow(OPS_A));

        assertRejected(() -> service.request(OPS_A, EMERGENCY, "理由", "CHG"), 409, "error.breakGlassReset.unavailable");
        assertRejected(() -> service.approve(OPS_B, "ops-b", INCIDENT, EMERGENCY), 409, "error.breakGlassReset.unavailable");
        BreakGlassAccountResetService.Targets targets = service.targets(OPS_A);
        assertThat(targets.available()).isFalse();
        verify(activationService, never()).issueBreakGlassReset(anyLong(), anyString(), anyLong());
    }

    @Test
    void 申請の前に読む対象と理由と対象の一覧は管理者だけ() {
        incidents.put(INCIDENT, pendingRow(OPS_A));
        BreakGlassAccountResetService.Pending pending = service.pending(INCIDENT);
        assertThat(pending.targetUserId()).isEqualTo(EMERGENCY);
        assertThat(pending.reason()).isEqualTo("端末の紛失");

        when(mfaService.isConfigured(EMERGENCY)).thenReturn(true);
        BreakGlassAccountResetService.Targets targets = service.targets(OPS_A);
        assertThat(targets.available()).isTrue();
        assertThat(targets.accounts()).extracting(BreakGlassAccountResetService.Target::userId).containsExactly(EMERGENCY);
        assertThat(targets.accounts().get(0).enrolled()).isTrue();
        assertRejected(() -> service.targets(SALES), 403, "error.accessDenied");
    }

    @Test
    void 要求のtenantが設定のtenantと違えば何もしない() {
        AccountingTenantContextHolder.setTenantId("other");

        assertRejected(() -> service.request(OPS_A, EMERGENCY, "理由", "CHG"), 403, "error.tenant.contextMismatch");
        verify(incidentMapper, never()).insert(any(BreakGlassIncident.class));
    }

    // ---------------------------------------------------------------- helper

    private BreakGlassIncident pendingRow(long requestedBy) {
        BreakGlassIncident row = new BreakGlassIncident();
        row.setId(INCIDENT);
        row.setTenantId("default");
        row.setIncidentKey(BreakGlassIncidentKind.accountResetKey(EMERGENCY));
        row.setStatus("PENDING");
        row.setReason("端末の紛失");
        row.setIdpOutageConfirmed(0);
        row.setCorrelationId("CHG-1");
        row.setAllowedActions("");
        row.setRequestedBy(requestedBy);
        row.setEnabledUntil(now().plusHours(23));
        return row;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private static SysUser user(long id, String username, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setRole(role);
        user.setStatus(1);
        user.setTenantId("default");
        return user;
    }

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, int code, String key) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class, error -> {
            assertThat(error.getCode()).as(key).isEqualTo(code);
            assertThat(error.getMessageKey()).isEqualTo(key);
        });
    }
}
