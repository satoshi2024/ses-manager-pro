package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.service.approval.RouteSnapshot;
import com.ses.service.approval.RouteStepGroup;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.Authentication;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

/** A1: 可視性、field masking、差戻し再申請表示の直接回帰。 */
@ExtendWith(MockitoExtension.class)
class ApprovalViewServiceImplTest {
    @Mock ApprovalRequestMapper requestMapper;
    @Mock ApprovalActionMapper actionMapper;
    @Mock ApprovalDelegationMapper delegationMapper;
    @Mock AuthorizationService authorizationService;
    @Mock Authentication authentication;

    private ApprovalViewServiceImpl service;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @BeforeEach
    void setUp() throws Exception {
        AccountingTenantContextHolder.setTenantId("default");
        service = new ApprovalViewServiceImpl(requestMapper, actionMapper, delegationMapper,
                objectMapper, authorizationService);
        lenient().when(actionMapper.selectList(any())).thenReturn(List.of());
        lenient().when(delegationMapper.selectList(any())).thenReturn(List.of());
        lenient().when(authorizationService.isAllowed(any(), eq("contract.cost.view"))).thenReturn(false);
        lenient().when(authorizationService.isAllowed(any(), eq("payroll.view"))).thenReturn(false);
        lenient().when(authorizationService.isAllowed(any(), eq("bp-company.view"))).thenReturn(false);
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void approverWithoutCostPermission_seesChangedOnlyAndNeverRawValues() throws Exception {
        ApprovalRequest request = request("in_review", 20L,
                "{\"cost\":{\"label\":\"原価\",\"before\":100,\"after\":200,\"changed\":true},\"title\":{\"label\":\"件名\",\"before\":\"A\",\"after\":\"B\"}}");
        when(requestMapper.selectByIdAndTenant(1L, "default")).thenReturn(request);

        var view = service.detail(1L, 20L, "営業", authentication);

        assertThat(view.diff()).anyMatch(d -> d.field().equals("cost") && d.masked()
                && d.before() == null && d.after() == null && d.changed());
        assertThat(view.diff()).anyMatch(d -> d.field().equals("title") && !d.masked()
                && "A".equals(d.before()) && "B".equals(d.after()));
        assertThat(view.canApprove()).isTrue();
    }

    @Test
    void bankAccountFieldは営業とマネージャーでマスクされ管理者で表示される() throws Exception {
        ApprovalRequest request = request("in_review", 20L,
                "{\"bankAccount\":{\"label\":\"口座番号\",\"before\":\"123\",\"after\":\"456\",\"changed\":true}}");
        when(requestMapper.selectByIdAndTenant(4L, "default")).thenReturn(request);

        when(authorizationService.isAllowed(authentication, "bp-company.bank-account.view"))
                .thenReturn(false);
        var salesView = service.detail(4L, 20L, "営業", authentication);
        var managerView = service.detail(4L, 20L, "マネージャー", authentication);
        assertThat(salesView.diff()).anyMatch(d -> d.field().equals("bankAccount")
                && d.masked() && d.before() == null && d.after() == null && d.changed());
        assertThat(managerView.diff()).anyMatch(d -> d.field().equals("bankAccount")
                && d.masked() && d.before() == null && d.after() == null && d.changed());

        when(authorizationService.isAllowed(authentication, "bp-company.bank-account.view"))
                .thenReturn(true);
        var adminView = service.detail(4L, 20L, "管理者", authentication);
        assertThat(adminView.diff()).anyMatch(d -> d.field().equals("bankAccount")
                && !d.masked() && "123".equals(d.before()) && "456".equals(d.after()));
    }

    @Test
    void returnedRequest_isVisibleToApplicantAndCanBeResubmitted() throws Exception {
        ApprovalRequest request = request("returned", 10L, "{\"title\":{\"before\":\"A\",\"after\":\"B\"}}");
        when(requestMapper.selectByIdAndTenant(2L, "default")).thenReturn(request);

        var view = service.detail(2L, 10L, "営業", authentication);

        assertThat(view.canResubmit()).isTrue();
        assertThat(view.canWithdraw()).isTrue();
        assertThat(view.canApprove()).isFalse();
    }

    @Test
    void conflictRequest_申請者は再申請できるが取り下げはできない() throws Exception {
        // #627: エンジンは競合の再申請を受け付けるのに、画面にボタンが出ていなかった。
        ApprovalRequest request = request("conflict", 10L, "{\"title\":{\"before\":\"A\",\"after\":\"B\"}}");
        when(requestMapper.selectByIdAndTenant(5L, "default")).thenReturn(request);

        var view = service.detail(5L, 10L, "営業", authentication);

        assertThat(view.canResubmit()).isTrue();
        assertThat(view.canWithdraw()).isFalse();
        assertThat(view.canApprove()).isFalse();
    }

    @Test
    void unrelatedUser_cannotReadRequest() throws Exception {
        when(requestMapper.selectByIdAndTenant(3L, "default"))
                .thenReturn(request("in_review", 10L, "{}"));

        assertThatThrownBy(() -> service.detail(3L, 99L, "営業", authentication))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void 別組織のROLE型マネージャーは詳細を見られず明示指定と本人は見られる() throws Exception {
        // #743: 修正前から審査中の申請（snapshotにROLE slotが残る）でも組織範囲を掛ける。
        com.ses.service.security.OrganizationScopeService scope =
                org.mockito.Mockito.mock(com.ses.service.security.OrganizationScopeService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "organizationScopeService", scope);
        lenient().when(scope.hasFullAccess()).thenReturn(false);
        lenient().when(scope.allowedOrganizationIds(any())).thenReturn(java.util.Set.of(99L));
        lenient().when(scope.isAllowedUser(eq(10L), any())).thenReturn(false);

        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(requestWithSlot("ROLE", 10L, 20L));
        assertThatThrownBy(() -> service.detail(1L, 20L, "マネージャー", authentication))
                .isInstanceOf(BusinessException.class);
        // 本人は従来どおり見られる。
        assertThat(service.detail(1L, 10L, "要員", authentication).applicantId()).isEqualTo(10L);

        // 明示指定（USER）の承認者は組織範囲で絞らない。
        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(requestWithSlot("USER", 10L, 20L));
        assertThat(service.detail(1L, 20L, "マネージャー", authentication).canApprove()).isTrue();

        // 自組織のROLE型マネージャーは見られる。
        lenient().when(scope.isAllowedUser(eq(10L), any())).thenReturn(true);
        when(requestMapper.selectByIdAndTenant(1L, "default"))
                .thenReturn(requestWithSlot("ROLE", 10L, 20L));
        assertThat(service.detail(1L, 20L, "マネージャー", authentication).canApprove()).isTrue();
    }

    private ApprovalRequest requestWithSlot(String approverType, Long applicantId, Long approverId)
            throws Exception {
        String route = objectMapper.writeValueAsString(new RouteSnapshot(1L, 1, null,
                List.of(new RouteStepGroup(1, null, List.of(approverId),
                        List.of(new com.ses.service.approval.RouteSlot(0, approverType,
                                List.of(approverId), 1)))),
                42L));
        ApprovalRequest result = ApprovalRequest.builder().requestNo("AR-1").requestType("leave.request")
                .targetType("LEAVE_REQUEST").targetId(42L).targetVersion(1L).applicantId(applicantId)
                .payloadJson("{}").diffJson("{}").routeSnapshotJson(route)
                .status("in_review").currentStep(1).requestedAt(LocalDateTime.now()).version(0)
                .tenantId("default").build();
        result.setId(1L);
        return result;
    }

    private ApprovalRequest request(String status, Long applicantId, String diff) throws Exception {
        String route = objectMapper.writeValueAsString(new RouteSnapshot(1L, 1, 1L,
                List.of(new RouteStepGroup(1, null, List.of(20L)))));
        ApprovalRequest result = ApprovalRequest.builder().requestNo("AR-1").requestType("CONTRACT")
                .targetType("CONTRACT").targetId(42L).targetVersion(1L).applicantId(applicantId)
                .organizationId(1L).payloadJson("{\"cost\":100}").diffJson(diff).routeSnapshotJson(route)
                .status(status).currentStep(1).requestedAt(LocalDateTime.now()).version(0)
                .tenantId("default").build();
        result.setId(1L);
        return result;
    }
}
