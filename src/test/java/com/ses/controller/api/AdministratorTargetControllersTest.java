package com.ses.controller.api;

import com.ses.dto.security.ExternalIdentityProvisionRequest;
import com.ses.dto.user.SysUserWriteRequest;
import com.ses.dto.user.UserStatusRequest;
import com.ses.entity.SysUser;
import com.ses.entity.UserExternalIdentity;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.ExternalIdentityProvisioningService;
import com.ses.service.SysUserService;
import com.ses.service.security.AccountSecurityEventType;
import com.ses.service.security.AdministratorOperationService;
import com.ses.service.security.PermissionGroupManagementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ENT-AUTH-E2 P1-1・P3-4: 管理者の口座を変える入口は、対象が管理者なら {@link AdministratorOperationService#run}（確認・理由・記録・通知・冷却）、
 * そうでなければ {@link AdministratorOperationService#runOrdinary}（途中で管理者になったら成立させない）を通る。
 */
class AdministratorTargetControllersTest {

    private final SysUserService users = mock(SysUserService.class);
    private final PermissionGroupManagementService groups = mock(PermissionGroupManagementService.class);
    private final ExternalIdentityProvisioningService identities = mock(ExternalIdentityProvisioningService.class);
    private final AdministratorOperationService operations = mock(AdministratorOperationService.class);
    private final Authentication authentication = UsernamePasswordAuthenticationToken.authenticated("admin", null, List.of());
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private UserApiController userController;
    private PermissionGroupApiController groupController;
    private ExternalIdentityApiController identityController;

    @BeforeEach
    void setUp() {
        userController = new UserApiController(users, mock(EngineerAccountLinkService.class), provider(operations));
        groupController = new PermissionGroupApiController(groups, provider(operations));
        identityController = new ExternalIdentityApiController(identities, provider(operations));
        when(operations.run(any(), any(), anyBoolean(), any(), any(), any(), any())).thenAnswer(
                call -> ((Supplier<?>) call.getArgument(6)).get());
        when(operations.run(any(), any(), anyBoolean(), any(), any(), any(), any(), any())).thenAnswer(
                call -> ((Supplier<?>) call.getArgument(6)).get());
        when(operations.runOrdinary(any(), any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(1)).get());
        when(operations.runOrdinary(any(), anyBoolean(), any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(2)).get());
        when(identities.provision(any(), any())).thenReturn(new UserExternalIdentity());
        when(identities.provisionReporting(any(), any())).thenReturn(
                new ExternalIdentityProvisioningService.Provisioned(new UserExternalIdentity(), true));
        for (long id : new long[]{1L, 2L}) {
            SysUser user = new SysUser();
            user.setId(id);
            user.setRole(id == 1L ? "管理者" : "営業");
            when(users.getById(id)).thenReturn(user);
        }
        when(operations.isAdministrator(1L)).thenReturn(true);
    }

    @Test
    void 対象が管理者の操作は確認と理由と記録を通る() {
        identityController.provision(10L, identity(1L, "初回の登録"), authentication, request);
        verify(operations).run(eq(AccountSecurityEventType.EXTERNAL_IDENTITY_LINKED), eq(1L), eq(true), eq("初回の登録"),
                eq(authentication), eq(request), any(), org.mockito.ArgumentMatchers.argThat(changed ->
                        changed.test(new ExternalIdentityProvisioningService.Provisioned(null, true))
                                && !changed.test(new ExternalIdentityProvisioningService.Provisioned(null, false))));
        groupController.replace(1L, new PermissionGroupApiController.AssignmentRequest(new java.util.HashSet<>(Set.of(3L)), new java.util.HashSet<>(), "交代"), authentication, request);
        verify(operations).run(eq(AccountSecurityEventType.PERMISSION_GROUP_CHANGED), eq(1L), eq(true), eq("交代"), any(), any(), any());
        userController.updateStatus(1L, 1, new UserStatusRequest("復帰"), authentication, request);
        verify(operations).run(eq(AccountSecurityEventType.ENABLED), eq(1L), eq(true), eq("復帰"), any(), any(), any());
        SysUserWriteRequest promoted = new SysUserWriteRequest();
        promoted.setRole("管理者");
        promoted.setOperationReason("昇格");
        userController.update(2L, promoted, authentication, request);
        verify(operations).run(eq(AccountSecurityEventType.ROLE_CHANGED), eq(2L), eq(true), eq("昇格"), any(), any(), any());
        verify(operations, never()).runOrdinary(any(), any());
    }

    @Test
    void 対象が管理者でない操作は途中で管理者になったら成立しない入口を通る() {
        identityController.provision(10L, identity(2L, null), authentication, request);
        verify(identities).provision(eq(10L), any());
        groupController.replace(2L, new PermissionGroupApiController.AssignmentRequest(new java.util.HashSet<>(Set.of(3L)), new java.util.HashSet<>(), null), authentication, request);
        verify(groups).replaceAssignments(eq(2L), eq(Set.of(3L)), eq(Set.of()), eq(authentication), any());
        assertThat(userController.updateStatus(2L, 1, null, authentication, request).getData()).isTrue();
        SysUserWriteRequest rename = new SysUserWriteRequest();
        rename.setRealName("改姓");
        rename.setPassword("New-Password-2026");
        userController.update(2L, rename, authentication, request);
        verify(users).updateUser(eq(2L), any(), eq(authentication));
        verify(operations, org.mockito.Mockito.times(3)).runOrdinary(eq(2L), any());
        verify(operations).runOrdinary(eq(2L), eq(false), any());
        verify(operations, never()).run(any(), any(), anyBoolean(), any(), any(), any(), any());
        // 止める側（無効化）と、管理者の資格情報・権限に触れない変更は、確認を求めない
        userController.updateStatus(1L, 0, null, authentication, request);
        verify(users).updateUserStatus(1L, 0, authentication);
        SysUserWriteRequest own = new SysUserWriteRequest();
        own.setRealName("改姓");
        userController.update(1L, own, authentication, request);
        verify(operations, never()).run(any(), any(), anyBoolean(), any(), any(), any(), any());
        verify(operations).runOrdinary(eq(1L), eq(true), any());
    }

    /** ENT-AUTH-E3 P3-5: 画面は変えない role も送る。書くと、並んだ降格を記録なしに戻してしまうため、書かない。 */
    @Test
    void 変えないroleは書かず管理者の更新も途中の変化を見る入口を通る() {
        SysUserWriteRequest same = new SysUserWriteRequest();
        same.setRealName("改姓");
        same.setRole("管理者");
        userController.update(1L, same, authentication, request);
        verify(operations).runOrdinary(eq(1L), eq(true), any());
        org.mockito.ArgumentCaptor<SysUser> written = org.mockito.ArgumentCaptor.forClass(SysUser.class);
        verify(users).updateUser(eq(1L), written.capture(), eq(authentication));
        assertThat(written.getValue().getRole()).isNull();
        assertThat(written.getValue().getRealName()).isEqualTo("改姓");
        verify(operations, never()).run(any(), any(), anyBoolean(), any(), any(), any(), any());
    }

    /**
     * ENT-AUTH-F2: 外部 ID の登録の解除は、対象が管理者かに関わらず理由つきで {@link AdministratorOperationService#run} を通る（管理者なら確認・
     * 通知。どちらも口座の記録を残す）。解除する利用者は、解除の前に登録から読んだ人で、解除済みなら記録を残さない。
     */
    @Test
    void 外部IDの登録の解除は理由つきで記録の入口を通り管理者なら確認を求める() {
        UserExternalIdentity revokedLink = new UserExternalIdentity();
        when(identities.revocationTarget(10L, 7L)).thenReturn(1L);
        when(identities.revocationTarget(10L, 8L)).thenReturn(2L);
        when(identities.revoke(any(), any(), any())).thenReturn(new ExternalIdentityProvisioningService.Revoked(revokedLink, true));

        assertThat(identityController.revoke(10L, 7L, new com.ses.dto.security.OperationReasonRequest("退職"),
                authentication, request).getData()).isSameAs(revokedLink);
        verify(operations).run(eq(AccountSecurityEventType.EXTERNAL_IDENTITY_REVOKED), eq(1L), eq(true), eq("退職"),
                eq(authentication), eq(request), any(), org.mockito.ArgumentMatchers.argThat(changed ->
                        changed.test(new ExternalIdentityProvisioningService.Revoked(null, true))
                                && !changed.test(new ExternalIdentityProvisioningService.Revoked(null, false))));
        verify(identities).revoke(10L, 7L, 1L);

        identityController.revoke(10L, 8L, new com.ses.dto.security.OperationReasonRequest("誤登録"), authentication, request);
        verify(operations).run(eq(AccountSecurityEventType.EXTERNAL_IDENTITY_REVOKED), eq(2L), eq(false), eq("誤登録"),
                eq(authentication), eq(request), any(), any());
        verify(identities).revoke(10L, 8L, 2L);
        verify(operations, never()).runOrdinary(any(), any());
        verify(operations, never()).runOrdinary(any(), anyBoolean(), any());
    }

    private static ExternalIdentityProvisionRequest identity(Long userId, String reason) {
        ExternalIdentityProvisionRequest body = new ExternalIdentityProvisionRequest();
        body.setUserId(userId);
        body.setSubject("sub");
        body.setOperationReason(reason);
        return body;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        when(provider.getObject()).thenReturn(value);
        return provider;
    }
}
