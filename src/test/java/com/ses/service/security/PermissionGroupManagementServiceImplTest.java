package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.AuditLog;
import com.ses.entity.PermissionGroup;
import com.ses.entity.SysUser;
import com.ses.entity.UserPermissionGroup;
import com.ses.mapper.AuditLogMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.service.security.impl.PermissionGroupManagementServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PermissionGroupManagementServiceImplTest {

    @Mock private PermissionGroupMapper permissionGroupMapper;
    @Mock private UserPermissionGroupMapper userPermissionGroupMapper;
    @Mock private SysUserMapper sysUserMapper;
    @Mock private AuditLogMapper auditLogMapper;
    @Mock private PersistentSessionService persistentSessionService;
    @Mock private com.ses.mapper.PermissionGroupActionMapper permissionGroupActionMapper;
    @Mock private com.ses.service.NotificationService notificationService;
    @Mock private com.ses.service.security.epoch.AuthorizationEpochFence authorizationEpochFence;

    /** 本文は見る人の言語で出す（題名は通知の作り方に合わせ、bundle から引く。ENT-UI-C P3-11）。 */
    private static final String PRIVACY_ADMIN_MESSAGE = "[\"notification.msg.PRIVACY_ADMIN_CHANGED\"]";

    private PermissionGroupManagementServiceImpl service;
    private Authentication authentication;

    @BeforeEach
    void setUp() {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setTenantId("tenant-a");
        properties.setBreakGlassUsernames(new java.util.LinkedHashSet<>(List.of("admin", "bg-second")));
        service = new PermissionGroupManagementServiceImpl(permissionGroupMapper,
                userPermissionGroupMapper, sysUserMapper, auditLogMapper,
                persistentSessionService, properties, permissionGroupActionMapper, notificationService,
                authorizationEpochFence);
        authentication = authenticate(1L, "admin", "管理者");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private static String title(String change) {
        return com.ses.common.util.MessageUtils.getMessage("notification.msg.PRIVACY_ADMIN_" + change + "_TITLE");
    }


    /** 自分自身（id=1）を対象に、現在role-admin・変更先role-sales（どちらもid=10として照合を通す）で判定まで進める配線。 */
    private void wireSelfChange() {
        SysUser self = new SysUser();
        self.setId(1L);
        self.setTenantId("tenant-a");
        self.setRole("管理者");
        PermissionGroup requested = new PermissionGroup();
        requested.setId(10L);
        requested.setTenantId("tenant-a");
        requested.setGroupKey("role-sales");
        requested.setEnabled(1);
        PermissionGroup current = new PermissionGroup();
        current.setId(10L);
        current.setTenantId("tenant-a");
        current.setGroupKey("role-admin");
        current.setEnabled(1);
        UserPermissionGroup assignment = new UserPermissionGroup();
        assignment.setUserId(1L);
        assignment.setGroupId(10L);
        when(sysUserMapper.selectByIdForUpdate(1L)).thenReturn(self);
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(requested), List.of(current));
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(assignment));
    }

    @Test
    void 自分自身のgroup変更は書込み前に拒否する() {
        wireSelfChange();
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.replaceAssignments(1L, Set.of(10L), authentication));

        assertEquals(403, error.getCode());
        verify(userPermissionGroupMapper, never()).deleteAllForUser(any(), any());
    }

    @Test
    void group変更は対象lock_監査_session失効を同じ実行境界で行う() {
        SysUser target = new SysUser();
        target.setId(7L);
        target.setTenantId("tenant-a");
        target.setRole("営業");
        PermissionGroup group = new PermissionGroup();
        group.setId(10L);
        group.setTenantId("tenant-a");
        group.setEnabled(1);
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target);
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(group));
        when(userPermissionGroupMapper.insert(any(UserPermissionGroup.class))).thenReturn(1);
        when(auditLogMapper.insert(any(AuditLog.class))).thenReturn(1);

        service.replaceAssignments(7L, Set.of(10L), authentication);

        verify(userPermissionGroupMapper).deleteAllForUser("tenant-a", 7L);
        verify(persistentSessionService).revokeAllForUser(7L, "PERMISSION_CHANGED");
        ArgumentCaptor<AuditLog> audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogMapper).insert(audit.capture());
        assertEquals("PERMISSION_GROUP_CHANGED", audit.getValue().getApplicationCode());
        assertEquals("/api/permission-groups/users/7", audit.getValue().getUri());
    }

    /**
     * ENT-UI-A 3: 割当の画面は編集の元の割当を送り、lock の後の割当と違えば 409 で何も書かない（他の管理者が先に変えた割当を、
     * 見ていないまま上書きしない）。同じなら従来どおり置き換える。
     */
    @Test
    void 編集の元の割当と違えば409で何も書かず同じなら置き換える() {
        SysUser target = new SysUser();
        target.setId(7L);
        target.setTenantId("tenant-a");
        target.setRole("営業");
        PermissionGroup group = new PermissionGroup();
        group.setId(10L);
        group.setTenantId("tenant-a");
        group.setGroupKey("role-sales");
        group.setEnabled(1);
        UserPermissionGroup current = new UserPermissionGroup();
        current.setUserId(7L);
        current.setGroupId(20L);
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target);
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(group));
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(current));

        BusinessException stale = assertThrows(BusinessException.class,
                () -> service.replaceAssignments(7L, Set.of(10L), Set.of(10L), authentication));

        assertEquals(409, stale.getCode());
        assertEquals("error.permission.stale", stale.getMessageKey());
        verify(userPermissionGroupMapper, never()).deleteAllForUser(any(), any());
        verify(persistentSessionService, never()).revokeAllForUser(any(), any());

        when(userPermissionGroupMapper.insert(any(UserPermissionGroup.class))).thenReturn(1);
        when(auditLogMapper.insert(any(AuditLog.class))).thenReturn(1);
        service.replaceAssignments(7L, Set.of(10L), Set.of(20L), authentication);
        verify(userPermissionGroupMapper).deleteAllForUser("tenant-a", 7L);
    }

    /** ENT-UI-A 3: 自分の割当は、編集の元の割当を送っても変えられない。 */
    @Test
    void 自分自身のgroup変更は編集の元の割当を送っても拒否する() {
        wireSelfChange();
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.replaceAssignments(1L, Set.of(10L), Set.of(10L), authentication));
        assertEquals("error.permission.selfChange", error.getMessageKey());
        verify(userPermissionGroupMapper, never()).deleteAllForUser(any(), any());
    }

    /** ENT-UI-A 3: 人数は本番の開放の条件と同じ部品に数えさせ、部品の無い環境では数えない。 */
    @Test
    void 個人情報の管理者の人数は部品の結果をそのまま返し部品が無ければ数えない() {
        assertEquals(new com.ses.dto.user.PrivacyAdministratorCountDto(false, false, 0, 0, false, null),
                service.privacyAdministratorCount());

        com.ses.config.AdministratorConditionCheck.Condition condition =
                com.ses.config.AdministratorConditionCheck.Condition.PRIVACY_ADMINISTRATORS;
        com.ses.privacy.production.PrivacyAdministratorCounter counter =
                org.mockito.Mockito.mock(com.ses.privacy.production.PrivacyAdministratorCounter.class);
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<com.ses.privacy.production.PrivacyAdministratorCounter> provider =
                org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(counter);
        service.setPrivacyAdministratorCounterProvider(provider);

        when(counter.currentPrivacyAdministrators())
                .thenReturn(com.ses.config.AdministratorConditionCheck.evaluated(condition, 0, 1, false));
        assertEquals(new com.ses.dto.user.PrivacyAdministratorCountDto(true, true, 0, 1, false, null),
                service.privacyAdministratorCount());
        when(counter.currentPrivacyAdministrators())
                .thenReturn(com.ses.config.AdministratorConditionCheck.evaluated(condition, 1, 1, true));
        assertEquals(new com.ses.dto.user.PrivacyAdministratorCountDto(true, true, 1, 1, true, null),
                service.privacyAdministratorCount());
        when(counter.currentPrivacyAdministrators())
                .thenReturn(com.ses.config.AdministratorConditionCheck.unverifiable(condition, 1));
        assertEquals(new com.ses.dto.user.PrivacyAdministratorCountDto(true, false, 0, 1, false, null),
                service.privacyAdministratorCount());
    }

    /** ENT-UI-B P3-1: シングルサインオンの接続が未登録で数えられない時は、0 名ではなく理由を返す。 */
    @Test
    void 人数を数えられない時は理由を返す() {
        com.ses.privacy.production.PrivacyAdministratorCounter counter = () ->
                com.ses.config.AdministratorConditionCheck.notEvaluated(
                        com.ses.config.AdministratorConditionCheck.Condition.PRIVACY_ADMINISTRATORS, 1);
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<com.ses.privacy.production.PrivacyAdministratorCounter> provider =
                org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(counter);
        service.setPrivacyAdministratorCounterProvider(provider);

        com.fasterxml.jackson.databind.JsonNode json =
                new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(service.privacyAdministratorCount());

        assertEquals("IDP_UNREGISTERED", json.path("reason").asText());
        assertEquals(false, json.path("satisfied").asBoolean());
    }

    /**
     * RB-ADMIN-GUARD review P3-1: 管理者の継続性guardのlock（全管理者と対象の行）は対象の行のlockより前に取り、
     * 変更後の判定は割当の書込みの後・session失効と監査の前に行う。拒否なら失効と監査を行わない。
     */
    @Test
    void 管理者の継続性guardのlockは対象の行より前に取り判定は割当の後で失効と監査の前に行う() {
        AdministratorContinuityGuard guard = org.mockito.Mockito.mock(AdministratorContinuityGuard.class);
        AdministratorContinuityGuard.Snapshot snapshot = new AdministratorContinuityGuard.Snapshot(
                "PERMISSION_GROUP_REPLACE", List.of(7L), List.of(), true);
        when(guard.lockAndCapture("PERMISSION_GROUP_REPLACE", List.of(7L))).thenReturn(snapshot);
        org.mockito.Mockito.doThrow(BusinessException.of(400, "error.user.adminContinuity.privacyAdministrators", 0, 1))
                .when(guard).verify(snapshot);
        service.setAdministratorContinuityGuard(guard);
        SysUser target = new SysUser();
        target.setId(7L);
        target.setTenantId("tenant-a");
        target.setRole("管理者");
        PermissionGroup group = new PermissionGroup();
        group.setId(10L);
        group.setTenantId("tenant-a");
        group.setEnabled(1);
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target);
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(group));
        when(userPermissionGroupMapper.insert(any(UserPermissionGroup.class))).thenReturn(1);

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.replaceAssignments(7L, Set.of(10L), authentication));

        assertEquals("error.user.adminContinuity.privacyAdministrators", error.getMessageKey());
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(guard, sysUserMapper, userPermissionGroupMapper);
        order.verify(guard).lockAndCapture("PERMISSION_GROUP_REPLACE", List.of(7L));
        order.verify(sysUserMapper).selectByIdForUpdate(7L);
        order.verify(userPermissionGroupMapper).deleteAllForUser("tenant-a", 7L);
        order.verify(userPermissionGroupMapper).insert(any(UserPermissionGroup.class));
        order.verify(guard).verify(snapshot);
        verify(persistentSessionService, never()).revokeAllForUser(any(), any());
        verify(auditLogMapper, never()).insert(any(AuditLog.class));
    }

    // ---------------------------------------------------------------- NF07 W-5（§6.7）

    @Test
    void privacy_adminを管理者role以外へ割り当てると書込み前に400で拒否する() {
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target(7L, "営業"));
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(group(6L, "privacy-admin")));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.replaceAssignments(7L, Set.of(6L), authentication));

        assertEquals(400, error.getCode());
        verify(userPermissionGroupMapper, never()).deleteAllForUser(any(), any());
        verify(auditLogMapper, never()).insert(any(AuditLog.class));
        verify(notificationService, never()).publishToUser(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void privacy_adminとprivacyを拒否するgroupの同時割当は409で拒否する() {
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target(7L, "管理者"));
        when(permissionGroupMapper.selectList(any()))
                .thenReturn(List.of(group(6L, "privacy-admin"), group(1L, "ops-copy")));
        when(permissionGroupActionMapper.selectCount(any())).thenReturn(1L);

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.replaceAssignments(7L, Set.of(6L, 1L), authentication));

        assertEquals(409, error.getCode());
        verify(userPermissionGroupMapper, never()).deleteAllForUser(any(), any());
    }

    @Test
    void privacy_adminの割当はgroup_key付きのrequired監査を書き既存のprivacy_adminへ通知する() {
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target(7L, "管理者"));
        when(permissionGroupMapper.selectList(any()))
                .thenReturn(List.of(group(6L, "privacy-admin")), List.of(group(1L, "role-admin")));
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(assignment(7L, 1L)));
        when(userPermissionGroupMapper.selectActiveUserIdsByGroupKey("tenant-a", "privacy-admin"))
                .thenReturn(List.of(3L, 4L));
        when(userPermissionGroupMapper.insert(any(UserPermissionGroup.class))).thenReturn(1);
        when(auditLogMapper.insert(any(AuditLog.class))).thenReturn(1);

        service.replaceAssignments(7L, Set.of(6L), authentication);

        // 既存の privacy-admin は書込み前に確定する（割り当てられた本人を「既存」に含めない）
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(userPermissionGroupMapper);
        order.verify(userPermissionGroupMapper).selectActiveUserIdsByGroupKey("tenant-a", "privacy-admin");
        order.verify(userPermissionGroupMapper).deleteAllForUser("tenant-a", 7L);
        verify(persistentSessionService).revokeAllForUser(7L, "PERMISSION_CHANGED");
        ArgumentCaptor<AuditLog> audits = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogMapper, org.mockito.Mockito.times(2)).insert(audits.capture());
        assertEquals("PERMISSION_GROUP_CHANGED", audits.getAllValues().get(0).getApplicationCode());
        AuditLog privacyAudit = audits.getAllValues().get(1);
        assertEquals("PRIVACY_ADMIN_GROUP_CHANGED", privacyAudit.getApplicationCode());
        assertEquals("SYS_USER", privacyAudit.getReferenceType());
        assertEquals(7L, privacyAudit.getReferenceId());
        assertEquals("groups=role-admin", privacyAudit.getBeforeState());
        assertEquals("groups=privacy-admin", privacyAudit.getAfterState());
        for (Long recipient : List.of(3L, 4L)) {
            verify(notificationService).publishToUser(eq(recipient), eq("PRIVACY_ADMIN_CHANGED"),
                    eq(title("GRANTED")), eq(PRIVACY_ADMIN_MESSAGE), eq("/audit-log?uri=/api/permission-groups/users/7"), any(), eq("audit-log"));
        }
    }

    @Test
    void role変更による既定groupへの再割当でprivacy_adminが外れる場合も監査と通知を行う() {
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target(7L, "営業"));
        when(permissionGroupMapper.selectOne(any())).thenReturn(group(2L, "role-sales"));
        when(permissionGroupMapper.selectList(any()))
                .thenReturn(List.of(group(2L, "role-sales")), List.of(group(6L, "privacy-admin")));
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(assignment(7L, 6L)));
        when(userPermissionGroupMapper.selectActiveUserIdsByGroupKey("tenant-a", "privacy-admin"))
                .thenReturn(List.of(3L, 7L));
        when(userPermissionGroupMapper.insert(any(UserPermissionGroup.class))).thenReturn(1);
        when(auditLogMapper.insert(any(AuditLog.class))).thenReturn(1);

        service.replaceAssignments(7L, Set.of(), authentication);

        ArgumentCaptor<AuditLog> audits = ArgumentCaptor.forClass(AuditLog.class);
        verify(auditLogMapper, org.mockito.Mockito.times(2)).insert(audits.capture());
        assertEquals("groups=privacy-admin", audits.getAllValues().get(1).getBeforeState());
        assertEquals("groups=role-sales", audits.getAllValues().get(1).getAfterState());
        verify(notificationService).publishToUser(eq(3L), eq("PRIVACY_ADMIN_CHANGED"),
                eq(title("REVOKED")), eq(PRIVACY_ADMIN_MESSAGE), eq("/audit-log?uri=/api/permission-groups/users/7"), any(), eq("audit-log"));
    }

    @Test
    void privacy_adminの監査を書けなければ割当ごと失敗し通知しない() {
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target(7L, "管理者"));
        when(permissionGroupMapper.selectList(any()))
                .thenReturn(List.of(group(6L, "privacy-admin")), List.of(group(1L, "role-admin")));
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(assignment(7L, 1L)));
        when(userPermissionGroupMapper.selectActiveUserIdsByGroupKey("tenant-a", "privacy-admin"))
                .thenReturn(List.of(3L));
        when(userPermissionGroupMapper.insert(any(UserPermissionGroup.class))).thenReturn(1);
        when(auditLogMapper.insert(any(AuditLog.class))).thenReturn(1, 0);

        assertThrows(BusinessException.class, () -> service.replaceAssignments(7L, Set.of(6L), authentication));

        verify(notificationService, never()).publishToUser(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void privacy_adminの所属が変わらない割当では追加の監査と通知をしない() {
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target(7L, "管理者"));
        when(permissionGroupMapper.selectList(any()))
                .thenReturn(List.of(group(6L, "privacy-admin")), List.of(group(6L, "privacy-admin")));
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(assignment(7L, 6L)));
        when(userPermissionGroupMapper.insert(any(UserPermissionGroup.class))).thenReturn(1);
        when(auditLogMapper.insert(any(AuditLog.class))).thenReturn(1);

        service.replaceAssignments(7L, Set.of(6L), authentication);

        verify(auditLogMapper).insert(any(AuditLog.class));
        verify(userPermissionGroupMapper, never()).selectActiveUserIdsByGroupKey(any(), any());
        verify(notificationService, never()).publishToUser(any(), any(), any(), any(), any(), any(), any());
    }

    // ---------------------------------------------------------------- W3-14b（review P3-11 / P3-4）

    @Test
    void break_glass口座へのprivacy_adminの割当は書込み前に400で拒否する() {
        SysUser target = target(8L, "管理者");
        target.setUsername(" bg-second ");
        when(sysUserMapper.selectByIdForUpdate(8L)).thenReturn(target);
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(group(6L, "privacy-admin")));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.replaceAssignments(8L, Set.of(6L), authentication));

        assertEquals(400, error.getCode());
        assertEquals("error.permission.breakGlassPrivacyAdmin", error.getMessageKey());
        verify(userPermissionGroupMapper, never()).deleteAllForUser(any(), any());
        verify(auditLogMapper, never()).insert(any(AuditLog.class));
        verify(notificationService, never()).publishToUser(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void break_glass口座の大文字小文字の表記揺れもprivacy_adminの割当を400で拒否する() {
        SysUser target = target(9L, "管理者");
        target.setUsername("BG-Second");
        when(sysUserMapper.selectByIdForUpdate(9L)).thenReturn(target);
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(group(6L, "privacy-admin")));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.replaceAssignments(9L, Set.of(6L), authentication));

        assertEquals(400, error.getCode());
        assertEquals("error.permission.breakGlassPrivacyAdmin", error.getMessageKey());
        verify(userPermissionGroupMapper, never()).deleteAllForUser(any(), any());
    }

    @Test
    void 既存のprivacy_adminがいない最初の割当は対象者以外の有効な管理者全員へ通知する() {
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target(7L, "管理者"));
        when(permissionGroupMapper.selectList(any()))
                .thenReturn(List.of(group(6L, "privacy-admin")), List.of(group(1L, "role-admin")));
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(assignment(7L, 1L)));
        when(userPermissionGroupMapper.selectActiveUserIdsByGroupKey("tenant-a", "privacy-admin"))
                .thenReturn(List.of());
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "tenant-a"))
                .thenReturn(List.of(target(1L, "管理者"), target(5L, "管理者"), target(7L, "管理者")));
        when(userPermissionGroupMapper.insert(any(UserPermissionGroup.class))).thenReturn(1);
        when(auditLogMapper.insert(any(AuditLog.class))).thenReturn(1);

        service.replaceAssignments(7L, Set.of(6L), authentication);

        for (Long recipient : List.of(1L, 5L)) {
            verify(notificationService).publishToUser(eq(recipient), eq("PRIVACY_ADMIN_CHANGED"),
                    eq(title("GRANTED")), eq(PRIVACY_ADMIN_MESSAGE), eq("/audit-log?uri=/api/permission-groups/users/7"), any(), eq("audit-log"));
        }
        verify(notificationService, never()).publishToUser(eq(7L), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 最後のprivacy_adminの解除は本人と他の有効な管理者全員へ通知する() {
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target(7L, "管理者"));
        when(permissionGroupMapper.selectList(any()))
                .thenReturn(List.of(group(1L, "role-admin")), List.of(group(6L, "privacy-admin")));
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(assignment(7L, 6L)));
        when(userPermissionGroupMapper.selectActiveUserIdsByGroupKey("tenant-a", "privacy-admin"))
                .thenReturn(List.of(7L));
        when(sysUserMapper.selectActiveByRoleAndTenant("管理者", "tenant-a"))
                .thenReturn(List.of(target(1L, "管理者"), target(7L, "管理者")));
        when(userPermissionGroupMapper.insert(any(UserPermissionGroup.class))).thenReturn(1);
        when(auditLogMapper.insert(any(AuditLog.class))).thenReturn(1);

        service.replaceAssignments(7L, Set.of(1L), authentication);

        for (Long recipient : List.of(7L, 1L)) {
            verify(notificationService).publishToUser(eq(recipient), eq("PRIVACY_ADMIN_CHANGED"),
                    eq(title("REVOKED")), eq(PRIVACY_ADMIN_MESSAGE), eq("/audit-log?uri=/api/permission-groups/users/7"), any(), eq("audit-log"));
        }
    }

    @Test
    void 他のprivacy_adminがいれば管理者全員への通知は行わない() {
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target(7L, "管理者"));
        when(permissionGroupMapper.selectList(any()))
                .thenReturn(List.of(group(6L, "privacy-admin")), List.of(group(1L, "role-admin")));
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(assignment(7L, 1L)));
        when(userPermissionGroupMapper.selectActiveUserIdsByGroupKey("tenant-a", "privacy-admin"))
                .thenReturn(List.of(3L));
        when(userPermissionGroupMapper.insert(any(UserPermissionGroup.class))).thenReturn(1);
        when(auditLogMapper.insert(any(AuditLog.class))).thenReturn(1);

        service.replaceAssignments(7L, Set.of(6L), authentication);

        verify(sysUserMapper, never()).selectActiveByRoleAndTenant(any(), any());
        verify(notificationService).publishToUser(eq(3L), eq("PRIVACY_ADMIN_CHANGED"),
                eq(title("GRANTED")), eq(PRIVACY_ADMIN_MESSAGE), eq("/audit-log?uri=/api/permission-groups/users/7"), any(), eq("audit-log"));
    }

    // ---------------------------------------------------------------- #1683 会計閲覧（gl-viewer）

    @Test
    void 会計閲覧を営業roleへ新しく割り当てると書込み前に400で拒否する() {
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target(7L, "営業"));
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(group(9L, "gl-viewer")));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.replaceAssignments(7L, Set.of(9L), authentication));

        assertEquals(400, error.getCode());
        verify(userPermissionGroupMapper, never()).deleteAllForUser(any(), any());
    }

    @Test
    void 会計閲覧はマネージャーroleへ割り当てられ既存割当の維持も拒まない() {
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target(7L, "マネージャー"));
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(group(9L, "gl-viewer")));
        when(userPermissionGroupMapper.insert(any(UserPermissionGroup.class))).thenReturn(1);
        when(auditLogMapper.insert(any(AuditLog.class))).thenReturn(1);

        service.replaceAssignments(7L, Set.of(9L), authentication);

        verify(userPermissionGroupMapper).deleteAllForUser("tenant-a", 7L);
    }

    @Test
    void 営業roleに既にある会計閲覧を維持する保存は拒まない() {
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(target(7L, "営業"));
        when(permissionGroupMapper.selectList(any())).thenReturn(List.of(group(9L, "gl-viewer")));
        when(userPermissionGroupMapper.selectList(any())).thenReturn(List.of(assignment(7L, 9L)));
        when(userPermissionGroupMapper.insert(any(UserPermissionGroup.class))).thenReturn(1);
        when(auditLogMapper.insert(any(AuditLog.class))).thenReturn(1);

        service.replaceAssignments(7L, Set.of(9L), authentication);

        verify(userPermissionGroupMapper).deleteAllForUser("tenant-a", 7L);
    }

    private static SysUser target(Long id, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        // NF01 W3-15: actor epochのanchorはlockした行のtenantを使う（DBでは NOT NULL）
        user.setTenantId("tenant-a");
        user.setRole(role);
        return user;
    }

    private static PermissionGroup group(Long id, String key) {
        PermissionGroup group = new PermissionGroup();
        group.setId(id);
        group.setTenantId("tenant-a");
        group.setGroupKey(key);
        group.setEnabled(1);
        return group;
    }

    private static UserPermissionGroup assignment(Long userId, Long groupId) {
        UserPermissionGroup assignment = new UserPermissionGroup();
        assignment.setTenantId("tenant-a");
        assignment.setUserId(userId);
        assignment.setGroupId(groupId);
        return assignment;
    }

    private Authentication authenticate(Long id, String username, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setRole(role);
        LoginUser principal = new LoginUser(user, List.of());
        Authentication auth = new UsernamePasswordAuthenticationToken(principal, null, List.of());
        SecurityContextHolder.getContext().setAuthentication(auth);
        return auth;
    }
}
