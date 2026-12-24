package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.approval.ApprovalDelegationRequest;
import com.ses.dto.approval.ApprovalRoutePreviewRequest;
import com.ses.dto.approval.ApprovalRouteSaveRequest;
import com.ses.dto.approval.ApprovalRouteStepRequest;
import com.ses.dto.approval.ApprovalRouteView;
import com.ses.dto.approval.ApprovalResponsibilitySaveRequest;
import com.ses.dto.approval.ApprovalResponsibilityView;
import com.ses.entity.ApprovalDelegation;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.PermissionGroup;
import com.ses.entity.SysUser;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalDelegationTypeMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.ApprovalRouteMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.approval.ApprovalAdministrationService;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalRequestCommand;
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
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ApprovalAdministrationServiceTest {
    @Autowired ApprovalAdministrationService administrationService;
    @Autowired ApprovalEngineService approvalEngineService;
    @Autowired ApprovalRequestMapper requestMapper;
    @Autowired ApprovalRouteMapper routeMapper;
    @Autowired ApprovalDelegationMapper delegationMapper;
    @Autowired ApprovalDelegationTypeMapper delegationTypeMapper;
    @Autowired SysUserMapper userMapper;
    @Autowired PermissionGroupMapper permissionGroupMapper;
    @Autowired com.ses.mapper.OrganizationUnitMapper organizationUnitMapper;

    private Long applicantId;
    private Long approver1Id;
    private Long approver2Id;
    private Long delegateId;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        applicantId = insertUser("a2-applicant");
        approver1Id = insertUser("a2-approver1");
        approver2Id = insertUser("a2-approver2");
        delegateId = insertUser("a2-delegate");
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    private Long insertUser(String prefix) {
        SysUser user = SysUser.builder().username(prefix + "-" + System.nanoTime()).password("x")
                .realName(prefix).role("管理者").status(1).build();
        userMapper.insert(user);
        return user.getId();
    }

    private ApprovalRouteSaveRequest route(String type, Long routeId, Long approver, LocalDate from) {
        return new ApprovalRouteSaveRequest(routeId, type, null, null, null, from, null,
                List.of(new ApprovalRouteStepRequest(1, 1, "USER", String.valueOf(approver), null)));
    }

    /** 実在する申請種別は他テストと共有されるため、一意の金額帯でルートを隔離する。 */
    private BigDecimal uniqueBandMin() {
        return BigDecimal.valueOf(700_000_000L + Math.floorMod(System.nanoTime(), 200_000_000L));
    }

    private ApprovalRouteSaveRequest routeInBand(String type, Long routeId, Long approver, LocalDate from,
                                                 BigDecimal bandMin) {
        return new ApprovalRouteSaveRequest(routeId, type, null, bandMin, bandMin.add(BigDecimal.valueOf(1000)),
                from, null,
                List.of(new ApprovalRouteStepRequest(1, 1, "USER", String.valueOf(approver), null)));
    }

    @Test
    void route改版は旧行とsnapshotを変更せずversionを増やす() {
        String type = "bp_bank_account.change";
        BigDecimal bandMin = uniqueBandMin();
        ApprovalRouteView first = administrationService.createRouteVersion(routeInBand(type, null, approver1Id, LocalDate.now(), bandMin), applicantId);
        ApprovalRouteView second = administrationService.createRouteVersion(routeInBand(type, first.id(), approver2Id, LocalDate.now(), bandMin), applicantId);
        assertEquals(1, first.versionNo());
        assertEquals(2, second.versionNo());
        assertNotEquals(first.id(), second.id());
        ApprovalRequest request = approvalEngineService.request(new ApprovalRequestCommand(type, "TEST", 1L, 1L,
                applicantId, null, bandMin.add(BigDecimal.ONE), Map.of("v", 1), null, null));
        assertTrue(request.getRouteSnapshotJson().contains(String.valueOf(approver2Id)));
        String snapshot = request.getRouteSnapshotJson();
        administrationService.createRouteVersion(routeInBand(type, second.id(), approver1Id, LocalDate.now().plusDays(1), bandMin), applicantId);
        assertEquals(snapshot, requestMapper.selectById(request.getId()).getRouteSnapshotJson());
    }

    @Test
    void 対象ルート指定でロール条件を変えると新バージョンになり旧ルートの適用が閉じる() {
        String type = "lifecycle.waive";
        BigDecimal bandMin = uniqueBandMin();
        ApprovalRouteSaveRequest first = new ApprovalRouteSaveRequest(null, type, null, bandMin,
                bandMin.add(BigDecimal.valueOf(1000)), LocalDate.now().minusDays(10), null, "営業",
                List.of(new ApprovalRouteStepRequest(1, 1, "USER", String.valueOf(approver1Id), null)));
        ApprovalRouteView base = administrationService.createRouteVersion(first, applicantId);

        ApprovalRouteSaveRequest changed = new ApprovalRouteSaveRequest(base.id(), type, null, bandMin,
                bandMin.add(BigDecimal.valueOf(1000)), LocalDate.now(), null, "管理者",
                List.of(new ApprovalRouteStepRequest(1, 1, "USER", String.valueOf(approver2Id), null)));
        ApprovalRouteView second = administrationService.createRouteVersion(changed, applicantId);

        assertEquals(2, second.versionNo());
        assertEquals(LocalDate.now().minusDays(1), routeMapper.selectById(base.id()).getValidTo());

        // 申請者（管理者）は新条件の新バージョンで解決される
        ApprovalRequest request = approvalEngineService.request(new ApprovalRequestCommand(type, "TEST", 1L, 1L,
                applicantId, null, bandMin.add(BigDecimal.ONE), Map.of(), null, null));
        assertTrue(request.getRouteSnapshotJson().contains(String.valueOf(second.id())));
        assertTrue(request.getRouteSnapshotJson().contains(String.valueOf(approver2Id)));

        // 旧条件（営業）の申請者は、閉じられた旧ルートでは解決されず申請できない
        SysUser sales = SysUser.builder().username("a2-sales-" + System.nanoTime()).password("x")
                .realName("営業申請者").role("営業").status(1).build();
        userMapper.insert(sales);
        assertThrows(BusinessException.class, () -> approvalEngineService.request(
                new ApprovalRequestCommand(type, "TEST", 2L, 1L,
                        sales.getId(), null, bandMin.add(BigDecimal.ONE), Map.of(), null, null)));
    }

    @Test
    void 対象ルート指定で金額帯を変えると旧条件の全版が閉じ版番号は対象より大きくなる() {
        String type = "lifecycle.exception";
        BigDecimal bandMin = uniqueBandMin();
        BigDecimal changedBandMin = bandMin.add(BigDecimal.valueOf(2000));
        // 変更先の条件を持つ別ルートが既にあっても、その版番号以下にはならない
        administrationService.createRouteVersion(routeInBand(type, null, approver1Id,
                LocalDate.now().minusDays(10), changedBandMin), applicantId);
        ApprovalRouteView base = administrationService.createRouteVersion(
                routeInBand(type, null, approver1Id, LocalDate.now().minusDays(10), bandMin), applicantId);
        ApprovalRouteView baseV2 = administrationService.createRouteVersion(
                routeInBand(type, base.id(), approver1Id, LocalDate.now().minusDays(5), bandMin), applicantId);
        assertEquals(2, baseV2.versionNo());
        // 条件不変の改版では旧行の適用終了日は閉じない（従来どおり版番号で優先される）
        assertNull(routeMapper.selectById(base.id()).getValidTo());

        ApprovalRouteView changed = administrationService.createRouteVersion(new ApprovalRouteSaveRequest(
                baseV2.id(), type, null, new BigDecimal(changedBandMin + ".00"),
                changedBandMin.add(BigDecimal.valueOf(1000)), LocalDate.now().plusDays(1), null, null,
                List.of(new ApprovalRouteStepRequest(1, 1, "USER", String.valueOf(approver2Id), null))), applicantId);

        assertEquals(3, changed.versionNo());
        // 旧条件の v1・v2 とも新版適用開始日の前日で閉じ、古い版が復活しない
        assertEquals(LocalDate.now(), routeMapper.selectById(base.id()).getValidTo());
        assertEquals(LocalDate.now(), routeMapper.selectById(baseV2.id()).getValidTo());
    }

    @Test
    void approverPreviewは指定asOfのversionと解決済み承認者を返す() {
        String type = "staffing.overallocation";
        BigDecimal bandMin = uniqueBandMin();
        ApprovalRouteView route = administrationService.createRouteVersion(routeInBand(type, null, approver1Id, LocalDate.now(), bandMin), applicantId);
        var preview = administrationService.preview(new ApprovalRoutePreviewRequest(type, null, bandMin.add(BigDecimal.ONE),
                applicantId, LocalDate.now()));
        assertEquals(route.id(), preview.routeId());
        assertEquals(List.of(approver1Id), preview.steps().get(0).resolvedApproverUserIds());
    }

    @Test
    void 代理期間が申請後に開始すると実行時点で承認可能になる() {
        String type = "acceptance.cancel";
        BigDecimal bandMin = uniqueBandMin();
        // 実在種別では最終承認で対象adapterが動くため、代理承認は1段目で止まる2段ルートで検証する
        administrationService.createRouteVersion(new ApprovalRouteSaveRequest(null, type, null, bandMin,
                bandMin.add(BigDecimal.valueOf(1000)), LocalDate.now(), null, null,
                List.of(new ApprovalRouteStepRequest(1, 1, "USER", String.valueOf(approver1Id), null),
                        new ApprovalRouteStepRequest(2, 1, "USER", String.valueOf(approver2Id), null))), applicantId);
        ApprovalDelegation delegation = ApprovalDelegation.builder().fromUserId(approver1Id).toUserId(delegateId)
                .validFrom(LocalDate.now().plusDays(1)).validTo(LocalDate.now().plusDays(3)).reason("休暇").build();
        delegationMapper.insert(delegation);
        ApprovalRequest request = approvalEngineService.request(new ApprovalRequestCommand(type, "TEST", 1L, 1L,
                applicantId, null, bandMin.add(BigDecimal.ONE), Map.of(), null, null));
        assertThrows(BusinessException.class, () -> approvalEngineService.approve(request.getId(), delegateId, "早すぎる"));
        delegationMapper.update(null, new UpdateWrapper<ApprovalDelegation>().eq("id", delegation.getId())
                .set("valid_from", LocalDate.now()));
        approvalEngineService.approve(request.getId(), delegateId, "開始後");
        assertEquals("in_review", requestMapper.selectById(request.getId()).getStatus());
        assertEquals(2, requestMapper.selectById(request.getId()).getCurrentStep());
    }

    @Test
    void 代理期間が申請後に終了すると実行時点で拒否される() {
        String type = "order.conditionDiff";
        BigDecimal bandMin = uniqueBandMin();
        administrationService.createRouteVersion(routeInBand(type, null, approver1Id, LocalDate.now(), bandMin), applicantId);
        ApprovalDelegation delegation = ApprovalDelegation.builder().fromUserId(approver1Id).toUserId(delegateId)
                .validFrom(LocalDate.now().minusDays(3)).validTo(LocalDate.now().plusDays(1)).reason("期間終了確認").build();
        delegationMapper.insert(delegation);
        ApprovalRequest request = approvalEngineService.request(new ApprovalRequestCommand(type, "TEST", 1L, 1L,
                applicantId, null, bandMin.add(BigDecimal.ONE), Map.of(), null, null));
        delegationMapper.update(null, new UpdateWrapper<ApprovalDelegation>().eq("id", delegation.getId())
                .set("valid_to", LocalDate.now().minusDays(1)));
        assertThrows(BusinessException.class, () -> approvalEngineService.approve(request.getId(), delegateId, "終了後"));
    }

    @Test
    void 代理登録は対象種別理由承認者を監査表示できる() {
        var created = administrationService.createDelegation(new ApprovalDelegationRequest(approver1Id, delegateId,
                LocalDate.now(), null, List.of("contract.activate"), "長期休暇"), applicantId);
        assertEquals(approver1Id, created.fromUserId());
        assertEquals(delegateId, created.toUserId());
        assertEquals(List.of("contract.activate"), created.requestTypes());
        assertEquals(List.of("contract.activate"), delegationTypeMapper.selectRequestTypes(created.id()));
        assertEquals("長期休暇", created.reason());
        assertEquals(applicantId, created.approvedBy());
        // #531: 承認者は数値IDではなく氏名で表示する。
        assertEquals("a2-applicant", created.approvedByName());
        assertTrue(administrationService.listDelegations().stream()
                .anyMatch(row -> row.id().equals(created.id()) && "a2-applicant".equals(row.approvedByName())));

        administrationService.deleteDelegation(created.id());
        assertTrue(delegationTypeMapper.selectRequestTypes(created.id()).isEmpty());
        assertNull(delegationMapper.selectById(created.id()));
    }

    @Test
    void route管理は申請者role条件とpermission_groupを保存する() {
        PermissionGroup group = new PermissionGroup();
        group.setTenantId("default");
        group.setGroupKey("admin-approval-group-" + System.nanoTime());
        group.setGroupName("承認group");
        group.setEnabled(1);
        permissionGroupMapper.insert(group);

        String type = "profile.change";
        ApprovalRouteSaveRequest request = new ApprovalRouteSaveRequest(null, type, null, null, null,
                LocalDate.now(), null, "営業",
                List.of(new ApprovalRouteStepRequest(1, 1, "PERMISSION_GROUP", group.getGroupKey(), null)));
        ApprovalRouteView created = administrationService.createRouteVersion(request, applicantId);

        assertEquals("営業", created.applicantRoleCondition());
        assertEquals("PERMISSION_GROUP", created.steps().get(0).approverType());
        assertEquals(group.getGroupKey(), created.steps().get(0).approverValue());
    }

    @Test
    void 申請者roleで選択されたrouteが申請snapshotに固定される() {
        String type = "skill.change";
        BigDecimal bandMin = uniqueBandMin();
        ApprovalRouteSaveRequest request = new ApprovalRouteSaveRequest(null, type, null, bandMin,
                bandMin.add(BigDecimal.valueOf(1000)), LocalDate.now(), null, "管理者",
                List.of(new ApprovalRouteStepRequest(1, 1, "USER", String.valueOf(approver1Id), null)));
        ApprovalRouteView route = administrationService.createRouteVersion(request, applicantId);
        ApprovalRequest approval = approvalEngineService.request(new ApprovalRequestCommand(type, "TEST", 1L, 1L,
                applicantId, null, bandMin.add(BigDecimal.ONE), Map.of("role", "管理者"), null, null));

        assertTrue(approval.getRouteSnapshotJson().contains(String.valueOf(route.id())));
        assertTrue(approval.getRouteSnapshotJson().contains(String.valueOf(approver1Id)));
    }

    @Test
    void 財務責任者assignmentは期間付きで登録表示削除できる() {
        ApprovalResponsibilitySaveRequest request = new ApprovalResponsibilitySaveRequest(
                "FINANCE_MANAGER", null, approver1Id, LocalDate.now(), null);
        ApprovalResponsibilityView created = administrationService.createResponsibility(request, applicantId);

        assertEquals("FINANCE_MANAGER", created.responsibilityType());
        assertEquals(approver1Id, created.userId());
        assertTrue(administrationService.listResponsibilities(LocalDate.now()).stream()
                .anyMatch(row -> row.id().equals(created.id())));

        administrationService.deleteResponsibility(created.id());
        assertTrue(administrationService.listResponsibilities(LocalDate.now()).stream()
                .noneMatch(row -> row.id().equals(created.id())));
    }

    @Test
    void 責任者一覧は組織IDではなく組織名を返す() {
        // #531: 責任者一覧の組織列が組織IDのまま表示されていた。
        com.ses.entity.OrganizationUnit organization = com.ses.entity.OrganizationUnit.builder()
                .tenantId(1L).code("QA531-" + System.nanoTime()).name("QA531営業部")
                .type("部").validFrom(LocalDate.now().minusDays(1)).status("有効").version(0).build();
        organizationUnitMapper.insert(organization);
        ApprovalResponsibilityView created = administrationService.createResponsibility(
                new ApprovalResponsibilitySaveRequest("ORGANIZATION_MANAGER", organization.getId(), approver1Id,
                        LocalDate.now(), null), applicantId);

        assertEquals("QA531営業部", created.organizationName());
        assertTrue(administrationService.listResponsibilities(LocalDate.now()).stream()
                .anyMatch(row -> row.id().equals(created.id()) && "QA531営業部".equals(row.organizationName())));
        ApprovalResponsibilityView companyWide = administrationService.createResponsibility(
                new ApprovalResponsibilitySaveRequest("FINANCE_MANAGER", null, approver2Id, LocalDate.now(), null),
                applicantId);
        assertNull(companyWide.organizationName());
    }

    @Test
    void 数値でないtenantでもtenant_idを持つ組織で責任者とルートを保存でき組織名も出る() {
        // 組織はtenantに依存しない（V195・計画 §2.6）。m_organization_unit.tenant_id は
        // nullable BIGINT の将来列で、文字列tenantを数値へ変換して照合してはいけない。
        // 変換していた頃は "default" 以外の非数値tenantで、tenant_id を持つ組織が
        // すべて名前なし・保存時404になっていた（PR #614 review）。
        String tenant = "acme-" + System.nanoTime();
        AccountingTenantContextHolder.setTenantId(tenant);
        SysUser tenantUser = SysUser.builder().tenantId(tenant)
                .username("a2-acme-" + System.nanoTime()).password("x")
                .realName("非数値tenant管理者").role("管理者").status(1).build();
        userMapper.insert(tenantUser);
        com.ses.entity.OrganizationUnit organization = com.ses.entity.OrganizationUnit.builder()
                .tenantId(999L).code("QA-ACME-" + System.nanoTime()).name("非数値tenant営業部")
                .type("部").validFrom(LocalDate.now().minusDays(1)).status("有効").version(0).build();
        organizationUnitMapper.insert(organization);

        ApprovalResponsibilityView created = administrationService.createResponsibility(
                new ApprovalResponsibilitySaveRequest("ORGANIZATION_MANAGER", organization.getId(),
                        tenantUser.getId(), LocalDate.now(), null), tenantUser.getId());
        assertEquals("非数値tenant営業部", created.organizationName());
        assertTrue(administrationService.listResponsibilities(LocalDate.now()).stream()
                .anyMatch(row -> row.id().equals(created.id())
                        && "非数値tenant営業部".equals(row.organizationName())));

        ApprovalRouteView route = administrationService.createRouteVersion(
                new ApprovalRouteSaveRequest(null, "contract.activate", organization.getId(),
                        null, null, LocalDate.now(), null,
                        List.of(new ApprovalRouteStepRequest(1, 1, "USER",
                                String.valueOf(tenantUser.getId()), null))),
                tenantUser.getId());
        assertEquals(organization.getId(), route.organizationId());

        // tenantで絞らなくても、存在しない組織の404はルート・責任者とも残る
        assertBusinessFailure(() -> administrationService.createRouteVersion(
                        new ApprovalRouteSaveRequest(null, "contract.activate", 999999999L,
                                null, null, LocalDate.now(), null,
                                List.of(new ApprovalRouteStepRequest(1, 1, "USER",
                                        String.valueOf(tenantUser.getId()), null))),
                        tenantUser.getId()),
                404, "error.approval.organizationNotFound");
        assertBusinessFailure(() -> administrationService.createResponsibility(
                        new ApprovalResponsibilitySaveRequest("ORGANIZATION_MANAGER", 999999999L,
                                tenantUser.getId(), LocalDate.now(), null), tenantUser.getId()),
                404, "error.approval.organizationNotFound");
    }

    @Test
    void routeの固定USERに非数値を指定すると登録を拒否する() {
        String type = "career.change";
        ApprovalRouteSaveRequest request = new ApprovalRouteSaveRequest(null, type, null, null, null,
                LocalDate.now(), null,
                List.of(new ApprovalRouteStepRequest(1, 1, "USER", "not-a-user-id", null)));
        assertThrows(BusinessException.class, () -> administrationService.createRouteVersion(request, applicantId));
    }

    @Test
    void 代理の逆期間は登録を拒否する() {
        ApprovalDelegationRequest request = new ApprovalDelegationRequest(approver1Id, delegateId,
                LocalDate.now(), LocalDate.now().minusDays(1), List.of("contract.activate"), "期間不正");
        assertThrows(BusinessException.class, () -> administrationService.createDelegation(request, applicantId));
    }

    @Test
    void 管理routeの不正approver_typeと逆期間を拒否する() {
        String invalidType = "invoice.void";
        ApprovalRouteSaveRequest invalidTypeRequest = new ApprovalRouteSaveRequest(
                null, invalidType, null, null, null, LocalDate.now(), null,
                List.of(new ApprovalRouteStepRequest(1, 1, "UNKNOWN", null, null)));
        assertBusinessFailure(() -> administrationService.createRouteVersion(invalidTypeRequest, applicantId),
                400, "error.approval.approverType");

        String reversePeriod = "invoice.status";
        ApprovalRouteSaveRequest reversePeriodRequest = new ApprovalRouteSaveRequest(
                null, reversePeriod, null, null, null, LocalDate.now(), LocalDate.now().minusDays(1),
                List.of(new ApprovalRouteStepRequest(1, 1, "USER", String.valueOf(approver1Id), null)));
        assertBusinessFailure(() -> administrationService.createRouteVersion(reversePeriodRequest, applicantId),
                400, "error.approval.routePeriod");
    }

    @Test
    void 管理responsibilityの不正typeと逆期間を拒否する() {
        assertBusinessFailure(() -> administrationService.createResponsibility(
                        new ApprovalResponsibilitySaveRequest("UNKNOWN", null, approver1Id,
                                LocalDate.now(), null), applicantId),
                400, "error.approval.responsibilityType");
        assertBusinessFailure(() -> administrationService.createResponsibility(
                        new ApprovalResponsibilitySaveRequest("FINANCE_MANAGER", null, approver1Id,
                                LocalDate.now(), LocalDate.now().minusDays(1)), applicantId),
                400, "error.approval.responsibilityPeriod");
    }

    @Test
    void 管理responsibilityの不存在組織と無効userを拒否する() {
        assertBusinessFailure(() -> administrationService.createResponsibility(
                        new ApprovalResponsibilitySaveRequest("ORGANIZATION_MANAGER", 999999999L,
                                approver1Id, LocalDate.now(), null), applicantId),
                404, "error.approval.organizationNotFound");
        assertBusinessFailure(() -> administrationService.createResponsibility(
                        new ApprovalResponsibilitySaveRequest("FINANCE_MANAGER", null, 999999999L,
                                LocalDate.now(), null), applicantId),
                400, "error.approval.userInvalid");
    }

    @Test
    void 存在しない申請種別とロール条件はルート登録を拒否する() {
        assertBusinessFailure(() -> administrationService.createRouteVersion(
                        route("qa4.test", null, approver1Id, LocalDate.now()), applicantId),
                400, "error.approval.requestTypeInvalid");
        ApprovalRouteSaveRequest unknownRole = new ApprovalRouteSaveRequest(null, "quotation.submit", null,
                null, null, LocalDate.now(), null, "QA4ロール",
                List.of(new ApprovalRouteStepRequest(1, 1, "USER", String.valueOf(approver1Id), null)));
        assertBusinessFailure(() -> administrationService.createRouteVersion(unknownRole, applicantId),
                400, "error.approval.applicantRoleInvalid");
        ApprovalRouteSaveRequest unknownApproverRole = new ApprovalRouteSaveRequest(null, "quotation.submit",
                null, null, null, LocalDate.now(), null, null,
                List.of(new ApprovalRouteStepRequest(1, 1, "ROLE", "QA4ロール", null)));
        assertBusinessFailure(() -> administrationService.createRouteVersion(unknownApproverRole, applicantId),
                400, "error.approval.applicantRoleInvalid");
    }

    @Test
    void 申請種別の選択肢は実在する種別だけを返し代理の不正種別も拒否する() {
        List<String> types = administrationService.listRequestTypes();
        assertTrue(types.contains("quotation.submit"));
        assertTrue(types.contains("LIFECYCLE_EXCEPTION"));
        assertTrue(!types.contains("qa4.test"));
        assertBusinessFailure(() -> administrationService.createDelegation(new ApprovalDelegationRequest(
                        approver1Id, delegateId, LocalDate.now(), null, List.of("qa4.test"), "休暇"), applicantId),
                400, "error.approval.requestTypeInvalid");
    }

    @Test
    void 条件変更時に将来適用版は閉じずvalidToがvalidFromより前にならない() {
        String type = "quotation.submit";
        BigDecimal bandMin = uniqueBandMin();
        ApprovalRouteView base = administrationService.createRouteVersion(
                routeInBand(type, null, approver1Id, LocalDate.now().minusDays(10), bandMin), applicantId);
        // 旧条件の将来適用版（新版開始日より後に始まる）
        ApprovalRouteView future = administrationService.createRouteVersion(
                routeInBand(type, base.id(), approver1Id, LocalDate.now().plusDays(10), bandMin), applicantId);

        BigDecimal changedBandMin = bandMin.add(BigDecimal.valueOf(2000));
        administrationService.createRouteVersion(
                routeInBand(type, base.id(), approver2Id, LocalDate.now().plusDays(5), changedBandMin), applicantId);

        // 現行版は新版開始日の前日で閉じるが、将来版は閉じない（valid_to < valid_from を作らない）
        assertEquals(LocalDate.now().plusDays(4), routeMapper.selectById(base.id()).getValidTo());
        assertNull(routeMapper.selectById(future.id()).getValidTo());
    }

    @Test
    void 失効版を起点にした条件変更は現行版を閉じず400になる() {
        String type = "quotation.accept";
        BigDecimal bandMin = uniqueBandMin();
        // 失効済みの旧版と、同じ旧条件で現在有効な版
        ApprovalRouteView expired = administrationService.createRouteVersion(new ApprovalRouteSaveRequest(
                null, type, null, bandMin, bandMin.add(BigDecimal.valueOf(1000)),
                LocalDate.now().minusDays(20), LocalDate.now().minusDays(1), null,
                List.of(new ApprovalRouteStepRequest(1, 1, "USER", String.valueOf(approver1Id), null))), applicantId);
        ApprovalRouteView current = administrationService.createRouteVersion(
                routeInBand(type, null, approver1Id, LocalDate.now().minusDays(5), bandMin), applicantId);

        BigDecimal changedBandMin = bandMin.add(BigDecimal.valueOf(2000));
        assertBusinessFailure(() -> administrationService.createRouteVersion(
                        routeInBand(type, expired.id(), approver2Id, LocalDate.now(), changedBandMin), applicantId),
                400, "error.approval.routeBaseNotCurrent");
        // 現行版は黙って閉じられていない
        assertNull(routeMapper.selectById(current.id()).getValidTo());
    }

    @Test
    void 将来版を起点にした条件変更は400になり条件不変の改版は許可される() {
        String type = "quotation.status";
        BigDecimal bandMin = uniqueBandMin();
        ApprovalRouteView future = administrationService.createRouteVersion(
                routeInBand(type, null, approver1Id, LocalDate.now().plusDays(10), bandMin), applicantId);

        BigDecimal changedBandMin = bandMin.add(BigDecimal.valueOf(2000));
        assertBusinessFailure(() -> administrationService.createRouteVersion(
                        routeInBand(type, future.id(), approver2Id, LocalDate.now().plusDays(10), changedBandMin), applicantId),
                400, "error.approval.routeBaseNotCurrent");
        // 条件不変なら将来版起点の改版は従来どおりできる
        ApprovalRouteView revised = administrationService.createRouteVersion(
                routeInBand(type, future.id(), approver2Id, LocalDate.now().plusDays(10), bandMin), applicantId);
        assertEquals(future.versionNo() + 1, revised.versionNo());
    }

    @Test
    void approverValueはtrimして保存され表示も正規化される() {
        String type = "contract.activate";
        BigDecimal bandMin = uniqueBandMin();
        ApprovalRouteView created = administrationService.createRouteVersion(new ApprovalRouteSaveRequest(
                null, type, null, bandMin, bandMin.add(BigDecimal.valueOf(1000)), LocalDate.now(), null, null,
                List.of(new ApprovalRouteStepRequest(1, 1, "ROLE", "  管理者  ", null),
                        new ApprovalRouteStepRequest(2, 1, "USER", "  " + approver1Id + "  ", null))), applicantId);

        assertEquals("管理者", created.steps().get(0).approverValue());
        assertEquals(String.valueOf(approver1Id), created.steps().get(1).approverValue());
        // DBから読み直した表示用viewも正規化値
        ApprovalRouteView listed = administrationService.listRoutes(null).stream()
                .filter(r -> r.id().equals(created.id())).findFirst().orElseThrow();
        assertEquals("管理者", listed.steps().get(0).approverValue());
        assertEquals(String.valueOf(approver1Id), listed.steps().get(1).approverValue());
    }

    @Test
    void 終了日つき改版は旧無期限版を閉じ終了後は復活しない() {
        String type = "expense.request";
        BigDecimal bandMin = uniqueBandMin();
        LocalDate today = LocalDate.now();
        ApprovalRouteView first = administrationService.createRouteVersion(
                routeInBand(type, null, approver1Id, today.minusDays(30), bandMin), applicantId);
        // 同条件で開始日が新版以後の旧版（将来版）は、期間を反転させず無効化される
        ApprovalRouteView futureOld = administrationService.createRouteVersion(
                routeInBand(type, first.id(), approver1Id, today.plusDays(5), bandMin), applicantId);

        ApprovalRouteView bounded = administrationService.createRouteVersion(new ApprovalRouteSaveRequest(
                first.id(), type, null, bandMin, bandMin.add(BigDecimal.valueOf(1000)),
                today, today.plusDays(10), null,
                List.of(new ApprovalRouteStepRequest(1, 1, "USER", String.valueOf(approver2Id), null))), applicantId);

        assertEquals(today.minusDays(1), routeMapper.selectById(first.id()).getValidTo(),
                "旧無期限版は新版開始日の前日で閉じる");
        assertEquals(0, routeMapper.selectById(futureOld.id()).getActiveFlag(),
                "新版期間内に始まる旧版は無効化される");
        assertEquals(bounded.id(), administrationService.preview(new ApprovalRoutePreviewRequest(
                type, null, bandMin.add(BigDecimal.ONE), applicantId, today.plusDays(10))).routeId());
        // 終了日の翌日は旧版が復活せず、解決できない
        assertThrows(BusinessException.class, () -> administrationService.preview(
                new ApprovalRoutePreviewRequest(type, null, bandMin.add(BigDecimal.ONE),
                        applicantId, today.plusDays(11))));
    }

    @Test
    void ルート無効化は解決対象から外し冪等で不存在は404() {
        String type = "invoice.send";
        BigDecimal bandMin = uniqueBandMin();
        ApprovalRouteView route = administrationService.createRouteVersion(
                routeInBand(type, null, approver1Id, LocalDate.now().minusDays(1), bandMin), applicantId);
        assertEquals(route.id(), administrationService.preview(new ApprovalRoutePreviewRequest(
                type, null, bandMin.add(BigDecimal.ONE), applicantId, LocalDate.now())).routeId());

        administrationService.deactivateRoute(route.id());
        assertEquals(0, routeMapper.selectById(route.id()).getActiveFlag());
        assertThrows(BusinessException.class, () -> administrationService.preview(
                new ApprovalRoutePreviewRequest(type, null, bandMin.add(BigDecimal.ONE),
                        applicantId, LocalDate.now())));
        // 履歴は一覧に残り、再実行しても変わらない
        assertTrue(administrationService.listRoutes(null).stream()
                .anyMatch(r -> r.id().equals(route.id()) && Integer.valueOf(0).equals(r.activeFlag())));
        administrationService.deactivateRoute(route.id());
        assertBusinessFailure(() -> administrationService.deactivateRoute(999999999L),
                404, "error.approval.routeNotFound");
    }

    private void assertBusinessFailure(Runnable action, int expectedCode, String expectedMessageKey) {
        BusinessException exception = assertThrows(BusinessException.class, action::run);
        assertEquals(expectedCode, exception.getCode());
        assertEquals(expectedMessageKey, exception.getMessageKey());
    }
}
