package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalAction;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Quotation;
import com.ses.entity.SysUser;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalDelegationTypeMapper;
import com.ses.mapper.ApprovalParticipantMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.QuotationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalNotificationService;
import com.ses.service.approval.ApprovalOrganizationResolver;
import com.ses.service.approval.ApprovalRequestCommand;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapter;
import com.ses.service.approval.ResolvedRoute;
import com.ses.service.approval.RouteResolverService;
import com.ses.service.approval.RouteStepGroup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * self review回帰: #627 同じ操作の審査中を2件にしない・冪等キー並行競合、
 * #628 conflictでは成功通知を出さない、#634 期限切れ見積をconflictで終端させる。
 */
class ApprovalEngineSelfReviewTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final ApprovalRequestMapper requestMapper = mock(ApprovalRequestMapper.class);
    private final ApprovalActionMapper actionMapper = mock(ApprovalActionMapper.class);
    private final RouteResolverService routeResolver = mock(RouteResolverService.class);
    private final NotificationService notificationService = mock(NotificationService.class);
    private final ApprovalTargetAdapter adapter = mock(ApprovalTargetAdapter.class);
    private final Map<Long, ApprovalRequest> stored = new LinkedHashMap<>();
    private final List<ApprovalAction> actions = new ArrayList<>();
    private final List<String> notifications = new ArrayList<>();
    private final AtomicLong ids = new AtomicLong();
    private List<RouteStepGroup> steps = List.of(new RouteStepGroup(1, null, List.of(20L)));
    private ApprovalEngineServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        SysUser applicant = new SysUser();
        applicant.setId(10L);
        applicant.setTenantId("default");
        applicant.setStatus(1);
        SysUserMapper userMapper = mock(SysUserMapper.class);
        when(userMapper.selectByIdAndTenant(10L, "default")).thenReturn(applicant);
        when(adapter.supportedRequestTypes()).thenReturn(Set.of("quotation.submit", "contract.revisePrice",
                "closing.confirm"));
        when(adapter.currentVersion(any())).thenReturn(1L);
        when(adapter.snapshot(any(), anyMap())).thenAnswer(inv -> new ApprovalSnapshot(
                1L, null, null, new LinkedHashMap<>(inv.getArgument(1)), Map.of()));
        when(routeResolver.resolve(any(), any(), any(), any(), any(LocalDate.class)))
                .thenAnswer(inv -> new ResolvedRoute(1L, 1, null, steps));
        when(requestMapper.selectByIdForUpdate(anyLong()))
                .thenAnswer(inv -> stored.get(inv.getArgument(0)));
        // 審査中の行は保存済み行の状態から引く（mapperのSQL条件の写し）。
        when(requestMapper.selectActiveByOperation(any(), any(), any(), any())).thenAnswer(inv -> stored.values()
                .stream()
                .filter(r -> inv.getArgument(1).equals(r.getRequestType())
                        && inv.getArgument(2).equals(r.getTargetType())
                        && java.util.Objects.equals(inv.getArgument(3), r.getTargetId())
                        && List.of("requested", "in_review").contains(r.getStatus()))
                .toList());
        when(requestMapper.update(any(), any())).thenReturn(1);
        doAnswer(inv -> {
            ApprovalRequest request = inv.getArgument(0);
            request.setId(ids.incrementAndGet());
            stored.put(request.getId(), request);
            return 1;
        }).when(requestMapper).insert(any(ApprovalRequest.class));
        when(actionMapper.selectList(any())).thenAnswer(inv -> new ArrayList<>(actions));
        doAnswer(inv -> {
            ApprovalAction action = inv.getArgument(0);
            action.setId((long) actions.size() + 1L);
            actions.add(action);
            return 1;
        }).when(actionMapper).insert(any(ApprovalAction.class));
        doAnswer(inv -> {
            notifications.add(inv.getArgument(1));
            return null;
        }).when(notificationService).publishToUser(any(), any(), any(), any(), any(), any(), any());

        service = new ApprovalEngineServiceImpl(requestMapper, actionMapper,
                mock(ApprovalDelegationMapper.class), mock(ApprovalDelegationTypeMapper.class),
                mock(ApprovalParticipantMapper.class), userMapper, routeResolver, notificationService,
                mock(ApprovalNotificationService.class), objectMapper, List.of(adapter));
    }

    @AfterEach
    void clear() {
        AccountingTenantContextHolder.clear();
    }

    private ApprovalRequest request(String type, String targetType, Long targetId,
                                    Map<String, Object> payload, String key) {
        return service.request(new ApprovalRequestCommand(type, targetType, targetId, 1L, 10L, null,
                null, payload, Map.of(), key));
    }

    @Test
    void 競合後の新規申請があると旧申請を再申請できない() {
        ApprovalRequest first = request("quotation.submit", "QUOTATION", 42L,
                Map.of("status", "提出済"), "key-1");
        when(adapter.currentVersion(42L)).thenReturn(2L);
        assertThat(service.approve(first.getId(), 20L, "承認")).isEqualTo("conflict");

        // 競合後の新規申請自体はできる（#627）が、その後に旧競合行も再申請すると
        // 同じ操作の審査中が2件になるため409で止める。
        ApprovalRequest second = request("quotation.submit", "QUOTATION", 42L,
                Map.of("status", "提出済"), "key-1");
        assertThat(second.getId()).isNotEqualTo(first.getId());
        assertThatThrownBy(() -> service.resubmit(first.getId(), 10L, null, null, null))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessageKey()).isEqualTo("error.approval.alreadyRequested");
                });
        assertThat(first.getStatus()).isEqualTo("conflict");
    }

    @Test
    void 審査中の同じ操作への新規申請は内容が違っても拒否し別月は通す() {
        request("contract.revisePrice", "CONTRACT", 7L,
                Map.of("applyFromMonth", "2027-01", "sellingPrice", 850000), "revise-1");
        assertThatThrownBy(() -> request("contract.revisePrice", "CONTRACT", 7L,
                Map.of("applyFromMonth", "2027-01", "sellingPrice", 900000), "revise-2"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(409));
        // 適用開始月が違う改定と、対象月が違う月次締めは別の操作。
        assertThat(request("contract.revisePrice", "CONTRACT", 7L,
                Map.of("applyFromMonth", "2027-04", "sellingPrice", 900000), "revise-3")).isNotNull();
        request("closing.confirm", "MONTHLY_CLOSING", null, Map.of("month", "2026-11"), "close-1");
        assertThat(request("closing.confirm", "MONTHLY_CLOSING", null,
                Map.of("month", "2026-12"), "close-2")).isNotNull();
        assertThatThrownBy(() -> request("closing.confirm", "MONTHLY_CLOSING", null,
                Map.of("month", "2026-11"), "close-3"))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void 同じ冪等キーの並行申請は500ではなく先行申請を返す() {
        ApprovalRequest winner = ApprovalRequest.builder().requestType("quotation.submit")
                .targetType("QUOTATION").targetId(42L).status("in_review")
                .idempotencyKey("race-key").tenantId("default").build();
        winner.setId(99L);
        when(requestMapper.selectByIdempotencyKeyForUpdate("race-key", "default")).thenReturn(winner);
        doAnswer(inv -> {
            throw new DuplicateKeyException("uk_approval_request_tenant_idempotency");
        }).when(requestMapper).insert(any(ApprovalRequest.class));

        assertThat(request("quotation.submit", "QUOTATION", 42L,
                Map.of("status", "提出済"), "race-key").getId()).isEqualTo(99L);

        // 先行行が読めない場合も500ではなく409。
        when(requestMapper.selectByIdempotencyKeyForUpdate("race-key", "default")).thenReturn(null);
        assertThatThrownBy(() -> request("quotation.submit", "QUOTATION", 42L,
                Map.of("status", "提出済"), "race-key"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(409));
    }

    @Test
    void 競合では成功通知を出さず競合通知だけを出す() {
        ApprovalRequest request = request("quotation.submit", "QUOTATION", 42L,
                Map.of("status", "提出済"), "key-conflict");
        notifications.clear();
        when(adapter.currentVersion(42L)).thenReturn(2L);

        assertThat(service.approve(request.getId(), 20L, "承認")).isEqualTo("conflict");
        assertThat(notifications).containsExactly("APPROVAL_CONFLICT");
        verify(adapter, never()).applyApproved(any());
    }

    @Test
    void 中間stepは最終承認と違う通知で成功通知は適用後だけ() {
        steps = List.of(new RouteStepGroup(1, null, List.of(20L)),
                new RouteStepGroup(2, null, List.of(30L)));
        ApprovalRequest request = request("quotation.submit", "QUOTATION", 42L,
                Map.of("status", "提出済"), "key-steps");
        notifications.clear();

        assertThat(service.approve(request.getId(), 20L, "1段目")).isEqualTo("in_review");
        assertThat(notifications).contains("APPROVAL_STEP_APPROVED")
                .doesNotContain("APPROVAL_APPROVED");
        verify(adapter, never()).applyApproved(any());

        request.setCurrentStep(2);
        notifications.clear();
        assertThat(service.approve(request.getId(), 30L, "最終")).isEqualTo("approved");
        verify(adapter).applyApproved(any());
        assertThat(notifications).containsExactly("APPROVAL_APPROVED");
    }

    @Test
    void 申請後に期限切れになった見積は審査中に残さず競合で終端する() {
        QuotationMapper mapper = mock(QuotationMapper.class);
        Quotation quotation = new Quotation();
        quotation.setId(42L);
        quotation.setStatus("下書き");
        quotation.setVersion(1);
        quotation.setValidUntil(LocalDate.now().minusDays(1));
        when(mapper.selectByIdForUpdate(42L)).thenReturn(quotation);
        QuotationService quotationService = mock(QuotationService.class);
        QuotationApprovalAdapter quotationAdapter = new QuotationApprovalAdapter(mapper, quotationService,
                objectMapper, mock(ApprovalOrganizationResolver.class));

        ApprovalRequest expired = ApprovalRequest.builder().targetId(42L)
                .payloadJson("{\"status\":\"提出済\"}").build();
        assertThat(quotationAdapter.conflictBeforeApply(expired)).isTrue();
        // 失注は期限切れでも適用できる（#634の既存規則）。
        expired.setPayloadJson("{\"status\":\"失注\"}");
        assertThat(quotationAdapter.conflictBeforeApply(expired)).isFalse();
        quotation.setValidUntil(LocalDate.now());
        expired.setPayloadJson("{\"status\":\"提出済\"}");
        assertThat(quotationAdapter.conflictBeforeApply(expired)).isFalse();

        // engine側: versionが合っていても適用前にconflictへ寄せ、適用も成功通知もしない。
        ApprovalRequest request = request("quotation.submit", "QUOTATION", 42L,
                Map.of("status", "提出済"), "key-expired");
        notifications.clear();
        when(adapter.conflictBeforeApply(any())).thenReturn(true);
        assertThat(service.approve(request.getId(), 20L, "承認")).isEqualTo("conflict");
        assertThat(notifications).containsExactly("APPROVAL_CONFLICT");
        verify(adapter, never()).applyApproved(any());
        verify(quotationService, never()).changeStatus(any(), any());
    }
}
