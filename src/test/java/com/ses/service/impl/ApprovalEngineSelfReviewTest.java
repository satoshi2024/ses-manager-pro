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
    private final List<String> notificationTargets = new ArrayList<>();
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
        SysUser otherApplicant = new SysUser();
        otherApplicant.setId(11L);
        otherApplicant.setTenantId("default");
        otherApplicant.setStatus(1);
        when(userMapper.selectByIdAndTenant(11L, "default")).thenReturn(otherApplicant);
        when(adapter.supportedRequestTypes()).thenReturn(Set.of("quotation.submit", "contract.revisePrice",
                "closing.confirm", "staffing.overallocation"));
        // 過配賦下書きだけが新versionで旧審査中を置き換える（他種別はmock既定のfalse）。
        when(adapter.supersedesActiveRequestOnNewVersion("staffing.overallocation")).thenReturn(true);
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
        when(requestMapper.selectActiveByOperationForUpdate(any(), any(), any(), any())).thenAnswer(inv -> stored.values()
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
            notificationTargets.add(inv.getArgument(0) + ":" + inv.getArgument(1));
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
        return request(type, targetType, targetId, 1L, 10L, payload, key);
    }

    private ApprovalRequest request(String type, String targetType, Long targetId, Long targetVersion,
                                    Long applicantId, Map<String, Object> payload, String key) {
        return service.request(new ApprovalRequestCommand(type, targetType, targetId, targetVersion,
                applicantId, null, null, payload, Map.of(), key));
    }

    @Test
    void 別組織のROLE型マネージャーは承認も却下も差戻しもできない() {
        // #743: snapshotにROLE slotが残る審査中申請でも組織範囲を掛ける。
        steps = List.of(new RouteStepGroup(1, null, List.of(20L),
                List.of(new com.ses.service.approval.RouteSlot(0, "ROLE", List.of(20L), 1))));
        com.ses.service.security.OrganizationScopeService scope =
                mock(com.ses.service.security.OrganizationScopeService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "organizationScopeService", scope);
        when(scope.hasFullAccess()).thenReturn(false);
        when(scope.allowedOrganizationIds(any())).thenReturn(Set.of(99L));
        when(scope.isAllowedUser(any(), any())).thenReturn(false);

        ApprovalRequest request = request("quotation.submit", "QUOTATION", 42L,
                Map.of("status", "提出済"), "key-role-scope");
        assertThatThrownBy(() -> service.approve(request.getId(), 20L, "承認"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(403));
        assertThatThrownBy(() -> service.reject(request.getId(), 20L, "却下"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(403));
        assertThatThrownBy(() -> service.returnForRevision(request.getId(), 20L, "差戻し"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(403));
        assertThat(actions).isEmpty();

        // 自組織のマネージャーは従来どおり承認できる。
        when(scope.isAllowedUser(any(), any())).thenReturn(true);
        assertThat(service.approve(request.getId(), 20L, "承認")).isEqualTo("approved");
    }

    @Test
    void 経費と休暇の却下差戻しは理由入りの本人向け通知を発行する() {
        // #734: approval menuを持たない要員向けに myExpenses / myLeave へ紐付けて出す。
        ApprovalRequest expense = request("expense.request", "EXPENSE_REQUEST", 51L,
                Map.of(), "key-expense-reject");
        service.reject(expense.getId(), 20L, "経路を記入してください");
        assertThat(notificationTargets).contains("10:EXPENSE_REJECTED");
        verify(notificationService).publishToUser(
                org.mockito.ArgumentMatchers.eq(10L),
                org.mockito.ArgumentMatchers.eq("EXPENSE_REJECTED"),
                any(), org.mockito.ArgumentMatchers.contains("経路を記入してください"),
                org.mockito.ArgumentMatchers.eq("/my/expenses"), any(),
                org.mockito.ArgumentMatchers.eq("myExpenses"));

        ApprovalRequest leave = request("leave.request", "LEAVE_REQUEST", 52L,
                Map.of(), "key-leave-return");
        service.returnForRevision(leave.getId(), 20L, "日程を確認してください");
        assertThat(notificationTargets).contains("10:LEAVE_RETURNED");
        verify(notificationService).publishToUser(
                org.mockito.ArgumentMatchers.eq(10L),
                org.mockito.ArgumentMatchers.eq("LEAVE_RETURNED"),
                any(), org.mockito.ArgumentMatchers.contains("日程を確認してください"),
                org.mockito.ArgumentMatchers.eq("/my/leave"), any(),
                org.mockito.ArgumentMatchers.eq("myLeave"));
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
    void 過配賦の新version申請は旧審査中をconflictへ寄せ同版と古い版は409のまま() {
        ApprovalRequest first = request("staffing.overallocation", "ALLOCATION_PLAN", 5L, 1L, 10L,
                Map.of("allocationPercent", "50"), "alloc-1");
        notificationTargets.clear();

        // 承認待ちのまま別人が下書きを編集した新version。編集を409にせず、旧申請は
        // 最終承認時のversion不一致と同じconflict（冪等キーなし）へ前倒しで寄せ、
        // 旧申請者へだけ競合を通知して、承認者へは新しい申請を通知する。
        ApprovalRequest second = request("staffing.overallocation", "ALLOCATION_PLAN", 5L, 2L, 11L,
                Map.of("allocationPercent", "55"), "alloc-2");
        assertThat(second.getStatus()).isEqualTo("in_review");
        assertThat(first.getStatus()).isEqualTo("conflict");
        assertThat(first.getIdempotencyKey()).isNull();
        assertThat(notificationTargets).containsExactly("10:APPROVAL_CONFLICT", "20:APPROVAL_REQUESTED");
        assertThat(actions).isEmpty(); // 申請者本人の取下げ（WITHDRAW）には偽らない

        // 本人がさらに編集した場合は、新しい申請が自動で作られる本人へ競合通知を出さない。
        notificationTargets.clear();
        ApprovalRequest third = request("staffing.overallocation", "ALLOCATION_PLAN", 5L, 3L, 11L,
                Map.of("allocationPercent", "60"), "alloc-3");
        assertThat(second.getStatus()).isEqualTo("conflict");
        assertThat(notificationTargets).containsExactly("20:APPROVAL_REQUESTED");

        // 同versionの二重申請と、古いsnapshotからの申請は、審査中を書き換えずに409。
        assertThatThrownBy(() -> request("staffing.overallocation", "ALLOCATION_PLAN", 5L, 3L, 10L,
                Map.of("allocationPercent", "60"), "alloc-3-duplicate"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessageKey()).isEqualTo("error.approval.alreadyRequested");
                });
        assertThatThrownBy(() -> request("staffing.overallocation", "ALLOCATION_PLAN", 5L, 2L, 10L,
                Map.of("allocationPercent", "55"), "alloc-stale"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getCode()).isEqualTo(409));
        assertThat(third.getStatus()).isEqualTo("in_review");
        assertThat(third.getIdempotencyKey()).isEqualTo("alloc-3");
    }

    @Test
    void 置き換えを宣言しない種別は新versionでも審査中があれば409のまま() {
        ApprovalRequest first = request("quotation.submit", "QUOTATION", 42L, 1L, 10L,
                Map.of("status", "提出済"), "quote-1");
        assertThatThrownBy(() -> request("quotation.submit", "QUOTATION", 42L, 2L, 11L,
                Map.of("status", "提出済"), "quote-2"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessageKey()).isEqualTo("error.approval.alreadyRequested");
                });
        assertThat(first.getStatus()).isEqualTo("in_review");
        assertThat(first.getIdempotencyKey()).isEqualTo("quote-1");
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
