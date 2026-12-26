package com.ses.service.lifecycle;

import com.ses.dto.asset.OffboardingClearanceResultDto;
import com.ses.dto.lifecycle.ResignationGateResultDto;
import com.ses.entity.Engineer;
import com.ses.entity.LifecycleCase;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.EngineerSalesMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.LifecycleTaskMapper;
import com.ses.mapper.PortalUserEngineerLinkMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.AssetOffboardingService;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.EngineerSalesService;
import com.ses.service.OrganizationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.portal.PortalSessionService;
import com.ses.service.security.PersistentSessionService;
import com.ses.service.security.epoch.AuthorizationEpochFence;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #728 退社ゲートのサマリ・項目名・説明文が表示言語で返ること（日本語は従来文言のまま）。 */
class ResignationGateI18nIssue728Test {

    private static final String TENANT = "tenant-a";

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    private ResignationGateChecker checker(boolean withMessageSource) {
        EngineerSalesMapper engineerSalesMapper = mock(EngineerSalesMapper.class);
        when(engineerSalesMapper.selectList(any())).thenReturn(List.of());
        LifecycleTaskMapper lifecycleTaskMapper = mock(LifecycleTaskMapper.class);
        when(lifecycleTaskMapper.selectByCaseId(any())).thenReturn(List.of());
        AssetOffboardingService assetOffboardingService = mock(AssetOffboardingService.class);
        when(assetOffboardingService.checkOffboardingClearanceForTenant(any(), any(), any(), any()))
                .thenReturn(OffboardingClearanceResultDto.builder()
                        .unrevokedAccountCount(5).registeredAccountCount(0).build());
        ExpenseRequestMapper expenseRequestMapper = mock(ExpenseRequestMapper.class);
        when(expenseRequestMapper.selectCount(any())).thenReturn(0L);
        ContractMapper contractMapper = mock(ContractMapper.class);
        when(contractMapper.selectCountForTenant(any(), any())).thenReturn(0L);

        ResignationGateChecker checker = new ResignationGateChecker(
                mock(SysUserMapper.class), mock(EngineerAccountLinkService.class),
                mock(EngineerSalesService.class), engineerSalesMapper,
                mock(PortalUserEngineerLinkMapper.class), contractMapper,
                mock(OrganizationService.class), mock(PersistentSessionService.class),
                mock(PortalSessionService.class), expenseRequestMapper, lifecycleTaskMapper,
                assetOffboardingService, mock(EngineerAccountLinkMapper.class),
                mock(AuthorizationEpochFence.class));
        if (withMessageSource) {
            ResourceBundleMessageSource source = new ResourceBundleMessageSource();
            source.setBasename("messages");
            source.setDefaultEncoding("UTF-8");
            source.setFallbackToSystemLocale(false);
            checker.setMessageSource(source);
        }
        return checker;
    }

    private ResignationGateResultDto evaluate(ResignationGateChecker checker) {
        LifecycleCase lcCase = new LifecycleCase();
        lcCase.setId(100L);
        lcCase.setTenantId(TENANT);
        lcCase.setLifecycleType("RESIGNATION");
        Engineer engineer = new Engineer();
        engineer.setId(20L);
        return AccountingTenantContextHolder.runWithTenant(TENANT, () -> checker.evaluate(lcCase, engineer));
    }

    @Test
    void 英語表示ではサマリと全項目が英語になる() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        ResignationGateResultDto result = evaluate(checker(true));

        assertEquals("Some resignation gate items are not satisfied.", result.getSummary());
        assertEquals(11, result.getItems().size());
        for (var item : result.getItems()) {
            assertFalse(item.getName().matches(".*[\\u3040-\\u30ff\\u4e00-\\u9fff].*"),
                    item.getCode() + ": " + item.getName());
            assertFalse(item.getMessage().matches(".*[\\u3040-\\u30ff].*"),
                    item.getCode() + ": " + item.getMessage());
        }
        var asset = result.getItems().stream()
                .filter(item -> "ASSET_RETURN".equals(item.getCode())).findFirst().orElseThrow();
        assertEquals("Return loaned assets / security card", asset.getName());
        assertTrue(asset.getMessage().contains(
                "revocation requests to register on completion: 5, registered and awaiting confirmation: 0"),
                asset.getMessage());
    }

    @Test
    void 日本語表示では従来の文言のまま() {
        LocaleContextHolder.setLocale(Locale.JAPANESE);
        ResignationGateResultDto result = evaluate(checker(true));

        assertEquals("退社ゲートに未充足の項目が存在します。", result.getSummary());
        var asset = result.getItems().stream()
                .filter(item -> "ASSET_RETURN".equals(item.getCode())).findFirst().orElseThrow();
        assertEquals("貸与資産・セキュリティカード返却", asset.getName());
        assertTrue(asset.getMessage().contains("完了時に失効要求を登録: 5件"), asset.getMessage());
        assertTrue(asset.getMessage().contains("失効要求登録済み・確認待ち: 0件"), asset.getMessage());
    }

    @Test
    void MessageSource未配線では日本語fallbackになる() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        ResignationGateResultDto result = evaluate(checker(false));

        assertEquals("退社ゲートに未充足の項目が存在します。", result.getSummary());
        var asset = result.getItems().stream()
                .filter(item -> "ASSET_RETURN".equals(item.getCode())).findFirst().orElseThrow();
        assertTrue(asset.getMessage().contains("完了時に失効要求を登録: 5件"), asset.getMessage());
    }

    @Test
    void 完了阻害タスクが未完了ならゲートは不通過になる_1503() {
        LocaleContextHolder.setLocale(Locale.JAPANESE);
        com.ses.entity.LifecycleTask assetTask = new com.ses.entity.LifecycleTask();
        assetTask.setTaskCode("RESIGN_ASSET_RETURN");
        assetTask.setTaskName("貸与資産返却");
        assetTask.setIsBlocking(1);
        assetTask.setStatus("COMPLETED");

        com.ses.entity.LifecycleTask docTask = new com.ses.entity.LifecycleTask();
        docTask.setTaskCode("RESIGN_DOC_RETENTION");
        docTask.setTaskName("文書保管");
        docTask.setIsBlocking(1);
        docTask.setStatus("COMPLETED");

        com.ses.entity.LifecycleTask dualTask = new com.ses.entity.LifecycleTask();
        dualTask.setTaskCode("RESIGN_DUAL_CONFIRM");
        dualTask.setTaskName("二者確認タスク");
        dualTask.setIsBlocking(1);
        dualTask.setStatus("PENDING");

        // 本試験では専用 instance を組む。
        LifecycleTaskMapper taskMapper = mock(LifecycleTaskMapper.class);
        when(taskMapper.selectByCaseId(100L)).thenReturn(List.of(assetTask, docTask, dualTask));
        com.ses.service.AssetOffboardingService offboarding = mock(com.ses.service.AssetOffboardingService.class);
        when(offboarding.checkOffboardingClearanceForTenant(any(), any(), any(), any()))
                .thenReturn(com.ses.dto.asset.OffboardingClearanceResultDto.builder().build());
        com.ses.mapper.PortalUserEngineerLinkMapper portalLinks = mock(com.ses.mapper.PortalUserEngineerLinkMapper.class);
        when(portalLinks.countActiveScopeMismatchForEngineer(any(), any())).thenReturn(0L);
        when(portalLinks.selectActiveForEngineerInTenant(any(), any())).thenReturn(List.of());
        com.ses.mapper.ExpenseRequestMapper expenses = mock(com.ses.mapper.ExpenseRequestMapper.class);
        when(expenses.selectCount(any())).thenReturn(0L);
        com.ses.mapper.ContractMapper contracts = mock(com.ses.mapper.ContractMapper.class);
        when(contracts.selectCountForTenant(any(), any())).thenReturn(0L);
        ResignationGateChecker local = new ResignationGateChecker(
                mock(com.ses.mapper.SysUserMapper.class),
                mock(com.ses.service.EngineerAccountLinkService.class),
                mock(com.ses.service.EngineerSalesService.class),
                mock(com.ses.mapper.EngineerSalesMapper.class),
                portalLinks, contracts,
                mock(com.ses.service.OrganizationService.class),
                mock(com.ses.service.security.PersistentSessionService.class),
                mock(com.ses.service.portal.PortalSessionService.class),
                expenses, taskMapper, offboarding,
                mock(com.ses.mapper.EngineerAccountLinkMapper.class),
                mock(com.ses.service.security.epoch.AuthorizationEpochFence.class));
        org.springframework.context.support.ResourceBundleMessageSource src =
                new org.springframework.context.support.ResourceBundleMessageSource();
        src.setBasename("messages");
        src.setDefaultEncoding("UTF-8");
        local.setMessageSource(src);

        LifecycleCase lcCase = new LifecycleCase();
        lcCase.setId(100L);
        lcCase.setTenantId(TENANT);
        lcCase.setLifecycleType("RESIGNATION");
        Engineer engineer = new Engineer();
        engineer.setId(20L);
        ResignationGateResultDto result = AccountingTenantContextHolder.runWithTenant(
                TENANT, () -> local.evaluate(lcCase, engineer));

        assertFalse(result.isPassed());
        assertEquals("退社ゲートに未充足の項目が存在します。", result.getSummary());
        var blocking = result.getItems().stream()
                .filter(item -> "BLOCKING_TASKS".equals(item.getCode())).findFirst().orElseThrow();
        assertFalse(blocking.isPassed());
        assertTrue(blocking.getMessage().contains("二者確認タスク"), blocking.getMessage());
    }
}
