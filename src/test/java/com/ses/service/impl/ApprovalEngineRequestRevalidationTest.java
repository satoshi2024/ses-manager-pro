package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.SysUser;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalDelegationTypeMapper;
import com.ses.mapper.ApprovalParticipantMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalNotificationService;
import com.ses.service.approval.ApprovalRequestCommand;
import com.ses.service.approval.ApprovalTargetAdapter;
import com.ses.service.approval.ResolvedRoute;
import com.ses.service.approval.RouteResolverService;
import com.ses.service.approval.RouteStepGroup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #325 review: 申請作成と見積削除の競合で削除済み・編集済み対象に pending 申請が
 * 残らないよう、insert 直前に同一transactionで存在・version を再検証する。
 */
@ExtendWith(MockitoExtension.class)
class ApprovalEngineRequestRevalidationTest {

    @Mock ApprovalRequestMapper requestMapper;
    @Mock ApprovalActionMapper actionMapper;
    @Mock ApprovalDelegationMapper delegationMapper;
    @Mock ApprovalDelegationTypeMapper delegationTypeMapper;
    @Mock ApprovalParticipantMapper participantMapper;
    @Mock SysUserMapper userMapper;
    @Mock RouteResolverService routeResolver;
    @Mock NotificationService notificationService;
    @Mock ApprovalNotificationService approvalNotificationService;
    @Mock ApprovalTargetAdapter adapter;

    private ApprovalEngineServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        SysUser applicant = new SysUser();
        applicant.setId(10L);
        applicant.setTenantId("default");
        applicant.setStatus(1);
        when(userMapper.selectByIdAndTenant(10L, "default")).thenReturn(applicant);
        when(adapter.supportedRequestTypes()).thenReturn(Set.of("quotation.submit"));
        when(adapter.revalidateVersionOnRequest()).thenReturn(true);
        when(routeResolver.resolve(eq("quotation.submit"), any(), any(), eq(10L), any(LocalDate.class)))
                .thenReturn(new ResolvedRoute(1L, 1, null,
                        List.of(new RouteStepGroup(1, null, List.of(20L)))));
        service = new ApprovalEngineServiceImpl(requestMapper, actionMapper, delegationMapper,
                delegationTypeMapper, participantMapper, userMapper, routeResolver, notificationService,
                approvalNotificationService, new ObjectMapper().findAndRegisterModules(), List.of(adapter));
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    private ApprovalRequestCommand command(long targetVersion) {
        return new ApprovalRequestCommand("quotation.submit", "QUOTATION", 42L, targetVersion, 10L, null,
                BigDecimal.valueOf(100), Map.of("status", "提出済"), Map.of(), null);
    }

    @Test
    void snapshot後に見積が編集されていたらinsertせず409になる() {
        when(adapter.currentVersion(42L)).thenReturn(2L);

        BusinessException e = assertThrows(BusinessException.class, () -> service.request(command(1L)));

        assertEquals(409, e.getCode());
        verify(requestMapper, never()).insert(any(ApprovalRequest.class));
    }

    @Test
    void snapshot後に見積が削除されていたらinsertせず404になる() {
        when(adapter.currentVersion(42L))
                .thenThrow(BusinessException.of(404, "error.scope.notFound"));

        BusinessException e = assertThrows(BusinessException.class, () -> service.request(command(1L)));

        assertEquals(404, e.getCode());
        verify(requestMapper, never()).insert(any(ApprovalRequest.class));
    }
}
