package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalAction;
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
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapter;
import com.ses.service.approval.ResolvedRoute;
import com.ses.service.approval.RouteResolverService;
import com.ses.service.approval.RouteStepGroup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PR #353 review: 差戻し後に申請者が対象を編集（version進行・金額変更）して再申請すると、
 * 旧target_version/旧金額のまま承認roundが始まり最終承認で必ずconflictになっていた。
 * returnedでもadapterの現在値からsnapshotを再生成し、新金額でrouteを解決することを検証する。
 */
@ExtendWith(MockitoExtension.class)
class ApprovalEngineReturnedResubmitTest {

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

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final List<ApprovalAction> actions = new ArrayList<>();
    private ApprovalRequest storedRequest;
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
        // 金額帯: 1000以下は低額承認者20、1000超は高額承認者30。
        when(routeResolver.resolve(eq("quotation.submit"), any(), any(), eq(10L), any(LocalDate.class)))
                .thenAnswer(invocation -> {
                    BigDecimal amount = invocation.getArgument(2);
                    long approver = amount != null && amount.compareTo(BigDecimal.valueOf(1000)) > 0 ? 30L : 20L;
                    return new ResolvedRoute(1L, 1, null, List.of(new RouteStepGroup(1, null, List.of(approver))));
                });
        when(requestMapper.selectByIdForUpdate(1L)).thenAnswer(invocation -> storedRequest);
        when(requestMapper.update(any(), any())).thenReturn(1);
        doAnswer(invocation -> {
            ApprovalRequest request = invocation.getArgument(0);
            request.setId(1L);
            storedRequest = request;
            return 1;
        }).when(requestMapper).insert(any(ApprovalRequest.class));
        // 実DBのround条件をmockでも再現する（前roundの差戻しactionで認可されないため）。
        when(actionMapper.selectList(any())).thenAnswer(invocation -> actions.stream()
                .filter(a -> java.util.Objects.equals(a.getRoundNo(),
                        storedRequest.getRoundNo() == null ? 1 : storedRequest.getRoundNo()))
                .toList());
        org.mockito.Mockito.lenient().when(delegationMapper.selectList(any())).thenReturn(List.of());
        doAnswer(invocation -> {
            ApprovalAction action = invocation.getArgument(0);
            action.setId((long) actions.size() + 1L);
            actions.add(action);
            return 1;
        }).when(actionMapper).insert(any(ApprovalAction.class));

        service = new ApprovalEngineServiceImpl(requestMapper, actionMapper, delegationMapper,
                delegationTypeMapper, participantMapper, userMapper, routeResolver, notificationService,
                approvalNotificationService, objectMapper, List.of(adapter));
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    private ApprovalRequest requestAndReturn() {
        ApprovalRequest request = service.request(new ApprovalRequestCommand(
                "quotation.submit", "QUOTATION", 42L, 1L, 10L, null,
                BigDecimal.valueOf(100), Map.of("operation", "status", "status", "提出済"), Map.of(), null));
        service.returnForRevision(request.getId(), 20L, "金額を見直してください");
        // returnForRevisionはDB側CASのみでentityのstatusを更新しないため、再読込結果を反映する。
        request.setStatus("returned");
        return request;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Test
    void 差戻し後に編集して再申請すると最新snapshotと新金額帯routeで承認できる() {
        ApprovalRequest request = requestAndReturn();
        // 差戻し中の編集で対象versionが1→2へ進み、金額が100→5000になった状態。
        when(adapter.currentVersion(42L)).thenReturn(2L);
        when(adapter.snapshot(eq(42L), anyMap())).thenReturn(new ApprovalSnapshot(
                2L, BigDecimal.valueOf(5000), null,
                Map.of("operation", "status", "status", "提出済"), Map.of()));

        // approval.jsが回送する旧payload/旧金額（改竄含む）は無視される。
        ApprovalRequest resubmitted = service.resubmit(request.getId(), 10L,
                Map.of("operation", "status", "status", "受注"), Map.of(), BigDecimal.ONE);

        assertEquals("in_review", resubmitted.getStatus());
        assertEquals(2, resubmitted.getRoundNo());
        assertEquals(2L, resubmitted.getTargetVersion());
        assertEquals(BigDecimal.valueOf(5000), resubmitted.getAmountSnapshot());
        assertEquals("提出済", readPayload(resubmitted.getPayloadJson()).get("status"));

        // snapshotのcommandは保存済みpayloadであり、クライアント回送値ではない。
        ArgumentCaptor<Map> commandCaptor = ArgumentCaptor.forClass(Map.class);
        verify(adapter).snapshot(eq(42L), commandCaptor.capture());
        assertEquals("提出済", commandCaptor.getValue().get("status"));
        assertEquals("quotation.submit", commandCaptor.getValue().get("requestType"));

        // 新金額帯の承認者30だけが承認でき、最終承認でconflictにならず適用される。
        BusinessException lowBand = assertThrows(BusinessException.class,
                () -> service.approve(request.getId(), 20L, "旧帯の承認者"));
        assertEquals(403, lowBand.getCode());
        service.approve(request.getId(), 30L, "再承認");
        assertEquals("approved", request.getStatus());
        verify(adapter).applyApproved(any(), any());
    }

    @Test
    void 差戻し後に編集がなければ回送された金額とpayloadを無視して保存済みsnapshotで再申請する() {
        ApprovalRequest request = requestAndReturn();
        when(adapter.currentVersion(42L)).thenReturn(1L);

        ApprovalRequest resubmitted = service.resubmit(request.getId(), 10L,
                Map.of("operation", "status", "status", "受注"), Map.of(), BigDecimal.ONE);

        assertEquals("in_review", resubmitted.getStatus());
        assertEquals(1L, resubmitted.getTargetVersion());
        assertEquals(BigDecimal.valueOf(100), resubmitted.getAmountSnapshot());
        assertEquals("提出済", readPayload(resubmitted.getPayloadJson()).get("status"));
        verify(adapter, never()).snapshot(any(), anyMap());

        service.approve(request.getId(), 20L, "再承認");
        assertEquals("approved", request.getStatus());
        verify(adapter).applyApproved(any(), any());
    }

    @Test
    void 再申請は履歴行とコメントを残しその後の取下げ履歴も落ちない() {
        // #793: RESUBMIT行が無く、入力した再申請コメントも失われていた。
        ApprovalRequest request = requestAndReturn();
        when(adapter.currentVersion(42L)).thenReturn(1L);

        service.resubmit(request.getId(), 10L, null, null, null, "金額を修正しました");

        org.assertj.core.api.Assertions.assertThat(actions)
                .extracting(ApprovalAction::getAction)
                .containsExactly("RETURN", "RESUBMIT");
        org.assertj.core.api.Assertions.assertThat(actions.get(1).getComment())
                .isEqualTo("金額を修正しました");
        org.assertj.core.api.Assertions.assertThat(actions.get(1).getApproverUserId())
                .isEqualTo(10L);
        // 差戻しを受けたroundに付ける（新roundの取下げ履歴と衝突させない）。
        org.assertj.core.api.Assertions.assertThat(actions.get(1).getRoundNo()).isEqualTo(1);

        request.setStatus("in_review");
        request.setRoundNo(2);
        service.withdraw(request.getId(), 10L, "やっぱり取り下げます");
        org.assertj.core.api.Assertions.assertThat(actions)
                .extracting(ApprovalAction::getAction)
                .containsExactly("RETURN", "RESUBMIT", "WITHDRAW");
    }

    @Test
    void コメントなしの再申請も履歴行だけは残る() {
        ApprovalRequest request = requestAndReturn();
        when(adapter.currentVersion(42L)).thenReturn(1L);

        service.resubmit(request.getId(), 10L, null, null, null);

        org.assertj.core.api.Assertions.assertThat(actions)
                .extracting(ApprovalAction::getAction)
                .containsExactly("RETURN", "RESUBMIT");
        org.assertj.core.api.Assertions.assertThat(actions.get(1).getComment()).isNull();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readPayload(String json) {
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
