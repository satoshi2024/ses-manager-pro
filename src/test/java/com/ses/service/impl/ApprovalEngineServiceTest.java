package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalAction;
import com.ses.entity.ApprovalDelegation;
import com.ses.entity.ApprovalDelegationType;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.ApprovalRoute;
import com.ses.entity.ApprovalRouteStep;
import com.ses.entity.Customer;
import com.ses.entity.Quotation;
import com.ses.entity.OrganizationUnit;
import com.ses.entity.SysUser;
import com.ses.entity.UserOrganization;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalDelegationTypeMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.ApprovalRouteMapper;
import com.ses.mapper.ApprovalRouteStepMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.mapper.OrganizationUnitMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.QuotationService;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.approval.ApprovalRequestCommand;
import com.ses.service.approval.RouteSnapshot;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * T042(F1) L1〜L3: 申請から最初のstepへの到達、並列groupの全員承認/1人却下、
 * 職務分離(R1.4)による自己承認拒否、代理期間の内外(design §6.1)、
 * 同一slotへの二重click冪等性、version+current_stepのCASを検証する。
 * F2の対象adapterは未登録のため、最終承認は"approved"で終端するだけで業務operationは呼ばれない。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ApprovalEngineServiceTest {

    @Autowired
    private ApprovalEngineService approvalEngineService;
    @Autowired
    private ApprovalRouteMapper approvalRouteMapper;
    @Autowired
    private ApprovalRouteStepMapper approvalRouteStepMapper;
    @Autowired
    private ApprovalRequestMapper approvalRequestMapper;
    @Autowired
    private ApprovalActionMapper approvalActionMapper;
    @Autowired
    private ApprovalDelegationMapper approvalDelegationMapper;
    @Autowired
    private ApprovalDelegationTypeMapper approvalDelegationTypeMapper;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private OrganizationUnitMapper organizationUnitMapper;
    @Autowired
    private UserOrganizationMapper userOrganizationMapper;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private CustomerMapper customerMapper;
    @Autowired
    private QuotationMapper quotationMapper;
    @Autowired
    private QuotationService quotationService;
    @Autowired
    private ApprovalTargetAdapterRegistry approvalTargetAdapterRegistry;

    private Long applicantId;
    private Long approver1Id;
    private Long approver2Id;
    private Long delegateId;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        applicantId = insertUser("engine-applicant");
        approver1Id = insertUser("engine-approver1");
        approver2Id = insertUser("engine-approver2");
        delegateId = insertUser("engine-delegate");
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    private Long insertUser(String prefix) {
        SysUser user = SysUser.builder()
                .username(prefix + "-" + System.nanoTime())
                .password("x")
                .realName(prefix)
                .role("管理者")
                .tenantId("default")
                .status(1)
                .build();
        sysUserMapper.insert(user);
        return user.getId();
    }

    /** 各stepを承認者id一覧として渡す（同一step内の複数idは並列group）。 */
    private void insertRoute(String requestType, List<List<Long>> steps) {
        insertRouteWithAmount(requestType, null, null, steps);
    }

    private Long insertRouteWithAmount(String requestType, BigDecimal minAmount, BigDecimal maxAmount,
                                        List<List<Long>> steps) {
        ApprovalRoute route = ApprovalRoute.builder()
                .tenantId("default").requestType(requestType).organizationId(null)
                .minAmount(minAmount).maxAmount(maxAmount).versionNo(1)
                .validFrom(LocalDate.now().minusDays(1)).activeFlag(1).build();
        approvalRouteMapper.insert(route);
        for (int i = 0; i < steps.size(); i++) {
            int stepNo = i + 1;
            for (Long approverId : steps.get(i)) {
                ApprovalRouteStep step = ApprovalRouteStep.builder()
                        .routeId(route.getId()).stepNo(stepNo).parallelGroup(stepNo)
                        .approverType("USER").approverValue(String.valueOf(approverId)).build();
                approvalRouteStepMapper.insert(step);
            }
        }
        return route.getId();
    }

    private Long insertOrganization(String prefix) {
        OrganizationUnit organization = OrganizationUnit.builder()
                .tenantId(1L)
                .code(prefix + "-" + System.nanoTime())
                .name(prefix)
                .type("部")
                .validFrom(LocalDate.now().minusDays(10))
                .status("有効")
                .version(0)
                .build();
        organizationUnitMapper.insert(organization);
        return organization.getId();
    }

    private UserOrganization insertUserOrganization(Long userId, Long organizationId, Long managerUserId) {
        UserOrganization assignment = UserOrganization.builder()
                .tenantId("default")
                .userId(userId)
                .organizationId(organizationId)
                .managerUserId(managerUserId)
                .primaryFlag(1)
                .validFrom(LocalDate.now().minusDays(1))
                .version(0)
                .build();
        userOrganizationMapper.insert(assignment);
        return assignment;
    }

    private void insertApplicantManagerRoute(String requestType, Long organizationId) {
        ApprovalRoute route = ApprovalRoute.builder()
                .tenantId("default").requestType(requestType).organizationId(organizationId)
                .minAmount(null).maxAmount(null).versionNo(1)
                .validFrom(LocalDate.now().minusDays(1)).activeFlag(1).build();
        approvalRouteMapper.insert(route);
        approvalRouteStepMapper.insert(ApprovalRouteStep.builder()
                .routeId(route.getId()).stepNo(1).parallelGroup(1)
                .approverType("APPLICANT_MANAGER").approverValue(null).build());
    }

    private ApprovalRequest request(String requestType) {
        return request(requestType, null);
    }

    private ApprovalRequest request(String requestType, String idempotencyKey) {
        return approvalEngineService.request(new ApprovalRequestCommand(
                requestType, "TEST", 1L, 1L, applicantId, null, BigDecimal.valueOf(1000),
                Map.of("k", "v"), null, idempotencyKey));
    }

    @Test
    void 申請すると最初のstepでin_reviewになる() {
        insertRoute("engine.simple", List.of(List.of(approver1Id)));
        ApprovalRequest req = request("engine.simple");
        assertEquals("in_review", req.getStatus());
        assertEquals(1, req.getCurrentStep());
        assertTrue(req.getRequestNo() != null && req.getRequestNo().startsWith("AR-"));
    }

    @Test
    void 申請時に永続化したrouteSnapshotはmanager変更後も既存requestの承認者を固定する() throws Exception {
        String type = "engine.manager-snapshot-persisted." + System.nanoTime();
        Long organizationId = insertOrganization("engine-manager-snapshot-org");
        Long managerBeforeId = insertUser("engine-manager-before");
        Long managerAfterId = insertUser("engine-manager-after");
        UserOrganization assignment = insertUserOrganization(applicantId, organizationId, managerBeforeId);
        insertApplicantManagerRoute(type, organizationId);

        ApprovalRequest request = approvalEngineService.request(new ApprovalRequestCommand(
                type, "TEST", 1L, 1L, applicantId, organizationId, BigDecimal.valueOf(1000),
                Map.of("snapshot", "before-manager-change"), null, null));
        ApprovalRequest persisted = approvalRequestMapper.selectById(request.getId());
        String persistedSnapshotJson = persisted.getRouteSnapshotJson();
        RouteSnapshot persistedSnapshot = objectMapper.readValue(persistedSnapshotJson, RouteSnapshot.class);
        assertTrue(persistedSnapshot.steps().get(0).approverUserIds().contains(managerBeforeId));
        assertTrue(!persistedSnapshot.steps().get(0).approverUserIds().contains(managerAfterId));

        userOrganizationMapper.update(null, new UpdateWrapper<UserOrganization>()
                .eq("id", assignment.getId())
                .set("manager_user_id", managerAfterId));

        ApprovalRequest reloaded = approvalRequestMapper.selectById(request.getId());
        assertEquals(persistedSnapshotJson, reloaded.getRouteSnapshotJson(),
                "manager変更後もDBのroute_snapshot_jsonは申請時の値を保持する");
        RouteSnapshot reloadedSnapshot = objectMapper.readValue(reloaded.getRouteSnapshotJson(), RouteSnapshot.class);
        assertEquals(persistedSnapshot, reloadedSnapshot);
        assertTrue(reloadedSnapshot.steps().get(0).approverUserIds().contains(managerBeforeId));
        assertTrue(!reloadedSnapshot.steps().get(0).approverUserIds().contains(managerAfterId));

        BusinessException changedManager = assertThrows(BusinessException.class,
                () -> approvalEngineService.approve(request.getId(), managerAfterId, "変更後managerは既存申請を承認不可"));
        assertEquals(403, changedManager.getCode());
        approvalEngineService.approve(request.getId(), managerBeforeId, "申請時managerが承認");
        assertEquals("approved", approvalRequestMapper.selectById(request.getId()).getStatus());
    }

    @Test
    void 単一承認者stepは承認で終端approvedになる() {
        insertRoute("engine.single-approve", List.of(List.of(approver1Id)));
        ApprovalRequest req = request("engine.single-approve");
        approvalEngineService.approve(req.getId(), approver1Id, "OK");
        assertEquals("approved", approvalRequestMapper.selectById(req.getId()).getStatus());
    }

    @Test
    void 並列groupは全員承認で次stepへ進む() {
        insertRoute("engine.parallel-advance", List.of(List.of(approver1Id, approver2Id), List.of(approver1Id)));
        ApprovalRequest req = request("engine.parallel-advance");

        approvalEngineService.approve(req.getId(), approver1Id, "1人目");
        ApprovalRequest afterFirst = approvalRequestMapper.selectById(req.getId());
        assertEquals("in_review", afterFirst.getStatus());
        assertEquals(1, afterFirst.getCurrentStep());

        approvalEngineService.approve(req.getId(), approver2Id, "2人目");
        ApprovalRequest afterSecond = approvalRequestMapper.selectById(req.getId());
        assertEquals("in_review", afterSecond.getStatus());
        assertEquals(2, afterSecond.getCurrentStep());
    }

    @Test
    void 並列groupの1人却下で即終端する() {
        insertRoute("engine.parallel-reject", List.of(List.of(approver1Id, approver2Id)));
        ApprovalRequest req = request("engine.parallel-reject");

        approvalEngineService.reject(req.getId(), approver1Id, "却下");
        assertEquals("rejected", approvalRequestMapper.selectById(req.getId()).getStatus());
    }

    @Test
    void 自己承認しか候補がいないrouteは申請作成時点で拒否される() {
        insertRoute("engine.self-approval", List.of(List.of(applicantId)));
        assertThrows(BusinessException.class, () -> request("engine.self-approval"));
    }

    @Test
    void 承認者ではないuserは承認できない() {
        insertRoute("engine.not-approver", List.of(List.of(approver1Id)));
        ApprovalRequest req = request("engine.not-approver");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> approvalEngineService.approve(req.getId(), approver2Id, "権限なし"));
        assertEquals(403, ex.getCode());
    }

    @Test
    void 代理期間内は代理者が承認でき代理元がaction履歴へ記録される() {
        insertRoute("engine.delegate-in", List.of(List.of(approver1Id)));
        approvalDelegationMapper.insert(ApprovalDelegation.builder()
                .fromUserId(approver1Id).toUserId(delegateId)
                .validFrom(LocalDate.now().minusDays(1)).validTo(LocalDate.now().plusDays(1))
                .build());

        ApprovalRequest req = request("engine.delegate-in");
        approvalEngineService.approve(req.getId(), delegateId, "代理承認");

        assertEquals("approved", approvalRequestMapper.selectById(req.getId()).getStatus());
        List<ApprovalAction> actions = approvalActionMapper.selectList(
                new LambdaQueryWrapper<ApprovalAction>().eq(ApprovalAction::getRequestId, req.getId()));
        assertEquals(1, actions.size());
        assertEquals(approver1Id, actions.get(0).getDelegatedFrom());
        assertEquals(delegateId, actions.get(0).getApproverUserId());
    }

    @Test
    void 代理対象種別は子表を正本として判定する() {
        String typeAllowed = "engine.delegate-type-allowed";
        insertRoute(typeAllowed, List.of(List.of(approver1Id)));
        ApprovalDelegation allowed = ApprovalDelegation.builder()
                .fromUserId(approver1Id).toUserId(delegateId)
                .validFrom(LocalDate.now().minusDays(1)).validTo(LocalDate.now().plusDays(1))
                .requestTypesJson("[\"engine.delegate-type-denied\"]")
                .build();
        approvalDelegationMapper.insert(allowed);
        approvalDelegationTypeMapper.insert(ApprovalDelegationType.builder()
                .tenantId("default").delegationId(allowed.getId()).requestType(typeAllowed).build());

        ApprovalRequest allowedRequest = request(typeAllowed);
        approvalEngineService.approve(allowedRequest.getId(), delegateId, "子表で許可");
        assertEquals("approved", approvalRequestMapper.selectById(allowedRequest.getId()).getStatus());

        String typeDenied = "engine.delegate-type-denied";
        insertRoute(typeDenied, List.of(List.of(approver1Id)));
        ApprovalDelegation denied = ApprovalDelegation.builder()
                .fromUserId(approver1Id).toUserId(delegateId)
                .validFrom(LocalDate.now().minusDays(1)).validTo(LocalDate.now().plusDays(1))
                .requestTypesJson("[\"engine.delegate-type-denied\"]")
                .build();
        approvalDelegationMapper.insert(denied);
        approvalDelegationTypeMapper.insert(ApprovalDelegationType.builder()
                .tenantId("default").delegationId(denied.getId()).requestType(typeAllowed).build());

        ApprovalRequest deniedRequest = request(typeDenied);
        assertThrows(BusinessException.class,
                () -> approvalEngineService.approve(deniedRequest.getId(), delegateId, "子表で拒否"));
    }

    @Test
    void 代理期間外は代理者が承認できない() {
        insertRoute("engine.delegate-out", List.of(List.of(approver1Id)));
        approvalDelegationMapper.insert(ApprovalDelegation.builder()
                .fromUserId(approver1Id).toUserId(delegateId)
                .validFrom(LocalDate.now().minusDays(10)).validTo(LocalDate.now().minusDays(5))
                .build());

        ApprovalRequest req = request("engine.delegate-out");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> approvalEngineService.approve(req.getId(), delegateId, "期限切れ代理"));
        assertEquals(403, ex.getCode());
    }

    @Test
    void 本人と代理の同時解決は先着1件だけが有効になる() {
        insertRoute("engine.delegate-both", List.of(List.of(approver1Id, approver2Id)));
        approvalDelegationMapper.insert(ApprovalDelegation.builder()
                .fromUserId(approver1Id).toUserId(delegateId)
                .validFrom(LocalDate.now().minusDays(1)).validTo(LocalDate.now().plusDays(1))
                .build());
        ApprovalRequest req = request("engine.delegate-both");

        approvalEngineService.approve(req.getId(), approver1Id, "本人が先着");
        approvalEngineService.approve(req.getId(), delegateId, "代理は2件目、無視される");

        long approveActionsForSlot = approvalActionMapper.selectCount(new LambdaQueryWrapper<ApprovalAction>()
                .eq(ApprovalAction::getRequestId, req.getId())
                .eq(ApprovalAction::getApproverSlotUserId, approver1Id));
        assertEquals(1, approveActionsForSlot, "本人slotへのactionは1件のみのはず（2件目はCAS失敗で無視）");
        // approver2がまだ未承認のため、並列groupは完了していない
        assertEquals("in_review", approvalRequestMapper.selectById(req.getId()).getStatus());
    }

    @Test
    void 同一slotへの二重clickは業務操作を二重実行しない() {
        insertRoute("engine.double-click", List.of(List.of(approver1Id, approver2Id)));
        ApprovalRequest req = request("engine.double-click");

        approvalEngineService.approve(req.getId(), approver1Id, "1回目");
        approvalEngineService.approve(req.getId(), approver1Id, "2回目(二重click)");

        long count = approvalActionMapper.selectCount(new LambdaQueryWrapper<ApprovalAction>()
                .eq(ApprovalAction::getRequestId, req.getId())
                .eq(ApprovalAction::getApproverUserId, approver1Id)
                .eq(ApprovalAction::getAction, "APPROVE"));
        assertEquals(1, count);
        assertEquals("in_review", approvalRequestMapper.selectById(req.getId()).getStatus());
    }

    @Test
    void 代理先が申請者の場合は自己承認として拒否される() {
        insertRoute("engine.delegate-to-applicant", List.of(List.of(approver1Id)));
        approvalDelegationMapper.insert(ApprovalDelegation.builder()
                .fromUserId(approver1Id).toUserId(applicantId)
                .validFrom(LocalDate.now().minusDays(1)).validTo(LocalDate.now().plusDays(1))
                .build());

        ApprovalRequest req = request("engine.delegate-to-applicant");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> approvalEngineService.approve(req.getId(), applicantId, "自己承認 bypass"));
        assertEquals(403, ex.getCode());
        assertEquals("error.approval.selfApproveForbidden", ex.getMessageKey());
        assertEquals(0, approvalActionMapper.selectCount(new LambdaQueryWrapper<ApprovalAction>()
                .eq(ApprovalAction::getRequestId, req.getId())));
        assertEquals("in_review", approvalRequestMapper.selectById(req.getId()).getStatus());
    }

    @Test
    void 差戻し後の再申請はroundを増分し前roundのactionを残す() throws Exception {
        String type = "engine.resubmit-round";
        Long routeId = insertRouteWithAmount(type, null, null, List.of(List.of(approver1Id)));
        String key = "engine-resubmit-key-" + System.nanoTime();
        ApprovalRequest first = request(type, key);

        approvalEngineService.returnForRevision(first.getId(), approver1Id, "修正してください");
        assertEquals("returned", approvalRequestMapper.selectById(first.getId()).getStatus());

        ApprovalRequest resubmitted = approvalEngineService.resubmit(first.getId(), applicantId,
                Map.of("k", "updated"), Map.of("k", Map.of("before", "v", "after", "updated")),
                BigDecimal.valueOf(2000));
        assertEquals("in_review", resubmitted.getStatus());
        assertEquals(2, resubmitted.getRoundNo());
        assertEquals(BigDecimal.valueOf(2000), resubmitted.getAmountSnapshot());
        RouteSnapshot afterResubmit = objectMapper.readValue(resubmitted.getRouteSnapshotJson(), RouteSnapshot.class);
        assertEquals(routeId, afterResubmit.routeId(),
                "金額帯なしrouteでは再申請後も同一routeを維持する");

        approvalEngineService.approve(first.getId(), approver1Id, "再承認");
        ApprovalRequest completed = approvalRequestMapper.selectById(first.getId());
        assertEquals("approved", completed.getStatus());
        assertNull(completed.getIdempotencyKey());

        List<ApprovalAction> actions = approvalActionMapper.selectList(
                new LambdaQueryWrapper<ApprovalAction>().eq(ApprovalAction::getRequestId, first.getId())
                        .orderByAsc(ApprovalAction::getId));
        // #793: RETURN（round1）・RESUBMIT（round1）・APPROVE（round2）の3件
        assertEquals(3, actions.size());
        assertEquals(List.of(1, 1, 2), actions.stream().map(ApprovalAction::getRoundNo).toList());
        assertEquals("RETURN", actions.get(0).getAction());
        ApprovalAction resubmitAction = actions.get(1);
        assertEquals("RESUBMIT", resubmitAction.getAction());
        assertEquals(1, resubmitAction.getRoundNo());
        assertEquals(1, resubmitAction.getStepNo());
        assertEquals("APPROVE", actions.get(2).getAction());
    }

    @Test
    void 差戻し再申請で金額帯を跨ぐとrouteSnapshotが再解決される() throws Exception {
        String type = "engine.resubmit-cross-band." + System.nanoTime();
        Long lowRouteId = insertRouteWithAmount(type, null, BigDecimal.valueOf(1000),
                List.of(List.of(approver1Id)));
        Long highRouteId = insertRouteWithAmount(type, BigDecimal.valueOf(1001), null,
                List.of(List.of(approver2Id)));

        ApprovalRequest first = approvalEngineService.request(new ApprovalRequestCommand(
                type, "TEST", 1L, 1L, applicantId, null, BigDecimal.valueOf(1000),
                Map.of("k", "v"), null, null));
        RouteSnapshot before = objectMapper.readValue(first.getRouteSnapshotJson(), RouteSnapshot.class);
        assertEquals(lowRouteId, before.routeId());

        approvalEngineService.returnForRevision(first.getId(), approver1Id, "金額を見直してください");
        ApprovalRequest resubmitted = approvalEngineService.resubmit(first.getId(), applicantId,
                Map.of("k", "higher"), null, BigDecimal.valueOf(2000));

        RouteSnapshot after = objectMapper.readValue(resubmitted.getRouteSnapshotJson(), RouteSnapshot.class);
        assertEquals(highRouteId, after.routeId());
        assertNotEquals(lowRouteId, after.routeId());
        assertTrue(after.steps().get(0).approverUserIds().contains(approver2Id));
        assertTrue(!after.steps().get(0).approverUserIds().contains(approver1Id));

        BusinessException lowBandApprover = assertThrows(BusinessException.class,
                () -> approvalEngineService.approve(first.getId(), approver1Id, "旧帯の承認者"));
        assertEquals(403, lowBandApprover.getCode());
        approvalEngineService.approve(first.getId(), approver2Id, "新帯の承認者");
        assertEquals("approved", approvalRequestMapper.selectById(first.getId()).getStatus());
    }

    @Test
    void 見積は差戻し後に編集して再申請すると最新金額帯の承認者で承認できconflictにならない() {
        // PR #353 review: 編集でversionが進んだ見積を旧target_version/旧金額で再申請していた。
        insertRouteWithAmount("quotation.submit", null, BigDecimal.valueOf(500000),
                List.of(List.of(approver1Id)));
        insertRouteWithAmount("quotation.submit", BigDecimal.valueOf(500001), null,
                List.of(List.of(approver2Id)));
        Customer customer = new Customer();
        customer.setTenantId("default");
        customer.setCompanyName("再申請テスト顧客-" + System.nanoTime());
        customerMapper.insert(customer);
        Quotation quotation = new Quotation();
        quotation.setCustomerId(customer.getId());
        quotation.setTitle("再申請テスト見積");
        quotation.setUnitPrice(BigDecimal.valueOf(400000));
        quotationService.saveWithBusinessRules(quotation);

        ApprovalRequest first = approvalTargetAdapterRegistry.request("quotation.submit", "QUOTATION",
                quotation.getId(),
                Map.of("operation", "status", "status", "提出済", "createDraft", false), applicantId);
        approvalEngineService.returnForRevision(first.getId(), approver1Id, "単価を見直してください");

        // 差戻し中は編集可能で、編集のたびにversionが進む（#325）。
        Quotation edit = quotationMapper.selectById(quotation.getId());
        edit.setUnitPrice(BigDecimal.valueOf(900000));
        quotationService.updateWithBusinessRules(edit);
        Quotation edited = quotationMapper.selectById(quotation.getId());

        // 旧payload/旧金額を回送しても、サーバーが現在値から再生成する。
        ApprovalRequest resubmitted = approvalEngineService.resubmit(first.getId(), applicantId,
                Map.of("operation", "status", "status", "提出済", "createDraft", false), null,
                BigDecimal.valueOf(400000));
        assertEquals("in_review", resubmitted.getStatus());
        assertEquals(edited.getVersion().longValue(), resubmitted.getTargetVersion());
        assertEquals(0, BigDecimal.valueOf(900000).compareTo(resubmitted.getAmountSnapshot()));

        BusinessException lowBandApprover = assertThrows(BusinessException.class,
                () -> approvalEngineService.approve(first.getId(), approver1Id, "旧帯の承認者"));
        assertEquals(403, lowBandApprover.getCode());
        approvalEngineService.approve(first.getId(), approver2Id, "再承認");
        assertEquals("approved", approvalRequestMapper.selectById(first.getId()).getStatus());
        assertEquals("提出済", quotationMapper.selectById(quotation.getId()).getStatus());
    }

    @Test
    void 終端遷移でidempotencyKeyをclearして同一操作を再申請できる() {
        String type = "engine.idempotency-terminal";
        insertRoute(type, List.of(List.of(approver1Id)));

        String rejectedKey = "engine-rejected-key-" + System.nanoTime();
        ApprovalRequest rejected = request(type, rejectedKey);
        approvalEngineService.reject(rejected.getId(), approver1Id, "却下");
        assertNull(approvalRequestMapper.selectById(rejected.getId()).getIdempotencyKey());
        ApprovalRequest afterReject = request(type, rejectedKey);
        assertNotEquals(rejected.getId(), afterReject.getId());

        String approvedKey = "engine-approved-key-" + System.nanoTime();
        ApprovalRequest approved = request(type, approvedKey);
        approvalEngineService.approve(approved.getId(), approver1Id, "承認");
        assertNull(approvalRequestMapper.selectById(approved.getId()).getIdempotencyKey());
        ApprovalRequest afterApprove = request(type, approvedKey);
        assertNotEquals(approved.getId(), afterApprove.getId());

        String withdrawnKey = "engine-withdrawn-key-" + System.nanoTime();
        ApprovalRequest withdrawn = request(type, withdrawnKey);
        approvalEngineService.withdraw(withdrawn.getId(), applicantId, "取下げ");
        assertNull(approvalRequestMapper.selectById(withdrawn.getId()).getIdempotencyKey());
        ApprovalRequest afterWithdraw = request(type, withdrawnKey);
        assertNotEquals(withdrawn.getId(), afterWithdraw.getId());
    }

    @Test
    void 終端到達後の再承認は状態不正として拒否される() {
        insertRoute("engine.post-terminal", List.of(List.of(approver1Id)));
        ApprovalRequest req = request("engine.post-terminal");
        approvalEngineService.approve(req.getId(), approver1Id, "承認");

        assertThrows(BusinessException.class, () -> approvalEngineService.approve(req.getId(), approver1Id, "再承認"));
    }

    @Test
    void request行のversionCASは古いversionでは0件更新になる() {
        insertRoute("engine.cas", List.of(List.of(approver1Id)));
        ApprovalRequest req = request("engine.cas");
        int staleVersionRows = 0;
        int fresh = approvalRequestMapper.selectById(req.getId()).getVersion();
        // 別transactionが先にversionを進めた状況を模す
        approvalRequestMapper.update(null, new UpdateWrapper<ApprovalRequest>()
                .eq("id", req.getId()).set("version", fresh + 1));
        // 古いversionを条件にしたCAS更新は0件のはず
        staleVersionRows = approvalRequestMapper.update(null, new UpdateWrapper<ApprovalRequest>()
                .eq("id", req.getId()).eq("version", fresh)
                .set("status", "approved").set("version", fresh + 1));
        assertEquals(0, staleVersionRows);
    }

    @Test
    void 取下げはコメント付きで履歴に記録される() {
        // #326: 承認/却下と同様にWITHDRAW actionが残り、入力コメントが保存されること。
        insertRoute("engine.withdraw-history", List.of(List.of(approver1Id)));
        ApprovalRequest req = request("engine.withdraw-history");

        approvalEngineService.withdraw(req.getId(), applicantId, "QA4 テストの取下げ");

        assertEquals("withdrawn", approvalRequestMapper.selectById(req.getId()).getStatus());
        List<ApprovalAction> actions = approvalActionMapper.selectList(new LambdaQueryWrapper<ApprovalAction>()
                .eq(ApprovalAction::getRequestId, req.getId()));
        assertEquals(1, actions.size());
        ApprovalAction action = actions.get(0);
        assertEquals("WITHDRAW", action.getAction());
        assertEquals(applicantId, action.getApproverUserId());
        assertEquals(applicantId, action.getApproverSlotUserId());
        assertEquals("QA4 テストの取下げ", action.getComment());
        assertEquals(req.getCurrentStep(), action.getStepNo());
        assertTrue(action.getActedAt() != null);
    }

    @Test
    void 差戻し後の取下げも履歴に記録される() {
        insertRoute("engine.withdraw-after-return", List.of(List.of(approver1Id)));
        ApprovalRequest req = request("engine.withdraw-after-return");
        approvalEngineService.returnForRevision(req.getId(), approver1Id, "見直してください");

        approvalEngineService.withdraw(req.getId(), applicantId, "やめます");

        List<ApprovalAction> actions = approvalActionMapper.selectList(new LambdaQueryWrapper<ApprovalAction>()
                .eq(ApprovalAction::getRequestId, req.getId())
                .orderByAsc(ApprovalAction::getId));
        assertEquals(2, actions.size());
        assertEquals("RETURN", actions.get(0).getAction());
        assertEquals("WITHDRAW", actions.get(1).getAction());
        assertEquals("やめます", actions.get(1).getComment());
    }
}
