package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.dto.asset.OffboardingClearanceResultDto;
import com.ses.entity.Asset;
import com.ses.entity.AssetAssignment;
import com.ses.entity.AssetInventoryItem;
import com.ses.entity.AssetInventoryRun;
import com.ses.entity.ExternalAccountSystem;
import com.ses.entity.LicensePlan;
import com.ses.entity.LifecycleCase;
import com.ses.entity.Proposal;
import com.ses.mapper.AssetAssignmentMapper;
import com.ses.mapper.AssetInventoryItemMapper;
import com.ses.mapper.AssetInventoryRunMapper;
import com.ses.mapper.AssetMapper;
import com.ses.mapper.AssetOffboardingWaiverMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.AttendanceScopeMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExternalAccountReferenceMapper;
import com.ses.mapper.ExternalAccountSystemMapper;
import com.ses.mapper.LicenseAssignmentMapper;
import com.ses.mapper.LicensePlanMapper;
import com.ses.mapper.LifecycleCaseMapper;
import com.ses.mapper.LifecycleTaskMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AssetAssignmentService;
import com.ses.service.AssetEventService;
import com.ses.service.ExternalAccountRevocationOutbox;
import com.ses.service.ExternalAccountRevokeConfirmationService;
import com.ses.service.ExternalAccountService;
import com.ses.service.LicenseService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.lifecycle.EngineerOnLeaveResolver;
import com.ses.service.provider.ExternalAccountProviderClient;
import com.ses.service.security.LegalEntityContextService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1157〜#1161 の回帰テスト（モック単体）。 */
class Issue1157To1161Test {

    @Test
    @DisplayName("#1157 席が満席なら汎用競合ではなく席不足を明示する")
    void seatFullIsExplicit() {
        LicensePlanMapper planMapper = mock(LicensePlanMapper.class);
        LicenseAssignmentMapper assignmentMapper = mock(LicenseAssignmentMapper.class);
        AssetAssigneeValidator validator = mock(AssetAssigneeValidator.class);
        when(validator.validateAndNormalize("ENGINEER", 9L)).thenReturn("ENGINEER");
        LicensePlan plan = LicensePlan.builder().planCode("LIC").planName("Office")
                .seatLimit(2).allocatedCount(2).status("ACTIVE").version(3).build();
        plan.setId(1L);
        when(planMapper.selectByIdForUpdate(1L)).thenReturn(plan);
        LicenseServiceImpl service = new LicenseServiceImpl(planMapper, assignmentMapper, validator);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.assignLicense(1L, "ENGINEER", 9L, null, LocalDate.now(), 1L));
        assertEquals(409, ex.getCode());
        assertEquals("error.license.seatFull", ex.getMessageKey());
        assertEquals(List.of(2, 2), List.of(ex.getArgs()));
        verify(planMapper, never()).incrementAllocatedCountWithCas(any(), any());
    }

    private ExternalAccountServiceImpl externalAccountService(ExternalAccountSystemMapper systemMapper) {
        return new ExternalAccountServiceImpl(systemMapper, mock(ExternalAccountReferenceMapper.class),
                mock(ExternalAccountProviderClient.class), mock(ExternalAccountRevokeConfirmationService.class),
                mock(LegalEntityContextService.class), mock(EngineerMapper.class), mock(SysUserMapper.class),
                mock(AttendanceScopeMapper.class), mock(ExternalAccountRevocationOutbox.class),
                mock(JdbcTemplate.class));
    }

    @Test
    @DisplayName("#1157 外部システム登録はコード・名称必須でコード重複を断る")
    void systemRegistrationValidation() {
        ExternalAccountSystemMapper systemMapper = mock(ExternalAccountSystemMapper.class);
        ExternalAccountServiceImpl service = externalAccountService(systemMapper);

        BusinessException blank = assertThrows(BusinessException.class,
                () -> service.saveSystem(ExternalAccountSystem.builder().systemName("Slack").build()));
        assertEquals("error.externalAccount.systemCodeRequired", blank.getMessageKey());

        // #1191: systemType必須。未指定は重複判定より前に400で断る。
        BusinessException noType = assertThrows(BusinessException.class,
                () -> service.saveSystem(ExternalAccountSystem.builder()
                        .systemCode("SLACK").systemName("Slack").build()));
        assertEquals("error.externalAccount.systemTypeRequired", noType.getMessageKey());

        when(systemMapper.selectCount(any())).thenReturn(1L);
        BusinessException duplicate = assertThrows(BusinessException.class,
                () -> service.saveSystem(ExternalAccountSystem.builder()
                        .systemCode("SLACK").systemName("Slack").systemType("SAAS_COLLAB").build()));
        assertEquals("error.externalAccount.systemCodeDuplicate", duplicate.getMessageKey());
        verify(systemMapper, never()).insert(any(ExternalAccountSystem.class));
    }

    @Test
    @DisplayName("#1157 外部システムの無効化は他の項目を保持する")
    void systemDisableKeepsFields() {
        ExternalAccountSystemMapper systemMapper = mock(ExternalAccountSystemMapper.class);
        ExternalAccountSystem current = ExternalAccountSystem.builder()
                .systemCode("SLACK").systemName("Slack").systemType("SAAS_COLLAB")
                .authType("OAUTH2").isActive(1).build();
        current.setId(5L);
        current.setVersion(0);
        when(systemMapper.selectById(5L)).thenReturn(current);
        when(systemMapper.updateById(current)).thenReturn(1);
        ExternalAccountServiceImpl service = externalAccountService(systemMapper);

        ExternalAccountSystem patch = new ExternalAccountSystem();
        patch.setId(5L);
        patch.setIsActive(0);
        patch.setVersion(0);
        ExternalAccountSystem saved = service.saveSystem(patch);
        assertEquals(0, saved.getIsActive());
        assertEquals("Slack", saved.getSystemName());
        assertEquals("SLACK", saved.getSystemCode());
        verify(systemMapper).updateById(current);
    }

    @Test
    @DisplayName("#1159 未確認が残る棚卸しは完了・確定できない")
    void inventoryUncheckedBlocksCompletion() {
        AssetInventoryRunMapper runMapper = mock(AssetInventoryRunMapper.class);
        AssetInventoryItemMapper itemMapper = mock(AssetInventoryItemMapper.class);
        AssetInventoryRun run = AssetInventoryRun.builder().status("IN_PROGRESS").build();
        run.setId(1L);
        when(runMapper.selectByIdForUpdate(1L)).thenReturn(run);
        AssetInventoryItem checked = AssetInventoryItem.builder().discrepancyType("MATCH").build();
        AssetInventoryItem unchecked = AssetInventoryItem.builder().discrepancyType("UNCHECKED").build();
        when(itemMapper.selectByRunId(1L)).thenReturn(List.of(checked, unchecked));
        AssetInventoryServiceImpl service = new AssetInventoryServiceImpl(
                runMapper, itemMapper, mock(AssetMapper.class), mock(AssetEventService.class));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.completeInventoryRun(1L, 1L));
        assertEquals(409, ex.getCode());
        assertEquals("error.asset.inventory.uncheckedRemain", ex.getMessageKey());
        assertEquals(1L, ex.getArgs()[0]);
    }

    @Test
    @DisplayName("#1159 所在不明で確定した資産は貸出不可（紛失）になる")
    void inventoryMissingMarksAssetLost() {
        AssetInventoryRunMapper runMapper = mock(AssetInventoryRunMapper.class);
        AssetInventoryItemMapper itemMapper = mock(AssetInventoryItemMapper.class);
        AssetMapper assetMapper = mock(AssetMapper.class);
        AssetInventoryRun run = AssetInventoryRun.builder().status("IN_PROGRESS").build();
        run.setId(1L);
        when(runMapper.selectByIdForUpdate(1L)).thenReturn(run);
        AssetInventoryItem missing = AssetInventoryItem.builder()
                .assetId(7L).discrepancyType("MISSING").observedStatus("LOST").build();
        when(itemMapper.selectByRunId(1L)).thenReturn(List.of(missing));
        AssetInventoryServiceImpl service = new AssetInventoryServiceImpl(
                runMapper, itemMapper, assetMapper, mock(AssetEventService.class));
        // ServiceImpl.updateById は baseMapper 経由（Spring配線では自動注入される）。
        ReflectionTestUtils.setField(service, "baseMapper", runMapper);
        // LambdaUpdateWrapper<Asset> はMyBatis初期化済みのlambda cacheを前提にするため、
        // Spring無しの単体テストではここで初期化する。
        if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(com.ses.entity.Asset.class) == null) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                    com.ses.entity.Asset.class);
        }

        AssetInventoryRun completed = service.completeInventoryRun(1L, 1L);
        assertEquals("COMPLETED", completed.getStatus());
        assertEquals(1, completed.getMissingCount());
        verify(assetMapper).update(isNull(), any());
    }

    private LifecycleCase lifecycleCase(Long engineerId, String type) {
        LifecycleCase lifecycleCase = new LifecycleCase();
        lifecycleCase.setEngineerId(engineerId);
        lifecycleCase.setLifecycleType(type);
        lifecycleCase.setStatus("COMPLETED");
        lifecycleCase.setAnchorDate(LocalDate.now());
        return lifecycleCase;
    }

    @Test
    @DisplayName("#1160 休職完了後・復職前だけ休職中と判定する")
    void onLeaveResolution() {
        LifecycleCaseMapper caseMapper = mock(LifecycleCaseMapper.class);
        when(caseMapper.selectList(any())).thenReturn(List.of(
                lifecycleCase(1L, "LEAVE"), lifecycleCase(1L, "REINSTATEMENT"),
                lifecycleCase(2L, "LEAVE")));
        EngineerOnLeaveResolver resolver = new EngineerOnLeaveResolver(caseMapper);
        assertEquals(Set.of(2L), resolver.onLeaveEngineerIds("default", List.of(1L, 2L)));
    }

    @Test
    @DisplayName("#1160 休職中の要員への新規提案を断る")
    void proposalForOnLeaveEngineerRejected() {
        ProposalServiceImpl service = new ProposalServiceImpl(
                mock(com.ses.mapper.ProposalHistoryMapper.class),
                mock(com.ses.service.EngineerStatusService.class),
                mock(com.ses.service.ContractService.class),
                mock(com.ses.service.NotificationService.class),
                mock(com.ses.mapper.ProjectPositionMapper.class),
                mock(com.ses.service.skillsheet.SkillSheetGenerator.class),
                mock(com.ses.service.FileStorageService.class),
                mock(com.ses.service.ai.ProposalRuleScoreCalculator.class));
        EngineerOnLeaveResolver resolver = mock(EngineerOnLeaveResolver.class);
        when(resolver.isOnLeave(eq("default"), eq(2L))).thenReturn(true);
        ReflectionTestUtils.setField(service, "onLeaveResolver", resolver);
        Proposal proposal = new Proposal();
        proposal.setEngineerId(2L);
        AccountingTenantContextHolder.setTenantId("default");
        try {
            BusinessException ex = assertThrows(BusinessException.class, () -> service.save(proposal));
            assertEquals("error.proposal.engineerOnLeave", ex.getMessageKey());
        } finally {
            AccountingTenantContextHolder.clear();
        }
    }

    @Test
    @DisplayName("#1161 未返却資産のタグ一覧を返す")
    void unreturnedAssetLabels() {
        AssetAssignmentMapper assignmentMapper = mock(AssetAssignmentMapper.class);
        LicenseAssignmentMapper licenseMapper = mock(LicenseAssignmentMapper.class);
        AssetMapper assetMapper = mock(AssetMapper.class);
        ExternalAccountService externalAccountService = mock(ExternalAccountService.class);
        AssetAssignment assignment = AssetAssignment.builder()
                .assetId(7L).assigneeType("ENGINEER").assigneeId(2L).status("ACTIVE").build();
        assignment.setId(11L);
        when(assignmentMapper.selectActiveByAssignee("ENGINEER", 2L)).thenReturn(List.of(assignment));
        Asset asset = Asset.builder().assetTag("IT31-PC-01").assetName("PC").status("ASSIGNED").build();
        asset.setId(7L);
        when(assetMapper.selectById(7L)).thenReturn(asset);
        when(externalAccountService.getUnrevokedAccountsForEngineer("default", 2L)).thenReturn(List.of());
        when(licenseMapper.selectActiveByAssignee("ENGINEER", 2L)).thenReturn(List.of());
        AssetOffboardingServiceImpl service = new AssetOffboardingServiceImpl(
                assignmentMapper, licenseMapper, assetMapper, mock(AssetOffboardingWaiverMapper.class),
                mock(ApprovalRequestMapper.class), mock(LifecycleTaskMapper.class),
                mock(LifecycleCaseMapper.class), mock(AssetAssignmentService.class),
                externalAccountService, mock(LicenseService.class));
        AccountingTenantContextHolder.setTenantId("default");
        try {
            OffboardingClearanceResultDto result =
                    service.checkOffboardingClearanceForTenant("default", 2L, null, null);
            assertEquals(1, result.getUnreturnedAssetCount());
            assertEquals(List.of("IT31-PC-01"), result.getUnreturnedAssetLabels());
        } finally {
            AccountingTenantContextHolder.clear();
        }
    }
}
